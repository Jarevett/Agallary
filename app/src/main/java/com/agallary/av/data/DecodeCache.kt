package com.agallary.av.data

import android.util.LruCache
import com.agallary.model.DecodeOutcome
import com.agallary.model.ImageMeta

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
            (value.outcome.bitmap?.byteCount ?: 0).coerceAtLeast(1)

        override fun entryRemoved(evicted: Boolean, key: String, oldValue: CachedImage, newValue: CachedImage?) {
            // 故意不 recycle：位图可能正被界面绘制
        }
    }

    fun get(key: String): CachedImage? = cache.get(key)

    fun put(key: String, value: CachedImage) {
        if ((value.outcome.bitmap?.byteCount ?: 0) > maxBytes) return
        cache.put(key, value)
    }

    fun clear() = cache.evictAll()

    /** 内存偏紧：缩到一半（最近用的保留） */
    fun trimToHalf() = cache.trimToSize((maxBytes / 2).toInt())

    fun sizeBytes(): Long = cache.size().toLong()
}
