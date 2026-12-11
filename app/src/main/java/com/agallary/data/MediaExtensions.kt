package com.agallary.data

/**
 * 全应用统一的媒体扩展名与非标准容器 MIME 白名单（Single Source of Truth）。
 *
 * 供以下模块共享：
 * - [MediaStoreRepo]（`media_type = 0` 系统未识别格式的兜底查询与 `kindOf`）；
 * - [FullScanner]（全盘扫描收录）；
 * - [com.agallary.util.ThumbnailFetcher]（缩略图分类）；
 * - [com.agallary.ui.GalleryViewModel]（外部「打开方式」Intent 三级精准分发）。
 *
 * **严格白名单原则**：绝不包含 `.pdf`、`.zip`、`.apk`、`.txt`、`.doc`、`.json`、`.xml` 等非媒体扩展名。
 */
object MediaExtensions {

    /** 相机 RAW 格式扩展名 */
    val RAW_IMAGE_EXTS: Set<String> = setOf(
        "dng", "cr2", "cr3", "nef", "nrw", "arw", "sr2",
        "raf", "orf", "rw2", "rwl", "pef", "srw", "x3f"
    )

    /** JPEG XR（HD Photo / Windows Media Photo）扩展名 */
    val JXR_IMAGE_EXTS: Set<String> = setOf("jxr", "wdp", "hdp")

    /** 全部支持的图片扩展名（含常规光栅、现代 HDR、JXR、矢量、TIFF、RAW） */
    val IMAGE_EXTS: Set<String> = setOf(
        "jpg", "jpeg", "jpe", "jfif",
        "png", "apng",
        "webp", "gif", "bmp", "ico",
        "heic", "heif", "hif", "avif",
        "jxl", "jxr", "wdp", "hdp",
        "tif", "tiff", "svg"
    ) + RAW_IMAGE_EXTS

    /** 全部支持的视频扩展名 */
    val VIDEO_EXTS: Set<String> = setOf(
        "mp4", "m4v", "mkv", "mov", "avi", "webm", "3gp", "3g2",
        "ts", "m2ts", "mts", "flv", "f4v",
        "rmvb", "rm", "vob", "mxf", "ogv", "asf", "wmv", "divx", "mpg", "mpeg"
    )

    /** 全部支持的音频扩展名 */
    val AUDIO_EXTS: Set<String> = setOf(
        "mp3", "flac", "wav", "ogg", "oga", "opus", "m4a", "aac", "amr", "wma",
        "mka", "ac3", "eac3", "dts", "thd", "mlp", "wv", "ape",
        "dsf", "dff", "aif", "aiff", "caf", "mid", "midi"
    )

    /** 常见视频容器（即便 MediaStore 误判为 `media_type = 2` 音频，也应强制纠正为视频，如 VVC MP4） */
    val VIDEO_OVERRIDE_EXTS: Set<String> = setOf(
        "mp4", "m4v", "mkv", "mov", "avi", "ts", "m2ts", "mts", "webm",
        "flv", "f4v", "rmvb", "rm", "vob", "mxf", "ogv", "asf", "wmv", "mpg", "mpeg"
    )

    // 非 image/video/audio 前缀，但属于合法媒体容器的 MIME 白名单
    val CONTAINER_VIDEO_MIMES: Set<String> = setOf(
        "application/x-matroska",
        "application/vnd.rn-realmedia",
        "application/vnd.rn-realmedia-vbr",
        "application/mxf",
        "application/vnd.ms-asf"
    )

    val CONTAINER_AUDIO_MIMES: Set<String> = setOf(
        "application/ogg",
        "application/x-flac"
    )

    val CONTAINER_IMAGE_MIMES: Set<String> = setOf(
        "image/vnd.ms-photo",
        "image/jxr"
    )

    /** 提取小写扩展名（不含前导点）；无扩展名返回空串 */
    fun extensionOf(nameOrPath: String?): String {
        if (nameOrPath.isNullOrBlank()) return ""
        val leaf = nameOrPath.substringAfterLast('/').substringAfterLast('\\')
        val dot = leaf.lastIndexOf('.')
        if (dot <= 0 || dot >= leaf.lastIndex) return ""
        return leaf.substring(dot + 1).lowercase()
    }

    /** 仅按文件名扩展名分类；非媒体扩展名（如 `.pdf`/`.zip`/`.apk`/`.txt`）返回 null */
    fun classifyExtension(nameOrPath: String?): MediaKind? {
        val ext = extensionOf(nameOrPath)
        if (ext.isEmpty()) return null
        return when (ext) {
            in IMAGE_EXTS -> MediaKind.IMAGE
            in VIDEO_EXTS -> MediaKind.VIDEO
            in AUDIO_EXTS -> MediaKind.AUDIO
            else -> null
        }
    }

    /**
     * 按 MIME 类型 + 文件名分类（`application/octet-stream` 或通配 MIME 必须回退到扩展名，绝不瞎猜）。
     * 对 `application/ogg` 结合 `.ogv` 扩展名细分视频/音频。
     */
    fun classifyMime(mime: String?, displayName: String? = null): MediaKind? {
        val norm = mime?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        val ext = extensionOf(displayName)
        if (norm.startsWith("image/")) return MediaKind.IMAGE
        if (norm.startsWith("video/")) return MediaKind.VIDEO
        if (norm.startsWith("audio/")) {
            return if (ext in VIDEO_OVERRIDE_EXTS) MediaKind.VIDEO else MediaKind.AUDIO
        }
        return when (norm) {
            in CONTAINER_IMAGE_MIMES -> MediaKind.IMAGE
            in CONTAINER_VIDEO_MIMES -> MediaKind.VIDEO
            "application/ogg" -> if (ext == "ogv") MediaKind.VIDEO else MediaKind.AUDIO
            in CONTAINER_AUDIO_MIMES -> MediaKind.AUDIO
            "", "application/octet-stream", "*/*" -> classifyExtension(displayName)
            else -> classifyExtension(displayName)
        }
    }

    /** 为扩展名返回标准 MIME 字符串（全盘扫描与外部 Intent 补全用） */
    fun mimeForExtension(ext: String, fallbackKind: MediaKind? = null): String = when (ext.lowercase()) {
        "jpg", "jpeg", "jpe", "jfif" -> "image/jpeg"
        "png", "apng" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "bmp" -> "image/bmp"
        "ico" -> "image/x-icon"
        "avif" -> "image/avif"
        "heic", "heif", "hif" -> "image/heic"
        "jxl" -> "image/jxl"
        "jxr", "wdp", "hdp" -> "image/jxr"
        "tif", "tiff" -> "image/tiff"
        "svg" -> "image/svg+xml"
        "dng" -> "image/x-adobe-dng"
        in RAW_IMAGE_EXTS -> "image/x-raw"
        "mp4", "m4v" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "mov" -> "video/quicktime"
        "avi" -> "video/x-msvideo"
        "ts", "m2ts", "mts" -> "video/mp2t"
        "webm" -> "video/webm"
        "3gp", "3g2" -> "video/3gpp"
        "flv", "f4v" -> "video/x-flv"
        "rmvb", "rm" -> "application/vnd.rn-realmedia-vbr"
        "vob", "mpg", "mpeg" -> "video/mpeg"
        "mxf" -> "application/mxf"
        "ogv" -> "video/ogg"
        "asf", "wmv" -> "video/x-ms-wmv"
        "divx" -> "video/divx"
        "mp3" -> "audio/mpeg"
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        "ogg", "oga" -> "audio/ogg"
        "opus" -> "audio/opus"
        "m4a", "aac" -> "audio/mp4"
        "amr" -> "audio/amr"
        "wma" -> "audio/x-ms-wma"
        "mka" -> "audio/x-matroska"
        "ac3" -> "audio/ac3"
        "eac3" -> "audio/eac3"
        "dts" -> "audio/vnd.dts"
        "thd", "mlp" -> "audio/true-hd"
        "wv" -> "audio/x-wavpack"
        "ape" -> "audio/x-ape"
        "dsf", "dff" -> "audio/x-dsf"
        "aif", "aiff" -> "audio/aiff"
        "caf" -> "audio/x-caf"
        "mid", "midi" -> "audio/midi"
        else -> when (fallbackKind) {
            MediaKind.IMAGE -> "image/*"
            MediaKind.VIDEO -> "video/*"
            MediaKind.AUDIO -> "audio/*"
            null -> "application/octet-stream"
        }
    }
}
