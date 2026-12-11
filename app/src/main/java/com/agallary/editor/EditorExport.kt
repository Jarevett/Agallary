package com.agallary.editor

import android.app.RecoverableSecurityException
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.agallary.data.HiddenVault
import com.agallary.data.MediaItem
import com.agallary.data.collectionUri
import com.agallary.util.AppLog
import com.agallary.util.UriIo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Full-resolution rendering, all-format EXIF writeback, multi-format encoding (AVIF / JPEG / PNG / WebP),
 * source-folder / Pictures-Gallary / Overwrite saving, and original timestamp preservation.
 */
object EditorExport {

    private const val DEFAULT_GALLARY_RELATIVE_PATH = "Pictures/Gallary"

    sealed interface ExportResult {
        data class Success(val uri: Uri, val sizeBytes: Long, val width: Int, val height: Int) : ExportResult
        data class NeedWritePermission(val intentSender: IntentSender) : ExportResult
        data class Failure(val message: String) : ExportResult
    }

    /**
     * Returns the exact [ExportFormat] matching the original file for safe in-place overwrite,
     * or `null` if overwrite must be disabled (encrypted vault items or non-encodable formats like RAW/HEIF/JXL/TIFF).
     */
    fun resolveOverwriteFormat(item: MediaItem): ExportFormat? =
        resolveOverwriteFormat(item.volume, item.mime, item.name)

    internal fun resolveOverwriteFormat(volume: String, mime: String, name: String): ExportFormat? {
        if (volume.equals(HiddenVault.VAULT_VOLUME, ignoreCase = true)) return null
        val normMime = mime.trim().lowercase(Locale.ROOT)
        val ext = name.substringAfterLast('.', "").trim().lowercase(Locale.ROOT)
        return when {
            normMime == "image/jpeg" || normMime == "image/jpg" || ext == "jpg" || ext == "jpeg" -> ExportFormat.JPEG
            normMime == "image/png" || ext == "png" -> ExportFormat.PNG
            normMime == "image/webp" || ext == "webp" -> ExportFormat.WEBP
            normMime == "image/avif" || ext == "avif" -> ExportFormat.AVIF
            else -> null
        }
    }

    /**
     * Resolves a MediaStore-legal `RELATIVE_PATH` pointing to the original item's directory
     * (e.g. `DCIM/Camera` or `Pictures/Screenshots`), or `null` when unavailable (e.g. vault or
     * non-MediaStore top-level directory).
     */
    fun resolveSourceRelativePath(item: MediaItem): String? =
        resolveSourceRelativePath(item.relativePath, item.path, item.volume)

    internal fun resolveSourceRelativePath(relativePath: String, path: String, volume: String): String? {
        if (volume.equals(HiddenVault.VAULT_VOLUME, ignoreCase = true)) return null
        val candidates = ArrayList<String>(2)
        val cleanRel = relativePath.trim().replace('\\', '/').trim('/')
        if (cleanRel.isNotEmpty()) candidates.add(cleanRel)
        val cleanPath = path.trim().replace('\\', '/')
        if (cleanPath.isNotEmpty()) {
            val dir = cleanPath.substringBeforeLast('/', "")
            for (root in listOf("DCIM", "Pictures")) {
                val idx = dir.indexOf("/$root/", ignoreCase = true)
                if (idx >= 0) {
                    candidates.add(dir.substring(idx + 1).trim('/'))
                } else if (dir.endsWith("/$root", ignoreCase = true)) {
                    candidates.add(root)
                }
            }
        }
        // Android 10+ MediaStore.Images allows DCIM/* and Pictures/*
        for (c in candidates) {
            val first = c.substringBefore('/')
            if (first.equals("DCIM", ignoreCase = true) || first.equals("Pictures", ignoreCase = true)) {
                return c
            }
        }
        return null
    }

    /** Resolves original media timestamp (epoch ms) for `preserveOriginalTime`. */
    internal fun resolveOriginalTimestampMs(item: MediaItem): Long {
        if (item.dateTaken > 0L) return item.dateTaken
        if (item.dateModified > 0L) return item.dateModified * 1000L
        if (item.dateAdded > 0L) return item.dateAdded * 1000L
        return System.currentTimeMillis()
    }

    /**
     * Renders [doc] at full resolution, encodes in [config.format], applies EXIF & timestamp options,
     * and saves to Source Folder, `Pictures/Gallary`, or overwrites [item].
     */
    suspend fun export(
        context: Context,
        item: MediaItem,
        sourceFullBitmap: Bitmap,
        doc: EditorDocument,
        config: ExportConfig,
        sourceExif: EditorExif.ExtractedExif = EditorExif.ExtractedExif(),
        stickerLoader: ((String) -> Bitmap?)? = null
    ): ExportResult = withContext(Dispatchers.IO) {
        if (config.saveMode == ExportSaveMode.OVERWRITE) {
            val allowedFormat = resolveOverwriteFormat(item)
                ?: return@withContext ExportResult.Failure("In-place overwrite is not supported for this file format or vault item.")
            if (allowedFormat != config.format) {
                return@withContext ExportResult.Failure("Overwrite requires matching source format (${allowedFormat.label}).")
            }
        }
        var rendered: Bitmap? = null
        try {
            val out = EditorPipeline.render(
                sourceBitmap = sourceFullBitmap,
                doc = doc,
                forExport = true,
                skipCropAndPerspective = false,
                computeHist = false,
                stickerLoader = stickerLoader
            )
            rendered = out.bitmap

            val targetTimeMs = if (config.preserveOriginalTime) {
                resolveOriginalTimestampMs(item)
            } else {
                System.currentTimeMillis()
            }

            val encodedBytes = encodeBitmap(
                context = context,
                item = item,
                bitmap = rendered,
                config = config,
                exifState = doc.exif,
                sourceExif = sourceExif,
                targetTimeMs = targetTimeMs
            )
            val width = rendered.width
            val height = rendered.height

            val savedUri = when (config.saveMode) {
                ExportSaveMode.SAVE_SOURCE_FOLDER -> {
                    val relDir = resolveSourceRelativePath(item) ?: DEFAULT_GALLARY_RELATIVE_PATH
                    saveAsNewMediaStore(
                        context = context,
                        source = item,
                        bytes = encodedBytes,
                        format = config.format,
                        relativePath = relDir,
                        preserveTimestampMs = if (config.preserveOriginalTime) targetTimeMs else null
                    )
                }
                ExportSaveMode.SAVE_COPY -> {
                    saveAsNewMediaStore(
                        context = context,
                        source = item,
                        bytes = encodedBytes,
                        format = config.format,
                        relativePath = DEFAULT_GALLARY_RELATIVE_PATH,
                        preserveTimestampMs = if (config.preserveOriginalTime) targetTimeMs else null
                    )
                }
                ExportSaveMode.OVERWRITE -> {
                    val ow = overwriteOriginal(
                        context = context,
                        source = item,
                        bytes = encodedBytes,
                        preserveTimestampMs = if (config.preserveOriginalTime) targetTimeMs else null
                    )
                    if (ow is OverwriteOutcome.NeedPermission) {
                        return@withContext ExportResult.NeedWritePermission(ow.intentSender)
                    }
                    (ow as OverwriteOutcome.Ok).uri
                }
            }

            AppLog.i(
                "[EditorExport] saved format=${config.format} mode=${config.saveMode} " +
                    "preserveTime=${config.preserveOriginalTime} ${width}x${height} " +
                    "bytes=${encodedBytes.size} uri=$savedUri"
            )
            ExportResult.Success(savedUri, encodedBytes.size.toLong(), width, height)
        } catch (t: Throwable) {
            AppLog.e("[EditorExport] failed: ${t.message}", t)
            ExportResult.Failure(t.message ?: t::class.java.simpleName)
        } finally {
            rendered?.recycle()
        }
    }

    private fun encodeBitmap(
        context: Context,
        item: MediaItem,
        bitmap: Bitmap,
        config: ExportConfig,
        exifState: ExifEditState,
        sourceExif: EditorExif.ExtractedExif,
        targetTimeMs: Long
    ): ByteArray {
        val q = config.quality.coerceIn(1, 100)
        return when (config.format) {
            ExportFormat.AVIF -> {
                val exifBytes = buildExifTiffForAvif(
                    context, item, exifState, sourceExif, bitmap.width, bitmap.height,
                    config.preserveOriginalTime, targetTimeMs
                )
                AvifEncoder.encode(bitmap = bitmap, quality = q, exifTiffBytes = exifBytes)
            }
            ExportFormat.PNG -> {
                val bos = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, bos)
                bos.toByteArray()
            }
            ExportFormat.WEBP -> {
                val bos = ByteArrayOutputStream()
                val fmt = if (Build.VERSION.SDK_INT >= 30) {
                    if (q >= 100) Bitmap.CompressFormat.WEBP_LOSSLESS else Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
                bitmap.compress(fmt, q, bos)
                applyExifToTempFile(
                    context, item, bos.toByteArray(), "webp", exifState, sourceExif,
                    bitmap.width, bitmap.height, config.preserveOriginalTime, targetTimeMs
                )
            }
            ExportFormat.JPEG -> {
                val bos = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, q, bos)
                applyExifToTempFile(
                    context, item, bos.toByteArray(), "jpg", exifState, sourceExif,
                    bitmap.width, bitmap.height, config.preserveOriginalTime, targetTimeMs
                )
            }
        }
    }

    /**
     * Writes EXIF metadata into JPEG/WebP via `ExifInterface`, merging both `ExifInterface` source
     * attributes AND all-format [sourceExif] tags extracted from AVIF/HEIC/JXL/JXR/RAW/PNG/WebP.
     */
    private fun applyExifToTempFile(
        context: Context,
        item: MediaItem,
        encoded: ByteArray,
        ext: String,
        exifState: ExifEditState,
        sourceExif: EditorExif.ExtractedExif,
        width: Int,
        height: Int,
        preserveOriginalTime: Boolean,
        targetTimeMs: Long
    ): ByteArray {
        if (exifState.mode == ExifMode.STRIP) return encoded
        val tmp = File(context.cacheDir, "editor_exif_${System.nanoTime()}.$ext")
        return try {
            tmp.writeBytes(encoded)
            val dst = ExifInterface(tmp)

            // 1. Seed from all-format extracted tags (works even when source is AVIF / HEIC / RAW / JXL / PNG!)
            for ((tag, value) in sourceExif.rawTags) {
                if (value.isNotBlank()) dst.setAttribute(tag, value)
            }
            if (!exifState.stripGps && sourceExif.latitude != null && sourceExif.longitude != null) {
                runCatching { dst.setLatLong(sourceExif.latitude, sourceExif.longitude) }
            }

            // 2. Also overlay direct ExifInterface copy from source when readable (preserves subsec/GPS altitude/etc.)
            copySourceExif(context, item, dst, stripGps = exifState.stripGps)

            // 3. Apply explicit user edits
            if (exifState.mode == ExifMode.EDIT) {
                setOrClear(dst, ExifInterface.TAG_DATETIME_ORIGINAL, exifState.dateTime)
                setOrClear(dst, ExifInterface.TAG_DATETIME, exifState.dateTime)
                setOrClear(dst, ExifInterface.TAG_MAKE, exifState.make)
                setOrClear(dst, ExifInterface.TAG_MODEL, exifState.model)
                setOrClear(dst, ExifInterface.TAG_ARTIST, exifState.artist)
                setOrClear(dst, ExifInterface.TAG_IMAGE_DESCRIPTION, exifState.description)
            }

            // 4. Timestamp alignment
            val formattedTime = EditorExif.formatExifDateTime(targetTimeMs)
            if (preserveOriginalTime) {
                if (dst.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL).isNullOrBlank()) {
                    dst.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, formattedTime)
                }
                if (dst.getAttribute(ExifInterface.TAG_DATETIME).isNullOrBlank()) {
                    dst.setAttribute(ExifInterface.TAG_DATETIME, formattedTime)
                }
            } else {
                dst.setAttribute(ExifInterface.TAG_DATETIME, formattedTime)
            }

            // Rendered pixels are always upright
            dst.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            dst.setAttribute(ExifInterface.TAG_IMAGE_WIDTH, width.toString())
            dst.setAttribute(ExifInterface.TAG_IMAGE_LENGTH, height.toString())
            dst.setAttribute(ExifInterface.TAG_SOFTWARE, "Agallary Photo Editor")
            dst.saveAttributes()
            tmp.readBytes()
        } catch (t: Throwable) {
            AppLog.w("[EditorExport] EXIF write skipped: ${t.message}")
            encoded
        } finally {
            runCatching { tmp.delete() }
        }
    }

    private fun buildExifTiffForAvif(
        context: Context,
        item: MediaItem,
        exifState: ExifEditState,
        sourceExif: EditorExif.ExtractedExif,
        width: Int,
        height: Int,
        preserveOriginalTime: Boolean,
        targetTimeMs: Long
    ): ByteArray? {
        if (exifState.mode == ExifMode.STRIP) return null
        val tiny = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        return try {
            val bos = ByteArrayOutputStream()
            tiny.compress(Bitmap.CompressFormat.JPEG, 50, bos)
            val withExif = applyExifToTempFile(
                context, item, bos.toByteArray(), "jpg", exifState, sourceExif,
                width, height, preserveOriginalTime, targetTimeMs
            )
            extractJpegExifTiff(withExif)
        } catch (_: Throwable) {
            null
        } finally {
            tiny.recycle()
        }
    }

    /** Extracts raw TIFF bytes from a JPEG APP1 `Exif\0\0` segment. */
    internal fun extractJpegExifTiff(jpeg: ByteArray): ByteArray? {
        if (jpeg.size < 16 || (jpeg[0].toInt() and 0xFF) != 0xFF || (jpeg[1].toInt() and 0xFF) != 0xD8) return null
        var p = 2
        while (p + 4 <= jpeg.size) {
            if ((jpeg[p].toInt() and 0xFF) != 0xFF) return null
            val marker = jpeg[p + 1].toInt() and 0xFF
            p += 2
            if (marker == 0xD9 || marker == 0xDA) return null
            val segLen = ((jpeg[p].toInt() and 0xFF) shl 8) or (jpeg[p + 1].toInt() and 0xFF)
            if (segLen < 2 || p + segLen > jpeg.size) return null
            if (marker == 0xE1 && segLen > 8) {
                val start = p + 2
                if (jpeg[start] == 'E'.code.toByte() &&
                    jpeg[start + 1] == 'x'.code.toByte() &&
                    jpeg[start + 2] == 'i'.code.toByte() &&
                    jpeg[start + 3] == 'f'.code.toByte() &&
                    jpeg[start + 4] == 0.toByte() &&
                    jpeg[start + 5] == 0.toByte()
                ) {
                    return jpeg.copyOfRange(start + 6, p + segLen)
                }
            }
            p += segLen
        }
        return null
    }

    private fun copySourceExif(context: Context, item: MediaItem, dst: ExifInterface, stripGps: Boolean) {
        val src = runCatching {
            UriIo.openForRead(context, item.uri)?.use { ExifInterface(it) }
        }.getOrNull() ?: return

        for (tag in EditorExif.PRESERVED_EXIF_TAGS) {
            src.getAttribute(tag)?.takeIf { it.isNotBlank() }?.let { dst.setAttribute(tag, it) }
        }
        if (!stripGps) {
            val gpsTags = listOf(
                ExifInterface.TAG_GPS_LATITUDE,
                ExifInterface.TAG_GPS_LATITUDE_REF,
                ExifInterface.TAG_GPS_LONGITUDE,
                ExifInterface.TAG_GPS_LONGITUDE_REF,
                ExifInterface.TAG_GPS_ALTITUDE,
                ExifInterface.TAG_GPS_ALTITUDE_REF,
                ExifInterface.TAG_GPS_TIMESTAMP,
                ExifInterface.TAG_GPS_DATESTAMP
            )
            for (tag in gpsTags) {
                src.getAttribute(tag)?.let { dst.setAttribute(tag, it) }
            }
        }
    }

    private fun setOrClear(exif: ExifInterface, tag: String, value: String) {
        val trimmed = value.trim()
        exif.setAttribute(tag, trimmed.ifEmpty { null })
    }

    private fun saveAsNewMediaStore(
        context: Context,
        source: MediaItem,
        bytes: ByteArray,
        format: ExportFormat,
        relativePath: String,
        preserveTimestampMs: Long?
    ): Uri {
        val baseName = source.name.substringBeforeLast('.').ifBlank { "IMG" }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val displayName = "${baseName}_edit_${stamp}.${format.ext}"

        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, format.mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
            put(MediaStore.Images.Media.IS_PENDING, 1)
            if (preserveTimestampMs != null && preserveTimestampMs > 0L) {
                put(MediaStore.Images.Media.DATE_TAKEN, preserveTimestampMs)
                put(MediaStore.Images.Media.DATE_MODIFIED, preserveTimestampMs / 1000L)
            }
        }
        val resolver = context.contentResolver
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values)
            ?: throw IllegalStateException("MediaStore insert failed for $displayName in $relativePath")

        try {
            resolver.openOutputStream(uri, "w")?.use { it.write(bytes) }
                ?: throw IllegalStateException("Failed to open output stream")
            val done = ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
                if (preserveTimestampMs != null && preserveTimestampMs > 0L) {
                    put(MediaStore.Images.Media.DATE_TAKEN, preserveTimestampMs)
                    put(MediaStore.Images.Media.DATE_MODIFIED, preserveTimestampMs / 1000L)
                }
            }
            resolver.update(uri, done, null, null)
            notifyMediaRefresh(context, uri)
            return uri
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }

    private sealed interface OverwriteOutcome {
        data class Ok(val uri: Uri) : OverwriteOutcome
        data class NeedPermission(val intentSender: IntentSender) : OverwriteOutcome
    }

    private fun overwriteOriginal(
        context: Context,
        source: MediaItem,
        bytes: ByteArray,
        preserveTimestampMs: Long?
    ): OverwriteOutcome {
        val resolver = context.contentResolver
        val targetUri = source.uri
        return try {
            resolver.openOutputStream(targetUri, "wt")?.use { it.write(bytes) }
                ?: throw IllegalStateException("Cannot open original file for overwrite")
            if (preserveTimestampMs != null && preserveTimestampMs > 0L) {
                runCatching {
                    val ts = ContentValues().apply {
                        put(MediaStore.Images.Media.DATE_TAKEN, preserveTimestampMs)
                        put(MediaStore.Images.Media.DATE_MODIFIED, preserveTimestampMs / 1000L)
                    }
                    resolver.update(targetUri, ts, null, null)
                }
                if (source.path.isNotBlank()) {
                    runCatching { File(source.path).setLastModified(preserveTimestampMs) }
                }
            }
            notifyMediaRefresh(context, targetUri, source.path.takeIf { it.isNotBlank() })
            OverwriteOutcome.Ok(targetUri)
        } catch (sec: SecurityException) {
            if (Build.VERSION.SDK_INT >= 30) {
                val pending = runCatching {
                    MediaStore.createWriteRequest(resolver, listOf(source.collectionUri()))
                }.getOrNull()
                if (pending != null) {
                    return OverwriteOutcome.NeedPermission(pending.intentSender)
                }
            }
            if (Build.VERSION.SDK_INT >= 29 && sec is RecoverableSecurityException) {
                return OverwriteOutcome.NeedPermission(sec.userAction.actionIntent.intentSender)
            }
            throw sec
        }
    }

    private fun notifyMediaRefresh(context: Context, uri: Uri, filePath: String? = null) {
        runCatching { context.contentResolver.notifyChange(uri, null) }
        if (!filePath.isNullOrBlank()) {
            runCatching { MediaScannerConnection.scanFile(context, arrayOf(filePath), null, null) }
        }
    }
}
