package com.agallary

import com.agallary.av.media.MotionPhoto
import com.agallary.av.media.MotionPhotoBrand
import com.agallary.av.media.MotionPhotoProtocol
import com.agallary.format.ImageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 1.7.0 7 大手机品牌单文件实况照片（Motion Photo）数据驱动全量测试套件。
 *
 * 读取 `tools/e2e/motion_samples/MANIFEST.json` 全部 33 份实证/规范样本（含 7 大品牌正向样本 +
 * 7 份负样本对照），同时验证 `ByteArray` 与 `FileChannel` 流式双通道检测结果 100% 一致且精确命中
 * 品牌、协议、视频偏移、裁剪后纯净长度与裁切尾标字节数。
 */
class MotionPhoto7OemTest {

    private data class ExpectedDetection(
        val brand: String,
        val protocol: String,
        val videoOffset: Long,
        val videoLength: Long,
        val trailingBytesTrimmed: Long,
        val presentationTimestampUs: Long
    )

    private data class ManifestEntry(
        val file: String,
        val expectedMotion: Boolean,
        val detected: ExpectedDetection?
    )

    private fun resolveSamplesDir(): File {
        val candidates = listOf(
            File("tools/e2e/motion_samples"),
            File("../tools/e2e/motion_samples"),
            File("../../tools/e2e/motion_samples")
        )
        return candidates.firstOrNull { File(it, "MANIFEST.json").isFile }
            ?: error("无法定位 tools/e2e/motion_samples/MANIFEST.json（当前目录=${File(".").absolutePath}）")
    }

    @Test
    fun `isCandidateFormat allows JPEG HEIF AVIF and excludes other formats`() {
        assertTrue(MotionPhoto.isCandidateFormat(ImageFormat.JPEG))
        assertTrue(MotionPhoto.isCandidateFormat(ImageFormat.HEIF))
        assertTrue(MotionPhoto.isCandidateFormat(ImageFormat.AVIF))
        assertFalse(MotionPhoto.isCandidateFormat(ImageFormat.PNG))
        assertFalse(MotionPhoto.isCandidateFormat(ImageFormat.WEBP))
        assertFalse(MotionPhoto.isCandidateFormat(ImageFormat.GIF))
        assertFalse(MotionPhoto.isCandidateFormat(ImageFormat.JXL))
        assertFalse(MotionPhoto.isCandidateFormat(ImageFormat.RAW))
        assertFalse(MotionPhoto.isCandidateFormat(ImageFormat.UNKNOWN))
        assertFalse(MotionPhoto.isCandidateFormat(null))
    }

    @Test
    fun `all 57 manifest samples pass both ByteArray and FileChannel streaming detection`() {
        val dir = resolveSamplesDir()
        val entries = parseManifest(File(dir, "MANIFEST.json").readText(Charsets.UTF_8))
        assertTrue("MANIFEST.json 应至少包含 57 个样本，实际=${entries.size}", entries.size >= 57)

        val coveredBrands = HashSet<MotionPhotoBrand>()
        var positiveCount = 0
        var negativeCount = 0

        for (entry in entries) {
            val sampleFile = File(dir, entry.file)
            assertTrue("样本文件缺失: ${sampleFile.absolutePath}", sampleFile.isFile)

            val segChannel = MotionPhoto.detect(sampleFile)
            val segBytes = MotionPhoto.detect(sampleFile.readBytes())
            assertEquals(
                "样本 ${entry.file} 的 ByteArray 与 FileChannel 流式检测结果不一致",
                segBytes,
                segChannel
            )

            if (!entry.expectedMotion) {
                negativeCount++
                assertNull("负样本 ${entry.file} 不应被误判为实况照片，实际=$segChannel", segChannel)
                continue
            }

            positiveCount++
            val expected = requireNotNull(entry.detected) { "正样本 ${entry.file} 缺少 detected 字段" }
            assertNotNull("正样本 ${entry.file} 未检出实况视频", segChannel)
            val actual = segChannel!!

            assertEquals("${entry.file} brand", expected.brand, actual.brand.name)
            assertEquals("${entry.file} protocol", expected.protocol, actual.protocol.name)
            assertEquals("${entry.file} video_offset", expected.videoOffset, actual.offset)
            assertEquals("${entry.file} video_length", expected.videoLength, actual.length)
            assertEquals("${entry.file} trailing_bytes_trimmed", expected.trailingBytesTrimmed, actual.trailingBytesTrimmed)
            if (expected.presentationTimestampUs > 0L) {
                assertEquals("${entry.file} ptsUs", expected.presentationTimestampUs, actual.presentationTimestampUs)
            } else {
                assertTrue("${entry.file} ptsUs 应非负", actual.presentationTimestampUs >= 0L)
            }

            // 二次物理验证：裁切后的精确切片开头必须是合法 ftyp box
            val sliceHead = sampleFile.inputStream().use { input ->
                var skipped = 0L
                while (skipped < actual.offset) {
                    val s = input.skip(actual.offset - skipped)
                    if (s <= 0L) break
                    skipped += s
                }
                val buf = ByteArray(12)
                var got = 0
                while (got < buf.size) {
                    val n = input.read(buf, got, buf.size - got)
                    if (n <= 0) break
                    got += n
                }
                buf
            }
            assertEquals("${entry.file} 切片起始必须是 ftyp", "ftyp", String(sliceHead, 4, 4, Charsets.US_ASCII))
            coveredBrands.add(actual.brand)
        }

        // 断言全部 7 大品牌均被覆盖且正负样本完整
        val requiredBrands = setOf(
            MotionPhotoBrand.GOOGLE_PIXEL,
            MotionPhotoBrand.OPPO,
            MotionPhotoBrand.VIVO,
            MotionPhotoBrand.SAMSUNG,
            MotionPhotoBrand.XIAOMI,
            MotionPhotoBrand.HUAWEI,
            MotionPhotoBrand.HONOR
        )
        assertEquals("应覆盖全部 7 大手机品牌", requiredBrands, coveredBrands)
        assertTrue("正样本数应 ≥ 49，实际=$positiveCount", positiveCount >= 49)
        assertTrue("负样本数应 ≥ 8，实际=$negativeCount", negativeCount >= 8)
    }

    @Test
    fun `anti-coupling guards isolate Xiaomi mpv3 from Samsung and Honor from Huawei`() {
        val dir = resolveSamplesDir()

        // 小米 REDMI K90 Pro Max（同时带 Google V2 XMP 与 75B SEF mpv3 尾标）绝不能被归入三星分支
        val k90 = MotionPhoto.detect(File(dir, "real_xiaomi_redmi_k90_hyperos.jpg"))
        assertNotNull(k90)
        assertEquals(MotionPhotoBrand.XIAOMI, k90!!.brand)
        assertEquals(MotionPhotoProtocol.XIAOMI_HYPEROS_V2, k90.protocol)
        assertEquals(75L, k90.trailingBytesTrimmed)

        // 荣耀 MagicOS（v2_f + HiHonor_OfflineData）绝不能被归入华为分支
        val honorJpg = MotionPhoto.detect(File(dir, "crafted_honor_magicos_v2_live.jpg"))
        assertNotNull(honorJpg)
        assertEquals(MotionPhotoBrand.HONOR, honorJpg!!.brand)
        assertEquals(MotionPhotoProtocol.HONOR_LIVE_FOOTER, honorJpg.protocol)

        val huaweiJpg = MotionPhoto.detect(File(dir, "crafted_huawei_harmonyos_v6_live.jpg"))
        assertNotNull(huaweiJpg)
        assertEquals(MotionPhotoBrand.HUAWEI, huaweiJpg!!.brand)
        assertEquals(MotionPhotoProtocol.HUAWEI_LIVE_FOOTER, huaweiJpg.protocol)

        // 华为真实 EMUI v3_f31_c +1B 偏移漂移校准
        val huaweiQuirk = MotionPhoto.detect(File(dir, "crafted_huawei_emui_v3_plus1_quirk.jpg"))
        assertNotNull(huaweiQuirk)
        assertEquals(MotionPhotoBrand.HUAWEI, huaweiQuirk!!.brand)
        assertEquals(MotionPhotoProtocol.HUAWEI_LIVE_FOOTER, huaweiQuirk.protocol)
        assertEquals(60L, huaweiQuirk.trailingBytesTrimmed)

        // OnePlus 跑 Google Camera V2（无 OpCamera 命名空间）必须归入 GOOGLE_MOTION_V2，而非 OPPO_OLIVE_V2
        val onePlusGcam = MotionPhoto.detect(File(dir, "real_pixel_2021_mp.jpg"))
        assertNotNull(onePlusGcam)
        assertEquals(MotionPhotoBrand.OPPO, onePlusGcam!!.brand)
        assertEquals(MotionPhotoProtocol.GOOGLE_MOTION_V2, onePlusGcam.protocol)

        // OPPO Find X9 ColorOS 16 双流实况（3840×3360 主流 + 1.73MB 副流）精准裁切主视频流
        val oppoDual = MotionPhoto.detect(File(dir, "real_oppo_coloros16_dualstream_ultrahdr.jpg"))
        assertNotNull(oppoDual)
        assertEquals(MotionPhotoBrand.OPPO, oppoDual!!.brand)
        assertEquals(MotionPhotoProtocol.OPPO_OLIVE_V2, oppoDual.protocol)
        assertEquals(16_382_706L, oppoDual.length)
        assertEquals(1_737_391L, oppoDual.trailingBytesTrimmed)

        // vivo S60 单文件（VCamera + 2,208B uuid 尾标）精准剥离 uuid
        val vivoS60 = MotionPhoto.detect(File(dir, "real_vivo_single_sdr_01.jpg"))
        assertNotNull(vivoS60)
        assertEquals(MotionPhotoBrand.VIVO, vivoS60!!.brand)
        assertEquals(MotionPhotoProtocol.VIVO_SINGLE_V2, vivoS60.protocol)
        assertEquals(2_208L, vivoS60.trailingBytesTrimmed)

        // 三星 S23 Ultra HEIC（meta 位于 1.77MB mdat 之后）精确解析 iloc EXIF/XMP 与 mpvd/sefd
        val s23u = MotionPhoto.detect(File(dir, "real_samsung_s23u_mpv3.heic"))
        assertNotNull(s23u)
        assertEquals(MotionPhotoBrand.SAMSUNG, s23u!!.brand)
        assertEquals(MotionPhotoProtocol.SAMSUNG_MPVD_SEFD_HEIC, s23u.protocol)
        assertEquals(2_772_476L, s23u.presentationTimestampUs)
    }

    /** 零外部依赖的轻量 MANIFEST.json 解析器（仅依赖 JUnit + JDK） */
    private fun parseManifest(json: String): List<ManifestEntry> {
        val parsed = MiniJson(json).parseValue() as List<*>
        return parsed.map { raw ->
            val obj = raw as Map<*, *>
            val file = obj["file"] as String
            val expectedMotion = obj["expected_motion"] as Boolean
            val detRaw = obj["detected"] as? Map<*, *>
            val detected = detRaw?.let { d ->
                ExpectedDetection(
                    brand = d["brand"] as String,
                    protocol = d["protocol"] as String,
                    videoOffset = (d["video_offset"] as Number).toLong(),
                    videoLength = (d["video_length"] as Number).toLong(),
                    trailingBytesTrimmed = (d["trailing_bytes_trimmed"] as Number).toLong(),
                    presentationTimestampUs = (d["presentation_timestamp_us"] as Number).toLong()
                )
            }
            ManifestEntry(file, expectedMotion, detected)
        }
    }

    private class MiniJson(private val s: String) {
        private var i = 0

        fun parseValue(): Any? {
            skipWs()
            if (i >= s.length) error("Unexpected EOF")
            return when (s[i]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> { i += 4; true }
                'f' -> { i += 5; false }
                'n' -> { i += 4; null }
                else -> parseNumber()
            }
        }

        private fun parseObject(): Map<String, Any?> {
            i++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (i < s.length && s[i] == '}') { i++; return map }
            while (i < s.length) {
                skipWs()
                val key = parseString()
                skipWs()
                require(s[i] == ':')
                i++
                map[key] = parseValue()
                skipWs()
                when (s[i]) {
                    ',' -> i++
                    '}' -> { i++; return map }
                    else -> error("Expected ',' or '}' at $i")
                }
            }
            error("Unterminated object")
        }

        private fun parseArray(): List<Any?> {
            i++ // '['
            val list = ArrayList<Any?>()
            skipWs()
            if (i < s.length && s[i] == ']') { i++; return list }
            while (i < s.length) {
                list.add(parseValue())
                skipWs()
                when (s[i]) {
                    ',' -> i++
                    ']' -> { i++; return list }
                    else -> error("Expected ',' or ']' at $i")
                }
            }
            error("Unterminated array")
        }

        private fun parseString(): String {
            require(s[i] == '"')
            i++
            val sb = StringBuilder()
            while (i < s.length) {
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        val esc = s[i++]
                        when (esc) {
                            '"', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                sb.append(s.substring(i, i + 4).toInt(16).toChar())
                                i += 4
                            }
                            else -> sb.append(esc)
                        }
                    }
                    else -> sb.append(c)
                }
            }
            error("Unterminated string")
        }

        private fun parseNumber(): Number {
            val start = i
            if (s[i] == '-') i++
            while (i < s.length && s[i] in "0123456789.eE+-") i++
            val raw = s.substring(start, i)
            return if (raw.contains('.') || raw.contains('e', true)) raw.toDouble() else raw.toLong()
        }

        private fun skipWs() {
            while (i < s.length && s[i] in " \t\r\n") i++
        }
    }
}
