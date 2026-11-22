package com.agallary.decode

/**
 * 持有原生资源（解码器、MediaMetadataRetriever、解码线程）的自绘动图。
 * 离开页面、被新结果替换、或解码协程被取消而结果没人接手时，必须显式 [release]：GC 管不到这些资源。
 */
interface ReleasableDrawable {
    fun release()
}

/** 不是 [ReleasableDrawable] 的直接忽略 */
fun android.graphics.drawable.Drawable?.releaseIfNative() {
    (this as? ReleasableDrawable)?.release()
}
