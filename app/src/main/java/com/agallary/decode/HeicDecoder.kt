package com.agallary.decode

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.os.Build
import android.os.SystemClock
import android.util.Half
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.Decoder
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.VideoDecoderOutputBuffer
import com.agallary.util.AppLog
import com.agallary.util.PerfTrace
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegLibrary
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow

/**
 * HEIC / HEIF 解码：**能硬解就硬解，不能就软件解**（判断方式参照 AVIF，但边界单独算）。
 *
 * 三条路径：
 * 1. **硬件**：`ImageDecoder` → 平台的 `video/hevc` MediaCodec（多数机型有硬件 HEVC）。
 *    前置条件：`HevcLimits` 判断这张图的尺寸在硬件声明范围内；10bit/HDR 在 API 34+ 仅当系统产出 `RGBA_F16` 时采用。
 * 2. **软件**：jxl/avif 同门的 `Coder`（libheif + HEVC 软解）。用于：
 *    · 尺寸超出硬件边界；· 硬件路径失败或将 HDR 降级为 8bit/1010102；· 10bit HDR 且开了宽色深（RGBA_F16）。
 */
object HeicDecoder {

    private const val HEIF_BROKEN = 2

    class Result(
        val bitmap: Bitmap? = null,
        val srcWidth: Int,
        val srcHeight: Int,
        val scaled: Boolean = false,
        val detail: String = ""
    )

    fun decode(
        bytes: ByteArray,
        budgetBytes: Long,
        wideColor: Boolean,
        caps: DeviceCapabilities? = null,
        trace: PerfTrace? = null,
        preferP3: Boolean = false
    ): Result {
        val started = SystemClock.elapsedRealtime()
        val info = HeifProbe.parse(bytes) ?: throw IllegalStateException("HEIC 容器解析失败")
        AppLog.i(
            "HEIC 容器：${info.width}×${info.height}，位深=${info.bitDepth}，动图=${info.animated}，" +
                "brands=${info.brands.joinToString("/")}"
        )

        // 系统 ImageDecoder 在这台 ROM 上可能整体坏掉（实测报 "Failed to create image decoder"，
        // 每次白等约 4 秒）。AVIF 自检已判定不可用时，HEIC 也直接跳过 —— 同一条 ImageDecoder 通路。
        val nativeUsable = caps?.let {
            it.heifState != HEIF_BROKEN && NativeSelfTest.stateOf(it) != NativeSelfTest.State.UNAVAILABLE
        } ?: true

        if (info.animated) {
            AppLog.w("[Anim] HEIC 序列降级为静态首帧")
        }

        if (!nativeUsable) {
            AppLog.i("HEIC 跳过系统解码：本机 ImageDecoder 通道已知不可用")
        }

        val needHdr = wideColor && info.isHdr
        val hwOk = HevcLimits.hardwareSupports(info.width, info.height)

        if (needHdr && Build.VERSION.SDK_INT >= 34 && nativeUsable) {
            val targetCs = when {
                info.isPq -> ColorSpace.get(ColorSpace.Named.BT2020_PQ)
                info.isHlg -> ColorSpace.get(ColorSpace.Named.BT2020_HLG)
                else -> null
            }
            if (targetCs != null) {
                val hdrAttempt = runCatching {
                    SystemDecoder.decode(bytes, budgetBytes, trace, targetColorSpace = targetCs, bytesPerPixel = 8L)
                }
                hdrAttempt.exceptionOrNull()?.let {
                    AppLog.w("[HDR] HEIC SystemDecoder failed: ${it.message}")
                }
                hdrAttempt.getOrNull()?.let { decoded ->
                    if (decoded.bitmap.config == Bitmap.Config.RGBA_F16) {
                        trace?.mark("原生HDR结束")
                        AppLog.i(
                            "[HDR] HEIC decode channel=SystemDecoder config=${decoded.bitmap.config} " +
                                "colorSpace=${decoded.bitmap.colorSpace?.name} wideGamut=${decoded.bitmap.colorSpace?.isWideGamut} " +
                                "srcBits=${info.bitDepth} primaries=${info.colorPrimaries} transfer=${info.transferCharacteristics} maxCll=${info.maxCll}"
                        )
                        HdrDiagnostics.log("HEIC", decoded.bitmap)
                        return Result(
                            bitmap = decoded.bitmap,
                            srcWidth = info.width,
                            srcHeight = info.height,
                            scaled = decoded.scaled,
                            detail = "系统 ImageDecoder（HEVC 16bit HDR）"
                        )
                    } else {
                        AppLog.i(
                            "[HDR] HEIC SystemDecoder returned ${decoded.bitmap.config}, fallback to libheif RGBA_F16"
                        )
                        decoded.bitmap.recycle()
                    }
                }
            }
        }

        if (hwOk && !info.isHdr && nativeUsable) {
            val attempt = runCatching { SystemDecoder.decode(bytes, budgetBytes, trace) }
            attempt.getOrNull()?.let { decoded ->
                trace?.mark("原生结束")
                AppLog.i(
                    "HEIC 硬解：${info.width}×${info.height} → ${decoded.bitmap.width}×${decoded.bitmap.height}" +
                        "，${SystemClock.elapsedRealtime() - started}ms"
                )
                return Result(
                    bitmap = decoded.bitmap,
                    srcWidth = info.width,
                    srcHeight = info.height,
                    scaled = decoded.scaled,
                    detail = "系统 ImageDecoder（HEVC）"
                )
            }
            val message = attempt.exceptionOrNull()?.message ?: ""
            if (message.contains("Failed to create image decoder", ignoreCase = true)) {
                caps?.heifState = HEIF_BROKEN
                AppLog.w("能力表更新：本机 ImageDecoder 解不了 HEIC，后续直接软解")
            }
            AppLog.w("HEIC 硬解失败，转软件：$message")
        } else {
            AppLog.i(
                "HEIC 跳过硬解：尺寸=${info.width}×${info.height}，硬件边界=${HevcLimits.hwMaxWidth}×" +
                    "${HevcLimits.hwMaxHeight}，位深=${info.bitDepth}，HDR=${info.isHdr}，宽色深=$wideColor"
            )
        }

        // ------------------------------------------------ 软件兜底（2.0.0：FFmpeg HEVC；2.2.0：!needHdr 的 PQ/HLG 走 BT.2390 色调映射）
        decodeViaFfmpegHevc(bytes, info, budgetBytes, needHdr, preferP3, trace, started)?.let { return it }
        // 若此前因 needHdr 或超硬解上限跳过了 SystemDecoder，最后再给系统 ImageDecoder 一次兜底机会（兼容 x86_64 模拟器与 grid HEIC）
        if (nativeUsable) {
            val fallbackCs = if (!needHdr && info.isHdr) {
                ColorSpace.get(if (preferP3) ColorSpace.Named.DISPLAY_P3 else ColorSpace.Named.SRGB)
            } else {
                null
            }
            runCatching { SystemDecoder.decode(bytes, budgetBytes, trace, targetColorSpace = fallbackCs) }.getOrNull()?.let { decoded ->
                val bmp = if (!wideColor) FastImageDecoder.stripGainmapSafe(decoded.bitmap) else decoded.bitmap
                trace?.mark("系统兜底结束")
                AppLog.i(
                    "HEIC 系统兜底：${info.width}×${info.height} → ${bmp.width}×${bmp.height}" +
                        "，${SystemClock.elapsedRealtime() - started}ms"
                )
                return Result(
                    bitmap = bmp,
                    srcWidth = info.width,
                    srcHeight = info.height,
                    scaled = decoded.scaled,
                    detail = "系统 ImageDecoder（HEVC 兜底）"
                )
            }
        }
        throw IllegalStateException("HEIC 解码失败（系统与 FFmpeg 软解均不可用）")
    }

    internal data class PrimaryHevcItem(
        val csd0: ByteArray,
        val annexBFrame: ByteArray
    )

    internal fun extractPrimaryHevcItem(bytes: ByteArray): PrimaryHevcItem? {
        var metaPayload = -1
        var metaEnd = -1
        var idatPayload = -1
        var p = 0
        while (p + 8 <= bytes.size) {
            val sz = u32(bytes, p)
            if (sz < 8L) break
            val type = ascii(bytes, p + 4, 4)
            val boxEnd = (p.toLong() + sz).coerceAtMost(bytes.size.toLong()).toInt()
            if (type == "meta") {
                metaPayload = p + 8 + 4
                metaEnd = boxEnd
            } else if (type == "idat") {
                idatPayload = p + 8
            }
            if (boxEnd <= p) break
            p = boxEnd
        }
        if (metaPayload < 0 || metaPayload >= metaEnd) return null

        var primaryId = -1
        val itemTypes = HashMap<Int, String>()
        val hvccMap = HashMap<Int, Pair<Int, ByteArray>>()
        var fallbackHvcc: Pair<Int, ByteArray>? = null
        val ipmaProps = HashMap<Int, List<Int>>()

        // First pass: pitm, iinf, idat inside meta, iprp (ipco/ipma)
        var q = metaPayload
        var ilocBox: Pair<Int, Int>? = null
        while (q + 8 <= metaEnd) {
            val sz = u32(bytes, q)
            if (sz < 8L) break
            val type = ascii(bytes, q + 4, 4)
            val pay = q + 8
            val boxEnd = (q.toLong() + sz).coerceAtMost(metaEnd.toLong()).toInt()
            when (type) {
                "pitm" -> if (pay + 6 <= boxEnd) {
                    val ver = bytes[pay].toInt() and 0xFF
                    primaryId = if (ver == 0) u16(bytes, pay + 4) else {
                        if (pay + 8 <= boxEnd) u32(bytes, pay + 4).toInt() else -1
                    }
                }
                "idat" -> idatPayload = pay
                "iinf" -> if (pay + 6 <= boxEnd) {
                    val ver = bytes[pay].toInt() and 0xFF
                    val count = if (ver == 0) u16(bytes, pay + 4) else {
                        if (pay + 8 <= boxEnd) u32(bytes, pay + 4).coerceAtMost(1024L).toInt() else 0
                    }
                    var r = pay + if (ver == 0) 6 else 8
                    for (i in 0 until count.coerceAtMost(1024)) {
                        if (r + 8 > boxEnd) break
                        val isz = u32(bytes, r)
                        if (isz < 8L) break
                        val itype = ascii(bytes, r + 4, 4)
                        val iend = (r.toLong() + isz).coerceAtMost(boxEnd.toLong()).toInt()
                        if (itype == "infe" && r + 16 <= iend) {
                            val iver = bytes[r + 8].toInt() and 0xFF
                            if (iver >= 2) {
                                val iid = if (iver == 2) u16(bytes, r + 12) else {
                                    if (r + 16 <= iend) u32(bytes, r + 12).toInt() else -1
                                }
                                val toff = if (iver == 2) r + 16 else r + 18
                                if (iid >= 0 && toff + 4 <= iend) {
                                    itemTypes[iid] = ascii(bytes, toff, 4)
                                }
                            }
                        }
                        if (iend <= r) break
                        r = iend
                    }
                }
                "iloc" -> ilocBox = pay to boxEnd
                "iprp" -> {
                    var r = pay
                    while (r + 8 <= boxEnd) {
                        val s2 = u32(bytes, r)
                        if (s2 < 8L) break
                        val t2 = ascii(bytes, r + 4, 4)
                        val e2 = (r.toLong() + s2).coerceAtMost(boxEnd.toLong()).toInt()
                        if (t2 == "ipco") {
                            var propIdx = 1
                            var k = r + 8
                            while (k + 8 <= e2) {
                                val s3 = u32(bytes, k)
                                if (s3 < 8L) break
                                val t3 = ascii(bytes, k + 4, 4)
                                val e3 = (k.toLong() + s3).coerceAtMost(e2.toLong()).toInt()
                                if (t3 == "hvcC") {
                                    parseHvcc(bytes, k + 8, e3)?.let { parsed ->
                                        hvccMap[propIdx] = parsed
                                        if (fallbackHvcc == null) fallbackHvcc = parsed
                                    }
                                }
                                propIdx++
                                if (e3 <= k) break
                                k = e3
                            }
                        } else if (t2 == "ipma" && r + 16 <= e2) {
                            val ver = bytes[r + 8].toInt() and 0xFF
                            val flags = ((bytes[r + 9].toInt() and 0xFF) shl 16) or
                                ((bytes[r + 10].toInt() and 0xFF) shl 8) or
                                (bytes[r + 11].toInt() and 0xFF)
                            val entryCount = u32(bytes, r + 12).coerceAtMost(4096L).toInt()
                            var k = r + 16
                            for (e in 0 until entryCount) {
                                val iid = if (ver < 1) {
                                    if (k + 2 > e2) break
                                    u16(bytes, k).also { k += 2 }
                                } else {
                                    if (k + 4 > e2) break
                                    u32(bytes, k).toInt().also { k += 4 }
                                }
                                if (k >= e2) break
                                val assocCount = bytes[k++].toInt() and 0xFF
                                val propList = ArrayList<Int>(assocCount)
                                val largeProp = (flags and 1) != 0
                                for (a in 0 until assocCount) {
                                    val idxVal = if (largeProp) {
                                        if (k + 2 > e2) break
                                        (u16(bytes, k) and 0x7FFF).also { k += 2 }
                                    } else {
                                        if (k >= e2) break
                                        (bytes[k++].toInt() and 0x7F)
                                    }
                                    propList.add(idxVal)
                                }
                                ipmaProps[iid] = propList
                            }
                        }
                        if (e2 <= r) break
                        r = e2
                    }
                }
            }
            if (boxEnd <= q) break
            q = boxEnd
        }

        if (primaryId < 0 || ilocBox == null) return null
        val itemType = itemTypes[primaryId]
        if (itemType != null && itemType != "hvc1") return null

        val hvcc = ipmaProps[primaryId]?.firstNotNullOfOrNull { hvccMap[it] } ?: fallbackHvcc ?: return null
        val rawItem = readIlocItem(bytes, ilocBox.first, ilocBox.second, primaryId, idatPayload) ?: return null
        val annexBFrame = toAnnexB(rawItem, 0, rawItem.size, hvcc.first)
        if (annexBFrame.isEmpty()) return null
        return PrimaryHevcItem(csd0 = hvcc.second, annexBFrame = annexBFrame)
    }

    @OptIn(UnstableApi::class)
    @Suppress("UNCHECKED_CAST")
    private fun decodeViaFfmpegHevc(
        bytes: ByteArray,
        info: HeifProbe.Info,
        budgetBytes: Long,
        needHdr: Boolean,
        preferP3: Boolean,
        trace: PerfTrace?,
        started: Long
    ): Result? {
        if (!FfmpegLibrary.isAvailable() || !FfmpegLibrary.supportsFormat(MimeTypes.VIDEO_H265)) {
            return null
        }
        val item = extractPrimaryHevcItem(bytes) ?: run {
            val seq = runCatching { HeifSequenceExtractor.parse(bytes) }.getOrNull()
            val s0 = seq?.samples?.firstOrNull()
            if (seq != null && s0 != null) {
                val annexB = toAnnexB(bytes, s0.offset, s0.size, seq.nalLenSize)
                if (annexB.isNotEmpty()) {
                    AppLog.i("[HEIC] FFmpeg 软解复用 moov 序列第 0 帧兜底 (${seq.width}x${seq.height})")
                    PrimaryHevcItem(csd0 = seq.csd0, annexBFrame = annexB)
                } else null
            } else null
        } ?: return null
        val cls = runCatching {
            Class.forName("io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegVideoDecoder")
        }.getOrNull() ?: return null
        val ctor = runCatching {
            cls.getDeclaredConstructor(
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Format::class.java
            ).apply { isAccessible = true }
        }.getOrNull() ?: return null
        val setOutputModeMethod = runCatching {
            cls.getMethod("setOutputMode", Int::class.javaPrimitiveType).apply { isAccessible = true }
        }.getOrNull() ?: return null

        val format = Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H265)
            .setWidth(info.width)
            .setHeight(info.height)
            .setMaxInputSize(item.annexBFrame.size + 4096)
            .setInitializationData(listOf(item.csd0))
            .build()

        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        val decoderObj = runCatching {
            ctor.newInstance(2, 2, item.annexBFrame.size + 4096, threads, format)
        }.getOrNull() ?: return null
        val decoder = decoderObj as Decoder<DecoderInputBuffer, VideoDecoderOutputBuffer, DecoderException>

        try {
            setOutputModeMethod.invoke(decoderObj, C.VIDEO_OUTPUT_MODE_YUV)
            val inDeadline = SystemClock.elapsedRealtime() + 2_000L
            var inBuf: DecoderInputBuffer? = null
            while (SystemClock.elapsedRealtime() < inDeadline) {
                inBuf = decoder.dequeueInputBuffer()
                if (inBuf != null) break
                Thread.sleep(2)
            }
            if (inBuf == null) return null
            inBuf.clear()
            inBuf.ensureSpaceForWrite(item.annexBFrame.size)
            inBuf.data!!.put(item.annexBFrame)
            inBuf.data!!.flip()
            inBuf.timeUs = 0L
            decoder.queueInputBuffer(inBuf)

            var eosBuf: DecoderInputBuffer? = null
            while (SystemClock.elapsedRealtime() < inDeadline) {
                eosBuf = decoder.dequeueInputBuffer()
                if (eosBuf != null) break
                Thread.sleep(2)
            }
            if (eosBuf != null) {
                eosBuf.clear()
                eosBuf.addFlag(C.BUFFER_FLAG_END_OF_STREAM)
                decoder.queueInputBuffer(eosBuf)
            }

            val outDeadline = SystemClock.elapsedRealtime() + 4_000L
            var outBuf: VideoDecoderOutputBuffer? = null
            while (SystemClock.elapsedRealtime() < outDeadline) {
                val cand = decoder.dequeueOutputBuffer()
                if (cand != null) {
                    if (cand.isEndOfStream) {
                        cand.release()
                        break
                    }
                    if (cand.yuvPlanes != null && cand.width > 0 && cand.height > 0) {
                        outBuf = cand
                        break
                    }
                    cand.release()
                }
                Thread.sleep(2)
            }
            val frame = outBuf ?: return null
            try {
                val rawBmp = yuvOutputToBitmap(frame, info, needHdr, preferP3) ?: return null
                val bpp = if (needHdr) 8L else 4L
                val target = BitmapBudget.target(rawBmp.width, rawBmp.height, budgetBytes / bpp)
                val finalBmp = if (target != null && (target.first != rawBmp.width || target.second != rawBmp.height)) {
                    Bitmap.createScaledBitmap(rawBmp, target.first, target.second, true).also {
                        if (it !== rawBmp) rawBmp.recycle()
                    }
                } else {
                    rawBmp
                }
                trace?.mark("软解完成")
                if (needHdr) {
                    AppLog.i(
                        "[HDR] HEIC decode channel=FFmpeg-HEVC config=${finalBmp.config} " +
                            "colorSpace=${finalBmp.colorSpace?.name} wideGamut=${finalBmp.colorSpace?.isWideGamut} " +
                            "srcBits=${info.bitDepth} primaries=${info.colorPrimaries} " +
                            "transfer=${info.transferCharacteristics} maxCll=${info.maxCll}"
                    )
                    HdrDiagnostics.log("HEIC", finalBmp)
                } else {
                    AppLog.i(
                        "HEIC 软解（FFmpeg）：${info.width}×${info.height} → ${finalBmp.width}×${finalBmp.height} " +
                            "${finalBmp.config}，${SystemClock.elapsedRealtime() - started}ms"
                    )
                }
                return Result(
                    bitmap = finalBmp,
                    srcWidth = info.width,
                    srcHeight = info.height,
                    scaled = target != null,
                    detail = when {
                        needHdr -> "FFmpeg HEVC 软解（16bit HDR）"
                        info.isHdr -> "FFmpeg HEVC 软解（BT.2390 HDR→SDR）"
                        else -> "FFmpeg HEVC 软解"
                    }
                )
            } finally {
                frame.release()
            }
        } catch (t: Throwable) {
            AppLog.w("HEIC FFmpeg 软解异常：${t.message}")
            return null
        } finally {
            runCatching { decoder.release() }
        }
    }

    @OptIn(UnstableApi::class)
    private fun yuvOutputToBitmap(
        frame: VideoDecoderOutputBuffer,
        info: HeifProbe.Info,
        needHdr: Boolean,
        preferP3: Boolean = false
    ): Bitmap? {
        val planes = frame.yuvPlanes ?: return null
        val strides = frame.yuvStrides ?: return null
        if (planes.size < 3 || strides.size < 3) return null
        val w = frame.width
        val h = frame.height
        val yBuf = planes[0].duplicate().apply { rewind() }
        val uBuf = planes[1].duplicate().apply { rewind() }
        val vBuf = planes[2].duplicate().apply { rewind() }
        val yArr = ByteArray(yBuf.remaining()).also { yBuf.get(it) }
        val uArr = ByteArray(uBuf.remaining()).also { uBuf.get(it) }
        val vArr = ByteArray(vBuf.remaining()).also { vBuf.get(it) }
        val yStride = strides[0]
        val uStride = strides[1]
        val vStride = strides[2]

        val (kr, kb) = when (info.matrixCoefficients) {
            9, 10 -> 0.2627f to 0.0593f // BT.2020
            1 -> 0.2126f to 0.0722f     // BT.709
            else -> if (info.colorPrimaries == 9 || info.isPq || info.isHlg) 0.2627f to 0.0593f else 0.299f to 0.114f
        }
        val kg = 1f - kr - kb
        val rCrCoeff = 2f * (1f - kr)
        val bCbCoeff = 2f * (1f - kb)

        if (!needHdr) {
            val isHdrToSdr = info.isPq || info.isHlg
            val targetP3 = isHdrToSdr && preferP3
            val pixels = IntArray(w * h)
            val fastLut = if (isHdrToSdr) {
                val cicpPrim = if (info.colorPrimaries > 0) info.colorPrimaries else 9
                val transferCicp = if (info.isPq) 16 else 18
                HdrToneMapper.FastSdrLut(cicpPrim, transferCicp, targetP3)
            } else null
            var outIdx = 0
            for (y in 0 until h) {
                val yRow = y * yStride
                val uRow = (y ushr 1) * uStride
                val vRow = (y ushr 1) * vStride
                for (x in 0 until w) {
                    val yRaw = yArr[yRow + x].toInt() and 0xFF
                    val uRaw = uArr[uRow + (x ushr 1)].toInt() and 0xFF
                    val vRaw = vArr[vRow + (x ushr 1)].toInt() and 0xFF
                    val yf = if (info.fullRange) yRaw / 255f else ((yRaw - 16) / 219f).coerceIn(0f, 1f)
                    val cb = if (info.fullRange) (uRaw - 128) / 255f else (uRaw - 128) / 224f
                    val cr = if (info.fullRange) (vRaw - 128) / 255f else (vRaw - 128) / 224f
                    val rf = (yf + rCrCoeff * cr).coerceIn(0f, 1f)
                    val bf = (yf + bCbCoeff * cb).coerceIn(0f, 1f)
                    val gf = ((yf - kr * rf - kb * bf) / kg).coerceIn(0f, 1f)
                    pixels[outIdx++] = if (fastLut != null) {
                        fastLut.mapSignalToArgb8888(rf, gf, bf)
                    } else {
                        val r = (rf * 255f + 0.5f).toInt().coerceIn(0, 255)
                        val g = (gf * 255f + 0.5f).toInt().coerceIn(0, 255)
                        val b = (bf * 255f + 0.5f).toInt().coerceIn(0, 255)
                        (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    }
                }
            }
            val cs = ColorSpace.get(if (targetP3) ColorSpace.Named.DISPLAY_P3 else ColorSpace.Named.SRGB)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888, false, cs)
            bmp.setPixels(pixels, 0, w, 0, 0, w, h)
            return bmp
        }

        // HDR RGBA_F16 (LINEAR_EXTENDED_SRGB): precompute PQ/HLG EOTF -> linear nit/203 LUT
        val eotfLut = FloatArray(256) { i ->
            val v = i / 255.0
            val lin = when {
                info.isPq -> pqEotf(v) * (10000.0 / 203.0)
                info.isHlg -> hlgInvOetf(v) * (1000.0 / 203.0)
                else -> v.pow(2.2)
            }
            lin.toFloat()
        }
        val isBt2020 = info.colorPrimaries == 9 || info.isPq || info.isHlg
        val isP3 = info.colorPrimaries == 11 || info.colorPrimaries == 12
        val halfOne = Half.toHalf(1.0f)

        val directBuf = ByteBuffer.allocateDirect(w * h * 8).order(ByteOrder.nativeOrder())
        val shortBuf = directBuf.asShortBuffer()
        val rowShorts = ShortArray(w * 4)
        for (y in 0 until h) {
            val yRow = y * yStride
            val uRow = (y ushr 1) * uStride
            val vRow = (y ushr 1) * vStride
            var sIdx = 0
            for (x in 0 until w) {
                val yRaw = yArr[yRow + x].toInt() and 0xFF
                val uRaw = uArr[uRow + (x ushr 1)].toInt() and 0xFF
                val vRaw = vArr[vRow + (x ushr 1)].toInt() and 0xFF
                val yf = if (info.fullRange) yRaw / 255f else ((yRaw - 16) / 219f).coerceIn(0f, 1f)
                val cb = if (info.fullRange) (uRaw - 128) / 255f else (uRaw - 128) / 224f
                val cr = if (info.fullRange) (vRaw - 128) / 255f else (vRaw - 128) / 224f

                val rPrime = (yf + rCrCoeff * cr).coerceIn(0f, 1f)
                val bPrime = (yf + bCbCoeff * cb).coerceIn(0f, 1f)
                val gPrime = ((yf - kr * rPrime - kb * bPrime) / kg).coerceIn(0f, 1f)

                val rLin = eotfLut[(rPrime * 255f + 0.5f).toInt().coerceIn(0, 255)]
                val gLin = eotfLut[(gPrime * 255f + 0.5f).toInt().coerceIn(0, 255)]
                val bLin = eotfLut[(bPrime * 255f + 0.5f).toInt().coerceIn(0, 255)]

                val rOut: Float
                val gOut: Float
                val bOut: Float
                when {
                    isBt2020 -> {
                        rOut = 1.660491f * rLin - 0.587641f * gLin - 0.072850f * bLin
                        gOut = -0.124550f * rLin + 1.132900f * gLin - 0.008349f * bLin
                        bOut = -0.018151f * rLin - 0.100579f * gLin + 1.118730f * bLin
                    }
                    isP3 -> {
                        rOut = 1.224940f * rLin - 0.224940f * gLin
                        gOut = -0.042057f * rLin + 1.042057f * gLin
                        bOut = -0.019638f * rLin - 0.078636f * gLin + 1.098274f * bLin
                    }
                    else -> {
                        rOut = rLin; gOut = gLin; bOut = bLin
                    }
                }
                rowShorts[sIdx++] = Half.toHalf(rOut)
                rowShorts[sIdx++] = Half.toHalf(gOut)
                rowShorts[sIdx++] = Half.toHalf(bOut)
                rowShorts[sIdx++] = halfOne
            }
            shortBuf.put(rowShorts)
        }
        directBuf.rewind()
        val bmp = Bitmap.createBitmap(
            w, h, Bitmap.Config.RGBA_F16, false,
            ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB)
        )
        bmp.copyPixelsFromBuffer(directBuf)
        return bmp
    }

    private fun pqEotf(v: Double): Double {
        if (v <= 0.0) return 0.0
        val m1 = 2610.0 / 16384.0
        val m2 = 2523.0 / 4096.0 * 128.0
        val c1 = 3424.0 / 4096.0
        val c2 = 2413.0 / 4096.0 * 32.0
        val c3 = 2392.0 / 4096.0 * 32.0
        val vp = v.pow(1.0 / m2)
        val num = (vp - c1).coerceAtLeast(0.0)
        val den = (c2 - c3 * vp).coerceAtLeast(1e-9)
        return (num / den).pow(1.0 / m1)
    }

    private fun hlgInvOetf(v: Double): Double {
        if (v <= 0.0) return 0.0
        return if (v <= 0.5) {
            (v * v) / 3.0
        } else {
            val a = 0.17883277
            val b = 0.28466892
            val c = 0.55991073
            (kotlin.math.exp((v - c) / a) + b) / 12.0
        }
    }

    private fun parseHvcc(bytes: ByteArray, start: Int, end: Int): Pair<Int, ByteArray>? {
        if (start > end - 23) return null
        val nalLenSize = (bytes[start + 21].toInt() and 0x03) + 1
        val numArrays = bytes[start + 22].toInt() and 0xFF
        val out = ByteArrayOutputStream()
        var q = start + 23
        for (a in 0 until numArrays) {
            if (q > end - 3) break
            q++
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
        if (csd0.isEmpty()) return null
        return nalLenSize to csd0
    }

    private fun readIlocItem(
        bytes: ByteArray,
        pay: Int,
        end: Int,
        targetId: Int,
        idatPayload: Int
    ): ByteArray? {
        if (pay + 8 > end) return null
        val ver = bytes[pay].toInt() and 0xFF
        val sizeByte0 = bytes[pay + 4].toInt() and 0xFF
        val sizeByte1 = bytes[pay + 5].toInt() and 0xFF
        val offsetSize = (sizeByte0 ushr 4) and 0xF
        val lengthSize = sizeByte0 and 0xF
        val baseOffsetSize = (sizeByte1 ushr 4) and 0xF
        val indexSize = if (ver == 1 || ver == 2) (sizeByte1 and 0xF) else 0
        var q = pay + 6
        val itemCount = if (ver < 2) {
            if (q + 2 > end) return null
            u16(bytes, q).also { q += 2 }
        } else {
            if (q + 4 > end) return null
            u32(bytes, q).coerceAtMost(4096L).toInt().also { q += 4 }
        }
        for (i in 0 until itemCount.coerceAtMost(4096)) {
            val iid = if (ver < 2) {
                if (q + 2 > end) return null
                u16(bytes, q).also { q += 2 }
            } else {
                if (q + 4 > end) return null
                u32(bytes, q).toInt().also { q += 4 }
            }
            var construction = 0
            if (ver == 1 || ver == 2) {
                if (q + 2 > end) return null
                construction = u16(bytes, q) and 0xF
                q += 2
            }
            if (q + 2 > end) return null
            q += 2 // data_reference_index
            val baseOffset = readVarUInt(bytes, q, baseOffsetSize, end) ?: return null
            q += baseOffsetSize
            if (q + 2 > end) return null
            val extentCount = u16(bytes, q)
            q += 2
            if (iid == targetId) {
                if (construction !in 0..1) return null
                if (construction == 1 && idatPayload < 0) return null
                val baseStart = if (construction == 1) idatPayload.toLong() else 0L
                val out = ByteArrayOutputStream()
                for (e in 0 until extentCount) {
                    if (indexSize > 0) {
                        if (indexSize > end - q) return null
                        q += indexSize
                    }
                    val extOff = readVarUInt(bytes, q, offsetSize, end) ?: return null
                    q += offsetSize
                    val extLen = readVarUInt(bytes, q, lengthSize, end) ?: return null
                    q += lengthSize
                    if (extLen <= 0L) continue
                    if (baseOffset < 0L || extOff < 0L) return null
                    if (baseOffset > Long.MAX_VALUE - baseStart) return null
                    val withBase = baseStart + baseOffset
                    if (extOff > Long.MAX_VALUE - withBase) return null
                    val fileOff = withBase + extOff
                    if (fileOff < 0L || fileOff > bytes.size.toLong() || extLen > bytes.size.toLong() - fileOff) {
                        return null
                    }
                    out.write(bytes, fileOff.toInt(), extLen.toInt())
                }
                return out.toByteArray().takeIf { it.isNotEmpty() }
            } else {
                val step = extentCount.toLong() * (indexSize + offsetSize + lengthSize).toLong()
                if (step > (end - q).toLong()) return null
                q += step.toInt()
            }
        }
        return null
    }

    private fun readVarUInt(b: ByteArray, off: Int, size: Int, limit: Int): Long? {
        if (size == 0) return 0L
        if (size < 0 || size > 8 || off < 0 || size > limit - off) return null
        var v = 0L
        for (i in 0 until size) {
            v = (v shl 8) or (b[off + i].toLong() and 0xFF)
        }
        return v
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

}
