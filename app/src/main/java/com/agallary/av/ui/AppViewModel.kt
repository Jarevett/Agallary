package com.agallary.av.ui

import android.app.Application
import androidx.compose.runtime.Stable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.agallary.BuildConfig
import com.agallary.av.data.DecodeCache
import com.agallary.av.data.HistoryStore
import com.agallary.av.data.SettingsStore
import com.agallary.decode.AvifDecoder
import com.agallary.meta.MetaExtractor
import com.agallary.model.AppSettings
import com.agallary.model.DecodeStrategy
import com.agallary.model.RecentItem
import com.agallary.util.AppLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@Stable
class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val settingsStore = SettingsStore(app)
    private val appSettingsStore = com.agallary.data.SettingsStore(app)
    private val historyStore = HistoryStore(app)
    private val bookmarkStore = com.agallary.av.data.BookmarkStore(app)
    private val resumeStore = com.agallary.av.data.ResumeStore(app)

    val decoder = AvifDecoder()

    /** 统一解码入口：按文件头识别格式后路由到对应解码器 */
    val router = com.agallary.decode.ImageRouter(decoder)
    val metaExtractor = MetaExtractor(app)

    /** 解码结果缓存：重开同一张图直接命中，不用再解一次 */
    val decodeCache = DecodeCache()

    val settings: StateFlow<AppSettings> =
        settingsStore.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    /** 1.7.3：视频后台与息屏继续播放开关（由全局 SettingsStore 持久化，零延迟热流供 PlayerScreen 订阅） */
    val backgroundVideoPlay: StateFlow<Boolean> =
        appSettingsStore.backgroundVideoPlayFlow.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val recent: StateFlow<List<RecentItem>> =
        historyStore.items.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** 书签列表（首页展示用） */
    val bookmarks: StateFlow<List<com.agallary.model.Bookmark>> =
        bookmarkStore.items.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** 自动续播位置：uri → 毫秒。只读，界面用它决定进播放器时跳哪 */
    val resumePositions: StateFlow<Map<String, Long>> =
        resumeStore.positions.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** 直接读取 DataStore 持久化书签与续播位置，避免 delay 盲等或空表竞态 */
    suspend fun awaitResumeTarget(uri: String): Pair<Long, String> {
        val currentSettings = settingsStore.settings.first()
        val bookmarkPos = bookmarkStore.items.first().firstOrNull { it.uri == uri }?.positionMs
        val resumePos = resumeStore.getPosition(uri)
        return com.agallary.av.data.ResumePolicy.resolveResumeTarget(
            bookmarkPosMs = bookmarkPos,
            resumePosMs = resumePos,
            resumeEnabled = currentSettings.resumePlayback
        )
    }

    /** 记录播放进度（设置里的"记住播放位置"关掉时直接忽略） */
    fun rememberPosition(uri: String, positionMs: Long, durationMs: Long, codec: String = "unknown") {
        if (!settings.value.resumePlayback) return
        viewModelScope.launch { resumeStore.save(uri, positionMs, durationMs, codec) }
    }

    fun forgetPosition(uri: String) {
        viewModelScope.launch { resumeStore.clear(uri) }
    }

    fun toggleBookmark(bookmark: com.agallary.model.Bookmark, existsUri: String?) {
        viewModelScope.launch {
            if (existsUri != null) {
                bookmarkStore.remove(existsUri)
                AppLog.i("[Bookmark] 取消书签 kind=${bookmark.kind} name=${bookmark.displayName} uri=$existsUri")
            } else {
                bookmarkStore.put(bookmark)
                AppLog.i("[Bookmark] 添加书签 kind=${bookmark.kind} name=${bookmark.displayName} uri=${bookmark.uri}")
            }
        }
    }

    fun removeBookmark(uri: String) {
        viewModelScope.launch {
            bookmarkStore.remove(uri)
            AppLog.i("[Bookmark] 移除书签 uri=$uri")
        }
    }

    fun setBookmarksEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setBookmarksEnabled(enabled) }
    }

    fun setMotionPhotoLoop(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setMotionPhotoLoop(enabled) }
    }

    fun setResumePlayback(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setResumePlayback(enabled) }
    }

    /** 未勾选「以后都用这种」时，只在本次运行内生效的策略 */
    private val sessionStrategy = MutableStateFlow<DecodeStrategy?>(null)

    /** 界面实际使用的策略 = 会话覆盖值 ?: 持久化设置 */
    val effectiveStrategy: StateFlow<DecodeStrategy> =
        combine(settings, sessionStrategy) { s, override -> override ?: s.strategy }
            .stateIn(viewModelScope, SharingStarted.Eagerly, DecodeStrategy.AUTO)

    /** 当前策略是否来自"临时选择"（界面可提示"本次有效"） */
    val isSessionOnly: StateFlow<Boolean> =
        sessionStrategy.map { it != null }
            .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    // 调试日志开关由 AgallaryApp 从进程启动起同步到 AppLog（这里不再管）
    init {
        viewModelScope.launch { settingsStore.migrateHistoryDefaultOnce() }
        // 预热：把原生库加载与线程池创建提前做掉，别让用户在点开图片时才等这一步
        viewModelScope.launch { decoder.preload() }
    }

    fun setDebugLogging(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setDebugLogging(enabled) }
    }

    /** 清除本机原生解码能力的学习结果（系统升级后可重新试探） */
    fun resetCapabilityLearning() {
        decoder.resetCapabilityLearning()
        // 清掉之后立刻重跑一次自检，省得用户等到下一张图才知道结论
        viewModelScope.launch { decoder.preload() }
    }

    fun selectStrategy(value: DecodeStrategy, remember: Boolean) {
        viewModelScope.launch {
            if (remember) {
                settingsStore.setStrategy(value)
                sessionStrategy.value = null
            } else {
                sessionStrategy.value = value
            }
        }
    }

    fun setVideoDecodeMode(mode: com.agallary.model.VideoDecodeMode) {
        viewModelScope.launch { settingsStore.setVideoDecodeMode(mode) }
    }

    fun setScreenOrientation(mode: com.agallary.model.ScreenOrientation) {
        viewModelScope.launch { settingsStore.setScreenOrientation(mode) }
    }

    fun setFullResolution(enabled: Boolean) {
        // 输出尺寸变了，旧缓存不再适用
        decodeCache.clear()
        viewModelScope.launch { settingsStore.setFullResolution(enabled) }
    }

    fun setHdrEnabled(enabled: Boolean) {
        // 宽色深开关会改变解码输出，旧缓存不再适用
        decodeCache.clear()
        viewModelScope.launch { settingsStore.setHdrEnabled(enabled) }
    }

    /** 需求⑦：关闭历史记录时立即清空已有记录 */
    fun setHistoryEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setHistoryEnabled(enabled) }
    }

    // 内存紧张 / 界面退到后台时放掉解码缓存（48–192MB 的整图位图，GC 管不到的 native 内存）
    private val trimCallbacks = object : android.content.ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
            @Suppress("DEPRECATION")
            when {
                level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                    if (decodeCache.sizeBytes() > 0) AppLog.i("[Viewer] onTrimMemory($level)：清空解码缓存")
                    decodeCache.clear()
                }
                level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> decodeCache.trimToHalf()
            }
        }
        override fun onConfigurationChanged(newConfig: android.content.res.Configuration) = Unit
        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = decodeCache.clear()
    }

    init {
        app.registerComponentCallbacks(trimCallbacks)
    }

    override fun onCleared() {
        getApplication<Application>().unregisterComponentCallbacks(trimCallbacks)
        super.onCleared()
    }

    fun clearHistory() {
        viewModelScope.launch { historyStore.clear() }
    }

    fun removeRecent(uri: String) {
        viewModelScope.launch { historyStore.remove(uri) }
    }

    fun rememberOpen(item: RecentItem) {
        if (!settings.value.historyEnabled) return
        viewModelScope.launch { historyStore.push(item) }
    }
}

/** 为 true 时查看器/播放器不写打开历史（隐藏相册里打开的条目） */
val LocalSuppressHistory = androidx.compose.runtime.staticCompositionLocalOf { false }
