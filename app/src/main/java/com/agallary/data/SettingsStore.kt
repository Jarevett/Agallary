package com.agallary.data

import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.Immutable
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "agallary_settings")

/** 界面风格：毛玻璃（实时模糊，默认）/ 透明（半透明玻璃质感，无实时模糊）/ 纯色（不透明纯色） */
enum class ThemeStyle { GLASS, TRANSPARENT, SOLID }

/**
 * 省电模式自动联动纯算法策略（2.4.0，纯 JVM 可单测）：
 * 仅在生效层临时关闭 HDR 或将毛玻璃切为透明，绝不覆写用户原始设置值；退出省电模式立即恢复。
 */
object PowerSavePolicy {
    fun effectiveThemeStyle(
        userStyle: ThemeStyle,
        isPowerSave: Boolean,
        disableGlassOnPowerSave: Boolean
    ): ThemeStyle = if (isPowerSave && disableGlassOnPowerSave && userStyle == ThemeStyle.GLASS) {
        ThemeStyle.TRANSPARENT
    } else {
        userStyle
    }

    fun shouldSuppressGlassBlur(
        userStyle: ThemeStyle,
        isPowerSave: Boolean,
        disableGlassOnPowerSave: Boolean
    ): Boolean = isPowerSave && disableGlassOnPowerSave && userStyle == ThemeStyle.GLASS

    fun effectiveHdrEnabled(
        userHdrEnabled: Boolean,
        isPowerSave: Boolean,
        disableHdrOnPowerSave: Boolean
    ): Boolean = userHdrEnabled && !(isPowerSave && disableHdrOnPowerSave)
}

/** 独立作用域网格列数编码器（2.4.0：各文件夹、各组合、各影集独立持久化，零 JSON 依赖） */
object ScopedGridColumnsCodec {
    fun decodeLongMap(raw: Set<String>?, min: Int = 3, max: Int = 12): Map<Long, Int> {
        if (raw.isNullOrEmpty()) return emptyMap()
        val out = LinkedHashMap<Long, Int>(raw.size)
        for (entry in raw) {
            val sep = entry.indexOf('=')
            if (sep <= 0 || sep >= entry.lastIndex) continue
            val k = entry.substring(0, sep).toLongOrNull() ?: continue
            val v = entry.substring(sep + 1).toIntOrNull() ?: continue
            out[k] = v.coerceIn(min, max)
        }
        return out
    }

    fun encodeLongMap(map: Map<Long, Int>, min: Int = 3, max: Int = 12): Set<String> =
        map.entries.mapTo(LinkedHashSet(map.size)) { (k, v) -> "$k=${v.coerceIn(min, max)}" }

    fun decodeStringMap(raw: Set<String>?, min: Int = 3, max: Int = 12): Map<String, Int> {
        if (raw.isNullOrEmpty()) return emptyMap()
        val out = LinkedHashMap<String, Int>(raw.size)
        for (entry in raw) {
            val sep = entry.lastIndexOf('=')
            if (sep <= 0 || sep >= entry.lastIndex) continue
            val k = entry.substring(0, sep)
            val v = entry.substring(sep + 1).toIntOrNull() ?: continue
            if (k.isNotEmpty()) out[k] = v.coerceIn(min, max)
        }
        return out
    }

    fun encodeStringMap(map: Map<String, Int>, min: Int = 3, max: Int = 12): Set<String> =
        map.entries.mapTo(LinkedHashSet(map.size)) { (k, v) -> "$k=${v.coerceIn(min, max)}" }
}

/**
 * 竖屏 / 横屏网格列数策略（2.5.0，纯 JVM 可单测）：
 * - 竖屏保持原范围：明细网格 3..12 列（>=9 紧凑/按月分组），媒体库主页 2..4 列（>=3 紧凑卡片）；
 * - 横屏列数严格翻倍（2x）：明细网格 6..24 列（>=18 紧凑/按月分组），媒体库主页 4..8 列（>=6 紧凑卡片）；
 * - 横屏独立持久化列数未显式调整前默认按 `portrait * 2` 自动映射，互不覆盖。
 */
object GridColumnPolicy {
    const val DETAIL_MIN_PORTRAIT = 3
    const val DETAIL_MAX_PORTRAIT = 12
    const val DETAIL_DEFAULT_PORTRAIT = 3
    const val DETAIL_COMPACT_THRESHOLD_PORTRAIT = 9

    const val DETAIL_MIN_LANDSCAPE = 6
    const val DETAIL_MAX_LANDSCAPE = 24
    const val DETAIL_DEFAULT_LANDSCAPE = 6
    const val DETAIL_COMPACT_THRESHOLD_LANDSCAPE = 18

    const val LIBRARY_MIN_PORTRAIT = 2
    const val LIBRARY_MAX_PORTRAIT = 4
    const val LIBRARY_DEFAULT_PORTRAIT = 2
    const val LIBRARY_COMPACT_THRESHOLD_PORTRAIT = 3

    const val LIBRARY_MIN_LANDSCAPE = 4
    const val LIBRARY_MAX_LANDSCAPE = 8
    const val LIBRARY_DEFAULT_LANDSCAPE = 4
    const val LIBRARY_COMPACT_THRESHOLD_LANDSCAPE = 6

    fun isLandscape(orientation: Int, screenWidthDp: Int, screenHeightDp: Int): Boolean =
        orientation == Configuration.ORIENTATION_LANDSCAPE ||
            (orientation != Configuration.ORIENTATION_PORTRAIT && screenWidthDp > screenHeightDp)

    fun detailMin(isLandscape: Boolean): Int =
        if (isLandscape) DETAIL_MIN_LANDSCAPE else DETAIL_MIN_PORTRAIT

    fun detailMax(isLandscape: Boolean): Int =
        if (isLandscape) DETAIL_MAX_LANDSCAPE else DETAIL_MAX_PORTRAIT

    fun clampDetailColumns(columns: Int, isLandscape: Boolean): Int =
        columns.coerceIn(detailMin(isLandscape), detailMax(isLandscape))

    fun resolveDetailColumns(
        portraitColumns: Int,
        landscapeOverride: Int?,
        isLandscape: Boolean
    ): Int {
        val portrait = portraitColumns.coerceIn(DETAIL_MIN_PORTRAIT, DETAIL_MAX_PORTRAIT)
        if (!isLandscape) return portrait
        return (landscapeOverride ?: (portrait * 2)).coerceIn(DETAIL_MIN_LANDSCAPE, DETAIL_MAX_LANDSCAPE)
    }

    fun isCompactDetailColumns(columns: Int, isLandscape: Boolean): Boolean =
        columns >= if (isLandscape) DETAIL_COMPACT_THRESHOLD_LANDSCAPE else DETAIL_COMPACT_THRESHOLD_PORTRAIT

    fun shouldGroupByMonth(columns: Int, isLandscape: Boolean): Boolean =
        isCompactDetailColumns(columns, isLandscape)

    fun libraryMin(isLandscape: Boolean): Int =
        if (isLandscape) LIBRARY_MIN_LANDSCAPE else LIBRARY_MIN_PORTRAIT

    fun libraryMax(isLandscape: Boolean): Int =
        if (isLandscape) LIBRARY_MAX_LANDSCAPE else LIBRARY_MAX_PORTRAIT

    fun clampLibraryColumns(columns: Int, isLandscape: Boolean): Int =
        columns.coerceIn(libraryMin(isLandscape), libraryMax(isLandscape))

    fun resolveLibraryColumns(
        portraitColumns: Int,
        landscapeOverride: Int?,
        isLandscape: Boolean
    ): Int {
        val portrait = portraitColumns.coerceIn(LIBRARY_MIN_PORTRAIT, LIBRARY_MAX_PORTRAIT)
        if (!isLandscape) return portrait
        return (landscapeOverride ?: (portrait * 2)).coerceIn(LIBRARY_MIN_LANDSCAPE, LIBRARY_MAX_LANDSCAPE)
    }

    fun isCompactLibraryColumns(columns: Int, isLandscape: Boolean): Boolean =
        columns >= if (isLandscape) LIBRARY_COMPACT_THRESHOLD_LANDSCAPE else LIBRARY_COMPACT_THRESHOLD_PORTRAIT
}

/** 界面偏好。V1 只保留真正影响浏览体验的几项，不堆设置项。 */
@Immutable
data class AppPrefs(
    /** 0=跟随系统，1=浅色，2=深色 */
    val themeMode: Int = 0,
    /** 缺省（含老用户升级）即毛玻璃；老版本勾选过降低特效的自动平滑迁移至透明 */
    val themeStyle: ThemeStyle = ThemeStyle.GLASS,
    /** 生效层临时降级标记（2.4.0：省电模式自动关闭毛玻璃时由 ViewModel 动态计算为 true，绝不改写 themeStyle） */
    val reduceEffects: Boolean = false,
    /** 时间轴网格列数（3–12，独立保存） */
    val gridColumns: Int = 3,
    /** 媒体库外层方格视图列数（2.3.0：支持 2–4 列双指缩放，默认 2 列，独立保存） */
    val libraryGridColumns: Int = 2,
    /** 各文件夹详情页独立列数（bucketId -> 3..12，2.4.0） */
    val folderGridColumns: Map<Long, Int> = emptyMap(),
    /** 各「我的组合」详情页独立列数（albumId -> 3..12，2.4.0） */
    val albumGridColumns: Map<Long, Int> = emptyMap(),
    /** 「书签」详情页独立列数（3–12，2.4.0） */
    val bookmarksGridColumns: Int = 3,
    /** 各 AI「影集」详情页独立列数（tagId -> 3..12，2.4.0） */
    val smartAlbumGridColumns: Map<String, Int> = emptyMap(),
    /** 搜索结果网格独立列数（3–12，2.4.0） */
    val searchGridColumns: Int = 3,
    /** 横屏时间轴独立列数（6–24，未设置时自动按竖屏 2 倍映射） */
    val landscapeGridColumns: Int? = null,
    /** 横屏媒体库外层方格视图独立列数（4–8，未设置时自动按竖屏 2 倍映射） */
    val landscapeLibraryGridColumns: Int? = null,
    /** 横屏各文件夹详情页独立列数（bucketId -> 6..24） */
    val landscapeFolderGridColumns: Map<Long, Int> = emptyMap(),
    /** 横屏各「我的组合」详情页独立列数（albumId -> 6..24） */
    val landscapeAlbumGridColumns: Map<Long, Int> = emptyMap(),
    /** 横屏「书签」详情页独立列数（6–24） */
    val landscapeBookmarksGridColumns: Int? = null,
    /** 横屏各 AI「影集」详情页独立列数（tagId -> 6..24） */
    val landscapeSmartAlbumGridColumns: Map<String, Int> = emptyMap(),
    /** 横屏搜索结果网格独立列数（6–24） */
    val landscapeSearchGridColumns: Int? = null,
    /** 省电模式自动关闭 HDR 显示（2.4.0，默认打开） */
    val powerSaveDisableHdr: Boolean = true,
    /** 省电模式自动关闭毛玻璃切换为透明（2.4.0，默认打开） */
    val powerSaveDisableGlass: Boolean = true,
    /** 时间流是否显示视频 */
    val showVideos: Boolean = true,
    /** 时间轴是否显示音频（默认开启，第二轮需求 #1） */
    val showAudioInTimeline: Boolean = true,
    /** 是否按最新优先排序 */
    val newestFirst: Boolean = true,
    /** 全盘扫描排除的文件夹路径集合（需求 #8） */
    val excludedFolders: Set<String> = emptySet(),
    /** 文件夹媒体库展示模式：false=网格卡片视图，true=文件夹列表视图（需求 #14） */
    val folderViewList: Boolean = false,
    /** 所有视频切到后台或息屏时不停止播放（1.7.3，默认关闭） */
    val backgroundVideoPlay: Boolean = false,
    /** 应用界面语言（2.1.0）：""=跟随系统，"zh"/"en"/"fr"/"ru"/"es"/"ar"/"de"/"ja"/"ko"/"pt" */
    val appLanguage: String = ""
) {
    fun columnsForFolder(bucketId: Long): Int = (folderGridColumns[bucketId] ?: 3).coerceIn(3, 12)
    fun columnsForAlbum(albumId: Long): Int = (albumGridColumns[albumId] ?: 3).coerceIn(3, 12)
    fun columnsForSmartAlbum(tagId: String): Int = (smartAlbumGridColumns[tagId] ?: 3).coerceIn(3, 12)

    fun effectiveGridColumns(isLandscape: Boolean): Int =
        GridColumnPolicy.resolveDetailColumns(gridColumns, landscapeGridColumns, isLandscape)

    fun effectiveLibraryGridColumns(isLandscape: Boolean): Int =
        GridColumnPolicy.resolveLibraryColumns(libraryGridColumns, landscapeLibraryGridColumns, isLandscape)

    fun columnsForFolder(bucketId: Long, isLandscape: Boolean): Int =
        GridColumnPolicy.resolveDetailColumns(columnsForFolder(bucketId), landscapeFolderGridColumns[bucketId], isLandscape)

    fun columnsForAlbum(albumId: Long, isLandscape: Boolean): Int =
        GridColumnPolicy.resolveDetailColumns(columnsForAlbum(albumId), landscapeAlbumGridColumns[albumId], isLandscape)

    fun columnsForBookmarks(isLandscape: Boolean): Int =
        GridColumnPolicy.resolveDetailColumns(bookmarksGridColumns, landscapeBookmarksGridColumns, isLandscape)

    fun columnsForSmartAlbum(tagId: String, isLandscape: Boolean): Int =
        GridColumnPolicy.resolveDetailColumns(columnsForSmartAlbum(tagId), landscapeSmartAlbumGridColumns[tagId], isLandscape)

    fun columnsForSearch(isLandscape: Boolean): Int =
        GridColumnPolicy.resolveDetailColumns(searchGridColumns, landscapeSearchGridColumns, isLandscape)
}

class SettingsStore(private val context: Context) {

    private object Keys {
        val theme = intPreferencesKey("theme_mode")
        val themeStyle = stringPreferencesKey("theme_style")
        val reduceEffects = booleanPreferencesKey("reduce_effects")
        val columns = intPreferencesKey("grid_columns")
        val libraryColumns = intPreferencesKey("library_grid_columns")
        val folderColumns = stringSetPreferencesKey("folder_grid_columns_v240")
        val albumColumns = stringSetPreferencesKey("album_grid_columns_v240")
        val bookmarksColumns = intPreferencesKey("bookmarks_grid_columns_v240")
        val smartAlbumColumns = stringSetPreferencesKey("smart_album_grid_columns_v240")
        val searchColumns = intPreferencesKey("search_grid_columns_v240")
        val landscapeColumns = intPreferencesKey("grid_columns_landscape_v250")
        val landscapeLibraryColumns = intPreferencesKey("library_grid_columns_landscape_v250")
        val landscapeFolderColumns = stringSetPreferencesKey("folder_grid_columns_landscape_v250")
        val landscapeAlbumColumns = stringSetPreferencesKey("album_grid_columns_landscape_v250")
        val landscapeBookmarksColumns = intPreferencesKey("bookmarks_grid_columns_landscape_v250")
        val landscapeSmartAlbumColumns = stringSetPreferencesKey("smart_album_grid_columns_landscape_v250")
        val landscapeSearchColumns = intPreferencesKey("search_grid_columns_landscape_v250")
        val powerSaveDisableHdr = booleanPreferencesKey("power_save_disable_hdr")
        val powerSaveDisableGlass = booleanPreferencesKey("power_save_disable_glass")
        val showVideos = booleanPreferencesKey("show_videos")
        val showAudioInTimeline = booleanPreferencesKey("show_audio_in_timeline")
        val newest = booleanPreferencesKey("newest_first")
        val hiddenPin = stringPreferencesKey("hidden_pin_hash")
        val excludedFolders = stringSetPreferencesKey("full_scan_excluded_folders")
        val folderViewList = booleanPreferencesKey("folder_view_list")
        val backgroundVideoPlay = booleanPreferencesKey("background_video_play")
        val appLanguage = stringPreferencesKey("app_language")
        /** PIN 连续输错次数与锁定截止时间（毫秒，System.currentTimeMillis）：进程被杀也不清零 */
        val pinFails = intPreferencesKey("hidden_pin_fails")
        val pinLockUntil = androidx.datastore.preferences.core.longPreferencesKey("hidden_pin_lock_until")
    }

    val flow: Flow<AppPrefs> = context.dataStore.data.map { p ->
        val rawStyle = p[Keys.themeStyle]
        val legacyReduce = p[Keys.reduceEffects] ?: false
        val parsed = runCatching { ThemeStyle.valueOf(rawStyle ?: "GLASS") }.getOrDefault(ThemeStyle.GLASS)
        val migratedStyle = if (parsed == ThemeStyle.GLASS && legacyReduce) ThemeStyle.TRANSPARENT else parsed
        AppPrefs(
            themeMode = p[Keys.theme] ?: 0,
            themeStyle = migratedStyle,
            reduceEffects = false,
            gridColumns = (p[Keys.columns] ?: 3).coerceIn(3, 12),
            libraryGridColumns = (p[Keys.libraryColumns] ?: 2).coerceIn(2, 4),
            folderGridColumns = ScopedGridColumnsCodec.decodeLongMap(p[Keys.folderColumns]),
            albumGridColumns = ScopedGridColumnsCodec.decodeLongMap(p[Keys.albumColumns]),
            bookmarksGridColumns = (p[Keys.bookmarksColumns] ?: 3).coerceIn(3, 12),
            smartAlbumGridColumns = ScopedGridColumnsCodec.decodeStringMap(p[Keys.smartAlbumColumns]),
            searchGridColumns = (p[Keys.searchColumns] ?: 3).coerceIn(3, 12),
            landscapeGridColumns = p[Keys.landscapeColumns]?.coerceIn(6, 24),
            landscapeLibraryGridColumns = p[Keys.landscapeLibraryColumns]?.coerceIn(4, 8),
            landscapeFolderGridColumns = ScopedGridColumnsCodec.decodeLongMap(p[Keys.landscapeFolderColumns], min = 6, max = 24),
            landscapeAlbumGridColumns = ScopedGridColumnsCodec.decodeLongMap(p[Keys.landscapeAlbumColumns], min = 6, max = 24),
            landscapeBookmarksGridColumns = p[Keys.landscapeBookmarksColumns]?.coerceIn(6, 24),
            landscapeSmartAlbumGridColumns = ScopedGridColumnsCodec.decodeStringMap(p[Keys.landscapeSmartAlbumColumns], min = 6, max = 24),
            landscapeSearchGridColumns = p[Keys.landscapeSearchColumns]?.coerceIn(6, 24),
            powerSaveDisableHdr = p[Keys.powerSaveDisableHdr] ?: true,
            powerSaveDisableGlass = p[Keys.powerSaveDisableGlass] ?: true,
            showVideos = p[Keys.showVideos] ?: true,
            showAudioInTimeline = p[Keys.showAudioInTimeline] ?: true,
            newestFirst = p[Keys.newest] ?: true,
            excludedFolders = p[Keys.excludedFolders] ?: emptySet(),
            folderViewList = p[Keys.folderViewList] ?: false,
            backgroundVideoPlay = p[Keys.backgroundVideoPlay] ?: false,
            appLanguage = p[Keys.appLanguage] ?: ""
        )
    }

    /** 独立订阅视频后台与息屏继续播放开关，供 PlayerScreen 直接观察 */
    val backgroundVideoPlayFlow: Flow<Boolean> =
        context.dataStore.data.map { it[Keys.backgroundVideoPlay] ?: false }

    suspend fun backgroundVideoPlay(): Boolean =
        backgroundVideoPlayFlow.firstOrNull() ?: false

    suspend fun setThemeMode(mode: Int) = context.dataStore.edit { it[Keys.theme] = mode }
    suspend fun setThemeStyle(style: ThemeStyle) = context.dataStore.edit {
        it[Keys.themeStyle] = style.name
        it[Keys.reduceEffects] = false
    }
    suspend fun setReduceEffects(on: Boolean) = context.dataStore.edit {
        it[Keys.reduceEffects] = on
        if (on && (it[Keys.themeStyle] == null || it[Keys.themeStyle] == ThemeStyle.GLASS.name)) {
            it[Keys.themeStyle] = ThemeStyle.TRANSPARENT.name
        }
    }
    suspend fun setGridColumns(n: Int) = context.dataStore.edit { it[Keys.columns] = n.coerceIn(3, 12) }
    suspend fun setLibraryGridColumns(n: Int) = context.dataStore.edit { it[Keys.libraryColumns] = n.coerceIn(2, 4) }
    suspend fun setFolderGridColumns(bucketId: Long, n: Int) = context.dataStore.edit { p ->
        val cur = ScopedGridColumnsCodec.decodeLongMap(p[Keys.folderColumns]).toMutableMap()
        cur[bucketId] = n.coerceIn(3, 12)
        p[Keys.folderColumns] = ScopedGridColumnsCodec.encodeLongMap(cur)
    }
    suspend fun setAlbumGridColumns(albumId: Long, n: Int) = context.dataStore.edit { p ->
        val cur = ScopedGridColumnsCodec.decodeLongMap(p[Keys.albumColumns]).toMutableMap()
        cur[albumId] = n.coerceIn(3, 12)
        p[Keys.albumColumns] = ScopedGridColumnsCodec.encodeLongMap(cur)
    }
    suspend fun setBookmarksGridColumns(n: Int) = context.dataStore.edit { it[Keys.bookmarksColumns] = n.coerceIn(3, 12) }
    suspend fun setSmartAlbumGridColumns(tagId: String, n: Int) = context.dataStore.edit { p ->
        val clean = tagId.trim()
        if (clean.isNotEmpty()) {
            val cur = ScopedGridColumnsCodec.decodeStringMap(p[Keys.smartAlbumColumns]).toMutableMap()
            cur[clean] = n.coerceIn(3, 12)
            p[Keys.smartAlbumColumns] = ScopedGridColumnsCodec.encodeStringMap(cur)
        }
    }
    suspend fun setSearchGridColumns(n: Int) = context.dataStore.edit { it[Keys.searchColumns] = n.coerceIn(3, 12) }
    suspend fun setLandscapeGridColumns(n: Int) = context.dataStore.edit { it[Keys.landscapeColumns] = n.coerceIn(6, 24) }
    suspend fun setLandscapeLibraryGridColumns(n: Int) = context.dataStore.edit { it[Keys.landscapeLibraryColumns] = n.coerceIn(4, 8) }
    suspend fun setLandscapeFolderGridColumns(bucketId: Long, n: Int) = context.dataStore.edit { p ->
        val cur = ScopedGridColumnsCodec.decodeLongMap(p[Keys.landscapeFolderColumns], min = 6, max = 24).toMutableMap()
        cur[bucketId] = n.coerceIn(6, 24)
        p[Keys.landscapeFolderColumns] = ScopedGridColumnsCodec.encodeLongMap(cur, min = 6, max = 24)
    }
    suspend fun setLandscapeAlbumGridColumns(albumId: Long, n: Int) = context.dataStore.edit { p ->
        val cur = ScopedGridColumnsCodec.decodeLongMap(p[Keys.landscapeAlbumColumns], min = 6, max = 24).toMutableMap()
        cur[albumId] = n.coerceIn(6, 24)
        p[Keys.landscapeAlbumColumns] = ScopedGridColumnsCodec.encodeLongMap(cur, min = 6, max = 24)
    }
    suspend fun setLandscapeBookmarksGridColumns(n: Int) = context.dataStore.edit { it[Keys.landscapeBookmarksColumns] = n.coerceIn(6, 24) }
    suspend fun setLandscapeSmartAlbumGridColumns(tagId: String, n: Int) = context.dataStore.edit { p ->
        val clean = tagId.trim()
        if (clean.isNotEmpty()) {
            val cur = ScopedGridColumnsCodec.decodeStringMap(p[Keys.landscapeSmartAlbumColumns], min = 6, max = 24).toMutableMap()
            cur[clean] = n.coerceIn(6, 24)
            p[Keys.landscapeSmartAlbumColumns] = ScopedGridColumnsCodec.encodeStringMap(cur, min = 6, max = 24)
        }
    }
    suspend fun setLandscapeSearchGridColumns(n: Int) = context.dataStore.edit { it[Keys.landscapeSearchColumns] = n.coerceIn(6, 24) }
    suspend fun setPowerSaveDisableHdr(on: Boolean) = context.dataStore.edit { it[Keys.powerSaveDisableHdr] = on }
    suspend fun setPowerSaveDisableGlass(on: Boolean) = context.dataStore.edit { it[Keys.powerSaveDisableGlass] = on }
    suspend fun setShowVideos(on: Boolean) = context.dataStore.edit { it[Keys.showVideos] = on }
    suspend fun setShowAudioInTimeline(on: Boolean) = context.dataStore.edit { it[Keys.showAudioInTimeline] = on }
    suspend fun setNewestFirst(on: Boolean) = context.dataStore.edit { it[Keys.newest] = on }
    suspend fun setFolderViewList(isList: Boolean) = context.dataStore.edit { it[Keys.folderViewList] = isList }
    suspend fun setBackgroundVideoPlay(enabled: Boolean) = context.dataStore.edit {
        it[Keys.backgroundVideoPlay] = enabled
    }
    suspend fun setAppLanguage(tag: String) = context.dataStore.edit {
        it[Keys.appLanguage] = tag.trim()
    }

    suspend fun addExcludedFolder(path: String) = context.dataStore.edit { prefs ->
        val clean = path.trim().trimEnd('/')
        if (clean.isNotEmpty()) {
            prefs[Keys.excludedFolders] = (prefs[Keys.excludedFolders] ?: emptySet()) + clean
        }
    }

    suspend fun removeExcludedFolder(path: String) = context.dataStore.edit { prefs ->
        val cur = prefs[Keys.excludedFolders] ?: emptySet()
        prefs[Keys.excludedFolders] = cur - path
    }

    suspend fun hiddenPinHash(): String? =
        context.dataStore.data.map { it[Keys.hiddenPin] }.firstOrNull()?.takeIf { it.isNotBlank() }

    suspend fun setHiddenPinHash(hash: String?) = context.dataStore.edit {
        if (hash == null) it.remove(Keys.hiddenPin) else it[Keys.hiddenPin] = hash
    }

    /** (连续失败次数, 锁定截止时间) */
    suspend fun pinGuard(): Pair<Int, Long> =
        context.dataStore.data.map { (it[Keys.pinFails] ?: 0) to (it[Keys.pinLockUntil] ?: 0L) }.firstOrNull() ?: (0 to 0L)

    suspend fun setPinGuard(fails: Int, lockUntil: Long) = context.dataStore.edit {
        it[Keys.pinFails] = fails
        it[Keys.pinLockUntil] = lockUntil
    }
}
