package com.agallary.av.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

private val Context.resumeDataStore: DataStore<Preferences> by preferencesDataStore(name = "playback_resume")

/**
 * 视频/音频的「播放进度记忆」（与书签是两回事）。
 *
 * 书签是用户显式收藏、会出现在首页；这里是自动的、静默的，只为了"下次接着看"。
 * 按最近使用排序，最多 50 条，超出就丢最旧的。
 */
class ResumeStore(private val context: Context) {

    private companion object {
        val KEY = stringPreferencesKey("resume_list")
        const val MAX_COUNT = 50
        /** 太靠前（片头）或太靠后（片尾字幕）都不值得记 */
        const val MIN_POSITION_MS = 3_000L
        const val END_TOLERANCE_MS = 5_000L
    }

    val positions: Flow<Map<String, Long>> = context.resumeDataStore.data
        .catch { e ->
            if (e is IOException) emit(androidx.datastore.preferences.core.emptyPreferences()) else throw e
        }
        .map { prefs -> decode(prefs[KEY]).associate { it.first to it.second } }

    /**
     * 记录进度。[positionMs] 落在片头或片尾时直接清掉记录（下次从头开始）。
     */
    suspend fun save(uri: String, positionMs: Long, durationMs: Long) {
        context.resumeDataStore.edit { prefs ->
            val list = decode(prefs[KEY]).filterNot { it.first == uri }.toMutableList()
            val keep = positionMs >= MIN_POSITION_MS &&
                (durationMs <= 0 || positionMs <= durationMs - END_TOLERANCE_MS)
            if (keep) list.add(0, uri to positionMs)
            prefs[KEY] = encode(list.take(MAX_COUNT))
        }
    }

    suspend fun clear(uri: String) {
        context.resumeDataStore.edit { prefs ->
            prefs[KEY] = encode(decode(prefs[KEY]).filterNot { it.first == uri })
        }
    }

    suspend fun clearAll() {
        context.resumeDataStore.edit { it[KEY] = "[]" }
    }

    private fun decode(raw: String?): List<Pair<String, Long>> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val u = o.optString("u")
                if (u.isEmpty()) null else u to o.optLong("p", 0L)
            }
        }.getOrDefault(emptyList())
    }

    private fun encode(list: List<Pair<String, Long>>): String {
        val arr = JSONArray()
        list.forEach { (u, p) ->
            arr.put(JSONObject().apply {
                put("u", u)
                put("p", p)
            })
        }
        return arr.toString()
    }
}
