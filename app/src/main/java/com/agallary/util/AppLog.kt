package com.agallary.util

import android.util.Log
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 统一日志出口：logcat + 文件（filesDir/log/agallary.log，超过 512KB 滚存一份 .1）。
 *
 * 默认值随构建类型：release 关（BuildConfig.LOG_DEFAULT=false），debug/benchmark/profiling 开
 * （性能脚本从 benchmark 包的 logcat 取 `[Index] first content frame` 等打点）。
 * 运行时由设置里的「调试日志」控制，AgallaryApp 从进程启动起就按设置同步 [enabled]。
 *
 * 文件日志的由来（1.2.1）：部分机型（如 HyperOS 的 user 版本）把 logcat 整体关掉了，
 * 只能靠文件在崩溃/重启后回看（adb run-as 可取）。
 */
object AppLog {

    private const val TAG = "Agallary"
    private const val MAX_FILE_BYTES = 512L * 1024L

    @Volatile
    var enabled: Boolean = com.agallary.BuildConfig.LOG_DEFAULT

    /** 文件日志的落点；为空表示只写 logcat */
    @Volatile
    private var sink: File? = null

    // DateTimeFormatter 线程安全（SimpleDateFormat 不是，而日志会从多个线程同时调用）
    private val fileFormat = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS", Locale.US)

    private fun now(): String = LocalDateTime.now().format(fileFormat)

    /**
     * 指定文件日志落点（由 Application 启动时调用）。
     * 传 null 可关闭文件日志。
     */
    fun attachFile(file: File?) {
        sink = file
        if (file != null && enabled) {
            writer.execute {
                runCatching {
                    file.parentFile?.mkdirs()
                    if (file.length() > MAX_FILE_BYTES) {
                        val old = File(file.parentFile, file.name + ".1")
                        runCatching { old.delete() }
                        runCatching { file.renameTo(old) }
                    }
                    file.appendText("===== 进程启动 ${now()} =====\n")
                }
            }
        }
    }

    fun logFile(): File? = sink

    fun hasFileLog(): Boolean = sink?.let { f ->
        (f.isFile && f.length() > 0L) ||
            File(f.parentFile, f.name + ".1").let { o -> o.isFile && o.length() > 0L }
    } ?: false

    fun onEnabledChanged(nowEnabled: Boolean) {
        val file = sink ?: return
        if (!nowEnabled) return
        runCatching {
            writer.execute {
                runCatching {
                    file.parentFile?.mkdirs()
                    if (file.isFile && file.length() > MAX_FILE_BYTES) {
                        runCatching { out?.close() }
                        out = null
                        val old = File(file.parentFile, file.name + ".1")
                        runCatching { old.delete() }
                        runCatching { file.renameTo(old) }
                    }
                    if (!file.isFile || file.length() == 0L) {
                        file.appendText("===== 开启调试日志 ${now()} =====\n")
                    }
                }
            }
        }
    }

    fun flushBlocking(timeoutMs: Long = 1_000L) {
        if (sink == null) return
        val latch = java.util.concurrent.CountDownLatch(1)
        val scheduled = runCatching {
            writer.execute {
                try {
                    flushPending()
                } finally {
                    latch.countDown()
                }
            }
        }.isSuccess
        if (scheduled) {
            runCatching { latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS) }
        }
    }

    fun d(message: String) = write("D", message, null)

    fun i(message: String) = write("I", message, null)

    fun w(message: String) = write("W", message, null)

    fun e(message: String, throwable: Throwable? = null) = write("E", message, throwable)

    private fun write(level: String, message: String, throwable: Throwable?) {
        if (!enabled) return
        // 追加到文件：交给单线程写入器，调用线程（常常是主线程）不做文件 IO
        if (sink != null) {
            val thread = Thread.currentThread().name
            val fileLine = buildString {
                append(now()).append(' ').append(level)
                append(" [").append(trimThread(thread)).append("] ").append(message).append('\n')
                if (throwable != null) {
                    append("  ↳ ").append(throwable::class.java.simpleName).append(": ")
                        .append(throwable.message).append('\n')
                }
            }
            enqueue(fileLine)
        }
        when (level) {
            "D" -> Log.d(TAG, message)
            "I" -> Log.i(TAG, message)
            "W" -> Log.w(TAG, message)
            else -> Log.e(TAG, message, throwable)
        }
    }

    // ---------------- 异步文件写入 ----------------

    /**
     * 单线程写入器：队列从空变非空时排一次 1 秒后的刷写（攒满 [FLUSH_LINES] 行立即刷）。
     * 以前是 scheduleWithFixedDelay 每秒醒一次，日志关着也在整个进程生命周期里每秒唤醒。
     */
    private val writer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "AppLog-writer").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    private const val FLUSH_LINES = 64
    private val pending = java.util.concurrent.ConcurrentLinkedQueue<String>()
    private val pendingCount = java.util.concurrent.atomic.AtomicInteger(0)
    private val flushScheduled = java.util.concurrent.atomic.AtomicBoolean(false)
    private var out: java.io.BufferedWriter? = null
    private var outFile: File? = null

    private fun enqueue(line: String) {
        pending.add(line)
        if (pendingCount.incrementAndGet() >= FLUSH_LINES) {
            pendingCount.set(0)
            runCatching { writer.execute { flushPending() } }
        } else if (flushScheduled.compareAndSet(false, true)) {
            runCatching {
                writer.schedule({ flushScheduled.set(false); flushPending() }, 1, java.util.concurrent.TimeUnit.SECONDS)
            }.onFailure { flushScheduled.set(false) }
        }
    }

    /** 只在写线程上调用 */
    private fun flushPending() {
        val target = sink ?: run { pending.clear(); return }
        if (pending.isEmpty()) return
        runCatching {
            if (out == null || outFile != target) {
                runCatching { out?.close() }
                target.parentFile?.mkdirs()
                out = java.io.BufferedWriter(java.io.FileWriter(target, true), 16 * 1024)
                outFile = target
            }
            val w = out!!
            while (true) {
                val line = pending.poll() ?: break
                w.write(line)
            }
            w.flush()
        }.onFailure {
            runCatching { out?.close() }
            out = null
        }
    }

    /**
     * 热路径日志（滚动、缩略图、帧统计）只在 debug 包里打：
     * 正式版即使打开了诊断日志，也不在每帧/每格子上做字符串拼接。
     */
    val verbose: Boolean get() = com.agallary.BuildConfig.DEBUG && enabled

    /** 线程名太长（如 DefaultDispatcher-worker-3）截短，日志更好读 */
    private fun trimThread(name: String): String =
        if (name.length <= 12) name else name.take(12)

    /** 记一段耗时：trace("软解码") { ... } */
    inline fun <T> trace(label: String, block: () -> T): T {
        if (!enabled) return block()
        val start = System.currentTimeMillis()
        return try {
            val result = block()
            d("$label 完成，耗时 ${System.currentTimeMillis() - start} ms")
            result
        } catch (t: Throwable) {
            e("$label 抛异常，耗时 ${System.currentTimeMillis() - start} ms", t)
            throw t
        }
    }
}
