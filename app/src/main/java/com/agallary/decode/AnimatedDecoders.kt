package com.agallary.decode

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import com.agallary.util.AppLog
import java.nio.ByteBuffer

/**
 * 动图解码（GIF / 动态 WebP / 动态 AVIF / 动态 HEIC）。
 *
 * 统一走系统 `ImageDecoder.decodeDrawable`：
 * · 单帧图返回 BitmapDrawable，动图返回 `AnimatedImageDrawable`（系统自己按帧调度）；
 * · 全部是软件解码，不涉及 MediaCodec（HEIF 动图在部分 ROM 上会借用硬件 HEVC，属系统行为）。
 *
 * 为什么不自己写帧循环：AnimatedImageDrawable 已经处理了帧延迟、循环次数、内存回收，
 * 自己拼一套既容易掉帧，也会和系统的内存策略打架。
 */
object AnimatedDecoders {

    data class Result(
        val drawable: Drawable,
        val animated: Boolean,
        val width: Int,
        val height: Int,
        val frames: Int
    )

    /**
     * @param budgetBytes 位图预算：动图的每一帧都要占内存，超过预算就不接（交给静态路径出首帧）
     */
    fun decodeDrawable(bytes: ByteArray, budgetBytes: Long): Result? {
        var w = 0
        var h = 0
        // 官方的动画判据是 ImageInfo.isAnimated（Android 11 起 HEIF 序列才会为 true）。
        // 反过来的情况也存在：isAnimated 为 true 但 ROM 只给了 BitmapDrawable，
        // 这时要如实记录，别假装播起来了。
        var infoAnimated = false
        val drawable = runCatching {
            val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
            ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
                w = info.size.width
                h = info.size.height
                infoAnimated = info.isAnimated
                // 强制软件分配：硬件位图在动图逐帧绘制时反而更慢，也更容易被系统回收
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }.getOrNull() ?: return null

        if (w <= 0 || h <= 0) {
            val iw = drawable.intrinsicWidth
            val ih = drawable.intrinsicHeight
            if (iw > 0 && ih > 0) {
                w = iw
                h = ih
            }
        }
        // 动图逐帧解码，单帧就要 4 字节/像素；超过预算就放弃（大尺寸动图在手机上没意义）
        if (w.toLong() * h * 4 > budgetBytes) return null

        val animated = drawable is AnimatedImageDrawable
        if (infoAnimated && !animated) {
            // 容器声明了序列、系统却只返回单帧 —— 这台设备的 HEIF 序列通路不可用
            AppLog.w("动图降级：容器声明 isAnimated=true，但系统只返回 ${drawable.javaClass.simpleName}")
        }
        // AnimatedImageDrawable 没有帧数接口；repeatCount 是"循环次数"不是帧数，不要混用
        val frames = 0
        AppLog.i(
            "动图解码：${w}×$h，animated=$animated，" +
                "帧数=${(drawable as? AnimatedImageDrawable)?.let { it.repeatCount }}，类型=${drawable.javaClass.simpleName}"
        )
        return Result(drawable, animated, w, h, frames)
    }

    /** 静态图也可以用这条路（返回 BitmapDrawable → 取 bitmap） */
    fun decodeBitmap(bytes: ByteArray): Bitmap? = runCatching {
        val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
        ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }.getOrNull()
}
