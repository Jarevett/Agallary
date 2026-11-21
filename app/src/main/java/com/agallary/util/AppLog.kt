package com.agallary.util

import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 统一日志出口。
 *
 * 1.2.0 改动（按用户要求"把日志加回来，方便排查"）：
 * · 不再区分正式版/调试版，**正式版也会记录**，由设置里的开关控制（默认开）；
 * · 除 logcat 外，还在内存里保留最近 800 行环形缓冲，
 *   这样用户可以「设置 → 导出诊断日志」直接把现场发过来，不必连电脑跑 adb。
 *
 * 1.2.1 新增**文件日志**：部分机型（如 HyperOS 的 user 版本）把 logcat 整体关掉了
 * （`persist.sys.offlinelog.logcat=false`，`adb logcat` 输出 0 行），
 * 只靠内存缓冲没法在崩溃/重启后回看。所以同时把每条日志追加到
 * `Android/data/<包名>/files/log/avif-tool.log`，这个目录 adb 可直接 pull，
 * 用户也能在文件管理器里找到并发出来。超过 512KB 自动滚存一份 .1 旧文件。
 */
object AppLog {

    private const val TAG = "Agallary"
    private const val MAX_LINES = 800
    private const val MAX_FILE_BYTES = 512L * 1024L

    /**
     * 由设置控制。默认值随构建类型走：
     * debug/probe 包默认开（方便排查），release 默认关（正式版不写日志，用户可在设置里手动打开）。
     */
    @Volatile
    var enabled: Boolean = com.agallary.BuildConfig.DEBUG

    /** 文件日志的落点；为空表示只写内存与 logcat */
    @Volatile
    private var sink: File? = null

    private val buffer = ArrayDeque<String>(MAX_LINES)
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val fileFormat = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    /**
     * 指定文件日志落点（由 Application 启动时调用）。
     * 传 null 可关闭文件日志。
     */
    fun attachFile(file: File?) {
        sink = file
        if (file != null && enabled) {
            runCatching {
                file.parentFile?.mkdirs()
                if (file.length() > MAX_FILE_BYTES) {
                    val old = File(file.parentFile, file.name + ".1")
                    runCatching { old.delete() }
                    runCatching { file.renameTo(old) }
                }
                file.appendText("===== 进程启动 ${fileFormat.format(Date())} =====\n")
            }
        }
    }

    /** 当前文件日志路径（给诊断报告用） */
    fun filePath(): String? = sink?.absolutePath

    /** 把内存里的日志立刻刷到文件（导出诊断前调用，保证完整） */
    fun flushToFile() {
        val target = sink ?: return
        runCatching {
            target.parentFile?.mkdirs()
            target.appendText(recentLines().joinToString("\n", postfix = "\n"))
        }
    }

    fun d(message: String) = write("D", message, null)

    fun i(message: String) = write("I", message, null)

    fun w(message: String) = write("W", message, null)

    fun e(message: String, throwable: Throwable? = null) = write("E", message, throwable)

    private fun write(level: String, message: String, throwable: Throwable?) {
        if (!enabled) return
        val thread = Thread.currentThread().name
        val line = "${timeFormat.format(Date())} $level [$thread] $message"
        synchronized(buffer) {
            if (buffer.size >= MAX_LINES) buffer.removeFirst()
            buffer.addLast(line)
        }
        // 追加到文件：单行 IO 很小，且失败绝不影响主流程
        sink?.let { file ->
            runCatching {
                file.parentFile?.mkdirs()
                file.appendText("${fileFormat.format(Date())} $level [${trimThread(thread)}] $message\n")
                if (throwable != null) {
                    file.appendText("  ↳ ${throwable::class.java.simpleName}: ${throwable.message}\n")
                }
            }
        }
        when (level) {
            "D" -> Log.d(TAG, message)
            "I" -> Log.i(TAG, message)
            "W" -> Log.w(TAG, message)
            else -> Log.e(TAG, message, throwable)
        }
    }

    /** 线程名太长（如 DefaultDispatcher-worker-3）截短，日志更好读 */
    private fun trimThread(name: String): String =
        if (name.length <= 12) name else name.take(12)

    /** 导出用：最近的全部日志行 */
    fun recentLines(): List<String> = synchronized(buffer) { buffer.toList() }

    fun clearBuffer() {
        synchronized(buffer) { buffer.clear() }
    }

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
