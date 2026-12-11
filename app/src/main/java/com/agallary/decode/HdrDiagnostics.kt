package com.agallary.decode

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.net.Uri
import android.os.Build
import com.agallary.format.FormatSniffer
import com.agallary.format.ImageFormat
import com.agallary.util.AppLog
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow

/**
 * HDR 信号诊断与数学校验工具：
 *
 * 采样解码后位图的真实像素值（在位图自身 ColorSpace 下，不经过 sRGB 裁剪），
 * 根据 ColorSpace（BT2020_PQ / BT2020_HLG / LINEAR_EXTENDED_SRGB / EXTENDED_SRGB）
 * 换算为物理亮度（nits）与相对 SDR 参考白（203 nits，ITU-R BT.2408）的 HDR 净空倍率（headroom），
 * 用来区分「真 HDR 像素信号」与「已被 tonemap 成 [0, 1] SDR 的伪 RGBA_F16」。
 */
object HdrDiagnostics {

    const val SDR_WHITE_NITS = 203.0

    enum class SignalSpace {
        BT2020_PQ,
        BT2020_HLG,
        LINEAR_EXTENDED_SRGB,
        EXTENDED_SRGB,
        SDR
    }

    data class Stats(
        val config: String,
        val colorSpaceName: String,
        val signalSpace: SignalSpace,
        val wideGamut: Boolean,
        val hasGainmap: Boolean,
        val rawMaxRgb: Float,
        val maxNits: Float,
        val p99Nits: Float,
        val hdrHeadroom: Float,
        val pctAboveSdr: Float,
        val realHdrSignal: Boolean
    ) {
        fun formatLog(tag: String): String =
            "[HDR] pixel-verify tag=$tag config=$config colorSpace=$colorSpaceName " +
                "space=$signalSpace wideGamut=$wideGamut hasGainmap=$hasGainmap " +
                "rawMaxRgb=${"%.4f".format(rawMaxRgb)} maxNits=${"%.1f".format(maxNits)} " +
                "p99Nits=${"%.1f".format(p99Nits)} hdrHeadroom=${"%.2f".format(hdrHeadroom)}x " +
                "pctAboveSdr=${"%.1f".format(pctAboveSdr)}% realHdrSignal=$realHdrSignal"
    }

    /** SMPTE ST 2084 PQ EOTF：非负信号 [0, 1] → 归一化亮度 [0, 1]（1.0 = 10,000 nits） */
    fun pqEotf(v: Double): Double {
        if (v <= 0.0) return 0.0
        val m1 = 2610.0 / 16384.0
        val m2 = 2523.0 / 4096.0 * 128.0
        val c1 = 3424.0 / 4096.0
        val c2 = 2413.0 / 4096.0 * 32.0
        val c3 = 2392.0 / 4096.0 * 32.0
        val vp = v.coerceAtMost(1.0).pow(1.0 / m2)
        val num = (vp - c1).coerceAtLeast(0.0)
        val den = (c2 - c3 * vp).coerceAtLeast(1e-9)
        return (num / den).pow(1.0 / m1)
    }

    /** ITU-R BT.2100 HLG 逆 OETF：[0, 1] → 归一化线性光 [0, 1]（参考峰值 1,000 nits） */
    fun hlgInvOetf(v: Double): Double {
        if (v <= 0.0) return 0.0
        val x = v.coerceAtMost(1.0)
        return if (x <= 0.5) {
            (x * x) / 3.0
        } else {
            val a = 0.17883277
            val b = 0.28466892
            val c = 0.55991073
            (exp((x - c) / a) + b) / 12.0
        }
    }

    /** 扩展 sRGB 逆传递函数（scRGB-nl）：支持 > 1.0 的扩展高光值 */
    fun extendedSrgbEotf(v: Double): Double {
        if (v <= 0.0) return 0.0
        return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    }

    /** 将单个像素的最大通道值换算为物理亮度（nits） */
    fun channelToNits(maxChannel: Double, space: SignalSpace): Double = when (space) {
        SignalSpace.BT2020_PQ -> pqEotf(maxChannel) * 10000.0
        SignalSpace.BT2020_HLG -> hlgInvOetf(maxChannel) * 1000.0
        SignalSpace.LINEAR_EXTENDED_SRGB -> maxChannel.coerceAtLeast(0.0) * SDR_WHITE_NITS
        SignalSpace.EXTENDED_SRGB -> extendedSrgbEotf(maxChannel) * SDR_WHITE_NITS
        SignalSpace.SDR -> extendedSrgbEotf(maxChannel.coerceIn(0.0, 1.0)) * SDR_WHITE_NITS
    }

    /** 根据采样后的每像素最大通道列表计算 HDR 诊断指标（纯逻辑，便于 JVM 单元测试） */
    fun computeStatsPure(
        config: String,
        colorSpaceName: String,
        signalSpace: SignalSpace,
        wideGamut: Boolean,
        hasGainmap: Boolean,
        maxChannels: FloatArray
    ): Stats {
        if (maxChannels.isEmpty()) {
            return Stats(
                config = config,
                colorSpaceName = colorSpaceName,
                signalSpace = signalSpace,
                wideGamut = wideGamut,
                hasGainmap = hasGainmap,
                rawMaxRgb = 0f,
                maxNits = 0f,
                p99Nits = 0f,
                hdrHeadroom = 0f,
                pctAboveSdr = 0f,
                realHdrSignal = hasGainmap
            )
        }
        var rawMax = 0f
        var aboveSdr = 0
        val nitsArr = DoubleArray(maxChannels.size)
        for (i in maxChannels.indices) {
            val c = maxChannels[i]
            if (c.isFinite() && c > rawMax) rawMax = c
            val nits = if (c.isFinite()) channelToNits(c.toDouble(), signalSpace) else 0.0
            nitsArr[i] = nits
            if (nits > SDR_WHITE_NITS * 1.02) aboveSdr++
        }
        nitsArr.sort()
        val maxNits = nitsArr[nitsArr.lastIndex]
        val p99Idx = ((nitsArr.size - 1) * 99) / 100
        val p99Nits = nitsArr[p99Idx]
        val headroom = (maxNits / SDR_WHITE_NITS).toFloat()
        val pctAbove = aboveSdr * 100f / maxChannels.size.toFloat()
        val isHdrCapableSpace = signalSpace != SignalSpace.SDR
        val realHdr = hasGainmap || (isHdrCapableSpace && headroom > 1.15f)
        return Stats(
            config = config,
            colorSpaceName = colorSpaceName,
            signalSpace = signalSpace,
            wideGamut = wideGamut,
            hasGainmap = hasGainmap,
            rawMaxRgb = rawMax,
            maxNits = maxNits.toFloat(),
            p99Nits = p99Nits.toFloat(),
            hdrHeadroom = headroom,
            pctAboveSdr = pctAbove,
            realHdrSignal = realHdr
        )
    }

    fun classifyColorSpace(cs: ColorSpace?): SignalSpace {
        if (cs == null) return SignalSpace.SDR
        if (Build.VERSION.SDK_INT >= 34) {
            if (cs == ColorSpace.get(ColorSpace.Named.BT2020_PQ)) return SignalSpace.BT2020_PQ
            if (cs == ColorSpace.get(ColorSpace.Named.BT2020_HLG)) return SignalSpace.BT2020_HLG
        }
        if (cs == ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB)) return SignalSpace.LINEAR_EXTENDED_SRGB
        if (cs == ColorSpace.get(ColorSpace.Named.EXTENDED_SRGB)) return SignalSpace.EXTENDED_SRGB
        val name = cs.name
        return when {
            name.contains("Perceptual Quantizer", ignoreCase = true) || name.contains("PQ", ignoreCase = true) ->
                SignalSpace.BT2020_PQ
            name.contains("HLG", ignoreCase = true) || name.contains("Hybrid Log-Gamma", ignoreCase = true) ->
                SignalSpace.BT2020_HLG
            else -> SignalSpace.SDR
        }
    }

    fun analyze(bitmap: Bitmap): Stats {
        val cs = bitmap.colorSpace
        val space = classifyColorSpace(cs)
        val hasGainmap = Build.VERSION.SDK_INT >= 34 && runCatching { bitmap.hasGainmap() }.getOrDefault(false)
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0 || bitmap.isRecycled || bitmap.config == Bitmap.Config.HARDWARE) {
            return computeStatsPure(
                config = bitmap.config?.name ?: "UNKNOWN",
                colorSpaceName = cs?.name ?: "null",
                signalSpace = space,
                wideGamut = cs?.isWideGamut == true,
                hasGainmap = hasGainmap,
                maxChannels = FloatArray(0)
            )
        }
        val cols = minOf(32, w)
        val rows = minOf(32, h)
        val samples = FloatArray(cols * rows)
        var idx = 0
        for (ry in 0 until rows) {
            val y = ((ry.toLong() * (h - 1)) / max(1, rows - 1)).toInt()
            for (rx in 0 until cols) {
                val x = ((rx.toLong() * (w - 1)) / max(1, cols - 1)).toInt()
                val c = bitmap.getColor(x, y)
                samples[idx++] = max(c.red(), max(c.green(), c.blue()))
            }
        }
        return computeStatsPure(
            config = bitmap.config?.name ?: "UNKNOWN",
            colorSpaceName = cs?.name ?: "null",
            signalSpace = space,
            wideGamut = cs?.isWideGamut == true,
            hasGainmap = hasGainmap,
            maxChannels = samples
        )
    }

    fun log(tag: String, bitmap: Bitmap): Stats {
        val stats = analyze(bitmap)
        AppLog.i(stats.formatLog(tag))
        return stats
    }
}

/**
 * HDR 同步加载快速探测与会话记忆（需求 #3）：
 *
 * 在 `ViewerScreen` 首帧之前以 <2ms 头部探测识别 HDR/UltraHDR 图像（含 HEIC PQ/HLG/tmap、
 * AVIF PQ/HLG/10-bit、JXL PQ/HLG、UltraHDR JPEG XMP GainMap），避免先展示 8-bit SDR 缩略图
 * 再切到 HDR 增益图导致"闪一下"，确保窗口提前进入 `COLOR_MODE_HDR` 并同步呈现真 HDR 位图。
 */
object HdrSyncProbe {

    private val knownHdr = ConcurrentHashMap<String, Boolean>()
    private const val MAX_CACHE_ENTRIES = 512

    private val HDRGM_BYTES = "hdrgm:".toByteArray(Charsets.US_ASCII)
    private val GAINMAP_BYTES = "GainMap".toByteArray(Charsets.US_ASCII)
    private val ISO_21496_BYTES = "urn:iso:std:iso:ts:21496".toByteArray(Charsets.US_ASCII)
    private val TMAP_BYTES = "tmap".toByteArray(Charsets.US_ASCII)

    fun isCachedHdr(uri: Uri): Boolean? = knownHdr[uri.toString()]

    fun markHdr(uri: Uri, isHdr: Boolean) {
        if (knownHdr.size >= MAX_CACHE_ENTRIES) knownHdr.clear()
        knownHdr[uri.toString()] = isHdr
    }

    /** 仅读头部至多 64KB 快速判断是否大概率为 HDR/UltraHDR 图片（纯 IO 耗时 ~1–2ms） */
    fun peekIsLikelyHdr(context: Context, uri: Uri): Boolean {
        knownHdr[uri.toString()]?.let { return it }
        val head = runCatching {
            val stream = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                File(uri.path!!).inputStream()
            } else {
                context.contentResolver.openInputStream(uri)
            } ?: return@runCatching null
            stream.use { input ->
                val buf = ByteArray(64 * 1024)
                var off = 0
                while (off < buf.size) {
                    val n = input.read(buf, off, buf.size - off)
                    if (n <= 0) break
                    off += n
                }
                if (off == buf.size) buf else buf.copyOf(off)
            }
        }.getOrNull() ?: return false
        val fmt = FormatSniffer.detect(head)
        val result = isLikelyHdrHeader(head, fmt)
        markHdr(uri, result)
        return result
    }

    internal fun isLikelyHdrHeader(header: ByteArray, format: ImageFormat): Boolean {
        if (header.size < 12) return false
        return when (format) {
            ImageFormat.JPEG -> containsAscii(header, HDRGM_BYTES) ||
                containsAscii(header, GAINMAP_BYTES) ||
                containsAscii(header, ISO_21496_BYTES)
            ImageFormat.PNG -> isPngHdrCicp(header)
            ImageFormat.HEIF -> (HeifProbe.parse(header)?.isHdr == true) ||
                containsAscii(header, TMAP_BYTES) ||
                containsAscii(header, HDRGM_BYTES)
            // 2.2.5：仅真 HDR 传输特性（PQ/HLG）或增益图（tmap）标为 HDR；普通 10-bit SDR 不再误判为 HDR
            ImageFormat.AVIF -> (AvifProbe.colorInfo(header)?.isHdr == true) ||
                containsAscii(header, TMAP_BYTES)
            ImageFormat.JXL -> JxlProbe.parse(header)?.isHdr == true
            ImageFormat.JXR -> JxrProbe.isLikelyHdr(header)
            else -> false
        }
    }

    /**
     * 解析 PNG `cICP` 块（4 字节：primaries / transfer / matrix / fullRange）：
     * `transfer == 16`（SMPTE ST 2084 PQ）或 `18`（ITU-R BT.2100 HLG）即判定为真 HDR PNG。
     * 只在 `IDAT`/`IEND` 之前顺扫元数据块，O(1) 零分配。
     */
    internal fun isPngHdrCicp(header: ByteArray): Boolean {
        if (header.size < 24) return false
        if ((header[0].toInt() and 0xFF) != 0x89 ||
            header[1] != 0x50.toByte() || header[2] != 0x4E.toByte() || header[3] != 0x47.toByte() ||
            header[4] != 0x0D.toByte() || header[5] != 0x0A.toByte() ||
            header[6] != 0x1A.toByte() || header[7] != 0x0A.toByte()
        ) {
            return false
        }
        var p = 8
        var chunks = 0
        while (p + 12 <= header.size && chunks < 64) {
            chunks++
            val len = ((header[p].toInt() and 0xFF) shl 24) or
                ((header[p + 1].toInt() and 0xFF) shl 16) or
                ((header[p + 2].toInt() and 0xFF) shl 8) or
                (header[p + 3].toInt() and 0xFF)
            if (len < 0) return false
            val t0 = header[p + 4].toInt() and 0xFF
            val t1 = header[p + 5].toInt() and 0xFF
            val t2 = header[p + 6].toInt() and 0xFF
            val t3 = header[p + 7].toInt() and 0xFF
            if ((t0 == 0x49 && t1 == 0x44 && t2 == 0x41 && t3 == 0x54) ||
                (t0 == 0x49 && t1 == 0x45 && t2 == 0x4E && t3 == 0x44)
            ) {
                return false
            }
            if (t0 == 0x63 && t1 == 0x49 && t2 == 0x43 && t3 == 0x50) {
                if (len >= 4 && p + 8 + 4 <= header.size) {
                    val transfer = header[p + 9].toInt() and 0xFF
                    return transfer == 16 || transfer == 18
                }
                return false
            }
            val next = p.toLong() + 12L + len.toLong()
            if (next > header.size.toLong()) return false
            p = next.toInt()
        }
        return false
    }

    private fun containsAscii(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || haystack.size < needle.size) return false
        val limit = haystack.size - needle.size
        val first = needle[0]
        var i = 0
        while (i <= limit) {
            if (haystack[i] == first) {
                var j = 1
                while (j < needle.size && haystack[i + j] == needle[j]) j++
                if (j == needle.size) return true
            }
            i++
        }
        return false
    }
}
