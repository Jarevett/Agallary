package com.agallary.decode

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.LruCache
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.exifinterface.media.ExifInterface
import com.agallary.format.ImageFormat
import com.agallary.util.AppLog
import java.io.Closeable
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** 统一金字塔切块坐标键：(2 的幂次采样级, 列号, 行号) */
data class TileKey(val sample: Int, val col: Int, val row: Int)

/** 已就绪可绘制的切块及其在正向显示坐标系下的源图矩形 */
data class VisibleTile(
    val key: TileKey,
    val displayRect: Rect,
    val image: ImageBitmap
)

/**
 * 统一超大图金字塔切块解码接口（需求 R6-4 & R6-5）。
 *
 * 屏蔽底层差异，使 `ZoomableImage` 与 `ViewerScreen` 对以下两种后端完全透明一致：
 * - [TiledRegionDecoder]：平台原生 `BitmapRegionDecoder`（JPEG / PNG / WebP / HEIC）
 * - [AvifTiledRegionDecoder]：ISO BMFF `grid` 随机单块解码 + 单帧磁盘瓦片兜底（AVIF）
 */
interface TileDecoder : Closeable {
    /** 经过 EXIF / irot / imir 校正后的正向显示宽度（未含用户手动 90° 旋转按钮） */
    val displayWidth: Int

    /** 经过 EXIF / irot / imir 校正后的正向显示高度 */
    val displayHeight: Int

    /** 原始图片格式 */
    val format: ImageFormat

    /** 查看器徽标与信息面板展示的解码通道名称 */
    val channelLabel: String

    /** 每次新切块就绪时在主线程自增，仅在 Canvas 绘制期读取触发重绘（零父级重组） */
    val tileVersion: State<Int>

    /** 按「每屏幕像素对应源图像素数」选择最优 2 的幂次采样率（1 / 2 / 4 / 8 / 16） */
    fun chooseSampleSize(srcPixelsPerScreenPx: Float): Int

    /** 获取当前视口内已就绪切块，并把缺失切块按中心优先提交给后台单线程队列 */
    fun collectReadyTilesAndRequest(visibleDisplayRect: Rect, sample: Int): List<VisibleTile>

    /** 当前切块缓存已占内存（MB） */
    fun cacheMemoryMb(): Double
}

/**
 * 2 亿像素级超大图金字塔按需切块解码器（需求 R6-4，平台原生 `BitmapRegionDecoder` 后端）。
 *
 * 架构参考系统相册（Google Photos / 小米相册 / subsampling-scale-image-view）：
 * - 对超过 24MP 或单边 > 6000px 的静态 JPEG / PNG / WebP / HEIC，通过 `ParcelFileDescriptor`
 *   直接流式创建原生 `BitmapRegionDecoder`，**绝不把整文件或整张 200MP 位图读进内存**；
 * - 固定目标切块尺寸 512×512（单块 `ARGB_8888` ≤ 1 MB），配合 36 MB 有界 LRU 缓存，
 *   全链路总内存恒定控制在 ~25–45 MB，彻底规避 RecordingCanvas 100MB 限制与 OOM；
 * - 按当前缩放倍率自动选择 2 的幂次 `inSampleSize`（`1 / 2 / 4 / 8 / 16`）：放大到 1:1 像素级时
 *   自动切到 `inSampleSize = 1` 实现真正的点对点原图细节渲染；
 * - 完整处理全部 8 种 EXIF 方向（1–8）的「显示坐标系 ↔ 传感器原始坐标系」双向映射与切块旋转；
 * - 严格单线程串行访问同一个 `BitmapRegionDecoder`（官方文档明确其非并发安全），
 *   并在每次切块解码前重读最新视口请求，优先解码视口中心切块、立即丢弃已滚出视口的过期请求。
 */
class TiledRegionDecoder private constructor(
    private val decoder: BitmapRegionDecoder,
    val rawWidth: Int,
    val rawHeight: Int,
    val exifOrientation: Int,
    override val format: ImageFormat
) : TileDecoder {

    private class TileEntry(
        val image: ImageBitmap,
        val byteCount: Int
    )

    private data class ViewportRequest(
        val id: Long,
        val sample: Int,
        val colStart: Int,
        val colEnd: Int,
        val rowStart: Int,
        val rowEnd: Int,
        val centerCol: Float,
        val centerRow: Float,
        val startedAtMs: Long
    )

    private val swapsAxes: Boolean = exifOrientation in 5..8

    override val displayWidth: Int = if (swapsAxes) rawHeight else rawWidth
    override val displayHeight: Int = if (swapsAxes) rawWidth else rawHeight
    override val channelLabel: String = "区域切块解码"

    private val versionState = mutableIntStateOf(0)
    override val tileVersion: State<Int> get() = versionState

    private val mainHandler = Handler(Looper.getMainLooper())
    private val decoderLock = Any()
    /** 单线程 decodeRegion 复用 64KB 临时缓冲，消除高频瓦片解码的 native 临时缓冲反复分配/释放 */
    private val tileTempStorage = ByteArray(64 * 1024)
    private val closed = AtomicBoolean(false)
    private val workerRunning = AtomicBoolean(false)
    private val invalidateScheduled = AtomicBoolean(false)
    private val latestRequest = AtomicReference<ViewportRequest?>(null)
    @Volatile private var nextRequestId = 1L
    @Volatile private var lastLoggedReqId = 0L

    private val worker = com.agallary.util.TileExecutorPool.acquireSlot()
    private val cacheBudgetBytes = recommendedCacheBytes(isLowRamRuntime())

    /**
     * 有界 LRU 切块缓存（常规 36 MB / 低内存 ≤2.5GB 设备 16 MB，单块 512×512 ARGB_8888 = 1 MB）。
     * 注意：不在 entryRemoved 中同步 recycle()，避免 RenderNode 当前帧仍在绘制该位图时触发 HWUI 崩溃；
     * Android 8+ 原生位图由 NativeAllocationRegistry 在脱离引用后自动回收。
     */
    private val tileCache = object : LruCache<TileKey, TileEntry>(cacheBudgetBytes) {
        override fun sizeOf(key: TileKey, value: TileEntry): Int = value.byteCount.coerceAtLeast(1)
    }

    override fun cacheMemoryMb(): Double = tileCache.size().toDouble() / (1024.0 * 1024.0)

    override fun chooseSampleSize(srcPixelsPerScreenPx: Float): Int =
        Companion.chooseSampleSize(srcPixelsPerScreenPx)

    /** 计算给定 (sample, col, row) 在正向显示坐标系下的源图矩形 */
    fun tileDisplayRect(sample: Int, col: Int, row: Int): Rect =
        tileRectFor(displayWidth, displayHeight, sample, col, row)

    override fun collectReadyTilesAndRequest(visibleDisplayRect: Rect, sample: Int): List<VisibleTile> {
        if (closed.get()) return emptyList()
        val clampedLeft = visibleDisplayRect.left.coerceIn(0, displayWidth)
        val clampedTop = visibleDisplayRect.top.coerceIn(0, displayHeight)
        val clampedRight = visibleDisplayRect.right.coerceIn(0, displayWidth)
        val clampedBottom = visibleDisplayRect.bottom.coerceIn(0, displayHeight)
        if (clampedRight <= clampedLeft || clampedBottom <= clampedTop) return emptyList()

        val span = TILE_SIZE_PX * sample
        val maxCol = ((displayWidth - 1) / span).coerceAtLeast(0)
        val maxRow = ((displayHeight - 1) / span).coerceAtLeast(0)
        val colStart = (clampedLeft / span).coerceIn(0, maxCol)
        val colEnd = ((clampedRight - 1) / span).coerceIn(0, maxCol)
        val rowStart = (clampedTop / span).coerceIn(0, maxRow)
        val rowEnd = ((clampedBottom - 1) / span).coerceIn(0, maxRow)

        val readyTarget = ArrayList<VisibleTile>((colEnd - colStart + 1) * (rowEnd - rowStart + 1))
        var missingCount = 0
        for (r in rowStart..rowEnd) {
            for (c in colStart..colEnd) {
                val key = TileKey(sample, c, r)
                val cached = tileCache.get(key)
                if (cached != null) {
                    readyTarget.add(VisibleTile(key, tileDisplayRect(sample, c, r), cached.image))
                } else {
                    missingCount++
                }
            }
        }

        val result = ArrayList<VisibleTile>(readyTarget.size + 12)
        if (missingCount > 0) {
            // 先垫更粗层（sample*4 → sample*2），再叠当前目标层，双击直接缩放到 1:1 时可平滑过渡
            val coarseLevels = intArrayOf(sample * 4, sample * 2)
            for (coarseSample in coarseLevels) {
                if (coarseSample > MAX_SAMPLE_SIZE) continue
                val coarseSpan = TILE_SIZE_PX * coarseSample
                val cMaxCol = ((displayWidth - 1) / coarseSpan).coerceAtLeast(0)
                val cMaxRow = ((displayHeight - 1) / coarseSpan).coerceAtLeast(0)
                val cColStart = (clampedLeft / coarseSpan).coerceIn(0, cMaxCol)
                val cColEnd = ((clampedRight - 1) / coarseSpan).coerceIn(0, cMaxCol)
                val cRowStart = (clampedTop / coarseSpan).coerceIn(0, cMaxRow)
                val cRowEnd = ((clampedBottom - 1) / coarseSpan).coerceIn(0, cMaxRow)
                for (r in cRowStart..cRowEnd) {
                    for (c in cColStart..cColEnd) {
                        val key = TileKey(coarseSample, c, r)
                        val cached = tileCache.get(key)
                        if (cached != null) {
                            result.add(VisibleTile(key, tileDisplayRect(coarseSample, c, r), cached.image))
                        }
                    }
                }
            }
        }
        result.addAll(readyTarget)

        if (missingCount > 0) {
            val centerX = (clampedLeft + clampedRight) * 0.5f
            val centerY = (clampedTop + clampedBottom) * 0.5f
            val centerCol = centerX / span.toFloat() - 0.5f
            val centerRow = centerY / span.toFloat() - 0.5f
            val prev = latestRequest.get()
            val sameViewport = prev != null &&
                prev.sample == sample &&
                prev.colStart == colStart && prev.colEnd == colEnd &&
                prev.rowStart == rowStart && prev.rowEnd == rowEnd
            if (!sameViewport) {
                latestRequest.set(
                    ViewportRequest(
                        id = nextRequestId++,
                        sample = sample,
                        colStart = colStart,
                        colEnd = colEnd,
                        rowStart = rowStart,
                        rowEnd = rowEnd,
                        centerCol = centerCol,
                        centerRow = centerRow,
                        startedAtMs = SystemClock.elapsedRealtime()
                    )
                )
            }
            scheduleWorker()
        }

        return result
    }

    private fun scheduleWorker() {
        if (closed.get()) return
        if (workerRunning.compareAndSet(false, true)) {
            runCatching {
                worker.execute { drainRequests() }
            }.onFailure {
                workerRunning.set(false)
            }
        }
    }

    private fun postTileInvalidate() {
        if (closed.get()) return
        if (invalidateScheduled.compareAndSet(false, true)) {
            mainHandler.post {
                invalidateScheduled.set(false)
                if (!closed.get()) {
                    versionState.intValue = versionState.intValue + 1
                }
            }
        }
    }

    private fun drainRequests() {
        try {
            while (!closed.get()) {
                val req = latestRequest.get() ?: break
                val nextKey = pickClosestMissingTile(req)
                if (nextKey == null) {
                    val total = (req.colEnd - req.colStart + 1) * (req.rowEnd - req.rowStart + 1)
                    if (lastLoggedReqId != req.id) {
                        lastLoggedReqId = req.id
                        val took = (SystemClock.elapsedRealtime() - req.startedAtMs).coerceAtLeast(0L)
                        AppLog.i(
                            "[Tile] drawn sample=${req.sample} tiles=$total took=${took}ms " +
                                "memMB=${"%.1f".format(cacheMemoryMb())}"
                        )
                    }
                    // 2.3.0：可视瓦片全部就绪后，在缓存有余量且视口未变的前提下静默预取外围 1 圈邻接瓦片，
                    // 拖移大图边缘时零等待命中缓存；视口一旦变动立即让位给新可视区。
                    val prefetchKey = if (tileCache.size() < (cacheBudgetBytes * 0.80f).toInt()) {
                        pickClosestPrefetchTile(req)
                    } else null
                    if (prefetchKey != null && latestRequest.get() === req && !closed.get()) {
                        val preEntry = decodeSingleTile(prefetchKey)
                        if (preEntry != null && !closed.get()) {
                            tileCache.put(prefetchKey, preEntry)
                            continue
                        }
                    }
                    if (latestRequest.compareAndSet(req, null)) break
                    continue
                }

                val entry = decodeSingleTile(nextKey)
                if (entry != null && !closed.get()) {
                    tileCache.put(nextKey, entry)
                    postTileInvalidate()
                } else {
                    if (closed.get()) break
                    latestRequest.compareAndSet(req, null)
                    break
                }
            }
        } finally {
            workerRunning.set(false)
            if (!closed.get() && latestRequest.get() != null) {
                scheduleWorker()
            }
        }
    }

    /** 在可视区外扩 1 圈的邻接环内找最靠近中心的一块未缓存瓦片用于静默预取 */
    private fun pickClosestPrefetchTile(req: ViewportRequest): TileKey? {
        val span = TILE_SIZE_PX * req.sample
        val maxCol = ((displayWidth - 1) / span).coerceAtLeast(0)
        val maxRow = ((displayHeight - 1) / span).coerceAtLeast(0)
        val pColStart = (req.colStart - 1).coerceAtLeast(0)
        val pColEnd = (req.colEnd + 1).coerceAtMost(maxCol)
        val pRowStart = (req.rowStart - 1).coerceAtLeast(0)
        val pRowEnd = (req.rowEnd + 1).coerceAtMost(maxRow)
        var bestKey: TileKey? = null
        var bestDist = Float.MAX_VALUE
        for (r in pRowStart..pRowEnd) {
            val dr = r - req.centerRow
            for (c in pColStart..pColEnd) {
                if (r in req.rowStart..req.rowEnd && c in req.colStart..req.colEnd) continue
                val key = TileKey(req.sample, c, r)
                if (tileCache.get(key) != null) continue
                val dc = c - req.centerCol
                val d2 = dc * dc + dr * dr
                if (d2 < bestDist) {
                    bestDist = d2
                    bestKey = key
                }
            }
        }
        return bestKey
    }

    private fun pickClosestMissingTile(req: ViewportRequest): TileKey? {
        var bestKey: TileKey? = null
        var bestDist = Float.MAX_VALUE
        for (r in req.rowStart..req.rowEnd) {
            val dr = r - req.centerRow
            for (c in req.colStart..req.colEnd) {
                val key = TileKey(req.sample, c, r)
                if (tileCache.get(key) != null) continue
                val dc = c - req.centerCol
                val d2 = dc * dc + dr * dr
                if (d2 < bestDist) {
                    bestDist = d2
                    bestKey = key
                }
            }
        }
        return bestKey
    }

    private fun decodeSingleTile(key: TileKey): TileEntry? {
        val displayRect = tileDisplayRect(key.sample, key.col, key.row)
        if (displayRect.isEmpty) return null
        val rawRect = displayToRawRect(displayRect, rawWidth, rawHeight, exifOrientation)
        if (rawRect.isEmpty) return null

        val rawBmp = synchronized(decoderLock) {
            if (closed.get() || decoder.isRecycled) return null
            runCatching {
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = key.sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                    inMutable = false
                    inTempStorage = tileTempStorage
                }
                decoder.decodeRegion(rawRect, opts)
            }.onFailure {
                AppLog.w("[Tile] decodeRegion 失败 key=$key rect=$rawRect：${it.message}")
            }.getOrNull()
        } ?: return null

        val oriented = orientBitmap(rawBmp, exifOrientation)
        oriented.prepareToDraw()
        return TileEntry(
            image = oriented.asImageBitmap(),
            byteCount = runCatching { oriented.allocationByteCount }
                .getOrElse { oriented.width * oriented.height * 4 }
        )
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        latestRequest.set(null)
        synchronized(decoderLock) {
            if (!decoder.isRecycled) {
                runCatching { decoder.recycle() }
            }
        }
        tileCache.evictAll()
        AppLog.i("[Tile] closed src=${displayWidth}x${displayHeight}")
    }

    companion object {
        /** 单块目标像素尺寸（512×512 ARGB_8888 = 1 MB，单屏约 12–15 块，解码极快且内存可控） */
        const val TILE_SIZE_PX = 512

        /** 金字塔最大采样级（16× 下单块覆盖 8192×8192 源像素，足够覆盖 2 亿+ 像素） */
        const val MAX_SAMPLE_SIZE = 16

        /** 有界 LRU 切块缓存上限：常规 36 MB / 低内存设备 16 MB */
        const val MAX_CACHE_BYTES = 36 * 1024 * 1024
        const val LOW_RAM_CACHE_BYTES = 16 * 1024 * 1024

        fun recommendedCacheBytes(isLowRam: Boolean): Int =
            if (isLowRam) LOW_RAM_CACHE_BYTES else MAX_CACHE_BYTES

        internal fun isLowRamRuntime(): Boolean = runCatching {
            com.agallary.util.DevicePerfTier.isLowRam(com.agallary.AgallaryApp.context)
        }.getOrDefault(false)

        /** 超过 24MP 或单边 > 6000px 时启用按需区域切块解码（96MB < Android 100MB 画布上限，12-24MP 常规照片不切块） */
        const val MIN_PIXELS_FOR_TILING = 24_000_000L
        const val MIN_SIDE_FOR_TILING = 6000

        fun isFormatEligible(format: ImageFormat): Boolean = when (format) {
            ImageFormat.JPEG, ImageFormat.PNG, ImageFormat.WEBP -> true
            ImageFormat.HEIF -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            else -> false
        }

        fun needsTiling(width: Int, height: Int): Boolean {
            if (width <= 0 || height <= 0) return false
            return width.toLong() * height.toLong() > MIN_PIXELS_FOR_TILING ||
                max(width, height) > MIN_SIDE_FOR_TILING
        }

        /** 共享采样级选择逻辑（供平台切块与 AVIF 切块共同使用） */
        fun chooseSampleSize(srcPixelsPerScreenPx: Float): Int {
            if (srcPixelsPerScreenPx <= 1.25f) return 1
            var s = 1
            while (s * 2 <= srcPixelsPerScreenPx && s < MAX_SAMPLE_SIZE) {
                s *= 2
            }
            return s
        }

        /** 共享输出切块显示矩形计算 */
        fun tileRectFor(displayWidth: Int, displayHeight: Int, sample: Int, col: Int, row: Int): Rect {
            val span = TILE_SIZE_PX * sample
            val left = (col * span).coerceIn(0, displayWidth)
            val top = (row * span).coerceIn(0, displayHeight)
            val right = min((col + 1) * span, displayWidth)
            val bottom = min((row + 1) * span, displayHeight)
            return Rect(left, top, right, bottom)
        }

        /** 共享「正向显示坐标 Rect → 传感器原始坐标 Rect」反映射（完整覆盖 EXIF 1..8） */
        fun displayToRawRect(d: Rect, rawWidth: Int, rawHeight: Int, orientation: Int): Rect {
            val dl = d.left
            val dt = d.top
            val dr = d.right
            val db = d.bottom
            val raw = when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL ->
                    Rect(rawWidth - dr, dt, rawWidth - dl, db)
                ExifInterface.ORIENTATION_ROTATE_180 ->
                    Rect(rawWidth - dr, rawHeight - db, rawWidth - dl, rawHeight - dt)
                ExifInterface.ORIENTATION_FLIP_VERTICAL ->
                    Rect(dl, rawHeight - db, dr, rawHeight - dt)
                ExifInterface.ORIENTATION_TRANSPOSE ->
                    Rect(dt, dl, db, dr)
                ExifInterface.ORIENTATION_ROTATE_90 ->
                    Rect(dt, rawHeight - dr, db, rawHeight - dl)
                ExifInterface.ORIENTATION_TRANSVERSE ->
                    Rect(rawWidth - db, rawHeight - dr, rawWidth - dt, rawHeight - dl)
                ExifInterface.ORIENTATION_ROTATE_270 ->
                    Rect(rawWidth - db, dl, rawWidth - dt, dr)
                else ->
                    Rect(dl, dt, dr, db)
            }
            return Rect(
                raw.left.coerceIn(0, rawWidth),
                raw.top.coerceIn(0, rawHeight),
                raw.right.coerceIn(0, rawWidth),
                raw.bottom.coerceIn(0, rawHeight)
            )
        }

        /** 共享 EXIF 1..8 方向矩阵变换（原图无旋转时零拷贝返回） */
        fun orientBitmap(raw: Bitmap, orientation: Int): Bitmap {
            val matrix = when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> Matrix().apply { postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_180 -> Matrix().apply { postRotate(180f) }
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> Matrix().apply { postScale(1f, -1f) }
                ExifInterface.ORIENTATION_TRANSPOSE -> Matrix().apply {
                    postRotate(90f)
                    postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_ROTATE_90 -> Matrix().apply { postRotate(90f) }
                ExifInterface.ORIENTATION_TRANSVERSE -> Matrix().apply {
                    postRotate(270f)
                    postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_ROTATE_270 -> Matrix().apply { postRotate(270f) }
                else -> return raw
            }
            val transformed = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, false)
            if (transformed !== raw) {
                raw.recycle()
            }
            return transformed
        }

        /**
         * 尝试为超大图打开流式 `BitmapRegionDecoder`。
         * 不符合格式/分辨率门槛或系统不支持该子格式时返回 null（调用方自动沿用常规路径）。
         *
         * 2.3.0：支持透传 `localPath`（直开 FileDescriptor 绕过 MediaProvider Binder IPC）与
         * `knownOrientation`（直接复用单遍头部探测拿到的 EXIF 方向，免重复打开 `ExifInterface`）。
         */
        fun tryOpen(
            context: Context,
            uri: Uri,
            format: ImageFormat,
            localPath: String? = null,
            knownOrientation: Int? = null
        ): TiledRegionDecoder? {
            if (!isFormatEligible(format)) {
                if (AppLog.verbose) AppLog.d("[Tile] skip format=${format.label} reason=ineligible_format")
                return null
            }
            return runCatching {
                val directFile = FastImageDecoder.resolveReadableFile(uri, localPath)
                val orientation = knownOrientation ?: readExifOrientation(context, uri, directFile)
                val pfd = when {
                    directFile != null -> ParcelFileDescriptor.open(directFile, ParcelFileDescriptor.MODE_READ_ONLY)
                    uri.scheme == "file" && !uri.path.isNullOrBlank() ->
                        ParcelFileDescriptor.open(File(uri.path!!), ParcelFileDescriptor.MODE_READ_ONLY)
                    else -> context.contentResolver.openFileDescriptor(uri, "r")
                } ?: return null

                val brd = pfd.use { descriptor ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        BitmapRegionDecoder.newInstance(descriptor)
                    } else {
                        @Suppress("DEPRECATION")
                        BitmapRegionDecoder.newInstance(descriptor.fileDescriptor, false)
                    }
                } ?: return null

                val rawW = brd.width
                val rawH = brd.height
                if (rawW <= 0 || rawH <= 0) {
                    brd.recycle()
                    return null
                }
                val swaps = orientation in 5..8
                val dispW = if (swaps) rawH else rawW
                val dispH = if (swaps) rawW else rawH
                if (!needsTiling(dispW, dispH)) {
                    val mp = dispW.toDouble() * dispH.toDouble() / 1_000_000.0
                    AppLog.i(
                        "[Tile] skip src=${dispW}x${dispH} (${"%.1f".format(mp)}MP) " +
                            "format=${format.label} reason=below_threshold(maxPx=$MIN_PIXELS_FOR_TILING,maxSide=$MIN_SIDE_FOR_TILING)"
                    )
                    brd.recycle()
                    return null
                }
                val px = dispW.toLong() * dispH.toLong()
                val mp = px.toDouble() / 1_000_000.0
                AppLog.i(
                    "[Tile] attach src=${dispW}x${dispH} (${"%.1f".format(mp)}MP) " +
                        "px=$px raw=${rawW}x${rawH} orient=$orientation format=${format.label}"
                )
                TiledRegionDecoder(brd, rawW, rawH, orientation, format)
            }.onFailure {
                AppLog.w("[Tile] 打开 BitmapRegionDecoder 失败（将回退常规解码）：${it.message}")
            }.getOrNull()
        }

        private fun readExifOrientation(context: Context, uri: Uri, directFile: File? = null): Int = runCatching {
            val stream = when {
                directFile != null -> java.io.FileInputStream(directFile)
                uri.scheme == "file" && !uri.path.isNullOrBlank() -> File(uri.path!!).inputStream()
                else -> context.contentResolver.openInputStream(uri)
            } ?: return ExifInterface.ORIENTATION_NORMAL
            stream.use { input ->
                ExifInterface(input).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            }
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        /** 辅助计算：在给定正向矩形范围里计算当前可视显示矩形 */
        fun computeVisibleDisplayRect(
            viewW: Float,
            viewH: Float,
            preLeft: Float,
            preTop: Float,
            preW: Float,
            preH: Float,
            centerX: Float,
            centerY: Float,
            rotationDegrees: Int,
            srcW: Int,
            srcH: Int
        ): Rect {
            if (preW <= 0f || preH <= 0f || viewW <= 0f || viewH <= 0f) return Rect()
            val rot = ((rotationDegrees % 360) + 360) % 360
            var minU = Float.MAX_VALUE
            var minV = Float.MAX_VALUE
            var maxU = -Float.MAX_VALUE
            var maxV = -Float.MAX_VALUE

            for (corner in 0 until 4) {
                val sx = if (corner == 1 || corner == 2) viewW else 0f
                val sy = if (corner == 2 || corner == 3) viewH else 0f
                val dx = sx - centerX
                val dy = sy - centerY
                val rx: Float
                val ry: Float
                when (rot) {
                    90 -> {
                        rx = centerX + dy
                        ry = centerY - dx
                    }
                    180 -> {
                        rx = centerX - dx
                        ry = centerY - dy
                    }
                    270 -> {
                        rx = centerX - dy
                        ry = centerY + dx
                    }
                    else -> {
                        rx = sx
                        ry = sy
                    }
                }
                val u = ((rx - preLeft) / preW) * srcW.toFloat()
                val v = ((ry - preTop) / preH) * srcH.toFloat()
                if (u < minU) minU = u
                if (u > maxU) maxU = u
                if (v < minV) minV = v
                if (v > maxV) maxV = v
            }
            return Rect(
                floor(minU.toDouble()).toInt().coerceIn(0, srcW),
                floor(minV.toDouble()).toInt().coerceIn(0, srcH),
                ceil(maxU.toDouble()).toInt().coerceIn(0, srcW),
                ceil(maxV.toDouble()).toInt().coerceIn(0, srcH)
            )
        }
    }
}
