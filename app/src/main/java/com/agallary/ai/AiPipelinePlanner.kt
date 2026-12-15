package com.agallary.ai

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.ArrayBlockingQueue

/**
 * 端侧 AI 批量分析并发与流水线资源规划器（v2.4.4 多 Session 数据并行 + 物理内存分级，纯 JVM 可单测）：
 *
 * 核心根因修复：
 * 1. 修复 `ActivityManager.memoryClass <= 256` 在几乎所有现代 8–16 GB 旗舰机上误判 `lowRam=true` 的严重缺陷：
 *    ONNX Runtime 会话常驻 native 内存而非 ART Java 堆，低内存判定必须严格基于物理总内存 (`totalMem <= 2.5 GiB`) 与 `isLowRamDevice`。
 * 2. 针对 ARM64 大小核（big.LITTLE / 三丛集）与 INT8 `DynamicQuantizeMatMul` 计算图，优先规划多独立 `OrtSession` 并发（每 Session `intra=1`，`batch=1` 静态形状）：
 *    彻底消除单 Session 跨大小核 intra-op 栅栏空等与 batch 汇聚气泡，让超大核/大核/小核各自满速消费队列，榨干 SoC 全核吞吐。
 * 3. 提供有界复用的 Direct `FloatBuffer` 池 [DirectFloatBufferPool] 与 [TensorBufferPool]，彻底消除堆数组分配、GC 抖动与推理线程拷贝开销。
 */
internal object AiPipelinePlanner {

    private const val LOW_RAM_TOTAL_BYTES = 2_684_354_560L     // 2.5 GiB
    private const val MID_LOW_RAM_TOTAL_BYTES = 3_865_470_566L // 3.6 GiB (3–4 GB 设备与 3 GB 模拟器)
    private const val MID_RAM_TOTAL_BYTES = 5_905_580_032L     // 5.5 GiB (4–6 GB 设备)

    data class ExecutionPlan(
        val clipSessions: Int,
        val clipIntraThreads: Int,
        val clipBatchSize: Int,
        val decodeWorkers: Int,
        val faceIntraThreads: Int,
        val queueCapacity: Int,
        val isLowRam: Boolean
    )

    /**
     * 专供端侧 AI 原生推理引擎使用的物理内存低配判定（绝不被 `dalvik.vm.heapgrowthlimit=192m/256m` 误伤）。
     */
    fun isLowRamForAi(totalMemBytes: Long, isLowRamDevice: Boolean): Boolean {
        if (isLowRamDevice) return true
        if (totalMemBytes > 0L && totalMemBytes <= LOW_RAM_TOTAL_BYTES) return true
        return false
    }

    /**
     * 根据 CPU 核心数、物理内存总量、是否已启用轻量 INT8 计算图及待分析图片数，规划最优多 Session 并行方案。
     */
    fun planAnalysis(
        cores: Int,
        totalMemBytes: Long,
        isLowRamDevice: Boolean,
        pendingCount: Int,
        isInt8Graph: Boolean = true
    ): ExecutionPlan {
        val safeCores = cores.coerceAtLeast(1)
        val safePending = pendingCount.coerceAtLeast(1)
        val lowRam = isLowRamForAi(totalMemBytes, isLowRamDevice)

        if (lowRam) {
            val intra = minOf(2, safeCores)
            val decode = safeCores.coerceIn(1, 2).coerceAtMost(safePending)
            return ExecutionPlan(
                clipSessions = 1,
                clipIntraThreads = intra,
                clipBatchSize = 1,
                decodeWorkers = decode,
                faceIntraThreads = 1,
                queueCapacity = 6,
                isLowRam = true
            )
        }

        val sessions: Int
        val intra: Int
        val batch: Int

        if (isInt8Graph) {
            // INT8 DynamicQuantizeMatMul 单 Session 仅占 ~95 MB native RSS（比 FP32 省 2.2×），
            // 优先多 Session × intra=1（零大小核栅栏等待、batch=1 零汇聚延迟且完美命中 L2 缓存）
            when {
                totalMemBytes in 1L..MID_LOW_RAM_TOTAL_BYTES -> {
                    // 3–4 GB 设备（含 3 GB 4 核模拟器）：最多 3 个并发 Session（~290 MB RSS，留 1 核给解码/UI）
                    val maxSess = when {
                        safeCores >= 4 -> 3
                        safeCores >= 2 -> 2
                        else -> 1
                    }
                    sessions = maxSess.coerceAtMost(safePending)
                    intra = if (sessions == 1) minOf(2, safeCores) else 1
                    batch = 1
                }
                totalMemBytes in (MID_LOW_RAM_TOTAL_BYTES + 1L)..MID_RAM_TOTAL_BYTES -> {
                    // 4–6 GB 中端机：8 核跑 4×2 覆盖全核（~380 MB RSS），4–7 核跑 (cores-1)×1
                    if (safeCores >= 8) {
                        sessions = 4.coerceAtMost(safePending)
                        intra = if (sessions >= 4) 2 else minOf(4, safeCores)
                    } else {
                        val maxSess = (safeCores - 1).coerceIn(2, 4)
                        sessions = maxSess.coerceAtMost(safePending)
                        intra = if (sessions == 1) minOf(2, safeCores) else 1
                    }
                    batch = 1
                }
                else -> {
                    // >= 6 GB 现代机（6/8/12/16 GB 旗舰与平板）：最多 6 路独立 Session × intra=1，彻底榨干大小核全核！
                    val maxSess = when {
                        safeCores >= 8 -> (safeCores - 1).coerceIn(6, 6)
                        safeCores >= 5 -> safeCores - 1
                        safeCores >= 4 -> 3
                        safeCores >= 2 -> 2
                        else -> 1
                    }
                    sessions = maxSess.coerceAtMost(safePending)
                    intra = if (sessions == 1) minOf(2, safeCores) else 1
                    batch = 1
                }
            }
        } else {
            // FP32 回退路径（单 Session ~220 MB RSS）：保守控制 Session 数防 OOM
            val maxSess = when {
                totalMemBytes in 1L..MID_LOW_RAM_TOTAL_BYTES -> 1
                totalMemBytes in (MID_LOW_RAM_TOTAL_BYTES + 1L)..MID_RAM_TOTAL_BYTES -> if (safeCores >= 4) 2 else 1
                safeCores >= 6 -> 3
                safeCores >= 4 -> 2
                else -> 1
            }
            sessions = maxSess.coerceAtMost(safePending)
            intra = (safeCores / sessions).coerceIn(1, 4)
            batch = if (sessions == 1) 4.coerceAtMost(safePending) else 2.coerceAtMost(safePending)
        }

        val decodeWorkers = (sessions + 1).coerceIn(2, minOf(safeCores, 6)).coerceAtMost(safePending)
        val faceIntra = if (safeCores >= 4) 2 else 1
        val queueCap = (sessions * 3).coerceIn(6, 20)

        return ExecutionPlan(
            clipSessions = sessions,
            clipIntraThreads = intra,
            clipBatchSize = batch,
            decodeWorkers = decodeWorkers,
            faceIntraThreads = faceIntra,
            queueCapacity = queueCap,
            isLowRam = false
        )
    }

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

    /**
     * 线程安全的有界 Direct `FloatBuffer` 复用池（Zero-Copy 直传 `OnnxTensor.createTensor`）：
     * 彻底消除每张图 786 KB 的 Java 堆数组分配与推理线程二次拷贝。
     */
    class DirectFloatBufferPool(
        private val floatCount: Int,
        maxRetained: Int
    ) {
        private val queue = ArrayBlockingQueue<FloatBuffer>(maxRetained.coerceAtLeast(1))

        fun acquire(): FloatBuffer {
            val reused = queue.poll()
            if (reused != null) {
                reused.clear()
                return reused
            }
            return ByteBuffer
                .allocateDirect(floatCount * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
        }

        fun release(buffer: FloatBuffer) {
            if (buffer.capacity() == floatCount && buffer.isDirect) {
                buffer.clear()
                queue.offer(buffer)
            }
        }

        fun pooledCount(): Int = queue.size

        fun clear() = queue.clear()
    }
}
