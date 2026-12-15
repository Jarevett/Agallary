package com.agallary.util

import android.content.ContentProviderClient
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Point
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.DeadObjectException
import android.os.Environment
import android.os.OperationCanceledException
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import coil3.BitmapImage
import coil3.Extras
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.disk.DiskCache
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.imageLoader
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.request.SuccessResult
import coil3.size.Precision
import coil3.size.pxOrElse
import coil3.toAndroidUri
import com.agallary.BuildConfig
import com.agallary.data.MediaItem
import com.agallary.data.thumbUri
import com.agallary.decode.AvifItemExtractor
import com.agallary.decode.AvifProbe
import com.agallary.decode.AvifTiledRegionDecoder
import com.agallary.decode.DeviceCapabilities
import com.agallary.decode.GlFrameReader
import com.agallary.decode.HeicDecoder
import com.agallary.decode.NativeSelfTest
import com.agallary.decode.RawDecoder
import com.agallary.decode.SoftwareDecoders
import com.agallary.decode.SystemDecoder
import com.agallary.decode.TiffDecoder
import com.agallary.format.FormatSniffer
import com.agallary.format.ImageFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FileWriter
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.Semaphore as JSemaphore
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Coil 高性能缩略图通道（需求 #21）：
 *
 * 1. **音频直接跳过**：音频不解码任何缩略图，由网格直接绘制音频符号占位。
 * 2. **双通道并发 + 全量应用本地缓存（`cacheDir/thumbs_v2`，1GB）**：
 *    - 极速缓存读取通道：命中 `thumbs_v2` 直接用 `BitmapFactory`（优先 `RGB_565`，带透明自动升级 `ARGB_8888`）解小图，
 *      不占用生成信号量，12 路并行飞速出图，不走 MediaProvider 跨进程 IPC；
 *    - 首次生成/兜底通道：由信号量限流（常规 6 路 / 重型软解与视频抽帧 2 路），避免大图软解堵死缓存读取；
 *    - **全量落盘**：系统缩略图、平台解码、采样解码、自研全格式兜底、视频抽帧产出的所有非隐私缩略图，
 *      均由后台双线程低优先级异步写入 `thumbs_v2`（15-25KB JPEG 或透明 PNG），下次滑过或冷启动零 IPC 秒出。
 * 3. **全格式自制缩略图兜底链**：
 *    SystemThumbs → 视频抽帧 → 平台 ImageDecoder → BitmapFactory 采样 →
 *    项目自研解码器（SVG / TIFF / RAW / JPEG XL / AVIF / HEIC / WebP / BMP）→ 视频抽帧兜底。
 * 4. **隐私安全**：`vault://` 及 `cacheDir/vault_tmp/` 下的加密隐藏媒体缩略图只就地解码，绝不写入共享持久化磁盘缓存。
 */
class ThumbnailFetcher(
    private val context: Context,
    private val uri: Uri,
    private val options: Options,
    private val imageLoader: ImageLoader,
    private val overrideTargetPx: Int = 0,
    private val overrideKind: String? = null,
    private val overrideMime: String? = null,
    private val overrideName: String? = null,
    private val hintWidth: Int = 0,
    private val hintHeight: Int = 0,
    private val overridePath: String? = null
) : Fetcher {

    /** 请求尺寸归到固定档位：3/4/5 列切换时复用同一份缓存 */
    private val targetPx = if (overrideTargetPx > 0) overrideTargetPx
    else bucket(options.size.width.pxOrElse { 512 }, options.size.height.pxOrElse { 512 })

    private val mime: String by lazy {
        overrideMime?.takeIf { it.isNotBlank() }
            ?: if (uri.scheme == "content") runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: ""
            else ""
    }

    private val ext: String by lazy {
        val fromName = overrideName?.substringAfterLast('/')?.substringAfterLast('.', "")?.lowercase().orEmpty()
        if (fromName.isNotEmpty() && fromName != overrideName?.lowercase()) fromName
        else {
            val raw = (uri.lastPathSegment ?: uri.path ?: "").substringAfterLast('/')
            if ('.' in raw) raw.substringAfterLast('.', "").lowercase() else ""
        }
    }

    private val isVaultUri: Boolean
        get() = uri.scheme == "vault" || (uri.scheme == "file" && (uri.path?.contains("/vault_tmp/") == true))

    private fun isCancelled(signal: CancellationSignal?): Boolean =
        (signal != null && signal.isCanceled) || Thread.currentThread().isInterrupted

    @OptIn(InternalCoroutinesApi::class)
    override suspend fun fetch(): FetchResult? {
        // 音频不解码缩略图（需求 #21）
        if (isAudioUri()) return null
        // 进程级坏视频负缓存：近期已确认无法解码出帧的视频直接 O(1) 返回，杜绝滚动反复触发 893ms MediaCodec 失败重试
        if (isVideoUri() && isFailedVideo(uri)) return null

        val started = SystemClock.elapsedRealtime()
        val key = options.diskCacheKey

        // 加密隐藏媒体缩略图：仅从私有临时文件就地读取，绝不写入公共 thumbs_v2 磁盘缓存
        if (isVaultUri) {
            val bmp = decodeVaultThumb() ?: return null
            bmp.prepareToDraw()
            return ImageFetchResult(
                image = bmp.asImage(),
                isSampled = true,
                dataSource = DataSource.DISK
            )
        }

        val disk: DiskCache? = if (diskEnabled && key != null) imageLoader.diskCache else null

        // ---------------- 通道 A：本地持久缓存极速读取（优先无锁 thumbs_v3 单文件金字塔，回退 thumbs_v2，12 路全速） ----------------
        if (diskEnabled && key != null && options.diskCachePolicy.readEnabled) {
            val pyrHit = ThumbPyrStore.mediaKeyFromCacheKey(key)?.let { mediaKey ->
                ThumbPyrStore.readTierByMediaKey(context, mediaKey, targetPx)
            }
            if (pyrHit != null) {
                Thumbnails.rememberKey(uri, key)
                ThumbStats.diskHit(key, SystemClock.elapsedRealtime() - started)
                pyrHit.prepareToDraw()
                return ImageFetchResult(
                    image = pyrHit.asImage(),
                    isSampled = true,
                    dataSource = DataSource.DISK
                )
            }
            if (disk != null) {
                readDiskWithHigherFallback(disk, key, targetPx)?.let { bmp ->
                    Thumbnails.rememberKey(uri, key)
                    ThumbStats.diskHit(key, SystemClock.elapsedRealtime() - started)
                    bmp.prepareToDraw()
                    return ImageFetchResult(
                        image = bmp.asImage(),
                        isSampled = true,
                        dataSource = DataSource.DISK
                    )
                }
            }
        }

        // ---------------- 通道 B：首次生成 / 全格式自制兜底（受生成信号量限流） ----------------
        val signal = CancellationSignal()
        val handle = coroutineContext.job.invokeOnCompletion(onCancelling = true, invokeImmediately = true) {
            if (it != null) signal.cancel()
        }
        var tier = "system"
        var customFormatLabel: String? = null
        val bitmap = try {
            genSemaphore.withPermit {
                coroutineContext.ensureActive()
                // 实时网格浏览保护（v1.5.10）：对非 .avif 扩展名图片进入 SystemThumbs/platformDecode 前，
                // 0.05ms 嗅探前 64 字节魔数，拦截伪装成 .jpg 的真实 AVIF，彻底杜绝滑时间轴踩 4–8s HeifDecoderImpl 坑！
                val sniffedForLive: ImageFormat? = if (
                    !isAvifHint() && !isVideoUri() && !isAudioUri() &&
                    !isCustomFormatByHint() && !isRawHint()
                ) {
                    sniffFormat64()
                } else null

                if (isAvifHint() || sniffedForLive == ImageFormat.AVIF) {
                    tier = "custom"
                    customFormatLabel = "AVIF"
                    heavySemaphore.withPermit {
                        coroutineContext.ensureActive()
                        decodeAvifThumbSafe(signal, null)
                    }
                } else {
                    val skipSystem = uri.scheme != "content" ||
                        uri.authority != MediaStore.AUTHORITY ||
                        isCustomFormatByHint() ||
                        isHugeImageHint()
                    val rawSys = if (!skipSystem) systemThumbnail(signal) else null
                    // 视频若系统首帧纯黑（如黑场淡入），尝试抽非黑关键帧替换
                    val sys = if (rawSys != null && isVideoUri() && isNearlyBlack(rawSys)) {
                        coroutineContext.ensureActive()
                        val better = heavySemaphore.withPermit {
                            coroutineContext.ensureActive()
                            videoFrame(preferMid = true, signal = signal)
                        }
                        if (better != null && !isNearlyBlack(better)) {
                            rawSys.recycle()
                            tier = "videoFrame"
                            better
                        } else {
                            better?.recycle()
                            rawSys
                        }
                    } else {
                        rawSys
                    }
                    sys ?: run {
                        coroutineContext.ensureActive()
                        if (isVideoUri()) {
                            tier = "videoFrame"
                            heavySemaphore.withPermit {
                                coroutineContext.ensureActive()
                                videoFrame(preferMid = false, signal = signal)
                            }
                        } else if (isHugeImageHint() && !isCustomFormatByHint()) {
                            tier = "sampled"
                            sampledDecode(signal) ?: run {
                                coroutineContext.ensureActive()
                                tier = "platform"
                                heavySemaphore.withPermit {
                                    coroutineContext.ensureActive()
                                    platformDecode(signal)
                                }
                            } ?: run {
                                coroutineContext.ensureActive()
                                tier = "custom"
                                heavySemaphore.withPermit {
                                    coroutineContext.ensureActive()
                                    val (bmp, label) = customDecode(signal)
                                    customFormatLabel = label
                                    bmp
                                }
                            }
                        } else {
                            val plat = if (!isCustomFormatByHint()) {
                                tier = "platform"
                                platformDecode(signal)
                            } else null
                            plat ?: run {
                                coroutineContext.ensureActive()
                                val samp = if (!isCustomFormatByHint()) {
                                    tier = "sampled"
                                    sampledDecode(signal)
                                } else null
                                samp ?: run {
                                    coroutineContext.ensureActive()
                                    tier = "custom"
                                    heavySemaphore.withPermit {
                                        coroutineContext.ensureActive()
                                        val (bmp, label) = customDecode(signal)
                                        customFormatLabel = label
                                        bmp
                                    }
                                } ?: run {
                                    if (isDefinitelyImage()) null
                                    else {
                                        coroutineContext.ensureActive()
                                        tier = "videoFrame"
                                        heavySemaphore.withPermit {
                                            coroutineContext.ensureActive()
                                            videoFrame(preferMid = false, signal = signal)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            handle.dispose()
            if (AppLog.verbose && !coroutineContext.isActive) ThumbStats.cancelled(signal.isCanceled)
        }

        if (bitmap == null) {
            coroutineContext.ensureActive()
            AppLog.w("[Thumb] 缩略图失败：$uri (mime=$mime ext=$ext)")
            return null
        }

        val elapsed = SystemClock.elapsedRealtime() - started
        if (tier == "custom" || tier == "videoFrame") {
            AppLog.i(
                "[Thumb] custom-fallback tier=$tier format=${customFormatLabel ?: ext} " +
                    "${bitmap.width}x${bitmap.height} took=${elapsed}ms uri=$uri"
            )
        }

        // 全量持久化落盘（优先无锁写入 thumbs_v3 统一金字塔缓存，非 th:v2 键回退 thumbs_v2）：
        // 下次滑过、重启或点击「一键生成全部缩略图」均可 O(1) 命中并 100% 跳过重复解码
        if (diskEnabled && key != null && options.diskCachePolicy.writeEnabled) {
            val k = key
            val px = targetPx
            val opaqueHint = isOpaqueMediaFormat(
                isVideo = isVideoUri(),
                mime = mime,
                nameOrExt = overrideName ?: ext
            )
            DiskIo.scheduleWrite(context.applicationContext, disk, k, bitmap, px, opaqueHint)
        }

        if (key != null) Thumbnails.rememberKey(uri, key)
        ThumbStats.generated(tier, elapsed)
        bitmap.prepareToDraw()
        if (AppLog.verbose && sampleCounter.incrementAndGet() % 20 == 0) {
            AppLog.d(
                "[Thumb] tier=$tier mime=$mime cfg=${bitmap.config} ${bitmap.width}x${bitmap.height} " +
                    "reqPx=$targetPx took=${elapsed}ms cancelled=${signal.isCanceled} uri=$uri"
            )
        }
        return ImageFetchResult(
            image = bitmap.asImage(),
            isSampled = true,
            dataSource = DataSource.DISK
        )
    }

    /**
     * 专供 [ThumbPrebuilder] 多核计算线程池使用的同步阻塞解码入口（v1.5.7 全格式满核无锁直解）：
     * - 全链路透传 [signal] 与 [stage]（供自适应 10s/20s 共享 watchdog 诊断与即时中断）；
     * - **彻底移除一刀切的 `prebuildHeavySem(2)`**：
     *   - 常规静态图（JPEG / PNG / WebP / BMP / GIF，含 200MP JPEG）：零 MediaProvider IPC，全部核心直解；
     *   - **AVIF**：常规单帧（≤20MP）在全部计算核心上满核并发解码（API 31+ 原生自检通过时优先硬件 ImageDecoder，
     *     否则多核 `ThreadLocal<Coder>` 并发 `RGB_565` 降采样）；仅 >20MP 巨幅单帧或 >12MP Grid 走 `giantNativeSem(2)`；
     *   - **HEIC / HEIF**：全部核心直接走本进程 `ImageDecoder`（本地 File 零 IPC）→ 无锁回退 `HeicDecoder`；
     *   - **RAW（DNG/CR2/NEF/ARW/RAF…）**：优先无锁零拷贝提取内嵌 JPEG 预览图（比 LibRaw 快 50×），无预览才走 `RawLock`；
     *   - **TIFF / JXL / SVG**：全部优先本地 File 零 IPC 且在全部计算核心满载并行（纯 TIFF 直走无锁 `TiffDecoder`，绝不抢 `RawLock`）；
     *   - **视频**：并发提升至 `(cores / 2).coerceIn(3, 6)`，跳过慢速 MediaProvider 缩略图 IPC，直开本地 `File(path)` 优先
     *     `getScaledFrameAtTime(-1L, OPTION_CLOSEST_SYNC, 512, 512)` 一次出帧！
     */
    /** 轻量级单图解码诊断轨迹（供 v1.5.9 PrebuildDiagLog 定位 FUSE 阻塞 / 锁等待 / 子阶段耗时） */
    internal class DecodeTrace(
        var localFileHit: Boolean = false,
        var lockWaitMs: Long = 0L,
        var finalStage: String = "",
        var openMs: Long = -1L,
        var hdrMs: Long = -1L,
        var pixMs: Long = -1L,
        var exifMs: Long = -1L,
        var sysMs: Long = -1L,
        var mmrMs: Long = -1L,
        var codecMs: Long = -1L
    ) {
        fun formatSub(): String {
            val sb = StringBuilder(48)
            fun add(k: String, v: Long) {
                if (v >= 0L) {
                    if (sb.isNotEmpty()) sb.append(',')
                    sb.append(k).append(':').append(v)
                }
            }
            add("open", openMs)
            add("hdr", hdrMs)
            add("pix", pixMs)
            add("exif", exifMs)
            add("sys", sysMs)
            add("mmr", mmrMs)
            add("codec", codecMs)
            return if (sb.isEmpty()) "-" else sb.toString()
        }
    }

    /**
     * 单次预生成会话的自适应运行时反馈状态（v1.5.10）：
     * - 视频 MMR 熔断：单次耗时 ≥2500ms 失败或连续失败 2 次 → 本轮直接跳过 `videoMmr` 走 `videoCodec`；
     * - 视频按 MIME 拉黑慢/失效 `SystemThumbs`（如 MKV 改名 `.mp4` 的 `video/x-matroska` 卡 3s 返回 null → 直走 `videoCodec`）；
     * - HEIC `ImageDecoder` 4s 坑熔断：耗时 ≥1000ms 或失败 → 后续优先 `heicSys` → `heicSoft`；
     * - 伪装 AVIF 首次发现打点（`MODE detected disguised AVIF ...`）；
     * - 大图 SystemThumbs 慢保护 + 旧照片区 0%-CPU FUSE 阻塞自适应绕行（仅针对真实 FUSE 阻塞或真光栅图，绝不被伪装 AVIF 误触发）。
     */
    internal class PrebuildRuntimeHints(
        private val onModeEvent: ((String) -> Unit)? = null
    ) {
        val mmrConsecutiveSlowFails = AtomicInteger(0)
        val mmrConsecutiveFails = AtomicInteger(0)
        val mmrCircuitOpen = AtomicBoolean(false)

        val sysVideoBrokenMimes: MutableSet<String> = ConcurrentHashMap.newKeySet()
        val heicImgDecBroken = AtomicBoolean(false)
        val disguisedAvifReported = AtomicBoolean(false)
        val disguisedAvifCount = AtomicInteger(0)

        val sysThumbSlowStreak = AtomicInteger(0)
        val sysThumbSlow = AtomicBoolean(false)

        val localStallStreak = AtomicInteger(0)
        val preferSysThumbForImages = AtomicBoolean(false)
        val imgSysBypassCounter = AtomicInteger(0)
        val imgSysSlowStreak = AtomicInteger(0)
        val imgSysBypassDisabled = AtomicBoolean(false)

        fun noteDisguisedAvif(ext: String, mime: String) {
            disguisedAvifCount.incrementAndGet()
            if (disguisedAvifReported.compareAndSet(false, true)) {
                emitMode(
                    "detected disguised AVIF (ext=${ext.ifBlank { "?" }}, mime=${mime.ifBlank { "?" }}) -> direct multi-core avifCoder"
                )
            }
        }

        fun emitMode(msg: String) {
            onModeEvent?.invoke(msg)
        }
    }

    /** 区分 fastLocalImageDecode 命中 / 已被魔数分流到专用解码器（即使失败也严禁再掉进 platformFb 4s 坑） / 常规未命中 */
    private sealed class FastLocalOutcome {
        class Hit(val bitmap: Bitmap, val isTrueRaster: Boolean) : FastLocalOutcome()
        object HandledNull : FastLocalOutcome()
        object Miss : FastLocalOutcome()
    }

    /** 活跃解码诊断轨迹与会话自适应状态（仅在单线程 decodeForPrebuildSync 内部读写，零并发竞争） */
    private var activeTrace: DecodeTrace? = null
    private var activeHints: PrebuildRuntimeHints? = null

    private fun isMediaStoreUri(): Boolean =
        uri.scheme == "content" && uri.authority == MediaStore.AUTHORITY

    /**
     * 专供 [ThumbPrebuilder] 多核计算线程池使用的同步阻塞解码入口（v1.5.10 魔数优先分流，彻底根治伪装 `.jpg` AVIF 8s 卡顿）：
     * - **魔数优先**：单次 `open()` 读 128KB 头部，非 `FF D8` 立即用 `FormatSniffer.detect` 识别真实魔数：
     *   伪装成 `.jpg` 的 `AVIF` / `HEIF` / `JXL` / `TIFF` / `SVG` 零二次 `open()` 直接复用当前 `fd` 进专用解码器，
     *   **彻底阻断误入 `BitmapFactory` / `ImageDecoder` / `platformFb` / `SystemThumbs` 的 4s–20s 陷阱**；
     * - **AVIF 预生成 100% 跳过 `avifImgDec`**，直走 `avifThmb` → 多核无锁 `avifCoder`（`libavif/dav1d`）；
     * - **视频**：MediaStore 视频 0 信号量直走 `videoSys`，按 MIME 拉黑 `video/x-matroska` 3s 失效，单次 ≥2.5s 即熔断 MMR；
     * - **HEIC**：先验魔数 + `heicImgDec` 1s/失败熔断切 `heicSys` → `heicSoft`；
     * - **DNG / RAW**：阶梯零大内存分配（`rawSys` → `rawExifThumb` → `rawImgDec` → 16MB 前缀扫描 → `rawLibRaw`）。
     */
    internal fun decodeForPrebuildSync(
        signal: CancellationSignal,
        stage: AtomicReference<String>,
        trace: DecodeTrace? = null,
        hints: PrebuildRuntimeHints? = null
    ): Bitmap? {
        if (isAudioUri() || isVaultUri || isCancelled(signal)) return null
        activeTrace = trace
        activeHints = hints
        return try {
            fun mark(s: String) {
                stage.set(s)
                trace?.finalStage = s
            }

            // 1. AVIF 专用满核通道（优先内嵌 thmb；预生成跳过 avifImgDec；≤20MP 无锁多核并发；>24MP Grid 走分块）
            if (isAvifHint()) {
                return decodeAvifThumbSafe(signal, stage)
            }

            // 2. RAW / DNG 专用通道：阶梯零大内存分配（rawSys → rawExifThumb → rawImgDec → 16MB 前缀预览 → rawLibRaw）
            if (isRawHint()) {
                return decodeRawThumbFast(signal, stage)
            }

            // 3. 已知自研格式（SVG / TIFF / JXL）：全部核心满载并发，不再受 Semaphore(2) 限制！
            if (isCustomFormatByHint()) {
                mark(when {
                    ext == "tif" || ext == "tiff" || mime.equals("image/tiff", ignoreCase = true) -> "tiff"
                    ext == "svg" || mime.equals("image/svg+xml", ignoreCase = true) -> "svg"
                    ext == "jxl" || mime.equals("image/jxl", ignoreCase = true) -> "jxl"
                    else -> "custom"
                })
                return customDecode(signal, stage).first
            }

            // 4. 常规静态图片（JPEG / PNG / WebP / BMP / GIF，含 50MP/200MP JPG 与伪装成 .jpg 的 AVIF/HEIF）：
            //    单次 open() + 128KB 头部魔数分流与内嵌缩略图 + 精准 FUSE 阻塞自适应绕行
            if (isFastLocalImageHint()) {
                val isMs = isMediaStoreUri()
                val hintPx = hintWidth.toLong() * hintHeight.toLong()
                if (hints != null && isMs && hints.preferSysThumbForImages.get()) {
                    val seq = hints.imgSysBypassCounter.incrementAndGet()
                    val isProbe = (seq % 128 == 0)
                    if (!isProbe) {
                        if (!hints.imgSysBypassDisabled.get()) {
                            val tSys0 = SystemClock.elapsedRealtime()
                            val sysBmp = systemThumbnail(signal)
                            val sysMs = SystemClock.elapsedRealtime() - tSys0
                            trace?.sysMs = sysMs
                            if (sysBmp != null) {
                                if (sysMs < 800L) {
                                    hints.imgSysSlowStreak.set(0)
                                } else if (hints.imgSysSlowStreak.incrementAndGet() >= 2 &&
                                    hints.imgSysBypassDisabled.compareAndSet(false, true)
                                ) {
                                    hints.emitMode("imgSysBypass slow (${sysMs}ms x2) -> fallback fastLocalFd")
                                }
                                mark("imgSysBypass")
                                return scaleDownIfNeeded(sysBmp, targetPx)
                            } else if (!isCancelled(signal) && hintPx <= 16_000_000L) {
                                // 超大 >16MP 图无系统缩略图属正常现象，不计入禁用计数
                                if (hints.imgSysSlowStreak.incrementAndGet() >= 2 &&
                                    hints.imgSysBypassDisabled.compareAndSet(false, true)
                                ) {
                                    hints.emitMode("imgSysBypass null x2 -> fallback fastLocalFd")
                                }
                            }
                            if (isCancelled(signal)) return null
                        }
                        // SystemThumbs 失败或过慢时，改走 ContentResolver.openFileDescriptor 绕开裸 FUSE 路径
                        when (val fdRes = fastLocalImageDecode(signal, stage, forceContentFd = true)) {
                            is FastLocalOutcome.Hit -> return fdRes.bitmap
                            FastLocalOutcome.HandledNull -> return null
                            FastLocalOutcome.Miss -> Unit
                        }
                        if (isCancelled(signal)) return null
                    } else {
                        // 每 128 张探针一次 fastLocalFile：若 FUSE 恢复正常则自动切回满核直解
                        val tProbe0 = SystemClock.elapsedRealtime()
                        val probeRes = fastLocalImageDecode(signal, stage, forceContentFd = false)
                        val probeMs = SystemClock.elapsedRealtime() - tProbe0
                        when (probeRes) {
                            is FastLocalOutcome.Hit -> {
                                if (probeRes.isTrueRaster && probeMs < 200L && (trace?.openMs ?: 0L) < 100L) {
                                    if (hints.preferSysThumbForImages.compareAndSet(true, false)) {
                                        hints.localStallStreak.set(0)
                                        hints.imgSysBypassDisabled.set(false)
                                        hints.imgSysSlowStreak.set(0)
                                        hints.emitMode(
                                            "probe#$seq fastLocalFile recovered (${probeMs}ms) -> restore full-core fastLocalFile"
                                        )
                                    }
                                }
                                return probeRes.bitmap
                            }
                            FastLocalOutcome.HandledNull -> return null
                            FastLocalOutcome.Miss -> if (isCancelled(signal)) return null
                        }
                    }
                } else {
                    val tLocal0 = SystemClock.elapsedRealtime()
                    val res = fastLocalImageDecode(signal, stage, forceContentFd = false)
                    val decMs = SystemClock.elapsedRealtime() - tLocal0
                    when (res) {
                        is FastLocalOutcome.Hit -> {
                            // 精准化 imgSysBypass：仅由真实 FUSE 打开阻塞（openMs>=1000ms）或真光栅图异常慢阻塞触发，绝不被伪装 AVIF 误触发
                            if (hints != null && isMs && !isCancelled(signal)) {
                                val openMs = trace?.openMs ?: 0L
                                val isRegularSize = hintPx <= 16_000_000L
                                val isStall = openMs >= 1_000L || (res.isTrueRaster && isRegularSize && decMs >= 1_500L)
                                if (isStall) {
                                    val streak = hints.localStallStreak.incrementAndGet()
                                    if (streak >= 2 && hints.preferSysThumbForImages.compareAndSet(false, true)) {
                                        hints.imgSysBypassCounter.set(0)
                                        hints.imgSysBypassDisabled.set(false)
                                        hints.imgSysSlowStreak.set(0)
                                        hints.emitMode(
                                            "fastLocalFile stall x$streak (open=${openMs}ms, dec=${decMs}ms) -> enable imgSysBypass"
                                        )
                                    }
                                } else if (res.isTrueRaster && decMs < 300L) {
                                    hints.localStallStreak.set(0)
                                }
                            }
                            return res.bitmap
                        }
                        FastLocalOutcome.HandledNull -> return null // 已被魔数分流到 AVIF/HEIF/自研解码器，严禁落入 platformFb 4s 坑！
                        FastLocalOutcome.Miss -> if (isCancelled(signal)) return null
                    }
                }

                mark("platformFb")
                if (isHugeImageHint()) {
                    withGiantNative(signal) { platformDecode(signal) }?.let { return it }
                } else {
                    platformDecode(signal)?.let { return it }
                }
                if (isCancelled(signal)) return null
                mark("customFb")
                return customDecode(signal, stage).first
            }

            // 5. HEIC / HEIF：先嗅探真实魔数避免把伪装 .heic 的 AVIF/JPEG 送错通道，再走带 1s 熔断的 HEIF 通道
            if (isHeifHint()) {
                when (sniffFormat64()) {
                    ImageFormat.AVIF -> {
                        hints?.noteDisguisedAvif(ext, mime)
                        return decodeAvifThumbSafe(signal, stage)
                    }
                    ImageFormat.JPEG, ImageFormat.PNG, ImageFormat.WEBP, ImageFormat.BMP, ImageFormat.GIF -> {
                        return when (val r = fastLocalImageDecode(signal, stage, forceContentFd = false)) {
                            is FastLocalOutcome.Hit -> r.bitmap
                            else -> null
                        }
                    }
                    else -> Unit
                }
                return decodeHeifSafePrebuild(signal, stage)
            }

            // 6. 视频（v1.5.10）：MediaStore 视频 0 信号量直走 SystemThumbs；按 MIME 拉黑 3s 失效的 video/x-matroska；
            //    兜底占 prebuildVideoSem 并带快速 MMR 熔断！
            if (isVideoUri()) {
                val normMime = mime.lowercase().trim()
                val skipSysVideo = normMime.isNotBlank() && hints?.sysVideoBrokenMimes?.contains(normMime) == true
                if (isMediaStoreUri() && !skipSysVideo) {
                    val tSys0 = SystemClock.elapsedRealtime()
                    val sysFrame = systemThumbnail(signal)
                    val sysMs = SystemClock.elapsedRealtime() - tSys0
                    trace?.sysMs = sysMs
                    if (sysFrame != null) {
                        runCatching { sysFrame.setHasAlpha(false) }
                        mark("videoSys")
                        return scaleDownIfNeeded(sysFrame, targetPx)
                    }
                    if (isCancelled(signal)) return null
                    if (hints != null && normMime.isNotBlank() && sysMs >= 1_000L) {
                        if (hints.sysVideoBrokenMimes.add(normMime)) {
                            hints.emitMode(
                                "sysVideo broken mime=$normMime (null in ${sysMs}ms) -> skip SystemThumbs, direct videoCodec"
                            )
                        }
                    }
                }
                return withPrebuildVideo(signal) {
                    videoFrame(preferMid = false, signal = signal, stage = stage, fastOneShot = true)?.also {
                        runCatching { it.setHasAlpha(false) }
                    }
                }
            }

            // 7. 其余未明确格式（如无扩展名 / mime 为空或 octet-stream）：优先进程内直解（内置魔数分流）
            when (val res = fastLocalImageDecode(signal, stage, forceContentFd = false)) {
                is FastLocalOutcome.Hit -> return res.bitmap
                FastLocalOutcome.HandledNull -> return null
                FastLocalOutcome.Miss -> Unit
            }
            if (isCancelled(signal)) return null

            mark("platformFb")
            platformDecode(signal)?.let { return it }
            if (isCancelled(signal)) return null

            mark("customFb")
            customDecode(signal, stage).first?.let { return it }
            if (isCancelled(signal)) return null

            if (isMediaStoreUri()) {
                mark("sysThumb")
                systemThumbnail(signal)?.let { return it }
            }
            if (isCancelled(signal)) return null

            if (isDefinitelyImage()) return null
            withPrebuildVideo(signal) {
                videoFrame(preferMid = false, signal = signal, stage = stage, fastOneShot = true)?.also {
                    runCatching { it.setHasAlpha(false) }
                }
            }
        } finally {
            activeTrace = null
            activeHints = null
        }
    }

    /** 带 `heicImgDec` 1s/失败自动熔断的 HEIF 预生成解码（熔断后优先 `heicSys` → `heicSoft`，避免 4s HeifDecoderImpl 卡顿） */
    private fun decodeHeifSafePrebuild(
        signal: CancellationSignal,
        stage: AtomicReference<String>,
        bytesProvider: (() -> ByteArray?)? = null
    ): Bitmap? {
        if (isCancelled(signal)) return null
        val hints = activeHints
        if (hints?.heicImgDecBroken?.get() != true) {
            stage.set("heicImgDec")
            activeTrace?.finalStage = "heicImgDec"
            val t0 = SystemClock.elapsedRealtime()
            val bmp = platformDecode(signal)
            val ms = SystemClock.elapsedRealtime() - t0
            activeTrace?.pixMs = ms
            if (bmp != null) {
                if (ms >= 1_000L && hints != null && hints.heicImgDecBroken.compareAndSet(false, true)) {
                    hints.emitMode("heicImgDec slow (${ms}ms) -> prefer heicSys -> heicSoft")
                }
                return bmp
            }
            if (isCancelled(signal)) return null
            if (hints != null && hints.heicImgDecBroken.compareAndSet(false, true)) {
                hints.emitMode("heicImgDec failed (${ms}ms) -> prefer heicSys -> heicSoft")
            }
        }
        if (isMediaStoreUri()) {
            val tSys0 = SystemClock.elapsedRealtime()
            val sysBmp = systemThumbnail(signal)
            activeTrace?.sysMs = SystemClock.elapsedRealtime() - tSys0
            if (sysBmp != null) {
                stage.set("heicSys")
                activeTrace?.finalStage = "heicSys"
                return scaleDownIfNeeded(sysBmp, targetPx)
            }
            if (isCancelled(signal)) return null
        }
        stage.set("heicSoft")
        activeTrace?.finalStage = "heicSoft"
        val bytes = bytesProvider?.invoke() ?: readBytesCapped(MAX_CUSTOM_THUMB_BYTES, signal) ?: return null
        if (isCancelled(signal)) return null
        return decodeCustomBytes(bytes, ImageFormat.HEIF, signal)
    }

    /** 仅保护真正巨幅单帧原生解码（>20MP AVIF / >50MP 非 JPEG / >24MP Grid AVIF），并记录锁等待耗时 */
    private inline fun <T> withGiantNative(signal: CancellationSignal?, block: () -> T?): T? {
        if (isCancelled(signal)) return null
        val w0 = SystemClock.elapsedRealtime()
        val acquired = try {
            giantNativeSem.tryAcquire(6_000L, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        val waitMs = SystemClock.elapsedRealtime() - w0
        if (waitMs > 0L) activeTrace?.let { it.lockWaitMs += waitMs }
        if (!acquired) return null
        return try {
            if (isCancelled(signal)) null else block()
        } finally {
            giantNativeSem.release()
        }
    }

    /** 预生成视频并发限流（(cores/2).coerceIn(3, 6)，记录信号量等待耗时供诊断日志分析） */
    private inline fun <T> withPrebuildVideo(signal: CancellationSignal?, block: () -> T?): T? {
        if (isCancelled(signal)) return null
        val w0 = SystemClock.elapsedRealtime()
        val acquired = try {
            prebuildVideoSem.tryAcquire(5_000L, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        val waitMs = SystemClock.elapsedRealtime() - w0
        if (waitMs > 0L) activeTrace?.let { it.lockWaitMs += waitMs }
        if (!acquired) return null
        return try {
            if (isCancelled(signal)) null else block()
        } finally {
            prebuildVideoSem.release()
        }
    }

    private class JpegHeadScan(
        val isJpeg: Boolean,
        val hasExif: Boolean,
        val exifCompleteInHead: Boolean,
        val exifApp1Pos: Int,
        val exifApp1End: Int,
        val reachedSos: Boolean,
        val sofW: Int,
        val sofH: Int
    )

    /** 0.01ms 零分配扫描 128KB JPEG 头部段：识别 APP1(Exif) 完整性、SOF0..3 原图尺寸与 SOS 边界 */
    private fun scanJpegHead(buf: ByteArray, len: Int): JpegHeadScan {
        if (len < 4 || (buf[0].toInt() and 0xFF) != 0xFF || (buf[1].toInt() and 0xFF) != 0xD8) {
            return JpegHeadScan(false, false, false, -1, -1, false, 0, 0)
        }
        var pos = 2
        var hasExif = false
        var exifComplete = false
        var exifApp1Pos = -1
        var exifApp1End = -1
        var reachedSos = false
        var sofW = 0
        var sofH = 0
        while (pos + 2 <= len) {
            while (pos < len && (buf[pos].toInt() and 0xFF) != 0xFF) pos++
            while (pos < len && (buf[pos].toInt() and 0xFF) == 0xFF) pos++
            if (pos >= len) break
            val marker = buf[pos].toInt() and 0xFF
            pos++
            if (marker == 0xD8 || marker == 0x01 || (marker in 0xD0..0xD7)) continue
            if (marker == 0xDA) {
                reachedSos = true
                break
            }
            if (marker == 0xD9) break
            if (pos + 2 > len) break
            val segLen = ((buf[pos].toInt() and 0xFF) shl 8) or (buf[pos + 1].toInt() and 0xFF)
            if (segLen < 2) break
            val segEnd = pos + segLen
            if (marker == 0xE1 && pos + 8 <= len &&
                buf[pos + 2] == 0x45.toByte() && buf[pos + 3] == 0x78.toByte() &&
                buf[pos + 4] == 0x69.toByte() && buf[pos + 5] == 0x66.toByte()
            ) {
                hasExif = true
                if (segEnd <= len) {
                    exifComplete = true
                    if (exifApp1Pos < 0) {
                        exifApp1Pos = pos + 2
                        exifApp1End = segEnd
                    }
                }
            } else if (sofW == 0 && (marker == 0xC0 || marker == 0xC1 || marker == 0xC2 || marker == 0xC3) &&
                pos + 7 <= len
            ) {
                sofH = ((buf[pos + 3].toInt() and 0xFF) shl 8) or (buf[pos + 4].toInt() and 0xFF)
                sofW = ((buf[pos + 5].toInt() and 0xFF) shl 8) or (buf[pos + 6].toInt() and 0xFF)
            }
            if (segEnd > len) break
            pos = segEnd
        }
        return JpegHeadScan(true, hasExif, exifComplete, exifApp1Pos, exifApp1End, reachedSos, sofW, sofH)
    }

    /**
     * 进程内零 MediaProvider 缩略图锁直解（v1.5.10 魔数优先分流 + 单次 `open()` + 128KB 头部内嵌缩略图）：
     * 1. 优先单次 `FileInputStream(path)` 直接打开本地文件（消除 3 次 FUSE `open` 与前置 `stat`/`access`）；
     * 2. 一次读入前 128KB `headBuf`：
     *    - 前 2 字节为 `FF D8`（真 JPEG）：零 `FormatSniffer` 分配，内联解析 EXIF 与大图 ≥240px 内嵌缩略图（`jpgExifThumb` 1–3ms）；
     *    - 非 `FF D8`：立即用 `FormatSniffer.detect` 识别真实魔数！伪装成 `.jpg` 的 `AVIF` / `HEIF` / `JXL` / `TIFF` / `SVG`
     *      零二次 `open()` 直接复用当前 `fd` 进专用解码器，返回 `HandledNull`/`Hit(isTrueRaster=false)`，彻底阻断误入
     *      `BitmapFactory` / `ImageDecoder` / `platformFb` 的 4s–20s 陷阱！
     * 3. 真光栅图（JPEG/PNG/WebP/BMP/GIF）复用同一个 `fd` + `Os.lseek(0)` 完成 `inJustDecodeBounds` 与采样解码；
     * 4. `forceContentFd = true` 或无直接文件权限时，单次 `openFileDescriptor` 走相同单 FD 魔数分流逻辑（`fastLocalFd`）。
     */
    private fun fastLocalImageDecode(
        signal: CancellationSignal,
        stage: AtomicReference<String>,
        forceContentFd: Boolean = false
    ): FastLocalOutcome = runCatching {
        if (isCancelled(signal)) return FastLocalOutcome.Miss

        val candidatePath = if (!forceContentFd) {
            overridePath?.takeIf { it.isNotBlank() }
                ?: options.extras[EXTRA_MEDIA_PATH]?.takeIf { it.isNotBlank() }
                ?: (if (uri.scheme == "file") uri.path?.takeIf { it.isNotBlank() } else null)
        } else null

        if (candidatePath != null) {
            stage.set("fastLocalFile")
            activeTrace?.finalStage = "fastLocalFile"
            val tOpen0 = SystemClock.elapsedRealtime()
            val fis = runCatching { FileInputStream(candidatePath) }.getOrNull()
            val openMs = SystemClock.elapsedRealtime() - tOpen0
            activeTrace?.openMs = openMs
            if (fis != null) {
                activeTrace?.localFileHit = true
                return fis.use { stream ->
                    val fd = stream.fd
                    val fileSize = runCatching { Os.fstat(fd).st_size }.getOrDefault(0L)
                    decodeFromOpenFd(fd, fileSize, signal, stage, "fastLocalFile")
                }
            }
        }

        // 无直接文件读权限或主动绕过裸 FUSE 路径时：单次 openFileDescriptor + Os.lseek 复用同一 fd
        if (uri.scheme == "file") return FastLocalOutcome.Miss
        stage.set("fastLocalFd")
        activeTrace?.finalStage = "fastLocalFd"
        val tOpen0 = SystemClock.elapsedRealtime()
        val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return FastLocalOutcome.Miss
        activeTrace?.openMs = SystemClock.elapsedRealtime() - tOpen0
        try {
            val fd = pfd.fileDescriptor
            val fileSize = pfd.statSize.takeIf { it > 0L }
                ?: runCatching { Os.fstat(fd).st_size }.getOrDefault(0L)
            decodeFromOpenFd(fd, fileSize, signal, stage, "fastLocalFd")
        } finally {
            runCatching { pfd.close() }
        }
    }.getOrDefault(FastLocalOutcome.Miss)

    /** 复用同一个已打开 `fd` 完成 128KB 头部魔数分流 + EXIF/内嵌缩略图检查 + `lseek(0)` 采样解码（全程 1 次 open） */
    private fun decodeFromOpenFd(
        fd: java.io.FileDescriptor,
        fileSize: Long,
        signal: CancellationSignal,
        stage: AtomicReference<String>,
        baseStage: String
    ): FastLocalOutcome {
        if (isCancelled(signal)) return FastLocalOutcome.Miss
        val tempBuf = decodeTempStorage.get()

        var exifResolved = false
        var exifOrient = ExifInterface.ORIENTATION_NORMAL

        val tHdr0 = SystemClock.elapsedRealtime()
        val headBuf = headReadBuf.get()!!
        var headLen = 0
        while (headLen < headBuf.size) {
            val n = runCatching {
                Os.read(fd, headBuf, headLen, headBuf.size - headLen)
            }.getOrDefault(-1)
            if (n <= 0) break
            headLen += n
        }
        val needLseekBeforeBounds = headLen > 0
        val isJpegSoi = headLen >= 2 &&
            (headBuf[0].toInt() and 0xFF) == 0xFF &&
            (headBuf[1].toInt() and 0xFF) == 0xD8

        var fastJpegW = 0
        var fastJpegH = 0
        if (isJpegSoi) {
            // 真 JPEG 极速通道：零 FormatSniffer 分配与拷贝，内联零分配解析 EXIF Orientation，维持极低 CPU 满吞吐
            val scan = scanJpegHead(headBuf, headLen)
            if (scan.isJpeg) {
                if (scan.sofW > 0 && scan.sofH > 0) {
                    fastJpegW = scan.sofW
                    fastJpegH = scan.sofH
                }
                val refW = if (scan.sofW > 0) scan.sofW else hintWidth
                val refH = if (scan.sofH > 0) scan.sofH else hintHeight
                val refPx = refW.toLong() * refH.toLong()
                val isLargeJpg = refPx > 12_000_000L || fileSize > 6L * 1024 * 1024

                if (scan.exifCompleteInHead) {
                    val tExif0 = SystemClock.elapsedRealtime()
                    if (!isLargeJpg && scan.exifApp1Pos >= 0) {
                        val inlineOrient = parseExifOrientationInline(headBuf, scan.exifApp1Pos, scan.exifApp1End)
                        if (inlineOrient in 1..8) {
                            exifOrient = inlineOrient
                            exifResolved = true
                        }
                    }
                    if (!exifResolved || isLargeJpg) {
                        val exif = runCatching {
                            ExifInterface(ByteArrayInputStream(headBuf, 0, headLen))
                        }.getOrNull()
                        if (exif != null) {
                            exifOrient = exif.getAttributeInt(
                                ExifInterface.TAG_ORIENTATION,
                                ExifInterface.ORIENTATION_NORMAL
                            )
                            exifResolved = true
                        }
                        // 大 JPG（>12MP 或 >6MB）优先提取已读入内存的 ≥240px 内嵌 EXIF 缩略图（1–3ms 零热降频）
                        if (isLargeJpg && exif != null && refW > 0 && refH > 0 && !isCancelled(signal)) {
                            val tb = runCatching { exif.thumbnailBytes }.getOrNull()
                            if (tb != null && tb.size >= 4 * 1024) {
                                val tOpts = BitmapFactory.Options().apply {
                                    inPreferredConfig = Bitmap.Config.RGB_565
                                    inTempStorage = tempBuf
                                }
                                val rawThumb = runCatching {
                                    BitmapFactory.decodeByteArray(tb, 0, tb.size, tOpts)
                                }.getOrNull()
                                if (rawThumb != null) {
                                    if (minOf(rawThumb.width, rawThumb.height) >= 240 && !isCancelled(signal)) {
                                        val rotated = applyExifOrientation(rawThumb, exifOrient)
                                        val tRatio = rotated.width.toFloat() / rotated.height.coerceAtLeast(1)
                                        val refRatio = refW.toFloat() / refH.coerceAtLeast(1)
                                        val ratioDiff = minOf(
                                            abs(tRatio / refRatio - 1f),
                                            abs(tRatio * refRatio - 1f)
                                        )
                                        if (ratioDiff <= 0.08f) {
                                            activeTrace?.exifMs = SystemClock.elapsedRealtime() - tExif0
                                            activeTrace?.hdrMs = SystemClock.elapsedRealtime() - tHdr0
                                            activeTrace?.pixMs = 0L
                                            stage.set("jpgExifThumb")
                                            activeTrace?.finalStage = "jpgExifThumb"
                                            return FastLocalOutcome.Hit(scaleDownIfNeeded(rotated, targetPx), isTrueRaster = true)
                                        } else {
                                            rotated.recycle()
                                        }
                                    } else {
                                        rawThumb.recycle()
                                    }
                                }
                            }
                        }
                    }
                    activeTrace?.exifMs = SystemClock.elapsedRealtime() - tExif0
                } else if (scan.reachedSos && !scan.hasExif) {
                    exifResolved = true
                    exifOrient = ExifInterface.ORIENTATION_NORMAL
                    activeTrace?.exifMs = 0L
                }

                // 超大真 JPG（>20MP 或 >12MB）无合格内嵌缩略图时，优先尝试一次系统已缓存缩略图（真机 5–15ms，模拟器慢则自动熔断）
                val isHugeJpg = refPx > 20_000_000L || fileSize > 12L * 1024 * 1024
                val hints = activeHints
                if (isHugeJpg && isMediaStoreUri() && hints?.sysThumbSlow?.get() != true && !isCancelled(signal)) {
                    val tSys0 = SystemClock.elapsedRealtime()
                    val sysBmp = systemThumbnail(signal)
                    val sysMs = SystemClock.elapsedRealtime() - tSys0
                    activeTrace?.sysMs = sysMs
                    if (sysBmp != null) {
                        if (sysMs >= 300L) {
                            if (hints != null && hints.sysThumbSlowStreak.incrementAndGet() >= 2 &&
                                hints.sysThumbSlow.compareAndSet(false, true)
                            ) {
                                hints.emitMode("sysThumbSlow=true (jpgHugeSys ${sysMs}ms x2) -> use single-FD decode")
                            }
                        } else {
                            hints?.sysThumbSlowStreak?.set(0)
                        }
                        stage.set("jpgHugeSys")
                        activeTrace?.finalStage = "jpgHugeSys"
                        return FastLocalOutcome.Hit(scaleDownIfNeeded(sysBmp, targetPx), isTrueRaster = true)
                    } else if (sysMs >= 300L && !isCancelled(signal)) {
                        if (hints != null && hints.sysThumbSlowStreak.incrementAndGet() >= 2 &&
                            hints.sysThumbSlow.compareAndSet(false, true)
                        ) {
                            hints.emitMode("sysThumbSlow=true (jpgHugeSys miss ${sysMs}ms x2) -> use single-FD decode")
                        }
                    }
                }
            }
        } else if (headLen >= 12) {
            // 非 JPEG 魔数优先分流（v1.5.10 核心根治）：彻底拦截伪装成 .jpg 的 AVIF/HEIF/JXL/TIFF/SVG，绝不送进 BitmapFactory！
            val sniffSlice = if (headLen == headBuf.size) headBuf else headBuf.copyOf(headLen)
            when (val magic = FormatSniffer.detect(sniffSlice)) {
                ImageFormat.AVIF -> {
                    if (!isAvifHint()) {
                        activeHints?.noteDisguisedAvif(ext, mime)
                    }
                    activeTrace?.hdrMs = SystemClock.elapsedRealtime() - tHdr0
                    val tPix0 = SystemClock.elapsedRealtime()
                    val bmp = if (fileSize > 24L * 1024 * 1024 || fileSize > MAX_CUSTOM_THUMB_BYTES) {
                        decodeAvifThumbSafe(signal, stage)
                    } else {
                        val allBytes = readRemainingFromOpenFd(fd, headBuf, headLen, fileSize, MAX_CUSTOM_THUMB_BYTES, signal)
                        if (allBytes != null) {
                            decodeAvifThumbFromBytes(allBytes, signal, stage, alreadyTriedGrid = false)
                        } else {
                            decodeAvifThumbSafe(signal, stage)
                        }
                    }
                    activeTrace?.pixMs = SystemClock.elapsedRealtime() - tPix0
                    return if (bmp != null) FastLocalOutcome.Hit(bmp, isTrueRaster = false) else FastLocalOutcome.HandledNull
                }
                ImageFormat.HEIF -> {
                    activeTrace?.hdrMs = SystemClock.elapsedRealtime() - tHdr0
                    val bmp = decodeHeifSafePrebuild(signal, stage) {
                        readRemainingFromOpenFd(fd, headBuf, headLen, fileSize, MAX_CUSTOM_THUMB_BYTES, signal)
                    }
                    return if (bmp != null) FastLocalOutcome.Hit(bmp, isTrueRaster = false) else FastLocalOutcome.HandledNull
                }
                ImageFormat.JXL, ImageFormat.JXR, ImageFormat.TIFF, ImageFormat.SVG -> {
                    val tag = when (magic) {
                        ImageFormat.JXL -> "jxl"
                        ImageFormat.JXR -> "jxr"
                        ImageFormat.TIFF -> "tiff"
                        ImageFormat.SVG -> "svg"
                        else -> "custom"
                    }
                    stage.set(tag)
                    activeTrace?.finalStage = tag
                    activeTrace?.hdrMs = SystemClock.elapsedRealtime() - tHdr0
                    val tPix0 = SystemClock.elapsedRealtime()
                    val allBytes = readRemainingFromOpenFd(fd, headBuf, headLen, fileSize, MAX_CUSTOM_THUMB_BYTES, signal)
                    val bmp = if (allBytes != null && !isCancelled(signal)) {
                        decodeCustomBytes(allBytes, magic, signal)
                    } else null
                    activeTrace?.pixMs = SystemClock.elapsedRealtime() - tPix0
                    return if (bmp != null) FastLocalOutcome.Hit(bmp, isTrueRaster = false) else FastLocalOutcome.HandledNull
                }
                ImageFormat.WEBP2 -> {
                    return FastLocalOutcome.HandledNull
                }
                else -> Unit // PNG / WebP / BMP / GIF / UNKNOWN：继续单 FD BitmapFactory 极速路径
            }
        }

        if (isCancelled(signal)) return FastLocalOutcome.Miss
        stage.set(baseStage)
        activeTrace?.finalStage = baseStage

        val srcW: Int
        val srcH: Int
        val outMime: String
        val wholeFileInHeadBuf = headLen > 0 && (headLen < headBuf.size || (fileSize in 1L..headLen.toLong()))
        if (fastJpegW > 0 && fastJpegH > 0) {
            // SOF 头已给出精确原图宽高，直接省掉一整次 lseek + BitmapFactory(inJustDecodeBounds) 扫描
            srcW = fastJpegW
            srcH = fastJpegH
            outMime = "image/jpeg"
            activeTrace?.hdrMs = SystemClock.elapsedRealtime() - tHdr0
        } else {
            val tBounds0 = SystemClock.elapsedRealtime()
            val bounds = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
                inTempStorage = tempBuf
            }
            if (wholeFileInHeadBuf) {
                BitmapFactory.decodeByteArray(headBuf, 0, headLen, bounds)
            } else {
                if (needLseekBeforeBounds) {
                    Os.lseek(fd, 0L, OsConstants.SEEK_SET)
                }
                BitmapFactory.decodeFileDescriptor(fd, null, bounds)
            }
            activeTrace?.hdrMs = SystemClock.elapsedRealtime() - tBounds0
            srcW = bounds.outWidth
            srcH = bounds.outHeight
            outMime = bounds.outMimeType.orEmpty().lowercase()
        }
        if (srcW <= 0 || srcH <= 0 || isCancelled(signal)) return FastLocalOutcome.Miss

        val isJpegOrBmp = outMime == "image/jpeg" || outMime == "image/bmp" || outMime == "image/x-ms-bmp"
        val sample = computeInSampleSize(srcW, srcH, targetPx)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = if (isJpegOrBmp) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
            inTempStorage = tempBuf
        }
        val hugeNonJpeg = !isJpegOrBmp && srcW.toLong() * srcH.toLong() > 50_000_000L
        val tPix0 = SystemClock.elapsedRealtime()
        val raw = if (wholeFileInHeadBuf) {
            // ≤128KB 小图已完整读入 headBuf，零二次 lseek/read 直接内存解码！
            BitmapFactory.decodeByteArray(headBuf, 0, headLen, opts)
        } else {
            Os.lseek(fd, 0L, OsConstants.SEEK_SET)
            if (hugeNonJpeg) {
                withGiantNative(signal) { BitmapFactory.decodeFileDescriptor(fd, null, opts) }
            } else {
                BitmapFactory.decodeFileDescriptor(fd, null, opts)
            }
        }
        activeTrace?.pixMs = SystemClock.elapsedRealtime() - tPix0
        if (raw == null) return FastLocalOutcome.Miss
        if (isCancelled(signal)) {
            raw.recycle()
            return FastLocalOutcome.Miss
        }
        val scaled = scaleDownIfNeeded(raw, targetPx)
        val needsExif = outMime == "image/jpeg" || outMime == "image/webp" || ext == "jpg" || ext == "jpeg" || ext == "webp"
        if (!needsExif) return FastLocalOutcome.Hit(scaled, isTrueRaster = true)
        val orient = if (exifResolved) {
            exifOrient
        } else {
            val tExif0 = SystemClock.elapsedRealtime()
            val o = runCatching {
                Os.lseek(fd, 0L, OsConstants.SEEK_SET)
                ExifInterface(fd).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
            activeTrace?.exifMs = SystemClock.elapsedRealtime() - tExif0
            o
        }
        return FastLocalOutcome.Hit(applyExifOrientation(scaled, orient), isTrueRaster = true)
    }

    /** 零二次 `open()`：把已读入 `headBuf[0..headLen)` 的数据与同一 `fd` 剩余字节拼接成完整 ByteArray */
    private fun readRemainingFromOpenFd(
        fd: java.io.FileDescriptor,
        headBuf: ByteArray,
        headLen: Int,
        fileSize: Long,
        maxBytes: Long,
        signal: CancellationSignal?
    ): ByteArray? {
        if (isCancelled(signal) || headLen <= 0) return null
        if (fileSize > maxBytes) return null
        // ≤128KB 小文件（大量 11KB–128KB 伪装 AVIF）已 100% 在 headBuf 中，零额外系统调用！
        if (headLen < headBuf.size || (fileSize in 1L..headLen.toLong())) {
            return headBuf.copyOf(headLen)
        }
        if (fileSize > headLen.toLong()) {
            val total = fileSize.toInt()
            val out = ByteArray(total)
            System.arraycopy(headBuf, 0, out, 0, headLen)
            var off = headLen
            while (off < total) {
                if (isCancelled(signal)) return null
                val n = runCatching { Os.read(fd, out, off, total - off) }.getOrDefault(-1)
                if (n <= 0) break
                off += n
            }
            return if (off == total) out else out.copyOf(off)
        }
        val baos = ByteArrayOutputStream(headLen * 2)
        baos.write(headBuf, 0, headLen)
        val chunk = ByteArray(64 * 1024)
        var total = headLen.toLong()
        while (true) {
            if (isCancelled(signal)) return null
            val n = runCatching { Os.read(fd, chunk, 0, chunk.size) }.getOrDefault(-1)
            if (n <= 0) break
            total += n
            if (total > maxBytes) return null
            baos.write(chunk, 0, n)
        }
        return baos.toByteArray()
    }

    /** 0.05ms 轻量嗅探前 64 字节真实魔数（复用线程局部缓冲，零堆分配） */
    private fun sniffFormat64(): ImageFormat? = runCatching {
        val buf = tlSniffBuf.get()!!
        val n: Int = resolveReadableLocalFile()?.let { f ->
            FileInputStream(f).use { it.read(buf) }
        } ?: if (uri.scheme == "content") {
            context.contentResolver.openInputStream(uri)?.use { it.read(buf) } ?: -1
        } else -1
        if (n < 12) return@runCatching null
        if ((buf[0].toInt() and 0xFF) == 0xFF && (buf[1].toInt() and 0xFF) == 0xD8) {
            return@runCatching ImageFormat.JPEG
        }
        FormatSniffer.detect(if (n == buf.size) buf else buf.copyOf(n))
    }.getOrNull()

    private fun computeInSampleSize(srcW: Int, srcH: Int, reqPx: Int): Int {
        var sample = 1
        while (srcW / (sample * 2) >= reqPx && srcH / (sample * 2) >= reqPx) {
            sample *= 2
        }
        return max(1, sample)
    }

    private fun resolveReadableLocalFile(): File? {
        val candidate = overridePath?.takeIf { it.isNotBlank() }
            ?: options.extras[EXTRA_MEDIA_PATH]?.takeIf { it.isNotBlank() }
            ?: (if (uri.scheme == "file") uri.path?.takeIf { it.isNotBlank() } else null)
            ?: return null
        val f = File(candidate)
        return if (f.isFile && f.canRead()) {
            activeTrace?.localFileHit = true
            f
        } else null
    }

    /** 读本地持久缓存：优先精确档位，未命中时自动向上匹配最近更高档（兼容旧版 thumbs_v2 跨列数复用） */
    private fun readDiskWithHigherFallback(disk: DiskCache, key: String, requestedPx: Int): Bitmap? {
        readDisk(disk, key)?.let { return it }
        if (!key.startsWith("th:v2:")) return null
        val lastColon = key.lastIndexOf(':')
        if (lastColon <= 6) return null
        val prefix = key.substring(0, lastColon + 1)
        for (tier in BUCKETS) {
            if (tier <= requestedPx) continue
            readDisk(disk, "$prefix$tier")?.let { return it }
        }
        return null
    }

    /** 读本地持久缓存：优先 RGB_565（JPEG 省一半内存与上传带宽，带透明 PNG 自动升级 ARGB_8888） */
    private fun readDisk(disk: DiskCache, key: String): Bitmap? {
        val snapshot = runCatching { disk.openSnapshot(key) }.getOrNull() ?: return null
        return try {
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
                inTempStorage = decodeTempStorage.get()
            }
            BitmapFactory.decodeFile(snapshot.data.toFile().path, opts)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { snapshot.close() }
        }
    }

    /** 读取加密隐藏媒体已解密到 cacheDir/vault_tmp 的临时缩略图 */
    private fun decodeVaultThumb(): Bitmap? = runCatching {
        val file = when (uri.scheme) {
            "file" -> uri.path?.let { File(it) }
            "vault" -> {
                val id = (uri.host?.takeIf { it.isNotBlank() } ?: uri.schemeSpecificPart.trimStart('/'))
                if (id.isBlank()) null
                else File(context.cacheDir, "vault_tmp/th_$id.jpg").takeIf { it.isFile }
                    ?: File(context.cacheDir, "vault_tmp/$id").takeIf { it.isFile }
            }
            else -> null
        } ?: return null
        if (!file.isFile) return null
        decodeFileSampled(file)
    }.getOrNull()

    private fun decodeFileSampled(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetPx && bounds.outHeight / (sample * 2) >= targetPx) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = max(1, sample)
            inPreferredConfig = Bitmap.Config.RGB_565
            inTempStorage = decodeTempStorage.get()
        }
        val bmp = BitmapFactory.decodeFile(file.path, opts) ?: return null
        return scaleDownIfNeeded(bmp, targetPx)
    }

    private object DiskIo {
        private val inFlight = ConcurrentHashMap.newKeySet<String>()
        private val pending = AtomicInteger(0)
        private val drainLock = Object()
        private val tlBaos = ThreadLocal.withInitial { ExposedByteArrayOutputStream(32 * 1024) }

        private class DiskWriteTask(
            val key: String,
            val appContext: Context,
            val disk: DiskCache?,
            val bitmap: Bitmap,
            val targetPx: Int,
            val isOpaqueHint: Boolean
        ) : Runnable {
            override fun run() {
                try {
                    writeDisk(appContext, disk, key, bitmap, targetPx, isOpaqueHint)
                } finally {
                    inFlight.remove(key)
                    onTaskSettled()
                }
            }
        }

        private fun onTaskSettled() {
            if (pending.decrementAndGet() <= 0) {
                synchronized(drainLock) {
                    drainLock.notifyAll()
                }
            }
        }

        /**
         * 2.4.0 高可靠无泄漏浏览写盘池（2–4 路、有界队列 2048、LESS_FAVORABLE 前台 cpuset）：
         * - 彻底根治旧版 `ArrayBlockingQueue(256)` + `DiscardOldestPolicy()` 丢弃旧任务却永不释放 `inFlight` 导致
         *   浏览已加载缩略图永久无法写盘、一键预生成无法跳过的 Bug；
         * - 队列极端溢出时自定义拒绝策略同步释放被淘汰任务的 `inFlight` 与 `pending` 计数，永不泄漏；
         * - 支持 `awaitDrain(timeoutMs)`，供 `ThumbPrebuilder.start()` 启动前排空刚浏览产生的在途写盘。
         */
        private val writerThreads = DevicePerfTier.cores().coerceIn(2, 4)
        private val diskWriter = ThreadPoolExecutor(
            writerThreads, writerThreads, 15L, TimeUnit.SECONDS,
            ArrayBlockingQueue(2048),
            { r ->
                Thread({
                    runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_LESS_FAVORABLE) }
                    r.run()
                }, "ThumbDiskWriter").apply {
                    priority = Thread.NORM_PRIORITY - 1
                    isDaemon = true
                }
            },
            java.util.concurrent.RejectedExecutionHandler { r, executor ->
                if (executor.isShutdown) {
                    (r as? DiskWriteTask)?.let {
                        inFlight.remove(it.key)
                        onTaskSettled()
                    }
                    return@RejectedExecutionHandler
                }
                val dropped = executor.queue.poll() as? DiskWriteTask
                if (dropped != null) {
                    inFlight.remove(dropped.key)
                    onTaskSettled()
                }
                if (!executor.queue.offer(r)) {
                    (r as? DiskWriteTask)?.let {
                        inFlight.remove(it.key)
                        onTaskSettled()
                    }
                }
            }
        ).apply { allowCoreThreadTimeOut(true) }

        fun scheduleWrite(
            appContext: Context,
            disk: DiskCache?,
            key: String,
            bitmap: Bitmap,
            targetPx: Int,
            isOpaqueHint: Boolean = false
        ) {
            if (!inFlight.add(key)) return
            pending.incrementAndGet()
            try {
                diskWriter.execute(DiskWriteTask(key, appContext, disk, bitmap, targetPx, isOpaqueHint))
            } catch (_: Throwable) {
                inFlight.remove(key)
                onTaskSettled()
            }
        }

        fun pendingCount(): Int = pending.get().coerceAtLeast(0)

        /** 排空当前浏览路径仍在队列中的异步写盘任务，避免预生成启动瞬间与刚浏览的缩略图竞态漏跳过 */
        fun awaitDrain(timeoutMs: Long = 2_500L): Long {
            if (pending.get() <= 0) return 0L
            val t0 = SystemClock.elapsedRealtime()
            val deadline = t0 + timeoutMs.coerceAtLeast(0L)
            synchronized(drainLock) {
                while (pending.get() > 0) {
                    val rem = deadline - SystemClock.elapsedRealtime()
                    if (rem <= 0L) break
                    try {
                        drainLock.wait(rem)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        break
                    }
                }
            }
            return (SystemClock.elapsedRealtime() - t0).coerceAtLeast(0L)
        }

        private fun writeDisk(
            appContext: Context,
            disk: DiskCache?,
            key: String,
            bitmap: Bitmap,
            targetPx: Int,
            isOpaqueHint: Boolean
        ) {
            if (bitmap.isRecycled) return
            val mediaKey = ThumbPyrStore.mediaKeyFromCacheKey(key)
            // 防御 OEM loadThumbnail 返回 HARDWARE 位图导致 Bitmap.compress() 抛异常静默丢盘
            val softBitmap = if (Build.VERSION.SDK_INT >= 26 && bitmap.config == Bitmap.Config.HARDWARE) {
                val cfg = if (isOpaqueHint) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
                runCatching { bitmap.copy(cfg, false) }.getOrNull() ?: return
            } else {
                bitmap
            }
            val short = minOf(softBitmap.width, softBitmap.height)
            val toWrite = if (short > targetPx * 1.15f) {
                val r = targetPx.toFloat() / short
                Bitmap.createScaledBitmap(
                    softBitmap,
                    (softBitmap.width * r).toInt().coerceAtLeast(1),
                    (softBitmap.height * r).toInt().coerceAtLeast(1),
                    true
                )
            } else softBitmap
            try {
                // 视频与 JPEG/HEIC/RAW/BMP 等不透明格式强制走高速 JPEG，杜绝 SystemThumbs/ImageDecoder 返回 ARGB_8888 误走慢速无损 PNG 堵爆写盘队列！
                val alpha = !isOpaqueHint && toWrite.hasAlpha()
                val fmt = if (alpha) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                val quality = if (targetPx <= 128) 76 else 82
                if (mediaKey != null) {
                    val baos = tlBaos.get()!!
                    baos.reset()
                    if (toWrite.compress(fmt, quality, baos) && baos.size() > 0) {
                        ThumbPyrStore.writeSingleOrUpgradeTierByMediaKey(
                            context = appContext,
                            mediaKey = mediaKey,
                            tier = targetPx,
                            compressedBytes = baos.rawBuffer(),
                            length = baos.size()
                        )
                    }
                    return
                }
                if (disk == null) return
                val editor = runCatching { disk.openEditor(key) }.getOrNull() ?: return
                try {
                    BufferedOutputStream(FileOutputStream(editor.data.toFile()), 32 * 1024).use { out ->
                        toWrite.compress(fmt, quality, out)
                    }
                    editor.commit()
                    ThumbStats.written()
                } catch (t: Throwable) {
                    runCatching { editor.abort() }
                    AppLog.w("[Thumb] 写磁盘缓存失败：${t.message}")
                }
            } catch (t: Throwable) {
                AppLog.w("[Thumb] 写磁盘缓存失败：${t.message}")
            } finally {
                if (toWrite !== softBitmap && !toWrite.isRecycled) toWrite.recycle()
                if (softBitmap !== bitmap && !softBitmap.isRecycled) softBitmap.recycle()
            }
        }
    }

    private val requestedKind: String?
        get() = overrideKind ?: options.extras[EXTRA_MEDIA_KIND]

    private fun isAudioUri(): Boolean {
        if (requestedKind == "VIDEO" || requestedKind == "IMAGE") return false
        if (requestedKind == "AUDIO") return true
        if (ext in VIDEO_EXTS) return false
        if (ext in AUDIO_EXTS) return true
        if (uri.pathSegments.contains("audio")) return true
        // Android MediaScanner 会把 VVC 等不认识视频轨的 MP4 标成 audio/mp4，不能直接当音频丢弃
        if (mime.startsWith("audio/") && mime != "audio/mp4" && mime != "audio/3gpp") return true
        return false
    }

    private fun isVideoUri(): Boolean =
        requestedKind == "VIDEO" ||
            uri.pathSegments.contains("video") ||
            mime.startsWith("video/") ||
            ext in VIDEO_EXTS

    /** 已知 MediaProvider / 平台不原生出缩略图的格式，跳过无效 IPC 直接走自研解码器 */
    private fun isCustomFormatByHint(): Boolean =
        mime == "image/svg+xml" ||
            mime == "image/tiff" ||
            mime == "image/jxl" ||
            ext in CUSTOM_FIRST_EXTS

    /** AVIF 走独立安全通道（避开厂商 ImageDecoder / MediaProvider 对 grid 或 >4096px AVIF 挂起） */
    private fun isAvifHint(): Boolean =
        mime.equals("image/avif", ignoreCase = true) || ext == "avif"

    /** RAW 相机原始格式（优先无锁零拷贝提取内嵌 JPEG 预览，无预览才走 LibRaw） */
    private fun isRawHint(): Boolean =
        ext in RAW_EXTS || mime.contains("raw", ignoreCase = true) || mime.contains("dng", ignoreCase = true)

    /** HEIC / HEIF：走进程内 ImageDecoder（避免跨进程 MediaProvider 串行排队） */
    private fun isHeifHint(): Boolean =
        mime.equals("image/heic", ignoreCase = true) ||
            mime.equals("image/heif", ignoreCase = true) ||
            ext == "heic" || ext == "heif"

    /** 常规 BitmapFactory 可进程内极速解码的静态图片（JPEG / PNG / WebP / BMP / GIF，占比 90%+） */
    private fun isFastLocalImageHint(): Boolean =
        !isVideoUri() && !isAvifHint() && !isHeifHint() && !isCustomFormatByHint() && (
            mime.equals("image/jpeg", ignoreCase = true) ||
                mime.equals("image/jpg", ignoreCase = true) ||
                mime.equals("image/png", ignoreCase = true) ||
                mime.equals("image/webp", ignoreCase = true) ||
                mime.equals("image/bmp", ignoreCase = true) ||
                mime.equals("image/x-ms-bmp", ignoreCase = true) ||
                mime.equals("image/gif", ignoreCase = true) ||
                ext in FAST_LOCAL_IMAGE_EXTS
            )

    /** 超高像素图（如 200MP JPEG）：优先低内存 DCT 采样，不让 MediaProvider / 无限制并发爆内存 */
    private fun isHugeImageHint(): Boolean =
        (hintWidth > 0 && hintHeight > 0 && (hintWidth.toLong() * hintHeight.toLong() > 24_000_000L || max(hintWidth, hintHeight) > 8192))

    /** 明确属于静态图格式时，失败后绝不误入视频抽帧 */
    private fun isDefinitelyImage(): Boolean =
        requestedKind == "IMAGE" || mime.startsWith("image/") || ext in IMAGE_EXTS

    private fun systemThumbnail(signal: CancellationSignal): Bitmap? = runCatching {
        if (isCancelled(signal)) return null
        SystemThumbs.load(context, uri, targetPx, signal)
    }.getOrNull()

    /**
     * MediaProvider 缩略图（复用 unstable ContentProviderClient + 直接按档位解码 + EXIF 方向）。
     */
    private object SystemThumbs {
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
            if (signal.isCanceled) return null
            if (uri.authority != MediaStore.AUTHORITY) {
                return try {
                    context.contentResolver.loadThumbnail(uri, Size(px, px), signal)
                } catch (_: OperationCanceledException) {
                    null
                }
            }
            val c = client(context) ?: return try {
                context.contentResolver.loadThumbnail(uri, Size(px, px), signal)
            } catch (_: OperationCanceledException) {
                null
            }
            return try {
                decode(c, uri, px, signal)
            } catch (_: OperationCanceledException) {
                null
            } catch (_: DeadObjectException) {
                drop(c)
                if (signal.isCanceled) return null
                decode(client(context) ?: return null, uri, px, signal)
            } catch (_: RemoteException) {
                drop(c)
                null
            }
        }

        private fun decode(c: ContentProviderClient, uri: Uri, px: Int, signal: CancellationSignal): Bitmap {
            val opts = Bundle().apply { putParcelable(ContentResolver.EXTRA_SIZE, Point(px, px)) }
            var orientation = 0
            val source = ImageDecoder.createSource {
                signal.throwIfCanceled()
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
                decoder.setMemorySizePolicy(ImageDecoder.MEMORY_POLICY_LOW_RAM)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            if (orientation == 0) return bitmap
            val m = Matrix().apply { setRotate(orientation.toFloat(), bitmap.width / 2f, bitmap.height / 2f) }
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, false)
            if (rotated !== bitmap) bitmap.recycle()
            return rotated
        }
    }

    /** 平台 ImageDecoder 通道（API 28+，优先本地文件零 IPC，支持 content:// 和 file://，支持 CancellationSignal 与精确目标尺寸） */
    private fun platformDecode(signal: CancellationSignal? = null): Bitmap? = runCatching {
        if (Build.VERSION.SDK_INT < 28 || isCancelled(signal)) return null
        val localFile = resolveReadableLocalFile()
        val source = when {
            localFile != null -> ImageDecoder.createSource(localFile)
            uri.scheme == "file" -> ImageDecoder.createSource(File(uri.path ?: return null))
            else -> ImageDecoder.createSource(context.contentResolver, uri)
        }
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            signal?.throwIfCanceled()
            val w = info.size.width
            val h = info.size.height
            val short = minOf(w, h)
            if (short > targetPx) {
                val s = targetPx.toFloat() / short
                decoder.setTargetSize(
                    (w * s).roundToInt().coerceAtLeast(1),
                    (h * s).roundToInt().coerceAtLeast(1)
                )
            }
            decoder.setMemorySizePolicy(ImageDecoder.MEMORY_POLICY_LOW_RAM)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = false
        }
    }.getOrNull()

    /**
     * 加固版视频缩略图抽取（需求 #8 + v1.5.4 防挂起超时/取消透传）：
     * 1. 回退 1（MediaMetadataRetriever）：支持 Uri 与 ParcelFileDescriptor 双数据源打开；
     *    总耗时受 3.5s 预算上限保护，无视频轨或损坏 0 时长文件快速早退；
     * 2. 回退 2（MediaExtractor + MediaCodec + GlFrameReader）：使用可中断有限等待的 `GlLock.tryLock`，
     *    循环内实时响应取消/超时信号，彻底杜绝 EGL/Codec 死锁；
     * 3. 纯音频伪装检测：若文件根本没有视频轨但有音频轨，记录到 [audioOnlyVideoUris] 并打诊断日志。
     */
    private fun videoFrame(
        preferMid: Boolean = false,
        signal: CancellationSignal? = null,
        stage: AtomicReference<String>? = null,
        fastOneShot: Boolean = false
    ): Bitmap? {
        if (isCancelled(signal)) return null
        if (!isVideoUri() && isDefinitelyImage()) return null
        if (isFailedVideo(uri)) return null
        val t0 = SystemClock.elapsedRealtime()
        val hints = activeHints
        if (hints?.mmrCircuitOpen?.get() != true) {
            stage?.set("videoMmr")
            activeTrace?.finalStage = "videoMmr"
            val tMmr0 = SystemClock.elapsedRealtime()
            val mmrBmp = videoFrameMmr(preferMid, signal, fastOneShot)
            val mmrMs = SystemClock.elapsedRealtime() - tMmr0
            activeTrace?.mmrMs = mmrMs
            if (mmrBmp != null) {
                hints?.mmrConsecutiveSlowFails?.set(0)
                hints?.mmrConsecutiveFails?.set(0)
                if (isCancelled(signal)) {
                    mmrBmp.recycle()
                    return null
                }
                if (!fastOneShot || AppLog.verbose) {
                    AppLog.i(
                        "[Thumb] video-fallback tier=mmr ${mmrBmp.width}x${mmrBmp.height} " +
                            "took=${SystemClock.elapsedRealtime() - t0}ms uri=$uri"
                    )
                }
                return mmrBmp
            }
            if (hints != null && !isCancelled(signal)) {
                val fails = hints.mmrConsecutiveFails.incrementAndGet()
                val slowFails = if (mmrMs >= 1_500L) {
                    hints.mmrConsecutiveSlowFails.incrementAndGet()
                } else {
                    hints.mmrConsecutiveSlowFails.get()
                }
                if ((mmrMs >= 2_500L || slowFails >= 2 || fails >= 2) && hints.mmrCircuitOpen.compareAndSet(false, true)) {
                    hints.emitMode(
                        "mmrCircuitOpen=true (slowFails=$slowFails, fails=$fails, lastMmrMs=${mmrMs}ms) -> skip videoMmr, direct videoCodec"
                    )
                }
            }
        }
        if (isCancelled(signal)) return null
        stage?.set("videoCodec")
        activeTrace?.finalStage = "videoCodec"
        val tCodec0 = SystemClock.elapsedRealtime()
        val codecBmp = videoFrameCodec(preferMid, signal)
        activeTrace?.codecMs = SystemClock.elapsedRealtime() - tCodec0
        if (codecBmp != null) {
            if (isCancelled(signal)) {
                codecBmp.recycle()
                return null
            }
            AppLog.i(
                "[Thumb] video-fallback tier=codec ${codecBmp.width}x${codecBmp.height} " +
                    "took=${SystemClock.elapsedRealtime() - t0}ms uri=$uri"
            )
            return codecBmp
        }
        if (!isCancelled(signal)) {
            markFailedVideo(uri)
            AppLog.w("[Thumb] video-fallback all-failed audioOnly=${isAudioOnlyVideo(uri)} took=${SystemClock.elapsedRealtime() - t0}ms uri=$uri")
        }
        return null
    }

    private fun videoFrameMmr(preferMid: Boolean, signal: CancellationSignal?, fastOneShot: Boolean = false): Bitmap? {
        if (isCancelled(signal)) return null
        val mmr = MediaMetadataRetriever()
        var pfd: android.os.ParcelFileDescriptor? = null
        var fis: FileInputStream? = null
        val mmrDeadline = SystemClock.elapsedRealtime() + 3_500L
        fun expired() = isCancelled(signal) || SystemClock.elapsedRealtime() >= mmrDeadline
        return try {
            val localFile = resolveReadableLocalFile()
            // 优先使用 FileDescriptor 打开，避免 MMR 内部 setDataSource(path) 在 Android 15+/FUSE 上触发路径解析卡顿
            val opened = (localFile != null && runCatching {
                fis = FileInputStream(localFile)
                mmr.setDataSource(fis!!.fd)
                true
            }.getOrDefault(false)) || (!expired() && uri.scheme != "file" && runCatching {
                pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
                mmr.setDataSource(pfd!!.fileDescriptor)
                true
            }.getOrDefault(false)) || (!expired() && runCatching {
                if (localFile != null) {
                    mmr.setDataSource(localFile.path)
                } else if (uri.scheme == "file") {
                    val p = uri.path ?: return null
                    mmr.setDataSource(p)
                } else {
                    mmr.setDataSource(context, uri)
                }
                true
            }.getOrDefault(false))
            if (!opened || expired()) return null

            var darkFallback: Bitmap? = null
            var gotAnyCandidate = false
            fun accept(candidate: Bitmap?): Bitmap? {
                if (candidate == null) return null
                gotAnyCandidate = true
                if (!isNearlyBlack(candidate)) {
                    darkFallback?.recycle()
                    darkFallback = null
                    return scaleDownIfNeeded(candidate, targetPx)
                }
                if (darkFallback == null) darkFallback = candidate else candidate.recycle()
                return null
            }

            // 预生成快路径（v1.5.9 / v2.3.0）：
            // 1) 先用 getScaledFrameAtTime(0L, OPTION_CLOSEST_SYNC, targetPx, targetPx) 一次出帧；
            // 2) 若首帧偏黑，仅额外探测 1 个中段关键帧即早退（绝不落入全分辨率 getFrameAtTime + 5 轮 CLOSEST 空耗 2s CPU！）
            if (fastOneShot && !preferMid && !expired()) {
                val quick = runCatching {
                    mmr.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, targetPx, targetPx)
                }.getOrNull()
                accept(quick)?.let { return it }
                if (darkFallback != null && !expired()) {
                    val durMsQuick = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    val midUs = when {
                        durMsQuick >= 2000L -> minOf(durMsQuick * 350L, 3_000_000L)
                        durMsQuick > 400L -> durMsQuick * 350L
                        else -> 0L
                    }
                    if (midUs > 0L) {
                        val mid = runCatching {
                            mmr.getScaledFrameAtTime(midUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, targetPx, targetPx)
                        }.getOrNull()
                        accept(mid)?.let { return it }
                    }
                    return darkFallback?.let { scaleDownIfNeeded(it, targetPx) }
                }
            }

            val hasVideoMeta = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)
            if (hasVideoMeta != null && !hasVideoMeta.equals("yes", ignoreCase = true) && !hasVideoMeta.equals("true", ignoreCase = true)) {
                return null
            }
            val durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val probes = ArrayList<Long>(4)
            if (preferMid && durMs >= 1500L) {
                probes += (durMs * 350L)
                probes += (durMs * 600L)
            }
            if (durMs >= 2000L) {
                probes += 1_000_000L
                probes += (durMs * 500L)
                if (!fastOneShot) probes += 0L
            } else if (durMs > 0L) {
                probes += (durMs * 300L)
                probes += 0L
            } else {
                probes += 0L
                if (!fastOneShot) probes += 1_000_000L
            }

            // 1. 优先 getScaledFrameAtTime（直接按目标尺寸输出，更快且省内存）
            for (ts in probes.distinct()) {
                if (expired()) break
                val bmp = runCatching {
                    mmr.getScaledFrameAtTime(ts, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, targetPx, targetPx)
                }.getOrNull()
                accept(bmp)?.let { return it }
            }
            // 2. 标准 getFrameAtTime（部分容器 getScaledFrameAtTime 返回 null 但 getFrameAtTime 可成功）
            for (ts in probes.distinct()) {
                if (expired()) break
                val bmp = runCatching {
                    mmr.getFrameAtTime(ts, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }.getOrNull()
                accept(bmp)?.let { return it }
            }
            // 3. 让系统自行挑选代表关键帧
            if (!expired()) {
                accept(runCatching { mmr.getFrameAtTime(-1L) }.getOrNull())?.let { return it }
            }
            // 损坏/截断且无时长的视频在前 3 轮均无任何帧输出时直接早退，不空耗后续 5 轮 CLOSEST 探针
            if (!gotAnyCandidate && durMs <= 0L) {
                return null
            }
            // 4. 非 sync 精确抽帧（兼容缺少或损坏 sync 样本表、或长 GOP 首帧全黑的视频）
            val closestProbes = ArrayList<Long>(5)
            if (durMs >= 2000L) {
                closestProbes += (durMs * 500L)
                closestProbes += 2_000_000L
            }
            closestProbes += 1_000_000L
            closestProbes += 500_000L
            closestProbes += 0L
            for (ts in closestProbes.distinct()) {
                if (expired()) break
                val bmp = runCatching {
                    mmr.getFrameAtTime(ts, MediaMetadataRetriever.OPTION_CLOSEST)
                }.getOrNull()
                accept(bmp)?.let { return it }
            }
            if (isCancelled(signal)) {
                darkFallback?.recycle()
                null
            } else {
                darkFallback?.let { scaleDownIfNeeded(it, targetPx) }
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            AppLog.w("[Thumb] video-fallback mmr exception: ${t.message} uri=$uri")
            null
        } finally {
            runCatching { mmr.release() }
            runCatching { pfd?.close() }
            runCatching { fis?.close() }
        }
    }

    /**
     * MediaExtractor + MediaCodec + GlFrameReader 视频单帧兜底（可中断有限等待 GlLock 保护）。
     * 同步检测是否属于「无视频轨、仅含音频轨」的伪装视频容器。
     */
    private fun videoFrameCodec(preferMid: Boolean, signal: CancellationSignal?): Bitmap? {
        if (isCancelled(signal)) return null
        val w0 = SystemClock.elapsedRealtime()
        val locked = try {
            GlLock.tryLock(2_000L, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        val waitMs = SystemClock.elapsedRealtime() - w0
        if (waitMs > 0L) activeTrace?.let { it.lockWaitMs += waitMs }
        if (!locked) return null
        val extractor = MediaExtractor()
        var pfd: android.os.ParcelFileDescriptor? = null
        var fis: java.io.FileInputStream? = null
        var codec: MediaCodec? = null
        var reader: GlFrameReader? = null
        return try {
            if (isCancelled(signal)) return null
            val localFile = resolveReadableLocalFile()
            val opened = (localFile != null && runCatching {
                extractor.setDataSource(localFile.path)
                true
            }.getOrDefault(false)) || (!isCancelled(signal) && runCatching {
                if (uri.scheme == "file") {
                    extractor.setDataSource(uri.path ?: return null)
                } else {
                    extractor.setDataSource(context, uri, null)
                }
                true
            }.getOrDefault(false)) || (!isCancelled(signal) && runCatching {
                if (uri.scheme == "file") {
                    fis = java.io.FileInputStream(uri.path ?: return null)
                    extractor.setDataSource(fis!!.fd)
                } else {
                    pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
                    extractor.setDataSource(pfd!!.fileDescriptor)
                }
                true
            }.getOrDefault(false))
            if (!opened || isCancelled(signal)) return null

            var videoTrack = -1
            var videoFormat: MediaFormat? = null
            var videoMime = ""
            var hasAudioTrack = false
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val m = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (m.startsWith("video/") && videoTrack < 0) {
                    videoTrack = i
                    videoFormat = fmt
                    videoMime = m
                } else if (m.startsWith("audio/")) {
                    hasAudioTrack = true
                }
            }
            if (videoTrack < 0 || videoFormat == null) {
                // MediaExtractor 不认识 VVC(vvc1) 等新编码时可能只报出音频轨，先检查容器头是否含 vide 轨道句柄
                val containerHasVideo = hasMp4VideoHandler()
                if (hasAudioTrack && !containerHasVideo) {
                    markAudioOnlyVideo(uri)
                    AppLog.i("[Thumb] video-fallback no-video-track audioOnly=true uri=$uri")
                } else {
                    AppLog.w(
                        "[Thumb] video-fallback unsupported-video-track containerHasVideo=$containerHasVideo " +
                            "audioTrack=$hasAudioTrack tracks=${extractor.trackCount} uri=$uri"
                    )
                }
                return null
            }

            val srcW = if (videoFormat.containsKey(MediaFormat.KEY_WIDTH)) videoFormat.getInteger(MediaFormat.KEY_WIDTH) else 0
            val srcH = if (videoFormat.containsKey(MediaFormat.KEY_HEIGHT)) videoFormat.getInteger(MediaFormat.KEY_HEIGHT) else 0
            if (srcW <= 0 || srcH <= 0 || isCancelled(signal)) return null
            val rotation = if (videoFormat.containsKey(MediaFormat.KEY_ROTATION)) videoFormat.getInteger(MediaFormat.KEY_ROTATION) else 0
            val durUs = if (videoFormat.containsKey(MediaFormat.KEY_DURATION)) videoFormat.getLong(MediaFormat.KEY_DURATION) else 0L

            val shortSide = minOf(srcW, srcH).coerceAtLeast(1)
            val scale = (targetPx.toFloat() / shortSide).coerceAtMost(1f)
            val dstW = (srcW * scale).roundToInt().coerceAtLeast(2)
            val dstH = (srcH * scale).roundToInt().coerceAtLeast(2)

            reader = GlFrameReader(srcW, srcH, dstW, dstH).also { it.init(withAlpha = false) }

            // 创建并配置解码器：Dolby Vision 在无 DV 硬解或 configure 失败时自动回退 HEVC 解码器抽帧
            codec = openVideoDecoder(videoFormat, videoMime, reader.surface)
            if (codec == null) {
                AppLog.w("[Thumb] video-fallback no-decoder mime=$videoMime uri=$uri")
                return null
            }
            codec.start()

            extractor.selectTrack(videoTrack)
            val seekUs = when {
                preferMid && durUs >= 2_000_000L -> durUs / 2L
                durUs >= 3_000_000L -> 2_000_000L
                durUs >= 1_500_000L -> durUs / 2L
                else -> 0L
            }
            if (seekUs > 0L) extractor.seekTo(seekUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)

            val info = MediaCodec.BufferInfo()
            val deadline = SystemClock.elapsedRealtime() + 2500L
            var inputEos = false
            var rendered = false
            var fedSamples = 0
            while (!rendered && !isCancelled(signal) && SystemClock.elapsedRealtime() < deadline && fedSamples < 90) {
                if (!inputEos) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)
                        if (buf != null) {
                            val n = extractor.readSampleData(buf, 0)
                            if (n < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputEos = true
                            } else {
                                val pts = extractor.sampleTime.coerceAtLeast(0L)
                                codec.queueInputBuffer(inIdx, 0, n, pts, 0)
                                extractor.advance()
                                fedSamples++
                            }
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000L)
                if (outIdx >= 0) {
                    val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    val doRender = !isConfig && info.size > 0
                    codec.releaseOutputBuffer(outIdx, doRender)
                    if (doRender) {
                        rendered = true
                    } else if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        break
                    }
                } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER && inputEos) {
                    break
                }
            }
            if (!rendered || isCancelled(signal) || !reader.updateColor(1200L)) return null
            val raw = reader.renderAndRead()
            if (isCancelled(signal)) {
                raw.recycle()
                return null
            }
            val out = if (rotation == 0) raw else {
                val m = Matrix().apply { setRotate(rotation.toFloat(), raw.width / 2f, raw.height / 2f) }
                val rot = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, false)
                if (rot !== raw) raw.recycle()
                rot
            }
            // 视频帧不透明：显式清除 ARGB_8888 默认 alpha 标记，防止金字塔缓存误用慢速无损 PNG 压缩！
            runCatching { out.setHasAlpha(false) }
            out
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            AppLog.w("[Thumb] video-fallback codec exception: ${t.message} uri=$uri")
            null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { reader?.release() }
            runCatching { extractor.release() }
            runCatching { pfd?.close() }
            runCatching { fis?.close() }
            GlLock.unlock()
        }
    }

    /** 尝试创建并配置视频解码器；Dolby Vision 失败时自动回退到 HEVC 解码器 */
    private fun openVideoDecoder(format: MediaFormat, mimeType: String, surface: android.view.Surface): MediaCodec? {
        runCatching {
            val c = MediaCodec.createDecoderByType(mimeType)
            try {
                c.configure(format, surface, null, 0)
                return c
            } catch (t: Throwable) {
                runCatching { c.release() }
                throw t
            }
        }
        if (mimeType.equals("video/dolby-vision", ignoreCase = true)) {
            return runCatching {
                format.setString(MediaFormat.KEY_MIME, MediaFormat.MIMETYPE_VIDEO_HEVC)
                val c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_HEVC)
                try {
                    c.configure(format, surface, null, 0)
                    c
                } catch (t: Throwable) {
                    runCatching { c.release() }
                    throw t
                }
            }.getOrNull()
        }
        return null
    }

    /**
     * 轻量扫描文件头/尾（最多读 512KB）判断 MP4/MOV 容器是否包含 `vide` 轨道句柄或已知视频 codec tag。
     * 用于区分「含 VVC/AV1 等系统未收录视频轨的真实视频」与「纯音频伪装成 .mp4 的文件」。
     */
    private fun hasMp4VideoHandler(): Boolean = runCatching {
        fun scanChunk(bytes: ByteArray): Boolean {
            fun hasTag(tag: String): Boolean {
                val t = tag.toByteArray(Charsets.US_ASCII)
                if (bytes.size < t.size) return false
                outer@ for (i in 0..(bytes.size - t.size)) {
                    for (j in t.indices) {
                        if (bytes[i + j] != t[j]) continue@outer
                    }
                    return true
                }
                return false
            }
            return hasTag("vvc1") || hasTag("vvi1") || hasTag("dvh1") || hasTag("dvhe") ||
                hasTag("av01") || (hasTag("hdlr") && hasTag("vide"))
        }

        // 先试小文件全量（≤ 1MB，如 moov 在尾部的 300KB MP4）
        val small = readBytesCapped(1024 * 1024L)
        if (small != null) return@runCatching scanChunk(small)

        // 大文件：仅读开头 256KB（不分配整文件内存）
        val head = ByteArray(256 * 1024)
        val input: InputStream? = if (uri.scheme == "file") {
            uri.path?.let { File(it).takeIf { f -> f.isFile }?.inputStream() }
        } else {
            context.contentResolver.openInputStream(uri)
        }
        val read = input?.use { stream ->
            var off = 0
            while (off < head.size) {
                val n = stream.read(head, off, head.size - off)
                if (n <= 0) break
                off += n
            }
            off
        } ?: 0
        if (read <= 0) false else scanChunk(if (read == head.size) head else head.copyOf(read))
    }.getOrDefault(false)

    /** 快速采样 4×4 网格判断是否为纯黑首帧（用于跳过视频黑场淡入，极低开销 <0.01ms） */
    private fun isNearlyBlack(bmp: Bitmap): Boolean {
        val w = bmp.width
        val h = bmp.height
        if (w < 4 || h < 4) return false
        for (iy in 1..4) {
            val py = (h * iy) / 5
            for (ix in 1..4) {
                val px = (w * ix) / 5
                val c = bmp.getPixel(px, py)
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                if (r >= 18 || g >= 18 || b >= 18) return false
            }
        }
        return true
    }

    private fun sampledDecode(signal: CancellationSignal? = null): Bitmap? = runCatching {
        if (isCancelled(signal)) return null
        val bmp = if (uri.scheme == "file") {
            val f = uri.path?.let { File(it) } ?: return null
            if (!f.isFile) return null
            decodeFileSampled(f)
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || isCancelled(signal)) return null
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
        } ?: return null
        if (isCancelled(signal)) {
            bmp.recycle()
            return null
        }
        val oriented = applyExifOrientation(bmp, readExifOrientation())
        scaleDownIfNeeded(oriented, targetPx)
    }.getOrNull()

    /** 读取 EXIF 方向（优先本地 File 零 IPC，不加载像素；用于 BitmapFactory / RAW 预览路径补全方向） */
    private fun readExifOrientation(): Int = runCatching {
        val localFile = resolveReadableLocalFile()
        if (localFile != null) {
            ExifInterface(localFile.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } else if (uri.scheme == "file") {
            val p = uri.path ?: return ExifInterface.ORIENTATION_NORMAL
            ExifInterface(p).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } else {
            context.contentResolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
        }
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun applyExifOrientation(bmp: Bitmap, orientation: Int): Bitmap {
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                m.setRotate(90f)
                m.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> m.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                m.setRotate(-90f)
                m.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> m.setRotate(270f)
            else -> return bmp
        }
        return runCatching {
            val out = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (out !== bmp) bmp.recycle()
            out
        }.getOrDefault(bmp)
    }

    /**
     * RAW / DNG 阶梯零大内存分配缩略图通道（v1.5.9 修复小米 50MP+ DNG >48MB 全失败问题）：
     * 1. `rawSys`：MediaStore URI 优先直接取系统缩略图（5–15ms，零 80MB 读盘）；
     * 2. `rawExifThumb`：直接通过 File/FD 跑 `ExifInterface.thumbnailBytes`（仅读 EXIF 头，零整文件分配）；
     * 3. `rawImgDec`：Android 10+ 平台 `ImageDecoder`（Skia 原生支持 DNG 并按目标尺寸缩放）；
     * 4. `rawPreview`：流式仅读前 16MB 扫描内嵌 JPEG 预览（不再因文件 >48MB 直接拒读）；
     * 5. `rawLibRaw`：仅上述均未命中且文件 ≤48MB 时才回退 `RawLock + RawDecoder`。
     */
    private fun decodeRawThumbFast(signal: CancellationSignal?, stage: AtomicReference<String>?): Bitmap? = runCatching {
        if (isCancelled(signal)) return null

        // 1. MediaStore 优先系统缩略图（零整文件读入内存）
        if (isMediaStoreUri() && signal != null) {
            val tSys0 = SystemClock.elapsedRealtime()
            val sysBmp = systemThumbnail(signal)
            activeTrace?.sysMs = SystemClock.elapsedRealtime() - tSys0
            if (sysBmp != null) {
                stage?.set("rawSys")
                activeTrace?.finalStage = "rawSys"
                return scaleDownIfNeeded(sysBmp, targetPx)
            }
            if (isCancelled(signal)) return null
        }

        // 2. ExifInterface 直读文件/FD 提取内嵌缩略图（不把 80MB DNG 读入堆）
        val exifThumb = runCatching {
            val tExif0 = SystemClock.elapsedRealtime()
            val localFile = resolveReadableLocalFile()
            var pfd: android.os.ParcelFileDescriptor? = null
            val exif = try {
                if (localFile != null) {
                    ExifInterface(localFile.path)
                } else {
                    pfd = context.contentResolver.openFileDescriptor(uri, "r")
                    pfd?.let { ExifInterface(it.fileDescriptor) }
                }
            } finally {
                runCatching { pfd?.close() }
            }
            activeTrace?.exifMs = SystemClock.elapsedRealtime() - tExif0
            exif?.thumbnailBytes?.takeIf { it.size >= 1024 }?.let { tb ->
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.RGB_565
                    inTempStorage = decodeTempStorage.get()
                }
                val bmp = BitmapFactory.decodeByteArray(tb, 0, tb.size, opts)
                bmp?.let {
                    val orient = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                    applyExifOrientation(scaleDownIfNeeded(it, targetPx), orient)
                }
            }
        }.getOrNull()
        if (exifThumb != null) {
            stage?.set("rawExifThumb")
            activeTrace?.finalStage = "rawExifThumb"
            return exifThumb
        }
        if (isCancelled(signal)) return null

        // 3. 平台 ImageDecoder（Android 10+ 原生支持 DNG）
        stage?.set("rawImgDec")
        activeTrace?.finalStage = "rawImgDec"
        platformDecode(signal)?.let { bmp ->
            return scaleDownIfNeeded(bmp, targetPx)
        }
        if (isCancelled(signal)) return null

        // 4. 流式读前 16MB 扫描内嵌 JPEG 预览（支持 >48MB / 80MB+ 相机 DNG，不因体积上限直接放弃）
        stage?.set("rawPreview")
        activeTrace?.finalStage = "rawPreview"
        val prefixBytes = readPrefixBytes(16 * 1024 * 1024, signal)
        if (prefixBytes != null && !isCancelled(signal)) {
            extractRawEmbeddedPreview(prefixBytes, signal)?.let { return it }
        }
        if (isCancelled(signal)) return null

        // 5. 最终兜底：仅 ≤48MB 时交由 LibRaw 软解
        val bytes = readBytesCapped(MAX_CUSTOM_THUMB_BYTES, signal) ?: return null
        if (isCancelled(signal)) return null
        stage?.set("rawLibRaw")
        activeTrace?.finalStage = "rawLibRaw"
        val thumbBudget = max(targetPx.toLong() * targetPx * 8L, 1024L * 1024L)
        val raw = decodeViaLibRawLocked(bytes, thumbBudget, signal)
        raw?.let { scaleDownIfNeeded(it, targetPx) }
    }.getOrNull()

    /** 流式读取文件前 [maxBytes] 字节（不因总文件超过上限而返回 null，专供超大 RAW/DNG 前缀预览扫描） */
    private fun readPrefixBytes(maxBytes: Int, signal: CancellationSignal?): ByteArray? = runCatching {
        if (isCancelled(signal) || maxBytes <= 0) return null
        val localFile = resolveReadableLocalFile()
        if (localFile != null) {
            val len = localFile.length().coerceIn(0L, maxBytes.toLong()).toInt()
            if (len <= 0) return null
            val out = ByteArray(len)
            FileInputStream(localFile).use { fis ->
                var off = 0
                while (off < len) {
                    if (isCancelled(signal)) return null
                    val n = fis.read(out, off, len - off)
                    if (n <= 0) break
                    off += n
                }
                return if (off == len) out else out.copyOf(off)
            }
        }
        if (uri.scheme == "file") return null
        val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
        try {
            val statLen = pfd.statSize
            val cap = if (statLen > 0L) minOf(statLen, maxBytes.toLong()).toInt() else maxBytes
            FileInputStream(pfd.fileDescriptor).use { fis ->
                val out = ByteArrayOutputStream(minOf(cap, 256 * 1024))
                val buf = ByteArray(64 * 1024)
                var total = 0
                while (total < cap) {
                    if (isCancelled(signal)) return null
                    val want = minOf(buf.size, cap - total)
                    val n = fis.read(buf, 0, want)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    total += n
                }
                if (total <= 0) null else out.toByteArray()
            }
        } finally {
            runCatching { pfd.close() }
        }
    }.getOrNull()

    /** 无锁零拷贝提取 RAW 内的最大内嵌 JPEG 预览（或 EXIF 缩略图） */
    private fun extractRawEmbeddedPreview(bytes: ByteArray, signal: CancellationSignal?): Bitmap? {
        if (isCancelled(signal) || bytes.size < 64) return null
        var bestStart = -1
        var bestLen = 0
        val limit = minOf(bytes.size - 4, 32 * 1024 * 1024)
        var i = 0
        while (i < limit) {
            if ((bytes[i].toInt() and 0xFF) == 0xFF &&
                (bytes[i + 1].toInt() and 0xFF) == 0xD8 &&
                (bytes[i + 2].toInt() and 0xFF) == 0xFF
            ) {
                if (isCancelled(signal)) return null
                var j = i + 3
                val endCap = minOf(bytes.size - 1, i + 12 * 1024 * 1024)
                while (j < endCap) {
                    if ((bytes[j].toInt() and 0xFF) == 0xFF && (bytes[j + 1].toInt() and 0xFF) == 0xD9) {
                        val len = j + 2 - i
                        if (len >= 8 * 1024 && len > bestLen) {
                            bestStart = i
                            bestLen = len
                        }
                        i = j + 2
                        break
                    }
                    j++
                }
                if (j >= endCap) i += 3
                // 已找到足够清晰的 >=128KB 相机大预览，无需继续扫完 40MB 传感器原始数据
                if (bestLen >= 128 * 1024 && i > 4 * 1024 * 1024) break
            } else {
                i++
            }
        }
        if (bestStart >= 0 && bestLen > 0) {
            val tempBuf = decodeTempStorage.get()
            val bounds = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
                inTempStorage = tempBuf
            }
            BitmapFactory.decodeByteArray(bytes, bestStart, bestLen, bounds)
            if (bounds.outWidth > 0 && bounds.outHeight > 0 && !isCancelled(signal)) {
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, targetPx)
                    inPreferredConfig = Bitmap.Config.RGB_565
                    inTempStorage = tempBuf
                }
                val bmp = BitmapFactory.decodeByteArray(bytes, bestStart, bestLen, opts)
                if (bmp != null) {
                    val scaled = scaleDownIfNeeded(bmp, targetPx)
                    return applyExifOrientation(scaled, readExifOrientation())
                }
            }
        }
        // 次选：ExifInterface 缩略图
        val exifThumb = runCatching {
            val localFile = resolveReadableLocalFile()
            val exif = if (localFile != null) ExifInterface(localFile.path)
            else context.contentResolver.openInputStream(uri)?.use { ExifInterface(it) }
            exif?.thumbnailBytes?.let { tb ->
                val bmp = BitmapFactory.decodeByteArray(tb, 0, tb.size)
                bmp?.let {
                    val orient = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                    applyExifOrientation(scaleDownIfNeeded(it, targetPx), orient)
                }
            }
        }.getOrNull()
        return exifThumb
    }

    private fun decodeViaLibRawLocked(bytes: ByteArray, thumbBudget: Long, signal: CancellationSignal?): Bitmap? {
        if (isCancelled(signal)) return null
        activeTrace?.finalStage = "rawLibRaw"
        val w0 = SystemClock.elapsedRealtime()
        val locked = try {
            RawLock.tryLock(3_000L, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        val waitMs = SystemClock.elapsedRealtime() - w0
        if (waitMs > 0L) activeTrace?.let { it.lockWaitMs += waitMs }
        if (!locked) return null
        return try {
            if (isCancelled(signal)) null
            else runCatching { RawDecoder.decode(bytes, thumbBudget, context.cacheDir)?.bitmap }.getOrNull()
        } finally {
            RawLock.unlock()
        }
    }

    /**
     * 项目自研全格式解码兜底（需求 #21 + v1.5.7 满核无锁直解）：
     * - 纯 TIFF（`.tif`/`.tiff`）直接调用无状态线程安全的 [TiffDecoder]，彻底绕开单线程 `RawLock` + 写临时文件；
     * - RAW 优先无锁内嵌预览提取，仅无预览才走 `RawLock`；
     * - SVG / JXL / HEIF / WebP / BMP 全部满核并行（仅 >20MP 巨幅 JXL 受 `giantNativeSem` 保护）。
     */
    private fun customDecode(
        signal: CancellationSignal? = null,
        stage: AtomicReference<String>? = null
    ): Pair<Bitmap?, String?> = runCatching {
        if (isCancelled(signal)) return null to null
        val bytes = readBytesCapped(MAX_CUSTOM_THUMB_BYTES, signal) ?: return null to null
        if (isCancelled(signal)) return null to null
        val format = FormatSniffer.detect(bytes)
        if (format == ImageFormat.UNKNOWN || format == ImageFormat.WEBP2) return null to format.label
        if (format == ImageFormat.AVIF) {
            // 若实际内容为 AVIF（即便扩展名缺失），走安全满核 AVIF 通道
            val avifBmp = decodeAvifThumbFromBytes(bytes, signal, stage)
            return avifBmp?.let { scaleDownIfNeeded(it, targetPx) } to format.label
        }
        decodeCustomBytes(bytes, format, signal) to format.label
    }.onFailure { t ->
        if (t is CancellationException) throw t
        if (!isCancelled(signal)) {
            AppLog.w("[Thumb] 自研兜底解码失败：$uri -> ${t.javaClass.simpleName}:${t.message}")
        }
    }.getOrDefault(null to null)

    private fun decodeCustomBytes(bytes: ByteArray, format: ImageFormat, signal: CancellationSignal?): Bitmap? {
        if (isCancelled(signal)) return null
        // 缩略图像素预算：足够按目标档位解码，避免为缩略图分配几十 MB 位图
        val thumbBudget = max(targetPx.toLong() * targetPx * 8L, 1024L * 1024L)
        val rawBmp: Bitmap? = when (format) {
            ImageFormat.SVG ->
                SoftwareDecoders.decode(ImageFormat.SVG, bytes, thumbBudget, false, false, null).bitmap
            ImageFormat.JXL -> {
                if (isHugeImageHint()) {
                    withGiantNative(signal) {
                        SoftwareDecoders.decode(ImageFormat.JXL, bytes, thumbBudget, false, false, null).bitmap
                    }
                } else {
                    SoftwareDecoders.decode(ImageFormat.JXL, bytes, thumbBudget, false, false, null).bitmap
                }
            }
            ImageFormat.JXR -> {
                if (isHugeImageHint()) {
                    withGiantNative(signal) {
                        SoftwareDecoders.decode(ImageFormat.JXR, bytes, thumbBudget, false, false, null).bitmap
                    }
                } else {
                    SoftwareDecoders.decode(ImageFormat.JXR, bytes, thumbBudget, false, false, null).bitmap
                }
            }
            ImageFormat.TIFF -> {
                // 纯 TIFF（.tif/.tiff）直走 100% 无锁线程安全 TiffDecoder，绝不抢单线程 RawLock！
                val isPlainTiff = ext == "tif" || ext == "tiff" || mime.equals("image/tiff", ignoreCase = true)
                if (isPlainTiff && !isRawHint()) {
                    runCatching { TiffDecoder.decode(bytes, thumbBudget).bitmap }.getOrNull()
                        ?: extractRawEmbeddedPreview(bytes, signal)
                        ?: decodeViaLibRawLocked(bytes, thumbBudget, signal)
                } else {
                    extractRawEmbeddedPreview(bytes, signal)
                        ?: decodeViaLibRawLocked(bytes, thumbBudget, signal)
                        ?: runCatching { TiffDecoder.decode(bytes, thumbBudget).bitmap }.getOrNull()
                }
            }
            ImageFormat.HEIF -> HeicDecoder.decode(bytes, thumbBudget, wideColor = false).bitmap
            ImageFormat.RAW ->
                extractRawEmbeddedPreview(bytes, signal)
                    ?: decodeViaLibRawLocked(bytes, thumbBudget, signal)
            ImageFormat.WEBP, ImageFormat.BMP, ImageFormat.GIF, ImageFormat.ICO ->
                SoftwareDecoders.decode(format, bytes, thumbBudget, false, false, null).bitmap
            ImageFormat.JPEG, ImageFormat.PNG ->
                SystemDecoder.decode(bytes, thumbBudget).bitmap
            else -> null
        }
        if (isCancelled(signal)) {
            rawBmp?.recycle()
            return null
        }
        return rawBmp?.let { scaleDownIfNeeded(it, targetPx) }
    }

    /**
     * 安全且满核并行的 AVIF 缩略图解码（v1.5.8 修复 12MP Grid AVIF 暗坑 + 内嵌 thmb 极速直提）：
     * 1. 若尺寸已知超巨（>24MP，如 50MP Grid AVIF）：先试 `AvifTiledRegionDecoder.tryOpenGrid` 流式读头部 `meta` 盒
     *    （支持内嵌 `thmb` 极速提取与 50MP Grid 分块拼装，受 `giantNativeSem(2)` 保护）；
     * 2. 常规及 12MP–24MP AVIF（含相机 `4032×3024` 12.2MP Grid AVIF）：直接通过本地 `File(path)` 零 IPC 读字节，
     *    - **优先 0.01ms 快速提取内嵌 `thmb` 缩略图**（若存在 ≥192px `av01` 缩略图直接 2ms 秒解）；
     *    - 若头部实测为 `>24MP` 超巨 Grid：转 `tryOpenGrid`；
     *    - 损坏/截断 AVIF（如 96B）：探测与 `getSize()` 均无有效尺寸时 <1ms 秒退；
     *    - `≤20MP`（无论单帧还是 12–20MP Grid）：完全无锁满核并发跑 `ThreadLocal<Coder>.decodeSampled(..., RGB_565)`
     *      （API 31+ 非 Grid 且本机原生自检通过 `NativeSelfTest.State.OK` 时优先本进程 `ImageDecoder`）；
     *    - 仅 `>20MP` 巨幅单帧（如 24MP `6000×4000`）受 `giantNativeSem(2)` 窄内存保护防 OOM。
     */
    private fun decodeAvifThumbSafe(signal: CancellationSignal?, stage: AtomicReference<String>?): Bitmap? {
        if (isCancelled(signal)) return null
        val hintUltraGrid = hintWidth > 0 && hintHeight > 0 &&
            (hintWidth.toLong() * hintHeight.toLong() > 24_000_000L)

        // 仅当已知超巨（>24MP，如 50MP）时先走流式 grid 避免读整文件；12MP–24MP 直接零 IPC 读字节多核并发
        if (hintUltraGrid) {
            decodeAvifGridIfApplicable(signal, stage)?.let { return it }
            if (isCancelled(signal)) return null
        }

        stage?.set("avifCoder")
        activeTrace?.finalStage = "avifCoder"
        val bytes = readBytesCapped(MAX_CUSTOM_THUMB_BYTES, signal) ?: run {
            return if (!hintUltraGrid) decodeAvifGridIfApplicable(signal, stage) else null
        }
        if (isCancelled(signal)) return null
        val format = FormatSniffer.detect(bytes)
        if (format != ImageFormat.AVIF) {
            if (format == ImageFormat.UNKNOWN || format == ImageFormat.WEBP2) return null
            return decodeCustomBytes(bytes, format, signal)
        }
        return decodeAvifThumbFromBytes(bytes, signal, stage, alreadyTriedGrid = hintUltraGrid)
    }

    private fun decodeAvifGridIfApplicable(signal: CancellationSignal?, stage: AtomicReference<String>?): Bitmap? {
        if (isCancelled(signal)) return null
        stage?.set("avifGrid")
        activeTrace?.finalStage = "avifGrid"
        val gridDec = runCatching { AvifTiledRegionDecoder.tryOpenGrid(context, uri) }.getOrNull() ?: return null
        return withGiantNative(signal) {
            signal?.setOnCancelListener { runCatching { gridDec.close() } }
            try {
                if (isCancelled(signal)) return@withGiantNative null
                val base = runCatching { gridDec.decodeBaseBitmap(targetPx.coerceAtLeast(1024)) }.getOrNull()
                    ?: return@withGiantNative null
                if (isCancelled(signal)) {
                    base.recycle()
                    return@withGiantNative null
                }
                val scaled = scaleDownIfNeeded(base, targetPx)
                if (gridDec.av1Config?.hasAlpha != true) {
                    runCatching { scaled.setHasAlpha(false) }
                }
                scaled
            } finally {
                signal?.setOnCancelListener(null)
                runCatching { gridDec.close() }
            }
        }.also {
            if (it == null) runCatching { gridDec.close() }
        }
    }

    /**
     * 极速提取 AVIF 容器 `meta/iref/thmb` 内嵌缩略图（若文件头 128KB 内不含 `thmb` 盒 0.01ms 秒返回 null）。
     * 严格校验 `iref/thmb` 指向 `primary.id` 的真实缩略图 itemId（绝不误取 HDR gainmap / 深度图等辅助 av01 项）。
     * 若命中 ≥192px 的 `av01` 内嵌缩略图，零全图解码 ~2ms 直接出图！
     */
    private fun extractEmbeddedAvifThmb(bytes: ByteArray, signal: CancellationSignal?): Bitmap? {
        if (isCancelled(signal) || bytes.size < 64) return null
        // 极速前置过滤：前 128KB 无 "thmb" 字节直接跳过，零分配
        val scanLimit = minOf(bytes.size - 4, 128 * 1024)
        var foundThmbTag = false
        var i = 0
        while (i <= scanLimit) {
            if (bytes[i] == 0x74.toByte() && bytes[i + 1] == 0x68.toByte() &&
                bytes[i + 2] == 0x6D.toByte() && bytes[i + 3] == 0x62.toByte()
            ) {
                foundThmbTag = true
                break
            }
            i++
        }
        if (!foundThmbTag) return null

        return runCatching {
            val parsed = AvifItemExtractor.parse(bytes)
            val primary = parsed.primary
            val thmbId = findAvifThmbItemId(bytes, primary.id) ?: return@runCatching null
            val thumbItem = parsed.items.firstOrNull { item ->
                item.id == thmbId &&
                    item.id != primary.id &&
                    item.id != parsed.alpha?.id &&
                    item.type == "av01" &&
                    item.hasPayload &&
                    item.av1c != null &&
                    minOf(item.width, item.height) >= 192
            } ?: return@runCatching null
            if (isCancelled(signal)) return@runCatching null

            val slice = com.agallary.decode.HdrNativeDecoder.resolveObuSlice(bytes, thumbItem)
                ?: return@runCatching null
            val rotDeg = if (thumbItem.rotationDegrees != 0) thumbItem.rotationDegrees else primary.rotationDegrees
            val mirrorAxis = if (thumbItem.mirrorAxis >= 0) thumbItem.mirrorAxis else primary.mirrorAxis
            val short = minOf(thumbItem.width, thumbItem.height).coerceAtLeast(1)
            val scale = if (short > targetPx) targetPx.toFloat() / short else 1f
            val dstW = (thumbItem.width * scale).roundToInt().coerceIn(1, thumbItem.width)
            val dstH = (thumbItem.height * scale).roundToInt().coerceIn(1, thumbItem.height)
            val bmp = com.agallary.decode.HdrNativeDecoder.decodeAv1ObuSdrSlice(
                primaryBuf = slice.first,
                primaryOffset = slice.second,
                primaryLength = slice.third,
                targetW = dstW,
                targetH = dstH,
                rotDeg = rotDeg,
                mirrorAxis = mirrorAxis,
                maxThreads = 2,
                useRgb565 = true
            )
            if (bmp != null && isCancelled(signal)) {
                bmp.recycle()
                null
            } else bmp
        }.getOrNull()
    }

    /** 精确解析 ISO BMFF `meta -> iref -> thmb` 盒，返回指向 [primaryId] 的缩略图 fromItemId */
    private fun findAvifThmbItemId(bytes: ByteArray, primaryId: Int): Int? {
        fun u16(o: Int): Int = ((bytes[o].toInt() and 0xFF) shl 8) or (bytes[o + 1].toInt() and 0xFF)
        fun u32(o: Int): Int = ((bytes[o].toInt() and 0xFF) shl 24) or
            ((bytes[o + 1].toInt() and 0xFF) shl 16) or
            ((bytes[o + 2].toInt() and 0xFF) shl 8) or
            (bytes[o + 3].toInt() and 0xFF)
        fun fourcc(o: Int): String = String(bytes, o, 4, Charsets.US_ASCII)

        fun findChild(start: Int, end: Int, want: String): Pair<Int, Int>? {
            var p = start
            while (p + 8 <= end) {
                val szRaw = u32(p).toLong() and 0xFFFFFFFFL
                val type = fourcc(p + 4)
                val (hdr, boxEnd) = when {
                    szRaw == 0L -> 8 to end
                    szRaw == 1L -> {
                        if (p + 16 > end) return null
                        val hi = u32(p + 8).toLong() and 0xFFFFFFFFL
                        val lo = u32(p + 12).toLong() and 0xFFFFFFFFL
                        val sz64 = (hi shl 32) or lo
                        if (sz64 < 16L || p + sz64 > end) return null
                        16 to (p + sz64.toInt())
                    }
                    szRaw < 8L || p + szRaw > end -> return null
                    else -> 8 to (p + szRaw.toInt())
                }
                if (type == want) return (p + hdr) to boxEnd
                p = boxEnd
            }
            return null
        }

        val (metaPayload, metaEnd) = findChild(0, bytes.size, "meta") ?: return null
        if (metaPayload + 4 > metaEnd) return null
        val (irefPayload, irefEnd) = findChild(metaPayload + 4, metaEnd, "iref") ?: return null
        if (irefPayload + 4 > irefEnd) return null
        val version = bytes[irefPayload].toInt() and 0xFF
        val idSize = if (version == 0) 2 else 4
        var p = irefPayload + 4
        while (p + 8 <= irefEnd) {
            val sz = u32(p)
            val type = fourcc(p + 4)
            if (sz < 8 || p + sz > irefEnd) break
            if (type == "thmb") {
                var r = p + 8
                val boxEnd = p + sz
                if (r + idSize + 2 <= boxEnd) {
                    val fromId = if (idSize == 2) u16(r) else u32(r)
                    r += idSize
                    val refCount = u16(r)
                    r += 2
                    for (k in 0 until refCount) {
                        if (r + idSize > boxEnd) break
                        val toId = if (idSize == 2) u16(r) else u32(r)
                        r += idSize
                        if (toId == primaryId) return fromId
                    }
                }
            }
            p += sz
        }
        return null
    }

    private fun decodeAvifThumbFromBytes(
        bytes: ByteArray,
        signal: CancellationSignal?,
        stage: AtomicReference<String>?,
        alreadyTriedGrid: Boolean = false
    ): Bitmap? = runCatching {
        if (isCancelled(signal) || bytes.size < 16) return null

        // 0. 优先尝试提取内嵌 thmb 缩略图（若无 thmb 仅耗时 0.01ms）
        extractEmbeddedAvifThmb(bytes, signal)?.let { thmbBmp ->
            stage?.set("avifThmb")
            activeTrace?.finalStage = "avifThmb"
            return thmbBmp
        }
        if (isCancelled(signal)) return null

        val info = runCatching { AvifProbe.inspectFast(bytes) }.getOrNull()

        // 仅超巨 Grid AVIF（>24MP，如 50MP）才走流式分块底图；12MP–24MP（含 4032×3024 相机图）直接多核软解！
        if (!alreadyTriedGrid && info != null && info.grid && info.pixels > 24_000_000L) {
            decodeAvifGridIfApplicable(signal, stage)?.let { return it }
            if (isCancelled(signal)) return null
        }

        val (srcW, srcH) = if (info != null && info.width > 0 && info.height > 0) {
            info.width to info.height
        } else {
            val sz = runCatching { com.agallary.decode.AvifSoftwareDecoder.getSize(bytes) }.getOrNull()
            if (sz == null || sz.first <= 0 || sz.second <= 0) {
                // 头部与 getSize 均无有效尺寸（如截断/损坏 AVIF）：立即返回，绝不尝试无保护 decode()
                return null
            }
            sz.first to sz.second
        }
        if (isCancelled(signal)) return null

        val short = minOf(srcW, srcH).coerceAtLeast(1)
        val scale = if (short > targetPx) targetPx.toFloat() / short else 1f
        val dstW = (srcW * scale).roundToInt().coerceIn(1, srcW)
        val dstH = (srcH * scale).roundToInt().coerceIn(1, srcH)
        val pixels = srcW.toLong() * srcH.toLong()
        val isGiant = pixels > 20_000_000L

        // 预生成路径（activeHints != null）100% 跳过 ImageDecoder（规避部分机型 HeifDecoderImpl 4s 超时坑），直走多核 libavif/dav1d；
        // HDR（PQ/HLG）AVIF 也一律走 libdav1d + 目标色域 MaxRGB BT.2390，避免系统 ImageDecoder(LOW_RAM) 色调映射偏色/与大图不一致；
        // 非预生成实时浏览路径亦带全局 avifPlatformBroken 熔断（任一次 ≥800ms 或失败即永久改走 avifCoder）
        if (activeHints == null && !avifPlatformBroken.get() &&
            Build.VERSION.SDK_INT >= 31 && info?.grid != true && info?.color?.isHdr != true &&
            !isGiant && srcW <= 4096 && srcH <= 4096 &&
            isPlatformAvifOk(context)
        ) {
            stage?.set("avifImgDec")
            activeTrace?.finalStage = "avifImgDec"
            val tHw0 = SystemClock.elapsedRealtime()
            val hwBmp = runCatching {
                val src = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
                ImageDecoder.decodeBitmap(src) { decoder, _, _ ->
                    signal?.throwIfCanceled()
                    decoder.setTargetSize(dstW, dstH)
                    decoder.setMemorySizePolicy(ImageDecoder.MEMORY_POLICY_LOW_RAM)
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.isMutableRequired = false
                }
            }.getOrNull()
            val hwMs = SystemClock.elapsedRealtime() - tHw0
            if (hwBmp != null) {
                if (hwMs >= 800L) {
                    avifPlatformBroken.set(true)
                    AppLog.w("[Thumb] avifImgDec slow (${hwMs}ms) -> 后续 AVIF 实时浏览直走 avifCoder")
                }
                if (isCancelled(signal)) {
                    hwBmp.recycle()
                    return null
                }
                return hwBmp
            } else if (!isCancelled(signal)) {
                avifPlatformBroken.set(true)
                AppLog.w("[Thumb] avifImgDec failed (${hwMs}ms) -> 后续 AVIF 实时浏览直走 avifCoder")
            }
        }

        stage?.set("avifDav1d")
        activeTrace?.finalStage = "avifDav1d"
        val useRgb565 = info?.av1?.hasAlpha != true

        fun runSoftDecode(): Bitmap? {
            if (isCancelled(signal)) return null
            // 2.4.0 前台全速预生成：每路 2 线程（超巨图 3 线程）释放 libdav1d 多核帧/瓦片并行吞吐
            val threads = if (activeHints != null) {
                if (isGiant) 3 else 2
            } else {
                if (isGiant) 6 else 4
            }
            val bmp = com.agallary.decode.AvifSoftwareDecoder.decode(
                bytes = bytes,
                targetW = dstW,
                targetH = dstH,
                useRgb565 = useRgb565,
                colorHint = info?.color,
                parsedHint = info?.parsedItem,
                maxThreads = threads
            )
            if (bmp != null && isCancelled(signal)) {
                bmp.recycle()
                return null
            }
            return bmp
        }

        // 常规单帧/Grid（≤20MP，含 12.2MP 相机图）完全无锁满核并发；仅 >20MP 巨幅单帧受 giantNativeSem(2) 防 OOM
        if (isGiant) {
            withGiantNative(signal) { runSoftDecode() }
        } else {
            runSoftDecode()
        }
    }.onFailure { t ->
        if (t is CancellationException) throw t
        if (!isCancelled(signal)) {
            AppLog.w("[Thumb] AVIF 缩略图解码失败：$uri -> ${t.javaClass.simpleName}:${t.message}")
        }
    }.getOrNull()

    /** 带体积上限与取消检查的文件读取：优先直读本地 File(path) 零 Binder IPC，否则单次 openFileDescriptor（仅 1 次 IPC） */
    private fun readBytesCapped(maxBytes: Long, signal: CancellationSignal? = null): ByteArray? {
        if (isCancelled(signal)) return null
        val localFile = resolveReadableLocalFile()
        if (localFile != null) {
            val len = localFile.length()
            if (len <= 0L || len > maxBytes) return null
            return localFile.inputStream().use { readStreamCapped(it, maxBytes, signal, len.toInt()) }
        }
        if (uri.scheme == "file") {
            val f = uri.path?.let { File(it) } ?: return null
            if (!f.isFile || f.length() <= 0L || f.length() > maxBytes) return null
            return f.inputStream().use { readStreamCapped(it, maxBytes, signal, f.length().toInt()) }
        }
        val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
        if (pfd != null) {
            return pfd.use { d ->
                val statLen = d.statSize
                if (statLen > maxBytes || isCancelled(signal)) return null
                val initCap = if (statLen in 1L..(8L * 1024 * 1024)) statLen.toInt() else 64 * 1024
                java.io.FileInputStream(d.fileDescriptor).use { readStreamCapped(it, maxBytes, signal, initCap) }
            }
        }
        return context.contentResolver.openInputStream(uri)?.use { readStreamCapped(it, maxBytes, signal, 64 * 1024) }
    }

    private fun readStreamCapped(
        input: InputStream,
        maxBytes: Long,
        signal: CancellationSignal? = null,
        initialCapacity: Int = 64 * 1024
    ): ByteArray? {
        val out = ByteArrayOutputStream(initialCapacity.coerceIn(4 * 1024, 2 * 1024 * 1024))
        val buf = tlStreamReadBuf.get()!!
        var total = 0L
        while (true) {
            if (isCancelled(signal)) return null
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun scaleDownIfNeeded(bmp: Bitmap, px: Int): Bitmap {
        val short = minOf(bmp.width, bmp.height)
        if (short <= px * 1.15f) return bmp
        val ratio = px.toFloat() / short
        val scaled = Bitmap.createScaledBitmap(
            bmp,
            (bmp.width * ratio).toInt().coerceAtLeast(1),
            (bmp.height * ratio).toInt().coerceAtLeast(1),
            true
        )
        if (scaled !== bmp) bmp.recycle()
        return scaled
    }

    class Factory(private val context: Context) : Fetcher.Factory<coil3.Uri> {
        override fun create(data: coil3.Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            if (data.scheme != "content" && data.scheme != "file" && data.scheme != "vault") return null
            return ThumbnailFetcher(context, data.toAndroidUri(), options, imageLoader)
        }
    }

    companion object {
        const val PARAM_MEDIA_KIND = "agallary_media_kind"
        const val PARAM_MEDIA_PATH = "agallary_media_path"
        val EXTRA_MEDIA_KIND = Extras.Key<String?>(default = null)
        val EXTRA_MEDIA_PATH = Extras.Key<String?>(default = null)
        /** 固定缩略图档位：含 96px 微缩略图档位（10–12 列单张 RGB_565 仅 ~18KB，内存可常驻 4,000+ 张） */
        private val BUCKETS = intArrayOf(96, 128, 192, 256, 384, 512)
        private val sampleCounter = AtomicInteger(0)

        /** 常规缩略图生成并发上限（与本地缓存极速读通道分离，避免阻塞缓存命中） */
        private val genSemaphore = Semaphore(6)
        /** 网格实时浏览用的重型自研软解 / 视频抽帧并发上限 */
        private val heavySemaphore = Semaphore(2)
        /** 保护真正占用 >80MB 原生内存的巨幅单帧（>20MP AVIF/JXL、>50MP 非 JPEG、>24MP Grid AVIF）：8 核开 4 路、4 核保持 2 路防 OOM */
        private val giantNativeSem = JSemaphore(
            (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4),
            true
        )
        /** 预生成视频并发信号量（(cores/2).coerceIn(3, 6)：8 核开 4 路、12 核开 6 路，充分释放多核吞吐） */
        private val prebuildVideoSem = JSemaphore(
            (Runtime.getRuntime().availableProcessors() / 2).coerceIn(3, 6),
            true
        )

        /** 排空浏览路径异步写盘队列，确保刚浏览加载的缩略图在预生成查重前已完全落盘 */
        internal fun awaitDiskWrites(timeoutMs: Long = 2_500L): Long = DiskIo.awaitDrain(timeoutMs)

        internal fun pendingDiskWriteCount(): Int = DiskIo.pendingCount()

        private val OPAQUE_EXTS = setOf(
            "jpg", "jpeg", "heic", "heif", "hif", "bmp",
            "dng", "cr2", "cr3", "nef", "nrw", "arw", "sr2", "raf", "orf", "rw2", "rwl", "pef", "srw", "x3f"
        )

        /**
         * 纯算法判断媒体格式是否必然不透明（绝不含透明通道）：
         * 视频、JPEG、HEIC/HEIF、BMP、相机 RAW 均强制走高速 JPEG 压缩（比误判 PNG 快 5–10× 且体积小 4×）；
         * PNG / WebP / GIF / AVIF / JXL / SVG / TIFF / ICO 与未知格式保留 `bitmap.hasAlpha()` 检测。
         */
        internal fun isOpaqueMediaFormat(isVideo: Boolean, mime: String, nameOrExt: String): Boolean {
            if (isVideo) return true
            val m = mime.trim().lowercase(Locale.US)
            if (m.startsWith("video/")) return true
            if (m == "image/jpeg" || m == "image/jpg" ||
                m == "image/heic" || m == "image/heif" ||
                m == "image/bmp" || m == "image/x-ms-bmp" ||
                m.contains("dng") || m.contains("raw")
            ) return true
            if (m == "image/png" || m == "image/webp" || m == "image/gif" ||
                m == "image/avif" || m == "image/jxl" || m == "image/svg+xml" ||
                m == "image/tiff" || m == "image/x-icon"
            ) return false
            val dot = nameOrExt.lastIndexOf('.')
            val e = (if (dot >= 0 && dot + 1 < nameOrExt.length) nameOrExt.substring(dot + 1) else nameOrExt)
                .trim()
                .lowercase(Locale.US)
            return e in OPAQUE_EXTS
        }
        /** 复用 32KB 流读取缓冲 */
        private val tlStreamReadBuf = ThreadLocal.withInitial { ByteArray(32 * 1024) }

        /**
         * 零分配内联解析 JPEG APP1(Exif) IFD0 Orientation（Tag 0x0112）：
         * 避免对每张普通 JPG 实例化重型 `ExifInterface`（解析 100+ 标签与 HashMap 分配）。
         * 返回 `1..8` 表示有效方向，返回 `0` 表示无法确定（回退 `ExifInterface`）。
         */
        internal fun parseExifOrientationInline(buf: ByteArray, app1Start: Int, app1End: Int): Int {
            // APP1 payload starts with "Exif\0\0" (6 bytes) followed by TIFF header (8 bytes)
            val tiffStart = app1Start + 6
            if (app1Start < 0 || tiffStart + 8 > app1End || app1End > buf.size) return 0
            if (buf[app1Start] != 0x45.toByte() || buf[app1Start + 1] != 0x78.toByte() ||
                buf[app1Start + 2] != 0x69.toByte() || buf[app1Start + 3] != 0x66.toByte() ||
                buf[app1Start + 4] != 0.toByte() || buf[app1Start + 5] != 0.toByte()
            ) return 0
            val b0 = buf[tiffStart].toInt() and 0xFF
            val b1 = buf[tiffStart + 1].toInt() and 0xFF
            val le = when {
                b0 == 0x49 && b1 == 0x49 -> true
                b0 == 0x4D && b1 == 0x4D -> false
                else -> return 0
            }
            fun u16(off: Int): Int = if (le) {
                (buf[off].toInt() and 0xFF) or ((buf[off + 1].toInt() and 0xFF) shl 8)
            } else {
                ((buf[off].toInt() and 0xFF) shl 8) or (buf[off + 1].toInt() and 0xFF)
            }
            fun u32(off: Int): Int = if (le) {
                (buf[off].toInt() and 0xFF) or
                    ((buf[off + 1].toInt() and 0xFF) shl 8) or
                    ((buf[off + 2].toInt() and 0xFF) shl 16) or
                    ((buf[off + 3].toInt() and 0xFF) shl 24)
            } else {
                ((buf[off].toInt() and 0xFF) shl 24) or
                    ((buf[off + 1].toInt() and 0xFF) shl 16) or
                    ((buf[off + 2].toInt() and 0xFF) shl 8) or
                    (buf[off + 3].toInt() and 0xFF)
            }
            if (u16(tiffStart + 2) != 42) return 0
            val ifd0Rel = u32(tiffStart + 4)
            if (ifd0Rel < 8) return 0
            val ifd0 = tiffStart + ifd0Rel
            if (ifd0 + 2 > app1End) return 0
            val count = u16(ifd0).coerceAtMost(128)
            var p = ifd0 + 2
            for (i in 0 until count) {
                if (p + 12 > app1End) break
                val tag = u16(p)
                if (tag == 0x0112) {
                    val value = u16(p + 8)
                    return if (value in 1..8) value else ExifInterface.ORIENTATION_NORMAL
                }
                p += 12
            }
            // IFD0 完整扫描未包含 0x0112：标准默认方向即 NORMAL
            return ExifInterface.ORIENTATION_NORMAL
        }
        /** 进程级实时浏览 avifImgDec 熔断开关（一旦 ImageDecoder 解 AVIF 失败或耗时 ≥800ms 即跳过，永久直走 libdav1d） */
        private val avifPlatformBroken = AtomicBoolean(false)
        /** LibRaw 原生状态非线程安全，可中断串行保护（仅在 RAW 无内嵌 JPEG 预览时才使用） */
        private val RawLock = ReentrantLock()
        /** GlFrameReader EGL 渲染单帧可中断串行保护 */
        private val GlLock = ReentrantLock()
        /** 复用 64B 魔数嗅探缓冲 */
        private val tlSniffBuf = ThreadLocal.withInitial { ByteArray(64) }
        /** 复用 16KB 解码临时缓冲，消除多核热路径每张图重复分配 inTempStorage 的 GC 抖动 */
        internal val decodeTempStorage = ThreadLocal.withInitial { ByteArray(16 * 1024) }
        /** 复用 128KB JPEG 头部读取缓冲，用于单次 open 内联解析 EXIF 与大图内嵌缩略图 */
        internal val headReadBuf = ThreadLocal.withInitial { ByteArray(128 * 1024) }
        /** 缓存本机原生 AVIF 自检结论（仅 State.OK 时才在 API 31+ 走 ImageDecoder，避免坏机型白等 4s） */
        @Volatile private var platformAvifState: Int = -1
        /** 检测出「无视频轨、仅含音频轨」的伪装视频 Uri 集合（供网格改画音符占位） */
        private val audioOnlyVideoUris = ConcurrentHashMap.newKeySet<String>()
        /** 进程级坏视频缩略图负缓存（有界 256 条、10 分钟 TTL），彻底消除滚动时对无解码器视频反复触发 893ms MediaCodec 重试 */
        private const val FAILED_VIDEO_MAX = 256
        private const val FAILED_VIDEO_TTL_MS = 10L * 60L * 1000L
        private val failedVideoUris = ConcurrentHashMap<String, Long>()

        fun markFailedVideo(uri: Uri) = markFailedVideoKey(uri.toString())

        internal fun markFailedVideoKey(key: String, nowMs: Long = SystemClock.elapsedRealtime()) {
            if (failedVideoUris.size >= FAILED_VIDEO_MAX) {
                failedVideoUris.clear()
            }
            failedVideoUris[key] = nowMs
        }

        fun isFailedVideo(uri: Uri): Boolean = isFailedVideoKey(uri.toString())

        internal fun isFailedVideoKey(key: String, nowMs: Long = SystemClock.elapsedRealtime()): Boolean {
            val ts = failedVideoUris[key] ?: return false
            if (nowMs - ts > FAILED_VIDEO_TTL_MS) {
                failedVideoUris.remove(key, ts)
                return false
            }
            return true
        }

        fun clearFailedVideo(uri: Uri) {
            failedVideoUris.remove(uri.toString())
        }

        internal fun clearAllFailedVideos() {
            failedVideoUris.clear()
        }

        internal fun clearFailedVideosForTest() {
            failedVideoUris.clear()
        }

        private fun isPlatformAvifOk(context: Context): Boolean {
            val cached = platformAvifState
            if (cached >= 0) return cached == NativeSelfTest.State.OK.code
            val state = runCatching {
                NativeSelfTest.stateOf(DeviceCapabilities(context.applicationContext)).code
            }.getOrDefault(NativeSelfTest.State.UNKNOWN.code)
            if (state != NativeSelfTest.State.UNKNOWN.code) {
                platformAvifState = state
            }
            return state == NativeSelfTest.State.OK.code
        }

        fun markAudioOnlyVideo(uri: Uri) {
            if (audioOnlyVideoUris.size > 512) audioOnlyVideoUris.clear()
            audioOnlyVideoUris += uri.toString()
        }

        fun isAudioOnlyVideo(uri: Uri): Boolean = audioOnlyVideoUris.contains(uri.toString())

        /** 自研缩略图解码读取单文件字节上限（48 MB） */
        private const val MAX_CUSTOM_THUMB_BYTES = 48L * 1024 * 1024

        private val AUDIO_EXTS = setOf(
            "mp3", "wav", "ogg", "flac", "m4a", "aac", "opus", "wma",
            "amr", "mid", "midi", "aiff", "aif", "ape", "dsf", "dff", "mka"
        )
        private val VIDEO_EXTS = setOf(
            "mp4", "mkv", "webm", "mov", "avi", "3gp", "ts", "m4v", "flv", "wmv", "ogv", "mpg", "mpeg"
        )
        private val RAW_EXTS = setOf(
            "dng", "cr2", "cr3", "nef", "nrw", "arw", "sr2", "raf", "orf", "rw2", "rwl", "pef", "srw", "x3f"
        )
        private val FAST_LOCAL_IMAGE_EXTS = setOf(
            "jpg", "jpeg", "png", "webp", "bmp", "gif"
        )
        private val IMAGE_EXTS = setOf(
            "jpg", "jpeg", "png", "webp", "gif", "bmp", "ico", "heic", "heif", "hif", "avif",
            "svg", "tif", "tiff", "jxl", "jxr", "wdp", "hdp",
            "dng", "cr2", "cr3", "nef", "nrw", "arw", "sr2", "raf", "orf", "rw2", "rwl", "pef", "srw", "x3f"
        )
        private val CUSTOM_FIRST_EXTS = setOf("svg", "tif", "tiff", "jxl", "jxr", "wdp", "hdp")

        /** 测量用开关：setprop log.tag.AgallaryNoThumbDisk D 时不读不写磁盘缓存 */
        val diskEnabled: Boolean by lazy {
            val off = android.util.Log.isLoggable("AgallaryNoThumbDisk", android.util.Log.DEBUG)
            AppLog.i("[Thumb] 全量本地持久缓存${if (off) "已关闭（测量开关）" else "开启"}")
            !off
        }

        /** 取不小于请求边长的最小档位；超过 512 也只给 512 */
        fun bucket(w: Int, h: Int): Int {
            val need = max(w, h).coerceAtLeast(1)
            return BUCKETS.firstOrNull { it >= need } ?: BUCKETS.last()
        }
    }
}


/**
 * 网格缩略图档位自适应策略（2.5.0，纯 JVM 可单测）：
 * - 按真实像素格宽（容器宽 - 水平内边距 - 单元格间距）与横竖屏高密度阈值精准映射请求像素；
 * - 横屏 24 列（如 2400px 宽约 ~100px/格）自动走 96px 微缩略图金字塔档位，杜绝解码 512px 大图浪费内存与 CPU；
 * - 横屏媒体库 4 列（约 ~580px/格）保持 512px 清晰档位，卡片封面锐利清晰。
 */
object GridThumbTierPolicy {
    private val PYRAMID_TIERS = intArrayOf(512, 256, 96)

    fun computeCellWidthPx(
        containerWidthPx: Int,
        horizontalPaddingPx: Int,
        cellGapPx: Int,
        columns: Int
    ): Int {
        val cols = columns.coerceAtLeast(1)
        val contentW = (containerWidthPx - horizontalPaddingPx.coerceAtLeast(0)).coerceAtLeast(cols)
        val totalGap = cellGapPx.coerceAtLeast(0) * (cols - 1)
        return ((contentW - totalGap).toFloat() / cols).roundToInt().coerceAtLeast(1)
    }

    fun detailThumbPx(
        cellWidthPx: Int,
        columns: Int,
        isLandscape: Boolean
    ): Int {
        val cell = cellWidthPx.coerceAtLeast(1)
        val microColThreshold = if (isLandscape) 20 else 10
        val compactColThreshold = if (isLandscape) 18 else 9
        return when {
            cell <= 108 -> 96
            columns >= microColThreshold && cell <= 144 -> 96
            columns >= compactColThreshold && cell <= 160 -> 128
            else -> cell.coerceIn(96, 720)
        }
    }

    fun detailThumbPxForContainer(
        containerWidthPx: Int,
        horizontalPaddingPx: Int,
        cellGapPx: Int,
        columns: Int,
        isLandscape: Boolean
    ): Int {
        val cell = computeCellWidthPx(containerWidthPx, horizontalPaddingPx, cellGapPx, columns)
        return detailThumbPx(cell, columns, isLandscape)
    }

    fun libraryCoverPx(
        containerWidthPx: Int,
        horizontalPaddingPx: Int,
        gridSpacingPx: Int,
        columns: Int,
        isLowPerf: Boolean
    ): Int {
        val cell = computeCellWidthPx(containerWidthPx, horizontalPaddingPx, gridSpacingPx, columns)
        val maxCap = if (isLowPerf) 384 else 512
        val snapped = if (cell in 240..272) 256 else cell
        return snapped.coerceIn(128, maxCap)
    }

    fun pyramidTierForPx(thumbPx: Int): Int {
        val bucket = ThumbnailFetcher.bucket(thumbPx, thumbPx)
        return ThumbPyrStore.selectTierSlot(
            tiers = PYRAMID_TIERS,
            count = PYRAMID_TIERS.size,
            requestedTier = bucket,
            allowLowerFallback = false
        )?.tier ?: bucket
    }
}

/** 暴露底层缓冲区的 ByteArrayOutputStream，消除缩略图压缩落盘时的 `toByteArray()` 额外拷贝 */
internal class ExposedByteArrayOutputStream(initialCapacity: Int) : ByteArrayOutputStream(initialCapacity) {
    fun rawBuffer(): ByteArray = buf
}

/**
 * 缩略图极速读取工具（供 ViewerScreen / PlayerScreen 第 0 帧无缝占位，消灭转圈与黑屏闪现）：
 * 1. [peekMemoryThumb]：主线程 O(1) 同步查 Coil 内存缓存（按 512 / 384 / 256 / 192 档位降序取最清晰的一张），零 IO、零解码、零功耗；
 * 2. [readDiskThumbFast]：在 Dispatchers.IO 优先无锁读取 `thumbs_v3` 单文件金字塔（回退 `thumbs_v2`），不触发慢速原图解码。
 */
object Thumbnails {
    internal val DESC_TIERS = intArrayOf(512, 384, 256, 192, 128, 96)
    private const val MAX_URI_KEY_MAP = 2048
    private val uriToLastKey = ConcurrentHashMap<String, String>()
    private val _cacheEpoch = MutableStateFlow(0)
    /** 缩略图重载/清理代数：清理或从查看器/息屏恢复后递增，驱动可见网格立刻补齐被驱逐的缩略图 */
    val cacheEpoch: kotlinx.coroutines.flow.StateFlow<Int> get() = _cacheEpoch

    /**
     * 清空缩略图相关进程级内存状态并递增 [cacheEpoch]：
     * - 清空 URI 键映射、网格已知失败集与视频失败缓存（不清空 inFlight，保留并发去重）；
     * - 绝不触碰原图、DecodeCache 或索引库。
     */
    fun resetInMemoryState() {
        uriToLastKey.clear()
        GridThumbBatchLoader.clearAllFailed()
        GridThumbBatchLoader.clearMemKeyCache()
        ThumbnailFetcher.clearAllFailedVideos()
        _cacheEpoch.value = _cacheEpoch.value + 1
    }

    /**
     * 轻量可见行恢复触发（用于 Activity `ON_RESUME` 亮屏恢复与查看器退出返回时间轴）：
     * - 保留有效缓存与坏视频负缓存，仅清理短暂失败记录并递增 [cacheEpoch]；
     * - 仍在内存中的格子 O(1) 直接跳过零开销，被 `onTrimMemory`/LRU 驱逐的可见格立即从本地盘瞬时恢复并重绘。
     */
    fun requestVisibleReload(reason: String = "") {
        GridThumbBatchLoader.clearTransientFailed()
        val next = _cacheEpoch.value + 1
        _cacheEpoch.value = next
        if (AppLog.verbose && reason.isNotEmpty()) {
            runCatching { AppLog.d("[Thumb] requestVisibleReload($reason) epoch=$next") }
        }
    }

    /** 零分配校验缓存键是否以 `:<bucket>` 结尾，彻底消除双 volatile 字段并发撕裂读 */
    internal fun endsWithColonInt(s: String, bucket: Int): Boolean {
        val colon = s.lastIndexOf(':')
        if (colon < 0 || colon + 1 >= s.length) return false
        var acc = 0
        for (i in (colon + 1) until s.length) {
            val d = s[i] - '0'
            if (d !in 0..9) return false
            acc = acc * 10 + d
        }
        return acc == bucket
    }

    /** 统一缩略图缓存 key（与 MediaGrid.thumbCacheKey 保持一致；并发安全零撕裂） */
    fun cacheKey(item: MediaItem, bucket: Int): String {
        val cached = item.cachedGridThumbKey
        if (cached != null && item.cachedGridThumbKeyPx == bucket && endsWithColonInt(cached, bucket)) {
            return cached
        }
        val built = "th:v2:${item.volume}:${item.id}:${item.dateModified}:$bucket"
        item.cachedGridThumbKey = built
        item.cachedGridThumbKeyPx = bucket
        return built
    }

    internal fun rememberKey(uri: Uri, key: String) {
        if (uriToLastKey.size >= MAX_URI_KEY_MAP) uriToLastKey.clear()
        uriToLastKey[uri.toString()] = key
    }

    internal fun lastKeyFor(item: MediaItem): String? =
        uriToLastKey[item.thumbUri.toString()] ?: uriToLastKey[item.uri.toString()]

    /**
     * 主线程 O(1) 同步扫描 Coil 内存缓存：按 512 / 384 / 256 / 192 / 128 / 96 顺序匹配 `thumbCacheKey(item, tier)`，
     * 同时兼容通过 `item.thumbUri` / `item.uri` 缓存的条目，命中最清晰的一张立即返回（零 IO / 零解码 / 零功耗）。
     */
    fun peekMemoryThumb(context: Context, item: MediaItem): Bitmap? {
        if (item.isAudio) return null
        val loader = context.applicationContext.imageLoader
        val mem = loader.memoryCache ?: return null
        for (tier in DESC_TIERS) {
            val bmp = GridThumbBatchLoader.peekMemory(loader, cacheKey(item, tier))
            if (bmp != null) return bmp
        }
        val thumbUriStr = item.thumbUri.toString()
        val uriStr = item.uri.toString()
        uriToLastKey[thumbUriStr]?.let { k ->
            GridThumbBatchLoader.peekMemory(loader, k)?.let { return it }
        }
        if (uriStr != thumbUriStr) {
            uriToLastKey[uriStr]?.let { k ->
                GridThumbBatchLoader.peekMemory(loader, k)?.let { return it }
            }
        }
        (mem[MemoryCache.Key(thumbUriStr)]?.image as? BitmapImage)?.bitmap?.takeIf { !it.isRecycled }?.let { return it }
        if (uriStr != thumbUriStr) {
            (mem[MemoryCache.Key(uriStr)]?.image as? BitmapImage)?.bitmap?.takeIf { !it.isRecycled }?.let { return it }
        }
        return null
    }

    /**
     * 在 Dispatchers.IO 极速读取本应用 `thumbs_v3`（无锁单文件金字塔）或 `thumbs_v2` 本地磁盘缓存，
     * 不触发慢速原图解码；命中后同时回填 Coil 内存缓存，后续切回即 0ms 瞬出。
     */
    suspend fun readDiskThumbFast(context: Context, item: MediaItem): Bitmap? {
        if (item.isAudio) return null
        peekMemoryThumb(context, item)?.let { return it }
        return withContext(Dispatchers.IO) {
            val appCtx = context.applicationContext
            // 隐藏媒体（vault）：仅读 vault_tmp 下已解密的临时缩略图，不碰公共磁盘缓存
            if (item.volume == "vault") {
                val f = item.path.takeIf { it.isNotBlank() }?.let { File(it) } ?: return@withContext null
                if (!f.isFile) return@withContext null
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.RGB_565
                    inTempStorage = ThumbnailFetcher.decodeTempStorage.get()
                }
                return@withContext runCatching { BitmapFactory.decodeFile(f.path, opts) }.getOrNull()?.also {
                    it.prepareToDraw()
                }
            }
            if (!ThumbnailFetcher.diskEnabled) return@withContext null
            val loader = appCtx.imageLoader
            // 1. 优先 O(1) 无锁读取 thumbs_v3 单文件金字塔最高档（512px，允许低档降级确保大图第 0 帧零白屏，含别名兼容）
            ThumbPyrStore.readTierWithAliases(appCtx, item, 512, allowLowerFallback = true)?.let { bmp ->
                if (!bmp.isRecycled) {
                    val k512 = cacheKey(item, 512)
                    bmp.prepareToDraw()
                    rememberKey(item.thumbUri, k512)
                    runCatching { loader.memoryCache?.set(GridThumbBatchLoader.memKeyFor(k512), MemoryCache.Value(bmp.asImage())) }
                    return@withContext bmp
                }
            }
            // 2. 回退读取既有 Coil thumbs_v2
            val disk = loader.diskCache ?: return@withContext null
            val candidates = ArrayList<String>(6)
            for (tier in DESC_TIERS) candidates += cacheKey(item, tier)
            uriToLastKey[item.thumbUri.toString()]?.let { if (it !in candidates) candidates += it }
            uriToLastKey[item.uri.toString()]?.let { if (it !in candidates) candidates += it }

            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
                inTempStorage = ThumbnailFetcher.decodeTempStorage.get()
            }
            for (k in candidates) {
                val snap = runCatching { disk.openSnapshot(k) }.getOrNull() ?: continue
                val bmp = try {
                    BitmapFactory.decodeFile(snap.data.toFile().path, opts)
                } catch (_: Throwable) {
                    null
                } finally {
                    runCatching { snap.close() }
                }
                if (bmp != null && !bmp.isRecycled) {
                    bmp.prepareToDraw()
                    runCatching { loader.memoryCache?.set(GridThumbBatchLoader.memKeyFor(k), MemoryCache.Value(bmp.asImage())) }
                    return@withContext bmp
                }
            }
            null
        }
    }
}

/** Coil 3 ImageRequest 扩展：写入媒体类型与本地路径提示（供 ThumbnailFetcher 使用） */
fun ImageRequest.Builder.mediaHints(kind: String?, path: String? = null): ImageRequest.Builder = apply {
    if (kind != null) extras[ThumbnailFetcher.EXTRA_MEDIA_KIND] = kind
    if (path != null) extras[ThumbnailFetcher.EXTRA_MEDIA_PATH] = path
}

/**
 * 行打包网格专用的极速批量缩略图加载通道（1.5.2 性能优化核心 + 1.5.5 无锁金字塔直读 + 2.3.0 合并等待与绘制自愈）：
 * - 零 per-cell `LaunchedEffect`、零主线程 `ImageRequest` 构造、零绘制期 `MemoryCache.Key` 分配；
 * - **合并在飞请求（In-Flight Coalescing）**：后到请求（如滚动停稳批次或自愈批次）绝不再因 `inFlight` 冲突被静默丢弃，
 *   而是挂起等待在飞解码完成后返回 `true` 触发行重绘；若在飞任务仅 `diskOnly` 且未命中，自动升级为完整生成；
 * - **短暂失败 TTL 与取消免疫**：被协程取消/`OperationCanceledException` 中断的请求绝不写入 `failedKeys`，
 *   非视频失败带 45s TTL 并在 `ON_RESUME`/查看器退出时清理；
 * - **绘制期自愈泵（Row Miss Recovery）**：任何正在屏幕上绘制却缺失位图的可见格子都会被去重登记，
 *   保证无论因滚动取消、Paging 占位解析、查看器退出 LRU 驱逐还是息屏 `onTrimMemory`，都能自动加载并精准重绘该行。
 */
object GridThumbBatchLoader {
    private const val MEM_KEY_CACHE_MAX = 4096
    private const val FAILED_KEY_MAX = 512
    private const val FAILED_KEY_TTL_MS = 45_000L

    private val fastDiskDispatcher = Dispatchers.IO.limitedParallelism(DevicePerfTier.cores().coerceIn(4, 8))
    private val genDispatchSem = Semaphore(DevicePerfTier.cores().coerceIn(2, 4))
    private val memKeyCache = ConcurrentHashMap<String, MemoryCache.Key>(512)

    private class InFlightEntry(
        val allowGen: Boolean,
        val deferred: CompletableDeferred<Boolean> = CompletableDeferred(),
        @Volatile var wasCancelled: Boolean = false
    )

    private val inFlight = ConcurrentHashMap<String, InFlightEntry>()
    private val failedKeys = ConcurrentHashMap<String, Long>()
    private val permanentVideoFailedKeys = ConcurrentHashMap.newKeySet<String>()

    // ---------------- 自愈绘制未命中恢复泵 ----------------
    private val rowBindingSeq = AtomicLong(1L)
    private val activeRows = ConcurrentHashMap<Long, () -> Unit>()

    private class PendingRowMiss(
        val appContext: Context,
        val loader: ImageLoader,
        val item: MediaItem,
        val cacheKey: String,
        val thumbPx: Int,
        val waitingRows: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    )

    private val pendingMisses = ConcurrentHashMap<String, PendingRowMiss>()
    private val deferredUncachedMisses = ConcurrentHashMap<String, PendingRowMiss>()
    private val pumpScheduled = AtomicBoolean(false)
    private val recoveryScope = CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Default)

    init {
        ActiveLoadCoordinator.addScrollIdleListener {
            flushDeferredUncachedMisses()
        }
    }

    internal fun nextRowBindingId(): Long = rowBindingSeq.getAndIncrement()

    internal fun registerRowBinding(bindingId: Long, onNotifyMain: () -> Unit) {
        activeRows[bindingId] = onNotifyMain
    }

    internal fun unregisterRowBinding(bindingId: Long) {
        activeRows.remove(bindingId)
    }

    /**
     * 绘制期零阻塞登记缺失缩略图：仅在 `TimelineMediaRow.drawBehind` 发现可见格子内存未命中时调用。
     * 命中缓存的格子完全不进入此方法（零开销）。
     */
    internal fun onCellDrawMiss(
        context: Context,
        loader: ImageLoader,
        bindingId: Long,
        item: MediaItem,
        cacheKey: String,
        thumbPx: Int
    ) {
        if (bindingId <= 0L || item.isAudio || isKnownFailed(cacheKey)) return
        val existing = pendingMisses[cacheKey]
        if (existing != null) {
            existing.waitingRows.add(bindingId)
            return
        }
        val appCtx = context.applicationContext ?: context
        val req = PendingRowMiss(appCtx, loader, item, cacheKey, thumbPx).apply {
            waitingRows.add(bindingId)
        }
        val prev = pendingMisses.putIfAbsent(cacheKey, req)
        if (prev != null) {
            prev.waitingRows.add(bindingId)
            return
        }
        scheduleRecoveryPump()
    }

    private fun flushDeferredUncachedMisses() {
        if (deferredUncachedMisses.isEmpty()) return
        var moved = false
        val it = deferredUncachedMisses.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            it.remove()
            // 仅搬移仍有活跃可见行在等待的条目，已滑出屏幕的自动丢弃
            val req = e.value
            req.waitingRows.removeIf { id -> !activeRows.containsKey(id) }
            if (req.waitingRows.isEmpty()) continue
            val existing = pendingMisses.putIfAbsent(e.key, req)
            if (existing != null) {
                existing.waitingRows.addAll(req.waitingRows)
            }
            moved = true
        }
        if (moved) scheduleRecoveryPump()
    }

    private fun scheduleRecoveryPump() {
        if (!pumpScheduled.compareAndSet(false, true)) return
        recoveryScope.launch {
            try {
                // 合并同一帧内同一屏多个缺失格子的登记，避免逐格惊动主线程
                delay(12L)
                while (pendingMisses.isNotEmpty()) {
                    val batch = ArrayList<PendingRowMiss>(32)
                    val it = pendingMisses.entries.iterator()
                    while (it.hasNext() && batch.size < 48) {
                        val entry = it.next()
                        it.remove()
                        val req = entry.value
                        req.waitingRows.removeIf { id -> !activeRows.containsKey(id) }
                        if (req.waitingRows.isNotEmpty()) {
                            batch.add(req)
                        }
                    }
                    if (batch.isEmpty()) break

                    val dirtyRowIds = ConcurrentHashMap.newKeySet<Long>()
                    val workerCount = DevicePerfTier.cores().coerceIn(2, 4).coerceAtMost(batch.size)
                    val cursor = AtomicInteger(0)
                    coroutineScope {
                        repeat(workerCount) {
                            launch(Dispatchers.Default) {
                                while (true) {
                                    val i = cursor.getAndIncrement()
                                    if (i >= batch.size) break
                                    val req = batch[i]
                                    // 若期间已在内存就绪（例如被预加载或刚完成的批次写入），立刻补发重绘通知！
                                    if (peekMemory(req.loader, req.cacheKey) != null) {
                                        dirtyRowIds.addAll(req.waitingRows)
                                        continue
                                    }
                                    val diskOnly = ActiveLoadCoordinator.isScrolling()
                                    val changed = runCatching {
                                        loadOne(
                                            context = req.appContext,
                                            loader = req.loader,
                                            item = req.item,
                                            cacheKey = req.cacheKey,
                                            thumbPx = req.thumbPx,
                                            diskOnly = diskOnly
                                        )
                                    }.getOrDefault(false)
                                    if (changed || peekMemory(req.loader, req.cacheKey) != null) {
                                        dirtyRowIds.addAll(req.waitingRows)
                                    } else if (diskOnly && !isKnownFailed(req.cacheKey)) {
                                        // 滚动期仅查盘未命中：记入延后队列，停稳瞬间由 scrollIdleListener 自动补全生成
                                        if (deferredUncachedMisses.size > 256) deferredUncachedMisses.clear()
                                        deferredUncachedMisses.putIfAbsent(req.cacheKey, req)
                                    }
                                }
                            }
                        }
                    }
                    if (dirtyRowIds.isNotEmpty()) {
                        withContext(Dispatchers.Main.immediate) {
                            for (id in dirtyRowIds) {
                                activeRows[id]?.invoke()
                            }
                        }
                    }
                    // 若刚处理完时滚动已停稳且有延后队列，立刻补刷一次避免竞态漏刷
                    if (!ActiveLoadCoordinator.isScrolling() && deferredUncachedMisses.isNotEmpty()) {
                        flushDeferredUncachedMisses()
                    }
                }
            } finally {
                pumpScheduled.set(false)
                if (pendingMisses.isNotEmpty()) {
                    scheduleRecoveryPump()
                }
            }
        }
    }

    internal fun memKeyFor(cacheKey: String): MemoryCache.Key {
        memKeyCache[cacheKey]?.let { return it }
        if (memKeyCache.size >= MEM_KEY_CACHE_MAX) memKeyCache.clear()
        val created = MemoryCache.Key(cacheKey)
        return memKeyCache.putIfAbsent(cacheKey, created) ?: created
    }

    internal fun clearMemKeyCache() {
        memKeyCache.clear()
    }

    /** 主线程 O(1) 查内存缓存（命中 memKeyCache 零分配） */
    fun peekMemory(loader: ImageLoader, cacheKey: String): Bitmap? {
        val bmp = (loader.memoryCache?.get(memKeyFor(cacheKey))?.image as? BitmapImage)?.bitmap
        return if (bmp != null && !bmp.isRecycled) bmp else null
    }

    /**
     * 跨档位临时内存兜底（仅用于精确档位未命中时的瞬时占位绘制，如双指切列/退出查看器瞬间）：
     * 优先匹配更高档位避免模糊，其次才取低档位，消除 1 帧灰块闪烁。
     */
    internal fun peekFallbackMemoryTier(loader: ImageLoader, item: MediaItem, requestedBucket: Int): Bitmap? {
        if (item.isAudio) return null
        val mem = loader.memoryCache ?: return null
        for (tier in Thumbnails.DESC_TIERS) {
            if (tier == requestedBucket) continue
            val bmp = (mem[memKeyFor(Thumbnails.cacheKey(item, tier))]?.image as? BitmapImage)?.bitmap
            if (bmp != null && !bmp.isRecycled) return bmp
        }
        return null
    }

    /** 记录近期彻底无缩略图的 key（带 45s TTL 自动过期，杜绝偶发失败永久黑格） */
    fun isKnownFailed(cacheKey: String): Boolean = isKnownFailedAt(cacheKey, SystemClock.elapsedRealtime())

    internal fun isKnownFailedAt(cacheKey: String, nowMs: Long): Boolean {
        val ts = failedKeys[cacheKey] ?: return false
        if (nowMs - ts > FAILED_KEY_TTL_MS) {
            failedKeys.remove(cacheKey, ts)
            permanentVideoFailedKeys.remove(cacheKey)
            return false
        }
        return true
    }

    internal fun markFailedAt(cacheKey: String, isVideoFailure: Boolean, nowMs: Long) {
        if (failedKeys.size >= FAILED_KEY_MAX) {
            failedKeys.clear()
            permanentVideoFailedKeys.clear()
        }
        failedKeys[cacheKey] = nowMs
        if (isVideoFailure) permanentVideoFailedKeys.add(cacheKey)
    }

    fun clearFailed(cacheKey: String) {
        failedKeys.remove(cacheKey)
        permanentVideoFailedKeys.remove(cacheKey)
    }

    /** 清理短暂图片失败记录（保留已知无法解码的视频失败记录），供 ON_RESUME / 查看器返回时调用 */
    internal fun clearTransientFailed() {
        val it = failedKeys.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e.key !in permanentVideoFailedKeys) {
                it.remove()
            }
        }
    }

    internal fun clearAllFailed() {
        failedKeys.clear()
        permanentVideoFailedKeys.clear()
    }

    /**
     * 极速加载单条缩略图：优先 O(1) 无锁直读 `thumbs_v3` 单文件金字塔（回退 `thumbs_v2` 含更高档，零 ImageRequest），
     * 未命中时根据 [diskOnly] 决定是否触发系统/自研解码生成。
     * 支持并发合并等待（in-flight coalescing），确保被前一批次取消或预加载并发碰车的可见行依然收到 `true` 并重绘。
     * @return true 表示内存缓存已就绪或状态发生变化（需要触发行重绘）
     */
    suspend fun loadOne(
        context: Context,
        loader: ImageLoader,
        item: MediaItem,
        cacheKey: String,
        thumbPx: Int,
        diskOnly: Boolean
    ): Boolean {
        if (item.isAudio) return false
        if (item.isVideo && ThumbnailFetcher.isFailedVideo(item.thumbUri)) {
            markFailedAt(cacheKey, isVideoFailure = true, nowMs = SystemClock.elapsedRealtime())
            return false
        }
        if (peekMemory(loader, cacheKey) != null) return true

        for (attempt in 0..1) {
            coroutineContext.ensureActive()
            if (peekMemory(loader, cacheKey) != null) return true

            val mine = InFlightEntry(allowGen = !diskOnly)
            val existing = inFlight.putIfAbsent(cacheKey, mine)
            if (existing != null) {
                val joinedOk = existing.deferred.await()
                if (joinedOk || peekMemory(loader, cacheKey) != null) return true
                // 若在飞任务被上游取消（非真实解码失败）或仅做了 diskOnly 且未命中，则当前请求立即补跑一轮
                if (attempt == 0 && (existing.wasCancelled || (!diskOnly && !existing.allowGen))) continue
                return false
            }

            var success = false
            try {
                val started = SystemClock.elapsedRealtime()
                val isVault = item.volume == "vault"
                // 1. 绕过 Coil 请求构造，极速 IO 优先无锁读 thumbs_v3 单文件金字塔，未命中再回退 thumbs_v2（含更高档）；
                // prepareToDraw 与内存缓存写入全部留在后台线程，绝不占用主线程
                if (!isVault && ThumbnailFetcher.diskEnabled) {
                    val disk = loader.diskCache
                    val hit = withContext(fastDiskDispatcher) {
                        val bmp = ThumbPyrStore.readTierWithAliases(context, item, thumbPx) ?: run {
                            if (disk == null) return@run null
                            readV2WithHigherFallback(disk, item, cacheKey, thumbPx)
                        }
                        if (bmp != null && !bmp.isRecycled) {
                            bmp.prepareToDraw()
                            Thumbnails.rememberKey(item.thumbUri, cacheKey)
                            loader.memoryCache?.set(memKeyFor(cacheKey), MemoryCache.Value(bmp.asImage()))
                            val took = SystemClock.elapsedRealtime() - started
                            ThumbStats.diskHit(cacheKey, took)
                            ThumbStats.loaded(fromDisk = true, ms = took)
                            clearFailed(cacheKey)
                            true
                        } else {
                            false
                        }
                    }
                    if (hit) {
                        success = true
                        return true
                    }
                }
                // 高速甩动中仅走内存+本地磁盘极速通道，跳过慢速系统 IPC 避免任务雪崩
                if (diskOnly) return false

                // 2. 首次生成：限流走 ThumbnailFetcher（生成并无锁落盘 thumbs_v3）
                val generated = genDispatchSem.withPermit {
                    coroutineContext.ensureActive()
                    if (peekMemory(loader, cacheKey) != null) return@withPermit true
                    val req = ImageRequest.Builder(context)
                        .data(item.thumbUri)
                        .size(thumbPx)
                        .precision(Precision.INEXACT)
                        .memoryCacheKey(cacheKey)
                        .diskCacheKey(cacheKey)
                        .mediaHints(item.kind.name, item.path)
                        .build()
                    val res = loader.execute(req)
                    val bmp = ((res as? SuccessResult)?.image as? BitmapImage)?.bitmap
                    if (bmp != null && !bmp.isRecycled) {
                        ThumbStats.loaded(
                            ThumbStats.consumeDiskHit(cacheKey),
                            SystemClock.elapsedRealtime() - started
                        )
                        clearFailed(cacheKey)
                        true
                    } else {
                        // 严禁把被取消/中断的请求污染进 failedKeys！
                        val err = (res as? coil3.request.ErrorResult)?.throwable
                        val wasCancelled = !coroutineContext.isActive ||
                            err is CancellationException ||
                            err is OperationCanceledException
                        if (wasCancelled) {
                            mine.wasCancelled = true
                            false
                        } else {
                            markFailedAt(
                                cacheKey = cacheKey,
                                isVideoFailure = item.isVideo && ThumbnailFetcher.isFailedVideo(item.thumbUri),
                                nowMs = SystemClock.elapsedRealtime()
                            )
                            true
                        }
                    }
                }
                success = generated
                return generated
            } catch (ce: CancellationException) {
                mine.wasCancelled = true
                throw ce
            } finally {
                inFlight.remove(cacheKey, mine)
                mine.deferred.complete(success || peekMemory(loader, cacheKey) != null)
            }
        }
        return false
    }

    private fun readV2WithHigherFallback(
        disk: DiskCache,
        item: MediaItem,
        exactKey: String,
        requestedPx: Int
    ): Bitmap? {
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.RGB_565
            inTempStorage = ThumbnailFetcher.decodeTempStorage.get()
        }
        fun decodeSnap(k: String): Bitmap? {
            val snap = runCatching { disk.openSnapshot(k) }.getOrNull() ?: return null
            return try {
                BitmapFactory.decodeFile(snap.data.toFile().path, opts)
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { snap.close() }
            }
        }
        decodeSnap(exactKey)?.let { return it }
        // 兼容 2.2.6 遗留 thumbs_v2：若更高档位已存在则直接复用，不重复解原图
        for (tier in intArrayOf(128, 192, 256, 384, 512)) {
            if (tier <= requestedPx) continue
            decodeSnap(Thumbnails.cacheKey(item, tier))?.let { return it }
        }
        return null
    }
}

/**
 * 视口前后智能预加载器（需求 #21 + 2.3.0 共享合并通道与滚动让步）：
 * - 通过 [GridThumbBatchLoader.loadOne] 共享同一份 in-flight 合并表，命中 `thumbs_v3` 时零 `ImageRequest` 构造开销，
 *   且用户滑入预加载行时直接复用在飞任务不丢通知；
 * - 滚动停稳后对更远处做「仅落盘预热」（不挤占内存缓存），一旦开始滚动/看图立即让步。
 */
object ThumbPrefetcher {
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val memPrefetchSem = Semaphore(4)
    private val diskWarmupSem = Semaphore(2)

    /**
     * 预热一批媒体缩略图到内存 + 本地磁盘缓存。
     * 调用方应在 `collectLatest` 中调用，以便新视口到来时自动取消旧批次。
     */
    suspend fun prefetchToMemoryAndDisk(
        context: Context,
        loader: ImageLoader,
        items: List<Pair<MediaItem, String>>,
        thumbSize: Int
    ) {
        if (items.isEmpty()) return
        coroutineScope {
            for ((item, key) in items) {
                if (item.isAudio) continue
                if (item.isVideo && ThumbnailFetcher.isFailedVideo(item.thumbUri)) continue
                if (GridThumbBatchLoader.peekMemory(loader, key) != null) continue
                if (!inFlight.add(key)) continue
                launch {
                    try {
                        memPrefetchSem.withPermit {
                            coroutineContext.ensureActive()
                            if (GridThumbBatchLoader.peekMemory(loader, key) != null) return@withPermit
                            val diskOnly = ActiveLoadCoordinator.isScrolling()
                            val ok = GridThumbBatchLoader.loadOne(
                                context = context,
                                loader = loader,
                                item = item,
                                cacheKey = key,
                                thumbPx = thumbSize,
                                diskOnly = diskOnly
                            )
                            if (ok) ThumbStats.prefetched()
                        }
                    } finally {
                        inFlight.remove(key)
                    }
                }
            }
        }
    }

    /**
     * 后台空闲渐进磁盘预热：把视口更下方的一段缩略图提前写入本地缓存，不占用内存缓存。
     */
    suspend fun warmupDiskOnly(
        context: Context,
        loader: ImageLoader,
        items: List<Pair<MediaItem, String>>,
        thumbSize: Int
    ) {
        if (items.isEmpty() || !ThumbnailFetcher.diskEnabled) return
        val disk = loader.diskCache
        coroutineScope {
            for ((item, key) in items) {
                if (ActiveLoadCoordinator.shouldYield()) break
                if (item.isAudio) continue
                if (item.isVideo && ThumbnailFetcher.isFailedVideo(item.thumbUri)) continue
                if (GridThumbBatchLoader.peekMemory(loader, key) != null) continue
                if (ThumbPyrStore.existsWithAliases(context, item)) continue
                val alreadyOnDisk = disk != null && runCatching {
                    val snap = disk.openSnapshot(key)
                    if (snap != null) {
                        runCatching { snap.close() }
                        true
                    } else false
                }.getOrDefault(false)
                if (alreadyOnDisk) continue
                if (!inFlight.add("d:$key")) continue
                launch {
                    try {
                        diskWarmupSem.withPermit {
                            coroutineContext.ensureActive()
                            if (ActiveLoadCoordinator.shouldYield()) return@withPermit
                            val request = ImageRequest.Builder(context)
                                .data(item.thumbUri)
                                .size(thumbSize)
                                .precision(Precision.INEXACT)
                                .memoryCachePolicy(CachePolicy.DISABLED)
                                .diskCacheKey(key)
                                .mediaHints(item.kind.name, item.path)
                                .build()
                            loader.execute(request)
                        }
                    } finally {
                        inFlight.remove("d:$key")
                    }
                }
            }
        }
    }
}
