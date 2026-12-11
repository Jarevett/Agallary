package com.agallary

import androidx.media3.common.C
import com.agallary.av.media.MediaCapability
import com.agallary.av.media.MediaInfo
import com.agallary.av.media.MediaProbe
import com.agallary.av.media.TrackInfo
import com.agallary.av.ui.MediaInfoTrackMerger
import com.agallary.av.ui.VideoBadgeFormatter
import com.agallary.meta.PanoramaMath
import com.agallary.meta.PanoramaProbe
import com.agallary.util.LocaleHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * Agallary 2.1.0 核心能力单元测试（纯 JVM，无设备依赖）：
 * 1. 电影音频编码完整识别（杜绝 unknown / X-UNKNOWN）、MP4 stsd & MKV EBML CodecID 解析、ExoPlayer 运行期轨道合并；
 * 2. 360° 全景照片 GPano XMP（属性式 + 子元素式）与相机 EXIF / 2:1 探测及球面投影几何数学；
 * 3. 10 语言国际化基础设施（LocaleHelper 标签归一化、Arabic RTL 判定、区域映射）。
 */
class Agallary210Test {

    // -------------------------------------------------------------------------
    // 1. Movie Audio Codec Recognition & Unknown Elimination
    // -------------------------------------------------------------------------

    @Test
    fun codecLabel_recognizesAllMovieAudioCodecsAndNeverEmitsUnknown() {
        assertEquals("AC-3", MediaCapability.codecLabel("audio/ac3"))
        assertEquals("E-AC-3", MediaCapability.codecLabel("audio/eac3"))
        assertEquals("Dolby Atmos", MediaCapability.codecLabel("audio/eac3-joc"))
        assertEquals("Dolby Atmos", MediaCapability.codecLabel("audio/eac3", codecs = "ec-3+joc"))
        assertEquals("Dolby AC-4", MediaCapability.codecLabel("audio/ac4"))
        assertEquals("TrueHD", MediaCapability.codecLabel("audio/true-hd"))
        assertEquals("MLP", MediaCapability.codecLabel("audio/mlp"))
        assertEquals("DTS", MediaCapability.codecLabel("audio/vnd.dts"))
        assertEquals("DTS-HD", MediaCapability.codecLabel("audio/vnd.dts.hd"))
        assertEquals("DTS-HD MA", MediaCapability.codecLabel("audio/vnd.dts.hd", codecs = "dtsl"))
        assertEquals("DTS-HD HRA", MediaCapability.codecLabel("audio/vnd.dts.hd", codecs = "dtsh"))
        assertEquals("DTS Express", MediaCapability.codecLabel("audio/vnd.dts.hd;profile=lbr"))
        assertEquals("DTS:X", MediaCapability.codecLabel("audio/vnd.dts.uhd"))
        assertEquals("DTS:X", MediaCapability.codecLabel("audio/vnd.dts.uhd;profile=p2"))
        assertEquals("MPEG-H 3D", MediaCapability.codecLabel("audio/mhm1"))
        assertEquals("ALAC", MediaCapability.codecLabel("audio/alac"))
        assertEquals("FLAC", MediaCapability.codecLabel("audio/flac"))
        assertEquals("Opus", MediaCapability.codecLabel("audio/opus"))
        assertEquals("Vorbis", MediaCapability.codecLabel("audio/vorbis"))
        assertEquals("AAC", MediaCapability.codecLabel("audio/mp4a-latm"))
        assertEquals("HE-AAC", MediaCapability.codecLabel("audio/mp4a-latm", codecs = "mp4a.40.5"))
        assertEquals("HE-AAC v2", MediaCapability.codecLabel("audio/mp4a-latm", codecs = "mp4a.40.29"))
        assertEquals("xHE-AAC", MediaCapability.codecLabel("audio/mp4a-latm", codecs = "mp4a.40.42"))
        assertEquals("MP3", MediaCapability.codecLabel("audio/mpeg"))
        assertEquals("MP2", MediaCapability.codecLabel("audio/mpeg-L2"))
        assertEquals("MP1", MediaCapability.codecLabel("audio/mpeg-L1"))
        assertEquals("PCM 24-bit", MediaCapability.codecLabel("audio/raw", pcmEncoding = C.ENCODING_PCM_24BIT))
        assertEquals("PCM 16-bit", MediaCapability.codecLabel("audio/raw", pcmEncoding = C.ENCODING_PCM_16BIT))
        assertEquals("PCM Float", MediaCapability.codecLabel("audio/raw", pcmEncoding = C.ENCODING_PCM_FLOAT))
        assertEquals("DVD PCM", MediaCapability.codecLabel("audio/x-pcm-dvd"))
        assertEquals("Blu-ray PCM", MediaCapability.codecLabel("audio/x-pcm-bluray"))
        assertEquals("PCM μ-law", MediaCapability.codecLabel("audio/g711-mlaw"))
        assertEquals("PCM A-law", MediaCapability.codecLabel("audio/g711-alaw"))
        assertEquals("AMR-NB", MediaCapability.codecLabel("audio/3gpp"))
        assertEquals("AMR-WB", MediaCapability.codecLabel("audio/amr-wb"))
        assertEquals("WMA", MediaCapability.codecLabel("audio/x-ms-wma"))
        assertEquals("WMA Pro", MediaCapability.codecLabel("audio/x-ms-wmapro"))
        assertEquals("WMA Lossless", MediaCapability.codecLabel("audio/x-ms-wmalossless"))

        // Unknown MIME must never surface as "UNKNOWN" / "X-UNKNOWN"
        assertEquals("", MediaCapability.codecLabel("audio/x-unknown"))
        assertEquals("", MediaCapability.codecLabel("audio/unknown"))
        assertEquals("", MediaCapability.codecLabel("unknown"))
        assertEquals("", MediaCapability.codecLabel("audio/*"))
        // Unknown MIME with known codecs tag resolves cleanly
        assertEquals("TrueHD", MediaCapability.codecLabel("audio/x-unknown", codecs = "mlpa"))
        assertEquals("DTS:X", MediaCapability.codecLabel("audio/x-unknown", codecs = "dtsx"))
    }

    @Test
    fun mediaProbe_extractsMovieAudioFromMp4MoovStsdIncludingAtmosJoc() {
        fun box(type: String, payload: ByteArray): ByteArray {
            val out = ByteBuffer.allocate(8 + payload.size)
            out.putInt(8 + payload.size)
            out.put(type.toByteArray(Charsets.US_ASCII))
            out.put(payload)
            return out.array()
        }

        fun stsdTrack(entryTag: String, extraChild: ByteArray = ByteArray(0)): ByteArray {
            // AudioSampleEntry header (28B padding) + optional child box (e.g. dec3)
            val entryPayload = ByteArray(28) + extraChild
            val entryBox = box(entryTag, entryPayload)
            // stsd FullBox: 4B version/flags + 4B entry_count + entryBox
            val stsdPayload = ByteArray(8).also { it[7] = 1 } + entryBox
            return box("trak", box("mdia", box("minf", box("stbl", box("stsd", stsdPayload)))))
        }

        // dec3 payload with JOC extension flag=1 & complexity=12 -> Dolby Atmos (audio/eac3-joc)
        val dec3Atmos = box("dec3", byteArrayOf(0x00, 0x01, 0x02, 0x03, 0x04, 0x01, 0x0C))
        val moov = stsdTrack("ec-3", dec3Atmos) +
            stsdTrack("mlpa") +
            stsdTrack("dtsl") +
            stsdTrack("dtsx") +
            stsdTrack("ac-4")

        val entries = MediaProbe.probeAudioEntriesFromMoov(moov)
        assertEquals(
            listOf(
                "ec-3" to "audio/eac3-joc",
                "mlpa" to "audio/true-hd",
                "dtsl" to "audio/vnd.dts.hd",
                "dtsx" to "audio/vnd.dts.uhd",
                "ac-4" to "audio/ac4"
            ),
            entries
        )
    }

    @Test
    fun mediaProbe_extractsMovieAudioFromMkvEbmlCodecIds() {
        val out = ByteArrayOutputStream()
        // Matroska EBML header magic + CodecID (0x86) elements
        out.write(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x01, 0x02))
        val codecIds = listOf(
            "V_MPEGH/ISO/HEVC",
            "A_EAC3",
            "A_TRUEHD",
            "A_DTS/LOSSLESS",
            "A_DTS/EXPRESS",
            "A_DTS",
            "A_MLP",
            "A_MPEG/L2",
            "A_PCM/INT/LIT"
        )
        for (id in codecIds) {
            val bytes = id.toByteArray(Charsets.US_ASCII)
            out.write(0x86)
            out.write(0x80 or bytes.size)
            out.write(bytes)
        }
        val entries = MediaProbe.probeAudioEntriesFromMkv(out.toByteArray())
        assertEquals(
            listOf(
                "ec-3" to "audio/eac3",
                "mlpa" to "audio/true-hd",
                "dtsl" to "audio/vnd.dts.hd",
                "dtse" to "audio/vnd.dts.hd;profile=lbr",
                "dtsc" to "audio/vnd.dts",
                "mlp" to "audio/mlp",
                "mp2" to "audio/mpeg-L2",
                "lpcm" to "audio/raw"
            ),
            entries
        )
    }

    @Test
    fun trackMergerAndBadgeFormatter_eliminateUnknownAudioAndPromoteSpecificVariant() {
        val base = MediaInfo(
            container = "Matroska",
            durationMs = 120_000L,
            sizeBytes = 500_000_000L,
            video = TrackInfo(isVideo = true, mime = "video/hevc", width = 3840, height = 2160),
            audioTracks = listOf(
                TrackInfo(isVideo = false, mime = "audio/x-unknown")
            )
        )
        // Before live merge, top badge MUST omit unknown audio (never emit X-UNKNOWN)
        assertEquals("H.265", VideoBadgeFormatter.formatTopBadge(base))

        // After ExoPlayer onTracksChanged provides real TrueHD + E-AC-3 JOC tracks:
        val merged = MediaInfoTrackMerger.mergeLiveTracks(
            base = base,
            liveAudioTracks = listOf(
                TrackInfo(isVideo = false, mime = "audio/true-hd", channels = 8, sampleRate = 48_000),
                TrackInfo(isVideo = false, mime = "audio/eac3-joc", channels = 6, sampleRate = 48_000)
            )
        )
        assertEquals(2, merged.audioTracks.size)
        assertEquals("audio/true-hd", merged.audioTracks[0].mime)
        assertEquals(8, merged.audioTracks[0].channels)
        assertEquals("H.265 · TrueHD", VideoBadgeFormatter.formatTopBadge(merged))

        // Specific promotion: audio/eac3 -> audio/eac3-joc
        val eac3Base = base.copy(audioTracks = listOf(TrackInfo(isVideo = false, mime = "audio/eac3")))
        val promoted = MediaInfoTrackMerger.mergeLiveTracks(
            base = eac3Base,
            liveAudioTracks = listOf(TrackInfo(isVideo = false, mime = "audio/eac3-joc"))
        )
        assertEquals("H.265 · Dolby Atmos", VideoBadgeFormatter.formatTopBadge(promoted))
    }

    // -------------------------------------------------------------------------
    // 2. 360° Panoramic Photo Probe & Sphere Projection Math
    // -------------------------------------------------------------------------

    @Test
    fun panoramaProbe_detectsAttributeAndChildElementGpanoXmpAndFallbacks() {
        // 1) Attribute form (Pixel / Ricoh Theta / DJI / pano_360_4k_compass.jpg)
        val attrXmp = """
            <?xpacket begin=""?>
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description xmlns:GPano="http://ns.google.com/photos/1.0/panorama/"
                  GPano:UsePanoramaViewer="True"
                  GPano:ProjectionType="equirectangular"
                  GPano:FullPanoWidthPixels="4096"
                  GPano:FullPanoHeightPixels="2048"
                  GPano:InitialViewHeadingDegrees="0"
                  GPano:InitialViewPitchDegrees="0"
                  GPano:InitialHorizontalFOVDegrees="75" />
              </rdf:RDF>
            </x:xmpmeta>
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val p1 = PanoramaProbe.parseFromHeaderBytes(attrXmp, width = 4096, height = 2048)
        assertNotNull(p1)
        assertTrue(p1!!.isConfirmed360)
        assertEquals("equirectangular", p1.projectionType)
        assertEquals(0f, p1.initialHeadingDeg, 0.01f)
        assertEquals(75f, p1.initialHorizontalFovDeg, 0.01f)

        // 2) Child-element form (Insta360 / Gear 360 / pano_360_8k_equirect.jpg)
        val elemXmp = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description xmlns:GPano="http://ns.google.com/photos/1.0/panorama/">
                  <GPano:UsePanoramaViewer>True</GPano:UsePanoramaViewer>
                  <GPano:ProjectionType>equirectangular</GPano:ProjectionType>
                  <GPano:FullPanoWidthPixels>8192</GPano:FullPanoWidthPixels>
                  <GPano:FullPanoHeightPixels>4096</GPano:FullPanoHeightPixels>
                  <GPano:InitialViewHeadingDegrees>90</GPano:InitialViewHeadingDegrees>
                  <GPano:InitialViewPitchDegrees>10</GPano:InitialViewPitchDegrees>
                  <GPano:InitialHorizontalFOVDegrees>80</GPano:InitialHorizontalFOVDegrees>
                  <GPano:StitchingSoftware>Insta360 Studio</GPano:StitchingSoftware>
                </rdf:Description>
              </rdf:RDF>
            </x:xmpmeta>
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val p2 = PanoramaProbe.parseFromHeaderBytes(elemXmp, width = 8192, height = 4096)
        assertNotNull(p2)
        assertTrue(p2!!.isConfirmed360)
        assertEquals(90f, p2.initialHeadingDeg, 0.01f)
        assertEquals(10f, p2.initialPitchDeg, 0.01f)
        assertEquals(80f, p2.initialHorizontalFovDeg, 0.01f)
        assertEquals("Insta360 Studio", p2.stitchingSoftware)

        // 3) Camera EXIF fallback
        val p3 = PanoramaProbe.parseFromHeaderBytes(
            ByteArray(64),
            width = 6720,
            height = 3360,
            make = "RICOH",
            model = "RICOH THETA Z1"
        )
        assertNotNull(p3)
        assertTrue(p3!!.isConfirmed360)

        // 4) Untagged 2:1 equirectangular -> manual toggle only (not auto-confirmed)
        val p4 = PanoramaProbe.parseFromHeaderBytes(ByteArray(64), width = 4096, height = 2048)
        assertNotNull(p4)
        assertFalse(p4!!.isConfirmed360)
        assertTrue(p4.isLikelyEquirectangular)
        assertTrue(p4.canEnter360)

        // 5) Regular 4:3 / 16:9 photos -> null
        assertNull(PanoramaProbe.parseFromHeaderBytes(ByteArray(64), width = 4032, height = 3024))
        assertNull(PanoramaProbe.parseFromHeaderBytes(ByteArray(64), width = 3840, height = 2160))
    }

    @Test
    fun panoramaMath_clampsAnglesTextureAndOrientsSphereWithoutMirroring() {
        assertEquals(350f, PanoramaMath.wrapYaw(-10f), 0.001f)
        assertEquals(10f, PanoramaMath.wrapYaw(370f), 0.001f)
        assertEquals(85f, PanoramaMath.clampPitch(120f), 0.001f)
        assertEquals(-85f, PanoramaMath.clampPitch(-95f), 0.001f)
        assertEquals(35f, PanoramaMath.clampFov(10f), 0.001f)
        assertEquals(110f, PanoramaMath.clampFov(160f), 0.001f)

        assertEquals(4096 to 2048, PanoramaMath.clampTextureSize(4096, 2048, 4096))
        assertEquals(4096 to 2048, PanoramaMath.clampTextureSize(8192, 4096, 4096))
        assertEquals(8192 to 4096, PanoramaMath.clampTextureSize(8192, 4096, 8192))

        // Verify exact sphere cardinal directions match equirectangular UV layout:
        // lat=24/48 -> v=0.5 (equator); lon=48/96 -> u=0.5 (North = 0,0,-1); lon=72/96 -> u=0.75 (East = +1,0,0)
        val mesh = PanoramaMath.generateSphereMesh(latBands = 48, lonBands = 96)
        val stride = 97
        fun vertexAt(lat: Int, lon: Int): Triple<Float, Float, Float> {
            val base = (lat * stride + lon) * 3
            return Triple(mesh.vertices[base], mesh.vertices[base + 1], mesh.vertices[base + 2])
        }
        val north = vertexAt(24, 48)
        assertTrue(abs(north.first) < 1e-4f && abs(north.second) < 1e-4f && abs(north.third + 1f) < 1e-4f)
        val east = vertexAt(24, 72)
        assertTrue(abs(east.first - 1f) < 1e-4f && abs(east.second) < 1e-4f && abs(east.third) < 1e-4f)
        val west = vertexAt(24, 24)
        assertTrue(abs(west.first + 1f) < 1e-4f && abs(west.second) < 1e-4f && abs(west.third) < 1e-4f)
        val zenith = vertexAt(0, 48)
        assertTrue(abs(zenith.second - 1f) < 1e-4f)
        val nadir = vertexAt(48, 48)
        assertTrue(abs(nadir.second + 1f) < 1e-4f)
    }

    // -------------------------------------------------------------------------
    // 3. 10-Language Locale Infrastructure
    // -------------------------------------------------------------------------

    @Test
    fun localeHelper_supportsAll10LanguagesAndArabicRtl() {
        assertEquals(10, LocaleHelper.SUPPORTED_TAGS.size)
        assertEquals(
            listOf("zh", "en", "fr", "ru", "es", "ar", "de", "ja", "ko", "pt"),
            LocaleHelper.SUPPORTED_TAGS
        )
        assertEquals("", LocaleHelper.normalizeTag(null))
        assertEquals("", LocaleHelper.normalizeTag(""))
        assertEquals("", LocaleHelper.normalizeTag("xx"))
        assertEquals("zh", LocaleHelper.normalizeTag("zh-CN"))
        assertEquals("en", LocaleHelper.normalizeTag("en_US"))
        assertEquals("ar", LocaleHelper.normalizeTag("ar-EG"))
        assertEquals("pt", LocaleHelper.normalizeTag("pt-BR"))

        assertTrue(LocaleHelper.isRtlTag("ar"))
        assertTrue(LocaleHelper.isRtlTag("ar-SA"))
        assertFalse(LocaleHelper.isRtlTag("zh"))
        assertFalse(LocaleHelper.isRtlTag("en"))
        assertFalse(LocaleHelper.isRtlTag(""))

        assertNull(LocaleHelper.localeForTag(""))
        for (tag in LocaleHelper.SUPPORTED_TAGS) {
            val loc = LocaleHelper.localeForTag(tag)
            assertNotNull("Expected Locale for $tag", loc)
            assertEquals(tag, loc!!.language)
        }
    }

    @Test
    fun fmt_formatsTimelineDatesInActiveLocaleWithoutHardcodedChinese() {
        val date = java.time.LocalDate.of(2026, 12, 2) // Wednesday
        val jaDay = com.agallary.util.Fmt.formatLocalDate(date, java.util.Locale.JAPANESE)
        assertTrue("Expected Japanese weekday 水曜日, got: $jaDay", jaDay.contains("水曜日"))
        assertFalse("Must not leak Chinese 星期 in Japanese: $jaDay", jaDay.contains("星期"))

        val arDay = com.agallary.util.Fmt.formatLocalDate(date, java.util.Locale.forLanguageTag("ar"))
        assertFalse("Must not leak Chinese 年/星期 in Arabic: $arDay", arDay.contains("年") || arDay.contains("星期"))

        val enDay = com.agallary.util.Fmt.formatLocalDate(date, java.util.Locale.ENGLISH)
        assertTrue("Expected English Wednesday, got: $enDay", enDay.contains("Wednesday"))
        assertFalse("Must not leak Chinese in English: $enDay", enDay.contains("年") || enDay.contains("星期"))

        val zhDay = com.agallary.util.Fmt.formatLocalDate(date, java.util.Locale.SIMPLIFIED_CHINESE)
        assertTrue("Expected Chinese date format, got: $zhDay", zhDay.contains("2026年12月2日") && zhDay.contains("星期三"))

        val enMonth = com.agallary.util.Fmt.formatYearMonth(date, java.util.Locale.ENGLISH)
        assertFalse("Month header must not leak Chinese 年/月 in English: $enMonth", enMonth.contains("年") || enMonth.contains("月"))
    }
}
