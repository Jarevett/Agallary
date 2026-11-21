package com.agallary.decode

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import com.agallary.AgallaryApp
import com.agallary.util.AppLog

/**
 * 位图预算：**所有格式共用一套**，避免每个解码器各写一份阈值。
 *
 * 两个约束取小：
 *  ① 画布上限：Android 的 RecordingCanvas 只肯画 ≤ MAX_BITMAP_SIZE 的位图
 *     （`ro.hwui.max_texture_allocation_size`，实测机型 200MB），
 *     超过就抛 `Canvas: trying to draw too large(...)` 直接崩进程。
 *  ② 设备内存：位图像素在 native heap（Android 8+），按总内存估，夹在 48~256MB。
 */
object BitmapBudget {

    /** 常规模式：画布上限的 90% 与内存估算取小 */
    fun normalBytes(): Long = byCanvas(0.90)

    /** 高清晰度（"原图解码"）：画布上限的 95%，忽略内存估算（低内存机靠它拿原图） */
    fun fullBytes(): Long = (drawLimitBytes() * 0.95).toLong().coerceAtLeast(48L * 1024 * 1024)

    /** 画布能画的位图上限 */
    fun drawLimitBytes(): Long {
        if (drawLimitCache > 0) return drawLimitCache
        val value = runCatching {
            val cls = Class.forName("android.os.SystemProperties")
            val getInt = cls.getMethod("getInt", String::class.java, Int::class.javaPrimitiveType)
            (getInt.invoke(null, "ro.hwui.max_texture_allocation_size", 100 * 1024 * 1024) as Int).toLong()
        }.getOrDefault(100L * 1024 * 1024)
        drawLimitCache = value.coerceAtLeast(100L * 1024 * 1024)
        AppLog.i("画布位图上限：${drawLimitCache / 1024 / 1024}MB")
        return drawLimitCache
    }

    private var drawLimitCache = 0L

    private fun byCanvas(ratio: Double): Long {
        val byCanvas = (drawLimitBytes() * ratio).toLong()
        val byRam = deviceRamBudgetMb() * 1024 * 1024
        return minOf(byCanvas, byRam).coerceAtLeast(48L * 1024 * 1024)
    }

    private fun deviceRamBudgetMb(): Long {
        val totalMb = runCatching {
            val am = AgallaryApp.context
                .getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            info.totalMem / 1024 / 1024
        }.getOrDefault(4096L)
        return (totalMb / 48).coerceIn(48L, 256L)
    }

    /** 超过预算时返回缩放目标，否则 null（不做多余缩放） */
    fun target(width: Int, height: Int, budgetPx: Long): Pair<Int, Int>? {
        if (width <= 0 || height <= 0) return null
        val total = width.toLong() * height.toLong()
        if (total <= budgetPx) return null
        val scale = kotlin.math.sqrt(budgetPx.toDouble() / total.toDouble())
        return maxOf(1, (width * scale).toInt()) to maxOf(1, (height * scale).toInt())
    }

    /** 位图实际占多少字节 */
    fun bytesOf(bitmap: Bitmap): Long = runCatching { bitmap.allocationByteCount.toLong() }
        .getOrElse { bitmap.width.toLong() * bitmap.height * 4 }
}
