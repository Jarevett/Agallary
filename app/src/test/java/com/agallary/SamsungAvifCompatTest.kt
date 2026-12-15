package com.agallary

import com.agallary.av.media.MediaKind
import com.agallary.av.media.MediaSniffer
import com.agallary.av.media.MotionPhoto
import com.agallary.decode.AvifItemExtractor
import com.agallary.decode.AvifProbe
import com.agallary.decode.AvifSoftwareDecoder
import com.agallary.decode.AvifTrackParser
import com.agallary.decode.HeifProbe
import com.agallary.decode.HeifSequenceExtractor
import com.agallary.decode.ImageRouter
import com.agallary.decode.ImageRouter.Companion.AnimRouteStep
import com.agallary.format.FormatSniffer
import com.agallary.format.ImageFormat
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

class SamsungAvifCompatTest {

    // ---------------------------------------------------------------------
    // Format sniffing & vendor BMFF brand disambiguation
    // ---------------------------------------------------------------------

    @Test
    fun formatSniffer_skipsMinorVersion_andHandlesExtendedFtypSize() {
        // Major brand = avis, minor_version happens to spell "heic", compat = ["avis", "msf1"]
        val avisBytes = extendedFtypBox(
            major = "avis",
            minorBytes = "heic".toByteArray(StandardCharsets.US_ASCII),
            compat = listOf("avis", "msf1")
        )
        assertEquals(ImageFormat.AVIF, FormatSniffer.detect(avisBytes))
        assertTrue(ImageRouter.isAnimatedBmff(avisBytes))

        // Static avif whose minor_version happens to spell "avis" must NOT be flagged animated.
        val staticAvif = ftypBox(
            major = "avif",
            minorBytes = "avis".toByteArray(StandardCharsets.US_ASCII),
            compat = listOf("avif", "mif1")
        )
        assertEquals(ImageFormat.AVIF, FormatSniffer.detect(staticAvif))
        assertFalse(ImageRouter.isAnimatedBmff(staticAvif))
    }

    @Test
    fun formatSniffer_andMediaSniffer_disambiguateMsf1OnlyAvifVsHeic() {
        val msf1Avif = ftypBox("msf1", compat = listOf("msf1", "miaf")) +
            box("moov", box("trak", box("mdia", box("minf", box("stbl",
                fullBox("stsd", 0, 0, u32(1) + av01Entry(320, 240, av1C(byteArrayOf(0x0A, 0x05, 0x00))))
            )))))

        assertEquals(ImageFormat.AVIF, FormatSniffer.detect(msf1Avif))
        assertTrue(AvifSoftwareDecoder.isSupportedImage(msf1Avif))
        val avifSniff = MediaSniffer.sniff(msf1Avif)
        assertEquals(MediaKind.IMAGE, avifSniff.kind)

        val msf1Heic = ftypBox("msf1", compat = listOf("msf1", "miaf")) +
            box("moov", box("trak", box("mdia", box("minf", box("stbl",
                fullBox("stsd", 0, 0, u32(1) + hvc1Entry(320, 240, hvcC(byteArrayOf(0x01, 0x02, 0x03))))
            )))))

        assertEquals(ImageFormat.HEIF, FormatSniffer.detect(msf1Heic))
        assertFalse(AvifSoftwareDecoder.isSupportedImage(msf1Heic))
        val heicSniff = MediaSniffer.sniff(msf1Heic)
        assertEquals(MediaKind.IMAGE, heicSniff.kind)
    }

    @Test
    fun formatSniffer_handlesTruncatedFtypWithoutCrashing() {
        val truncated = byteArrayOf(
            0, 0, 0, 16, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'a'.code.toByte(), 'v'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte()
        )
        // Size claims 16, buffer is 12; should safely clamp to buffer without throwing.
        val detected = FormatSniffer.detect(truncated)
        assertTrue(detected == ImageFormat.AVIF || detected == ImageFormat.UNKNOWN)
        assertFalse(ImageRouter.isAnimatedBmff(truncated.copyOf(8)))
    }

    // ---------------------------------------------------------------------
    // Animated decoder routing (Samsung One UI ImageDecoder fallback)
    // ---------------------------------------------------------------------

    @Test
    fun imageRouter_routesAnimatedAvifToLibdav1dBeforeSystemImageDecoder() {
        val samsungPlan = ImageRouter.resolveAnimRoutePlan(
            format = ImageFormat.AVIF,
            isAnimatedBmff = true,
            imageDecoderBroken = true
        )
        assertEquals(
            listOf(
                AnimRouteStep.AVIF_LIBDAV1D,
                AnimRouteStep.STATIC_FALLBACK
            ),
            samsungPlan
        )

        val genericPlan = ImageRouter.resolveAnimRoutePlan(
            format = ImageFormat.AVIF,
            isAnimatedBmff = true,
            imageDecoderBroken = false
        )
        assertEquals(
            listOf(
                AnimRouteStep.AVIF_LIBDAV1D,
                AnimRouteStep.SYSTEM_IMAGE_DECODER,
                AnimRouteStep.STATIC_FALLBACK
            ),
            genericPlan
        )
    }

    @Test
    fun imageRouter_routesAnimatedHeicGifWebpJxlCleanly() {
        assertEquals(
            listOf(
                AnimRouteStep.HEIF_SEQUENCE,
                AnimRouteStep.STATIC_FALLBACK
            ),
            ImageRouter.resolveAnimRoutePlan(ImageFormat.HEIF, isAnimatedBmff = true, imageDecoderBroken = true)
        )
        assertEquals(
            listOf(
                AnimRouteStep.SYSTEM_IMAGE_DECODER,
                AnimRouteStep.HEIF_SEQUENCE,
                AnimRouteStep.STATIC_FALLBACK
            ),
            ImageRouter.resolveAnimRoutePlan(ImageFormat.HEIF, isAnimatedBmff = true, imageDecoderBroken = false)
        )
        assertEquals(
            listOf(
                AnimRouteStep.SYSTEM_IMAGE_DECODER,
                AnimRouteStep.STATIC_FALLBACK
            ),
            ImageRouter.resolveAnimRoutePlan(ImageFormat.GIF, isAnimatedBmff = false, imageDecoderBroken = true)
        )
        assertEquals(
            listOf(
                AnimRouteStep.SYSTEM_IMAGE_DECODER,
                AnimRouteStep.STATIC_FALLBACK
            ),
            ImageRouter.resolveAnimRoutePlan(ImageFormat.WEBP, isAnimatedBmff = false, imageDecoderBroken = false)
        )
        assertEquals(
            listOf(
                AnimRouteStep.JXL_LIBJXL,
                AnimRouteStep.STATIC_FALLBACK
            ),
            ImageRouter.resolveAnimRoutePlan(ImageFormat.JXL, isAnimatedBmff = false, imageDecoderBroken = false)
        )
    }

    // ---------------------------------------------------------------------
    // AvifTrackParser & AvifProbe edge cases
    // ---------------------------------------------------------------------

    @Test
    fun avifTrackParser_extractsSeqHeaderPrefix_tkhdDimensions_andClampsOversizedStts() {
        val seqObu = byteArrayOf(0x0A, 0x08, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x88.toByte())
        val frame0 = byteArrayOf(0x12, 0x00, 0x32, 0x01, 0x02)
        val frame1 = byteArrayOf(0x12, 0x00, 0x32, 0x03, 0x04, 0x05)

        val stsd = fullBox("stsd", 0, 0, u32(1) + av01Entry(0, 0, av1C(seqObu)))
        // Huge sample count in stts (99_999_999) should be clamped to actual sample count (2), not OOM.
        val stts = fullBox("stts", 0, 0, u32(1) + u32(99_999_999) + u32(100))
        val stsc = stscBox(samplesPerChunk = 2)
        val stsz = fullBox("stsz", 0, 0, u32(0) + u32(2) + u32(frame0.size) + u32(frame1.size))
        val stcoPlaceholder = fullBox("stco", 0, 0, u32(1) + u32(0)) // offset patched after layout
        val stbl = box("stbl", stsd + stts + stsc + stsz + stcoPlaceholder)
        val mdhd = fullBox("mdhd", 0, 0, u32(0) + u32(0) + u32(1000) + u32(200))
        val hdlr = hdlrBox("pict")
        val tkhd = tkhdBox(width = 640, height = 480, rotationDeg = 90)
        val moovWithoutOffset = box("moov", box("trak", tkhd + box("mdia", mdhd + hdlr + box("minf", stbl))))
        val ftyp = ftypBox("avis", compat = listOf("avis", "msf1"))
        val mdatOffset = ftyp.size + moovWithoutOffset.size + 8 // after mdat header
        val stco = fullBox("stco", 0, 0, u32(1) + u32(mdatOffset))
        val moov = box("moov", box("trak", tkhd + box("mdia", mdhd + hdlr + box("minf", box("stbl", stsd + stts + stsc + stsz + stco)))))
        val mdat = box("mdat", frame0 + frame1)
        val bytes = ftyp + moov + mdat

        val track = AvifTrackParser.parse(bytes)
        assertNotNull(track)
        track!!
        assertEquals(640, track.width)
        assertEquals(480, track.height)
        assertEquals(90, track.rotationDegrees)
        assertArrayEquals(seqObu, track.seqHeaderPrefix)
        assertEquals(2, track.samples.size)
        assertArrayEquals(frame0, bytes.copyOfRange(track.samples[0].offset, track.samples[0].offset + track.samples[0].size))
        assertArrayEquals(frame1, bytes.copyOfRange(track.samples[1].offset, track.samples[1].offset + track.samples[1].size))

        // moov-only avis without meta/ispe must also resolve rotated dimensions via AvifProbe.inspect
        val probe = AvifProbe.inspect(bytes)
        assertEquals(480, probe.width)
        assertEquals(640, probe.height)
    }

    @Test
    fun avifTrackParser_supportsFragmentedMoofTrafTrun_andMetaIpcoFallback() {
        val seqObu = byteArrayOf(0x0A, 0x04, 0x01, 0x02, 0x03, 0x04)
        val fragFrame0 = byteArrayOf(0x12, 0x00, 0x32, 0x09)
        val fragFrame1 = byteArrayOf(0x12, 0x00, 0x32, 0x0A, 0x0B)

        val ftyp = ftypBox("avis", compat = listOf("avis", "msf1"))
        val stsd = fullBox("stsd", 0, 0, u32(1) + av01Entry(400, 300, ByteArray(0)))
        val stts = fullBox("stts", 0, 0, u32(0))
        val stsz = fullBox("stsz", 0, 0, u32(0) + u32(0))
        val stco = fullBox("stco", 0, 0, u32(0))
        val mdhd = fullBox("mdhd", 0, 0, u32(0) + u32(0) + u32(1000) + u32(0))
        val hdlr = hdlrBox("pict")
        val tkhd = tkhdBox(width = 400, height = 300, rotationDeg = 0)
        val trex = fullBox("trex", 0, 0, u32(1) + u32(1) + u32(50) + u32(0) + u32(0))
        val moov = box("moov", box("trak", tkhd + box("mdia", mdhd + hdlr + box("minf", box("stbl", stsd + stts + stsz + stco)))) + box("mvex", trex))

        // meta/ipco carries av1C + irot when stsd omits av1C (ISO 23008-12 irot=3 -> 270 CCW = 90 CW)
        val ipco = box("ipco", av1C(seqObu) + box("irot", byteArrayOf(3)))
        val meta = fullBox("meta", 0, 0, box("iprp", ipco))

        // Build moof + mdat with data_offset pointing past moof + 8-byte mdat header
        val mfhd = fullBox("mfhd", 0, 0, u32(1))
        val tfhd = fullBox("tfhd", 0, 0x000008, u32(1) + u32(40)) // default_sample_duration = 40
        // trun flags: data_offset_present (0x01) + sample_size_present (0x200)
        val trunHeaderSize = 12 + 4 + 4 + 2 * 4 // fullBox(12) + count(4) + data_offset(4) + 2*size(8)
        val tfhdSize = tfhd.size
        val trafHeaderAndChildrenBeforeMoof = 8 + tfhdSize + trunHeaderSize
        val moofSize = 8 + mfhd.size + trafHeaderAndChildrenBeforeMoof
        val trun = fullBox(
            "trun",
            0,
            0x000201,
            u32(2) + u32(moofSize + 8) + u32(fragFrame0.size) + u32(fragFrame1.size)
        )
        val moof = box("moof", mfhd + box("traf", tfhd + trun))
        val mdat = box("mdat", fragFrame0 + fragFrame1)

        val bytes = ftyp + meta + moov + moof + mdat
        val track = AvifTrackParser.parse(bytes)
        assertNotNull(track)
        track!!
        assertEquals(400, track.width)
        assertEquals(300, track.height)
        assertEquals(90, track.rotationDegrees)
        assertArrayEquals(seqObu, track.seqHeaderPrefix)
        assertEquals(2, track.samples.size)
        assertArrayEquals(fragFrame0, bytes.copyOfRange(track.samples[0].offset, track.samples[0].offset + track.samples[0].size))
        assertArrayEquals(fragFrame1, bytes.copyOfRange(track.samples[1].offset, track.samples[1].offset + track.samples[1].size))
    }

    @Test
    fun avifProbe_scansMetaPast256KbMdat() {
        val ftyp = ftypBox("avif", compat = listOf("avif", "mif1"))
        val bigMdat = box("mdat", ByteArray(270 * 1024))
        val ispe = fullBox("ispe", 0, 0, u32(1920) + u32(1080))
        val meta = fullBox("meta", 0, 0, box("iprp", box("ipco", ispe)))
        val bytes = ftyp + bigMdat + meta

        val fast = AvifProbe.inspectFast(bytes)
        assertEquals(1920, fast.width)
        assertEquals(1080, fast.height)
    }

    // ---------------------------------------------------------------------
    // AvifItemExtractor infe v3, multi-ipma, and non-alpha auxl filtering
    // ---------------------------------------------------------------------

    @Test
    fun avifItemExtractor_handlesInfeV3_multipleIpma_andIgnoresDepthAuxl() {
        val colorBytes = byteArrayOf(0x12, 0x00, 0x32, 0x42, 0x43)
        val depthBytes = byteArrayOf(0x7F, 0x7E, 0x7D)

        val pitm = fullBox("pitm", 1, 0, u32(1))
        // infe version 3 uses u32 item_ID
        val infe1 = fullBox("infe", 3, 0, u32(1) + u16(0) + ascii("av01"))
        val infe2 = fullBox("infe", 3, 0, u32(2) + u16(0) + ascii("av01"))
        val iinf = fullBox("iinf", 1, 0, u32(2) + infe1 + infe2)

        // Item 2 is a depth auxiliary item (must NOT be misread as alpha!)
        val iref = fullBox(
            "iref",
            1,
            0,
            box("auxl", u32(2) + u16(1) + u32(1))
        )

        // Two ipma boxes in iprp, item 1 gets ispe(1) and colr(2), item 2 gets depth auxC(3)
        val ispe = fullBox("ispe", 0, 0, u32(800) + u32(600))
        val colr = box("colr", ascii("nclx") + u16(9) + u16(16) + u16(9) + byteArrayOf(0))
        val depthAuxC = fullBox("auxC", 0, 0, "urn:mpeg:mpegB:cicp:systems:auxiliary:depth".toByteArray(StandardCharsets.US_ASCII) + byteArrayOf(0))
        val ipco = box("ipco", ispe + colr + depthAuxC)
        val ipma1 = fullBox("ipma", 1, 0, u32(1) + u32(1) + byteArrayOf(2, 0x01, 0x02))
        val ipma2 = fullBox("ipma", 1, 0, u32(1) + u32(2) + byteArrayOf(1, 0x03))
        val iprp = box("iprp", ipco + ipma1 + ipma2)

        // iloc v1 with 4-byte offset & 4-byte length; construct placeholder then patch offsets
        val mdatPayload = colorBytes + depthBytes
        val ftyp = ftypBox("avif", compat = listOf("avif", "mif1"))
        val ilocPlaceholder = buildIlocV1(
            listOf(
                Triple(1, 0, colorBytes.size),
                Triple(2, 0, depthBytes.size)
            )
        )
        val metaPre = fullBox("meta", 0, 0, pitm + iinf + iref + iprp + ilocPlaceholder)
        val mdatStart = ftyp.size + metaPre.size + 8
        val iloc = buildIlocV1(
            listOf(
                Triple(1, mdatStart, colorBytes.size),
                Triple(2, mdatStart + colorBytes.size, depthBytes.size)
            )
        )
        val meta = fullBox("meta", 0, 0, pitm + iinf + iref + iprp + iloc)
        val bytes = ftyp + meta + box("mdat", mdatPayload)

        val result = AvifItemExtractor.parse(bytes)
        assertEquals(1, result.primary.id)
        assertEquals(1, result.primary.extents.size)
        val primaryExtent = result.primary.extents[0]
        assertArrayEquals(colorBytes, bytes.copyOfRange(primaryExtent.offset, primaryExtent.offset + primaryExtent.length))
        assertNull("Depth auxl item must not be returned as alpha", result.alpha)
        assertEquals(800, result.primary.width)
        assertEquals(600, result.primary.height)
    }

    // ---------------------------------------------------------------------
    // HEIC / HEIF sequence compatibility & MotionPhoto isolation
    // ---------------------------------------------------------------------

    @Test
    fun heifProbe_handles64BitBoxBeforeMeta_andMoovOnlyDimensions() {
        val ftyp = ftypBox("heic", compat = listOf("heic", "mif1"))
        val extFree = extendedBox("free", ByteArray(8))
        val ispe = fullBox("ispe", 0, 0, u32(1280) + u32(720))
        val meta = fullBox("meta", 0, 0, box("iprp", box("ipco", ispe)))
        val withExtBox = ftyp + extFree + meta

        val probe1 = HeifProbe.parse(withExtBox)
        assertNotNull(probe1)
        assertEquals(1280, probe1!!.width)
        assertEquals(720, probe1.height)

        // moov-only animated HEIC with hev1 (hvcC with 0 arrays / empty CSD) and 180-deg tkhd rotation
        val sample0 = byteArrayOf(0x00, 0x00, 0x00, 0x04, 0x26, 0x01, 0x02, 0x03)
        val emptyHvcc = ByteArray(23).apply { this[21] = 0xFF.toByte() } // nalLenSize=4, numArrays=0
        val ftypMsf = ftypBox("msf1", compat = listOf("msf1", "hevc"))
        val stsd = fullBox("stsd", 0, 0, u32(1) + hev1Entry(1080, 1920, hvcC(emptyHvcc)))
        val stts = fullBox("stts", 0, 0, u32(1) + u32(1) + u32(100))
        val stsc = stscBox(samplesPerChunk = 1)
        val stsz = fullBox("stsz", 0, 0, u32(0) + u32(1) + u32(sample0.size))
        val stcoPlaceholder = fullBox("stco", 0, 0, u32(1) + u32(0))
        val tkhd = tkhdBox(width = 1080, height = 1920, rotationDeg = 180)
        val mdhd = fullBox("mdhd", 0, 0, u32(0) + u32(0) + u32(1000) + u32(100))
        val hdlr = hdlrBox("pict")
        val moovPre = box("moov", box("trak", tkhd + box("mdia", mdhd + hdlr + box("minf", box("stbl", stsd + stts + stsc + stsz + stcoPlaceholder)))))
        val mdatStart = ftypMsf.size + moovPre.size + 8
        val stco = fullBox("stco", 0, 0, u32(1) + u32(mdatStart))
        val moov = box("moov", box("trak", tkhd + box("mdia", mdhd + hdlr + box("minf", box("stbl", stsd + stts + stsc + stsz + stco)))))
        val moovOnlyHeic = ftypMsf + moov + box("mdat", sample0)

        val seq = HeifSequenceExtractor.parse(moovOnlyHeic)
        assertNotNull(seq)
        assertEquals(1080, seq!!.width)
        assertEquals(1920, seq.height)
        assertEquals(180, seq.rotationDegrees)
        assertEquals(1, seq.samples.size)

        val probe2 = HeifProbe.parse(moovOnlyHeic)
        assertNotNull(probe2)
        assertEquals(1080, probe2!!.width)
        assertEquals(1920, probe2.height)
        assertTrue(probe2.animated)
    }

    @Test
    fun motionPhoto_rejectsAnimatedAvifAndMsf1Sequences() {
        val embeddedMp4 = ftypBox("mp42", compat = listOf("mp42", "isom")) + ByteArray(64)
        val animatedAvif = ftypBox("avis", compat = listOf("avis", "msf1")) +
            box("moov", ByteArray(32)) +
            box("mdat", embeddedMp4)
        assertNull(MotionPhoto.detect(animatedAvif))

        val animatedHeic = ftypBox("msf1", compat = listOf("msf1", "hevc")) +
            box("moov", ByteArray(32)) +
            box("mdat", embeddedMp4)
        assertNull(MotionPhoto.detect(animatedHeic))
    }

    // ---------------------------------------------------------------------
    // Binary BMFF box builders
    // ---------------------------------------------------------------------

    private fun ascii(s: String): ByteArray = s.toByteArray(StandardCharsets.US_ASCII)

    private fun u16(v: Int): ByteArray = byteArrayOf(
        ((v ushr 8) and 0xFF).toByte(),
        (v and 0xFF).toByte()
    )

    private fun u32(v: Int): ByteArray = byteArrayOf(
        ((v ushr 24) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        (v and 0xFF).toByte()
    )

    private fun u64(v: Long): ByteArray = byteArrayOf(
        ((v ushr 56) and 0xFF).toByte(),
        ((v ushr 48) and 0xFF).toByte(),
        ((v ushr 40) and 0xFF).toByte(),
        ((v ushr 32) and 0xFF).toByte(),
        ((v ushr 24) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        (v and 0xFF).toByte()
    )

    private operator fun ByteArray.plus(other: ByteArray): ByteArray {
        val out = ByteArray(this.size + other.size)
        System.arraycopy(this, 0, out, 0, this.size)
        System.arraycopy(other, 0, out, this.size, other.size)
        return out
    }

    private fun box(type: String, payload: ByteArray): ByteArray {
        return u32(8 + payload.size) + ascii(type) + payload
    }

    private fun extendedBox(type: String, payload: ByteArray): ByteArray {
        return u32(1) + ascii(type) + u64((16 + payload.size).toLong()) + payload
    }

    private fun fullBox(type: String, version: Int, flags: Int, payload: ByteArray): ByteArray {
        val vf = byteArrayOf(
            (version and 0xFF).toByte(),
            ((flags ushr 16) and 0xFF).toByte(),
            ((flags ushr 8) and 0xFF).toByte(),
            (flags and 0xFF).toByte()
        )
        return box(type, vf + payload)
    }

    private fun ftypBox(
        major: String,
        minorBytes: ByteArray = u32(0),
        compat: List<String> = emptyList()
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(ascii(major))
        out.write(minorBytes)
        for (c in compat) out.write(ascii(c))
        return box("ftyp", out.toByteArray())
    }

    private fun extendedFtypBox(
        major: String,
        minorBytes: ByteArray = u32(0),
        compat: List<String> = emptyList()
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(ascii(major))
        out.write(minorBytes)
        for (c in compat) out.write(ascii(c))
        return extendedBox("ftyp", out.toByteArray())
    }

    private fun av1C(configObus: ByteArray): ByteArray {
        val header = byteArrayOf(0x81.toByte(), 0x04, 0x0C, 0x00)
        return box("av1C", header + configObus)
    }

    private fun hvcC(payload: ByteArray): ByteArray = box("hvcC", payload)

    private fun visualSampleEntry(type: String, width: Int, height: Int, childBoxes: ByteArray): ByteArray {
        val header = ByteArray(78)
        header[7] = 1 // data_reference_index = 1
        header[24] = ((width ushr 8) and 0xFF).toByte()
        header[25] = (width and 0xFF).toByte()
        header[26] = ((height ushr 8) and 0xFF).toByte()
        header[27] = (height and 0xFF).toByte()
        return box(type, header + childBoxes)
    }

    private fun av01Entry(width: Int, height: Int, childBoxes: ByteArray): ByteArray =
        visualSampleEntry("av01", width, height, childBoxes)

    private fun hvc1Entry(width: Int, height: Int, childBoxes: ByteArray): ByteArray =
        visualSampleEntry("hvc1", width, height, childBoxes)

    private fun hev1Entry(width: Int, height: Int, childBoxes: ByteArray): ByteArray =
        visualSampleEntry("hev1", width, height, childBoxes)

    private fun hdlrBox(handlerType: String): ByteArray {
        return fullBox("hdlr", 0, 0, u32(0) + ascii(handlerType) + ByteArray(12))
    }

    private fun stscBox(samplesPerChunk: Int): ByteArray {
        return fullBox("stsc", 0, 0, u32(1) + u32(1) + u32(samplesPerChunk) + u32(1))
    }

    private fun tkhdBox(width: Int, height: Int, rotationDeg: Int): ByteArray {
        val p = ByteArray(80)
        p[11] = 1 // track_id = 1 (in tkhd v0 after creation/mod times)
        val (a, b, c, d) = when (rotationDeg) {
            90 -> listOf(0, 0x00010000, -0x00010000, 0)
            180 -> listOf(-0x00010000, 0, 0, -0x00010000)
            270 -> listOf(0, -0x00010000, 0x00010000, 0)
            else -> listOf(0x00010000, 0, 0, 0x00010000)
        }
        System.arraycopy(u32(a), 0, p, 36, 4)
        System.arraycopy(u32(b), 0, p, 40, 4)
        System.arraycopy(u32(c), 0, p, 48, 4)
        System.arraycopy(u32(d), 0, p, 52, 4)
        System.arraycopy(u32(0x40000000), 0, p, 68, 4) // w = 1.0 in 2.30 fixed
        System.arraycopy(u32(width shl 16), 0, p, 72, 4)
        System.arraycopy(u32(height shl 16), 0, p, 76, 4)
        return fullBox("tkhd", 0, 3, p)
    }

    private fun buildIlocV1(items: List<Triple<Int, Int, Int>>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0x44)
        out.write(0x00)
        out.write(u16(items.size))
        for ((id, offset, length) in items) {
            out.write(u16(id))
            out.write(u16(0))
            out.write(u16(0))
            out.write(u16(1))
            out.write(u32(offset))
            out.write(u32(length))
        }
        return fullBox("iloc", 1, 0, out.toByteArray())
    }
}
