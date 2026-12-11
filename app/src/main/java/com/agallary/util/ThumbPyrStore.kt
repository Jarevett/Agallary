package com.agallary.util

import android.content.ContentProviderClient
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Point
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.DeadObjectException
import android.os.Environment
import android.os.OperationCanceledException
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import coil3.BitmapImage
import coil3.Extras
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.disk.DiskCache
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.imageLoader
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.request.SuccessResult
import coil3.size.Precision
import coil3.size.pxOrElse
import coil3.toAndroidUri
import com.agallary.BuildConfig
import com.agallary.data.MediaItem
import com.agallary.data.thumbUri
import com.agallary.decode.AvifItemExtractor
import com.agallary.decode.AvifProbe
import com.agallary.decode.AvifTiledRegionDecoder
import com.agallary.decode.DeviceCapabilities
import com.agallary.decode.GlFrameReader
import com.agallary.decode.HeicDecoder
import com.agallary.decode.NativeSelfTest
import com.agallary.decode.RawDecoder
import com.agallary.decode.SoftwareDecoders
import com.agallary.decode.SystemDecoder
import com.agallary.decode.TiffDecoder
import com.agallary.format.FormatSniffer
import com.agallary.format.ImageFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FileWriter
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.Semaphore as JSemaphore
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt



/**
 * 无锁 256 分桶单文件金字塔缩略图存储（v1.5.5 核心性能优化：`cacheDir/thumbs_v3/<hh>/<sha256_32hex>.pyr`）：
 *
 * 彻底绕开 Coil `DiskLruCache` 单全局 `synchronized` 锁 + 每张图 12 次文件重命名/journal flush 瓶颈：
 * - **二进制格式（定长 68B Big-Endian 头 + 连续压缩字节块）**：
 *   - `0..3` (4B): Magic `"APYR"` (`0x41505952`)
 *   - `4..5` (2B): Version = `1`
 *   - `6..7` (2B): Count = `1..6`
 *   - `8..67` (60B): 6 槽索引表，每槽 10B（`tier: Short`, `offset: Int`, `length: Int`）
 *   - `68..EOF`: 按降序紧密拼装的各档 JPEG/PNG 字节块（总计约 45–95 KB）
 * - **100% 无锁并发写盘**：计算线程直接单次 `write()` 写 `.tmp` 并原子 `renameTo(.pyr)`，0 全局锁、0 journal flush；
 * - **100% 无锁 O(1) 局部读取**：`RandomAccessFile` 仅读 68B 头 + 命中档位的那几 KB 字节直接解码，12 路网格读零竞争；
 * - **动态 16 GB 预算**：与 Coil 规则一致（`avail * 25%` 夹在 `512 MB .. 16 GB` 且不超可用空间 50%），
 *   用 `AtomicLong` 追踪字节数，超限或预生成完工后后台按 `lastModified` 异步淘汰最旧文件至上限 90%。
 */
@androidx.compose.runtime.Immutable
data class ThumbCacheStats(
    val files: Int = 0,
    val bytes: Long = 0L
)

object ThumbPyrStore {
    private const val DIR_NAME = "thumbs_v3"
    private const val V2_DIR_NAME = "thumbs_v2"
    private const val TRASH_PREFIX = "thumbs_v3.trash-"
    private const val VOLUME_EXTERNAL_PRIMARY = "external_primary"
    private const val VOLUME_EXTERNAL = "external"
    private const val VOLUME_LOCAL = "local"
    private const val MILLIS_THRESHOLD = 10_000_000_000L
    private const val HEADER_SIZE = 68
    private const val FORMAT_VERSION = 1
    private const val MAX_SLOTS = 6
    private const val SLOT_SIZE = 10
    private const val MAX_TIER_BYTES = 4 * 1024 * 1024
    private const val MAX_POOLED_WRITE_BUF = 512 * 1024
    private const val MAX_POOLED_READ_BUF = 256 * 1024
    /** 缩略图存储硬上限：32 GiB（三档金字塔 ~38KB/张可容纳 80 万+ 照片） */
    internal const val HARD_MAX_BYTES = 32L * 1024L * 1024L * 1024L
    /** 保底最小上限（剩余空间充足时至少给 512 MiB） */
    internal const val MIN_FLOOR_BYTES = 512L * 1024L * 1024L
    /** 为系统与其它应用保留的安全剩余空间（1 GiB） */
    internal const val OS_FREE_RESERVE_BYTES = 1L * 1024L * 1024L * 1024L
    /** 预生成期间强停保护线：剩余存储低于 512 MiB 时明确中止并保留已生成成果，绝不静默淘汰或写爆磁盘 */
    internal const val PREBUILD_MIN_FREE_BYTES = 512L * 1024L * 1024L
    /** 后台淘汰清理残留 .tmp 的最小年龄（60s），绝不误删并发工作线程正在写入的活动 .tmp */
    private const val STALE_TMP_AGE_MS = 60_000L
    /** 动态预算缓存 TTL（30s），避免冷启动冻结陈旧低值 */
    private const val MAX_BYTES_CACHE_TTL_MS = 30_000L

    internal enum class WriteResult { OK, NO_SPACE, IO_ERROR }

    private val HEX_CHARS = "0123456789abcdef".toCharArray()
    private val tlSha256 = ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }
    private val tlHex32 = ThreadLocal.withInitial { CharArray(32) }
    private val tlHex64 = ThreadLocal.withInitial { CharArray(64) }
    private val tlHeaderBuf = ThreadLocal.withInitial { ByteArray(HEADER_SIZE) }
    private val tlWriteBuf = ThreadLocal.withInitial { ByteArray(128 * 1024) }
    /** 复用读缓冲：彻底消除滚动时每格 ByteArray(15–45KB) 进入 ART Large Object Space (LOS) 触发 35ms GC 停顿 */
    private val tlReadBuf = ThreadLocal.withInitial { ByteArray(64 * 1024) }
    /** 复用 BitmapFactory.Options：消除每次缩略图解码的 Options 对象分配 */
    private val tlDecodeOpts = ThreadLocal.withInitial {
        BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.RGB_565
        }
    }
    private val tlSlotTiers = ThreadLocal.withInitial { IntArray(MAX_SLOTS) }
    private val tlSlotOffs = ThreadLocal.withInitial { IntArray(MAX_SLOTS) }
    private val tlSlotLens = ThreadLocal.withInitial { IntArray(MAX_SLOTS) }

    private val shardReady = BooleanArray(256)
    private val trackedBytes = AtomicLong(0L)
    private val evicting = AtomicBoolean(false)
    private val prebuildInProgress = AtomicBoolean(false)
    @Volatile
    private var cachedMaxBytes: Long = 0L
    @Volatile
    private var cachedMaxBytesAtMs: Long = 0L

    /** 缓存进程级目录与 256 个分桶目录对象，消除热路径反复查 noBackupFilesDir 与 File/substring 分配 */
    @Volatile
    private var cachedAppCtx: Context? = null
    @Volatile
    private var cachedRootDir: File? = null
    @Volatile
    private var cachedV2Dir: File? = null
    @Volatile
    private var cachedShardDirs: Array<File>? = null

    private val migratedLegacy = AtomicBoolean(false)

    internal data class TierSelection(
        val slotIndex: Int,
        val tier: Int,
        val inSampleSize: Int
    )

    /**
     * `thumbs_v3` 无锁内存快照索引（2.4.0）：
     * - 预生成启动时通过 256 次 `dir.list()`（零 per-file `stat()`）收集全部既有 `<32hex>.pyr` 前缀；
     * - 既用于启动诊断日志准确上报磁盘既有 `.pyr` 总数，也用于所有别名键 O(1) 零 syscall 过滤。
     */
    class V3KeyIndex internal constructor(
        private val hashes: Set<String>
    ) {
        val isEmpty: Boolean get() = hashes.isEmpty()
        val size: Int get() = hashes.size

        fun containsHash(hash32: String): Boolean =
            hashes.isNotEmpty() && hashes.contains(hash32)

        fun containsMediaKey(mediaKey: String): Boolean =
            hashes.isNotEmpty() && hashes.contains(hash32(mediaKey))

        companion object {
            val EMPTY = V3KeyIndex(emptySet())
        }
    }

    /**
     * Coil 3 `thumbs_v2` 无锁内存快照索引：
     * - 预生成启动时单次扫描 `noBackupFilesDir/thumbs_v2`（及任何未合并遗留 `cacheDir/thumbs_v2`）收集有效 `.1` 数据文件前缀（64 位小写 SHA-256 hex）；
     * - 查重全程 O(1) 无锁，零 `DiskLruCache` 全局锁竞争；若目录为空直接短路返回 false；
     * - 若检测到非标准命名文件，`needsDiskFallback = true` 自动回退 `DiskCache.openSnapshot` 兜底。
     */
    class V2KeyIndex internal constructor(
        private val stems: Set<String>,
        val needsDiskFallback: Boolean
    ) {
        val isEmpty: Boolean get() = stems.isEmpty() && !needsDiskFallback
        val size: Int get() = stems.size

        fun containsCacheKey(cacheKey: String): Boolean {
            if (stems.isEmpty()) return false
            return stems.contains(sha256Hex64(cacheKey))
        }

        fun containsAnyTierForMedia(
            volume: String,
            id: Long,
            dateModified: Long,
            tiers: IntArray = ALL_TIERS_DESC,
            dateTakenMs: Long = 0L
        ): Boolean {
            if (stems.isEmpty()) return false
            for (tier in tiers) {
                if (containsCacheKey("th:v2:$volume:$id:$dateModified:$tier")) return true
            }
            for (aliasVol in aliasVolumesFor(volume)) {
                for (tier in tiers) {
                    if (containsCacheKey("th:v2:$aliasVol:$id:$dateModified:$tier")) return true
                }
            }
            if (volume == VOLUME_LOCAL) {
                for (aliasMtime in aliasLocalMtimesFor(dateModified, dateTakenMs)) {
                    for (tier in tiers) {
                        if (containsCacheKey("th:v2:local:$id:$aliasMtime:$tier")) return true
                    }
                }
            } else if (dateModified > MILLIS_THRESHOLD) {
                val sec = dateModified / 1000L
                for (tier in tiers) {
                    if (containsCacheKey("th:v2:$volume:$id:$sec:$tier")) return true
                }
            }
            return false
        }

        fun containsAnyTier(item: MediaItem, tiers: IntArray = ALL_TIERS_DESC): Boolean =
            containsAnyTierForMedia(item.volume, item.id, item.dateModified, tiers, item.dateTaken)

        companion object {
            val EMPTY = V2KeyIndex(emptySet(), needsDiskFallback = false)
            internal val ALL_TIERS_DESC = intArrayOf(512, 384, 256, 192, 128, 96)
        }
    }

    /** 双向卷别名（兼容 `external_primary` / `external` / 空字符串历史键，纯 JVM 无 Android 依赖） */
    internal fun aliasVolumesFor(volume: String): Array<String> = when {
        volume.isBlank() -> ALIAS_FOR_BLANK
        volume == VOLUME_EXTERNAL_PRIMARY -> ALIAS_FOR_PRIMARY
        volume == VOLUME_EXTERNAL -> ALIAS_FOR_EXTERNAL
        else -> EMPTY_STR_ARRAY
    }

    /** `local` 全盘扫描项双向 mtime 别名（兼容 `FullScanner.toMediaItem` 默认 0L、秒级与毫秒级历史键） */
    internal fun aliasLocalMtimesFor(dateModified: Long, dateTakenMs: Long = 0L): LongArray {
        val out = LongArray(4)
        var n = 0
        fun addUnique(v: Long) {
            if (v == dateModified) return
            for (i in 0 until n) if (out[i] == v) return
            if (n < out.size) out[n++] = v
        }
        if (dateModified != 0L) addUnique(0L)
        if (dateModified == 0L && dateTakenMs > 0L) {
            addUnique(dateTakenMs / 1000L)
            addUnique(dateTakenMs)
        } else if (dateModified > MILLIS_THRESHOLD) {
            addUnique(dateModified / 1000L)
        } else if (dateModified > 0L) {
            addUnique(dateModified * 1000L)
        }
        return if (n == 0) EMPTY_LONG_ARRAY else out.copyOf(n)
    }

    private val EMPTY_STR_ARRAY = emptyArray<String>()
    private val EMPTY_LONG_ARRAY = LongArray(0)
    private val ALIAS_FOR_BLANK = arrayOf(VOLUME_EXTERNAL_PRIMARY, VOLUME_EXTERNAL)
    private val ALIAS_FOR_PRIMARY = arrayOf(VOLUME_EXTERNAL, "")
    private val ALIAS_FOR_EXTERNAL = arrayOf(VOLUME_EXTERNAL_PRIMARY, "")

    /**
     * 持久化金字塔缩略图根目录：`noBackupFilesDir/thumbs_v3`。
     *
     * 为什么绝不能放在 `cacheDir`：Android 系统低存储清理、部分厂商「手机管家」一键清理以及部分 OEM
     * 覆盖安装/升级流程会直接清空 `cacheDir`，导致用户预生成的万级缩略图在升级后全部丢失。
     * `noBackupFilesDir` 属于受保护的应用私有持久目录：升级、重启与系统清缓存均不会清除，且天然不参与云备份。
     */
    fun rootDir(context: Context): File {
        val appCtx = context.applicationContext ?: context
        if (cachedAppCtx === appCtx) {
            cachedRootDir?.let { return it }
        }
        return initDirCache(appCtx).first
    }

    /** Coil 3 持久化单档缩略图目录：`noBackupFilesDir/thumbs_v2`（同受持久化保护） */
    fun v2RootDir(context: Context): File {
        val appCtx = context.applicationContext ?: context
        if (cachedAppCtx === appCtx) {
            cachedV2Dir?.let { return it }
        }
        return initDirCache(appCtx).second
    }

    private fun initDirCache(appCtx: Context): Pair<File, File> {
        val base = persistentBaseDir(appCtx)
        val root = File(base, DIR_NAME)
        val v2 = File(base, V2_DIR_NAME)
        val shards = Array(256) { i ->
            val h = charArrayOf(HEX_CHARS[i ushr 4], HEX_CHARS[i and 0x0F])
            File(root, String(h))
        }
        cachedRootDir = root
        cachedV2Dir = v2
        cachedShardDirs = shards
        cachedAppCtx = appCtx
        return root to v2
    }

    private fun shardDirFor(context: Context, shardIdx: Int): File {
        val appCtx = context.applicationContext ?: context
        if (cachedAppCtx === appCtx) {
            cachedShardDirs?.let { return it[shardIdx and 0xFF] }
        }
        initDirCache(appCtx)
        return cachedShardDirs!![shardIdx and 0xFF]
    }

    private fun persistentBaseDir(context: Context): File {
        val appCtx = context.applicationContext ?: context
        return runCatching { appCtx.noBackupFilesDir }.getOrNull() ?: appCtx.filesDir
    }

    /**
     * 无损迁徙旧版 `cacheDir/thumbs_v3` 与 `cacheDir/thumbs_v2` 到 `noBackupFilesDir`（<1ms 原子 rename）：
     * - 绝不删除任何有效缩略图；
     * - 目标目录不存在时直接同分区原子 `renameTo`（零拷贝、毫秒级完成）；
     * - 若新旧目录同时存在，将旧目录中目标缺失的 `.pyr` 文件逐个迁入新目录，保留 100% 已有缩略图。
     */
    fun migrateLegacyCacheDirsIfNeeded(context: Context) {
        if (!migratedLegacy.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        val baseDir = persistentBaseDir(appCtx)
        if (!baseDir.exists()) baseDir.mkdirs()
        migrateOneDirNonDestructive(File(appCtx.cacheDir, DIR_NAME), File(baseDir, DIR_NAME), mergePyrFiles = true)
        migrateOneDirNonDestructive(File(appCtx.cacheDir, V2_DIR_NAME), File(baseDir, V2_DIR_NAME), mergePyrFiles = false)
    }

    internal fun migrateOneDirNonDestructive(legacyDir: File, targetDir: File, mergePyrFiles: Boolean): Int {
        if (!legacyDir.isDirectory || legacyDir.canonicalPath == targetDir.canonicalPath) return 0
        if (!targetDir.exists()) {
            targetDir.parentFile?.mkdirs()
            if (legacyDir.renameTo(targetDir)) {
                runCatching { AppLog.i("[ThumbPyr] 已无损原子迁移缩略图目录：${legacyDir.path} -> ${targetDir.path}") }
                return 1
            }
        }
        if (!mergePyrFiles) return 0
        var moved = 0
        runCatching {
            legacyDir.listFiles()?.forEach { shard ->
                if (!shard.isDirectory) return@forEach
                val dstShard = File(targetDir, shard.name)
                if (!dstShard.exists()) {
                    if (shard.renameTo(dstShard)) {
                        moved++
                        return@forEach
                    }
                    dstShard.mkdirs()
                }
                shard.listFiles()?.forEach { f ->
                    if (!f.isFile || !f.name.endsWith(".pyr")) return@forEach
                    val dstFile = File(dstShard, f.name)
                    if (!dstFile.exists() && f.renameTo(dstFile)) {
                        moved++
                    }
                }
                if (shard.listFiles().isNullOrEmpty()) shard.delete()
            }
            if (legacyDir.listFiles().isNullOrEmpty()) legacyDir.delete()
        }
        if (moved > 0) {
            runCatching { AppLog.i("[ThumbPyr] 已无损合并旧目录缩略图：$moved 项 (${legacyDir.name})") }
        }
        return moved
    }

    fun mediaKey(item: MediaItem): String = "v3:${item.volume}:${item.id}:${item.dateModified}"

    /** 从既有 `th:v2:<volume>:<id>:<dateModified>:<bucket>` 键零开销还原 `v3:<volume>:<id>:<dateModified>` */
    fun mediaKeyFromCacheKey(cacheKey: String): String? {
        if (!cacheKey.startsWith("th:v2:")) return null
        val lastColon = cacheKey.lastIndexOf(':')
        if (lastColon <= 6) return null
        return "v3:" + cacheKey.substring(6, lastColon)
    }

    /**
     * 纯算法计算动态磁盘预算（防 32/64 位整型溢出、防重启收缩棘轮、支撑 8–10 万+ 照片全量持久化）：
     * - 将「当前可用空间 + 缩略图已占空间」视为统一可分配池 `totalPool`，彻底消除重启后预算越缩越小的棘轮 Bug；
     * - 最高允许使用 `totalPool` 的 75%（硬上限 32 GiB），同时始终为系统保留 `min(1 GiB, totalPool / 4)` 安全余量；
     * - 8 万张三档金字塔仅需 ~3.0 GB，即使 256GB 手机仅剩 6–8 GB 也能 100% 完整持久存储不触发淘汰！
     */
    internal fun computeMaxBytes(availBytes: Long, existingBytes: Long = 0L): Long {
        val safeAvail = availBytes.coerceAtLeast(0L)
        val safeExisting = existingBytes.coerceAtLeast(0L)
        val totalPool = if (Long.MAX_VALUE - safeAvail < safeExisting) Long.MAX_VALUE else safeAvail + safeExisting
        if (totalPool <= 0L) return 0L
        val reserve = minOf(OS_FREE_RESERVE_BYTES, totalPool / 4L)
        val safeCeiling = (totalPool - reserve).coerceAtLeast(0L)
        // 先除后乘，彻底杜绝 64 位 Long 溢出（即使 totalPool == Long.MAX_VALUE）
        val share75 = (totalPool / 100L) * 75L + ((totalPool % 100L) * 75L) / 100L
        val raw = minOf(share75, safeCeiling, HARD_MAX_BYTES)
        return if (safeCeiling >= MIN_FLOOR_BYTES) {
            raw.coerceAtLeast(MIN_FLOOR_BYTES)
        } else {
            raw.coerceAtLeast(0L)
        }
    }

    /** 实时读取缩略图所在分区的可用磁盘字节数 */
    fun availableDiskBytes(context: Context): Long {
        val statDir = persistentBaseDir(context).apply { if (!exists()) mkdirs() }
        return runCatching { android.os.StatFs(statDir.path).availableBytes }.getOrDefault(-1L)
    }

    /** 计算动态磁盘预算（含已占用缩略图空间与 1 GiB 系统余量保护，30s 刷新避免冻结陈旧值） */
    fun maxBytes(context: Context, forceRefresh: Boolean = false, existingBytesOverride: Long = -1L): Long {
        val now = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L)
        val cur = cachedMaxBytes
        if (!forceRefresh && cur > 0L && existingBytesOverride < 0L && (now - cachedMaxBytesAtMs) < MAX_BYTES_CACHE_TTL_MS) {
            return cur
        }
        val availBytes = availableDiskBytes(context).let {
            if (it >= 0L) it else 4L * 1024L * 1024L * 1024L
        }
        val existing = if (existingBytesOverride >= 0L) existingBytesOverride else trackedBytes.get().coerceAtLeast(0L)
        val computed = computeMaxBytes(availBytes, existing)
        cachedMaxBytes = computed
        cachedMaxBytesAtMs = now
        return computed
    }

    /** 标记一键预生成会话开始/结束：预生成期间严禁触发边写边删的后台 LRU 淘汰 */
    internal fun beginPrebuildSession() {
        prebuildInProgress.set(true)
    }

    internal fun endPrebuildSession() {
        prebuildInProgress.set(false)
    }

    internal fun isPrebuildInProgress(): Boolean = prebuildInProgress.get()

    internal fun isOutOfSpaceError(t: Throwable?): Boolean {
        var cur: Throwable? = t
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur is android.system.ErrnoException) {
                if (cur.errno == OsConstants.ENOSPC || cur.errno == OsConstants.EDQUOT) return true
            }
            val msg = cur.message?.lowercase(Locale.US).orEmpty()
            if (msg.contains("enospc") || msg.contains("no space left") || msg.contains("not enough space") || msg.contains("disk full")) {
                return true
            }
            cur = cur.cause
            depth++
        }
        return false
    }

    /** 预创建全部 256 个分桶目录（在预生成启动时调一次，彻底消除热路径 mkdirs()） */
    fun ensureAllShards(context: Context) {
        val root = rootDir(context)
        if (!root.exists()) root.mkdirs()
        for (i in 0 until 256) {
            val h = charArrayOf(HEX_CHARS[i ushr 4], HEX_CHARS[i and 0x0F])
            val dir = File(root, String(h))
            if (dir.isDirectory || dir.mkdirs() || dir.isDirectory) {
                shardReady[i] = true
            }
        }
    }

    /** O(1) 无锁存在性检测（单次 stat()，要求文件有效大于 68B 头，跳过速度破万张/秒） */
    fun exists(context: Context, item: MediaItem): Boolean =
        existsByMediaKey(context, mediaKey(item))

    fun existsByMediaKey(context: Context, mediaKey: String): Boolean {
        val f = fileForMediaKey(context, mediaKey)
        return f.isFile && f.length() > HEADER_SIZE
    }

    /**
     * 兼容双向 volume 规范化（`external_primary` ↔ `external` ↔ 空）与 `local` 扫描项 `dateModified`（0 / 秒 / 毫秒）
     * 历史键的 O(1) 查重；传入 [v3Index] 时，所有别名探测零多余 `stat()` 系统调用，主 key 始终实时校验磁盘避免并发漏判。
     */
    fun existsWithAliases(context: Context, item: MediaItem, v3Index: V3KeyIndex? = null): Boolean {
        val primaryKey = mediaKey(item)
        if (existsByMediaKey(context, primaryKey)) return true
        // 若已知 thumbs_v3 目录下当前为空，直接跳过全部别名 stat()
        if (v3Index != null && v3Index.isEmpty) return false
        return existsAliasOnly(
            volume = item.volume,
            id = item.id,
            dateModified = item.dateModified,
            dateTakenMs = item.dateTaken,
            v3Index = v3Index
        ) { key -> existsByMediaKey(context, key) }
    }

    internal fun existsWithAliasesInDir(
        root: File,
        volume: String,
        id: Long,
        dateModified: Long,
        dateTakenMs: Long = 0L,
        v3Index: V3KeyIndex? = null
    ): Boolean {
        val primaryKey = "v3:$volume:$id:$dateModified"
        if (existsInDir(root, primaryKey)) return true
        if (v3Index != null && v3Index.isEmpty) return false
        return existsAliasOnly(volume, id, dateModified, dateTakenMs, v3Index) { key ->
            existsInDir(root, key)
        }
    }

    private inline fun existsAliasOnly(
        volume: String,
        id: Long,
        dateModified: Long,
        dateTakenMs: Long,
        v3Index: V3KeyIndex?,
        checkKey: (String) -> Boolean
    ): Boolean {
        for (aliasVol in aliasVolumesFor(volume)) {
            val key = "v3:$aliasVol:$id:$dateModified"
            if ((v3Index == null || v3Index.containsMediaKey(key)) && checkKey(key)) return true
        }
        if (volume == VOLUME_LOCAL) {
            for (aliasMtime in aliasLocalMtimesFor(dateModified, dateTakenMs)) {
                val key = "v3:local:$id:$aliasMtime"
                if ((v3Index == null || v3Index.containsMediaKey(key)) && checkKey(key)) return true
            }
        } else if (dateModified > MILLIS_THRESHOLD) {
            val key = "v3:$volume:$id:${dateModified / 1000L}"
            if ((v3Index == null || v3Index.containsMediaKey(key)) && checkKey(key)) return true
        }
        return false
    }

    internal fun existsInDir(root: File, mediaKey: String): Boolean {
        val f = fileInDir(root, mediaKey)
        return f.isFile && f.length() > HEADER_SIZE
    }

    /** 扫描 256 个分桶目录构建 `thumbs_v3` 无锁内存文件名索引（仅 256 次 `dir.list()`，零 per-file `stat()`） */
    fun buildV3KeyIndex(context: Context): V3KeyIndex =
        buildV3KeyIndexFromDir(rootDir(context))

    internal fun buildV3KeyIndexFromDir(root: File): V3KeyIndex {
        if (!root.isDirectory) return V3KeyIndex.EMPTY
        val hashes = HashSet<String>(4096)
        runCatching {
            val shards = root.listFiles() ?: return@runCatching
            for (shard in shards) {
                if (!shard.isDirectory) continue
                val names = shard.list() ?: continue
                for (name in names) {
                    if (name.length == 36 && name.endsWith(".pyr")) {
                        hashes.add(name.substring(0, 32))
                    }
                }
            }
        }
        return if (hashes.isEmpty()) V3KeyIndex.EMPTY else V3KeyIndex(hashes)
    }

    /** 扫描 `noBackupFilesDir/thumbs_v2`（含未合并遗留 `cacheDir/thumbs_v2`）构建无锁内存查重索引（供 ThumbPrebuilder 100% 跳过已加载缩略图） */
    fun buildV2KeyIndex(context: Context): V2KeyIndex {
        val appCtx = context.applicationContext ?: context
        val primary = v2RootDir(appCtx)
        val legacy = File(appCtx.cacheDir, V2_DIR_NAME)
        val dirs = if (legacy.isDirectory && runCatching { legacy.canonicalPath != primary.canonicalPath }.getOrDefault(false)) {
            listOf(primary, legacy)
        } else {
            listOf(primary)
        }
        return buildV2KeyIndexFromDirs(dirs)
    }

    internal fun buildV2KeyIndexFromDir(v2Dir: File): V2KeyIndex =
        buildV2KeyIndexFromDirs(listOf(v2Dir))

    internal fun buildV2KeyIndexFromDirs(v2Dirs: List<File>): V2KeyIndex {
        val stems = HashSet<String>(1024)
        var nonStandard = false
        for (v2Dir in v2Dirs) {
            if (!v2Dir.isDirectory) continue
            runCatching {
                val files = v2Dir.listFiles() ?: return@runCatching
                for (f in files) {
                    if (!f.isFile) continue
                    val name = f.name
                    if (name.startsWith("journal") || name.endsWith(".tmp")) continue
                    if (name.endsWith(".1")) {
                        val stem = name.substring(0, name.length - 2)
                        if (stem.length == 64 && f.length() > 0L) {
                            stems.add(stem.lowercase(Locale.US))
                        } else if (f.length() > 0L) {
                            nonStandard = true
                        }
                    } else if (!name.endsWith(".0")) {
                        nonStandard = true
                    }
                }
            }
        }
        return if (stems.isEmpty() && !nonStandard) V2KeyIndex.EMPTY else V2KeyIndex(stems, nonStandard)
    }

    /**
     * 100% 无锁原子写入单文件多档金字塔（每张图仅 1 次连续 write + 1 次原子 renameTo）。
     * @param entries 1..6 组 `(tier, compressedBytes)`（按档位降序）
     */
    fun writePyramid(context: Context, item: MediaItem, entries: List<Pair<Int, ByteArray>>): Boolean {
        if (entries.isEmpty()) return false
        val count = minOf(entries.size, MAX_SLOTS)
        var payloadLen = 0
        for (i in 0 until count) payloadLen += entries[i].second.size
        if (payloadLen <= 0) return false

        val totalLen = HEADER_SIZE + payloadLen
        var buf = tlWriteBuf.get()!!
        if (buf.size < totalLen) {
            buf = ByteArray(maxOf(totalLen, buf.size * 2))
            if (buf.size <= MAX_POOLED_WRITE_BUF) tlWriteBuf.set(buf)
        }

        // 拼装 68B Big-Endian 定长头 + 连续字节块
        writeHeaderPrefix(buf, count)
        var dataOff = HEADER_SIZE
        for (i in 0 until MAX_SLOTS) {
            val slotOff = 8 + i * SLOT_SIZE
            if (i < count) {
                val (tier, bytes) = entries[i]
                putU16(buf, slotOff, tier)
                putU32(buf, slotOff + 2, dataOff)
                putU32(buf, slotOff + 6, bytes.size)
                System.arraycopy(bytes, 0, buf, dataOff, bytes.size)
                dataOff += bytes.size
            } else {
                for (z in 0 until SLOT_SIZE) buf[slotOff + z] = 0
            }
        }
        return writeBufferAtomic(context, mediaKey(item), buf, totalLen)
    }

    /**
     * 零拷贝原子写入金字塔：直接从预生成线程的连续复用压缩缓冲切片拼装 68B 头与负载，
     * 彻底消除每张图 3–6 次 `baos.toByteArray()` 堆分配与 GC 抖动。
     */
    fun writePyramidFromBuffer(
        context: Context,
        item: MediaItem,
        tiers: IntArray,
        offsets: IntArray,
        lengths: IntArray,
        count: Int,
        payloadBuf: ByteArray
    ): Boolean = writePyramidFromBufferResult(context, item, tiers, offsets, lengths, count, payloadBuf) == WriteResult.OK

    internal fun writePyramidFromBufferResult(
        context: Context,
        item: MediaItem,
        tiers: IntArray,
        offsets: IntArray,
        lengths: IntArray,
        count: Int,
        payloadBuf: ByteArray
    ): WriteResult {
        val n = minOf(count, MAX_SLOTS)
        if (n <= 0) return WriteResult.IO_ERROR
        var payloadLen = 0
        for (i in 0 until n) {
            if (lengths[i] <= 0) return WriteResult.IO_ERROR
            payloadLen += lengths[i]
        }
        val totalLen = HEADER_SIZE + payloadLen
        var buf = tlWriteBuf.get()!!
        if (buf.size < totalLen) {
            buf = ByteArray(maxOf(totalLen, buf.size * 2))
            if (buf.size <= MAX_POOLED_WRITE_BUF) tlWriteBuf.set(buf)
        }
        writeHeaderPrefix(buf, n)
        var dataOff = HEADER_SIZE
        for (i in 0 until MAX_SLOTS) {
            val slotOff = 8 + i * SLOT_SIZE
            if (i < n) {
                val len = lengths[i]
                putU16(buf, slotOff, tiers[i])
                putU32(buf, slotOff + 2, dataOff)
                putU32(buf, slotOff + 6, len)
                System.arraycopy(payloadBuf, offsets[i], buf, dataOff, len)
                dataOff += len
            } else {
                for (z in 0 until SLOT_SIZE) buf[slotOff + z] = 0
            }
        }
        return writeBufferAtomicResult(context, mediaKey(item), buf, totalLen)
    }

    /**
     * 浏览路径统一写入/升级 `thumbs_v3`（100% 无锁）：
     * - 若该媒体尚无 `.pyr`：单次原子写入单档 `.pyr`；
     * - 若已有 `.pyr` 且已含 `>= tier` 档位：直接跳过不降级覆盖；
     * - 若已有 `.pyr` 仅含更低档位：无损合并新档位与既有低档位并原子替换。
     */
    fun writeSingleOrUpgradeTierByMediaKey(
        context: Context,
        mediaKey: String,
        tier: Int,
        compressedBytes: ByteArray,
        length: Int
    ): Boolean {
        if (tier <= 0 || length <= 0 || length > compressedBytes.size) return false
        val target = fileForMediaKey(context, mediaKey)
        // 检查是否已有更高/同档位
        val existingLower = ArrayList<Pair<Int, ByteArray>>(MAX_SLOTS - 1)
        if (target.isFile && target.length() > HEADER_SIZE) {
            val skipWrite = runCatching {
                val hdr = tlHeaderBuf.get()!!
                RandomAccessFile(target, "r").use { raf ->
                    val fileLen = raf.length()
                    if (fileLen <= HEADER_SIZE) return@use false
                    raf.readFully(hdr, 0, HEADER_SIZE)
                    if (hdr[0] != 'A'.code.toByte() || hdr[1] != 'P'.code.toByte() ||
                        hdr[2] != 'Y'.code.toByte() || hdr[3] != 'R'.code.toByte()
                    ) return@use false
                    val ver = getU16(hdr, 4)
                    val cnt = getU16(hdr, 6)
                    if (ver != FORMAT_VERSION || cnt !in 1..MAX_SLOTS) return@use false
                    for (i in 0 until cnt) {
                        val sOff = 8 + i * SLOT_SIZE
                        val t = getU16(hdr, sOff)
                        val off = getU32(hdr, sOff + 2)
                        val len = getU32(hdr, sOff + 6)
                        if (t <= 0 || off < HEADER_SIZE || len <= 0 || len > MAX_TIER_BYTES || off.toLong() + len.toLong() > fileLen) {
                            continue
                        }
                        if (t >= tier) return@use true
                        if (existingLower.size < MAX_SLOTS - 1) {
                            val copy = ByteArray(len)
                            raf.seek(off.toLong())
                            raf.readFully(copy, 0, len)
                            existingLower.add(t to copy)
                        }
                    }
                    false
                }
            }.getOrDefault(false)
            if (skipWrite) return true
        }
        val count = 1 + existingLower.size
        var payloadLen = length
        for ((_, b) in existingLower) payloadLen += b.size
        val totalLen = HEADER_SIZE + payloadLen
        var buf = tlWriteBuf.get()!!
        if (buf.size < totalLen) {
            buf = ByteArray(maxOf(totalLen, buf.size * 2))
            if (buf.size <= MAX_POOLED_WRITE_BUF) tlWriteBuf.set(buf)
        }
        writeHeaderPrefix(buf, count)
        var dataOff = HEADER_SIZE
        // Slot 0: new highest tier
        putU16(buf, 8, tier)
        putU32(buf, 10, dataOff)
        putU32(buf, 14, length)
        System.arraycopy(compressedBytes, 0, buf, dataOff, length)
        dataOff += length
        for (i in 1 until MAX_SLOTS) {
            val slotOff = 8 + i * SLOT_SIZE
            if (i - 1 < existingLower.size) {
                val (et, eb) = existingLower[i - 1]
                putU16(buf, slotOff, et)
                putU32(buf, slotOff + 2, dataOff)
                putU32(buf, slotOff + 6, eb.size)
                System.arraycopy(eb, 0, buf, dataOff, eb.size)
                dataOff += eb.size
            } else {
                for (z in 0 until SLOT_SIZE) buf[slotOff + z] = 0
            }
        }
        return writeBufferAtomic(context, mediaKey, buf, totalLen)
    }

    internal fun writePyramidToDir(
        root: File,
        mediaKey: String,
        entries: List<Pair<Int, ByteArray>>
    ): Boolean {
        if (entries.isEmpty()) return false
        val count = minOf(entries.size, MAX_SLOTS)
        var payloadLen = 0
        for (i in 0 until count) payloadLen += entries[i].second.size
        if (payloadLen <= 0) return false
        val totalLen = HEADER_SIZE + payloadLen
        val buf = ByteArray(totalLen)
        writeHeaderPrefix(buf, count)
        var dataOff = HEADER_SIZE
        for (i in 0 until MAX_SLOTS) {
            val slotOff = 8 + i * SLOT_SIZE
            if (i < count) {
                val (tier, bytes) = entries[i]
                putU16(buf, slotOff, tier)
                putU32(buf, slotOff + 2, dataOff)
                putU32(buf, slotOff + 6, bytes.size)
                System.arraycopy(bytes, 0, buf, dataOff, bytes.size)
                dataOff += bytes.size
            }
        }
        val target = fileInDir(root, mediaKey)
        val dir = target.parentFile ?: return false
        if (!dir.isDirectory) dir.mkdirs()
        val tmp = File(dir, "${target.name}.${Thread.currentThread().id}.tmp")
        return try {
            FileOutputStream(tmp).use { it.write(buf, 0, totalLen) }
            var renamed = tmp.renameTo(target)
            if (!renamed) {
                if (target.exists()) target.delete()
                renamed = tmp.renameTo(target)
            }
            if (!renamed) runCatching { tmp.delete() }
            renamed
        } catch (_: Throwable) {
            runCatching { tmp.delete() }
            false
        }
    }

    private fun writeHeaderPrefix(buf: ByteArray, count: Int) {
        buf[0] = 'A'.code.toByte()
        buf[1] = 'P'.code.toByte()
        buf[2] = 'Y'.code.toByte()
        buf[3] = 'R'.code.toByte()
        putU16(buf, 4, FORMAT_VERSION)
        putU16(buf, 6, count)
    }

    private fun writeBufferAtomic(context: Context, mediaKey: String, buf: ByteArray, totalLen: Int): Boolean =
        writeBufferAtomicResult(context, mediaKey, buf, totalLen) == WriteResult.OK

    private fun writeBufferAtomicResult(context: Context, mediaKey: String, buf: ByteArray, totalLen: Int): WriteResult {
        val hex = hash32(mediaKey)
        val shardIdx = ((hexDigit(hex[0]) shl 4) or hexDigit(hex[1])) and 0xFF
        val dir = shardDirFor(context, shardIdx)
        if (!shardReady[shardIdx]) {
            if (dir.isDirectory || dir.mkdirs() || dir.isDirectory) shardReady[shardIdx] = true
        }
        val target = File(dir, "$hex.pyr")
        val tmp = File(dir, "$hex.${Thread.currentThread().id}.tmp")
        val prevLen = if (target.isFile) target.length() else 0L

        return try {
            try {
                FileOutputStream(tmp).use { out -> out.write(buf, 0, totalLen) }
            } catch (_: java.io.FileNotFoundException) {
                dir.mkdirs()
                shardReady[shardIdx] = dir.isDirectory
                FileOutputStream(tmp).use { out -> out.write(buf, 0, totalLen) }
            }
            var renamed = tmp.renameTo(target)
            if (!renamed) {
                if (target.exists()) target.delete()
                renamed = tmp.renameTo(target)
            }
            if (!renamed) {
                runCatching { tmp.delete() }
                return WriteResult.IO_ERROR
            }
            ThumbStats.written()
            val delta = (totalLen.toLong() - prevLen)
            val curTotal = if (delta != 0L) trackedBytes.addAndGet(delta).coerceAtLeast(0L) else trackedBytes.get()
            // 预生成期间绝不边写边淘汰刚生成的缩略图（空间不足由预生成看门狗与 ENOSPC 明确感知并中止）
            if (!prebuildInProgress.get() && curTotal > maxBytes(context)) {
                evictIfNeededAsync(context)
            }
            WriteResult.OK
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            if (isOutOfSpaceError(t)) WriteResult.NO_SPACE else WriteResult.IO_ERROR
        }
    }

    /** 纯算法档位选择：精确命中 → 最近更高档（自动算 2 的幂 IDCT inSampleSize）→ 仅允许时降级最高可用档 */
    internal fun selectTierSlot(
        tiers: IntArray,
        count: Int,
        requestedTier: Int,
        allowLowerFallback: Boolean
    ): TierSelection? {
        var bestHigherIdx = -1
        var bestHigherTier = Int.MAX_VALUE
        var highestIdx = -1
        var highestTier = -1
        val req = requestedTier.coerceAtLeast(1)
        for (i in 0 until minOf(count, tiers.size)) {
            val t = tiers[i]
            if (t <= 0) continue
            if (t == req) {
                return TierSelection(slotIndex = i, tier = t, inSampleSize = 1)
            }
            if (t > req && t < bestHigherTier) {
                bestHigherTier = t
                bestHigherIdx = i
            }
            if (t > highestTier) {
                highestTier = t
                highestIdx = i
            }
        }
        if (bestHigherIdx >= 0) {
            var sample = 1
            while (bestHigherTier / (sample * 2) >= req) {
                sample *= 2
            }
            return TierSelection(slotIndex = bestHigherIdx, tier = bestHigherTier, inSampleSize = sample)
        }
        if (allowLowerFallback && highestIdx >= 0) {
            return TierSelection(slotIndex = highestIdx, tier = highestTier, inSampleSize = 1)
        }
        return null
    }

    /** 100% 无锁 O(1) 局部读取指定档位（精确命中 → 最近更高档；[allowLowerFallback]=true 时允许回退更低档用于大图第 0 帧占位） */
    fun readTier(
        context: Context,
        item: MediaItem,
        requestedTier: Int,
        allowLowerFallback: Boolean = false
    ): Bitmap? = readTierByMediaKey(context, mediaKey(item), requestedTier, allowLowerFallback)

    /** 兼容 volume / local mtime 别名键的 O(1) 读取（主 key 命中零额外开销） */
    fun readTierWithAliases(
        context: Context,
        item: MediaItem,
        requestedTier: Int,
        allowLowerFallback: Boolean = false
    ): Bitmap? {
        readTierByMediaKey(context, mediaKey(item), requestedTier, allowLowerFallback)?.let { return it }
        for (aliasVol in aliasVolumesFor(item.volume)) {
            readTierByMediaKey(context, "v3:$aliasVol:${item.id}:${item.dateModified}", requestedTier, allowLowerFallback)?.let { return it }
        }
        if (item.volume == VOLUME_LOCAL) {
            for (aliasMtime in aliasLocalMtimesFor(item.dateModified, item.dateTaken)) {
                readTierByMediaKey(context, "v3:local:${item.id}:$aliasMtime", requestedTier, allowLowerFallback)?.let { return it }
            }
        } else if (item.dateModified > MILLIS_THRESHOLD) {
            readTierByMediaKey(context, "v3:${item.volume}:${item.id}:${item.dateModified / 1000L}", requestedTier, allowLowerFallback)?.let { return it }
        }
        return null
    }

    fun readTierByMediaKey(
        context: Context,
        mediaKey: String,
        requestedTier: Int,
        allowLowerFallback: Boolean = false
    ): Bitmap? {
        val file = fileForMediaKey(context, mediaKey)
        if (!file.isFile) return null
        val header = tlHeaderBuf.get()!!
        val payload: ByteArray
        try {
            RandomAccessFile(file, "r").use { raf ->
                val fileLen = raf.length()
                if (fileLen <= HEADER_SIZE) {
                    runCatching { file.delete() }
                    return null
                }
                raf.readFully(header, 0, HEADER_SIZE)
                if (header[0] != 'A'.code.toByte() || header[1] != 'P'.code.toByte() ||
                    header[2] != 'Y'.code.toByte() || header[3] != 'R'.code.toByte()
                ) {
                    runCatching { file.delete() }
                    return null
                }
                val version = getU16(header, 4)
                val count = getU16(header, 6)
                if (version != FORMAT_VERSION || count !in 1..MAX_SLOTS) {
                    runCatching { file.delete() }
                    return null
                }
                val slotTiers = tlSlotTiers.get()!!
                val slotOffs = tlSlotOffs.get()!!
                val slotLens = tlSlotLens.get()!!
                for (i in 0 until count) {
                    val sOff = 8 + i * SLOT_SIZE
                    val t = getU16(header, sOff)
                    val off = getU32(header, sOff + 2)
                    val len = getU32(header, sOff + 6)
                    if (t > 0 && off >= HEADER_SIZE && len > 0 && len <= MAX_TIER_BYTES && off.toLong() + len.toLong() <= fileLen) {
                        slotTiers[i] = t
                        slotOffs[i] = off
                        slotLens[i] = len
                    } else {
                        slotTiers[i] = 0
                        slotOffs[i] = 0
                        slotLens[i] = 0
                    }
                }
                val sel = selectTierSlot(slotTiers, count, requestedTier, allowLowerFallback) ?: return null
                val finalOff = slotOffs[sel.slotIndex]
                val finalLen = slotLens[sel.slotIndex]
                if (finalOff < HEADER_SIZE || finalLen <= 0) return null
                var buf = tlReadBuf.get()!!
                if (buf.size < finalLen) {
                    buf = ByteArray(finalLen)
                    if (finalLen <= MAX_POOLED_READ_BUF) {
                        tlReadBuf.set(buf)
                    }
                }
                payload = buf
                raf.seek(finalOff.toLong())
                raf.readFully(payload, 0, finalLen)
                val opts = tlDecodeOpts.get()!!
                opts.inSampleSize = sel.inSampleSize
                opts.inPreferredConfig = Bitmap.Config.RGB_565
                opts.inTempStorage = ThumbnailFetcher.decodeTempStorage.get()
                return runCatching { BitmapFactory.decodeByteArray(payload, 0, finalLen, opts) }.getOrNull()
            }
        } catch (_: Throwable) {
            return null
        }
    }

    /** 启动扫描：清理上次未删完的 .trash-* 与残留 .tmp、初始化总字节追踪并打印日志 */
    fun initAndScan(context: Context) {
        sweepLeftoverTrashDirsAsync(context)
        val root = rootDir(context)
        if (!root.exists()) {
            trackedBytes.set(0L)
            val cap = maxBytes(context, forceRefresh = true, existingBytesOverride = 0L)
            AppLog.i("[ThumbPyr] thumbs_v3 现有 0 个金字塔文件 0MB (cap=${cap / 1024 / 1024}MB)")
            return
        }
        var files = 0
        var bytes = 0L
        val nowWall = System.currentTimeMillis()
        runCatching {
            root.walkTopDown().forEach { f ->
                if (!f.isFile) return@forEach
                if (f.name.endsWith(".tmp")) {
                    if (!prebuildInProgress.get() || nowWall - f.lastModified() > STALE_TMP_AGE_MS) {
                        runCatching { f.delete() }
                    }
                } else if (f.name.endsWith(".pyr")) {
                    files++
                    bytes += f.length()
                }
            }
        }
        trackedBytes.set(bytes)
        val cap = maxBytes(context, forceRefresh = true, existingBytesOverride = bytes)
        AppLog.i("[ThumbPyr] thumbs_v3 现有 $files 个金字塔文件 ${bytes / 1024 / 1024}MB (cap=${cap / 1024 / 1024}MB)")
        if (!prebuildInProgress.get() && bytes > cap) evictIfNeededAsync(context)
    }

    /** 统计 thumbs_v3 真实磁盘字节数 */
    fun dirSizeBytes(context: Context): Long {
        val root = rootDir(context)
        if (!root.exists()) return 0L
        var bytes = 0L
        runCatching {
            root.walkTopDown().forEach { f ->
                if (f.isFile && f.name.endsWith(".pyr")) bytes += f.length()
            }
        }
        trackedBytes.set(bytes)
        return bytes
    }

    /**
     * 统计应用本地缩略图总占用（`noBackupFilesDir/thumbs_v3` + `noBackupFilesDir/thumbs_v2` + 未迁移遗留缓存）：
     * - `thumbs_v3` 按 `.pyr` 文件计数并同步更新 `trackedBytes`；
     * - `thumbs_v2` 排除 Coil `journal*` 元数据文件，并按 key 名前缀去重（`.0`/`.1` 计为 1 条）；
     * - 绝不扫描原图、`vault_tmp`、`avif_tiles` 或数据库。
     */
    fun stats(context: Context): ThumbCacheStats {
        val appCtx = context.applicationContext
        var v3Files = 0
        var v3Bytes = 0L
        val v3Dir = rootDir(appCtx)
        if (v3Dir.isDirectory) {
            runCatching {
                v3Dir.walkTopDown().forEach { f ->
                    if (f.isFile && f.name.endsWith(".pyr")) {
                        v3Files++
                        v3Bytes += f.length()
                    }
                }
            }
        }
        trackedBytes.set(v3Bytes)

        var v2Bytes = 0L
        val v2Keys = HashSet<String>()
        val v2Dir = v2RootDir(appCtx)
        if (v2Dir.isDirectory) {
            runCatching {
                v2Dir.walkTopDown().forEach { f ->
                    if (!f.isFile) return@forEach
                    val name = f.name
                    if (name.startsWith("journal")) return@forEach
                    v2Bytes += f.length()
                    v2Keys.add(name.substringBeforeLast('.', name))
                }
            }
        }

        var legacyFiles = 0
        var legacyBytes = 0L
        val legacyDirs = listOf(
            File(appCtx.cacheDir, "thumbs_v1"),
            File(appCtx.cacheDir, "thumb_cache"),
            File(appCtx.cacheDir, V2_DIR_NAME),
            File(appCtx.cacheDir, DIR_NAME)
        )
        for (dir in legacyDirs) {
            if (!dir.isDirectory) continue
            runCatching {
                if (dir.canonicalPath == v3Dir.canonicalPath || dir.canonicalPath == v2Dir.canonicalPath) return@runCatching
                dir.walkTopDown().forEach { f ->
                    if (f.isFile && !f.name.startsWith("journal")) {
                        legacyFiles++
                        legacyBytes += f.length()
                    }
                }
            }
        }

        return ThumbCacheStats(
            files = v3Files + v2Keys.size + legacyFiles,
            bytes = v3Bytes + v2Bytes + legacyBytes
        )
    }

    /**
     * 原子清空 `noBackupFilesDir/thumbs_v3` 及遗留 `cacheDir` 缩略图目录（不直接删 `noBackupFilesDir/thumbs_v2`，
     * 后者由调用方通过 Coil `diskCache.clear()` 安全清空以避免破坏 DiskLruCache journal）。
     *
     * 并发安全：≤1ms 原子 `renameTo(thumbs_v3.trash-<nanos>)`，正在读盘的线程立即退化为普通 miss，
     * 正在写盘的线程命中既有 `FileNotFoundException -> mkdirs -> retry` 路径自动重建分桶；
     * 垃圾目录交由最低优先级后台线程递归删除，若进程中途被杀由下次启动 `initAndScan` 兜底清扫。
     */
    fun clearAll(context: Context): ThumbCacheStats {
        val appCtx = context.applicationContext
        val before = stats(appCtx)
        val baseDir = persistentBaseDir(appCtx)
        val v3Dir = rootDir(appCtx)
        val v2Dir = v2RootDir(appCtx)

        var renamedTrash: File? = null
        if (v3Dir.exists()) {
            val trash = File(baseDir, "$TRASH_PREFIX${android.os.SystemClock.elapsedRealtimeNanos()}")
            if (v3Dir.renameTo(trash)) {
                renamedTrash = trash
            } else {
                // 回退：若文件系统不允许目录 rename，则在 IO 线程直接逐项清理内容
                runCatching {
                    v3Dir.listFiles()?.forEach { child -> runCatching { child.deleteRecursively() } }
                }
            }
        }
        for (i in shardReady.indices) shardReady[i] = false
        trackedBytes.set(0L)
        cachedMaxBytes = 0L

        // 清理旧版 cacheDir 残留目录（绝不触碰 vault_tmp / avif_tiles / clip / motion 等非缩略图目录）
        val legacyDirs = listOf(
            File(appCtx.cacheDir, "thumbs_v1"),
            File(appCtx.cacheDir, "thumb_cache"),
            File(appCtx.cacheDir, V2_DIR_NAME),
            File(appCtx.cacheDir, DIR_NAME)
        )
        for (dir in legacyDirs) {
            if (!dir.exists()) continue
            runCatching {
                if (dir.canonicalPath == v3Dir.canonicalPath || dir.canonicalPath == v2Dir.canonicalPath) return@runCatching
                dir.deleteRecursively()
            }
        }

        val toDeleteAsync = ArrayList<File>(4)
        if (renamedTrash != null) toDeleteAsync += renamedTrash
        runCatching {
            baseDir.listFiles()?.forEach { f ->
                if (f.name.startsWith(TRASH_PREFIX) && f != renamedTrash) {
                    toDeleteAsync += f
                }
            }
        }
        if (toDeleteAsync.isNotEmpty()) {
            Thread({
                for (t in toDeleteAsync) {
                    runCatching { t.deleteRecursively() }
                }
            }, "ThumbPyrTrashDelete").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }.start()
        }
        return before
    }

    private fun sweepLeftoverTrashDirsAsync(context: Context) {
        val baseDir = persistentBaseDir(context.applicationContext)
        val leftovers = runCatching {
            baseDir.listFiles()?.filter { it.name.startsWith(TRASH_PREFIX) }.orEmpty()
        }.getOrDefault(emptyList())
        if (leftovers.isEmpty()) return
        Thread({
            var swept = 0
            for (dir in leftovers) {
                if (runCatching { dir.deleteRecursively() }.getOrDefault(false)) swept++
            }
            if (swept > 0) AppLog.i("[ThumbPyr] 启动兜底清理 $swept 个未删完的缩略图垃圾目录")
        }, "ThumbPyrTrashSweep").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }.start()
    }

    /** 后台按 lastModified 淘汰最旧 `.pyr` 文件至上限 90%（不阻塞计算线程；预生成进行中绝不误删） */
    fun evictIfNeededAsync(context: Context) {
        if (prebuildInProgress.get()) return
        val cap = maxBytes(context, forceRefresh = true)
        if (trackedBytes.get() <= cap) return
        if (!evicting.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        Thread({
            try {
                if (prebuildInProgress.get()) return@Thread
                val root = rootDir(appCtx)
                if (!root.exists()) {
                    trackedBytes.set(0L)
                    return@Thread
                }
                val nowWall = System.currentTimeMillis()
                val entries = ArrayList<Triple<File, Long, Long>>(1024)
                var total = 0L
                root.walkTopDown().forEach { f ->
                    if (!f.isFile) return@forEach
                    if (f.name.endsWith(".tmp")) {
                        // 仅清理超过 60 秒的陈旧孤儿 .tmp，绝不误删正在写入的活动临时文件
                        if (nowWall - f.lastModified() > STALE_TMP_AGE_MS) {
                            runCatching { f.delete() }
                        }
                    } else if (f.name.endsWith(".pyr")) {
                        val len = f.length()
                        total += len
                        entries += Triple(f, len, f.lastModified())
                    }
                }
                if (prebuildInProgress.get()) {
                    trackedBytes.set(total.coerceAtLeast(0L))
                    return@Thread
                }
                val liveCap = maxBytes(appCtx, forceRefresh = true, existingBytesOverride = total)
                val targetBytes = (liveCap / 100L) * 90L + ((liveCap % 100L) * 90L) / 100L
                if (total > liveCap) {
                    entries.sortBy { it.third }
                    var deleted = 0
                    for ((f, len, _) in entries) {
                        if (total <= targetBytes || prebuildInProgress.get()) break
                        if (runCatching { f.delete() }.getOrDefault(false)) {
                            total -= len
                            deleted++
                        }
                    }
                    AppLog.i("[ThumbPyr] 后台 LRU 淘汰 $deleted 个最旧金字塔文件，剩余 ${total / 1024 / 1024}MB / ${liveCap / 1024 / 1024}MB")
                }
                trackedBytes.set(total.coerceAtLeast(0L))
            } catch (t: Throwable) {
                AppLog.w("[ThumbPyr] 后台淘汰异常：${t.message}")
            } finally {
                evicting.set(false)
            }
        }, "ThumbPyrEvict").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }.start()
    }

    internal fun fileForMediaKeyForDiag(context: Context, mediaKey: String): File =
        fileForMediaKey(context, mediaKey)

    private fun fileForMediaKey(context: Context, mediaKey: String): File {
        val hex = hash32(mediaKey)
        val shardIdx = ((hexDigit(hex[0]) shl 4) or hexDigit(hex[1])) and 0xFF
        return File(shardDirFor(context, shardIdx), "$hex.pyr")
    }

    internal fun fileInDir(root: File, mediaKey: String): File {
        val hex = hash32(mediaKey)
        return File(File(root, hex.substring(0, 2)), "$hex.pyr")
    }

    internal fun hash32(mediaKey: String): String {
        val md = tlSha256.get()!!
        md.reset()
        val digest = md.digest(mediaKey.toByteArray(Charsets.UTF_8))
        val chars = tlHex32.get()!!
        for (i in 0 until 16) {
            val b = digest[i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[b ushr 4]
            chars[i * 2 + 1] = HEX_CHARS[b and 0x0F]
        }
        return String(chars)
    }

    /** Coil 3 `DiskLruCache` 键文件名算法：UTF-8 字节的 64 位小写 SHA-256 hex */
    internal fun sha256Hex64(cacheKey: String): String {
        val md = tlSha256.get()!!
        md.reset()
        val digest = md.digest(cacheKey.toByteArray(Charsets.UTF_8))
        val chars = tlHex64.get()!!
        for (i in 0 until 32) {
            val b = digest[i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[b ushr 4]
            chars[i * 2 + 1] = HEX_CHARS[b and 0x0F]
        }
        return String(chars)
    }

    private fun hexDigit(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> 0
    }

    private fun putU16(b: ByteArray, off: Int, v: Int) {
        b[off] = ((v ushr 8) and 0xFF).toByte()
        b[off + 1] = (v and 0xFF).toByte()
    }

    private fun putU32(b: ByteArray, off: Int, v: Int) {
        b[off] = ((v ushr 24) and 0xFF).toByte()
        b[off + 1] = ((v ushr 16) and 0xFF).toByte()
        b[off + 2] = ((v ushr 8) and 0xFF).toByte()
        b[off + 3] = (v and 0xFF).toByte()
    }

    private fun getU16(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

    private fun getU32(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or
            ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or
            (b[off + 3].toInt() and 0xFF)
}
