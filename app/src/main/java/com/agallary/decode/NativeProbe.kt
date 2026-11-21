package com.agallary.decode

import android.content.Context
import android.graphics.ImageDecoder
import android.util.Log
import com.agallary.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer

/**
 * 【仅调试版】原生解码能力探测。
 *
 * 目的：把"平台解码器到底在哪条线上拒绝"测成一张表，而不是靠猜。
 * 对私有目录里每个文件做一次原生解码（**不缩放**，只看解码器是否接受这一帧），输出：
 *
 *   PROBE <文件名> <宽x高> <MP> <位深>/<色度> alpha=<是否带辅助图> grid=<是否分块> -> OK/FAIL + 耗时 + 原因
 *
 * 结果同时写三处，避免机型把 logcat 关掉后抓不到：
 *   1. logcat（TAG: AvifTool）
 *   2. 内存环形缓冲（设置页可导出）
 *   3. `Android/data/<包名>/files/log/probe-result.txt`（adb 直接 pull）
 *
 * 触发：
 *   adb shell am start -n com.agallary/.MainActivity --ez probe true
 */
object NativeProbe {

    suspend fun run(context: Context) = withContext(Dispatchers.Default) {
        val dir = context.filesDir
        val files = dir.listFiles()
            ?.filter { it.isFile && it.name.substringAfterLast('.', "").lowercase() in setOf("avif", "heic", "jpg") }
            ?.sortedBy { it.name }
            ?: emptyList()
        AppLog.i("PROBE ===== 开始，${files.size} 个文件，目录 ${dir.absolutePath} =====")

        val report = StringBuilder()
        report.append("原生解码能力探测\n")
        report.append("设备: ").append(android.os.Build.MANUFACTURER).append(' ')
            .append(android.os.Build.MODEL).append('\n')
        report.append("系统: Android ").append(android.os.Build.VERSION.RELEASE)
            .append(" (API ").append(android.os.Build.VERSION.SDK_INT).append(")\n")
        report.append("ABI: ").append(android.os.Build.SUPPORTED_ABIS.joinToString(",")).append('\n')
        report.append("说明: 本探测不做缩放，只验证平台解码器是否接受原始帧\n")
        report.append("-".repeat(96)).append('\n')
        report.append(
            String.format(
                "%-28s %12s %8s %10s %6s %5s  %s\n",
                "文件", "尺寸", "像素", "格式", "alpha", "grid", "结果"
            )
        )

        var okCount = 0
        var failCount = 0
        for (file in files) {
            val bytes = runCatching { file.readBytes() }.getOrNull()
            if (bytes == null) {
                AppLog.i("PROBE ${file.name} 读取失败")
                continue
            }
            val info = runCatching { AvifProbe.inspect(bytes) }.getOrNull()
            val fmt = "${info?.av1?.bitDepth ?: "?"}bit/${info?.av1?.chroma ?: "?"}"

            val started = System.currentTimeMillis()
            val result = try {
                val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
                val bmp = ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.isMutableRequired = false
                }
                val ms = System.currentTimeMillis() - started
                val text = "OK  ${ms}ms  ${bmp.width}x${bmp.height} ${bmp.config}"
                bmp.recycle()
                okCount++
                text
            } catch (t: Throwable) {
                failCount++
                "FAIL ${System.currentTimeMillis() - started}ms  ${t.message ?: t::class.java.simpleName}"
            }
            AppLog.i(
                "PROBE ${file.name} ${info?.width ?: 0}x${info?.height ?: 0} " +
                    "${String.format("%.1f", (info?.pixels ?: 0L) / 1_000_000.0)}MP " +
                    "$fmt profile=${info?.av1?.profile ?: "?"} " +
                    "alpha=${info?.av1?.hasAlpha ?: "?"} grid=${info?.grid ?: "?"} -> $result"
            )
            report.append(
                String.format(
                    "%-28s %12s %7.1fM %10s %6s %5s  %s\n",
                    file.name,
                    "${info?.width ?: 0}x${info?.height ?: 0}",
                    (info?.pixels ?: 0L) / 1_000_000.0,
                    fmt,
                    if (info?.av1?.hasAlpha == true) "有" else "无",
                    if (info?.grid == true) "是" else "否",
                    result
                )
            )
        }
        report.append("-".repeat(96)).append('\n')
        report.append("汇总：成功 $okCount，失败 $failCount\n")
        AppLog.i("PROBE ===== 结束：成功 $okCount，失败 $failCount =====")

        // 落盘，供 adb pull 或者用户自己发出来
        runCatching {
            val base = context.getExternalFilesDir(null) ?: context.filesDir
            val out = File(File(base, "log"), "probe-result.txt")
            out.parentFile?.mkdirs()
            out.writeText(report.toString())
            AppLog.i("PROBE 报告已写入 ${out.absolutePath}")
        }
        runCatching { Log.i("AvifToolProbe", "done ok=$okCount fail=$failCount") }
    }
}
