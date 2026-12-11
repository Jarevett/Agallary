package com.agallary.util

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

object Fmt {

    private val dayFormatters = ConcurrentHashMap<String, DateTimeFormatter>()
    private val monthFormatters = ConcurrentHashMap<String, DateTimeFormatter>()
    private val fullFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)
    private val zone: ZoneId = ZoneId.systemDefault()

    private fun dayPatternFor(locale: Locale): String = when (locale.language.lowercase(Locale.ROOT)) {
        "zh", "ja" -> "yyyy年M月d日 · EEEE"
        "ko" -> "yyyy년 M월 d일 · EEEE"
        "ar" -> "d MMMM yyyy · EEEE"
        "de" -> "d. MMM yyyy · EEEE"
        "en" -> "MMM d, yyyy · EEEE"
        else -> "d MMM yyyy · EEEE"
    }

    private fun monthPatternFor(locale: Locale): String = when (locale.language.lowercase(Locale.ROOT)) {
        "zh", "ja" -> "yyyy年M月"
        "ko" -> "yyyy년 M월"
        "ar" -> "MMMM yyyy"
        else -> "MMM yyyy"
    }

    private fun dayFormatter(locale: Locale): DateTimeFormatter =
        dayFormatters.getOrPut(locale.toLanguageTag()) {
            DateTimeFormatter.ofPattern(dayPatternFor(locale), locale)
        }

    private fun monthFormatter(locale: Locale): DateTimeFormatter =
        monthFormatters.getOrPut(locale.toLanguageTag()) {
            DateTimeFormatter.ofPattern(monthPatternFor(locale), locale)
        }

    fun day(ms: Long, locale: Locale = Locale.getDefault()): String {
        val date = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
        return dayFormatter(locale).format(date)
    }

    fun formatLocalDate(date: LocalDate, locale: Locale = Locale.getDefault()): String =
        dayFormatter(locale).format(date)

    fun month(ms: Long, locale: Locale = Locale.getDefault()): String {
        val date = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
        return monthFormatter(locale).format(date)
    }

    fun formatYearMonth(date: LocalDate, locale: Locale = Locale.getDefault()): String =
        monthFormatter(locale).format(date)

    fun unknownDate(locale: Locale = Locale.getDefault()): String = when (locale.language.lowercase(Locale.ROOT)) {
        "zh" -> "未知日期"
        "ja" -> "日付不明"
        "ko" -> "날짜 알 수 없음"
        "ar" -> "تاريخ غير معروف"
        "fr" -> "Date inconnue"
        "ru" -> "Неизвестная дата"
        "es" -> "Fecha desconocida"
        "de" -> "Unbekanntes Datum"
        "pt" -> "Data desconhecida"
        else -> "Unknown date"
    }

    fun unknownShort(locale: Locale = Locale.getDefault()): String = when (locale.language.lowercase(Locale.ROOT)) {
        "zh" -> "未知"
        "ja" -> "不明"
        "ko" -> "알 수 없음"
        "ar" -> "غير معروف"
        "fr" -> "Inconnu"
        "ru" -> "Неизв."
        "es" -> "Desconocido"
        "de" -> "Unbekannt"
        "pt" -> "Desconhecido"
        else -> "Unknown"
    }

    fun full(ms: Long): String =
        fullFormatter.format(Instant.ofEpochMilli(ms).atZone(zone))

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
    fun year(ms: Long, locale: Locale = Locale.getDefault()): String {
        if (ms <= 0) return unknownShort(locale)
        val y = Instant.ofEpochMilli(ms).atZone(zone).year
        return when (locale.language.lowercase(Locale.ROOT)) {
            "zh", "ja" -> "${y}年"
            "ko" -> "${y}년"
            else -> y.toString()
        }
    }

    /** 年份数值，用来画分界线 */
    fun yearOf(ms: Long): Int =
        if (ms <= 0) 0 else Instant.ofEpochMilli(ms).atZone(zone).year

    /** 分组用的日序号（同一天返回值相同），比 startOfDay 更适合做 key */
    fun dayKey(ms: Long): Long {
        if (ms <= 0) return 0
        return Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toEpochDay()
    }

    fun relative(ms: Long, locale: Locale = Locale.getDefault()): String {
        val diff = System.currentTimeMillis() - ms
        if (diff < 0) return full(ms)
        val minutes = TimeUnit.MILLISECONDS.toMinutes(diff)
        val hours = TimeUnit.MILLISECONDS.toHours(diff)
        val days = TimeUnit.MILLISECONDS.toDays(diff)
        val lang = locale.language.lowercase(Locale.ROOT)
        return when {
            minutes < 1 -> when (lang) {
                "zh" -> "刚刚"
                "ja" -> "たった今"
                "ko" -> "방금"
                "ar" -> "الآن"
                else -> "Just now"
            }
            minutes < 60 -> when (lang) {
                "zh" -> "${minutes} 分钟前"
                "ja" -> "${minutes}分前"
                "ko" -> "${minutes}분 전"
                "ar" -> "قبل $minutes د"
                else -> "${minutes}m ago"
            }
            hours < 24 -> when (lang) {
                "zh" -> "${hours} 小时前"
                "ja" -> "${hours}時間前"
                "ko" -> "${hours}시간 전"
                "ar" -> "قبل $hours س"
                else -> "${hours}h ago"
            }
            days < 30 -> when (lang) {
                "zh" -> "${days} 天前"
                "ja" -> "${days}日前"
                "ko" -> "${days}일 전"
                "ar" -> "قبل $days ي"
                else -> "${days}d ago"
            }
            else -> full(ms)
        }
    }
}
