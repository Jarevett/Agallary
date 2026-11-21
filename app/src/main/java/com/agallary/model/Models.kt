package com.agallary.model

import android.os.Build

/** 解码方式 */
enum class DecodeStrategy(val title: String, val subtitle: String) {
    AUTO("自动（推荐）", "按本机实测结果自动选硬件或软件解码"),
    NATIVE("硬件解码", "优先用系统解码器；不可用时自动切直连硬解"),
    SOFTWARE("软件解码", "内置 libavif，兼容性最好，大图/宽色深都能解"),

    /**
     * 内部通道：绕过 ImageDecoder，自己从容器取 AV1 码流喂 MediaCodec。
     * 不单独出现在"换个解码方式"里 —— 它由 [AUTO] / [NATIVE] 自动优先选用。
     */
    HARDWARE_DIRECT("直连硬解", "直接解 AV1 静帧，大图最快");

    /** 系统原生通道是否在本机可用（Android 12 = API 31 起系统才支持 AVIF） */
    val nativeAvailable: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
}

/** 主题：纯白 / 纯黑 / 跟随系统 / 自定义纯色 */
enum class ThemeMode(val label: String) {
    SYSTEM("跟随系统"),
    WHITE("纯白"),
    BLACK("纯黑"),
    CUSTOM("自定义纯色")
}

/** 屏幕方向：跟随系统 / 锁定纵向 / 锁定横向 */
enum class ScreenOrientation(val label: String) {
    SYSTEM("跟随系统"),
    PORTRAIT("纵向模式"),
    LANDSCAPE("横向模式")
}

/** 视频解码方式（设置页与播放页共用） */
enum class VideoDecodeMode(val label: String) {
    AUTO("自动判断"),
    HARDWARE("硬件解码"),
    SOFTWARE("软件解码")
}

/** 另存格式 */
enum class SaveFormat(val mime: String, val ext: String, val label: String) {
    JPEG("image/jpeg", "jpg", "JPG"),
    PNG("image/png", "png", "PNG"),
    WEBP("image/webp", "webp", "WebP")
}

/** 查看器的设置项（只有"怎么看图"相关的设置，没有编码参数） */
data class AppSettings(
    /** 图片解码方式（AVIF/HEIC 等） */
    val strategy: DecodeStrategy = DecodeStrategy.AUTO,
    /** 视频解码方式 */
    val videoDecode: VideoDecodeMode = VideoDecodeMode.AUTO,
    /** 屏幕方向 */
    val screenOrientation: ScreenOrientation = ScreenOrientation.SYSTEM,
    /** 主题 */
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    /** 自定义主题色的 ARGB（仅 [ThemeMode.CUSTOM] 时使用） */
    val customThemeColor: Long = 0xFF101214,
    val hdrEnabled: Boolean = true,
    /** 原图解码：尽量按原始像素解码（更吃内存，8K 约 136MB） */
    val fullResolution: Boolean = false,
    val historyEnabled: Boolean = true,
    /** 书签功能总开关：关掉后首页不显示书签，详情/播放页也不显示收藏按钮 */
    val bookmarksEnabled: Boolean = true,
    /** 实况照片/动态照片：播放到结尾是否从头循环 */
    val motionPhotoLoop: Boolean = false,
    /** 视频续播：退出播放器时记住位置，下次打开从上次位置继续 */
    val resumePlayback: Boolean = true,
    /** 调试日志开关：开启后在 logcat 输出详细过程，默认开启；正式版恒为关闭 */
    val debugLogging: Boolean = true
)

/** 最近打开记录 */
data class RecentItem(
    val uri: String,
    val displayName: String,
    val width: Int,
    val height: Int,
    val sizeBytes: Long,
    val timestamp: Long,
    val badge: String = ""
)

/** 书签（图片或音视频都适用；媒体带播放进度） */
data class Bookmark(
    val uri: String,
    val displayName: String,
    /** IMAGE / VIDEO / AUDIO，用于首页图标与打开方式 */
    val kind: String,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val addedAt: Long = 0L
)

/** 元数据里的一行 */
data class MetaRow(val label: String, val value: String)

/** 图片元数据 */
data class ImageMeta(
    val fileRows: List<MetaRow> = emptyList(),
    val imageRows: List<MetaRow> = emptyList(),
    val captureRows: List<MetaRow> = emptyList(),
    val locationRows: List<MetaRow> = emptyList(),
    val latitude: Double? = null,
    val longitude: Double? = null
) {
    /** 复制全部时使用的纯文本 */
    fun toPlainText(): String = buildString {
        listOf(fileRows, imageRows, captureRows, locationRows).forEach { rows ->
            rows.forEach { append(it.label).append(": ").append(it.value).append('\n') }
        }
    }.trim()
}

/** 解码结果 */
data class DecodeOutcome(
    val bitmap: android.graphics.Bitmap? = null,
    val used: DecodeStrategy = DecodeStrategy.AUTO,
    val fellBack: Boolean = false,
    /** 回退原因（原生通道失败的具体信息），用于界面和日志排查 */
    val fallbackReason: String? = null,
    val error: String? = null,
    val elapsedMs: Long = 0L,
    /** 文件声明的原始尺寸（可能因超大而缩放解码） */
    val sourceWidth: Int = 0,
    val sourceHeight: Int = 0,
    /**
     * 本机是否**整体没有可用的原生通道**（自检判定）。
     *
     * 与"这张图回退"区分开很重要：前者是设备事实（任何图都只能软解），
     * 界面上不该显示成红色的"异常回退"，否则用户会以为自己踩到了 bug。
     */
    val nativeUnavailable: Boolean = false,
    /** 动图（如 HEIC 序列）：非空时界面直接用 Drawable 逐帧绘制，此时 [bitmap] 为 null */
    val drawable: android.graphics.drawable.Drawable? = null,
    val animated: Boolean = false,
    /** JPEG/HEIC 内嵌 HDR 增益图（Ultra HDR / Apple HDRGainMap），只有 API 34+ 才能拿到 */
    val hasGainmap: Boolean = false
) {
    val success: Boolean get() = bitmap != null || drawable != null

    /** 是否做了缩放解码（原始尺寸与实际位图不一致） */
    val scaledDown: Boolean
        get() = sourceWidth > 0 && bitmap != null &&
            (sourceWidth != bitmap.width || sourceHeight != bitmap.height)
}
