package com.agallary.util

import android.content.Context
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager
import com.agallary.BuildConfig
import com.agallary.model.AppSettings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 诊断报告：把"出问题时需要看的信息"一次性打包成文本。
 *
 * 用户不需要懂 adb：设置页点「导出诊断日志」→ 选个保存位置 →
 * 把生成的 txt 发过来即可。内容包含设备信息、当前设置、本机解码能力表、最近日志。
 */
object DiagReport {

    fun build(context: Context, settings: AppSettings, capability: String): String {
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        return buildString {
            appendLine("A图 诊断报告")
            appendLine("生成时间：${format.format(Date())}")
            appendLine("应用版本：${BuildConfig.VERSION_NAME}（versionCode ${BuildConfig.VERSION_CODE}）")
            appendLine()
            appendLine("[设备]")
            appendLine("机型：${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("系统：Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）")
            appendLine("ABI：${Build.SUPPORTED_ABIS.joinToString(", ")}")
            appendLine("CPU 核数：${Runtime.getRuntime().availableProcessors()}")
            appendLine("堆上限：${Runtime.getRuntime().maxMemory() / 1024 / 1024} MB")
            screenInfo(context)?.let { appendLine(it) }
            appendLine()
            appendLine("[当前设置]")
            appendLine("解码方式：${settings.strategy}")
            appendLine("宽色深/HDR：${settings.hdrEnabled}")
            appendLine("保存历史：${settings.historyEnabled}")
            appendLine("调试日志：${settings.debugLogging}")
            appendLine()
            appendLine("[本机原生解码能力]")
            appendLine(capability)
            appendLine()
            appendLine("[最近日志 ${AppLog.recentLines().size} 行]")
            AppLog.recentLines().forEach { appendLine(it) }
        }
    }

    private fun screenInfo(context: Context): String? = runCatching {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        "屏幕：${metrics.widthPixels}×${metrics.heightPixels} @${metrics.densityDpi}dpi"
    }.getOrNull()

    fun suggestedFileName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        return "A图诊断-$stamp.txt"
    }
}
