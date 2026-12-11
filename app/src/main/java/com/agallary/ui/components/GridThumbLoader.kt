package com.agallary.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.paging.compose.LazyPagingItems
import coil3.BitmapImage
import coil3.ImageLoader
import coil3.imageLoader
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Precision
import com.agallary.data.MediaItem
import com.agallary.data.PackedTimelineLayout
import com.agallary.data.thumbUri
import com.agallary.util.GridThumbBatchLoader
import com.agallary.util.ThumbStats
import com.agallary.util.ThumbnailFetcher
import com.agallary.util.Thumbnails
import com.agallary.util.mediaHints
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive

/**
 * 格子缩略图（只管加载，绘制在 MediaCell 的 drawWithCache 里）。
 *
 * 1. 先用固定 key 同步查 Coil 3 内存缓存，命中就直接画，不起协程；
 * 2. 未命中（或 `Thumbnails.cacheEpoch` 递增：清空缓存/息屏亮屏/退出查看器后被驱逐）才起一个 LaunchedEffect，
 *    优先复用 [GridThumbBatchLoader.loadOne] 共享合并通道与无锁 `thumbs_v3` 极速读盘；
 * 3. 结果写进 [CellThumb.bitmap]，组合阶段不读它，所以到达时不重组、不重测量；
 * 4. 被协程取消的中断请求绝不误标 `failed = true`，杜绝永久灰格。
 */
@Composable
internal fun rememberCellThumb(item: MediaItem, thumbSize: Int): CellThumb {
    val context = LocalContext.current
    val loader = remember(context) { GridThumbLoader.get(context) }
    val bucket = ThumbnailFetcher.bucket(thumbSize, thumbSize)
    val cacheKey = remember(item.key, item.dateModified, bucket) { thumbCacheKey(item, bucket) }
    val initialEpoch = remember(cacheKey) { Thumbnails.cacheEpoch.value }
    val cacheEpoch by Thumbnails.cacheEpoch.collectAsState()
    val thumb = remember(cacheKey) {
        val hit = GridThumbBatchLoader.peekMemory(loader, cacheKey)
            ?.also { ThumbStats.memoryHit() }
        CellThumb(hit)
    }
    if (thumb.initial == null || cacheEpoch != initialEpoch) {
        LaunchedEffect(cacheKey, cacheEpoch) {
            val existing = thumb.bitmap
            if (existing != null && !existing.isRecycled &&
                GridThumbBatchLoader.peekMemory(loader, cacheKey) != null
            ) {
                thumb.failed = false
                return@LaunchedEffect
            }
            val memHit = GridThumbBatchLoader.peekMemory(loader, cacheKey)
            if (memHit != null) {
                thumb.bitmap = memHit
                thumb.failed = false
                ThumbStats.memoryHit()
                return@LaunchedEffect
            }
            val started = SystemClock.elapsedRealtime()
            val ok = GridThumbBatchLoader.loadOne(
                context = context,
                loader = loader,
                item = item,
                cacheKey = cacheKey,
                thumbPx = thumbSize,
                diskOnly = false
            )
            if (!coroutineContext.isActive) return@LaunchedEffect
            val bmp = GridThumbBatchLoader.peekMemory(loader, cacheKey) ?: if (!ok && !GridThumbBatchLoader.isKnownFailed(cacheKey)) {
                val request = ImageRequest.Builder(context)
                    .data(item.thumbUri)
                    .size(thumbSize)
                    .precision(Precision.INEXACT)
                    .memoryCacheKey(cacheKey)
                    .diskCacheKey(cacheKey)
                    .mediaHints(item.kind.name, item.path)
                    .build()
                val result = loader.execute(request)
                if (!coroutineContext.isActive) return@LaunchedEffect
                if (result is SuccessResult) {
                    ThumbStats.loaded(ThumbStats.consumeDiskHit(cacheKey), SystemClock.elapsedRealtime() - started)
                }
                ((result as? SuccessResult)?.image as? BitmapImage)?.bitmap?.takeIf { !it.isRecycled }
            } else null

            if (bmp != null) {
                thumb.bitmap = bmp
                thumb.failed = false
                thumb.audioOnly = false
            } else if (coroutineContext.isActive) {
                thumb.bitmap = null
                thumb.audioOnly = ThumbnailFetcher.isAudioOnlyVideo(item.thumbUri)
                thumb.failed = true
            }
        }
    }
    return thumb
}

/** 一格的缩略图：[bitmap]/[failed]/[audioOnly] 均为绘制期读取的状态，到达时不触发重组 */
@Stable
internal class CellThumb(val initial: Bitmap?) {
    var bitmap by mutableStateOf(initial)
    var failed by mutableStateOf(false)
    var audioOnly by mutableStateOf(false)
}

/**
 * 网格专用的 ImageLoader：与全局 Coil 3 共用内存/磁盘缓存和 ThumbnailFetcher，
 * 只是把拦截器链放到 Dispatchers.Default，避免滚动期间占用主线程。
 */
@Stable
internal object GridThumbLoader {
    @Volatile private var loader: ImageLoader? = null
    fun get(context: Context): ImageLoader = loader ?: synchronized(this) {
        loader ?: context.imageLoader.newBuilder()
            .interceptorCoroutineContext(Dispatchers.Default)
            .build()
            .also { loader = it }
    }
}

/** 缩略图缓存 key：内存缓存与全量本地持久化缓存 thumbs_v2 共用同一套 */
fun thumbCacheKey(item: MediaItem, bucket: Int): String =
    Thumbnails.cacheKey(item, bucket)

/** 收集 MediaGrid 视口前后待预加载的媒体列表（跳过组头与音频） */
internal fun collectEntriesForPrefetch(
    entries: List<GridEntry>,
    firstRow: Int,
    lastRow: Int,
    ahead: Int,
    behind: Int,
    bucket: Int
): List<Pair<MediaItem, String>> {
    val out = ArrayList<Pair<MediaItem, String>>(ahead + behind)
    val n = entries.size
    var i = lastRow + 1
    var collected = 0
    while (i < n && collected < ahead) {
        val cell = entries[i] as? GridEntry.Cell
        if (cell != null && !cell.item.isAudio) {
            out += cell.item to thumbCacheKey(cell.item, bucket)
            collected++
        }
        i++
    }
    i = firstRow - 1
    collected = 0
    while (i >= 0 && collected < behind) {
        val cell = entries[i] as? GridEntry.Cell
        if (cell != null && !cell.item.isAudio) {
            out += cell.item to thumbCacheKey(cell.item, bucket)
            collected++
        }
        i--
    }
    return out
}

/** 收集打包行版面视口前后待预加载的已分页媒体列表（用 peek 不干扰 Paging 窗口，跳过组头与音频） */
internal fun collectPackedForPrefetch(
    packed: PackedTimelineLayout,
    items: LazyPagingItems<MediaItem>,
    firstPackedRow: Int,
    lastPackedRow: Int,
    ahead: Int,
    behind: Int,
    bucket: Int
): List<Pair<MediaItem, String>> {
    val out = ArrayList<Pair<MediaItem, String>>(ahead + behind)
    val rows = packed.packedRowCount
    val count = items.itemCount
    var r = lastPackedRow + 1
    var collected = 0
    while (r < rows && collected < ahead) {
        if (!packed.isHeader(r)) {
            val sp = packed.mediaRowStartPos(r)
            val rc = packed.mediaRowCount(r)
            for (c in 0 until rc) {
                val pos = sp + c
                if (pos >= count || collected >= ahead) break
                val item = items.peek(pos)
                if (item != null && !item.isAudio) {
                    out += item to Thumbnails.cacheKey(item, bucket)
                    collected++
                }
            }
        }
        r++
    }
    r = firstPackedRow - 1
    collected = 0
    while (r >= 0 && collected < behind) {
        if (!packed.isHeader(r)) {
            val sp = packed.mediaRowStartPos(r)
            val rc = packed.mediaRowCount(r)
            for (c in (rc - 1) downTo 0) {
                val pos = sp + c
                if (pos !in 0 until count || collected >= behind) continue
                val item = items.peek(pos)
                if (item != null && !item.isAudio) {
                    out += item to Thumbnails.cacheKey(item, bucket)
                    collected++
                }
            }
        }
        r--
    }
    return out
}

/** 滚动停稳后，收集打包行时间流更远处最多 60 项做仅落盘预热（不挤占内存缓存） */
internal fun collectPackedFarDiskWarmup(
    packed: PackedTimelineLayout,
    items: LazyPagingItems<MediaItem>,
    firstPackedRow: Int,
    lastPackedRow: Int,
    down: Boolean,
    bucket: Int
): List<Pair<MediaItem, String>> {
    val out = ArrayList<Pair<MediaItem, String>>(60)
    val rows = packed.packedRowCount
    val count = items.itemCount
    val skipRows = (48 / packed.columns.coerceAtLeast(1)).coerceAtLeast(4)
    if (down) {
        var r = lastPackedRow + skipRows
        while (r < rows && out.size < 60) {
            if (!packed.isHeader(r)) {
                val sp = packed.mediaRowStartPos(r)
                val rc = packed.mediaRowCount(r)
                for (c in 0 until rc) {
                    val pos = sp + c
                    if (pos >= count || out.size >= 60) break
                    val item = items.peek(pos)
                    if (item != null && !item.isAudio) out += item to Thumbnails.cacheKey(item, bucket)
                }
            }
            r++
        }
    } else {
        var r = firstPackedRow - skipRows
        while (r >= 0 && out.size < 60) {
            if (!packed.isHeader(r)) {
                val sp = packed.mediaRowStartPos(r)
                val rc = packed.mediaRowCount(r)
                for (c in (rc - 1) downTo 0) {
                    val pos = sp + c
                    if (pos !in 0 until count || out.size >= 60) continue
                    val item = items.peek(pos)
                    if (item != null && !item.isAudio) out += item to Thumbnails.cacheKey(item, bucket)
                }
            }
            r--
        }
    }
    return out
}

/** 分组缓存：用普通对象而不是 snapshot 状态，避免在组合期间写状态引发额外重组 */
@Stable
internal class EntriesCache {
    var entries: List<GridEntry> = emptyList()
    var count: Int = 0
    var groupByMonth: Boolean = false
}
