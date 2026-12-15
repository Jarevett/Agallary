package com.agallary.decode

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.os.Build
import android.os.SystemClock
import com.agallary.model.DecodeOutcome
import com.agallary.model.DecodeStrategy
import com.agallary.util.AppLog
import com.agallary.util.PerfTrace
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

    val capabilities: DeviceCapabilities get() = caps

    private val caps = DeviceCapabilities(com.agallary.AgallaryApp.context)

    fun looksSupported(bytes: ByteArray): Boolean =
        runCatching { AvifSoftwareDecoder.isSupportedImage(bytes) }.getOrDefault(false)

    fun sizeOf(bytes: ByteArray): Pair<Int, Int>? =
        runCatching { AvifSoftwareDecoder.getSize(bytes) }.getOrNull()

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
        runCatching { HdrNativeDecoder.ensureAv1Ready() }
        runCatching { NativeSelfTest.ensure(com.agallary.AgallaryApp.context, caps) }
        // 枚举 AV1 解码器能力（MediaCodecList + getCapabilitiesForType）实测要 ~100ms，
        // 它会压在"探测 → 解码"之间变成首图的等待，挪到启动预热里做掉。
        runCatching { CodecLimits.declaredMaxEdge }
        // 平台通道坏了才会用直连，这时提前把 EGL 上下文 + 解码器服务焐热：
        if (NativePolicy.shouldPreferDirect(caps)) {
            val previousPriority = runCatching {
                android.os.Process.getThreadPriority(android.os.Process.myTid())
            }.getOrNull()
            runCatching {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            }
            try {
                runCatching {
                    val bytes = com.agallary.AgallaryApp.context.assets
                        .open("selftest.avif").use { it.readBytes() }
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
        fullResolution: Boolean = false,
        preferP3: Boolean = false,
        maxSidePx: Int = 0
    ): DecodeOutcome = withContext(Dispatchers.Default) {
        val started = System.currentTimeMillis()
        fun now() = System.currentTimeMillis() - started

        val resolvedInfo = info ?: runCatching { AvifProbe.inspectFast(bytes) }.getOrNull()
        val av1 = resolvedInfo?.av1
        val declaredBits = av1?.bitDepth ?: 8
        val isHdrSource = resolvedInfo?.color?.isHdr == true
        // 2.2.5：只有真 HDR (PQ/HLG) 源才会产出 8 字节 RGBA_F16；普通 10-bit SDR 走 4 字节 RGBA_1010102 / ARGB_8888，
        // 不再被误判为 wantF16 导致跳过硬件 ImageDecoder、分辨率预算腰斩或错误打标 BT.2390。
        val wantHdrF16 = wideColor && isHdrSource
        // 位图预算：画布上限（系统硬限制）与设备内存取小
        val budgetBytes = if (fullResolution) BitmapBudget.fullBytes() else BitmapBudget.normalBytes()

        val srcPixels = resolvedInfo?.pixels ?: 0L
        // 2.2.5：非原图模式下的超大普通 SDR AVIF（>20MP，如 50MP 单帧 8192×6144）首帧按屏幕匹配尺寸（如 3200×2400）
        // 直接输出 32-bit ARGB_8888（告别 RGB_565 色带，显存与像素转换降 2–3×；放大时由 50MP 切块解码器或自动原图升级接管）
        val screenFitTarget: Pair<Int, Int>? = if (
            !fullResolution && !isHdrSource && maxSidePx > 0 &&
            resolvedInfo != null && srcPixels > 20_000_000L && resolvedInfo.maxEdge > maxSidePx
        ) {
            val scale = maxSidePx.toDouble() / resolvedInfo.maxEdge.toDouble()
            maxOf(1, (resolvedInfo.width * scale).toInt()) to maxOf(1, (resolvedInfo.height * scale).toInt())
        } else null
        val screenScaled = screenFitTarget != null

        val useLowColor = !wantHdrF16 && !screenScaled && declaredBits <= 8 && av1?.hasAlpha != true &&
            srcPixels > 0 && srcPixels * 4 > budgetBytes
        val bytesPerPixel = when {
            wantHdrF16 -> 8L
            useLowColor -> 2L
            else -> 4L
        }
        val rawBudgetPx = budgetBytes / bytesPerPixel
        val budgetPx = if (screenFitTarget != null) {
            minOf(rawBudgetPx, screenFitTarget.first.toLong() * screenFitTarget.second.toLong())
        } else rawBudgetPx
        val needScaling = resolvedInfo != null && resolvedInfo.pixels > budgetPx
        // 直连通道走 GL + 位图读回，内存开销更大，始终不超过常规预算与屏幕匹配目标
        val directBudgetPx = minOf(BitmapBudget.normalBytes() / 4, budgetPx)

        fun fail(message: String, used: DecodeStrategy) = DecodeOutcome(
            bitmap = null,
            used = used,
            error = message,
            elapsedMs = now()
        ).also { AppLog.e("解码失败（$used）：$message") }

        AppLog.d(
            "开始解码：策略=$strategy，输入 ${bytes.size} 字节，" +
                "容器 ${resolvedInfo?.width ?: 0}×${resolvedInfo?.height ?: 0}，单边 ${resolvedInfo?.maxEdge ?: 0}，" +
                "源位深=${declaredBits}bit/${av1?.chroma ?: "?"}/档次=${av1?.profile ?: "?"}，" +
                "Alpha=${av1?.hasAlpha ?: false}，grid=${resolvedInfo?.grid ?: false}，" +
                "宽色深=$wideColor，需缩放=$needScaling，位图预算=${budgetBytes / 1024 / 1024}MB" +
                    (if (screenScaled) "，屏幕首帧=${screenFitTarget!!.first}×${screenFitTarget.second}" else "") +
                    (if (useLowColor) "，色彩=RGB_565（省内存换分辨率）" else "") +
                    (if (fullResolution) "（原图模式）" else "")
        )

        /** 真 HDR 直通解码（优先 libdav1d 零 tonemap 输出 BT2020_PQ / BT2020_HLG / LINEAR_EXTENDED_SRGB） */
        fun decodeHdrDirect(): DecodeOutcome? {
            if (!wantHdrF16 || !isHdrSource) return null
            val hdr = HdrNativeDecoder.decodeAvifHdr(bytes, resolvedInfo, budgetBytes)
            if (hdr != null) {
                trace?.mark("HDR软解完成")
                AppLog.i(
                    "[HDR] AVIF decode channel=dav1d-HDR config=${hdr.bitmap.config} " +
                        "colorSpace=${hdr.bitmap.colorSpace?.name} wideGamut=${hdr.bitmap.colorSpace?.isWideGamut} " +
                        "mode=${hdr.targetMode} profile=${av1?.profileName} bits=${hdr.srcBits} " +
                        "chroma=${av1?.chroma} primaries=${hdr.primaries} transfer=${hdr.transfer}"
                )
                HdrDiagnostics.log("AVIF", hdr.bitmap)
                val detail = if (hdr.scaled) "libdav1d 软解（16bit HDR · 缩放）" else "libdav1d 软解（16bit HDR）"
                return DecodeOutcome(
                    bitmap = hdr.bitmap,
                    used = DecodeStrategy.SOFTWARE,
                    sourceWidth = hdr.srcWidth,
                    sourceHeight = hdr.srcHeight,
                    elapsedMs = now(),
                    fallbackReason = detail,
                    nativeUnavailable = NativeSelfTest.stateOf(caps) == NativeSelfTest.State.UNAVAILABLE
                )
            }
            // grid 等非单帧 HDR 容器：API 34+ 尝试系统 ImageDecoder 显式请求 BT2020_PQ / BT2020_HLG
            if (Build.VERSION.SDK_INT >= 34 && strategy.nativeAvailable &&
                NativeSelfTest.stateOf(caps) != NativeSelfTest.State.UNAVAILABLE
            ) {
                val targetCs = when {
                    resolvedInfo?.color?.isPq == true -> ColorSpace.get(ColorSpace.Named.BT2020_PQ)
                    resolvedInfo?.color?.isHlg == true -> ColorSpace.get(ColorSpace.Named.BT2020_HLG)
                    else -> null
                }
                if (targetCs != null) {
                    val sys = runCatching {
                        SystemDecoder.decode(bytes, budgetBytes, trace, targetColorSpace = targetCs, bytesPerPixel = 8L)
                    }.getOrNull()
                    if (sys != null) {
                        if (sys.bitmap.config == Bitmap.Config.RGBA_F16 && sys.bitmap.colorSpace == targetCs) {
                            AppLog.i(
                                "[HDR] AVIF decode channel=SystemDecoder config=${sys.bitmap.config} " +
                                    "colorSpace=${sys.bitmap.colorSpace?.name} wideGamut=${sys.bitmap.colorSpace?.isWideGamut}"
                            )
                            HdrDiagnostics.log("AVIF", sys.bitmap)
                            return DecodeOutcome(
                                bitmap = sys.bitmap,
                                used = DecodeStrategy.NATIVE,
                                sourceWidth = sys.srcWidth,
                                sourceHeight = sys.srcHeight,
                                elapsedMs = now(),
                                fallbackReason = "系统 ImageDecoder（16bit HDR）"
                            )
                        }
                        sys.bitmap.recycle()
                    }
                }
            }
            return null
        }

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
            if (resolvedInfo != null && resolvedInfo.width > 0 && resolvedInfo.height > 0) {
                srcW = resolvedInfo.width
                srcH = resolvedInfo.height
            } else {
                val declared = runCatching { AvifSoftwareDecoder.getSize(bytes) }.getOrNull()
                if (declared == null) return fail("无法解析图片尺寸", DecodeStrategy.SOFTWARE)
                srcW = declared.first
                srcH = declared.second
            }
            trace?.mark("软解读尺寸")
            val target = screenFitTarget ?: BitmapBudget.target(srcW, srcH, budgetPx)
            if (target != null && !screenScaled) {
                AppLog.w(
                    "${srcW}×$srcH 的位图超出 ${budgetPx * bytesPerPixel / 1024 / 1024}MB 预算，" +
                        "按 ${target.first}×${target.second} 缩放解码"
                )
            }
            val bmp = try {
                AvifSoftwareDecoder.decode(
                    bytes = bytes,
                    targetW = target?.first ?: 0,
                    targetH = target?.second ?: 0,
                    useRgb565 = useLowColor,
                    colorHint = resolvedInfo?.color,
                    preferP3 = preferP3,
                    parsedHint = resolvedInfo?.parsedItem,
                    maxThreads = 8
                ) ?: throw IllegalStateException("libdav1d 软解返回空位图")
            } catch (oom: OutOfMemoryError) {
                // 原图模式把堆撑爆了：自动退回常规预算，别让用户只看到"失败"
                if (target == null) {
                    val fallback = BitmapBudget.target(srcW, srcH, BitmapBudget.normalBytes() / bytesPerPixel)
                    AppLog.w("原图解码内存不足，自动退回 ${fallback?.first}×${fallback?.second}")
                    if (fallback != null) {
                        runCatching {
                            AvifSoftwareDecoder.decode(
                                bytes = bytes,
                                targetW = fallback.first,
                                targetH = fallback.second,
                                useRgb565 = useLowColor,
                                colorHint = resolvedInfo?.color,
                                preferP3 = preferP3,
                                parsedHint = resolvedInfo?.parsedItem,
                                maxThreads = 8
                            )
                        }.getOrNull()?.let { scaled ->
                            return DecodeOutcome(
                                bitmap = scaled,
                                used = DecodeStrategy.SOFTWARE,
                                sourceWidth = srcW,
                                sourceHeight = srcH,
                                elapsedMs = now(),
                                fallbackReason = "内存受限缩放（${fallback.first}×${fallback.second}）"
                            )
                        }
                    }
                }
                return fail("图片太大，内存不足", DecodeStrategy.SOFTWARE)
            } catch (t: Throwable) {
                return fail(t.message ?: t::class.java.simpleName, DecodeStrategy.SOFTWARE)
            }
            trace?.mark("软解完成")
            if (wantHdrF16) {
                AppLog.i(
                    "[HDR] AVIF decode channel=SOFTWARE config=${bmp.config} colorSpace=${bmp.colorSpace?.name} " +
                        "wideGamut=${bmp.colorSpace?.isWideGamut} profile=${av1?.profileName} bits=${av1?.bitDepth} " +
                        "chroma=${av1?.chroma} primaries=${resolvedInfo?.color?.primaries} transfer=${resolvedInfo?.color?.transfer}"
                )
                HdrDiagnostics.log("AVIF", bmp)
            }
            val defaultDetail = when {
                useLowColor -> "libdav1d 软解（RGB_565）"
                wantHdrF16 -> "libdav1d 软解（16bit）"
                screenScaled -> "libdav1d 软解（屏幕首帧）"
                target != null -> "libdav1d 软解（按预算缩放）"
                else -> "libdav1d 软解"
            }
            return DecodeOutcome(
                bitmap = bmp,
                used = DecodeStrategy.SOFTWARE,
                fellBack = reason != null,
                fallbackReason = reason ?: defaultDetail,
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
            if (wantHdrF16 || isHdrSource) {
                AppLog.i("[HDR] AVIF skip direct: wantHdrF16=$wantHdrF16 bits=$declaredBits hdr=$isHdrSource")
                return null
            }
            val verdict = NativePolicy.decideDirect(resolvedInfo, caps, wideColor)
            if (!verdict.allow) {
                AppLog.i("直连准入判定：跳过 —— ${verdict.reason}")
                return null
            }
            AppLog.i("直连准入判定：尝试 —— ${verdict.reason}")
            return try {
                val out = DirectStillDecoder.decode(
                    bytes, directBudgetPx, trace,
                    allowAlpha = caps.directAlphaState != 2,
                    parsedHint = resolvedInfo?.parsedItem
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
                    elapsedMs = now(),
                    fallbackReason = "MediaCodec 直连硬解"
                )
            } catch (t: Throwable) {
                val failure = t as? DirectStillDecoder.Failure
                val basic8Bit420 = av1 == null ||
                    (av1.profile == 0 && av1.chroma == "4:2:0" && av1.bitDepth <= 8 && !av1.monochrome)
                if (failure?.sizeUnsupported == true && resolvedInfo != null && basic8Bit420) {
                    // 仅基础 8bit 4:2:0 的配置失败才按尺寸缓存，避免特殊档位/位深污染常规图判断
                    CodecLimits.markSizeUnsupported(resolvedInfo.width, resolvedInfo.height)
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
            DecodeStrategy.SOFTWARE -> decodeHdrDirect() ?: software(null)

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
                val hdrTargetCs = if (wantHdrF16 && isHdrSource && Build.VERSION.SDK_INT >= 34) {
                    when {
                        resolvedInfo?.color?.isPq == true -> ColorSpace.get(ColorSpace.Named.BT2020_PQ)
                        resolvedInfo?.color?.isHlg == true -> ColorSpace.get(ColorSpace.Named.BT2020_HLG)
                        else -> null
                    }
                } else null
                val native = runCatching { decodeNative(bytes, budgetPx, NativeAttempt(), hdrTargetCs) }.getOrElse { t ->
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
                NativePolicy.recordSuccess(caps, resolvedInfo?.maxEdge ?: 0, native.usedTarget)
                DecodeOutcome(
                    bitmap = native.bitmap,
                    used = DecodeStrategy.NATIVE,
                    sourceWidth = native.width,
                    sourceHeight = native.height,
                    elapsedMs = now(),
                    fallbackReason = "系统 ImageDecoder"
                )
            }

            DecodeStrategy.AUTO -> {
                if (wantHdrF16) {
                    decodeHdrDirect()?.let { return@withContext it }
                    AppLog.i(
                        "[HDR] AVIF fallback to dav1d BT.2390: bits=$declaredBits isHdr=$isHdrSource " +
                            "primaries=${resolvedInfo?.color?.primaries} transfer=${resolvedInfo?.color?.transfer}"
                    )
                    return@withContext software("libdav1d 软解（BT.2390 色调映射）")
                }
                // 2.2.0：非 HDR 屏幕或关闭 HDR 时，PQ/HLG 源禁止泄漏到无色调映射的 DirectStillDecoder / 裸 SystemDecoder，
                // 直接走 libdav1d + BT.2390 亮度保持色调映射（避免发灰/褪色/压暗）
                if (isHdrSource) {
                    AppLog.i(
                        "[HDR] AVIF SDR tonemap via dav1d BT.2390: preferP3=$preferP3 " +
                            "primaries=${resolvedInfo?.color?.primaries} transfer=${resolvedInfo?.color?.transfer}"
                    )
                    return@withContext software("libdav1d 软解（BT.2390 HDR→SDR）")
                }

                val preferDirect = NativePolicy.shouldPreferDirect(caps)
                if (preferDirect) direct()?.let { return@withContext it }

                // 标定结论：这台机上软解比 ImageDecoder 快（实测天玑 8100 快一倍）。
                // 软解失败再回落到原生，行为不变、只是顺序换了。
                if (useLowColor) {
                    // ImageDecoder 只能产出 ARGB_8888/F16，喂不了 565；只有软解能省这一半内存
                    return@withContext software("libdav1d 软解（RGB_565）")
                }
                if (caps.channelPref == PREF_SOFTWARE) {
                    val soft = software("libdav1d 软解（本机优先）")
                    if (soft.bitmap != null) return@withContext soft
                    AppLog.w("标定偏好软解，但软解失败（${soft.error}），改试原生")
                }
                if (!strategy.nativeAvailable) {
                    AppLog.i("本机无原生 AVIF 解码器（Android ${android.os.Build.VERSION.RELEASE}），直接软解")
                    return@withContext software("libdav1d 软解（无系统解码器）")
                }

                val verdict = NativePolicy.decide(resolvedInfo, caps, wideColor, needScaling)
                AppLog.i("原生准入判定：${if (verdict.allow) "试原生" else "直接软解"} —— ${verdict.reason}")
                if (!verdict.allow) {
                    // 平台通道主动跳过（尺寸/位深）时，直连仍可能吃得下 —— 兜底试一次
                    if (!preferDirect) direct()?.let { return@withContext it }
                    return@withContext software(concisePolicyReason(verdict.reason))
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
                    // 位深守卫：仅真 HDR 源要求 16bit F16；10-bit SDR 由原生 RGBA_1010102/ARGB_8888 直接承接
                    val nativeBits = bitsOf(ok.bitmap)
                    if (wantHdrF16 && nativeBits < 16) {
                        AppLog.w("原生把 ${declaredBits}bit HDR 降成了 ${nativeBits}bit，改走软解 RGBA_F16 保住宽色深")
                        val soft = software("libdav1d 软解（16bit HDR）")
                        if (soft.bitmap != null) {
                            ok.bitmap.recycle()
                            return@withContext soft
                        }
                        AppLog.w("软解也没成功，退回原生结果")
                    } else {
                        NativePolicy.recordSuccess(caps, resolvedInfo?.maxEdge ?: 0, ok.usedTarget)
                    }
                    return@withContext DecodeOutcome(
                        bitmap = ok.bitmap,
                        used = DecodeStrategy.NATIVE,
                        sourceWidth = ok.width,
                        sourceHeight = ok.height,
                        elapsedMs = now(),
                        fallbackReason = "系统 ImageDecoder"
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
                    NativePolicy.recordFailure(caps, resolvedInfo?.maxEdge ?: 0, attempt.usedTarget, thrown?.message)
                }
                AppLog.w("原生解码失败，回退软解。原因：$reason")

                // 平台通道失败后再给直连一次机会（例如声明上限太小、但解码器实际能吃下）
                if (!preferDirect) direct()?.let { return@withContext it }

                val shortReason = if (timedOut) "libavif 软解（原生超时回退）" else "libavif 软解（原生失败回退）"
                val soft = software(shortReason)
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
    private fun decodeNative(
        bytes: ByteArray,
        budgetPx: Long,
        attempt: NativeAttempt,
        targetColorSpace: ColorSpace? = null
    ): NativeResult {
        var srcW = 0
        var srcH = 0
        val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
        val bmp = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            srcW = info.size.width
            srcH = info.size.height
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = false
            if (targetColorSpace != null) {
                decoder.setTargetColorSpace(targetColorSpace)
            }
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

    private fun concisePolicyReason(fullReason: String): String = when {
        fullReason.contains("不可用") -> "libavif 软解（原生通道不可用）"
        fullReason.contains("硬解边界") -> "libavif 软解（超硬解尺寸）"
        fullReason.contains("拒绝下限") -> "libavif 软解（超本机尺寸上限）"
        fullReason.contains("缩放") -> "libavif 软解（原生不支持缩放）"
        fullReason.contains("宽色深") -> "libavif 软解（16bit 宽色深）"
        else -> "libavif 软解"
    }
}
