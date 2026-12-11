package com.agallary

import com.agallary.decode.RawStreamDecoder
import com.agallary.format.ImageFormat
import com.agallary.meta.MetaExtractor
import com.agallary.meta.RawExifParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/**
 * 1.7.2 RAW EXIF 全格式流式解析 & RAW 零全文件堆拷贝预览定位单元测试：
 *
 * 覆盖 `tools/e2e/raw_samples/` 全部 15 份真实相机 RAW 样张（DNG ×3, CR2 ×3, CR3 ×1,
 * NEF ×2, ARW ×2, RAF ×1, ORF ×1, RW2 ×1, PEF ×1），确保：
 * 1. 每一种 RAW 格式都能通过 `FileChannel` 零整文件读入内存完整提取 EXIF，并在 `MetadataSheet` 中呈现与普通照片一致的拍摄信息；
 * 2. 所有 12 份相机 RAW 均能通过 `FileChannel` O(1) 结构偏移定位可显示的内嵌 JPEG 预览（显式剔除 `SOF3` 无损 RAW 帧）。
 */
class RawExifAndPagingTest {

    private fun resolveRawSamplesDir(): File {
        val candidates = listOf(
            File("tools/e2e/raw_samples"),
            File("../tools/e2e/raw_samples"),
            File("../../tools/e2e/raw_samples")
        )
        return candidates.firstOrNull { it.isDirectory && File(it, "cr3_canon_eos_m50.cr3").isFile }
            ?: error("无法定位 tools/e2e/raw_samples（当前目录=${File(".").absolutePath}）")
    }

    private fun resolveFormatSample(name: String): File? = listOf(
        File("格式样张/$name"),
        File("../格式样张/$name")
    ).firstOrNull { it.isFile }

    @Test
    fun `rawExifParser extracts full shooting EXIF across all 15 real RAW samples via FileChannel`() {
        val dir = resolveRawSamplesDir()
        val rawFiles = dir.listFiles { f -> f.isFile && f.name != "manifest.json" }
            ?.sortedBy { it.name }
            .orEmpty()
        assertEquals("应包含全部 15 份真实 RAW 样张", 15, rawFiles.size)

        for (file in rawFiles) {
            val fromChannel = RawExifParser.parse(file)
            assertNotNull("${file.name} FileChannel EXIF 解析返回 null", fromChannel)
            val data = fromChannel!!

            // FileChannel 流式路径与 ByteArray 路径必须 100% 一致
            val fromBytes = RawExifParser.parse(file.readBytes())
            assertEquals("${file.name} FileChannel 与 ByteArray EXIF 解析不一致", fromBytes, fromChannel)

            assertFalse("${file.name} 缺少 Make", data.make.isNullOrBlank())
            assertFalse("${file.name} 缺少 Model", data.model.isNullOrBlank())
            assertFalse(
                "${file.name} 缺少拍摄时间",
                (data.dateTimeOriginal ?: data.dateTime).isNullOrBlank()
            )
            assertFalse("${file.name} 缺少快门", data.exposureTime.isNullOrBlank())
            assertFalse("${file.name} 缺少 ISO", data.iso.isNullOrBlank())
            assertFalse("${file.name} 缺少焦距", data.focalLength.isNullOrBlank())

            // Leica M9 手动旁轴镜头不记录电子光圈，其余 14 份样张均应解析出光圈
            if (file.name != "dng_leica_m9.dng") {
                assertFalse("${file.name} 缺少光圈 fNumber", data.fNumber.isNullOrBlank())
            }

            // 验证 MetaExtractor.collectPure 为 RAW 输出与普通照片完全一致的拍摄信息区块，且严守 1.6.1 禁令
            val head = RandomAccessFile(file, "r").use { raf ->
                val buf = ByteArray(minOf(16 * 1024L, raf.length()).toInt())
                raf.readFully(buf)
                buf
            }
            val meta = MetaExtractor.collectPure(
                uriString = file.toURI().toString(),
                bytes = head,
                name = file.name,
                sizeBytes = file.length(),
                bitmapWidth = 1600,
                bitmapHeight = 1200,
                outputDepthLabel = "8 bit",
                colorSpaceName = "sRGB",
                colorSpaceWideGamut = false,
                decodedBy = "软件解码",
                knownFormat = if (file.extension.lowercase() in setOf("cr3", "raf", "orf", "rw2")) ImageFormat.RAW else ImageFormat.TIFF,
                elapsedMs = 24L,
                tiff = data
            )
            val captureMap = meta.captureRows.associate { it.label to it.value }
            assertTrue("${file.name} captureRows 缺少拍摄时间", captureMap.containsKey("拍摄时间"))
            assertTrue("${file.name} captureRows 缺少设备", captureMap.containsKey("设备"))
            assertTrue("${file.name} captureRows 缺少焦段", captureMap.containsKey("焦段"))
            assertTrue("${file.name} captureRows 缺少曝光", captureMap.containsKey("曝光"))
            assertFalse("${file.name} 禁止出现位置来源", meta.toPlainText().contains("位置来源"))
            assertFalse("${file.name} 禁止出现显示分辨率", meta.toPlainText().contains("显示分辨率"))
        }

        // 重点核验 Canon CR3 (CMT1 + CMT2) 与 Fujifilm RAF & Panasonic RW2 (0x002E 补全) 的精准字段
        val cr3 = RawExifParser.parse(File(dir, "cr3_canon_eos_m50.cr3"))!!
        assertEquals("Canon", cr3.make)
        assertEquals("Canon EOS M50", cr3.model)
        assertEquals("1000", cr3.iso)
        assertEquals("EF-M15-45mm f/3.5-6.3 IS STM", cr3.lensModel)
        assertEquals("2018:07:01 11:07:39", cr3.dateTimeOriginal)

        val raf = RawExifParser.parse(File(dir, "raf_fujifilm_xs1.raf"))!!
        assertEquals("FUJIFILM", raf.make)
        assertEquals("X-S1", raf.model)
        assertEquals("400", raf.iso)

        val rw2 = RawExifParser.parse(File(dir, "rw2_panasonic_gf6.rw2"))!!
        assertEquals("Panasonic", rw2.make)
        assertEquals("DMC-GF6", rw2.model)
        assertEquals("160", rw2.iso)
        assertEquals("63", rw2.focalLength35)

        val orf = RawExifParser.parse(File(dir, "orf_olympus_ep3.orf"))!!
        assertEquals("OLYMPUS IMAGING CORP.", orf.make)
        assertEquals("E-P3", orf.model)
        assertEquals("200", orf.iso)
    }

    @Test
    fun `rawStreamDecoder classifies all 15 RAW samples and locates embedded JPEGs without full-file read`() {
        val dir = resolveRawSamplesDir()
        val rawFiles = dir.listFiles { f -> f.isFile && f.name != "manifest.json" }
            ?.sortedBy { it.name }
            .orEmpty()
        assertEquals(15, rawFiles.size)

        var dngCount = 0
        var cameraRawCount = 0
        for (file in rawFiles) {
            val kind = RawStreamDecoder.classifyFile(file)
            assertNotNull("${file.name} 应被识别为 RAW/DNG", kind)
            if (file.extension.equals("dng", ignoreCase = true)) {
                assertEquals("${file.name} 应归类为 DNG", RawStreamDecoder.RawKind.DNG, kind)
                dngCount++
            } else {
                assertEquals("${file.name} 应归类为 CAMERA_RAW", RawStreamDecoder.RawKind.CAMERA_RAW, kind)
                cameraRawCount++

                val previews = RawStreamDecoder.locateEmbeddedJpegs(file)
                assertTrue("${file.name} 应通过 FileChannel 定位到至少一个可显示 JPEG 预览", previews.isNotEmpty())
                val best = previews.first()
                assertTrue(
                    "${file.name} 最佳预览长边应 ≥ 1024px，实际=${best.width}x${best.height} (${best.sourceTag})",
                    best.longEdge >= 1024
                )
                assertTrue(
                    "${file.name} 预览切片长度(${best.length})应严格小于原文件(${file.length()})",
                    best.length < file.length()
                )
                // 物理验证：切片起始两字节必须是 JPEG SOI (FF D8)
                val soi = RandomAccessFile(file, "r").use { raf ->
                    raf.seek(best.offset)
                    val b = ByteArray(2)
                    raf.readFully(b)
                    b
                }
                assertEquals("${file.name} 切片必须以 0xFF 开头", 0xFF, soi[0].toInt() and 0xFF)
                assertEquals("${file.name} 切片第二字节必须为 0xD8", 0xD8, soi[1].toInt() and 0xFF)
            }
        }
        assertEquals(3, dngCount)
        assertEquals(12, cameraRawCount)

        // 验证 CR3 同时定位到了全尺寸 6000×4000 轨与 1620×1080 PRVW，且首帧智能选择 314KB PRVW、全分辨率选择 6000×4000
        val cr3Previews = RawStreamDecoder.locateEmbeddedJpegs(File(dir, "cr3_canon_eos_m50.cr3"))
        assertEquals(6000, cr3Previews.first().width)
        assertEquals(4000, cr3Previews.first().height)
        assertTrue(cr3Previews.any { it.sourceTag == "CR3_PRVW" && it.width == 1620 && it.height == 1080 })
        val cr3Fast = RawStreamDecoder.selectBestPreview(cr3Previews, RawStreamDecoder.INITIAL_PREVIEW_MAX_SIDE, fullResolution = false, allowHeavyDemosaic = false)
        assertEquals("CR3_PRVW", cr3Fast?.sourceTag)
        val cr3Full = RawStreamDecoder.selectBestPreview(cr3Previews, 3200, fullResolution = true, allowHeavyDemosaic = true)
        assertEquals(6000, cr3Full?.width)

        // 验证 NEF D3200 首帧智能选择 732KB 1632×1080 预览，全分辨率选择 6016×4000
        val nefPreviews = RawStreamDecoder.locateEmbeddedJpegs(File(dir, "nef_nikon_d3200.nef"))
        val nefFast = RawStreamDecoder.selectBestPreview(nefPreviews, RawStreamDecoder.INITIAL_PREVIEW_MAX_SIDE, fullResolution = false, allowHeavyDemosaic = false)
        assertEquals(1632, nefFast?.width)
        val nefFull = RawStreamDecoder.selectBestPreview(nefPreviews, 3200, fullResolution = true, allowHeavyDemosaic = true)
        assertEquals(6016, nefFull?.width)

        // 验证 ORF MakerNote 定位到了 3200×2400 预览
        val orfPreviews = RawStreamDecoder.locateEmbeddedJpegs(File(dir, "orf_olympus_ep3.orf"))
        assertEquals(3200, orfPreviews.first().width)
        assertEquals(2400, orfPreviews.first().height)

        // 普通 TIFF 与普通 JPEG 绝不能误判为 RAW
        resolveFormatSample("13-tif-still.tif")?.let { tif ->
            assertNull("普通 TIFF 不应归类为 RAW", RawStreamDecoder.classifyFile(tif))
        }
        resolveFormatSample("14-jpg实况.jpg")?.let { jpg ->
            assertNull("普通 JPEG 不应归类为 RAW", RawStreamDecoder.classifyFile(jpg))
        }

        // parseBaselineJpegDims 必须显式拒绝 SOF3 无损 JPEG (CFA 传感器压缩数据)
        val fakeSof3 = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(),
            0xFF.toByte(), 0xC3.toByte(), 0x00, 0x0B,
            0x0C, 0x09, 0xB0.toByte(), 0x0C, 0xD0.toByte(), 0x01, 0x00, 0x11, 0x00, 0x00
        )
        assertNull("SOF3 Lossless JPEG 传感器帧必须被拒绝", RawStreamDecoder.parseBaselineJpegDims(fakeSof3))
    }

    @Test
    fun `formatDeviceLabel deduplicates repeated make prefix cleanly`() {
        assertEquals("Canon EOS 7D", MetaExtractor.formatDeviceLabel("Canon", "Canon EOS 7D"))
        assertEquals("PENTAX K-x", MetaExtractor.formatDeviceLabel("PENTAX", "PENTAX K-x"))
        assertEquals("NIKON D3200", MetaExtractor.formatDeviceLabel("NIKON CORPORATION", "NIKON D3200"))
        assertEquals("SONY NEX-6", MetaExtractor.formatDeviceLabel("SONY", "NEX-6"))
        assertEquals("Apple iPhone 6s Plus", MetaExtractor.formatDeviceLabel("Apple", "iPhone 6s Plus"))
        assertNull(MetaExtractor.formatDeviceLabel("  ", null))
    }
}
