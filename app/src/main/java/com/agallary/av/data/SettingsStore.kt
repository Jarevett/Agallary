package com.agallary.av.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.agallary.model.AppSettings
import com.agallary.model.DecodeStrategy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "viewer_settings")

/**
 * 查看器的设置持久化（DataStore）。
 * 只存"怎么看图"相关的项：解码方式、HDR、历史记录、调试日志。
 */
class SettingsStore(private val context: Context) {

    private object Keys {
        val STRATEGY = stringPreferencesKey("decode_strategy")
        val VIDEO_DECODE = stringPreferencesKey("video_decode_mode")
        val SCREEN_ORIENTATION = stringPreferencesKey("screen_orientation")
        val HDR = booleanPreferencesKey("hdr_enabled")
        val FULL_RES = booleanPreferencesKey("full_resolution")
        val HISTORY = booleanPreferencesKey("history_enabled")
        val BOOKMARKS = booleanPreferencesKey("bookmarks_enabled")
        val MOTION_LOOP = booleanPreferencesKey("motion_photo_loop")
        val RESUME = booleanPreferencesKey("resume_playback")
        val DEBUG = booleanPreferencesKey("debug_logging")
        /** 历史默认改为关闭时，把以前悄悄记下的历史清掉一次 */
        val HISTORY_MIGRATED = booleanPreferencesKey("history_default_off_migrated")
    }

    val settings: Flow<AppSettings> = context.settingsDataStore.data
        .catch { e ->
            // 文件损坏时退回默认值，避免整页崩溃
            if (e is IOException) emit(androidx.datastore.preferences.core.emptyPreferences()) else throw e
        }
        .map { prefs ->
            AppSettings(
                strategy = runCatching {
                    DecodeStrategy.valueOf(prefs[Keys.STRATEGY] ?: DecodeStrategy.AUTO.name)
                }.getOrDefault(DecodeStrategy.AUTO),
                videoDecode = runCatching {
                    com.agallary.model.VideoDecodeMode.valueOf(
                        prefs[Keys.VIDEO_DECODE] ?: com.agallary.model.VideoDecodeMode.AUTO.name
                    )
                }.getOrDefault(com.agallary.model.VideoDecodeMode.AUTO),
                screenOrientation = runCatching {
                    com.agallary.model.ScreenOrientation.valueOf(
                        prefs[Keys.SCREEN_ORIENTATION] ?: com.agallary.model.ScreenOrientation.SYSTEM.name
                    )
                }.getOrDefault(com.agallary.model.ScreenOrientation.SYSTEM),
                hdrEnabled = prefs[Keys.HDR] ?: true,
                fullResolution = prefs[Keys.FULL_RES] ?: false,
                historyEnabled = prefs[Keys.HISTORY] ?: false,
                bookmarksEnabled = prefs[Keys.BOOKMARKS] ?: true,
                motionPhotoLoop = prefs[Keys.MOTION_LOOP] ?: false,
                resumePlayback = prefs[Keys.RESUME] ?: true,
                debugLogging = prefs[Keys.DEBUG] ?: com.agallary.BuildConfig.LOG_DEFAULT
            )
        }

    suspend fun setStrategy(value: DecodeStrategy) {
        context.settingsDataStore.edit { it[Keys.STRATEGY] = value.name }
    }

    suspend fun setVideoDecodeMode(value: com.agallary.model.VideoDecodeMode) {
        context.settingsDataStore.edit { it[Keys.VIDEO_DECODE] = value.name }
    }

    suspend fun setScreenOrientation(value: com.agallary.model.ScreenOrientation) {
        context.settingsDataStore.edit { it[Keys.SCREEN_ORIENTATION] = value.name }
    }

    suspend fun setHdrEnabled(value: Boolean) {
        context.settingsDataStore.edit { it[Keys.HDR] = value }
    }

    suspend fun setFullResolution(value: Boolean) {
        context.settingsDataStore.edit { it[Keys.FULL_RES] = value }
    }

    suspend fun setBookmarksEnabled(value: Boolean) {
        context.settingsDataStore.edit { it[Keys.BOOKMARKS] = value }
    }

    suspend fun setMotionPhotoLoop(value: Boolean) {
        context.settingsDataStore.edit { it[Keys.MOTION_LOOP] = value }
    }

    suspend fun setResumePlayback(value: Boolean) {
        context.settingsDataStore.edit { it[Keys.RESUME] = value }
    }

    /** 关闭历史时一并清空已有记录（需求⑦）：设置页直接调这里，不经过 AppViewModel 也要生效 */
    suspend fun setHistoryEnabled(value: Boolean) {
        context.settingsDataStore.edit { it[Keys.HISTORY] = value }
        if (!value) HistoryStore(context).clear()
    }

    /**
     * 一次性迁移：历史默认改为关闭。用户以前没有主动设置过（键不存在）的话，旧版本默认开着记下的
     * 历史（含隐藏相册里的文件名）清掉；用户明确打开过的保留。
     */
    suspend fun migrateHistoryDefaultOnce() {
        var clear = false
        context.settingsDataStore.edit {
            if (it[Keys.HISTORY_MIGRATED] != true) {
                clear = it[Keys.HISTORY] == null
                it[Keys.HISTORY_MIGRATED] = true
            }
        }
        if (clear) HistoryStore(context).clear()
    }

    suspend fun setDebugLogging(value: Boolean) {
        context.settingsDataStore.edit { it[Keys.DEBUG] = value }
    }
}
