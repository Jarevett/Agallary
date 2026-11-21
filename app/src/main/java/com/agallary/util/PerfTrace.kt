package com.agallary.util

import android.os.SystemClock

/**
 * 解码链路计时器（绝对时间轴）。
 *
 * 一次打开图片要经过"读取 → 探测 → 解码 → 首帧上屏 → 元数据"几段，
 * 这些代码分散在不同线程上，用"相邻两次打点的差值"记账很容易串味。
 * 所以这里记录的是**每个打点距起点的绝对毫秒数**：
 *
 *   解码链路：读取@+4ms | 探测@+6ms | 原生@+312ms | 首帧@+390ms | 元数据@+420ms
 *
 * 这样一眼就能看出各阶段落在时间轴的什么位置，也方便跨线程使用。
 */
class PerfTrace {

    private val startNs = SystemClock.elapsedRealtimeNanos()
    private val marks = ArrayList<Pair<String, Long>>(8)

    @Synchronized
    fun mark(name: String) {
        marks.add(name to (SystemClock.elapsedRealtimeNanos() - startNs) / 1_000_000)
    }

    fun totalMs(): Long = (SystemClock.elapsedRealtimeNanos() - startNs) / 1_000_000

    @Synchronized
    fun summary(): String = buildString {
        marks.forEachIndexed { index, (name, at) ->
            if (index > 0) append(" | ")
            append(name).append("@+").append(at).append("ms")
        }
        append(" | 合计=").append(totalMs()).append("ms")
    }

    fun log(tag: String) = AppLog.i("$tag：${summary()}")
}
