package com.agallary.editor

import android.content.Context
import androidx.exifinterface.media.ExifInterface
import com.agallary.data.MediaItem
import com.agallary.decode.JxrProbe
import com.agallary.format.FormatSniffer
import com.agallary.format.ImageFormat
import com.agallary.meta.IsoBmffExif
import com.agallary.meta.RawExifParser
import com.agallary.util.AppLog
import com.agallary.util.UriIo
import java.io.ByteArrayInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Full-format EXIF reader & tag normalizer for Agallary Photo Editor.
 *
 * Covers every image format Agallary can open:
 * - **JPEG**: `ExifInterface` + APP1 `Exif\0\0` TIFF fallback
 * - **AVIF / HEIC / HEIF**: ISO BMFF `meta/iinf("Exif") + iloc` (supporting `construction_method = 0`
 *   file offset, `construction_method = 1` `idat` inline, multi-extent, `meta` after `mdat`, and `infe` v2/v3)
 * - **JXL**: ISO BMFF `JXL ` container `Exif` box (skipping 4-byte TIFF offset header)
 * - **PNG**: standard `eXIf` chunk (raw TIFF)
 * - **WebP**: RIFF `EXIF` chunk (raw TIFF or `Exif\0\0` prefixed)
 * - **RAW & TIFF**: `RawExifParser` (DNG / CR2 / CR3 / NEF / ARW / PEF / ORF / RW2 / RAF / TIFF)
 * - **JXR**: `JxrProbe` (WMP IFD EXIF fields)
 */
object EditorExif {

    data class ExtractedExif(
        val editState: ExifEditState = ExifEditState(),
        /** Canonical ExifInterface tag -> raw string value map for full writeback across formats. */
        val rawTags: Map<String, String> = emptyMap(),
        val latitude: Double? = null,
        val longitude: Double? = null,
        /** Raw TIFF bytes extracted directly from source container (when available). */
        val sourceTiffBytes: ByteArray? = null
    ) {
        val hasAnyExif: Boolean
            get() = rawTags.isNotEmpty() ||
                editState.make.isNotBlank() ||
                editState.model.isNotBlank() ||
                editState.dateTime.isNotBlank() ||
                editState.artist.isNotBlank() ||
                editState.description.isNotBlank() ||
                latitude != null
    }

    /** Multi-channel EXIF extraction using Android `ExifInterface` + container/TIFF/RAW/JXR parsers. */
    fun extract(
        context: Context,
        item: MediaItem,
        bytes: ByteArray,
        knownFormat: ImageFormat? = null
    ): ExtractedExif {
        val format = knownFormat?.takeIf { it != ImageFormat.UNKNOWN } ?: FormatSniffer.detect(bytes)
        val mergedTags = LinkedHashMap<String, String>()
        var lat: Double? = null
        var lon: Double? = null

        fun putIfMissing(tag: String, value: String?) {
            val v = value?.trim()
            if (!v.isNullOrEmpty() && !mergedTags.containsKey(tag)) {
                mergedTags[tag] = v
            }
        }

        // 1. Android ExifInterface (prefer seekable FileDescriptor, fallback to ByteArrayInputStream)
        val sysExif = runCatching {
            val pfd = RawExifParser.openReadPfd(context, item.uri)
            if (pfd != null) {
                pfd.use { ExifInterface(it.fileDescriptor) }
            } else if (bytes.isNotEmpty()) {
                ExifInterface(ByteArrayInputStream(bytes))
            } else {
                UriIo.openForRead(context, item.uri)?.use { ExifInterface(it) }
            }
        }.getOrNull()

        if (sysExif != null) {
            for (tag in PRESERVED_EXIF_TAGS) {
                putIfMissing(tag, sysExif.getAttribute(tag))
            }
            val ll = runCatching { sysExif.latLong }.getOrNull()
            if (ll != null && ll.size >= 2 && (ll[0] != 0.0 || ll[1] != 0.0)) {
                lat = ll[0]
                lon = ll[1]
            }
        }

        // 2. Pure-Kotlin format-specific EXIF TIFF extraction (AVIF / HEIC / JXL / PNG / WebP / JPEG)
        val pureResult = extractFromBytesPure(bytes, format)
        for ((k, v) in pureResult.rawTags) {
            putIfMissing(k, v)
        }
        if (lat == null && pureResult.latitude != null) lat = pureResult.latitude
        if (lon == null && pureResult.longitude != null) lon = pureResult.longitude

        // 3. RAW / TIFF streaming parser for CR3 / RAF / ORF / RW2 / NEF / ARW / DNG
        if (format == ImageFormat.RAW || format == ImageFormat.TIFF) {
            val rawData = RawExifParser.parse(bytes) ?: RawExifParser.parse(context, item.uri)
            if (rawData != null) {
                putIfMissing(ExifInterface.TAG_MAKE, rawData.make)
                putIfMissing(ExifInterface.TAG_MODEL, rawData.model)
                putIfMissing(ExifInterface.TAG_SOFTWARE, rawData.software)
                putIfMissing(ExifInterface.TAG_DATETIME_ORIGINAL, rawData.dateTimeOriginal)
                putIfMissing(ExifInterface.TAG_DATETIME, rawData.dateTime)
                putIfMissing(ExifInterface.TAG_LENS_MODEL, rawData.lensModel)
                putIfMissing(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, rawData.iso)
                putIfMissing(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, rawData.focalLength35)
                if (lat == null && rawData.latitude != null) lat = rawData.latitude
                if (lon == null && rawData.longitude != null) lon = rawData.longitude
            }
        }

        val editState = buildEditState(mergedTags)
        AppLog.d(
            "[EditorExif] fmt=${format.label} tags=${mergedTags.size} make=${editState.make} " +
                "model=${editState.model} date=${editState.dateTime} gps=${lat != null}"
        )
        return ExtractedExif(
            editState = editState,
            rawTags = mergedTags,
            latitude = lat,
            longitude = lon,
            sourceTiffBytes = pureResult.sourceTiffBytes
        )
    }

    /** Pure-JVM all-format EXIF extractor (100% unit-testable without Android Context). */
    fun extractFromBytesPure(bytes: ByteArray, knownFormat: ImageFormat? = null): ExtractedExif {
        if (bytes.size < 12) return ExtractedExif()
        val format = knownFormat?.takeIf { it != ImageFormat.UNKNOWN } ?: FormatSniffer.detect(bytes)

        val tiffBlock: ByteArray? = when (format) {
            ImageFormat.AVIF, ImageFormat.HEIF ->
                extractIsoBmffExifTiff(bytes) ?: IsoBmffExif.findExifPayload(bytes)
            ImageFormat.JPEG -> EditorExport.extractJpegExifTiff(bytes)
            ImageFormat.PNG -> extractPngExifTiff(bytes)
            ImageFormat.WEBP -> extractWebpExifTiff(bytes)
            ImageFormat.JXL -> extractJxlExifTiff(bytes)
            ImageFormat.TIFF, ImageFormat.RAW ->
                if (isTiffMagic(bytes, 0)) bytes else null
            else -> extractIsoBmffExifTiff(bytes)
        }

        val tags = LinkedHashMap<String, String>()
        var lat: Double? = null
        var lon: Double? = null

        if (tiffBlock != null && tiffBlock.size >= 8) {
            val parsed = parseFullTiffTags(tiffBlock)
            tags.putAll(parsed.tags)
            lat = parsed.latitude
            lon = parsed.longitude
        }

        if (format == ImageFormat.JXR) {
            JxrProbe.parse(bytes)?.let { jxr ->
                jxr.make?.takeIf { it.isNotBlank() }?.let { tags.putIfAbsent(ExifInterface.TAG_MAKE, it) }
                jxr.model?.takeIf { it.isNotBlank() }?.let { tags.putIfAbsent(ExifInterface.TAG_MODEL, it) }
                jxr.software?.takeIf { it.isNotBlank() }?.let { tags.putIfAbsent(ExifInterface.TAG_SOFTWARE, it) }
                jxr.dateTimeOriginal?.takeIf { it.isNotBlank() }?.let { tags.putIfAbsent(ExifInterface.TAG_DATETIME_ORIGINAL, it) }
                jxr.dateTime?.takeIf { it.isNotBlank() }?.let { tags.putIfAbsent(ExifInterface.TAG_DATETIME, it) }
            }
        }

        if ((format == ImageFormat.RAW || format == ImageFormat.TIFF) && tags.isEmpty()) {
            RawExifParser.parse(bytes)?.let { raw ->
                raw.make?.takeIf { it.isNotBlank() }?.let { tags.putIfAbsent(ExifInterface.TAG_MAKE, it) }
                raw.model?.takeIf { it.isNotBlank() }?.let { tags.putIfAbsent(ExifInterface.TAG_MODEL, it) }
                raw.software?.takeIf { it.isNotBlank() }?.let { tags.putIfAbsent(ExifInterface.TAG_SOFTWARE, it) }
                raw.dateTimeOriginal?.takeIf { it.isNotBlank() }?.let { tags.putIfAbsent(ExifInterface.TAG_DATETIME_ORIGINAL, it) }
                raw.dateTime?.takeIf { it.isNotBlank() }?.let { tags.putIfAbsent(ExifInterface.TAG_DATETIME, it) }
                raw.lensModel?.takeIf { it.isNotBlank() }?.let { tags.putIfAbsent(ExifInterface.TAG_LENS_MODEL, it) }
                raw.iso?.takeIf { it.isNotBlank() }?.let { tags.putIfAbsent(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, it) }
                if (lat == null) lat = raw.latitude
                if (lon == null) lon = raw.longitude
            }
        }

        return ExtractedExif(
            editState = buildEditState(tags),
            rawTags = tags,
            latitude = lat,
            longitude = lon,
            sourceTiffBytes = tiffBlock?.takeIf { it !== bytes }
        )
    }

    private fun buildEditState(tags: Map<String, String>): ExifEditState {
        val date = tags[ExifInterface.TAG_DATETIME_ORIGINAL]
            ?: tags[ExifInterface.TAG_DATETIME_DIGITIZED]
            ?: tags[ExifInterface.TAG_DATETIME]
            ?: ""
        val shooting = buildList {
            tags[ExifInterface.TAG_FOCAL_LENGTH]?.let { formatFocalCompact(it)?.let { f -> add(f) } }
            tags[ExifInterface.TAG_F_NUMBER]?.let { formatApertureCompact(it)?.let { a -> add(a) } }
            tags[ExifInterface.TAG_EXPOSURE_TIME]?.let { formatShutterCompact(it)?.let { s -> add(s) } }
            (tags[ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY] ?: tags[ExifInterface.TAG_ISO_SPEED])
                ?.takeIf { it.isNotBlank() }?.let { add("ISO $it") }
            tags[ExifInterface.TAG_LENS_MODEL]?.takeIf { it.isNotBlank() }?.let { add(it) }
        }.joinToString(" · ")

        return ExifEditState(
            mode = ExifMode.KEEP,
            dateTime = date,
            make = tags[ExifInterface.TAG_MAKE].orEmpty(),
            model = tags[ExifInterface.TAG_MODEL].orEmpty(),
            artist = tags[ExifInterface.TAG_ARTIST].orEmpty(),
            description = tags[ExifInterface.TAG_IMAGE_DESCRIPTION].orEmpty(),
            stripGps = false,
            shootingSummary = shooting
        )
    }

    /** Formats epoch milliseconds as standard EXIF DateTime (`yyyy:MM:dd HH:mm:ss`). */
    fun formatExifDateTime(epochMs: Long): String =
        SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date(epochMs))

    // ------------------------------------------------------------------ Container EXIF Extractors

    /**
     * Enhanced ISO BMFF (`AVIF` / `HEIC` / `HEIF`) EXIF extractor:
     * Handles `meta` anywhere at top level (including after `mdat`), `infe` v2 & v3, `iloc` v0/v1/v2,
     * `construction_method = 0` (file offset) AND `construction_method = 1` (`idat` inline),
     * multi-extent concatenation, and both 4-byte `exif_tiff_header_offset` and `Exif\0\0` prefixes.
     */
    internal fun extractIsoBmffExifTiff(bytes: ByteArray): ByteArray? {
        if (bytes.size < 16) return null
        val topBoxes = scanBoxes(bytes, 0, bytes.size)
        val meta = topBoxes.firstOrNull { it.type == "meta" } ?: return null
        if (meta.payload + 4 > meta.end) return null
        val kids = scanBoxes(bytes, meta.payload + 4, meta.end)

        val exifItemId = findExifItemId(bytes, kids) ?: return null
        val idatBox = kids.firstOrNull { it.type == "idat" }
        val payload = readIlocItem(bytes, kids, exifItemId, idatBox?.payload ?: -1) ?: return null
        return trimToTiffMagic(payload)
    }

    /** PNG `eXIf` chunk extractor (raw TIFF bytes). */
    internal fun extractPngExifTiff(bytes: ByteArray): ByteArray? {
        if (bytes.size < 24) return null
        if ((bytes[0].toInt() and 0xFF) != 0x89 || bytes[1] != 0x50.toByte() ||
            bytes[2] != 0x4E.toByte() || bytes[3] != 0x47.toByte()
        ) return null
        var p = 8
        while (p + 12 <= bytes.size) {
            val len = u32Be(bytes, p).toInt()
            val type = ascii(bytes, p + 4, 4)
            if (len < 0 || p.toLong() + 12L + len.toLong() > bytes.size.toLong()) break
            if (type == "eXIf" && len >= 8) {
                return trimToTiffMagic(bytes.copyOfRange(p + 8, p + 8 + len))
            }
            if (type == "IEND") break
            p += 12 + len
        }
        return null
    }

    /** WebP RIFF `EXIF` chunk extractor. */
    internal fun extractWebpExifTiff(bytes: ByteArray): ByteArray? {
        if (bytes.size < 20 || ascii(bytes, 0, 4) != "RIFF" || ascii(bytes, 8, 4) != "WEBP") return null
        var p = 12
        while (p + 8 <= bytes.size) {
            val type = ascii(bytes, p, 4)
            val len = u32Le(bytes, p + 4)
            val dataStart = p + 8
            if (len < 0L || dataStart + len > bytes.size.toLong()) break
            if (type == "EXIF" && len >= 8L) {
                return trimToTiffMagic(bytes.copyOfRange(dataStart, (dataStart + len).toInt()))
            }
            val padded = len + (len and 1L)
            p = (dataStart + padded).toInt()
        }
        return null
    }

    /** JXL ISO BMFF container (`JXL `) top-level `Exif` box extractor. */
    internal fun extractJxlExifTiff(bytes: ByteArray): ByteArray? {
        if (bytes.size < 16) return null
        // JXL container signature box: 00 00 00 0C 'J' 'X' 'L' ' ' 0D 0A 87 0A
        if (ascii(bytes, 4, 4) != "JXL ") return null
        val boxes = scanBoxes(bytes, 0, bytes.size)
        val exifBox = boxes.firstOrNull { it.type == "Exif" } ?: return null
        if (exifBox.end - exifBox.payload < 8) return null
        return trimToTiffMagic(bytes.copyOfRange(exifBox.payload, exifBox.end))
    }

    private data class BmffBox(val type: String, val payload: Int, val end: Int)

    private fun scanBoxes(bytes: ByteArray, from: Int, to: Int): List<BmffBox> {
        val out = ArrayList<BmffBox>(12)
        var p = from
        while (p + 8 <= to) {
            var size = u32Be(bytes, p)
            val type = ascii(bytes, p + 4, 4)
            var hdr = 8
            if (size == 1L) {
                if (p + 16 > to) break
                size = u64Be(bytes, p + 8)
                hdr = 16
            } else if (size == 0L) {
                size = (to - p).toLong()
            }
            if (size < hdr.toLong() || p.toLong() + size > to.toLong()) break
            val end = (p.toLong() + size).toInt()
            out.add(BmffBox(type, p + hdr, end))
            p = end
        }
        return out
    }

    private fun findExifItemId(bytes: ByteArray, kids: List<BmffBox>): Int? {
        val iinf = kids.firstOrNull { it.type == "iinf" } ?: return null
        if (iinf.payload + 6 > iinf.end) return null
        val ver = bytes[iinf.payload].toInt() and 0xFF
        val start = iinf.payload + if (ver == 0) 6 else 8
        for (infe in scanBoxes(bytes, start, iinf.end)) {
            if (infe.type != "infe" || infe.payload + 12 > infe.end) continue
            val iv = bytes[infe.payload].toInt() and 0xFF
            if (iv == 2 && infe.payload + 12 <= infe.end) {
                val id = u16Be(bytes, infe.payload + 4)
                val itemType = ascii(bytes, infe.payload + 8, 4)
                if (itemType == "Exif") return id
            } else if (iv >= 3 && infe.payload + 14 <= infe.end) {
                val id = u32Be(bytes, infe.payload + 4).toInt()
                val itemType = ascii(bytes, infe.payload + 10, 4)
                if (itemType == "Exif") return id
            }
        }
        return null
    }

    private fun readIlocItem(bytes: ByteArray, kids: List<BmffBox>, targetId: Int, idatPayload: Int): ByteArray? {
        val iloc = kids.firstOrNull { it.type == "iloc" } ?: return null
        if (iloc.payload + 8 > iloc.end) return null
        val ver = bytes[iloc.payload].toInt() and 0xFF
        val s1 = bytes[iloc.payload + 4].toInt() and 0xFF
        val s2 = bytes[iloc.payload + 5].toInt() and 0xFF
        val offSize = (s1 ushr 4) and 0x0F
        val lenSize = s1 and 0x0F
        val baseSize = (s2 ushr 4) and 0x0F
        val idxSize = if (ver >= 1) s2 and 0x0F else 0
        var p = iloc.payload + 6
        val count = if (ver < 2) {
            u16Be(bytes, p).also { p += 2 }
        } else {
            u32Be(bytes, p).coerceAtMost(4096L).toInt().also { p += 4 }
        }
        for (i in 0 until count) {
            if (p + 2 > iloc.end) break
            val id = if (ver < 2) u16Be(bytes, p).also { p += 2 } else u32Be(bytes, p).toInt().also { p += 4 }
            var method = 0
            if (ver >= 1) {
                method = u16Be(bytes, p) and 0x0F
                p += 2
            }
            p += 2 // data_reference_index
            val baseOff = readNBe(bytes, p, baseSize).also { p += baseSize }
            val extCount = u16Be(bytes, p).also { p += 2 }
            val extents = if (id == targetId) ArrayList<Pair<Int, Int>>(extCount) else null
            for (e in 0 until extCount) {
                if (p >= iloc.end) break
                if (ver >= 1 && idxSize > 0) p += idxSize
                val off = readNBe(bytes, p, offSize).also { p += offSize }
                val len = readNBe(bytes, p, lenSize).also { p += lenSize }
                if (extents != null) {
                    val absOff = when (method) {
                        0 -> baseOff + off
                        1 -> if (idatPayload >= 0) idatPayload.toLong() + baseOff + off else -1L
                        else -> -1L
                    }
                    if (absOff >= 0 && len > 0 && absOff + len <= bytes.size.toLong()) {
                        extents.add(absOff.toInt() to len.toInt())
                    }
                }
            }
            if (extents != null) {
                if (extents.isEmpty()) return null
                if (extents.size == 1) {
                    val (o, l) = extents[0]
                    return bytes.copyOfRange(o, o + l)
                }
                val total = extents.sumOf { it.second }
                val out = ByteArray(total)
                var dst = 0
                for ((o, l) in extents) {
                    System.arraycopy(bytes, o, out, dst, l)
                    dst += l
                }
                return out
            }
        }
        return null
    }

    private fun trimToTiffMagic(payload: ByteArray): ByteArray? {
        if (payload.size < 8) return null
        // Check ISO BMFF 4-byte exif_tiff_header_offset first
        val declaredOff = u32Be(payload, 0).toInt()
        if (declaredOff in 0..(payload.size - 12)) {
            val candidate = 4 + declaredOff
            if (isTiffMagic(payload, candidate)) {
                return payload.copyOfRange(candidate, payload.size)
            }
        }
        val scanLimit = minOf(64, payload.size - 8)
        for (i in 0..scanLimit) {
            if (isTiffMagic(payload, i)) {
                return payload.copyOfRange(i, payload.size)
            }
        }
        return null
    }

    private fun isTiffMagic(b: ByteArray, off: Int): Boolean {
        if (off < 0 || off + 4 > b.size) return false
        val b0 = b[off].toInt() and 0xFF
        val b1 = b[off + 1].toInt() and 0xFF
        val b2 = b[off + 2].toInt() and 0xFF
        val b3 = b[off + 3].toInt() and 0xFF
        return (b0 == 0x49 && b1 == 0x49 && b2 == 0x2A && b3 == 0x00) ||
            (b0 == 0x4D && b1 == 0x4D && b2 == 0x00 && b3 == 0x2A)
    }

    // ------------------------------------------------------------------ Complete Pure-Kotlin TIFF Tag Parser

    private data class ParsedTiff(
        val tags: Map<String, String>,
        val latitude: Double?,
        val longitude: Double?
    )

    private fun parseFullTiffTags(t: ByteArray): ParsedTiff {
        if (t.size < 8) return ParsedTiff(emptyMap(), null, null)
        val little = when {
            (t[0].toInt() and 0xFF) == 0x49 && (t[1].toInt() and 0xFF) == 0x49 -> true
            (t[0].toInt() and 0xFF) == 0x4D && (t[1].toInt() and 0xFF) == 0x4D -> false
            else -> return ParsedTiff(emptyMap(), null, null)
        }
        val r = TiffStream(t, little)
        val ifd0 = r.u32(4)
        if (ifd0 < 8L || ifd0 >= t.size.toLong()) return ParsedTiff(emptyMap(), null, null)

        val tags = LinkedHashMap<String, String>()
        var exifIfd = 0L
        var gpsIfd = 0L

        r.forEachEntry(ifd0) { tag, type, count, valOff ->
            when (tag) {
                0x010E -> r.ascii(type, count, valOff)?.let { tags[ExifInterface.TAG_IMAGE_DESCRIPTION] = it }
                0x010F -> r.ascii(type, count, valOff)?.let { tags[ExifInterface.TAG_MAKE] = it }
                0x0110 -> r.ascii(type, count, valOff)?.let { tags[ExifInterface.TAG_MODEL] = it }
                0x0131 -> r.ascii(type, count, valOff)?.let { tags[ExifInterface.TAG_SOFTWARE] = it }
                0x0132 -> r.ascii(type, count, valOff)?.let { tags[ExifInterface.TAG_DATETIME] = it }
                0x013B -> r.ascii(type, count, valOff)?.let { tags[ExifInterface.TAG_ARTIST] = it }
                0x8298 -> r.ascii(type, count, valOff)?.let { tags[ExifInterface.TAG_COPYRIGHT] = it }
                0x8769 -> exifIfd = r.uintValue(type, valOff)
                0x8825 -> gpsIfd = r.uintValue(type, valOff)
            }
        }

        if (exifIfd in 8L until t.size.toLong()) {
            r.forEachEntry(exifIfd) { tag, type, count, valOff ->
                when (tag) {
                    0x829A -> r.rationalDecimal(type, valOff)?.let { tags[ExifInterface.TAG_EXPOSURE_TIME] = it }
                    0x829D -> r.rationalDecimal(type, valOff)?.let { tags[ExifInterface.TAG_F_NUMBER] = it }
                    0x8827 -> r.uintValue(type, valOff).takeIf { it > 0 }?.let {
                        tags[ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY] = it.toString()
                    }
                    0x9003 -> r.ascii(type, count, valOff)?.let { tags[ExifInterface.TAG_DATETIME_ORIGINAL] = it }
                    0x9004 -> r.ascii(type, count, valOff)?.let { tags[ExifInterface.TAG_DATETIME_DIGITIZED] = it }
                    0x9209 -> tags[ExifInterface.TAG_FLASH] = r.uintValue(type, valOff).toString()
                    0x920A -> r.rationalRaw(type, valOff)?.let { tags[ExifInterface.TAG_FOCAL_LENGTH] = it }
                    0xA403 -> tags[ExifInterface.TAG_WHITE_BALANCE] = r.uintValue(type, valOff).toString()
                    0xA405 -> r.uintValue(type, valOff).takeIf { it > 0 }?.let {
                        tags[ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM] = it.toString()
                    }
                    0xA433 -> r.ascii(type, count, valOff)?.let { tags[ExifInterface.TAG_LENS_MAKE] = it }
                    0xA434 -> r.ascii(type, count, valOff)?.let { tags[ExifInterface.TAG_LENS_MODEL] = it }
                }
            }
        }

        var lat: Double? = null
        var lon: Double? = null
        if (gpsIfd in 8L until t.size.toLong()) {
            var latRef: String? = null
            var lonRef: String? = null
            var latArr: DoubleArray? = null
            var lonArr: DoubleArray? = null
            r.forEachEntry(gpsIfd) { tag, type, count, valOff ->
                when (tag) {
                    1 -> latRef = r.ascii(type, count, valOff)
                    2 -> latArr = r.rationalTriple(type, count, valOff)
                    3 -> lonRef = r.ascii(type, count, valOff)
                    4 -> lonArr = r.rationalTriple(type, count, valOff)
                }
            }
            lat = latArr?.let { dms ->
                val v = dms[0] + dms[1] / 60.0 + dms[2] / 3600.0
                if (latRef.equals("S", true)) -v else v
            }
            lon = lonArr?.let { dms ->
                val v = dms[0] + dms[1] / 60.0 + dms[2] / 3600.0
                if (lonRef.equals("W", true)) -v else v
            }
        }

        return ParsedTiff(tags, lat, lon)
    }

    private class TiffStream(private val b: ByteArray, private val little: Boolean) {
        fun u16(off: Long): Int {
            val o = off.toInt()
            if (o < 0 || o + 2 > b.size) return 0
            return if (little) (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
            else ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
        }

        fun u32(off: Long): Long {
            val o = off.toInt()
            if (o < 0 || o + 4 > b.size) return 0L
            var v = 0L
            if (little) {
                for (i in 3 downTo 0) v = (v shl 8) or (b[o + i].toLong() and 0xFF)
            } else {
                for (i in 0 until 4) v = (v shl 8) or (b[o + i].toLong() and 0xFF)
            }
            return v
        }

        private fun typeSize(type: Int): Int = when (type) {
            1, 2, 6, 7 -> 1
            3, 8 -> 2
            4, 9, 11 -> 4
            5, 10, 12 -> 8
            else -> 0
        }

        fun forEachEntry(ifdOffset: Long, action: (tag: Int, type: Int, count: Long, valOff: Long) -> Unit) {
            val count = u16(ifdOffset)
            if (count <= 0 || count > 512) return
            var entry = ifdOffset + 2
            for (i in 0 until count) {
                if (entry + 12 > b.size) return
                val tag = u16(entry)
                val type = u16(entry + 2)
                val n = u32(entry + 4)
                val totalBytes = typeSize(type).toLong() * n
                val valOff = if (totalBytes <= 4L) entry + 8 else {
                    val p = u32(entry + 8)
                    if (p in 8L until b.size.toLong()) p else entry + 8
                }
                action(tag, type, n, valOff)
                entry += 12
            }
        }

        fun ascii(type: Int, count: Long, off: Long): String? {
            if (type != 2 && type != 7) return null
            val len = count.toInt().coerceIn(0, 512)
            val s = off.toInt()
            if (len <= 0 || s < 0 || s + len > b.size) return null
            var end = s
            while (end < s + len && b[end].toInt() != 0) end++
            return String(b, s, end - s, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
        }

        fun uintValue(type: Int, off: Long): Long = when (type) {
            3 -> u16(off).toLong()
            4 -> u32(off)
            else -> 0L
        }

        fun rationalRaw(type: Int, off: Long): String? {
            if (type != 5 && type != 10) return null
            val num = u32(off)
            val den = u32(off + 4)
            if (den == 0L) return null
            return "$num/$den"
        }

        fun rationalDecimal(type: Int, off: Long): String? {
            if (type != 5 && type != 10) return null
            val num = u32(off)
            val den = u32(off + 4)
            if (den == 0L) return null
            return (num.toDouble() / den.toDouble()).toString()
        }

        fun rationalTriple(type: Int, count: Long, off: Long): DoubleArray? {
            if (type != 5 || count < 3) return null
            return DoubleArray(3) { i ->
                val num = u32(off + i * 8)
                val den = u32(off + i * 8 + 4)
                if (den == 0L) 0.0 else num.toDouble() / den.toDouble()
            }
        }
    }

    // ------------------------------------------------------------------ Formatting & Binary Helpers

    internal val PRESERVED_EXIF_TAGS = listOf(
        ExifInterface.TAG_DATETIME,
        ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_SUBSEC_TIME,
        ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_LENS_MAKE,
        ExifInterface.TAG_LENS_MODEL,
        ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_EXPOSURE_TIME,
        ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
        ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
        ExifInterface.TAG_WHITE_BALANCE,
        ExifInterface.TAG_FLASH,
        ExifInterface.TAG_ARTIST,
        ExifInterface.TAG_COPYRIGHT,
        ExifInterface.TAG_IMAGE_DESCRIPTION,
        ExifInterface.TAG_USER_COMMENT
    )

    private fun parseNum(raw: String): Double? {
        val s = raw.trim()
        val slash = s.indexOf('/')
        if (slash > 0 && slash < s.lastIndex) {
            val n = s.substring(0, slash).toDoubleOrNull() ?: return null
            val d = s.substring(slash + 1).toDoubleOrNull() ?: return null
            return if (d == 0.0) null else n / d
        }
        return s.toDoubleOrNull()
    }

    private fun formatFocalCompact(raw: String): String? {
        val v = parseNum(raw) ?: return null
        if (!v.isFinite() || v <= 0.0) return null
        val r = v.roundToInt()
        return if (abs(v - r) < 0.05) "${r}mm" else String.format(Locale.US, "%.1fmm", v)
    }

    private fun formatApertureCompact(raw: String): String? {
        val v = parseNum(raw) ?: return null
        if (!v.isFinite() || v <= 0.0) return null
        return String.format(Locale.US, "f/%.1f", v)
    }

    private fun formatShutterCompact(raw: String): String? {
        val v = parseNum(raw) ?: return null
        if (!v.isFinite() || v <= 0.0) return null
        return if (v < 1.0) "1/${(1.0 / v).roundToInt()}s" else String.format(Locale.US, "%.1fs", v)
    }

    private fun ascii(b: ByteArray, off: Int, len: Int): String =
        if (off < 0 || off + len > b.size) "" else String(b, off, len, Charsets.US_ASCII)

    private fun u16Be(b: ByteArray, o: Int): Int =
        if (o < 0 || o + 2 > b.size) 0 else ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)

    private fun u32Be(b: ByteArray, o: Int): Long {
        if (o < 0 || o + 4 > b.size) return 0L
        return ((b[o].toLong() and 0xFF) shl 24) or ((b[o + 1].toLong() and 0xFF) shl 16) or
            ((b[o + 2].toLong() and 0xFF) shl 8) or (b[o + 3].toLong() and 0xFF)
    }

    private fun u32Le(b: ByteArray, o: Int): Long {
        if (o < 0 || o + 4 > b.size) return 0L
        return (b[o].toLong() and 0xFF) or ((b[o + 1].toLong() and 0xFF) shl 8) or
            ((b[o + 2].toLong() and 0xFF) shl 16) or ((b[o + 3].toLong() and 0xFF) shl 24)
    }

    private fun u64Be(b: ByteArray, o: Int): Long =
        (u32Be(b, o) shl 32) or u32Be(b, o + 4)

    private fun readNBe(b: ByteArray, o: Int, n: Int): Long {
        var v = 0L
        for (i in 0 until n) {
            if (o + i >= b.size) return v
            v = (v shl 8) or (b[o + i].toLong() and 0xFF)
        }
        return v
    }
}
