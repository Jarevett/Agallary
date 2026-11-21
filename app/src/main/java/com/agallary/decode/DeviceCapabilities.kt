package com.agallary.decode

import android.content.Context

/**
 * 本机解码能力记忆（不是用户设置，界面上不展示，但会在诊断里打印）。
 *
 * 为什么需要它：平台 AVIF 解码器有一条**硬性的最大边长**限制（实测 Redmi K50 是 4096，
 * x86_64 模拟器是 2048），超过就直接 `getPixels failed with error invalid input`。
 * 这条限制和像素总数无关——实测 4096×4096（16.8MP）能过，3072×4608（14.2MP）反而不能过；
 * 也和 Alpha 无关——不带 Alpha 的 7678×4314 同样被拒。
 *
 * 限制值官方 API 拿不到（系统里没有 AVIF 的 MediaCodec 组件），只能"用一次记一次"：
 * 记下**已验证可解的最大边长**和**已被拒的最小边长**，只有中间区间才值得试一次。
 * 这样每台机器最多浪费一次尝试，之后判断零成本。
 *
 * 用 SharedPreferences 而不是 DataStore：需要**同步读取**——
 * 冷启动直接打开图片时立刻要用，异步流此时可能还没吐出第一帧。
 */
/** AUTO 通道偏好：[ChannelCalibration] 标定的结论 */
const val PREF_NATIVE = 1
const val PREF_SOFTWARE = 2

class DeviceCapabilities(context: Context) {

    private val prefs = context.getSharedPreferences("device_caps", Context.MODE_PRIVATE)

    /** 已验证可原生解码的最大单边；0 = 未知 */
    var nativeMaxEdgeGood: Int
        get() = prefs.getInt(KEY_GOOD, 0)
        set(value) = prefs.edit().putInt(KEY_GOOD, value).apply()

    /** 已被原生拒绝的最小单边；0 = 未知 */
    var nativeMinEdgeBad: Int
        get() = prefs.getInt(KEY_BAD, 0)
        set(value) = prefs.edit().putInt(KEY_BAD, value).apply()

    /** 需要缩放（setTargetSize）的原生解码失败过 → 本机不支持"缩着解" */
    var nativeScalingBad: Boolean
        get() = prefs.getBoolean(KEY_SCALING_BAD, false)
        set(value) = prefs.edit().putBoolean(KEY_SCALING_BAD, value).apply()

    /**
     * 开机自检结论：0=未测，1=原生可用，2=原生不可用（见 [NativeSelfTest]）。
     *
     * 为什么单独记这一位：有些机型系统声明了 AV1 解码器，但 `ImageDecoder`
     * 在**创建解码器**阶段就失败，并且固定卡 4 秒。这种"整体不可用"跟
     * "尺寸超限"是两回事——前者应彻底不再尝试，后者只需按尺寸规避。
     */
    var nativeSelfTest: Int
        get() = prefs.getInt(KEY_SELFTEST, 0)
        set(value) = prefs.edit().putInt(KEY_SELFTEST, value).apply()

    /**
     * HEIC/HEIF 的**系统**通道（ImageDecoder）状态：0=未验证，1=可用，2=不可用。
     *
     * 与 AVIF 分开记：AVIF 走 AV1 解码器，HEIC 走 HEVC 解码器，两条 MediaCodec 通路，
     * 在坏 ROM 上可能一个好一个坏（实测 25102RKBEC 两条都坏，但结论要各自成立）。
     */
    var heifState: Int
        get() = prefs.getInt(KEY_HEIF, 0)
        set(value) = prefs.edit().putInt(KEY_HEIF, value).apply()

    /**
     * AUTO 通道偏好（[ChannelCalibration] 标定的结论）：0=未标定，1=原生，2=软解。
     * 按版本记：换版本或"重新学习"会重新标定，因为软解库随版本升级可能变快。
     */
    var channelPref: Int
        get() {
            if (prefs.getInt(KEY_PREF_VERSION, -1) != com.agallary.BuildConfig.VERSION_CODE) return 0
            return prefs.getInt(KEY_CHANNEL_PREF, 0)
        }
        set(value) = prefs.edit()
            .putInt(KEY_CHANNEL_PREF, value)
            .putInt(KEY_PREF_VERSION, com.agallary.BuildConfig.VERSION_CODE)
            .apply()

    /** 自检耗时（毫秒），用于诊断：正常 100ms 内，坏机器约 4000ms */
    var nativeSelfTestMs: Int
        get() = prefs.getInt(KEY_SELFTEST_MS, 0)
        set(value) = prefs.edit().putInt(KEY_SELFTEST_MS, value).apply()

    /**
     * 直连硬解（[DirectStillDecoder]）的结论：0=未验证，1=可用，2=不可用。
     *
     * 与 [nativeSelfTest] 分开记：两者走的是不同代码路径（一个 ImageDecoder、
     * 一个自己喂 MediaCodec），在坏机型上恰好一个坏一个好。
     */
    var directState: Int
        get() = prefs.getInt(KEY_DIRECT, 0)
        set(value) = prefs.edit().putInt(KEY_DIRECT, value).apply()

    /**
     * 直连通道解 Alpha 辅助图的结论：0=未验证，1=可解，2=解不了。
     *
     * 实测（Xiaomi 25102RKBEC）：Alpha 辅助图是 monochrome AV1 流，高通的
     * `c2.qti.av1.decoder` 能 configure 但一帧都吐不出来
     * （`Pending dequeue output buffer request cancelled`）。既然这条路走不通，
     * 记下来之后就不再为每张图白花 ~700ms，直接按不透明处理。
     */
    var directAlphaState: Int
        get() {
            // 结论按版本记：换版本（含系统升级后重装）会自动重试一次。
            // 不每次启动都重试 —— 失败一次要 200~700ms，而实测成功率很低（4 次里 1 次）。
            val stamped = prefs.getInt(KEY_ALPHA_VERSION, -1)
            if (stamped != com.agallary.BuildConfig.VERSION_CODE) return 0
            return prefs.getInt(KEY_DIRECT_ALPHA, 0)
        }
        set(value) = prefs.edit()
            .putInt(KEY_DIRECT_ALPHA, value)
            .putInt(KEY_ALPHA_VERSION, com.agallary.BuildConfig.VERSION_CODE)
            .apply()

    fun describe(): String = buildString {
        append("自检=")
        append(
            when (nativeSelfTest) {
                1 -> "原生可用（${nativeSelfTestMs}ms）"
                2 -> "原生不可用（${nativeSelfTestMs}ms）"
                else -> "未测"
            }
        )
        append("，可解上限=")
        append(if (nativeMaxEdgeGood > 0) "${nativeMaxEdgeGood}px" else "未知")
        append("，被拒下限=")
        append(if (nativeMinEdgeBad > 0) "${nativeMinEdgeBad}px" else "未知")
        append("，缩放解码=")
        append(if (nativeScalingBad) "不支持" else "未失败")
        append("，直连 Alpha=")
        append(
            when (directAlphaState) {
                1 -> "可解"
                2 -> "解不了（按不透明处理）"
                else -> "未验证"
            }
        )
        append("，AUTO 偏好=")
        append(
            when (channelPref) {
                PREF_SOFTWARE -> "软解"
                PREF_NATIVE -> "原生"
                else -> "未标定"
            }
        )
        append("，直连硬解=")
        append(
            when (directState) {
                1 -> "可用"
                2 -> "不可用"
                else -> "未验证"
            }
        )
    }

    /** 只清尺寸学习（原生整体不可用时用） */
    fun clearSizeLearning() {
        prefs.edit().remove(KEY_GOOD).remove(KEY_BAD).remove(KEY_SCALING_BAD).apply()
    }

    /** 重新学习（例如系统升级后想再试一次）：尺寸与自检结论一起清 */
    fun resetSizeLearning() {
        prefs.edit()
            .remove(KEY_GOOD).remove(KEY_BAD).remove(KEY_SCALING_BAD)
            .remove(KEY_SELFTEST).remove(KEY_SELFTEST_MS)
            .remove(KEY_DIRECT).remove(KEY_DIRECT_ALPHA).remove(KEY_HEIF)
            .remove(KEY_CHANNEL_PREF).remove(KEY_PREF_VERSION)
            .apply()
    }

    init {
        // 迁移：旧版本记的是"大图一律不行"，粒度太粗，清掉重学
        if (prefs.contains(KEY_LEGACY_LARGE)) {
            prefs.edit().remove(KEY_LEGACY_LARGE).apply()
        }
    }

    private companion object {
        const val KEY_GOOD = "native_max_edge_good"
        const val KEY_BAD = "native_min_edge_bad"
        const val KEY_SCALING_BAD = "native_scaling_bad"
        const val KEY_SELFTEST = "native_selftest_state"
        const val KEY_SELFTEST_MS = "native_selftest_ms"
        const val KEY_HEIF = "heif_state"
        const val KEY_DIRECT = "direct_state"
        const val KEY_DIRECT_ALPHA = "direct_alpha_state"
        const val KEY_ALPHA_VERSION = "direct_alpha_version"
        const val KEY_CHANNEL_PREF = "channel_pref"
        const val KEY_PREF_VERSION = "channel_pref_version"
        const val KEY_LEGACY_LARGE = "native_large_unsupported"
    }
}
