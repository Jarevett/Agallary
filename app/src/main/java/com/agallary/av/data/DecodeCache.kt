package com.agallary.av.data

import android.util.LruCache
import com.agallary.model.DecodeOutcome
import com.agallary.model.ImageMeta
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap

/** 缓存里的一张图（位图 + 元数据 + 展示所需信息） */
data class CachedImage(
    val name: String,
    val sizeBytes: Long,
    val outcome: DecodeOutcome,
    val meta: ImageMeta?,
    /** 真实格式 */
    val format: com.agallary.format.ImageFormat? = null,
    /** 实况照片内嵌视频的位置（解码时顺手检测，缓存命中不用再读一遍文件） */
    val motion: com.agallary.av.media.MotionPhoto.Segment? = null,
    /** 只有实况照片才留整份文件字节（抽取内嵌视频要用），普通照片不留 */
    val motionBytes: ByteArray? = null
)

/**
 * 纯 Kotlin 并发请求合并器：同一个 key 并发请求时仅执行一次 [loader]，其余等待者共享结果。
 */
class InFlightCoalescer<K : Any, V> {
    private val inFlight = ConcurrentHashMap<K, CompletableDeferred<V?>>()

    suspend fun getOrLoad(
        key: K,
        readCache: (K) -> V? = { null },
        writeCache: (K, V) -> Unit = { _, _ -> },
        loader: suspend () -> V?
    ): V? {
        readCache(key)?.let { return it }
        val fresh = CompletableDeferred<V?>()
        val existing = inFlight.putIfAbsent(key, fresh)
        if (existing != null) {
            return existing.await() ?: readCache(key)
        }
        return try {
            val result = loader()
            if (result != null) {
                writeCache(key, result)
            }
            fresh.complete(result)
            result
        } catch (t: Throwable) {
            fresh.complete(null)
            throw t
        } finally {
            inFlight.remove(key, fresh)
        }
    }
}

/**
 * 解码结果内存缓存。
 *
 * 目的：返回首页再点同一张图、或反复对比不同图片时，不用重新解码。
 * 按**位图字节数**记账，上限取堆的 1/4（48MB~192MB 之间），
 * 避免缓存把内存吃光导致后续大图 OOM。
 *
 * 注意：淘汰时不 recycle 位图——界面可能还在显示它，回收会直接崩溃。
 */
class DecodeCache {

    private val maxBytes: Long =
        (Runtime.getRuntime().maxMemory() / 4).coerceIn(48L * 1024 * 1024, 192L * 1024 * 1024)

    private val cache = object : LruCache<String, CachedImage>(maxBytes.toInt()) {
        override fun sizeOf(key: String, value: CachedImage): Int =
            bitmapBytesOf(value).coerceAtLeast(1)

        override fun entryRemoved(evicted: Boolean, key: String, oldValue: CachedImage, newValue: CachedImage?) {
            // 故意不 recycle：位图可能正被界面绘制
        }
    }

    private fun bitmapBytesOf(value: CachedImage): Int {
        val bmp = value.outcome.bitmap ?: return 0
        return runCatching { bmp.allocationByteCount }
            .getOrElse { runCatching { bmp.byteCount }.getOrDefault(0) }
    }

    private val coalescer = InFlightCoalescer<String, CachedImage>()

    fun get(key: String): CachedImage? = cache.get(key)

    fun put(key: String, value: CachedImage) {
        if (bitmapBytesOf(value) > maxBytes) return
        cache.put(key, value)
    }

    /** 精准淘汰某个 Uri 对应的所有缓存条目（如编辑覆盖原图或用户主动重新解码后调用） */
    fun evictByUri(uri: android.net.Uri) {
        val prefix = "$uri|"
        val snapshot = cache.snapshot()
        for (k in snapshot.keys) {
            if (k.startsWith(prefix)) {
                cache.remove(k)
            }
        }
    }

    /**
     * 并发去重：Pager 离屏邻页与相邻预热同时命中同一张图时合并为单次解码。
     */
    suspend fun getOrDecode(
        key: String,
        cacheOnSuccess: Boolean = true,
        loader: suspend () -> CachedImage?
    ): CachedImage? = coalescer.getOrLoad(
        key = key,
        readCache = { cache.get(it) },
        writeCache = { k, v -> if (cacheOnSuccess) put(k, v) },
        loader = loader
    )

    fun utilization(): Float = cache.size().toFloat() / maxBytes.toFloat().coerceAtLeast(1f)

    fun clear() = cache.evictAll()

    /** 内存偏紧：缩到一半（最近用的保留） */
    fun trimToHalf() = cache.trimToSize((maxBytes / 2).toInt())

    fun sizeBytes(): Long = cache.size().toLong()
}
