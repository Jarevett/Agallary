package com.agallary.util

import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

object Fmt {

    private val dayFormat = SimpleDateFormat("yyyy年M月d日 · EEEE", Locale.CHINA)
    private val monthFormat = SimpleDateFormat("yyyy年M月", Locale.CHINA)
    private val fullFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
    private val clockFormat = SimpleDateFormat("mm:ss", Locale.CHINA)
    private val zone: ZoneId = ZoneId.systemDefault()

    fun day(ms: Long): String = dayFormat.format(Date(ms))
    fun month(ms: Long): String = monthFormat.format(Date(ms))
    fun full(ms: Long): String = fullFormat.format(Date(ms))

    fun duration(ms: Long): String {
        if (ms < 0) return ""
        if (ms == 0L) return "0:00"
        val totalSec = ms / 1000
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%d:%02d", m, s)
    }

    fun size(bytes: Long): String = when {
        bytes <= 0 -> "—"
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
        bytes < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / 1024.0 / 1024)
        else -> String.format(Locale.US, "%.2f GB", bytes / 1024.0 / 1024 / 1024)
    }

    fun resolution(w: Int, h: Int): String = if (w > 0 && h > 0) "$w × $h" else "—"

    /**
     * 当天 0 点的时间戳，用于按日分组。
     *
     * 旧实现每次 new 一个 Calendar，`buildGridEntries` 每条媒体要调两次；
     * 2 万条就是 4 万次对象创建 + 时区换算，滚动时直接掉帧。
     * 这里改成 java.time 的纯计算，只用于分组、不用于显示。
     */
    fun startOfDay(ms: Long): Long {
        if (ms <= 0) return 0
        return Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
            .atStartOfDay(zone).toInstant().toEpochMilli()
    }

    /** 年份文案，滚动条提示用 */
    fun year(ms: Long): String =
        if (ms <= 0) "未知" else "${Instant.ofEpochMilli(ms).atZone(zone).year}年"

    /** 年份数值，用来画分界线 */
    fun yearOf(ms: Long): Int =
        if (ms <= 0) 0 else Instant.ofEpochMilli(ms).atZone(zone).year

    /** 分组用的日序号（同一天返回值相同），比 startOfDay 更适合做 key */
    fun dayKey(ms: Long): Long {
        if (ms <= 0) return 0
        return Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toEpochDay()
    }

    fun relative(ms: Long): String {
        val diff = System.currentTimeMillis() - ms
        if (diff < 0) return full(ms)
        val minutes = TimeUnit.MILLISECONDS.toMinutes(diff)
        val hours = TimeUnit.MILLISECONDS.toHours(diff)
        val days = TimeUnit.MILLISECONDS.toDays(diff)
        return when {
            minutes < 1 -> "刚刚"
            minutes < 60 -> "${minutes} 分钟前"
            hours < 24 -> "${hours} 小时前"
            days < 30 -> "${days} 天前"
            else -> full(ms)
        }
    }
}
