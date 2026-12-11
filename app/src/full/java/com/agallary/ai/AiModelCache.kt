package com.agallary.ai

import android.content.Context
import com.agallary.util.AppLog
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream

/**
 * 端侧 AI 2.4.1 模型资产缓存器：
 * - 源码 `app/src/full/assets/ai/` 保存高压缩 `.gz` 模型资产（总计 ~29.68 MiB）；
 * - 兼容 AGP `mergeAssets` 自动剥离 `.gz` 后缀与保留 `.gz` 两种打包形态：
 *   优先打开无 `.gz` 资产名，失败回退 `.gz` 原名，并通过前 2 字节魔数 `0x1F 0x8B` 自动判定是否套 `GZIPInputStream`；
 * - 首次推理流式原子落地到 `noBackupFilesDir/ai_models/v241/`（`.tmp` + `fsync` + 原子 `renameTo`），
 *   并自动清理旧版 `v240/` 缓存避免浪费用户空间。
 */
internal object AiModelCache {

    private const val CACHE_PARENT_DIR = "ai_models"
    private const val CACHE_VERSION_NAME = "v242"
    private const val ASSETS_PREFIX = "ai/"
    private const val IO_BUF_SIZE = 32 * 1024

    const val ASSET_CLIP_VISION = "mc2_s2_vision.onnx.gz"
    const val ASSET_CLIP_PROMPTS = "mc2_s2_prompts_v242.bin.gz"
    const val ASSET_FACE = "ultraface_rfb_320.onnx.gz"
    const val ASSET_OCR_DET = "ppocr_v5_det.onnx.gz"
    const val ASSET_OCR_REC = "ppocr_v5_rec.onnx.gz"
    const val ASSET_OCR_CLS = "ppocr_cls.onnx.gz"
    const val ASSET_OCR_KEYS = "ppocr_v5_dict.txt.gz"

    private val fileLocks = ConcurrentHashMap<String, Any>()
    private val cleanedLegacy = AtomicBoolean(false)

    @Volatile
    private var cachedOcrVocab: Array<String>? = null

    @Volatile
    private var cachedPromptTable: AiClipScorer.PromptTable? = null

    private fun cacheDir(context: Context): File {
        val appCtx = context.applicationContext ?: context
        val base = runCatching { appCtx.noBackupFilesDir }.getOrNull() ?: appCtx.filesDir
        val parent = File(base, CACHE_PARENT_DIR)
        if (cleanedLegacy.compareAndSet(false, true) && parent.isDirectory) {
            runCatching {
                parent.listFiles()?.forEach { child ->
                    if (child.name != CACHE_VERSION_NAME) {
                        child.deleteRecursively()
                        AppLog.i("[AI-Model] Cleaned legacy model cache: ${child.name}")
                    }
                }
            }
        }
        val dir = File(parent, CACHE_VERSION_NAME)
        if (!dir.isDirectory) dir.mkdirs()
        return dir
    }

    /**
     * 兼容 AGP `mergeAssets` 自动解压剥离 `.gz` 后缀与原样打包 `.gz` 两种情形：
     * 先尝试无 `.gz` 路径，回退 `.gz` 路径，再按前两字节 `0x1F 0x8B` 自动决定是否 gzip 解压。
     */
    private fun openAssetAutoDecompress(context: Context, gzAssetName: String): InputStream {
        val plainName = gzAssetName.removeSuffix(".gz")
        val raw = runCatching { context.assets.open(ASSETS_PREFIX + plainName) }.getOrNull()
            ?: context.assets.open(ASSETS_PREFIX + gzAssetName)
        val bis = BufferedInputStream(raw, IO_BUF_SIZE)
        bis.mark(2)
        val b0 = bis.read()
        val b1 = bis.read()
        bis.reset()
        return if (b0 == 0x1F && b1 == 0x8B) {
            GZIPInputStream(bis, IO_BUF_SIZE)
        } else {
            bis
        }
    }

    /** 确保模型已流式原子落地到本地持久缓存并返回其路径 */
    fun ensureModelFile(context: Context, gzAssetName: String): File {
        val targetName = gzAssetName.removeSuffix(".gz")
        val dir = cacheDir(context)
        val target = File(dir, targetName)
        if (target.isFile && target.length() > 1024L) {
            return target
        }
        val lock = fileLocks.getOrPut(targetName) { Any() }
        synchronized(lock) {
            if (target.isFile && target.length() > 1024L) {
                return target
            }
            val start = System.currentTimeMillis()
            val tmp = File(dir, "$targetName.${Thread.currentThread().id}.tmp")
            try {
                openAssetAutoDecompress(context, gzAssetName).use { input ->
                    FileOutputStream(tmp).use { out ->
                        val buf = ByteArray(IO_BUF_SIZE)
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            out.write(buf, 0, read)
                        }
                        out.fd.sync()
                    }
                }
                if (!tmp.isFile || tmp.length() <= 1024L) {
                    throw IllegalStateException("Extracted model $targetName is unexpectedly small (${tmp.length()} B)")
                }
                if (target.exists() && !target.delete()) {
                    AppLog.w("[AI-Model] Failed to replace old model file: ${target.path}")
                }
                if (!tmp.renameTo(target)) {
                    throw IllegalStateException("Atomic rename failed for $targetName")
                }
                val elapsed = System.currentTimeMillis() - start
                AppLog.i("[AI-Model] Extracted $targetName (${target.length() / 1024} KB) in ${elapsed}ms")
                return target
            } catch (t: Throwable) {
                runCatching { tmp.delete() }
                throw t
            }
        }
    }

    /** 加载 PP-OCRv5 官方 18,383 字符词表：索引 0 为 CTC blank，1..18383 为词典字符，18384 为半角空格 */
    fun loadOcrVocab(context: Context): Array<String> {
        cachedOcrVocab?.let { return it }
        val lock = fileLocks.getOrPut(ASSET_OCR_KEYS) { Any() }
        synchronized(lock) {
            cachedOcrVocab?.let { return it }
            val chars = ArrayList<String>(18400)
            chars.add("") // index 0 = CTC blank
            openAssetAutoDecompress(context, ASSET_OCR_KEYS).use { input ->
                BufferedReader(InputStreamReader(input, Charsets.UTF_8)).use { br ->
                    while (true) {
                        val line = br.readLine() ?: break
                        chars.add(line)
                    }
                }
            }
            chars.add(" ") // index 18384 = space
            val arr = chars.toTypedArray()
            cachedOcrVocab = arr
            AppLog.i("[AI-Model] Loaded PP-OCRv5 vocab size=${arr.size}")
            return arr
        }
    }

    /** 加载 MobileCLIP2-S0 预计算 18 大分类 77 原型浮点16嵌入表 */
    fun loadPromptTable(context: Context): AiClipScorer.PromptTable {
        cachedPromptTable?.let { return it }
        val lock = fileLocks.getOrPut(ASSET_CLIP_PROMPTS) { Any() }
        synchronized(lock) {
            cachedPromptTable?.let { return it }
            val baos = ByteArrayOutputStream(80 * 1024)
            openAssetAutoDecompress(context, ASSET_CLIP_PROMPTS).use { input ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    baos.write(buf, 0, n)
                }
            }
            val table = AiClipScorer.parsePromptTable(baos.toByteArray())
            cachedPromptTable = table
            AppLog.i("[AI-Model] Loaded MobileCLIP2 prompts: tags=${table.numTags}, protos=${table.numProtos}, dim=${table.dim}")
            return table
        }
    }
}
