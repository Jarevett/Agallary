package com.agallary.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import com.agallary.av.media.MotionPhoto
import com.agallary.data.MediaItem
import com.agallary.decode.AvifDecoder
import com.agallary.decode.BitmapBudget
import com.agallary.decode.FastImageDecoder
import com.agallary.decode.HdrSyncProbe
import com.agallary.decode.ImageRouter
import com.agallary.format.FormatSniffer
import com.agallary.format.ImageFormat
import com.agallary.model.DecodeStrategy
import com.agallary.util.AppLog
import com.agallary.util.UriIo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Full non-destructive + layered Android Bitmap rendering engine for Agallary Photo Editor.
 *
 * Pipeline order:
 *   1. Geometry (90° rotation, H/V flip, straighten, perspective poly-to-poly, crop)
 *   2. Resize (full-res export only; preview scales smoothly for interactive FPS)
 *   3. Color & Tone (Auto-Levels/Contrast, Exposure, Brightness, Contrast, Gamma, Levels, Curves,
 *      Highlights/Shadows, Temp/Tint, Hue/Sat/Vibrance, Filter Presets, Posterize, Invert)
 *   4. Spatial Effects (Gaussian Blur, Sharpen, Vignette, Grain, Sketch, Oil Paint, Pixelate)
 *   5. Draw & Retouch (Brush, Eraser, Clone Stamp, Local Mosaic Brush, Local Blur Brush)
 *   6. Interactive Overlays (Text, Shapes, Watermark/Sticker Images)
 *   7. Frame / Border (Solid, Rounded, Polaroid, Film)
 */
object EditorPipeline {

    data class LoadedSource(
        val fullBitmap: Bitmap,
        val previewBitmap: Bitmap,
        val sourceWidth: Int,
        val sourceHeight: Int,
        val format: ImageFormat = ImageFormat.UNKNOWN,
        val isHdr: Boolean = false,
        val isMotionPhoto: Boolean = false,
        val sourceExif: EditorExif.ExtractedExif = EditorExif.ExtractedExif()
    )

    data class RenderOutput(
        val bitmap: Bitmap,
        val histogram: HistogramData
    )

    /**
     * Decodes any format supported by Agallary (AVIF / HEIC / HEIF / JXL / JXR / RAW / TIFF /
     * SVG / JPG / PNG / WebP / HDR / Motion Photo) into a full-resolution editable ARGB_8888 sRGB bitmap.
     */
    suspend fun loadSource(
        context: Context,
        item: MediaItem,
        previewMaxEdge: Int = 1280
    ): LoadedSource = withContext(Dispatchers.IO) {
        val localPath = item.path.takeIf { it.isNotBlank() }
        val payload = UriIo.read(context, item.uri, localPath = localPath)
        val bytes = payload.bytes
        val format = FormatSniffer.detect(bytes)

        // Detect HDR & Motion Photo before SDR tonemap / GainMap strip
        var isHdr = HdrSyncProbe.isLikelyHdrHeader(bytes, format)
        val isMotionPhoto = MotionPhoto.isCandidateFormat(format) &&
            (MotionPhoto.detect(bytes) != null || MotionPhoto.detect(context, item.uri) != null)

        // Extract complete EXIF across all formats (JPEG / HEIC / AVIF / JXL / JXR / RAW / PNG / WebP / TIFF)
        val sourceExif = EditorExif.extract(context, item, bytes, format)

        val decoded = decodeFullForEditing(context, item, localPath, bytes, format)
        if (decoded.hadHdrSignal) isHdr = true

        val full = normalizeToEditableArgb8888(decoded.bitmap)
        val srcW = if (decoded.srcWidth > 0) decoded.srcWidth else full.width
        val srcH = if (decoded.srcHeight > 0) decoded.srcHeight else full.height
        val preview = downscaleIfNeeded(full, previewMaxEdge)
        AppLog.i(
            "[Editor] loaded ${item.name} fmt=${format.label} src=${srcW}x${srcH} " +
                "full=${full.width}x${full.height} preview=${preview.width}x${preview.height} " +
                "hdr=$isHdr motion=$isMotionPhoto exifFields=${sourceExif.hasAnyExif}"
        )
        LoadedSource(
            fullBitmap = full,
            previewBitmap = preview,
            sourceWidth = srcW,
            sourceHeight = srcH,
            format = format,
            isHdr = isHdr,
            isMotionPhoto = isMotionPhoto,
            sourceExif = sourceExif
        )
    }

    private data class DecodedEditable(
        val bitmap: Bitmap,
        val srcWidth: Int,
        val srcHeight: Int,
        val hadHdrSignal: Boolean
    )

    private suspend fun decodeFullForEditing(
        context: Context,
        item: MediaItem,
        localPath: String?,
        bytes: ByteArray,
        format: ImageFormat
    ): DecodedEditable {
        val fullBudgetPx = BitmapBudget.fullBytes() / 4L

        // Path 1: Direct Android ImageDecoder for HEIC/HEIF, JPEG, PNG, WebP
        // Avoids HeifProbe 64-bit box limits, grid-HEIC FFmpeg gaps, and AVIF NativeSelfTest cross-disabling HEIC.
        if (format == ImageFormat.HEIF || format == ImageFormat.JPEG || format == ImageFormat.PNG || format == ImageFormat.WEBP) {
            decodeViaImageDecoderSafe(context, item.uri, localPath, bytes, fullBudgetPx)?.let { return it }
        }

        // Path 2: Agallary ImageRouter at FULL resolution (AVIF, JXL, JXR, RAW, TIFF, SVG, or HEIC fallback)
        val router = ImageRouter(AvifDecoder())
        val outcome = router.decode(
            bytes = bytes,
            strategy = DecodeStrategy.AUTO,
            wideColor = false,
            fullResolution = true,
            cacheDir = context.cacheDir,
            maxSidePx = 0
        )
        outcome.bitmap?.let { bmp ->
            val hdrBit = outcome.hasGainmap || isHdrBitmap(bmp)
            return DecodedEditable(
                bitmap = bmp,
                srcWidth = if (outcome.sourceWidth > 0) outcome.sourceWidth else bmp.width,
                srcHeight = if (outcome.sourceHeight > 0) outcome.sourceHeight else bmp.height,
                hadHdrSignal = hdrBit
            )
        }
        // Handle animated/multi-frame drawables (e.g. Live/Motion HEIC with moov track, GIF, animated WebP/AVIF)
        outcome.drawable?.let { drawable ->
            val bmp = rasterizeDrawableFrame(drawable, outcome.sourceWidth, outcome.sourceHeight)
            if (bmp != null) {
                return DecodedEditable(
                    bitmap = bmp,
                    srcWidth = if (outcome.sourceWidth > 0) outcome.sourceWidth else bmp.width,
                    srcHeight = if (outcome.sourceHeight > 0) outcome.sourceHeight else bmp.height,
                    hadHdrSignal = outcome.hasGainmap
                )
            }
        }

        // Path 3: Last-resort BitmapFactory
        val bfOpts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val fallbackBmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bfOpts)
            ?: throw IllegalStateException(outcome.error ?: "Failed to decode ${format.label} image")
        return DecodedEditable(
            bitmap = fallbackBmp,
            srcWidth = fallbackBmp.width,
            srcHeight = fallbackBmp.height,
            hadHdrSignal = isHdrBitmap(fallbackBmp)
        )
    }

    private fun decodeViaImageDecoderSafe(
        context: Context,
        uri: Uri,
        localPath: String?,
        bytes: ByteArray,
        budgetPx: Long
    ): DecodedEditable? {
        val sources = buildList {
            val f = localPath?.let { File(it) }?.takeIf { it.isFile && it.canRead() }
            if (f != null) add(runCatching { ImageDecoder.createSource(f) }.getOrNull())
            add(runCatching { ImageDecoder.createSource(context.contentResolver, uri) }.getOrNull())
            if (bytes.isNotEmpty()) add(runCatching { ImageDecoder.createSource(ByteBuffer.wrap(bytes)) }.getOrNull())
        }.filterNotNull()

        for (source in sources) {
            val res = runCatching {
                var srcW = 0
                var srcH = 0
                val bmp = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    srcW = info.size.width
                    srcH = info.size.height
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.isMutableRequired = false
                    decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                    BitmapBudget.target(srcW, srcH, budgetPx)?.let { target ->
                        decoder.setTargetSize(target.first, target.second)
                    }
                }
                val hadHdr = isHdrBitmap(bmp)
                DecodedEditable(
                    bitmap = bmp,
                    srcWidth = if (srcW > 0) srcW else bmp.width,
                    srcHeight = if (srcH > 0) srcH else bmp.height,
                    hadHdrSignal = hadHdr
                )
            }.onFailure {
                AppLog.w("[Editor] ImageDecoder attempt failed: ${it.message}")
            }.getOrNull()
            if (res != null) return res
        }
        return null
    }

    private fun isHdrBitmap(bmp: Bitmap): Boolean {
        if (Build.VERSION.SDK_INT >= 34 && runCatching { bmp.hasGainmap() }.getOrDefault(false)) return true
        if (bmp.config == Bitmap.Config.RGBA_F16) return true
        val csName = bmp.colorSpace?.name.orEmpty()
        return csName.contains("PQ", ignoreCase = true) ||
            csName.contains("HLG", ignoreCase = true) ||
            csName.contains("EXTENDED", ignoreCase = true)
    }

    /** Guarantees an editable SDR `ARGB_8888` sRGB software bitmap without GainMap or hardware backing. */
    private fun normalizeToEditableArgb8888(raw: Bitmap): Bitmap {
        val stripped = FastImageDecoder.stripGainmapSafe(raw)
        val isHardware = Build.VERSION.SDK_INT >= 26 && stripped.config == Bitmap.Config.HARDWARE
        val needsConvert = isHardware ||
            stripped.config != Bitmap.Config.ARGB_8888 ||
            (stripped.colorSpace != null && stripped.colorSpace?.isSrgb != true)
        if (!needsConvert) return stripped

        if (!isHardware) {
            val copied = runCatching { stripped.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
            if (copied != null && copied.colorSpace?.isSrgb != false) {
                if (copied !== stripped && stripped !== raw) stripped.recycle()
                return copied
            }
        }
        // Safe Canvas draw into fresh sRGB ARGB_8888 software bitmap (works for F16 / 1010102 / P3 / PQ / HLG)
        val out = Bitmap.createBitmap(stripped.width.coerceAtLeast(1), stripped.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val drawSrc = if (isHardware) stripped.copy(Bitmap.Config.ARGB_8888, false) else stripped
        canvas.drawBitmap(drawSrc, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        if (drawSrc !== stripped) drawSrc.recycle()
        return out
    }

    private fun rasterizeDrawableFrame(drawable: Drawable, hintW: Int, hintH: Int): Bitmap? = runCatching {
        val w = (if (hintW > 0) hintW else drawable.intrinsicWidth).coerceIn(1, 4096)
        val h = (if (hintH > 0) hintH else drawable.intrinsicHeight).coerceIn(1, 4096)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, w, h)
        drawable.draw(canvas)
        bmp
    }.getOrNull()

    private fun downscaleIfNeeded(src: Bitmap, maxEdge: Int): Bitmap {
        val longest = max(src.width, src.height)
        if (longest <= maxEdge) return src.copy(Bitmap.Config.ARGB_8888, false)
        val scale = maxEdge.toFloat() / longest.toFloat()
        val w = max(1, (src.width * scale).roundToInt())
        val h = max(1, (src.height * scale).roundToInt())
        return Bitmap.createScaledBitmap(src, w, h, true)
    }

    /**
     * Renders [doc] from [sourceBitmap].
     *
     * @param forExport true when rendering full-resolution export (applies ResizeState and full-res crop)
     * @param skipCropAndPerspective true when user is actively editing Crop or Perspective handles so the
     *        uncropped/unwarped canvas remains visible under the interactive overlay
     * @param stickerLoader optional cached loader for `OverlayLayer.ImageLayer` URIs
     */
    fun render(
        sourceBitmap: Bitmap,
        doc: EditorDocument,
        forExport: Boolean = false,
        skipCropAndPerspective: Boolean = false,
        computeHist: Boolean = false,
        stickerLoader: ((String) -> Bitmap?)? = null
    ): RenderOutput {
        // 1. Geometry
        var current = applyGeometry(sourceBitmap, doc.transform, skipCropAndPerspective)

        // 2. Resize (only on export so preview maintains crisp aspect ratio without OOMing)
        if (forExport && !doc.resize.isIdentity) {
            val w = doc.resize.targetWidth.coerceIn(16, 16384)
            val h = doc.resize.targetHeight.coerceIn(16, 16384)
            if (w != current.width || h != current.height) {
                val resized = Bitmap.createScaledBitmap(current, w, h, true)
                if (resized !== current) current.recycle()
                current = resized
            }
        }

        // 3 & 4. Color, Curves, Levels, Filter Presets & Pixel Effects
        val w = current.width
        val h = current.height
        val needsPixelPass = !doc.color.isIdentity || !doc.curves.isIdentity || !doc.levels.isIdentity || !doc.effects.isIdentity
        var hist = HistogramData.EMPTY
        if (needsPixelPass || computeHist) {
            val pixels = IntArray(w * h)
            current.getPixels(pixels, 0, w, 0, 0, w, h)
            if (needsPixelPass) {
                EditorMath.applyColorAndTone(pixels, doc.color, doc.curves, doc.levels, doc.effects)
                if (doc.effects.blurRadius > 0.05f) {
                    val scaleRef = min(w, h) / 1000f
                    val r = max(1, (doc.effects.blurRadius * max(0.5f, scaleRef)).roundToInt())
                    EditorMath.boxBlur3Pass(pixels, w, h, r)
                }
                if (doc.effects.sharpen > 0.001f) {
                    EditorMath.applySharpen(pixels, w, h, doc.effects.sharpen)
                }
                if (doc.effects.oilPaint > 0.001f) {
                    EditorMath.applyOilPaint(pixels, w, h, doc.effects.oilPaint)
                }
                if (doc.effects.sketch > 0.001f) {
                    EditorMath.applySketch(pixels, w, h, doc.effects.sketch)
                }
                if (doc.effects.pixelate > 0.001f) {
                    EditorMath.applyPixelate(pixels, w, h, doc.effects.pixelate)
                }
                if (doc.effects.vignette > 0.001f) {
                    EditorMath.applyVignette(pixels, w, h, doc.effects.vignette)
                }
                if (doc.effects.grain > 0.001f) {
                    EditorMath.applyGrain(pixels, w, h, doc.effects.grain)
                }
                if (!current.isMutable) {
                    val mut = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    current.recycle()
                    current = mut
                }
                current.setPixels(pixels, 0, w, 0, 0, w, h)
            }
            if (computeHist) {
                hist = EditorMath.computeHistogram(pixels, w, h, bins = 64)
            }
        }

        // 5. Draw & Retouch strokes
        if (doc.strokes.isNotEmpty()) {
            current = applyStrokes(current, doc.strokes)
        }

        // 6. Overlays (Text, Shapes, Watermarks/Stickers)
        if (doc.overlays.isNotEmpty()) {
            current = ensureMutable(current)
            val canvas = Canvas(current)
            for (layer in doc.overlays) {
                drawOverlayLayer(canvas, current.width, current.height, layer, stickerLoader)
            }
        }

        // 7. Frame / Border
        if (!doc.frame.isIdentity) {
            val framed = applyFrame(current, doc.frame)
            if (framed !== current) current.recycle()
            current = framed
        }

        return RenderOutput(current, hist)
    }

    /** Computes resulting output pixel dimensions for the current document given original [srcW] x [srcH]. */
    fun estimateOutputSize(srcW: Int, srcH: Int, doc: EditorDocument): Pair<Int, Int> {
        val swapped = (doc.transform.rotation90 % 180) != 0
        val rotW = if (swapped) srcH else srcW
        val rotH = if (swapped) srcW else srcH
        val cropW = max(1, (rotW * (doc.transform.cropRight - doc.transform.cropLeft).coerceIn(0.05f, 1f)).roundToInt())
        val cropH = max(1, (rotH * (doc.transform.cropBottom - doc.transform.cropTop).coerceIn(0.05f, 1f)).roundToInt())
        val baseW = if (!doc.resize.isIdentity) doc.resize.targetWidth else cropW
        val baseH = if (!doc.resize.isIdentity) doc.resize.targetHeight else cropH
        if (doc.frame.isIdentity) return baseW to baseH
        val pad = (min(baseW, baseH) * doc.frame.widthFraction.coerceIn(0.01f, 0.25f)).roundToInt()
        return when (doc.frame.style) {
            FrameStyle.NONE -> baseW to baseH
            FrameStyle.SOLID, FrameStyle.ROUNDED -> (baseW + pad * 2) to (baseH + pad * 2)
            FrameStyle.POLAROID -> (baseW + pad * 2) to (baseH + pad + (pad * 3.2f).roundToInt())
            FrameStyle.FILM -> (baseW + (pad * 2.8f).roundToInt()) to (baseH + pad * 2)
        }
    }

    // ------------------------------------------------------------------ Stage 1: Geometry

    private fun applyGeometry(
        src: Bitmap,
        t: TransformState,
        skipCropAndPerspective: Boolean
    ): Bitmap {
        // 1a. Rotation 90° + Flip H/V
        val swapped = (t.rotation90 % 180) != 0
        val rotW = if (swapped) src.height else src.width
        val rotH = if (swapped) src.width else src.height
        val base = Bitmap.createBitmap(rotW, rotH, Bitmap.Config.ARGB_8888)
        run {
            val c = Canvas(base)
            val m = Matrix()
            m.postTranslate(-src.width * 0.5f, -src.height * 0.5f)
            if (t.rotation90 != 0) m.postRotate(t.rotation90.toFloat())
            if (t.flipH || t.flipV) m.postScale(if (t.flipH) -1f else 1f, if (t.flipV) -1f else 1f)
            if (abs(t.straightenDeg) > 0.01f) {
                val scale = EditorMath.straightenAutoScale(rotW.toFloat(), rotH.toFloat(), t.straightenDeg)
                m.postRotate(t.straightenDeg)
                m.postScale(scale, scale)
            }
            m.postTranslate(rotW * 0.5f, rotH * 0.5f)
            val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            c.drawBitmap(src, m, p)
        }

        if (skipCropAndPerspective) return base

        var cur = base

        // 1b. Perspective Correction (`Matrix.setPolyToPoly`)
        if (t.hasPerspective && EditorMath.isConvexQuad(t.perspectiveTL, t.perspectiveTR, t.perspectiveBR, t.perspectiveBL)) {
            val w = cur.width.toFloat()
            val h = cur.height.toFloat()
            val srcPts = floatArrayOf(
                t.perspectiveTL.x * w, t.perspectiveTL.y * h,
                t.perspectiveTR.x * w, t.perspectiveTR.y * h,
                t.perspectiveBR.x * w, t.perspectiveBR.y * h,
                t.perspectiveBL.x * w, t.perspectiveBL.y * h
            )
            val dstPts = floatArrayOf(
                0f, 0f,
                w, 0f,
                w, h,
                0f, h
            )
            val pm = Matrix()
            if (pm.setPolyToPoly(srcPts, 0, dstPts, 0, 4)) {
                val warped = Bitmap.createBitmap(cur.width, cur.height, Bitmap.Config.ARGB_8888)
                val c = Canvas(warped)
                c.drawBitmap(cur, pm, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                cur.recycle()
                cur = warped
            }
        }

        // 1c. Crop
        if (t.hasCrop) {
            val left = (t.cropLeft.coerceIn(0f, 0.95f) * cur.width).roundToInt().coerceIn(0, cur.width - 1)
            val top = (t.cropTop.coerceIn(0f, 0.95f) * cur.height).roundToInt().coerceIn(0, cur.height - 1)
            val right = (t.cropRight.coerceIn(0.05f, 1f) * cur.width).roundToInt().coerceIn(left + 1, cur.width)
            val bottom = (t.cropBottom.coerceIn(0.05f, 1f) * cur.height).roundToInt().coerceIn(top + 1, cur.height)
            val cw = max(1, right - left)
            val ch = max(1, bottom - top)
            val cropped = Bitmap.createBitmap(cur, left, top, cw, ch)
            if (cropped !== cur) cur.recycle()
            cur = cropped
        }

        return cur
    }

    // ------------------------------------------------------------------ Stage 5: Draw & Retouch

    private fun applyStrokes(base: Bitmap, strokes: List<DrawStroke>): Bitmap {
        val w = base.width
        val h = base.height
        val minDim = min(w, h).toFloat().coerceAtLeast(1f)

        // Separate paint/retouch layer so ERASER cleanly restores underlying photo without punching holes!
        val overlay = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(overlay)

        var cachedMosaic: Bitmap? = null
        var cachedBlur: Bitmap? = null

        fun getMosaicSource(): Bitmap {
            cachedMosaic?.let { return it }
            val pixels = IntArray(w * h)
            base.getPixels(pixels, 0, w, 0, 0, w, h)
            EditorMath.applyPixelate(pixels, w, h, amount = 0.42f)
            return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                setPixels(pixels, 0, w, 0, 0, w, h)
                cachedMosaic = this
            }
        }

        fun getBlurSource(): Bitmap {
            cachedBlur?.let { return it }
            val pixels = IntArray(w * h)
            base.getPixels(pixels, 0, w, 0, 0, w, h)
            EditorMath.boxBlur3Pass(pixels, w, h, radius = max(3, (minDim * 0.025f).roundToInt()))
            return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                setPixels(pixels, 0, w, 0, 0, w, h)
                cachedBlur = this
            }
        }

        try {
            for (stroke in strokes) {
                if (stroke.points.isEmpty()) continue
                val strokePx = (stroke.sizeFraction * minDim).coerceIn(2f, minDim * 0.4f)
                val path = buildSmoothPath(stroke.points, w.toFloat(), h.toFloat())
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                    strokeWidth = strokePx
                    alpha = (stroke.opacity.coerceIn(0.05f, 1f) * 255f).roundToInt()
                    if (stroke.softness > 0.05f) {
                        maskFilter = BlurMaskFilter(
                            max(1f, strokePx * stroke.softness * 0.45f),
                            BlurMaskFilter.Blur.NORMAL
                        )
                    }
                }
                when (stroke.mode) {
                    BrushMode.PEN -> {
                        paint.color = stroke.colorArgb
                        paint.alpha = (stroke.opacity.coerceIn(0.05f, 1f) * 255f).roundToInt()
                    }
                    BrushMode.ERASER -> {
                        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
                        paint.alpha = 255
                    }
                    BrushMode.CLONE_STAMP -> {
                        val shader = BitmapShader(base, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                        val m = Matrix()
                        // Map destination pixel (x, y) to source pixel (x + offsetX, y + offsetY) => translate by (-offsetX, -offsetY)
                        m.setTranslate(-stroke.cloneOffsetX * w, -stroke.cloneOffsetY * h)
                        shader.setLocalMatrix(m)
                        paint.shader = shader
                    }
                    BrushMode.MOSAIC_BRUSH -> {
                        paint.shader = BitmapShader(getMosaicSource(), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                    }
                    BrushMode.BLUR_BRUSH -> {
                        paint.shader = BitmapShader(getBlurSource(), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                    }
                }
                if (stroke.points.size == 1) {
                    paint.style = Paint.Style.FILL
                    val pt = stroke.points[0]
                    canvas.drawCircle(pt.x * w, pt.y * h, strokePx * 0.5f, paint)
                } else {
                    canvas.drawPath(path, paint)
                }
            }

            val result = ensureMutable(base)
            Canvas(result).drawBitmap(overlay, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG))
            return result
        } finally {
            overlay.recycle()
            cachedMosaic?.recycle()
            cachedBlur?.recycle()
        }
    }

    private fun buildSmoothPath(points: List<NormPoint>, w: Float, h: Float): Path {
        val path = Path()
        val first = points[0]
        path.moveTo(first.x * w, first.y * h)
        if (points.size == 2) {
            path.lineTo(points[1].x * w, points[1].y * h)
            return path
        }
        for (i in 1 until points.size - 1) {
            val cx = points[i].x * w
            val cy = points[i].y * h
            val nx = (cx + points[i + 1].x * w) * 0.5f
            val ny = (cy + points[i + 1].y * h) * 0.5f
            path.quadTo(cx, cy, nx, ny)
        }
        val last = points.last()
        path.lineTo(last.x * w, last.y * h)
        return path
    }

    // ------------------------------------------------------------------ Stage 6: Overlays

    private fun drawOverlayLayer(
        canvas: Canvas,
        canvasW: Int,
        canvasH: Int,
        layer: OverlayLayer,
        stickerLoader: ((String) -> Bitmap?)?
    ) {
        val cx = layer.x * canvasW
        val cy = layer.y * canvasH
        val minDim = min(canvasW, canvasH).toFloat().coerceAtLeast(1f)
        val alphaInt = (layer.opacity.coerceIn(0.05f, 1f) * 255f).roundToInt()

        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(layer.rotationDeg)
        canvas.scale(layer.scale, layer.scale)

        when (layer) {
            is OverlayLayer.TextLayer -> drawTextLayer(canvas, minDim, layer, alphaInt)
            is OverlayLayer.ShapeLayer -> drawShapeLayer(canvas, canvasW.toFloat(), canvasH.toFloat(), minDim, layer, alphaInt)
            is OverlayLayer.ImageLayer -> {
                val bmp = stickerLoader?.invoke(layer.uriString)
                if (bmp != null && !bmp.isRecycled) {
                    val targetW = layer.widthNorm * canvasW
                    val aspect = bmp.height.toFloat() / bmp.width.coerceAtLeast(1).toFloat()
                    val targetH = targetW * aspect
                    val dst = RectF(-targetW * 0.5f, -targetH * 0.5f, targetW * 0.5f, targetH * 0.5f)
                    val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { alpha = alphaInt }
                    canvas.drawBitmap(bmp, null, dst, p)
                }
            }
        }
        canvas.restore()
    }

    private fun drawTextLayer(canvas: Canvas, minDim: Float, layer: OverlayLayer.TextLayer, alphaInt: Int) {
        if (layer.text.isBlank()) return
        val textSizePx = (minDim * 0.075f).coerceAtLeast(16f)
        val typeface = when (layer.fontStyle) {
            EditorFontStyle.SANS -> Typeface.SANS_SERIF
            EditorFontStyle.SERIF -> Typeface.SERIF
            EditorFontStyle.MONO -> Typeface.MONOSPACE
            EditorFontStyle.BOLD -> Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            EditorFontStyle.ITALIC -> Typeface.create(Typeface.SERIF, Typeface.ITALIC)
        }
        val paintAlign = when (layer.align) {
            EditorTextAlign.LEFT -> Paint.Align.LEFT
            EditorTextAlign.CENTER -> Paint.Align.CENTER
            EditorTextAlign.RIGHT -> Paint.Align.RIGHT
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = textSizePx
            this.typeface = typeface
            color = layer.colorArgb
            alpha = alphaInt
            textAlign = paintAlign
            if (layer.shadowEnabled) {
                setShadowLayer(textSizePx * 0.14f, 0f, textSizePx * 0.06f, Color.argb((alphaInt * 0.65f).toInt(), 0, 0, 0))
            }
        }
        val lines = layer.text.split("\n")
        val fm = fillPaint.fontMetrics
        val lineHeight = (fm.descent - fm.ascent) * 1.15f
        val maxLineW = lines.maxOfOrNull { fillPaint.measureText(it) } ?: 0f
        val totalH = lineHeight * lines.size

        if (layer.bgAlpha > 0.01f) {
            val padX = textSizePx * 0.45f
            val padY = textSizePx * 0.25f
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = layer.bgColorArgb
                alpha = (layer.bgAlpha.coerceIn(0f, 1f) * alphaInt).roundToInt()
            }
            val rect = RectF(
                -maxLineW * 0.5f - padX,
                -totalH * 0.5f - padY,
                maxLineW * 0.5f + padX,
                totalH * 0.5f + padY
            )
            canvas.drawRoundRect(rect, textSizePx * 0.35f, textSizePx * 0.35f, bgPaint)
        }

        val strokePaint = if (layer.strokeWidth > 0.1f) {
            Paint(fillPaint).apply {
                style = Paint.Style.STROKE
                strokeWidth = layer.strokeWidth * (minDim / 500f).coerceAtLeast(0.8f)
                strokeJoin = Paint.Join.ROUND
                color = layer.strokeColorArgb
                alpha = alphaInt
                clearShadowLayer()
            }
        } else null

        val startX = when (layer.align) {
            EditorTextAlign.LEFT -> -maxLineW * 0.5f
            EditorTextAlign.CENTER -> 0f
            EditorTextAlign.RIGHT -> maxLineW * 0.5f
        }
        var baseline = -totalH * 0.5f - fm.ascent
        for (line in lines) {
            if (strokePaint != null) canvas.drawText(line, startX, baseline, strokePaint)
            canvas.drawText(line, startX, baseline, fillPaint)
            baseline += lineHeight
        }
    }

    private fun drawShapeLayer(
        canvas: Canvas,
        canvasW: Float,
        canvasH: Float,
        minDim: Float,
        layer: OverlayLayer.ShapeLayer,
        alphaInt: Int
    ) {
        val hw = layer.widthNorm * canvasW * 0.5f
        val hh = layer.heightNorm * canvasH * 0.5f
        val strokePx = (layer.strokeWidth * (minDim / 600f)).coerceAtLeast(2f)

        val fillPaint = if (layer.fillEnabled && layer.kind != ShapeKind.LINE && layer.kind != ShapeKind.ARROW) {
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = layer.fillColorArgb
                alpha = alphaInt
            }
        } else null

        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = strokePx
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = layer.strokeColorArgb
            alpha = alphaInt
        }

        when (layer.kind) {
            ShapeKind.RECT -> {
                val r = RectF(-hw, -hh, hw, hh)
                val rad = min(hw, hh) * 0.12f
                fillPaint?.let { canvas.drawRoundRect(r, rad, rad, it) }
                canvas.drawRoundRect(r, rad, rad, strokePaint)
            }
            ShapeKind.OVAL -> {
                val r = RectF(-hw, -hh, hw, hh)
                fillPaint?.let { canvas.drawOval(r, it) }
                canvas.drawOval(r, strokePaint)
            }
            ShapeKind.LINE -> {
                canvas.drawLine(-hw, 0f, hw, 0f, strokePaint)
            }
            ShapeKind.ARROW -> {
                canvas.drawLine(-hw, 0f, hw, 0f, strokePaint)
                val head = min(hw * 0.55f, max(strokePx * 4f, hh * 0.8f))
                val angle = atan2(0f, hw * 2f)
                val a1 = angle + (5f * PI / 6f).toFloat()
                val a2 = angle - (5f * PI / 6f).toFloat()
                canvas.drawLine(hw, 0f, hw + head * cos(a1), head * sin(a1), strokePaint)
                canvas.drawLine(hw, 0f, hw + head * cos(a2), head * sin(a2), strokePaint)
            }
            ShapeKind.STAR -> {
                val path = buildStarPath(5, min(hw, hh), min(hw, hh) * 0.44f)
                fillPaint?.let { canvas.drawPath(path, it) }
                canvas.drawPath(path, strokePaint)
            }
            ShapeKind.POLYGON -> {
                val path = buildPolygonPath(6, min(hw, hh))
                fillPaint?.let { canvas.drawPath(path, it) }
                canvas.drawPath(path, strokePaint)
            }
        }
    }

    private fun buildStarPath(points: Int, outerR: Float, innerR: Float): Path {
        val path = Path()
        val total = points * 2
        for (i in 0 until total) {
            val r = if (i % 2 == 0) outerR else innerR
            val angle = -PI / 2.0 + i * PI / points
            val x = (r * cos(angle)).toFloat()
            val y = (r * sin(angle)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return path
    }

    private fun buildPolygonPath(sides: Int, radius: Float): Path {
        val path = Path()
        for (i in 0 until sides) {
            val angle = -PI / 2.0 + i * 2.0 * PI / sides
            val x = (radius * cos(angle)).toFloat()
            val y = (radius * sin(angle)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return path
    }

    // ------------------------------------------------------------------ Stage 7: Frame / Border

    private fun applyFrame(src: Bitmap, frame: FrameState): Bitmap {
        val w = src.width
        val h = src.height
        val pad = max(4, (min(w, h) * frame.widthFraction.coerceIn(0.01f, 0.25f)).roundToInt())

        return when (frame.style) {
            FrameStyle.NONE -> src
            FrameStyle.SOLID -> {
                val out = Bitmap.createBitmap(w + pad * 2, h + pad * 2, Bitmap.Config.ARGB_8888)
                val c = Canvas(out)
                c.drawColor(frame.colorArgb)
                c.drawBitmap(src, pad.toFloat(), pad.toFloat(), Paint(Paint.ANTI_ALIAS_FLAG))
                out
            }
            FrameStyle.ROUNDED -> {
                val out = Bitmap.createBitmap(w + pad * 2, h + pad * 2, Bitmap.Config.ARGB_8888)
                val c = Canvas(out)
                c.drawColor(frame.colorArgb)
                val rad = min(w, h) * frame.cornerRadiusFraction.coerceIn(0f, 0.25f)
                val path = Path().apply {
                    addRoundRect(RectF(pad.toFloat(), pad.toFloat(), (pad + w).toFloat(), (pad + h).toFloat()), rad, rad, Path.Direction.CW)
                }
                c.save()
                c.clipPath(path)
                c.drawBitmap(src, pad.toFloat(), pad.toFloat(), Paint(Paint.ANTI_ALIAS_FLAG))
                c.restore()
                out
            }
            FrameStyle.POLAROID -> {
                val bottomPad = (pad * 3.2f).roundToInt()
                val out = Bitmap.createBitmap(w + pad * 2, h + pad + bottomPad, Bitmap.Config.ARGB_8888)
                val c = Canvas(out)
                c.drawColor(frame.colorArgb)
                // Subtle inner shadow border around photo
                val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = max(1f, min(w, h) * 0.003f)
                    color = Color.argb(38, 0, 0, 0)
                }
                c.drawBitmap(src, pad.toFloat(), pad.toFloat(), Paint(Paint.ANTI_ALIAS_FLAG))
                c.drawRect(pad.toFloat(), pad.toFloat(), (pad + w).toFloat(), (pad + h).toFloat(), borderPaint)
                if (frame.caption.isNotBlank()) {
                    val isLightBg = (Color.red(frame.colorArgb) * 0.299 + Color.green(frame.colorArgb) * 0.587 + Color.blue(frame.colorArgb) * 0.114) > 128
                    val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = if (isLightBg) Color.rgb(42, 46, 50) else Color.rgb(235, 238, 240)
                        textSize = (bottomPad * 0.36f).coerceIn(14f, 96f)
                        textAlign = Paint.Align.CENTER
                        typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
                    }
                    val cy = pad + h + bottomPad * 0.58f
                    c.drawText(frame.caption, out.width * 0.5f, cy, textPaint)
                }
                out
            }
            FrameStyle.FILM -> {
                val sidePad = (pad * 1.4f).roundToInt()
                val out = Bitmap.createBitmap(w + sidePad * 2, h + pad * 2, Bitmap.Config.ARGB_8888)
                val c = Canvas(out)
                // Dark film base (uses chosen frame color if user picked non-white, else classic film black)
                val filmBg = if (frame.colorArgb == Color.WHITE) Color.rgb(18, 20, 22) else frame.colorArgb
                c.drawColor(filmBg)
                c.drawBitmap(src, sidePad.toFloat(), pad.toFloat(), Paint(Paint.ANTI_ALIAS_FLAG))
                // Sprocket holes on left and right margins
                val holePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(215, 242, 244, 246)
                }
                val holeW = sidePad * 0.52f
                val holeH = holeW * 1.35f
                val pitch = holeH * 1.85f
                val holeRad = holeW * 0.22f
                var y = pad * 0.6f
                while (y + holeH < out.height - pad * 0.3f) {
                    val lx = (sidePad - holeW) * 0.5f
                    val rx = out.width - sidePad + (sidePad - holeW) * 0.5f
                    c.drawRoundRect(RectF(lx, y, lx + holeW, y + holeH), holeRad, holeRad, holePaint)
                    c.drawRoundRect(RectF(rx, y, rx + holeW, y + holeH), holeRad, holeRad, holePaint)
                    y += pitch
                }
                out
            }
        }
    }

    /** Utility to load an imported watermark/sticker image cleanly capped at 1024px. */
    fun decodeStickerUri(context: Context, uri: Uri, maxEdge: Int = 1024): Bitmap? {
        return runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            var sample = 1
            while (max(opts.outWidth, opts.outHeight) / sample > maxEdge) sample *= 2
            val decOpts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, decOpts) }
        }.getOrNull()
    }

    private fun ensureMutable(bmp: Bitmap): Bitmap {
        if (bmp.isMutable) return bmp
        val copy = bmp.copy(Bitmap.Config.ARGB_8888, true)
        bmp.recycle()
        return copy
    }
}
