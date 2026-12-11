package com.agallary.data

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.agallary.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

/**
 * 搜索日期选择器 UTC ↔ 本地日界线转换（纯 JVM 可单测）。
 *
 * Material3 `DatePicker` 返回的 `selectedDateMillis` 始终是所选日历日的 UTC 零点，
 * 直接当本地时间戳过滤会导致 UTC+8 丢失当天 00:00~07:59 且结束日当天 08:00 后被漏掉。
 */
object SearchDateBounds {
    fun utcPickerToLocalDate(utcMillis: Long): LocalDate =
        Instant.ofEpochMilli(utcMillis).atZone(ZoneOffset.UTC).toLocalDate()

    fun utcPickerToLocalStartOfDay(utcMillis: Long, zoneId: ZoneId = ZoneId.systemDefault()): Long =
        utcPickerToLocalDate(utcMillis).atStartOfDay(zoneId).toInstant().toEpochMilli()

    fun utcPickerToLocalEndOfDay(utcMillis: Long, zoneId: ZoneId = ZoneId.systemDefault()): Long =
        utcPickerToLocalDate(utcMillis).plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli() - 1L

    fun localMillisToUtcPicker(localMillis: Long, zoneId: ZoneId = ZoneId.systemDefault()): Long =
        Instant.ofEpochMilli(localMillis).atZone(zoneId).toLocalDate()
            .atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
}

/** 纯 JVM 搜索候选快照，与 Android `Uri` 解耦以便单元测试直接覆盖。 */
data class SearchCandidate(
    val uriString: String,
    val name: String,
    val mime: String,
    val bucketName: String,
    val relativePath: String,
    val timelineTime: Long
)

fun MediaItem.toSearchCandidate(): SearchCandidate = SearchCandidate(
    uriString = uri.toString(),
    name = name,
    mime = mime,
    bucketName = bucketName,
    relativePath = relativePath,
    timelineTime = timelineTime
)

/** 解析后的单个搜索条件项（多项之间以 `&` / `＆` 逻辑与相连）。 */
data class ParsedSearchTerm(
    val raw: String,
    val lower: String,
    val weekday: DayOfWeek?,
    val dateRange: LongRange?,
    val formatAliases: Set<String>,
    val aiMatchingUris: Set<String>
)

data class ParsedSearchQuery(
    val terms: List<ParsedSearchTerm>
) {
    val isEmpty: Boolean get() = terms.isEmpty()
}

/**
 * Agallary 2.4.0 多条件搜索解析器与匹配引擎（纯 JVM 可单测）：
 * - 支持 `&` / 全角 `＆` 组合条件（逻辑 AND），如 `星期五&人像`、`2025&风景&jpg`；
 * - 支持 10 国语言星期匹配（中/英/法/俄/西/阿/德/日/韩/葡及常见简称），按本地时区拍摄/添加时间判定；
 * - 支持年份（`2025` / `2025年`）、年月（`2025-05` / `2025年5月`）、完整日期（`2025-05-12`）精确区间匹配；
 * - 支持扩展名与格式同义词（`jpg`↔`jpeg`、`heic`↔`heif`、`tif`↔`tiff`、`mpg`↔`mpeg`）；
 * - 支持文件名、文件夹名、相对路径、MIME 与 AI 场景标签（自动 + 手动）无缝联动。
 */
object SearchQueryParser {

    private val WEEKDAY_MAP: Map<String, DayOfWeek> = buildMap {
        fun addAll(day: DayOfWeek, vararg tokens: String) {
            tokens.forEach { put(it.lowercase(Locale.ROOT), day) }
        }
        addAll(
            DayOfWeek.MONDAY,
            "星期一", "周一", "礼拜一", "星期1", "周1",
            "monday", "mon",
            "lundi", "lun", "lun.",
            "понедельник", "пн", "пон",
            "lunes",
            "الاثنين", "الإثنين", "اثنين", "إثنين", "يوم الاثنين", "يوم الإثنين",
            "montag",
            "月曜日", "月曜",
            "월요일", "월요",
            "segunda-feira", "segunda", "seg"
        )
        addAll(
            DayOfWeek.TUESDAY,
            "星期二", "周二", "礼拜二", "星期2", "周2",
            "tuesday", "tue", "tues",
            "mardi", "mar", "mar.",
            "вторник", "вт", "втр",
            "martes",
            "الثلاثاء", "ثلاثاء", "يوم الثلاثاء",
            "dienstag",
            "火曜日", "火曜",
            "화요일", "화요",
            "terça-feira", "terca-feira", "terça", "terca", "ter"
        )
        addAll(
            DayOfWeek.WEDNESDAY,
            "星期三", "周三", "礼拜三", "星期3", "周3",
            "wednesday", "wed",
            "mercredi", "mer", "mer.",
            "среда", "ср", "срд",
            "miércoles", "miercoles", "mié", "mie",
            "الأربعاء", "الاربعاء", "أربعاء", "اربعاء", "يوم الأربعاء", "يوم الاربعاء",
            "mittwoch",
            "水曜日", "水曜",
            "수요일", "수요",
            "quarta-feira", "quarta", "qua"
        )
        addAll(
            DayOfWeek.THURSDAY,
            "星期四", "周四", "礼拜四", "星期4", "周4",
            "thursday", "thu", "thur", "thurs",
            "jeudi", "jeu", "jeu.",
            "четверг", "чт", "чтв",
            "jueves", "jue",
            "الخميس", "خميس", "يوم الخميس",
            "donnerstag",
            "木曜日", "木曜",
            "목요일", "목요",
            "quinta-feira", "quinta", "qui"
        )
        addAll(
            DayOfWeek.FRIDAY,
            "星期五", "周五", "礼拜五", "星期5", "周5",
            "friday", "fri",
            "vendredi", "ven", "ven.",
            "пятница", "пт", "птн",
            "viernes", "vie",
            "الجمعة", "الجمعه", "جمعة", "جمعه", "يوم الجمعة", "يوم الجمعه",
            "freitag",
            "金曜日", "金曜",
            "금요일", "금요",
            "sexta-feira", "sexta", "sex"
        )
        addAll(
            DayOfWeek.SATURDAY,
            "星期六", "周六", "礼拜六", "星期6", "周6",
            "saturday", "sat",
            "samedi", "sam", "sam.",
            "суббота", "сб", "сбт",
            "sábado", "sabado", "sáb", "sab",
            "السبت", "سبت", "يوم السبت",
            "samstag", "sonnabend",
            "土曜日", "土曜",
            "토요일", "토요"
        )
        addAll(
            DayOfWeek.SUNDAY,
            "星期日", "星期天", "周日", "周天", "礼拜日", "礼拜天", "星期7", "周7",
            "sunday", "sun",
            "dimanche", "dim", "dim.",
            "воскресенье", "вс", "вск",
            "domingo", "dom",
            "الأحد", "الاحد", "أحد", "احد", "يوم الأحد", "يوم الاحد",
            "sonntag",
            "日曜日", "日曜",
            "일요일", "일요"
        )
    }

    private val FORMAT_GROUPS: List<Set<String>> = listOf(
        setOf("jpg", "jpeg", "jpe"),
        setOf("heic", "heif"),
        setOf("tif", "tiff"),
        setOf("mpg", "mpeg"),
        setOf("png"),
        setOf("webp"),
        setOf("gif"),
        setOf("avif"),
        setOf("jxl"),
        setOf("jxr"),
        setOf("dng", "raw", "cr2", "cr3", "nef", "arw", "orf", "rw2", "raf"),
        setOf("svg"),
        setOf("bmp"),
        setOf("mp4", "m4v"),
        setOf("mkv"),
        setOf("mov"),
        setOf("webm"),
        setOf("avi"),
        setOf("mp3"),
        setOf("flac"),
        setOf("wav"),
        setOf("m4a", "aac"),
        setOf("ogg", "oga", "opus")
    )

    private val FORMAT_ALIAS_LOOKUP: Map<String, Set<String>> = buildMap {
        for (group in FORMAT_GROUPS) {
            for (ext in group) put(ext, group)
        }
    }

    private val YEAR_REGEX = Regex("^((?:19|20)\\d{2})年?$")
    private val YEAR_MONTH_REGEX = Regex("^((?:19|20)\\d{2})[-/.年](0?[1-9]|1[0-2])月?$")
    private val FULL_DATE_REGEX = Regex("^((?:19|20)\\d{2})[-/.年](0?[1-9]|1[0-2])[-/.月](0?[1-9]|[12]\\d|3[01])[日号]?$")

    fun parseWeekday(token: String): DayOfWeek? =
        WEEKDAY_MAP[token.trim().lowercase(Locale.ROOT)]

    fun parseDateRange(token: String, zoneId: ZoneId = ZoneId.systemDefault()): LongRange? {
        val clean = token.trim()
        FULL_DATE_REGEX.matchEntire(clean)?.let { m ->
            val y = m.groupValues[1].toInt()
            val mo = m.groupValues[2].toInt()
            val d = m.groupValues[3].toInt()
            val date = runCatching { LocalDate.of(y, mo, d) }.getOrNull() ?: return null
            val start = date.atStartOfDay(zoneId).toInstant().toEpochMilli()
            val end = date.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli() - 1L
            return start..end
        }
        YEAR_MONTH_REGEX.matchEntire(clean)?.let { m ->
            val y = m.groupValues[1].toInt()
            val mo = m.groupValues[2].toInt()
            val ym = runCatching { YearMonth.of(y, mo) }.getOrNull() ?: return null
            val start = ym.atDay(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
            val end = ym.plusMonths(1).atDay(1).atStartOfDay(zoneId).toInstant().toEpochMilli() - 1L
            return start..end
        }
        YEAR_REGEX.matchEntire(clean)?.let { m ->
            val y = m.groupValues[1].toInt()
            val start = LocalDate.of(y, 1, 1).atStartOfDay(zoneId).toInstant().toEpochMilli()
            val end = LocalDate.of(y + 1, 1, 1).atStartOfDay(zoneId).toInstant().toEpochMilli() - 1L
            return start..end
        }
        return null
    }

    fun formatAliasesFor(token: String): Set<String> {
        val ext = token.trim().lowercase(Locale.ROOT).removePrefix(".")
        return FORMAT_ALIAS_LOOKUP[ext] ?: emptySet()
    }

    fun parse(
        query: String,
        zoneId: ZoneId = ZoneId.systemDefault(),
        aiTagUriResolver: (String) -> Set<String> = { emptySet() }
    ): ParsedSearchQuery {
        val rawTerms = query.split('&', '＆')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (rawTerms.isEmpty()) return ParsedSearchQuery(emptyList())
        val parsed = rawTerms.map { raw ->
            val lower = raw.lowercase(Locale.ROOT)
            ParsedSearchTerm(
                raw = raw,
                lower = lower,
                weekday = parseWeekday(raw),
                dateRange = parseDateRange(raw, zoneId),
                formatAliases = formatAliasesFor(raw),
                aiMatchingUris = runCatching { aiTagUriResolver(raw) }.getOrDefault(emptySet())
            )
        }
        return ParsedSearchQuery(parsed)
    }
}

object SearchMatcher {

    fun matches(
        candidate: SearchCandidate,
        parsed: ParsedSearchQuery,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Boolean {
        if (parsed.isEmpty) return true
        val nameLower = candidate.name.lowercase(Locale.ROOT)
        val bucketLower = candidate.bucketName.lowercase(Locale.ROOT)
        val pathLower = candidate.relativePath.lowercase(Locale.ROOT)
        val mimeLower = candidate.mime.lowercase(Locale.ROOT)
        val extLower = candidate.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        var cachedDayOfWeek: DayOfWeek? = null
        var dayResolved = false

        for (term in parsed.terms) {
            if (!matchesTerm(
                    candidate = candidate,
                    term = term,
                    nameLower = nameLower,
                    bucketLower = bucketLower,
                    pathLower = pathLower,
                    mimeLower = mimeLower,
                    extLower = extLower,
                    resolveDayOfWeek = {
                        if (!dayResolved) {
                            dayResolved = true
                            if (candidate.timelineTime > 0L) {
                                cachedDayOfWeek = Instant.ofEpochMilli(candidate.timelineTime)
                                    .atZone(zoneId)
                                    .dayOfWeek
                            }
                        }
                        cachedDayOfWeek
                    }
                )
            ) {
                return false
            }
        }
        return true
    }

    private fun matchesTerm(
        candidate: SearchCandidate,
        term: ParsedSearchTerm,
        nameLower: String,
        bucketLower: String,
        pathLower: String,
        mimeLower: String,
        extLower: String,
        resolveDayOfWeek: () -> DayOfWeek?
    ): Boolean {
        if (term.aiMatchingUris.isNotEmpty() && candidate.uriString in term.aiMatchingUris) {
            return true
        }
        if (term.weekday != null && resolveDayOfWeek() == term.weekday) {
            return true
        }
        if (term.dateRange != null && candidate.timelineTime in term.dateRange) {
            return true
        }
        if (term.formatAliases.isNotEmpty()) {
            if (extLower.isNotEmpty() && extLower in term.formatAliases) return true
            if (term.formatAliases.any { alias -> mimeLower.endsWith("/$alias") || mimeLower.contains(alias) }) {
                return true
            }
        }
        val needle = term.lower
        return nameLower.contains(needle) ||
            bucketLower.contains(needle) ||
            pathLower.contains(needle) ||
            mimeLower.contains(needle)
    }
}

/**
 * 本地索引搜索分页源：
 * - 无关键词（仅按类型/日期范围筛选）时直接走 SQLite `COUNT` + `LIMIT/OFFSET`；
 * - 有关键词时通过 [SearchQueryParser] + [SearchMatcher] 支持 `&` 组合条件、10 国语言星期、
 *   年月日期、格式同义词、文件名/文件夹/路径以及 AI 场景标签（自动 + 手动），单次扫描缓存结果并瞬时切片分页。
 */
class IndexedSearchPagingSource(
    private val index: TimelineIndexStore,
    private val filter: SearchFilter,
    private val aiTagUriResolver: (String) -> Set<String> = { emptySet() },
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    private val favorites: () -> Set<String>
) : PagingSource<Int, MediaItem>() {

    private val createdAt = index.version

    @Volatile
    private var cachedMatches: List<MediaItem>? = null

    override val jumpingSupported: Boolean get() = true

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, MediaItem> = withContext(Dispatchers.IO) {
        if (index.version != createdAt) return@withContext LoadResult.Invalid()
        try {
            val trimmed = filter.query.trim()
            if (trimmed.isEmpty()) {
                val total = index.searchCount(filter)
                val key = params.key ?: 0
                val (offset, limit) = when (params) {
                    is LoadParams.Prepend -> {
                        val start = (key - params.loadSize).coerceAtLeast(0)
                        start to (key - start)
                    }
                    else -> key.coerceIn(0, total) to params.loadSize
                }
                val data = index.searchPage(filter, offset, limit, favorites())
                if (index.version != createdAt) return@withContext LoadResult.Invalid()
                val end = offset + data.size
                return@withContext LoadResult.Page(
                    data = data,
                    prevKey = if (offset > 0) offset else null,
                    nextKey = if (end < total && data.isNotEmpty()) end else null,
                    itemsBefore = offset,
                    itemsAfter = (total - end).coerceAtLeast(0)
                )
            }

            val allMatched = cachedMatches ?: run {
                val parsed = SearchQueryParser.parse(trimmed, zoneId, aiTagUriResolver)
                val candidates = index.searchCandidates(
                    kind = filter.kind,
                    fromDate = filter.fromDate,
                    toDate = filter.toDate,
                    favorites = favorites()
                )
                if (index.version != createdAt) return@withContext LoadResult.Invalid()
                val filtered = candidates.filter { item ->
                    SearchMatcher.matches(item.toSearchCandidate(), parsed, zoneId)
                }
                cachedMatches = filtered
                filtered
            }
            if (index.version != createdAt) return@withContext LoadResult.Invalid()

            val total = allMatched.size
            val key = params.key ?: 0
            val (offset, limit) = when (params) {
                is LoadParams.Prepend -> {
                    val start = (key - params.loadSize).coerceAtLeast(0)
                    start to (key - start)
                }
                else -> key.coerceIn(0, total) to params.loadSize
            }
            val end = (offset + limit).coerceAtMost(total)
            val data = if (offset < end) allMatched.subList(offset, end) else emptyList()
            LoadResult.Page(
                data = data,
                prevKey = if (offset > 0) offset else null,
                nextKey = if (end < total && data.isNotEmpty()) end else null,
                itemsBefore = offset,
                itemsAfter = (total - end).coerceAtLeast(0)
            )
        } catch (t: Throwable) {
            AppLog.e("[Search] 本地索引分页失败：${t.message}")
            LoadResult.Error(t)
        }
    }

    override fun getRefreshKey(state: PagingState<Int, MediaItem>): Int? =
        state.anchorPosition?.let { (it - state.config.initialLoadSize / 2).coerceAtLeast(0) }
}
