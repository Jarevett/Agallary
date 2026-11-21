package com.agallary.decode

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.Image
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Debug
import android.os.SystemClock
import com.agallary.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer

/**
 * 【仅调试版】直连 MediaCodec 解 AVIF 静帧 —— 可行性验证。
 *
 * 背景：某些 ROM（实测 Xiaomi 25102RKBEC / Android 17）的 `ImageDecoder` AVIF 通路
 * 整体坏掉（任何 AVIF 都 4 秒后报 invalid input），但 `video/av01` 的厂商解码器
 * 完全可用。于是验证第三条通道：自己从容器取主图码流 → MediaCodec → 输出帧。
 *
 * 分两段验证，避免一次性踩太多坑：
 *   第一段（默认）：只验证「能解出帧」——不看像素，只拿输出格式和尺寸。
 *   第二段（--ez pixel true）：再走 YUV_420_888 取平面转 Bitmap。
 *
 * 为什么默认不碰 planes：这台机的 ImageReader 在 `nativeCreatePlanes` 阶段会
 * 用 `NewDirectByteBuffer(nullptr, 1)` 触发 CheckJNI abort（SIGABRT，整进程死），
 * 见 docs/硬解边界与判断逻辑.md。先用元数据把解码本身确认下来。
 *
 * 触发：
 *   adb shell am start -n com.agallary/.MainActivity --ez direct true [--ez pixel true] [--es only d1024]
 * 结果追加写入 Android/data/com.agallary/files/log/codec-diag.txt
 */
object DirectCodecProbe {

    private const val MIME = "video/av01"

    /** 非空时把解出来的位图存成 PNG，用于和软解结果比对颜色 */
    private var saveDir: File? = null

    /** 单档最长等待（8K 首次解码可能要几秒，留足余量） */
    private const val DECODE_TIMEOUT_MS = 30_000L

    /** 一次尝试的全部数据 */
    private class Attempt {
        var codecName: String = "-"
        var createMs: Long = 0
        var startMs: Long = 0
        var frameMs: Long = 0
        var convertMs: Long = -1
        var outW: Int = 0
        var outH: Int = 0
        var colorFormat: Int = -1
        var crop: String = "-"
        var frames: Int = 0
        var imageInfo: String = "-"
        var bitmapInfo: String = "-"
        var sample: String = "-"
        var nativeBefore: Long = 0
        var nativeAfter: Long = 0
        var error: String? = null
        var bitmap: Bitmap? = null
        var formatText: String = "-"
        var glInitMs: Long = -1
        var dstInfo: String = "-"
    }

    suspend fun run(
        context: Context,
        convertPixels: Boolean = false,
        only: String? = null,
        control: Boolean = false,
        surf: Int = 1,
        save: Boolean = false
    ) = withContext(Dispatchers.Default) {
        saveDir = if (save) {
            val base = context.getExternalFilesDir(null) ?: context.filesDir
            File(File(base, "log"), "frames").apply { mkdirs() }
        } else {
            null
        }
        val report = StringBuilder()
        report.append('\n').append("=".repeat(96)).append('\n')
        report.append("直连 MediaCodec 解 AVIF 静帧（可行性验证）\n")
        report.append("设备: ").append(android.os.Build.MANUFACTURER).append(' ')
            .append(android.os.Build.MODEL).append('\n')
        report.append("系统: Android ").append(android.os.Build.VERSION.RELEASE)
            .append(" (API ").append(android.os.Build.VERSION.SDK_INT).append(")\n")
        report.append("java 堆上限: ").append(Runtime.getRuntime().maxMemory() / 1024 / 1024).append("MB\n")
        report.append("模式: ").append(if (convertPixels) "取像素（YUV→ARGB）" else "只验证出帧（不读 planes）")
            .append('\n')
        report.append("说明: 只解主图，忽略 Alpha 辅助图\n")

        if (control) {
            report.append(controlMp4(context))
            appendReport(context, report.toString())
            return@withContext
        }

        var cases = buildCases(context)
        if (!only.isNullOrBlank()) {
            cases = cases.filter { it.file?.contains(only) == true || it.name.contains(only) }
            report.append("筛选样本: ").append(only).append(" → ").append(cases.size).append(" 个\n")
        }
        if (cases.isEmpty()) report.append("没有可测样本\n")
        for ((index, case) in cases.withIndex()) {
            val started = SystemClock.elapsedRealtime()
            report.append(probe(index + 1, case.name, case.bytes, convertPixels, surf))
            AppLog.i("DIRECT [$index] ${case.name} 用时 ${SystemClock.elapsedRealtime() - started}ms")
            // 每档结束立即落盘：后面某档把进程搞崩也不丢前面已经测到的数据
            appendReport(context, report.toString())
            report.setLength(0)
        }
        appendReport(context, report.append("-".repeat(96)).append('\n').toString())
    }

    private fun appendReport(context: Context, text: String) {
        if (text.isEmpty()) return
        runCatching {
            val base = context.getExternalFilesDir(null) ?: context.filesDir
            val out = File(File(base, "log"), "codec-diag.txt")
            out.parentFile?.mkdirs()
            val old = if (out.exists()) out.readText() else ""
            out.writeText(old + text)
        }.onFailure { AppLog.w("DIRECT 写报告失败：${it.message}") }
    }

    /**
     * 对照实验：用 MediaExtractor 从同一条 AV1 视频里取格式，逐项剥离，
     * 找出「为什么手搓的 MediaFormat 在 configure 阶段就被拒」。
     */
    private fun controlMp4(context: Context): String {
        val sb = StringBuilder()
        sb.append("-".repeat(96)).append('\n')
        sb.append("对照：MediaExtractor 的 AV1 格式 vs 手搓格式\n")
        val file = File(context.filesDir, "av1test.mp4")
        if (!file.exists()) return sb.append("  缺少 av1test.mp4\n").toString()

        val extractor = android.media.MediaExtractor()
        var src: MediaFormat? = null
        try {
            extractor.setDataSource(file.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) {
                    src = f
                    break
                }
            }
        } catch (t: Throwable) {
            return sb.append("  读取 mp4 失败：${t.message}\n").toString()
        } finally {
            runCatching { extractor.release() }
        }
        val format = src ?: return sb.append("  mp4 里没有视频轨\n").toString()

        sb.append("  提取器格式内容:\n")
        for (key in format.keys.sorted()) {
            val value = describeValue(format, key)
            sb.append("    ").append(key).append(" = ").append(value).append('\n')
        }
        val w = format.getInteger(MediaFormat.KEY_WIDTH)
        val h = format.getInteger(MediaFormat.KEY_HEIGHT)

        fun tryOne(label: String, f: MediaFormat): String {
            var codec: MediaCodec? = null
            var reader: ImageReader? = null
            return try {
                reader = ImageReader.newInstance(w, h, ImageFormat.YUV_420_888, 2)
                codec = MediaCodec.createDecoderByType(MIME)
                codec.configure(f, reader.surface, null, 0)
                codec.start()
                "✅ 配置成功"
            } catch (t: Throwable) {
                "❌ ${t::class.java.simpleName}: ${t.message}"
            } finally {
                runCatching { codec?.stop() }
                runCatching { codec?.release() }
                runCatching { reader?.close() }
            }
        }

        // 1) 原样
        sb.append("  [1] 提取器格式原样: ").append(tryOne("full", format)).append('\n')

        // 2) 只留 mime/宽高
        val minimal = MediaFormat()
        minimal.setString(MediaFormat.KEY_MIME, MIME)
        minimal.setInteger(MediaFormat.KEY_WIDTH, w)
        minimal.setInteger(MediaFormat.KEY_HEIGHT, h)
        sb.append("  [2] 只留 mime/宽高: ").append(tryOne("min", minimal)).append('\n')

        // 3) 全量去掉 csd-0
        val noCsd = MediaFormat()
        for (key in format.keys) {
            if (key == "csd-0") continue
            copyKey(format, noCsd, key)
        }
        sb.append("  [3] 全量去掉 csd-0: ").append(tryOne("nocsd", noCsd)).append('\n')

        // 4) 只留 mime/宽高 + csd-0
        val minCsd = MediaFormat()
        minCsd.setString(MediaFormat.KEY_MIME, MIME)
        minCsd.setInteger(MediaFormat.KEY_WIDTH, w)
        minCsd.setInteger(MediaFormat.KEY_HEIGHT, h)
        runCatching { minCsd.setByteBuffer("csd-0", format.getByteBuffer("csd-0")) }
        sb.append("  [4] mime/宽高 + csd-0: ").append(tryOne("mincsd", minCsd)).append('\n')

        // 5) 全量但把 csd-0 换成 AVIF 里那张 64x64 的 av1C
        val avifCsd = runCatching {
            val b = context.assets.open("selftest.avif").use { it.readBytes() }
            AvifItemExtractor.parse(b).primary.av1c
        }.getOrNull()
        if (avifCsd != null) {
            val mixed = MediaFormat()
            for (key in format.keys) copyKey(format, mixed, key)
            mixed.setInteger(MediaFormat.KEY_WIDTH, 64)
            mixed.setInteger(MediaFormat.KEY_HEIGHT, 64)
            mixed.setByteBuffer("csd-0", ByteBuffer.wrap(avifCsd))
            var codec: MediaCodec? = null
            val outcome = try {
                codec = MediaCodec.createDecoderByType(MIME)
                codec.configure(mixed, null, null, 0)
                codec.start()
                "✅ 配置成功"
            } catch (t: Throwable) {
                "❌ ${t::class.java.simpleName}: ${t.message}"
            } finally {
                runCatching { codec?.stop() }
                runCatching { codec?.release() }
            }
            sb.append("  [5] 全量格式 + AVIF 的 av1C + 64x64: ").append(outcome).append('\n')
        }
        sb.append("-".repeat(96)).append('\n')
        return sb.toString()
    }

    private fun describeValue(f: MediaFormat, key: String): String = runCatching {
        when {
            key.startsWith("csd") -> {
                val b = f.getByteBuffer(key)
                "ByteBuffer ${b?.remaining() ?: 0}B"
            }
            else -> {
                val s = f.getString(key)
                if (s != null) return@runCatching s
                "int=${f.getInteger(key)}"
            }
        }
    }.getOrElse { e -> "?(${e::class.java.simpleName})" }

    private fun copyKey(from: MediaFormat, to: MediaFormat, key: String) {
        runCatching {
            if (key.startsWith("csd")) {
                to.setByteBuffer(key, from.getByteBuffer(key))
                return
            }
            val s = from.getString(key)
            if (s != null) {
                to.setString(key, s)
                return
            }
            to.setInteger(key, from.getInteger(key))
        }
    }

    private class Case(val name: String, val bytes: ByteArray, val file: String? = null)

    private fun buildCases(context: Context): List<Case> {
        val out = ArrayList<Case>(4)
        runCatching {
            val bytes = context.assets.open("selftest.avif").use { it.readBytes() }
            out.add(Case("64×64（内置自检样本）", bytes, "selftest.avif"))
        }.onFailure { AppLog.w("DIRECT 自检样本读取失败：${it.message}") }

        // 私有目录里的所有 avif（按文件名排序，m33 放最后好观察内存峰值）
        val files = context.filesDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".avif", ignoreCase = true) }
            ?.sortedBy { it.name }
            .orEmpty()
        for (f in files) {
            runCatching { out.add(Case(f.name, f.readBytes(), f.name)) }
                .onFailure { AppLog.w("DIRECT 读取 ${f.name} 失败：${it.message}") }
        }
        return out.sortedBy { if (it.file?.startsWith("m33") == true) 1 else 0 }
    }

    // ------------------------------------------------------------------ 单档测试

    private fun probe(index: Int, name: String, bytes: ByteArray, convertPixels: Boolean, surf: Int): String {
        val sb = StringBuilder()
        sb.append("-".repeat(96)).append('\n')
        sb.append("[$index] $name   文件 ").append(bytes.size / 1024).append("KB\n")

        val parseStart = SystemClock.elapsedRealtime()
        val parsed = runCatching { AvifItemExtractor.parse(bytes) }
        val parseMs = SystemClock.elapsedRealtime() - parseStart
        val container = parsed.getOrNull()
        if (container == null) {
            val msg = parsed.exceptionOrNull()?.message ?: "未知"
            sb.append("  ❌ 容器解析失败：").append(msg).append('\n')
            AppLog.w("DIRECT $name 解析失败：$msg")
            return sb.toString()
        }

        val item = container.primary
        val payload = runCatching { AvifItemExtractor.payloadOf(bytes, item) }
        if (payload.isFailure) {
            sb.append("  ❌ 取主图码流失败：").append(payload.exceptionOrNull()?.message).append('\n')
            return sb.toString()
        }
        val data = payload.getOrThrow()
        val seqObu = AvifItemExtractor.sequenceHeaderObu(data)
        val av1c = item.av1c
        val configObus = av1c?.let { (it.size - 4).coerceAtLeast(0) } ?: 0

        sb.append("  容器: ").append(item.width).append('×').append(item.height)
            .append("  主图 #").append(item.id)
            .append(" 码流 ").append(data.size).append("B")
            .append("  csd=").append(av1c?.size ?: 0).append("B")
            .append("（configOBUs ").append(configObus).append("B）")
            .append("  序列头在码流里=").append(if (seqObu != null) "是" else "否")
            .append("  Alpha item=").append(container.alpha?.id ?: "无")
            .append('\n')
        sb.append("  解析耗时 ").append(parseMs).append("ms")
        container.notes.forEach { sb.append("；").append(it) }
        sb.append('\n')

        // 配置阶段的对照矩阵：把「csd 形态 / surface / 额外 key」三个变量拆开
        val plans = ArrayList<Plan>(6)
        if (av1c != null) {
            plans.add(Plan("标准：av1C + surface + maxInput", av1c, direct = false))
            plans.add(Plan("av1C 用 direct buffer", av1c, direct = true))
        }
        if (seqObu != null && (av1c == null || configObus == 0)) {
            plans.add(Plan("av1C+序列头 + surface", (av1c ?: ByteArray(0)) + seqObu, direct = true))
        }
        plans.add(Plan("不带 csd-0 + surface", null, direct = false))
        plans.add(Plan("不带 csd-0 + 不设 max-input-size", null, direct = false, maxInput = false))
        plans.add(Plan("手写 MediaFormat（仅 mime/宽高）", null, direct = false, minimal = true))
        plans.add(Plan("无 surface（ByteBuffer 输出，仅试配置）", av1c, direct = true, surface = false))

        var best: Attempt? = null
        var chosen = ""
        for (plan in plans) {
            val a = attempt(item.width, item.height, plan, data, convertPixels, surf)
            val label = plan.label
            if (a.error == null) {
                best = a
                chosen = label
                sb.append("  解码通道: ").append(label).append(" ✅\n")
                AppLog.i("DIRECT $name [$label] OK 创建${a.createMs}ms 出帧${a.frameMs}ms")
                break
            }
            sb.append("  解码通道: ").append(label).append(" ❌ ").append(a.error)
                .append("（创建 ").append(a.createMs).append("ms")
                .append("，配置+启动 ").append(a.startMs).append("ms")
                .append("，等待 ").append(a.frameMs).append("ms）\n")
            AppLog.w("DIRECT $name [$label] FAIL ${a.error} 创建${a.createMs}ms 等待${a.frameMs}ms")
        }

        if (best == null) {
            return sb.toString()
        }

        sb.append("  格式: ").append(best.formatText).append('\n')
        sb.append("  解码器=").append(best.codecName)
            .append("  输出 ").append(best.outW).append('×').append(best.outH)
            .append("  crop=").append(best.crop)
            .append("  colorFormat=").append(best.colorFormat)
            .append("  帧数=").append(best.frames).append('\n')
        sb.append("  耗时: 解析 ").append(parseMs).append("ms")
            .append(" | 创建 ").append(best.createMs).append("ms")
            .append(if (best.glInitMs >= 0) " | GL 初始化 ${best.glInitMs}ms" else "")
            .append(" | 配置+启动 ").append(best.startMs).append("ms")
            .append(" | 送帧→出帧 ").append(best.frameMs).append("ms")
            .append(" | YUV→RGB ").append(if (best.convertMs >= 0) "${best.convertMs}ms" else "未执行")
            .append(" | 合计 ").append(
                parseMs + best.createMs + best.startMs + best.frameMs +
                    (if (best.convertMs > 0) best.convertMs else 0)
            ).append("ms\n")
        sb.append("  画面: ").append(best.imageInfo).append("  ").append(best.bitmapInfo).append('\n')
        sb.append("  像素抽样: ").append(best.sample).append('\n')
        saveDir?.let { dir ->
            val bitmap = best.bitmap
            if (bitmap != null) {
                val file = File(dir, "direct-" + name.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".png")
                val started = SystemClock.elapsedRealtime()
                runCatching {
                    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }.onSuccess {
                    sb.append("  已保存 ").append(file.name).append("（")
                        .append(SystemClock.elapsedRealtime() - started).append("ms）\n")
                }.onFailure { sb.append("  保存失败：").append(it.message).append('\n') }
            }
        }
        sb.append("  内存: native ").append(best.nativeBefore / 1024 / 1024).append("MB → ")
            .append(best.nativeAfter / 1024 / 1024).append("MB")
            .append("（增量 ").append((best.nativeAfter - best.nativeBefore) / 1024 / 1024).append("MB）\n")

        AppLog.i(
            "DIRECT $name 成功[$chosen] 解析${parseMs}ms 创建${best.createMs}ms " +
                "出帧${best.frameMs}ms 转换${best.convertMs}ms 输出${best.outW}x${best.outH} ${best.bitmapInfo}"
        )
        best.bitmap?.recycle()
        best.bitmap = null
        return sb.toString()
    }

    // ------------------------------------------------------------------ 一次解码

    /** csd-0 用堆缓冲还是直接缓冲：两者在 native 侧走的是不同的转换路径 */
    private fun wrapDirect(bytes: ByteArray, direct: Boolean): ByteBuffer =
        if (direct) ByteBuffer.allocateDirect(bytes.size).apply {
            put(bytes)
            rewind()
        } else {
            ByteBuffer.wrap(bytes)
        }

    /** 一种配置方案：只改「码流配置怎么给」这一个维度，便于对照 */
    private class Plan(
        val label: String,
        val csd: ByteArray?,
        val direct: Boolean,
        val maxInput: Boolean = true,
        val minimal: Boolean = false,
        val surface: Boolean = true
    )

    private fun attempt(
        width: Int,
        height: Int,
        plan: Plan,
        payload: ByteArray,
        convertPixels: Boolean,
        surf: Int
    ): Attempt {
        val a = Attempt()
        a.nativeBefore = Debug.getNativeHeapAllocatedSize()
        var codec: MediaCodec? = null
        var reader: ImageReader? = null
        var gl: GlFrameReader? = null
        var image: Image? = null
        try {
            // surf=5 走 GL：输出尺寸按位图预算先算好，缩放在 GPU 里做
            val target = if (surf == 5) fitBudget(width, height) else null
            if (plan.surface) {
                if (surf == 5) {
                    val dst = target ?: (width to height)
                    gl = GlFrameReader(width, height, dst.first, dst.second)
                    val g0 = SystemClock.elapsedRealtime()
                    gl.init(withAlpha = false)
                    a.glInitMs = SystemClock.elapsedRealtime() - g0
                    a.dstInfo = "${dst.first}×${dst.second}"
                } else {
                    reader = when (surf) {
                        // 2: 显式要求 CPU 可读 —— 默认 usage 在部分 ROM 上不够，getPlanes() 会拿到空指针
                        2 -> ImageReader.newInstance(
                            width, height, ImageFormat.YUV_420_888, 2,
                            android.hardware.HardwareBuffer.USAGE_CPU_READ_OFTEN
                        )
                        // 3: 多缓冲 + acquireNextImage
                        3 -> ImageReader.newInstance(width, height, ImageFormat.YUV_420_888, 4)
                        else -> ImageReader.newInstance(width, height, ImageFormat.YUV_420_888, 2)
                    }
                }
            }
            val format = if (plan.minimal) {
                MediaFormat().apply {
                    setString(MediaFormat.KEY_MIME, MIME)
                    setInteger(MediaFormat.KEY_WIDTH, width)
                    setInteger(MediaFormat.KEY_HEIGHT, height)
                }
            } else {
                MediaFormat.createVideoFormat(MIME, width, height).apply {
                    plan.csd?.let { setByteBuffer("csd-0", wrapDirect(it, plan.direct)) }
                    if (plan.maxInput) {
                        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, payload.size + 8192)
                    }
                }
            }
            a.formatText = format.toString()

            val t0 = SystemClock.elapsedRealtime()
            codec = MediaCodec.createDecoderByType(MIME)
            a.createMs = SystemClock.elapsedRealtime() - t0
            a.codecName = codec.name

            val t1 = SystemClock.elapsedRealtime()
            codec.configure(format, gl?.surface ?: reader?.surface, null, 0)
            codec.start()
            a.startMs = SystemClock.elapsedRealtime() - t1
            if (!plan.surface) {
                // 只验证 configure/start 能不能过，不喂帧（ByteBuffer 输出模式本机不一定支持）
                a.imageInfo = "仅验证 configure/start"
                a.outW = width
                a.outH = height
                return a
            }

            val feedStart = SystemClock.elapsedRealtime()
            val inIndex = codec.dequeueInputBuffer(10_000)
            if (inIndex < 0) throw IllegalStateException("拿不到输入缓冲")
            val inBuf = codec.getInputBuffer(inIndex) ?: throw IllegalStateException("输入缓冲为空")
            inBuf.clear()
            if (inBuf.capacity() < payload.size) {
                throw IllegalStateException("输入缓冲 ${inBuf.capacity()}B 装不下 ${payload.size}B")
            }
            inBuf.put(payload)
            codec.queueInputBuffer(inIndex, 0, payload.size, 0L, MediaCodec.BUFFER_FLAG_KEY_FRAME)

            runCatching {
                val eos = codec.dequeueInputBuffer(200_000)
                if (eos >= 0) {
                    codec.queueInputBuffer(eos, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                }
            }

            val info = MediaCodec.BufferInfo()
            val deadline = feedStart + DECODE_TIMEOUT_MS
            var rendered = false
            while (SystemClock.elapsedRealtime() < deadline) {
                if (gl == null) {
                    image = if (surf == 3) reader?.acquireNextImage() else reader?.acquireLatestImage()
                    if (image != null) break
                }
                val outIndex = codec.dequeueOutputBuffer(info, 2_000)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = codec.outputFormat
                        a.outW = f.getInteger(MediaFormat.KEY_WIDTH)
                        a.outH = f.getInteger(MediaFormat.KEY_HEIGHT)
                        a.colorFormat = runCatching { f.getInteger(MediaFormat.KEY_COLOR_FORMAT) }
                            .getOrDefault(-1)
                        val cropLeft = runCatching { f.getInteger("crop-left") }.getOrDefault(-1)
                        val cropTop = runCatching { f.getInteger("crop-top") }.getOrDefault(-1)
                        val cropRight = runCatching { f.getInteger("crop-right") }.getOrDefault(-1)
                        val cropBottom = runCatching { f.getInteger("crop-bottom") }.getOrDefault(-1)
                        a.crop = if (cropLeft >= 0) {
                            "${cropLeft},${cropTop}-${cropRight},${cropBottom}"
                        } else {
                            "无（按输出尺寸）"
                        }
                    }
                    outIndex >= 0 -> {
                        if (info.size > 0) a.frames++
                        codec.releaseOutputBuffer(outIndex, true)
                        if (gl != null) {
                            rendered = true
                            break
                        }
                    }
                }
            }
            a.frameMs = SystemClock.elapsedRealtime() - feedStart

            if (gl != null) {
                if (!rendered) {
                    a.error = "等待 ${a.frameMs}ms 没有输出帧（帧数=${a.frames}）"
                    return a
                }
                val blitStart = SystemClock.elapsedRealtime()
                val bitmap = gl.read(15_000)
                a.convertMs = SystemClock.elapsedRealtime() - blitStart
                if (bitmap == null) {
                    a.error = "GL 读回超时（${a.convertMs}ms）"
                    return a
                }
                a.bitmap = bitmap
                a.imageInfo = "GL 渲染 ${bitmap.width}×${bitmap.height}（源 ${width}×${height}）"
                a.bitmapInfo = "${bitmap.width}×${bitmap.height} ${bitmap.config} " +
                    "${bitmap.byteCount / 1024 / 1024}MB"
                a.sample = describePixels(bitmap)
                a.nativeAfter = Debug.getNativeHeapAllocatedSize()
                return a
            }

            val img = image
            if (img == null) {
                a.error = "等待 ${a.frameMs}ms 没有输出帧（帧数=${a.frames}）"
                return a
            }
            // 只读元数据：读 planes 会让这台机直接 SIGABRT，见文件头注释
            a.imageInfo = "${img.width}×${img.height} format=${img.format} " +
                "crop=${img.cropRect.width()}×${img.cropRect.height()}"
            if (a.outW == 0) a.outW = img.width
            if (a.outH == 0) a.outH = img.height

            if (convertPixels) {
                AppLog.i("DIRECT planes 开始 #$surf：${img.width}x${img.height} format=${img.format}")
                val convertStart = SystemClock.elapsedRealtime()
                val bitmap = runCatching { yuvToBitmap(img) }.getOrElse { t ->
                    a.error = "YUV→RGB 失败：${t.message ?: t::class.java.simpleName}"
                    return a
                }
                a.convertMs = SystemClock.elapsedRealtime() - convertStart
                a.bitmap = bitmap
                a.bitmapInfo = "${bitmap.width}×${bitmap.height} ${bitmap.config} " +
                    "${bitmap.byteCount / 1024 / 1024}MB"
                a.sample = describePixels(bitmap)
            }
            a.nativeAfter = Debug.getNativeHeapAllocatedSize()
        } catch (t: Throwable) {
            val frames = t.stackTrace.take(3)
                .joinToString(" < ") { it.className.substringAfterLast('.') + "." + it.methodName + ":" + it.lineNumber }
            a.error = "${t::class.java.simpleName}: ${t.message} @ $frames"
        } finally {
            runCatching { image?.close() }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { reader?.close() }
            runCatching { gl?.release() }
        }
        return a
    }

    /** 按 80MB 位图预算算输出尺寸；不需要缩放时返回 null */
    private fun fitBudget(width: Int, height: Int): Pair<Int, Int>? {
        val budgetPx = 80L * 1024 * 1024 / 4
        val pixels = width.toLong() * height
        if (pixels <= budgetPx) return null
        val scale = kotlin.math.sqrt(budgetPx.toDouble() / pixels)
        return maxOf(1, (width * scale).toInt()) to maxOf(1, (height * scale).toInt())
    }

    // ------------------------------------------------------------------ 像素转换

    /**
     * YUV_420_888 → ARGB_8888（BT.601 有限范围）。
     *
     * 逐行 `setPixels`：33MP 的整块 IntArray 要 132MB，和 Bitmap 叠加就是 264MB，
     * 在手机上没必要冒这个险；逐行写入只多几千次调用，代价可以忽略。
     */
    private fun yuvToBitmap(image: Image): Bitmap {
        val crop = image.cropRect
        val w = crop.width()
        val h = crop.height()
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val planes = image.planes
        val yb = planes[0].buffer
        val ub = planes[1].buffer
        val vb = planes[2].buffer
        val yRow = planes[0].rowStride
        val yPix = planes[0].pixelStride
        val uRow = planes[1].rowStride
        val uPix = planes[1].pixelStride
        val vRow = planes[2].rowStride
        val vPix = planes[2].pixelStride

        val row = IntArray(w)
        val uvLeft = crop.left shr 1
        for (y in 0 until h) {
            val sy = crop.top + y
            val yBase = sy * yRow + crop.left * yPix
            val uvRow = sy shr 1
            val uBase = uvRow * uRow
            val vBase = uvRow * vRow
            for (x in 0 until w) {
                val yy = yb.get(yBase + x * yPix).toInt() and 0xFF
                val c = uvLeft + (x shr 1)
                val u = (ub.get(uBase + c * uPix).toInt() and 0xFF) - 128
                val v = (vb.get(vBase + c * vPix).toInt() and 0xFF) - 128
                var r = yy + ((1436 * v) shr 10)
                var g = yy - ((352 * u + 731 * v) shr 10)
                var b = yy + ((1815 * u) shr 10)
                if (r < 0) r = 0 else if (r > 255) r = 255
                if (g < 0) g = 0 else if (g > 255) g = 255
                if (b < 0) b = 0 else if (b > 255) b = 255
                row[x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            bitmap.setPixels(row, 0, w, 0, y, w, 1)
        }
        return bitmap
    }

    /** 抽样 1/4096 像素，判断画面是不是全黑/全白，并给出中心点颜色 */
    private fun describePixels(bitmap: Bitmap): String {
        val w = bitmap.width
        val h = bitmap.height
        var sum = 0L
        var count = 0
        var nonZero = 0
        var min = 255
        var max = 0
        val stepX = (w / 64).coerceAtLeast(1)
        val stepY = (h / 64).coerceAtLeast(1)
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val px = bitmap.getPixel(x, y)
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                val luma = (r * 299 + g * 587 + b * 114) / 1000
                sum += luma
                count++
                if (luma > 0) nonZero++
                if (luma < min) min = luma
                if (luma > max) max = luma
                x += stepX
            }
            y += stepY
        }
        val center = bitmap.getPixel(w / 2, h / 2)
        val avg = if (count > 0) sum / count else 0
        return "抽样 $count 点，亮度 均值=$avg 范围=$min..$max，" +
            "非零 ${nonZero * 100 / count.coerceAtLeast(1)}%，" +
            "中心=#${Integer.toHexString(center).padStart(8, '0')}" +
            if (nonZero == 0) "  ⚠️ 全黑" else ""
    }
}
