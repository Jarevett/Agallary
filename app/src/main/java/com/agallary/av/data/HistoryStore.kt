package com.agallary.av.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.agallary.model.RecentItem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

private val Context.historyDataStore: DataStore<Preferences> by preferencesDataStore(name = "recent_history")

/**
 * 最近打开记录（需求⑦）。
 * 只存本地 JSON（最多 10 条），不上传、不联网。
 */
class HistoryStore(private val context: Context) {

    private companion object {
        val KEY_LIST = stringPreferencesKey("recent_list")
        const val MAX_COUNT = 10
    }

    val items: Flow<List<RecentItem>> = context.historyDataStore.data
        .catch { e -> if (e is IOException) emit(androidx.datastore.preferences.core.emptyPreferences()) else throw e }
        .map { prefs -> decode(prefs[KEY_LIST] ?: "[]") }

    private fun decode(json: String): List<RecentItem> = runCatching {
        val arr = JSONArray(json)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            RecentItem(
                uri = o.optString("uri"),
                displayName = o.optString("name"),
                width = o.optInt("w"),
                height = o.optInt("h"),
                sizeBytes = o.optLong("size"),
                timestamp = o.optLong("ts"),
                badge = o.optString("badge")
            )
        }
    }.getOrDefault(emptyList())

    private fun encode(list: List<RecentItem>): String {
        val arr = JSONArray()
        list.forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("uri", item.uri)
                    put("name", item.displayName)
                    put("w", item.width)
                    put("h", item.height)
                    put("size", item.sizeBytes)
                    put("ts", item.timestamp)
                    put("badge", item.badge)
                }
            )
        }
        return arr.toString()
    }

    /** 插入或更新一条记录（同一 URI 会移到最前，不产生重复） */
    suspend fun push(item: RecentItem) {
        context.historyDataStore.edit { prefs ->
            val current = decode(prefs[KEY_LIST] ?: "[]")
            val merged = buildList {
                add(item)
                addAll(current.filterNot { it.uri == item.uri })
            }.take(MAX_COUNT)
            prefs[KEY_LIST] = encode(merged)
        }
    }

    suspend fun remove(uri: String) {
        context.historyDataStore.edit { prefs ->
            val current = decode(prefs[KEY_LIST] ?: "[]")
            prefs[KEY_LIST] = encode(current.filterNot { it.uri == uri })
        }
    }

    suspend fun clear() {
        context.historyDataStore.edit { it[KEY_LIST] = "[]" }
    }
}
