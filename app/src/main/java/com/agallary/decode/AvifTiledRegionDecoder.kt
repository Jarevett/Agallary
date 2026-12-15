package com.agallary.decode

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.net.Uri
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
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 媲美原生 `BitmapRegionDecoder` 的 AVIF 区域切块解码器（需求 R6-5）。
 *
 * 双模式统一实现 [TileDecoder] 接口，与平台 [TiledRegionDecoder] 共享同一套缩放/手势/零缝叠加渲染管线：
 * 1. **主路径（ISO BMFF `grid` 分块 AVIF）**：
 *    - 零全文件读入堆：仅通过 `FileChannel` 流式解析头部 `meta` 盒（2–64 KB），提取网格行列 `(rows, cols)`、
 *      单块尺寸 `(tileW, tileH)`、整图尺寸 `(outputW, outputH)`、方向（`irot`/`imir`）与各子块 `(offset, length)` 索引表；
 *    - 极速 1× 底图：优先解码内嵌 `thmb` 缩略图，否则多核流式抽样拼装 ≤2048px `ARGB_8888` 底图；
 *    - 放大按需随机单块解码：仅 `seek` 读取与视口相交的少数几个 `av01` 子块（几十 KB），
 *      优先复用单个已配置好的 AV1 `MediaCodec` + `GlFrameReader`（通过 `flush()` 跨块复用零重建），
 *      不兼容（10/12-bit、4:4:4、Alpha 或厂商解码异常）时无缝封装最小合法单图 AVIF 交由 `avif-coder`（libavif/dav1d）单块软解！
 * 2. **兜底路径（非 `grid` 单帧超大 AVIF，>24MP 或单边 >6000px）**：
 *    - 1× 首显不占额外内存；放大 >1.25× 时在后台按需解码一次并切片落盘到 `cacheDir/avif_tiles/<hash>/`，
 *      随即释放全图，仅从磁盘瓦片按需加载视口切块，退出/切页自动清理，杜绝 100MB RecordingCanvas 崩溃与 OOM。
 */
class AvifTiledRegionDecoder private constructor(
    private val mode: Mode,
    private val grid: GridSpec?,
    private val pfd: ParcelFileDescriptor?,
    private val fileChannel: FileChannel?,
    private val singleFrameSpec: SingleFrameSpec?,
    val av1Config: AvifProbe.Av1Config?,
    val exifOrientation: Int,
    override val displayWidth: Int,
    override val displayHeight: Int
) : TileDecoder {

    enum class Mode { GRID, SINGLE_FRAME_DISK }

    data class LongExtent(val offset: Long, val length: Int)

    data class TileItemSpec(
        val id: Int,
        val width: Int,
        val height: Int,
        val extents: List<LongExtent>,
        val av1c: ByteArray?,
        val pixi: ByteArray?,
        val colr: ByteArray?,
        val alphaExtents: List<LongExtent>? = null,
        val alphaAv1c: ByteArray? = null,
        val alphaPixi: ByteArray? = null
    ) {
        val totalBytes: Int get() = extents.sumOf { it.length }
        val hasAlpha: Boolean get() = !alphaExtents.isNullOrEmpty()
    }

    data class GridSpec(
        val rows: Int,
        val cols: Int,
        val tileWidth: Int,
        val tileHeight: Int,
        val outputWidth: Int,
        val outputHeight: Int,
        val tiles: List<TileItemSpec>,
        val thumbnail: TileItemSpec?,
        val hasAlpha: Boolean,
        val maxTileBytes: Int
    ) {
        fun tileAt(row: Int, col: Int): TileItemSpec = tiles[row * cols + col]
    }

    private data class SingleFrameSpec(
        val appContext: Context,
        val uri: Uri,
        val srcWidth: Int,
        val srcHeight: Int,
        val hasAlpha: Boolean,
        val tileDir: File
    )

    private class TileEntry(
        val image: ImageBitmap,
        val byteCount: Int
    )

    private class RawCellEntry(
        val bitmap: Bitmap,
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

    override val format: ImageFormat = ImageFormat.AVIF
    override val channelLabel: String = "区域切块解码"

    private val versionState = mutableIntStateOf(0)
    override val tileVersion: State<Int> get() = versionState

    private val mainHandler = Handler(Looper.getMainLooper())
    private val closed = AtomicBoolean(false)
    private val workerRunning = AtomicBoolean(false)
    private val latestRequest = AtomicReference<ViewportRequest?>(null)
    @Volatile private var nextRequestId = 1L
    @Volatile private var lastLoggedReqId = 0L

    // 共享 2 槽线程亲和解码执行器：保证每实例 EGL 上下文、MediaCodec 与磁盘瓦片生成严格同线程串行
    private val worker = com.agallary.util.TileExecutorPool.acquireSlot()

    // 复用型 AV1 MediaCodec + GlFrameReader（仅在 worker 线程访问）
    private var mediaCodecEligible: Boolean = grid != null && isMediaCodecEligible(grid, av1Config)
    private var reusableCodec: MediaCodec? = null
    private var reusableGl: GlFrameReader? = null
    private var reusableCodecName: String = "libavif"
    private var ptsCounterUs: Long = 0L

    // 单帧兜底磁盘瓦片是否已切好（仅在 worker 线程访问）
    private var diskTilesPrepared: Boolean = false
    private var diskTilesFailed: Boolean = false
    private var diskTileCols: Int = 0
    private var diskTileRows: Int = 0

    // 当单块网格尺寸 > 512（如 1024×1024）时，按内存档位切分原始子块与输出切块缓存（总计 ≤36 MB，低内存 ≤16 MB）。
    private val lowRam = TiledRegionDecoder.isLowRamRuntime()
    private val totalCacheBudget = TiledRegionDecoder.recommendedCacheBytes(lowRam)
    private val useRawCellCache: Boolean =
        grid != null && (grid.tileWidth > TILE_SIZE_PX || grid.tileHeight > TILE_SIZE_PX)
    private val outputCacheBudget = if (useRawCellCache) {
        if (lowRam) 10 * 1024 * 1024 else 24 * 1024 * 1024
    } else totalCacheBudget
    private val rawCellCacheBudget = if (useRawCellCache) {
        if (lowRam) 6 * 1024 * 1024 else 12 * 1024 * 1024
    } else 1

    private val outputTileCache = object : LruCache<TileKey, TileEntry>(outputCacheBudget) {
        override fun sizeOf(key: TileKey, value: TileEntry): Int = value.byteCount.coerceAtLeast(1)
    }

    /** 原始网格子块短时 LRU（仅在 worker 线程读写，绝不在 UI 线程直接引用，淘汰时安全可控） */
    private val rawCellCache = object : LruCache<Long, RawCellEntry>(rawCellCacheBudget) {
        override fun sizeOf(key: Long, value: RawCellEntry): Int = value.byteCount.coerceAtLeast(1)
    }

    /** 信息面板用的简要说明 */
    fun describeMode(): String = when (mode) {
        Mode.GRID -> {
            val g = grid!!
            "网格切块（${g.rows}×${g.cols}，${if (mediaCodecEligible) "MediaCodec/libavif" else "libavif"}）"
        }
        Mode.SINGLE_FRAME_DISK -> "单帧磁盘切块（512px 瓦片）"
    }

    override fun cacheMemoryMb(): Double =
        (outputTileCache.size().toLong() + rawCellCache.size().toLong()).toDouble() / (1024.0 * 1024.0)

    override fun chooseSampleSize(srcPixelsPerScreenPx: Float): Int =
        TiledRegionDecoder.chooseSampleSize(srcPixelsPerScreenPx)

    /**
     * 为 `grid` AVIF 极速生成 1× 屏幕分辨率 `ARGB_8888` 底图（零整文件读入堆、零 200MP 全图分配）：
     * 1. 若容器带足够清晰的内嵌 `thmb` 缩略图（长边 ≥ 1024px），直接流式读取并解码该缩略图；
     * 2. 否则多核流式抽样解码网格子块，直接拼装成 ≤ `maxSidePx`（上限 2048px）的清晰底图。
     */
    fun decodeBaseBitmap(maxSidePx: Int): Bitmap? {
        val g = grid ?: return null
        val ch = fileChannel ?: return null
        if (closed.get()) return null
        val started = SystemClock.elapsedRealtime()

        // 优先用足够清晰的内嵌 thmb 缩略图
        val thumb = g.thumbnail
        if (thumb != null && max(thumb.width, thumb.height) >= 1024 && thumb.av1c != null) {
            val thumbBmp = runCatching {
                val payload = readExtents(ch, thumb.extents) ?: return@runCatching null
                AvifSoftwareDecoder.decodeObu(
                    primaryObu = payload,
                    alphaObu = null,
                    colrPayload = thumb.colr,
                    targetW = 0,
                    targetH = 0,
                    useRgb565 = false
                )
            }.getOrNull()
            if (thumbBmp != null) {
                val oriented = TiledRegionDecoder.orientBitmap(thumbBmp, exifOrientation)
                oriented.prepareToDraw()
                AppLog.i(
                    "[AvifTile] base from thmb ${oriented.width}x${oriented.height} " +
                        "took=${SystemClock.elapsedRealtime() - started}ms"
                )
                return oriented
            }
        }

        // 流式多核下采样拼装 1× 底图（上限 2048px，仅 ~12 MB ARGB_8888）
        val cap = maxSidePx.coerceIn(1024, 2048)
        val longest = max(g.outputWidth, g.outputHeight).coerceAtLeast(1)
        val baseScale = if (longest > cap) cap.toFloat() / longest.toFloat() else 1f
        val baseW = (g.outputWidth * baseScale).roundToInt().coerceAtLeast(1)
        val baseH = (g.outputHeight * baseScale).roundToInt().coerceAtLeast(1)

        // 2.2.5 快路径：原生 C++ 多线程并行 Grid 解码（每核复用单一 Dav1dContext + Q14 整数转换 + 零中间位图）
        val totalTiles = g.rows * g.cols
        val nativeBase = runCatching {
            val tileObus = arrayOfNulls<ByteArray>(totalTiles)
            val alphaObus = if (g.hasAlpha) arrayOfNulls<ByteArray>(totalTiles) else null
            var okReads = 0
            for (i in 0 until totalTiles) {
                if (closed.get()) return null
                val t = g.tiles[i]
                val p = readExtents(ch, t.extents)
                if (p != null) {
                    tileObus[i] = p
                    okReads++
                }
                if (alphaObus != null && t.alphaExtents != null) {
                    alphaObus[i] = readExtents(ch, t.alphaExtents)
                }
            }
            if (okReads <= 0) return@runCatching null
            // 从首个带 colr(nclx) 的子块提取色彩参数（无 nclx 时由原生层读 AV1 Sequence Header）
            var primaries = 2
            var transfer = 2
            var matrix = 2
            var colorRange = -1
            val colr = g.tiles.firstOrNull { it.colr != null }?.colr
            if (colr != null && colr.size >= 11 &&
                colr[0] == 'n'.code.toByte() && colr[1] == 'c'.code.toByte() &&
                colr[2] == 'l'.code.toByte() && colr[3] == 'x'.code.toByte()
            ) {
                primaries = ((colr[4].toInt() and 0xFF) shl 8) or (colr[5].toInt() and 0xFF)
                transfer = ((colr[6].toInt() and 0xFF) shl 8) or (colr[7].toInt() and 0xFF)
                matrix = ((colr[8].toInt() and 0xFF) shl 8) or (colr[9].toInt() and 0xFF)
                colorRange = if (((colr[10].toInt() and 0x80) != 0)) 1 else 0
            }
            HdrNativeDecoder.decodeAvifGridTiles(
                tileObus = tileObus,
                alphaObus = alphaObus,
                rows = g.rows,
                cols = g.cols,
                gridOutW = g.outputWidth,
                gridOutH = g.outputHeight,
                tileW = g.tileWidth,
                tileH = g.tileHeight,
                primaries = primaries,
                transfer = transfer,
                matrix = matrix,
                colorRange = colorRange,
                targetW = baseW,
                targetH = baseH,
                rotDeg = 0,
                mirrorAxis = -1,
                useRgb565 = false,
                preferP3 = false
            )
        }.getOrNull()
        if (nativeBase != null) {
            val oriented = TiledRegionDecoder.orientBitmap(nativeBase, exifOrientation)
            oriented.prepareToDraw()
            AppLog.i(
                "[AvifTile] base assembled (native) ${oriented.width}x${oriented.height} " +
                    "from ${g.rows}x${g.cols} grid took=${SystemClock.elapsedRealtime() - started}ms"
            )
            return oriented
        }

        val baseBmp = Bitmap.createBitmap(baseW, baseH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(baseBmp)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val canvasLock = Any()

        val threads = com.agallary.util.DevicePerfTier.cores().coerceIn(2, 4)
        val pool = Executors.newFixedThreadPool(threads) { r ->
            Thread(r, "AvifBaseTile").apply { isDaemon = true }
        }
        try {
            val tasks = ArrayList<Callable<Unit>>(g.rows * g.cols)
            for (r in 0 until g.rows) {
                for (c in 0 until g.cols) {
                    val tile = g.tileAt(r, c)
                    val srcLeft = c * g.tileWidth
                    val srcTop = r * g.tileHeight
                    val visibleW = min(g.tileWidth, g.outputWidth - srcLeft)
                    val visibleH = min(g.tileHeight, g.outputHeight - srcTop)
                    if (visibleW <= 0 || visibleH <= 0) continue

                    val dstL = (srcLeft * baseScale).roundToInt()
                    val dstT = (srcTop * baseScale).roundToInt()
                    val dstR = ((srcLeft + visibleW) * baseScale).roundToInt().coerceAtMost(baseW)
                    val dstB = ((srcTop + visibleH) * baseScale).roundToInt().coerceAtMost(baseH)
                    val cellTargetW = max(1, (g.tileWidth * baseScale).roundToInt())
                    val cellTargetH = max(1, (g.tileHeight * baseScale).roundToInt())

                    tasks.add(Callable {
                        if (closed.get()) return@Callable
                        val decoded = decodeTileViaLibavif(ch, tile, cellTargetW, cellTargetH) ?: return@Callable
                        try {
                            val cropW = ((visibleW.toFloat() / g.tileWidth) * decoded.width)
                                .roundToInt().coerceIn(1, decoded.width)
                            val cropH = ((visibleH.toFloat() / g.tileHeight) * decoded.height)
                                .roundToInt().coerceIn(1, decoded.height)
                            synchronized(canvasLock) {
                                canvas.drawBitmap(
                                    decoded,
                                    Rect(0, 0, cropW, cropH),
                                    Rect(dstL, dstT, max(dstL + 1, dstR), max(dstT + 1, dstB)),
                                    paint
                                )
                            }
                        } finally {
                            decoded.recycle()
                        }
                    })
                }
            }
            pool.invokeAll(tasks).forEach { runCatching { it.get() } }
        } finally {
            pool.shutdownNow()
        }

        val oriented = TiledRegionDecoder.orientBitmap(baseBmp, exifOrientation)
        oriented.prepareToDraw()
        AppLog.i(
            "[AvifTile] base assembled ${oriented.width}x${oriented.height} " +
                "from ${g.rows}x${g.cols} grid took=${SystemClock.elapsedRealtime() - started}ms"
        )
        return oriented
    }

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
                val cached = outputTileCache.get(key)
                if (cached != null) {
                    val rect = TiledRegionDecoder.tileRectFor(displayWidth, displayHeight, sample, c, r)
                    readyTarget.add(VisibleTile(key, rect, cached.image))
                } else {
                    missingCount++
                }
            }
        }

        val result = ArrayList<VisibleTile>(readyTarget.size + 8)
        if (missingCount > 0 && sample * 2 <= TiledRegionDecoder.MAX_SAMPLE_SIZE) {
            val coarseSample = sample * 2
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
                    val cached = outputTileCache.get(key)
                    if (cached != null) {
                        val rect = TiledRegionDecoder.tileRectFor(displayWidth, displayHeight, coarseSample, c, r)
                        result.add(VisibleTile(key, rect, cached.image))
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
                            "[AvifTile] drawn sample=${req.sample} tiles=$total took=${took}ms " +
                                "memMB=${"%.1f".format(cacheMemoryMb())}"
                        )
                    }
                    if (latestRequest.compareAndSet(req, null)) break
                    continue
                }

                val entry = when (mode) {
                    Mode.GRID -> decodeGridOutputTile(nextKey)
                    Mode.SINGLE_FRAME_DISK -> decodeSingleFrameDiskTile(nextKey)
                }
                if (entry != null && !closed.get()) {
                    outputTileCache.put(nextKey, entry)
                    mainHandler.post {
                        if (!closed.get()) {
                            versionState.intValue = versionState.intValue + 1
                        }
                    }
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

    private fun pickClosestMissingTile(req: ViewportRequest): TileKey? {
        var bestKey: TileKey? = null
        var bestDist = Float.MAX_VALUE
        for (r in req.rowStart..req.rowEnd) {
            val dr = r - req.centerRow
            for (c in req.colStart..req.colEnd) {
                val key = TileKey(req.sample, c, r)
                if (outputTileCache.get(key) != null) continue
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

    // ------------------------------------------------------------------ GRID 模式按需单块解码

    private fun decodeGridOutputTile(key: TileKey): TileEntry? {
        val g = grid ?: return null
        val ch = fileChannel ?: return null
        val dRect = TiledRegionDecoder.tileRectFor(displayWidth, displayHeight, key.sample, key.col, key.row)
        if (dRect.isEmpty) return null
        val rawRect = TiledRegionDecoder.displayToRawRect(dRect, g.outputWidth, g.outputHeight, exifOrientation)
        if (rawRect.isEmpty) return null

        val outW = max(1, (rawRect.width() + key.sample - 1) / key.sample)
        val outH = max(1, (rawRect.height() + key.sample - 1) / key.sample)

        val gcStart = (rawRect.left / g.tileWidth).coerceIn(0, g.cols - 1)
        val gcEnd = ((rawRect.right - 1) / g.tileWidth).coerceIn(0, g.cols - 1)
        val grStart = (rawRect.top / g.tileHeight).coerceIn(0, g.rows - 1)
        val grEnd = ((rawRect.bottom - 1) / g.tileHeight).coerceIn(0, g.rows - 1)

        // 零拷贝快路径：1:1 采样且单输出切块刚好完全对齐单个 512×512 网格子块
        if (key.sample == 1 &&
            gcStart == gcEnd && grStart == grEnd &&
            rawRect.left == gcStart * g.tileWidth &&
            rawRect.top == grStart * g.tileHeight &&
            rawRect.width() == g.tileWidth &&
            rawRect.height() == g.tileHeight &&
            !useRawCellCache
        ) {
            val cellBmp = decodeGridCellDirect(ch, g, grStart, gcStart) ?: return null
            val oriented = TiledRegionDecoder.orientBitmap(cellBmp, exifOrientation)
            oriented.prepareToDraw()
            return TileEntry(
                image = oriented.asImageBitmap(),
                byteCount = runCatching { oriented.allocationByteCount }
                    .getOrElse { oriented.width * oriented.height * 4 }
            )
        }

        val composite = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(composite)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val invSample = 1f / key.sample.toFloat()

        var drewAny = false
        for (gr in grStart..grEnd) {
            for (gc in gcStart..gcEnd) {
                if (closed.get()) {
                    composite.recycle()
                    return null
                }
                val cellLeft = gc * g.tileWidth
                val cellTop = gr * g.tileHeight
                val interL = max(rawRect.left, cellLeft)
                val interT = max(rawRect.top, cellTop)
                val interR = min(rawRect.right, cellLeft + g.tileWidth)
                val interB = min(rawRect.bottom, cellTop + g.tileHeight)
                if (interR <= interL || interB <= interT) continue

                val cellBmp = getOrDecodeGridCell(ch, g, gr, gc) ?: continue
                val srcRect = Rect(
                    (interL - cellLeft).coerceIn(0, cellBmp.width),
                    (interT - cellTop).coerceIn(0, cellBmp.height),
                    (interR - cellLeft).coerceIn(0, cellBmp.width),
                    (interB - cellTop).coerceIn(0, cellBmp.height)
                )
                val dstL = ((interL - rawRect.left) * invSample).roundToInt().coerceIn(0, outW)
                val dstT = ((interT - rawRect.top) * invSample).roundToInt().coerceIn(0, outH)
                val dstR = ((interR - rawRect.left) * invSample).roundToInt().coerceIn(dstL + 1, outW)
                val dstB = ((interB - rawRect.top) * invSample).roundToInt().coerceIn(dstT + 1, outH)
                canvas.drawBitmap(cellBmp, srcRect, Rect(dstL, dstT, dstR, dstB), paint)
                drewAny = true
                if (!useRawCellCache) {
                    cellBmp.recycle()
                }
            }
        }
        if (!drewAny) {
            composite.recycle()
            return null
        }

        val oriented = TiledRegionDecoder.orientBitmap(composite, exifOrientation)
        oriented.prepareToDraw()
        return TileEntry(
            image = oriented.asImageBitmap(),
            byteCount = runCatching { oriented.allocationByteCount }
                .getOrElse { oriented.width * oriented.height * 4 }
        )
    }

    private fun getOrDecodeGridCell(ch: FileChannel, g: GridSpec, row: Int, col: Int): Bitmap? {
        if (!useRawCellCache) {
            return decodeGridCellDirect(ch, g, row, col)
        }
        val cellKey = (row.toLong() shl 32) or (col.toLong() and 0xFFFFFFFFL)
        rawCellCache.get(cellKey)?.let { entry ->
            if (!entry.bitmap.isRecycled) return entry.bitmap
        }
        val decoded = decodeGridCellDirect(ch, g, row, col) ?: return null
        val bytes = runCatching { decoded.allocationByteCount }
            .getOrElse { decoded.width * decoded.height * 4 }
        rawCellCache.put(cellKey, RawCellEntry(decoded, bytes))
        return decoded
    }

    /**
     * 解码单个 `grid` 子块：
     * 1. 优先通过已预热复用的 `MediaCodec("video/av01")` + `GlFrameReader` 解码（同尺寸仅 configure 一次）；
     * 2. 若不可用或单次异常，立刻降级到最小单图 AVIF 容器 + `avif-coder`（libavif/dav1d）单块软解。
     */
    private fun decodeGridCellDirect(ch: FileChannel, g: GridSpec, row: Int, col: Int): Bitmap? {
        val tile = g.tileAt(row, col)
        val started = SystemClock.elapsedRealtime()
        val colorPayload = readExtents(ch, tile.extents) ?: return null

        if (mediaCodecEligible && !tile.hasAlpha) {
            val viaMc = decodeTileViaReusableMediaCodec(g, tile, colorPayload)
            if (viaMc != null) {
                val took = (SystemClock.elapsedRealtime() - started).coerceAtLeast(0L)
                AppLog.i("[AvifTile] decode grid=($row,$col) bytes=${colorPayload.size} took=${took}ms engine=$reusableCodecName")
                return viaMc
            }
        }

        val viaSw = decodeTilePayloadViaLibavif(ch, tile, colorPayload, 0, 0)
        if (viaSw != null) {
            val took = (SystemClock.elapsedRealtime() - started).coerceAtLeast(0L)
            AppLog.i("[AvifTile] decode grid=($row,$col) bytes=${colorPayload.size} took=${took}ms engine=libavif")
        }
        return viaSw
    }

    private fun decodeTileViaReusableMediaCodec(
        g: GridSpec,
        tile: TileItemSpec,
        payload: ByteArray
    ): Bitmap? {
        try {
            if (reusableCodec == null || reusableGl == null) {
                initReusableMediaCodec(g, tile, payload)
            }
            val codec = reusableCodec ?: return null
            val gl = reusableGl ?: return null

            val inIdx = codec.dequeueInputBuffer(CODEC_INPUT_TIMEOUT_US)
            if (inIdx < 0) throw IllegalStateException("dequeueInputBuffer 超时")
            val inBuf = codec.getInputBuffer(inIdx) ?: throw IllegalStateException("输入缓冲为空")
            inBuf.clear()
            if (inBuf.capacity() < payload.size) {
                throw IllegalStateException("输入缓冲 ${inBuf.capacity()}B 小于单块 ${payload.size}B")
            }
            inBuf.put(payload)
            ptsCounterUs += 33_333L
            codec.queueInputBuffer(inIdx, 0, payload.size, ptsCounterUs, MediaCodec.BUFFER_FLAG_KEY_FRAME)

            // 单帧触发 EOS 立刻吐帧，随后 flush() 复用到下一块，避免 1–2 帧重排序缓冲卡死
            val eosIdx = codec.dequeueInputBuffer(CODEC_INPUT_TIMEOUT_US)
            if (eosIdx >= 0) {
                codec.queueInputBuffer(eosIdx, 0, 0, ptsCounterUs + 1L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }

            val info = MediaCodec.BufferInfo()
            val deadline = SystemClock.elapsedRealtime() + CODEC_OUTPUT_TIMEOUT_MS
            var gotFrame = false
            while (SystemClock.elapsedRealtime() < deadline) {
                val outIdx = codec.dequeueOutputBuffer(info, 5_000L)
                if (outIdx >= 0) {
                    val render = info.size > 0
                    if (render) gl.resetColorFrameReady()
                    codec.releaseOutputBuffer(outIdx, render)
                    if (render) {
                        gotFrame = true
                        break
                    }
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    continue
                }
            }
            if (!gotFrame) throw IllegalStateException("未产出有效输出帧")
            if (!gl.awaitNewColorFrame(1_500L)) throw IllegalStateException("GL 纹理新帧超时")
            val bmp = gl.renderAndRead()
            // 关键：flush() 让同一个已配置解码器在 <1ms 内复位以接收下一块关键帧，零重建开销
            codec.flush()
            return bmp
        } catch (t: Throwable) {
            AppLog.w("[AvifTile] 复用 MediaCodec 解块失败，无缝切换至 libavif 单块软解：${t.message}")
            mediaCodecEligible = false
            releaseReusableMediaCodec()
            return null
        }
    }

    private fun initReusableMediaCodec(g: GridSpec, sampleTile: TileItemSpec, samplePayload: ByteArray) {
        val av1c = sampleTile.av1c ?: throw IllegalStateException("缺少 av1C")
        val csd = if (av1c.size > 4) {
            av1c
        } else {
            val seq = AvifItemExtractor.sequenceHeaderObu(samplePayload)
            if (seq != null) av1c + seq else av1c
        }
        val gl = GlFrameReader(g.tileWidth, g.tileHeight, g.tileWidth, g.tileHeight)
        gl.init(withAlpha = false)

        val chosenName = findPreferredAv1Decoder(g.tileWidth, g.tileHeight)
        val codec = if (chosenName != null) {
            MediaCodec.createByCodecName(chosenName)
        } else {
            MediaCodec.createDecoderByType("video/av01")
        }
        try {
            val fmt = MediaFormat.createVideoFormat("video/av01", g.tileWidth, g.tileHeight).apply {
                setByteBuffer("csd-0", ByteBuffer.wrap(csd))
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, max(g.maxTileBytes + 16384, 512 * 1024))
            }
            codec.configure(fmt, gl.surface, null, 0)
            codec.start()
            reusableGl = gl
            reusableCodec = codec
            reusableCodecName = chosenName ?: codec.name
            AppLog.i("[AvifTile] 复用 AV1 解码器就绪：$reusableCodecName (${g.tileWidth}×${g.tileHeight})")
        } catch (t: Throwable) {
            runCatching { codec.release() }
            runCatching { gl.release() }
            throw t
        }
    }

    private fun releaseReusableMediaCodec() {
        reusableCodec?.let { c ->
            runCatching { c.stop() }
            runCatching { c.release() }
        }
        reusableCodec = null
        reusableGl?.let { g -> runCatching { g.release() } }
        reusableGl = null
    }

    private fun decodeTileViaLibavif(
        ch: FileChannel,
        tile: TileItemSpec,
        targetW: Int,
        targetH: Int
    ): Bitmap? {
        val payload = readExtents(ch, tile.extents) ?: return null
        return decodeTilePayloadViaLibavif(ch, tile, payload, targetW, targetH)
    }

    private fun decodeTilePayloadViaLibavif(
        ch: FileChannel,
        tile: TileItemSpec,
        colorPayload: ByteArray,
        targetW: Int,
        targetH: Int
    ): Bitmap? {
        val alphaPayload = tile.alphaExtents?.let { readExtents(ch, it) }
        val reqW = if (targetW > 0 && targetW < tile.width) targetW else 0
        val reqH = if (targetH > 0 && targetH < tile.height) targetH else 0
        return runCatching {
            AvifSoftwareDecoder.decodeObu(
                primaryObu = colorPayload,
                alphaObu = alphaPayload,
                colrPayload = tile.colr,
                targetW = reqW,
                targetH = reqH,
                useRgb565 = false
            )
        }.onFailure {
            AppLog.w("[AvifTile] libdav1d 单块解码失败 tile#${tile.id}：${it.message}")
        }.getOrNull()
    }

    // ------------------------------------------------------------------ 非 GRID 单帧磁盘瓦片兜底

    private fun decodeSingleFrameDiskTile(key: TileKey): TileEntry? {
        val spec = singleFrameSpec ?: return null
        if (!diskTilesPrepared && !diskTilesFailed) {
            prepareSingleFrameDiskTiles(spec)
        }
        if (!diskTilesPrepared) return null

        val dRect = TiledRegionDecoder.tileRectFor(displayWidth, displayHeight, key.sample, key.col, key.row)
        if (dRect.isEmpty) return null
        val outW = max(1, (dRect.width() + key.sample - 1) / key.sample)
        val outH = max(1, (dRect.height() + key.sample - 1) / key.sample)

        val ext = if (spec.hasAlpha) "png" else "jpg"
        // 1:1 采样且直接对应单个 512×512 磁盘瓦片
        if (key.sample == 1) {
            val f = File(spec.tileDir, "t_${key.col}_${key.row}.$ext")
            if (!f.exists()) return null
            val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
            val bmp = BitmapFactory.decodeFile(f.absolutePath, opts) ?: return null
            bmp.prepareToDraw()
            return TileEntry(
                image = bmp.asImageBitmap(),
                byteCount = runCatching { bmp.allocationByteCount }
                    .getOrElse { bmp.width * bmp.height * 4 }
            )
        }

        // 粗层级：从覆盖的 512×512 磁盘瓦片拼合并下采样
        val cStart = (dRect.left / TILE_SIZE_PX).coerceIn(0, (diskTileCols - 1).coerceAtLeast(0))
        val cEnd = ((dRect.right - 1) / TILE_SIZE_PX).coerceIn(0, (diskTileCols - 1).coerceAtLeast(0))
        val rStart = (dRect.top / TILE_SIZE_PX).coerceIn(0, (diskTileRows - 1).coerceAtLeast(0))
        val rEnd = ((dRect.bottom - 1) / TILE_SIZE_PX).coerceIn(0, (diskTileRows - 1).coerceAtLeast(0))
        val composite = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(composite)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val invSample = 1f / key.sample.toFloat()
        var drew = false
        for (r in rStart..rEnd) {
            for (c in cStart..cEnd) {
                if (closed.get()) {
                    composite.recycle()
                    return null
                }
                val f = File(spec.tileDir, "t_${c}_${r}.$ext")
                if (!f.exists()) continue
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                    inSampleSize = key.sample
                }
                val tileBmp = BitmapFactory.decodeFile(f.absolutePath, opts) ?: continue
                val left = c * TILE_SIZE_PX
                val top = r * TILE_SIZE_PX
                val right = min((c + 1) * TILE_SIZE_PX, displayWidth)
                val bottom = min((r + 1) * TILE_SIZE_PX, displayHeight)
                val dl = ((left - dRect.left) * invSample).roundToInt().coerceIn(0, outW)
                val dt = ((top - dRect.top) * invSample).roundToInt().coerceIn(0, outH)
                val dr = ((right - dRect.left) * invSample).roundToInt().coerceIn(dl + 1, outW)
                val db = ((bottom - dRect.top) * invSample).roundToInt().coerceIn(dt + 1, outH)
                canvas.drawBitmap(tileBmp, null, Rect(dl, dt, dr, db), paint)
                tileBmp.recycle()
                drew = true
            }
        }
        if (!drew) {
            composite.recycle()
            return null
        }
        composite.prepareToDraw()
        return TileEntry(
            image = composite.asImageBitmap(),
            byteCount = runCatching { composite.allocationByteCount }
                .getOrElse { composite.width * composite.height * 4 }
        )
    }

    private fun prepareSingleFrameDiskTiles(spec: SingleFrameSpec) {
        val started = SystemClock.elapsedRealtime()
        try {
            val stream = if (spec.uri.scheme == "file" && !spec.uri.path.isNullOrBlank()) {
                File(spec.uri.path!!).inputStream()
            } else {
                spec.appContext.contentResolver.openInputStream(spec.uri)
            } ?: throw IllegalStateException("无法读取单帧 AVIF")
            val bytes = stream.use { it.readBytes() }

            // 优先全分辨率解一次（仅本机有硬件 AV1 解码器时尝试直连，否则直走 8 核 NEON libdav1d）
            val fullBmp = runCatching {
                if (!CodecLimits.hasHardwareAv1) throw IllegalStateException("无硬件 AV1 解码器")
                DirectStillDecoder.decode(bytes, 128L * 1024 * 1024).bitmap
            }.getOrElse {
                runCatching {
                    AvifSoftwareDecoder.decode(bytes, maxThreads = 8) ?: throw IllegalStateException("libdav1d 解码失败")
                }.getOrElse {
                    val target = BitmapBudget.target(spec.srcWidth, spec.srcHeight, BitmapBudget.fullBytes() / 4)
                    if (target != null) {
                        AvifSoftwareDecoder.decode(bytes, targetW = target.first, targetH = target.second, maxThreads = 8)
                            ?: throw it
                    } else {
                        throw it
                    }
                }
            }

            try {
                spec.tileDir.mkdirs()
                val cols = (fullBmp.width + TILE_SIZE_PX - 1) / TILE_SIZE_PX
                val rows = (fullBmp.height + TILE_SIZE_PX - 1) / TILE_SIZE_PX
                val compressFmt = if (spec.hasAlpha) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                val ext = if (spec.hasAlpha) "png" else "jpg"
                val sliceThreads = com.agallary.util.DevicePerfTier.cores().coerceIn(2, 4)
                val slicePool = Executors.newFixedThreadPool(sliceThreads) { r ->
                    Thread(r, "AvifTileSlice").apply { isDaemon = true }
                }
                try {
                    val tasks = ArrayList<Callable<Unit>>(rows * cols)
                    for (r in 0 until rows) {
                        for (c in 0 until cols) {
                            val x = c * TILE_SIZE_PX
                            val y = r * TILE_SIZE_PX
                            val w = min(TILE_SIZE_PX, fullBmp.width - x)
                            val h = min(TILE_SIZE_PX, fullBmp.height - y)
                            if (w <= 0 || h <= 0) continue
                            tasks.add(Callable {
                                if (closed.get()) return@Callable
                                val slice = Bitmap.createBitmap(fullBmp, x, y, w, h)
                                try {
                                    FileOutputStream(File(spec.tileDir, "t_${c}_${r}.$ext")).use { fos ->
                                        slice.compress(compressFmt, 95, fos)
                                    }
                                } finally {
                                    slice.recycle()
                                }
                            })
                        }
                    }
                    slicePool.invokeAll(tasks).forEach { runCatching { it.get() } }
                } finally {
                    slicePool.shutdownNow()
                }
                diskTileCols = cols
                diskTileRows = rows
                diskTilesPrepared = true
                AppLog.i(
                    "[AvifTile] single-frame sliced ${fullBmp.width}x${fullBmp.height} → " +
                        "${cols}x${rows} disk tiles took=${SystemClock.elapsedRealtime() - started}ms"
                )
            } finally {
                fullBmp.recycle()
            }
        } catch (t: Throwable) {
            diskTilesFailed = true
            AppLog.w("[AvifTile] 单帧磁盘切片失败：${t.message}")
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        latestRequest.set(null)
        // 释放共享槽上的 EGL + MediaCodec 资源（严禁 shutdown 共享 TileExecutorPool 槽线程）
        runCatching {
            val f = worker.submit {
                releaseReusableMediaCodec()
                rawCellCache.evictAll()
            }
            runCatching { f.get(400, java.util.concurrent.TimeUnit.MILLISECONDS) }
        }
        outputTileCache.evictAll()
        runCatching { fileChannel?.close() }
        runCatching { pfd?.close() }
        singleFrameSpec?.tileDir?.let { dir ->
            runCatching { dir.deleteRecursively() }
        }
        AppLog.i("[AvifTile] closed mode=$mode src=${displayWidth}x${displayHeight}")
    }

    companion object {
        const val TILE_SIZE_PX = TiledRegionDecoder.TILE_SIZE_PX
        const val MAX_CACHE_BYTES = TiledRegionDecoder.MAX_CACHE_BYTES
        private const val CODEC_INPUT_TIMEOUT_US = 2_000_000L
        private const val CODEC_OUTPUT_TIMEOUT_MS = 3_000L

        /**
         * 流式探测并打开 ISO BMFF `grid` AVIF 区域切块解码器（只读头部 `meta` 盒，零全文件进堆）。
         * 非 `grid`、动图（`avis`）或分辨率未超过切块门槛（≤24MP 且单边 ≤6000）时返回 null。
         */
        fun tryOpenGrid(context: Context, uri: Uri): AvifTiledRegionDecoder? {
            var pfd: ParcelFileDescriptor? = null
            var ch: FileChannel? = null
            try {
                pfd = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                    ParcelFileDescriptor.open(File(uri.path!!), ParcelFileDescriptor.MODE_READ_ONLY)
                } else {
                    context.contentResolver.openFileDescriptor(uri, "r")
                } ?: return null
                ch = FileInputStream(pfd.fileDescriptor).channel
                val fileSize = ch.size()
                if (fileSize < 32L) return null

                val parsed = parseGridMetaFromChannel(ch, fileSize) ?: return null
                val swaps = parsed.orientation in 5..8
                val dispW = if (swaps) parsed.grid.outputHeight else parsed.grid.outputWidth
                val dispH = if (swaps) parsed.grid.outputWidth else parsed.grid.outputHeight
                if (!TiledRegionDecoder.needsTiling(dispW, dispH)) {
                    if (AppLog.verbose) {
                        val mp = dispW.toDouble() * dispH.toDouble() / 1_000_000.0
                        AppLog.d("[AvifTile] skip mode=grid src=${dispW}x${dispH} (${"%.1f".format(mp)}MP) reason=below_threshold")
                    }
                    return null
                }

                val mp = dispW.toDouble() * dispH.toDouble() / 1_000_000.0
                val preferMc = isMediaCodecEligible(parsed.grid, parsed.av1Config)
                AppLog.i(
                    "[AvifTile] attach mode=grid rows=${parsed.grid.rows} cols=${parsed.grid.cols} " +
                        "tile=${parsed.grid.tileWidth}x${parsed.grid.tileHeight} " +
                        "src=${dispW}x${dispH} (${"%.1f".format(mp)}MP) orient=${parsed.orientation} " +
                        "decoder=${if (preferMc) "MediaCodec" else "libavif"}"
                )
                val ownedPfd = pfd
                val ownedCh = ch
                pfd = null
                ch = null
                return AvifTiledRegionDecoder(
                    mode = Mode.GRID,
                    grid = parsed.grid,
                    pfd = ownedPfd,
                    fileChannel = ownedCh,
                    singleFrameSpec = null,
                    av1Config = parsed.av1Config,
                    exifOrientation = parsed.orientation,
                    displayWidth = dispW,
                    displayHeight = dispH
                )
            } catch (t: Throwable) {
                AppLog.w("[AvifTile] tryOpenGrid 跳过：${t.message}")
                return null
            } finally {
                runCatching { ch?.close() }
                runCatching { pfd?.close() }
            }
        }

        /**
         * 非 `grid` 单帧超大 AVIF（>24MP 或单边 >6000px）的惰性磁盘瓦片切块解码器。
         */
        fun tryOpenSingleFrame(
            context: Context,
            uri: Uri,
            displayWidth: Int,
            displayHeight: Int,
            av1Config: AvifProbe.Av1Config?
        ): AvifTiledRegionDecoder? {
            if (!TiledRegionDecoder.needsTiling(displayWidth, displayHeight)) {
                val mp = displayWidth.toDouble() * displayHeight.toDouble() / 1_000_000.0
                AppLog.i("[AvifTile] skip mode=single_frame src=${displayWidth}x${displayHeight} (${"%.1f".format(mp)}MP) reason=below_threshold")
                return null
            }
            val hash = "${uri.toString().hashCode()}_${SystemClock.elapsedRealtimeNanos()}"
            val tileDir = File(context.cacheDir, "avif_tiles/$hash")
            val mp = displayWidth.toDouble() * displayHeight.toDouble() / 1_000_000.0
            AppLog.i(
                "[AvifTile] attach mode=single_frame_disk src=${displayWidth}x${displayHeight} " +
                    "(${"%.1f".format(mp)}MP) alpha=${av1Config?.hasAlpha == true}"
            )
            return AvifTiledRegionDecoder(
                mode = Mode.SINGLE_FRAME_DISK,
                grid = null,
                pfd = null,
                fileChannel = null,
                singleFrameSpec = SingleFrameSpec(
                    appContext = context.applicationContext,
                    uri = uri,
                    srcWidth = displayWidth,
                    srcHeight = displayHeight,
                    hasAlpha = av1Config?.hasAlpha == true,
                    tileDir = tileDir
                ),
                av1Config = av1Config,
                exifOrientation = ExifInterface.ORIENTATION_NORMAL,
                displayWidth = displayWidth,
                displayHeight = displayHeight
            )
        }

        private fun isMediaCodecEligible(grid: GridSpec, av1: AvifProbe.Av1Config?): Boolean {
            if (grid.hasAlpha) return false
            if (grid.tileWidth < DirectStillDecoder.MIN_EDGE || grid.tileHeight < DirectStillDecoder.MIN_EDGE) return false
            if (av1 != null && (av1.bitDepth > 8 || av1.chroma != "4:2:0" || av1.profile != 0)) return false
            return findPreferredAv1Decoder(grid.tileWidth, grid.tileHeight) != null
        }

        private fun findPreferredAv1Decoder(w: Int, h: Int): String? = runCatching {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            var hw: String? = null
            var sw: String? = null
            for (info in list.codecInfos) {
                if (info.isEncoder) continue
                if (!info.supportedTypes.any { it.equals("video/av01", ignoreCase = true) }) continue
                val caps = runCatching { info.getCapabilitiesForType("video/av01") }.getOrNull() ?: continue
                val vcaps = caps.videoCapabilities ?: continue
                if (!runCatching { vcaps.isSizeSupported(w, h) }.getOrDefault(false)) continue
                if (info.isHardwareAccelerated) {
                    if (hw == null) hw = info.name
                } else {
                    if (sw == null) sw = info.name
                }
            }
            hw ?: sw
        }.getOrNull()

        // ------------------------------------------------------------------ 流式 ISO BMFF 解析

        private data class ParsedGridMeta(
            val grid: GridSpec,
            val av1Config: AvifProbe.Av1Config?,
            val orientation: Int
        )

        private data class BoxRange(val type: String, val payload: Int, val end: Int)

        private fun parseGridMetaFromChannel(ch: FileChannel, fileSize: Long): ParsedGridMeta? {
            var pos = 0L
            var isAvif = false
            var isAnimated = false
            var metaPayloadOffset = -1L
            var metaPayloadSize = 0
            val hdr = ByteBuffer.allocate(16)

            while (pos + 8L <= fileSize) {
                hdr.clear()
                hdr.limit(8)
                if (!readFullyAt(ch, hdr, pos)) break
                val size32 = (hdr.getInt(0).toLong() and 0xFFFFFFFFL)
                val type = String(hdr.array(), 4, 4, Charsets.US_ASCII)
                var boxSize = size32
                var headerLen = 8L
                if (size32 == 1L) {
                    if (pos + 16L > fileSize) break
                    hdr.clear()
                    hdr.limit(8)
                    if (!readFullyAt(ch, hdr, pos + 8L)) break
                    boxSize = hdr.getLong(0)
                    headerLen = 16L
                } else if (size32 == 0L) {
                    boxSize = fileSize - pos
                }
                if (boxSize < headerLen || pos + boxSize > fileSize) break

                when (type) {
                    "ftyp" -> {
                        val ftypLen = min(boxSize - headerLen, 256L).toInt()
                        if (ftypLen >= 8) {
                            val b = ByteArray(ftypLen)
                            if (readFullyAt(ch, ByteBuffer.wrap(b), pos + headerLen)) {
                                var p = 0
                                while (p + 4 <= b.size) {
                                    if (p != 4) { // 跳过 minor_version
                                        val brand = String(b, p, 4, Charsets.US_ASCII).lowercase()
                                        if (brand == "avif") isAvif = true
                                        if (brand == "avis" || brand == "msf1") isAnimated = true
                                    }
                                    p += 4
                                }
                            }
                        }
                    }
                    "moov" -> isAnimated = true
                    "meta" -> {
                        val payloadLen = boxSize - headerLen
                        // meta 盒通常只有几 KB 到几百 KB，设 8 MB 安全上限
                        if (payloadLen in 12L..(8L * 1024 * 1024)) {
                            metaPayloadOffset = pos + headerLen
                            metaPayloadSize = payloadLen.toInt()
                        }
                    }
                }
                pos += boxSize
            }

            if (!isAvif || isAnimated || metaPayloadOffset < 0L || metaPayloadSize < 12) return null

            val metaBytes = ByteArray(metaPayloadSize)
            if (!readFullyAt(ch, ByteBuffer.wrap(metaBytes), metaPayloadOffset)) return null

            // meta 是 FullBox，前 4 字节为 version+flags
            val kids = parseBoxes(metaBytes, 4, metaBytes.size)
            val pitm = kids.firstOrNull { it.type == "pitm" } ?: return null
            val primaryId = if (u8(metaBytes, pitm.payload) == 0) {
                u16(metaBytes, pitm.payload + 4)
            } else {
                u32(metaBytes, pitm.payload + 4)
            }

            val types = parseItemTypes(metaBytes, kids)
            if (types[primaryId] != "grid") return null

            val idatBox = kids.firstOrNull { it.type == "idat" }
            val idatFileOffset = if (idatBox != null) metaPayloadOffset + idatBox.payload else -1L
            val ilocMap = parseIloc(metaBytes, kids, idatFileOffset)
            val props = parseProperties(metaBytes, kids)
            val assoc = parseAssociations(metaBytes, kids)
            val refs = parseIref(metaBytes, kids)

            // 读取主 grid item 的 ImageGrid 载荷（8 或 12 字节）
            val gridExtents = ilocMap[primaryId] ?: return null
            val gridData = readExtents(ch, gridExtents) ?: return null
            if (gridData.size < 8) return null
            val flags = u8(gridData, 1)
            val rows = u8(gridData, 2) + 1
            val cols = u8(gridData, 3) + 1
            val (outW, outH) = if ((flags and 1) == 0) {
                u16(gridData, 4) to u16(gridData, 6)
            } else {
                if (gridData.size < 12) return null
                u32(gridData, 4) to u32(gridData, 8)
            }
            if (rows <= 0 || cols <= 0 || outW <= 0 || outH <= 0) return null

            val dimgIds = refs.dimg[primaryId].orEmpty()
            if (dimgIds.size != rows * cols) return null

            // 检查 Alpha 辅助图（支持整张 alpha grid 或逐块 auxl）
            val alphaCandidateForPrimary = refs.auxlByTarget[primaryId].orEmpty().firstOrNull { aid ->
                isAlphaAuxItem(metaBytes, props, assoc[aid].orEmpty())
            }
            val alphaGridTileIds: List<Int>? = if (alphaCandidateForPrimary != null && types[alphaCandidateForPrimary] == "grid") {
                refs.dimg[alphaCandidateForPrimary]?.takeIf { it.size == rows * cols }
            } else null

            val tiles = ArrayList<TileItemSpec>(dimgIds.size)
            var commonTileW = 0
            var commonTileH = 0
            var anyAlpha = false
            var maxTileBytes = 0
            var sampleAv1c: ByteArray? = null

            for (idx in dimgIds.indices) {
                val tid = dimgIds[idx]
                if (types[tid] != "av01") return null
                val extents = ilocMap[tid] ?: return null
                if (extents.isEmpty()) return null

                var tw = 0
                var th = 0
                var av1c: ByteArray? = null
                var pixi: ByteArray? = null
                var colr: ByteArray? = null
                for (pIdx in assoc[tid].orEmpty()) {
                    val b = props.getOrNull(pIdx - 1) ?: continue
                    when (b.type) {
                        "ispe" -> if (tw == 0 && b.payload + 12 <= b.end) {
                            tw = u32(metaBytes, b.payload + 4)
                            th = u32(metaBytes, b.payload + 8)
                        }
                        "av1C" -> if (av1c == null) av1c = metaBytes.copyOfRange(b.payload, b.end)
                        "pixi" -> if (pixi == null) pixi = metaBytes.copyOfRange(b.payload, b.end)
                        "colr" -> if (colr == null) colr = metaBytes.copyOfRange(b.payload, b.end)
                    }
                }
                if (tw <= 0 || th <= 0) return null
                if (commonTileW == 0) {
                    commonTileW = tw
                    commonTileH = th
                } else if (tw != commonTileW || th != commonTileH) {
                    return null
                }
                if (sampleAv1c == null && av1c != null) sampleAv1c = av1c

                // 同格 Alpha 辅助块（优先 alpha grid 对应格，其次单格 auxl）
                val alphaTileId = alphaGridTileIds?.getOrNull(idx)
                    ?: refs.auxlByTarget[tid].orEmpty().firstOrNull { aid ->
                        isAlphaAuxItem(metaBytes, props, assoc[aid].orEmpty())
                    }
                var alphaExtents: List<LongExtent>? = null
                var alphaAv1c: ByteArray? = null
                var alphaPixi: ByteArray? = null
                if (alphaTileId != null && types[alphaTileId] == "av01") {
                    alphaExtents = ilocMap[alphaTileId]?.takeIf { it.isNotEmpty() }
                    if (alphaExtents != null) {
                        anyAlpha = true
                        for (pIdx in assoc[alphaTileId].orEmpty()) {
                            val b = props.getOrNull(pIdx - 1) ?: continue
                            when (b.type) {
                                "av1C" -> if (alphaAv1c == null) alphaAv1c = metaBytes.copyOfRange(b.payload, b.end)
                                "pixi" -> if (alphaPixi == null) alphaPixi = metaBytes.copyOfRange(b.payload, b.end)
                            }
                        }
                    }
                }

                val spec = TileItemSpec(
                    id = tid,
                    width = tw,
                    height = th,
                    extents = extents,
                    av1c = av1c,
                    pixi = pixi,
                    colr = colr,
                    alphaExtents = alphaExtents,
                    alphaAv1c = alphaAv1c,
                    alphaPixi = alphaPixi
                )
                if (spec.totalBytes > maxTileBytes) maxTileBytes = spec.totalBytes
                tiles.add(spec)
            }

            // 检查内嵌 thmb 缩略图
            val thumbItem = refs.thmbByTarget[primaryId].orEmpty().firstOrNull { types[it] == "av01" }?.let { tid ->
                val extents = ilocMap[tid]?.takeIf { it.isNotEmpty() } ?: return@let null
                var tw = 0
                var th = 0
                var av1c: ByteArray? = null
                var pixi: ByteArray? = null
                var colr: ByteArray? = null
                for (pIdx in assoc[tid].orEmpty()) {
                    val b = props.getOrNull(pIdx - 1) ?: continue
                    when (b.type) {
                        "ispe" -> if (tw == 0 && b.payload + 12 <= b.end) {
                            tw = u32(metaBytes, b.payload + 4)
                            th = u32(metaBytes, b.payload + 8)
                        }
                        "av1C" -> if (av1c == null) av1c = metaBytes.copyOfRange(b.payload, b.end)
                        "pixi" -> if (pixi == null) pixi = metaBytes.copyOfRange(b.payload, b.end)
                        "colr" -> if (colr == null) colr = metaBytes.copyOfRange(b.payload, b.end)
                    }
                }
                if (tw > 0 && th > 0) TileItemSpec(tid, tw, th, extents, av1c, pixi, colr) else null
            }

            // 按 ipma 顺序合成主图上的 irot / imir 变换为统一 EXIF 1..8 方向
            val orientation = resolveOrientation(metaBytes, props, assoc[primaryId].orEmpty())
            val av1Cfg = sampleAv1c?.let { AvifProbe.av1ConfigFromRecord(it, anyAlpha) }

            return ParsedGridMeta(
                grid = GridSpec(
                    rows = rows,
                    cols = cols,
                    tileWidth = commonTileW,
                    tileHeight = commonTileH,
                    outputWidth = outW,
                    outputHeight = outH,
                    tiles = tiles,
                    thumbnail = thumbItem,
                    hasAlpha = anyAlpha,
                    maxTileBytes = maxTileBytes
                ),
                av1Config = av1Cfg,
                orientation = orientation
            )
        }

        private fun isAlphaAuxItem(bytes: ByteArray, props: List<BoxRange>, indices: List<Int>): Boolean {
            for (idx in indices) {
                val b = props.getOrNull(idx - 1) ?: continue
                if (b.type == "auxC" && b.payload + 4 < b.end) {
                    val urn = String(bytes, b.payload + 4, b.end - (b.payload + 4), Charsets.US_ASCII)
                    if (urn.contains("alpha", ignoreCase = true)) return true
                }
            }
            return false
        }

        /**
         * 将主图 ipma 关联的 `irot`（逆时针角度）与 `imir`（0=上下翻转，1=左右翻转）
         * 用 2×2 整数矩阵按声明顺序复合，精确映射为标准 EXIF 1..8 方向枚举。
         */
        private fun resolveOrientation(bytes: ByteArray, props: List<BoxRange>, indices: List<Int>): Int {
            // 初始为单位矩阵 [a b; c d] 表示 (dx, dy) = (a*rx + b*ry, c*rx + d*ry)
            var a = 1; var b = 0
            var c = 0; var d = 1
            for (idx in indices) {
                val box = props.getOrNull(idx - 1) ?: continue
                when (box.type) {
                    "irot" -> if (box.payload < box.end) {
                        // ISO/IEC 23008-12 §6.5.10：angle = (val & 3) * 90° 逆时针（CCW）
                        val ccw = u8(bytes, box.payload) and 0x03
                        // 图像坐标系 y 向下：90° CCW 等价于 (x, y) -> (y, -x)
                        val (m00, m01, m10, m11) = when (ccw) {
                            1 -> intArrayOf(0, 1, -1, 0)   // 90° CCW = 270° CW
                            2 -> intArrayOf(-1, 0, 0, -1)  // 180°
                            3 -> intArrayOf(0, -1, 1, 0)   // 270° CCW = 90° CW
                            else -> intArrayOf(1, 0, 0, 1)
                        }
                        val na = m00 * a + m01 * c
                        val nb = m00 * b + m01 * d
                        val nc = m10 * a + m11 * c
                        val nd = m10 * b + m11 * d
                        a = na; b = nb; c = nc; d = nd
                    }
                    "imir" -> if (box.payload < box.end) {
                        // ISO/IEC 23008-12 §6.5.12：axis=0 水平轴镜像（上下翻转）；axis=1 垂直轴镜像（左右翻转）
                        val axis = u8(bytes, box.payload) and 0x01
                        if (axis == 0) {
                            c = -c; d = -d
                        } else {
                            a = -a; b = -b
                        }
                    }
                }
            }
            return when {
                a == 1 && b == 0 && c == 0 && d == 1 -> ExifInterface.ORIENTATION_NORMAL
                a == -1 && b == 0 && c == 0 && d == 1 -> ExifInterface.ORIENTATION_FLIP_HORIZONTAL
                a == -1 && b == 0 && c == 0 && d == -1 -> ExifInterface.ORIENTATION_ROTATE_180
                a == 1 && b == 0 && c == 0 && d == -1 -> ExifInterface.ORIENTATION_FLIP_VERTICAL
                a == 0 && b == 1 && c == 1 && d == 0 -> ExifInterface.ORIENTATION_TRANSPOSE
                a == 0 && b == -1 && c == 1 && d == 0 -> ExifInterface.ORIENTATION_ROTATE_90
                a == 0 && b == -1 && c == -1 && d == 0 -> ExifInterface.ORIENTATION_TRANSVERSE
                a == 0 && b == 1 && c == -1 && d == 0 -> ExifInterface.ORIENTATION_ROTATE_270
                else -> ExifInterface.ORIENTATION_NORMAL
            }
        }

        private data class IrefMap(
            val dimg: Map<Int, List<Int>>,
            val auxlByTarget: Map<Int, List<Int>>,
            val thmbByTarget: Map<Int, List<Int>>
        )

        private fun parseIref(bytes: ByteArray, kids: List<BoxRange>): IrefMap {
            val iref = kids.firstOrNull { it.type == "iref" }
                ?: return IrefMap(emptyMap(), emptyMap(), emptyMap())
            val v = u8(bytes, iref.payload)
            val dimg = HashMap<Int, MutableList<Int>>()
            val auxl = HashMap<Int, MutableList<Int>>()
            val thmb = HashMap<Int, MutableList<Int>>()
            for (ref in parseBoxes(bytes, iref.payload + 4, iref.end)) {
                var p = ref.payload
                val from = if (v == 0) {
                    if (p + 2 > ref.end) continue
                    u16(bytes, p).also { p += 2 }
                } else {
                    if (p + 4 > ref.end) continue
                    u32(bytes, p).also { p += 4 }
                }
                if (p + 2 > ref.end) continue
                val n = u16(bytes, p)
                p += 2
                repeat(n) {
                    val to = if (v == 0) {
                        if (p + 2 > ref.end) return@repeat
                        u16(bytes, p).also { p += 2 }
                    } else {
                        if (p + 4 > ref.end) return@repeat
                        u32(bytes, p).also { p += 4 }
                    }
                    when (ref.type) {
                        "dimg" -> dimg.getOrPut(from) { ArrayList() }.add(to)
                        "auxl" -> auxl.getOrPut(to) { ArrayList() }.add(from)
                        "thmb" -> thmb.getOrPut(to) { ArrayList() }.add(from)
                    }
                }
            }
            return IrefMap(dimg, auxl, thmb)
        }

        private fun parseBoxes(bytes: ByteArray, from: Int, to: Int): List<BoxRange> {
            val out = ArrayList<BoxRange>(16)
            var p = from
            while (p + 8 <= to) {
                var size = u32(bytes, p).toLong() and 0xFFFFFFFFL
                val type = String(bytes, p + 4, 4, Charsets.US_ASCII)
                var header = 8
                if (size == 1L) {
                    if (p + 16 > to) break
                    size = u64(bytes, p + 8)
                    header = 16
                } else if (size == 0L) {
                    size = (to - p).toLong()
                }
                if (size < header || p + size > to) break
                out.add(BoxRange(type, p + header, (p + size).toInt()))
                p = (p + size).toInt()
            }
            return out
        }

        private fun parseItemTypes(bytes: ByteArray, kids: List<BoxRange>): Map<Int, String> {
            val iinf = kids.firstOrNull { it.type == "iinf" } ?: return emptyMap()
            val v = u8(bytes, iinf.payload)
            var p = iinf.payload + 4
            val rawCount = if (v == 0) u16(bytes, p) else u32(bytes, p)
            p += if (v == 0) 2 else 4
            val count = AvifItemExtractor.clampBoxCount(rawCount, iinf.end - p, 8)
            val out = HashMap<Int, String>(count)
            for (infe in parseBoxes(bytes, p, iinf.end)) {
                if (infe.type != "infe") continue
                val iv = u8(bytes, infe.payload)
                if (iv == 2 && infe.payload + 12 <= infe.end) {
                    val id = u16(bytes, infe.payload + 4)
                    out[id] = String(bytes, infe.payload + 8, 4, Charsets.US_ASCII)
                } else if (iv >= 3 && infe.payload + 14 <= infe.end) {
                    val id = u32(bytes, infe.payload + 4)
                    out[id] = String(bytes, infe.payload + 10, 4, Charsets.US_ASCII)
                }
            }
            return out
        }

        private fun parseIloc(bytes: ByteArray, kids: List<BoxRange>, idatFileOffset: Long): Map<Int, List<LongExtent>> {
            val iloc = kids.firstOrNull { it.type == "iloc" } ?: return emptyMap()
            val v = u8(bytes, iloc.payload)
            val offsetSize = (u8(bytes, iloc.payload + 4) shr 4) and 0x0F
            val lengthSize = u8(bytes, iloc.payload + 4) and 0x0F
            val baseSize = (u8(bytes, iloc.payload + 5) shr 4) and 0x0F
            val indexSize = if (v in 1..2) u8(bytes, iloc.payload + 5) and 0x0F else 0
            var p = iloc.payload + 6
            val rawCount = if (v < 2) u16(bytes, p) else u32(bytes, p)
            p += if (v < 2) 2 else 4
            val count = AvifItemExtractor.clampBoxCount(rawCount, iloc.end - p, 8)
            val out = HashMap<Int, List<LongExtent>>(count)
            for (idx in 0 until count) {
                if (p + 2 > iloc.end) return out
                val id = if (v < 2) u16(bytes, p).also { p += 2 } else u32(bytes, p).also { p += 4 }
                var method = 0
                if (v in 1..2) {
                    method = u16(bytes, p) and 0x0F
                    p += 2
                }
                p += 2 // data_reference_index
                val base = readN(bytes, p, baseSize).also { p = it.second }.first
                val rawExtCount = u16(bytes, p)
                p += 2
                val extCount = AvifItemExtractor.clampBoxCount(rawExtCount, iloc.end - p, maxOf(1, offsetSize + lengthSize), 1024)
                val list = ArrayList<LongExtent>(extCount)
                for (ei in 0 until extCount) {
                    if (p >= iloc.end) break
                    if (v in 1..2 && indexSize > 0) p = readN(bytes, p, indexSize).second
                    val off = readN(bytes, p, offsetSize).also { p = it.second }.first
                    val len = readN(bytes, p, lengthSize).also { p = it.second }.first
                    val absOff = when (method) {
                        0 -> base + off
                        1 -> if (idatFileOffset >= 0L) idatFileOffset + base + off else -1L
                        else -> -1L
                    }
                    if (absOff >= 0L && len in 1L..Int.MAX_VALUE.toLong()) {
                        list.add(LongExtent(absOff, len.toInt()))
                    }
                }
                out[id] = list
            }
            return out
        }

        private fun parseProperties(bytes: ByteArray, kids: List<BoxRange>): List<BoxRange> {
            val iprp = kids.firstOrNull { it.type == "iprp" } ?: return emptyList()
            val out = ArrayList<BoxRange>(16)
            for (child in parseBoxes(bytes, iprp.payload, iprp.end)) {
                if (child.type == "ipco") out.addAll(parseBoxes(bytes, child.payload, child.end))
            }
            return out
        }

        private fun parseAssociations(bytes: ByteArray, kids: List<BoxRange>): Map<Int, List<Int>> {
            val iprp = kids.firstOrNull { it.type == "iprp" } ?: return emptyMap()
            val ipma = parseBoxes(bytes, iprp.payload, iprp.end).firstOrNull { it.type == "ipma" }
                ?: return emptyMap()
            val v = u8(bytes, ipma.payload)
            val flags = (u8(bytes, ipma.payload + 1) shl 16) or
                (u8(bytes, ipma.payload + 2) shl 8) or
                u8(bytes, ipma.payload + 3)
            val wide = (flags and 1) == 1
            var p = ipma.payload + 4
            val rawCount = u32(bytes, p)
            p += 4
            val count = AvifItemExtractor.clampBoxCount(rawCount, ipma.end - p, 3)
            val out = HashMap<Int, List<Int>>(count)
            for (idx in 0 until count) {
                if (p >= ipma.end) return out
                val id = if (v < 1) u16(bytes, p).also { p += 2 } else u32(bytes, p).also { p += 4 }
                if (p >= ipma.end) return out
                val n = AvifItemExtractor.clampBoxCount(u8(bytes, p), ipma.end - (p + 1), if (wide) 2 else 1, 1024)
                p++
                val list = ArrayList<Int>(n)
                repeat(n) {
                    if (wide) {
                        if (p + 2 > ipma.end) return out
                        list.add(u16(bytes, p) and 0x7FFF)
                        p += 2
                    } else {
                        if (p + 1 > ipma.end) return out
                        list.add(u8(bytes, p) and 0x7F)
                        p++
                    }
                }
                out[id] = list
            }
            return out
        }

        /** 线程安全的按偏移定位读取（FileChannel.read(dst, position) 不改动共享游标） */
        private fun readExtents(ch: FileChannel, extents: List<LongExtent>): ByteArray? {
            val total = extents.sumOf { it.length }
            if (total <= 0) return null
            val out = ByteArray(total)
            var pos = 0
            for (e in extents) {
                val slice = ByteBuffer.wrap(out, pos, e.length)
                if (!readFullyAt(ch, slice, e.offset)) return null
                pos += e.length
            }
            return out
        }

        private fun readFullyAt(ch: FileChannel, dst: ByteBuffer, fileOffset: Long): Boolean {
            var off = fileOffset
            while (dst.hasRemaining()) {
                val n = ch.read(dst, off)
                if (n <= 0) return false
                off += n
            }
            return true
        }

        // ------------------------------------------------------------------ 最小合法单图 AVIF 封装器

        /**
         * 将单个 `av01` 子块（可选带同格 Alpha `av01`）零重编码封装为 100% 合法的 ISO/IEC 23008-12 单图 AVIF，
         * 供 `avif-coder`（libavif + dav1d）直接解出单块像素（仅 ~200B 容器头开销）。
         */
        internal fun buildSingleTileAvif(
            width: Int,
            height: Int,
            colorPayload: ByteArray,
            av1c: ByteArray,
            pixi: ByteArray? = null,
            colr: ByteArray? = null,
            alphaPayload: ByteArray? = null,
            alphaAv1c: ByteArray? = null,
            alphaPixi: ByteArray? = null
        ): ByteArray {
            val hasAlpha = alphaPayload != null && alphaPayload.isNotEmpty()
            val ftyp = box("ftyp", buildBytes {
                ascii("avif")
                be32(0)
                ascii("avif")
                ascii("mif1")
                ascii("miaf")
                ascii("MA1B")
            })

            val hdlr = fullBox("hdlr", 0, 0, buildBytes {
                be32(0)
                ascii("pict")
                be32(0); be32(0); be32(0)
                write(0)
            })
            val pitm = fullBox("pitm", 0, 0, buildBytes { be16(1) })
            val infe1 = fullBox("infe", 2, 0, buildBytes {
                be16(1); be16(0); ascii("av01"); write(0)
            })
            val infe2 = if (hasAlpha) {
                fullBox("infe", 2, 0, buildBytes {
                    be16(2); be16(0); ascii("av01"); write(0)
                })
            } else null
            val iinf = fullBox("iinf", 0, 0, buildBytes {
                be16(if (hasAlpha) 2 else 1)
                write(infe1)
                if (infe2 != null) write(infe2)
            })
            val iref = if (hasAlpha) {
                val auxl = box("auxl", buildBytes {
                    be16(2); be16(1); be16(1)
                })
                fullBox("iref", 0, 0, auxl)
            } else null

            // ipco 属性表（1-based）
            val props = ArrayList<ByteArray>(8)
            val ispe = fullBox("ispe", 0, 0, buildBytes { be32(width); be32(height) })
            props.add(ispe) // #1
            props.add(box("av1C", av1c)) // #2
            val colorDepth = AvifProbe.av1ConfigFromRecord(av1c, false)?.bitDepth ?: 8
            val resolvedPixi = pixi ?: byteArrayOf(0, 0, 0, 0, 3, colorDepth.toByte(), colorDepth.toByte(), colorDepth.toByte())
            props.add(box("pixi", resolvedPixi)) // #3
            val colrIdx = if (colr != null) {
                props.add(box("colr", colr))
                props.size
            } else -1

            var auxCIdx = -1
            var alphaAv1cIdx = -1
            var alphaPixiIdx = -1
            if (hasAlpha) {
                val auxC = fullBox("auxC", 0, 0, "urn:mpeg:mpegB:cicp:systems:auxiliary:alpha\u0000".toByteArray(Charsets.US_ASCII))
                props.add(auxC)
                auxCIdx = props.size
                props.add(box("av1C", alphaAv1c ?: av1c))
                alphaAv1cIdx = props.size
                val aPixi = alphaPixi ?: byteArrayOf(0, 0, 0, 0, 1, colorDepth.toByte())
                props.add(box("pixi", aPixi))
                alphaPixiIdx = props.size
            }

            val ipco = box("ipco", buildBytes { props.forEach { write(it) } })
            val ipma = fullBox("ipma", 0, 0, buildBytes {
                be32(if (hasAlpha) 2 else 1)
                // item #1
                val p1 = ArrayList<Int>(4).apply {
                    add(1) // ispe
                    add(2 or 0x80) // av1C (essential)
                    add(3) // pixi
                    if (colrIdx > 0) add(colrIdx)
                }
                be16(1)
                write(p1.size)
                p1.forEach { write(it) }
                if (hasAlpha) {
                    val p2 = intArrayOf(1, alphaAv1cIdx or 0x80, alphaPixiIdx, auxCIdx or 0x80)
                    be16(2)
                    write(p2.size)
                    p2.forEach { write(it) }
                }
            })
            val iprp = box("iprp", buildBytes { write(ipco); write(ipma) })

            fun makeMeta(mdatPayloadOffset: Int): ByteArray {
                val iloc = fullBox("iloc", 0, 0, buildBytes {
                    write(0x44) // offset_size=4, length_size=4
                    write(0x00) // base_offset_size=0
                    be16(if (hasAlpha) 2 else 1)
                    // item #1
                    be16(1); be16(0); be16(1)
                    be32(mdatPayloadOffset)
                    be32(colorPayload.size)
                    if (hasAlpha) {
                        be16(2); be16(0); be16(1)
                        be32(mdatPayloadOffset + colorPayload.size)
                        be32(alphaPayload!!.size)
                    }
                })
                return fullBox("meta", 0, 0, buildBytes {
                    write(hdlr)
                    write(pitm)
                    write(iinf)
                    if (iref != null) write(iref)
                    write(iprp)
                    write(iloc)
                })
            }

            val dummyMeta = makeMeta(0)
            val mdatPayloadOffset = ftyp.size + dummyMeta.size + 8
            val realMeta = makeMeta(mdatPayloadOffset)
            val mdat = box("mdat", buildBytes {
                write(colorPayload)
                if (hasAlpha) write(alphaPayload!!)
            })
            return buildBytes {
                write(ftyp)
                write(realMeta)
                write(mdat)
            }
        }

        private inline fun buildBytes(block: ByteArrayOutputStream.() -> Unit): ByteArray =
            ByteArrayOutputStream(256).apply(block).toByteArray()

        private fun ByteArrayOutputStream.ascii(s: String) = write(s.toByteArray(Charsets.US_ASCII))
        private fun ByteArrayOutputStream.be16(v: Int) {
            write((v ushr 8) and 0xFF)
            write(v and 0xFF)
        }
        private fun ByteArrayOutputStream.be32(v: Int) {
            write((v ushr 24) and 0xFF)
            write((v ushr 16) and 0xFF)
            write((v ushr 8) and 0xFF)
            write(v and 0xFF)
        }
        private fun box(type: String, payload: ByteArray): ByteArray = buildBytes {
            be32(8 + payload.size)
            ascii(type)
            write(payload)
        }
        private fun fullBox(type: String, version: Int, flags: Int, payload: ByteArray): ByteArray = buildBytes {
            be32(12 + payload.size)
            ascii(type)
            write(version and 0xFF)
            write((flags ushr 16) and 0xFF)
            write((flags ushr 8) and 0xFF)
            write(flags and 0xFF)
            write(payload)
        }

        private fun u8(b: ByteArray, o: Int): Int = if (o in b.indices) b[o].toInt() and 0xFF else 0
        private fun u16(b: ByteArray, o: Int): Int = (u8(b, o) shl 8) or u8(b, o + 1)
        private fun u32(b: ByteArray, o: Int): Int =
            (u8(b, o) shl 24) or (u8(b, o + 1) shl 16) or (u8(b, o + 2) shl 8) or u8(b, o + 3)
        private fun u64(b: ByteArray, o: Int): Long =
            ((u32(b, o).toLong() and 0xFFFFFFFFL) shl 32) or (u32(b, o + 4).toLong() and 0xFFFFFFFFL)
        private fun readN(b: ByteArray, o: Int, n: Int): Pair<Long, Int> {
            if (n <= 0) return 0L to o
            var v = 0L
            for (i in 0 until n) v = (v shl 8) or (u8(b, o + i).toLong() and 0xFF)
            return v to (o + n)
        }
    }
}
