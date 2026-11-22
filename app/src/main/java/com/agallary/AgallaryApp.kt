package com.agallary

import android.app.Application
import android.content.Context
import com.agallary.data.AlbumStore
import com.agallary.data.MediaStoreRepo
import com.agallary.data.SettingsStore
import coil.Coil
import coil.ImageLoader
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.agallary.util.AppLog
import com.agallary.util.ThumbnailFetcher
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * 应用入口：只做三件事——保存全局 context、初始化日志、装配依赖容器。
 *
 * 没有用 Hilt/Koin：这个规模的 App 手写一个容器最省事，
 * 也避免注解处理器与 Kotlin 2.3 的版本对齐问题（构建稳定性优先）。
 */
class AgallaryApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        context = this
        // 日志默认值随构建类型（release 关；debug/benchmark/profiling 开，性能脚本读 benchmark 包的 logcat）。
        // 以前这里无条件 enabled = true：正式版每次冷启动都写日志文件，直到第一次打开查看器才按设置关掉
        AppLog.enabled = BuildConfig.LOG_DEFAULT
        AppLog.attachFile(File(filesDir, "log/agallary.log"))
        AppLog.i("[App] 启动，版本 ${BuildConfig.VERSION_NAME}，SDK ${android.os.Build.VERSION.SDK_INT}")
        container = AppContainer(this)
        applyLoggingSetting()
        installImageLoader()
    }

    /**
     * 「调试日志」设置从进程启动起就生效（以前只有查看器的 ViewModel 会应用它）。
     * 直接收 DataStore 原始流，不经过带默认值的 stateIn，免得先按默认值打开一下。
     */
    private fun applyLoggingSetting() {
        container.appScope.launch {
            com.agallary.av.data.SettingsStore(this@AgallaryApp).settings
                .map { BuildConfig.DEBUG || it.debugLogging }
                .distinctUntilChanged()
                .collect { AppLog.enabled = it }
        }
    }

    /**
     * 缩略图加载器：内存 25% + 兜底缩略图持久缓存（cacheDir/thumbs_v1，上限 512MB）。
     *
     * 磁盘缓存由 ThumbnailFetcher 自己读写（Coil 2 只有 HTTP 取图器会用 DiskCache，
     * 旧的 thumb_cache 目录实际一直是空的）。只存系统缩略图拿不到、要整图解码的那部分
     * （JXL/TIFF/SVG、系统失败、视频抽帧）；普通图片/视频走 MediaProvider 自己的持久缩略图缓存。
     * 系统清理 cacheDir 只会让缩略图重新生成，不影响数据。
     * 内存缓存原先 20% 实测只有 38MB（约 50 张 384 档 ARGB 缩略图），往回滑就要重取；调到 25%。
     */
    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    private fun installImageLoader() {
        val loader = ImageLoader.Builder(this)
            // 缩略图并发限到 6：默认并发在几万张的库里会把 CPU/IO 打满，
            // 表现就是网格一直"转圈"、滑动掉帧。
            .dispatcher(kotlinx.coroutines.Dispatchers.IO.limitedParallelism(6))
            .components { add(ThumbnailFetcher.Factory(this@AgallaryApp)) }
            .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.25).strongReferencesEnabled(true).build() }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("thumbs_v1"))
                    .maxSizeBytes(512L * 1024 * 1024)
                    .build()
            }
            .crossfade(false)
            .build()
        Coil.setImageLoader(loader)
        AppLog.i("[App] 缩略图加载器已装配（内存 25% / 兜底持久缓存 512MB）")
        // 内存缓存的实际上限取决于 memoryClass，按实测值记录，别再靠估算
        AppLog.i("[Coil] memCacheMax=${(loader.memoryCache?.maxSize ?: 0) / 1024 / 1024}MB")
        // 旧版的空缓存目录（从没写进过东西），后台删掉
        Thread {
            // 先在后台把磁盘缓存的 journal 读进来：DiskLruCache 第一次访问时同步初始化，
            // 放在首屏缩略图请求里做的话，实测 debug 包首屏前几张要多等 200ms+
            runCatching { loader.diskCache?.openSnapshot("th:warmup")?.close() }
            runCatching { cacheDir.resolve("thumb_cache").takeIf { it.exists() }?.deleteRecursively() }
            // 统计只为写一行日志：日志关着就不遍历（缓存满时上万个文件，每次冷启动都 stat 一遍）
            if (AppLog.enabled) {
                var files = 0
                var bytes = 0L
                cacheDir.resolve("thumbs_v1").walkTopDown().forEach { if (it.isFile) { files++; bytes += it.length() } }
                AppLog.i("[Thumb] 持久缓存现有 ${files} 个文件 ${bytes / 1024 / 1024}MB")
            }
        }.apply { priority = Thread.MIN_PRIORITY }.start()
    }

    companion object {
        lateinit var context: Context
            private set
    }
}

/** 手写依赖容器：全局单例都从这里拿，避免各处 new。 */
class AppContainer(context: Context) {
    /** 进程级协程作用域（设置监听、启动预读） */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val albums = AlbumStore(context.applicationContext)
    val repo = MediaStoreRepo(context.applicationContext, albums)
    /** 时间流持久索引（timeline_index.db），进程内单例 */
    val timelineIndex = com.agallary.data.TimelineIndexStore(context.applicationContext)
    val settings = SettingsStore(context.applicationContext)
    val appContext = context.applicationContext

    /** 冷启动预读的版面：结果 + 读库耗时 */
    class EarlyLayout(val layout: com.agallary.data.TimelineLayout?, val dbMs: Long)

    /**
     * 冷启动：Application.onCreate 里就在 IO 线程开始读本地索引的版面（15–60ms），
     * 和 Activity 创建、DataStore 首读并行。以前要等 ViewModel 创建后才开始读，
     * 结果又排在首个重组后面，首页先按 Loading（空白）画一遍。
     */
    val earlyLayout: Deferred<EarlyLayout> = appScope.async(Dispatchers.IO) {
        val d0 = android.os.SystemClock.elapsedRealtime()
        val layout = runCatching {
            if (timelineIndex.meta("schema") != null) com.agallary.data.TimelineLayout.from(timelineIndex) else null
        }.onFailure { AppLog.e("[Index] 读取本地索引失败：${it.message}") }.getOrNull()
        EarlyLayout(layout, android.os.SystemClock.elapsedRealtime() - d0)
    }
}
