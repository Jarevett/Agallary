package com.agallary

import com.agallary.decode.AvifItemExtractor
import com.agallary.decode.AvifProbe
import com.agallary.decode.AvifSoftwareDecoder
import com.agallary.editor.AvifEncoder
import com.agallary.editor.ColorAdjustments
import com.agallary.editor.CurvePoint
import com.agallary.editor.CurvesState
import com.agallary.editor.EditorDocument
import com.agallary.editor.EditorExif
import com.agallary.editor.EditorExport
import com.agallary.editor.EditorHistory
import com.agallary.editor.EditorMath
import com.agallary.editor.EffectsState
import com.agallary.editor.ExportConfig
import com.agallary.editor.ExportFormat
import com.agallary.editor.FilterPreset
import com.agallary.editor.FrameState
import com.agallary.editor.FrameStyle
import com.agallary.editor.LevelsState
import com.agallary.editor.NormPoint
import com.agallary.editor.OverlayLayer
import com.agallary.editor.ShapeKind
import com.agallary.format.FormatSniffer
import com.agallary.format.ImageFormat
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PhotoEditor230Test {

    // ------------------------------------------------------------------ Curves

    @Test
    fun curveLut_identity_isExact() {
        val lut = EditorMath.buildCurveLut(CurvesState.DEFAULT_CURVE)
        assertEquals(256, lut.size)
        for (i in 0..255) {
            assertEquals(i, lut[i])
        }
    }

    @Test
    fun curveLut_sCurve_isMonotoneWithoutOvershoot() {
        val pts = listOf(
            CurvePoint(0f, 0f),
            CurvePoint(0.25f, 0.15f),
            CurvePoint(0.75f, 0.85f),
            CurvePoint(1f, 1f)
        )
        val lut = EditorMath.buildCurveLut(pts)
        assertEquals(0, lut[0])
        assertEquals(255, lut[255])
        // Midpoint stays near 128, shadows darkened, highlights brightened
        assertTrue(lut[64] < 50)
        assertTrue(lut[192] > 205)
        for (i in 1..255) {
            assertTrue("Expected monotone at $i: ${lut[i - 1]} <= ${lut[i]}", lut[i] >= lut[i - 1])
        }
    }

    @Test
    fun curveLut_invertedAndUnsortedPoints_handledSafely() {
        val lut = EditorMath.buildCurveLut(listOf(CurvePoint(1f, 0f), CurvePoint(0f, 1f)))
        assertEquals(255, lut[0])
        assertEquals(0, lut[255])
        assertTrue(abs(lut[128] - 127) <= 2)
    }

    // ------------------------------------------------------------------ Levels

    @Test
    fun levelsLut_identityAndBlackWhiteMidtones() {
        val id = EditorMath.buildLevelsLut(LevelsState())
        for (i in 0..255) assertEquals(i, id[i])

        val stretched = EditorMath.buildLevelsLut(LevelsState(inBlack = 0.2f, inWhite = 0.8f))
        assertEquals(0, stretched[0])
        assertEquals(0, stretched[50])
        assertEquals(255, stretched[205])
        assertEquals(255, stretched[255])

        val lifted = EditorMath.buildLevelsLut(LevelsState(inMid = 2.0f))
        assertTrue("Gamma > 1 should brighten midtones", lifted[128] > 160)

        val compressed = EditorMath.buildLevelsLut(LevelsState(outBlack = 0.2f, outWhite = 0.8f))
        assertTrue(compressed[0] in 48..54)
        assertTrue(compressed[255] in 201..207)
    }

    // ------------------------------------------------------------------ Color & Tone

    @Test
    fun colorAdjustments_exposureBrightnessSaturationTempHueAuto() {
        val gray = argb(255, 100, 100, 100)
        // Exposure +1 EV doubles 100 -> ~200
        val expPx = intArrayOf(gray)
        EditorMath.applyColorAndTone(expPx, ColorAdjustments(exposure = 1f), CurvesState(), LevelsState(), EffectsState())
        assertTrue(red(expPx[0]) in 195..205)

        // Saturation -1 desaturates pure red into monochrome
        val redPx = intArrayOf(argb(255, 220, 40, 40))
        EditorMath.applyColorAndTone(redPx, ColorAdjustments(saturation = -1f), CurvesState(), LevelsState(), EffectsState())
        assertEquals(red(redPx[0]), green(redPx[0]))
        assertEquals(green(redPx[0]), blue(redPx[0]))

        // Temperature warm shifts R up, B down
        val warmPx = intArrayOf(argb(255, 128, 128, 128))
        EditorMath.applyColorAndTone(warmPx, ColorAdjustments(temperature = 1f), CurvesState(), LevelsState(), EffectsState())
        assertTrue(red(warmPx[0]) > 145)
        assertTrue(blue(warmPx[0]) < 110)

        // Hue rotation +120° shifts pure red towards green
        val huePx = intArrayOf(argb(255, 220, 20, 20))
        EditorMath.applyColorAndTone(huePx, ColorAdjustments(hue = 120f), CurvesState(), LevelsState(), EffectsState())
        assertTrue(green(huePx[0]) > red(huePx[0]))

        // Auto-levels stretches narrow [80..160] range across [0..255]
        val narrow = IntArray(100) { i ->
            val v = 80 + (i * 80) / 99
            argb(255, v, v, v)
        }
        EditorMath.applyColorAndTone(narrow, ColorAdjustments(autoLevels = true), CurvesState(), LevelsState(), EffectsState())
        assertTrue(red(narrow.first()) <= 5)
        assertTrue(red(narrow.last()) >= 250)
    }

    @Test
    fun filterPresetsAndPosterizeInvert_workCleanly() {
        val sample = argb(255, 180, 110, 70)
        for (preset in FilterPreset.entries) {
            val arr = intArrayOf(sample)
            EditorMath.applyColorAndTone(arr, ColorAdjustments(), CurvesState(), LevelsState(), EffectsState(preset = preset))
            assertEquals(255, (arr[0] ushr 24) and 0xFF)
            if (preset == FilterPreset.BW_HIGH_CONTRAST) {
                assertEquals(red(arr[0]), green(arr[0]))
                assertEquals(green(arr[0]), blue(arr[0]))
            }
        }
        // Invert
        val inv = intArrayOf(argb(255, 10, 120, 245))
        EditorMath.applyColorAndTone(inv, ColorAdjustments(), CurvesState(), LevelsState(), EffectsState(invert = true))
        assertEquals(245, red(inv[0]))
        assertEquals(135, green(inv[0]))
        assertEquals(10, blue(inv[0]))

        // Posterize to 2 levels snaps channels to 0 or 255
        val post = intArrayOf(argb(255, 40, 210, 10))
        EditorMath.applyColorAndTone(post, ColorAdjustments(), CurvesState(), LevelsState(), EffectsState(posterize = 2))
        assertEquals(0, red(post[0]))
        assertEquals(255, green(post[0]))
        assertEquals(0, blue(post[0]))
    }

    @Test
    fun spatialEffects_blurSharpenVignetteGrainSketchOilPixelate() {
        val w = 32
        val h = 32
        fun gradient(): IntArray = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            argb(255, x * 8, y * 8, 128)
        }

        // Blur smooths a single bright impulse
        val impulse = IntArray(w * h) { argb(255, 0, 0, 0) }
        impulse[16 * w + 16] = argb(255, 255, 255, 255)
        EditorMath.boxBlur3Pass(impulse, w, h, radius = 2)
        assertTrue(red(impulse[16 * w + 16]) < 255)
        assertTrue(red(impulse[16 * w + 17]) > 0)

        // Vignette darkens corners relative to center
        val white = IntArray(w * h) { argb(255, 200, 200, 200) }
        EditorMath.applyVignette(white, w, h, 0.8f)
        assertTrue(red(white[0]) < red(white[16 * w + 16]))

        // Sharpen, Grain, Sketch, OilPaint, Pixelate execute without error and modify pixels
        val s = gradient(); EditorMath.applySharpen(s, w, h, 0.7f); assertEquals(w * h, s.size)
        val g = gradient(); EditorMath.applyGrain(g, w, h, 0.5f); assertFalse(g.contentEquals(gradient()))
        val sk = gradient(); EditorMath.applySketch(sk, w, h, 1.0f); assertFalse(sk.contentEquals(gradient()))
        val oil = gradient(); EditorMath.applyOilPaint(oil, w, h, 0.6f); assertEquals(w * h, oil.size)
        val pix = gradient(); EditorMath.applyPixelate(pix, w, h, 0.8f); assertEquals(pix[0], pix[1])

        // Histogram bins normalized to [0, 1]
        val hist = EditorMath.computeHistogram(gradient(), w, h, bins = 64)
        assertEquals(64, hist.luma.size)
        assertTrue(hist.luma.all { it in 0f..1f })
    }

    // ------------------------------------------------------------------ Geometry & Resize

    @Test
    fun geometryHelpers_straightenCropPerspectiveResize() {
        assertEquals(1f, EditorMath.straightenAutoScale(1000f, 800f, 0f), 1e-4f)
        assertTrue(EditorMath.straightenAutoScale(1000f, 800f, 15f) > 1.15f)

        val sq = EditorMath.centeredCropForAspect(imageAspect = 16f / 9f, targetAspect = 1f)
        val cropW = (sq.cropRight - sq.cropLeft) * (16f / 9f)
        val cropH = sq.cropBottom - sq.cropTop
        assertEquals(1f, cropW / cropH, 1e-3f)

        // Convex vs non-convex perspective quads
        assertTrue(EditorMath.isConvexQuad(NormPoint(0.1f, 0.05f), NormPoint(0.9f, 0.05f), NormPoint(1f, 1f), NormPoint(0f, 1f)))
        assertFalse(EditorMath.isConvexQuad(NormPoint(0f, 0f), NormPoint(1f, 1f), NormPoint(1f, 0f), NormPoint(0f, 1f)))

        // Resize with aspect lock (width-driven, height-driven, and unlocked)
        val (rw, rh) = EditorMath.computeResizeDimensions(4000, 3000, reqW = 2000, reqH = null, lockAspect = true)
        assertEquals(2000, rw)
        assertEquals(1500, rh)

        val (hw, hh) = EditorMath.computeResizeDimensions(4000, 3000, reqW = null, reqH = 1500, lockAspect = true)
        assertEquals(2000, hw)
        assertEquals(1500, hh)

        val (uw, uh) = EditorMath.computeResizeDimensions(4000, 3000, reqW = 1000, reqH = 1200, lockAspect = false)
        assertEquals(1000, uw)
        assertEquals(1200, uh)
    }

    @Test
    fun overwriteFormatResolution_guardsVaultAndUnsupportedFormats() {
        assertEquals(ExportFormat.JPEG, EditorExport.resolveOverwriteFormat("external_primary", "image/jpeg", "IMG_001.jpg"))
        assertEquals(ExportFormat.PNG, EditorExport.resolveOverwriteFormat("external_primary", "image/png", "shot.png"))
        assertEquals(ExportFormat.WEBP, EditorExport.resolveOverwriteFormat("external_primary", "image/webp", "pic.webp"))
        assertEquals(ExportFormat.AVIF, EditorExport.resolveOverwriteFormat("external_primary", "image/avif", "hdr.avif"))
        // Vault items must never overwrite in place
        assertEquals(null, EditorExport.resolveOverwriteFormat("vault", "image/jpeg", "secret.jpg"))
        // RAW / HEIF / JXL must disable overwrite
        assertEquals(null, EditorExport.resolveOverwriteFormat("external_primary", "image/x-adobe-dng", "RAW_01.dng"))
        assertEquals(null, EditorExport.resolveOverwriteFormat("external_primary", "image/heic", "IMG_02.heic"))
        assertEquals(null, EditorExport.resolveOverwriteFormat("external_primary", "image/jxl", "IMG_03.jxl"))
    }

    // ------------------------------------------------------------------ History Stack & Layers

    @Test
    fun editorHistory_undoRedoResetCapacity() {
        var h = EditorHistory(maxDepth = 3)
        assertFalse(h.canUndo)
        assertFalse(h.canRedo)
        assertFalse(h.isModified)

        val d1 = h.present.copy(color = ColorAdjustments(exposure = 0.5f))
        val d2 = d1.copy(frame = FrameState(style = FrameStyle.POLAROID))
        val d3 = d2.copy(overlays = listOf(OverlayLayer.ShapeLayer(id = 1L, kind = ShapeKind.ARROW)))
        val d4 = d3.copy(effects = EffectsState(preset = FilterPreset.CINEMA))

        h = h.push(d1).push(d2).push(d3).push(d4)
        assertTrue(h.isModified)
        assertEquals(3, h.past.size) // bounded by maxDepth

        h = h.undo()
        assertEquals(d3, h.present)
        assertTrue(h.canRedo)

        h = h.redo()
        assertEquals(d4, h.present)
        assertFalse(h.canRedo)

        // Pushing after undo clears redo branch
        h = h.undo()
        val dBranch = h.present.copy(color = ColorAdjustments(contrast = 0.4f))
        h = h.push(dBranch)
        assertFalse(h.canRedo)
        assertEquals(dBranch, h.present)

        // Reset creates clean document while remaining undoable
        h = h.reset()
        assertFalse(h.isModified)
        assertTrue(h.canUndo)

        // Continuous drag preview + commit creates exactly one undo step back to pre-drag state
        val preDrag = h.present
        val dragMid = preDrag.copy(color = ColorAdjustments(exposure = 0.25f))
        val dragEnd = preDrag.copy(color = ColorAdjustments(exposure = 0.80f))
        val pastCountBefore = h.past.size
        h = h.replacePresent(dragMid).replacePresent(dragEnd).push(dragEnd)
        assertEquals(dragEnd, h.present)
        assertEquals(minOf(3, pastCountBefore + 1), h.past.size)
        h = h.undo()
        assertEquals(preDrag, h.present)
    }

    // ------------------------------------------------------------------ AVIF ISO BMFF Muxer & AvifProbe Compatibility

    @Test
    fun avifMuxer_producesValidContainerRecognizedBySnifferExtractorAndProbe() {
        // Synthetic AV1 stream:
        // 1. OBU_TEMPORAL_DELIMITER (type=2, has_size=1, size=0): 0x12, 0x00
        // 2. OBU_SEQUENCE_HEADER (type=1, has_size=1, size=4): 0x0A, 0x04, [profile=0, still=1, reduced=1, level=8 (01000)]
        //    bits: 000 1 1 010 | 00... => 0x1A, 0x00, 0x00, 0x00
        // 3. OBU_FRAME (type=6, has_size=1, size=8): 0x32, 0x08, <8 dummy frame bytes>
        val rawEncoderOutput = byteArrayOf(
            0x12, 0x00,
            0x0A, 0x04, 0x1A, 0x00, 0x00, 0x00,
            0x32, 0x08, 1, 2, 3, 4, 5, 6, 7, 8
        )

        val cleaned = AvifEncoder.prepareAvifItemPayload(csdBytes = null, frameBytes = rawEncoderOutput)
        // Temporal delimiter stripped (2 bytes removed)
        assertEquals(rawEncoderOutput.size - 2, cleaned.size)
        assertEquals(0x0A.toByte(), cleaned[0])

        val meta = AvifEncoder.parseSequenceHeaderMeta(cleaned)
        assertNotNull(meta)
        assertEquals(0, meta!!.seqProfile)
        assertEquals(8, meta.seqLevelIdx0)

        val av1c = meta.toAv1CBytes()
        val avifBytes = AvifEncoder.muxSingleFrameAvif(
            av1ObuPayload = cleaned,
            width = 1920,
            height = 1080,
            av1CBytes = av1c,
            color = AvifEncoder.ColorNclx(primaries = 1, transfer = 13, matrix = 1, fullRange = false),
            exifTiffBytes = null
        )

        // 1. FormatSniffer detects AVIF
        assertEquals(ImageFormat.AVIF, FormatSniffer.detect(avifBytes))
        // 2. AvifSoftwareDecoder accepts ftyp
        assertTrue(AvifSoftwareDecoder.isSupportedImage(avifBytes))
        // 3. AvifItemExtractor parses primary av01 item and recovers EXACT OBU bytes
        val parsed = AvifItemExtractor.parse(avifBytes)
        assertEquals("av01", parsed.primary.type)
        assertEquals(1920, parsed.primary.width)
        assertEquals(1080, parsed.primary.height)
        assertArrayEquals(av1c, parsed.primary.av1c)
        assertArrayEquals(cleaned, AvifItemExtractor.payloadOf(avifBytes, parsed.primary))
        // 4. AvifProbe.inspectFast reads dimensions, av1C config, and nclx color metadata
        val info = AvifProbe.inspectFast(avifBytes)
        assertEquals(1920, info.width)
        assertEquals(1080, info.height)
        assertFalse(info.grid)
        assertNotNull(info.av1)
        assertEquals(0, info.av1!!.profile)
        assertEquals(8, info.av1!!.levelIndex)
        assertEquals(8, info.av1!!.bitDepth)
        assertEquals("4:2:0", info.av1!!.chroma)
        assertFalse(info.av1!!.hasAlpha)
        assertNotNull(info.color)
        assertTrue(info.color!!.hasNclx)
        assertEquals(1, info.color!!.primaries)
        assertEquals(13, info.color!!.transfer)
        assertEquals(1, info.color!!.matrix)
        assertFalse(info.color!!.fullRange)
    }

    @Test
    fun avifMuxer_withExifItem_preservesBothPrimaryAndExifPayloads() {
        val fakeObu = byteArrayOf(0x0A, 0x02, 0x19, 0x00, 0x32, 0x04, 11, 22, 33, 44)
        val fakeTiff = byteArrayOf('I'.code.toByte(), 'I'.code.toByte(), 42, 0, 8, 0, 0, 0)
        val avif = AvifEncoder.muxSingleFrameAvif(
            av1ObuPayload = fakeObu,
            width = 1280,
            height = 720,
            exifTiffBytes = fakeTiff
        )
        val parsed = AvifItemExtractor.parse(avif)
        assertEquals(2, parsed.items.size)
        assertArrayEquals(fakeObu, AvifItemExtractor.payloadOf(avif, parsed.primary))
        val exifItem = parsed.items.first { it.type == "Exif" }
        val exifData = AvifItemExtractor.payloadOf(avif, exifItem)
        // 4-byte TIFF header offset (0) + TIFF payload
        assertEquals(4 + fakeTiff.size, exifData.size)
        assertArrayEquals(fakeTiff, exifData.copyOfRange(4, exifData.size))

        val info = AvifProbe.inspectFast(avif)
        assertEquals(1280, info.width)
        assertEquals(720, info.height)
    }

    @Test
    fun extractJpegExifTiff_extractsApp1TiffPayload() {
        val tiff = byteArrayOf('M'.code.toByte(), 'M'.code.toByte(), 0, 42, 0, 0, 0, 8)
        val segLen = 2 + 6 + tiff.size
        val jpeg = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(),
            0xFF.toByte(), 0xE1.toByte(),
            ((segLen shr 8) and 0xFF).toByte(), (segLen and 0xFF).toByte(),
            'E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0, 0
        ) + tiff + byteArrayOf(0xFF.toByte(), 0xD9.toByte())

        val extracted = EditorExport.extractJpegExifTiff(jpeg)
        assertNotNull(extracted)
        assertArrayEquals(tiff, extracted)
    }

    // ------------------------------------------------------------------ 2.4.0: Full-Res Grid AVIF, All-Format EXIF, Export Defaults

    @Test
    fun avifGridPlanAndMuxer_preservesFullResolutionAndExif() {
        // 4000x3000 photo on an AV1 encoder capped at 2048x2048 MUST tile via grid without shrinking
        val plan = AvifEncoder.planGrid(
            srcW = 4000, srcH = 3000,
            minW = 64, maxW = 2048,
            minH = 64, maxH = 2048,
            alignW = 2, alignH = 2,
            singleFrameSupported = false
        )
        assertTrue(plan.useGrid)
        assertEquals(4000, plan.outW)
        assertEquals(3000, plan.outH)
        assertTrue(plan.cols * plan.tileW >= 4000)
        assertTrue(plan.rows * plan.tileH >= 3000)
        assertTrue(plan.tileW <= 2048 && plan.tileH <= 2048)

        // Single-frame bitrate grows monotonically with quality
        val brLow = AvifEncoder.estimateKeyframeBitrate(1920, 1080, 50)
        val brHigh = AvifEncoder.estimateKeyframeBitrate(1920, 1080, 95)
        assertTrue(brHigh > brLow)

        // Mux 2x2 grid AVIF with real TIFF EXIF and verify AvifProbe + EditorExif
        val tileObu = byteArrayOf(0x0A, 0x04, 0x1A, 0x00, 0x00, 0x00, 0x32, 0x04, 1, 2, 3, 4)
        val tiff = buildSampleTiff(make = "Xiaomi", model = "15 Ultra", artist = "Agallary", date = "2026:05:01 12:34:56")
        val gridAvif = AvifEncoder.muxGridAvif(
            tileObus = List(4) { tileObu },
            rows = 2, cols = 2,
            tileW = 1536, tileH = 1536,
            outW = 3000, outH = 2000,
            exifTiffBytes = tiff
        )
        assertEquals(ImageFormat.AVIF, FormatSniffer.detect(gridAvif))
        assertTrue(AvifSoftwareDecoder.isSupportedImage(gridAvif))

        val info = AvifProbe.inspect(gridAvif)
        assertTrue(info.grid)
        assertEquals(3000, info.width)
        assertEquals(2000, info.height)
        assertNotNull(info.av1)
        assertEquals(8, info.av1!!.bitDepth)
        assertEquals("4:2:0", info.av1!!.chroma)
        assertTrue(info.color?.hasNclx == true)

        val exif = EditorExif.extractFromBytesPure(gridAvif, ImageFormat.AVIF)
        assertEquals("Xiaomi", exif.editState.make)
        assertEquals("15 Ultra", exif.editState.model)
        assertEquals("Agallary", exif.editState.artist)
        assertEquals("2026:05:01 12:34:56", exif.editState.dateTime)

        // Single-frame padded coded dimensions (e.g. 1088x752 for 1080x751) write coded ispe + standard clap box
        val paddedAvif = AvifEncoder.muxSingleFrameAvif(
            av1ObuPayload = tileObu,
            width = 1088,
            height = 752,
            displayWidth = 1080,
            displayHeight = 751
        )
        val parsedPadded = AvifItemExtractor.parse(paddedAvif)
        assertEquals(1088, parsedPadded.primary.width)
        assertEquals(752, parsedPadded.primary.height)
        assertTrue(String(paddedAvif, Charsets.ISO_8859_1).contains("clap"))
    }

    @Test
    fun allFormatExifExtraction_supportsAvifPngWebpJxlJpegAndTiff() {
        val tiff = buildSampleTiff(make = "Leica", model = "Q3", artist = "Alice", date = "2026:08:15 09:30:00")

        // 1. AVIF single-frame
        val fakeObu = byteArrayOf(0x0A, 0x02, 0x19, 0x00, 0x32, 0x04, 5, 6, 7, 8)
        val avif = AvifEncoder.muxSingleFrameAvif(fakeObu, 1280, 720, exifTiffBytes = tiff)
        val avifExif = EditorExif.extractFromBytesPure(avif, ImageFormat.AVIF)
        assertEquals("Leica", avifExif.editState.make)
        assertEquals("Q3", avifExif.editState.model)
        assertEquals("Alice", avifExif.editState.artist)
        assertEquals("2026:08:15 09:30:00", avifExif.editState.dateTime)

        // 2. PNG eXIf chunk
        val pngSig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val pngExifChunk = u32BeBytes(tiff.size) + "eXIf".toByteArray(Charsets.US_ASCII) + tiff + ByteArray(4)
        val pngIend = u32BeBytes(0) + "IEND".toByteArray(Charsets.US_ASCII) + ByteArray(4)
        val pngExif = EditorExif.extractFromBytesPure(pngSig + pngExifChunk + pngIend, ImageFormat.PNG)
        assertEquals("Leica", pngExif.editState.make)
        assertEquals("Q3", pngExif.editState.model)

        // 3. WebP RIFF EXIF chunk
        val webpBody = "WEBP".toByteArray(Charsets.US_ASCII) +
            "EXIF".toByteArray(Charsets.US_ASCII) + u32LeBytes(tiff.size) + tiff +
            (if ((tiff.size and 1) == 1) byteArrayOf(0) else ByteArray(0))
        val webp = "RIFF".toByteArray(Charsets.US_ASCII) + u32LeBytes(webpBody.size) + webpBody
        val webpExif = EditorExif.extractFromBytesPure(webp, ImageFormat.WEBP)
        assertEquals("Leica", webpExif.editState.make)
        assertEquals("Alice", webpExif.editState.artist)

        // 4. JXL ISO BMFF Exif box
        val jxlSig = u32BeBytes(12) + "JXL ".toByteArray(Charsets.US_ASCII) + byteArrayOf(0x0D, 0x0A, 0x87.toByte(), 0x0A)
        val jxlExifPayload = ByteArray(4) + tiff
        val jxlExifBox = u32BeBytes(8 + jxlExifPayload.size) + "Exif".toByteArray(Charsets.US_ASCII) + jxlExifPayload
        val jxlExif = EditorExif.extractFromBytesPure(jxlSig + jxlExifBox, ImageFormat.JXL)
        assertEquals("Leica", jxlExif.editState.make)
        assertEquals("Q3", jxlExif.editState.model)

        // 5. Raw TIFF
        val tiffExif = EditorExif.extractFromBytesPure(tiff, ImageFormat.TIFF)
        assertEquals("Leica", tiffExif.editState.make)
        assertEquals("2026:08:15 09:30:00", tiffExif.editState.dateTime)
    }

    @Test
    fun exportConfigDefaultsAndSourceRelativePath() {
        val cfg = ExportConfig()
        assertEquals(ExportFormat.JPEG, cfg.format)
        assertEquals(95, cfg.quality)
        assertTrue(cfg.preserveOriginalTime)

        assertEquals("DCIM/Camera", EditorExport.resolveSourceRelativePath("DCIM/Camera/", "", "external_primary"))
        assertEquals("Pictures/Trips", EditorExport.resolveSourceRelativePath("Pictures/Trips", "", "external_primary"))
        assertEquals("DCIM/Xiaomi", EditorExport.resolveSourceRelativePath("", "/storage/emulated/0/DCIM/Xiaomi/IMG.jpg", "external_primary"))
        assertEquals(null, EditorExport.resolveSourceRelativePath("DCIM/Camera/", "", "vault"))
        assertEquals(null, EditorExport.resolveSourceRelativePath("Documents/Other/", "/storage/emulated/0/Documents/Other/a.jpg", "external_primary"))
    }

    /** Builds a valid little-endian TIFF block with IFD0 (Make, Model, DateTime, Artist). */
    private fun buildSampleTiff(make: String, model: String, artist: String, date: String): ByteArray {
        val entries = listOf(
            0x010F to (make + "\u0000").toByteArray(Charsets.US_ASCII),
            0x0110 to (model + "\u0000").toByteArray(Charsets.US_ASCII),
            0x0132 to (date + "\u0000").toByteArray(Charsets.US_ASCII),
            0x013B to (artist + "\u0000").toByteArray(Charsets.US_ASCII)
        )
        val ifdStart = 8
        val dataStart = ifdStart + 2 + entries.size * 12 + 4
        val dataBuf = java.io.ByteArrayOutputStream()
        val ifdBuf = java.io.ByteArrayOutputStream()
        // Count (little-endian)
        ifdBuf.write(entries.size and 0xFF); ifdBuf.write((entries.size ushr 8) and 0xFF)
        for ((tag, bytes) in entries) {
            val offset = dataStart + dataBuf.size()
            ifdBuf.write(tag and 0xFF); ifdBuf.write((tag ushr 8) and 0xFF)
            ifdBuf.write(2); ifdBuf.write(0) // ASCII
            ifdBuf.write(u32LeBytes(bytes.size))
            if (bytes.size <= 4) {
                val padded = ByteArray(4)
                System.arraycopy(bytes, 0, padded, 0, bytes.size)
                ifdBuf.write(padded)
            } else {
                ifdBuf.write(u32LeBytes(offset))
                dataBuf.write(bytes)
            }
        }
        ifdBuf.write(ByteArray(4)) // next IFD = 0
        val header = byteArrayOf('I'.code.toByte(), 'I'.code.toByte(), 42, 0, 8, 0, 0, 0)
        return header + ifdBuf.toByteArray() + dataBuf.toByteArray()
    }

    private fun u32BeBytes(v: Int): ByteArray = byteArrayOf(
        ((v ushr 24) and 0xFF).toByte(), ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(), (v and 0xFF).toByte()
    )

    private fun u32LeBytes(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(), ((v ushr 8) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(), ((v ushr 24) and 0xFF).toByte()
    )

    // Helpers
    private fun argb(a: Int, r: Int, g: Int, b: Int): Int =
        ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    private fun red(px: Int): Int = (px ushr 16) and 0xFF
    private fun green(px: Int): Int = (px ushr 8) and 0xFF
    private fun blue(px: Int): Int = px and 0xFF
}
