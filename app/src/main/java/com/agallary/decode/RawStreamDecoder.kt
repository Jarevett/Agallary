package com.agallary.decode

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import com.agallary.format.FormatSniffer
import com.agallary.format.ImageFormat
import com.agallary.meta.RawExifParser
import com.agallary.model.DecodeOutcome
import com.agallary.model.DecodeStrategy
import com.agallary.util.AppLog
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 零全文件堆读取的流式 RAW 探测与解码器（彻底消除 15–80MB RAW 切图卡顿与 GC 抖动）：
 *
 * 1. 仅读前 16KB 判定 `DNG` / `CAMERA_RAW`（绝不整文件进堆）；
 * 2. 对所有主流相机 RAW（CR2 / CR3 / NEF / ARW / RAF / ORF / RW2 / PEF），按容器结构偏移 O(1) 定位
 *    内嵌可显示 JPEG 预览（显式剔除 `SOF3` 无损 JPEG 传感器数据），仅把选中的 0.3–3MB 预览切片读入解码；
 * 3. 对 DNG 直接通过 `ImageDecoder.createSource(ContentResolver, Uri)` / `File` 走原生 C++ 文件描述符流式解拜耳，
 *    零 18MB Java `ByteArray` 拷贝，并在非全分辨率模式下按屏幕尺寸设 `setTargetSize` 加速渲染。
 */
object RawStreamDecoder {

    /**
     * 翻页首帧屏幕适配上限（2560px，2.2.6 从 1600px 提升）：
     * 兼顾 1.5K/2K/WQHD+ 屏首帧锐利清晰度与 60fps 滑动流畅度；
     * 放大 >1.35× 或「原图解码」时取消 3200px 截断，按 `BitmapBudget.fullBytes()` 全像素解码（含 LibRaw 兜底）。
     */
    const val INITIAL_PREVIEW_MAX_SIDE = 2560

    /**
     * 专用低优先级单线程 RAW 调度器（`THREAD_PRIORITY_BACKGROUND`）：
     * 严格限制 RAW 解码/EXIF 并发度为 1 且优先级低于 UI/RenderThread，在双核（nproc=2）低配机上
     * 始终为 HorizontalPager 主线程与渲染线程保留 1 颗空闲核心，彻底消除 `slow_ui` 与掉帧。
     */
    val rawDispatcher: CoroutineDispatcher by lazy {
        Executors.newSingleThreadExecutor { runnable ->
            Thread({
                runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
                runnable.run()
            }, "agallary-raw-bg").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY + 1
            }
        }.asCoroutineDispatcher()
    }

    enum class RawKind { DNG, CAMERA_RAW }

    data class PreviewCandidate(
        val offset: Long,
        val length: Long,
        val width: Int,
        val height: Int,
        val sourceTag: String
    ) {
        val area: Long get() = width.toLong() * height.toLong()
        val longEdge: Int get() = max(width, height)
    }

    data class StreamResult(
        val outcome: DecodeOutcome,
        val format: ImageFormat,
        val rawKind: RawKind,
        val screenDownscaled: Boolean,
        val allocBytes: Long,
        val stage: String
    )

    private val CR3_PRVW_UUID = byteArrayOf(
        0xEA.toByte(), 0xF4.toByte(), 0x2B, 0x5E,
        0x1C, 0x98.toByte(), 0x4B, 0x88.toByte(),
        0xB9.toByte(), 0xFB.toByte(), 0xB7.toByte(), 0xDC.toByte(),
        0x40, 0x6E, 0x4D, 0x16
    )

    /** 仅读前 16KB 判定是否为 RAW（DNG 或相机 RAW），普通 TIFF / JPEG / HEIC 等立刻返回 null */
    fun peekRawKind(context: Context, uri: Uri): RawKind? = runCatching {
        val head = readHead(context, uri, 16 * 1024) ?: return null
        classifyHeader(head)
    }.getOrNull()

    fun classifyFile(file: File): RawKind? = runCatching {
        if (!file.isFile || file.length() < 16L) return null
        RandomAccessFile(file, "r").use { raf ->
            raf.channel.use { ch ->
                val head = readChannelRange(ch, 0L, minOf(16L * 1024L, ch.size()).toInt()) ?: return null
                classifyHeader(head)
            }
        }
    }.getOrNull()

    internal fun classifyHeader(head: ByteArray): RawKind? {
        if (head.size < 12) return null
        val fmt = FormatSniffer.detect(head)
        return when (fmt) {
            ImageFormat.RAW -> RawKind.CAMERA_RAW
            ImageFormat.TIFF -> when (ImageRouter.classifyTiff(head)) {
                ImageRouter.TiffKind.DNG -> RawKind.DNG
                ImageRouter.TiffKind.CAMERA_RAW -> RawKind.CAMERA_RAW
                ImageRouter.TiffKind.PLAIN_TIFF -> null
            }
            else -> null
        }
    }

    /** JVM 可直接调用的 FileChannel 流式内嵌 JPEG 预览定位器（按面积降序排列，零全文件读取） */
    fun locateEmbeddedJpegs(file: File): List<PreviewCandidate> = runCatching {
        if (!file.isFile || file.length() < 64L) return emptyList()
        RandomAccessFile(file, "r").use { raf ->
            raf.channel.use { ch -> locateEmbeddedJpegs(ch, ch.size()) }
        }
    }.getOrDefault(emptyList())

    fun locateEmbeddedJpegs(ch: FileChannel, fileSize: Long): List<PreviewCandidate> {
        if (fileSize < 64L) return emptyList()
        val head = readChannelRange(ch, 0L, minOf(96L, fileSize).toInt()) ?: return emptyList()
        if (head.size < 16) return emptyList()

        val found = ArrayList<PreviewCandidate>(4)
        val seenOffsets = HashSet<Long>(4)

        fun tryAddCandidate(offset: Long, length: Long, tag: String, headerProbeBytes: Int = 65536) {
            if (offset < 0L || length < 1024L || offset + length > fileSize) return
            if (!seenOffsets.add(offset)) return
            val probeLen = minOf(length, headerProbeBytes.toLong()).toInt()
            val slice = readChannelRange(ch, offset, probeLen) ?: return
            val dims = parseBaselineJpegDims(slice) ?: return
            found.add(PreviewCandidate(offset, length, dims.first, dims.second, tag))
        }

        // 1. Canon CR3 (ftypcrx ): moov/trak full-res JPEG + PRVW preview box
        if (ascii(head, 4, 4) == "ftyp" && ascii(head, 8, 4).equals("crx ", ignoreCase = true)) {
            locateCr3Jpegs(ch, fileSize) { off, len, tag -> tryAddCandidate(off, len, tag) }
            found.sortByDescending { it.area }
            return found
        }

        // 2. Fujifilm RAF: header bytes 84..91 (u32be offset, u32be length)
        if (head.size >= 92 && ascii(head, 0, 15) == "FUJIFILMCCD-RAW") {
            val jOff = u32Be(head, 84)
            val jLen = u32Be(head, 88)
            tryAddCandidate(jOff, jLen, "RAF_JPEG", headerProbeBytes = 196 * 1024)
            found.sortByDescending { it.area }
            return found
        }

        // 3. TIFF-based RAW (ARW / CR2 / NEF / PEF / ORF / RW2 / DNG)
        val little = when {
            head[0].toInt() == 0x49 && head[1].toInt() == 0x49 -> true
            head[0].toInt() == 0x4D && head[1].toInt() == 0x4D -> false
            else -> return emptyList()
        }
        val magic = u16(head, 2, little)
        if (magic != 42 && magic != 0x4F52 && magic != 0x524F && magic != 0x5352 && magic != 0x0055) {
            return emptyList()
        }
        val ifd0 = u32(head, 4, little)
        if (ifd0 < 8L || ifd0 >= fileSize) return emptyList()

        val visited = HashSet<Long>(8)
        val queue = ArrayDeque<Pair<String, Long>>()
        queue.add("IFD0" to ifd0)
        var exifIfd = 0L

        while (queue.isNotEmpty() && visited.size < 24) {
            val (name, ifdOff) = queue.removeFirst()
            if (ifdOff <= 0L || ifdOff + 2L >= fileSize || !visited.add(ifdOff)) continue
            val parsed = readTiffIfd(ch, fileSize, 0L, ifdOff, little) ?: continue
            if (name.startsWith("IFD") && parsed.nextIfd > 0L && parsed.nextIfd !in visited) {
                queue.add("IFD_next" to parsed.nextIfd)
            }
            parsed.entries[0x8769]?.let { e ->
                if (exifIfd == 0L) exifIfd = readIfdSingleU32(ch, fileSize, 0L, e, little)
            }
            parsed.entries[0x014A]?.let { e ->
                val subs = readIfdU32List(ch, fileSize, 0L, e, little, maxCount = 8)
                for (sub in subs) {
                    if (sub > 0L && sub !in visited) queue.add("SubIFD" to sub)
                }
            }
            // JPEGInterchangeFormat (0x0201 / 0x0202)
            val jifOff = parsed.entries[0x0201]?.let { readIfdSingleU32(ch, fileSize, 0L, it, little) } ?: 0L
            val jifLen = parsed.entries[0x0202]?.let { readIfdSingleU32(ch, fileSize, 0L, it, little) } ?: 0L
            if (jifOff > 0L && jifLen >= 1024L) {
                tryAddCandidate(jifOff, jifLen, "${name}_JpegIF")
            }
            // StripOffsets / StripByteCounts (0x0111 / 0x0117) — e.g. CR2 IFD0 full JPEG, DNG preview strip
            val stripOffEntry = parsed.entries[0x0111]
            val stripLenEntry = parsed.entries[0x0117]
            if (stripOffEntry != null && stripLenEntry != null && stripOffEntry.count == 1L && stripLenEntry.count == 1L) {
                val sOff = readIfdSingleU32(ch, fileSize, 0L, stripOffEntry, little)
                val sLen = readIfdSingleU32(ch, fileSize, 0L, stripLenEntry, little)
                if (sOff > 0L && sLen >= 1024L) {
                    tryAddCandidate(sOff, sLen, "${name}_Strip")
                }
            }
            // Panasonic RW2 tag 0x002E (JpgFromRaw)
            if (magic == 0x0055) {
                parsed.entries[0x002E]?.let { e ->
                    if (e.count >= 1024L) {
                        tryAddCandidate(e.rawVal, e.count, "RW2_002E")
                    }
                }
            }
        }

        // Olympus ORF MakerNote (0x927C) -> OLYMPUS\0II -> CameraSettings (0x2020) -> 0x0101/0x0102
        if (exifIfd > 0L && (magic == 0x4F52 || magic == 0x524F || magic == 0x5352 || found.none { it.longEdge >= 1024 })) {
            locateOlympusMakerNotePreview(ch, fileSize, exifIfd, little) { off, len ->
                tryAddCandidate(off, len, "ORF_MakerNote")
            }
        }

        found.sortByDescending { it.area }
        return found
    }

    /**
     * O(1) TIFF SubIFD 传感器真实尺寸探测器（纯 JVM 可测）：
     * - 遍历 IFD0 及所有 SubIFD，过滤 `NewSubfileType (0x00FE)` bit 0 置位（低清预览/缩略图）；
     * - 在主图 SubIFD（`NewSubfileType == 0`）中优先读取 `DefaultCropSize (0xC620)`，回退 `ImageWidth/ImageLength (0x0100/0x0101)`；
     * - 结合 IFD0 `Orientation (0x0112)` 返回旋正后的真实显示宽高 `(width, height)`。
     */
    fun probeSensorDimensions(file: File): Pair<Int, Int>? = runCatching {
        if (!file.isFile || file.length() < 16L) return null
        RandomAccessFile(file, "r").use { raf ->
            raf.channel.use { ch -> probeSensorDimensions(ch, ch.size()) }
        }
    }.getOrNull()

    fun probeSensorDimensions(ch: FileChannel, fileSize: Long): Pair<Int, Int>? {
        if (fileSize < 16L) return null
        val head = readChannelRange(ch, 0L, minOf(16L, fileSize).toInt()) ?: return null
        if (head.size < 8) return null
        val little = when {
            head[0].toInt() == 0x49 && head[1].toInt() == 0x49 -> true
            head[0].toInt() == 0x4D && head[1].toInt() == 0x4D -> false
            else -> return null
        }
        val magic = u16(head, 2, little)
        if (magic != 42 && magic != 0x4F52 && magic != 0x524F && magic != 0x5352 && magic != 0x0055) {
            return null
        }
        val ifd0 = u32(head, 4, little)
        if (ifd0 < 8L || ifd0 >= fileSize) return null

        val visited = HashSet<Long>(8)
        val queue = ArrayDeque<Pair<Boolean, Long>>() // (isSubIfd, offset)
        queue.add(false to ifd0)
        var orientation = 1
        var bestW = 0
        var bestH = 0
        var bestArea = 0L

        while (queue.isNotEmpty() && visited.size < 24) {
            val (isSub, ifdOff) = queue.removeFirst()
            if (ifdOff <= 0L || ifdOff + 2L >= fileSize || !visited.add(ifdOff)) continue
            val parsed = readTiffIfd(ch, fileSize, 0L, ifdOff, little) ?: continue

            if (!isSub && orientation == 1) {
                parsed.entries[0x0112]?.let { e ->
                    val o = readIfdSingleU32(ch, fileSize, 0L, e, little).toInt()
                    if (o in 1..8) orientation = o
                }
            }
            if (!isSub && parsed.nextIfd > 0L && parsed.nextIfd !in visited) {
                queue.add(false to parsed.nextIfd)
            }
            parsed.entries[0x014A]?.let { e ->
                for (sub in readIfdU32List(ch, fileSize, 0L, e, little, maxCount = 8)) {
                    if (sub > 0L && sub !in visited) queue.add(true to sub)
                }
            }

            val subfileType = parsed.entries[0x00FE]?.let {
                readIfdSingleU32(ch, fileSize, 0L, it, little).toInt()
            } ?: 0
            // NewSubfileType bit 0 = 1 表示降采样预览/缩略图，非主传感器帧
            if ((subfileType and 1) != 0) continue

            var w = parsed.entries[0x0100]?.let { readIfdSingleU32(ch, fileSize, 0L, it, little).toInt() } ?: 0
            var h = parsed.entries[0x0101]?.let { readIfdSingleU32(ch, fileSize, 0L, it, little).toInt() } ?: 0

            // DNG 规范：DefaultCropSize (0xC620) 记录去除黑边后的精确有效像素宽高
            parsed.entries[0xC620]?.let { cropEntry ->
                val crop = readIfdRationalOrIntPair(ch, fileSize, 0L, cropEntry, little)
                if (crop != null && crop.first in 64..32768 && crop.second in 64..32768) {
                    w = crop.first
                    h = crop.second
                }
            }
            if (w in 64..32768 && h in 64..32768) {
                val area = w.toLong() * h.toLong()
                if (area > bestArea) {
                    bestArea = area
                    bestW = w
                    bestH = h
                }
            }
        }

        if (bestW <= 0 || bestH <= 0) return null
        return if (orientation in 5..8) bestH to bestW else bestW to bestH
    }

    /**
     * 判断当前解码出的尺寸相对传感器真实尺寸是否明显偏低（< 75% 长边），
     * 用于在放大或原图模式下自动切换 `LibRaw` 全尺寸解拜耳（解决手机 48/50MP DNG 走 IFD0 小预览问题）。
     */
    internal fun shouldUpgradeToLibRaw(
        decodedW: Int,
        decodedH: Int,
        sensorW: Int,
        sensorH: Int
    ): Boolean {
        val sensorLong = max(sensorW, sensorH)
        if (sensorLong <= 0) return false
        val decodedLong = max(decodedW, decodedH)
        return decodedLong < (sensorLong * 0.75f).toInt()
    }

    /** 计算流式解码目标长边：首帧最高 2560px；`fullResolution = true` 取消 3200px 截断，返回 0 表示按 `BitmapBudget.fullBytes()` 全解 */
    internal fun resolveTargetMaxSide(maxSidePx: Int, fullResolution: Boolean): Int =
        if (fullResolution) 0
        else minOf(maxSidePx, INITIAL_PREVIEW_MAX_SIDE).coerceIn(1600, INITIAL_PREVIEW_MAX_SIDE)

    private fun readIfdRationalOrIntPair(
        ch: FileChannel,
        fileSize: Long,
        base: Long,
        e: IfdEntry,
        little: Boolean
    ): Pair<Int, Int>? {
        if (e.count < 2L) return null
        return when (e.type) {
            3 -> { // SHORT[2] inline in 4 bytes
                val w = u16(e.inlineBytes, 0, little)
                val h = u16(e.inlineBytes, 2, little)
                w to h
            }
            4 -> { // LONG[2] at offset
                val buf = readChannelRange(ch, base + e.rawVal, 8) ?: return null
                if (buf.size < 8) return null
                u32(buf, 0, little).toInt() to u32(buf, 4, little).toInt()
            }
            5 -> { // RATIONAL[2] (16 bytes: num/den, num/den)
                val buf = readChannelRange(ch, base + e.rawVal, 16) ?: return null
                if (buf.size < 16) return null
                val wn = u32(buf, 0, little); val wd = u32(buf, 4, little).coerceAtLeast(1L)
                val hn = u32(buf, 8, little); val hd = u32(buf, 12, little).coerceAtLeast(1L)
                (wn / wd).toInt() to (hn / hd).toInt()
            }
            else -> null
        }
    }

    /**
     * 流式 RAW 解码主入口：
     * - `CAMERA_RAW`：O(1) 定位并仅读取内嵌 JPEG 切片（0.3–3MB），通常 15–40ms 完成，零 20MB 堆拷贝；
     * - `DNG`：`allowHeavyDemosaic=true` 时走 `ImageDecoder.createSource(ContentResolver, Uri)` 原生 C++ FD 流式解拜耳，
     *   `allowHeavyDemosaic=false` 时不触发重型解拜耳（保障翻页 60fps 零卡顿）。
     */
    fun tryDecodeStreaming(
        context: Context,
        uri: Uri,
        rawKind: RawKind,
        maxSidePx: Int,
        fullResolution: Boolean,
        allowHeavyDemosaic: Boolean
    ): StreamResult? {
        val started = SystemClock.elapsedRealtime()
        val targetMax = resolveTargetMaxSide(maxSidePx, fullResolution)

        val pfd = RawExifParser.openReadPfd(context, uri)
        val format = runCatching {
            val h = readHead(context, uri, 64)
            if (h != null) FormatSniffer.detect(h) else ImageFormat.RAW
        }.getOrDefault(ImageFormat.RAW)

        if (rawKind == RawKind.CAMERA_RAW && pfd != null) {
            var sensorDims: Pair<Int, Int>? = null
            var largestCandDims: Pair<Int, Int>? = null
            val previewRes = runCatching {
                pfd.use { descriptor ->
                    FileInputStream(descriptor.fileDescriptor).channel.use { ch ->
                        val fileSize = ch.size()
                        sensorDims = probeSensorDimensions(ch, fileSize)
                        val candidates = locateEmbeddedJpegs(ch, fileSize)
                        val fullCand = candidates.firstOrNull()
                        if (fullCand != null) largestCandDims = fullCand.width to fullCand.height
                        val chosen = selectBestPreview(
                            candidates,
                            targetMax.takeIf { it > 0 } ?: INITIAL_PREVIEW_MAX_SIDE,
                            fullResolution,
                            allowHeavyDemosaic
                        )
                        // 全分辨率模式下若最大内嵌 JPEG 明显小于真实传感器尺寸（如 Sony ARW 1616×1080），交由下方 LibRaw 全解
                        val candTooSmallForFull = fullResolution && allowHeavyDemosaic &&
                            sensorDims != null && fullCand != null &&
                            shouldUpgradeToLibRaw(fullCand.width, fullCand.height, sensorDims!!.first, sensorDims!!.second)
                        if (chosen != null && !candTooSmallForFull) {
                            decodeCandidateSlice(
                                ch = ch,
                                fileSize = fileSize,
                                cand = chosen,
                                fullSrcW = max(fullCand?.width ?: chosen.width, sensorDims?.first ?: 0),
                                fullSrcH = max(fullCand?.height ?: chosen.height, sensorDims?.second ?: 0),
                                targetMaxSidePx = targetMax,
                                fullResolution = fullResolution,
                                format = format,
                                rawKind = rawKind,
                                startedMs = started
                            )
                        } else null
                    }
                }
            }.getOrNull()
            if (previewRes != null) return previewRes

            if (!allowHeavyDemosaic) return null

            // 全分辨率模式下内嵌 JPEG 过小或缺失时，直接启用 LibRaw 零 Java 堆全解
            if (fullResolution) {
                decodeViaStreamingLibRaw(
                    context = context,
                    uri = uri,
                    fullResolution = true,
                    sensorDims = sensorDims,
                    format = format,
                    rawKind = rawKind,
                    startedMs = started
                )?.let { return it }
            }

            // 无 ≥1024px 结构化预览时的流式系统解码兜底（零 Java ByteArray）
            decodeViaStreamingImageDecoder(
                context, uri, targetMax, fullResolution, sensorDims, format, rawKind, started
            )?.let { return it }

            // 若系统也不支持，再用 LibRaw 解码
            if (!fullResolution) {
                decodeViaStreamingLibRaw(
                    context = context,
                    uri = uri,
                    fullResolution = false,
                    sensorDims = sensorDims,
                    format = format,
                    rawKind = rawKind,
                    startedMs = started
                )?.let { return it }
            }

            // 放宽到 ≥320px 内嵌预览兜底
            val smallPfd = RawExifParser.openReadPfd(context, uri)
            if (smallPfd != null) {
                val fallbackRes = runCatching {
                    smallPfd.use { descriptor ->
                        FileInputStream(descriptor.fileDescriptor).channel.use { ch ->
                            val fileSize = ch.size()
                            val candidates = locateEmbeddedJpegs(ch, fileSize)
                            val small = candidates.firstOrNull { it.longEdge >= 320 }
                            if (small != null) {
                                decodeCandidateSlice(
                                    ch = ch,
                                    fileSize = fileSize,
                                    cand = small,
                                    fullSrcW = max(small.width, sensorDims?.first ?: 0),
                                    fullSrcH = max(small.height, sensorDims?.second ?: 0),
                                    targetMaxSidePx = targetMax,
                                    fullResolution = fullResolution,
                                    format = format,
                                    rawKind = rawKind,
                                    startedMs = started
                                )
                            } else null
                        }
                    }
                }.getOrNull()
                if (fallbackRes != null) return fallbackRes
            }
            return null
        }

        if (rawKind == RawKind.DNG) {
            if (!allowHeavyDemosaic) {
                runCatching { pfd?.close() }
                return null
            }
            // 先 O(1) 读取 DNG 主图 SubIFD 真实传感器尺寸（避免 Android ImageDecoder 只解 IFD0 小预览导致 scaledDown=false 永不升格）
            val sensorDims: Pair<Int, Int>? = pfd?.let { descriptor ->
                runCatching {
                    descriptor.use { d ->
                        FileInputStream(d.fileDescriptor).channel.use { ch ->
                            probeSensorDimensions(ch, ch.size())
                        }
                    }
                }.getOrNull()
            }

            // 路线 1：原生 C++ FD 流式 ImageDecoder（首帧 ≤2560px，原图按 BitmapBudget.fullBytes() 无 3200px 截断）
            val imgDecRes = decodeViaStreamingImageDecoder(
                context, uri, targetMax, fullResolution, sensorDims, format, rawKind, started
            )
            if (imgDecRes != null) {
                val needLibRawUpgrade = fullResolution && sensorDims != null &&
                    shouldUpgradeToLibRaw(
                        imgDecRes.outcome.bitmap?.width ?: 0,
                        imgDecRes.outcome.bitmap?.height ?: 0,
                        sensorDims.first,
                        sensorDims.second
                    )
                if (!needLibRawUpgrade) {
                    return imgDecRes
                }
                AppLog.i(
                    "[RAW] DNG ImageDecoder returned low-res preview " +
                        "${imgDecRes.outcome.bitmap?.width}x${imgDecRes.outcome.bitmap?.height} " +
                        "vs sensor=${sensorDims!!.first}x${sensorDims.second} -> upgrading via LibRaw"
                )
                val libRawRes = decodeViaStreamingLibRaw(
                    context = context,
                    uri = uri,
                    fullResolution = true,
                    sensorDims = sensorDims,
                    format = format,
                    rawKind = rawKind,
                    startedMs = started
                )
                if (libRawRes != null) {
                    val oldW = imgDecRes.outcome.bitmap?.width ?: 0
                    val oldH = imgDecRes.outcome.bitmap?.height ?: 0
                    val newW = libRawRes.outcome.bitmap?.width ?: 0
                    val newH = libRawRes.outcome.bitmap?.height ?: 0
                    if (newW.toLong() * newH > oldW.toLong() * oldH) {
                        imgDecRes.outcome.bitmap?.recycle()
                        return libRawRes
                    } else {
                        libRawRes.outcome.bitmap?.recycle()
                    }
                }
                return imgDecRes
            }

            // 路线 2：ImageDecoder 失败时直接走 LibRaw 原生高像素全解（零 Java 堆 OOM）
            decodeViaStreamingLibRaw(
                context = context,
                uri = uri,
                fullResolution = fullResolution,
                sensorDims = sensorDims,
                format = format,
                rawKind = rawKind,
                startedMs = started
            )?.let { return it }

            // 路线 3：最终兜底流式内嵌预览（≥160px）
            val dngPfd = RawExifParser.openReadPfd(context, uri)
            if (dngPfd != null) {
                return runCatching {
                    dngPfd.use { descriptor ->
                        FileInputStream(descriptor.fileDescriptor).channel.use { ch ->
                            val fileSize = ch.size()
                            val cand = locateEmbeddedJpegs(ch, fileSize).firstOrNull { it.longEdge >= 160 }
                            if (cand != null) {
                                decodeCandidateSlice(
                                    ch = ch,
                                    fileSize = fileSize,
                                    cand = cand,
                                    fullSrcW = max(cand.width, sensorDims?.first ?: 0),
                                    fullSrcH = max(cand.height, sensorDims?.second ?: 0),
                                    targetMaxSidePx = targetMax,
                                    fullResolution = fullResolution,
                                    format = format,
                                    rawKind = rawKind,
                                    startedMs = started
                                )
                            } else null
                        }
                    }
                }.getOrNull()
            }
            return null
        }

        runCatching { pfd?.close() }
        return null
    }

    /**
     * 智能预览切片选择：
     * - `fullResolution = true`（或放大升级）：选面积最大的完整内嵌 JPEG（如 CR3 6000×4000 / NEF 6016×4000）；
     * - 翻页首帧（`fullResolution = false`）：优先选满足 `longEdge >= targetMax` 且体积最小的高清预览
     *   （如 CR3 PRVW 1620×1080 仅 314KB / NEF 1632×1080 仅 732KB），画质零损失且提速 10×。
     */
    internal fun selectBestPreview(
        candidates: List<PreviewCandidate>,
        targetMaxSidePx: Int,
        fullResolution: Boolean,
        allowHeavyDemosaic: Boolean
    ): PreviewCandidate? {
        if (candidates.isEmpty()) return null
        if (fullResolution) {
            return candidates.firstOrNull { it.longEdge >= 1024 }
                ?: candidates.firstOrNull { it.longEdge >= 320 }
        }
        val effectiveMinEdge = if (!allowHeavyDemosaic) minOf(targetMaxSidePx, 1600) else targetMaxSidePx
        val screenFit = candidates
            .filter { it.longEdge >= effectiveMinEdge }
            .minByOrNull { it.length }
        if (screenFit != null) return screenFit
        return candidates.firstOrNull { it.longEdge >= 1024 }
            ?: if (!allowHeavyDemosaic) candidates.firstOrNull { it.longEdge >= 640 } else null
    }

    private fun decodeCandidateSlice(
        ch: FileChannel,
        fileSize: Long,
        cand: PreviewCandidate,
        fullSrcW: Int,
        fullSrcH: Int,
        targetMaxSidePx: Int,
        fullResolution: Boolean,
        format: ImageFormat,
        rawKind: RawKind,
        startedMs: Long
    ): StreamResult? {
        if (cand.length <= 0L || cand.length > 32L * 1024L * 1024L) return null
        val jpegBytes = readChannelRange(ch, cand.offset, cand.length.toInt()) ?: return null
        val budgetBytes = if (fullResolution) BitmapBudget.fullBytes() else BitmapBudget.normalBytes()

        var sample = 1
        val targetDims: Pair<Int, Int>? = if (!fullResolution && targetMaxSidePx > 0 && cand.longEdge > targetMaxSidePx) {
            // 直接用 libjpeg-turbo DCT 2^n 缩放，保留 ≥1600px 清晰底图，超 targetMaxSidePx+320 再精确缩放至 2560px
            while (cand.longEdge / (sample * 2) >= 1600 && cand.longEdge / sample > targetMaxSidePx + 320) {
                sample *= 2
            }
            val sampledLong = cand.longEdge / sample
            if (sampledLong > targetMaxSidePx + 320) {
                val scale = targetMaxSidePx.toFloat() / cand.longEdge.toFloat()
                (cand.width * scale).roundToInt().coerceAtLeast(1) to
                    (cand.height * scale).roundToInt().coerceAtLeast(1)
            } else {
                null
            }
        } else {
            val bTarget = BitmapBudget.target(cand.width, cand.height, (budgetBytes / 4L).coerceAtLeast(1L))
            if (bTarget != null) {
                val ratio = minOf(cand.width / bTarget.first, cand.height / bTarget.second).coerceAtLeast(1)
                while (sample * 2 <= ratio) sample *= 2
            }
            bTarget
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = false
        }
        val decoded = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, decodeOpts) ?: return null
        val scaledBmp = if (targetDims != null && (decoded.width > targetDims.first || decoded.height > targetDims.second)) {
            val s = Bitmap.createScaledBitmap(decoded, targetDims.first, targetDims.second, true)
            if (s !== decoded) decoded.recycle()
            s
        } else {
            decoded
        }

        // 先取内嵌 JPEG 的方向，若未写（0/1）再取外层 RAW EXIF 方向（均为 O(1) KB 读取）
        val innerOrient = RawExifParser.parse(jpegBytes)?.orientation ?: 0
        val orientation = if (innerOrient in 2..8) {
            innerOrient
        } else {
            RawExifParser.parse(ch, fileSize)?.orientation?.takeIf { it in 1..8 } ?: 1
        }
        val oriented = RawDecoder.orientBitmap(scaledBmp, orientation)
        val swaps = orientation in 5..8
        val srcW = if (swaps) fullSrcH else fullSrcW
        val srcH = if (swaps) fullSrcW else fullSrcH
        val elapsed = (SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(0L)
        val downscaled = oriented.width < srcW || oriented.height < srcH
        val stage = "embedded_stream(${cand.sourceTag})"

        AppLog.i(
            "[RAW] decode_stream kind=$rawKind stage=$stage size=${oriented.width}x${oriented.height} " +
                "src=${srcW}x${srcH} sample=$sample orient=$orientation allocBytes=${jpegBytes.size} ms=$elapsed"
        )
        return StreamResult(
            outcome = DecodeOutcome(
                bitmap = oriented,
                used = DecodeStrategy.SOFTWARE,
                sourceWidth = srcW,
                sourceHeight = srcH,
                elapsedMs = elapsed,
                fallbackReason = "内嵌预览（${oriented.width}×${oriented.height}）"
            ),
            format = format,
            rawKind = rawKind,
            screenDownscaled = downscaled,
            allocBytes = jpegBytes.size.toLong(),
            stage = stage
        )
    }

    private fun decodeViaStreamingLibRaw(
        context: Context,
        uri: Uri,
        fullResolution: Boolean,
        sensorDims: Pair<Int, Int>?,
        format: ImageFormat,
        rawKind: RawKind,
        startedMs: Long
    ): StreamResult? {
        val budgetBytes = if (fullResolution) BitmapBudget.fullBytes() else BitmapBudget.normalBytes()
        val halfSize = !fullResolution
        val res = RawDecoder.decodeUriViaLibRaw(context, uri, budgetBytes, halfSize = halfSize) ?: return null
        val finalSrcW = max(res.srcWidth, sensorDims?.first ?: 0).coerceAtLeast(res.bitmap.width)
        val finalSrcH = max(res.srcHeight, sensorDims?.second ?: 0).coerceAtLeast(res.bitmap.height)
        val downscaled = res.bitmap.width < finalSrcW || res.bitmap.height < finalSrcH
        val elapsed = (SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(0L)
        val stage = if (fullResolution) "libraw_full" else "libraw_half"
        AppLog.i(
            "[RAW] decode_stream kind=$rawKind stage=$stage size=${res.bitmap.width}x${res.bitmap.height} " +
                "src=${finalSrcW}x${finalSrcH} ms=$elapsed"
        )
        return StreamResult(
            outcome = DecodeOutcome(
                bitmap = res.bitmap,
                used = DecodeStrategy.SOFTWARE,
                sourceWidth = finalSrcW,
                sourceHeight = finalSrcH,
                elapsedMs = elapsed,
                fallbackReason = res.detail
            ),
            format = format,
            rawKind = rawKind,
            screenDownscaled = downscaled,
            allocBytes = 0L,
            stage = stage
        )
    }

    private fun decodeViaStreamingImageDecoder(
        context: Context,
        uri: Uri,
        targetMaxSidePx: Int,
        fullResolution: Boolean,
        sensorDims: Pair<Int, Int>?,
        format: ImageFormat,
        rawKind: RawKind,
        startedMs: Long
    ): StreamResult? = runCatching {
        val source = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            ImageDecoder.createSource(File(uri.path!!))
        } else {
            ImageDecoder.createSource(context.contentResolver, uri)
        }
        var infoW = 0
        var infoH = 0
        var downscaled = false
        val budgetBytes = if (fullResolution) BitmapBudget.fullBytes() else BitmapBudget.normalBytes()
        val bmp = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            infoW = info.size.width
            infoH = info.size.height
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val longEdge = max(infoW, infoH)
            if (!fullResolution && targetMaxSidePx > 0 && longEdge > targetMaxSidePx) {
                val scale = targetMaxSidePx.toFloat() / longEdge.toFloat()
                val tw = (infoW * scale).roundToInt().coerceAtLeast(1)
                val th = (infoH * scale).roundToInt().coerceAtLeast(1)
                decoder.setTargetSize(tw, th)
                downscaled = true
            } else {
                BitmapBudget.target(infoW, infoH, (budgetBytes / 4L).coerceAtLeast(1L))?.let { (tw, th) ->
                    decoder.setTargetSize(tw, th)
                    downscaled = true
                }
            }
        }
        val finalSrcW = max(infoW.takeIf { it > 0 } ?: bmp.width, sensorDims?.first ?: 0)
        val finalSrcH = max(infoH.takeIf { it > 0 } ?: bmp.height, sensorDims?.second ?: 0)
        if (bmp.width < finalSrcW || bmp.height < finalSrcH) {
            downscaled = true
        }
        val elapsed = (SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(0L)
        AppLog.i(
            "[RAW] decode_stream kind=$rawKind stage=image_decoder_fd size=${bmp.width}x${bmp.height} " +
                "info=${infoW}x${infoH} src=${finalSrcW}x${finalSrcH} allocBytes=0 ms=$elapsed"
        )
        StreamResult(
            outcome = DecodeOutcome(
                bitmap = bmp,
                used = DecodeStrategy.SOFTWARE,
                sourceWidth = finalSrcW,
                sourceHeight = finalSrcH,
                elapsedMs = elapsed,
                fallbackReason = if (fullResolution) "系统 ImageDecoder（全像素流式直解）" else "系统 ImageDecoder（流式直解）",
                hasGainmap = Build.VERSION.SDK_INT >= 34 && bmp.hasGainmap()
            ),
            format = format,
            rawKind = rawKind,
            screenDownscaled = downscaled,
            allocBytes = 0L,
            stage = "image_decoder_fd"
        )
    }.onFailure {
        AppLog.w("[RAW] decode_stream ImageDecoder 失败（kind=$rawKind）：${it.message}")
    }.getOrNull()

    /** Canon CR3：从 `moov/trak` (stco/co64 + stsz) 提取全尺寸 JPEG 轨，并从 `PRVW` 盒提取 1620×1080 预览 */
    private fun locateCr3Jpegs(
        ch: FileChannel,
        fileSize: Long,
        onCandidate: (offset: Long, length: Long, tag: String) -> Unit
    ) {
        var off = 0L
        var steps = 0
        while (off + 8L <= fileSize && steps < 64) {
            steps++
            val hdr = readChannelRange(ch, off, minOf(32L, fileSize - off).toInt()) ?: break
            if (hdr.size < 8) break
            var sz = u32Be(hdr, 0)
            val bt = ascii(hdr, 4, 4)
            var hLen = 8
            if (sz == 1L && hdr.size >= 16) {
                sz = u64Be(hdr, 8)
                hLen = 16
            } else if (sz == 0L) {
                sz = fileSize - off
            }
            if (sz < hLen.toLong() || off + sz > fileSize) break

            if (bt == "moov") {
                scanCr3MoovTraks(ch, off + hLen, off + sz, onCandidate)
            } else if (bt == "uuid" && hdr.size >= hLen + 16 && matchesBytes(hdr, hLen, CR3_PRVW_UUID)) {
                // uuid payload 前 8 字节后是子盒 PRVW
                scanCr3PrvwUuid(ch, off + hLen + 24L, off + sz, onCandidate)
            }
            off += sz
        }
    }

    private fun scanCr3MoovTraks(
        ch: FileChannel,
        start: Long,
        end: Long,
        onCandidate: (Long, Long, String) -> Unit
    ) {
        val moovLen = (end - start).coerceAtMost(512L * 1024L).toInt()
        if (moovLen < 16) return
        val buf = readChannelRange(ch, start, moovLen) ?: return
        var pos = 0
        while (pos + 8 <= buf.size) {
            val sz = u32Be(buf, pos).toInt()
            val bt = ascii(buf, pos + 4, 4)
            if (sz < 8 || pos + sz > buf.size) break
            if (bt == "trak") {
                val (jOff, jLen) = parseCr3TrakSample0(buf, pos + 8, pos + sz)
                if (jOff > 0L && jLen >= 1024L) {
                    onCandidate(jOff, jLen, "CR3_TRAK_JPEG")
                }
            }
            pos += sz
        }
    }

    private fun parseCr3TrakSample0(buf: ByteArray, start: Int, end: Int): Pair<Long, Long> {
        var sampleOff = -1L
        var sampleLen = -1L
        fun walk(s: Int, e: Int) {
            var p = s
            while (p + 8 <= e) {
                val sz = u32Be(buf, p).toInt()
                val bt = ascii(buf, p + 4, 4)
                if (sz < 8 || p + sz > e) break
                val body = p + 8
                val boxEnd = p + sz
                when (bt) {
                    "mdia", "minf", "stbl" -> walk(body, boxEnd)
                    "stsz" -> if (body + 12 <= boxEnd) {
                        val fixedSz = u32Be(buf, body + 4)
                        val cnt = u32Be(buf, body + 8)
                        sampleLen = when {
                            fixedSz > 0L -> fixedSz
                            cnt > 0L && body + 16 <= boxEnd -> u32Be(buf, body + 12)
                            else -> -1L
                        }
                    }
                    "stco" -> if (body + 12 <= boxEnd) {
                        val cnt = u32Be(buf, body + 4)
                        if (cnt > 0L) sampleOff = u32Be(buf, body + 8)
                    }
                    "co64" -> if (body + 16 <= boxEnd) {
                        val cnt = u32Be(buf, body + 4)
                        if (cnt > 0L) sampleOff = u64Be(buf, body + 8)
                    }
                }
                p = boxEnd
            }
        }
        walk(start, end)
        return sampleOff to sampleLen
    }

    private fun scanCr3PrvwUuid(
        ch: FileChannel,
        start: Long,
        end: Long,
        onCandidate: (Long, Long, String) -> Unit
    ) {
        var off = start
        var steps = 0
        while (off + 24L <= end && steps < 16) {
            steps++
            val hdr = readChannelRange(ch, off, minOf(28L, end - off).toInt()) ?: break
            if (hdr.size < 8) break
            val sz = u32Be(hdr, 0)
            val bt = ascii(hdr, 4, 4)
            if (sz < 8L || off + sz > end) break
            if (bt == "PRVW" && hdr.size >= 24) {
                val jpegSize = u32Be(hdr, 20)
                val jpegOff = off + 24L
                if (jpegSize >= 1024L && jpegOff + jpegSize <= end) {
                    onCandidate(jpegOff, jpegSize, "CR3_PRVW")
                }
            }
            off += sz
        }
    }

    /** Olympus ORF MakerNote (`OLYMPUS\0II` / `OLYMPUS\0MM`) -> CameraSettings `0x2020` -> `0x0101`/`0x0102` */
    private fun locateOlympusMakerNotePreview(
        ch: FileChannel,
        fileSize: Long,
        exifIfdOff: Long,
        outerLittle: Boolean,
        onFound: (offset: Long, length: Long) -> Unit
    ) {
        val exifIfd = readTiffIfd(ch, fileSize, 0L, exifIfdOff, outerLittle) ?: return
        val mnEntry = exifIfd.entries[0x927C] ?: return
        val mnStart = mnEntry.rawVal
        if (mnStart <= 0L || mnStart + 24L > fileSize) return
        val mnHead = readChannelRange(ch, mnStart, 16) ?: return
        if (mnHead.size < 12) return

        // "OLYMPUS\0II\3\0" (12B) 或 "OLYMPUS\0MM\3\0" (12B)
        if (ascii(mnHead, 0, 7) != "OLYMPUS") return
        val mnLittle = when {
            mnHead[8].toInt() == 0x49 && mnHead[9].toInt() == 0x49 -> true
            mnHead[8].toInt() == 0x4D && mnHead[9].toInt() == 0x4D -> false
            else -> return
        }
        val mnIfd = readTiffIfd(ch, fileSize, mnStart, 12L, mnLittle) ?: return
        val csEntry = mnIfd.entries[0x2020] ?: return
        val csRelOff = readIfdSingleU32(ch, fileSize, mnStart, csEntry, mnLittle)
        if (csRelOff <= 0L) return
        val csIfd = readTiffIfd(ch, fileSize, mnStart, csRelOff, mnLittle) ?: return
        val pStart = csIfd.entries[0x0101]?.let { readIfdSingleU32(ch, fileSize, mnStart, it, mnLittle) } ?: 0L
        val pLen = csIfd.entries[0x0102]?.let { readIfdSingleU32(ch, fileSize, mnStart, it, mnLittle) } ?: 0L
        if (pStart > 0L && pLen >= 1024L && mnStart + pStart + pLen <= fileSize) {
            onFound(mnStart + pStart, pLen)
        }
    }

    /**
     * 解析可显示 JPEG 的宽高（仅接受 SOF0 / SOF1 / SOF2，显式拒绝 SOF3 Lossless-JPEG RAW 传感器帧）。
     */
    internal fun parseBaselineJpegDims(b: ByteArray): Pair<Int, Int>? {
        if (b.size < 16 || (b[0].toInt() and 0xFF) != 0xFF || (b[1].toInt() and 0xFF) != 0xD8) return null
        var p = 2
        while (p + 4 < b.size) {
            if ((b[p].toInt() and 0xFF) != 0xFF) return null
            while (p < b.size && (b[p].toInt() and 0xFF) == 0xFF) p++
            if (p >= b.size) return null
            val m = b[p].toInt() and 0xFF
            p++
            if (m == 0xD8 || m == 0xD9 || m == 0x01 || m in 0xD0..0xD7) continue
            if (m == 0xDA) return null // 遇到 SOS 仍未见 SOF
            if (p + 2 > b.size) return null
            val segLen = ((b[p].toInt() and 0xFF) shl 8) or (b[p + 1].toInt() and 0xFF)
            if (segLen < 2) return null
            if (m == 0xC3 || m == 0xC7 || m == 0xCB || m == 0xCF) {
                // Lossless JPEG (CFA 传感器压缩数据)，非可显示预览
                return null
            }
            if (m == 0xC0 || m == 0xC1 || m == 0xC2) {
                if (p + 7 > b.size) return null
                val h = ((b[p + 3].toInt() and 0xFF) shl 8) or (b[p + 4].toInt() and 0xFF)
                val w = ((b[p + 5].toInt() and 0xFF) shl 8) or (b[p + 6].toInt() and 0xFF)
                return if (w in 16..32768 && h in 16..32768) w to h else null
            }
            p += segLen
        }
        return null
    }

    private data class IfdEntry(val type: Int, val count: Long, val rawVal: Long, val inlineBytes: ByteArray)
    private data class ParsedIfd(val entries: Map<Int, IfdEntry>, val nextIfd: Long)

    private fun readTiffIfd(
        ch: FileChannel,
        fileSize: Long,
        base: Long,
        relOff: Long,
        little: Boolean
    ): ParsedIfd? {
        val absOff = base + relOff
        if (absOff < 0L || absOff + 2L > fileSize) return null
        val cntBuf = readChannelRange(ch, absOff, 2) ?: return null
        if (cntBuf.size < 2) return null
        val cnt = u16(cntBuf, 0, little)
        if (cnt <= 0 || cnt > 512) return null
        val tableLen = cnt * 12 + 4
        val buf = readChannelRange(ch, absOff + 2L, minOf(tableLen.toLong(), fileSize - absOff - 2L).toInt()) ?: return null
        val entries = HashMap<Int, IfdEntry>(cnt)
        val actual = minOf(cnt, buf.size / 12)
        for (i in 0 until actual) {
            val p = i * 12
            val tag = u16(buf, p, little)
            val typ = u16(buf, p + 2, little)
            val count = u32(buf, p + 4, little)
            val rawVal = u32(buf, p + 8, little)
            entries[tag] = IfdEntry(typ, count, rawVal, buf.copyOfRange(p + 8, p + 12))
        }
        val nextPos = actual * 12
        val nextIfd = if (nextPos + 4 <= buf.size) u32(buf, nextPos, little) else 0L
        return ParsedIfd(entries, nextIfd)
    }

    private fun readIfdSingleU32(
        ch: FileChannel,
        fileSize: Long,
        base: Long,
        e: IfdEntry,
        little: Boolean
    ): Long {
        if (e.count <= 0L) return 0L
        return when {
            e.type == 3 && e.count == 1L -> u16(e.inlineBytes, 0, little).toLong()
            e.type == 4 && e.count == 1L -> e.rawVal
            e.type == 3 -> readChannelRange(ch, base + e.rawVal, 2)?.takeIf { it.size >= 2 }?.let { u16(it, 0, little).toLong() } ?: 0L
            e.type == 4 -> readChannelRange(ch, base + e.rawVal, 4)?.takeIf { it.size >= 4 }?.let { u32(it, 0, little) } ?: 0L
            else -> e.rawVal
        }
    }

    private fun readIfdU32List(
        ch: FileChannel,
        fileSize: Long,
        base: Long,
        e: IfdEntry,
        little: Boolean,
        maxCount: Int
    ): List<Long> {
        val n = e.count.coerceAtMost(maxCount.toLong()).toInt()
        if (n <= 0) return emptyList()
        if (n == 1) return listOf(readIfdSingleU32(ch, fileSize, base, e, little))
        val elemSz = if (e.type == 3) 2 else 4
        val buf = readChannelRange(ch, base + e.rawVal, n * elemSz) ?: return emptyList()
        val out = ArrayList<Long>(n)
        for (i in 0 until minOf(n, buf.size / elemSz)) {
            out.add(if (elemSz == 2) u16(buf, i * 2, little).toLong() else u32(buf, i * 4, little))
        }
        return out
    }

    private fun readHead(context: Context, uri: Uri, maxBytes: Int): ByteArray? {
        val pfd = RawExifParser.openReadPfd(context, uri)
        if (pfd != null) {
            return runCatching {
                pfd.use { descriptor ->
                    FileInputStream(descriptor.fileDescriptor).channel.use { ch ->
                        readChannelRange(ch, 0L, minOf(maxBytes.toLong(), ch.size()).toInt())
                    }
                }
            }.getOrNull()
        }
        return runCatching {
            com.agallary.util.UriIo.openForRead(context, uri)?.use { input ->
                val out = ByteArray(maxBytes)
                var off = 0
                while (off < maxBytes) {
                    val n = input.read(out, off, maxBytes - off)
                    if (n <= 0) break
                    off += n
                }
                if (off <= 0) null else if (off == maxBytes) out else out.copyOf(off)
            }
        }.getOrNull()
    }

    private fun readChannelRange(ch: FileChannel, offset: Long, length: Int): ByteArray? {
        if (offset < 0L || length <= 0) return null
        val buf = ByteArray(length)
        val bb = ByteBuffer.wrap(buf)
        var pos = offset
        while (bb.hasRemaining()) {
            val n = ch.read(bb, pos)
            if (n <= 0) break
            pos += n
        }
        val got = bb.position()
        return when {
            got <= 0 -> null
            got == length -> buf
            else -> buf.copyOf(got)
        }
    }

    private fun u16(b: ByteArray, off: Int, little: Boolean): Int =
        if (little) (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)
        else ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

    private fun u32(b: ByteArray, off: Int, little: Boolean): Long = if (little) {
        (b[off].toLong() and 0xFF) or
            ((b[off + 1].toLong() and 0xFF) shl 8) or
            ((b[off + 2].toLong() and 0xFF) shl 16) or
            ((b[off + 3].toLong() and 0xFF) shl 24)
    } else {
        ((b[off].toLong() and 0xFF) shl 24) or
            ((b[off + 1].toLong() and 0xFF) shl 16) or
            ((b[off + 2].toLong() and 0xFF) shl 8) or
            (b[off + 3].toLong() and 0xFF)
    }

    private fun u32Be(b: ByteArray, off: Int): Long = u32(b, off, false)

    private fun u64Be(b: ByteArray, off: Int): Long =
        (u32Be(b, off) shl 32) or (u32Be(b, off + 4) and 0xFFFF_FFFFL)

    private fun ascii(b: ByteArray, off: Int, len: Int): String =
        if (off < 0 || off + len > b.size) "" else String(b, off, len, Charsets.US_ASCII)

    private fun matchesBytes(b: ByteArray, off: Int, target: ByteArray): Boolean {
        if (off < 0 || off + target.size > b.size) return false
        for (i in target.indices) if (b[off + i] != target[i]) return false
        return true
    }
}
