package com.agallary.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Size
import com.agallary.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 隐藏媒体加密保险箱（需求 #13）。
 *
 * 设计要点：
 * 1. 所有隐藏媒体（图片/视频/音频）均加密后移入应用私有目录 `filesDir/vault/`，并由调用方删除原公共路径文件，
 *    系统相册和其他应用完全看不到文件本体。
 * 2. 文件名加密：落盘文件名为随机 32 位十六进制 ID（`<vaultId>.vlt`），原始文件名与扩展名加密后存在文件头中，
 *    磁盘目录中看不到任何原始文件名或媒体扩展名。
 * 3. 快速流式加密：PIN 派生密钥包裹 32 字节主密钥（`vault_key.dat`），单个文件使用 `AES/CTR/NoPadding`
 *    + 128 KB 分块流式加解密（硬件 AES 加速，吞吐数百 MB/s），大图/视频/音频秒级读取；修改 PIN 只需重新包裹主密钥。
 * 4. 临时预览目录 `cacheDir/vault_tmp/`：仅在解锁查看时按需解密，退出隐藏媒体、切换媒体或后台超时重锁时立即清空。
 */
class HiddenVault(private val context: Context) {

    companion object {
        const val VAULT_VOLUME = "vault"
        private const val KEY_MAGIC = "AGK1"
        private const val FILE_MAGIC = "AGV1"
        private const val THUMB_MAGIC = "AGT1"
        private const val BUF_SIZE = 128 * 1024
        private val MAGIC_KEY_BYTES = KEY_MAGIC.toByteArray(Charsets.US_ASCII)
        private val MAGIC_FILE_BYTES = FILE_MAGIC.toByteArray(Charsets.US_ASCII)
        private val MAGIC_THUMB_BYTES = THUMB_MAGIC.toByteArray(Charsets.US_ASCII)
        private val TAG_META = "meta:".toByteArray(Charsets.US_ASCII)
        private val TAG_DATA = "data:".toByteArray(Charsets.US_ASCII)
        private val TAG_THUMB = "thumb:".toByteArray(Charsets.US_ASCII)
        private val TAG_CHECK = "agallary-mk-check:".toByteArray(Charsets.US_ASCII)
    }

    data class VaultEntry(
        val vaultId: String,
        val name: String,
        val mime: String,
        val kind: MediaKind,
        val dateTaken: Long,
        val dateAdded: Long,
        val durationMs: Long,
        val sizeBytes: Long,
        val width: Int,
        val height: Int,
        val relativePath: String,
        val origPath: String,
        val hiddenAt: Long,
        /** 解锁后在 cacheDir/vault_tmp/ 解密出的缩略图路径（音频为空） */
        val thumbPath: String = ""
    ) {
        fun toMediaItem(): MediaItem = MediaItem(
            uri = Uri.parse("vault://$vaultId"),
            id = FullScanner.idOf("vault:$vaultId"),
            volume = VAULT_VOLUME,
            name = name,
            mime = mime,
            kind = kind,
            dateTaken = dateTaken,
            dateAdded = dateAdded,
            durationMs = durationMs,
            sizeBytes = sizeBytes,
            width = width,
            height = height,
            bucketId = 0L,
            bucketName = "隐藏媒体",
            relativePath = relativePath,
            isFavorite = false,
            path = thumbPath,
            mediaType = -1,
            dateModified = hiddenAt / 1000L
        )
    }

    private val vaultDir: File get() = File(context.filesDir, "vault").also {
        if (!it.exists()) {
            it.mkdirs()
            runCatching { File(it, ".nomedia").createNewFile() }
        }
    }

    private val tempDir: File get() = File(context.cacheDir, "vault_tmp").also {
        if (!it.exists()) it.mkdirs()
    }

    private val keyFile: File get() = File(vaultDir, "vault_key.dat")
    private val rng = SecureRandom()
    private val keyLock = Any()

    @Volatile
    private var masterKey: ByteArray? = null

    val isUnlocked: Boolean get() = masterKey != null

    fun hasKeyFile(): Boolean = keyFile.exists() && keyFile.length() == 68L

    /** 首次设置 PIN（或旧版仅有 PIN 哈希时首次补建密钥文件），同时在内存中解锁 */
    suspend fun setupPin(pin: String): Unit = withContext(Dispatchers.IO) {
        val mk = ByteArray(32).also { rng.nextBytes(it) }
        writeKeyFile(pin, mk)
        synchronized(keyLock) {
            masterKey?.fill(0)
            masterKey = mk
        }
        AppLog.i("[Vault] 主密钥已创建并解锁")
    }

    /** 用 PIN 解锁主密钥；若旧版本未生成 key 文件且由调用方确认 PIN 正确，可先调 setupPin */
    suspend fun unlock(pin: String): Boolean = withContext(Dispatchers.IO) {
        if (!hasKeyFile()) return@withContext false
        val bytes = runCatching { keyFile.readBytes() }.getOrNull() ?: return@withContext false
        if (bytes.size != 68) return@withContext false
        if (!bytes.copyOfRange(0, 4).contentEquals(MAGIC_KEY_BYTES)) return@withContext false
        val salt = bytes.copyOfRange(4, 20)
        val encMk = bytes.copyOfRange(20, 52)
        val storedTag = bytes.copyOfRange(52, 68)

        val candidate = wrapTransform(pin, salt, encMk, Cipher.DECRYPT_MODE)
        val tag = checkTag(candidate)
        if (!MessageDigest.isEqual(tag, storedTag)) {
            candidate.fill(0)
            return@withContext false
        }
        synchronized(keyLock) {
            masterKey?.fill(0)
            masterKey = candidate
        }
        AppLog.i("[Vault] PIN 解锁成功")
        true
    }

    /** 已解锁状态下修改 PIN：仅重新包裹主密钥，瞬时完成，无需重写所有加密大文件 */
    suspend fun changePinUnlocked(newPin: String): Boolean = withContext(Dispatchers.IO) {
        val mk = currentKeyCopy() ?: return@withContext false
        try {
            writeKeyFile(newPin, mk)
            AppLog.i("[Vault] PIN 已修改并重新包裹主密钥")
            true
        } finally {
            mk.fill(0)
        }
    }

    /** 上锁：清零内存主密钥并删除全部临时解密文件 */
    fun lock() {
        synchronized(keyLock) {
            masterKey?.fill(0)
            masterKey = null
        }
        clearTempCache()
        AppLog.i("[Vault] 已上锁并清空临时解密缓存")
    }

    fun clearTempCache() {
        runCatching {
            val dir = File(context.cacheDir, "vault_tmp")
            if (dir.exists()) {
                dir.listFiles()?.forEach { runCatching { it.delete() } }
            }
        }
    }

    /**
     * 把一条公共媒体流式加密到 `filesDir/vault/<vaultId>.vlt`（同时加密文件名与元数据），
     * 并在图片/视频时顺带生成加密小缩略图 `<vaultId>.th`。
     */
    suspend fun encryptToVault(item: MediaItem): VaultEntry? = withContext(Dispatchers.IO) {
        val mk = currentKeyCopy() ?: run {
            AppLog.w("[Vault] 未解锁，无法加密 ${item.name}")
            return@withContext null
        }
        val t0 = SystemClock.elapsedRealtime()
        val vaultId = randomHex(16)
        val vltFile = File(vaultDir, "$vaultId.vlt")
        val tmpFile = File(vaultDir, "$vaultId.vlt.tmp")
        val thumbFile = File(vaultDir, "$vaultId.th")
        try {
            val fileSalt = ByteArray(16).also { rng.nextBytes(it) }
            val hiddenAt = System.currentTimeMillis()
            val input = openSourceStream(item) ?: throw IllegalStateException("无法打开源文件：${item.uri}")

            // 先把缩略图提取并加密（图片/视频），音频跳过
            if (item.kind != MediaKind.AUDIO) {
                runCatching { generateEncryptedThumb(item, mk, thumbFile) }
                    .onFailure { AppLog.w("[Vault] 生成加密缩略图失败（忽略）：${item.name} ${it.message}") }
            }

            val metaJson = JSONObject().apply {
                put("id", vaultId)
                put("name", item.name)
                put("mime", item.mime)
                put("kind", item.kind.name)
                put("dateTaken", item.dateTaken)
                put("dateAdded", item.dateAdded)
                put("durationMs", item.durationMs)
                put("sizeBytes", item.sizeBytes)
                put("width", item.width)
                put("height", item.height)
                put("relativePath", item.relativePath)
                put("origPath", item.path)
                put("hiddenAt", hiddenAt)
            }.toString().toByteArray(Charsets.UTF_8)

            val metaCipher = ctrCipher(deriveSubKey(TAG_META, mk, fileSalt), fileSalt, Cipher.ENCRYPT_MODE)
            val encMeta = metaCipher.doFinal(metaJson)

            val dataCipher = ctrCipher(deriveSubKey(TAG_DATA, mk, fileSalt), fileSalt, Cipher.ENCRYPT_MODE)
            var totalWritten = 0L
            input.use { src ->
                DataOutputStream(BufferedOutputStream(FileOutputStream(tmpFile), BUF_SIZE)).use { out ->
                    out.write(MAGIC_FILE_BYTES)
                    out.write(fileSalt)
                    out.writeInt(encMeta.size)
                    out.write(encMeta)
                    val inBuf = ByteArray(BUF_SIZE)
                    val outBuf = ByteArray(BUF_SIZE + 32)
                    while (true) {
                        val n = src.read(inBuf)
                        if (n <= 0) break
                        val encN = dataCipher.update(inBuf, 0, n, outBuf, 0)
                        if (encN > 0) out.write(outBuf, 0, encN)
                        totalWritten += n
                    }
                    val tail = dataCipher.doFinal()
                    if (tail.isNotEmpty()) out.write(tail)
                }
            }
            if (!tmpFile.renameTo(vltFile)) {
                tmpFile.copyTo(vltFile, overwrite = true)
                tmpFile.delete()
            }
            val took = SystemClock.elapsedRealtime() - t0
            AppLog.i("[Vault] 加密完成 id=$vaultId name=${item.name} kind=${item.kind} bytes=$totalWritten took=${took}ms")
            VaultEntry(
                vaultId = vaultId,
                name = item.name,
                mime = item.mime,
                kind = item.kind,
                dateTaken = item.dateTaken,
                dateAdded = item.dateAdded,
                durationMs = item.durationMs,
                sizeBytes = if (totalWritten > 0) totalWritten else item.sizeBytes,
                width = item.width,
                height = item.height,
                relativePath = item.relativePath,
                origPath = item.path,
                hiddenAt = hiddenAt
            )
        } catch (t: Throwable) {
            AppLog.e("[Vault] 加密失败：${item.name} ${t.message}")
            runCatching { tmpFile.delete() }
            runCatching { vltFile.delete() }
            runCatching { thumbFile.delete() }
            null
        } finally {
            mk.fill(0)
        }
    }

    /** 用户取消系统删除确认时回滚：删除刚写入的密文，不留重复文件 */
    suspend fun rollback(vaultIds: Collection<String>) = withContext(Dispatchers.IO) {
        vaultIds.forEach { id ->
            runCatching { File(vaultDir, "$id.vlt").delete() }
            runCatching { File(vaultDir, "$id.th").delete() }
            deleteTempForId(id)
        }
        AppLog.i("[Vault] 已回滚 ${vaultIds.size} 个未确认删除的加密条目")
    }

    /** 列出全部加密隐藏条目（仅读取文件头解密元数据，毫秒级）；已解密过的缩略图立即复用，未解密的交由可见格子按需惰性解密 */
    suspend fun listEntries(): List<VaultEntry> = withContext(Dispatchers.IO) {
        val mk = currentKeyCopy() ?: return@withContext emptyList()
        try {
            val files = vaultDir.listFiles { f -> f.isFile && f.name.endsWith(".vlt") } ?: return@withContext emptyList()
            val out = ArrayList<VaultEntry>(files.size)
            for (f in files) {
                val entry = runCatching { readHeader(f, mk) }.onFailure {
                    AppLog.w("[Vault] 读取头失败：${f.name} ${it.message}")
                }.getOrNull() ?: continue
                val cachedThumb = if (entry.kind != MediaKind.AUDIO) {
                    File(tempDir, "th_${entry.vaultId}.jpg").takeIf { it.isFile && it.length() > 0L }?.absolutePath ?: ""
                } else ""
                out += entry.copy(thumbPath = cachedThumb)
            }
            out.sortByDescending { it.hiddenAt }
            AppLog.i("[Vault] 已列出隐藏媒体 ${out.size} 条")
            out
        } finally {
            mk.fill(0)
        }
    }

    /** 按需解密单条缩略图到 `cacheDir/vault_tmp/`（仅供当前屏幕可见条目惰性调用，绝不阻塞全列表打开） */
    suspend fun ensureThumbFile(vaultId: String): String? = withContext(Dispatchers.IO) {
        val outFile = File(tempDir, "th_$vaultId.jpg")
        if (outFile.isFile && outFile.length() > 0L) return@withContext outFile.absolutePath
        val mk = currentKeyCopy() ?: return@withContext null
        try {
            ensureDecryptedThumb(vaultId, mk)
        } finally {
            mk.fill(0)
        }
    }

    /** 快速流式解密单条媒体到 `cacheDir/vault_tmp/`，供 ViewerScreen / PlayerScreen 打开 */
    suspend fun decryptForPreview(vaultId: String): Uri? = withContext(Dispatchers.IO) {
        val mk = currentKeyCopy() ?: return@withContext null
        val t0 = SystemClock.elapsedRealtime()
        val vltFile = File(vaultDir, "$vaultId.vlt")
        if (!vltFile.exists()) return@withContext null
        try {
            val entry = readHeader(vltFile, mk) ?: return@withContext null
            val ext = safeExtension(entry.name, entry.kind)
            val outFile = File(tempDir, "p_${vaultId}$ext")
            if (outFile.exists() && outFile.length() > 0 && (entry.sizeBytes <= 0 || outFile.length() == entry.sizeBytes)) {
                return@withContext Uri.fromFile(outFile)
            }
            val tmpOut = File(tempDir, "p_${vaultId}.tmp")
            FileOutputStream(tmpOut).use { fos ->
                BufferedOutputStream(fos, BUF_SIZE).use { bos ->
                    decryptPayloadToStream(vltFile, mk, bos)
                }
            }
            if (!tmpOut.renameTo(outFile)) {
                tmpOut.copyTo(outFile, overwrite = true)
                tmpOut.delete()
            }
            AppLog.i("[Vault] 临时解密就绪 id=$vaultId name=${entry.name} size=${outFile.length()} took=${SystemClock.elapsedRealtime() - t0}ms")
            Uri.fromFile(outFile)
        } catch (t: Throwable) {
            AppLog.e("[Vault] 临时解密失败 id=$vaultId：${t.message}")
            null
        } finally {
            mk.fill(0)
        }
    }

    /** 释放某条临时解密文件（只允许删除 cacheDir/vault_tmp/ 下的文件） */
    fun releasePreview(uri: Uri) {
        if (uri.scheme != "file") return
        val path = uri.path ?: return
        runCatching {
            val f = File(path)
            val normParent = f.toPath().normalize().parent ?: return@runCatching
            val normBase = tempDir.toPath().normalize()
            if (normParent == normBase && f.name.startsWith("p_")) {
                f.delete()
            }
        }
    }

    /** 解密并恢复回公共 MediaStore，写入成功后删除私有密文 */
    suspend fun restoreToPublic(vaultId: String): Uri? = withContext(Dispatchers.IO) {
        val mk = currentKeyCopy() ?: return@withContext null
        val t0 = SystemClock.elapsedRealtime()
        val vltFile = File(vaultDir, "$vaultId.vlt")
        if (!vltFile.exists()) return@withContext null
        try {
            val entry = readHeader(vltFile, mk) ?: return@withContext null
            val restoredUri = insertAndWritePublic(entry, vltFile, mk) ?: return@withContext null
            // 公共文件已彻底写入并解除 pending：现在安全删除私有密文与临时文件
            runCatching { vltFile.delete() }
            runCatching { File(vaultDir, "$vaultId.th").delete() }
            deleteTempForId(vaultId)
            AppLog.i("[Vault] 已解密恢复 id=$vaultId name=${entry.name} -> $restoredUri took=${SystemClock.elapsedRealtime() - t0}ms")
            restoredUri
        } catch (t: Throwable) {
            AppLog.e("[Vault] 恢复失败 id=$vaultId：${t.message}")
            null
        } finally {
            mk.fill(0)
        }
    }

    /** 永久删除保险箱中的某条加密文件 */
    suspend fun deletePermanently(vaultId: String): Boolean = withContext(Dispatchers.IO) {
        val ok = runCatching { File(vaultDir, "$vaultId.vlt").delete() }.getOrDefault(false)
        runCatching { File(vaultDir, "$vaultId.th").delete() }
        deleteTempForId(vaultId)
        AppLog.i("[Vault] 永久删除加密文件 id=$vaultId ok=$ok")
        ok
    }

    fun vaultIdFrom(item: MediaItem): String? {
        if (item.volume != VAULT_VOLUME) return null
        val u = item.uri
        return if (u.scheme == "vault") u.host?.takeIf { it.isNotBlank() } ?: u.schemeSpecificPart.removePrefix("//") else null
    }

    // ---------------- 内部实现 ----------------

    private fun currentKeyCopy(): ByteArray? = synchronized(keyLock) { masterKey?.copyOf() }

    private fun writeKeyFile(pin: String, mk: ByteArray) {
        val salt = ByteArray(16).also { rng.nextBytes(it) }
        val encMk = wrapTransform(pin, salt, mk, Cipher.ENCRYPT_MODE)
        val tag = checkTag(mk)
        val tmp = File(vaultDir, "vault_key.dat.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(MAGIC_KEY_BYTES)
            out.write(salt)
            out.write(encMk)
            out.write(tag)
        }
        if (!tmp.renameTo(keyFile)) {
            tmp.copyTo(keyFile, overwrite = true)
            tmp.delete()
        }
    }

    private fun wrapTransform(pin: String, salt: ByteArray, data: ByteArray, mode: Int): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        md.update("agallary-pin-v1:".toByteArray(Charsets.UTF_8))
        md.update(pin.toByteArray(Charsets.UTF_8))
        md.update(':'.code.toByte())
        md.update(salt)
        val digest = md.digest()
        val key = digest.copyOfRange(0, 16)
        val iv = digest.copyOfRange(16, 32)
        return ctrCipher(key, iv, mode).doFinal(data)
    }

    private fun checkTag(mk: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(TAG_CHECK)
        md.update(mk)
        return md.digest().copyOfRange(0, 16)
    }

    private fun deriveSubKey(tag: ByteArray, mk: ByteArray, salt: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(tag)
        md.update(mk)
        md.update(salt)
        return md.digest().copyOfRange(0, 16)
    }

    private fun ctrCipher(key: ByteArray, iv: ByteArray, mode: Int): Cipher =
        Cipher.getInstance("AES/CTR/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        }

    private fun readHeader(file: File, mk: ByteArray): VaultEntry? {
        DataInputStream(BufferedInputStream(FileInputStream(file), 4096)).use { dis ->
            val magic = ByteArray(4)
            dis.readFully(magic)
            if (!magic.contentEquals(MAGIC_FILE_BYTES)) return null
            val fileSalt = ByteArray(16)
            dis.readFully(fileSalt)
            val metaLen = dis.readInt()
            if (metaLen <= 0 || metaLen > 1024 * 1024) return null
            val encMeta = ByteArray(metaLen)
            dis.readFully(encMeta)
            val metaBytes = ctrCipher(deriveSubKey(TAG_META, mk, fileSalt), fileSalt, Cipher.DECRYPT_MODE)
                .doFinal(encMeta)
            val o = JSONObject(String(metaBytes, Charsets.UTF_8))
            return VaultEntry(
                vaultId = o.optString("id", file.nameWithoutExtension),
                name = o.optString("name", "未命名"),
                mime = o.optString("mime", ""),
                kind = runCatching { MediaKind.valueOf(o.optString("kind", "IMAGE")) }.getOrDefault(MediaKind.IMAGE),
                dateTaken = o.optLong("dateTaken", 0L),
                dateAdded = o.optLong("dateAdded", 0L),
                durationMs = o.optLong("durationMs", 0L),
                sizeBytes = o.optLong("sizeBytes", 0L),
                width = o.optInt("width", 0),
                height = o.optInt("height", 0),
                relativePath = o.optString("relativePath", ""),
                origPath = o.optString("origPath", ""),
                hiddenAt = o.optLong("hiddenAt", file.lastModified())
            )
        }
    }

    private fun decryptPayloadToStream(vltFile: File, mk: ByteArray, out: java.io.OutputStream): Long {
        DataInputStream(BufferedInputStream(FileInputStream(vltFile), BUF_SIZE)).use { dis ->
            val magic = ByteArray(4)
            dis.readFully(magic)
            require(magic.contentEquals(MAGIC_FILE_BYTES)) { "加密文件头无效" }
            val fileSalt = ByteArray(16)
            dis.readFully(fileSalt)
            val metaLen = dis.readInt()
            require(metaLen in 1..(1024 * 1024)) { "元数据长度非法：$metaLen" }
            var skipped = 0
            while (skipped < metaLen) {
                val s = dis.skipBytes(metaLen - skipped)
                if (s <= 0) break
                skipped += s
            }
            val cipher = ctrCipher(deriveSubKey(TAG_DATA, mk, fileSalt), fileSalt, Cipher.DECRYPT_MODE)
            val inBuf = ByteArray(BUF_SIZE)
            val outBuf = ByteArray(BUF_SIZE + 32)
            var total = 0L
            while (true) {
                val n = dis.read(inBuf)
                if (n <= 0) break
                val decN = cipher.update(inBuf, 0, n, outBuf, 0)
                if (decN > 0) out.write(outBuf, 0, decN)
                total += decN
            }
            val tail = cipher.doFinal()
            if (tail.isNotEmpty()) {
                out.write(tail)
                total += tail.size
            }
            return total
        }
    }

    private fun openSourceStream(item: MediaItem): InputStream? {
        if (item.volume == TimelineIndexStore.LOCAL_VOLUME && item.path.isNotBlank()) {
            val f = File(item.path)
            if (f.exists() && f.canRead()) return FileInputStream(f)
        }
        return context.contentResolver.openInputStream(item.uri)
    }

    private fun generateEncryptedThumb(item: MediaItem, mk: ByteArray, dest: File) {
        val bmp = decodeSmallThumb(item) ?: return
        try {
            val baos = java.io.ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 82, baos)
            val jpeg = baos.toByteArray()
            val salt = ByteArray(16).also { rng.nextBytes(it) }
            val enc = ctrCipher(deriveSubKey(TAG_THUMB, mk, salt), salt, Cipher.ENCRYPT_MODE).doFinal(jpeg)
            FileOutputStream(dest).use { out ->
                out.write(MAGIC_THUMB_BYTES)
                out.write(salt)
                out.write(enc)
            }
        } finally {
            bmp.recycle()
        }
    }

    private fun decodeSmallThumb(item: MediaItem): Bitmap? {
        val size = 384
        if (item.kind == MediaKind.VIDEO) {
            return runCatching {
                val mmr = MediaMetadataRetriever()
                try {
                    if (item.volume == TimelineIndexStore.LOCAL_VOLUME && item.path.isNotBlank()) {
                        mmr.setDataSource(item.path)
                    } else {
                        mmr.setDataSource(context, item.uri)
                    }
                    mmr.getFrameAtTime(0)?.let { scaleDown(it, size) }
                } finally {
                    runCatching { mmr.release() }
                }
            }.getOrNull()
        }
        // IMAGE：优先系统缩略图，退回 ImageDecoder / BitmapFactory
        if (item.uri.authority == MediaStore.AUTHORITY) {
            runCatching {
                context.contentResolver.loadThumbnail(item.thumbUri, Size(size, size), null)
            }.getOrNull()?.let { return it }
        }
        return runCatching {
            val src = if (item.volume == TimelineIndexStore.LOCAL_VOLUME && item.path.isNotBlank()) {
                ImageDecoder.createSource(File(item.path))
            } else {
                ImageDecoder.createSource(context.contentResolver, item.uri)
            }
            ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val w = info.size.width.coerceAtLeast(1)
                val h = info.size.height.coerceAtLeast(1)
                val shortSide = minOf(w, h)
                if (shortSide > size) {
                    val scale = size.toFloat() / shortSide
                    decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
                }
            }
        }.getOrNull() ?: runCatching {
            openSourceStream(item)?.use { BitmapFactory.decodeStream(it) }?.let { scaleDown(it, size) }
        }.getOrNull()
    }

    private fun scaleDown(src: Bitmap, target: Int): Bitmap {
        val shortSide = minOf(src.width, src.height)
        if (shortSide <= target) return src
        val scale = target.toFloat() / shortSide
        val w = (src.width * scale).toInt().coerceAtLeast(1)
        val h = (src.height * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(src, w, h, true)
        if (scaled != src) src.recycle()
        return scaled
    }

    private fun ensureDecryptedThumb(vaultId: String, mk: ByteArray): String? {
        val outFile = File(tempDir, "th_$vaultId.jpg")
        if (outFile.exists() && outFile.length() > 0) return outFile.absolutePath
        val thFile = File(vaultDir, "$vaultId.th")
        if (!thFile.exists()) return null
        return runCatching {
            val bytes = thFile.readBytes()
            if (bytes.size <= 20 || !bytes.copyOfRange(0, 4).contentEquals(MAGIC_THUMB_BYTES)) return null
            val salt = bytes.copyOfRange(4, 20)
            val enc = bytes.copyOfRange(20, bytes.size)
            val jpeg = ctrCipher(deriveSubKey(TAG_THUMB, mk, salt), salt, Cipher.DECRYPT_MODE).doFinal(enc)
            FileOutputStream(outFile).use { it.write(jpeg) }
            outFile.absolutePath
        }.getOrNull()
    }

    private fun insertAndWritePublic(entry: VaultEntry, vltFile: File, mk: ByteArray): Uri? {
        val resolver = context.contentResolver
        val (collection, relPath) = targetCollectionAndPath(entry)
        val mime = entry.mime.ifBlank { defaultMime(entry.kind) }

        fun attempt(col: Uri, path: String, useMime: String?): Uri? {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, entry.name)
                if (!useMime.isNullOrBlank()) put(MediaStore.MediaColumns.MIME_TYPE, useMime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, path)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
                if (entry.dateTaken > 0) put(MediaStore.MediaColumns.DATE_TAKEN, entry.dateTaken)
            }
            val uri = runCatching { resolver.insert(col, values) }.getOrNull() ?: return null
            return try {
                val out = resolver.openOutputStream(uri) ?: throw IllegalStateException("无法打开输出流")
                out.use { os ->
                    BufferedOutputStream(os, BUF_SIZE).use { bos ->
                        decryptPayloadToStream(vltFile, mk, bos)
                    }
                }
                val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
                uri
            } catch (t: Throwable) {
                AppLog.w("[Vault] 写入公共媒体失败（$col $path）：${t.message}")
                runCatching { resolver.delete(uri, null, null) }
                null
            }
        }

        // 先按原目录/标准媒体集合恢复；若遇特殊 MIME（如 .jxl）或非法相对路径，回退到标准默认目录或 Downloads
        attempt(collection, relPath, mime)?.let { return it }
        val fallbackPath = defaultRelativePath(entry.kind)
        if (fallbackPath != relPath) {
            attempt(collection, fallbackPath, mime)?.let { return it }
        }
        return attempt(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "${Environment.DIRECTORY_DOWNLOADS}/Agallary/", null)
    }

    private fun targetCollectionAndPath(entry: VaultEntry): Pair<Uri, String> {
        val cleanRel = entry.relativePath.trim().trimStart('/').let {
            if (it.isEmpty()) "" else if (it.endsWith("/")) it else "$it/"
        }
        return when (entry.kind) {
            MediaKind.IMAGE -> {
                val allowed = cleanRel.startsWith("DCIM/") || cleanRel.startsWith("Pictures/") || cleanRel.startsWith("Download/")
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI to (if (allowed) cleanRel else defaultRelativePath(MediaKind.IMAGE))
            }
            MediaKind.VIDEO -> {
                val allowed = cleanRel.startsWith("DCIM/") || cleanRel.startsWith("Movies/") ||
                    cleanRel.startsWith("Pictures/") || cleanRel.startsWith("Download/")
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI to (if (allowed) cleanRel else defaultRelativePath(MediaKind.VIDEO))
            }
            MediaKind.AUDIO -> {
                val allowed = cleanRel.startsWith("Music/") || cleanRel.startsWith("Podcasts/") ||
                    cleanRel.startsWith("Audiobooks/") || cleanRel.startsWith("Recordings/") ||
                    cleanRel.startsWith("Alarms/") || cleanRel.startsWith("Notifications/") ||
                    cleanRel.startsWith("Ringtones/") || cleanRel.startsWith("Download/")
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to (if (allowed) cleanRel else defaultRelativePath(MediaKind.AUDIO))
            }
        }
    }

    private fun defaultRelativePath(kind: MediaKind): String = when (kind) {
        MediaKind.IMAGE -> "${Environment.DIRECTORY_PICTURES}/Agallary/"
        MediaKind.VIDEO -> "${Environment.DIRECTORY_MOVIES}/Agallary/"
        MediaKind.AUDIO -> "${Environment.DIRECTORY_MUSIC}/Agallary/"
    }

    private fun defaultMime(kind: MediaKind): String = when (kind) {
        MediaKind.IMAGE -> "image/jpeg"
        MediaKind.VIDEO -> "video/mp4"
        MediaKind.AUDIO -> "audio/mpeg"
    }

    private fun safeExtension(name: String, kind: MediaKind): String {
        val ext = name.substringAfterLast('.', "").lowercase().filter { it.isLetterOrDigit() }.take(10)
        if (ext.isNotEmpty()) return ".$ext"
        return when (kind) {
            MediaKind.IMAGE -> ".jpg"
            MediaKind.VIDEO -> ".mp4"
            MediaKind.AUDIO -> ".mp3"
        }
    }

    private fun deleteTempForId(vaultId: String) {
        runCatching {
            val dir = File(context.cacheDir, "vault_tmp")
            dir.listFiles()?.forEach { f ->
                if (f.name.contains(vaultId)) runCatching { f.delete() }
            }
        }
    }

    private fun randomHex(byteCount: Int): String {
        val bytes = ByteArray(byteCount).also { rng.nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
