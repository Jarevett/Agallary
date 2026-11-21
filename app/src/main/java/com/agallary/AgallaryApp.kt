package com.agallary

import android.app.Application
import android.content.Context
import com.agallary.data.AlbumStore
import com.agallary.data.MediaStoreRepo
import com.agallary.data.SettingsStore
import com.agallary.decode.AvifDecoder
import com.agallary.decode.ImageRouter
import coil.Coil
import coil.ImageLoader
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.agallary.util.AppLog
import com.agallary.util.ThumbnailFetcher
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
        AppLog.attachFile(File(filesDir, "log/agallary.log"))
        AppLog.enabled = true
        AppLog.i("[App] 启动，版本 ${BuildConfig.VERSION_NAME}，SDK ${android.os.Build.VERSION.SDK_INT}")
        container = AppContainer(this)
        installImageLoader()
    }

    /**
     * 缩略图加载器：内存 20% + 磁盘 256MB。
     * 磁盘缓存是"万级列表滚动不掉帧"的关键——第二次进相册不该再解一遍缩略图。
     */
    private fun installImageLoader() {
        val loader = ImageLoader.Builder(this)
            // 缩略图并发限到 6：默认并发在几万张的库里会把 CPU/IO 打满，
            // 表现就是网格一直"转圈"、滑动掉帧。
            .dispatcher(kotlinx.coroutines.Dispatchers.IO.limitedParallelism(6))
            .components { add(ThumbnailFetcher.Factory(this@AgallaryApp)) }
            .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.20).build() }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("thumb_cache"))
                    .maxSizeBytes(256L * 1024 * 1024)
                    .build()
            }
            .crossfade(false)
            .build()
        Coil.setImageLoader(loader)
        AppLog.i("[App] 缩略图加载器已装配（内存 20% / 磁盘 256MB）")
        // 内存缓存的实际上限取决于 memoryClass，按实测值记录，别再靠估算
        AppLog.i("[Coil] memCacheMax=${(loader.memoryCache?.maxSize ?: 0) / 1024 / 1024}MB")
    }

    companion object {
        lateinit var context: Context
            private set
    }
}

/** 手写依赖容器：全局单例都从这里拿，避免各处 new。 */
class AppContainer(context: Context) {
    val albums = AlbumStore(context.applicationContext)
    val repo = MediaStoreRepo(context.applicationContext, albums)
    val settings = SettingsStore(context.applicationContext)
    val imageRouter = ImageRouter(AvifDecoder())
    val appContext = context.applicationContext
}
