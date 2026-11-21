package com.agallary.decode

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import com.agallary.util.AppLog

/**
 * 系统 AV1 解码器声明的能力上限。
 *
 * 【为什么需要它】
 * 实测证明：Android 的 `ImageDecoder` 解 AVIF 时，走的是 **MediaCodec 的 AV1 视频解码器**：
 *
 *   NdkMediaCodec: configure: err(-22), failed with format:
 *     mime = "video/av01"   width = 5120   height = 2880
 *   MediaCodec: [c2.android.av1.decoder] release
 *
 * 也就是说平台里没有"AVIF 解码器"这种独立组件——AVIF 是容器，解码靠 AV1 视频解码器，
 * 而视频解码器有**最大帧尺寸**限制（这台机是 4K，即单边 4096）。
 * 这就是为什么 setTargetSize 救不了：限制作用在"送进解码器的编码帧"上，缩放发生在之后。
 *
 * 既然是 MediaCodec，就可以问它：把系统里所有 av01 解码器的
 * `supportedWidths / supportedHeights` 取出来，得到"可能支持的最大单边"。
 * 图片超过这个值 → 任何 AV1 解码器都不可能解，直接软解，一次试探都不用做。
 *
 * 注意：这里取的是"所有解码器里的最大者"（乐观），因为 ImageDecoder 具体挑哪一个我们无法控制；
 * 若声明值偏大导致仍然失败，学习机制（[DeviceCapabilities]）会把它纠正过来。
 */
object CodecLimits {

    /**
     * 系统所有 AV1 解码器里声明的最大的"单边上限"；0 表示拿不到。
     *
     * 注意这里取的是 `max(最大宽, 最大高)`，不是 `min`：
     * 实测 K50 声明为 4096×2176，但真实行为是 **4096×4096 能解、4352 就失败**，
     * 也就是说声明的"高 2176"只是某个帧率假设下的保守值，真正生效的是 4096 那条。
     * 用 max 得到的 4096 与实际边界一致；用 min 会得到 2176，反而把能解的图判成不能解。
     *
     * 这仍然只是"种子"：真实结果由 [DeviceCapabilities] 的学习值纠正。
     */
    val declaredMaxEdge: Int get() = info.maxEdge

    /** 系统声明的最大宽、高（所有解码器里的最大值，含软件解码器） */
    val declaredMaxWidth: Int get() = info.maxWidth
    val declaredMaxHeight: Int get() = info.maxHeight

    /**
     * **硬件**解码器声明的最大宽、高。
     *
     * 这两个值才是"硬解边界"：`ImageDecoder` 会优先挑硬件解码器，软件解码器声明得再大
     * 也帮不上忙（例如骁龙机软件解码器声明 2048，硬件声明 8192×4320）。
     * 实测：8K UHD 档的硬件解码器是 8192×4320，短边 4550 的图（7844×4550）就过不去。
     */
    val hwMaxWidth: Int get() = info.hwMaxWidth
    val hwMaxHeight: Int get() = info.hwMaxHeight

    /** 硬件解码器的单边上限（宽高取大者）；0 表示没有硬件解码器 */
    val hwMaxEdge: Int get() = info.hwMaxEdge

    /**
     * 本机是否有**硬件** AV1 解码器。
     *
     * 直连通道只在有硬件解码器时才值得优先：只有软件解码器时（如 Redmi K50，
     * 系统里只有 `c2.android.av1.decoder`），直连和 ImageDecoder 用的是同一个软解，
     * 但直连还要多一次 GL 上传/读回，反而更慢。
     */
    val hasHardwareAv1: Boolean get() = info.hasHardware

    /**
     * 系统里有没有**硬件**解码器能覆盖这个尺寸。
     *
     * 为什么不自己比大小：各家声明的宽高只是保守值，真实的尺寸约束（对齐、宏块数、
     * 4K/8K 档位）只有编解码器自己清楚。`findDecoderForFormat` 会让系统按当前
     * 尺寸挑一个能用的解码器，返回 null 就代表真的没有。
     *
     * 实测依据：
     * · 天玑 8100（Note 11T Pro+）官方规格是"4K AV1 解码"，4000×3000 直接 configure 失败；
     * · 骁龙（25102RKBEC）声明 8192×8192，7678×4314 正常。
     */
    fun hardwareSupports(width: Int, height: Int): Boolean {
        if (width <= 0 || height <= 0) return false
        val key = (width.toLong() shl 32) or (height.toLong() and 0xFFFFFFFFL)
        synchronized(sizeCache) { sizeCache[key]?.let { return it } }

        // 结果落盘：findDecoderForFormat 实测要 ~100ms，而同一个尺寸每天会反复遇到
        val prefKey = "size_" + width + "x" + height
        val prefs = runCatching {
            com.agallary.AgallaryApp.context.getSharedPreferences("codec_size_cache", 0)
        }.getOrNull()
        prefs?.getString(prefKey, null)?.let {
            val cached = it == "1"
            synchronized(sizeCache) { sizeCache[key] = cached }
            return cached
        }

        val supported = runCatching {
            val format = MediaFormat.createVideoFormat(MIME_AV1, width, height)
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            val name = list.findDecoderForFormat(format) ?: return@runCatching false
            val codec = list.codecInfos.firstOrNull { it.name == name } ?: return@runCatching false
            codec.isHardwareAccelerated
        }.getOrDefault(false)
        synchronized(sizeCache) { sizeCache[key] = supported }
        runCatching { prefs?.edit()?.putString(prefKey, if (supported) "1" else "0")?.apply() }
        AppLog.i("尺寸 ${width}×${height} 的硬件 AV1 解码支持=${if (supported) "有" else "无"}")
        return supported
    }

    private val sizeCache = HashMap<Long, Boolean>()

    /** 运行期发现某尺寸 configure 被拒：记下来，下次不再试 */
    fun markSizeUnsupported(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val key = (width.toLong() shl 32) or (height.toLong() and 0xFFFFFFFFL)
        synchronized(sizeCache) { sizeCache[key] = false }
        runCatching {
            com.agallary.AgallaryApp.context
                .getSharedPreferences("codec_size_cache", 0)
                .edit().putString("size_" + width + "x" + height, "0").apply()
        }
    }

    /** 清空尺寸缓存（"重新学习本机解码能力"时调用） */
    fun clearSizeCache() {
        synchronized(sizeCache) { sizeCache.clear() }
        runCatching {
            com.agallary.AgallaryApp.context
                .getSharedPreferences("codec_size_cache", 0).edit().clear().apply()
        }
    }

    class Info(
        val maxEdge: Int,
        val maxWidth: Int,
        val maxHeight: Int,
        val hwMaxWidth: Int,
        val hwMaxHeight: Int,
        val hasHardware: Boolean
    ) {
        /** 硬件解码器的单边上限；0 表示没有硬件解码器 */
        val hwMaxEdge: Int get() = maxOf(hwMaxWidth, hwMaxHeight)
    }

    private val info: Info by lazy { query() }

    private fun query(): Info {
        var best = 0
        var maxWidth = 0
        var maxHeight = 0
        var hwMaxWidth = 0
        var hwMaxHeight = 0
        var hardware = false
        var details = StringBuilder()
        runCatching {
            val list = MediaCodecList(MediaCodecList.ALL_CODECS)
            for (info in list.codecInfos) {
                if (info.isEncoder) continue
                if (info.supportedTypes.none { it.equals(MIME_AV1, ignoreCase = true) }) continue
                val caps: MediaCodecInfo.CodecCapabilities =
                    runCatching { info.getCapabilitiesForType(MIME_AV1) }.getOrNull() ?: continue
                val video = caps.videoCapabilities ?: continue
                val w = video.supportedWidths.upper
                val h = video.supportedHeights.upper
                val edge = maxOf(w, h)
                if (edge > best) best = edge
                if (w > maxWidth) maxWidth = w
                if (h > maxHeight) maxHeight = h
                if (info.isHardwareAccelerated) {
                    if (w > hwMaxWidth) hwMaxWidth = w
                    if (h > hwMaxHeight) hwMaxHeight = h
                }
                details.append(info.name).append("=").append(w).append("x").append(h).append(" ")
                if (info.isHardwareAccelerated) hardware = true
                details.append(if (info.isHardwareAccelerated) "(hw) " else "(sw) ")
            }
        }.onFailure { AppLog.w("查询 AV1 解码器能力失败：${it.message}") }
        AppLog.i(
            "系统 AV1 解码器声明：${details.ifEmpty { "无" }}→ 最大单边 " +
                "${if (best > 0) "${best}px" else "未知"}，硬件解码器=${if (hardware) "有" else "无"}" +
                (if (hardware) "，硬解边界=${hwMaxWidth}×${hwMaxHeight}" else "")
        )
        return Info(best, maxWidth, maxHeight, hwMaxWidth, hwMaxHeight, hardware)
    }

    private const val MIME_AV1 = "video/av01"
}
