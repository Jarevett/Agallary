package com.agallary.meta

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.agallary.decode.AvifProbe
import com.agallary.model.ImageMeta
import com.agallary.model.MetaRow
import com.agallary.util.AppLog
import com.agallary.util.UriIo
import java.io.ByteArrayInputStream
import kotlin.math.roundToInt

/**
 * 元数据提取（需求④）。
 * 先试系统 ExifInterface，读不到再走自研 ISO-BMFF / TIFF 解析兜底。
 * 所有字段都是"有则显示，无则隐藏"，不抛异常。
 */
class MetaExtractor(private val context: Context) {

    /**
     * 收集元数据。
     *
     * 注意：文件名/大小/av1C 解析结果都由调用方传入。
     * 这些信息在打开图片时已经取过一次，这里再查/再扫一遍纯属重复开销
     * （每查一次文件名都是一次跨进程查询，每次扫 av1C 都是 O(文件大小)）。
     */
    fun collect(
        uri: Uri,
        bytes: ByteArray,
        name: String,
        sizeBytes: Long,
        bitmap: Bitmap?,
        decodedBy: String,
        fallbackReason: String? = null,
        sourceSize: Pair<Int, Int>? = null,
        av1: AvifProbe.Av1Config? = null
    ): ImageMeta {
        val size = sizeBytes.takeIf { it > 0 } ?: bytes.size.toLong()
        val width = bitmap?.width ?: 0
        val height = bitmap?.height ?: 0

        val fileRows = buildList {
            add(MetaRow("文件名", name))
            add(MetaRow("文件大小", UriIo.humanSize(size)))
            add(MetaRow("格式", detectFormat(bytes)))
            add(MetaRow("存储位置", uri.toString()))
        }

        val imageRows = buildList {
            if (width > 0 && height > 0) {
                val scaled = sourceSize != null &&
                    (sourceSize.first != width || sourceSize.second != height)
                if (scaled) {
                    // 超大图会被缩放解码，这里把原始尺寸也写出来，避免看起来"图变小了"
                    add(MetaRow("原始分辨率", "${sourceSize!!.first} × ${sourceSize.second}"))
                    add(MetaRow("显示分辨率", "$width × $height"))
                } else {
                    add(MetaRow("分辨率", "$width × $height"))
                }
                val sourceW = sourceSize?.first ?: width
                val sourceH = sourceSize?.second ?: height
                val mp = sourceW.toDouble() * sourceH.toDouble() / 1_000_000.0
                add(MetaRow("像素", String.format("%.1f MP", mp)))
            }
            // 源文件的编码能力（读 av1C）：档次 / 位深 / 色度 / 透明通道
            if (av1 != null) {
                add(MetaRow("编码档次", av1.profileName))
                add(
                    MetaRow(
                        "源位深",
                        "${av1.bitDepth} bit" + if (av1.isAdvanced) "（Advanced Profile）" else ""
                    )
                )
                add(MetaRow("色度采样", av1.chroma))
                add(MetaRow("透明通道", if (av1.hasAlpha) "有（Alpha 辅助图）" else "无"))
            }
            add(MetaRow("输出格式", bitDepthLabel(bitmap)))
            bitmap?.colorSpace?.let { cs ->
                add(
                    MetaRow(
                        "色彩空间",
                        cs.name + if (cs.isWideGamut) "（广色域）" else ""
                    )
                )
            }
            add(MetaRow("解码方式", decodedBy))
            // 原生通道为什么没用上/为什么被替换，直接展示出来，方便判断
            fallbackReason?.let { add(MetaRow("解码说明", it)) }
        }

        val tiff = extractTiff(bytes)
        AppLog.d(
            "元数据解析：" + if (tiff == null || tiff.isEmpty) {
                "没有可用的 EXIF 信息"
            } else {
                "EXIF 有（机型=${tiff.model ?: "-"}，拍摄时间=${tiff.dateTimeOriginal ?: "-"}，" +
                    "GPS=${if (tiff.latitude != null) "有" else "无"}）"
            }
        )

        val captureRows = buildList {
            if (tiff != null) {
                (tiff.dateTimeOriginal ?: tiff.dateTime)?.let { add(MetaRow("拍摄时间", prettyDate(it))) }
                val device = listOfNotNull(tiff.make, tiff.model)
                    .joinToString(" ")
                    .trim()
                    .takeIf { it.isNotEmpty() }
                device?.let { add(MetaRow("设备", it)) }
                tiff.lensModel?.let { add(MetaRow("镜头", it)) }

                val exposure = buildList {
                    tiff.exposureTime?.let { add(it) }
                    tiff.fNumber?.let { add("f/$it") }
                    tiff.iso?.let { add("ISO $it") }
                    tiff.focalLength?.let { add("${it}mm") }
                    tiff.focalLength35?.let { if (!containsFocal(tiff.focalLength)) add("等效 ${it}mm") }
                }.joinToString(" · ")
                if (exposure.isNotBlank()) add(MetaRow("曝光", exposure))

                tiff.software?.let { add(MetaRow("软件", it)) }
            }
        }

        val locationRows = buildList {
            val lat = tiff?.latitude
            val lon = tiff?.longitude
            if (lat != null && lon != null && (lat != 0.0 || lon != 0.0)) {
                add(MetaRow("经纬度", String.format("%.6f, %.6f", lat, lon)))
                add(MetaRow("来源", "图片内嵌 EXIF（应用不申请定位权限）"))
            }
        }

        return ImageMeta(
            fileRows = fileRows,
            imageRows = imageRows,
            captureRows = captureRows,
            locationRows = locationRows,
            latitude = tiff?.latitude?.takeIf { it != 0.0 },
            longitude = tiff?.longitude?.takeIf { it != 0.0 }
        )
    }

    private fun containsFocal(focal: String?): Boolean = focal != null

    private fun prettyDate(raw: String): String {
        // Exif 格式：2026:09:12 14:33:08 → 2026-09-12 14:33:08
        return if (raw.length >= 19 && raw[4] == ':' && raw[7] == ':') {
            raw.substring(0, 4) + "-" + raw.substring(5, 7) + "-" + raw.substring(8, 10) + raw.substring(10)
        } else {
            raw
        }
    }

    private fun bitDepthLabel(bitmap: Bitmap?): String = when (bitmap?.config) {
        Bitmap.Config.RGBA_F16 -> "16 bit 浮点（支持 10/12bit 宽色深）"
        Bitmap.Config.RGBA_1010102 -> "10 bit"
        null -> "未知"
        else -> "8 bit"
    }

    private fun detectFormat(bytes: ByteArray): String {
        if (bytes.size > 12) {
            val boxType = String(bytes, 4, 4, Charsets.US_ASCII)
            if (boxType == "ftyp") {
                val brand = String(bytes, 8, 4, Charsets.US_ASCII)
                return when {
                    brand.startsWith("avif") -> "AVIF"
                    brand.startsWith("avis") -> "AVIF（序列）"
                    brand.startsWith("heic") || brand.startsWith("mif1") -> "HEIF"
                    else -> "ISO-BMFF（$brand）"
                }
            }
            if (bytes[0].toInt() == 0xFF && bytes[1].toInt() == 0xD8) return "JPEG"
            if (bytes[0].toInt() == 0x89 && bytes[1].toInt() == 0x50) return "PNG"
        }
        return "未知"
    }

    /** 两条路都试，能读到多少算多少 */
    private fun extractTiff(bytes: ByteArray): TiffData? {
        // 路线 1：系统 ExifInterface（对 JPEG/HEIF 有效，AVIF 视系统版本而定）
        val fromSystem = runCatching {
            val exif = ExifInterface(ByteArrayInputStream(bytes))
            val latLong = runCatching { exif.latLong }.getOrNull()
            TiffData(
                make = exif.getAttribute(ExifInterface.TAG_MAKE),
                model = exif.getAttribute(ExifInterface.TAG_MODEL),
                software = exif.getAttribute(ExifInterface.TAG_SOFTWARE),
                dateTime = exif.getAttribute(ExifInterface.TAG_DATETIME),
                dateTimeOriginal = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL),
                exposureTime = exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME)?.let { formatShutter(it) },
                fNumber = exif.getAttribute(ExifInterface.TAG_F_NUMBER)?.let { formatFNumber(it) },
                iso = exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY),
                focalLength = exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH)?.let { formatFocal(it) },
                focalLength35 = exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM),
                lensModel = exif.getAttribute(ExifInterface.TAG_LENS_MODEL),
                latitude = latLong?.getOrNull(0),
                longitude = latLong?.getOrNull(1)
            )
        }.getOrNull()

        if (fromSystem != null && !fromSystem.isEmpty) return fromSystem

        // 路线 2：自研 AVIF 容器解析 → TIFF 读取
        val payload = IsoBmffExif.findExifPayload(bytes) ?: return fromSystem
        val parsed = TiffReader.parse(payload) ?: return fromSystem
        return parsed
    }

    private fun formatShutter(raw: String): String? {
        val v = raw.toDoubleOrNull() ?: return raw
        return if (v > 0 && v < 1) "1/${(1 / v).roundToInt()}s" else String.format("%.1fs", v)
    }

    private fun formatFNumber(raw: String): String? {
        val v = raw.toDoubleOrNull() ?: return raw
        return String.format("%.1f", v)
    }

    private fun formatFocal(raw: String): String? {
        val v = raw.toDoubleOrNull() ?: return raw
        return String.format("%.0f", v)
    }
}
