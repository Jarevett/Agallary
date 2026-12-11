package com.agallary

import com.agallary.decode.AvifItemExtractor
import com.agallary.decode.AvifProbe
import com.agallary.decode.BitmapBudget
import com.agallary.decode.FastImageDecoder
import com.agallary.decode.HdrDiagnostics
import com.agallary.decode.HeicDecoder
import com.agallary.decode.HeifProbe
import com.agallary.decode.HeifSequenceExtractor
import com.agallary.decode.ImageRouter
import com.agallary.decode.JxlProbe
import com.agallary.format.ImageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class M2AnimationAndHdrTest {

    private fun findSample(name: String): File? = listOf(
        File("格式样张/$name"),
        File("../格式样张/$name")
    ).firstOrNull { it.isFile }

    @Test
    fun `AvifProbe inspectFast parses HDR colr clli and High 10bit 444 av1C`() {
        val sample = findSample("08-avif-hdr.avif")
        if (sample != null) {
            val info = AvifProbe.inspectFast(sample.readBytes())
            assertEquals(1600, info.width)
            assertEquals(1200, info.height)
            val av1 = info.av1!!
            assertEquals(1, av1.profile)
            assertEquals("High（进阶档）", av1.profileName)
            assertEquals(10, av1.bitDepth)
            assertEquals("4:4:4", av1.chroma)
            val color = info.color!!
            assertEquals(9, color.primaries)
            assertEquals(16, color.transfer)
            assertTrue(color.isPq)
            assertTrue(color.isHdr)
            assertEquals(1000, color.maxCll)
            assertEquals(400, color.maxFall)
        }

        // Synthetic AVIF colorInfo test
        val synthetic = buildBox("ftyp", "avif".toByteArray() + ByteArray(8)) +
            buildBox(
                "colr",
                "nclx".toByteArray() + byteArrayOf(0, 9, 0, 16, 0, 9, 0x80.toByte())
            ) +
            buildBox("clli", byteArrayOf(0x03, 0xE8.toByte(), 0x01, 0x90.toByte()))
        val c = AvifProbe.colorInfo(synthetic)
        assertNotNull(c)
        assertEquals(9, c!!.primaries)
        assertEquals(16, c.transfer)
        assertTrue(c.fullRange)
        assertTrue(c.isPq)
        assertTrue(c.isHdr)
        assertEquals(1000, c.maxCll)
        assertEquals(400, c.maxFall)
    }

    @Test
    fun `HeifProbe parses HDR colr clli and 10bit hvcC`() {
        val sample = findSample("09-heic-hdr.heic")
        if (sample != null) {
            val info = HeifProbe.parse(sample.readBytes())
            assertNotNull(info)
            assertEquals(1600, info!!.width)
            assertEquals(1200, info.height)
            assertEquals(10, info.bitDepth)
            assertEquals(1, info.chromaFormat)
            assertEquals(9, info.colorPrimaries)
            assertEquals(16, info.transferCharacteristics)
            assertTrue(info.isPq)
            assertTrue(info.isHdr)
            assertTrue(info.isWideGamut)
            assertFalse(info.animated)
            assertEquals(1000, info.maxCll)
            assertEquals(400, info.maxFall)
        }

        // Synthetic HEIF ipco with ispe + hvcC(10bit) + colr(nclx HLG)
        val ispePayload = ByteArray(12).apply {
            // version+flags = 0, w=800, h=600
            this[6] = 0x03; this[7] = 0x20
            this[10] = 0x02; this[11] = 0x58
        }
        val hvccPayload = ByteArray(23).apply {
            this[16] = 0x01 // 4:2:0
            this[17] = 0x02 // 10-bit
        }
        val colrPayload = "nclx".toByteArray() + byteArrayOf(0, 9, 0, 18, 0, 9, 0)
        val ipco = buildBox("ipco", buildBox("ispe", ispePayload) + buildBox("hvcC", hvccPayload) + buildBox("colr", colrPayload))
        val iprp = buildBox("iprp", ipco)
        val meta = buildBox("meta", ByteArray(4) + iprp)
        val ftyp = buildBox("ftyp", "heix".toByteArray() + ByteArray(8) + "mif1".toByteArray())
        val parsed = HeifProbe.parse(ftyp + meta)
        assertNotNull(parsed)
        assertEquals(800, parsed!!.width)
        assertEquals(600, parsed.height)
        assertEquals(10, parsed.bitDepth)
        assertTrue(parsed.isHlg)
        assertTrue(parsed.isHdr)
        assertTrue(parsed.isWideGamut)
    }

    @Test
    fun `JxlProbe parses HDR codestream and BitmapBudget f16Fits is true`() {
        val sample = findSample("10-jxl-hdr.jxl")
        if (sample != null) {
            val info = JxlProbe.parse(sample.readBytes())
            assertNotNull(info)
            assertEquals(1600, info!!.width)
            assertEquals(1200, info.height)
            assertEquals(16, info.bitDepth)
            assertEquals(9, info.primaries)
            assertEquals(16, info.transferFunction)
            assertTrue(info.isPq)
            assertTrue(info.isHdr)
            assertTrue(info.isBt2020)
        }

        val animSample = findSample("02-jxl-animated.jxl")
        if (animSample != null) {
            val animInfo = JxlProbe.parse(animSample.readBytes())
            assertNotNull(animInfo)
            assertTrue(animInfo!!.width > 0)
            assertTrue(animInfo.height > 0)
        }

        // Regression test for inverted BitmapBudget check in SoftwareDecoders.kt
        val minBudgetBytes = 48L * 1024 * 1024
        assertNull(BitmapBudget.target(1600, 1200, minBudgetBytes / 8))
    }

    @Test
    fun `HeifSequenceExtractor and isAnimatedBmff detect AVIF and HEIC sequences`() {
        val heicAnim = findSample("06-heic-animated.heic")
        if (heicAnim != null) {
            val bytes = heicAnim.readBytes()
            assertTrue(ImageRouter.isAnimatedBmff(bytes))
            assertTrue(HeifSequenceExtractor.hasSequenceTrack(bytes))
            val track = HeifSequenceExtractor.parse(bytes)
            assertNotNull(track)
            assertEquals(960, track!!.width)
            assertEquals(720, track.height)
            assertEquals(90_000L, track.timescale)
            assertEquals(4, track.nalLenSize)
            assertTrue(track.csd0.size > 10)
            assertEquals(0x00.toByte(), track.csd0[0])
            assertEquals(0x00.toByte(), track.csd0[1])
            assertEquals(0x00.toByte(), track.csd0[2])
            assertEquals(0x01.toByte(), track.csd0[3])
            assertEquals(16, track.samples.size)
            assertTrue(track.samples[0].isSync)
            assertFalse(track.samples[1].isSync)
            assertEquals(83, track.samples[0].durationMs)
        }

        val avifAnim = findSample("05-avif-animated.avif")
        if (avifAnim != null) {
            val bytes = avifAnim.readBytes()
            assertTrue(ImageRouter.isAnimatedBmff(bytes))
        }

        val heicHdr = findSample("09-heic-hdr.heic")
        if (heicHdr != null) {
            val bytes = heicHdr.readBytes()
            assertFalse(ImageRouter.isAnimatedBmff(bytes))
            assertFalse(HeifSequenceExtractor.hasSequenceTrack(bytes))
            assertNull(HeifSequenceExtractor.parse(bytes))
        }
    }

    @Test
    fun `HeicDecoder extractPrimaryHevcItem extracts Annex-B csd0 and primary frame from 09-heic-hdr`() {
        val heicHdr = findSample("09-heic-hdr.heic") ?: return
        val item = HeicDecoder.extractPrimaryHevcItem(heicHdr.readBytes())
        assertNotNull(item)
        assertTrue(item!!.csd0.size > 20)
        assertEquals(0x00.toByte(), item.csd0[0])
        assertEquals(0x00.toByte(), item.csd0[1])
        assertEquals(0x00.toByte(), item.csd0[2])
        assertEquals(0x01.toByte(), item.csd0[3])
        assertTrue(item.annexBFrame.size > 1000)
        assertEquals(0x00.toByte(), item.annexBFrame[0])
        assertEquals(0x00.toByte(), item.annexBFrame[1])
        assertEquals(0x00.toByte(), item.annexBFrame[2])
        assertEquals(0x01.toByte(), item.annexBFrame[3])
    }

    @Test
    fun `HeifProbe returns null safely on 0x80000000 box sizes`() {
        val ftyp = buildBox("ftyp", "heic".toByteArray() + ByteArray(8) + "mif1".toByteArray())
        val evilTop = u32be(0x80000000L) + "free".toByteArray() + ByteArray(8)
        assertNull(HeifProbe.parse(ftyp + evilTop))

        val evilNestedMeta = buildBox("meta", ByteArray(4) + u32be(0x80000000L) + "iprp".toByteArray() + ByteArray(8))
        assertNull(HeifProbe.parse(ftyp + evilNestedMeta))

        val evilIpco = buildBox(
            "meta",
            ByteArray(4) + buildBox("iprp", buildBox("ipco", u32be(0x80000000L) + "ispe".toByteArray() + ByteArray(16)))
        )
        assertNull(HeifProbe.parse(ftyp + evilIpco))
    }

    @Test
    fun `HeifSequenceExtractor rejects stco stts stsc co64 stss 32bit Int multiplication overflows`() {
        fun buildSeq(
            sttsOverride: ByteArray? = null,
            stcoOverride: ByteArray? = null,
            stscOverride: ByteArray? = null,
            stssOverride: ByteArray? = null
        ): ByteArray {
            val ftyp = buildBox("ftyp", "heic".toByteArray() + ByteArray(8))
            val hdlr = buildBox("hdlr", ByteArray(8) + "pict".toByteArray() + ByteArray(12))
            val mdhd = buildBox("mdhd", ByteArray(12) + u32be(90000L) + u32be(9000L))
            val hvcc = buildBox("hvcC", ByteArray(23).apply {
                this[21] = 0x03 // nalLenSize = 4
                this[22] = 0x01 // 1 array
            } + byteArrayOf(0x20, 0x00, 0x01, 0x00, 0x02, 0x40, 0x01))
            val hvc1 = buildBox("hvc1", ByteArray(24) + u16be(64) + u16be(64) + ByteArray(50) + hvcc)
            val stsd = buildBox("stsd", ByteArray(4) + u32be(1L) + hvc1)
            val stsz = buildBox("stsz", ByteArray(4) + u32be(8L) + u32be(1L))
            val stts = sttsOverride ?: buildBox("stts", ByteArray(4) + u32be(1L) + u32be(1L) + u32be(3000L))
            val stsc = stscOverride ?: buildBox("stsc", ByteArray(4) + u32be(1L) + u32be(1L) + u32be(1L) + u32be(1L))
            val stco = stcoOverride ?: buildBox("stco", ByteArray(4) + u32be(1L) + u32be(0L))
            val stss = stssOverride ?: ByteArray(0)
            val stbl = buildBox("stbl", stsd + stsz + stts + stsc + stco + stss)
            val minf = buildBox("minf", stbl)
            val mdia = buildBox("mdia", mdhd + hdlr + minf)
            val trak = buildBox("trak", mdia)
            val moov = buildBox("moov", trak)
            return ftyp + moov
        }

        // stco count = 0x40000001 (count * 4 == 4 in 32-bit Int)
        val evilStco = buildBox("stco", ByteArray(4) + u32be(0x40000001L) + u32be(0L))
        assertNull(HeifSequenceExtractor.parse(buildSeq(stcoOverride = evilStco)))

        // co64 count = 0x20000001 (count * 8 == 8 in 32-bit Int)
        val evilCo64 = buildBox("co64", ByteArray(4) + u32be(0x20000001L) + u64be(0L))
        assertNull(HeifSequenceExtractor.parse(buildSeq(stcoOverride = evilCo64)))

        // stts entryCount = 0x20000001 (entryCount * 8 == 8 in 32-bit Int)
        val evilStts = buildBox("stts", ByteArray(4) + u32be(0x20000001L) + u32be(1L) + u32be(3000L))
        val parsedWithBadStts = HeifSequenceExtractor.parse(buildSeq(sttsOverride = evilStts))
        // parseStts returns null and parse falls back to default durations without crashing
        assertNotNull(parsedWithBadStts)
        assertEquals(83, parsedWithBadStts!!.samples[0].durationMs)

        // stsc entryCount = 0x15555556 (overflows * 12)
        val evilStsc = buildBox("stsc", ByteArray(4) + u32be(0x15555556L) + ByteArray(12))
        assertNull(HeifSequenceExtractor.parse(buildSeq(stscOverride = evilStsc)))

        // stss count = 0x40000001 (count * 4 == 4 in 32-bit Int)
        val evilStss = buildBox("stss", ByteArray(4) + u32be(0x40000001L) + u32be(1L))
        val parsedWithBadStss = HeifSequenceExtractor.parse(buildSeq(stssOverride = evilStss))
        assertNotNull(parsedWithBadStss)
        assertTrue(parsedWithBadStss!!.samples[0].isSync)
    }

    @Test
    fun `HeicDecoder extractPrimaryHevcItem handles extLen overflow nalLen overflow and missing idat`() {
        fun buildHeic(
            ilocPayload: ByteArray,
            idatBox: ByteArray = ByteArray(0),
            mdatPayload: ByteArray = ByteArray(0)
        ): ByteArray {
            val ftyp = buildBox("ftyp", "heic".toByteArray() + ByteArray(8))
            val pitm = buildBox("pitm", ByteArray(4) + u16be(1))
            val infe = buildBox("infe", byteArrayOf(2, 0, 0, 0) + u16be(1) + u16be(0) + "hvc1".toByteArray())
            val iinf = buildBox("iinf", ByteArray(4) + u16be(1) + infe)
            val hvcc = buildBox("hvcC", ByteArray(23).apply {
                this[21] = 0x03
                this[22] = 0x01
            } + byteArrayOf(0x20, 0x00, 0x01, 0x00, 0x02, 0x40, 0x01))
            val ipco = buildBox("ipco", hvcc)
            val ipma = buildBox("ipma", ByteArray(4) + u32be(1L) + u16be(1) + byteArrayOf(1, 0x81.toByte()))
            val iprp = buildBox("iprp", ipco + ipma)
            val iloc = buildBox("iloc", ilocPayload)
            val meta = buildBox("meta", ByteArray(4) + pitm + iinf + iprp + iloc + idatBox)
            val mdat = if (mdatPayload.isNotEmpty()) buildBox("mdat", mdatPayload) else ByteArray(0)
            return ftyp + meta + mdat
        }

        // 1) extLen = Long.MAX_VALUE (offsetSize=4, lengthSize=8, baseOffsetSize=0)
        val ilocOverflow = byteArrayOf(
            0, 0, 0, 0, // version=0, flags=0
            0x48, 0x00  // offsetSize=4, lengthSize=8, base=0
        ) + u16be(1) + u16be(1) + u16be(0) + u16be(1) + u32be(10L) + u64be(Long.MAX_VALUE)
        assertNull(HeicDecoder.extractPrimaryHevcItem(buildHeic(ilocOverflow)))

        // 2) nalLen = 0x7FFFFFFF in mdat
        val badNalPayload = u32be(0x7FFFFFFFL) + byteArrayOf(0x26, 0x01, 0x02, 0x03)
        val baseBytes = buildHeic(
            ilocPayload = byteArrayOf(0, 0, 0, 0, 0x44, 0x00) + u16be(1) + u16be(1) + u16be(0) + u16be(1) + u32be(0L) + u32be(badNalPayload.size.toLong()),
            mdatPayload = badNalPayload
        )
        // Patch file offset in iloc to point right at badNalPayload inside mdat
        val mdatDataOffset = baseBytes.size - badNalPayload.size
        val fixedIlocPayload = byteArrayOf(0, 0, 0, 0, 0x44, 0x00) +
            u16be(1) + u16be(1) + u16be(0) + u16be(1) + u32be(mdatDataOffset.toLong()) + u32be(badNalPayload.size.toLong())
        assertNull(HeicDecoder.extractPrimaryHevcItem(buildHeic(fixedIlocPayload, mdatPayload = badNalPayload)))

        // 3) construction_method = 1 (idat) with missing idat must return null (not read ftyp offset 0)
        val ilocIdatMissing = byteArrayOf(
            1, 0, 0, 0, // version=1
            0x44, 0x00  // offsetSize=4, lengthSize=4
        ) + u16be(1) + u16be(1) + u16be(1) + u16be(0) + u16be(1) + u32be(0L) + u32be(8L)
        assertNull(HeicDecoder.extractPrimaryHevcItem(buildHeic(ilocIdatMissing)))
    }

    @Test
    fun `JxlProbe parses ISOBMFF JXL container with 64-bit size 1 jxlc box`() {
        // Minimal 8x8 all-default JXL codestream: FF 0A + div8=1, h=8(00000), ratio=1(001), allDefault=1
        val codestream = byteArrayOf(0xFF.toByte(), 0x0A, 0x41, 0x02)
        val jxlSig = buildBox("JXL ", byteArrayOf(0x0D, 0x0A, 0x87.toByte(), 0x0A))
        val ftyp = buildBox("ftyp", "jxl ".toByteArray() + ByteArray(8))
        val boxSize64 = 16L + codestream.size
        val jxlc64 = u32be(1L) + "jxlc".toByteArray() + u64be(boxSize64) + codestream
        val info = JxlProbe.parse(jxlSig + ftyp + jxlc64)
        assertNotNull(info)
        assertEquals(8, info!!.width)
        assertEquals(8, info.height)
        assertEquals(8, info.bitDepth)
    }

    @Test
    fun `FastImageDecoder isFastEligible rejects HEIF with leading mdat exceeding 4KB`() {
        val ftyp = buildBox("ftyp", "heic".toByteArray() + ByteArray(8) + "mif1".toByteArray())
        val mdatHdr = u32be(16_384L) + "mdat".toByteArray()
        val header4k = (ftyp + mdatHdr + ByteArray(4096)).copyOf(4096)
        assertFalse(FastImageDecoder.isFastEligible(ImageFormat.HEIF, header4k))

        // Standard static HEIC (ftyp -> meta -> mdat) remains fast-eligible
        val meta = buildBox("meta", ByteArray(16))
        val staticHeader4k = (ftyp + meta + mdatHdr + ByteArray(4096)).copyOf(4096)
        assertTrue(FastImageDecoder.isFastEligible(ImageFormat.HEIF, staticHeader4k))
    }

    @Test
    fun `HdrDiagnostics distinguishes real HDR PQ HLG Linear signals from tone-mapped SDR F16`() {
        // 1) Tone-mapped SDR F16 in scRGB-nl (what avif-coder 3.0.0 & jxl-coder 2.4.0.5 returned):
        //    all pixels <= 1.0 -> headroom <= 1.0x -> realHdrSignal MUST be false!
        val tonemappedSdr = HdrDiagnostics.computeStatsPure(
            config = "RGBA_F16",
            colorSpaceName = "scRGB-nl IEC 61966-2-2:2003",
            signalSpace = HdrDiagnostics.SignalSpace.EXTENDED_SRGB,
            wideGamut = true,
            hasGainmap = false,
            maxChannels = floatArrayOf(0.1f, 0.45f, 0.85f, 0.99f, 1.0f)
        )
        assertFalse(tonemappedSdr.realHdrSignal)
        assertEquals(1.0f, tonemappedSdr.hdrHeadroom, 0.02f)
        assertEquals(0f, tonemappedSdr.pctAboveSdr, 0.01f)

        // 2) Real BT.2020 PQ 1000-nit signal (PQ code ~0.7518 == 1000 nits == ~4.93x SDR white 203 nits)
        val pqHdr = HdrDiagnostics.computeStatsPure(
            config = "RGBA_F16",
            colorSpaceName = "Perceptual Quantizer Encoding",
            signalSpace = HdrDiagnostics.SignalSpace.BT2020_PQ,
            wideGamut = true,
            hasGainmap = false,
            maxChannels = floatArrayOf(0.25f, 0.50f, 0.5807f, 0.70f, 0.7518f)
        )
        assertTrue(pqHdr.realHdrSignal)
        assertTrue(pqHdr.maxNits in 950f..1050f)
        assertTrue(pqHdr.hdrHeadroom in 4.6f..5.2f)
        assertTrue(pqHdr.pctAboveSdr > 30f)

        // 3) Real BT.2020 HLG 1000-nit signal (HLG code 1.0 == 1000 nits)
        val hlgHdr = HdrDiagnostics.computeStatsPure(
            config = "RGBA_F16",
            colorSpaceName = "BT2020 HLG",
            signalSpace = HdrDiagnostics.SignalSpace.BT2020_HLG,
            wideGamut = true,
            hasGainmap = false,
            maxChannels = floatArrayOf(0.3f, 0.6f, 0.85f, 1.0f)
        )
        assertTrue(hlgHdr.realHdrSignal)
        assertTrue(hlgHdr.maxNits in 950f..1050f)
        assertTrue(hlgHdr.hdrHeadroom > 4.5f)

        // 4) Real LINEAR_EXTENDED_SRGB (API < 34 fallback, linear 4.926 == 1000 nits)
        val linearHdr = HdrDiagnostics.computeStatsPure(
            config = "RGBA_F16",
            colorSpaceName = "scRGB IEC 61966-2-2:2003",
            signalSpace = HdrDiagnostics.SignalSpace.LINEAR_EXTENDED_SRGB,
            wideGamut = true,
            hasGainmap = false,
            maxChannels = floatArrayOf(0.2f, 0.8f, 2.5f, 4.926f)
        )
        assertTrue(linearHdr.realHdrSignal)
        assertTrue(linearHdr.maxNits in 980f..1020f)
        assertTrue(linearHdr.hdrHeadroom in 4.8f..5.1f)

        // 5) Gainmap SDR base still reports realHdrSignal = true
        val gainmapHdr = HdrDiagnostics.computeStatsPure(
            config = "ARGB_8888",
            colorSpaceName = "sRGB IEC61966-2.1",
            signalSpace = HdrDiagnostics.SignalSpace.SDR,
            wideGamut = false,
            hasGainmap = true,
            maxChannels = floatArrayOf(0.5f, 1.0f)
        )
        assertTrue(gainmapHdr.realHdrSignal)
    }

    @Test
    fun `AvifItemExtractor extracts primary OBU from 08-avif-hdr and parses irot imir orientation`() {
        val sample = findSample("08-avif-hdr.avif")
        if (sample != null) {
            val bytes = sample.readBytes()
            val parsed = AvifItemExtractor.parse(bytes)
            assertEquals("av01", parsed.primary.type)
            assertEquals(1600, parsed.primary.width)
            assertEquals(1200, parsed.primary.height)
            assertEquals(0, parsed.primary.rotationDegrees)
            assertEquals(-1, parsed.primary.mirrorAxis)
            val obu = AvifItemExtractor.payloadOf(bytes, parsed.primary)
            assertTrue(obu.size > 1000)
        }

        // Synthetic AVIF with irot=1 (90° CCW -> 270° CW) and imir=1 (horizontal flip)
        val ftyp = buildBox("ftyp", "avif".toByteArray() + ByteArray(8))
        val pitm = buildBox("pitm", ByteArray(4) + u16be(1))
        val infe = buildBox("infe", byteArrayOf(2, 0, 0, 0) + u16be(1) + u16be(0) + "av01".toByteArray())
        val iinf = buildBox("iinf", ByteArray(4) + u16be(1) + infe)
        val ispe = buildBox("ispe", ByteArray(4) + u32be(320L) + u32be(240L))
        val irot = buildBox("irot", byteArrayOf(1)) // 90 deg CCW = 270 deg CW
        val imir = buildBox("imir", byteArrayOf(1)) // horizontal flip
        val ipco = buildBox("ipco", ispe + irot + imir)
        val ipma = buildBox("ipma", ByteArray(4) + u32be(1L) + u16be(1) + byteArrayOf(3, 1, 2, 3))
        val iprp = buildBox("iprp", ipco + ipma)
        val payload = byteArrayOf(0x12, 0x00, 0x0A, 0x0B)
        // Build once to locate mdat payload offset
        val dummyIloc = buildBox(
            "iloc",
            byteArrayOf(0, 0, 0, 0, 0x44, 0x00) + u16be(1) + u16be(1) + u16be(0) + u16be(1) + u32be(0L) + u32be(payload.size.toLong())
        )
        val draft = ftyp + buildBox("meta", ByteArray(4) + pitm + iinf + iprp + dummyIloc) + buildBox("mdat", payload)
        val mdatOff = draft.size - payload.size
        val realIloc = buildBox(
            "iloc",
            byteArrayOf(0, 0, 0, 0, 0x44, 0x00) + u16be(1) + u16be(1) + u16be(0) + u16be(1) + u32be(mdatOff.toLong()) + u32be(payload.size.toLong())
        )
        val synth = ftyp + buildBox("meta", ByteArray(4) + pitm + iinf + iprp + realIloc) + buildBox("mdat", payload)
        val parsedSynth = AvifItemExtractor.parse(synth)
        assertEquals(270, parsedSynth.primary.rotationDegrees)
        assertEquals(1, parsedSynth.primary.mirrorAxis)
        assertEquals(4, AvifItemExtractor.payloadOf(synth, parsedSynth.primary).size)
    }

    private fun u16be(v: Int): ByteArray =
        byteArrayOf(((v ushr 8) and 0xFF).toByte(), (v and 0xFF).toByte())

    private fun u32be(v: Long): ByteArray = byteArrayOf(
        ((v ushr 24) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        (v and 0xFF).toByte()
    )

    private fun u64be(v: Long): ByteArray = byteArrayOf(
        ((v ushr 56) and 0xFF).toByte(),
        ((v ushr 48) and 0xFF).toByte(),
        ((v ushr 40) and 0xFF).toByte(),
        ((v ushr 32) and 0xFF).toByte(),
        ((v ushr 24) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        (v and 0xFF).toByte()
    )

    private fun buildBox(type: String, payload: ByteArray): ByteArray {
        val sz = 8 + payload.size
        val out = ByteArrayOutputStream(sz)
        out.write((sz ushr 24) and 0xFF)
        out.write((sz ushr 16) and 0xFF)
        out.write((sz ushr 8) and 0xFF)
        out.write(sz and 0xFF)
        out.write(type.toByteArray(Charsets.US_ASCII))
        out.write(payload)
        return out.toByteArray()
    }
}
