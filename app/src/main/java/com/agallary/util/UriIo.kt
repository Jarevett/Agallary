package com.agallary.util

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream

/** 一次查询拿到的文件信息 + 内容 */
data class FilePayload(
    val bytes: ByteArray,
    val name: String,
    val sizeBytes: Long
)

/** 文件读写小工具：全部走 ContentResolver，不需要任何存储权限 */
object UriIo {

    /** 读文件内容（包含文件名与大小，优先本地可读文件直读零 IPC，回退 ContentResolver） */
    fun read(
        context: Context,
        uri: Uri,
        meta: Meta? = null,
        localPath: String? = null
    ): FilePayload {
        // 2.2.5：本地文件路径直接可读时绕过 MediaProvider Binder IPC 与 FUSE 代理，一次顺序读取到位
        val directFile = resolveReadableFile(uri, localPath)
        if (directFile != null) {
            val len = directFile.length()
            if (len in 1L..Int.MAX_VALUE.toLong()) {
                val bytes = runCatching {
                    FileInputStream(directFile).use { input -> readExactly(input, len) }
                }.getOrNull()
                if (bytes != null) {
                    val resolvedName = meta?.name?.takeIf { it.isNotBlank() } ?: directFile.name
                    return FilePayload(
                        bytes = bytes,
                        name = resolvedName,
                        sizeBytes = bytes.size.toLong()
                    )
                }
            }
        }
        val resolvedMeta = meta ?: queryMeta(context, uri)
        val bytes = openForRead(context, uri)?.use { input ->
            readExactly(input, resolvedMeta.sizeBytes)
        } ?: throw IOException("无法打开文件")
        return FilePayload(
            bytes = bytes,
            name = resolvedMeta.name,
            sizeBytes = if (resolvedMeta.sizeBytes > 0) resolvedMeta.sizeBytes else bytes.size.toLong()
        )
    }

    private fun resolveReadableFile(uri: Uri, localPath: String?): File? {
        val candidate = localPath?.takeIf { it.isNotBlank() }
            ?: (if (uri.scheme == "file") uri.path?.takeIf { it.isNotBlank() } else null)
            ?: return null
        val f = File(candidate)
        return if (f.isFile && f.canRead()) f else null
    }

    fun readBytes(context: Context, uri: Uri): ByteArray = read(context, uri).bytes

    /**
     * 打开读取流。MediaStore 的条目在有 ACCESS_MEDIA_LOCATION 时用 setRequireOriginal 打开：
     * 否则 MediaProvider 会把别的应用拍的照片里的 GPS EXIF 抹掉，信息页的「位置」永远是空的。
     * 拿不到原件（权限被收回、ROM 不支持）就退回普通 Uri。
     */
    fun openForRead(context: Context, uri: Uri): InputStream? {
        if (uri.authority == android.provider.MediaStore.AUTHORITY &&
            Permissions.isGranted(context, android.Manifest.permission.ACCESS_MEDIA_LOCATION)
        ) {
            try {
                return context.contentResolver.openInputStream(android.provider.MediaStore.setRequireOriginal(uri))
            } catch (e: SecurityException) {
                AppLog.w("[UriIo] 原件读取被拒，退回普通读取：${e.message}")
            } catch (e: UnsupportedOperationException) {
                AppLog.w("[UriIo] 原件读取不支持：${e.message}")
            } catch (e: IllegalArgumentException) {
                AppLog.w("[UriIo] 原件读取不支持：${e.message}")
            }
        }
        return context.contentResolver.openInputStream(uri)
    }

    /**
     * 按已知大小一次分配到位的读取。
     *
     * 原来的写法用 InputStream.readBytes()，底层是 ByteArrayOutputStream 反复扩容 +
     * 最后一次 toByteArray() 复制：一个 35MB 的文件要多 memcpy 三四十 MB。
     * 这里已知大小时直接读满目标数组，零多余复制；大小声明不准时再走追加分支。
     */
    private fun readExactly(input: InputStream, hint: Long): ByteArray {
        if (hint in 1..Int.MAX_VALUE) {
            val buf = ByteArray(hint.toInt())
            var off = 0
            while (off < buf.size) {
                val n = input.read(buf, off, buf.size - off)
                if (n < 0) break
                off += n
            }
            if (off < buf.size) return buf.copyOf(off)
            // 内容比声明的更长（少见）：继续追加
            val more = input.read()
            if (more < 0) return buf
            val out = ByteArrayOutputStream(buf.size + 64 * 1024)
            out.write(buf)
            out.write(more)
            input.copyTo(out, 64 * 1024)
            return out.toByteArray()
        }
        val out = ByteArrayOutputStream(64 * 1024)
        input.copyTo(out, 64 * 1024)
        return out.toByteArray()
    }

    data class Meta(val name: String, val sizeBytes: Long)

    /**
     * 一次游标查询同时取名字与大小（原来分两次查，每次都是一次跨进程往返）。
     * 只投影这两列：以前传 null 拿全部列，MediaStore 的一行有几十列要跨进程搬。
     */
    fun queryMeta(context: Context, uri: Uri): Meta {
        var name: String? = null
        var size = -1L
        runCatching {
            context.contentResolver.query(
                uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let {
                        name = cursor.getString(it)
                    }
                    cursor.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 }?.let {
                        if (!cursor.isNull(it)) size = cursor.getLong(it)
                    }
                }
            }
        }
        return Meta(
            name = name?.takeIf { it.isNotBlank() }
                ?: uri.lastPathSegment?.substringAfterLast('/')
                ?: "未命名",
            sizeBytes = size
        )
    }

    fun displayName(context: Context, uri: Uri): String = queryMeta(context, uri).name

    fun sizeBytes(context: Context, uri: Uri): Long = queryMeta(context, uri).sizeBytes

    fun writeBytes(context: Context, uri: Uri, bytes: ByteArray) {
        context.contentResolver.openOutputStream(uri, "w")?.use { it.write(bytes) }
            ?: throw IOException("无法写入目标文件")
    }

    /** Bitmap → 目标格式字节（另存用） */
    fun encodeBitmap(bitmap: Bitmap, mime: String, quality: Int = 95): ByteArray {
        val format = when (mime) {
            "image/png" -> Bitmap.CompressFormat.PNG
            "image/webp" -> if (android.os.Build.VERSION.SDK_INT >= 30) {
                Bitmap.CompressFormat.WEBP_LOSSLESS
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            else -> Bitmap.CompressFormat.JPEG
        }
        val out = ByteArrayOutputStream()
        // PNG 走无损，quality 参数会被忽略
        bitmap.compress(format, if (format == Bitmap.CompressFormat.PNG) 100 else quality, out)
        return out.toByteArray()
    }

    /** 人类可读体积 */
    fun humanSize(bytes: Long): String {
        if (bytes < 0) return "未知"
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format("%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format("%.2f MB", mb)
        return String.format("%.2f GB", mb / 1024.0)
    }
}
