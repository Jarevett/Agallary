package com.agallary.decode

import com.agallary.util.AppLog

/**
 * 原生通道准入判断（本次新增的核心逻辑）。
 *
 * 【实测依据（2026-11-15，两台设备 × 17 个样本）】
 *
 * Redmi K50 / Android 16：
 *   4096×2304  OK 397ms       4096×3072  OK 675ms
 *   4096×4096  OK 875ms       4352×3072  FAIL 441ms
 *   5120×2880  FAIL 507ms     3072×4608  FAIL 534ms（竖图，高超过 4096）
 *   7678×4314  FAIL（带 Alpha）  7678×4314 FAIL（不带 Alpha）
 *   8192×6144  FAIL
 *   → 结论：**max(宽,高) ≤ 4096 就能解**，与像素数、Alpha、位深无关。
 *
 * x86_64 模拟器 / Android 14：
 *   2048×2048 OK，2048×3000 FAIL，2560×1440 FAIL，3840×2160 FAIL
 *   → 结论：上限 2048。
 *
 * 位深相关的额外结论（K50）：
 *   10bit 4:2:0 → 原生输出 RGBA_1010102（保留 10bit）✅
 *   10bit 4:4:4 → 原生输出 RGBA_1010102，但要 1267ms（很慢）
 *   12bit 4:4:4 → 原生**只给 ARGB_8888**（位深被降到 8bit）
 *   → 所以源 >10bit 且用户开启宽色深时，直接走软解，别浪费一次原生
 *
 * 更关键的一点（实测日志确认）：平台解 AVIF 走的是 **MediaCodec 的 AV1 视频解码器**
 * （`mime = video/av01`，`c2.android.av1.decoder`），所以那条 4096 的上限其实是
 * **视频解码器的最大帧尺寸**。既然是系统组件，就可以直接问它（见 [CodecLimits]），
 * 从而在**第一次**遇到大图时就免掉试探，而不是"先失败一次再记住"。
 *
 * 于是判断顺序变成"先看能不能，再决定试不试"：
 *   1. 没有原生解码器 → 软解
 *   2. 单边 > 系统 AV1 解码器声明的上限 → 软解（零成本，从第一次起就免试探）
 *   3. 单边 ≥ 已记录的拒绝下限 → 软解（零成本，不再白试）
 *   3. 单边 ≤ 已记录的可解上限 → 原生
 *   4. 需要缩放 且 已知本机"不能缩着解" → 软解
 *   5. 源 12bit 且要宽色深 → 软解
 *   6. 其它（未知区间）→ 试一次原生，并记录结果
 */
object NativePolicy {

    data class Verdict(val allow: Boolean, val reason: String)

    /** 判断"要不要试原生" */
    fun decide(
        info: AvifProbe.ContainerInfo?,
        caps: DeviceCapabilities,
        wideColor: Boolean,
        needScaling: Boolean
    ): Verdict {
        val edge = info?.maxEdge ?: 0
        val bits = info?.av1?.bitDepth ?: 8
        val good = caps.nativeMaxEdgeGood
        val bad = caps.nativeMinEdgeBad

        // 0) 开机自检已判定"本机原生通道不可用"→ 一次都不再试
        //    这类机型的特征是 ImageDecoder 在创建解码器阶段就失败（固定卡 4 秒），
        //    与尺寸无关，任何图片都解不了，所以直接软解，零浪费。
        if (NativeSelfTest.stateOf(caps) == NativeSelfTest.State.UNAVAILABLE) {
            return Verdict(
                false,
                "本机原生解码通道不可用（自检 ${caps.nativeSelfTestMs}ms 失败），全部走软解"
            )
        }

        // 硬解边界：用**硬件解码器**声明的宽高判定（ImageDecoder 优先挑硬件）。
        // 例：8K UHD 档硬件解码器是 8192×4320，7844×4550 的短边 4550 就超了。
        // grid 分块图不适用（真正送解码器的是小块，不是画布）。
        if (info != null && !info.grid) {
            // 只按「最大单边」预筛，不逐维比声明的宽高。
            // 实测（天玑 8100 声明 4096×2176）：4000×3000 高度 3000 虽然超过声明值，
            // ImageDecoder 实际能解（340ms）；而 7678×4314 / 7844×4550 是真的解不了。
            // 声明值偏保守，逐维比会误杀能解的图。
            val hwEdge = CodecLimits.hwMaxEdge
            val effectiveEdge = if (hwEdge > 0) hwEdge else CodecLimits.declaredMaxEdge
            if (effectiveEdge > 0 && edge > effectiveEdge && edge > good) {
                val label = if (hwEdge > 0) {
                    "本机硬解边界 ${CodecLimits.hwMaxWidth}×${CodecLimits.hwMaxHeight}（单边上限 ${hwEdge}px）"
                } else {
                    "本机系统 AV1 解码器上限 ${CodecLimits.declaredMaxWidth}×${CodecLimits.declaredMaxHeight}（单边上限 ${effectiveEdge}px）"
                }
                return Verdict(
                    false,
                    "${label}，这张 ${info.width}×${info.height} 超出，直接软解（零收益，免试探）"
                )
            }
        }

        if (bad > 0 && edge >= bad) {
            return Verdict(
                false,
                "单边 ${edge}px ≥ 本机已记录的拒绝下限 ${bad}px，直接软解（不再试探）"
            )
        }
        if (good > 0 && edge in 1..good) {
            if (needScaling && caps.nativeScalingBad) {
                return Verdict(false, "单边 ${edge}px 本可原生解，但需要缩放且本机不支持缩放解码，走软解")
            }
            return Verdict(true, "单边 ${edge}px ≤ 已验证可解的 ${good}px，走原生")
        }
        if (needScaling && caps.nativeScalingBad) {
            return Verdict(false, "需要缩放且本机原生不支持缩放解码，走软解")
        }
        if (wideColor && bits > 10) {
            return Verdict(false, "源 ${bits}bit，实测原生只能输出 8bit，为了宽色深走软解")
        }
        if (edge <= 0) {
            return Verdict(true, "未解析出尺寸，先试一次原生")
        }
        return Verdict(true, "单边 ${edge}px 在未知区间，试一次原生（结果会被记住）")
    }

    /**
     * 直连硬解通道的准入判断。
     *
     * 这条通道绕开 ImageDecoder，直接用 `video/av01` 的 MediaCodec 解静帧，
     * 所以它**不受** ImageDecoder 那条 4 秒失败的影响，但有自己的边界：
     * · 解码器有最小尺寸（实测 64×64 直接 configure 失败，128 起正常）；
     * · 仍有最大帧尺寸（声明 8192，实测 7678×4314 能解）；
     * · 输出只有 8bit ARGB_8888，源 >8bit 且要宽色深时让给 ImageDecoder/软解。
     */
    fun decideDirect(
        info: AvifProbe.ContainerInfo?,
        caps: DeviceCapabilities,
        wideColor: Boolean
    ): Verdict {
        if (caps.directState == 2) {
            return Verdict(false, "本机直连硬解曾失败，已停用该通道")
        }
        if (!CodecLimits.hasHardwareAv1) {
            return Verdict(false, "本机没有硬件 AV1 解码器，直连不会比 ImageDecoder 快，交给后续通道")
        }
        if (info == null) return Verdict(false, "没有容器信息，不试直连")
        if (info.grid) return Verdict(false, "grid 分块图，直连通道不支持")
        val edge = info.maxEdge
        if (edge < DirectStillDecoder.MIN_EDGE) {
            return Verdict(
                false,
                "单边 ${edge}px 小于 AV1 解码器的最小尺寸 ${DirectStillDecoder.MIN_EDGE}px，走软解"
            )
        }
        // 廉价预筛：单边超过硬件上限的一定不行，省掉 findDecoderForFormat 的 ~100ms
        val hwEdge = CodecLimits.hwMaxEdge
        if (hwEdge > 0 && info.maxEdge > hwEdge) {
            return Verdict(false, "单边 ${info.maxEdge}px 超出硬解边界 ${hwEdge}px，走软解")
        }
        // 尺寸再问系统：findDecoderForFormat 会按当前宽高挑解码器，挑不到就是真不支持。
        // 比"比声明值"可靠 —— 天玑 8100 是 4K 档，4000×3000 会被拒（实测 configure 失败）。
        if (!CodecLimits.hardwareSupports(info.width, info.height)) {
            return Verdict(
                false,
                "没有能覆盖 ${info.width}×${info.height} 的硬件 AV1 解码器，走软解"
            )
        }
        val av1 = info.av1
        if (av1 != null && (av1.profile != 0 || av1.chroma != "4:2:0" || av1.monochrome)) {
            return Verdict(
                false,
                "源档次 ${av1.profileName}/${av1.chroma}${if (av1.monochrome) "/单色" else ""} 超出硬件 AV1 直连范围（仅支持 Main 4:2:0），走其它通道"
            )
        }
        val bits = av1?.bitDepth ?: 8
        if (wideColor && bits > 8) {
            return Verdict(false, "源 ${bits}bit，直连通道只能给 8bit，为保宽色深走其它通道")
        }
        return Verdict(true, "单边 ${edge}px 符合直连硬解条件")
    }

    /** 原生成功：抬高可解上限；如果与已知拒绝区间矛盾，清掉旧结论 */
    fun recordSuccess(caps: DeviceCapabilities, edge: Int, usedTarget: Boolean) {
        if (edge <= 0) return
        if (caps.nativeMaxEdgeGood < edge) {
            caps.nativeMaxEdgeGood = edge
            AppLog.i("能力表更新：原生可解上限 → ${edge}px")
        }
        if (caps.nativeMinEdgeBad in 1..edge) {
            caps.nativeMinEdgeBad = 0
            AppLog.i("能力表更新：清除与新成功记录矛盾的拒绝下限")
        }
        if (usedTarget && caps.nativeScalingBad) {
            caps.nativeScalingBad = false
            AppLog.i("能力表更新：本机原生支持缩放解码")
        }
    }

    /**
     * 原生失败：区分三类，只有"尺寸类"才做尺寸学习。
     *
     *  · `Failed to create image decoder ...` → **解码器创建失败**，是整机级问题（如高通
     *    AV1 解码器在这台机上初始化不了）。这种情况不该记"尺寸下限"，而应由
     *    [NativeSelfTest] 标记为整体不可用，见 [AvifDecoder] 里的分类处理。
     *  · `getPixels failed with error invalid input` → 帧尺寸超限，属于尺寸类学习。
     *  · 其它（文件损坏等）→ 不学习，避免把坏文件当成"本机上限低"。
     */
    fun recordFailure(caps: DeviceCapabilities, edge: Int, usedTarget: Boolean, message: String?) {
        if (message != null && isCodecCreationFailure(message)) {
            AppLog.i("能力表未更新：这是解码器创建失败（整机级），改由自检标记整体不可用")
            return
        }
        val sizeRelated = message != null &&
            (message.contains("getPixels", ignoreCase = true) ||
                message.contains("invalid input", ignoreCase = true))
        if (!sizeRelated) {
            AppLog.i("能力表未更新：失败原因与尺寸无关（$message）")
            return
        }
        if (usedTarget) {
            if (!caps.nativeScalingBad) {
                caps.nativeScalingBad = true
                AppLog.i("能力表更新：本机原生不支持缩放解码（setTargetSize 后失败）")
            }
            return
        }
        if (edge <= 0) return
        if (caps.nativeMinEdgeBad == 0 || edge < caps.nativeMinEdgeBad) {
            caps.nativeMinEdgeBad = edge
            AppLog.i("能力表更新：原生拒绝下限 → ${edge}px")
        }
        if (caps.nativeMaxEdgeGood >= edge) {
            caps.nativeMaxEdgeGood = 0
            AppLog.i("能力表更新：清除与新失败记录矛盾的可解上限")
        }
    }

    /**
     * 是否**优先**走直连通道。
     *
     * 边界（实测两台机）：
     * · Xiaomi 25102RKBEC：ImageDecoder 的 AVIF 通路整体坏掉（自检 4007ms 失败），
     *   直连是唯一可用的硬件路径 → 必须优先；
     * · Xiaomi 22041216UC（Note 11T Pro+）：ImageDecoder 正常，1204×800 只要 172ms，
     *   比直连（297ms）还快 → 不能抢在它前面。
     *
     * 所以规则是"平台通道确认不可用时才优先直连"，其余情况直连只做兜底（见 AvifDecoder）。
     */
    fun shouldPreferDirect(caps: DeviceCapabilities): Boolean =
        caps.nativeSelfTest == NativeSelfTest.State.UNAVAILABLE.code ||
            // 自检还没跑完时也先试直连：坏机型（ImageDecoder 每次 4s 才报错）上这是唯一
            // 不白等的选择；好机型上直连最坏也就 configure 失败（实测 88~430ms），
            // 之后照常回落到 ImageDecoder。首次启动（自检 4s 窗口）只有这一次代价。
            caps.nativeSelfTest == NativeSelfTest.State.UNKNOWN.code

    /** 直连硬解成功：记为可用 */
    fun recordDirectSuccess(caps: DeviceCapabilities) {
        if (caps.directState != 1) {
            caps.directState = 1
            AppLog.i("能力表更新：直连硬解可用")
        }
    }

    /**
     * 直连硬解失败。
     * @param fatal 解码器创建/配置阶段就失败 —— 这台机器的直连通道本身不通，永久停用；
     *              超时之类的单次问题不停用，下次照试。
     */
    fun recordDirectFailure(caps: DeviceCapabilities, fatal: Boolean) {
        if (!fatal) {
            AppLog.i("能力表未更新：直连失败不是解码器创建问题，下次仍会尝试")
            return
        }
        if (caps.directState != 2) {
            caps.directState = 2
            AppLog.w("能力表更新：直连硬解不可用（解码器创建/配置失败），后续不再尝试")
        }
    }

    /**
     * 是否为"解码器创建失败"（整机级问题）。
     *
     * 实测报错原文（Xiaomi 25102RKBEC / Android 17）：
     * `Failed to create image decoder with message 'invalid input'Input contained an error.`
     * 注意它同样包含 `invalid input`，所以必须先于尺寸类判断识别出来，
     * 否则会被误记成"尺寸下限"，导致后续所有图片都被判为不能原生解。
     */
    fun isCodecCreationFailure(message: String): Boolean {
        val lower = message.lowercase()
        return lower.contains("failed to create image decoder") ||
            (lower.contains("create image decoder") && lower.contains("invalid input"))
    }
}
