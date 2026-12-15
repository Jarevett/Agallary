package com.agallary.ai

import java.util.concurrent.ArrayBlockingQueue

/**
 * 端侧 AI 批量分析并发与流水线资源规划器（纯 JVM 可单测，供 Full 引擎与性能测试复用）：
 * - 按 CPU 核心数与低内存档位计算最佳解码工作线程数、CLIP 批量大小、ORT intra-op 线程数与有界队列容量；
 * - 提供有界复用的张量缓冲池 [TensorBufferPool]，消除批量分析时每张图 ~786 KB 的堆数组分配与 GC 抖动。
 */
internal object AiPipelinePlanner {

    fun computeDecodeWorkerCount(cores: Int, isLowRam: Boolean, pendingCount: Int): Int {
        val safeCores = cores.coerceAtLeast(1)
        val safePending = pendingCount.coerceAtLeast(1)
        val maxWorkers = if (isLowRam) {
            safeCores.coerceIn(1, 2)
        } else {
            safeCores.coerceIn(2, 6)
        }
        return maxWorkers.coerceAtMost(safePending)
    }

    fun computeClipBatchSize(isLowRam: Boolean, pendingCount: Int): Int {
        val safePending = pendingCount.coerceAtLeast(1)
        val maxBatch = if (isLowRam) 4 else 8
        return maxBatch.coerceAtMost(safePending)
    }

    fun computeClipIntraThreads(cores: Int, isLowRam: Boolean): Int {
        val safeCores = cores.coerceAtLeast(1)
        return if (isLowRam) {
            minOf(2, safeCores)
        } else {
            safeCores.coerceIn(2, 8)
        }
    }

    fun computeFaceIntraThreads(cores: Int, isLowRam: Boolean): Int {
        val safeCores = cores.coerceAtLeast(1)
        return if (isLowRam) 1 else minOf(2, safeCores)
    }

    fun computeQueueCapacity(batchSize: Int): Int =
        (batchSize.coerceAtLeast(1) * 3).coerceIn(6, 24)

    /**
     * 线程安全的有界 `FloatArray` 复用池：避免高频创建/回收大张量数组触发 ART LOS GC 停顿。
     */
    class TensorBufferPool(
        private val floatCount: Int,
        maxRetained: Int
    ) {
        private val queue = ArrayBlockingQueue<FloatArray>(maxRetained.coerceAtLeast(1))

        fun acquire(): FloatArray = queue.poll() ?: FloatArray(floatCount)

        fun release(buffer: FloatArray) {
            if (buffer.size == floatCount) {
                queue.offer(buffer)
            }
        }

        fun pooledCount(): Int = queue.size

        fun clear() = queue.clear()
    }
}
