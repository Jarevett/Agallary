package com.agallary.decode

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.SystemClock
import com.agallary.model.DecodeOutcome
import com.agallary.model.DecodeStrategy
import com.agallary.util.AppLog
import com.agallary.util.PerfTrace
import com.radzivon.bartoshyk.avif.coder.Coder
import com.radzivon.bartoshyk.avif.coder.PreferredColorConfig
import com.radzivon.bartoshyk.avif.coder.ScaleMode
import com.radzivon.bartoshyk.avif.coder.ScalingQuality
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.sqrt

/**
 * AVIF 双通道解码器。
 *
 * 通道 A：系统原生 ImageDecoder（Android 12+，可能是厂商的硬件/平台解码器）
 * 通道 B：内置 libavif + dav1d 软解码
 *
 * 【1.2.0 的判断逻辑】
 * 不再"先盲目试原生、失败再回退"，而是先看容器头 + 本机能力表决定要不要试：
 * 见 [NativePolicy]。这样：
 * · 单边超过本机上限的图（实测 K50 是 >4096）**零成本**直接软解，不再白花 400~500ms；
 * · 上限以内的图稳定走原生（比软解快 2~8 倍）；
 * · 只有"未知区间"才试一次，结果记进能力表。
 *
 * 位深策略保持：源 >10bit 且用户开了宽色深时，原生若只给 8bit，就改走软解保住宽色深。
 */
class AvifDecoder {

    private companion object {
        /** 单张位图允许的最大字节数，留出余量（Canvas 硬限制是 100MB） */
        /** 常规预算上限（字节）：具体值由 [BitmapBudget] 按画布上限与设备内存自适应 */
        const val MAX_BITMAP_BYTES = 200L * 1024 * 1024

        /**
         * 原生解码的兜底超时。
         *
         * 不是主要防线（主要防线是 [NativeSelfTest] 的开机自检），只是防止
         * 某些厂商解码器在异常状态下无限期挂住。正常机型远用不到这个值：
         * 实测 K50 上 4096×4096 只要 875ms。
         */
        const val NATIVE_TIMEOUT_MS = 12_000L

        /** 预热用的占位数据：走一次 JNI 就会加载原生库 */
        val WARMUP = ByteArray(32)
    }

    private val coder: Coder by lazy { Coder() }
    val capabilities: DeviceCapabilities get() = caps

    private val caps = DeviceCapabilities(com.agallary.AgallaryApp.context)

    fun looksSupported(bytes: ByteArray): Boolean =
        runCatching { coder.isSupportedImage(bytes) }.getOrDefault(false)

    fun sizeOf(bytes: ByteArray): Pair<Int, Int>? =
        runCatching { coder.getSize(bytes) }.getOrNull()?.let { it.width to it.height }

    /** 本机能力摘要（诊断用） */
    fun capabilitySummary(): String = buildString {
        append(caps.describe())
        append("；硬解边界=")
        if (CodecLimits.hwMaxWidth > 0) {
            append(CodecLimits.hwMaxWidth).append('×').append(CodecLimits.hwMaxHeight)
        } else {
            append("无硬件解码器")
        }
    }

    /** 重新学习本机原生上限（诊断/设置里可调用） */
    fun resetCapabilityLearning() {
        caps.resetSizeLearning()
        CodecLimits.clearSizeCache()
        AppLog.i("已清除本机原生解码能力记录（含自检结论），下次会重新学习")
    }

    /** 开机自检结论（诊断用） */
    fun selfTestState(): NativeSelfTest.State = NativeSelfTest.stateOf(caps)

    /**
     * 预热：加载原生解码库 + 跑一次原生自检。
     *
     * 自检必须在用户点开第一张图之前完成，否则那张图会白等 4 秒（坏机型）。
     * 好在正常机型自检只要 100ms 以内，坏机型 4 秒——都在应用启动后、
     * 用户选完文件之前就能出结论。
     */
    suspend fun preload() = withContext(Dispatchers.Default) {
        runCatching { coder.isSupportedImage(WARMUP) }
        runCatching { NativeSelfTest.ensure(com.agallary.AgallaryApp.context, caps) }
        // 枚举 AV1 解码器能力（MediaCodecList + getCapabilitiesForType）实测要 ~100ms，
        // 它会压在"探测 → 解码"之间变成首图的等待，挪到启动预热里做掉。
        runCatching { CodecLimits.declaredMaxEdge }
        // 同一张样本在两条通道上各跑 3 次，谁快用谁（不写死机型，见 ChannelCalibration）
        runCatching { ChannelCalibration.ensure(caps) }
        // 平台通道坏了才会用直连，这时提前把 EGL 上下文 + 解码器服务焐热：
        // 实测 8K 首次解码 1422ms、同进程第二次 790ms，差的 600ms 全在冷启动上。
        if (NativePolicy.shouldPreferDirect(caps)) {
            // 预热会和「用户已经打开的首图」并行：大图软解本身是多线程 CPU 密集，
            // 预热再抢核会把首帧拖慢（实测同一张超 8K：0.66s ~ 1.7s 波动）。
            // 降到后台优先级，让首图优先。
            val previousPriority = runCatching {
                android.os.Process.getThreadPriority(android.os.Process.myTid())
            }.getOrNull()
            runCatching {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            }
            try {
                runCatching {
                    val bytes = com.agallary.AgallaryApp.context.assets
                        .open("warmup.avif").use { it.readBytes() }
                    val started = SystemClock.elapsedRealtime()
                    val warm = DirectStillDecoder.decode(bytes, 80L * 1024 * 1024 / 4)
                    warm.bitmap.recycle()
                    AppLog.i("直连预热完成，耗时 ${SystemClock.elapsedRealtime() - started}ms")
                }.onFailure { AppLog.w("直连预热失败：${it.message}") }
            } finally {
                if (previousPriority != null) {
                    runCatching { android.os.Process.setThreadPriority(previousPriority) }
                }
            }
        }
        Unit
    }

    suspend fun decode(
        bytes: ByteArray,
        strategy: DecodeStrategy,
        wideColor: Boolean = true,
        trace: PerfTrace? = null,
        info: AvifProbe.ContainerInfo? = null,
        fullResolution: Boolean = false
    ): DecodeOutcome = withContext(Dispatchers.Default) {
        val started = System.currentTimeMillis()
        fun now() = System.currentTimeMillis() - started

        val av1 = info?.av1
        val declaredBits = av1?.bitDepth ?: 8
        // 位图预算：画布上限（系统硬限制）与设备内存取小
        val budgetBytes = if (fullResolution) BitmapBudget.fullBytes() else BitmapBudget.normalBytes()

        // 超大图降色彩深度：**只要 ARGB_8888 在预算内装不下**（哪怕只差一点），就改用 RGB_565。
        // 565 每像素 2 字节，同样的内存能解出一倍像素，线性分辨率约 1.41×：
        //   · 8192×8192：8888 要 268MB 只能缩到 4857²，565 只要 134MB（仍超 90MB 预算时再缩，但能到 6708²）
        //   · 7678×4314：8888 要 126MB 被迫缩，565 只要 63MB 直接原尺寸
        // 代价是 8bit 精度（渐变可能有轻微色阶）且没有透明通道，所以只在源 8bit、无 Alpha 时启用。
        val srcPixels = info?.pixels ?: 0L
        val useLowColor = declaredBits <= 8 && av1?.hasAlpha != true && srcPixels > 0 &&
            srcPixels * 4 > budgetBytes
        val bytesPerPixel = when {
            wideColor && declaredBits > 8 -> 8L
            useLowColor -> 2L
            else -> 4L
        }
        val budgetPx = budgetBytes / bytesPerPixel
        val needScaling = info != null && info.pixels > budgetPx
        // 直连通道走 GL + 位图读回，内存开销更大，始终用常规预算
        val directBudgetPx = BitmapBudget.normalBytes() / 4

        fun fail(message: String, used: DecodeStrategy) = DecodeOutcome(
            bitmap = null,
            used = used,
            error = message,
            elapsedMs = now()
        ).also { AppLog.e("解码失败（$used）：$message") }

        AppLog.d(
            "开始解码：策略=$strategy，输入 ${bytes.size} 字节，" +
                "容器 ${info?.width ?: 0}×${info?.height ?: 0}，单边 ${info?.maxEdge ?: 0}，" +
                "源位深=${declaredBits}bit/${av1?.chroma ?: "?"}/档次=${av1?.profile ?: "?"}，" +
                "Alpha=${av1?.hasAlpha ?: false}，grid=${info?.grid ?: false}，" +
                "宽色深=$wideColor，需缩放=$needScaling，位图预算=${budgetBytes / 1024 / 1024}MB" +
                    (if (useLowColor) "，色彩=RGB_565（省内存换分辨率）" else "") +
                    (if (fullResolution) "（原图模式）" else "")
        )

        /** 软解（必要时按预算缩放）——只有这条路径会初始化 libavif */
        fun software(reason: String?): DecodeOutcome {
            // 软解是单线程 CPU 密集任务。默认优先级下，big.LITTLE 机型可能把它排到小核上，
            // 实测同一张 7844×4550：一台 0.97s、另一台 10.8s，CPU 占用都只有 ~118%（单核）。
            // 把解码线程提到 DISPLAY 级（-4）能让调度器优先给大核，结束后恢复。
            val previousPriority = runCatching { android.os.Process.getThreadPriority(android.os.Process.myTid()) }.getOrNull()
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY) }
            try {
            // 尺寸优先用探测结果：libavif 的 getSize() 要把容器再解析一遍，
            // 8K 实测 143ms，而探测（结构化）只要 1~2ms。
            val srcW: Int
            val srcH: Int
            if (info != null && info.width > 0 && info.height > 0) {
                srcW = info.width
                srcH = info.height
            } else {
                val declared = runCatching { coder.getSize(bytes) }.getOrNull()
                if (declared == null) return fail("无法解析图片尺寸", DecodeStrategy.SOFTWARE)
                srcW = declared.width
                srcH = declared.height
            }
            trace?.mark("软解读尺寸")
            val target = BitmapBudget.target(srcW, srcH, budgetPx)
            if (target != null) {
                AppLog.w(
                    "${srcW}×$srcH 的位图超出 ${budgetPx * bytesPerPixel / 1024 / 1024}MB 预算，" +
                        "按 ${target.first}×${target.second} 缩放解码"
                )
            }
            val bmp = try {
                if (target != null) {
                    coder.decodeSampled(
                        bytes, target.first, target.second,
                        colorConfig(wideColor, useLowColor), ScaleMode.RESIZE, ScalingQuality.DEFAULT
                    )
                } else {
                    coder.decode(bytes, colorConfig(wideColor, useLowColor))
                }
            } catch (oom: OutOfMemoryError) {
                // 原图模式把堆撑爆了：自动退回常规预算，别让用户只看到"失败"
                if (target == null) {
                    val fallback = BitmapBudget.target(srcW, srcH, BitmapBudget.normalBytes() / bytesPerPixel)
                    AppLog.w("原图解码内存不足，自动退回 ${fallback?.first}×${fallback?.second}")
                    if (fallback != null) {
                        runCatching {
                            coder.decodeSampled(
                                bytes, fallback.first, fallback.second,
                                colorConfig(wideColor, useLowColor), ScaleMode.RESIZE, ScalingQuality.DEFAULT
                            )
                        }.getOrNull()?.let { scaled ->
                            return DecodeOutcome(
                                bitmap = scaled,
                                used = DecodeStrategy.SOFTWARE,
                                sourceWidth = srcW,
                                sourceHeight = srcH,
                                elapsedMs = now(),
                                fallbackReason = "原图解码内存不足，已按 ${fallback.first}×${fallback.second} 解码"
                            )
                        }
                    }
                }
                return fail("图片太大，内存不足", DecodeStrategy.SOFTWARE)
            } catch (t: Throwable) {
                return fail(t.message ?: t::class.java.simpleName, DecodeStrategy.SOFTWARE)
            }
            trace?.mark("软解完成")
            return DecodeOutcome(
                bitmap = bmp,
                used = DecodeStrategy.SOFTWARE,
                fellBack = reason != null,
                fallbackReason = reason,
                sourceWidth = srcW,
                sourceHeight = srcH,
                elapsedMs = now(),
                // 本机整体没有原生通道时，界面上不该显示成"异常回退"
                nativeUnavailable = NativeSelfTest.stateOf(caps) == NativeSelfTest.State.UNAVAILABLE
            )
            } finally {
                if (previousPriority != null) {
                    runCatching { android.os.Process.setThreadPriority(previousPriority) }
                }
            }
        }

        /**
         * 通道 C：直连硬解（绕过 ImageDecoder，自己喂 MediaCodec）。
         *
         * 放在最前面试，因为它是三通道里最快的（8K 实测 1.5s vs 软解 11s），
         * 而且在 ImageDecoder 坏掉的机型上是唯一可用的原生路径。
         * 失败就返回 null 交给下游通道，不在这里兜底。
         */
        fun direct(): DecodeOutcome? {
            val verdict = NativePolicy.decideDirect(info, caps, wideColor)
            if (!verdict.allow) {
                AppLog.i("直连准入判定：跳过 —— ${verdict.reason}")
                return null
            }
            AppLog.i("直连准入判定：尝试 —— ${verdict.reason}")
            return try {
                val out = DirectStillDecoder.decode(
                    bytes, directBudgetPx, trace,
                    allowAlpha = caps.directAlphaState != 2
                )
                if (out.alpha) {
                    caps.directAlphaState = 1
                } else if (out.alphaFailed) {
                    caps.directAlphaState = 2
                    AppLog.w("能力表更新：本机直连通道解不了 Alpha 辅助图，后续按不透明处理")
                }
                NativePolicy.recordDirectSuccess(caps)
                DecodeOutcome(
                    bitmap = out.bitmap,
                    used = DecodeStrategy.HARDWARE_DIRECT,
                    sourceWidth = out.srcWidth,
                    sourceHeight = out.srcHeight,
                    elapsedMs = now()
                )
            } catch (t: Throwable) {
                val failure = t as? DirectStillDecoder.Failure
                if (failure?.sizeUnsupported == true && info != null) {
                    // 只是这个尺寸不行：记进尺寸缓存，别的尺寸照用
                    CodecLimits.markSizeUnsupported(info.width, info.height)
                }
                NativePolicy.recordDirectFailure(caps, failure?.fatal == true)
                AppLog.w(
                    "直连硬解失败${if (t is DirectStillDecoder.Failure && t.fatal) "（整机级）" else ""}：" +
                        (t.message ?: t::class.java.simpleName)
                )
                null
            }
        }

        when (strategy) {
            DecodeStrategy.SOFTWARE -> software(null)

            DecodeStrategy.NATIVE -> {
                val preferDirect = NativePolicy.shouldPreferDirect(caps)
                if (preferDirect) direct()?.let { return@withContext it }
                if (!strategy.nativeAvailable) {
                    if (!preferDirect) direct()?.let { return@withContext it }
                    return@withContext fail(
                        "本机系统（Android ${android.os.Build.VERSION.RELEASE}）没有原生 AVIF 解码器，请改用软解码",
                        DecodeStrategy.NATIVE
                    )
                }
                val native = runCatching { decodeNative(bytes, bytesPerPixel, NativeAttempt()) }.getOrElse { t ->
                    // 用户强制原生时也要分类：创建失败说明本机根本没这条通道
                    if (NativePolicy.isCodecCreationFailure(t.message ?: "")) {
                        caps.nativeSelfTest = NativeSelfTest.State.UNAVAILABLE.code
                        caps.nativeSelfTestMs = now().toInt()
                        caps.clearSizeLearning()
                        AppLog.w("判定：本机原生解码通道不可用（解码器创建失败）")
                        return@withContext fail(
                            "本机原生解码通道不可用（系统无法创建 AV1 解码器），请改用软解码",
                            DecodeStrategy.NATIVE
                        )
                    }
                    if (!preferDirect) direct()?.let { return@withContext it }
                    return@withContext fail(describe(t, "系统原生解码失败"), DecodeStrategy.NATIVE)
                }
                trace?.mark("原生结束")
                NativePolicy.recordSuccess(caps, info?.maxEdge ?: 0, native.usedTarget)
                DecodeOutcome(
                    bitmap = native.bitmap,
                    used = DecodeStrategy.NATIVE,
                    sourceWidth = native.width,
                    sourceHeight = native.height,
                    elapsedMs = now()
                )
            }

            DecodeStrategy.AUTO -> {
                val preferDirect = NativePolicy.shouldPreferDirect(caps)
                if (preferDirect) direct()?.let { return@withContext it }

                // 标定结论：这台机上软解比 ImageDecoder 快（实测天玑 8100 快一倍）。
                // 软解失败再回落到原生，行为不变、只是顺序换了。
                if (useLowColor) {
                    // ImageDecoder 只能产出 ARGB_8888/F16，喂不了 565；只有软解能省这一半内存
                    return@withContext software("超大图改用 RGB_565 解码以保留原始分辨率")
                }
                if (caps.channelPref == PREF_SOFTWARE) {
                    val soft = software("本机标定：软解比系统原生更快")
                    if (soft.bitmap != null) return@withContext soft
                    AppLog.w("标定偏好软解，但软解失败（${soft.error}），改试原生")
                }
                if (!strategy.nativeAvailable) {
                    AppLog.i("本机无原生 AVIF 解码器（Android ${android.os.Build.VERSION.RELEASE}），直接软解")
                    return@withContext software("本机没有原生 AVIF 解码器")
                }

                val verdict = NativePolicy.decide(info, caps, wideColor, needScaling)
                AppLog.i("原生准入判定：${if (verdict.allow) "试原生" else "直接软解"} —— ${verdict.reason}")
                if (!verdict.allow) {
                    // 平台通道主动跳过（尺寸/位深）时，直连仍可能吃得下 —— 兜底试一次
                    if (!preferDirect) direct()?.let { return@withContext it }
                    return@withContext software(verdict.reason)
                }

                val attempt = NativeAttempt()
                var timedOut = false
                val native = runCatching {
                    val r = withTimeoutOrNull(NATIVE_TIMEOUT_MS) {
                        withContext(Dispatchers.IO) { decodeNative(bytes, budgetPx, attempt) }
                    }
                    if (r == null) timedOut = true
                    r
                }
                trace?.mark("原生结束")
                val ok = native.getOrNull()
                if (ok != null) {
                    // 位深守卫：源 >8bit 但原生只给 8bit → 改走软解保住宽色深
                    val nativeBits = bitsOf(ok.bitmap)
                    if (wideColor && declaredBits > 8 && nativeBits <= 8) {
                        AppLog.w("原生把 ${declaredBits}bit 降成了 ${nativeBits}bit，改走软解保住宽色深")
                        val soft = software("原生解码把 ${declaredBits}bit 降为 8bit，已改用软解保留宽色深")
                        if (soft.bitmap != null) return@withContext soft
                        AppLog.w("软解也没成功，退回原生结果")
                    } else {
                        NativePolicy.recordSuccess(caps, info?.maxEdge ?: 0, ok.usedTarget)
                    }
                    return@withContext DecodeOutcome(
                        bitmap = ok.bitmap,
                        used = DecodeStrategy.NATIVE,
                        sourceWidth = ok.width,
                        sourceHeight = ok.height,
                        elapsedMs = now()
                    )
                }

                val thrown = native.exceptionOrNull()
                val reason = if (timedOut) {
                    "原生解码超时（${NATIVE_TIMEOUT_MS / 1000} 秒未返回）"
                } else {
                    describe(thrown, "原生解码失败")
                }
                // 分类处理：解码器"创建阶段"就失败 → 整机级不可用，
                // 与尺寸无关，任何图片都解不了，直接标记后永久走软解。
                if (thrown != null && NativePolicy.isCodecCreationFailure(thrown.message ?: "")) {
                    caps.nativeSelfTest = NativeSelfTest.State.UNAVAILABLE.code
                    caps.nativeSelfTestMs = now().toInt()
                    caps.clearSizeLearning()
                    AppLog.w("判定：本机原生解码通道不可用（解码器创建失败），后续全部直接软解，不再浪费尝试时间")
                } else {
                    NativePolicy.recordFailure(caps, info?.maxEdge ?: 0, attempt.usedTarget, thrown?.message)
                }
                AppLog.w("原生解码失败，回退软解。原因：$reason")

                // 平台通道失败后再给直连一次机会（例如声明上限太小、但解码器实际能吃下）
                if (!preferDirect) direct()?.let { return@withContext it }

                val soft = software(reason)
                if (soft.bitmap == null) {
                    return@withContext fail("原生失败（$reason），软解也失败（${soft.error ?: "未知"}）", DecodeStrategy.SOFTWARE)
                }
                return@withContext soft
            }

            // 内部通道，正常不会由用户直接选中；真被选中时只走直连，失败就报错
            DecodeStrategy.HARDWARE_DIRECT ->
                direct() ?: fail("直连硬解不可用", DecodeStrategy.HARDWARE_DIRECT)
        }
    }

    /** 宽色深交给库自己挑（实测 DEFAULT 比强制 RGBA_8888 / 1010102 都快） */
    private fun colorConfig(wideColor: Boolean, lowColor: Boolean = false): PreferredColorConfig = when {
        lowColor -> PreferredColorConfig.RGB_565
        wideColor -> PreferredColorConfig.DEFAULT
        else -> PreferredColorConfig.RGBA_8888
    }

    /** 记录一次原生尝试的关键事实（失败时也要能拿到） */
    private class NativeAttempt {
        var usedTarget = false
    }

    /** 原生通道结果 */
    private class NativeResult(
        val bitmap: Bitmap,
        val width: Int,
        val height: Int,
        /** 是否用了 setTargetSize（用于学习"本机能否缩着解"） */
        val usedTarget: Boolean
    )

    /**
     * 通道 A：系统原生解码。
     * 尺寸由 onHeaderDecoded 给出；超出位图预算时让解码器直接产出目标尺寸。
     */
    private fun decodeNative(bytes: ByteArray, budgetPx: Long, attempt: NativeAttempt): NativeResult {
        var srcW = 0
        var srcH = 0
        val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
        val bmp = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            srcW = info.size.width
            srcH = info.size.height
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = false
            BitmapBudget.target(srcW, srcH, budgetPx)?.let { target ->
                decoder.setTargetSize(target.first, target.second)
                attempt.usedTarget = true
            }
        }
        return NativeResult(bmp, srcW, srcH, attempt.usedTarget)
    }

    private fun bitsOf(bitmap: Bitmap): Int = when (bitmap.config) {
        Bitmap.Config.RGBA_F16 -> 16
        Bitmap.Config.RGBA_1010102 -> 10
        else -> 8
    }

    private fun describe(t: Throwable?, prefix: String): String {
        if (t == null) return "$prefix：未知原因"
        val detail = t.message?.takeIf { it.isNotBlank() } ?: t::class.java.simpleName
        return "$prefix：$detail"
    }
}
