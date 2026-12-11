package com.agallary

import com.agallary.av.ui.VideoSurfaceContainer
import com.agallary.decode.AvifSoftwareDecoder
import com.agallary.decode.AvifTrackParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Agallary 2.0.0 核心回归与新增模块单元测试：
 * 1. `VideoSurfaceContainer.computeFitDimensions`（替代 media3-ui PlayerView 的等比适配算法）
 * 2. `AvifSoftwareDecoder.isSupportedImage`（替代 avif-coder 的容器嗅探）
 * 3. `AvifTrackParser.parse`（替代 avif-coder 的 `avis` 多帧序列解析器，含时长/旋转/样本偏移）
 */
class Agallary200Test {

    // ------------------------------------------------------------------ VideoSurfaceContainer

    @Test
    fun fitDimensions_landscapeVideoOnPortraitScreen() {
        val (w, h) = VideoSurfaceContainer.computeFitDimensions(1080, 2400, 16f / 9f)
        assertEquals(1080, w)
        assertEquals(607, h)
    }

    @Test
    fun fitDimensions_portraitVideoOnLandscapeScreen() {
        val (w, h) = VideoSurfaceContainer.computeFitDimensions(2400, 1080, 9f / 16f)
        assertEquals(607, w)
        assertEquals(1080, h)
    }

    @Test
    fun fitDimensions_exactMatchFillsParent() {
        val (w, h) = VideoSurfaceContainer.computeFitDimensions(1920, 1080, 16f / 9f)
        assertEquals(1920, w)
        assertEquals(1080, h)
    }

    @Test
    fun fitDimensions_invalidOrZeroAspectReturnsParent() {
        assertEquals(1080 to 1920, VideoSurfaceContainer.computeFitDimensions(1080, 1920, 0f))
        assertEquals(1080 to 1920, VideoSurfaceContainer.computeFitDimensions(1080, 1920, Float.NaN))
        assertEquals(0 to 0, VideoSurfaceContainer.computeFitDimensions(0, 1080, 1.77f))
    }

    // ------------------------------------------------------------------ AvifSoftwareDecoder.isSupportedImage

    @Test
    fun avifSniff_recognizesAvifAvisAndCompatBrand() {
        assertTrue(AvifSoftwareDecoder.isSupportedImage(buildFtyp("avif")))
        assertTrue(AvifSoftwareDecoder.isSupportedImage(buildFtyp("avis")))
        assertTrue(AvifSoftwareDecoder.isSupportedImage(buildFtyp("mif1", "miaf", "avif")))
        assertFalse(AvifSoftwareDecoder.isSupportedImage(buildFtyp("heic", "mif1")))
        assertFalse(AvifSoftwareDecoder.isSupportedImage(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())))
        assertFalse(AvifSoftwareDecoder.isSupportedImage(ByteArray(4)))
    }

    // ------------------------------------------------------------------ AvifTrackParser (`avis`)

    @Test
    fun avifTrackParser_parsesMultiFrameSequenceWithDurationsAndRotation() {
        val sample0 = byteArrayOf(0x12, 0x00, 0x0A, 0x01)
        val sample1 = byteArrayOf(0x32, 0x01, 0x0B, 0x02, 0x03)
        val sample2 = byteArrayOf(0x32, 0x02, 0x0C)
        val avisBytes = buildSyntheticAvis(
            width = 320,
            height = 240,
            timescale = 1000,
            sampleDurations = intArrayOf(100, 150, 200),
            samples = listOf(sample0, sample1, sample2),
            rotationDeg = 90
        )

        val track = AvifTrackParser.parse(avisBytes)
        assertNotNull("Expected valid parsed avis track", track)
        track!!
        assertEquals(320, track.width)
        assertEquals(240, track.height)
        assertEquals(90, track.rotationDegrees)
        assertEquals(3, track.samples.size)
        assertEquals(100, track.samples[0].durationMs)
        assertEquals(150, track.samples[1].durationMs)
        assertEquals(200, track.samples[2].durationMs)
        assertEquals(450, track.totalDurationMs)
        assertEquals(sample0.size, track.samples[0].size)
        assertEquals(sample1.size, track.samples[1].size)
        assertEquals(sample2.size, track.samples[2].size)
        assertEquals(sample0.toList(), avisBytes.copyOfRange(track.samples[0].offset, track.samples[0].offset + track.samples[0].size).toList())
        assertEquals(sample1.toList(), avisBytes.copyOfRange(track.samples[1].offset, track.samples[1].offset + track.samples[1].size).toList())
        assertEquals(sample2.toList(), avisBytes.copyOfRange(track.samples[2].offset, track.samples[2].offset + track.samples[2].size).toList())
    }

    @Test
    fun avifTrackParser_returnsNullOnNonSequenceBytes() {
        assertNull(AvifTrackParser.parse(buildFtyp("avif")))
        assertNull(AvifTrackParser.parse(ByteArray(0)))
    }

    // ------------------------------------------------------------------ Failed Video Negative Cache

    @Test
    fun failedVideoNegativeCache_shortCircuitsWithinTtlAndExpiresAfterTtl() {
        com.agallary.util.ThumbnailFetcher.clearFailedVideosForTest()
        val key = "content://media/external/video/media/42"
        assertFalse(com.agallary.util.ThumbnailFetcher.isFailedVideoKey(key, nowMs = 1_000L))
        com.agallary.util.ThumbnailFetcher.markFailedVideoKey(key, nowMs = 1_000L)
        assertTrue(com.agallary.util.ThumbnailFetcher.isFailedVideoKey(key, nowMs = 60_000L))
        // Expires after 10 min TTL
        assertFalse(com.agallary.util.ThumbnailFetcher.isFailedVideoKey(key, nowMs = 1_000L + 10L * 60L * 1000L + 1L))
        com.agallary.util.ThumbnailFetcher.clearFailedVideosForTest()
    }

    // ------------------------------------------------------------------ Helpers

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteBuffer.allocate(8 + payload.size).order(ByteOrder.BIG_ENDIAN)
        out.putInt(8 + payload.size)
        out.put(type.toByteArray(Charsets.US_ASCII), 0, 4)
        out.put(payload)
        return out.array()
    }

    private fun concat(vararg parts: ByteArray): ByteArray {
        val bos = ByteArrayOutputStream()
        for (p in parts) bos.write(p)
        return bos.toByteArray()
    }

    private fun buildFtyp(major: String, vararg compat: String): ByteArray {
        val bos = ByteArrayOutputStream()
        bos.write(major.toByteArray(Charsets.US_ASCII))
        bos.write(byteArrayOf(0, 0, 0, 0))
        for (c in compat) bos.write(c.toByteArray(Charsets.US_ASCII))
        return box("ftyp", bos.toByteArray())
    }

    private fun buildSyntheticAvis(
        width: Int,
        height: Int,
        timescale: Int,
        sampleDurations: IntArray,
        samples: List<ByteArray>,
        rotationDeg: Int
    ): ByteArray {
        val ftyp = buildFtyp("avis", "avif", "msf1")
        val mdatPayload = concat(*samples.toTypedArray())
        val mdatOffset = ftyp.size + 8 // mdat header immediately follows ftyp
        val mdat = box("mdat", mdatPayload)

        // tkhd (v0, 84 bytes payload)
        val tkhdPay = ByteBuffer.allocate(84).order(ByteOrder.BIG_ENDIAN)
        val (ma, mb) = when (rotationDeg) {
            90 -> 0 to 0x00010000
            180 -> -0x00010000 to 0
            270 -> 0 to -0x00010000
            else -> 0x00010000 to 0
        }
        tkhdPay.putInt(40, ma)
        tkhdPay.putInt(44, mb)
        val tkhd = box("tkhd", tkhdPay.array())

        // mdhd (v0, 24 bytes payload: timescale at offset 12)
        val mdhdPay = ByteBuffer.allocate(24).order(ByteOrder.BIG_ENDIAN)
        mdhdPay.putInt(12, timescale)
        val mdhd = box("mdhd", mdhdPay.array())

        // hdlr (handler 'pict' at offset 8)
        val hdlrPay = ByteArray(24)
        "pict".toByteArray(Charsets.US_ASCII).copyInto(hdlrPay, 8)
        val hdlr = box("hdlr", hdlrPay)

        // stsd -> av01 visual sample entry (78 bytes header + colr)
        val av01Pay = ByteBuffer.allocate(78).order(ByteOrder.BIG_ENDIAN)
        av01Pay.putShort(24, width.toShort())
        av01Pay.putShort(26, height.toShort())
        val stsdPay = concat(ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putInt(4, 1).array(), box("av01", av01Pay.array()))
        val stsd = box("stsd", stsdPay)

        // stsz
        val stszPay = ByteBuffer.allocate(12 + samples.size * 4).order(ByteOrder.BIG_ENDIAN)
        stszPay.putInt(4, 0)
        stszPay.putInt(8, samples.size)
        samples.forEachIndexed { idx, s -> stszPay.putInt(12 + idx * 4, s.size) }
        val stsz = box("stsz", stszPay.array())

        // stco (single chunk at mdatOffset)
        val stcoPay = ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN)
        stcoPay.putInt(4, 1)
        stcoPay.putInt(8, mdatOffset)
        val stco = box("stco", stcoPay.array())

        // stsc (chunk 1 has all samples)
        val stscPay = ByteBuffer.allocate(20).order(ByteOrder.BIG_ENDIAN)
        stscPay.putInt(4, 1)
        stscPay.putInt(8, 1)
        stscPay.putInt(12, samples.size)
        stscPay.putInt(16, 1)
        val stsc = box("stsc", stscPay.array())

        // stts
        val sttsPay = ByteBuffer.allocate(8 + sampleDurations.size * 8).order(ByteOrder.BIG_ENDIAN)
        sttsPay.putInt(4, sampleDurations.size)
        sampleDurations.forEachIndexed { idx, d ->
            sttsPay.putInt(8 + idx * 8, 1)
            sttsPay.putInt(12 + idx * 8, d)
        }
        val stts = box("stts", sttsPay.array())

        val stbl = box("stbl", concat(stsd, stts, stsc, stsz, stco))
        val minf = box("minf", stbl)
        val mdia = box("mdia", concat(mdhd, hdlr, minf))
        val trak = box("trak", concat(tkhd, mdia))
        val moov = box("moov", trak)
        return concat(ftyp, mdat, moov)
    }
}
