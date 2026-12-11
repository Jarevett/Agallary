package com.agallary.ai

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 轻量端侧视觉与元信息启发式特征提取器（纯 Kotlin 像素数组实现，零 native 依赖、纯 JVM 可单测）。
 *
 * 与神经网络协同补齐以下高价值场景：
 * 1. **截图 (SCREENSHOT)**：目录/文件名特征（Screenshots / 截屏 / ScreenShot）+ 手机屏幕常见纵横比与极低噪点平坦色块比例；
 * 2. **文档 (DOCUMENT)**：高占比亮底（白纸/米纸）或暗底（黑板/PPT）+ 水平高对比度笔画边缘密度；
 * 3. **夜景 (NIGHT)**：整体低亮度占比高 + 局部点状高光/霓虹像素存在；
 * 4. **天空 (SKY)**：图像上半部大面积低纹理蓝天或暖色晚霞像素占比；
 * 5. **防 OOM 尺寸规划**：为 OCR（长边 ≤ 1600）与场景分类（长边 ≤ 320）安全计算 `inSampleSize` 与目标尺寸。
 */
object AiHeuristics {

    /**
     * 从缩略图/采样图的 ARGB 像素数组（推荐 64x64..320x320，耗时 <1ms）提取辅助特征。
     */
    fun analyzePixels(
        argb: IntArray,
        width: Int,
        height: Int,
        fileName: String = "",
        relativePath: String = "",
        origWidth: Int = width,
        origHeight: Int = height
    ): AiTagMapping.VisualHints {
        val screenshotByPath = isScreenshotByMetadata(fileName, relativePath)
        if (width <= 2 || height <= 2 || argb.size < width * height) {
            return AiTagMapping.VisualHints(isScreenshotHint = screenshotByPath)
        }

        // 均匀采样最多 ~64x64 网格，保证耗时恒定 < 0.8ms
        val stepX = max(1, width / 64)
        val stepY = max(1, height / 64)
        var total = 0
        var darkCount = 0
        var brightHighlightCount = 0
        var paperLightCount = 0
        var strongHorizontalEdge = 0
        var flatNeighborCount = 0
        var topTotal = 0
        var topBlueSkyCount = 0
        var topWarmSunsetCount = 0

        val topLimitY = (height * 0.42f).toInt().coerceAtLeast(1)

        var y = 0
        while (y < height) {
            val rowOff = y * width
            val inTop = y < topLimitY
            var x = 0
            while (x < width) {
                val c = argb[rowOff + x]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                val luma = (77 * r + 150 * g + 29 * b) ushr 8
                val maxCh = max(r, max(g, b))
                val minCh = min(r, min(g, b))
                val sat = maxCh - minCh

                total++
                if (luma < 45) darkCount++
                // 夜景高光/暖黄路灯/霓虹灯：覆盖暖黄钠灯（luma ~180..215）与高饱和红/蓝/洋红霓虹点光源
                if ((luma >= 180 && sat > 20) || (maxCh >= 220 && sat >= 60)) brightHighlightCount++
                if (luma > 185 && sat < 35) paperLightCount++

                if (x + stepX < width) {
                    val cNext = argb[rowOff + x + stepX]
                    val nr = (cNext ushr 16) and 0xFF
                    val ng = (cNext ushr 8) and 0xFF
                    val nb = cNext and 0xFF
                    val nluma = (77 * nr + 150 * ng + 29 * nb) ushr 8
                    val diff = abs(luma - nluma)
                    if (diff >= 55) strongHorizontalEdge++
                    if (diff <= 2 && abs(r - nr) <= 2 && abs(g - ng) <= 2 && abs(b - nb) <= 2) {
                        flatNeighborCount++
                    }
                }

                if (inTop) {
                    topTotal++
                    // 蓝天：B 显著高于 R，中高亮度，适度饱和
                    if (b > r + 18 && b >= g && luma in 95..240 && sat in 22..180) {
                        topBlueSkyCount++
                    }
                    // 晚霞/朝霞：R 高于 B 且呈暖橙/粉紫
                    if (r > b + 30 && r > 140 && luma in 85..230 && sat in 35..200) {
                        topWarmSunsetCount++
                    }
                }
                x += stepX
            }
            y += stepY
        }

        if (total == 0) return AiTagMapping.VisualHints(isScreenshotHint = screenshotByPath)

        val darkRatio = darkCount.toFloat() / total
        val highlightRatio = brightHighlightCount.toFloat() / total
        val paperRatio = paperLightCount.toFloat() / total
        val edgeRatio = strongHorizontalEdge.toFloat() / total
        val flatRatio = flatNeighborCount.toFloat() / total

        // 截图：路径/文件名强命中，或（典型手机竖屏/桌面比例 + 超高纯色平坦度 + 清晰 UI 边缘）
        val aspect = if (origWidth > 0 && origHeight > 0) {
            max(origWidth, origHeight).toFloat() / min(origWidth, origHeight).toFloat()
        } else 1f
        val isPhoneOrScreenAspect = (aspect in 1.72f..2.35f) && (max(origWidth, origHeight) >= 900)
        val isScreenshot = screenshotByPath || (isPhoneOrScreenAspect && flatRatio >= 0.72f && edgeRatio >= 0.035f)

        // 文档：白/浅底占比高且存在密集高对比度笔画边缘（排除纯白天空/雪景）
        val docScore = when {
            paperRatio >= 0.58f && edgeRatio in 0.04f..0.48f -> {
                (0.55f + (paperRatio - 0.58f) * 0.65f + min(edgeRatio, 0.25f) * 0.8f).coerceIn(0.55f, 0.92f)
            }
            else -> 0f
        }

        // 夜景：大面积暗调 + 适量点光源/霓虹（排除纯黑盖镜头照片）
        val nightScore = when {
            darkRatio >= 0.52f && highlightRatio in 0.004f..0.28f && paperRatio < 0.20f -> {
                (0.58f + (darkRatio - 0.52f) * 0.65f + min(highlightRatio, 0.10f) * 1.2f).coerceIn(0.58f, 0.92f)
            }
            else -> 0f
        }

        // 天空：上半部蓝天/晚霞占比高
        val skyRatio = if (topTotal > 0) {
            max(topBlueSkyCount, topWarmSunsetCount).toFloat() / topTotal
        } else 0f
        val skyScore = if (skyRatio >= 0.45f && flatRatio < 0.88f) {
            (0.56f + (skyRatio - 0.45f) * 0.65f).coerceIn(0.56f, 0.88f)
        } else 0f

        return AiTagMapping.VisualHints(
            isScreenshotHint = isScreenshot,
            documentScore = docScore,
            nightScore = nightScore,
            skyScore = skyScore
        )
    }

    /** 基于文件名与目录判断是否为系统截屏 */
    fun isScreenshotByMetadata(fileName: String, relativePath: String): Boolean {
        val name = fileName.lowercase(Locale.ROOT)
        val path = relativePath.lowercase(Locale.ROOT)
        if (path.contains("screenshot") || path.contains("截屏") || path.contains("截图")) return true
        return name.startsWith("screenshot") ||
            name.startsWith("screen_") ||
            name.startsWith("scr_") ||
            name.contains("截屏") ||
            name.contains("截图")
    }

    /**
     * 计算防 OOM 的 2 的幂次 `inSampleSize`，保证解码后的最大边不超过 `maxSidePx * 2` 且像素总数受控。
     */
    fun computeSafeSampleSize(srcWidth: Int, srcHeight: Int, maxSidePx: Int): Int {
        if (srcWidth <= 0 || srcHeight <= 0 || maxSidePx <= 0) return 1
        var sample = 1
        var longest = max(srcWidth, srcHeight)
        while (longest / (sample * 2) >= maxSidePx) {
            sample *= 2
        }
        return sample.coerceAtLeast(1)
    }

    /** 计算保持纵横比且长边不超过 [maxSidePx] 的目标宽高 */
    fun computeScaledSize(srcWidth: Int, srcHeight: Int, maxSidePx: Int): Pair<Int, Int> {
        if (srcWidth <= 0 || srcHeight <= 0) return maxSidePx to maxSidePx
        val longest = max(srcWidth, srcHeight)
        if (longest <= maxSidePx) return srcWidth to srcHeight
        val scale = maxSidePx.toFloat() / longest.toFloat()
        val w = (srcWidth * scale).toInt().coerceAtLeast(1)
        val h = (srcHeight * scale).toInt().coerceAtLeast(1)
        return w to h
    }
}
