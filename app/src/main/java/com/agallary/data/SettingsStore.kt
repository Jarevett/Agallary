package com.agallary.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "agallary_settings")

/** 界面风格：毛玻璃（默认）/ 纯色（改版前的样子） */
enum class ThemeStyle { GLASS, SOLID }

/** 界面偏好。V1 只保留真正影响浏览体验的几项，不堆设置项。 */
data class AppPrefs(
    /** 0=跟随系统，1=浅色，2=深色 */
    val themeMode: Int = 0,
    /** 缺省（含老用户升级）即毛玻璃 */
    val themeStyle: ThemeStyle = ThemeStyle.GLASS,
    /** 降低特效：关闭实时模糊与装饰性动效 */
    val reduceEffects: Boolean = false,
    val gridColumns: Int = 3,
    /** 时间流是否显示视频 */
    val showVideos: Boolean = true,
    /** 是否按最新优先排序 */
    val newestFirst: Boolean = true,
    /** 全盘扫描：补充 MediaStore 未收录的媒体 */
    val fullScanEnabled: Boolean = false
)

class SettingsStore(private val context: Context) {

    private object Keys {
        val theme = intPreferencesKey("theme_mode")
        val themeStyle = stringPreferencesKey("theme_style")
        val reduceEffects = booleanPreferencesKey("reduce_effects")
        val columns = intPreferencesKey("grid_columns")
        val showVideos = booleanPreferencesKey("show_videos")
        val newest = booleanPreferencesKey("newest_first")
        val hiddenPin = stringPreferencesKey("hidden_pin_hash")
        val fullScan = booleanPreferencesKey("full_scan_enabled")
        /** PIN 连续输错次数与锁定截止时间（毫秒，System.currentTimeMillis）：进程被杀也不清零 */
        val pinFails = intPreferencesKey("hidden_pin_fails")
        val pinLockUntil = androidx.datastore.preferences.core.longPreferencesKey("hidden_pin_lock_until")
    }

    val flow: Flow<AppPrefs> = context.dataStore.data.map { p ->
        AppPrefs(
            themeMode = p[Keys.theme] ?: 0,
            themeStyle = runCatching { ThemeStyle.valueOf(p[Keys.themeStyle] ?: "GLASS") }.getOrDefault(ThemeStyle.GLASS),
            reduceEffects = p[Keys.reduceEffects] ?: false,
            gridColumns = (p[Keys.columns] ?: 3).coerceIn(3, 8),
            showVideos = p[Keys.showVideos] ?: true,
            newestFirst = p[Keys.newest] ?: true,
            fullScanEnabled = p[Keys.fullScan] ?: false
        )
    }

    suspend fun setThemeMode(mode: Int) = context.dataStore.edit { it[Keys.theme] = mode }
    suspend fun setThemeStyle(style: ThemeStyle) = context.dataStore.edit { it[Keys.themeStyle] = style.name }
    suspend fun setReduceEffects(on: Boolean) = context.dataStore.edit { it[Keys.reduceEffects] = on }
    suspend fun setGridColumns(n: Int) = context.dataStore.edit { it[Keys.columns] = n.coerceIn(3, 8) }
    suspend fun setShowVideos(on: Boolean) = context.dataStore.edit { it[Keys.showVideos] = on }
    suspend fun setNewestFirst(on: Boolean) = context.dataStore.edit { it[Keys.newest] = on }
    suspend fun setFullScanEnabled(on: Boolean) = context.dataStore.edit { it[Keys.fullScan] = on }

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
