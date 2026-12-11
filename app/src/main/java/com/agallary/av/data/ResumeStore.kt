package com.agallary.av.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.agallary.util.AppLog
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

private val Context.resumeDataStore: DataStore<Preferences> by preferencesDataStore(name = "playback_resume")

/**
 * 播放进度记忆纯策略（支持 JVM 单元测试，需求 #6）。
 *
 * - 常规长视频（≥30s）：保留 `[3s, duration - 5s]`；
 * - 短视频 / 测试样片（如 5–20s 杜比视界片段）：按比例自适应头尾容差（最小 1s），确保短片同样能准确记忆与恢复；
 * - 播放器内部管线重建（如杜比视界 Profile 5 切换 GLES 着色器、10-bit HEVC 切软解、FFmpeg 容器切换）时，
 *   保留已恢复或最后已知位置，绝不用瞬态 0ms 覆写持久记录。
 */
internal object ResumePolicy {
    const val DEFAULT_MIN_POSITION_MS = 3_000L
    const val DEFAULT_END_TOLERANCE_MS = 5_000L
    const val MIN_ADAPTIVE_MS = 1_000L

    fun shouldKeep(positionMs: Long, durationMs: Long): Boolean {
        if (positionMs < MIN_ADAPTIVE_MS) return false
        if (durationMs <= 0L) return positionMs >= 2_000L
        val minPos = minOf(DEFAULT_MIN_POSITION_MS, durationMs / 10L).coerceAtLeast(MIN_ADAPTIVE_MS)
        val endTol = minOf(DEFAULT_END_TOLERANCE_MS, durationMs / 6L).coerceAtLeast(MIN_ADAPTIVE_MS)
        val maxPos = (durationMs - endTol).coerceAtLeast(minPos)
        if (durationMs <= MIN_ADAPTIVE_MS * 2L) return false
        return positionMs in minPos..maxPos
    }

    fun shouldRestore(positionMs: Long): Boolean = positionMs >= MIN_ADAPTIVE_MS

    /** 书签优先于自动续播；返回 (目标毫秒, 来源标记) */
    fun resolveResumeTarget(
        bookmarkPosMs: Long?,
        resumePosMs: Long?,
        resumeEnabled: Boolean
    ): Pair<Long, String> {
        val bm = bookmarkPosMs ?: 0L
        if (shouldRestore(bm)) return bm to "bookmark"
        val res = if (resumeEnabled) (resumePosMs ?: 0L) else 0L
        if (shouldRestore(res)) return res to "resume"
        return 0L to "none"
    }

    /** 播放器管线重建（如 DV5 / FFmpeg / 软硬解切换）时确定应继承的播放进度 */
    fun resolveRebuildPosition(
        currentPosMs: Long,
        pendingSeekMs: Long,
        lastKnownPosMs: Long
    ): Long = when {
        currentPosMs >= MIN_ADAPTIVE_MS -> currentPosMs
        pendingSeekMs >= MIN_ADAPTIVE_MS -> pendingSeekMs
        lastKnownPosMs >= MIN_ADAPTIVE_MS -> lastKnownPosMs
        else -> maxOf(currentPosMs, pendingSeekMs, lastKnownPosMs).coerceAtLeast(0L)
    }
}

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
    }

    val positions: Flow<Map<String, Long>> = context.resumeDataStore.data
        .catch { e ->
            if (e is IOException) emit(androidx.datastore.preferences.core.emptyPreferences()) else throw e
        }
        .map { prefs -> decode(prefs[KEY]).associate { it.first to it.second } }

    /** 直接等待 DataStore 首帧读取并返回指定 URI 的续播位置（毫秒） */
    suspend fun getPosition(uri: String): Long =
        positions.first()[uri] ?: 0L

    /**
     * 记录进度。[positionMs] 落在片头或片尾时直接清掉记录（下次从头开始）。
     */
    suspend fun save(uri: String, positionMs: Long, durationMs: Long, codec: String = "unknown") {
        val keep = ResumePolicy.shouldKeep(positionMs, durationMs)
        context.resumeDataStore.edit { prefs ->
            val list = decode(prefs[KEY]).filterNot { it.first == uri }.toMutableList()
            if (keep) list.add(0, uri to positionMs)
            prefs[KEY] = encode(list.take(MAX_COUNT))
        }
        AppLog.i("[Resume] save uri=$uri codec=$codec posMs=$positionMs durationMs=$durationMs kept=$keep")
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
