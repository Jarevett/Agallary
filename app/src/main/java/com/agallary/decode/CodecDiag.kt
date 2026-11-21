package com.agallary.decode

import android.content.Context
import android.graphics.ImageDecoder
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import com.agallary.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer

/**
 * 【仅调试版】解码器实例化诊断。
 *
 * 目的：区分两种完全不同的故障：
 *   A. **解码器创建就失败**（驱动/HAL/服务层问题）→ 该机型原生通道彻底不可用
 *   B. **创建成功，送帧才失败**（帧参数不支持）→ 是尺寸/格式的问题，可以按尺寸规避
 *
 * 判断方法：对系统里每个声明支持 `video/av01` 的组件，单独 `createDecoderByType(name)`
 * 一次并记录耗时与异常。若连创建都抛错，那就是 A。
 *
 * 触发：
 *   adb shell am start -n com.agallary/.MainActivity --ez codecdiag true
 */
object CodecDiag {

    private const val MIME = MediaFormat.MIMETYPE_VIDEO_AV1 // "video/av01"

    suspend fun run(context: Context) = withContext(Dispatchers.Default) {
        val report = StringBuilder()
        report.append("AV1 解码器实例化诊断\n")
        report.append("设备: ").append(android.os.Build.MANUFACTURER).append(' ')
            .append(android.os.Build.MODEL).append('\n')
        report.append("系统: Android ").append(android.os.Build.VERSION.RELEASE)
            .append(" (API ").append(android.os.Build.VERSION.SDK_INT).append(")\n")
        report.append("-".repeat(92)).append('\n')

        val names = mutableListOf<String>()
        runCatching {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            list.codecInfos.forEach { info ->
                if (info.isEncoder) return@forEach
                if (info.supportedTypes.any { it.equals(MIME, ignoreCase = true) }) {
                    names.add(info.name)
                    report.append("声明: ").append(info.name)
                        .append(if (info.isHardwareAccelerated) "  [硬件]" else "  [软件]")
                        .append('\n')
                }
            }
        }.onFailure { report.append("枚举解码器失败: ${it.message}\n") }
        if (names.isEmpty()) report.append("系统未声明任何 video/av01 解码器\n")
        report.append("-".repeat(92)).append('\n')

        // 1) 逐个显式创建
        names.forEach { name ->
            val started = System.currentTimeMillis()
            val outcome = runCatching { MediaCodec.createDecoderByType(name) }
            val ms = System.currentTimeMillis() - started
            outcome.fold(
                onSuccess = { codec ->
                    report.append("创建 $name -> OK  ${ms}ms  (实际=${codec.name})\n")
                    AppLog.i("CODECDIAG 创建 $name -> OK ${ms}ms")
                    runCatching { codec.release() }
                },
                onFailure = { t ->
                    report.append("创建 $name -> 失败 ${ms}ms  ${t::class.java.simpleName}: ${t.message}\n")
                    AppLog.w("CODECDIAG 创建 $name -> 失败 ${ms}ms ${t.message}")
                }
            )
        }

        // 2) 按 MIME 让系统自己挑（ImageDecoder 走的就是这条路）
        run {
            val started = System.currentTimeMillis()
            val outcome = runCatching { MediaCodec.createDecoderByType(MIME) }
            val ms = System.currentTimeMillis() - started
            outcome.fold(
                onSuccess = { codec ->
                    report.append("按 MIME 创建 -> OK  ${ms}ms  (选中=${codec.name})\n")
                    AppLog.i("CODECDIAG 按 MIME 创建 -> OK ${ms}ms 选中=${codec.name}")
                    runCatching { codec.release() }
                },
                onFailure = { t ->
                    report.append("按 MIME 创建 -> 失败 ${ms}ms  ${t::class.java.simpleName}: ${t.message}\n")
                    AppLog.w("CODECDIAG 按 MIME 创建 -> 失败 ${ms}ms ${t.message}")
                }
            )
        }

        // 3) 顺带记录 ImageDecoder 对内置 64×64 样本的结果（最干净的最小复现）
        run {
            val bytes = runCatching {
                context.assets.open("selftest.avif").use { it.readBytes() }
            }.getOrNull()
            if (bytes == null) {
                report.append("自检样本缺失\n")
            } else {
                val started = System.currentTimeMillis()
                val outcome = runCatching { NativeSelfTest.decodeNativeOnce(bytes) }
                val ms = System.currentTimeMillis() - started
                outcome.fold(
                    onSuccess = { bmp ->
                        report.append("ImageDecoder 64x64 -> OK ${ms}ms ${bmp.width}x${bmp.height}\n")
                        bmp.recycle()
                    },
                    onFailure = { t ->
                        report.append("ImageDecoder 64x64 -> 失败 ${ms}ms ${t.message}\n")
                    }
                )
            }
        }

        // 4) 对照实验：同一张 64×64 AVIF，换不同分配器 / 目标尺寸
        //    目的是判断"是不是我们传的参数导致失败"，还是平台这条通道本身不通
        report.append("-".repeat(92)).append('\n')
        report.append("对照：同一张 64×64 AVIF，不同 ImageDecoder 选项\n")
        runCatching { context.assets.open("selftest.avif").use { it.readBytes() } }.getOrNull()?.let { avif ->
            val variants = listOf<Triple<String, Int, Pair<Int, Int>?>>(
                Triple("默认分配器", -1, null),
                Triple("软件分配器", ImageDecoder.ALLOCATOR_SOFTWARE, null),
                Triple("硬件分配器", ImageDecoder.ALLOCATOR_HARDWARE, null),
                Triple("软件分配器+目标32x32", ImageDecoder.ALLOCATOR_SOFTWARE, 32 to 32)
            )
            variants.forEach { (label, alloc, target) ->
                val started = System.currentTimeMillis()
                val outcome = runCatching {
                    val src = ImageDecoder.createSource(ByteBuffer.wrap(avif))
                    ImageDecoder.decodeBitmap(src) { decoder, _, _ ->
                        if (alloc >= 0) decoder.allocator = alloc
                        decoder.isMutableRequired = false
                        target?.let { decoder.setTargetSize(it.first, it.second) }
                    }
                }
                val ms = System.currentTimeMillis() - started
                outcome.fold(
                    onSuccess = { bmp ->
                        report.append("  $label -> OK ${ms}ms ${bmp.width}x${bmp.height} ${bmp.config}\n")
                        bmp.recycle()
                    },
                    onFailure = { t ->
                        report.append("  $label -> 失败 ${ms}ms ${t.message}\n")
                    }
                )
            }
        }

        // 5) 对照实验：ImageDecoder 解 JPEG / PNG（证明这条 API 本身是否正常）
        report.append("-".repeat(92)).append('\n')
        report.append("对照：ImageDecoder 解 JPEG / PNG（验证 API 本身是否可用）\n")
        val probeBitmap = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
        listOf(
            "JPEG" to android.graphics.Bitmap.CompressFormat.JPEG,
            "PNG" to android.graphics.Bitmap.CompressFormat.PNG
        ).forEach { (label, format) ->
            val encoded = java.io.ByteArrayOutputStream()
            probeBitmap.compress(format, 90, encoded)
            val data = encoded.toByteArray()
            val started = System.currentTimeMillis()
            val outcome = runCatching {
                val src = ImageDecoder.createSource(ByteBuffer.wrap(data))
                ImageDecoder.decodeBitmap(src) { decoder, _, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }
            val ms = System.currentTimeMillis() - started
            outcome.fold(
                onSuccess = { bmp ->
                    report.append("  $label -> OK ${ms}ms ${bmp.width}x${bmp.height}\n")
                    bmp.recycle()
                },
                onFailure = { t ->
                    report.append("  $label -> 失败 ${ms}ms ${t.message}\n")
                }
            )
        }
        probeBitmap.recycle()

        // 6) 直连 MediaCodec 解 AV1（判定厂商解码器本身到底能不能解 AV1）
        //    用一段 320×240 的 av01 视频喂给解码器，只看"能不能解出帧"。
        //    这一步决定了"绕过 ImageDecoder 自己走 MediaCodec"这条路是否值得做。
        report.append("-".repeat(92)).append('\n')
        report.append("判定：直连 MediaCodec 解 AV1 视频（320×240）\n")
        report.append(decodeAv1Video(context))

        report.append("-".repeat(92)).append('\n')
        runCatching {
            val base = context.getExternalFilesDir(null) ?: context.filesDir
            val out = File(File(base, "log"), "codec-diag.txt")
            out.parentFile?.mkdirs()
            out.writeText(report.toString())
            AppLog.i("CODECDIAG 报告已写入 ${out.absolutePath}")
        }
    }

    /**
     * 直连 MediaCodec 解码一段 AV1 视频，返回人类可读的结论。
     *
     * 输出到 SurfaceTexture 而不是 ByteBuffer：视频解码器的 ByteBuffer 输出模式
     * 在新系统上普遍被废弃，Surface 模式才代表真实可用性。
     */
    private fun decodeAv1Video(context: Context): String {
        val file = File(context.filesDir, "av1test.mp4")
        if (!file.exists()) return "  测试视频缺失（${file.absolutePath}）\n"

        var extractor: android.media.MediaExtractor? = null
        var codec: MediaCodec? = null
        var surfaceTexture: android.graphics.SurfaceTexture? = null
        var surface: android.view.Surface? = null
        val sb = StringBuilder()
        try {
            extractor = android.media.MediaExtractor()
            extractor.setDataSource(file.absolutePath)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) {
                    trackIndex = i
                    format = f
                    break
                }
            }
            if (trackIndex < 0 || format == null) return "  测试文件里没有视频轨道\n"
            extractor.selectTrack(trackIndex)

            surfaceTexture = android.graphics.SurfaceTexture(0)
            surface = android.view.Surface(surfaceTexture)
            val started = System.currentTimeMillis()
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            val createMs = System.currentTimeMillis() - started
            codec.configure(format, surface, null, 0)
            codec.start()
            sb.append("  解码器=").append(codec.name).append("，创建 ${createMs}ms\n")

            val info = MediaCodec.BufferInfo()
            var frames = 0
            var sawFormat = false
            var outW = 0
            var outH = 0
            var fed = 0
            val deadline = System.currentTimeMillis() + 8_000
            var inputDone = false
            while (System.currentTimeMillis() < deadline) {
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val buffer = codec.getInputBuffer(inIndex)!!
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(
                                inIndex, 0, size, extractor.sampleTime, 0
                            )
                            fed++
                            extractor.advance()
                        }
                    }
                }
                when (val outIndex = codec.dequeueOutputBuffer(info, 10_000)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = codec.outputFormat
                        outW = f.getInteger(MediaFormat.KEY_WIDTH)
                        outH = f.getInteger(MediaFormat.KEY_HEIGHT)
                        sawFormat = true
                        sb.append("  输出格式：").append(outW).append('x').append(outH)
                            .append(" colorFormat=")
                            .append(runCatching { f.getInteger(MediaFormat.KEY_COLOR_FORMAT) }.getOrDefault(-1))
                            .append('\n')
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    else -> {
                        if (outIndex >= 0) {
                            if (info.size > 0 || info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM == 0) {
                                frames++
                            }
                            codec.releaseOutputBuffer(outIndex, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                        }
                    }
                }
            }
            sb.append("  送入 $fed 帧，解出 $frames 帧，格式回调=")
                .append(sawFormat).append("，总耗时=")
                .append(System.currentTimeMillis() - started).append("ms\n")
            sb.append("  结论：").append(
                when {
                    frames > 0 -> "✅ 厂商解码器可正常解 AV1 帧（ImageDecoder 的 AVIF 通路是坏的，但直连可行）"
                    sawFormat -> "⚠️ 能协商出输出格式但没有解出帧，解码器基本不可用"
                    else -> "❌ 连输出格式都没协商出来，厂商解码器实际不可用"
                }
            ).append('\n')
        } catch (t: Throwable) {
            sb.append("  异常：").append(t::class.java.simpleName).append(": ").append(t.message).append('\n')
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor?.release() }
            runCatching { surface?.release() }
            runCatching { surfaceTexture?.release() }
        }
        return sb.toString()
    }
}
