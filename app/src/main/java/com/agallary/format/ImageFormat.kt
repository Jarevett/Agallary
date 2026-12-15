package com.agallary.format

/**
 * 支持的图片格式。
 *
 * 判定**只看文件头**，不看扩展名 —— 手机相册里把 AVIF 存成 .jpg 的情况很常见
 * （实测 DCIM 里就有一批），按扩展名会走错解码器。
 */
enum class ImageFormat(val label: String) {
    AVIF("AVIF"),

    /** HEIC / HEIF（HEVC 载荷，可能是静态、动图或 grid） */
    HEIF("HEIC/HEIF"),
    PNG("PNG"),
    /** GIF（可能是动图） */
    GIF("GIF"),
    JPEG("JPEG"),
    WEBP("WebP"),
    JXL("JPEG XL"),
    JXR("JPEG XR"),
    BMP("BMP"),
    ICO("ICO"),
    TIFF("TIFF"),
    RAW("RAW"),
    SVG("SVG"),

    /**
     * WebP2：Google 的实验性格式，**至今没有可用的解码器**
     * （libwebp2 未发布二进制、ffmpeg 也没有实现）。这里只做识别，
     * 打开时给出明确提示，而不是笼统的"未知格式"。
     */
    WEBP2("WebP2"),

    /** 文件头认不出来（也可能是 HEIC 之类暂不支持的容器） */
    UNKNOWN("未知格式");

    /** 是否走"系统解码器"（ImageDecoder）：按需求，只有 PNG / JPEG */
    val usesSystemDecoder: Boolean
        get() = this == PNG || this == JPEG
}

/**
 * 文件头识别。
 *
 * 每个判断都只看固定偏移处的魔数，不解码、不分配大缓冲；
 * SVG 是文本格式，扫头部 4KB 找 `<svg`（要跳过 XML 声明、注释、DOCTYPE）。
 */
object FormatSniffer {

    private const val HEAD_SCAN = 4096

    fun detect(bytes: ByteArray): ImageFormat {
        if (bytes.size < 12) return ImageFormat.UNKNOWN
        return when {
            detectBmff(bytes) != null -> detectBmff(bytes)!!
            isPng(bytes) -> ImageFormat.PNG
            isJpeg(bytes) -> ImageFormat.JPEG
            isWebp(bytes) -> ImageFormat.WEBP
            isWebp2(bytes) -> ImageFormat.WEBP2
            isGif(bytes) -> ImageFormat.GIF
            isJxl(bytes) -> ImageFormat.JXL
            isJxr(bytes) -> ImageFormat.JXR
            isTiff(bytes) -> ImageFormat.TIFF
            isOrf(bytes) -> ImageFormat.RAW
            isRw2(bytes) -> ImageFormat.RAW
            isRaf(bytes) -> ImageFormat.RAW
            isX3f(bytes) -> ImageFormat.RAW
            isBmp(bytes) -> ImageFormat.BMP
            isIco(bytes) -> ImageFormat.ICO
            isSvg(bytes) -> ImageFormat.SVG
            else -> ImageFormat.UNKNOWN
        }
    }

    /**
     * ISO BMFF 家族：AVIF 和 HEIC 都是 `ftyp` + brand 列表。
     *
     * 不能只看 major brand —— 实测 HEIC 样本的 major 是 `mif1`（通用图片容器），
     * 真正的格式在兼容 brand 里（heic/hevc 或 avif）。所以要把整张 brand 表读完。
     */
    private fun detectBmff(b: ByteArray): ImageFormat? {
        if (b.size < 16) return null
        if (!text(b, 4, 4).equals("ftyp", true)) return null
        val rawSize = ((b[0].toLong() and 0xFF) shl 24) or ((b[1].toLong() and 0xFF) shl 16) or
            ((b[2].toLong() and 0xFF) shl 8) or (b[3].toLong() and 0xFF)
        var p = 8
        val end = when {
            rawSize == 1L -> {
                if (b.size < 24) return null
                val extSize = ((b[8].toLong() and 0xFF) shl 56) or
                    ((b[9].toLong() and 0xFF) shl 48) or
                    ((b[10].toLong() and 0xFF) shl 40) or
                    ((b[11].toLong() and 0xFF) shl 32) or
                    ((b[12].toLong() and 0xFF) shl 24) or
                    ((b[13].toLong() and 0xFF) shl 16) or
                    ((b[14].toLong() and 0xFF) shl 8) or
                    (b[15].toLong() and 0xFF)
                if (extSize < 24L) return null
                p = 16
                minOf(extSize, b.size.toLong()).toInt()
            }
            rawSize == 0L -> b.size
            rawSize < 16L -> return null
            else -> minOf(rawSize, b.size.toLong()).toInt()
        }
        val brands = ArrayList<String>()
        val minorOff = p + 4
        while (p + 4 <= end) {
            if (p == minorOff) {
                p += 4
                continue
            }
            brands.add(text(b, p, 4).lowercase())
            p += 4
        }
        // HEVC 系优先：HEIC 的 brand 表里也可能出现 mif1，不会与 avif 混淆
        if (brands.any { it in HEVC_BRANDS }) return ImageFormat.HEIF
        if (brands.any { it == "avif" || it == "avis" }) return ImageFormat.AVIF
        if (brands.any { it == "crx " }) return ImageFormat.RAW
        // 部分封装器只写 msf1/mif1/miaf 而不重复 avif/heic brand：按内部编解码标记区分 AVIF / HEIF
        if (brands.any { it == "msf1" || it == "mif1" || it == "miaf" }) {
            val scanLimit = minOf(b.size, HEAD_SCAN)
            val hasHevc = indexOf(b, "hvc1".toByteArray(), 0, scanLimit) >= 0 ||
                indexOf(b, "hev1".toByteArray(), 0, scanLimit) >= 0 ||
                indexOf(b, "hvcC".toByteArray(), 0, scanLimit) >= 0
            if (hasHevc) return ImageFormat.HEIF
            val hasAv1 = indexOf(b, "av01".toByteArray(), 0, scanLimit) >= 0 ||
                indexOf(b, "av1C".toByteArray(), 0, scanLimit) >= 0
            if (hasAv1) return ImageFormat.AVIF
        }
        return null
    }

    private val HEVC_BRANDS = setOf("heic", "heix", "hevc", "hevx", "heim", "heis", "hevm", "hevs")

    private fun isPng(b: ByteArray): Boolean =
        b.size >= 8 && b[0] == 0x89.toByte() && b[1] == 0x50.toByte() &&
            b[2] == 0x4E.toByte() && b[3] == 0x47.toByte() &&
            b[4] == 0x0D.toByte() && b[5] == 0x0A.toByte() &&
            b[6] == 0x1A.toByte() && b[7] == 0x0A.toByte()

    private fun isJpeg(b: ByteArray): Boolean =
        b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte()

    /** GIF87a / GIF89a */
    private fun isGif(b: ByteArray): Boolean =
        b.size >= 6 && text(b, 0, 3) == "GIF" &&
            (text(b, 3, 3) == "87a" || text(b, 3, 3) == "89a")

    /**
     * WebP2 容器：RIFF 头 + 四字符码 `WP2 `（与 WebP 的 `WEBP` 区分）。
     * 只做识别，解码器目前不存在。
     */
    private fun isWebp2(b: ByteArray): Boolean =
        b.size >= 12 && text(b, 0, 4) == "RIFF" && text(b, 8, 4) == "WP2 "

    private fun isWebp(b: ByteArray): Boolean =
        text(b, 0, 4) == "RIFF" && text(b, 8, 4) == "WEBP"

    /**
     * JPEG XL 两种封装：
     * · 裸码流：FF 0A
     * · 容器盒：00 00 00 0C 'JXL ' 0D 0A 87 0A
     */
    private fun isJxl(b: ByteArray): Boolean {
        if (b[0] == 0xFF.toByte() && b[1] == 0x0A.toByte()) return true
        if (b.size >= 12 && b[4] == 'J'.code.toByte() && b[5] == 'X'.code.toByte() &&
            b[6] == 'L'.code.toByte() && b[7] == ' '.code.toByte()
        ) {
            return true
        }
        return false
    }

    /**
     * JPEG XR（HD Photo / Windows Media Photo，ITU-T T.832 / ISO/IEC 29199-2）：
     * 魔数 `49 49 BC 01`（前两字节与小端 TIFF 同为 `II`，必须在 `isTiff` 之前判定）。
     */
    private fun isJxr(b: ByteArray): Boolean =
        b.size >= 8 &&
            (b[0].toInt() and 0xFF) == 0x49 &&
            (b[1].toInt() and 0xFF) == 0x49 &&
            (b[2].toInt() and 0xFF) == 0xBC &&
            (b[3].toInt() and 0xFF) == 0x01

    private fun isTiff(b: ByteArray): Boolean {
        if (b.size < 4) return false
        // 小端 II*\0 / 大端 MM\0*；BigTIFF 是 II+\0 / MM\0+（42 / 43）
        val b0 = b[0].toInt() and 0xFF
        val b1 = b[1].toInt() and 0xFF
        val little = b0 == 0x49 && b1 == 0x49
        val big = b0 == 0x4D && b1 == 0x4D
        if (!little && !big) return false
        val magic = if (little) {
            (b[2].toInt() and 0xFF) or ((b[3].toInt() and 0xFF) shl 8)
        } else {
            ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
        }
        return magic == 42 || magic == 43
    }

    /** Fujifilm RAF：`FUJIFILMCCD-RAW` */
    private fun isRaf(b: ByteArray): Boolean =
        b.size >= 15 && text(b, 0, 15) == "FUJIFILMCCD-RAW"

    /** Sigma X3F：`FOVb` */
    private fun isX3f(b: ByteArray): Boolean =
        b.size >= 4 && text(b, 0, 4) == "FOVb"

    /** Olympus ORF：`IIRO` / `IIRS` / `MMOR` */
    private fun isOrf(b: ByteArray): Boolean {
        if (b.size < 4) return false
        val b0 = b[0].toInt() and 0xFF
        val b1 = b[1].toInt() and 0xFF
        val b2 = b[2].toInt() and 0xFF
        val b3 = b[3].toInt() and 0xFF
        return (b0 == 0x49 && b1 == 0x49 && b2 == 0x52 && (b3 == 0x4F || b3 == 0x53)) ||
            (b0 == 0x4D && b1 == 0x4D && b2 == 0x4F && b3 == 0x52)
    }

    /** Panasonic RW2：`IIU\0` */
    private fun isRw2(b: ByteArray): Boolean {
        if (b.size < 4) return false
        return (b[0].toInt() and 0xFF) == 0x49 && (b[1].toInt() and 0xFF) == 0x49 &&
            (b[2].toInt() and 0xFF) == 0x55 && (b[3].toInt() and 0xFF) == 0x00
    }

    /** BMP：`BM` + DIB 头长度（12/40/52/56/64/108/124） */
    private fun isBmp(b: ByteArray): Boolean {
        if (b.size < 18) return false
        if (b[0] != 'B'.code.toByte() || b[1] != 'M'.code.toByte()) return false
        val dib = (b[14].toInt() and 0xFF) or ((b[15].toInt() and 0xFF) shl 8) or
            ((b[16].toInt() and 0xFF) shl 16) or ((b[17].toInt() and 0xFF) shl 24)
        return dib in setOf(12, 40, 52, 56, 64, 108, 124)
    }

    /** ICO：00 00 01 00 + 目录条目数（1..256）+ 至少 6 + count * 16 字节 */
    private fun isIco(b: ByteArray): Boolean {
        if (b.size < 22) return false
        if (b[0] != 0.toByte() || b[1] != 0.toByte() || b[2] != 1.toByte() || b[3] != 0.toByte()) {
            return false
        }
        val count = (b[4].toInt() and 0xFF) or ((b[5].toInt() and 0xFF) shl 8)
        return count in 1..256 && b.size >= 6 + count * 16
    }

    /** SVG 是文本：跳过 BOM / 空白 / XML 声明 / 注释 / DOCTYPE，再找 `<svg` */
    private fun isSvg(b: ByteArray): Boolean {
        val limit = minOf(b.size, HEAD_SCAN)
        var i = 0
        // UTF-8 BOM
        if (limit > 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte()) i = 3
        while (i < limit) {
            val c = b[i].toInt() and 0xFF
            when {
                c == 0x20 || c == 0x09 || c == 0x0A || c == 0x0D -> i++
                // <!-- 注释 -->
                c == '<'.code && i + 3 < limit && b[i + 1] == '!'.code.toByte() &&
                    b[i + 2] == '-'.code.toByte() && b[i + 3] == '-'.code.toByte() -> {
                    val end = indexOf(b, "-->".toByteArray(), i + 4, limit)
                    i = if (end < 0) limit else end + 3
                }
                // <!DOCTYPE ...>
                c == '<'.code && i + 1 < limit && b[i + 1] == '!'.code.toByte() -> {
                    val end = indexOf(b, ">".toByteArray(), i + 2, limit)
                    i = if (end < 0) limit else end + 1
                }
                // <?xml ... ?>
                c == '<'.code && i + 1 < limit && b[i + 1] == '?'.code.toByte() -> {
                    val end = indexOf(b, "?>".toByteArray(), i + 2, limit)
                    i = if (end < 0) limit else end + 2
                }
                c == '<'.code -> {
                    // 真正的根标签：<svg 或 <SVG
                    return i + 4 <= limit && text(b, i + 1, 3).equals("svg", true)
                }
                else -> return false
            }
        }
        return false
    }

    private fun indexOf(b: ByteArray, needle: ByteArray, from: Int, to: Int): Int {
        var i = from
        while (i + needle.size <= to) {
            var ok = true
            for (k in needle.indices) {
                if (b[i + k] != needle[k]) {
                    ok = false
                    break
                }
            }
            if (ok) return i
            i++
        }
        return -1
    }

    private fun text(b: ByteArray, offset: Int, length: Int): String {
        if (offset + length > b.size) return ""
        return String(b, offset, length, Charsets.US_ASCII)
    }
}
