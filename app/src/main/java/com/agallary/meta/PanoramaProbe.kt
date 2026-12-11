package com.agallary.meta

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Immutable
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 360° 全景照片探测结果（基于 Google Photo Sphere XMP `GPano:*` 规范 + 常见全景相机元数据 + 2:1 等距圆柱兜底）。
 */
@Immutable
data class PanoramaInfo(
    /** 已由 GPano XMP 或知名 360° 相机 EXIF 确认的球面全景 */
    val isConfirmed360: Boolean,
    /** 无 GPano XMP 但尺寸与 2:1 比例高度疑似等距圆柱全景（允许用户手动切换 360° 交互） */
    val isLikelyEquirectangular: Boolean = false,
    val projectionType: String? = null,
    val fullWidth: Int = 0,
    val fullHeight: Int = 0,
    val croppedWidth: Int = 0,
    val croppedHeight: Int = 0,
    val croppedLeft: Int = 0,
    val croppedTop: Int = 0,
    val initialHeadingDeg: Float = 0f,
    val initialPitchDeg: Float = 0f,
    val initialRollDeg: Float = 0f,
    val initialHorizontalFovDeg: Float = PanoramaMath.DEFAULT_FOV_DEG,
    val stitchingSoftware: String? = null,
    val sourceReason: String = ""
) {
    /** 是否应向用户展示可点击的 360° 交互徽标 */
    val canEnter360: Boolean get() = isConfirmed360 || isLikelyEquirectangular
}

/**
 * 流式 360° 全景探测：仅读取文件头前 128 KB 扫描 XMP（零整文件读入），
 * 同时兼容属性式（`GPano:ProjectionType="equirectangular"`）与子元素式（`<GPano:ProjectionType>equirectangular</GPano:ProjectionType>`）。
 */
object PanoramaProbe {

    private const val HEADER_PEEK_BYTES = 128 * 1024

    private val PANO_CAMERA_HINTS = listOf(
        "ricoh theta",
        "insta360",
        "gear 360",
        "mi sphere",
        "qoocam",
        "gopro max",
        "gopro fusion",
        "vuze"
    )

    fun probe(
        context: Context,
        uri: Uri,
        width: Int = 0,
        height: Int = 0,
        make: String? = null,
        model: String? = null
    ): PanoramaInfo? {
        val header = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val buf = ByteArray(HEADER_PEEK_BYTES)
                var off = 0
                while (off < buf.size) {
                    val n = input.read(buf, off, buf.size - off)
                    if (n <= 0) break
                    off += n
                }
                if (off == 0) null else buf.copyOf(off)
            }
        }.getOrNull()
        return parseFromHeaderBytes(header ?: ByteArray(0), width, height, make, model)
    }

    /** 纯 JVM 可测解析入口：直接从前段字节流 + 可选宽高/相机 EXIF 解析 360° 全景信息 */
    fun parseFromHeaderBytes(
        bytes: ByteArray,
        width: Int = 0,
        height: Int = 0,
        make: String? = null,
        model: String? = null
    ): PanoramaInfo? {
        val xmp = extractXmpSnippet(bytes)
        if (xmp != null && xmp.contains("GPano:", ignoreCase = true)) {
            val useViewer = readGpanoTag(xmp, "UsePanoramaViewer")?.let {
                it.equals("true", ignoreCase = true) || it == "1"
            } ?: false
            val proj = readGpanoTag(xmp, "ProjectionType")?.trim()?.lowercase(java.util.Locale.ROOT)
            val fullW = readGpanoTag(xmp, "FullPanoWidthPixels")?.toIntOrNull() ?: 0
            val fullH = readGpanoTag(xmp, "FullPanoHeightPixels")?.toIntOrNull() ?: 0
            val cropW = readGpanoTag(xmp, "CroppedAreaImageWidthPixels")?.toIntOrNull() ?: 0
            val cropH = readGpanoTag(xmp, "CroppedAreaImageHeightPixels")?.toIntOrNull() ?: 0
            val cropL = readGpanoTag(xmp, "CroppedAreaLeftPixels")?.toIntOrNull() ?: 0
            val cropT = readGpanoTag(xmp, "CroppedAreaTopPixels")?.toIntOrNull() ?: 0

            val initHeading = readGpanoTag(xmp, "InitialViewHeadingDegrees")?.toFloatOrNull()
                ?: readGpanoTag(xmp, "PoseHeadingDegrees")?.toFloatOrNull()
                ?: 0f
            val initPitch = readGpanoTag(xmp, "InitialViewPitchDegrees")?.toFloatOrNull()
                ?: readGpanoTag(xmp, "PosePitchDegrees")?.toFloatOrNull()
                ?: 0f
            val initRoll = readGpanoTag(xmp, "InitialViewRollDegrees")?.toFloatOrNull()
                ?: readGpanoTag(xmp, "PoseRollDegrees")?.toFloatOrNull()
                ?: 0f
            val initFov = readGpanoTag(xmp, "InitialHorizontalFOVDegrees")?.toFloatOrNull()
                ?: PanoramaMath.DEFAULT_FOV_DEG
            val stitcher = readGpanoTag(xmp, "StitchingSoftware")

            val refW = if (fullW > 0) fullW else width
            val refH = if (fullH > 0) fullH else height
            val isEquirect = proj == "equirectangular"
            val confirmed = isEquirect || (useViewer && (refW <= 0 || refH <= 0 || isLoose2To1(refW, refH)))
            if (confirmed) {
                return PanoramaInfo(
                    isConfirmed360 = true,
                    isLikelyEquirectangular = true,
                    projectionType = proj ?: "equirectangular",
                    fullWidth = fullW,
                    fullHeight = fullH,
                    croppedWidth = cropW,
                    croppedHeight = cropH,
                    croppedLeft = cropL,
                    croppedTop = cropT,
                    initialHeadingDeg = PanoramaMath.wrapYaw(initHeading),
                    initialPitchDeg = PanoramaMath.clampPitch(initPitch),
                    initialRollDeg = initRoll,
                    initialHorizontalFovDeg = PanoramaMath.clampFov(initFov),
                    stitchingSoftware = stitcher,
                    sourceReason = "GPano XMP"
                )
            }
        }

        // OEM 360° 相机型号 + 2:1 比例确认
        val combinedCamera = listOfNotNull(make, model).joinToString(" ").lowercase(java.util.Locale.ROOT)
        if (combinedCamera.isNotBlank() && PANO_CAMERA_HINTS.any { it in combinedCamera } && isStrict2To1(width, height)) {
            return PanoramaInfo(
                isConfirmed360 = true,
                isLikelyEquirectangular = true,
                projectionType = "equirectangular",
                fullWidth = width,
                fullHeight = height,
                sourceReason = "Camera EXIF"
            )
        }

        // 未带 GPano 的标准 2:1 大尺寸等距圆柱图（>= 2048×1024）：提供手动切换 360° 入口，不自动抢占普通宽图
        if (width >= 2048 && height >= 1024 && isStrict2To1(width, height)) {
            return PanoramaInfo(
                isConfirmed360 = false,
                isLikelyEquirectangular = true,
                projectionType = "equirectangular",
                fullWidth = width,
                fullHeight = height,
                sourceReason = "2:1 Equirectangular"
            )
        }

        return null
    }

    private fun isStrict2To1(w: Int, h: Int): Boolean {
        if (w <= 0 || h <= 0) return false
        val ratio = w.toFloat() / h.toFloat()
        return ratio in 1.95f..2.05f
    }

    private fun isLoose2To1(w: Int, h: Int): Boolean {
        if (w <= 0 || h <= 0) return false
        val ratio = w.toFloat() / h.toFloat()
        return ratio in 1.80f..2.20f
    }

    private fun extractXmpSnippet(bytes: ByteArray): String? {
        if (bytes.size < 32) return null
        val text = String(bytes, Charsets.ISO_8859_1)
        val start = text.indexOf("<x:xmpmeta", ignoreCase = true).takeIf { it >= 0 }
            ?: text.indexOf("<rdf:RDF", ignoreCase = true).takeIf { it >= 0 }
            ?: text.indexOf("GPano:", ignoreCase = true).takeIf { it >= 0 }?.let { (it - 256).coerceAtLeast(0) }
            ?: return null
        val end = text.indexOf("</x:xmpmeta>", start, ignoreCase = true).takeIf { it >= 0 }?.plus(12)
            ?: text.indexOf("</rdf:RDF>", start, ignoreCase = true).takeIf { it >= 0 }?.plus(10)
            ?: (start + 16384).coerceAtMost(text.length)
        return text.substring(start, end.coerceAtMost(text.length))
    }

    /** 同时支持 XML 属性与子元素两种 GPano XMP 写法 */
    internal fun readGpanoTag(xmp: String, tagName: String): String? {
        val attrRegex = Regex("""GPano:$tagName\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        attrRegex.find(xmp)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        val elemRegex = Regex("""<GPano:$tagName(?:\s[^>]*)?>([^<]+)</GPano:$tagName>""", RegexOption.IGNORE_CASE)
        elemRegex.find(xmp)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        return null
    }
}

/**
 * 360° 球面全景纯几何与纹理预算计算（零 Android 依赖，供 OpenGL 渲染器与 JVM 单元测试共用）。
 */
object PanoramaMath {
    const val MIN_FOV_DEG = 35f
    const val MAX_FOV_DEG = 110f
    const val DEFAULT_FOV_DEG = 75f
    const val MAX_PITCH_DEG = 85f

    /** 将偏航角归一化到 [0, 360) */
    fun wrapYaw(deg: Float): Float {
        if (!deg.isFinite()) return 0f
        val m = deg % 360f
        return if (m < 0f) m + 360f else if (m == 360f) 0f else m
    }

    /** 将俯仰角安全钳位到 [-85°, +85°]，避免万向节死锁与极点翻转 */
    fun clampPitch(deg: Float): Float =
        if (!deg.isFinite()) 0f else deg.coerceIn(-MAX_PITCH_DEG, MAX_PITCH_DEG)

    /** 将视野角钳位到 [35°, 110°] */
    fun clampFov(deg: Float): Float =
        if (!deg.isFinite()) DEFAULT_FOV_DEG else deg.coerceIn(MIN_FOV_DEG, MAX_FOV_DEG)

    /**
     * 按设备 GPU `GL_MAX_TEXTURE_SIZE`（并受限于低内存预算上限）等比缩放目标纹理宽高，
     * 避免 8K/12K 全景上传纹理时 OOM 或黑屏。
     */
    fun clampTextureSize(width: Int, height: Int, maxTextureSize: Int): Pair<Int, Int> {
        val safeMax = maxTextureSize.coerceAtLeast(256)
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val largest = max(w, h)
        if (largest <= safeMax) return w to h
        val scale = safeMax.toFloat() / largest.toFloat()
        return (w * scale).roundToInt().coerceIn(1, safeMax) to
            (h * scale).roundToInt().coerceIn(1, safeMax)
    }

    data class SphereMesh(
        val vertices: FloatArray,
        val texCoords: FloatArray,
        val indices: ShortArray
    )

    /**
     * 生成球心向内观察的单位球体网格（等距圆柱映射）：
     * - `u = 0.5, v = 0.5` 位于 `-Z`（正北 Heading=0°），`u = 0.75` 位于 `+X`（正东 90°），
     *   `u = 0.25` 位于 `-X`（正西 270°），`v = 0` 位于 `+Y`（天顶），`v = 1` 位于 `-Y`（天底）；
     * - 与 Android `GLUtils.texImage2D` 的纹理坐标系完全对齐，文字与方位绝不左右镜像或上下倒置。
     */
    fun generateSphereMesh(latBands: Int = 48, lonBands: Int = 96): SphereMesh {
        val latCount = latBands.coerceIn(8, 128)
        val lonCount = lonBands.coerceIn(16, 192)
        val vertexCount = (latCount + 1) * (lonCount + 1)
        val vertices = FloatArray(vertexCount * 3)
        val texCoords = FloatArray(vertexCount * 2)
        var vIdx = 0
        var tIdx = 0

        for (lat in 0..latCount) {
            val v = lat.toFloat() / latCount.toFloat()
            val theta = v * PI
            val sinTheta = sin(theta).toFloat()
            val cosTheta = cos(theta).toFloat()

            for (lon in 0..lonCount) {
                val u = lon.toFloat() / lonCount.toFloat()
                val phi = (u - 0.5) * 2.0 * PI
                val x = sinTheta * sin(phi).toFloat()
                val y = cosTheta
                val z = -sinTheta * cos(phi).toFloat()

                vertices[vIdx++] = x
                vertices[vIdx++] = y
                vertices[vIdx++] = z
                texCoords[tIdx++] = u
                texCoords[tIdx++] = v
            }
        }

        val indices = ShortArray(latCount * lonCount * 6)
        var iIdx = 0
        val stride = lonCount + 1
        for (lat in 0 until latCount) {
            for (lon in 0 until lonCount) {
                val first = (lat * stride + lon).toShort()
                val second = ((lat + 1) * stride + lon).toShort()
                val firstNext = (first + 1).toShort()
                val secondNext = (second + 1).toShort()
                // 球心向内看，采用顺时针/背面朝外顺序（渲染时关闭背面剔除，确保内外一致性）
                indices[iIdx++] = first
                indices[iIdx++] = second
                indices[iIdx++] = firstNext
                indices[iIdx++] = second
                indices[iIdx++] = secondNext
                indices[iIdx++] = firstNext
            }
        }
        return SphereMesh(vertices, texCoords, indices)
    }
}
