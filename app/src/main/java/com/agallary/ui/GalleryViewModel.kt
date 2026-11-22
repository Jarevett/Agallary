package com.agallary.ui

import android.app.Application
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.agallary.AgallaryApp
import com.agallary.data.Album
import com.agallary.data.AlbumStore
import com.agallary.data.AppPrefs
import com.agallary.data.FolderEntry
import com.agallary.data.MediaItem
import com.agallary.data.MediaKind
import com.agallary.data.MediaStoreRepo
import com.agallary.data.SearchFilter
import com.agallary.data.FullScanner
import com.agallary.data.InMemoryPagingSource
import com.agallary.data.LocalIndexStore
import com.agallary.data.IndexedTimelinePagingSource
import com.agallary.data.MediaSync
import com.agallary.data.SettingsStore
import com.agallary.data.TimelineIndexStore
import com.agallary.data.TimelineLayout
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
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.os.SystemClock
import java.security.MessageDigest

/**
 * 全局唯一 ViewModel：页面只读它暴露的 Flow，写操作都从这里走。
 *
 * 为什么只有一个：数据源就一个 MediaStore + 一个小本地库，
 * 拆多个 ViewModel 只会让「收藏后时间流、相簿详情、查看器都要刷新」变得难以同步。
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class GalleryViewModel(app: Application) : AndroidViewModel(app) {

    private val container = (app as AgallaryApp).container
    val repo: MediaStoreRepo = container.repo
    val albumsStore: AlbumStore = container.albums
    private val settingsStore: SettingsStore = container.settings
    private val localIndex = LocalIndexStore(app)
    /** 持久化时间流索引：冷启动直接从这里出版面和分页，MediaStore 只做后台增量同步 */
    private val index: TimelineIndexStore = container.timelineIndex
    private val mediaSync = MediaSync(container.appContext, repo, index) { repo.hiddenUris }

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
     * 时间流（索引）分页：开 placeholder + jumping，itemCount 一开始就是全库条数。
     * maxSize 2000：只在内存里留当前附近两千条，远处的页丢掉后变回 placeholder，滚回来再按位置读（本地几毫秒）。
     */
    private val indexConfig = PagingConfig(
        pageSize = 120,
        initialLoadSize = 240,
        prefetchDistance = 240,
        enablePlaceholders = true,
        jumpThreshold = 1200,
        maxSize = 2000
    )

    /** 任何会改变媒体列表的操作都 +1，分页源随之重建（时间流除外：它走索引 + invalidate） */
    private val tick = MutableStateFlow(0)

    /**
     * 就绪闸门：隐藏集合与本地收藏必须先读出来，否则首屏会先把隐藏项放出来、
     * 下一帧再消失（用户会看到"闪一下"）。所有分页都等这个 true。
     */
    private val ready = MutableStateFlow(false)

    /** 全盘扫描开关（与 DataStore 同步） */
    private val scanEnabled = MutableStateFlow(false)

    private var scanJob: Job? = null
    private var mergedAt = 0L
    private var mergedCache: List<MediaItem> = emptyList()

    val prefs: StateFlow<AppPrefs> = settingsStore.flow
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppPrefs())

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

    private val _timelineState = MutableStateFlow<TimelineState>(TimelineState.Loading)
    /** 时间流版面状态：Loading（正在读本地索引，几十毫秒）/ NoIndex（首次安装，索引还没建好）/ Ready */
    val timelineState: StateFlow<TimelineState> = _timelineState.asStateFlow()

    /** 当前时间流分页源；索引有变化时对它 invalidate()，Paging 按锚点原位重载，不再整个 Pager 重建回到今天 */
    @Volatile
    private var currentSource: IndexedTimelinePagingSource? = null

    val timeline: Flow<PagingData<MediaItem>> = Pager(indexConfig) {
        IndexedTimelinePagingSource(index) { repo.localFavorites }.also { currentSource = it }
    }.flow.cachedIn(viewModelScope)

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
                tick.flatMapLatest { Pager(pageConfig) { repo.timelinePager() }.flow }
            }
        }.cachedIn(viewModelScope)

    val audio: Flow<PagingData<MediaItem>> = ready.filter { it }.flatMapLatest {
        combine(tick, scanEnabled) { t, enabled -> t to enabled }.flatMapLatest { (_, enabled) ->
            if (enabled && shouldMergeInMemory()) {
                flow {
                    val merged = mergedItems().filter { it.isAudio }
                    emitAll(Pager(pageConfig) { InMemoryPagingSource(merged) }.flow)
                }
            } else {
                Pager(pageConfig) { repo.audioPager() }.flow
            }
        }
    }.cachedIn(viewModelScope)

    val trash: Flow<PagingData<MediaItem>> = ready.filter { it }.flatMapLatest {
        tick.flatMapLatest { Pager(pageConfig) { repo.trashPager() }.flow }
    }.cachedIn(viewModelScope)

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

    /** 把任意 Uri 变成 MediaItem；不在 MediaStore 里的（其它应用分享的）用 MIME 兜底 */
    suspend fun itemForUri(uri: android.net.Uri): MediaItem {
        runCatching { repo.itemOf(uri) }.getOrNull()?.let { return it }
        val ctx = container.appContext
        // getType 是一次跨进程调用，对方 provider 进程可能是冷的：不能在主线程上等
        val mime = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.getType(uri) }.getOrNull() } ?: ""
        val kind = when {
            mime.startsWith("video/") -> MediaKind.VIDEO
            mime.startsWith("audio/") -> MediaKind.AUDIO
            else -> MediaKind.IMAGE
        }
        val name = uri.lastPathSegment?.substringAfterLast('/') ?: "外部文件"
        AppLog.i("[Intent] 非媒体库 Uri，按 MIME 构造：$mime / $name")
        return MediaItem(
            uri = uri,
            id = uri.toString().hashCode().toLong(),
            volume = "external",
            name = name,
            mime = mime,
            kind = kind,
            dateTaken = 0,
            dateAdded = 0,
            durationMs = 0,
            sizeBytes = 0,
            width = 0,
            height = 0,
            bucketId = 0,
            bucketName = "",
            relativePath = "",
            isFavorite = false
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
        if (on && pendingBackgroundChange) {
            pendingBackgroundChange = false
            requestSync("resume")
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
            // 是否真的有变化交给 MediaSync（generation / id 对账）判断，没变化界面什么都不动
            refreshJob?.cancel()
            refreshJob = viewModelScope.launch {
                delay(1500)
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

    fun onFirstContentFrame() {
        firstContentFrame.complete(Unit)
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
        val layout = withContext(Dispatchers.IO) { TimelineLayout.from(index) }
        _timelineState.value = TimelineState.Ready(layout)
        currentSource?.invalidate()
        synchronized(folderSources) { folderSources.toList() }.forEach { it.invalidate() }
        AppLog.i(
            "[Index] layout reason=$reason total=${layout.total} days=${layout.days.size} " +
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
                _timelineState.value = TimelineState.Ready(layout)
                val range = withContext(Dispatchers.IO) { index.rangeLabel() }
                AppLog.i(
                    "[Index] cold layout from DB total=${layout.total} range=$range days=${layout.days.size} " +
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
            // 等 DataStore 的第一次真实值：否则 scanEnabled 先按默认 false 建一次 keyset 分页，
            // 读到 true 后又取消重建（还要全量读一遍），冷启动白白多跑一轮。
            val firstPrefs = runCatching { settingsStore.flow.first() }.getOrNull()
            if (firstPrefs != null) scanEnabled.value = firstPrefs.fullScanEnabled
            // 先把首屏放出去，相簿列表晚一步加载：它不影响时间流，没必要挡在前面。
            ready.value = true
            AppLog.i("[App] 数据就绪，开始分页加载")
            // 索引同步在后台跑：有索引时界面已经按索引画出来了，这里只补差量
            requestSync("startup")
            reloadAlbums()
            AppLog.i("[App] 本地索引 ${localIndex.count()} 条，全盘扫描开关=${prefs.value.fullScanEnabled}")
        }
        viewModelScope.launch {
            // 直接收 DataStore（不经 stateIn 的默认值 AppPrefs()），避免开关先被置回 false 再变 true
            settingsStore.flow.collect { p ->
                scanEnabled.value = p.fullScanEnabled
                if (p.fullScanEnabled && FullScanner.hasAllFilesAccess() && localIndex.count() == 0) {
                    // 开关是开的、权限也在，但还没有索引：启动时补建一次
                    startFullScan()
                }
            }
        }
        container.appContext.contentResolver.registerContentObserver(
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
            true,
            observer
        )
    }

    override fun onCleared() {
        container.appContext.contentResolver.unregisterContentObserver(observer)
        super.onCleared()
    }

    // ---------------- 刷新 ----------------

    fun refresh() {
        tick.value += 1
        requestSync("refresh")
        AppLog.i("[App] 列表已刷新")
    }

    suspend fun reloadAlbums() {
        _albums.value = albumsStore.listAlbums()
        AppLog.i("[Album] 相簿列表：${_albums.value.size} 个")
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
    }

    // ---------------- 时间流索引的读取（全选 / 查看器按位置翻页） ----------------

    /** 时间流全部可见项（全选用）；索引未建好时退回已加载快照 */
    suspend fun timelineAll(): List<MediaItem> {
        if (_timelineState.value !is TimelineState.Ready) return lastTimelineSnapshot
        return withContext(Dispatchers.IO) { index.all(repo.localFavorites) }
    }

    /** 时间流 [from, from+count) 一段（查看器左右翻页用） */
    suspend fun timelineWindow(from: Int, count: Int): List<MediaItem> =
        withContext(Dispatchers.IO) { index.page(from.coerceAtLeast(0), count, repo.localFavorites) }

    /** 某条在时间流里的当前位置（索引可能在打开查看器前后变过，用它校准） */
    suspend fun timelinePositionOf(item: MediaItem): Int? =
        withContext(Dispatchers.IO) { index.positionOf(item.volume, item.id) }

    suspend fun timelineCount(): Int = withContext(Dispatchers.IO) { index.count() }

    /** 全盘扫描补充项写进索引（volume=local），与 MediaStore 行统一排序 */
    private suspend fun syncLocalExtras(entries: List<com.agallary.data.LocalEntry>?) {
        // dateModified 用文件修改时间（秒）：缩略图缓存 key 带它，文件改了才会换 key
        val items = entries?.map { e -> FullScanner.toMediaItem(container.appContext, e).copy(dateModified = e.mtime / 1000) }
            ?: emptyList()
        mediaSync.replaceLocal(items)
        reloadLayout("local-extras")
    }

    private suspend fun syncLocalExtrasIfNeeded() {
        val want = if (scanEnabled.value) localIndex.count() else 0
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
        tick.flatMapLatest { Pager(pageConfig) { repo.albumPager(albumId) }.flow }
    }

    fun searchFlow(filter: SearchFilter): Flow<PagingData<MediaItem>> =
        ready.filter { it }.flatMapLatest {
            Pager(pageConfig) { repo.searchPager(filter) }.flow
        }

    // ---------------- 全盘扫描 ----------------

    fun setFullScanEnabled(on: Boolean) {
        viewModelScope.launch { settingsStore.setFullScanEnabled(on) }
        scanEnabled.value = on
        if (on) {
            if (FullScanner.hasAllFilesAccess()) {
                startFullScan()
            } else {
                _scan.value = _scan.value.copy(needsPermission = true)
                AppLog.i("[Scan] 需要「所有文件访问」权限")
            }
        } else {
            scanJob?.cancel()
            _scan.value = ScanState()
            mergedAt = 0L
            tick.value += 1
            viewModelScope.launch { syncLocalExtras(null) }
        }
    }

    fun startFullScan() {
        if (!FullScanner.hasAllFilesAccess()) {
            _scan.value = ScanState(needsPermission = true)
            return
        }
        if (scanJob?.isActive == true) return
        scanJob = viewModelScope.launch {
            _scan.value = ScanState(running = true)
            val entries = try {
                FullScanner.scan(container.appContext) { scanned, found ->
                    _scan.value = ScanState(running = true, scanned = scanned, found = found)
                }
            } catch (c: kotlinx.coroutines.CancellationException) {
                // 用户关掉了开关：不是错误，状态已经在 setFullScanEnabled(false) 里复位
                AppLog.i("[Scan] 已取消")
                throw c
            } catch (t: Throwable) {
                _scan.value = ScanState(error = t.message ?: "扫描失败")
                AppLog.e("[Scan] 失败：${t.message}")
                return@launch
            }
            localIndex.replaceAll(entries)
            mergedAt = 0L
            _scan.value = ScanState(done = true, found = entries.size, scanned = entries.size)
            tick.value += 1
            syncLocalExtras(entries)
            AppLog.i("[Scan] 索引完成，补充 ${entries.size} 条")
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
        localIndex.all().map { FullScanner.toMediaItem(container.appContext, it) }
    }

    fun scanExtrasFlow(): Flow<PagingData<MediaItem>> = flow {
        val list = scanExtras()
        emitAll(Pager(pageConfig) { InMemoryPagingSource(list) }.flow)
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
        // 全盘扫描补充项（FileProvider Uri，没有数字 id）：从本地扫描索引里按 Uri 找回来，否则隐藏后永远取消不了
        val local = if (mediaUris.size < uris.size) {
            withContext(Dispatchers.IO) {
                localIndex.all().map { FullScanner.toMediaItem(container.appContext, it) }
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
        val v = n.coerceIn(3, 8)
        AppLog.i("[Grid] 列数 -> $v")
        viewModelScope.launch { settingsStore.setGridColumns(v) }
    }
    fun setShowVideos(on: Boolean) = viewModelScope.launch { settingsStore.setShowVideos(on) }
    fun setNewestFirst(on: Boolean) = viewModelScope.launch { settingsStore.setNewestFirst(on) }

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

    // ---------------- 删除 ----------------

    /** 仅 API 29 使用；30+ 由界面发起系统确认弹窗 */
    fun deleteDirect(items: List<MediaItem>, onDone: (Int) -> Unit = {}) {
        viewModelScope.launch {
            val n = repo.deletePermanently(items)
            tick.value += 1
            requestSync("delete")
            onDone(n)
        }
    }
}

private const val LOCAL_KEY_META = "local_key_ver"
private const val LOCAL_KEY_VERSION = "2"

/** 时间流版面状态 */
sealed interface TimelineState {
    /** 正在读本地索引（冷启动的头几十毫秒） */
    data object Loading : TimelineState
    /** 首次安装、索引还没建好：用 MediaStore keyset 分页兜底 */
    data object NoIndex : TimelineState
    data class Ready(val layout: TimelineLayout) : TimelineState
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
