package com.agallary

import com.agallary.data.PowerSavePolicy
import com.agallary.data.ScopedGridColumnsCodec
import com.agallary.data.SearchCandidate
import com.agallary.data.SearchDateBounds
import com.agallary.data.SearchMatcher
import com.agallary.data.SearchQueryParser
import com.agallary.data.ThemeStyle
import com.agallary.ui.LibraryEntryKey
import com.agallary.ui.LibraryRangeSelector
import com.agallary.ui.screens.LibraryPinchPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Agallary 2.4.0 纯 JVM 单元测试：
 * 1. 省电模式自动联动策略（HDR / 毛玻璃临时降级与自动恢复，绝不改写用户原始配置）
 * 2. 独立网格列数持久化编解码（文件夹/组合/影集各自独立 3..12 列）
 * 3. 媒体库多选右上角「多选」区间连选算法（正序/反序/跨分区）
 * 4. 强大多条件 `&` / `＆` 搜索引擎（10 国语言星期、年月日期、格式同义词、AI 标签交集、日期选择器 UTC↔本地日界线）
 */
class LibraryAndSearch240Test {

    // ---- 1. 省电模式自动联动策略 ----

    @Test
    fun powerSavePolicy_suppressesGlassAndRestoresWithoutMutatingThemeStyle() {
        // 未开省电模式：保持原样
        assertFalse(
            PowerSavePolicy.shouldSuppressGlassBlur(
                userStyle = ThemeStyle.GLASS,
                isPowerSave = false,
                disableGlassOnPowerSave = true
            )
        )
        assertEquals(
            ThemeStyle.GLASS,
            PowerSavePolicy.effectiveThemeStyle(
                userStyle = ThemeStyle.GLASS,
                isPowerSave = false,
                disableGlassOnPowerSave = true
            )
        )

        // 开启省电模式 + 开关默认开启：毛玻璃降级为透明，纯色不受影响
        assertTrue(
            PowerSavePolicy.shouldSuppressGlassBlur(
                userStyle = ThemeStyle.GLASS,
                isPowerSave = true,
                disableGlassOnPowerSave = true
            )
        )
        assertEquals(
            ThemeStyle.TRANSPARENT,
            PowerSavePolicy.effectiveThemeStyle(
                userStyle = ThemeStyle.GLASS,
                isPowerSave = true,
                disableGlassOnPowerSave = true
            )
        )
        assertEquals(
            ThemeStyle.SOLID,
            PowerSavePolicy.effectiveThemeStyle(
                userStyle = ThemeStyle.SOLID,
                isPowerSave = true,
                disableGlassOnPowerSave = true
            )
        )

        // 省电模式关闭后自动恢复毛玻璃；用户关闭省电联动开关时也保持毛玻璃
        assertEquals(
            ThemeStyle.GLASS,
            PowerSavePolicy.effectiveThemeStyle(
                userStyle = ThemeStyle.GLASS,
                isPowerSave = true,
                disableGlassOnPowerSave = false
            )
        )
    }

    @Test
    fun powerSavePolicy_suppressesHdrAndRestoresAutomatically() {
        assertTrue(
            PowerSavePolicy.effectiveHdrEnabled(
                userHdrEnabled = true,
                isPowerSave = false,
                disableHdrOnPowerSave = true
            )
        )
        assertFalse(
            PowerSavePolicy.effectiveHdrEnabled(
                userHdrEnabled = true,
                isPowerSave = true,
                disableHdrOnPowerSave = true
            )
        )
        assertTrue(
            PowerSavePolicy.effectiveHdrEnabled(
                userHdrEnabled = true,
                isPowerSave = true,
                disableHdrOnPowerSave = false
            )
        )
        assertFalse(
            PowerSavePolicy.effectiveHdrEnabled(
                userHdrEnabled = false,
                isPowerSave = false,
                disableHdrOnPowerSave = true
            )
        )
    }

    // ---- 2. 独立网格列数持久化 ----

    @Test
    fun scopedGridColumns_roundTripAndIndependence() {
        val rawStr = ScopedGridColumnsCodec.encodeStringMap(
            mapOf(
                "portrait" to 3,
                "landscape" to 12,
                "outOfLow" to 1,
                "outOfHigh" to 25
            )
        )
        val decodedStr = ScopedGridColumnsCodec.decodeStringMap(rawStr)
        assertEquals(3, decodedStr["portrait"])
        assertEquals(12, decodedStr["landscape"])
        assertEquals(3, decodedStr["outOfLow"])
        assertEquals(12, decodedStr["outOfHigh"])
        assertNull(decodedStr["nonExistent"])

        val rawLong = ScopedGridColumnsCodec.encodeLongMap(mapOf(101L to 4, 202L to 9, 303L to 99))
        val decodedLong = ScopedGridColumnsCodec.decodeLongMap(rawLong)
        assertEquals(4, decodedLong[101L])
        assertEquals(9, decodedLong[202L])
        assertEquals(12, decodedLong[303L])

        // 容错坏数据
        val malformed = ScopedGridColumnsCodec.decodeStringMap(setOf("bad", "", "k1=abc", "k2=7", "=9"))
        assertEquals(mapOf("k2" to 7), malformed)
    }

    // ---- 3. 媒体库区间连选（「多选」按钮） ----

    @Test
    fun libraryRangeSelector_forwardReverseAndCrossSection() {
        val ordered = listOf(
            LibraryEntryKey.AlbumKey(1L),
            LibraryEntryKey.AlbumKey(2L),
            LibraryEntryKey.AlbumKey(3L),
            LibraryEntryKey.FolderKey(10L),
            LibraryEntryKey.FolderKey(20L),
            LibraryEntryKey.FolderKey(30L)
        )

        // 跨分区正向连选：Album(2) -> Folder(20)
        val forward = LibraryRangeSelector.computeClosedRange(
            ordered,
            LibraryEntryKey.AlbumKey(2L),
            LibraryEntryKey.FolderKey(20L)
        )
        assertEquals(
            listOf(
                LibraryEntryKey.AlbumKey(2L),
                LibraryEntryKey.AlbumKey(3L),
                LibraryEntryKey.FolderKey(10L),
                LibraryEntryKey.FolderKey(20L)
            ),
            forward
        )

        // 反向连选：Folder(30) -> Folder(10)
        val reverse = LibraryRangeSelector.computeClosedRange(
            ordered,
            LibraryEntryKey.FolderKey(30L),
            LibraryEntryKey.FolderKey(10L)
        )
        assertEquals(
            listOf(
                LibraryEntryKey.FolderKey(10L),
                LibraryEntryKey.FolderKey(20L),
                LibraryEntryKey.FolderKey(30L)
            ),
            reverse
        )

        // 缺失端点返回空列表
        assertTrue(
            LibraryRangeSelector.computeClosedRange(
                ordered,
                LibraryEntryKey.AlbumKey(999L),
                LibraryEntryKey.FolderKey(10L)
            ).isEmpty()
        )
    }

    // ---- 4. 搜索日期选择器 UTC ↔ 本地日界线 ----

    @Test
    fun searchDateBounds_convertsUtcPickerToLocalFullDayRange() {
        val zone = ZoneId.of("Asia/Shanghai")
        // Material3 DatePicker 返回 2025-05-12T00:00:00Z
        val utcMay12 = LocalDate.of(2025, 5, 12).atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli()
        val startLocal = SearchDateBounds.utcPickerToLocalStartOfDay(utcMay12, zone)
        val endLocal = SearchDateBounds.utcPickerToLocalEndOfDay(utcMay12, zone)

        val earlyMorning = LocalDateTime.of(2025, 5, 12, 0, 5, 0).atZone(zone).toInstant().toEpochMilli()
        val lateNight = LocalDateTime.of(2025, 5, 12, 23, 55, 0).atZone(zone).toInstant().toEpochMilli()
        val nextDay = LocalDateTime.of(2025, 5, 13, 0, 0, 0).atZone(zone).toInstant().toEpochMilli()

        assertTrue(earlyMorning in startLocal..endLocal)
        assertTrue(lateNight in startLocal..endLocal)
        assertFalse(nextDay in startLocal..endLocal)
        assertEquals(utcMay12, SearchDateBounds.localMillisToUtcPicker(lateNight, zone))
    }

    // ---- 5. 10 国语言星期解析 ----

    @Test
    fun searchQueryParser_recognizesWeekdaysAcrossAll10Languages() {
        // Friday across zh, en, fr, ru, es, ar, de, ja, ko, pt
        val fridays = listOf(
            "星期五", "周五", "礼拜五",
            "Friday", "fri",
            "vendredi", "ven",
            "пятница", "пт",
            "viernes", "vie",
            "الجمعة", "جمعة",
            "Freitag",
            "金曜日", "金曜",
            "금요일",
            "sexta-feira", "sexta"
        )
        fridays.forEach { token ->
            assertEquals("Expected FRIDAY for '$token'", DayOfWeek.FRIDAY, SearchQueryParser.parseWeekday(token))
        }

        // Sunday across multiple languages
        assertEquals(DayOfWeek.SUNDAY, SearchQueryParser.parseWeekday("星期天"))
        assertEquals(DayOfWeek.SUNDAY, SearchQueryParser.parseWeekday("星期日"))
        assertEquals(DayOfWeek.SUNDAY, SearchQueryParser.parseWeekday("Sunday"))
        assertEquals(DayOfWeek.SUNDAY, SearchQueryParser.parseWeekday("dimanche"))
        assertEquals(DayOfWeek.SUNDAY, SearchQueryParser.parseWeekday("воскресенье"))
        assertEquals(DayOfWeek.SUNDAY, SearchQueryParser.parseWeekday("domingo"))
        assertEquals(DayOfWeek.SUNDAY, SearchQueryParser.parseWeekday("الأحد"))
        assertEquals(DayOfWeek.SUNDAY, SearchQueryParser.parseWeekday("Sonntag"))
        assertEquals(DayOfWeek.SUNDAY, SearchQueryParser.parseWeekday("日曜日"))
        assertEquals(DayOfWeek.SUNDAY, SearchQueryParser.parseWeekday("일요일"))

        // 不误把常见短拉丁词当星期
        assertNull(SearchQueryParser.parseWeekday("fr"))
        assertNull(SearchQueryParser.parseWeekday("do"))
        assertNull(SearchQueryParser.parseWeekday("so"))
    }

    // ---- 6. `&` / `＆` 多条件组合搜索（星期 + AI 标签 + 年份 + 格式 + 文件名） ----

    @Test
    fun searchMatcher_combinesWeekdayAiTagsYearAndFormatWithAmpersand() {
        val zone = ZoneId.of("Asia/Shanghai")
        // 2025-05-09 是星期五；2025-05-10 是星期六；2024-05-10 是星期五
        val fri2025 = LocalDateTime.of(2025, 5, 9, 14, 30).atZone(zone).toInstant().toEpochMilli()
        val sat2025 = LocalDateTime.of(2025, 5, 10, 14, 30).atZone(zone).toInstant().toEpochMilli()
        val fri2024 = LocalDateTime.of(2024, 5, 10, 14, 30).atZone(zone).toInstant().toEpochMilli()

        val portraitFri2025 = SearchCandidate(
            uriString = "content://media/external/file/1",
            name = "DSC0001.JPEG",
            mime = "image/jpeg",
            bucketName = "Camera",
            relativePath = "DCIM/Camera/",
            timelineTime = fri2025
        )
        val landscapeFri2025 = SearchCandidate(
            uriString = "content://media/external/file/2",
            name = "IMG_0002.jpg",
            mime = "image/jpeg",
            bucketName = "Travel",
            relativePath = "Pictures/Travel/",
            timelineTime = fri2025
        )
        val portraitSat2025 = SearchCandidate(
            uriString = "content://media/external/file/3",
            name = "DSC0003.png",
            mime = "image/png",
            bucketName = "Camera",
            relativePath = "DCIM/Camera/",
            timelineTime = sat2025
        )
        val landscapeFri2024 = SearchCandidate(
            uriString = "content://media/external/file/4",
            name = "IMG_0004.jpg",
            mime = "image/jpeg",
            bucketName = "Travel",
            relativePath = "Pictures/Travel/",
            timelineTime = fri2024
        )

        val aiIndex = mapOf(
            "人像" to setOf(portraitFri2025.uriString, portraitSat2025.uriString),
            "风景" to setOf(landscapeFri2025.uriString, landscapeFri2024.uriString)
        )
        val aiResolver: (String) -> Set<String> = { token -> aiIndex[token].orEmpty() }

        // 1) 星期五&人像（含全角 ＆ 测试）
        val qFriPortrait = SearchQueryParser.parse("星期五＆人像", zone, aiResolver)
        assertTrue(SearchMatcher.matches(portraitFri2025, qFriPortrait, zone))
        assertFalse(SearchMatcher.matches(landscapeFri2025, qFriPortrait, zone))
        assertFalse(SearchMatcher.matches(portraitSat2025, qFriPortrait, zone))

        // 2) 2025&风景&jpg（文件名不含 2025，通过 timelineTime 年份 + AI 标签 + 格式同义词精准命中）
        val qYearSceneFmt = SearchQueryParser.parse("2025&风景&jpg", zone, aiResolver)
        assertTrue(SearchMatcher.matches(landscapeFri2025, qYearSceneFmt, zone))
        assertFalse(SearchMatcher.matches(landscapeFri2024, qYearSceneFmt, zone))
        assertFalse(SearchMatcher.matches(portraitFri2025, qYearSceneFmt, zone))

        // 3) jpg 格式同义词命中 .JPEG
        val qJpg = SearchQueryParser.parse("jpg&Camera", zone, aiResolver)
        assertTrue(SearchMatcher.matches(portraitFri2025, qJpg, zone))
        assertFalse(SearchMatcher.matches(portraitSat2025, qJpg, zone))

        // 4) 年月精确日期 token（2025年5月）
        val range = SearchQueryParser.parseDateRange("2025年5月", zone)
        assertNotNull(range)
        assertTrue(fri2025 in range!!)
        assertFalse(fri2024 in range)
    }

    // ---- 7. 2.4.2 媒体库文件夹列表视图下允许双指缩放调整「影集」和「我的组合」列数 ----

    @Test
    fun libraryPinchPolicy_enabledInBothGridAndListFolderViews() {
        // 文件夹方格视图 + 未多选：允许缩放
        assertTrue(LibraryPinchPolicy.isPinchEnabled(selectionActive = false, folderListView = false))
        // 文件夹列表视图 + 未多选：同样允许缩放以调整上方「我的组合」与「影集」列数（2.4.2 #1）
        assertTrue(LibraryPinchPolicy.isPinchEnabled(selectionActive = false, folderListView = true))
        // 媒体库多选模式：禁止缩放防误触
        assertFalse(LibraryPinchPolicy.isPinchEnabled(selectionActive = true, folderListView = false))
        assertFalse(LibraryPinchPolicy.isPinchEnabled(selectionActive = true, folderListView = true))

        // 列数严格限制在 2..4 列，且列表视图下文件夹行始终占满整行（maxLineSpan）
        assertEquals(2, LibraryPinchPolicy.clampColumns(1))
        assertEquals(3, LibraryPinchPolicy.clampColumns(3))
        assertEquals(4, LibraryPinchPolicy.clampColumns(6))
        assertEquals(4, LibraryPinchPolicy.folderRowSpan(folderListView = true, gridColumns = 4))
        assertEquals(3, LibraryPinchPolicy.folderRowSpan(folderListView = true, gridColumns = 3))
        assertEquals(1, LibraryPinchPolicy.folderRowSpan(folderListView = false, gridColumns = 4))
    }
}
