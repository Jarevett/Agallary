package com.agallary.ai

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 纯 Kotlin OCR 后处理、旋转最小外接矩形、透视矫正与 CTC 解码模块（零 OpenCV / native 依赖，纯 JVM 可单测）。
 *
 * 2.4.1 核心升级：
 * 1. **轮廓凸包 + 最小外接旋转矩形 (`convexHull` + `minAreaRect`)**：替代旧版水平矩形，彻底解决倾斜拍照/斜拍文档文字被裁歪压扁问题；
 * 2. **标准 DBNet 面积周长比外扩 (`unclipRect`, `d = area * ratio / perimeter`, `ratio = 1.55`)**：精准贴合每一行文字，不再吞进上下行文字造成串行；
 * 3. **直接双线性透视拉直采样 (`warpQuadToRgbFloat`)**：从高清原图（≤2048px）一步采样矫正为 48px 高水平文本条，消除二次缩放模糊；
 * 4. **自然阅读顺序排序 + 倒置整页顺序纠正 + PP-OCRv5 18,383 字 CTC 贪婪解码**。
 */
object OcrPostProcess {

    const val DET_THRESH = 0.30f
    const val DET_BOX_MEAN_THRESH = 0.55f
    const val DET_MIN_PIXELS = 16
    const val DEFAULT_UNCLIP_RATIO = 1.55f
    const val REC_MIN_CONFIDENCE = 0.45f

    /** 兼容旧版单测的轴对齐文本框 */
    data class TextBox(
        val x1: Int,
        val y1: Int,
        val x2: Int,
        val y2: Int,
        val score: Float
    ) {
        val width: Int get() = (x2 - x1).coerceAtLeast(1)
        val height: Int get() = (y2 - y1).coerceAtLeast(1)
        val centerY: Float get() = (y1 + y2) * 0.5f
    }

    /** 旋转四边形文本框（顺时针 4 顶点：TL -> TR -> BR -> BL，原图浮点坐标） */
    data class QuadBox(
        val x0: Float, val y0: Float,
        val x1: Float, val y1: Float,
        val x2: Float, val y2: Float,
        val x3: Float, val y3: Float,
        val score: Float
    ) {
        val minX: Float get() = minOf(x0, x1, x2, x3)
        val minY: Float get() = minOf(y0, y1, y2, y3)
        val maxX: Float get() = maxOf(x0, x1, x2, x3)
        val maxY: Float get() = maxOf(y0, y1, y2, y3)
        val centerX: Float get() = (x0 + x1 + x2 + x3) * 0.25f
        val centerY: Float get() = (y0 + y1 + y2 + y3) * 0.25f
        val edgeWidth: Float get() = max(hypot(x1 - x0, y1 - y0), hypot(x2 - x3, y2 - y3))
        val edgeHeight: Float get() = max(hypot(x3 - x0, y3 - y0), hypot(x2 - x1, y2 - y1))
    }

    /**
     * 2.4.1 主检测后处理：DBNet 概率图 → 8-邻域连通域边界点 → Andrew 凸包 →
     * 最小外接旋转矩形 (`MinAreaRect`) → 面积周长比外扩 (`unclip`) → 原图坐标旋转四边形。
     */
    fun extractQuadsFromProbMap(
        probMap: FloatArray,
        detW: Int,
        detH: Int,
        origW: Int,
        origH: Int,
        unclipRatio: Float = DEFAULT_UNCLIP_RATIO
    ): List<QuadBox> {
        val total = detW * detH
        if (total <= 0 || probMap.size < total) return emptyList()
        val visited = BooleanArray(total)
        val queue = IntArray(min(total, 131072))
        val borderX = IntArray(min(total, 32768))
        val borderY = IntArray(min(total, 32768))
        val quads = ArrayList<QuadBox>(48)
        val scaleX = origW.toFloat() / detW.toFloat()
        val scaleY = origH.toFloat() / detH.toFloat()

        for (startIdx in 0 until total) {
            if (visited[startIdx] || probMap[startIdx] < DET_THRESH) continue
            visited[startIdx] = true
            var head = 0
            var tail = 0
            queue[tail++] = startIdx

            var count = 0
            var probSum = 0f
            var borderCount = 0

            while (head < tail) {
                val cur = queue[head++]
                val cx = cur % detW
                val cy = cur / detW
                count++
                probSum += probMap[cur]

                val isBorder = cx == 0 || cx == detW - 1 || cy == 0 || cy == detH - 1 ||
                    probMap[cur - 1] < DET_THRESH || probMap[cur + 1] < DET_THRESH ||
                    probMap[cur - detW] < DET_THRESH || probMap[cur + detW] < DET_THRESH
                if (isBorder && borderCount < borderX.size) {
                    borderX[borderCount] = cx
                    borderY[borderCount] = cy
                    borderCount++
                }

                val yFrom = max(0, cy - 1)
                val yTo = min(detH - 1, cy + 1)
                val xFrom = max(0, cx - 1)
                val xTo = min(detW - 1, cx + 1)
                for (ny in yFrom..yTo) {
                    val rowOff = ny * detW
                    for (nx in xFrom..xTo) {
                        val nIdx = rowOff + nx
                        if (!visited[nIdx] && probMap[nIdx] >= DET_THRESH) {
                            visited[nIdx] = true
                            if (tail < queue.size) {
                                queue[tail++] = nIdx
                            }
                        }
                    }
                }
            }

            if (count < DET_MIN_PIXELS || borderCount < 3) continue
            val meanProb = probSum / count.toFloat()
            if (meanProb < DET_BOX_MEAN_THRESH) continue

            val hull = convexHull(borderX, borderY, borderCount)
            val rect = minAreaRect(hull)
            val rw = hypot(rect[2] - rect[0], rect[3] - rect[1])
            val rh = hypot(rect[4] - rect[2], rect[5] - rect[3])
            if (max(rw, rh) < 5f || min(rw, rh) < 2.5f) continue

            val expanded = unclipRect(rect, unclipRatio)
            val ordered = orderQuadClockwise(expanded)
            val q = QuadBox(
                x0 = (ordered[0] * scaleX).coerceIn(0f, origW.toFloat()),
                y0 = (ordered[1] * scaleY).coerceIn(0f, origH.toFloat()),
                x1 = (ordered[2] * scaleX).coerceIn(0f, origW.toFloat()),
                y1 = (ordered[3] * scaleY).coerceIn(0f, origH.toFloat()),
                x2 = (ordered[4] * scaleX).coerceIn(0f, origW.toFloat()),
                y2 = (ordered[5] * scaleY).coerceIn(0f, origH.toFloat()),
                x3 = (ordered[6] * scaleX).coerceIn(0f, origW.toFloat()),
                y3 = (ordered[7] * scaleY).coerceIn(0f, origH.toFloat()),
                score = meanProb
            )
            if (q.edgeWidth >= 8f && q.edgeHeight >= 6f) {
                quads.add(q)
            }
        }
        return quads
    }

    /** Andrew 单调链凸包算法：返回交错浮点数组 `[x0, y0, x1, y1, ...]` */
    fun convexHull(xs: IntArray, ys: IntArray, count: Int): FloatArray {
        if (count <= 2) {
            return FloatArray(count * 2) { i -> if (i % 2 == 0) xs[i / 2].toFloat() else ys[i / 2].toFloat() }
        }
        val order = (0 until count).sortedWith(compareBy<Int> { xs[it] }.thenBy { ys[it] })
        val lower = IntArray(count)
        var lSize = 0
        for (idx in order) {
            val px = xs[idx]; val py = ys[idx]
            while (lSize >= 2) {
                val o = lower[lSize - 2]
                val a = lower[lSize - 1]
                val cross = (xs[a] - xs[o]).toLong() * (py - ys[o]).toLong() -
                    (ys[a] - ys[o]).toLong() * (px - xs[o]).toLong()
                if (cross <= 0L) lSize-- else break
            }
            lower[lSize++] = idx
        }
        val upper = IntArray(count)
        var uSize = 0
        for (k in order.size - 1 downTo 0) {
            val idx = order[k]
            val px = xs[idx]; val py = ys[idx]
            while (uSize >= 2) {
                val o = upper[uSize - 2]
                val a = upper[uSize - 1]
                val cross = (xs[a] - xs[o]).toLong() * (py - ys[o]).toLong() -
                    (ys[a] - ys[o]).toLong() * (px - xs[o]).toLong()
                if (cross <= 0L) uSize-- else break
            }
            upper[uSize++] = idx
        }
        val total = max(1, (lSize - 1) + (uSize - 1))
        val out = FloatArray(total * 2)
        var pos = 0
        for (i in 0 until lSize - 1) {
            out[pos++] = xs[lower[i]].toFloat()
            out[pos++] = ys[lower[i]].toFloat()
        }
        for (i in 0 until uSize - 1) {
            out[pos++] = xs[upper[i]].toFloat()
            out[pos++] = ys[upper[i]].toFloat()
        }
        return if (pos == out.size) out else out.copyOf(pos)
    }

    /** 凸包最小面积外接旋转矩形（遍历凸包每条边方向做正交投影），返回 4 顶点 `[x0,y0, x1,y1, x2,y2, x3,y3]` */
    fun minAreaRect(hull: FloatArray): FloatArray {
        val n = hull.size / 2
        if (n < 3) {
            var minX = Float.POSITIVE_INFINITY; var maxX = Float.NEGATIVE_INFINITY
            var minY = Float.POSITIVE_INFINITY; var maxY = Float.NEGATIVE_INFINITY
            for (i in 0 until n) {
                val x = hull[i * 2]; val y = hull[i * 2 + 1]
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (y < minY) minY = y; if (y > maxY) maxY = y
            }
            return floatArrayOf(minX, minY, maxX, minY, maxX, maxY, minX, maxY)
        }
        var bestArea = Float.POSITIVE_INFINITY
        var best = FloatArray(8)
        for (i in 0 until n) {
            val j = (i + 1) % n
            val dx = hull[j * 2] - hull[i * 2]
            val dy = hull[j * 2 + 1] - hull[i * 2 + 1]
            val len = hypot(dx, dy)
            if (len < 1e-4f) continue
            val ux = dx / len
            val uy = dy / len
            val vx = -uy
            val vy = ux
            var minU = Float.POSITIVE_INFINITY; var maxU = Float.NEGATIVE_INFINITY
            var minV = Float.POSITIVE_INFINITY; var maxV = Float.NEGATIVE_INFINITY
            for (k in 0 until n) {
                val px = hull[k * 2]; val py = hull[k * 2 + 1]
                val u = px * ux + py * uy
                val v = px * vx + py * vy
                if (u < minU) minU = u; if (u > maxU) maxU = u
                if (v < minV) minV = v; if (v > maxV) maxV = v
            }
            val area = (maxU - minU) * (maxV - minV)
            if (area < bestArea) {
                bestArea = area
                best = floatArrayOf(
                    minU * ux + minV * vx, minU * uy + minV * vy,
                    maxU * ux + minV * vx, maxU * uy + minV * vy,
                    maxU * ux + maxV * vx, maxU * uy + maxV * vy,
                    minU * ux + maxV * vx, minU * uy + maxV * vy
                )
            }
        }
        return best
    }

    /** 标准 DBNet 面积周长比外扩：`distance = area * unclipRatio / perimeter` */
    fun unclipRect(corners: FloatArray, unclipRatio: Float = DEFAULT_UNCLIP_RATIO): FloatArray {
        val x0 = corners[0]; val y0 = corners[1]
        val x1 = corners[2]; val y1 = corners[3]
        val x2 = corners[4]; val y2 = corners[5]
        val x3 = corners[6]; val y3 = corners[7]
        val e01 = hypot(x1 - x0, y1 - y0)
        val e12 = hypot(x2 - x1, y2 - y1)
        val perim = 2f * (e01 + e12)
        if (perim < 1e-4f || e01 < 1e-4f || e12 < 1e-4f) return corners
        val d = (e01 * e12 * unclipRatio) / perim
        val ux = (x1 - x0) / e01; val uy = (y1 - y0) / e01
        val vx = (x2 - x1) / e12; val vy = (y2 - y1) / e12
        return floatArrayOf(
            x0 - ux * d - vx * d, y0 - uy * d - vy * d,
            x1 + ux * d - vx * d, y1 + uy * d - vy * d,
            x2 + ux * d + vx * d, y2 + uy * d + vy * d,
            x3 - ux * d + vx * d, y3 - uy * d + vy * d
        )
    }

    /** 规范 4 顶点顺序为顺时针 `[TL, TR, BR, BL]`（顶点 0 取 `x+y` 最小者） */
    fun orderQuadClockwise(corners: FloatArray): FloatArray {
        val cx = (corners[0] + corners[2] + corners[4] + corners[6]) * 0.25f
        val cy = (corners[1] + corners[3] + corners[5] + corners[7]) * 0.25f
        val idx = (0..3).sortedBy { i -> atan2(corners[i * 2 + 1] - cy, corners[i * 2] - cx) }
        var tlPos = 0
        var bestSum = Float.POSITIVE_INFINITY
        for (k in 0..3) {
            val i = idx[k]
            val s = corners[i * 2] + corners[i * 2 + 1]
            if (s < bestSum) {
                bestSum = s
                tlPos = k
            }
        }
        val out = FloatArray(8)
        for (k in 0..3) {
            val i = idx[(tlPos + k) % 4]
            out[k * 2] = corners[i * 2]
            out[k * 2 + 1] = corners[i * 2 + 1]
        }
        return out
    }

    /** 按自然阅读顺序（自上而下行聚类，同行从左到右）排序旋转文本框 */
    fun sortQuadsReadingOrder(quads: List<QuadBox>): List<QuadBox> {
        if (quads.size <= 1) return quads
        val remaining = quads.sortedBy { it.centerY }.toMutableList()
        val ordered = ArrayList<QuadBox>(quads.size)
        while (remaining.isNotEmpty()) {
            val anchor = remaining.removeAt(0)
            val line = ArrayList<QuadBox>(4).apply { add(anchor) }
            val tol = max(anchor.edgeHeight * 0.55f, 8f)
            val it = remaining.iterator()
            while (it.hasNext()) {
                val cand = it.next()
                if (abs(cand.centerY - anchor.centerY) <= max(tol, cand.edgeHeight * 0.55f)) {
                    line.add(cand)
                    it.remove()
                }
            }
            line.sortBy { it.centerX }
            ordered.addAll(line)
        }
        return ordered
    }

    /**
     * 双线性透视拉直采样：直接从原图 ARGB 像素数组采样旋转四边形 [quad]，输出拉直后的 ARGB 像素数组。
     * 若文本框为明显竖排（`dstH > dstW * 1.5`），自动逆时针旋 90° 转为水平文本条供 CRNN 识别。
     */
    fun warpQuadToArgb(
        srcPixels: IntArray,
        srcW: Int,
        srcH: Int,
        quad: QuadBox,
        maxLongSide: Int = 1600
    ): Triple<IntArray, Int, Int> {
        var rawW = quad.edgeWidth.roundToInt().coerceAtLeast(8)
        var rawH = quad.edgeHeight.roundToInt().coerceAtLeast(8)
        val vertical = rawH > rawW * 1.5f
        val scale = if (max(rawW, rawH) > maxLongSide) maxLongSide.toFloat() / max(rawW, rawH).toFloat() else 1f
        val dstW = (rawW * scale).roundToInt().coerceAtLeast(8)
        val dstH = (rawH * scale).roundToInt().coerceAtLeast(8)

        val warped = IntArray(dstW * dstH)
        val invW = if (dstW > 1) 1f / (dstW - 1) else 0f
        val invH = if (dstH > 1) 1f / (dstH - 1) else 0f
        val maxX = (srcW - 1).toFloat()
        val maxY = (srcH - 1).toFloat()

        for (y in 0 until dstH) {
            val v = y * invH
            val oneMinusV = 1f - v
            val lx = quad.x0 * oneMinusV + quad.x3 * v
            val ly = quad.y0 * oneMinusV + quad.y3 * v
            val rx = quad.x1 * oneMinusV + quad.x2 * v
            val ry = quad.y1 * oneMinusV + quad.y2 * v
            val rowOff = y * dstW
            for (x in 0 until dstW) {
                val u = x * invW
                val sx = (lx + (rx - lx) * u).coerceIn(0f, maxX)
                val sy = (ly + (ry - ly) * u).coerceIn(0f, maxY)
                warped[rowOff + x] = sampleBilinear(srcPixels, srcW, srcH, sx, sy)
            }
        }

        if (!vertical) return Triple(warped, dstW, dstH)

        // 竖排文本自动逆时针旋 90° -> 新宽=dstH, 新高=dstW
        val rot = IntArray(dstW * dstH)
        for (y in 0 until dstH) {
            for (x in 0 until dstW) {
                val nx = y
                val ny = (dstW - 1) - x
                rot[ny * dstH + nx] = warped[y * dstW + x]
            }
        }
        return Triple(rot, dstH, dstW)
    }

    private fun sampleBilinear(pixels: IntArray, w: Int, h: Int, sx: Float, sy: Float): Int {
        val x0 = sx.toInt().coerceIn(0, w - 1)
        val y0 = sy.toInt().coerceIn(0, h - 1)
        val x1 = (x0 + 1).coerceAtMost(w - 1)
        val y1 = (y0 + 1).coerceAtMost(h - 1)
        val fx = sx - x0
        val fy = sy - y0
        val w00 = (1f - fx) * (1f - fy)
        val w10 = fx * (1f - fy)
        val w01 = (1f - fx) * fy
        val w11 = fx * fy

        val c00 = pixels[y0 * w + x0]
        val c10 = pixels[y0 * w + x1]
        val c01 = pixels[y1 * w + x0]
        val c11 = pixels[y1 * w + x1]

        val r = (((c00 ushr 16) and 0xFF) * w00 + ((c10 ushr 16) and 0xFF) * w10 +
            ((c01 ushr 16) and 0xFF) * w01 + ((c11 ushr 16) and 0xFF) * w11).roundToInt().coerceIn(0, 255)
        val g = (((c00 ushr 8) and 0xFF) * w00 + ((c10 ushr 8) and 0xFF) * w10 +
            ((c01 ushr 8) and 0xFF) * w01 + ((c11 ushr 8) and 0xFF) * w11).roundToInt().coerceIn(0, 255)
        val b = ((c00 and 0xFF) * w00 + (c10 and 0xFF) * w10 +
            (c01 and 0xFF) * w01 + (c11 and 0xFF) * w11).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    /** 180° 原地翻转 ARGB 像素数组（供 cls 检测到倒置文本时直接翻转） */
    fun rotate180InPlace(pixels: IntArray) {
        var l = 0
        var r = pixels.size - 1
        while (l < r) {
            val t = pixels[l]
            pixels[l] = pixels[r]
            pixels[r] = t
            l++
            r--
        }
    }

    // ---------------- 保留兼容辅助方法 ----------------

    fun extractBoxesFromProbMap(
        probMap: FloatArray,
        detW: Int,
        detH: Int,
        origW: Int,
        origH: Int
    ): List<TextBox> {
        return extractQuadsFromProbMap(probMap, detW, detH, origW, origH).map { q ->
            TextBox(
                x1 = q.minX.roundToInt().coerceIn(0, origW - 1),
                y1 = q.minY.roundToInt().coerceIn(0, origH - 1),
                x2 = q.maxX.roundToInt().coerceIn(1, origW),
                y2 = q.maxY.roundToInt().coerceIn(1, origH),
                score = q.score
            )
        }
    }

    fun sortAndMergeBoxes(raw: List<TextBox>, origW: Int, origH: Int): List<TextBox> {
        if (raw.size <= 1) return raw
        val sorted = raw.sortedWith(compareBy<TextBox> { it.y1 }.thenBy { it.x1 })
        val merged = ArrayList<TextBox>(sorted.size)
        for (b in sorted) {
            var didMerge = false
            for (i in merged.indices) {
                val cur = merged[i]
                val overlapY = min(cur.y2, b.y2) - max(cur.y1, b.y1)
                val minH = min(cur.height, b.height)
                if (minH > 0 && overlapY >= minH * 0.55f) {
                    val gapX = max(b.x1 - cur.x2, cur.x1 - b.x2)
                    val maxGap = (minH * 0.75f).coerceIn(8f, 48f)
                    if (gapX <= maxGap) {
                        merged[i] = TextBox(
                            x1 = min(cur.x1, b.x1).coerceIn(0, origW - 1),
                            y1 = min(cur.y1, b.y1).coerceIn(0, origH - 1),
                            x2 = max(cur.x2, b.x2).coerceIn(1, origW),
                            y2 = max(cur.y2, b.y2).coerceIn(1, origH),
                            score = max(cur.score, b.score)
                        )
                        didMerge = true
                        break
                    }
                }
            }
            if (!didMerge) merged.add(b)
        }
        val lineSorted = ArrayList<TextBox>(merged.size)
        val remaining = merged.sortedBy { it.centerY }.toMutableList()
        while (remaining.isNotEmpty()) {
            val anchor = remaining.removeAt(0)
            val line = ArrayList<TextBox>(4).apply { add(anchor) }
            val tol = anchor.height * 0.55f
            val it = remaining.iterator()
            while (it.hasNext()) {
                val cand = it.next()
                if (abs(cand.centerY - anchor.centerY) <= max(tol, cand.height * 0.55f)) {
                    line.add(cand)
                    it.remove()
                }
            }
            line.sortBy { it.x1 }
            lineSorted.addAll(line)
        }
        return lineSorted
    }

    /** 标准 PP-OCRv5 CTC 贪婪解码（索引 0 为 blank，1..18383 为官方词表，18384 为空格） */
    fun ctcGreedyDecode(
        probs: FloatArray,
        timeSteps: Int,
        vocabSize: Int,
        vocab: Array<String>,
        minConfidence: Float = REC_MIN_CONFIDENCE
    ): Pair<String, Float>? {
        if (timeSteps <= 0 || vocabSize <= 0 || probs.size < timeSteps * vocabSize) return null
        val sb = StringBuilder(timeSteps)
        var prevIdx = -1
        var scoreSum = 0f
        var charCount = 0
        for (t in 0 until timeSteps) {
            val base = t * vocabSize
            var bestIdx = 0
            var bestVal = probs[base]
            for (v in 1 until vocabSize) {
                val p = probs[base + v]
                if (p > bestVal) {
                    bestVal = p
                    bestIdx = v
                }
            }
            if (bestIdx != 0 && bestIdx != prevIdx && bestIdx < vocab.size) {
                sb.append(vocab[bestIdx])
                scoreSum += bestVal
                charCount++
            }
            prevIdx = bestIdx
        }
        val text = sb.toString().trim()
        if (text.isEmpty() || charCount == 0) return null
        val avgConf = scoreSum / charCount.toFloat()
        if (avgConf < minConfidence) return null
        return text to avgConf
    }

    /** 按视觉行排版拼接识别文本块 */
    fun formatLines(blocks: List<OcrTextBlock>): String {
        if (blocks.isEmpty()) return ""
        val sb = StringBuilder()
        var prev: OcrTextBlock? = null
        for (b in blocks) {
            if (prev != null) {
                val prevCy = (prev.top + prev.bottom) * 0.5f
                val curCy = (b.top + b.bottom) * 0.5f
                val minH = min(prev.bottom - prev.top, b.bottom - b.top)
                val sameLine = minH > 0f && abs(curCy - prevCy) <= minH * 0.6f && b.left >= prev.right - 0.02f
                sb.append(if (sameLine) " " else "\n")
            }
            sb.append(b.text)
            prev = b
        }
        return sb.toString().trim()
    }
}
