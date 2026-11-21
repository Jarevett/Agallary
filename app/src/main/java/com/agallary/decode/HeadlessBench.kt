package com.agallary.decode

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.SystemClock
import com.agallary.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer

/**
 * 【仅调试版】无界面批量解码基准。
 *
 * 为什么需要它：自动化测试时手机常常停在锁屏上，Activity 不会组合，走界面触发解码
 * 就测不到。这个入口直接从 intent 收文件路径，按指定通道解码并落盘结果，
 * 不依赖任何 UI —— 锁屏、后台都能跑。
 *
 * 触发：
 *   adb shell am start -n com.agallary.debug/com.agallary.MainActivity \
 *     --es bench2 "/data/data/com.agallary.debug/files/a.avif;/sdcard/Download/b.avif" \
 *     --es mode "direct|image|soft|all"
 * 结果追加写入 Android/data/com.agallary.debug/files/log/headless.txt
 * （调试包的 applicationId 带 .debug 后缀；正式包去掉后缀）
 */
object HeadlessBench {

    suspend fun run(context: Context, paths: List<String>, mode: String) = withContext(Dispatchers.Default) {
        val report = StringBuilder()
        report.append('\n').append("=".repeat(90)).append('\n')
        report.append("无界面解码基准  设备=").append(android.os.Build.MANUFACTURER).append(' ')
            .append(android.os.Build.MODEL).append("  Android ")
            .append(android.os.Build.VERSION.RELEASE).append('\n')
        report.append("模式=").append(mode).append("  文件数=").append(paths.size).append('\n')

        for (path in paths) {
            val file = File(path)
            if (!file.exists()) {
                report.append("  缺少文件：").append(path).append('\n')
                continue
            }
            val bytes = runCatching { file.readBytes() }.getOrElse {
                report.append("  读取失败 ").append(path).append('：').append(it.message).append('\n')
                continue
            }
            val info = runCatching { AvifProbe.inspect(bytes) }.getOrNull()
            report.append("-".repeat(90)).append('\n')
            report.append(file.name).append("  ").append(bytes.size / 1024).append("KB")
                .append("  容器=").append(info?.width).append('×').append(info?.height)
                .append("  ").append(info?.av1?.bitDepth).append("bit/").append(info?.av1?.chroma)
                .append("  alpha=").append(info?.av1?.hasAlpha)
                .append("  grid=").append(info?.grid).append('\n')

            val modes = when (mode) {
                "all" -> listOf("auto", "direct", "image", "soft")
                "probe" -> listOf("probe")
                "pipeline" -> listOf("pipeline")
                "swcodec" -> listOf("swcodec")
                "alloc" -> listOf("alloc")
                else -> listOf(mode)
            }
            for (m in modes) {
                report.append("  [").append(m).append("] ")
                report.append(
                    when (m) {
                        "auto" -> runAuto(bytes, info)
                        "probe" -> runProbe(bytes)
                        "pipeline" -> runPipeline(bytes)
                        "swcodec" -> runSoftwareCodec(bytes)
                        "alloc" -> runAllocCompare(bytes)
                        "direct" -> runDirect(bytes, info)
                        "image" -> runImage(bytes)
                        "soft" -> runSoft(bytes)
                        else -> "未知模式"
                    }
                ).append('\n')
            }
        }
        report.append("=".repeat(90)).append('\n')

        runCatching {
            val base = context.getExternalFilesDir(null) ?: context.filesDir
            val out = File(File(base, "log"), "headless.txt")
            out.parentFile?.mkdirs()
            out.appendText(report.toString())
            AppLog.i("HEADLESS 结果已写入 ${out.absolutePath}")
        }
        Unit
    }

    /** 全链路（不含界面合成）：探测 → 解码，和 ViewerScreen 的后台段一一对应 */
    private suspend fun runPipeline(bytes: ByteArray): String {
        val t0 = SystemClock.elapsedRealtime()
        val info = runCatching { AvifProbe.inspectFast(bytes) }.getOrNull()
        val probeMs = SystemClock.elapsedRealtime() - t0
        val outcome = try {
            AvifDecoder().decode(
                bytes,
                com.agallary.model.DecodeStrategy.AUTO,
                wideColor = true,
                trace = null,
                info = info
            )
        } catch (t: Throwable) {
            return "❌ 探测 ${probeMs}ms  解码异常：${t.message}"
        }
        val totalMs = SystemClock.elapsedRealtime() - t0
        val bmp = outcome.bitmap
        return if (bmp == null) {
            "❌ 探测 ${probeMs}ms  通道=${outcome.used}  ${outcome.error}"
        } else {
            val text = "✅ 通道=${outcome.used}  探测 ${probeMs}ms + 解码 ${totalMs - probeMs}ms " +
                "= 合计 ${totalMs}ms  ${bmp.width}×${bmp.height}"
            bmp.recycle()
            text
        }
    }

    /**
     * 用系统自带的**软件** AV1 解码器（C2）试同一张图，和 libavif 对比。
     * 目的：C2 组件在编解码服务里跑，可能用多线程；libavif 实测只吃 ~115% CPU（单核）。
     */
    private fun runSoftwareCodec(bytes: ByteArray): String {
        val names = listOf("c2.android.av1-dav1d.decoder", "c2.android.av1.decoder")
        var lastError = "无可用软件解码器"
        for (name in names) {
            val started = SystemClock.elapsedRealtime()
            val result = runCatching {
                DirectStillDecoder.decode(
                    bytes, 80L * 1024 * 1024 / 4, null,
                    allowAlpha = false, codecName = name
                )
            }
            val ms = SystemClock.elapsedRealtime() - started
            result.fold(
                onSuccess = { out ->
                    val text = "✅ $name  ${out.srcWidth}×${out.srcHeight} → " +
                        "${out.bitmap.width}×${out.bitmap.height}  解码 ${out.decodeMs}ms + " +
                        "读回 ${out.blitMs}ms = ${ms}ms"
                    out.bitmap.recycle()
                    return text
                },
                onFailure = { t ->
                    lastError = "$name：${t.message ?: t::class.java.simpleName}"
                }
            )
        }
        return "❌ $lastError"
    }

    /** 对照"旧扫描探测"与"结构化探测"的耗时，并核对结果是否一致 */
    private fun runProbe(bytes: ByteArray): String {
        runCatching { AvifProbe.inspect(bytes) }
        runCatching { AvifProbe.inspectFast(bytes) }

        val t1 = SystemClock.elapsedRealtime()
        val old = runCatching { AvifProbe.inspect(bytes) }.getOrNull()
        val oldMs = SystemClock.elapsedRealtime() - t1

        val t2 = SystemClock.elapsedRealtime()
        val fast = runCatching { AvifProbe.inspectFast(bytes) }.getOrNull()
        val fastMs = SystemClock.elapsedRealtime() - t2

        fun desc(i: AvifProbe.ContainerInfo?) = i?.let {
            "${it.width}×${it.height} ${it.av1?.bitDepth}bit/${it.av1?.chroma} " +
                "profile=${it.av1?.profile} alpha=${it.av1?.hasAlpha} grid=${it.grid}"
        } ?: "null"

        val same = desc(old) == desc(fast)
        return "旧扫描 ${oldMs}ms → ${desc(old)} ｜ 结构化 ${fastMs}ms → ${desc(fast)} ｜ 一致=${same}"
    }

    /**
     * 对照 ImageDecoder 的分配器：SOFTWARE（当前实现）vs 默认/HARDWARE。
     *
     * 目的：判断"原生比软解慢"到底是解码器慢，还是我们取像素的中间链路多了一次
     * GPU→CPU 拷贝。三者解的是同一个文件，差异只来自分配器。
     */
    private fun runAllocCompare(bytes: ByteArray): String {
        fun measure(label: String, allocator: Int): String {
            // 预热一次，避免首次调用把类加载/JIT 算进来
            runCatching { decodeWith(bytes, allocator) }
            val started = SystemClock.elapsedRealtime()
            val result = runCatching { decodeWith(bytes, allocator) }
            val ms = SystemClock.elapsedRealtime() - started
            return result.fold(
                onSuccess = { bmp ->
                    val text = "$label ${bmp.width}×${bmp.height} ${bmp.config} " +
                        "${bmp.byteCount / 1024 / 1024}MB → ${ms}ms"
                    bmp.recycle()
                    text
                },
                onFailure = { t -> "$label ❌ ${t.message ?: t::class.java.simpleName}" }
            )
        }

        val software = measure("SOFTWARE", ImageDecoder.ALLOCATOR_SOFTWARE)
        val hardware = measure("HARDWARE", ImageDecoder.ALLOCATOR_HARDWARE)
        val dflt = measure("DEFAULT ", ImageDecoder.ALLOCATOR_DEFAULT)

        // 把硬件位图拷成软件位图，量一次拷贝本身的代价
        val copyMs = runCatching {
            val bmp = decodeWith(bytes, ImageDecoder.ALLOCATOR_HARDWARE)
            val started = SystemClock.elapsedRealtime()
            val copy = bmp.copy(Bitmap.Config.ARGB_8888, false)
            val ms = SystemClock.elapsedRealtime() - started
            bmp.recycle()
            copy?.recycle()
            ms
        }.getOrDefault(-1L)

        return "$software ｜ $hardware ｜ $dflt ｜ 硬件→软件拷贝 ${copyMs}ms"
    }

    private fun decodeWith(bytes: ByteArray, allocator: Int): Bitmap {
        val source = ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))
        return ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
            decoder.allocator = allocator
            decoder.isMutableRequired = false
        }
    }

    /** 走 AvifDecoder 的完整准入逻辑，验证"最终用了哪条通道" */
    private suspend fun runAuto(bytes: ByteArray, info: AvifProbe.ContainerInfo?): String {
        val started = SystemClock.elapsedRealtime()
        return try {
            val decoder = AvifDecoder()
            val outcome = decoder.decode(
                bytes,
                com.agallary.model.DecodeStrategy.AUTO,
                wideColor = true,
                trace = null,
                info = info
            )
            val ms = SystemClock.elapsedRealtime() - started
            val bmp = outcome.bitmap
            val text = if (bmp == null) {
                "❌ ${ms}ms  通道=${outcome.used}  ${outcome.error}"
            } else {
                val t = "✅ 通道=${outcome.used}  ${bmp.width}×${bmp.height}  ${ms}ms" +
                    (outcome.fallbackReason?.let { "  说明=$it" } ?: "")
                bmp.recycle()
                t
            }
            text
        } catch (t: Throwable) {
            "❌ ${SystemClock.elapsedRealtime() - started}ms  ${t::class.java.simpleName}: ${t.message}"
        }
    }

    private fun runDirect(bytes: ByteArray, info: AvifProbe.ContainerInfo?): String {
        val started = SystemClock.elapsedRealtime()
        return try {
            val out = DirectStillDecoder.decode(bytes, 80L * 1024 * 1024 / 4)
            val total = SystemClock.elapsedRealtime() - started
            val text = "✅ ${out.srcWidth}×${out.srcHeight} → ${out.bitmap.width}×${out.bitmap.height}" +
                "  解码 ${out.decodeMs}ms + 读回 ${out.blitMs}ms = ${total}ms" +
                "  Alpha=${if (out.alpha) "有" else "无"}" +
                "  位图=${out.bitmap.byteCount / 1024 / 1024}MB" +
                "  亮度=${luma(out.bitmap)}"
            out.bitmap.recycle()
            text
        } catch (t: Throwable) {
            "❌ ${SystemClock.elapsedRealtime() - started}ms  ${t::class.java.simpleName}: ${t.message}"
        }
    }

    private fun runImage(bytes: ByteArray): String {
        val started = SystemClock.elapsedRealtime()
        return try {
            val src = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
            val bmp = ImageDecoder.decodeBitmap(src) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = false
            }
            val ms = SystemClock.elapsedRealtime() - started
            val text = "✅ ${bmp.width}×${bmp.height} ${bmp.config}  ${ms}ms  亮度=${luma(bmp)}"
            bmp.recycle()
            text
        } catch (t: Throwable) {
            "❌ ${SystemClock.elapsedRealtime() - started}ms  ${t.message}"
        }
    }

    private fun runSoft(bytes: ByteArray): String {
        val started = SystemClock.elapsedRealtime()
        return try {
            val coder = com.radzivon.bartoshyk.avif.coder.Coder()
            val declared = coder.getSize(bytes) ?: error("无法解析图片尺寸")
            val budget = 80L * 1024 * 1024 / 4
            val pixels = declared.width.toLong() * declared.height
            val bmp = if (pixels > budget) {
                val scale = kotlin.math.sqrt(budget.toDouble() / pixels)
                coder.decodeSampled(
                    bytes,
                    (declared.width * scale).toInt(),
                    (declared.height * scale).toInt(),
                    com.radzivon.bartoshyk.avif.coder.PreferredColorConfig.DEFAULT,
                    com.radzivon.bartoshyk.avif.coder.ScaleMode.RESIZE,
                    com.radzivon.bartoshyk.avif.coder.ScalingQuality.DEFAULT
                )
            } else {
                coder.decode(bytes)
            }
            val ms = SystemClock.elapsedRealtime() - started
            val text = "✅ ${bmp.width}×${bmp.height} ${bmp.config}  ${ms}ms  亮度=${luma(bmp)}"
            bmp.recycle()
            text
        } catch (t: Throwable) {
            "❌ ${SystemClock.elapsedRealtime() - started}ms  ${t.message}"
        }
    }

    /** 抽样亮度，用来判断解出来的是不是真画面（而不是全黑） */
    private fun luma(bitmap: Bitmap): String {
        val w = bitmap.width
        val h = bitmap.height
        var sum = 0L
        var count = 0
        val stepX = (w / 32).coerceAtLeast(1)
        val stepY = (h / 32).coerceAtLeast(1)
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val px = bitmap.getPixel(x, y)
                sum += ((px shr 16 and 0xFF) * 299 + (px shr 8 and 0xFF) * 587 + (px and 0xFF) * 114) / 1000
                count++
                x += stepX
            }
            y += stepY
        }
        return if (count > 0) "均值${sum / count}" else "?"
    }
}
