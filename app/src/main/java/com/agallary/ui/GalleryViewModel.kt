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
import com.agallary.data.SettingsStore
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
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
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
    val imageRouter = container.imageRouter

    private val pageConfig = PagingConfig(
        pageSize = 200,
        initialLoadSize = 400,
        // 提前两页开始取：滑到底之前下一页基本就绪，避免"滑到底还在转圈"
        prefetchDistance = 400,
        // 保留足够历史页，快速滚动条来回跳时不用反复重查
        maxSize = 30000,
        enablePlaceholders = false
    )

    /** 任何会改变媒体列表的操作都 +1，分页源随之重建 */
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

    private val _scan = MutableStateFlow(ScanState())
    val scan: StateFlow<ScanState> = _scan.asStateFlow()

    private val _albums = MutableStateFlow<List<Album>>(emptyList())
    val albums: StateFlow<List<Album>> = _albums.asStateFlow()

    private val _folders = MutableStateFlow<List<FolderEntry>>(emptyList())
    val folders: StateFlow<List<FolderEntry>> = _folders.asStateFlow()

    val timeline: Flow<PagingData<MediaItem>> = ready.filter { it }.flatMapLatest {
        combine(tick, scanEnabled) { t, enabled -> t to enabled }.flatMapLatest { (_, enabled) ->
            if (enabled && shouldMergeInMemory()) {
                flow {
                    val merged = mergedItems()
                    emitAll(Pager(pageConfig) { InMemoryPagingSource(merged.filterNot { it.isAudio }) }.flow)
                }
            } else {
                // 库太大（几万条）时不做内存合并：直接走 keyset 分页，首屏才不会被全量读拖住
                Pager(pageConfig) { repo.timelinePager() }.flow
            }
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

    fun openIncoming(intent: android.content.Intent?) {
        if (intent == null) return
        val uri = when (intent.action) {
            android.content.Intent.ACTION_VIEW -> intent.data
            android.content.Intent.ACTION_SEND ->
                @Suppress("DEPRECATION") intent.getParcelableExtra(android.content.Intent.EXTRA_STREAM)
            else -> null
        } ?: return
        _incoming.value = uri
        AppLog.i("[Intent] 外部打开：${intent.action} → $uri")
    }

    fun clearIncoming() { _incoming.value = null }

    /** 把任意 Uri 变成 MediaItem；不在 MediaStore 里的（其它应用分享的）用 MIME 兜底 */
    suspend fun itemForUri(uri: android.net.Uri): MediaItem {
        runCatching { repo.itemOf(uri) }.getOrNull()?.let { return it }
        val ctx = container.appContext
        val mime = ctx.contentResolver.getType(uri) ?: ""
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

    /** 时间流当前已加载的快照，「全选」用 */
    var lastTimelineSnapshot: List<MediaItem> = emptyList()

    private var refreshJob: Job? = null

    /** 上一次"真正刷新"时的 MediaStore 代号（API 30+）；没变就不重建分页 */
    @Volatile
    private var lastGeneration = -1L

    private fun currentGeneration(): Long =
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            runCatching {
                MediaStore.getGeneration(container.appContext, MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }.getOrDefault(-1L)
        } else -1L

    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            if (AppLog.verbose) AppLog.d("[Observer] MediaStore 变更：${uri ?: "unknown"}")
            // 系统在批量操作时会连续回调几十次，这里合并成一次（1.5 秒内的变更只算一次）
            refreshJob?.cancel()
            refreshJob = viewModelScope.launch {
                delay(1500)
                val gen = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { currentGeneration() }
                if (gen >= 0 && gen == lastGeneration) {
                    AppLog.i("[Observer] refresh skipped gen=$gen（代号未变）")
                    return@launch
                }
                AppLog.i("[Observer] refresh applied gen=$lastGeneration -> $gen")
                lastGeneration = gen
                refresh()
            }
        }
    }

    init {
        viewModelScope.launch {
            repo.hiddenUris = albumsStore.hiddenUris()
            repo.localFavorites = albumsStore.localFavorites()
            AppLog.i("[App] 隐藏项 ${repo.hiddenUris.size} 条，本地收藏 ${repo.localFavorites.size} 条")
            // 等 DataStore 的第一次真实值：否则 scanEnabled 先按默认 false 建一次 keyset 分页，
            // 读到 true 后又取消重建（还要全量读一遍），冷启动白白多跑一轮。
            val firstPrefs = runCatching { settingsStore.flow.first() }.getOrNull()
            if (firstPrefs != null) scanEnabled.value = firstPrefs.fullScanEnabled
            lastGeneration = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { currentGeneration() }
            // 先把首屏放出去，相簿列表晚一步加载：它不影响时间流，没必要挡在前面。
            ready.value = true
            AppLog.i("[App] 数据就绪，开始分页加载")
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
        foldersLoaded = false
        if (foldersJob?.isActive != true) ensureFoldersLoaded()
        AppLog.i("[App] 列表已刷新")
    }

    suspend fun reloadAlbums() {
        _albums.value = albumsStore.listAlbums()
        AppLog.i("[Album] 相簿列表：${_albums.value.size} 个")
    }

    @Volatile
    private var foldersLoaded = false
    private var foldersJob: Job? = null

    /** 惰性加载文件夹聚合：只在真正需要展示时算一次，之后复用；refresh() 会使其失效 */
    fun ensureFoldersLoaded(force: Boolean = false) {
        if (foldersLoaded && !force) return
        if (foldersJob?.isActive == true) return
        foldersJob = viewModelScope.launch {
            _folders.value = repo.loadFolders()
            foldersLoaded = true
        }
    }

    suspend fun reloadFolders() {
        _folders.value = repo.loadFolders()
        foldersLoaded = true
    }

    // ---------------- 分页入口 ----------------

    fun folderFlow(bucketId: Long): Flow<PagingData<MediaItem>> = ready.filter { it }.flatMapLatest {
        tick.flatMapLatest { Pager(pageConfig) { repo.folderPager(bucketId) }.flow }
    }.cachedIn(viewModelScope)

    fun albumFlow(albumId: Long): Flow<PagingData<MediaItem>> = ready.filter { it }.flatMapLatest {
        tick.flatMapLatest { Pager(pageConfig) { repo.albumPager(albumId) }.flow }
    }.cachedIn(viewModelScope)

    fun searchFlow(filter: SearchFilter): Flow<PagingData<MediaItem>> {
        return ready.filter { it }.flatMapLatest {
            Pager(pageConfig) { repo.searchPager(filter) }.flow
        }.cachedIn(viewModelScope)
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
            runCatching {
                FullScanner.scan(container.appContext) { scanned, found ->
                    _scan.value = ScanState(running = true, scanned = scanned, found = found)
                }
            }.onSuccess { entries ->
                localIndex.replaceAll(entries)
                mergedAt = 0L
                _scan.value = ScanState(done = true, found = entries.size, scanned = entries.size)
                tick.value += 1
                AppLog.i("[Scan] 索引完成，补充 ${entries.size} 条")
            }.onFailure {
                _scan.value = ScanState(error = it.message ?: "扫描失败")
                AppLog.e("[Scan] 失败：${it.message}")
            }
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
    }.cachedIn(viewModelScope)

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

    fun toggleFavorite(items: List<MediaItem>, favorite: Boolean) {
        viewModelScope.launch {
            items.forEach { repo.setFavorite(it, favorite) }
            tick.value += 1
            AppLog.i("[Media] 收藏 ${items.size} 项 -> $favorite")
        }
    }

    fun hideItems(items: List<MediaItem>) {
        viewModelScope.launch {
            albumsStore.hide(items)
            repo.hiddenUris = albumsStore.hiddenUris()
            tick.value += 1
            AppLog.i("[Hidden] 已隐藏 ${items.size} 项，当前共 ${repo.hiddenUris.size} 项")
        }
    }

    fun unhideItems(items: List<MediaItem>) {
        viewModelScope.launch {
            albumsStore.unhide(items.map { it.uri.toString() })
            repo.hiddenUris = albumsStore.hiddenUris()
            tick.value += 1
        }
    }

    suspend fun hiddenItems(): List<MediaItem> {
        val uris = albumsStore.hiddenUris()
        if (uris.isEmpty()) return emptyList()
        val items = runCatching { repo.itemsByRefs(repo.refsFromUris(uris)) }
            .onFailure { AppLog.e("[Hidden] 读取失败：${it.message}") }
            .getOrDefault(emptyList())
        AppLog.i("[Hidden] 读取隐藏项 ${items.size}/${uris.size}")
        return items
    }

    // ---------------- 设置 ----------------

    fun setThemeMode(mode: Int) = viewModelScope.launch { settingsStore.setThemeMode(mode) }
    fun setGridColumns(n: Int) {
        val v = n.coerceIn(3, 8)
        AppLog.i("[Grid] 列数 -> $v")
        viewModelScope.launch { settingsStore.setGridColumns(v) }
    }
    fun setShowVideos(on: Boolean) = viewModelScope.launch { settingsStore.setShowVideos(on) }
    fun setNewestFirst(on: Boolean) = viewModelScope.launch { settingsStore.setNewestFirst(on) }

    suspend fun hiddenPinHash(): String? = settingsStore.hiddenPinHash()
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
            onDone(n)
        }
    }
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
