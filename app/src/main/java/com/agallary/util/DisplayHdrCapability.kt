package com.agallary.util

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import java.util.function.Consumer

/**
 * 当前物理屏幕 HDR 潜在能力与实时活跃态快照（2.2.6 打破 Android 14–17 `hdrSdrRatio == 1.0f` 鸡生蛋死锁）：
 *
 * - **`canRenderTrueHdr`（面板潜在能力）**：表示物理屏幕是否具备激发真 HDR 高亮度的能力。
 *   - **API 36+**：通过 `Display.getHighestHdrSdrRatio() > 1.08f` 读取面板真实峰值 headroom（即便 idle 态也能返回 2.0–8.0）；
 *   - **API 34–35**：`Display.getHdrSdrRatio()` 返回的是当前**活跃态**比值（未上屏 HDR 图层前所有真 OLED 旗舰机必返回 `1.0f`！），
 *     **绝不可**拿 idle `hdrSdrRatio == 1.0f` 否决 HDR；改按 `display.isHdr && supportedHdrTypes.isNotEmpty()` 判定，
 *     仅在 `!isHdrSdrRatioAvailable && desiredMaxLuminance in 1f..280f` 时拦截假 HDR SDR LCD；
 *   - **API 29–33**：按 `display.isHdr && supportedHdrTypes.isNotEmpty()` 判定。
 * - **`hdrSdrRatio`（实时活跃比值）**：仅供日志观测（在真 OLED 上激发 HDR 后会从 `1.00` 实时跃升至 `2.xx–5.xx`），不阻塞开启 HDR。
 */
@Immutable
data class DisplayHdrInfo(
    val isDisplayHdr: Boolean,
    /** 当前活跃态 HDR/SDR 亮度比（观测值；idle 态可为 1.0f，激发 HDR 后跃升至 2.xx+） */
    val hdrSdrRatio: Float,
    /** 物理屏幕是否具备真 HDR 高亮度展示能力（与 idle 实时比值彻底解耦） */
    val canRenderTrueHdr: Boolean,
    /** 屏幕是否支持广色域（如 Display-P3 LCD / OLED） */
    val isWideColorGamut: Boolean,
    /** 面板潜在最大 HDR/SDR 亮度比（API 36+ 来自 `highestHdrSdrRatio`；低版本为估算值） */
    val maxHdrSdrRatio: Float = hdrSdrRatio,
) {
    /** 仅当用户开启 HDR 且当前物理屏幕具备真 HDR 能力时返回 true */
    fun effectiveHdr(userHdrEnabled: Boolean): Boolean = userHdrEnabled && canRenderTrueHdr
}

object DisplayHdrCapability {

    /** 有效 HDR 亮度裕量阈值（用于 API 36+ `highestHdrSdrRatio` 判定） */
    const val MIN_TRUE_HDR_SDR_RATIO = 1.08f

    /** 假 HDR SDR LCD 亮度上限（nits）：API 34–35 不支持 headroom 报告且峰值 ≤280 nits 视为非真 HDR */
    const val FAKE_HDR_MAX_NITS_THRESHOLD = 280f

    /**
     * 纯逻辑判定（JVM 单元测试可直接验证 API 29–33 / API 34–35 / API 36+ 全分支）。
     */
    fun evaluate(
        sdkInt: Int,
        isDisplayHdr: Boolean,
        hasSupportedHdrTypes: Boolean,
        isHdrSdrRatioAvailable: Boolean,
        currentHdrSdrRatio: Float,
        highestHdrSdrRatio: Float,
        desiredMaxLuminance: Float,
        isWideColorGamut: Boolean,
    ): DisplayHdrInfo {
        val physicalHdr = isDisplayHdr && hasSupportedHdrTypes
        if (!physicalHdr) {
            return DisplayHdrInfo(
                isDisplayHdr = false,
                hdrSdrRatio = 1.0f,
                canRenderTrueHdr = false,
                isWideColorGamut = isWideColorGamut,
                maxHdrSdrRatio = 1.0f,
            )
        }

        val liveRatio = if (isHdrSdrRatioAvailable && currentHdrSdrRatio.isFinite() && currentHdrSdrRatio > 0f) {
            currentHdrSdrRatio
        } else {
            1.0f
        }

        return when {
            sdkInt >= 36 -> {
                val maxRatio = if (isHdrSdrRatioAvailable && highestHdrSdrRatio.isFinite() && highestHdrSdrRatio > 0f) {
                    highestHdrSdrRatio
                } else {
                    2.0f
                }
                val trueHdr = !isHdrSdrRatioAvailable || maxRatio > MIN_TRUE_HDR_SDR_RATIO
                DisplayHdrInfo(
                    isDisplayHdr = true,
                    hdrSdrRatio = liveRatio,
                    canRenderTrueHdr = trueHdr,
                    isWideColorGamut = isWideColorGamut,
                    maxHdrSdrRatio = maxRatio,
                )
            }
            sdkInt >= 34 -> {
                // API 34–35：绝不拿 idle 必为 1.0f 的 getHdrSdrRatio() 否决真 HDR OLED！
                // 仅当设备不支持 hdrSdrRatio 且上报的面板峰值亮度明确 <= 280 nits 时才拦截假 HDR LCD。
                val fakeLowNitLcd = !isHdrSdrRatioAvailable &&
                    desiredMaxLuminance.isFinite() &&
                    desiredMaxLuminance in 1f..FAKE_HDR_MAX_NITS_THRESHOLD
                val trueHdr = !fakeLowNitLcd
                val maxRatio = if (trueHdr) maxOf(liveRatio, 2.0f) else 1.0f
                DisplayHdrInfo(
                    isDisplayHdr = true,
                    hdrSdrRatio = liveRatio,
                    canRenderTrueHdr = trueHdr,
                    isWideColorGamut = isWideColorGamut,
                    maxHdrSdrRatio = maxRatio,
                )
            }
            else -> {
                // API 29–33：无实时 headroom API，物理支持 HDR 即放行
                DisplayHdrInfo(
                    isDisplayHdr = true,
                    hdrSdrRatio = 2.0f,
                    canRenderTrueHdr = true,
                    isWideColorGamut = isWideColorGamut,
                    maxHdrSdrRatio = 2.0f,
                )
            }
        }
    }

    /** 实时读取当前上下文所在物理屏幕的 HDR 与广色域能力 */
    fun current(context: Context): DisplayHdrInfo {
        val display = resolveDisplay(context)
            ?: return DisplayHdrInfo(
                isDisplayHdr = false,
                hdrSdrRatio = 1.0f,
                canRenderTrueHdr = false,
                isWideColorGamut = false,
                maxHdrSdrRatio = 1.0f,
            )
        return fromDisplay(display)
    }

    private fun fromDisplay(display: Display): DisplayHdrInfo {
        val isHdr = runCatching { display.isHdr }.getOrDefault(false)
        @Suppress("DEPRECATION")
        val caps = runCatching { display.hdrCapabilities }.getOrNull()
        @Suppress("DEPRECATION")
        val hasHdrTypes = caps != null && caps.supportedHdrTypes.isNotEmpty()
        @Suppress("DEPRECATION")
        val desiredMaxNits = caps?.desiredMaxLuminance ?: 0f
        val isWide = runCatching { display.isWideColorGamut }.getOrDefault(false)
        val ratioAvail = if (Build.VERSION.SDK_INT >= 34) {
            runCatching { display.isHdrSdrRatioAvailable }.getOrDefault(false)
        } else {
            false
        }
        val currentRatio = if (Build.VERSION.SDK_INT >= 34 && ratioAvail) {
            runCatching { display.hdrSdrRatio }.getOrDefault(1.0f)
        } else {
            1.0f
        }
        val highestRatio = if (Build.VERSION.SDK_INT >= 36 && ratioAvail) {
            runCatching { display.highestHdrSdrRatio }.getOrDefault(currentRatio)
        } else {
            currentRatio
        }
        return evaluate(
            sdkInt = Build.VERSION.SDK_INT,
            isDisplayHdr = isHdr,
            hasSupportedHdrTypes = hasHdrTypes,
            isHdrSdrRatioAvailable = ratioAvail,
            currentHdrSdrRatio = currentRatio,
            highestHdrSdrRatio = highestRatio,
            desiredMaxLuminance = desiredMaxNits,
            isWideColorGamut = isWide,
        )
    }

    private fun resolveDisplay(context: Context): Display? {
        val act = context.findActivity()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { act?.display }.getOrNull()?.let { return it }
            runCatching { context.display }.getOrNull()?.let { return it }
        }
        @Suppress("DEPRECATION")
        runCatching {
            (context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay
        }.getOrNull()?.let { return it }
        return runCatching {
            (context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
                ?.getDisplay(Display.DEFAULT_DISPLAY)
        }.getOrNull()
    }

    /**
     * Compose 实时订阅当前屏幕 HDR 能力：
     * - API 34+ 监听 `HdrSdrRatioChangedListener` 上报实时 `currentHdrSdrRatio` 跃升日志（及 API 36+ `highestHdrSdrRatio` 变化）；
     * - 仅当能力字段变化或实时比值变化时更新状态，绝不因 idle `1.0f` 把 `canRenderTrueHdr` 置假。
     */
    @Composable
    fun rememberDisplayHdrInfo(): DisplayHdrInfo {
        val context = LocalContext.current
        var info by remember(context) { mutableStateOf(current(context)) }

        DisposableEffect(context) {
            val display = resolveDisplay(context)
            info = if (display != null) fromDisplay(display) else current(context)

            if (Build.VERSION.SDK_INT >= 34 && display != null) {
                val mainExec = context.mainExecutor
                val listener = Consumer<Display> { updated ->
                    val next = fromDisplay(updated)
                    if (next != info) {
                        AppLog.i(
                            "[HDR] display_ratio_changed isHdr=${next.isDisplayHdr} " +
                                "curRatio=${"%.2f".format(next.hdrSdrRatio)} maxRatio=${"%.2f".format(next.maxHdrSdrRatio)} " +
                                "trueHdr=${next.canRenderTrueHdr} wideGamut=${next.isWideColorGamut}"
                        )
                        info = next
                    }
                }
                val registered = runCatching {
                    display.registerHdrSdrRatioChangedListener(mainExec, listener)
                    true
                }.getOrDefault(false)
                onDispose {
                    if (registered) {
                        runCatching { display.unregisterHdrSdrRatioChangedListener(listener) }
                    }
                }
            } else {
                onDispose {}
            }
        }

        return info
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
}
