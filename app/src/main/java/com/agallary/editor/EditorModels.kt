package com.agallary.editor

import androidx.compose.runtime.Immutable

/** Top-level tool categories in the bottom editor dock. */
enum class EditorTool {
    COLOR,
    CURVES,
    LEVELS,
    EFFECTS,
    CROP_TRANSFORM,
    PERSPECTIVE,
    RESIZE,
    DRAW,
    OVERLAYS,
    FRAME,
    EXIF
}

/** Normalized 2D point in `[0f, 1f]` image coordinates. */
@Immutable
data class NormPoint(
    val x: Float,
    val y: Float
)

/**
 * Color & tonal adjustments (all values default to neutral/no-op).
 */
@Immutable
data class ColorAdjustments(
    val exposure: Float = 0f,      // -2.0 .. +2.0 EV
    val brightness: Float = 0f,    // -1.0 .. +1.0
    val contrast: Float = 0f,      // -1.0 .. +1.0
    val saturation: Float = 0f,    // -1.0 .. +1.0
    val vibrance: Float = 0f,      // -1.0 .. +1.0
    val temperature: Float = 0f,   // -1.0 (cool) .. +1.0 (warm)
    val tint: Float = 0f,          // -1.0 (green) .. +1.0 (magenta)
    val hue: Float = 0f,           // -180.0 .. +180.0 deg
    val highlights: Float = 0f,    // -1.0 .. +1.0
    val shadows: Float = 0f,       // -1.0 .. +1.0
    val gamma: Float = 1f,         // 0.2 .. 3.0
    val autoLevels: Boolean = false,
    val autoContrast: Boolean = false
) {
    val isIdentity: Boolean
        get() = exposure == 0f && brightness == 0f && contrast == 0f &&
            saturation == 0f && vibrance == 0f && temperature == 0f &&
            tint == 0f && hue == 0f && highlights == 0f && shadows == 0f &&
            gamma == 1f && !autoLevels && !autoContrast
}

enum class CurveChannel { RGB, RED, GREEN, BLUE }

@Immutable
data class CurvePoint(val x: Float, val y: Float)

@Immutable
data class CurvesState(
    val rgb: List<CurvePoint> = DEFAULT_CURVE,
    val red: List<CurvePoint> = DEFAULT_CURVE,
    val green: List<CurvePoint> = DEFAULT_CURVE,
    val blue: List<CurvePoint> = DEFAULT_CURVE
) {
    fun pointsFor(channel: CurveChannel): List<CurvePoint> = when (channel) {
        CurveChannel.RGB -> rgb
        CurveChannel.RED -> red
        CurveChannel.GREEN -> green
        CurveChannel.BLUE -> blue
    }

    fun withChannel(channel: CurveChannel, points: List<CurvePoint>): CurvesState = when (channel) {
        CurveChannel.RGB -> copy(rgb = points)
        CurveChannel.RED -> copy(red = points)
        CurveChannel.GREEN -> copy(green = points)
        CurveChannel.BLUE -> copy(blue = points)
    }

    val isIdentity: Boolean
        get() = isDefaultCurve(rgb) && isDefaultCurve(red) && isDefaultCurve(green) && isDefaultCurve(blue)

    companion object {
        val DEFAULT_CURVE: List<CurvePoint> = listOf(CurvePoint(0f, 0f), CurvePoint(1f, 1f))

        fun isDefaultCurve(pts: List<CurvePoint>): Boolean =
            pts.size == 2 && pts[0].x == 0f && pts[0].y == 0f && pts[1].x == 1f && pts[1].y == 1f
    }
}

@Immutable
data class LevelsState(
    val inBlack: Float = 0f,    // 0.0 .. 0.95
    val inMid: Float = 1f,      // 0.1 .. 5.0 (gamma, 1.0 = neutral)
    val inWhite: Float = 1f,    // 0.05 .. 1.0
    val outBlack: Float = 0f,   // 0.0 .. 1.0
    val outWhite: Float = 1f    // 0.0 .. 1.0
) {
    val isIdentity: Boolean
        get() = inBlack == 0f && inMid == 1f && inWhite == 1f && outBlack == 0f && outWhite == 1f
}

enum class FilterPreset {
    ORIGINAL,
    VIVID,
    SOFT,
    FILM,
    VINTAGE,
    BW_HIGH_CONTRAST,
    JAPANESE,
    COOL,
    WARM_SUN,
    CINEMA
}

@Immutable
data class EffectsState(
    val preset: FilterPreset = FilterPreset.ORIGINAL,
    val presetIntensity: Float = 1f, // 0..1
    val blurRadius: Float = 0f,      // 0..25
    val sharpen: Float = 0f,         // 0..1
    val vignette: Float = 0f,        // 0..1
    val grain: Float = 0f,           // 0..1
    val sketch: Float = 0f,          // 0..1
    val oilPaint: Float = 0f,        // 0..1
    val posterize: Int = 0,          // 0 = off, 2..16 levels
    val invert: Boolean = false,
    val pixelate: Float = 0f         // 0..1
) {
    val isIdentity: Boolean
        get() = (preset == FilterPreset.ORIGINAL || presetIntensity <= 0.001f) &&
            blurRadius <= 0.01f && sharpen <= 0.001f && vignette <= 0.001f &&
            grain <= 0.001f && sketch <= 0.001f && oilPaint <= 0.001f &&
            posterize < 2 && !invert && pixelate <= 0.001f
}

enum class CropAspectRatio(val ratio: Float?) {
    FREE(null),
    ORIGINAL(0f), // resolved against current rotated image aspect
    SQUARE_1_1(1f),
    RATIO_4_3(4f / 3f),
    RATIO_3_2(3f / 2f),
    RATIO_16_9(16f / 9f),
    RATIO_9_16(9f / 16f),
    RATIO_4_5(4f / 5f)
}

@Immutable
data class TransformState(
    val cropLeft: Float = 0f,
    val cropTop: Float = 0f,
    val cropRight: Float = 1f,
    val cropBottom: Float = 1f,
    val aspectRatio: CropAspectRatio = CropAspectRatio.FREE,
    val straightenDeg: Float = 0f, // -45..+45
    val rotation90: Int = 0,       // 0, 90, 180, 270
    val flipH: Boolean = false,
    val flipV: Boolean = false,
    val perspectiveTL: NormPoint = NormPoint(0f, 0f),
    val perspectiveTR: NormPoint = NormPoint(1f, 0f),
    val perspectiveBR: NormPoint = NormPoint(1f, 1f),
    val perspectiveBL: NormPoint = NormPoint(0f, 1f)
) {
    val hasCrop: Boolean
        get() = cropLeft > 0.001f || cropTop > 0.001f || cropRight < 0.999f || cropBottom < 0.999f

    val hasPerspective: Boolean
        get() = perspectiveTL != NormPoint(0f, 0f) ||
            perspectiveTR != NormPoint(1f, 0f) ||
            perspectiveBR != NormPoint(1f, 1f) ||
            perspectiveBL != NormPoint(0f, 1f)

    val isIdentity: Boolean
        get() = !hasCrop && straightenDeg == 0f && rotation90 == 0 && !flipH && !flipV && !hasPerspective
}

@Immutable
data class ResizeState(
    val enabled: Boolean = false,
    val targetWidth: Int = 0,
    val targetHeight: Int = 0,
    val percent: Int = 100,
    val lockAspect: Boolean = true
) {
    val isIdentity: Boolean
        get() = !enabled || targetWidth <= 0 || targetHeight <= 0
}

enum class BrushMode {
    PEN,
    ERASER,
    CLONE_STAMP,
    MOSAIC_BRUSH,
    BLUR_BRUSH
}

@Immutable
data class DrawStroke(
    val id: Long,
    val mode: BrushMode,
    val points: List<NormPoint>,
    val colorArgb: Int = 0xFFFFFFFF.toInt(),
    val sizeFraction: Float = 0.035f, // fraction of min(width, height)
    val opacity: Float = 1f,          // 0.05..1.0
    val softness: Float = 0.25f,      // 0..1
    val cloneOffsetX: Float = 0f,     // normalized source - strokeStart X
    val cloneOffsetY: Float = 0f      // normalized source - strokeStart Y
)

enum class EditorFontStyle { SANS, SERIF, MONO, BOLD, ITALIC }
enum class EditorTextAlign { LEFT, CENTER, RIGHT }
enum class ShapeKind { RECT, OVAL, LINE, ARROW, STAR, POLYGON }

@Immutable
sealed interface OverlayLayer {
    val id: Long
    val x: Float          // center X in [0..1]
    val y: Float          // center Y in [0..1]
    val scale: Float      // 0.2..5.0
    val rotationDeg: Float
    val opacity: Float    // 0.05..1.0

    fun withTransform(x: Float, y: Float, scale: Float, rotationDeg: Float): OverlayLayer
    fun withOpacity(opacity: Float): OverlayLayer

    @Immutable
    data class TextLayer(
        override val id: Long,
        override val x: Float = 0.5f,
        override val y: Float = 0.5f,
        override val scale: Float = 1f,
        override val rotationDeg: Float = 0f,
        override val opacity: Float = 1f,
        val text: String = "Agallary",
        val fontStyle: EditorFontStyle = EditorFontStyle.SANS,
        val colorArgb: Int = 0xFFFFFFFF.toInt(),
        val strokeColorArgb: Int = 0xFF000000.toInt(),
        val strokeWidth: Float = 0f,     // 0..8
        val bgColorArgb: Int = 0xFF000000.toInt(),
        val bgAlpha: Float = 0f,         // 0..1
        val shadowEnabled: Boolean = true,
        val align: EditorTextAlign = EditorTextAlign.CENTER
    ) : OverlayLayer {
        override fun withTransform(x: Float, y: Float, scale: Float, rotationDeg: Float): OverlayLayer =
            copy(x = x, y = y, scale = scale, rotationDeg = rotationDeg)

        override fun withOpacity(opacity: Float): OverlayLayer = copy(opacity = opacity)
    }

    @Immutable
    data class ShapeLayer(
        override val id: Long,
        override val x: Float = 0.5f,
        override val y: Float = 0.5f,
        override val scale: Float = 1f,
        override val rotationDeg: Float = 0f,
        override val opacity: Float = 1f,
        val kind: ShapeKind = ShapeKind.RECT,
        val fillColorArgb: Int = 0xFF7EE0BA.toInt(),
        val fillEnabled: Boolean = false,
        val strokeColorArgb: Int = 0xFF7EE0BA.toInt(),
        val strokeWidth: Float = 5f,
        val widthNorm: Float = 0.28f,
        val heightNorm: Float = 0.20f
    ) : OverlayLayer {
        override fun withTransform(x: Float, y: Float, scale: Float, rotationDeg: Float): OverlayLayer =
            copy(x = x, y = y, scale = scale, rotationDeg = rotationDeg)

        override fun withOpacity(opacity: Float): OverlayLayer = copy(opacity = opacity)
    }

    @Immutable
    data class ImageLayer(
        override val id: Long,
        override val x: Float = 0.5f,
        override val y: Float = 0.5f,
        override val scale: Float = 1f,
        override val rotationDeg: Float = 0f,
        override val opacity: Float = 0.9f,
        val uriString: String,
        val widthNorm: Float = 0.30f,
        val heightNorm: Float = 0.30f
    ) : OverlayLayer {
        override fun withTransform(x: Float, y: Float, scale: Float, rotationDeg: Float): OverlayLayer =
            copy(x = x, y = y, scale = scale, rotationDeg = rotationDeg)

        override fun withOpacity(opacity: Float): OverlayLayer = copy(opacity = opacity)
    }
}

enum class FrameStyle { NONE, SOLID, ROUNDED, POLAROID, FILM }

@Immutable
data class FrameState(
    val style: FrameStyle = FrameStyle.NONE,
    val colorArgb: Int = 0xFFFFFFFF.toInt(),
    val widthFraction: Float = 0.06f,        // 0.01..0.22
    val cornerRadiusFraction: Float = 0.05f, // 0.0..0.25
    val caption: String = ""
) {
    val isIdentity: Boolean get() = style == FrameStyle.NONE
}

enum class ExifMode { KEEP, STRIP, EDIT }

@Immutable
data class ExifEditState(
    val mode: ExifMode = ExifMode.KEEP,
    val dateTime: String = "",
    val make: String = "",
    val model: String = "",
    val artist: String = "",
    val description: String = "",
    val stripGps: Boolean = false,
    /** Read-only extra shooting details summary (focal/aperture/shutter/ISO/lens) for display. */
    val shootingSummary: String = ""
)

enum class ExportFormat(val mime: String, val ext: String, val label: String) {
    AVIF("image/avif", "avif", "AVIF"),
    JPEG("image/jpeg", "jpg", "JPEG"),
    PNG("image/png", "png", "PNG"),
    WEBP("image/webp", "webp", "WebP")
}

enum class ExportSaveMode {
    SAVE_SOURCE_FOLDER,
    SAVE_COPY,
    OVERWRITE
}

@Immutable
data class ExportConfig(
    val format: ExportFormat = ExportFormat.JPEG,
    val quality: Int = 95,
    val saveMode: ExportSaveMode = ExportSaveMode.SAVE_COPY,
    val preserveOriginalTime: Boolean = true
)

/** Complete non-destructive editing document. */
@Immutable
data class EditorDocument(
    val color: ColorAdjustments = ColorAdjustments(),
    val curves: CurvesState = CurvesState(),
    val levels: LevelsState = LevelsState(),
    val effects: EffectsState = EffectsState(),
    val transform: TransformState = TransformState(),
    val resize: ResizeState = ResizeState(),
    val strokes: List<DrawStroke> = emptyList(),
    val overlays: List<OverlayLayer> = emptyList(),
    val frame: FrameState = FrameState(),
    val exif: ExifEditState = ExifEditState()
) {
    val isModified: Boolean
        get() = !color.isIdentity ||
            !curves.isIdentity ||
            !levels.isIdentity ||
            !effects.isIdentity ||
            !transform.isIdentity ||
            !resize.isIdentity ||
            strokes.isNotEmpty() ||
            overlays.isNotEmpty() ||
            !frame.isIdentity ||
            exif.mode != ExifMode.KEEP ||
            exif.stripGps
}

/**
 * Pure immutable Undo / Redo history stack with bounded capacity and continuous-drag batching.
 */
@Immutable
data class EditorHistory(
    val past: List<EditorDocument> = emptyList(),
    val present: EditorDocument = EditorDocument(),
    val future: List<EditorDocument> = emptyList(),
    val pendingBase: EditorDocument? = null,
    val maxDepth: Int = 40
) {
    val canUndo: Boolean get() = past.isNotEmpty()
    val canRedo: Boolean get() = future.isNotEmpty()
    val isModified: Boolean get() = present.isModified

    fun push(next: EditorDocument): EditorHistory {
        val base = pendingBase ?: present
        if (next == base) return copy(present = next, pendingBase = null)
        val newPast = (past + base).let { list ->
            if (list.size > maxDepth) list.subList(list.size - maxDepth, list.size) else list
        }
        return copy(past = newPast, present = next, future = emptyList(), pendingBase = null)
    }

    /** Updates live preview during continuous drag while preserving pre-drag snapshot for single-step undo on commit. */
    fun replacePresent(next: EditorDocument): EditorHistory {
        if (next == present) return this
        return copy(present = next, pendingBase = pendingBase ?: present)
    }

    fun undo(): EditorHistory {
        if (past.isEmpty()) return this
        val prev = past.last()
        return copy(
            past = past.dropLast(1),
            present = prev,
            future = listOf(present) + future,
            pendingBase = null
        )
    }

    fun redo(): EditorHistory {
        if (future.isEmpty()) return this
        val next = future.first()
        return copy(
            past = past + present,
            present = next,
            future = future.drop(1),
            pendingBase = null
        )
    }

    fun reset(initialExif: ExifEditState = present.exif.copy(mode = ExifMode.KEEP, stripGps = false)): EditorHistory {
        val blank = EditorDocument(exif = initialExif)
        return if (blank == present) copy(pendingBase = null) else push(blank)
    }
}

/** Normalized RGB + Luminance histogram bins (64 or 256 buckets, values in `[0f, 1f]`). */
@Immutable
data class HistogramData(
    val luma: FloatArray,
    val red: FloatArray,
    val green: FloatArray,
    val blue: FloatArray
) {
    companion object {
        val EMPTY = HistogramData(FloatArray(64), FloatArray(64), FloatArray(64), FloatArray(64))
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HistogramData) return false
        return luma.contentEquals(other.luma) &&
            red.contentEquals(other.red) &&
            green.contentEquals(other.green) &&
            blue.contentEquals(other.blue)
    }

    override fun hashCode(): Int {
        var r = luma.contentHashCode()
        r = 31 * r + red.contentHashCode()
        r = 31 * r + green.contentHashCode()
        r = 31 * r + blue.contentHashCode()
        return r
    }
}
