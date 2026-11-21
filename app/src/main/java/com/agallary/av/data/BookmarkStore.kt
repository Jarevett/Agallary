package com.agallary.av.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.agallary.model.Bookmark
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

private val Context.bookmarkDataStore: DataStore<Preferences> by preferencesDataStore(name = "bookmarks")

/**
 * 书签存储。
 *
 * 用 JSON 数组整体存一个字符串：书签是小数据（最多几十条），
 * 一条条拆成 key 反而更难维护顺序、也更容易在并发写入时错乱。
 */
class BookmarkStore(private val context: Context) {

    private val KEY = stringPreferencesKey("items")

    val items: Flow<List<Bookmark>> = context.bookmarkDataStore.data
        .catch { e ->
            if (e is IOException) emit(androidx.datastore.preferences.core.emptyPreferences()) else throw e
        }
        .map { prefs -> decode(prefs[KEY]) }

    /** 加书签；已存在（同 uri）就更新进度，不重复插入 */
    suspend fun put(bookmark: Bookmark) {
        context.bookmarkDataStore.edit { prefs ->
            val list = decode(prefs[KEY]).toMutableList()
            val index = list.indexOfFirst { it.uri == bookmark.uri }
            if (index >= 0) {
                // 保留原添加时间，只更新进度与名字
                list[index] = bookmark.copy(addedAt = list[index].addedAt)
            } else {
                list.add(0, bookmark.copy(addedAt = System.currentTimeMillis()))
            }
            prefs[KEY] = encode(list)
        }
    }

    suspend fun remove(uri: String) {
        context.bookmarkDataStore.edit { prefs ->
            val list = decode(prefs[KEY]).filterNot { it.uri == uri }
            prefs[KEY] = encode(list)
        }
    }

    suspend fun clear() {
        context.bookmarkDataStore.edit { it[KEY] = "[]" }
    }

    private fun decode(raw: String?): List<Bookmark> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                Bookmark(
                    uri = o.optString("uri"),
                    displayName = o.optString("name"),
                    kind = o.optString("kind", "IMAGE"),
                    positionMs = o.optLong("pos", 0L),
                    durationMs = o.optLong("dur", 0L),
                    sizeBytes = o.optLong("size", 0L),
                    addedAt = o.optLong("at", 0L)
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun encode(list: List<Bookmark>): String {
        val array = JSONArray()
        list.forEach { b ->
            array.put(
                JSONObject().apply {
                    put("uri", b.uri)
                    put("name", b.displayName)
                    put("kind", b.kind)
                    put("pos", b.positionMs)
                    put("dur", b.durationMs)
                    put("size", b.sizeBytes)
                    put("at", b.addedAt)
                }
            )
        }
        return array.toString()
    }
}
