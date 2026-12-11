package com.agallary.editor

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin image processing mathematics, LUT builders, pixel filters, and geometry helpers.
 * Zero Android framework runtime dependency so every algorithm is fast and 100% JVM unit-testable.
 */
object EditorMath {

    // ------------------------------------------------------------------ Curves (Fritsch-Carlson Monotone Cubic Spline)

    /**
     * Builds a 256-entry LUT (`0..255`) from curve control points using the Fritsch-Carlson
     * monotone cubic Hermite spline (eliminates Runge oscillation and preserves monotonicity).
     */
    fun buildCurveLut(rawPoints: List<CurvePoint>): IntArray {
        val lut = IntArray(256) { it }
        if (rawPoints.isEmpty()) return lut

        // Sort by x and deduplicate points closer than 1e-4
        val sorted = rawPoints
            .map { CurvePoint(it.x.coerceIn(0f, 1f), it.y.coerceIn(0f, 1f)) }
            .sortedBy { it.x }
        val pts = ArrayList<CurvePoint>(sorted.size)
        for (p in sorted) {
            if (pts.isEmpty() || p.x - pts.last().x >= 1e-4f) {
                pts.add(p)
            } else {
                pts[pts.lastIndex] = p
            }
        }
        if (pts.size == 1) {
            val v = (pts[0].y * 255f).roundToInt().coerceIn(0, 255)
            lut.fill(v)
            return lut
        }
        val n = pts.size
        val xs = FloatArray(n) { pts[it].x }
        val ys = FloatArray(n) { pts[it].y }
        val dx = FloatArray(n - 1) { xs[it + 1] - xs[it] }
        val slope = FloatArray(n - 1) { (ys[it + 1] - ys[it]) / dx[it].coerceAtLeast(1e-6f) }

        val m = FloatArray(n)
        m[0] = slope[0]
        m[n - 1] = slope[n - 2]
        for (i in 1 until n - 1) {
            if (slope[i - 1] * slope[i] <= 0f) {
                m[i] = 0f
            } else {
                val w1 = 2f * dx[i] + dx[i - 1]
                val w2 = dx[i] + 2f * dx[i - 1]
                m[i] = (w1 + w2) / (w1 / slope[i - 1] + w2 / slope[i])
            }
        }
        // Fritsch-Carlson overshoot clamp
        for (i in 0 until n - 1) {
            val s = slope[i]
            if (abs(s) < 1e-6f) {
                m[i] = 0f
                m[i + 1] = 0f
            } else {
                val a = m[i] / s
                val b = m[i + 1] / s
                val h = hypot(a, b)
                if (h > 3f) {
                    val t = 3f / h
                    m[i] = t * a * s
                    m[i + 1] = t * b * s
                }
            }
        }

        var seg = 0
        for (i in 0..255) {
            val x = i / 255f
            val y = when {
                x <= xs[0] -> ys[0]
                x >= xs[n - 1] -> ys[n - 1]
                else -> {
                    while (seg < n - 2 && x > xs[seg + 1]) seg++
                    val h = dx[seg].coerceAtLeast(1e-6f)
                    val t = ((x - xs[seg]) / h).coerceIn(0f, 1f)
                    val t2 = t * t
                    val t3 = t2 * t
                    val h00 = 2f * t3 - 3f * t2 + 1f
                    val h10 = t3 - 2f * t2 + t
                    val h01 = -2f * t3 + 3f * t2
                    val h11 = t3 - t2
                    h00 * ys[seg] + h10 * h * m[seg] + h01 * ys[seg + 1] + h11 * h * m[seg + 1]
                }
            }
            lut[i] = (y * 255f).roundToInt().coerceIn(0, 255)
        }
        return lut
    }

    // ------------------------------------------------------------------ Levels LUT

    fun buildLevelsLut(levels: LevelsState): IntArray {
        val lut = IntArray(256)
        val inB = levels.inBlack.coerceIn(0f, 0.98f)
        val inW = levels.inWhite.coerceIn(inB + 0.01f, 1f)
        val invRange = 1f / (inW - inB)
        val invGamma = 1f / levels.inMid.coerceIn(0.1f, 5f)
        val outB = levels.outBlack.coerceIn(0f, 1f)
        val outW = levels.outWhite.coerceIn(0f, 1f)
        for (i in 0..255) {
            val x = i / 255f
            val norm = ((x - inB) * invRange).coerceIn(0f, 1f)
            val mid = norm.pow(invGamma)
            val mapped = outB + mid * (outW - outB)
            lut[i] = (mapped * 255f).roundToInt().coerceIn(0, 255)
        }
        return lut
    }

    // ------------------------------------------------------------------ Histogram & Auto-Levels / Auto-Contrast

    fun computeHistogram(pixels: IntArray, width: Int, height: Int, bins: Int = 64): HistogramData {
        if (pixels.isEmpty() || width <= 0 || height <= 0 || bins <= 0) return HistogramData.EMPTY
        val rCnt = IntArray(bins)
        val gCnt = IntArray(bins)
        val bCnt = IntArray(bins)
        val yCnt = IntArray(bins)
        val step = max(1, (pixels.size / 65536))
        val scale = (bins - 1) / 255f
        var idx = 0
        while (idx < pixels.size) {
            val px = pixels[idx]
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            val luma = ((77 * r + 150 * g + 29 * b) ushr 8).coerceIn(0, 255)
            rCnt[(r * scale).toInt()]++
            gCnt[(g * scale).toInt()]++
            bCnt[(b * scale).toInt()]++
            yCnt[(luma * scale).toInt()]++
            idx += step
        }
        // Normalize using 98th percentile peak (ignore pure black/white spikes so curve stays readable)
        fun normalize(arr: IntArray): FloatArray {
            var peak = 1
            for (i in 1 until arr.size - 1) {
                if (arr[i] > peak) peak = arr[i]
            }
            if (peak <= 1) {
                for (v in arr) if (v > peak) peak = v
            }
            val inv = 1f / peak.coerceAtLeast(1)
            return FloatArray(arr.size) { (arr[it] * inv).coerceIn(0f, 1f) }
        }
        return HistogramData(
            luma = normalize(yCnt),
            red = normalize(rCnt),
            green = normalize(gCnt),
            blue = normalize(bCnt)
        )
    }

    /** Compute `(low, high)` percentile bounds (default 0.5% .. 99.5%) for a 256-bin histogram. */
    private fun percentileBounds(hist: IntArray, total: Int, lowFrac: Float = 0.005f, highFrac: Float = 0.995f): Pair<Int, Int> {
        if (total <= 0) return 0 to 255
        val lowTarget = (total * lowFrac).toInt().coerceAtLeast(1)
        val highTarget = (total * highFrac).toInt().coerceAtLeast(1)
        var acc = 0
        var low = 0
        for (i in 0..255) {
            acc += hist[i]
            if (acc >= lowTarget) {
                low = i
                break
            }
        }
        acc = 0
        var high = 255
        for (i in 0..255) {
            acc += hist[i]
            if (acc >= highTarget) {
                high = i
                break
            }
        }
        if (high <= low) return 0 to 255
        return low to high
    }

    // ------------------------------------------------------------------ Unified Color & Tone Pass

    /**
     * Applies Color adjustments + Curves + Levels + Filter Preset + Posterize + Invert in-place on `pixels`.
     * Combines all scalar/channel transforms into precomputed 256-entry LUTs for maximum throughput.
     */
    fun applyColorAndTone(
        pixels: IntArray,
        color: ColorAdjustments,
        curves: CurvesState,
        levels: LevelsState,
        effects: EffectsState
    ) {
        val hasPreset = effects.preset != FilterPreset.ORIGINAL && effects.presetIntensity > 0.001f
        val hasPosterize = effects.posterize >= 2
        if (color.isIdentity && curves.isIdentity && levels.isIdentity && !hasPreset && !hasPosterize && !effects.invert) {
            return
        }

        // 1. Auto-Levels / Auto-Contrast stretch LUTs (per-channel or shared luma)
        var autoR = IntArray(256) { it }
        var autoG = IntArray(256) { it }
        var autoB = IntArray(256) { it }
        if (color.autoLevels || color.autoContrast) {
            val hR = IntArray(256)
            val hG = IntArray(256)
            val hB = IntArray(256)
            val hY = IntArray(256)
            val step = max(1, pixels.size / 131072)
            var count = 0
            var i = 0
            while (i < pixels.size) {
                val px = pixels[i]
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                hR[r]++
                hG[g]++
                hB[b]++
                hY[(77 * r + 150 * g + 29 * b) ushr 8]++
                count++
                i += step
            }
            fun stretchLut(lo: Int, hi: Int): IntArray {
                val range = (hi - lo).coerceAtLeast(1)
                return IntArray(256) { (((it - lo) * 255) / range).coerceIn(0, 255) }
            }
            if (color.autoLevels) {
                val (rLo, rHi) = percentileBounds(hR, count)
                val (gLo, gHi) = percentileBounds(hG, count)
                val (bLo, bHi) = percentileBounds(hB, count)
                autoR = stretchLut(rLo, rHi)
                autoG = stretchLut(gLo, gHi)
                autoB = stretchLut(bLo, bHi)
            } else {
                val (yLo, yHi) = percentileBounds(hY, count)
                val shared = stretchLut(yLo, yHi)
                autoR = shared
                autoG = shared
                autoB = shared
            }
        }

        // 2. Build scalar tone LUT (exposure, brightness, contrast, gamma) + levels + curves + posterize + invert
        val expMul = 2.0.pow(color.exposure.toDouble()).toFloat()
        val brightOff = color.brightness * 0.45f
        val contrastSlope = if (color.contrast >= 0f) {
            1f + color.contrast * 1.6f
        } else {
            (1f + color.contrast * 0.75f).coerceAtLeast(0.15f)
        }
        val invGamma = 1f / color.gamma.coerceIn(0.2f, 3.0f)

        val baseToneLut = IntArray(256) { i ->
            var v = (i / 255f) * expMul + brightOff
            v = (v - 0.5f) * contrastSlope + 0.5f
            v = v.coerceIn(0f, 1f).pow(invGamma)
            (v * 255f).roundToInt().coerceIn(0, 255)
        }

        val levelsLut = if (levels.isIdentity) null else buildLevelsLut(levels)
        val rgbCurve = if (CurvesState.isDefaultCurve(curves.rgb)) null else buildCurveLut(curves.rgb)
        val rCurve = if (CurvesState.isDefaultCurve(curves.red)) null else buildCurveLut(curves.red)
        val gCurve = if (CurvesState.isDefaultCurve(curves.green)) null else buildCurveLut(curves.green)
        val bCurve = if (CurvesState.isDefaultCurve(curves.blue)) null else buildCurveLut(curves.blue)

        fun composeChannelLut(autoLut: IntArray, chCurve: IntArray?): IntArray = IntArray(256) { i ->
            var v = autoLut[i]
            v = baseToneLut[v]
            if (levelsLut != null) v = levelsLut[v]
            if (rgbCurve != null) v = rgbCurve[v]
            if (chCurve != null) v = chCurve[v]
            v
        }

        val lutR = composeChannelLut(autoR, rCurve)
        val lutG = composeChannelLut(autoG, gCurve)
        val lutB = composeChannelLut(autoB, bCurve)

        val needHighlightsShadows = abs(color.highlights) > 0.001f || abs(color.shadows) > 0.001f
        val needTempTint = abs(color.temperature) > 0.001f || abs(color.tint) > 0.001f
        val needSatVibHue = abs(color.saturation) > 0.001f || abs(color.vibrance) > 0.001f || abs(color.hue) > 0.1f

        val hueRad = color.hue * (PI / 180.0)
        val cosH = cos(hueRad).toFloat()
        val sinH = sin(hueRad).toFloat()
        // Rodrigues rotation matrix around (1/sqrt3, 1/sqrt3, 1/sqrt3)
        val k = 1f / 3f
        val sq = sqrt(k)
        val m00 = cosH + (1f - cosH) * k
        val m01 = k * (1f - cosH) - sq * sinH
        val m02 = k * (1f - cosH) + sq * sinH
        val m10 = k * (1f - cosH) + sq * sinH
        val m11 = cosH + k * (1f - cosH)
        val m12 = k * (1f - cosH) - sq * sinH
        val m20 = k * (1f - cosH) - sq * sinH
        val m21 = k * (1f - cosH) + sq * sinH
        val m22 = cosH + k * (1f - cosH)
        val hasHue = abs(color.hue) > 0.1f

        val tempR = color.temperature * 28f
        val tempB = -color.temperature * 28f
        val tintG = -color.tint * 22f
        val tintRB = color.tint * 11f

        val postLevels = effects.posterize.coerceIn(2, 16)
        val postStep = 255f / (postLevels - 1).coerceAtLeast(1)

        val satMul = 1f + color.saturation
        val vibAmt = color.vibrance

        val preset = effects.preset
        val presetAmt = effects.presetIntensity.coerceIn(0f, 1f)

        for (idx in pixels.indices) {
            val px = pixels[idx]
            val a = px and (0xFF shl 24)
            var r = lutR[(px ushr 16) and 0xFF].toFloat()
            var g = lutG[(px ushr 8) and 0xFF].toFloat()
            var b = lutB[px and 0xFF].toFloat()

            if (needHighlightsShadows) {
                val lum = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
                if (abs(color.shadows) > 0.001f) {
                    val w = (1f - lum) * (1f - lum)
                    val delta = color.shadows * w * 95f
                    r += delta
                    g += delta
                    b += delta
                }
                if (abs(color.highlights) > 0.001f) {
                    val w = lum * lum
                    val delta = color.highlights * w * 95f
                    r += delta
                    g += delta
                    b += delta
                }
            }

            if (needTempTint) {
                r += tempR + tintRB
                g += tintG
                b += tempB + tintRB
            }

            if (needSatVibHue) {
                if (hasHue) {
                    val nr = r * m00 + g * m01 + b * m02
                    val ng = r * m10 + g * m11 + b * m12
                    val nb = r * m20 + g * m21 + b * m22
                    r = nr; g = ng; b = nb
                }
                val luma = 0.299f * r + 0.587f * g + 0.114f * b
                if (abs(color.saturation) > 0.001f) {
                    r = luma + (r - luma) * satMul
                    g = luma + (g - luma) * satMul
                    b = luma + (b - luma) * satMul
                }
                if (abs(vibAmt) > 0.001f) {
                    val mx = max(r, max(g, b))
                    val mn = min(r, min(g, b))
                    val curSat = if (mx > 1f) (mx - mn) / mx else 0f
                    // Gentle skin-tone protection: lower boost when R > G > B
                    val skinFactor = if (r > g && g > b && r - b > 15f) 0.55f else 1f
                    val boost = 1f + vibAmt * (1f - curSat) * skinFactor
                    r = luma + (r - luma) * boost
                    g = luma + (g - luma) * boost
                    b = luma + (b - luma) * boost
                }
            }

            if (hasPreset) {
                val pr = r.coerceIn(0f, 255f)
                val pg = g.coerceIn(0f, 255f)
                val pb = b.coerceIn(0f, 255f)
                var tr = pr
                var tg = pg
                var tb = pb
                val lum = 0.299f * pr + 0.587f * pg + 0.114f * pb
                when (preset) {
                    FilterPreset.ORIGINAL -> Unit
                    FilterPreset.VIVID -> {
                        tr = (lum + (pr - lum) * 1.38f - 128f) * 1.12f + 128f
                        tg = (lum + (pg - lum) * 1.38f - 128f) * 1.12f + 128f
                        tb = (lum + (pb - lum) * 1.38f - 128f) * 1.12f + 128f
                    }
                    FilterPreset.SOFT -> {
                        tr = (pr * 0.88f + 22f) * 0.96f + lum * 0.04f
                        tg = (pg * 0.88f + 21f) * 0.96f + lum * 0.04f
                        tb = (pb * 0.86f + 24f) * 0.96f + lum * 0.04f
                    }
                    FilterPreset.FILM -> {
                        tr = pr * 1.06f + 8f
                        tg = pg * 1.01f + 6f
                        tb = pb * 0.90f + 16f
                    }
                    FilterPreset.VINTAGE -> {
                        tr = pr * 0.393f + pg * 0.769f + pb * 0.189f
                        tg = pr * 0.349f + pg * 0.686f + pb * 0.168f
                        tb = pr * 0.272f + pg * 0.534f + pb * 0.131f
                        tr = tr * 0.88f + 18f
                        tg = tg * 0.86f + 14f
                        tb = tb * 0.82f + 12f
                    }
                    FilterPreset.BW_HIGH_CONTRAST -> {
                        val bw = ((lum - 128f) * 1.42f + 128f).coerceIn(0f, 255f)
                        tr = bw; tg = bw; tb = bw
                    }
                    FilterPreset.JAPANESE -> {
                        // Airy bright cyan-pastel lift
                        tr = lum + (pr - lum) * 0.82f + 10f
                        tg = lum + (pg - lum) * 0.86f + 15f
                        tb = lum + (pb - lum) * 0.92f + 22f
                    }
                    FilterPreset.COOL -> {
                        tr = pr * 0.90f
                        tg = pg * 1.00f + 4f
                        tb = pb * 1.14f + 12f
                    }
                    FilterPreset.WARM_SUN -> {
                        tr = pr * 1.14f + 12f
                        tg = pg * 1.04f + 5f
                        tb = pb * 0.86f
                    }
                    FilterPreset.CINEMA -> {
                        // Teal shadows + warm golden highlights
                        val t = (lum / 255f).coerceIn(0f, 1f)
                        tr = ((pr - 128f) * 1.15f + 128f) + (t - 0.45f) * 26f
                        tg = ((pg - 128f) * 1.12f + 128f) + (0.5f - abs(t - 0.5f)) * 8f
                        tb = ((pb - 128f) * 1.15f + 128f) + (0.55f - t) * 28f
                    }
                }
                r = pr + (tr - pr) * presetAmt
                g = pg + (tg - pg) * presetAmt
                b = pb + (tb - pb) * presetAmt
            }

            var ri = r.roundToInt().coerceIn(0, 255)
            var gi = g.roundToInt().coerceIn(0, 255)
            var bi = b.roundToInt().coerceIn(0, 255)

            if (hasPosterize) {
                ri = (floor(ri / postStep + 0.5f) * postStep).roundToInt().coerceIn(0, 255)
                gi = (floor(gi / postStep + 0.5f) * postStep).roundToInt().coerceIn(0, 255)
                bi = (floor(bi / postStep + 0.5f) * postStep).roundToInt().coerceIn(0, 255)
            }
            if (effects.invert) {
                ri = 255 - ri
                gi = 255 - gi
                bi = 255 - bi
            }
            pixels[idx] = a or (ri shl 16) or (gi shl 8) or bi
        }
    }

    // ------------------------------------------------------------------ Spatial & Artistic Effects

    /**
     * Fast O(W*H) 3-pass separable box blur approximating a true Gaussian blur for any radius.
     */
    fun boxBlur3Pass(pixels: IntArray, width: Int, height: Int, radius: Int) {
        if (radius <= 0 || width < 2 || height < 2) return
        val r = radius.coerceAtMost(min(width, height) / 2).coerceAtLeast(1)
        val tmp = IntArray(pixels.size)
        repeat(3) {
            boxBlurH(pixels, tmp, width, height, r)
            boxBlurV(tmp, pixels, width, height, r)
        }
    }

    private fun boxBlurH(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val div = r * 2 + 1
        val inv = 1f / div
        for (y in 0 until h) {
            val row = y * w
            var rSum = 0; var gSum = 0; var bSum = 0; var aSum = 0
            for (k in -r..r) {
                val px = src[row + k.coerceIn(0, w - 1)]
                aSum += (px ushr 24) and 0xFF
                rSum += (px ushr 16) and 0xFF
                gSum += (px ushr 8) and 0xFF
                bSum += px and 0xFF
            }
            for (x in 0 until w) {
                dst[row + x] = ((aSum * inv).toInt() shl 24) or
                    ((rSum * inv).toInt() shl 16) or
                    ((gSum * inv).toInt() shl 8) or
                    (bSum * inv).toInt()
                val outPx = src[row + (x - r).coerceAtLeast(0)]
                val inPx = src[row + (x + r + 1).coerceAtMost(w - 1)]
                aSum += ((inPx ushr 24) and 0xFF) - ((outPx ushr 24) and 0xFF)
                rSum += ((inPx ushr 16) and 0xFF) - ((outPx ushr 16) and 0xFF)
                gSum += ((inPx ushr 8) and 0xFF) - ((outPx ushr 8) and 0xFF)
                bSum += (inPx and 0xFF) - (outPx and 0xFF)
            }
        }
    }

    private fun boxBlurV(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val div = r * 2 + 1
        val inv = 1f / div
        for (x in 0 until w) {
            var rSum = 0; var gSum = 0; var bSum = 0; var aSum = 0
            for (k in -r..r) {
                val px = src[k.coerceIn(0, h - 1) * w + x]
                aSum += (px ushr 24) and 0xFF
                rSum += (px ushr 16) and 0xFF
                gSum += (px ushr 8) and 0xFF
                bSum += px and 0xFF
            }
            for (y in 0 until h) {
                dst[y * w + x] = ((aSum * inv).toInt() shl 24) or
                    ((rSum * inv).toInt() shl 16) or
                    ((gSum * inv).toInt() shl 8) or
                    (bSum * inv).toInt()
                val outPx = src[(y - r).coerceAtLeast(0) * w + x]
                val inPx = src[(y + r + 1).coerceAtMost(h - 1) * w + x]
                aSum += ((inPx ushr 24) and 0xFF) - ((outPx ushr 24) and 0xFF)
                rSum += ((inPx ushr 16) and 0xFF) - ((outPx ushr 16) and 0xFF)
                gSum += ((inPx ushr 8) and 0xFF) - ((outPx ushr 8) and 0xFF)
                bSum += (inPx and 0xFF) - (outPx and 0xFF)
            }
        }
    }

    /** Unsharp mask sharpen (`amount` in `0f..1f`). */
    fun applySharpen(pixels: IntArray, width: Int, height: Int, amount: Float) {
        if (amount <= 0.001f || width < 3 || height < 3) return
        val blurred = pixels.copyOf()
        boxBlur3Pass(blurred, width, height, radius = max(1, min(width, height) / 400))
        val gain = amount * 2.2f
        for (i in pixels.indices) {
            val orig = pixels[i]
            val blur = blurred[i]
            val a = orig and (0xFF shl 24)
            val r = (((orig ushr 16) and 0xFF) + (((orig ushr 16) and 0xFF) - ((blur ushr 16) and 0xFF)) * gain).roundToInt().coerceIn(0, 255)
            val g = (((orig ushr 8) and 0xFF) + (((orig ushr 8) and 0xFF) - ((blur ushr 8) and 0xFF)) * gain).roundToInt().coerceIn(0, 255)
            val b = ((orig and 0xFF) + ((orig and 0xFF) - (blur and 0xFF)) * gain).roundToInt().coerceIn(0, 255)
            pixels[i] = a or (r shl 16) or (g shl 8) or b
        }
    }

    /** Smooth radial vignette (`amount` in `0f..1f`). */
    fun applyVignette(pixels: IntArray, width: Int, height: Int, amount: Float) {
        if (amount <= 0.001f || width <= 0 || height <= 0) return
        val cx = width * 0.5f
        val cy = height * 0.5f
        val invRx = 1f / max(1f, cx)
        val invRy = 1f / max(1f, cy)
        for (y in 0 until height) {
            val dy = (y - cy) * invRy
            val dy2 = dy * dy
            val row = y * width
            for (x in 0 until width) {
                val dx = (x - cx) * invRx
                val d2 = dx * dx + dy2 // 0 at center, ~1 at edges, 2 at corners
                val t = ((d2 - 0.30f) / 1.50f).coerceIn(0f, 1f)
                val factor = (1f - amount * 0.85f * t * t).coerceIn(0.08f, 1f)
                val px = pixels[row + x]
                val a = px and (0xFF shl 24)
                val r = (((px ushr 16) and 0xFF) * factor).toInt()
                val g = (((px ushr 8) and 0xFF) * factor).toInt()
                val b = ((px and 0xFF) * factor).toInt()
                pixels[row + x] = a or (r shl 16) or (g shl 8) or b
            }
        }
    }

    /** Deterministic monochrome film grain (`amount` in `0f..1f`). */
    fun applyGrain(pixels: IntArray, width: Int, height: Int, amount: Float) {
        if (amount <= 0.001f) return
        val amp = (amount * 48f).roundToInt()
        if (amp <= 0) return
        var seed = 0x9E3779B9.toInt() xor (width * 31 + height)
        for (i in pixels.indices) {
            seed = seed xor (seed shl 13)
            seed = seed xor (seed ushr 17)
            seed = seed xor (seed shl 5)
            val noise = ((seed and 0xFF) - 128) * amp / 128
            val px = pixels[i]
            val a = px and (0xFF shl 24)
            val r = (((px ushr 16) and 0xFF) + noise).coerceIn(0, 255)
            val g = (((px ushr 8) and 0xFF) + noise).coerceIn(0, 255)
            val b = ((px and 0xFF) + noise).coerceIn(0, 255)
            pixels[i] = a or (r shl 16) or (g shl 8) or b
        }
    }

    /** Pencil sketch via grayscale + inverted blurred color-dodge blend (`amount` in `0f..1f`). */
    fun applySketch(pixels: IntArray, width: Int, height: Int, amount: Float) {
        if (amount <= 0.001f || width < 3 || height < 3) return
        val invGray = IntArray(pixels.size)
        val gray = IntArray(pixels.size)
        for (i in pixels.indices) {
            val px = pixels[i]
            val l = (77 * ((px ushr 16) and 0xFF) + 150 * ((px ushr 8) and 0xFF) + 29 * (px and 0xFF)) ushr 8
            gray[i] = l
            val inv = 255 - l
            invGray[i] = (0xFF shl 24) or (inv shl 16) or (inv shl 8) or inv
        }
        val blurRadius = max(2, min(width, height) / 140).coerceAtMost(12)
        boxBlur3Pass(invGray, width, height, blurRadius)
        for (i in pixels.indices) {
            val g = gray[i]
            val b = invGray[i] and 0xFF
            val dodge = if (b >= 255) 255 else min(255, (g shl 8) / (255 - b).coerceAtLeast(1))
            val orig = pixels[i]
            val a = orig and (0xFF shl 24)
            val r = (((orig ushr 16) and 0xFF) + (dodge - ((orig ushr 16) and 0xFF)) * amount).roundToInt().coerceIn(0, 255)
            val gr = (((orig ushr 8) and 0xFF) + (dodge - ((orig ushr 8) and 0xFF)) * amount).roundToInt().coerceIn(0, 255)
            val bl = ((orig and 0xFF) + (dodge - (orig and 0xFF)) * amount).roundToInt().coerceIn(0, 255)
            pixels[i] = a or (r shl 16) or (gr shl 8) or bl
        }
    }

    /**
     * Oil painting / painterly effect: dominant intensity-bin mode filter in a local neighborhood.
     */
    fun applyOilPaint(pixels: IntArray, width: Int, height: Int, amount: Float) {
        if (amount <= 0.001f || width < 4 || height < 4) return
        val radius = (1 + (amount * 3.5f).roundToInt()).coerceIn(1, 4)
        val levels = 12
        val src = pixels.copyOf()
        val counts = IntArray(levels)
        val sumR = IntArray(levels)
        val sumG = IntArray(levels)
        val sumB = IntArray(levels)

        for (y in 0 until height) {
            val y0 = (y - radius).coerceAtLeast(0)
            val y1 = (y + radius).coerceAtMost(height - 1)
            for (x in 0 until width) {
                val x0 = (x - radius).coerceAtLeast(0)
                val x1 = (x + radius).coerceAtMost(width - 1)
                counts.fill(0)
                sumR.fill(0)
                sumG.fill(0)
                sumB.fill(0)
                var bestBin = 0
                var bestCount = 0
                for (ny in y0..y1) {
                    val row = ny * width
                    for (nx in x0..x1) {
                        val px = src[row + nx]
                        val r = (px ushr 16) and 0xFF
                        val g = (px ushr 8) and 0xFF
                        val b = px and 0xFF
                        val bin = (((r + g + b) * levels) / 766).coerceIn(0, levels - 1)
                        val c = ++counts[bin]
                        sumR[bin] += r
                        sumG[bin] += g
                        sumB[bin] += b
                        if (c > bestCount) {
                            bestCount = c
                            bestBin = bin
                        }
                    }
                }
                val orig = src[y * width + x]
                val a = orig and (0xFF shl 24)
                val pr = sumR[bestBin] / bestCount.coerceAtLeast(1)
                val pg = sumG[bestBin] / bestCount.coerceAtLeast(1)
                val pb = sumB[bestBin] / bestCount.coerceAtLeast(1)
                val or = (orig ushr 16) and 0xFF
                val og = (orig ushr 8) and 0xFF
                val ob = orig and 0xFF
                val fr = (or + (pr - or) * amount).roundToInt().coerceIn(0, 255)
                val fg = (og + (pg - og) * amount).roundToInt().coerceIn(0, 255)
                val fb = (ob + (pb - ob) * amount).roundToInt().coerceIn(0, 255)
                pixels[y * width + x] = a or (fr shl 16) or (fg shl 8) or fb
            }
        }
    }

    /** Global mosaic pixelation (`amount` in `0f..1f`). */
    fun applyPixelate(pixels: IntArray, width: Int, height: Int, amount: Float) {
        if (amount <= 0.001f || width < 2 || height < 2) return
        val maxBlock = max(4, min(width, height) / 14)
        val block = max(2, (2 + amount * (maxBlock - 2)).roundToInt())
        var y = 0
        while (y < height) {
            val yEnd = min(height, y + block)
            var x = 0
            while (x < width) {
                val xEnd = min(width, x + block)
                var aSum = 0L; var rSum = 0L; var gSum = 0L; var bSum = 0L
                var cnt = 0
                for (by in y until yEnd) {
                    val row = by * width
                    for (bx in x until xEnd) {
                        val px = pixels[row + bx]
                        aSum += (px ushr 24) and 0xFF
                        rSum += (px ushr 16) and 0xFF
                        gSum += (px ushr 8) and 0xFF
                        bSum += px and 0xFF
                        cnt++
                    }
                }
                val avg = ((aSum / cnt).toInt() shl 24) or
                    ((rSum / cnt).toInt() shl 16) or
                    ((gSum / cnt).toInt() shl 8) or
                    (bSum / cnt).toInt()
                for (by in y until yEnd) {
                    val row = by * width
                    for (bx in x until xEnd) {
                        pixels[row + bx] = avg
                    }
                }
                x = xEnd
            }
            y = yEnd
        }
    }

    // ------------------------------------------------------------------ Geometry Helpers

    /** Returns inscribed scale factor (>= 1f) so rotating a `w x h` rect by `angleDeg` leaves no blank corners. */
    fun straightenAutoScale(width: Float, height: Float, angleDeg: Float): Float {
        if (abs(angleDeg) < 0.01f || width <= 0f || height <= 0f) return 1f
        val rad = abs(angleDeg) * (PI / 180.0)
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        val scaleW = c + s * (height / width)
        val scaleH = c + s * (width / height)
        return max(scaleW, scaleH).coerceAtLeast(1f)
    }

    /** Computes a centered normalized crop rectangle matching `targetAspect` on an image of aspect `imageAspect`. */
    fun centeredCropForAspect(imageAspect: Float, targetAspect: Float): TransformState {
        val imgA = imageAspect.coerceAtLeast(0.05f)
        val tgtA = targetAspect.coerceAtLeast(0.05f)
        return if (tgtA > imgA) {
            val normH = (imgA / tgtA).coerceIn(0.05f, 1f)
            val margin = (1f - normH) * 0.5f
            TransformState(cropLeft = 0f, cropTop = margin, cropRight = 1f, cropBottom = 1f - margin)
        } else {
            val normW = (tgtA / imgA).coerceIn(0.05f, 1f)
            val margin = (1f - normW) * 0.5f
            TransformState(cropLeft = margin, cropTop = 0f, cropRight = 1f - margin, cropBottom = 1f)
        }
    }

    /** Verifies a perspective quad (TL, TR, BR, BL) is strictly convex and non-degenerate. */
    fun isConvexQuad(tl: NormPoint, tr: NormPoint, br: NormPoint, bl: NormPoint): Boolean {
        val pts = arrayOf(tl, tr, br, bl)
        var sign = 0
        for (i in 0 until 4) {
            val a = pts[i]
            val b = pts[(i + 1) % 4]
            val c = pts[(i + 2) % 4]
            val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
            if (abs(cross) < 1e-4f) return false
            val s = if (cross > 0f) 1 else -1
            if (sign == 0) sign = s else if (sign != s) return false
        }
        return true
    }

    /** Computes resized dimensions honoring aspect-ratio lock and safe pixel bounds (`16..16384`). */
    fun computeResizeDimensions(
        srcW: Int,
        srcH: Int,
        reqW: Int?,
        reqH: Int?,
        lockAspect: Boolean
    ): Pair<Int, Int> {
        val safeSrcW = srcW.coerceAtLeast(1)
        val safeSrcH = srcH.coerceAtLeast(1)
        val aspect = safeSrcW.toDouble() / safeSrcH.toDouble()
        return when {
            reqW != null && lockAspect -> {
                val w = reqW.coerceIn(16, 16384)
                val h = (w / aspect).roundToInt().coerceIn(16, 16384)
                w to h
            }
            reqH != null && lockAspect -> {
                val h = reqH.coerceIn(16, 16384)
                val w = (h * aspect).roundToInt().coerceIn(16, 16384)
                w to h
            }
            else -> {
                val w = (reqW ?: safeSrcW).coerceIn(16, 16384)
                val h = (reqH ?: safeSrcH).coerceIn(16, 16384)
                w to h
            }
        }
    }
}
