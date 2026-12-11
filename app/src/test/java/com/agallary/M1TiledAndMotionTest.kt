package com.agallary

import com.agallary.av.media.MotionPhoto
import com.agallary.decode.TiledRegionDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class M1TiledAndMotionTest {

    @Test
    fun `needsTiling skips standard photos up to 24MP and 6000px`() {
        assertFalse(TiledRegionDecoder.needsTiling(0, 0))
        assertFalse(TiledRegionDecoder.needsTiling(-100, 1000))
        // 12MP (4000x3000) and 12.58MP Motion Photo (3072x4096)
        assertFalse(TiledRegionDecoder.needsTiling(4000, 3000))
        assertFalse(TiledRegionDecoder.needsTiling(3072, 4096))
        // 16MP, 20MP, and exact 24MP (6000x4000) boundary
        assertFalse(TiledRegionDecoder.needsTiling(4608, 3456))
        assertFalse(TiledRegionDecoder.needsTiling(5472, 3648))
        assertFalse(TiledRegionDecoder.needsTiling(6000, 4000))
        assertFalse(TiledRegionDecoder.needsTiling(4000, 6000))
    }

    @Test
    fun `needsTiling triggers above 24MP or single side above 6000px`() {
        assertTrue(TiledRegionDecoder.needsTiling(6001, 4000))
        assertTrue(TiledRegionDecoder.needsTiling(6560, 4928)) // 32MP
        assertTrue(TiledRegionDecoder.needsTiling(8000, 6000)) // 48MP
        assertTrue(TiledRegionDecoder.needsTiling(12000, 9000)) // 108MP
        assertTrue(TiledRegionDecoder.needsTiling(16384, 12288)) // 200MP
        // Wide panorama (>6000px side even though total MP < 24MP)
        assertTrue(TiledRegionDecoder.needsTiling(8000, 2000))
    }

    @Test
    fun `motionPhoto detects V2 Container Item with OEM MotionPhoto_Data gap`() {
        val mp4 = buildFakeMp4(size = 2048, brand = "isom")
        val gap = ByteArray(26).also {
            val tag = "MotionPhoto_Data".toByteArray(Charsets.US_ASCII)
            System.arraycopy(tag, 0, it, 10, tag.size)
        }
        val xmp = """
            <x:xmpmeta><rdf:RDF><rdf:Description
              GCamera:MotionPhoto="1"
              GCamera:MotionPhotoVersion="1">
              <Container:Directory><rdf:Seq>
                <rdf:li rdf:parseType="Resource">
                  <Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0"/>
                </rdf:li>
                <rdf:li rdf:parseType="Resource">
                  <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="${mp4.size}"/>
                </rdf:li>
              </rdf:Seq></Container:Directory>
            </rdf:Description></rdf:RDF></x:xmpmeta>
        """.trimIndent()
        val jpeg = buildFakeJpegWithXmp(xmp, bodyLen = 5000, trailingBytes = gap + mp4)

        val seg = MotionPhoto.detect(jpeg)
        assertNotNull(seg)
        assertEquals((jpeg.size - mp4.size).toLong(), seg!!.offset)
        assertEquals(mp4.size.toLong(), seg.length)

        val realSample = listOf(
            java.io.File("格式样张/14-jpg实况.jpg"),
            java.io.File("../格式样张/14-jpg实况.jpg")
        ).firstOrNull { it.isFile }
        if (realSample != null) {
            val realSeg = MotionPhoto.detect(realSample.readBytes())
            assertNotNull(realSeg)
            assertEquals(3_180_099L, realSeg!!.offset)
            // 1.7.0：强 MP4 校验精准裁切小米 HyperOS 末尾 75B SEF mpv3 尾标（原 630_554 - 75 = 630_479）
            assertEquals(630_479L, realSeg.length)
            assertEquals(75L, realSeg.trailingBytesTrimmed)
            assertEquals(com.agallary.av.media.MotionPhotoBrand.XIAOMI, realSeg.brand)
            assertEquals(com.agallary.av.media.MotionPhotoProtocol.XIAOMI_HYPEROS_V2, realSeg.protocol)
        }
    }

    @Test
    fun `motionPhoto detects V2 child-element rdf li syntax`() {
        val mp4 = buildFakeMp4(size = 1024, brand = "mp42")
        val xmp = """
            <x:xmpmeta><rdf:RDF><rdf:Description GCamera:MotionPhoto="1">
              <Container:Directory><rdf:Seq>
                <rdf:li rdf:parseType="Resource">
                  <Item:Semantic>MotionPhoto</Item:Semantic>
                  <Item:Length>${mp4.size}</Item:Length>
                </rdf:li>
              </rdf:Seq></Container:Directory>
            </rdf:Description></rdf:RDF></x:xmpmeta>
        """.trimIndent()
        val jpeg = buildFakeJpegWithXmp(xmp, bodyLen = 4500, trailingBytes = mp4)

        val seg = MotionPhoto.detect(jpeg)
        assertNotNull(seg)
        assertEquals((jpeg.size - mp4.size).toLong(), seg!!.offset)
        assertEquals(mp4.size.toLong(), seg.length)
    }

    @Test
    fun `motionPhoto detects V1 MicroVideoOffset and rejects MotionPhoto=0`() {
        val mp4 = buildFakeMp4(size = 1536, brand = "isom")
        val v1Xmp = """<rdf:Description GCamera:MicroVideo="1" GCamera:MicroVideoOffset="${mp4.size}"/>"""
        val v1Jpeg = buildFakeJpegWithXmp(v1Xmp, bodyLen = 4500, trailingBytes = mp4)

        val seg = MotionPhoto.detect(v1Jpeg)
        assertNotNull(seg)
        assertEquals((v1Jpeg.size - mp4.size).toLong(), seg!!.offset)
        assertEquals(mp4.size.toLong(), seg.length)

        val disabledXmp = """
            <rdf:Description GCamera:MotionPhoto="0"
              GCamera:MicroVideoOffset="${mp4.size}"/>
        """.trimIndent()
        val disabledJpeg = buildFakeJpegWithXmp(disabledXmp, bodyLen = 4500, trailingBytes = mp4)
        assertNull(MotionPhoto.detect(disabledJpeg))
    }

    @Test
    fun `motionPhoto tail-scan fallback finds ftyp without XMP`() {
        val mp4 = buildFakeMp4(size = 1280, brand = "isom")
        val gap = ByteArray(100) // within 128-byte EOI gap tolerance
        val jpeg = buildFakeJpegWithXmp("", bodyLen = 4500, trailingBytes = gap + mp4)

        val seg = MotionPhoto.detect(jpeg)
        assertNotNull(seg)
        assertEquals((jpeg.size - mp4.size).toLong(), seg!!.offset)
        assertEquals(mp4.size.toLong(), seg.length)
    }

    @Test
    fun `motionPhoto rejects MicroVideo=0 even with MicroVideoOffset and trailing ftyp`() {
        val mp4 = buildFakeMp4(size = 1024, brand = "isom")

        val microDisabledWithOffset = buildFakeJpegWithXmp(
            xmp = """<rdf:Description GCamera:MicroVideo="0" GCamera:MicroVideoOffset="${mp4.size}"/>""",
            bodyLen = 4500,
            trailingBytes = mp4
        )
        assertNull(MotionPhoto.detect(microDisabledWithOffset))

        val cameraMicroDisabled = buildFakeJpegWithXmp(
            xmp = """<rdf:Description Camera:MicroVideo="0"/>""",
            bodyLen = 4500,
            trailingBytes = mp4
        )
        assertNull(MotionPhoto.detect(cameraMicroDisabled))

        // Explicit MotionPhoto="0" always disables even if MicroVideo="1"
        val motionZeroMicroOne = buildFakeJpegWithXmp(
            xmp = """<rdf:Description GCamera:MotionPhoto="0" GCamera:MicroVideo="1" GCamera:MicroVideoOffset="${mp4.size}"/>""",
            bodyLen = 4500,
            trailingBytes = mp4
        )
        assertNull(MotionPhoto.detect(motionZeroMicroOne))

        // Modern MotionPhoto="1" with V2 Container:Item overrides legacy MicroVideo="0"
        val modernEnabled = buildFakeJpegWithXmp(
            xmp = """
                <x:xmpmeta><rdf:RDF><rdf:Description GCamera:MotionPhoto="1" GCamera:MicroVideo="0">
                  <Container:Directory><rdf:Seq>
                    <rdf:li rdf:parseType="Resource">
                      <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="${mp4.size}"/>
                    </rdf:li>
                  </rdf:Seq></Container:Directory>
                </rdf:Description></rdf:RDF></x:xmpmeta>
            """.trimIndent(),
            bodyLen = 4500,
            trailingBytes = mp4
        )
        val modernSeg = MotionPhoto.detect(modernEnabled)
        assertNotNull(modernSeg)
        assertEquals((modernEnabled.size - mp4.size).toLong(), modernSeg!!.offset)
        assertEquals(mp4.size.toLong(), modernSeg.length)
    }

    @Test
    fun `motionPhoto returns null when XMP declares MotionPhoto Length but ftyp is missing`() {
        val fakeNonMp4Tail = ByteArray(1024) { 0x42 }
        val attrXmp = """
            <x:xmpmeta><rdf:RDF><rdf:Description GCamera:MotionPhoto="1">
              <Container:Directory><rdf:Seq>
                <rdf:li rdf:parseType="Resource">
                  <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="1024"/>
                </rdf:li>
              </rdf:Seq></Container:Directory>
            </rdf:Description></rdf:RDF></x:xmpmeta>
        """.trimIndent()
        val withEoiNoFtyp = buildFakeJpegWithXmp(attrXmp, bodyLen = 4500, trailingBytes = fakeNonMp4Tail)
        assertNull(MotionPhoto.detect(withEoiNoFtyp))

        // Corrupted/stripped JPEG with neither EOI nor ftyp
        val strippedNoEoiNoFtyp = ByteArrayOutputStream().apply {
            write(0xFF); write(0xD8)
            val payload = attrXmp.toByteArray(Charsets.ISO_8859_1)
            val segLen = payload.size + 2
            write(0xFF); write(0xE1)
            write((segLen ushr 8) and 0xFF); write(segLen and 0xFF)
            write(payload)
            write(ByteArray(4500))
        }.toByteArray()
        assertNull(MotionPhoto.detect(strippedNoEoiNoFtyp))

        val rdfLiXmp = """
            <x:xmpmeta><rdf:RDF><rdf:Description GCamera:MotionPhoto="1">
              <Container:Directory><rdf:Seq>
                <rdf:li rdf:parseType="Resource">
                  <Item:Semantic>MotionPhoto</Item:Semantic>
                  <Item:Length>1024</Item:Length>
                </rdf:li>
              </rdf:Seq></Container:Directory>
            </rdf:Description></rdf:RDF></x:xmpmeta>
        """.trimIndent()
        val rdfLiNoFtyp = buildFakeJpegWithXmp(rdfLiXmp, bodyLen = 4500, trailingBytes = fakeNonMp4Tail)
        assertNull(MotionPhoto.detect(rdfLiNoFtyp))
    }

    private fun buildFakeMp4(size: Int, brand: String): ByteArray {
        require(size >= 128)
        val out = ByteArray(size)
        // ftyp box size = 24
        writeBoxHeader(out, 0, 24, "ftyp")
        val b = brand.toByteArray(Charsets.US_ASCII)
        System.arraycopy(b, 0, out, 8, 4)
        // moov box size = 32
        writeBoxHeader(out, 24, 32, "moov")
        // mdat box fills remaining bytes
        writeBoxHeader(out, 56, size - 56, "mdat")
        return out
    }

    private fun writeBoxHeader(buf: ByteArray, offset: Int, boxSize: Int, type: String) {
        buf[offset] = ((boxSize ushr 24) and 0xFF).toByte()
        buf[offset + 1] = ((boxSize ushr 16) and 0xFF).toByte()
        buf[offset + 2] = ((boxSize ushr 8) and 0xFF).toByte()
        buf[offset + 3] = (boxSize and 0xFF).toByte()
        val t = type.toByteArray(Charsets.US_ASCII)
        System.arraycopy(t, 0, buf, offset + 4, 4)
    }

    private fun buildFakeJpegWithXmp(xmp: String, bodyLen: Int, trailingBytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        // SOI
        out.write(0xFF); out.write(0xD8)
        if (xmp.isNotEmpty()) {
            val payload = xmp.toByteArray(Charsets.ISO_8859_1)
            val segLen = payload.size + 2
            out.write(0xFF); out.write(0xE1)
            out.write((segLen ushr 8) and 0xFF); out.write(segLen and 0xFF)
            out.write(payload)
        }
        // Padding entropy + EOI
        out.write(ByteArray(bodyLen))
        out.write(0xFF); out.write(0xD9)
        out.write(trailingBytes)
        return out.toByteArray()
    }
}
