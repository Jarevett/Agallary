package com.agallary.decode

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import com.agallary.util.AppLog
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * ISO BMFF (`moov/trak` `pict` / `vide` HEVC 序列) 轻量解析器。
 *
 * 用于 `06-heic-animated.heic` 这类存在帧间预测（`stss=[1]`，除首帧外均为 P/B 帧）的 HEIF 图像序列，
 * 提取分辨率、`hvcC`（NAL 长度前缀 + Annex-B `csd-0`）、`stts` 每帧精确时长以及全部样本偏移。
 */
internal object HeifSequenceExtractor {

    data class Sample(
        val offset: Int,
        val size: Int,
        val durationMs: Int,
        val isSync: Boolean
    )

    data class TrackInfo(
        val width: Int,
        val height: Int,
        val timescale: Long,
        val nalLenSize: Int,
        val csd0: ByteArray,
        val samples: List<Sample>,
        val rotationDegrees: Int = 0
    )

    private class Box(val type: String, val payload: Int, val end: Int)

    fun hasSequenceTrack(bytes: ByteArray): Boolean {
        var p = 0
        while (p + 8 <= bytes.size) {
            val hdr = readBoxHeader(bytes, p, bytes.size) ?: break
            if (hdr.type == "moov") return true
            if (hdr.end <= p) break
            p = hdr.end
        }
        return false
    }

    fun parse(bytes: ByteArray): TrackInfo? {
        val top = boxes(bytes, 0, bytes.size)
        val moov = top.firstOrNull { it.type == "moov" } ?: return null
        val traks = boxes(bytes, moov.payload, moov.end).filter { it.type == "trak" }
        var fallback: TrackInfo? = null
        for (trak in traks) {
            val trakKids = boxes(bytes, trak.payload, trak.end)
            val rotation = trakKids.firstOrNull { it.type == "tkhd" }?.let { parseTkhdRotation(bytes, it) } ?: 0
            val mdia = trakKids.firstOrNull { it.type == "mdia" } ?: continue
            val mdiaKids = boxes(bytes, mdia.payload, mdia.end)
            val hdlr = mdiaKids.firstOrNull { it.type == "hdlr" } ?: continue
            val handler = if (hdlr.payload + 12 <= hdlr.end) ascii(bytes, hdlr.payload + 8, 4) else ""
            if (handler != "pict" && handler != "vide") continue

            val mdhd = mdiaKids.firstOrNull { it.type == "mdhd" } ?: continue
            val timescale = parseTimescale(bytes, mdhd) ?: continue
            val minf = mdiaKids.firstOrNull { it.type == "minf" } ?: continue
            val stbl = boxes(bytes, minf.payload, minf.end).firstOrNull { it.type == "stbl" } ?: continue
            val stblKids = boxes(bytes, stbl.payload, stbl.end)

            val stsd = stblKids.firstOrNull { it.type == "stsd" } ?: continue
            val hvcc = parseHevcStsd(bytes, stsd) ?: continue
            val sampleSizes = stblKids.firstOrNull { it.type == "stsz" }?.let { parseStsz(bytes, it) } ?: continue
            if (sampleSizes.isEmpty()) continue
            val durations = stblKids.firstOrNull { it.type == "stts" }?.let {
                parseStts(bytes, it, timescale, sampleSizes.size)
            } ?: IntArray(sampleSizes.size) { 83 }
            val stsc = stblKids.firstOrNull { it.type == "stsc" }?.let { parseStsc(bytes, it) } ?: continue
            val chunkOffsets = stblKids.firstOrNull { it.type == "stco" }?.let { parseStco(bytes, it) }
                ?: stblKids.firstOrNull { it.type == "co64" }?.let { parseCo64(bytes, it) }
                ?: continue
            val syncSet = stblKids.firstOrNull { it.type == "stss" }?.let { parseStss(bytes, it) }

            val samples = buildSamples(
                bytesSize = bytes.size,
                sampleSizes = sampleSizes,
                durations = durations,
                stsc = stsc,
                chunkOffsets = chunkOffsets,
                syncSet = syncSet
            ) ?: continue

            val info = TrackInfo(
                width = hvcc.width,
                height = hvcc.height,
                timescale = timescale,
                nalLenSize = hvcc.nalLenSize,
                csd0 = hvcc.csd0,
                samples = samples,
                rotationDegrees = rotation
            )
            if (handler == "pict") return info
            if (fallback == null) fallback = info
        }
        return fallback
    }

    private class HevcConfig(
        val width: Int,
        val height: Int,
        val nalLenSize: Int,
        val csd0: ByteArray
    )

    private class StscEntry(val firstChunk: Int, val samplesPerChunk: Int)

    private fun parseTimescale(bytes: ByteArray, mdhd: Box): Long? {
        if (mdhd.payload + 4 > mdhd.end) return null
        val version = bytes[mdhd.payload].toInt() and 0xFF
        val ts = if (version == 0) {
            if (mdhd.payload + 16 > mdhd.end) return null
            u32(bytes, mdhd.payload + 12)
        } else {
            if (mdhd.payload + 24 > mdhd.end) return null
            u32(bytes, mdhd.payload + 20)
        }
        return ts.takeIf { it > 0L }
    }

    private fun parseHevcStsd(bytes: ByteArray, stsd: Box): HevcConfig? {
        if (stsd.end < stsd.payload + 8) return null
        val entryCount = u32(bytes, stsd.payload + 4).coerceAtMost(16L).toInt()
        var p = stsd.payload + 8
        for (i in 0 until entryCount) {
            val entry = readBoxHeader(bytes, p, stsd.end) ?: break
            if (entry.type == "hvc1" || entry.type == "hev1") {
                if (entry.payload <= entry.end - 78) {
                    val w = u16(bytes, entry.payload + 24)
                    val h = u16(bytes, entry.payload + 26)
                    val childBoxes = boxes(bytes, entry.payload + 78, entry.end)
                    val hvccBox = childBoxes.firstOrNull { it.type == "hvcC" }
                    if (w > 0 && h > 0 && hvccBox != null) {
                        val parsed = parseHvcc(bytes, hvccBox.payload, hvccBox.end, allowEmptyCsd = (entry.type == "hev1"))
                        if (parsed != null) {
                            return HevcConfig(w, h, parsed.first, parsed.second)
                        }
                    }
                }
            }
            if (entry.end <= p) break
            p = entry.end
        }
        return null
    }

    private fun parseHvcc(bytes: ByteArray, start: Int, end: Int, allowEmptyCsd: Boolean = false): Pair<Int, ByteArray>? {
        if (start > end - 23) return null
        val nalLenSize = (bytes[start + 21].toInt() and 0x03) + 1
        val numArrays = bytes[start + 22].toInt() and 0xFF
        val out = ByteArrayOutputStream()
        var q = start + 23
        for (a in 0 until numArrays) {
            if (q > end - 3) break
            q++ // array_completeness + nal_unit_type
            val numNalus = u16(bytes, q)
            q += 2
            for (n in 0 until numNalus) {
                if (q > end - 2) return null
                val len = u16(bytes, q)
                q += 2
                if (len <= 0 || len > end - q) return null
                out.write(0x00); out.write(0x00); out.write(0x00); out.write(0x01)
                out.write(bytes, q, len)
                q += len
            }
        }
        val csd0 = out.toByteArray()
        if (csd0.isEmpty() && !allowEmptyCsd) return null
        return nalLenSize to csd0
    }

    private fun parseTkhdRotation(bytes: ByteArray, tkhd: Box): Int {
        if (tkhd.payload >= tkhd.end) return 0
        val ver = bytes[tkhd.payload].toInt() and 0xFF
        val matrixOff = tkhd.payload + if (ver == 1) 52 else 40
        if (matrixOff + 8 > tkhd.end) return 0
        val a = u32(bytes, matrixOff).toInt()
        val b = u32(bytes, matrixOff + 4).toInt()
        return when {
            a == 0 && b > 0 -> 90
            a < 0 && b == 0 -> 180
            a == 0 && b < 0 -> 270
            else -> 0
        }
    }

    private fun parseStsz(bytes: ByteArray, stsz: Box): IntArray? {
        if (stsz.end < stsz.payload + 12) return null
        val sampleSize = u32(bytes, stsz.payload + 4)
        val countL = u32(bytes, stsz.payload + 8)
        if (countL <= 0L || countL > 20_000L) return null
        val count = countL.toInt()
        if (sampleSize > 0L) {
            if (sampleSize > Int.MAX_VALUE.toLong()) return null
            return IntArray(count) { sampleSize.toInt() }
        }
        val dataOff = stsz.payload + 12
        if (stsz.end < dataOff || count > (stsz.end - dataOff) / 4) return null
        return IntArray(count) { i ->
            val sz = u32(bytes, dataOff + i * 4)
            if (sz <= 0L || sz > Int.MAX_VALUE.toLong()) return null
            sz.toInt()
        }
    }

    private fun parseStts(bytes: ByteArray, stts: Box, timescale: Long, expected: Int): IntArray? {
        if (stts.end < stts.payload + 8) return null
        val headerOff = stts.payload + 8
        val entryCountL = u32(bytes, stts.payload + 4)
        if (entryCountL <= 0L || entryCountL > ((stts.end - headerOff) / 8).toLong()) return null
        val entryCount = entryCountL.toInt()
        val out = IntArray(expected) { 83 }
        var idx = 0
        for (i in 0 until entryCount) {
            val base = headerOff + i * 8
            val countL = u32(bytes, base)
            val delta = u32(bytes, base + 4)
            val ms = ((delta * 1000.0) / timescale.toDouble()).roundToInt().coerceIn(16, 10_000)
            val take = countL.coerceAtMost((expected - idx).toLong()).toInt()
            for (k in 0 until take) {
                out[idx++] = ms
            }
            if (idx >= expected) break
        }
        return out
    }

    private fun parseStsc(bytes: ByteArray, stsc: Box): List<StscEntry>? {
        if (stsc.end < stsc.payload + 8) return null
        val headerOff = stsc.payload + 8
        val entryCountL = u32(bytes, stsc.payload + 4)
        if (entryCountL <= 0L || entryCountL > ((stsc.end - headerOff) / 12).toLong()) return null
        val entryCount = entryCountL.toInt()
        return List(entryCount) { i ->
            val base = headerOff + i * 12
            StscEntry(
                firstChunk = u32(bytes, base).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt(),
                samplesPerChunk = u32(bytes, base + 4).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
            )
        }
    }

    private fun parseStco(bytes: ByteArray, stco: Box): LongArray? {
        if (stco.end < stco.payload + 8) return null
        val headerOff = stco.payload + 8
        val countL = u32(bytes, stco.payload + 4)
        if (countL <= 0L || countL > ((stco.end - headerOff) / 4).toLong()) return null
        val count = countL.toInt()
        return LongArray(count) { i -> u32(bytes, headerOff + i * 4) }
    }

    private fun parseCo64(bytes: ByteArray, co64: Box): LongArray? {
        if (co64.end < co64.payload + 8) return null
        val headerOff = co64.payload + 8
        val countL = u32(bytes, co64.payload + 4)
        if (countL <= 0L || countL > ((co64.end - headerOff) / 8).toLong()) return null
        val count = countL.toInt()
        return LongArray(count) { i -> u64(bytes, headerOff + i * 8) }
    }

    private fun parseStss(bytes: ByteArray, stss: Box): Set<Int>? {
        if (stss.end < stss.payload + 8) return null
        val headerOff = stss.payload + 8
        val countL = u32(bytes, stss.payload + 4)
        if (countL <= 0L || countL > ((stss.end - headerOff) / 4).toLong()) return null
        val count = countL.toInt()
        val set = HashSet<Int>(count)
        for (i in 0 until count) {
            val v = u32(bytes, headerOff + i * 4)
            if (v in 1L..Int.MAX_VALUE.toLong()) set.add(v.toInt())
        }
        return set
    }

    private fun buildSamples(
        bytesSize: Int,
        sampleSizes: IntArray,
        durations: IntArray,
        stsc: List<StscEntry>,
        chunkOffsets: LongArray,
        syncSet: Set<Int>?
    ): List<Sample>? {
        val result = ArrayList<Sample>(sampleSizes.size)
        var sampleIdx = 0
        var stscIdx = 0
        val limitL = bytesSize.toLong()
        for (chunkIdx in chunkOffsets.indices) {
            val chunkNum = chunkIdx + 1
            while (stscIdx + 1 < stsc.size && stsc[stscIdx + 1].firstChunk <= chunkNum) {
                stscIdx++
            }
            val perChunk = stsc[stscIdx].samplesPerChunk
            var offset = chunkOffsets[chunkIdx]
            for (s in 0 until perChunk) {
                if (sampleIdx >= sampleSizes.size) break
                val sz = sampleSizes[sampleIdx]
                if (sz <= 0 || offset < 0L || offset > limitL || sz.toLong() > limitL - offset) return null
                val sync = syncSet == null || syncSet.contains(sampleIdx + 1)
                result.add(Sample(offset.toInt(), sz, durations[sampleIdx], sync))
                offset += sz
                sampleIdx++
            }
            if (sampleIdx >= sampleSizes.size) break
        }
        return if (result.size == sampleSizes.size) result else null
    }

    private fun boxes(bytes: ByteArray, start: Int, end: Int): List<Box> {
        val list = ArrayList<Box>()
        var p = start
        while (p + 8 <= end) {
            val box = readBoxHeader(bytes, p, end) ?: break
            list.add(box)
            if (box.end <= p) break
            p = box.end
        }
        return list
    }

    private fun readBoxHeader(bytes: ByteArray, p: Int, limit: Int): Box? {
        if (p < 0 || p > limit - 8) return null
        val size32 = u32(bytes, p)
        val type = ascii(bytes, p + 4, 4)
        val rem = limit.toLong() - p.toLong()
        return when {
            size32 == 0L -> Box(type, p + 8, limit)
            size32 == 1L -> {
                if (p > limit - 16) return null
                val large = u64(bytes, p + 8)
                if (large < 16L) return null
                val end = if (large > rem) limit else (p.toLong() + large).toInt()
                Box(type, p + 16, end)
            }
            size32 < 8L -> null
            else -> {
                val end = if (size32 > rem) limit else (p.toLong() + size32).toInt()
                Box(type, p + 8, end)
            }
        }
    }

    private fun ascii(b: ByteArray, off: Int, len: Int): String =
        if (off < 0 || len < 0 || len > b.size - off) "" else String(b, off, len, Charsets.US_ASCII)

    private fun u16(b: ByteArray, off: Int): Int {
        if (off < 0 || off + 2 > b.size) return 0
        return ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)
    }

    private fun u32(b: ByteArray, off: Int): Long {
        if (off < 0 || off + 4 > b.size) return 0L
        return ((b[off].toLong() and 0xFF) shl 24) or
            ((b[off + 1].toLong() and 0xFF) shl 16) or
            ((b[off + 2].toLong() and 0xFF) shl 8) or
            (b[off + 3].toLong() and 0xFF)
    }

    private fun u64(b: ByteArray, off: Int): Long {
        if (off < 0 || off + 8 > b.size) return 0L
        return (u32(b, off) shl 32) or u32(b, off + 4)
    }
}

/**
 * HEIF/HEIC 多帧图像序列播放器。
 *
 * 主通道：`HeifSequenceExtractor` + `MediaCodec("video/hevc")` + `GlFrameReader`，
 * 支持 `pict` 帧间预测序列按 `stts` 精确帧时长 O(N) 播放，避免 `ImageReader` CheckJNI 崩溃；
 * 兜底通道：`MediaMetadataRetriever(MediaDataSource)` 逐帧抽取。
 */
class HeifFrameDrawable private constructor(
    private val frameWidth: Int,
    private val frameHeight: Int,
    private val knownFrameCount: Int,
    private val durationsMs: IntArray?
) : Drawable(), Animatable, Runnable, AnimatedPlayable {

    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("heif-sequence").apply { start() }
    private val worker = Handler(thread.looper)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply { isAntiAlias = true }
    private val srcRect = Rect()
    private val dstRect = Rect()

    override var forceLoop: Boolean = true
    override var onAnimationEnd: (() -> Unit)? = null

    private var frameIndex = 0
    private var displayedIndex = 0
    private var loopsPlayed = 0
    private var running = false
    @Volatile private var released = false
    private var decodeInFlight = false
    private var showNextImmediately = false
    private var ended = false
    private var pendingEnd = false

    private var displayBitmap: Bitmap? = null
    private var nextBitmap: Bitmap? = null
    private var preloadedFirst: Bitmap? = null

    // 主通道状态（全部仅在 worker 线程访问）
    private var fileBytes: ByteArray? = null
    private var track: HeifSequenceExtractor.TrackInfo? = null
    private var codec: MediaCodec? = null
    private var gl: GlFrameReader? = null
    private var feedIndex = 0
    private var eosQueued = false
    private var ptsCounterUs = 0L

    // 兜底通道状态（仅在 worker 线程访问）
    private var retriever: MediaMetadataRetriever? = null
    private var discoveredRetrieverFrames = 0

    private val endRunnable = Runnable {
        if (!running || released) return@Runnable
        if (forceLoop) {
            pendingEnd = false
            showNextImmediately = true
            requestFrame(frameIndex)
            return@Runnable
        }
        pendingEnd = false
        running = false
        ended = true
        AppLog.i("[Anim] HEIC onAnimationEnd frames=${effectiveFrameCount()} loopsPlayed=$loopsPlayed")
        onAnimationEnd?.invoke()
    }

    private fun effectiveFrameCount(): Int =
        if (track != null) knownFrameCount else discoveredRetrieverFrames

    override fun getIntrinsicWidth(): Int = frameWidth
    override fun getIntrinsicHeight(): Int = frameHeight

    override fun draw(canvas: Canvas) {
        val bmp = displayBitmap ?: return
        val b = bounds
        if (b.isEmpty) return
        val scale = minOf(b.width().toFloat() / bmp.width, b.height().toFloat() / bmp.height)
        val w = (bmp.width * scale).roundToInt().coerceAtLeast(1)
        val h = (bmp.height * scale).roundToInt().coerceAtLeast(1)
        val left = b.left + (b.width() - w) / 2
        val top = b.top + (b.height() - h) / 2
        srcRect.set(0, 0, bmp.width, bmp.height)
        dstRect.set(left, top, left + w, top + h)
        canvas.drawBitmap(bmp, srcRect, dstRect, paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun isRunning(): Boolean = running

    override fun start() {
        if (released) return
        if (running && (displayBitmap != null || decodeInFlight || pendingEnd)) return
        if (ended) {
            ended = false
            loopsPlayed = 0
            frameIndex = 0
            nextBitmap?.let { if (!it.isRecycled) it.recycle() }
            nextBitmap = null
            showNextImmediately = true
            rewindBackend()
        }
        running = true
        AppLog.i("[Anim] HEIC start ${frameWidth}x$frameHeight frames=$knownFrameCount forceLoop=$forceLoop")
        if (displayBitmap == null && nextBitmap == null) {
            val pre = preloadedFirst
            if (pre != null && !pre.isRecycled) {
                preloadedFirst = null
                nextBitmap = pre
                frameIndex = 0
                run()
            } else {
                requestFrame(frameIndex)
            }
        } else if (showNextImmediately) {
            requestFrame(0)
        } else {
            scheduleCurrent()
        }
    }

    override fun stop() {
        running = false
        pendingEnd = false
        main.removeCallbacks(this)
        main.removeCallbacks(endRunnable)
        // 只清除尚未执行的调度；若 worker 正在解同一帧，让其完成并存入 nextBitmap 以防序列错位
        if (track == null) {
            worker.removeCallbacksAndMessages(null)
            decodeInFlight = false
        }
    }

    override fun run() {
        if (!running || released) return
        val ready = nextBitmap
        if (ready != null) {
            val showingIdx = frameIndex
            if (showingIdx < 6) AppLog.i("[Anim] HEIC frame=$showingIdx/${effectiveFrameCount()}")
            val old = displayBitmap
            displayBitmap = ready
            displayedIndex = showingIdx
            nextBitmap = null
            invalidateSelf()
            if (old != null && old !== ready) {
                main.postDelayed({ if (!old.isRecycled) old.recycle() }, 1000)
            }
            advance()
            return
        }
        if (!decodeInFlight) requestFrame(frameIndex)
    }

    private fun frameDurationMs(idx: Int): Int {
        val d = durationsMs?.getOrNull(idx) ?: 100
        return d.coerceIn(16, 10_000)
    }

    private fun scheduleCurrent() {
        if (!running || released) return
        if (nextBitmap == null && !decodeInFlight) {
            requestFrame(frameIndex)
            return
        }
        val duration = frameDurationMs(displayedIndex)
        main.removeCallbacks(this)
        main.postDelayed(this, duration.toLong())
    }

    private fun advance() {
        if (!running || released) return
        val t = track
        if (t != null) {
            frameIndex++
            if (frameIndex >= knownFrameCount) {
                frameIndex = 0
                loopsPlayed++
                if (!forceLoop && loopsPlayed >= 1) {
                    val lastDuration = frameDurationMs(displayedIndex).toLong()
                    pendingEnd = true
                    rewindBackend()
                    main.removeCallbacks(endRunnable)
                    main.postDelayed(endRunnable, lastDuration)
                    return
                }
                rewindBackend()
            }
            requestFrame(frameIndex)
        } else {
            frameIndex++
            requestFrame(frameIndex)
        }
    }

    private fun rewindBackend() {
        if (track == null) return
        worker.post {
            if (released) return@post
            runCatching { codec?.flush() }
            feedIndex = 0
            eosQueued = false
        }
    }

    private fun requestFrame(index: Int) {
        if (decodeInFlight || released) return
        val t = track
        if (t != null && index !in 0 until knownFrameCount) return
        decodeInFlight = true
        worker.post {
            if (released) {
                main.post { decodeInFlight = false }
                return@post
            }
            val bmp = if (t != null) {
                runCatching { decodeNextTrackFrame(t) }.getOrNull()
            } else {
                runCatching { retriever?.getFrameAtIndex(index) }.getOrNull()
            }
            main.post {
                decodeInFlight = false
                if (released) {
                    bmp?.recycle()
                    return@post
                }
                if (bmp == null) {
                    if (t == null && index > 0) {
                        discoveredRetrieverFrames = index
                        frameIndex = 0
                        loopsPlayed++
                        if (!forceLoop && loopsPlayed >= 1) {
                            running = false
                            ended = true
                            AppLog.i("[Anim] HEIC onAnimationEnd frames=$discoveredRetrieverFrames (retriever)")
                            onAnimationEnd?.invoke()
                            return@post
                        }
                        if (running) requestFrame(0)
                        return@post
                    }
                    AppLog.e("[Anim] HEIC frame $index decode failed")
                    running = false
                    ended = true
                    onAnimationEnd?.invoke()
                    return@post
                }
                nextBitmap = bmp
                if (!running) return@post
                if (displayBitmap == null || showNextImmediately) {
                    showNextImmediately = false
                    run()
                } else {
                    scheduleCurrent()
                }
            }
        }
    }

    private fun decodeNextTrackFrame(t: HeifSequenceExtractor.TrackInfo): Bitmap? {
        val mc = codec ?: return null
        val reader = gl ?: return null
        val bytes = fileBytes ?: return null
        val info = MediaCodec.BufferInfo()
        val deadline = SystemClock.elapsedRealtime() + 2_500L
        while (SystemClock.elapsedRealtime() < deadline) {
            if (released) return null
            if (!eosQueued) {
                val inIdx = mc.dequeueInputBuffer(2_000L)
                if (inIdx >= 0) {
                    if (feedIndex < t.samples.size) {
                        val s = t.samples[feedIndex]
                        val annexB = toAnnexB(bytes, s.offset, s.size, t.nalLenSize)
                        val inBuf = mc.getInputBuffer(inIdx) ?: return null
                        inBuf.clear()
                        if (inBuf.capacity() < annexB.size) {
                            throw IllegalStateException("MediaCodec input buffer ${inBuf.capacity()} < ${annexB.size}")
                        }
                        inBuf.put(annexB)
                        ptsCounterUs += 33_333L
                        val flags = if (s.isSync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                        mc.queueInputBuffer(inIdx, 0, annexB.size, ptsCounterUs, flags)
                        feedIndex++
                    } else {
                        mc.queueInputBuffer(inIdx, 0, 0, ptsCounterUs + 1L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        eosQueued = true
                    }
                }
            }

            val outIdx = mc.dequeueOutputBuffer(info, 5_000L)
            if (outIdx >= 0) {
                val render = info.size > 0
                if (render) reader.resetColorFrameReady()
                mc.releaseOutputBuffer(outIdx, render)
                if (render) {
                    if (!reader.awaitNewColorFrame(1_500L)) {
                        throw IllegalStateException("GlFrameReader timeout")
                    }
                    val raw = reader.renderAndRead()
                    return if (t.rotationDegrees != 0) {
                        AvifSoftwareDecoder.applyOrientation(raw, t.rotationDegrees, -1)
                    } else raw
                }
                if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return null
            }
        }
        return null
    }

    override fun release() {
        if (released) return
        released = true
        stop()
        displayBitmap = null
        nextBitmap = null
        preloadedFirst?.let { if (!it.isRecycled) it.recycle() }
        preloadedFirst = null
        worker.post {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            codec = null
            runCatching { gl?.release() }
            gl = null
            runCatching { retriever?.release() }
            retriever = null
            fileBytes = null
            thread.quitSafely()
        }
    }

    private fun initTrackSync(bytes: ByteArray, trackInfo: HeifSequenceExtractor.TrackInfo): Boolean {
        val latch = CountDownLatch(1)
        var ok = false
        worker.post {
            try {
                fileBytes = bytes
                track = trackInfo
                val reader = GlFrameReader(trackInfo.width, trackInfo.height, frameWidth, frameHeight)
                reader.init(withAlpha = false)
                gl = reader

                val mc = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_HEVC)
                val fmt = MediaFormat.createVideoFormat(
                    MediaFormat.MIMETYPE_VIDEO_HEVC, trackInfo.width, trackInfo.height
                ).apply {
                    if (trackInfo.csd0.isNotEmpty()) {
                        setByteBuffer("csd-0", ByteBuffer.wrap(trackInfo.csd0))
                    }
                }
                mc.configure(fmt, reader.surface, null, 0)
                mc.start()
                codec = mc

                val first = decodeNextTrackFrame(trackInfo)
                if (first != null) {
                    preloadedFirst = first
                    ok = true
                }
            } catch (t: Throwable) {
                AppLog.w("[Anim] HEIC MediaCodec 初始化失败，将尝试兜底：${t.message}")
            } finally {
                if (!ok) {
                    runCatching { codec?.stop() }
                    runCatching { codec?.release() }
                    codec = null
                    runCatching { gl?.release() }
                    gl = null
                }
                latch.countDown()
            }
        }
        runCatching { latch.await(5, TimeUnit.SECONDS) }
        return ok
    }

    companion object {
        fun open(bytes: ByteArray, budgetBytes: Long): AnimatedDecoders.Result? {
            // 通道 1：ISO BMFF pict/vide + MediaCodec(video/hevc) + GlFrameReader
            val track = runCatching { HeifSequenceExtractor.parse(bytes) }.getOrNull()
            if (track != null && track.samples.size > 1 && track.width > 0 && track.height > 0) {
                val swapped = track.rotationDegrees % 180 != 0
                val fullW = if (swapped) track.height else track.width
                val fullH = if (swapped) track.width else track.height
                var targetW = fullW
                var targetH = fullH
                val twoFrames = fullW.toLong() * fullH * 4 * 2
                if (twoFrames > budgetBytes) {
                    val scale = sqrt(budgetBytes.toDouble() / (fullW.toDouble() * fullH * 4 * 2))
                    targetW = (fullW * scale).roundToInt().coerceIn(1, fullW)
                    targetH = (fullH * scale).roundToInt().coerceIn(1, fullH)
                }
                val durations = IntArray(track.samples.size) { track.samples[it].durationMs }
                val drawable = HeifFrameDrawable(targetW, targetH, track.samples.size, durations)
                if (drawable.initTrackSync(bytes, track)) {
                    AppLog.i(
                        "[Anim] HEIC pict open ${fullW}x${fullH} frames=${track.samples.size} " +
                            "durMs=${durations.firstOrNull()} decode=${targetW}x$targetH rot=${track.rotationDegrees}"
                    )
                    return AnimatedDecoders.Result(
                        drawable = drawable,
                        animated = true,
                        width = fullW,
                        height = fullH,
                        frames = track.samples.size
                    )
                }
                AppLog.w("[Anim] HEIC pict MediaCodec 不可用，切换 MediaMetadataRetriever 兜底")
                drawable.release()
            } else {
                AppLog.i("[Anim] HEIC HeifSequenceExtractor 未解析出多帧轨迹（frames=${track?.samples?.size ?: 0}），尝试 MediaMetadataRetriever")
            }

            // 通道 2：MediaMetadataRetriever(MediaDataSource) 兜底
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(object : MediaDataSource() {
                    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                        if (position >= bytes.size) return -1
                        val avail = minOf(size, (bytes.size - position).toInt())
                        System.arraycopy(bytes, position.toInt(), buffer, offset, avail)
                        return avail
                    }
                    override fun getSize(): Long = bytes.size.toLong()
                    override fun close() {}
                })
                val first = runCatching { retriever.getFrameAtIndex(0) }.getOrNull()
                val second = runCatching { retriever.getFrameAtIndex(1) }.getOrNull()
                second?.recycle()
                if (first == null || second == null) {
                    first?.recycle()
                    runCatching { retriever.release() }
                    return null
                }
                val w = first.width
                val h = first.height
                if (w <= 0 || h <= 0 || w.toLong() * h * 4 > budgetBytes) {
                    first.recycle()
                    runCatching { retriever.release() }
                    return null
                }
                val drawable = HeifFrameDrawable(w, h, 0, null).apply {
                    this.retriever = retriever
                    this.preloadedFirst = first
                }
                AppLog.i("[Anim] HEIC open ${w}x$h via=MediaMetadataRetriever")
                return AnimatedDecoders.Result(
                    drawable = drawable,
                    animated = true,
                    width = w,
                    height = h,
                    frames = 0
                )
            } catch (t: Throwable) {
                AppLog.w("[Anim] HEIC 序列兜底失败：${t.message}")
                runCatching { retriever.release() }
                return null
            }
        }

        private fun toAnnexB(bytes: ByteArray, offset: Int, size: Int, nalLenSize: Int): ByteArray {
            if (offset < 0 || size <= 0 || offset > bytes.size || nalLenSize !in 1..4) return ByteArray(0)
            val span = minOf(size, bytes.size - offset)
            val out = ByteArrayOutputStream(span + 16)
            var p = offset
            val end = offset + span
            while (p <= end - nalLenSize) {
                var nalLen = 0
                for (i in 0 until nalLenSize) {
                    nalLen = (nalLen shl 8) or (bytes[p + i].toInt() and 0xFF)
                }
                p += nalLenSize
                if (nalLen <= 0 || nalLen > end - p) break
                out.write(0x00); out.write(0x00); out.write(0x00); out.write(0x01)
                out.write(bytes, p, nalLen)
                p += nalLen
            }
            return out.toByteArray()
        }
    }
}
