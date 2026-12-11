package com.agallary.data

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import com.agallary.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.ZoneId

/**
 * MediaStore → 本地时间流索引的后台同步。
 *
 * 判定顺序（每个外部卷各自判断）：
 * 1. 索引结构版本 / 时区变了（day 列按本地时区算）、或 MediaStore.getVersion 变了（数据库被重建）→ FULL 全量重建；
 * 2. API 30+：getGeneration 比上次大 → DELTA，只查 generation_modified > 上次代号 的行，
 *    已进回收站/待定/不再属于时间流的删掉，其余 upsert；
 * 3. 删除不会改动幸存行的 generation_modified，所以每次都拿"可见行 _id 列表"与索引对账：
 *    数量或集合不一致就按 id 差集补删/补加（只取一列，几万行几十毫秒）；
 * 4. API 29 没有 generation：(行数, MAX(_id), MAX(date_modified)) 签名不一致就全量重建。
 *
 * 全程在 IO 线程、串行（Mutex）；结果里 changed=false 时界面什么都不做（不 invalidate、不回顶部）。
 *
 * 隐藏标记：所有改 hidden 列的写入（同步、隐藏/取消隐藏、本地补充项）都走这把 Mutex，
 * 并且在每个写事务里现取 [hiddenUris]（不在同步开始时拍快照）。否则一次跑了几秒的 FULL
 * 会用开始时的旧集合把用户刚隐藏的项写回 hidden=0。
 */
class MediaSync(
    private val context: Context,
    private val repo: MediaStoreRepo,
    private val index: TimelineIndexStore,
    /** 当前隐藏集合（files Uri 字符串），每次写事务内现取 */
    private val hiddenUris: () -> Set<String>,
    /** 当前排除文件夹展开前缀集合，每次写事务内现取（第二轮需求 #3） */
    private val excludedPrefixes: () -> Set<String> = { emptySet() }
) {

    data class Result(
        val changed: Boolean,
        val mode: String,
        val added: Int,
        val removed: Int,
        val tookMs: Long
    )

    private val mutex = Mutex()

    /**
     * @param skipReconcileIfUnchanged generation 没变时跳过 id 对账（全量取 1.2 万个 _id + 排序比较，
     *   冷启动实测 68–371ms）。MediaProvider 每个写事务都推进代号，删除也不例外，代号不变就是没变。
     *   部分照片授权时调用方传 false（用户改选择不推进代号）。
     */
    suspend fun run(reason: String, skipReconcileIfUnchanged: Boolean = false): Result = mutex.withLock {
        withContext(Dispatchers.IO) {
            val tid = android.os.Process.myTid()
            val prevPrio = runCatching { android.os.Process.getThreadPriority(tid) }
                .getOrDefault(android.os.Process.THREAD_PRIORITY_DEFAULT)
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
            try {
                val started = SystemClock.elapsedRealtime()
                val r = runCatching { syncLocked(skipReconcileIfUnchanged) }
                    .onFailure { AppLog.e("[Index] 同步失败（$reason）：${it.message}") }
                    .getOrElse { Stats("ERROR") }
                val took = SystemClock.elapsedRealtime() - started
                val result = Result(r.added + r.removed + r.updated > 0 || r.full, r.mode, r.added, r.removed, took)
                // total/range 要再扫两遍索引：只在有变化或调试包时算（性能脚本只读 mode/took）
                val detail = if (result.changed || AppLog.verbose) " total=${index.count()} range=${index.rangeLabel()}" else ""
                AppLog.i(
                    "[Index] sync reason=$reason mode=${r.mode} ${r.genInfo} +${r.added}/-${r.removed} ~${r.updated}" +
                        "$detail took=${took}ms changed=${result.changed}"
                )
                result
            } finally {
                runCatching { android.os.Process.setThreadPriority(prevPrio) }
            }
        }
    }

    private class Stats(var mode: String = "NOOP") {
        var added = 0
        var removed = 0
        var updated = 0
        var full = false
        var genInfo = ""
    }

    private fun volumes(): List<String> =
        runCatching { MediaStore.getExternalVolumeNames(context).toList() }
            .getOrDefault(listOf(MediaStore.VOLUME_EXTERNAL_PRIMARY))
            .ifEmpty { listOf(MediaStore.VOLUME_EXTERNAL_PRIMARY) }

    private fun syncLocked(skipReconcileIfUnchanged: Boolean): Stats {
        val s = Stats()
        val meta = index.metaAll()
        val tz = ZoneId.systemDefault().id
        val schemaOk = meta["schema"] == TimelineIndexStore.SCHEMA.toString() && meta["tz"] == tz
        val vols = volumes()

        // 已拔出的卷：索引里的行一并移除（本地补充项 local 不归 MediaStore 管）
        val gone = index.volumes().filter { it != TimelineIndexStore.LOCAL_VOLUME && it !in vols }
        if (gone.isNotEmpty()) {
            index.write {
                gone.forEach { v ->
                    s.removed += clearVolume(v)
                    removeMeta("ver:$v"); removeMeta("gen:$v"); removeMeta("sig:$v")
                }
            }
            AppLog.i("[Index] 卷已移除：$gone")
        }

        for (vol in vols) {
            val version = runCatching {
                if (Build.VERSION.SDK_INT >= 30) MediaStore.getVersion(context, vol) else MediaStore.getVersion(context)
            }.getOrNull()
            val gen = if (Build.VERSION.SDK_INT >= 30) {
                runCatching { MediaStore.getGeneration(context, vol) }.getOrNull()
            } else null
            val storedVer = meta["ver:$vol"]
            val storedGen = meta["gen:$vol"]?.toLongOrNull()

            val needFull = !schemaOk || version == null || storedVer != version ||
                (Build.VERSION.SDK_INT >= 30 && (gen == null || storedGen == null || gen < storedGen))
            if (needFull) {
                s.mode = "FULL"
                if (!fullRebuild(vol, version, gen, tz, s)) continue
                s.genInfo += "[$vol gen=${gen ?: "-"}] "
                continue
            }

            if (Build.VERSION.SDK_INT >= 30) {
                // gen 非空、storedGen 非空，否则上面已经走 FULL
                if (gen!! > storedGen!!) {
                    if (s.mode == "NOOP") s.mode = "DELTA"
                    delta(vol, storedGen, gen, s)
                }
                s.genInfo += "[$vol gen $storedGen→$gen] "
                if (gen > storedGen || !skipReconcileIfUnchanged) reconcileIds(vol, s)
            } else {
                val sig = repo.signature(vol) ?: continue
                if (sig != meta["sig:$vol"]) {
                    s.mode = "FULL"
                    AppLog.i("[Index] API 29 签名变化 $vol：${meta["sig:$vol"]} → $sig，全量重建")
                    fullRebuild(vol, version, null, tz, s, sig)
                }
                s.genInfo += "[$vol sig=$sig] "
            }
        }
        return s
    }

    /**
     * 全量重建一个卷：单事务内先删后插，WAL 下读者在提交前一直看到旧数据（不会闪空）。
     * 隐藏标记在同一事务里落好（applyHidden）：不能先以 hidden=0 提交、事后再补——
     * 中间被读到或进程被杀、后一个卷失败时，隐藏相簿里的照片会一直露在时间流里。
     */
    private fun fullRebuild(
        vol: String,
        version: String?,
        gen: Long?,
        tz: String,
        s: Stats,
        signature: String? = null
    ): Boolean {
        val t0 = SystemClock.elapsedRealtime()
        val before = index.countVolume(vol)
        var n = -1
        var written = 0
        index.write {
            clearVolume(vol)
            n = repo.streamTimeline(vol) { item ->
                upsert(stored(item), hidden = false)
                written++
                if (written % 256 == 0) Thread.yield()
            }
            if (n < 0) throw IllegalStateException("MediaStore 查询失败，保留旧索引")
            // 隐藏与排除目录是本地标记，MediaStore 不知道：在同一事务内整体回写
            applyHidden(hiddenUris())
            applyExcluded(excludedPrefixes())
            setMeta("schema", TimelineIndexStore.SCHEMA.toString())
            setMeta("tz", tz)
            version?.let { setMeta("ver:$vol", it) }
            gen?.let { setMeta("gen:$vol", it.toString()) }
            (signature ?: if (Build.VERSION.SDK_INT < 30) repo.signature(vol) else null)?.let { setMeta("sig:$vol", it) }
        }
        s.full = true
        s.added += n
        s.removed += before
        AppLog.i("[Index] FULL $vol rows=$n (旧 $before) took=${SystemClock.elapsedRealtime() - t0}ms")
        return true
    }

    private fun delta(vol: String, since: Long, gen: Long, s: Stats) {
        val t0 = SystemClock.elapsedRealtime()
        var rows = 0
        index.write {
            val hidden = hiddenUris()
            val excluded = excludedPrefixes()
            rows = repo.streamChangedSince(vol, since) { item, visible ->
                if (visible) {
                    upsert(
                        stored(item),
                        hidden = item.uri.toString() in hidden,
                        excluded = FullScanner.isMediaExcluded(item.path, item.relativePath, excluded)
                    )
                    s.updated++
                } else if (delete(item.volume, item.id)) {
                    s.removed++
                }
            }
            if (rows < 0) throw IllegalStateException("增量查询失败")
            setMeta("gen:$vol", gen.toString())
        }
        AppLog.i("[Index] DELTA $vol gen $since→$gen rows=$rows took=${SystemClock.elapsedRealtime() - t0}ms")
    }

    /** 删除对账：MediaStore 可见 id 集合 vs 索引 id 集合，差集补删/补加 */
    private fun reconcileIds(vol: String, s: Stats) {
        val t0 = SystemClock.elapsedRealtime()
        val live = repo.liveTimelineIds(vol) ?: return
        val local = index.idsOfVolume(vol)
        live.sort(); local.sort()
        if (live.contentEquals(local)) {
            if (com.agallary.util.AppLog.verbose) {
                AppLog.d("[Index] 对账一致 $vol n=${live.size} took=${SystemClock.elapsedRealtime() - t0}ms")
            }
            return
        }
        val missing = ArrayList<Long>()
        val extra = ArrayList<Long>()
        var i = 0
        var j = 0
        while (i < live.size || j < local.size) {
            when {
                j >= local.size || (i < live.size && live[i] < local[j]) -> { missing += live[i]; i++ }
                i >= live.size || local[j] < live[i] -> { extra += local[j]; j++ }
                else -> { i++; j++ }
            }
        }
        index.write {
            val hidden = hiddenUris()
            val excluded = excludedPrefixes()
            extra.forEach { if (delete(vol, it)) s.removed++ }
            repo.itemsByIds(vol, missing) { item ->
                upsert(
                    stored(item),
                    hidden = item.uri.toString() in hidden,
                    excluded = FullScanner.isMediaExcluded(item.path, item.relativePath, excluded)
                )
                s.added++
            }
        }
        AppLog.i(
            "[Index] 对账 $vol live=${live.size} local=${local.size} 补加=${missing.size} 补删=${extra.size} " +
                "took=${SystemClock.elapsedRealtime() - t0}ms"
        )
    }

    /** API 29 的收藏在本地表里，读出时合并；索引里只存系统列，免得取消收藏后残留 */
    private fun stored(item: MediaItem): MediaItem =
        if (Build.VERSION.SDK_INT < 30 && item.isFavorite) item.copy(isFavorite = false) else item

    /** 全盘扫描补充项（volume=local）整体替换（含图片/视频/音频，需求 #10）；关掉扫描时传空列表 */
    suspend fun replaceLocal(items: List<MediaItem>): Int = mutex.withLock {
        withContext(Dispatchers.IO) {
            val tid = android.os.Process.myTid()
            val prevPrio = runCatching { android.os.Process.getThreadPriority(tid) }
                .getOrDefault(android.os.Process.THREAD_PRIORITY_DEFAULT)
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
            try {
                index.write {
                    val hidden = hiddenUris()
                    val excluded = excludedPrefixes()
                    val removed = clearVolume(TimelineIndexStore.LOCAL_VOLUME)
                    items.forEachIndexed { idx, it ->
                        upsert(
                            it,
                            hidden = it.uri.toString() in hidden,
                            excluded = FullScanner.isMediaExcluded(it.path, it.relativePath, excluded)
                        )
                        if ((idx + 1) % 256 == 0) Thread.yield()
                    }
                    setMeta("local_key_ver", "3")
                    val audioN = items.count { it.isAudio }
                    AppLog.i("[Index] 本地补充项替换：-$removed +${items.size}（含音频 $audioN）")
                    removed + items.size
                }
            } finally {
                runCatching { android.os.Process.setThreadPriority(prevPrio) }
            }
        }
    }

    /**
     * 隐藏/取消隐藏后把当前集合落到 hidden 列。和同步共用 Mutex：
     * 正在跑的同步写完之后才执行，并且在锁内现取集合，不会被同步用旧集合覆盖。
     */
    suspend fun applyHidden(): Int = mutex.withLock {
        withContext(Dispatchers.IO) { index.write { applyHidden(hiddenUris()) } }
    }

    /** 排除文件夹变化后把当前前缀落到 excluded 列（第二轮需求 #3），与同步共用 Mutex */
    suspend fun applyExcluded(): Int = mutex.withLock {
        withContext(Dispatchers.IO) {
            val tid = android.os.Process.myTid()
            val prevPrio = runCatching { android.os.Process.getThreadPriority(tid) }
                .getOrDefault(android.os.Process.THREAD_PRIORITY_DEFAULT)
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
            try {
                val n = index.write { applyExcluded(excludedPrefixes()) }
                AppLog.i("[Index] 应用排除文件夹规则：excluded=$n prefixes=${excludedPrefixes().size}")
                n
            } finally {
                runCatching { android.os.Process.setThreadPriority(prevPrio) }
            }
        }
    }
}
