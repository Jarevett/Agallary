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

/** 界面偏好。V1 只保留真正影响浏览体验的几项，不堆设置项。 */
data class AppPrefs(
    /** 0=跟随系统，1=浅色，2=深色 */
    val themeMode: Int = 0,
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
        val columns = intPreferencesKey("grid_columns")
        val showVideos = booleanPreferencesKey("show_videos")
        val newest = booleanPreferencesKey("newest_first")
        val hiddenPin = stringPreferencesKey("hidden_pin_hash")
        val fullScan = booleanPreferencesKey("full_scan_enabled")
    }

    val flow: Flow<AppPrefs> = context.dataStore.data.map { p ->
        AppPrefs(
            themeMode = p[Keys.theme] ?: 0,
            gridColumns = (p[Keys.columns] ?: 3).coerceIn(3, 8),
            showVideos = p[Keys.showVideos] ?: true,
            newestFirst = p[Keys.newest] ?: true,
            fullScanEnabled = p[Keys.fullScan] ?: false
        )
    }

    suspend fun setThemeMode(mode: Int) = context.dataStore.edit { it[Keys.theme] = mode }
    suspend fun setGridColumns(n: Int) = context.dataStore.edit { it[Keys.columns] = n.coerceIn(2, 5) }
    suspend fun setShowVideos(on: Boolean) = context.dataStore.edit { it[Keys.showVideos] = on }
    suspend fun setNewestFirst(on: Boolean) = context.dataStore.edit { it[Keys.newest] = on }
    suspend fun setFullScanEnabled(on: Boolean) = context.dataStore.edit { it[Keys.fullScan] = on }

    suspend fun hiddenPinHash(): String? =
        context.dataStore.data.map { it[Keys.hiddenPin] }.firstOrNull()?.takeIf { it.isNotBlank() }

    suspend fun setHiddenPinHash(hash: String?) = context.dataStore.edit {
        if (hash == null) it.remove(Keys.hiddenPin) else it[Keys.hiddenPin] = hash
    }
}
