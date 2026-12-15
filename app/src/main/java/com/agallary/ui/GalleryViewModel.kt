package com.agallary.ui

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.compose.runtime.Stable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.agallary.AgallaryApp
import com.agallary.data.Album
import com.agallary.data.AlbumNestingGraph
import com.agallary.data.AlbumStore
import com.agallary.data.AppPrefs
import com.agallary.data.FolderEntry
import com.agallary.data.HiddenVault
import com.agallary.data.MediaItem
import com.agallary.data.MediaKind
import com.agallary.data.MediaStoreRepo
import com.agallary.data.NestedLibraryRef
import com.agallary.data.NestedLibraryType
import com.agallary.data.ResolvedNestedLibrary
import com.agallary.data.SearchFilter
import com.agallary.data.FullScanner
import com.agallary.data.InMemoryPagingSource
import com.agallary.data.LocalIndexStore
import com.agallary.data.IndexedTimelinePagingSource
import com.agallary.data.MediaSync
import com.agallary.data.PowerSavePolicy
import com.agallary.data.SettingsStore
import com.agallary.data.TimelineFilter
import com.agallary.data.TimelineIndexStore
import com.agallary.data.TimelineLayout
import com.agallary.data.thumbUri
import com.agallary.util.Permissions
import com.agallary.util.AppLog
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import coil3.imageLoader
import android.os.SystemClock
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong

/**
 * 全局唯一 ViewModel：页面只读它暴露的 Flow，写操作都从这里走。
 *
 * 为什么只有一个：数据源就一个 MediaStore + 一个小本地库，
 * 拆多个 ViewModel 只会让「收藏后时间流、相簿详情、查看器都要刷新」变得难以同步。
 */
@Stable
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class GalleryViewModel(app: Application) : AndroidViewModel(app) {

    private val container = (app as AgallaryApp).container
    val repo: MediaStoreRepo = container.repo
    val albumsStore: AlbumStore = container.albums
    val hiddenVault: HiddenVault = container.hiddenVault
    private val thumbPrebuilder = container.thumbPrebuilder
    val thumbPrebuildState: StateFlow<com.agallary.util.ThumbPrebuildState> = thumbPrebuilder.state
    private val thumbClearMutex = Mutex()
    private val _clearingThumbs = MutableStateFlow(false)
    val clearingThumbs: StateFlow<Boolean> = _clearingThumbs.asStateFlow()
    private val settingsStore: SettingsStore = container.settings
    private val viewerSettingsStore = com.agallary.av.data.SettingsStore(app)
    private val bookmarkStore = com.agallary.av.data.BookmarkStore(app)
    private val historyStore = com.agallary.av.data.HistoryStore(app)
    private val localIndex = LocalIndexStore(app)
    /** 持久化时间流索引：冷启动直接从这里出版面和分页，MediaStore 只做后台增量同步 */
    private val index: TimelineIndexStore = container.timelineIndex
    private val mediaSync = MediaSync(
        container.appContext,
        repo,
        index,
        hiddenUris = { repo.hiddenUris },
        excludedPrefixes = { repo.excludedPrefixes }
    )

    private val pageConfig = PagingConfig(
        pageSize = 200,
        initialLoadSize = 400,
        // 提前两页开始取：滑到底之前下一页基本就绪，避免"滑到底还在转圈"
        prefetchDistance = 400,
        // 保留足够历史页，快速滚动条来回跳时不用反复重查
        maxSize = 30000,
        enablePlaceholders = false
    )

    /**
     * 时间流（索引）分页（1.5.2 面向 12 列高密度视图调优）：
     * · 12 列一屏约 312 张：首屏 480 条一次到位，预取 480 条提前覆盖前后 1.5 屏；
     * · maxSize 6000：在内存常驻近 20 屏，高速长距离甩动不再反复丢页重查。
     */
    private val indexConfig = PagingConfig(
        pageSize = 240,
        initialLoadSize = 480,
        prefetchDistance = 480,
        enablePlaceholders = true,
        jumpThreshold = 2400,
        maxSize = 6000
    )

    /** 任何会改变媒体列表的操作都 +1，分页源随之重建（时间流除外：它走索引 + invalidate） */
    private val tick = MutableStateFlow(0)

    /** 最近删除专用刷新信号（R3-1 / R3-2：系统外部清空回收站、回前台、进入页面、永久删除/恢复均立即刷新） */
    private val trashRefreshTick = MutableStateFlow(0)

    /** 隐藏媒体列表刷新信号（R3-4：从隐藏查看器/播放器一键恢复后刷新 HiddenScreen） */
    private val _hiddenRefreshTick = MutableStateFlow(0)
    val hiddenRefreshTick: StateFlow<Int> = _hiddenRefreshTick.asStateFlow()

    /**
     * 就绪闸门：隐藏集合与本地收藏必须先读出来，否则首屏会先把隐藏项放出来、
     * 下一帧再消失（用户会看到"闪一下"）。所有分页都等这个 true。
     */
    private val ready = MutableStateFlow(false)

    private var scanJob: Job? = null
    private var prebuildPrepJob: Job? = null
    private val prebuildGeneration = AtomicLong(0L)
    private var mergedAt = 0L
    private var mergedCache: List<MediaItem> = emptyList()

    private fun readSystemPowerSaveMode(): Boolean {
        val pm = container.appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        return runCatching { pm?.isPowerSaveMode == true }.getOrDefault(false)
    }

    /** 实时系统省电模式状态（2.4.0：启动读取 + 动态广播监听 ACTION_POWER_SAVE_MODE_CHANGED + 前台复核） */
    private val _powerSaveMode = MutableStateFlow(readSystemPowerSaveMode())
    val powerSaveMode: StateFlow<Boolean> = _powerSaveMode.asStateFlow()

    private val powerSaveReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == PowerManager.ACTION_POWER_SAVE_MODE_CHANGED) {
                val now = readSystemPowerSaveMode()
                if (_powerSaveMode.value != now) {
                    _powerSaveMode.value = now
                    val p = prefs.value
                    AppLog.i(
                        "[PowerSave] changed isPowerSave=$now " +
                            "disableGlass=${p.powerSaveDisableGlass} disableHdr=${p.powerSaveDisableHdr}"
                    )
                }
            }
        }
    }

    val prefs: StateFlow<AppPrefs> = combine(settingsStore.flow, _powerSaveMode) { p, powerSave ->
        val suppressGlass = PowerSavePolicy.shouldSuppressGlassBlur(
            userStyle = p.themeStyle,
            isPowerSave = powerSave,
            disableGlassOnPowerSave = p.powerSaveDisableGlass
        )
        p.copy(reduceEffects = suppressGlass)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, AppPrefs())

    /** 省电模式生效层 HDR 压制标记（不覆写用户原 HDR 开关，退出省电自动恢复） */
    val powerSaveSuppressHdr: StateFlow<Boolean> = combine(settingsStore.flow, _powerSaveMode) { p, powerSave ->
        powerSave && p.powerSaveDisableHdr
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** DataStore 的第一次真实值到了没有：之前按默认值画会让纯色用户冷启动先闪一下毛玻璃 */
    val prefsLoaded: StateFlow<Boolean> = settingsStore.flow
        .map { true }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _scan = MutableStateFlow(ScanState())
    val scan: StateFlow<ScanState> = _scan.asStateFlow()

    private val _albums = MutableStateFlow<List<Album>>(emptyList())
    val albums: StateFlow<List<Album>> = _albums.asStateFlow()

    private val _folders = MutableStateFlow<List<FolderEntry>>(emptyList())
    val folders: StateFlow<List<FolderEntry>> = _folders.asStateFlow()

    /** 每个「我的组合」解析后的直接嵌套子媒体库列表（供详情页最上方单行展示） */
    private val _nestedLibraries = MutableStateFlow<Map<Long, List<ResolvedNestedLibrary>>>(emptyMap())
    val nestedLibraries: StateFlow<Map<Long, List<ResolvedNestedLibrary>>> = _nestedLibraries.asStateFlow()

    /** 当前组合间嵌套有向边缓存（parentAlbumId -> childAlbumIds），供防循环检测快速过滤 */
    private val _albumNestEdges = MutableStateFlow<Map<Long, Set<Long>>>(emptyMap())
    val albumNestEdges: StateFlow<Map<Long, Set<Long>>> = _albumNestEdges.asStateFlow()

    // ---------------- 端侧 AI「影集」与分析状态（2.4.0，Lite 零逻辑零展示） ----------------

    private var aiAnalysisJob: Job? = null

    /** 实时一键图片分析进度（仅 Full 版驱动；Lite 版始终空闲） */
    val aiAnalysisProgress: StateFlow<com.agallary.ai.AiAnalysisProgress> =
        com.agallary.ai.AiEngine.analysisProgress

    private val aiChangeFlow: Flow<Int> =
        if (com.agallary.BuildConfig.ENABLE_AI && com.agallary.ai.AiEngine.isAvailable) {
            com.agallary.ai.AiEngine.changeVersionFlow(container.appContext)
        } else {
            flowOf(0)
        }

    /** 本地 AI 分析统计（已分析张数 / 标签关联数 / 影集数） */
    val aiStats: StateFlow<com.agallary.ai.AiStats> =
        if (com.agallary.BuildConfig.ENABLE_AI && com.agallary.ai.AiEngine.isAvailable) {
            combine(aiChangeFlow, tick) { _, _ -> Unit }
                .map { com.agallary.ai.AiEngine.getStats(container.appContext) }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), com.agallary.ai.AiStats())
        } else {
            MutableStateFlow(com.agallary.ai.AiStats()).asStateFlow()
        }

    /**
     * 媒体库「影集」分区列表：
     * - 未分析、清除分析数据后或 Lite 版恒为空列表（UI 自动完全隐藏整个「影集」分区）；
     * - 自动过滤隐藏与排除文件夹中的媒体，并给出准确可见张数与封面。
     */
    val smartAlbums: StateFlow<List<SmartAlbumEntry>> =
        if (com.agallary.BuildConfig.ENABLE_AI && com.agallary.ai.AiEngine.isAvailable) {
            combine(
                aiChangeFlow,
                prefs.map { it.excludedFolders }.distinctUntilChanged(),
                tick
            ) { _, _, _ -> Unit }
                .map { loadVisibleSmartAlbums() }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
        } else {
            MutableStateFlow<List<SmartAlbumEntry>>(emptyList()).asStateFlow()
        }

    private suspend fun loadVisibleSmartAlbums(): List<SmartAlbumEntry> = withContext(Dispatchers.IO) {
        if (!com.agallary.BuildConfig.ENABLE_AI || !com.agallary.ai.AiEngine.isAvailable) {
            return@withContext emptyList()
        }
        val raw = com.agallary.ai.AiEngine.getSmartAlbums(container.appContext)
        if (raw.isEmpty()) return@withContext emptyList()
        val out = ArrayList<SmartAlbumEntry>(raw.size)
        for (album in raw) {
            val items = resolveSmartAlbumItems(album.tag)
            if (items.isNotEmpty()) {
                out += SmartAlbumEntry(
                    tag = album.tag,
                    count = items.size,
                    cover = items.firstOrNull()
                )
            }
        }
        out
    }

    suspend fun resolveSmartAlbumItems(tag: com.agallary.ai.AiTag): List<MediaItem> = withContext(Dispatchers.IO) {
        if (!com.agallary.BuildConfig.ENABLE_AI || !com.agallary.ai.AiEngine.isAvailable) {
            return@withContext emptyList()
        }
        val uris = com.agallary.ai.AiEngine.getUrisForSmartAlbum(container.appContext, tag)
        if (uris.isEmpty()) return@withContext emptyList()
        val hidden = repo.hiddenUris
        val fav = repo.localFavorites
        val seen = HashSet<String>(uris.size)
        val out = ArrayList<MediaItem>(uris.size)
        for (uriStr in uris) {
            if (uriStr.isBlank() || uriStr in hidden || !seen.add(uriStr)) continue
            val item = index.itemByUri(uriStr, fav)
                ?: runCatching { repo.itemOf(Uri.parse(uriStr)) }.getOrNull()
                ?: continue
            if (!repo.isExcluded(item)) out += item
        }
        out.sortByDescending { it.timelineTime }
        out
    }

    fun smartAlbumItemsFlow(tag: com.agallary.ai.AiTag): Flow<List<MediaItem>> =
        if (com.agallary.BuildConfig.ENABLE_AI && com.agallary.ai.AiEngine.isAvailable) {
            combine(
                aiChangeFlow,
                prefs.map { it.excludedFolders }.distinctUntilChanged(),
                tick
            ) { _, _, _ -> Unit }.map { resolveSmartAlbumItems(tag) }
        } else {
            flowOf(emptyList())
        }

    fun startAiAnalysis() {
        if (!com.agallary.BuildConfig.ENABLE_AI || !com.agallary.ai.AiEngine.isAvailable) return
        if (aiAnalysisJob?.isActive == true || com.agallary.ai.AiEngine.analysisProgress.value.running) return
        aiAnalysisJob = viewModelScope.launch {
            try {
                val images = withContext(Dispatchers.IO) {
                    val visual = if (_timelineState.value is TimelineState.Ready) {
                        index.all(repo.localFavorites, TimelineFilter.VISUAL)
                    } else {
                        repo.allItems().filter {
                            !it.isAudio && it.uri.toString() !in repo.hiddenUris && !repo.isExcluded(it)
                        }
                    }
                    visual.filter { it.isImage }
                }
                AppLog.i("[AI] 开始一键分析图片 totalImages=${images.size}")
                com.agallary.ai.AiEngine.analyzeAll(container.appContext, images)
            } catch (c: kotlinx.coroutines.CancellationException) {
                AppLog.i("[AI] 一键分析协程已取消")
                throw c
            } catch (t: Throwable) {
                AppLog.e("[AI] 一键分析失败：${t.message}")
            } finally {
                aiAnalysisJob = null
            }
        }
    }

    fun cancelAiAnalysis() {
        if (!com.agallary.BuildConfig.ENABLE_AI || !com.agallary.ai.AiEngine.isAvailable) return
        com.agallary.ai.AiEngine.cancelAnalysis()
        aiAnalysisJob?.cancel()
        aiAnalysisJob = null
    }

    fun clearAiAnalysis(onDone: () -> Unit = {}) {
        if (!com.agallary.BuildConfig.ENABLE_AI || !com.agallary.ai.AiEngine.isAvailable) return
        viewModelScope.launch {
            cancelAiAnalysis()
            com.agallary.ai.AiEngine.clearAllAnalysis(container.appContext)
            tick.value += 1
            AppLog.i("[AI] 已清除全部本地 AI 分析数据")
            onDone()
        }
    }

    fun notifyAiTagsUpdated() {
        if (!com.agallary.BuildConfig.ENABLE_AI || !com.agallary.ai.AiEngine.isAvailable) return
        tick.value += 1
    }

    private val _timelineState = MutableStateFlow<TimelineState>(TimelineState.Loading)
    /** 时间流版面状态：Loading（正在读本地索引，几十毫秒）/ NoIndex（首次安装，索引还没建好）/ Ready */
    val timelineState: StateFlow<TimelineState> = _timelineState.asStateFlow()

    /** 时间轴筛选：由设置项「时间轴显示音频」控制（开=ALL，关=VISUAL，第二轮需求 #1） */
    private val _timelineFilter = MutableStateFlow(TimelineFilter.ALL)
    val timelineFilter: StateFlow<TimelineFilter> = _timelineFilter.asStateFlow()

    private val _audioCount = MutableStateFlow<Int?>(null)
    val audioCount: StateFlow<Int?> = _audioCount.asStateFlow()

    /** 书签列表（需求 #4） */
    val bookmarks: StateFlow<List<com.agallary.model.Bookmark>> = bookmarkStore.items
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** 已过滤隐藏与排除文件夹后的可见书签媒体（供媒体库「书签」卡片与详情页同步，第二轮需求 #3） */
    val visibleBookmarks: StateFlow<List<MediaItem>> = combine(
        bookmarks,
        prefs.map { it.excludedFolders }.distinctUntilChanged(),
        tick
    ) { list, _, _ -> list }
        .map { resolveBookmarkItems(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val bookmarksEnabled: StateFlow<Boolean> = viewerSettingsStore.settings
        .map { it.bookmarksEnabled }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    /** 打开历史开关与记录列表（需求 #9） */
    val historyEnabled: StateFlow<Boolean> = viewerSettingsStore.settings
        .map { it.historyEnabled }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val recentItems: StateFlow<List<com.agallary.model.RecentItem>> = historyStore.items
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** 当前时间流分页源；索引有变化时对它 invalidate()，Paging 按锚点原位重载，不再整个 Pager 重建回到今天 */
    @Volatile
    private var currentSource: IndexedTimelinePagingSource? = null

    /** 当前活着的音频索引分页源（时间轴音频视图用） */
    private val audioSources = java.util.Collections.newSetFromMap(
        java.util.WeakHashMap<IndexedAudioPagingSource, Boolean>()
    )

    val timeline: Flow<PagingData<MediaItem>> = _timelineFilter.flatMapLatest { filter ->
        Pager(indexConfig) {
            IndexedTimelinePagingSource(index, filter) { repo.localFavorites }.also { currentSource = it }
        }.flow
    }.cachedIn(viewModelScope)

    /**
     * 兜底：仅首次安装、索引还在第一次全量建立时用 MediaStore keyset 分页先把首屏放出来。
     * 索引就绪后这条流停掉（flatMapLatest 到空流），不会在后台继续查 MediaStore。
     */
    val timelineFallback: Flow<PagingData<MediaItem>> = _timelineState
        .map { it is TimelineState.NoIndex }
        .distinctUntilChanged()
        .flatMapLatest { noIndex ->
            if (!noIndex) emptyFlow()
            else ready.filter { it }.flatMapLatest {
                combine(tick, _timelineFilter) { t, f -> t to f }.flatMapLatest { (_, filter) ->
                    Pager(pageConfig) { repo.timelinePager(filter) }.flow
                }
            }
        }.cachedIn(viewModelScope)

    /**
     * 音频流（需求 #10 / #20）：
     * 索引就绪时直接从 TimelineIndexStore（kind=AUDIO）分页，天然包含 MediaStore 音频与全盘扫描音频，
     * 不再受旧 15,000 条内存合并上限影响。
     */
    val audio: Flow<PagingData<MediaItem>> = ready.filter { it }.flatMapLatest {
        combine(
            _timelineState.map { it is TimelineState.Ready }.distinctUntilChanged(),
            tick
        ) { indexed, _ -> indexed }.flatMapLatest { indexed ->
            if (indexed) {
                Pager(pageConfig) {
                    IndexedAudioPagingSource(index) { repo.localFavorites }.also { audioSources.add(it) }
                }.flow
            } else if (localIndex.count() > 0) {
                flow {
                    val storeAudio = withContext(Dispatchers.IO) {
                        repo.allItems().filter { it.isAudio && it.uri.toString() !in repo.hiddenUris }
                    }
                    val localAudio = withContext(Dispatchers.IO) {
                        localIndex.queryByKind(MediaKind.AUDIO)
                            .map { FullScanner.toMediaItem(container.appContext, it) }
                            .filterNot { it.uri.toString() in repo.hiddenUris }
                    }
                    val merged = (storeAudio + localAudio).sortedByDescending { it.timelineTime }
                    emitAll(Pager(pageConfig) { InMemoryPagingSource(merged) }.flow)
                }
            } else {
                Pager(pageConfig) { repo.audioPager() }.flow
            }
        }
    }.cachedIn(viewModelScope)

    fun setTimelineFilter(filter: TimelineFilter) {
        if (_timelineFilter.value == filter) return
        _timelineFilter.value = filter
        AppLog.i("[Timeline] 切换筛选 -> $filter")
        if (_timelineState.value is TimelineState.Ready) {
            viewModelScope.launch { reloadLayout("filter:$filter") }
        }
    }

    val trash: Flow<PagingData<MediaItem>> = ready.filter { it }.flatMapLatest {
        combine(tick, trashRefreshTick) { t, tr -> t to tr }.flatMapLatest {
            Pager(pageConfig) { repo.trashPager() }.flow
        }
    }.cachedIn(viewModelScope)

    fun refreshTrash(reason: String = "manual") {
        trashRefreshTick.value += 1
        AppLog.i("[Trash] 刷新回收站 reason=$reason tick=${trashRefreshTick.value}")
    }

    fun markTrashRemoved(items: Collection<MediaItem>, reason: String = "deleted") {
        if (items.isNotEmpty()) repo.markTrashRemoved(items)
        trashRefreshTick.value += 1
        tick.value += 1
        requestSync("trash:$reason")
        AppLog.i("[Trash] 标记移除 ${items.size} 项 reason=$reason")
    }

    suspend fun filterAliveTrashItems(items: List<MediaItem>): Pair<List<MediaItem>, List<MediaItem>> =
        repo.filterAliveTrashItems(items)

    fun notifyHiddenChanged() {
        _hiddenRefreshTick.value += 1
    }

    /** 外部打开（VIEW / SEND）进来的 Uri */
    private val _incoming = MutableStateFlow<android.net.Uri?>(null)
    val incoming: StateFlow<android.net.Uri?> = _incoming.asStateFlow()

    /** @return 是否接受了这个外部 Uri（MainActivity 据此决定返回时是否直接 finish 回到调用方） */
    fun openIncoming(intent: android.content.Intent?): Boolean {
        if (intent == null) return false
        val uri = when (intent.action) {
            android.content.Intent.ACTION_VIEW -> intent.data
            android.content.Intent.ACTION_SEND ->
                @Suppress("DEPRECATION") intent.getParcelableExtra(android.content.Intent.EXTRA_STREAM)
            else -> null
        } ?: return false
        // 别的应用把"指向本应用私有数据"的 Uri 塞进来（content://<本应用>.files/... 或 file:///data/...），
        // 用户一点分享/用其他应用打开，本应用就会带着读权限把它转出去（confused deputy）。直接拒收。
        if (com.agallary.util.ShareUtil.isPrivateUri(container.appContext, uri)) {
            AppLog.w("[Intent] 拒绝外部 Uri（指向应用私有数据）：$uri")
            return false
        }
        _incoming.value = uri
        AppLog.i("[Intent] 外部打开：${intent.action} → $uri")
        return true
    }

    fun clearIncoming() { _incoming.value = null }

    /** 由别的应用「打开方式/分享」冷启动进来：查看器返回时直接 finish，回到调用方 */
    @Volatile
    var finishOnIncomingBack = false

    /** 本进程是否已经补申请过附加权限（ACCESS_MEDIA_LOCATION 等），每个进程最多一次 */
    var extrasRequested = false

    /**
     * 把任意外部 Uri（系统「打开方式」/ 分享）构造成 MediaItem。
     *
     * 三级精准分发（全部在 IO 线程执行，绝不阻塞主线程）：
     * 1. 查询 `OpenableColumns.DISPLAY_NAME` / `SIZE` 与 `ContentResolver.getType`；
     * 2. **Tier 1 文件头魔数嗅探**（`MediaSniffer.peek`，读前 64KB）—— 即使文件管理器传 `application/octet-stream`
     *    或无扩展名的 `content://.../12345`，也能准确识别 JXR/JXL/RAW/MKV/RMVB/MXF/FLAC/APE/DSF/AC3/DTS/TrueHD；
     * 3. **Tier 2 文件名扩展名白名单**（`MediaExtensions.classifyExtension`）—— 涵盖特殊音频（如 `.mka` 等魔数同 MKV 容器）与无流可读时的兜底；
     * 4. **Tier 3 MIME 白名单**（`MediaExtensions.classifyMime`）—— 识别 `application/ogg` / `application/x-matroska` / `application/vnd.rn-realmedia*` 等。
     */
    suspend fun itemForUri(uri: android.net.Uri): MediaItem {
        runCatching { repo.itemOf(uri) }.getOrNull()?.let { return it }
        val ctx = container.appContext
        data class ResolvedExternal(
            val name: String,
            val mime: String,
            val sizeBytes: Long,
            val kind: MediaKind,
            val tier: String
        )
        val resolved = withContext(Dispatchers.IO) {
            var displayName: String? = null
            var sizeBytes = 0L
            if (uri.scheme == "content") {
                runCatching {
                    ctx.contentResolver.query(
                        uri,
                        arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE),
                        null,
                        null,
                        null
                    )?.use { c ->
                        if (c.moveToFirst()) {
                            val nameIdx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                            if (nameIdx >= 0 && !c.isNull(nameIdx)) displayName = c.getString(nameIdx)
                            val sizeIdx = c.getColumnIndex(android.provider.OpenableColumns.SIZE)
                            if (sizeIdx >= 0 && !c.isNull(sizeIdx)) sizeBytes = c.getLong(sizeIdx).coerceAtLeast(0L)
                        }
                    }
                }
            } else if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                val f = java.io.File(uri.path!!)
                displayName = f.name
                sizeBytes = runCatching { f.length().coerceAtLeast(0L) }.getOrDefault(0L)
            }
            val finalName = displayName?.takeIf { it.isNotBlank() }
                ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                ?: "外部文件"
            val rawMime = if (uri.scheme == "content") {
                runCatching { ctx.contentResolver.getType(uri) }.getOrNull().orEmpty()
            } else ""

            val extKind = com.agallary.data.MediaExtensions.classifyExtension(finalName)
            val ext = com.agallary.data.MediaExtensions.extensionOf(finalName)
            val sniffed = runCatching { com.agallary.av.media.MediaSniffer.peek(ctx, uri) }.getOrNull()
            val sniffKind = when (sniffed?.kind) {
                com.agallary.av.media.MediaKind.IMAGE -> MediaKind.IMAGE
                com.agallary.av.media.MediaKind.VIDEO -> MediaKind.VIDEO
                com.agallary.av.media.MediaKind.AUDIO -> MediaKind.AUDIO
                else -> null
            }
            val mimeKind = com.agallary.data.MediaExtensions.classifyMime(rawMime, finalName)

            val (kind, tier) = when {
                // EBML (.mka) 与 Ogg (.oga/.opus) 等共用容器魔数但扩展名明确指明纯音频的，优先遵从音频扩展名
                extKind == MediaKind.AUDIO && ext in setOf("mka", "oga", "opus", "wma", "m4a") &&
                    sniffKind == MediaKind.VIDEO -> MediaKind.AUDIO to "ext-audio-override"
                sniffKind != null -> sniffKind to "magic(${sniffed?.container ?: ""})"
                extKind != null -> extKind to "ext(.$ext)"
                mimeKind != null -> mimeKind to "mime($rawMime)"
                else -> MediaKind.IMAGE to "fallback"
            }
            val resolvedMime = rawMime.takeIf { it.isNotBlank() && it != "application/octet-stream" && it != "*/*" }
                ?: com.agallary.data.MediaExtensions.mimeForExtension(ext, kind)
            ResolvedExternal(finalName, resolvedMime, sizeBytes, kind, tier)
        }
        AppLog.i("[Intent] 外部 Uri 解析：kind=${resolved.kind} via=${resolved.tier} mime=${resolved.mime} name=${resolved.name}")
        return MediaItem(
            uri = uri,
            id = uri.toString().hashCode().toLong(),
            volume = "external",
            name = resolved.name,
            mime = resolved.mime,
            kind = resolved.kind,
            dateTaken = 0,
            dateAdded = 0,
            durationMs = 0,
            sizeBytes = resolved.sizeBytes,
            width = 0,
            height = 0,
            bucketId = 0,
            bucketName = "",
            relativePath = "",
            isFavorite = false,
            path = if (uri.scheme == "file") uri.path.orEmpty() else ""
        )
    }

    /** 兜底（无索引）时时间流已加载的快照，「全选」用 */
    var lastTimelineSnapshot: List<MediaItem> = emptyList()

    private var refreshJob: Job? = null

    /**
     * 应用是否在前台（MainActivity 的 ON_START/ON_STOP 维护）。在后台时媒体库变化只记一笔，
     * 不跑同步：用户开着相机连拍、相册挂在最近任务里时，不再每张都跑一次增量+对账+版面+分页重建。
     */
    @Volatile
    private var foreground = true
    @Volatile
    private var pendingBackgroundChange = false

    fun setForeground(on: Boolean) {
        foreground = on
        if (on) {
            val psNow = readSystemPowerSaveMode()
            if (_powerSaveMode.value != psNow) {
                _powerSaveMode.value = psNow
                AppLog.i("[PowerSave] resume sync isPowerSave=$psNow")
            }
            // 无论后台期间是否有 MediaStore 回调，回前台都刷新一次回收站（防止系统外部彻底删除残留，R3-1）
            trashRefreshTick.value += 1
            if (pendingBackgroundChange) {
                pendingBackgroundChange = false
                requestSync("resume")
            }
        }
    }

    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            if (AppLog.verbose) AppLog.d("[Observer] MediaStore 变更：${uri ?: "unknown"}")
            if (!foreground) {
                pendingBackgroundChange = true
                refreshJob?.cancel()
                return
            }
            // 系统在批量操作时会连续回调几十次，这里合并成一次（1.5 秒内的变更只算一次）；
            // 同时刷新回收站：因为 MediaSync 只对比非回收站行，系统外部删回收站不会触发 timeline changed
            refreshJob?.cancel()
            refreshJob = viewModelScope.launch {
                delay(1500)
                trashRefreshTick.value += 1
                requestSync("observer")
            }
        }
    }

    /** 上一次同步是否因为没有权限被跳过；授权后补一次 */
    @Volatile
    private var syncSkippedNoPermission = false

    /**
     * 后台同步索引；有变化才更新版面并 invalidate 当前分页源（停在原位）。
     * 其它分页（文件夹/相簿/回收站/音频）仍按 tick 重建。
     */
    /** 首屏内容已上屏（TimelineScreen 打点处完成）；冷启动同步等它，最多等 2 秒 */
    private val firstContentFrame = kotlinx.coroutines.CompletableDeferred<Unit>()
    private val _firstFrameDrawn = MutableStateFlow(false)
    val firstFrameDrawn: StateFlow<Boolean> = _firstFrameDrawn.asStateFlow()

    fun onFirstContentFrame() {
        firstContentFrame.complete(Unit)
        _firstFrameDrawn.value = true
    }

    fun requestSync(reason: String) {
        viewModelScope.launch {
            // 冷启动且已有索引时，首屏已经从索引画出来了：同步（MediaStore 查询 + 对账）晚一点跑，
            // 不和首帧抢 4 个 vCPU。首次安装（NoIndex）要靠同步建索引，不等。
            if (reason == "startup" && _timelineState.value is TimelineState.Ready) {
                kotlinx.coroutines.withTimeoutOrNull(2000) { firstContentFrame.await() }
            }
            if (!Permissions.granted(container.appContext)) {
                syncSkippedNoPermission = true
                AppLog.i("[Index] 跳过同步（$reason）：没有媒体权限")
                return@launch
            }
            syncSkippedNoPermission = false
            // 代号没变时跳过 id 对账（启动/媒体库回调/回前台）：删除也会推进 generation，代号不变就是没变。
            // 只授权了部分照片时例外：用户在系统里改选择不会推进 generation，必须对账
            val trustGen = (reason == "startup" || reason == "observer" || reason == "resume") &&
                !Permissions.partial(container.appContext)
            val r = mediaSync.run(reason, skipReconcileIfUnchanged = trustGen)
            // 首次建索引失败（查询出错）时不能切到"索引版面"：那会是一个空版面，把兜底分页也顶掉
            val firstBuildDone = _timelineState.value !is TimelineState.Ready &&
                withContext(Dispatchers.IO) { index.meta("schema") != null }
            if (r.changed || firstBuildDone) {
                reloadLayout("sync:$reason")
                if (reason != "startup") tick.value += 1
                if (foldersLoaded) reloadFolders()
            }
            if (reason == "startup") syncLocalExtrasIfNeeded()
        }
    }

    /** 授权完成（或从设置页回来）后调用：之前因无权限跳过的同步补跑一次 */
    fun onPermissionGranted() {
        if (syncSkippedNoPermission) requestSync("permission")
    }

    /** 从索引重算版面（直方图，几毫秒）并让当前分页源失效 */
    private suspend fun reloadLayout(reason: String) {
        val t0 = SystemClock.elapsedRealtime()
        val filter = _timelineFilter.value
        val (layout, audioN) = withContext(Dispatchers.IO) {
            TimelineLayout.from(index, filter) to index.count(TimelineFilter.AUDIO)
        }
        _timelineState.value = TimelineState.Ready(layout, filter)
        _audioCount.value = audioN
        currentSource?.invalidate()
        synchronized(folderSources) { folderSources.toList() }.forEach { it.invalidate() }
        synchronized(audioSources) { audioSources.toList() }.forEach { it.invalidate() }
        AppLog.i(
            "[Index] layout reason=$reason filter=$filter total=${layout.total} audio=$audioN days=${layout.days.size} " +
                "took=${SystemClock.elapsedRealtime() - t0}ms"
        )
    }

    /** 只有内容（收藏）变、条数不变时：版面不用重算，直接 invalidate */
    private fun invalidateTimeline() {
        currentSource?.invalidate()
    }

    init {
        // 冷启动：先从本地索引读版面（总数、按天直方图、年份刻度），不等任何 MediaStore 查询
        viewModelScope.launch {
            val t0 = SystemClock.elapsedRealtime()
            var dbMs = 0L
            // 读库在 Application.onCreate 就已经在 IO 线程开始了（AppContainer.earlyLayout），
            // 这里只等结果：首个重组前版面多半已经到了，首页不再先按 Loading 画一遍空白
            val early = container.earlyLayout.await()
            val layout = early.layout
            dbMs = early.dbMs
            val sinceStart = SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime()
            if (layout != null) {
                val activeFilter = _timelineFilter.value
                val finalLayout = if (activeFilter == TimelineFilter.ALL) layout
                else withContext(Dispatchers.IO) { TimelineLayout.from(index, activeFilter) }
                _timelineState.value = TimelineState.Ready(finalLayout, activeFilter)
                // 直接从已加载的 days 数组 O(1) 算范围，避免冷启动多扫一遍全表与 Paging 首屏抢 SQLite
                val range = if (finalLayout.days.isEmpty()) "空" else {
                    fun dayYm(day: Long): String {
                        if (day == Long.MIN_VALUE) return "未知"
                        val d = java.time.LocalDate.ofEpochDay(day)
                        return "%04d-%02d".format(d.year, d.monthValue)
                    }
                    "${dayYm(finalLayout.days.last())}..${dayYm(finalLayout.days.first())}"
                }
                AppLog.i(
                    "[Index] cold layout from DB total=${finalLayout.total} range=$range days=${finalLayout.days.size} " +
                        "db=${dbMs}ms took=${SystemClock.elapsedRealtime() - t0}ms（含等主线程空闲） (进程启动后 +${sinceStart}ms，尚未查询 MediaStore)"
                )
            } else {
                _timelineState.value = TimelineState.NoIndex
                AppLog.i("[Index] 本地索引为空（首次启动），先用 MediaStore 分页兜底，后台全量建立索引")
            }
        }
        viewModelScope.launch {
            repo.hiddenUris = albumsStore.hiddenUris()
            repo.localFavorites = albumsStore.localFavorites()
            AppLog.i("[App] 隐藏项 ${repo.hiddenUris.size} 条，本地收藏 ${repo.localFavorites.size} 条")
            // 等 DataStore 的第一次真实值：同步排除文件夹与「时间轴显示音频」开关
            val firstPrefs = runCatching { settingsStore.flow.first() }.getOrNull()
            if (firstPrefs != null) {
                repo.excludedPrefixes = FullScanner.expandExcludedPrefixes(firstPrefs.excludedFolders)
                val wantFilter = if (firstPrefs.showAudioInTimeline) TimelineFilter.ALL else TimelineFilter.VISUAL
                if (_timelineFilter.value != wantFilter) {
                    _timelineFilter.value = wantFilter
                    if (_timelineState.value is TimelineState.Ready) {
                        reloadLayout("prefs-init:showAudio=${firstPrefs.showAudioInTimeline}")
                    }
                }
            }
            // 先把首屏放出去，相簿列表晚一步加载：它不影响时间流，没必要挡在前面。
            ready.value = true
            AppLog.i("[App] 数据就绪，开始分页加载（排除目录 ${repo.excludedPrefixes.size} 前缀）")
            if (repo.excludedPrefixes.isNotEmpty() && _timelineState.value is TimelineState.Ready) {
                mediaSync.applyExcluded()
                reloadLayout("startup-excluded")
            }
            // 索引同步在后台跑：有索引时界面已经按索引画出来了，这里只补差量
            requestSync("startup")
            viewModelScope.launch {
                if (_timelineState.value is TimelineState.Ready) {
                    kotlinx.coroutines.withTimeoutOrNull(2000) { firstContentFrame.await() }
                    _audioCount.value = withContext(Dispatchers.IO) { index.count(TimelineFilter.AUDIO) }
                }
                reloadAlbums()
                AppLog.i("[App] 本地索引 ${localIndex.count()} 条，所有文件访问=${FullScanner.hasAllFilesAccess()}")
            }
        }
        viewModelScope.launch {
            settingsStore.flow.collect { p ->
                val wantFilter = if (p.showAudioInTimeline) TimelineFilter.ALL else TimelineFilter.VISUAL
                if (_timelineFilter.value != wantFilter) {
                    _timelineFilter.value = wantFilter
                    if (_timelineState.value is TimelineState.Ready) {
                        reloadLayout("prefs:showAudio=${p.showAudioInTimeline}")
                    }
                }
            }
        }
        container.appContext.contentResolver.registerContentObserver(
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
            true,
            observer
        )
        runCatching {
            ContextCompat.registerReceiver(
                container.appContext,
                powerSaveReceiver,
                IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            AppLog.i("[PowerSave] init isPowerSave=${_powerSaveMode.value}")
        }
    }

    override fun onCleared() {
        runCatching { container.appContext.unregisterReceiver(powerSaveReceiver) }
        container.appContext.contentResolver.unregisterContentObserver(observer)
        hiddenVault.lock()
        super.onCleared()
    }

    // ---------------- 刷新 ----------------

    fun refresh() {
        tick.value += 1
        requestSync("refresh")
        AppLog.i("[App] 列表已刷新")
    }

    suspend fun reloadAlbums() {
        val raw = albumsStore.listAlbums()
        val allNestedRefs = albumsStore.allNested()
        val nestedByParent = allNestedRefs.groupBy { it.parentAlbumId }
        val albumEdges = HashMap<Long, MutableSet<Long>>()
        val folderEdges = HashMap<Long, MutableSet<Long>>()
        for (ref in allNestedRefs) {
            when (ref.targetType) {
                NestedLibraryType.ALBUM -> albumEdges.getOrPut(ref.parentAlbumId) { LinkedHashSet() }.add(ref.targetId)
                NestedLibraryType.FOLDER -> folderEdges.getOrPut(ref.parentAlbumId) { LinkedHashSet() }.add(ref.targetId)
            }
        }
        _albumNestEdges.value = albumEdges

        val hasExcluded = repo.excludedPrefixes.isNotEmpty()
        val hasAnyNestedFolders = folderEdges.isNotEmpty()
        val folderSnapshot = if (hasAnyNestedFolders) {
            val cur = _folders.value
            if (cur.isNotEmpty()) cur
            else {
                val fromIdx = _timelineState.value is TimelineState.Ready
                if (fromIdx) withContext(Dispatchers.IO) { runCatching { index.folders() }.getOrNull() } ?: repo.loadFolders()
                else repo.loadFolders()
            }
        } else _folders.value
        val folderMap = folderSnapshot.associateBy { it.bucketId }

        val enriched = withContext(Dispatchers.IO) {
            // 第一轮：计算每个组合的直属可见项（key 集合与封面）
            data class DirectInfo(
                val album: Album,
                val visibleKeys: Set<String>?,
                val coverUri: String?,
                val coverIsAudio: Boolean
            )
            val directMap = HashMap<Long, DirectInfo>(raw.size)
            val needsKeysForAlbums = HashSet<Long>()
            for (album in raw) {
                val hasNest = nestedByParent[album.id]?.isNotEmpty() == true
                if (hasNest) {
                    val reach = AlbumNestingGraph.collectReachable(listOf(album.id), albumEdges, folderEdges)
                    needsKeysForAlbums.addAll(reach.albumIds)
                }
            }

            for (album in raw) {
                val needKeys = hasExcluded || album.id in needsKeysForAlbums
                if (needKeys) {
                    val visible = resolveDirectAlbumItemsSync(album.id)
                    val chosenCover = visible.firstOrNull { it.uri.toString() == album.coverUri } ?: visible.firstOrNull()
                    directMap[album.id] = DirectInfo(
                        album = album,
                        visibleKeys = visible.mapTo(LinkedHashSet()) { it.key },
                        coverUri = chosenCover?.uri?.toString(),
                        coverIsAudio = chosenCover?.isAudio == true
                    )
                } else {
                    val uriStr = album.coverUri
                    val isAudio = if (uriStr.isNullOrBlank()) false else isAudioCoverUri(uriStr)
                    directMap[album.id] = DirectInfo(
                        album = album,
                        visibleKeys = null,
                        coverUri = uriStr,
                        coverIsAudio = isAudio
                    )
                }
            }

            // 缓存涉及到的文件夹内部条目 key，用于精确递归去重统计
            val folderKeysCache = HashMap<Long, Set<String>>()
            if (hasAnyNestedFolders) {
                val neededBuckets = folderEdges.values.flatten().toSet()
                for (bid in neededBuckets) {
                    val items = folderAllSync(bid)
                    folderKeysCache[bid] = items.mapTo(LinkedHashSet()) { it.key }
                }
            }

            // 第二轮：递归汇总每个组合的总数量（直属 + 嵌套组合 + 嵌套文件夹去重）与兜底封面
            raw.map { album ->
                val direct = directMap[album.id]!!
                val directNested = nestedByParent[album.id].orEmpty()
                if (directNested.isEmpty()) {
                    val cnt = direct.visibleKeys?.size ?: album.count
                    album.copy(
                        count = cnt,
                        coverUri = direct.coverUri,
                        coverIsAudio = direct.coverIsAudio,
                        nestedCount = 0
                    )
                } else {
                    val reach = AlbumNestingGraph.collectReachable(listOf(album.id), albumEdges, folderEdges)
                    val mergedKeys = LinkedHashSet<String>()
                    for (aid in reach.albumIds) {
                        directMap[aid]?.visibleKeys?.let { mergedKeys.addAll(it) }
                    }
                    for (bid in reach.folderBucketIds) {
                        folderKeysCache[bid]?.let { mergedKeys.addAll(it) }
                    }
                    var coverUri = direct.coverUri
                    var coverIsAudio = direct.coverIsAudio
                    if (coverUri.isNullOrBlank()) {
                        // 无直属封面时，按可达子组合 / 嵌套文件夹顺序兜底封面
                        for (aid in reach.albumIds) {
                            if (aid == album.id) continue
                            val sub = directMap[aid]
                            if (!sub?.coverUri.isNullOrBlank()) {
                                coverUri = sub!!.coverUri
                                coverIsAudio = sub.coverIsAudio
                                break
                            }
                        }
                    }
                    if (coverUri.isNullOrBlank()) {
                        for (bid in reach.folderBucketIds) {
                            val fCover = folderMap[bid]?.cover
                            if (fCover != null) {
                                coverUri = fCover.thumbUri.toString()
                                coverIsAudio = fCover.isAudio
                                break
                            }
                        }
                    }
                    album.copy(
                        count = mergedKeys.size,
                        coverUri = coverUri,
                        coverIsAudio = coverIsAudio,
                        nestedCount = directNested.size
                    )
                }
            }
        }

        // 解析每个组合的直接嵌套子库卡片（供详情页最上方单行展示）
        val enrichedById = enriched.associateBy { it.id }
        val resolvedNested = HashMap<Long, List<ResolvedNestedLibrary>>(nestedByParent.size)
        for ((parentId, refs) in nestedByParent) {
            val cards = refs.mapNotNull { ref ->
                when (ref.targetType) {
                    NestedLibraryType.ALBUM -> {
                        val sub = enrichedById[ref.targetId] ?: return@mapNotNull null
                        ResolvedNestedLibrary(
                            ref = ref,
                            name = sub.name,
                            count = sub.count,
                            coverUri = sub.coverUri,
                            coverIsAudio = sub.coverIsAudio
                        )
                    }
                    NestedLibraryType.FOLDER -> {
                        val f = folderMap[ref.targetId]
                        ResolvedNestedLibrary(
                            ref = ref,
                            name = f?.name ?: ref.targetName.ifBlank { "Folder" },
                            count = f?.count ?: 0,
                            coverUri = if (f?.cover?.isAudio == true) null else f?.cover?.thumbUri?.toString(),
                            coverIsAudio = f?.cover?.isAudio == true
                        )
                    }
                }
            }
            if (cards.isNotEmpty()) resolvedNested[parentId] = cards
        }
        _nestedLibraries.value = resolvedNested
        _albums.value = enriched
        AppLog.i("[Album] 媒体库列表：${enriched.size} 个，含嵌套关系 ${allNestedRefs.size} 条")
    }

    private suspend fun resolveDirectAlbumItemsSync(albumId: Long): List<MediaItem> {
        val refs = albumsStore.albumRefs(albumId)
        if (refs.isEmpty()) return emptyList()
        val (localRefs, storeRefs) = refs.partition { it.first == TimelineIndexStore.LOCAL_VOLUME }
        val idxMap = index.itemsByRefs(refs, repo.localFavorites)
        val missingStore = storeRefs.filter { "${it.first}:${it.second}" !in idxMap }
        val storeMap = if (missingStore.isEmpty()) emptyMap() else repo.itemsByRefs(missingStore).associateBy { it.key }
        val localMap = if (localRefs.any { "${it.first}:${it.second}" !in idxMap }) {
            val want = localRefs.map { it.second }.toSet()
            val m = HashMap<String, MediaItem>(want.size)
            localIndex.forEachEntry { e ->
                if (FullScanner.idOf(e.path) in want) {
                    val item = FullScanner.toMediaItem(container.appContext, e)
                    m[item.key] = item
                }
            }
            m
        } else emptyMap()
        return refs.mapNotNull { (v, id) ->
            val k = "$v:$id"
            idxMap[k] ?: storeMap[k] ?: localMap[k]
        }.filterNot { it.uri.toString() in repo.hiddenUris || repo.isExcluded(it) }
    }

    private suspend fun folderAllSync(bucketId: Long): List<MediaItem> {
        return if (_timelineState.value is TimelineState.Ready) {
            index.folderAll(bucketId, repo.localFavorites)
        } else {
            repo.allItems().filter {
                it.bucketId == bucketId && it.uri.toString() !in repo.hiddenUris && !repo.isExcluded(it)
            }
        }
    }

    private suspend fun isAudioCoverUri(uriStr: String): Boolean {
        val lower = uriStr.lowercase()
        if (lower.contains("/audio/") ||
            lower.endsWith(".mp3") || lower.endsWith(".wav") || lower.endsWith(".flac") ||
            lower.endsWith(".ogg") || lower.endsWith(".oga") || lower.endsWith(".opus") ||
            lower.endsWith(".m4a") || lower.endsWith(".aac") || lower.endsWith(".amr") ||
            lower.endsWith(".wma") || lower.endsWith(".ape")
        ) return true
        index.itemByUri(uriStr, emptySet())?.let { return it.isAudio }
        val parsed = runCatching { Uri.parse(uriStr) }.getOrNull() ?: return false
        return runCatching { repo.itemOf(parsed)?.isAudio == true }.getOrDefault(false)
    }

    @Volatile
    private var foldersLoaded = false
    private var foldersJob: Job? = null

    /**
     * 惰性加载文件夹聚合：只在真正需要展示时算一次，之后复用；索引同步有变化时重算。
     * 有索引时直接 GROUP BY bucket_id（几十毫秒），不再把整个 MediaStore 流一遍。
     */
    fun ensureFoldersLoaded(force: Boolean = false) {
        if (foldersLoaded && !force) return
        if (foldersJob?.isActive == true) return
        foldersJob = viewModelScope.launch { reloadFolders() }
    }

    suspend fun reloadFolders() {
        val t0 = SystemClock.elapsedRealtime()
        val fromIndex = _timelineState.value is TimelineState.Ready
        _folders.value = if (fromIndex) {
            withContext(Dispatchers.IO) { runCatching { index.folders() }.getOrNull() } ?: repo.loadFolders()
        } else {
            repo.loadFolders()
        }
        foldersLoaded = true
        AppLog.i("[Folder] 文件夹 ${_folders.value.size} 个，来源=${if (fromIndex) "索引" else "MediaStore"} took=${SystemClock.elapsedRealtime() - t0}ms")
        if (_nestedLibraries.value.isNotEmpty() || _albums.value.any { it.nestedCount > 0 }) {
            reloadAlbums()
        }
    }

    // ---------------- 时间流索引的读取（全选 / 查看器按位置翻页） ----------------

    /** 时间流全部可见项（全选用）；索引未建好时退回已加载快照 */
    suspend fun timelineAll(): List<MediaItem> {
        if (_timelineState.value !is TimelineState.Ready) return lastTimelineSnapshot
        return withContext(Dispatchers.IO) { index.all(repo.localFavorites, _timelineFilter.value) }
    }

    /** 音频分栏全部可见项（全选用） */
    suspend fun audioAll(): List<MediaItem> = withContext(Dispatchers.IO) {
        if (_timelineState.value is TimelineState.Ready) {
            index.all(repo.localFavorites, TimelineFilter.AUDIO)
        } else {
            repo.allItems().filter { it.isAudio && it.uri.toString() !in repo.hiddenUris && !repo.isExcluded(it) }
        }
    }

    /** 时间流 [from, from+count) 一段（查看器左右翻页用） */
    suspend fun timelineWindow(from: Int, count: Int): List<MediaItem> =
        withContext(Dispatchers.IO) { index.page(from.coerceAtLeast(0), count, repo.localFavorites, _timelineFilter.value) }

    /** 某条在时间流里的当前位置（索引可能在打开查看器前后变过，用它校准） */
    suspend fun timelinePositionOf(item: MediaItem): Int? =
        withContext(Dispatchers.IO) { index.positionOf(item.volume, item.id, _timelineFilter.value) }

    /** 按 key ("volume:id") 查时间轴当前绝对位置（R4-6 跨页范围多选用） */
    suspend fun timelinePositionOfKey(key: String): Int? = withContext(Dispatchers.IO) {
        val sep = key.lastIndexOf(':')
        if (sep <= 0) return@withContext null
        val vol = key.substring(0, sep)
        val id = key.substring(sep + 1).toLongOrNull() ?: return@withContext null
        index.positionOf(vol, id, _timelineFilter.value)
    }

    /** 时间轴闭区间 [startPos, endPos] 全部可见项（R4-6 跨未加载页范围多选） */
    suspend fun timelineRange(startPos: Int, endPos: Int): List<MediaItem> = withContext(Dispatchers.IO) {
        index.rangeItems(startPos, endPos, repo.localFavorites, _timelineFilter.value)
    }

    /** 文件夹内某条 key ("volume:id") 的绝对位置（R4-6） */
    suspend fun folderPositionOfKey(bucketId: Long, key: String): Int? = withContext(Dispatchers.IO) {
        if (_timelineState.value !is TimelineState.Ready) return@withContext null
        val sep = key.lastIndexOf(':')
        if (sep <= 0) return@withContext null
        val vol = key.substring(0, sep)
        val id = key.substring(sep + 1).toLongOrNull() ?: return@withContext null
        index.folderPositionOf(bucketId, vol, id)
    }

    /** 文件夹闭区间 [startPos, endPos] 全部可见项（R4-6） */
    suspend fun folderRange(bucketId: Long, startPos: Int, endPos: Int): List<MediaItem> = withContext(Dispatchers.IO) {
        index.folderRangeItems(bucketId, startPos, endPos, repo.localFavorites)
    }

    /** 文件夹内全部可见项（全选、媒体库多选批量操作用） */
    suspend fun folderAll(bucketId: Long): List<MediaItem> = withContext(Dispatchers.IO) {
        folderAllSync(bucketId)
    }

    /** 递归收集所选「我的组合」（含全部嵌套子组合与嵌套文件夹）及所选「文件夹」中的全部可见媒体（按 key 去重） */
    suspend fun collectSelectedLibrariesMedia(
        albumIds: Collection<Long>,
        folderBucketIds: Collection<Long>
    ): List<MediaItem> = withContext(Dispatchers.IO) {
        val (albumEdges, folderEdges) = albumsStore.albumNestedEdges()
        val reachable = AlbumNestingGraph.collectReachable(albumIds, albumEdges, folderEdges)
        val allBuckets = LinkedHashSet<Long>(folderBucketIds).apply { addAll(reachable.folderBucketIds) }
        val sources = ArrayList<List<MediaItem>>(reachable.albumIds.size + allBuckets.size)
        for (aid in reachable.albumIds) {
            sources += resolveDirectAlbumItemsSync(aid)
        }
        for (bid in allBuckets) {
            sources += folderAllSync(bid)
        }
        AlbumNestingGraph.mergeUniqueByKey(sources) { it.key }
    }

    /** 过滤出可作为 [selectedAlbumIds] 合法父组合的目标列表（排除自身及所有会产生循环嵌套的后代组合） */
    fun eligibleParentAlbums(selectedAlbumIds: Set<Long>): List<Album> {
        val cur = _albums.value
        if (selectedAlbumIds.isEmpty()) return cur
        val eligibleIds = AlbumNestingGraph.eligibleParentAlbums(
            selectedAlbumIds = selectedAlbumIds,
            allAlbumIds = cur.map { it.id },
            albumEdges = _albumNestEdges.value
        )
        return cur.filter { it.id in eligibleIds }
    }

    suspend fun timelineCount(): Int = withContext(Dispatchers.IO) { index.count(_timelineFilter.value) }

    /** 全盘扫描补充项写进索引（volume=local），与 MediaStore 行统一排序 */
    private suspend fun syncLocalExtras(entries: List<com.agallary.data.LocalEntry>?) {
        // dateModified 用文件修改时间（秒）：缩略图缓存 key 带它，文件改了才会换 key
        val items = entries?.map { e -> FullScanner.toMediaItem(container.appContext, e).copy(dateModified = e.mtime / 1000) }
            ?: emptyList()
        mediaSync.replaceLocal(items)
        reloadLayout("local-extras")
    }

    private suspend fun syncLocalExtrasIfNeeded() {
        val want = localIndex.count()
        val have = withContext(Dispatchers.IO) { index.countVolume(TimelineIndexStore.LOCAL_VOLUME) }
        // 补充项的 id / FileProvider 地址的生成规则变过（v2：路径的 SHA-1 取 63 位、/storage 根）：
        // 条数没变也要按新规则重写一遍，否则索引里还是旧 id/旧 Uri
        val keyVer = withContext(Dispatchers.IO) { index.meta(LOCAL_KEY_META) }
        if (want != have || (want > 0 && keyVer != LOCAL_KEY_VERSION)) {
            syncLocalExtras(if (want > 0) localIndex.all() else null)
            withContext(Dispatchers.IO) { index.write { setMeta(LOCAL_KEY_META, LOCAL_KEY_VERSION) } }
        }
    }

    // ---------------- 分页入口 ----------------

    // 下面这几个工厂返回**不带缓存**的流：由页面用自己的 rememberCoroutineScope 做 cachedIn
    // （见 ui/PagingFlows.kt）。以前在这里 cachedIn(viewModelScope)：每进一次文件夹/相簿/每个搜索词
    // 都在全局 ViewModel 里留下一条永远活着的共享流和它最后一页数据，tick 每变一次还要各自重建 Pager。

    /**
     * 文件夹详情：索引就绪时直接从本地索引分页（bucket_id + t 有复合索引，几毫秒一页），
     * 不再让 MediaProvider 对 CASE 表达式排序做全表扫描（实测 75–244ms 一页）；
     * 索引没建好（首次安装）才退回 MediaStore keyset 分页。
     */
    fun folderFlow(bucketId: Long): Flow<PagingData<MediaItem>> = ready.filter { it }.flatMapLatest {
        tick.flatMapLatest {
            if (_timelineState.value is TimelineState.Ready) {
                Pager(pageConfig) {
                    com.agallary.data.IndexedFolderPagingSource(index, bucketId) { repo.localFavorites }
                        .also { folderSources.add(it) }
                }.flow
            } else {
                Pager(pageConfig) { repo.folderPager(bucketId) }.flow
            }
        }
    }

    /** 当前活着的文件夹分页源：索引变化（reloadLayout）时让它们失效，原位重载 */
    private val folderSources = java.util.Collections.newSetFromMap(
        java.util.WeakHashMap<com.agallary.data.IndexedFolderPagingSource, Boolean>()
    )

    fun albumFlow(albumId: Long): Flow<PagingData<MediaItem>> = ready.filter { it }.flatMapLatest {
        tick.flatMapLatest {
            Pager(pageConfig) {
                repo.albumPager(albumId) { localRefs ->
                    withContext(Dispatchers.IO) {
                        val fromIdx = index.itemsByRefs(localRefs, repo.localFavorites)
                        if (fromIdx.size == localRefs.size) fromIdx
                        else {
                            val map = HashMap(fromIdx)
                            val want = localRefs.map { it.second }.toSet()
                            localIndex.forEachEntry { e ->
                                if (FullScanner.idOf(e.path) in want) {
                                    val item = FullScanner.toMediaItem(container.appContext, e)
                                    map.putIfAbsent(item.key, item)
                                }
                            }
                            map
                        }
                    }
                }
            }.flow
        }
    }

    fun searchFlow(filter: SearchFilter): Flow<PagingData<MediaItem>> =
        ready.filter { it }.flatMapLatest {
            combine(tick, aiChangeFlow) { t, v -> t to v }.flatMapLatest {
                val aiResolver: (String) -> Set<String> =
                    if (com.agallary.BuildConfig.ENABLE_AI && com.agallary.ai.AiEngine.isAvailable) {
                        { token -> com.agallary.ai.AiEngine.searchUrisByTagQuery(container.appContext, token) }
                    } else {
                        { emptySet() }
                    }
                if (_timelineState.value is TimelineState.Ready) {
                    Pager(pageConfig) {
                        com.agallary.data.IndexedSearchPagingSource(
                            index = index,
                            filter = filter,
                            aiTagUriResolver = aiResolver
                        ) { repo.localFavorites }
                    }.flow
                } else if (filter.query.isNotBlank()) {
                    Pager(pageConfig) {
                        object : androidx.paging.PagingSource<Int, MediaItem>() {
                            @Volatile
                            private var cached: List<MediaItem>? = null

                            override suspend fun load(params: LoadParams<Int>): LoadResult<Int, MediaItem> =
                                withContext(Dispatchers.IO) {
                                    try {
                                        val all = cached ?: run {
                                            val parsed = com.agallary.data.SearchQueryParser.parse(
                                                query = filter.query,
                                                aiTagUriResolver = aiResolver
                                            )
                                            val hidden = repo.hiddenUris
                                            repo.allItems().filter { item ->
                                                item.uri.toString() !in hidden &&
                                                    !repo.isExcluded(item) &&
                                                    (filter.kind == null || item.kind == filter.kind) &&
                                                    (filter.fromDate == null || item.timelineTime >= filter.fromDate) &&
                                                    (filter.toDate == null || item.timelineTime <= filter.toDate) &&
                                                    com.agallary.data.SearchMatcher.matches(
                                                        com.agallary.data.SearchCandidate(
                                                            uriString = item.uri.toString(),
                                                            name = item.name,
                                                            mime = item.mime,
                                                            bucketName = item.bucketName,
                                                            relativePath = item.relativePath,
                                                            timelineTime = item.timelineTime
                                                        ),
                                                        parsed
                                                    )
                                            }.also { cached = it }
                                        }
                                        val offset = (params.key ?: 0).coerceIn(0, all.size)
                                        val end = (offset + params.loadSize).coerceAtMost(all.size)
                                        val data = if (offset < end) all.subList(offset, end) else emptyList()
                                        LoadResult.Page(
                                            data = data,
                                            prevKey = if (offset > 0) (offset - params.loadSize).coerceAtLeast(0) else null,
                                            nextKey = if (end < all.size && data.isNotEmpty()) end else null
                                        )
                                    } catch (t: Throwable) {
                                        LoadResult.Error(t)
                                    }
                                }

                            override fun getRefreshKey(state: androidx.paging.PagingState<Int, MediaItem>): Int? =
                                state.anchorPosition?.let { (it - state.config.initialLoadSize / 2).coerceAtLeast(0) }
                        }
                    }.flow
                } else {
                    Pager(pageConfig) { repo.searchPager(filter) }.flow
                }
            }
        }

    // ---------------- 全盘扫描 ----------------

    fun markScanNeedsPermission() {
        _scan.value = _scan.value.copy(needsPermission = true)
    }

    fun startFullScan() {
        if (!FullScanner.hasAllFilesAccess()) {
            _scan.value = ScanState(needsPermission = true)
            AppLog.w("[Scan] 跳过全盘扫描：缺少「所有文件访问」权限")
            return
        }
        if (scanJob?.isActive == true) return
        scanJob = viewModelScope.launch {
            _scan.value = ScanState(running = true)
            // 直接读 DataStore 最新值，避免刚 add/removeExcludedFolder 后 stateIn 还没回流到 prefs.value
            val excluded = runCatching { settingsStore.flow.first().excludedFolders }
                .getOrDefault(prefs.value.excludedFolders)
            AppLog.i("[Scan] 开始扫描 excluded=${excluded.size}")
            var lastScanned = 0
            val entries = try {
                FullScanner.scan(container.appContext, excludedDirs = excluded) { scanned, found ->
                    lastScanned = scanned
                    _scan.value = ScanState(running = true, scanned = scanned, found = found)
                }
            } catch (c: kotlinx.coroutines.CancellationException) {
                AppLog.i("[Scan] 已取消")
                throw c
            } catch (t: Throwable) {
                _scan.value = ScanState(error = t.message ?: "扫描失败")
                AppLog.e("[Scan] 失败：${t.message}")
                return@launch
            }
            localIndex.replaceAll(entries)
            mergedAt = 0L
            val checked = lastScanned.coerceAtLeast(entries.size)
            _scan.value = ScanState(done = true, found = entries.size, scanned = checked)
            syncLocalExtras(entries)
            tick.value += 1
            AppLog.i("[Scan] 索引完成，检查 $checked 项，补充 ${entries.size} 条（含音频 ${entries.count { it.kind == MediaKind.AUDIO }} 条）")
        }
    }

    /** 一键多核金字塔预生成全部照片和视频的全尺寸缩略图（R6-3 / 1.5.4 防查库竞态加固） */
    fun startThumbPrebuild() {
        if (_clearingThumbs.value || prebuildPrepJob?.isActive == true || thumbPrebuilder.state.value.running) return
        val gen = prebuildGeneration.incrementAndGet()
        // 启动前清零上次残留的 finished/cancelled 状态，避免弹窗闪现旧进度
        thumbPrebuilder.reset()
        prebuildPrepJob = viewModelScope.launch {
            try {
                val allVisual = withContext(Dispatchers.IO) {
                    if (_timelineState.value is TimelineState.Ready) {
                        index.all(repo.localFavorites, TimelineFilter.VISUAL)
                    } else {
                        repo.allItems().filter {
                            !it.isAudio && it.uri.toString() !in repo.hiddenUris && !repo.isExcluded(it)
                        }
                    }
                }
                // 若在查库窗口期间已被用户取消，绝不启动预生成
                if (gen != prebuildGeneration.get()) return@launch
                thumbPrebuilder.start(viewModelScope, allVisual)
            } catch (c: kotlinx.coroutines.CancellationException) {
                AppLog.i("[ThumbPrebuild] 准备阶段已取消")
                throw c
            } catch (t: Throwable) {
                AppLog.e("[ThumbPrebuild] 读取媒体列表失败：${t.message}")
                if (gen == prebuildGeneration.get()) {
                    thumbPrebuilder.cancel()
                }
            } finally {
                if (gen == prebuildGeneration.get()) {
                    prebuildPrepJob = null
                }
            }
        }
    }

    fun cancelThumbPrebuild() {
        prebuildGeneration.incrementAndGet()
        prebuildPrepJob?.cancel()
        prebuildPrepJob = null
        thumbPrebuilder.cancel()
        AppLog.i("[ThumbPrebuild] 用户取消预生成（已终止准备协程并立即释放引擎）")
    }

    fun resetThumbPrebuild() {
        if (prebuildPrepJob?.isActive != true && !thumbPrebuilder.state.value.running) {
            thumbPrebuilder.reset()
        }
    }

    suspend fun thumbCacheSizeBytes(): Long = thumbPrebuilder.cacheSizeBytes()

    /** 统计缩略图本地磁盘缓存占用字节数与条目数（thumbs_v3 + thumbs_v2 + 遗留目录） */
    suspend fun thumbCacheStats(): com.agallary.util.ThumbCacheStats = withContext(Dispatchers.IO) {
        com.agallary.util.ThumbPyrStore.stats(getApplication())
    }

    /**
     * 安全清空本应用生成的全部缩略图缓存（绝不触碰原图、vault_tmp、DecodeCache、avif_tiles、索引库与系统缩略图）：
     * 1. Mutex 互斥 + NonCancellable（离开设置页也不会半途而废）；
     * 2. 先终止正在运行的缩略图预生成；
     * 3. IO 线程原子重命名并异步删除 `noBackupFilesDir/thumbs_v3` + 调用 Coil `diskCache.clear()` 安全清空 `thumbs_v2` + 清理遗留 `cacheDir` 目录；
     * 4. 主线程清空 Coil 内存缓存、重置 `Thumbnails` 内存状态并递增 `Thumbnails.cacheEpoch`，触发相册网格自动重建。
     */
    suspend fun clearAllThumbnails(): com.agallary.util.ThumbCacheStats = thumbClearMutex.withLock {
        withContext(NonCancellable) {
            _clearingThumbs.value = true
            val startedMs = SystemClock.elapsedRealtime()
            try {
                cancelThumbPrebuild()
                val app = getApplication<Application>()
                val freed = withContext(Dispatchers.IO) {
                    val before = com.agallary.util.ThumbPyrStore.stats(app)
                    com.agallary.util.ThumbPyrStore.clearAll(app)
                    runCatching { app.imageLoader.diskCache?.clear() }
                    before
                }
                withContext(Dispatchers.Main.immediate) {
                    runCatching { app.imageLoader.memoryCache?.clear() }
                    com.agallary.util.Thumbnails.resetInMemoryState()
                    thumbPrebuilder.reset()
                }
                val tookMs = (SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(1L)
                AppLog.i(
                    "[ThumbClear] freed=${freed.bytes / 1024 / 1024}MB (${freed.bytes}B) " +
                        "files=${freed.files} took=${tookMs}ms"
                )
                freed
            } finally {
                _clearingThumbs.value = false
            }
        }
    }

    /** 是否已生成可导出的缩略图预生成诊断日志（v1.5.8） */
    fun hasPrebuildDiagLog(): Boolean = thumbPrebuilder.hasDiagLog()

    /** 将缩略图诊断日志写入手机 Download/ 目录，返回写入的文件名（失败或无日志返回 null） */
    suspend fun savePrebuildDiagLogToDownloads(): String? = thumbPrebuilder.saveDiagLogToDownloads()

    /** 将缩略图诊断日志导出到 cacheDir/clip/ 并通过 FileProvider 生成可分享 Uri */
    suspend fun exportPrebuildDiagLogForShare(): Uri? {
        val file = thumbPrebuilder.exportDiagLogToCache() ?: return null
        val ctx = container.appContext
        return runCatching {
            androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
        }.onFailure {
            AppLog.e("[ThumbPrebuild] 生成日志分享 Uri 失败：${it.message}")
        }.getOrNull()
    }

    fun addExcludedFolder(path: String) {
        val clean = path.trim().trimEnd('/')
        if (clean.isEmpty()) return
        viewModelScope.launch {
            settingsStore.addExcludedFolder(clean)
            applyExcludedFoldersNow("add:$clean")
        }
    }

    fun removeExcludedFolder(path: String) {
        viewModelScope.launch {
            settingsStore.removeExcludedFolder(path)
            applyExcludedFoldersNow("remove:$path")
        }
    }

    /** 排除文件夹变化后立即对时间轴、媒体库（文件夹/自建/书签）、音频、搜索全部生效（第二轮需求 #3） */
    private suspend fun applyExcludedFoldersNow(reason: String) {
        val latest = runCatching { settingsStore.flow.first().excludedFolders }
            .getOrDefault(prefs.value.excludedFolders)
        repo.excludedPrefixes = FullScanner.expandExcludedPrefixes(latest)
        AppLog.i("[Exclude] 变更($reason)：目录=${latest.size} 展开前缀=${repo.excludedPrefixes.size}")
        if (_timelineState.value is TimelineState.Ready) {
            mediaSync.applyExcluded()
            reloadLayout("exclude:$reason")
        }
        tick.value += 1
        reloadAlbums()
        if (foldersLoaded) reloadFolders()
        if (FullScanner.hasAllFilesAccess() && (localIndex.count() > 0 || _scan.value.done)) {
            scanJob?.cancel()
            scanJob?.join()
            startFullScan()
        }
    }

    // ---------------- 书签 & 打开历史（需求 #4 / #9 / #12） ----------------

    suspend fun resolveBookmarkItems(list: List<com.agallary.model.Bookmark>): List<MediaItem> =
        withContext(Dispatchers.IO) {
            val hidden = repo.hiddenUris
            val out = ArrayList<MediaItem>(list.size)
            for (b in list) {
                if (b.uri.isBlank() || b.uri in hidden) continue
                val parsed = runCatching { Uri.parse(b.uri) }.getOrNull() ?: continue
                val item = index.itemByUri(b.uri, repo.localFavorites)
                    ?: runCatching { repo.itemOf(parsed) }.getOrNull()
                    ?: MediaItem(
                        uri = parsed,
                        id = FullScanner.idOf("bm:${b.uri}"),
                        volume = "bookmark",
                        name = b.displayName.ifBlank { parsed.lastPathSegment ?: "未命名" },
                        mime = when (b.kind) {
                            "VIDEO" -> "video/*"
                            "AUDIO" -> "audio/*"
                            else -> "image/*"
                        },
                        kind = runCatching { MediaKind.valueOf(b.kind) }.getOrDefault(MediaKind.IMAGE),
                        dateTaken = b.addedAt,
                        dateAdded = b.addedAt,
                        durationMs = b.durationMs,
                        sizeBytes = b.sizeBytes,
                        width = 0,
                        height = 0,
                        bucketId = 0L,
                        bucketName = "书签",
                        relativePath = "",
                        isFavorite = false
                    )
                if (!repo.isExcluded(item)) out += item
            }
            out
        }

    fun addBookmarks(items: List<MediaItem>, onDone: (Int) -> Unit = {}) {
        if (items.isEmpty()) return
        viewModelScope.launch {
            items.forEach { item ->
                bookmarkStore.put(
                    com.agallary.model.Bookmark(
                        uri = item.uri.toString(),
                        displayName = item.name,
                        kind = item.kind.name,
                        durationMs = item.durationMs,
                        sizeBytes = item.sizeBytes,
                        addedAt = System.currentTimeMillis()
                    )
                )
            }
            AppLog.i("[Bookmark] 批量加入书签 ${items.size} 项")
            onDone(items.size)
        }
    }

    fun removeBookmarks(uris: List<String>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            uris.forEach { bookmarkStore.remove(it) }
            AppLog.i("[Bookmark] 移除书签 ${uris.size} 项")
        }
    }

    fun clearBookmarks() {
        viewModelScope.launch {
            bookmarkStore.clear()
            AppLog.i("[Bookmark] 已清空书签")
        }
    }

    fun clearHistory() {
        viewModelScope.launch {
            historyStore.clear()
            AppLog.i("[History] 已清空打开历史")
        }
    }

    fun removeRecent(uri: String) {
        viewModelScope.launch { historyStore.remove(uri) }
    }

    suspend fun itemForRecent(recent: com.agallary.model.RecentItem): MediaItem {
        val uri = Uri.parse(recent.uri)
        withContext(Dispatchers.IO) { index.itemByUri(recent.uri, repo.localFavorites) }?.let { return it }
        return itemForUri(uri).let { base ->
            if (recent.displayName.isNotBlank() && (base.name == "外部文件" || base.name.isBlank())) {
                base.copy(name = recent.displayName, sizeBytes = if (base.sizeBytes > 0) base.sizeBytes else recent.sizeBytes)
            } else base
        }
    }

    /** 先计数再决定：只有小库才值得做内存合并 */
    private suspend fun shouldMergeInMemory(): Boolean {
        val store = repo.count()
        val local = localIndex.count()
        val merge = store + local <= 15000
        AppLog.i("[Scan] 规模判断：MediaStore $store + 本地 $local，内存合并=$merge")
        return merge
    }

    /** MediaStore + 本地索引合并（按时间倒序）；5 秒内复用，避免反复全量读 */
    private suspend fun mergedItems(): List<MediaItem> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (mergedCache.isNotEmpty() && now - mergedAt < 5000) return@withContext mergedCache
        val started = System.currentTimeMillis()
        val store = repo.allItems().filterNot { it.uri.toString() in repo.hiddenUris }
        val local = localIndex.all().map { FullScanner.toMediaItem(container.appContext, it) }
        // 几万条时"全量读 + 内存排序"本身就要几十秒，反而制造转圈。
        // 超过阈值就退回 MediaStore 分页，补充项单独在「扫描补充」里看。
        if (store.size + local.size > 15000) {
            AppLog.w("[Scan] 库过大（${store.size + local.size}），跳过内存合并，补充项请到「扫描补充」查看")
            mergedCache = store
            mergedAt = now
            return@withContext store
        }
        val merged = (store + local).sortedByDescending { it.timelineTime }
        mergedCache = merged
        mergedAt = now
        AppLog.i(
            "[Scan] 合并列表：MediaStore ${store.size} + 本地 ${local.size} = ${merged.size} 条，" +
                "耗时 ${System.currentTimeMillis() - started}ms"
        )
        merged
    }

    /** 扫描补充项（不在 MediaStore 里的文件），单独列表用 */
    suspend fun scanExtras(): List<MediaItem> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        localIndex.all()
            .map { FullScanner.toMediaItem(container.appContext, it) }
            .filterNot { repo.isExcluded(it) }
    }

    fun scanExtrasFlow(): Flow<PagingData<MediaItem>> = ready.filter { it }.flatMapLatest {
        tick.flatMapLatest {
            Pager(pageConfig) {
                object : androidx.paging.PagingSource<Int, MediaItem>() {
                    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, MediaItem> {
                        return try {
                            val offset = (params.key ?: 0).coerceAtLeast(0)
                            val page = localIndex.queryPage(offset, params.loadSize)
                                .map { FullScanner.toMediaItem(container.appContext, it) }
                                .filterNot { repo.isExcluded(it) }
                            LoadResult.Page(
                                data = page,
                                prevKey = if (offset == 0) null else (offset - params.loadSize).coerceAtLeast(0),
                                nextKey = if (page.size < params.loadSize) null else offset + page.size
                            )
                        } catch (t: Throwable) {
                            LoadResult.Error(t)
                        }
                    }

                    override fun getRefreshKey(state: androidx.paging.PagingState<Int, MediaItem>): Int? =
                        state.anchorPosition?.let { (it - state.config.initialLoadSize / 2).coerceAtLeast(0) }
                }
            }.flow
        }
    }

    // ---------------- 相簿操作 ----------------

    fun createAlbum(name: String, onDone: (Long) -> Unit = {}) {
        viewModelScope.launch {
            val id = albumsStore.createAlbum(name)
            reloadAlbums()
            onDone(id)
        }
    }

    fun renameAlbum(id: Long, name: String) {
        viewModelScope.launch {
            albumsStore.renameAlbum(id, name)
            reloadAlbums()
        }
    }

    fun deleteAlbum(id: Long) {
        viewModelScope.launch {
            albumsStore.deleteAlbum(id)
            reloadAlbums()
        }
    }

    /** 批量解散所选「我的组合」（仅解散组合及其内部媒体与嵌套媒体库关联，绝不删除原媒体文件） */
    fun dissolveAlbums(ids: Collection<Long>, onDone: (Int) -> Unit = {}) {
        viewModelScope.launch {
            val n = albumsStore.dissolveAlbums(ids)
            reloadAlbums()
            tick.value += 1
            onDone(n)
        }
    }

    /** 将选中的「我的组合」与「文件夹」以嵌套方式加入目标组合（自动检测并阻止循环嵌套） */
    fun nestLibrariesIntoAlbum(
        targetAlbumId: Long,
        childAlbums: List<Album>,
        childFolders: List<FolderEntry>,
        onDone: (added: Int, blockedCycles: Int) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            var added = 0
            var blocked = 0
            for (sub in childAlbums) {
                if (albumsStore.addNestedAlbum(targetAlbumId, sub.id, sub.name)) added++ else blocked++
            }
            for (folder in childFolders) {
                if (albumsStore.addNestedFolder(targetAlbumId, folder.bucketId, folder.name)) added++
            }
            reloadAlbums()
            tick.value += 1
            onDone(added, blocked)
        }
    }

    /** 从指定组合中移除一条嵌套子媒体库关联（不删除该子组合或文件夹内的任何文件） */
    fun removeNestedLibrary(
        parentAlbumId: Long,
        targetType: NestedLibraryType,
        targetId: Long,
        onDone: () -> Unit = {}
    ) {
        viewModelScope.launch {
            albumsStore.removeNested(parentAlbumId, targetType, targetId)
            reloadAlbums()
            tick.value += 1
            onDone()
        }
    }

    fun addToAlbum(albumId: Long, items: List<MediaItem>) {
        viewModelScope.launch {
            val added = albumsStore.addToAlbum(albumId, items)
            val album = albumsStore.listAlbums().firstOrNull { it.id == albumId }
            if (album != null && album.coverUri == null && items.isNotEmpty()) {
                albumsStore.setCover(albumId, items.first().uri.toString())
            }
            reloadAlbums()
            AppLog.i("[Album] 加入完成：albumId=$albumId 新增 $added 项")
        }
    }

    fun removeFromAlbum(albumId: Long, items: List<MediaItem>) {
        viewModelScope.launch {
            albumsStore.removeFromAlbum(albumId, items.map { it.uri.toString() })
            reloadAlbums()
            tick.value += 1
        }
    }

    fun setAlbumCover(albumId: Long, item: MediaItem) {
        viewModelScope.launch {
            albumsStore.setCover(albumId, item.uri.toString())
            reloadAlbums()
        }
    }

    // ---------------- 收藏 / 隐藏 ----------------

    /**
     * 收藏。API 30+ 只有本应用自己拍的（或有「所有文件访问」时）才能直接写 is_favorite；
     * 别的应用的照片 MediaProvider 会**静默忽略**这次写入（update 返回 0），
     * 以前不看返回值、照样把 fav=1 写进索引，界面就显示了一个 MediaStore 里并不存在的收藏，
     * 直到下次全量重建才消失。现在只把真正写成功的写进索引；写不了的交给 [onNeedsRequest]，
     * 由界面用 MediaStore.createFavoriteRequest 弹系统确认框，确认后再调 [applyFavoriteResult]。
     */
    fun toggleFavorite(
        items: List<MediaItem>,
        favorite: Boolean,
        onNeedsRequest: (List<MediaItem>) -> Unit = {},
        onDone: (Int) -> Unit = {}
    ) {
        viewModelScope.launch {
            val written = ArrayList<MediaItem>(items.size)
            val needRequest = ArrayList<MediaItem>()
            items.forEach { item ->
                val ok = runCatching { repo.setFavorite(item, favorite) }
                    .onFailure { AppLog.w("[Media] 收藏写入失败：${item.name} ${it.message}") }
                    .getOrDefault(false)
                if (ok) written += item else if (item.volume != TimelineIndexStore.LOCAL_VOLUME) needRequest += item
            }
            applyFavoriteResult(written, favorite)
            AppLog.i("[Media] 收藏 ${items.size} 项 -> $favorite：直接写入 ${written.size}，需系统确认 ${needRequest.size}")
            if (needRequest.isNotEmpty() && android.os.Build.VERSION.SDK_INT >= 30) onNeedsRequest(needRequest)
            else onDone(written.size)
        }
    }

    /** 收藏已真正落到 MediaStore（直接写成功，或系统确认框返回 OK）：同步到索引并刷新 */
    fun applyFavoriteResult(items: List<MediaItem>, favorite: Boolean) {
        if (items.isEmpty()) return
        viewModelScope.launch {
            // 索引里先改掉，时间流立刻显示；随后 MediaStore 的变更回调会走增量同步再核一遍
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                withContext(Dispatchers.IO) { index.write { items.forEach { setFavorite(it.volume, it.id, favorite) } } }
            }
            invalidateTimeline()
            tick.value += 1
        }
    }

    fun hideItems(items: List<MediaItem>) {
        viewModelScope.launch {
            albumsStore.hide(items)
            repo.hiddenUris = albumsStore.hiddenUris()
            applyHiddenToIndex()
            tick.value += 1
            reloadAlbums()  // 相簿数量/封面要排除隐藏项
            AppLog.i("[Hidden] 已隐藏 ${items.size} 项，当前共 ${repo.hiddenUris.size} 项")
        }
    }

    fun unhideItems(items: List<MediaItem>) {
        viewModelScope.launch {
            albumsStore.unhide(items.map { it.uri.toString() })
            repo.hiddenUris = albumsStore.hiddenUris()
            applyHiddenToIndex()
            tick.value += 1
            reloadAlbums()
        }
    }

    /**
     * 隐藏集合落到索引的 hidden 列（SQL 过滤，条数与位置才准），然后重算版面。
     * 走 MediaSync 的锁：与正在跑的同步串行，锁内再取 repo.hiddenUris，不会被同步的旧快照覆盖。
     */
    private suspend fun applyHiddenToIndex() {
        mediaSync.applyHidden()
        reloadLayout("hidden")
    }

    suspend fun hiddenItems(): List<MediaItem> {
        val uris = albumsStore.hiddenUris()
        if (uris.isEmpty()) return emptyList()
        val mediaUris = uris.filter { Uri.parse(it).authority == MediaStore.AUTHORITY }
        val store = runCatching { repo.itemsByRefs(repo.refsFromUris(mediaUris)) }
            .onFailure { AppLog.e("[Hidden] 读取失败：${it.message}") }
            .getOrDefault(emptyList())
        // 全盘扫描补充项（FileProvider Uri，没有数字 id）：按文件名反查本地扫描索引，避免全表读取
        val local = if (mediaUris.size < uris.size) {
            val nonMediaNames = uris.filterNot { Uri.parse(it).authority == MediaStore.AUTHORITY }
                .mapNotNull { Uri.parse(it).lastPathSegment }
            withContext(Dispatchers.IO) {
                if (nonMediaNames.isEmpty()) emptyList()
                else localIndex.queryByNames(nonMediaNames)
                    .map { FullScanner.toMediaItem(container.appContext, it) }
                    .filter { it.uri.toString() in uris }
            }
        } else emptyList()
        val items = store + local
        AppLog.i("[Hidden] 读取隐藏项 ${items.size}/${uris.size}")
        return items
    }

    // ---------------- 设置 ----------------

    fun setThemeMode(mode: Int) = viewModelScope.launch {
        settingsStore.setThemeMode(mode)
        AppLog.i("[Settings] theme_mode -> $mode")
    }
    fun setThemeStyle(style: com.agallary.data.ThemeStyle) = viewModelScope.launch {
        settingsStore.setThemeStyle(style)
        AppLog.i("[Settings] theme_style -> $style")
    }
    fun setReduceEffects(on: Boolean) = viewModelScope.launch {
        settingsStore.setReduceEffects(on)
        AppLog.i("[Settings] reduce_effects -> $on")
    }
    fun setGridColumns(n: Int) {
        val v = n.coerceIn(3, 12)
        AppLog.i("[Grid] 时间轴列数 -> $v")
        viewModelScope.launch { settingsStore.setGridColumns(v) }
    }
    fun setLibraryGridColumns(n: Int) {
        val v = n.coerceIn(2, 4)
        AppLog.i("[Grid] 媒体库外层列数 -> $v")
        viewModelScope.launch { settingsStore.setLibraryGridColumns(v) }
    }
    fun setFolderGridColumns(bucketId: Long, n: Int) {
        val v = n.coerceIn(3, 12)
        AppLog.i("[Grid] 文件夹($bucketId)列数 -> $v")
        viewModelScope.launch { settingsStore.setFolderGridColumns(bucketId, v) }
    }
    fun setAlbumGridColumns(albumId: Long, n: Int) {
        val v = n.coerceIn(3, 12)
        AppLog.i("[Grid] 组合($albumId)列数 -> $v")
        viewModelScope.launch { settingsStore.setAlbumGridColumns(albumId, v) }
    }
    fun setBookmarksGridColumns(n: Int) {
        val v = n.coerceIn(3, 12)
        AppLog.i("[Grid] 书签列数 -> $v")
        viewModelScope.launch { settingsStore.setBookmarksGridColumns(v) }
    }
    fun setSmartAlbumGridColumns(tagId: String, n: Int) {
        val v = n.coerceIn(3, 12)
        AppLog.i("[Grid] 影集($tagId)列数 -> $v")
        viewModelScope.launch { settingsStore.setSmartAlbumGridColumns(tagId, v) }
    }
    fun setSearchGridColumns(n: Int) {
        val v = n.coerceIn(3, 12)
        AppLog.i("[Grid] 搜索列数 -> $v")
        viewModelScope.launch { settingsStore.setSearchGridColumns(v) }
    }
    fun setLandscapeGridColumns(n: Int) {
        val v = n.coerceIn(6, 24)
        AppLog.i("[Grid] 横屏时间轴列数 -> $v")
        viewModelScope.launch { settingsStore.setLandscapeGridColumns(v) }
    }
    fun setLandscapeLibraryGridColumns(n: Int) {
        val v = n.coerceIn(4, 8)
        AppLog.i("[Grid] 横屏媒体库外层列数 -> $v")
        viewModelScope.launch { settingsStore.setLandscapeLibraryGridColumns(v) }
    }
    fun setLandscapeFolderGridColumns(bucketId: Long, n: Int) {
        val v = n.coerceIn(6, 24)
        AppLog.i("[Grid] 横屏文件夹($bucketId)列数 -> $v")
        viewModelScope.launch { settingsStore.setLandscapeFolderGridColumns(bucketId, v) }
    }
    fun setLandscapeAlbumGridColumns(albumId: Long, n: Int) {
        val v = n.coerceIn(6, 24)
        AppLog.i("[Grid] 横屏组合($albumId)列数 -> $v")
        viewModelScope.launch { settingsStore.setLandscapeAlbumGridColumns(albumId, v) }
    }
    fun setLandscapeBookmarksGridColumns(n: Int) {
        val v = n.coerceIn(6, 24)
        AppLog.i("[Grid] 横屏书签列数 -> $v")
        viewModelScope.launch { settingsStore.setLandscapeBookmarksGridColumns(v) }
    }
    fun setLandscapeSmartAlbumGridColumns(tagId: String, n: Int) {
        val v = n.coerceIn(6, 24)
        AppLog.i("[Grid] 横屏影集($tagId)列数 -> $v")
        viewModelScope.launch { settingsStore.setLandscapeSmartAlbumGridColumns(tagId, v) }
    }
    fun setLandscapeSearchGridColumns(n: Int) {
        val v = n.coerceIn(6, 24)
        AppLog.i("[Grid] 横屏搜索列数 -> $v")
        viewModelScope.launch { settingsStore.setLandscapeSearchGridColumns(v) }
    }
    fun setPowerSaveDisableHdr(on: Boolean) = viewModelScope.launch {
        settingsStore.setPowerSaveDisableHdr(on)
        AppLog.i("[PowerSave] setting disable_hdr -> $on (isPowerSave=${_powerSaveMode.value})")
    }
    fun setPowerSaveDisableGlass(on: Boolean) = viewModelScope.launch {
        settingsStore.setPowerSaveDisableGlass(on)
        AppLog.i("[PowerSave] setting disable_glass -> $on (isPowerSave=${_powerSaveMode.value})")
    }
    fun setShowVideos(on: Boolean) = viewModelScope.launch {
        settingsStore.setShowVideos(on)
        AppLog.i("[Settings] show_videos -> $on")
    }
    fun setShowAudioInTimeline(on: Boolean) = viewModelScope.launch {
        settingsStore.setShowAudioInTimeline(on)
        AppLog.i("[Settings] show_audio_in_timeline -> $on")
        setTimelineFilter(if (on) TimelineFilter.ALL else TimelineFilter.VISUAL)
    }
    fun setNewestFirst(on: Boolean) = viewModelScope.launch {
        settingsStore.setNewestFirst(on)
        AppLog.i("[Settings] newest_first -> $on")
    }
    fun setFolderViewList(isList: Boolean) = viewModelScope.launch {
        settingsStore.setFolderViewList(isList)
        AppLog.i("[Settings] folder_view_list -> $isList")
    }

    // ---------------- 隐藏媒体加密保险箱（需求 #13） ----------------

    suspend fun isVaultPinSet(): Boolean = hiddenVault.hasKeyFile() || settingsStore.hiddenPinHash() != null
    val isVaultUnlocked: Boolean get() = hiddenVault.isUnlocked

    suspend fun setupVaultPin(pin: String) {
        hiddenVault.setupPin(pin)
        settingsStore.setHiddenPinHash(hashPin(pin))
        settingsStore.setPinGuard(0, 0L)
        AppLog.i("[Vault] 首次设置 PIN 并已解锁")
    }

    /**
     * 隐藏媒体入口静默校验（R3-9 诱饵模式）：
     * 正确 PIN 解锁真实主密钥并返回 true；错误 PIN 不计数、不锁定、不解密任何真实数据，静默返回 false 供界面进入假隐藏媒体库。
     */
    suspend fun tryUnlockVaultSilent(pin: String): Boolean {
        val ok = if (hiddenVault.hasKeyFile()) {
            hiddenVault.unlock(pin)
        } else {
            val stored = settingsStore.hiddenPinHash()
            if (stored != null && hashPin(pin) == stored) {
                hiddenVault.setupPin(pin)
                true
            } else false
        }
        // 错误 PIN 进入诱饵模式时确保内存主密钥已清零（防止先前在时间轴隐藏时残留）
        if (!ok) hiddenVault.lock()
        return ok
    }

    suspend fun unlockVault(pin: String): PinCheck {
        val now = System.currentTimeMillis()
        val (fails, lockUntil) = settingsStore.pinGuard()
        if (lockUntil > now) return PinCheck.Locked(lockUntil)

        val ok = if (hiddenVault.hasKeyFile()) {
            hiddenVault.unlock(pin)
        } else {
            val stored = settingsStore.hiddenPinHash()
            if (stored != null && hashPin(pin) == stored) {
                // 兼容 1.4.0 升级：老版本仅有 PIN 哈希没有密钥文件，校验通过后补建主密钥文件
                hiddenVault.setupPin(pin)
                true
            } else false
        }
        if (ok) {
            if (fails != 0 || lockUntil != 0L) settingsStore.setPinGuard(0, 0L)
            return PinCheck.Ok
        }
        val n = fails + 1
        val until = if (n >= 5) now + (30_000L shl (n - 5).coerceAtMost(7)).coerceAtMost(3_600_000L) else 0L
        settingsStore.setPinGuard(n, until)
        AppLog.i("[Vault] PIN 错误 $n 次" + if (until > 0) "，锁定到 +${(until - now) / 1000}s" else "")
        return if (until > 0) PinCheck.Locked(until) else PinCheck.Wrong(n)
    }

    suspend fun changeVaultPin(newPin: String): Boolean {
        val ok = hiddenVault.changePinUnlocked(newPin)
        if (ok) {
            settingsStore.setHiddenPinHash(hashPin(newPin))
        }
        return ok
    }

    fun lockVault() = hiddenVault.lock()

    data class PreparedHide(
        val localVaultIds: List<String>,
        val localItems: List<MediaItem>,
        val mediaVaultIds: List<String>,
        val mediaItems: List<MediaItem>,
        val failed: Int
    )

    /** 第一阶段：把选中的媒体加密写入私有目录 filesDir/vault/，按来源分为本地文件与 MediaStore 项 */
    suspend fun prepareHideToVault(items: List<MediaItem>): PreparedHide {
        val localIds = mutableListOf<String>()
        val localList = mutableListOf<MediaItem>()
        val mediaIds = mutableListOf<String>()
        val mediaList = mutableListOf<MediaItem>()
        var failed = 0
        for (item in items) {
            if (item.volume == HiddenVault.VAULT_VOLUME) continue
            val entry = hiddenVault.encryptToVault(item)
            if (entry == null) {
                failed++
                continue
            }
            if (item.volume == TimelineIndexStore.LOCAL_VOLUME || item.uri.scheme == "file") {
                localIds += entry.vaultId
                localList += item
            } else if (item.uri.authority == MediaStore.AUTHORITY) {
                mediaIds += entry.vaultId
                mediaList += item
            } else {
                // 非 MediaStore 也非本地文件：无法删原文件，保留密文
                localIds += entry.vaultId
            }
        }
        return PreparedHide(localIds, localList, mediaIds, mediaList, failed)
    }

    /**
     * 第二阶段：删除本地补充文件原件；根据系统删除确认结果决定保留或回滚 MediaStore 项的密文。
     * 绝不出现「用户取消系统删除确认却多出一份加密副本」的情况。
     */
    suspend fun commitHideToVault(prepared: PreparedHide, mediaStoreDeleted: Boolean): Int {
        var committed = 0
        if (prepared.localItems.isNotEmpty()) {
            val deletedPaths = mutableListOf<String>()
            val rollbackLocal = mutableListOf<String>()
            prepared.localItems.forEachIndexed { i, item ->
                val ok = if (item.path.isNotBlank()) {
                    withContext(Dispatchers.IO) { runCatching { java.io.File(item.path).delete() }.getOrDefault(false) }
                } else false
                if (ok) {
                    deletedPaths += item.path
                    committed++
                } else {
                    rollbackLocal += prepared.localVaultIds[i]
                }
            }
            if (rollbackLocal.isNotEmpty()) hiddenVault.rollback(rollbackLocal)
            if (deletedPaths.isNotEmpty()) {
                localIndex.removeByPaths(deletedPaths)
                withContext(Dispatchers.IO) {
                    index.write {
                        prepared.localItems.forEach { if (it.path in deletedPaths) delete(it.volume, it.id) }
                    }
                }
            }
        }
        if (prepared.mediaItems.isNotEmpty()) {
            if (mediaStoreDeleted) {
                committed += prepared.mediaVaultIds.size
                withContext(Dispatchers.IO) {
                    index.write {
                        prepared.mediaItems.forEach { delete(it.volume, it.id) }
                    }
                }
            } else {
                hiddenVault.rollback(prepared.mediaVaultIds)
            }
        }
        if (committed > 0) {
            reloadLayout("vault-hide")
            tick.value += 1
            reloadAlbums()
            if (foldersLoaded) reloadFolders()
            requestSync("vault-hide")
        }
        AppLog.i("[Vault] 提交隐藏：committed=$committed mediaStoreDeleted=$mediaStoreDeleted")
        return committed
    }

    /** API 29 直接删除原文件并提交；删除失败的条目自动回滚密文 */
    suspend fun deleteAndCommitHideApi29(prepared: PreparedHide): Int {
        val okMedia = mutableListOf<MediaItem>()
        val rollbackMedia = mutableListOf<String>()
        prepared.mediaItems.forEachIndexed { i, item ->
            val n = repo.deletePermanently(listOf(item))
            if (n > 0) okMedia += item else rollbackMedia += prepared.mediaVaultIds[i]
        }
        if (rollbackMedia.isNotEmpty()) hiddenVault.rollback(rollbackMedia)
        val adjusted = prepared.copy(
            mediaItems = okMedia,
            mediaVaultIds = prepared.mediaVaultIds.filterNot { it in rollbackMedia }
        )
        return commitHideToVault(adjusted, mediaStoreDeleted = okMedia.isNotEmpty())
    }

    /** 列出隐藏媒体（加密保险箱条目 + 兼容旧版未加密隐藏标记） */
    suspend fun vaultItems(): List<MediaItem> {
        val vaulted = hiddenVault.listEntries().map { it.toMediaItem() }
        val legacy = hiddenItems()
        return vaulted + legacy
    }

    suspend fun decryptHiddenForPreview(item: MediaItem): Uri? {
        val id = hiddenVault.vaultIdFrom(item) ?: return null
        return hiddenVault.decryptForPreview(id)
    }

    suspend fun ensureVaultThumb(item: MediaItem): String? {
        val id = hiddenVault.vaultIdFrom(item) ?: return null
        return hiddenVault.ensureThumbFile(id)
    }

    fun releaseHiddenPreview(uri: Uri) = hiddenVault.releasePreview(uri)

    /** 取消隐藏：解密恢复回公共 MediaStore 并删除私有密文（同时兼容旧版标记） */
    suspend fun unhideVaultItems(items: List<MediaItem>): Int {
        var restored = 0
        val legacyUris = mutableListOf<String>()
        for (item in items) {
            val id = hiddenVault.vaultIdFrom(item)
            if (id != null) {
                if (hiddenVault.restoreToPublic(id) != null) restored++
            } else {
                legacyUris += item.uri.toString()
            }
        }
        if (legacyUris.isNotEmpty()) {
            albumsStore.unhide(legacyUris)
            repo.hiddenUris = albumsStore.hiddenUris()
            applyHiddenToIndex()
            restored += legacyUris.size
        }
        if (restored > 0) {
            tick.value += 1
            requestSync("unhide")
            reloadAlbums()
            if (foldersLoaded) reloadFolders()
        }
        AppLog.i("[Vault] 取消隐藏并恢复 $restored/${items.size} 项")
        return restored
    }

    suspend fun deleteVaultItemsPermanently(items: List<MediaItem>): Int {
        var deleted = 0
        for (item in items) {
            val id = hiddenVault.vaultIdFrom(item)
            if (id != null && hiddenVault.deletePermanently(id)) deleted++
        }
        return deleted
    }

    suspend fun hiddenPinHash(): String? = settingsStore.hiddenPinHash()

    /** PIN 校验结果 */
    sealed interface PinCheck {
        data object Ok : PinCheck
        data class Wrong(val failures: Int) : PinCheck
        /** 连续错太多次：到 [untilMs] 之前不再校验 */
        data class Locked(val untilMs: Long) : PinCheck
    }

    /**
     * 校验隐藏相册 PIN（解锁、清除、修改共用）。4–6 位数字只有约 111 万种，
     * 不限次数几分钟就能试完：连续错 5 次锁 30 秒，之后每再错一次锁定时间翻倍（上限 1 小时）。
     * 计数存在 DataStore 里，杀进程也不清零。
     */
    suspend fun checkHiddenPin(pin: String): PinCheck {
        val now = System.currentTimeMillis()
        val (fails, lockUntil) = settingsStore.pinGuard()
        if (lockUntil > now) return PinCheck.Locked(lockUntil)
        val stored = settingsStore.hiddenPinHash()
        if (stored != null && hashPin(pin) == stored) {
            if (fails != 0 || lockUntil != 0L) settingsStore.setPinGuard(0, 0L)
            return PinCheck.Ok
        }
        val n = fails + 1
        val until = if (n >= 5) now + (30_000L shl (n - 5).coerceAtMost(7)).coerceAtMost(3_600_000L) else 0L
        settingsStore.setPinGuard(n, until)
        AppLog.i("[Hidden] PIN 错误 $n 次" + if (until > 0) "，锁定到 +${(until - now) / 1000}s" else "")
        return if (until > 0) PinCheck.Locked(until) else PinCheck.Wrong(n)
    }
    suspend fun setHiddenPin(pin: String?) {
        settingsStore.setHiddenPinHash(pin?.let { hashPin(it) })
        AppLog.i("[Hidden] PIN ${if (pin == null) "已清除" else "已设置"}")
    }

    /** 时间轴已与 Paging 同步完成的最新索引版本号（供查看器删除返回时无缝衔接时间轴删除动画） */
    private val _timelineSyncedVersion = MutableStateFlow(-1L)

    fun reportTimelineSynced(version: Long) {
        if (version > _timelineSyncedVersion.value) {
            _timelineSyncedVersion.value = version
        }
    }

    // ---------------- 删除 ----------------

    fun onMediaDeleted(
        items: List<MediaItem>,
        source: String,
        onRevealReady: (() -> Unit)? = null
    ) {
        if (items.isEmpty()) {
            onRevealReady?.invoke()
            return
        }
        viewModelScope.launch {
            commitDeleted(items, source, onRevealReady)
        }
    }

    private suspend fun commitDeleted(
        items: List<MediaItem>,
        source: String,
        onRevealReady: (() -> Unit)? = null
    ) {
        val localPaths = items.mapNotNull {
            if (it.volume == TimelineIndexStore.LOCAL_VOLUME && it.path.isNotBlank()) it.path else null
        }
        if (localPaths.isNotEmpty()) {
            localIndex.removeByPaths(localPaths)
        }
        withContext(Dispatchers.IO) {
            index.write {
                items.forEach { delete(it.volume, it.id) }
            }
        }
        AppLog.i(
            "[Delete] commit source=$source count=${items.size} " +
                "keys=${items.take(3).joinToString(",") { it.key }}"
        )
        reloadLayout("delete:$source")
        tick.value += 1
        if (onRevealReady != null) {
            if (source == "viewer-indexed" && _timelineState.value is TimelineState.Ready) {
                val targetVer = (_timelineState.value as? TimelineState.Ready)?.layout?.version ?: -1L
                if (targetVer > 0L && _timelineSyncedVersion.value < targetVer) {
                    kotlinx.coroutines.withTimeoutOrNull(650L) {
                        _timelineSyncedVersion.first { it >= targetVer }
                    }
                }
            }
            onRevealReady()
        }
        reloadAlbums()
        if (foldersLoaded) reloadFolders()
        requestSync("delete:$source")
    }

    /** 仅 API 29 使用；30+ 由界面发起系统确认弹窗 */
    fun deleteDirect(items: List<MediaItem>, onDone: (Int) -> Unit = {}) {
        viewModelScope.launch {
            val n = repo.deletePermanently(items)
            AppLog.i("[Delete] deleteDirect count=${items.size} deleted=$n")
            if (n > 0) {
                commitDeleted(items, "direct")
            } else {
                tick.value += 1
                requestSync("delete")
            }
            onDone(n)
        }
    }
}

private const val LOCAL_KEY_META = "local_key_ver"
private const val LOCAL_KEY_VERSION = "3"

/** 音频视图的索引分页源（不开 placeholder，供 AudioScreen 连续快照传查看器，含 MediaStore + 全盘扫描音频） */
private class IndexedAudioPagingSource(
    private val index: TimelineIndexStore,
    private val favorites: () -> Set<String>
) : androidx.paging.PagingSource<Int, MediaItem>() {
    private val createdAt = index.version

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, MediaItem> = withContext(Dispatchers.IO) {
        if (index.version != createdAt) return@withContext LoadResult.Invalid()
        try {
            val key = params.key ?: 0
            val (offset, limit) = when (params) {
                is LoadParams.Prepend -> {
                    val start = (key - params.loadSize).coerceAtLeast(0)
                    start to (key - start)
                }
                else -> key.coerceAtLeast(0) to params.loadSize
            }
            val data = index.page(offset, limit, favorites(), TimelineFilter.AUDIO)
            if (index.version != createdAt) return@withContext LoadResult.Invalid()
            LoadResult.Page(
                data = data,
                prevKey = if (offset > 0) offset else null,
                nextKey = if (data.size >= limit) offset + data.size else null
            )
        } catch (t: Throwable) {
            AppLog.e("[Audio] 索引分页失败：${t.message}")
            LoadResult.Error(t)
        }
    }

    override fun getRefreshKey(state: androidx.paging.PagingState<Int, MediaItem>): Int? =
        state.anchorPosition?.let { (it - state.config.initialLoadSize / 2).coerceAtLeast(0) }
}

/** 时间流版面状态 */
sealed interface TimelineState {
    /** 正在读本地索引（冷启动的头几十毫秒） */
    data object Loading : TimelineState
    /** 首次安装、索引还没建好：用 MediaStore keyset 分页兜底 */
    data object NoIndex : TimelineState
    data class Ready(
        val layout: TimelineLayout,
        val filter: TimelineFilter = TimelineFilter.ALL
    ) : TimelineState
}

/** 隐藏相册的 PIN 只存哈希，不存明文 */
fun hashPin(pin: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val bytes = digest.digest(("agallary:" + pin).toByteArray())
    return bytes.joinToString("") { "%02x".format(it) }
}

/** 全盘扫描状态（设置页展示用） */
data class ScanState(
    val running: Boolean = false,
    val scanned: Int = 0,
    val found: Int = 0,
    val done: Boolean = false,
    val needsPermission: Boolean = false,
    val error: String? = null
)

/** 媒体库「影集」分区单张智能场景相册卡片数据（2.4.0） */
@androidx.compose.runtime.Immutable
data class SmartAlbumEntry(
    val tag: com.agallary.ai.AiTag,
    val count: Int,
    val cover: MediaItem?
)
