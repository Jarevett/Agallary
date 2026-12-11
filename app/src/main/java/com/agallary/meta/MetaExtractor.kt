package com.agallary.meta

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.agallary.R
import com.agallary.decode.AvifProbe
import com.agallary.decode.HeifProbe
import com.agallary.decode.JxlProbe
import com.agallary.decode.JxrProbe
import com.agallary.format.FormatSniffer
import com.agallary.format.ImageFormat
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
        av1: AvifProbe.Av1Config? = null,
        knownFormat: ImageFormat? = null,
        elapsedMs: Long? = null
    ): ImageMeta {
        val tiff = extractTiff(bytes)
        AppLog.d(
            "元数据解析：" + if (tiff == null || tiff.isEmpty) {
                "没有可用的 EXIF 信息"
            } else {
                "EXIF 有（机型=${tiff.model ?: "-"}，拍摄时间=${tiff.dateTimeOriginal ?: "-"}，" +
                    "GPS=${if (tiff.latitude != null) "有" else "无"}）"
            }
        )
        val bitmapCs = bitmap?.colorSpace
        val labels = MetaLabels.from(context)
        return collectPure(
            uriString = uri.toString(),
            bytes = bytes,
            name = name,
            sizeBytes = sizeBytes,
            bitmapWidth = bitmap?.width ?: 0,
            bitmapHeight = bitmap?.height ?: 0,
            outputDepthLabel = bitmap?.let { bitDepthLabel(it, labels) },
            colorSpaceName = bitmapCs?.name,
            colorSpaceWideGamut = bitmapCs?.isWideGamut == true,
            decodedBy = decodedBy,
            fallbackReason = fallbackReason,
            sourceSize = sourceSize,
            av1 = av1,
            knownFormat = knownFormat,
            elapsedMs = elapsedMs,
            tiff = tiff,
            labels = labels
        )
    }

    /**
     * 零整文件堆拷贝流式元数据收集：
     * - 通过 `ExifInterface(UriIo.openForRead(...))` 流式解析全部 EXIF / 拍摄参数 / GPS（绝不读几十 MB 进堆）；
     * - 只预读至多 256 KB 头部切片供格式嗅探、HDR (PQ/HLG/BT.2020/P3) 与 av1C / IsoBmffExif 兜底。
     */
    fun collectStreaming(
        uri: Uri,
        name: String,
        sizeBytes: Long,
        bitmap: Bitmap?,
        decodedBy: String,
        fallbackReason: String? = null,
        sourceSize: Pair<Int, Int>? = null,
        av1: AvifProbe.Av1Config? = null,
        knownFormat: ImageFormat? = null,
        elapsedMs: Long? = null
    ): ImageMeta {
        val headerBytes = runCatching {
            UriIo.openForRead(context, uri)?.use { input ->
                readHeaderSlice(input, 256 * 1024)
            }
        }.getOrNull() ?: ByteArray(0)

        val startedMs = android.os.SystemClock.elapsedRealtime()
        val tiff = extractTiffStreaming(uri, headerBytes, knownFormat)
        val isRawLike = knownFormat == ImageFormat.RAW || knownFormat == ImageFormat.TIFF ||
            FormatSniffer.detect(headerBytes).let { it == ImageFormat.RAW || it == ImageFormat.TIFF }
        if (isRawLike) {
            val elapsed = (android.os.SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(0L)
            AppLog.i(
                "[RAW] exif_parsed format=${displayFormatLabel(knownFormat ?: FormatSniffer.detect(headerBytes), headerBytes)} " +
                    "fields=${tiff?.populatedFieldCount() ?: 0} make=${tiff?.make ?: "-"} model=${tiff?.model ?: "-"} " +
                    "iso=${tiff?.iso ?: "-"} ms=$elapsed name=$name"
            )
        }
        val bitmapCs = bitmap?.colorSpace
        val labels = MetaLabels.from(context)
        return collectPure(
            uriString = uri.toString(),
            bytes = headerBytes,
            name = name,
            sizeBytes = sizeBytes,
            bitmapWidth = bitmap?.width ?: 0,
            bitmapHeight = bitmap?.height ?: 0,
            outputDepthLabel = bitmap?.let { bitDepthLabel(it, labels) },
            colorSpaceName = bitmapCs?.name,
            colorSpaceWideGamut = bitmapCs?.isWideGamut == true,
            decodedBy = decodedBy,
            fallbackReason = fallbackReason,
            sourceSize = sourceSize,
            av1 = av1,
            knownFormat = knownFormat,
            elapsedMs = elapsedMs,
            tiff = tiff,
            labels = labels
        )
    }

    private fun readHeaderSlice(input: java.io.InputStream, maxBytes: Int): ByteArray {
        val out = ByteArray(maxBytes)
        var off = 0
        while (off < maxBytes) {
            val n = input.read(out, off, maxBytes - off)
            if (n <= 0) break
            off += n
        }
        return if (off == maxBytes) out else out.copyOf(off)
    }

    private fun extractTiffStreaming(uri: Uri, headerBytes: ByteArray, knownFormat: ImageFormat? = null): TiffData? {
        val fmt = knownFormat?.takeIf { it != ImageFormat.UNKNOWN } ?: FormatSniffer.detect(headerBytes)
        val preferRawParser = fmt == ImageFormat.RAW || fmt == ImageFormat.TIFF

        var fromRaw: TiffData? = null
        var fromSystem: TiffData? = null

        val pfd = RawExifParser.openReadPfd(context, uri)
        if (pfd != null) {
            runCatching {
                pfd.use { descriptor ->
                    if (preferRawParser) {
                        fromRaw = runCatching {
                            java.io.FileInputStream(descriptor.fileDescriptor).channel.use { ch ->
                                val sz = ch.size()
                                if (sz >= 16L) RawExifParser.parse(ch, sz) else null
                            }
                        }.getOrNull()
                    }
                    // 对 seekable FileDescriptor 使用系统 ExifInterface（比非 seekable InputStream 对 RAW/DNG 稳定且快）
                    val pfdForExif = RawExifParser.openReadPfd(context, uri)
                    if (pfdForExif != null) {
                        fromSystem = runCatching {
                            pfdForExif.use { exifFd -> readExifInterface(ExifInterface(exifFd.fileDescriptor)) }
                        }.getOrNull()
                    }
                }
            }
        } else {
            fromSystem = runCatching {
                UriIo.openForRead(context, uri)?.use { stream ->
                    readExifInterface(ExifInterface(stream))
                }
            }.getOrNull()
            if (preferRawParser && headerBytes.isNotEmpty()) {
                fromRaw = RawExifParser.parse(headerBytes)
            }
        }

        val merged = when {
            preferRawParser && fromRaw != null -> fromRaw!!.merge(fromSystem)
            fromSystem != null && !fromSystem!!.isEmpty -> fromSystem!!.merge(fromRaw)
            fromRaw != null -> fromRaw
            else -> null
        }
        if (merged != null && !merged.isEmpty) return merged

        if (fmt == ImageFormat.JXR && headerBytes.isNotEmpty()) {
            JxrProbe.parse(headerBytes)?.toTiffData()?.takeIf { !it.isEmpty }?.let { return it }
        }

        if (headerBytes.isNotEmpty()) {
            val payload = IsoBmffExif.findExifPayload(headerBytes)
            if (payload != null) {
                TiffReader.parse(payload)?.takeIf { !it.isEmpty }?.let { return it }
            }
            RawExifParser.parse(headerBytes)?.takeIf { !it.isEmpty }?.let { return it }
        }
        return merged
    }

    private fun readExifInterface(exif: ExifInterface): TiffData {
        val latLong = runCatching { exif.latLong }.getOrNull()
        val bias = exif.getAttribute(ExifInterface.TAG_EXPOSURE_BIAS_VALUE)
            ?.let { parseRationalOrDouble(it) }
            ?.takeIf { it.isFinite() && kotlin.math.abs(it) <= 20.0 }
            ?.let { RawExifParser.formatExposureBiasValue(it) }
        val wb = exif.getAttributeInt(ExifInterface.TAG_WHITE_BALANCE, -1)
            .takeIf { it >= 0 }
            ?.let { RawExifParser.formatWhiteBalance(it) }
        val metering = exif.getAttributeInt(ExifInterface.TAG_METERING_MODE, -1)
            .takeIf { it >= 0 }
            ?.let { RawExifParser.formatMeteringMode(it) }
        val flash = exif.getAttributeInt(ExifInterface.TAG_FLASH, -1)
            .takeIf { it >= 0 }
            ?.let { RawExifParser.formatFlash(it) }
        return TiffData(
            make = exif.getAttribute(ExifInterface.TAG_MAKE),
            model = exif.getAttribute(ExifInterface.TAG_MODEL),
            software = exif.getAttribute(ExifInterface.TAG_SOFTWARE),
            dateTime = exif.getAttribute(ExifInterface.TAG_DATETIME),
            dateTimeOriginal = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                ?: exif.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED),
            exposureTime = exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME)?.let { formatShutter(it) },
            fNumber = exif.getAttribute(ExifInterface.TAG_F_NUMBER)?.let { formatFNumber(it) },
            iso = exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)
                ?: exif.getAttribute(ExifInterface.TAG_ISO_SPEED),
            focalLength = exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH)?.let { formatFocal(it) },
            focalLength35 = exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM),
            lensModel = exif.getAttribute(ExifInterface.TAG_LENS_MODEL),
            latitude = latLong?.getOrNull(0),
            longitude = latLong?.getOrNull(1),
            exposureBias = bias,
            whiteBalance = wb,
            meteringMode = metering,
            flash = flash,
            orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0)
        )
    }

    private fun bitDepthLabel(bitmap: Bitmap, labels: MetaLabels): String = when (bitmap.config) {
        Bitmap.Config.RGBA_F16 -> labels.outputF16
        Bitmap.Config.RGBA_1010102 -> "10 bit"
        else -> "8 bit"
    }

    internal data class MetaLabels(
        val fileName: String = "文件名",
        val fileSize: String = "文件大小",
        val format: String = "格式",
        val locationPath: String = "存储位置",
        val resolution: String = "分辨率",
        val megapixels: String = "像素",
        val codecProfile: String = "编码档次",
        val sourceDepth: String = "源位深",
        val chroma: String = "色度采样",
        val alpha: String = "透明通道",
        val alphaYes: String = "有（Alpha 辅助图）",
        val alphaNo: String = "无",
        val outputFormat: String = "输出格式",
        val outputF16: String = "16 bit 浮点（支持 10/12bit 宽色深）",
        val floatSuffix: String = " 浮点",
        val colorSpace: String = "色彩空间",
        val wideGamut: String = "广色域",
        val hdrLuminance: String = "HDR 亮度",
        val hdrPeakFmt: String = "峰值 %1\$d nits",
        val hdrAvgFmt: String = "平均 %1\$d nits",
        val decodeMethod: String = "解码方式",
        val decodeTime: String = "解码耗时",
        val decodeNote: String = "解码说明",
        val decodeHw: String = "硬件解码",
        val decodeSw: String = "软件解码",
        val decodeTiled: String = "区域切块解码",
        val decodeAnimated: String = "动图解码",
        val decodeFailed: String = "解码失败",
        val noteTiled512: String = "按需切块（512px 瓦片）",
        val noteLargePreview: String = "超大文件预览（2048px）",
        val captureTime: String = "拍摄时间",
        val device: String = "设备",
        val lens: String = "镜头",
        val focalLength: String = "焦段",
        val focalEquivFmt: String = "%1\$smm（等效 %2\$smm）",
        val focalEquivOnlyFmt: String = "等效 %1\$smm",
        val exposure: String = "曝光",
        val exposureBias: String = "曝光补偿",
        val whiteBalance: String = "白平衡",
        val metering: String = "测光模式",
        val flash: String = "闪光灯",
        val software: String = "软件",
        val coordinates: String = "经纬度",
        val wbAuto: String = "自动",
        val wbManual: String = "手动",
        val meterAvg: String = "平均测光",
        val meterCenter: String = "中央重点测光",
        val meterSpot: String = "点测光",
        val meterMultiSpot: String = "多点测光",
        val meterPattern: String = "评价测光",
        val meterPartial: String = "局部测光",
        val flashFired: String = "已闪光",
        val flashOff: String = "未闪光",
        val useCjkParens: Boolean = true
    ) {
        fun wrapParen(inner: String): String = if (useCjkParens) "（$inner）" else " ($inner)"

        fun translateDecodeMethod(raw: String): String = when (raw) {
            "区域切块解码" -> decodeTiled
            "硬件解码" -> decodeHw
            "软件解码" -> decodeSw
            "动图解码" -> decodeAnimated
            "解码失败" -> decodeFailed
            else -> raw
        }

        fun translateDecodeNote(raw: String): String = when (raw) {
            "按需切块（512px 瓦片）" -> noteTiled512
            "超大文件预览（2048px）" -> noteLargePreview
            else -> raw
        }

        fun translateWhiteBalance(raw: String): String = when (raw) {
            "自动" -> wbAuto
            "手动" -> wbManual
            else -> raw
        }

        fun translateMeteringMode(raw: String): String = when (raw) {
            "平均测光" -> meterAvg
            "中央重点测光" -> meterCenter
            "点测光" -> meterSpot
            "多点测光" -> meterMultiSpot
            "评价测光" -> meterPattern
            "局部测光" -> meterPartial
            else -> raw
        }

        fun translateFlash(raw: String): String = when (raw) {
            "已闪光" -> flashFired
            "未闪光" -> flashOff
            else -> raw
        }

        fun formatFocal(actual: String?, eq35: String?): String? = when {
            actual != null && eq35 != null && actual != eq35 -> String.format(java.util.Locale.US, focalEquivFmt, actual, eq35)
            actual != null -> "${actual}mm"
            eq35 != null -> String.format(java.util.Locale.US, focalEquivOnlyFmt, eq35)
            else -> null
        }

        companion object {
            val DEFAULT = MetaLabels()

            fun from(context: Context): MetaLabels {
                val lang = context.resources.configuration.locales[0]?.language?.lowercase(java.util.Locale.ROOT).orEmpty()
                return MetaLabels(
                    fileName = context.getString(R.string.media_meta_filename),
                    fileSize = context.getString(R.string.media_meta_filesize),
                    format = context.getString(R.string.media_meta_format),
                    locationPath = context.getString(R.string.media_meta_location_path),
                    resolution = context.getString(R.string.media_meta_resolution),
                    megapixels = context.getString(R.string.media_meta_megapixels),
                    codecProfile = context.getString(R.string.media_meta_codec_profile),
                    sourceDepth = context.getString(R.string.media_meta_source_depth),
                    chroma = context.getString(R.string.media_meta_chroma),
                    alpha = context.getString(R.string.media_meta_alpha),
                    alphaYes = context.getString(R.string.media_meta_alpha_yes),
                    alphaNo = context.getString(R.string.media_meta_alpha_no),
                    outputFormat = context.getString(R.string.media_meta_output_format),
                    outputF16 = context.getString(R.string.media_meta_output_f16),
                    floatSuffix = context.getString(R.string.media_meta_float_suffix),
                    colorSpace = context.getString(R.string.media_meta_color_space),
                    wideGamut = context.getString(R.string.media_meta_wide_gamut),
                    hdrLuminance = context.getString(R.string.media_meta_hdr_luminance),
                    hdrPeakFmt = context.getString(R.string.media_meta_hdr_peak),
                    hdrAvgFmt = context.getString(R.string.media_meta_hdr_avg),
                    decodeMethod = context.getString(R.string.media_meta_decode_method),
                    decodeTime = context.getString(R.string.media_meta_decode_time),
                    decodeNote = context.getString(R.string.media_meta_decode_note),
                    decodeHw = context.getString(R.string.media_decode_hw),
                    decodeSw = context.getString(R.string.media_decode_sw),
                    decodeTiled = context.getString(R.string.media_meta_decode_tiled),
                    decodeAnimated = context.getString(R.string.media_meta_decode_animated),
                    decodeFailed = context.getString(R.string.media_decode_failed),
                    noteTiled512 = context.getString(R.string.media_meta_note_tiled_512),
                    noteLargePreview = context.getString(R.string.media_meta_note_large_preview),
                    captureTime = context.getString(R.string.media_meta_capture_time),
                    device = context.getString(R.string.media_meta_device),
                    lens = context.getString(R.string.media_meta_lens),
                    focalLength = context.getString(R.string.media_meta_focal_length),
                    focalEquivFmt = context.getString(R.string.media_meta_focal_equiv),
                    focalEquivOnlyFmt = context.getString(R.string.media_meta_focal_equiv_only),
                    exposure = context.getString(R.string.media_meta_exposure),
                    exposureBias = context.getString(R.string.media_meta_exposure_bias),
                    whiteBalance = context.getString(R.string.media_meta_white_balance),
                    metering = context.getString(R.string.media_meta_metering),
                    flash = context.getString(R.string.media_meta_flash),
                    software = context.getString(R.string.media_meta_software),
                    coordinates = context.getString(R.string.media_meta_coordinates),
                    wbAuto = context.getString(R.string.media_meta_wb_auto),
                    wbManual = context.getString(R.string.media_meta_wb_manual),
                    meterAvg = context.getString(R.string.media_meta_meter_avg),
                    meterCenter = context.getString(R.string.media_meta_meter_center),
                    meterSpot = context.getString(R.string.media_meta_meter_spot),
                    meterMultiSpot = context.getString(R.string.media_meta_meter_multi_spot),
                    meterPattern = context.getString(R.string.media_meta_meter_pattern),
                    meterPartial = context.getString(R.string.media_meta_meter_partial),
                    flashFired = context.getString(R.string.media_meta_flash_fired),
                    flashOff = context.getString(R.string.media_meta_flash_off),
                    useCjkParens = lang == "zh" || lang == "ja"
                )
            }
        }
    }

    companion object {
        internal fun collectPure(
            uriString: String,
            bytes: ByteArray,
            name: String,
            sizeBytes: Long,
            bitmapWidth: Int,
            bitmapHeight: Int,
            outputDepthLabel: String?,
            colorSpaceName: String?,
            colorSpaceWideGamut: Boolean,
            decodedBy: String,
            fallbackReason: String? = null,
            sourceSize: Pair<Int, Int>? = null,
            av1: AvifProbe.Av1Config? = null,
            knownFormat: ImageFormat? = null,
            elapsedMs: Long? = null,
            tiff: TiffData? = null,
            labels: MetaLabels = MetaLabels.DEFAULT
        ): ImageMeta {
            val size = sizeBytes.takeIf { it > 0 } ?: bytes.size.toLong()
            val sniffed = FormatSniffer.detect(bytes)
            val fmt = knownFormat?.takeIf { it != ImageFormat.UNKNOWN } ?: sniffed

            val fileRows = buildList {
                add(MetaRow(labels.fileName, name))
                add(MetaRow(labels.fileSize, UriIo.humanSize(size)))
                add(MetaRow(labels.format, displayFormatLabel(fmt, bytes)))
                add(MetaRow(labels.locationPath, uriString))
            }

            val resolvedAv1 = av1 ?: if (fmt == ImageFormat.AVIF) AvifProbe.av1Config(bytes) else null
            val avifColor = if (fmt == ImageFormat.AVIF) AvifProbe.colorInfo(bytes) else null
            val heifInfo = if (fmt == ImageFormat.HEIF) HeifProbe.parse(bytes) else null
            val jxlInfo = if (fmt == ImageFormat.JXL) JxlProbe.parse(bytes) else null
            val jxrInfo = if (fmt == ImageFormat.JXR) JxrProbe.parse(bytes) else null

            val imageRows = buildList {
                if (bitmapWidth > 0 && bitmapHeight > 0) {
                    val sourceW = sourceSize?.first?.takeIf { it > 0 } ?: bitmapWidth
                    val sourceH = sourceSize?.second?.takeIf { it > 0 } ?: bitmapHeight
                    add(MetaRow(labels.resolution, "$sourceW × $sourceH"))
                    val mp = sourceW.toDouble() * sourceH.toDouble() / 1_000_000.0
                    add(MetaRow(labels.megapixels, String.format(java.util.Locale.US, "%.1f MP", mp)))
                }
                // 源文件的编码能力（读 av1C）：档次 / 位深 / 色度 / 透明通道
                if (resolvedAv1 != null) {
                    add(MetaRow(labels.codecProfile, resolvedAv1.profileName))
                    add(
                        MetaRow(
                            labels.sourceDepth,
                            "${resolvedAv1.bitDepth} bit" + if (resolvedAv1.isAdvanced) labels.wrapParen("Advanced Profile") else ""
                        )
                    )
                    add(MetaRow(labels.chroma, resolvedAv1.chroma))
                    add(MetaRow(labels.alpha, if (resolvedAv1.hasAlpha) labels.alphaYes else labels.alphaNo))
                } else if (heifInfo != null && heifInfo.bitDepth > 8) {
                    add(MetaRow(labels.sourceDepth, "${heifInfo.bitDepth} bit"))
                } else if (jxlInfo != null && (jxlInfo.bitDepth > 8 || jxlInfo.isFloat)) {
                    add(MetaRow(labels.sourceDepth, "${jxlInfo.bitDepth} bit" + if (jxlInfo.isFloat) labels.floatSuffix else ""))
                } else if (jxrInfo != null) {
                    if (jxrInfo.bitsPerChannel > 8 || jxrInfo.isFloat) {
                        add(
                            MetaRow(
                                labels.sourceDepth,
                                "${jxrInfo.bitsPerChannel} bit" + if (jxrInfo.isFloat) labels.floatSuffix else ""
                            )
                        )
                    }
                    if (jxrInfo.hasAlpha) {
                        add(MetaRow(labels.alpha, labels.alphaYes))
                    }
                }
                if (outputDepthLabel != null) {
                    add(MetaRow(labels.outputFormat, outputDepthLabel))
                }
                val isPq = (heifInfo?.isPq == true) || (avifColor?.isPq == true) || (jxlInfo?.isPq == true)
                val isHlg = (heifInfo?.isHlg == true) || (avifColor?.isHlg == true) || (jxlInfo?.isHlg == true)
                val primaries = when {
                    heifInfo != null && heifInfo.colorPrimaries > 0 -> heifInfo.colorPrimaries
                    avifColor != null && avifColor.primaries > 0 -> avifColor.primaries
                    jxlInfo != null && (jxlInfo.isBt2020 || jxlInfo.isP3) -> jxlInfo.primaries
                    else -> 0
                }
                val gamutLabel = when (primaries) {
                    9 -> "BT.2020 · "
                    11, 12 -> "P3 · "
                    else -> ""
                }
                when {
                    colorSpaceName != null && colorSpaceName.contains("Perceptual Quantizer", ignoreCase = true) -> {
                        add(MetaRow(labels.colorSpace, colorSpaceName + if (colorSpaceWideGamut) labels.wrapParen(labels.wideGamut) else ""))
                    }
                    isPq -> {
                        add(MetaRow(labels.colorSpace, "Perceptual Quantizer Encoding" + labels.wrapParen("${gamutLabel}${labels.wideGamut}")))
                    }
                    isHlg -> {
                        add(MetaRow(labels.colorSpace, "Hybrid Log-Gamma (HLG)" + labels.wrapParen("${gamutLabel}${labels.wideGamut}")))
                    }
                    jxrInfo?.isHdr == true && colorSpaceName == null -> {
                        add(MetaRow(labels.colorSpace, "scRGB HDR" + labels.wrapParen(labels.wideGamut)))
                    }
                    colorSpaceName != null -> {
                        add(MetaRow(labels.colorSpace, colorSpaceName + if (colorSpaceWideGamut) labels.wrapParen(labels.wideGamut) else ""))
                    }
                }
                val maxCll = heifInfo?.maxCll?.takeIf { it > 0 } ?: avifColor?.maxCll ?: 0
                val maxFall = heifInfo?.maxFall?.takeIf { it > 0 } ?: avifColor?.maxFall ?: 0
                if (maxCll > 0) {
                    val peakText = String.format(java.util.Locale.US, labels.hdrPeakFmt, maxCll)
                    val avgText = if (maxFall > 0) " · " + String.format(java.util.Locale.US, labels.hdrAvgFmt, maxFall) else ""
                    add(MetaRow(labels.hdrLuminance, peakText + avgText))
                }
                add(MetaRow(labels.decodeMethod, labels.translateDecodeMethod(decodedBy)))
                elapsedMs?.let { add(MetaRow(labels.decodeTime, "${it}ms")) }
                // 原生通道为什么没用上/为什么被替换，直接展示出来，方便判断
                fallbackReason?.takeIf { it.isNotBlank() }?.let {
                    add(MetaRow(labels.decodeNote, labels.translateDecodeNote(it)))
                }
            }

            val captureRows = buildList {
                if (tiff != null) {
                    (tiff.dateTimeOriginal ?: tiff.dateTime)?.let { add(MetaRow(labels.captureTime, prettyDate(it))) }
                    val device = formatDeviceLabel(tiff.make, tiff.model)
                    device?.let { add(MetaRow(labels.device, it)) }
                    tiff.lensModel?.let { add(MetaRow(labels.lens, it)) }
                    val actualFocal = tiff.focalLength?.let { formatFocalNumber(it) }
                    val eq35Focal = tiff.focalLength35?.let { formatFocalNumber(it) }
                    labels.formatFocal(actualFocal, eq35Focal)?.let {
                        add(MetaRow(labels.focalLength, it))
                    }

                    val exposure = buildList {
                        tiff.exposureTime?.let { add(it) }
                        tiff.fNumber?.let { add("f/$it") }
                        tiff.iso?.let { add("ISO $it") }
                    }.joinToString(" · ")
                    if (exposure.isNotBlank()) add(MetaRow(labels.exposure, exposure))

                    tiff.exposureBias?.let { add(MetaRow(labels.exposureBias, it)) }
                    tiff.whiteBalance?.let { add(MetaRow(labels.whiteBalance, labels.translateWhiteBalance(it))) }
                    tiff.meteringMode?.let { add(MetaRow(labels.metering, labels.translateMeteringMode(it))) }
                    tiff.flash?.let { add(MetaRow(labels.flash, labels.translateFlash(it))) }
                    tiff.software?.let { add(MetaRow(labels.software, it)) }
                }
            }

            val locationRows = buildList {
                val lat = tiff?.latitude
                val lon = tiff?.longitude
                if (lat != null && lon != null && (lat != 0.0 || lon != 0.0)) {
                    add(MetaRow(labels.coordinates, String.format(java.util.Locale.US, "%.6f, %.6f", lat, lon)))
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

        internal fun resolveDecodeMethod(
            hasError: Boolean,
            isAnimated: Boolean,
            used: com.agallary.model.DecodeStrategy,
            format: ImageFormat?,
            sourceWidth: Int,
            sourceHeight: Int,
            hasTileDecoder: Boolean = false
        ): String = when {
            hasError -> "解码失败"
            isAnimated -> "动图解码"
            hasTileDecoder -> "区域切块解码"
            format != null &&
                (format == ImageFormat.AVIF || com.agallary.decode.TiledRegionDecoder.isFormatEligible(format)) &&
                com.agallary.decode.TiledRegionDecoder.needsTiling(sourceWidth, sourceHeight) -> "区域切块解码"
            used == com.agallary.model.DecodeStrategy.HARDWARE_DIRECT ||
                used == com.agallary.model.DecodeStrategy.NATIVE -> "硬件解码"
            else -> "软件解码"
        }

        internal fun displayFormatLabel(fmt: ImageFormat, bytes: ByteArray): String = when (fmt) {
            ImageFormat.TIFF -> when (com.agallary.decode.ImageRouter.classifyTiff(bytes)) {
                com.agallary.decode.ImageRouter.TiffKind.DNG -> "DNG"
                com.agallary.decode.ImageRouter.TiffKind.CAMERA_RAW -> "RAW"
                com.agallary.decode.ImageRouter.TiffKind.PLAIN_TIFF -> "TIFF"
            }
            else -> fmt.label
        }

        internal fun formatFocalDisplay(focalLength: String?, focalLength35: String?): String? {
            val actual = focalLength?.let { formatFocalNumber(it) }
            val eq35 = focalLength35?.let { formatFocalNumber(it) }
            return when {
                actual != null && eq35 != null && actual != eq35 -> "${actual}mm（等效 ${eq35}mm）"
                actual != null -> "${actual}mm"
                eq35 != null -> "等效 ${eq35}mm"
                else -> null
            }
        }

        internal fun parseRationalOrDouble(raw: String): Double? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            val slash = trimmed.indexOf('/')
            if (slash > 0 && slash < trimmed.lastIndex) {
                val num = trimmed.substring(0, slash).trim().toDoubleOrNull() ?: return null
                val den = trimmed.substring(slash + 1).trim().toDoubleOrNull() ?: return null
                if (den == 0.0) return null
                return num / den
            }
            return trimmed.toDoubleOrNull()
        }

        internal fun formatFocalNumber(raw: String): String? {
            val v = parseRationalOrDouble(raw) ?: return null
            if (!v.isFinite() || v <= 0.0) return null
            val roundedInt = v.roundToInt()
            return if (kotlin.math.abs(v - roundedInt) < 0.05) {
                roundedInt.toString()
            } else {
                String.format(java.util.Locale.US, "%.1f", v)
            }
        }

        internal fun formatDeviceLabel(make: String?, model: String?): String? {
            val mk = make?.trim().orEmpty()
            val md = model?.trim().orEmpty()
            if (mk.isEmpty() && md.isEmpty()) return null
            if (mk.isEmpty()) return md
            if (md.isEmpty()) return mk
            if (md.startsWith(mk, ignoreCase = true)) return md
            if (mk.startsWith(md, ignoreCase = true)) return mk
            // 处理 "NIKON CORPORATION" + "NIKON D3200" 等厂商名含尾缀导致的品牌重复
            val makeFirstWord = mk.substringBefore(' ').trim()
            if (makeFirstWord.length >= 3 && md.startsWith(makeFirstWord, ignoreCase = true)) {
                return md
            }
            return "$mk $md"
        }

        private fun prettyDate(raw: String): String {
            // Exif 格式：2026:09:12 14:33:08 → 2026-09-12 14:33:08
            return if (raw.length >= 19 && raw[4] == ':' && raw[7] == ':') {
                raw.substring(0, 4) + "-" + raw.substring(5, 7) + "-" + raw.substring(8, 10) + raw.substring(10)
            } else {
                raw
            }
        }
    }

    /** 多通道解析并合并：RAW/TIFF 走自研全兼容解析器 + 系统 ExifInterface 互补，AVIF/HEIC 兜底 IsoBmffExif */
    private fun extractTiff(bytes: ByteArray): TiffData? {
        val startedMs = android.os.SystemClock.elapsedRealtime()
        val sniffed = FormatSniffer.detect(bytes)
        val preferRawParser = sniffed == ImageFormat.RAW || sniffed == ImageFormat.TIFF

        val fromRaw = if (preferRawParser) RawExifParser.parse(bytes) else null
        val fromSystem = runCatching {
            readExifInterface(ExifInterface(ByteArrayInputStream(bytes)))
        }.getOrNull()

        val merged = when {
            preferRawParser && fromRaw != null -> fromRaw.merge(fromSystem)
            fromSystem != null && !fromSystem.isEmpty -> fromSystem.merge(fromRaw)
            fromRaw != null -> fromRaw
            else -> null
        }

        if (preferRawParser) {
            val elapsed = (android.os.SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(0L)
            AppLog.i(
                "[RAW] exif_parsed format=${displayFormatLabel(sniffed, bytes)} " +
                    "fields=${merged?.populatedFieldCount() ?: 0} make=${merged?.make ?: "-"} " +
                    "model=${merged?.model ?: "-"} iso=${merged?.iso ?: "-"} ms=$elapsed"
            )
        }

        if (merged != null && !merged.isEmpty) return merged

        if (sniffed == ImageFormat.JXR) {
            JxrProbe.parse(bytes)?.toTiffData()?.takeIf { !it.isEmpty }?.let { return it }
        }

        // 路线 2：自研 AVIF/HEIF 容器解析 → TIFF 读取
        val payload = IsoBmffExif.findExifPayload(bytes) ?: return fromSystem
        return TiffReader.parse(payload) ?: fromSystem
    }

    private fun formatShutter(raw: String): String? {
        val v = parseRationalOrDouble(raw) ?: return raw
        return if (v > 0 && v < 1) "1/${(1 / v).roundToInt()}s" else String.format(java.util.Locale.US, "%.1fs", v)
    }

    private fun formatFNumber(raw: String): String? {
        val v = parseRationalOrDouble(raw) ?: return raw
        return String.format(java.util.Locale.US, "%.1f", v)
    }

    private fun formatFocal(raw: String): String? = formatFocalNumber(raw) ?: raw
}
