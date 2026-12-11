package com.agallary

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.imageLoader
import coil3.memory.MemoryCache
import coil3.request.crossfade
import com.agallary.data.AlbumStore
import com.agallary.data.HiddenVault
import com.agallary.data.MediaStoreRepo
import com.agallary.data.SettingsStore
import com.agallary.util.ActiveLoadCoordinator
import com.agallary.util.AppLog
import com.agallary.util.DevicePerfTier
import com.agallary.util.ThumbPrebuilder
import com.agallary.util.ThumbPyrStore
import com.agallary.util.ThumbnailFetcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File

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
        AppLog.enabled = BuildConfig.LOG_DEFAULT
        AppLog.attachFile(File(filesDir, "log/agallary.log"))
        AppLog.i("[App] 启动，版本 ${BuildConfig.VERSION_NAME}，SDK ${android.os.Build.VERSION.SDK_INT}")
        container = AppContainer(this)
        applyLoggingSetting()
        installImageLoader()
    }

    /**
     * 「调试日志」设置从进程启动起就生效。
     */
    private fun applyLoggingSetting() {
        container.appScope.launch {
            com.agallary.av.data.SettingsStore(this@AgallaryApp).settings
                .map { BuildConfig.DEBUG || it.debugLogging }
                .distinctUntilChanged()
                .collect { enabled ->
                    AppLog.enabled = enabled
                    if (enabled) {
                        AppLog.onEnabledChanged(true)
                        AppLog.i("[Log] 运行日志已启用 (debugBuild=${BuildConfig.DEBUG})")
                    }
                }
        }
    }

    /**
     * 高性能缩略图加载器（需求 #21 + R6-3）：
     * - 内存缓存 35% + 强引用（配合本地缓存 RGB_565 缩略图，可常驻更多屏幕的缩略图，翻页瞬出）；
     * - 全量应用本地持久缓存（`cacheDir/thumbs_v2`，动态上限最高 16GB：按可用存储 25% 夹在 512MB..16GB 且不超过可用空间 50%），
     *   图片与视频 6 档缩略图全部落盘，十万级大库也能安心缓存不被 LRU 挤出；
     * - 12 路 IO 并发（本地缓存读全速放行，首次生成与重型软解在 ThumbnailFetcher 内部由独立信号量限流）。
     */
    private fun installImageLoader() {
        // 2.2.2：将历史 cacheDir/thumbs_v3 与 cacheDir/thumbs_v2 无损原子迁移至受保护的 noBackupFilesDir，
        // 彻底防止 APK 覆盖升级、系统低存储清缓存或厂商清理器误删软件生成的缩略图（绝不清空任何有效缩略图！）
        ThumbPyrStore.migrateLegacyCacheDirsIfNeeded(this)

        val lowRam = DevicePerfTier.isLowRam(this)
        val memCachePercent = if (lowRam) 0.24 else 0.35
        val ioParallelism = if (lowRam) 4 else 12
        val ioCtx = Dispatchers.IO.limitedParallelism(ioParallelism)
        val v2Dir = ThumbPyrStore.v2RootDir(this)
        val loader = ImageLoader.Builder(this)
            .fetcherCoroutineContext(ioCtx)
            .decoderCoroutineContext(ioCtx)
            .components { add(ThumbnailFetcher.Factory(this@AgallaryApp)) }
            .memoryCache { MemoryCache.Builder().maxSizePercent(this, memCachePercent).strongReferencesEnabled(true).build() }
            .diskCache {
                // 延迟到 IO 线程首访磁盘缓存时再执行 StatFs，避免阻塞冷启动 Application.onCreate 主线程
                val statPath = (v2Dir.parentFile ?: noBackupFilesDir).apply { if (!exists()) mkdirs() }.path
                val availBytes = runCatching { android.os.StatFs(statPath).availableBytes }
                    .getOrDefault(4L * 1024 * 1024 * 1024)
                val maxDiskBytes = minOf(
                    ThumbPyrStore.computeMaxBytes(availBytes, existingBytes = 0L),
                    16L * 1024 * 1024 * 1024
                ).coerceAtLeast(64L * 1024 * 1024)
                AppLog.i("[Coil] diskCacheMax=${maxDiskBytes / 1024 / 1024}MB (avail=${availBytes / 1024 / 1024}MB, cap=16GB, dir=${v2Dir.path})")
                DiskCache.Builder()
                    .directory(v2Dir)
                    .maxSizeBytes(maxDiskBytes)
                    .build()
            }
            .crossfade(false)
            .build()
        SingletonImageLoader.setSafe { loader }
        AppLog.i("[App] 缩略图加载器已装配（Coil3 离线 / 内存 ${(memCachePercent * 100).toInt()}% / 并发 $ioParallelism / lowRam=$lowRam）")
        // 延迟 2.5s 避开冷启动 TTID / 首屏渲染竞争，再预热 thumbs_v3 金字塔索引、DiskLruCache journal 与清理旧目录
        container.appScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(2_500L)
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            while (ActiveLoadCoordinator.shouldYield()) kotlinx.coroutines.delay(150L)
            runCatching { container.timelineIndex.ensureExtraIndexes() }
            while (ActiveLoadCoordinator.shouldYield()) kotlinx.coroutines.delay(150L)
            runCatching { ThumbPyrStore.initAndScan(this@AgallaryApp) }
            while (ActiveLoadCoordinator.shouldYield()) kotlinx.coroutines.delay(150L)
            runCatching { loader.diskCache?.openSnapshot("th:warmup")?.close() }
            runCatching { cacheDir.resolve("thumb_cache").takeIf { it.exists() }?.deleteRecursively() }
            runCatching { cacheDir.resolve("thumbs_v1").takeIf { it.exists() }?.deleteRecursively() }
            if (AppLog.enabled && !lowRam) {
                var files = 0
                var bytes = 0L
                v2Dir.walkTopDown().forEach {
                    if (it.isFile) {
                        files++
                        bytes += it.length()
                    }
                }
                AppLog.i("[Thumb] 本地缓存 thumbs_v2 现有 ${files} 个文件 ${bytes / 1024 / 1024}MB")
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val mem = runCatching { imageLoader.memoryCache }.getOrNull() ?: return
        when (DevicePerfTier.trimActionForMemoryLevel(level)) {
            DevicePerfTier.TrimMemoryAction.CLEAR -> {
                mem.clear()
                AppLog.i("[Mem] onTrimMemory($level) cleared Coil memoryCache")
            }
            DevicePerfTier.TrimMemoryAction.TRIM_HALF -> {
                mem.trimToSize(mem.maxSize / 2L)
                AppLog.i("[Mem] onTrimMemory($level) trimmed Coil memoryCache to 50%")
            }
            DevicePerfTier.TrimMemoryAction.KEEP -> Unit
        }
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
    /** 隐藏媒体加密存储（需求 #13：PIN 加密内容与文件名存入 filesDir/vault/），按需懒加载避开冷启动 */
    val hiddenVault: HiddenVault by lazy { HiddenVault(context.applicationContext) }
    /** 多核一键金字塔预生成全部缩略图引擎（R6-3），按需懒加载避开冷启动 */
    val thumbPrebuilder: ThumbPrebuilder by lazy { ThumbPrebuilder(context.applicationContext) }
    val settings = SettingsStore(context.applicationContext)
    val appContext = context.applicationContext

    /** 冷启动预读的版面：结果 + 读库耗时 */
    class EarlyLayout(val layout: com.agallary.data.TimelineLayout?, val dbMs: Long)

    /**
     * 冷启动：Application.onCreate 里就在 IO 线程开始读本地索引的版面（15–60ms），
     * 和 Activity 创建、DataStore 首读并行。
     */
    val earlyLayout: Deferred<EarlyLayout> = appScope.async(Dispatchers.IO) {
        val d0 = android.os.SystemClock.elapsedRealtime()
        val layout = runCatching {
            if (timelineIndex.meta("schema") != null) com.agallary.data.TimelineLayout.from(timelineIndex) else null
        }.onFailure { AppLog.e("[Index] 读取本地索引失败：${it.message}") }.getOrNull()
        EarlyLayout(layout, android.os.SystemClock.elapsedRealtime() - d0)
    }
}
