package com.agallary.util

import android.content.ContentProviderClient
import android.content.ContentResolver
import android.content.Context
import android.graphics.Matrix
import android.graphics.Point
import android.os.Bundle
import android.os.DeadObjectException
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import coil.ImageLoader
import coil.decode.DataSource
import coil.disk.DiskCache
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.request.Options
import coil.size.pxOrElse
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Coil 的 MediaStore 缩略图通道。
 *
 * 三级策略：
 * 1. `loadThumbnail`：走系统缩略图缓存（图片和视频封面都支持），只返回目标尺寸，最快；
 *    前提是传 images/media 或 video/media 的 Uri（见 MediaItem.thumbUri），files 的 Uri 拿不到系统缓存；
 * 2. 系统缩略图失败时（实测部分 ROM 的 MediaProvider 会报
 *    `Failed to create image decoder ... unimplemented`），自己用 BitmapFactory 采样解码；
 * 3. 都失败才返回 null。
 *
 * 第 2 步是必须的：Coil 选定了 Fetcher 后不会再换下一个，
 * 直接返回 null 的后果是整片网格全白 —— 这不是"降级"，是"不可用"。
 *
 * 取消：格子滑出屏幕后 Coil 会取消协程。各级解码都是阻塞调用，
 * 所以每级之前检查一次取消，并把 CancellationSignal 传给 loadThumbnail，让系统侧也能中止。
 * 取消回调必须在"开始取消"时就触发（onCancelling = true）：普通 invokeOnCompletion 要等协程
 * 完全结束才回调，而协程卡在阻塞的 loadThumbnail 里结束不了——信号永远在活干完之后才发，等于没发。
 *
 * 持久缓存（重启后不再重新生成）：Coil 2 只有 HTTP 取图器会读写 DiskCache，自定义 Fetcher 返回
 * DrawableResult 时磁盘缓存永远是空的。这里自己做：
 * · key = 请求的 diskCacheKey（th:v1:卷:id:修改时间:尺寸档位，见 thumbCacheKey），文件改了 key 就变；
 * · 命中：BitmapFactory 直接解这张小图，返回 DrawableResult；
 * · 未命中：照旧走三级策略；只有兜底档（非 system）的结果才写盘——system 档已经由 MediaProvider 持久缓存，
 *   images/video 集合 Uri 冷启动直接命中它（实测数据见 fetch() 里的注释与 docs）。
 * 测量开关：`adb shell setprop log.tag.AgallaryNoThumbDisk D` 关闭磁盘缓存（读写都跳过），用来对比冷启动耗时。
 */
@OptIn(coil.annotation.ExperimentalCoilApi::class)
class ThumbnailFetcher(
    private val context: Context,
    private val uri: Uri,
    private val options: Options,
    /** 取它的 diskCache 做持久缩略图缓存 */
    private val imageLoader: ImageLoader
) : Fetcher {

    /** 请求尺寸归到固定档位：同一张图在 3/4/5 列之间切换时能命中同一份缓存 */
    private val targetPx = bucket(options.size.width.pxOrElse { 512 }, options.size.height.pxOrElse { 512 })

    private val mime: String by lazy { runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: "" }

    @OptIn(InternalCoroutinesApi::class)
    override suspend fun fetch(): FetchResult? {
        val started = SystemClock.elapsedRealtime()
        val key = options.diskCacheKey
        val disk: DiskCache? = if (diskEnabled && key != null) imageLoader.diskCache else null
        if (disk != null && options.diskCachePolicy.readEnabled) {
            // 命中：自己用 BitmapFactory 解这张小 JPEG（几毫秒）。不交给 Coil 的解码链（SourceResult）：
            // 实测那条路（EXIF 读取 + 硬件位图分配 + 解码信号量）端到端 p50 165ms，比系统缩略图还慢。
            readDisk(disk, key!!)?.let { bmp ->
                ThumbStats.diskHit(key, SystemClock.elapsedRealtime() - started)
                bmp.prepareToDraw()
                return DrawableResult(
                    drawable = BitmapDrawable(context.resources, bmp),
                    isSampled = true,
                    dataSource = DataSource.DISK
                )
            }
        }
        val signal = CancellationSignal()
        // onCancelling = true：协程一进入 Cancelling 就在取消方线程同步回调，阻塞中的 loadThumbnail
        // 能立刻收到信号（系统侧在解码回调里 throwIfCanceled），早点让出缩略图线程给屏幕上的格子。
        // invokeImmediately = true：注册时已经在取消中则当场回调。
        val handle = coroutineContext.job.invokeOnCompletion(onCancelling = true, invokeImmediately = true) {
            if (it != null) signal.cancel()
        }
        var tier = "system"
        val bitmap = try {
            systemThumbnail(signal) ?: run {
                coroutineContext.ensureActive()
                if (isVideoUri()) {
                    // 视频：platformDecode/sampledDecode 对 mp4 必然失败，还要白开两三次文件，直接抽帧
                    tier = "videoFrame"; videoFrame()
                } else {
                    tier = "platform"
                    platformDecode() ?: run {
                        coroutineContext.ensureActive()
                        tier = "sampled"; sampledDecode()
                    } ?: run {
                        coroutineContext.ensureActive()
                        tier = "videoFrame"; videoFrame()
                    }
                }
            }
        } finally {
            handle.dispose()
            // 解码期间协程被取消：统计信号是否已经发出（旧写法这里永远是 false：回调要等协程结束才跑）
            if (AppLog.verbose && !coroutineContext.isActive) ThumbStats.cancelled(signal.isCanceled)
        }
        if (bitmap == null) {
            coroutineContext.ensureActive()
            AppLog.w("[Thumb] 缩略图失败：$uri")
            return null
        }
        // 只缓存"兜底解码"出来的缩略图：system 档本身就是 MediaProvider 的持久缓存，
        // 实测（benchmark 包冷启动）系统档 fetch 12–14ms，自家磁盘命中 20–22ms、端到端 p50 34–47ms vs 42ms，
        // 再存一份没有收益还白占几百 MB；兜底档（JXL/TIFF/SVG、系统缩略图失败、视频抽帧）每次都要整图解码，才值得存。
        if (disk != null && tier != "system" && options.diskCachePolicy.writeEnabled) {
            // 写盘不占加载时间：交给后台单线程，队列满了就丢（下次生成时再写）
            val k = key!!
            val px = targetPx
            DiskIo.diskWriter.execute { DiskIo.writeDisk(disk, k, bitmap, px) }
        }
        ThumbStats.generated(tier, SystemClock.elapsedRealtime() - started)
        // 在 IO 线程上预先准备绘制（触发异步纹理上传），避免首帧上屏时卡在 RenderThread
        bitmap.prepareToDraw()
        if (AppLog.verbose && sampleCounter.incrementAndGet() % 20 == 0) {
            AppLog.d(
                "[Thumb] tier=$tier mime=$mime cfg=${bitmap.config} ${bitmap.width}x${bitmap.height} " +
                    "reqPx=$targetPx took=${SystemClock.elapsedRealtime() - started}ms cancelled=${signal.isCanceled} uri=$uri"
            )
        }
        return DrawableResult(
            drawable = BitmapDrawable(context.resources, bitmap),
            isSampled = true,
            dataSource = DataSource.DISK
        )
    }

    /** 读持久缓存：快照打开期间读完再关，避免读到一半被 LRU 清掉 */
    private fun readDisk(disk: DiskCache, key: String): Bitmap? {
        val snapshot = runCatching { disk.openSnapshot(key) }.getOrNull() ?: return null
        return try {
            val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
            BitmapFactory.decodeFile(snapshot.data.toFile().path, opts)
        } catch (t: Throwable) {
            null
        } finally {
            runCatching { snapshot.close() }
        }
    }

    private object DiskIo {
        /**
         * 写持久缓存的后台线程：单线程、低优先级、有界队列（满了丢弃）。
         * 快速甩动几千张时不会把位图引用堆在队列里撑爆内存。
         */
        internal val diskWriter = java.util.concurrent.ThreadPoolExecutor(
            1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
            java.util.concurrent.ArrayBlockingQueue(48),
            { r -> Thread(r, "ThumbDiskWriter").apply { priority = Thread.MIN_PRIORITY; isDaemon = true } },
            java.util.concurrent.ThreadPoolExecutor.DiscardPolicy()
        )

        /**
         * 写持久缓存。短边超过档位 15% 以上先缩到档位（系统缩略图常给 480×640 应付 384 档），
         * 一张 384 档 JPEG 约 15–30KB，1.2 万张约 300MB，在 512MB 预算内。带透明通道的存 PNG。
         */
        @OptIn(coil.annotation.ExperimentalCoilApi::class)
        internal fun writeDisk(disk: DiskCache, key: String, bitmap: Bitmap, targetPx: Int) {
            val editor = runCatching { disk.openEditor(key) }.getOrNull() ?: return
            try {
                val short = minOf(bitmap.width, bitmap.height)
                val toWrite = if (short > targetPx * 1.15f) {
                    val r = targetPx.toFloat() / short
                    Bitmap.createScaledBitmap(
                        bitmap,
                        (bitmap.width * r).toInt().coerceAtLeast(1),
                        (bitmap.height * r).toInt().coerceAtLeast(1),
                        true
                    )
                } else bitmap
                val alpha = toWrite.hasAlpha()
                java.io.BufferedOutputStream(java.io.FileOutputStream(editor.data.toFile()), 32 * 1024).use { out ->
                    toWrite.compress(
                        if (alpha) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG,
                        85,
                        out
                    )
                }
                if (toWrite !== bitmap) toWrite.recycle()
                editor.commit()
                ThumbStats.written()
            } catch (t: Throwable) {
                runCatching { editor.abort() }
                AppLog.w("[Thumb] 写磁盘缓存失败：${t.message}")
            }
        }
    }

    private fun isVideoUri(): Boolean =
        uri.pathSegments.contains("video") || mime.startsWith("video/")

    private fun systemThumbnail(signal: CancellationSignal): Bitmap? = runCatching {
        SystemThumbs.load(context, uri, targetPx, signal)
    }.getOrNull()

    /**
     * MediaProvider 缩略图，等价于 ContentResolver.loadThumbnail，但针对网格做了三处改动（profile 依据见
     * tmp/20261121-verify/4-profile）：
     * 1. 解码到"盖满档位"的尺寸（setTargetSize，短边 = 档位）：系统缓存的缩略图是 640×480，loadThumbnail 原样返回，
     *    384 档只需要 512×384，像素少 1/3，RenderThread 上传和 native 分配触发的 GC 都跟着少；
     * 2. 旋转过的图（EXIF 方向经 extras 传回）按平台做法旋转；
     * 3. 复用一个 unstable ContentProviderClient：loadThumbnail 每次 acquire/release provider，
     *    6 个缩略图线程在 ActivityThread 的 provider 锁上一次甩动累计排队约 500ms。MediaProvider 进程死掉时重新获取一次。
     */
    private object SystemThumbs {
        /** ContentResolver.EXTRA_ORIENTATION（@hide）：MediaProvider 用它把 EXIF 方向随缩略图一起传回 */
        private const val EXTRA_ORIENTATION = "android.content.extra.ORIENTATION"
        @Volatile private var client: ContentProviderClient? = null

        private fun client(context: Context): ContentProviderClient? = client ?: synchronized(this) {
            client ?: context.applicationContext.contentResolver
                .acquireUnstableContentProviderClient(MediaStore.AUTHORITY)
                .also { client = it }
        }

        private fun drop(c: ContentProviderClient) = synchronized(this) {
            if (client === c) client = null
            runCatching { c.close() }
        }

        fun load(context: Context, uri: Uri, px: Int, signal: CancellationSignal): Bitmap? {
            if (uri.authority != MediaStore.AUTHORITY) {
                return context.contentResolver.loadThumbnail(uri, Size(px, px), signal)
            }
            val c = client(context) ?: return context.contentResolver.loadThumbnail(uri, Size(px, px), signal)
            return try {
                decode(c, uri, px, signal)
            } catch (e: DeadObjectException) {
                // MediaProvider 重启过：丢掉旧 client 重来一次
                drop(c)
                decode(client(context) ?: return null, uri, px, signal)
            }
        }

        private fun decode(c: ContentProviderClient, uri: Uri, px: Int, signal: CancellationSignal): Bitmap {
            val opts = Bundle().apply { putParcelable(ContentResolver.EXTRA_SIZE, Point(px, px)) }
            var orientation = 0
            val source = ImageDecoder.createSource {
                val afd = c.openTypedAssetFile(uri, "image/*", opts, signal)
                    ?: throw java.io.FileNotFoundException("no thumbnail: $uri")
                orientation = afd.extras?.getInt(EXTRA_ORIENTATION, 0) ?: 0
                afd
            }
            val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                signal.throwIfCanceled()
                val w = info.size.width
                val h = info.size.height
                val s = px.toFloat() / minOf(w, h)
                if (s < 1f) {
                    decoder.setTargetSize((w * s).roundToInt().coerceAtLeast(1), (h * s).roundToInt().coerceAtLeast(1))
                }
                // 软件位图：试过 ALLOCATOR_HARDWARE（上传挪到解码线程），模拟器上每张硬件位图都走 goldfish 管道分配
                // gralloc 缓冲，甩动掉帧从 10% 涨到 75%，连系统设置的帧率都被拖垮（tmp/20261121-verify/5-jank-fix s4），
                // 没有真机数据之前不用
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            if (orientation == 0) return bitmap
            val m = Matrix().apply { setRotate(orientation.toFloat(), bitmap.width / 2f, bitmap.height / 2f) }
            return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, false)
        }
    }

    /**
     * 平台 ImageDecoder 通道（API 28+），支持 AVIF / HEIF 等 BitmapFactory 认不出的格式。
     * 关键是 setTargetSampleSize：真机上大量 8192×6144 的 AVIF，直接解码会吃掉几百 MB 内存，
     * 缩略图只需要 512px，必须让解码器自己降采样。
     */
    private fun platformDecode(): Bitmap? = runCatching {
        if (Build.VERSION.SDK_INT < 28) return null
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            var scale = 1
            while (info.size.width / (scale * 2) >= targetPx && info.size.height / (scale * 2) >= targetPx) {
                scale *= 2
            }
            if (scale > 1) decoder.setTargetSampleSize(scale)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = false
        }
    }.getOrNull()

    /** 视频封面：某些 ROM 的 loadThumbnail 对视频会失败，用 MediaMetadataRetriever 兜底 */
    private fun videoFrame(): Bitmap? = runCatching {
        if (!mime.startsWith("video/")) return null
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(context, uri)
            val frame = mmr.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
            val maxSide = max(frame.width, frame.height)
            if (maxSide <= targetPx) frame
            else {
                val ratio = targetPx.toFloat() / maxSide
                Bitmap.createScaledBitmap(
                    frame,
                    (frame.width * ratio).toInt().coerceAtLeast(1),
                    (frame.height * ratio).toInt().coerceAtLeast(1),
                    true
                )
            }
        } finally {
            runCatching { mmr.release() }
        }
    }.getOrNull()

    private fun sampledDecode(): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetPx && bounds.outHeight / (sample * 2) >= targetPx) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = max(1, sample)
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        }
    }.getOrNull()

    class Factory(private val context: Context) : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            if (data.scheme != "content") return null
            return ThumbnailFetcher(context, data, options, imageLoader)
        }
    }

    companion object {
        private val BUCKETS = intArrayOf(192, 256, 384, 512)
        private val sampleCounter = AtomicInteger(0)

        /** 测量用开关：setprop log.tag.AgallaryNoThumbDisk D 时不读不写磁盘缓存（进程启动时读一次） */
        val diskEnabled: Boolean by lazy {
            val off = android.util.Log.isLoggable("AgallaryNoThumbDisk", android.util.Log.DEBUG)
            AppLog.i("[Thumb] 持久缓存${if (off) "已关闭（测量开关）" else "开启"}")
            !off
        }

        /** 取不小于请求边长的最小档位；超过 512 也只给 512（缩略图不需要更大） */
        fun bucket(w: Int, h: Int): Int {
            val need = max(w, h).coerceAtLeast(1)
            return BUCKETS.firstOrNull { it >= need } ?: BUCKETS.last()
        }

        /**
         * 一次性探针：同一个 id 分别用 files Uri 和 images Uri 取系统缩略图的耗时。
         * 只在 debug 包启动后跑一次，用来确认"换集合 Uri"到底省了多少。
         */
        fun probeOnce(context: Context, filesUri: Uri, imagesUri: Uri) {
            if (!AppLog.verbose) return
            fun time(u: Uri): String {
                val t0 = SystemClock.elapsedRealtime()
                val ok = runCatching { context.contentResolver.loadThumbnail(u, Size(384, 384), null) }.isSuccess
                return "${SystemClock.elapsedRealtime() - t0}ms${if (ok) "" else "(fail)"}"
            }
            // 粗测，只跑一次：先 images 后 files（先跑的一方可能吃到冷缓存，结论看量级即可）
            val i1 = time(imagesUri); val f1 = time(filesUri)
            AppLog.d("[Thumb] probe files=$f1 images=$i1 (files=$filesUri images=$imagesUri)")
        }
    }
}

/**
 * 缩略图来源统计（冷启动对比用）：内存命中 / 磁盘缓存命中 / 现场生成（按档位统计端到端耗时）。
 * 每 20 次加载打一行 `[Thumb] stats ...`，不随每张图打日志。
 *
 * 只在 AppLog.verbose（debug 包且日志开）时采样：loaded() 在主线程（格子的 LaunchedEffect）上调用，
 * 正式版一律不做。样本只留最近 [WINDOW] 个（环形缓冲），分位数在单独的低优先级线程上算，主线程只做几次原子操作。
 */
object ThumbStats {
    private const val WINDOW = 512
    /** 磁盘命中 key 的上限：命中后请求被取消就不会被 consume，超过上限整体清掉，防止慢慢涨 */
    private const val MAX_DISK_KEYS = 256

    private val memHits = AtomicInteger(0)
    private val diskHits = AtomicInteger(0)
    private val diskMs = AtomicLong(0)
    private val genCount = AtomicInteger(0)
    private val genMs = AtomicLong(0)
    private val genFetchMs = AtomicLong(0)
    private val tiers = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()
    private val loads = AtomicInteger(0)
    private val diskSamples = Ring(WINDOW)
    private val genSamples = Ring(WINDOW)

    private val diskKeys = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val diskFetchMs = AtomicLong(0)
    private val writes = AtomicInteger(0)
    private val cancelledInFlight = AtomicInteger(0)
    private val cancelSignalled = AtomicInteger(0)

    /** 定长环形缓冲：只留最近 n 个样本 */
    private class Ring(n: Int) {
        private val buf = LongArray(n)
        private var count = 0
        private var next = 0

        @Synchronized
        fun add(v: Long) {
            buf[next] = v
            next = (next + 1) % buf.size
            if (count < buf.size) count++
        }

        @Synchronized
        fun snapshot(): LongArray = buf.copyOf(count)
    }

    /** 统计后台线程：分位数排序不放在主线程 */
    private val statsExecutor = java.util.concurrent.ThreadPoolExecutor(
        1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
        java.util.concurrent.ArrayBlockingQueue(2),
        { r -> Thread(r, "ThumbStats").apply { priority = Thread.MIN_PRIORITY; isDaemon = true } },
        java.util.concurrent.ThreadPoolExecutor.DiscardPolicy()
    )

    fun memoryHit() { if (AppLog.verbose) memHits.incrementAndGet() }

    /** fetcher 内部：持久缓存命中（只含读文件+解码） */
    fun diskHit(key: String, ms: Long) {
        if (!AppLog.verbose) return
        if (diskKeys.size >= MAX_DISK_KEYS) diskKeys.clear()
        diskKeys += key
        diskFetchMs.addAndGet(ms)
    }

    /** 网格侧取走"这个 key 是不是磁盘命中" */
    fun consumeDiskHit(key: String): Boolean = AppLog.verbose && diskKeys.remove(key)

    fun written() { if (AppLog.verbose) writes.incrementAndGet() }

    /** fetcher 内部：解码期间协程被取消（格子已滑出屏幕）；signalled = CancellationSignal 当时已发出 */
    fun cancelled(signalled: Boolean) {
        cancelledInFlight.incrementAndGet()
        if (signalled) cancelSignalled.incrementAndGet()
    }

    /** fetcher 内部：现场生成一张（含写盘）的耗时 */
    fun generated(tier: String, ms: Long) {
        if (!AppLog.verbose) return
        tiers.getOrPut(tier) { AtomicInteger(0) }.incrementAndGet()
        genFetchMs.addAndGet(ms)
    }

    /** 网格侧（主线程）：一次 execute() 的端到端耗时（含排队与解码），fromDisk = 结果来自持久缓存 */
    fun loaded(fromDisk: Boolean, ms: Long) {
        if (!AppLog.verbose) return
        if (fromDisk) { diskHits.incrementAndGet(); diskMs.addAndGet(ms); diskSamples.add(ms) }
        else { genCount.incrementAndGet(); genMs.addAndGet(ms); genSamples.add(ms) }
        if (loads.incrementAndGet() % 20 == 0) statsExecutor.execute { log("periodic") }
    }

    private fun p(sorted: LongArray, q: Double): Long =
        if (sorted.isEmpty()) 0 else sorted[((sorted.size - 1) * q).toInt()]

    fun log(reason: String) {
        if (!AppLog.verbose) return
        val d = diskHits.get()
        val g = genCount.get()
        val ds = diskSamples.snapshot().also { it.sort() }
        val gs = genSamples.snapshot().also { it.sort() }
        AppLog.i(
            "[Thumb] stats($reason) mem=${memHits.get()} disk=$d avg=${if (d > 0) diskMs.get() / d else 0}ms " +
                "p50=${p(ds, 0.5)} p90=${p(ds, 0.9)} | gen=$g avg=${if (g > 0) genMs.get() / g else 0}ms " +
                "p50=${p(gs, 0.5)} p90=${p(gs, 0.9)} fetchAvg=${if (g > 0) genFetchMs.get() / g else 0}ms " +
                "diskFetchAvg=${if (d > 0) diskFetchMs.get() / d else 0}ms written=${writes.get()} " +
                "cancelledInFlight=${cancelledInFlight.get()}(signalled=${cancelSignalled.get()}) " +
                "tiers=${tiers.mapValues { it.value.get() }} diskEnabled=${ThumbnailFetcher.diskEnabled} " +
                "(p50/p90 取最近 $WINDOW 次)"
        )
    }
}
