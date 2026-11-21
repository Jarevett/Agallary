package com.agallary.decode

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import com.agallary.util.AppLog
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.ByteBuffer

/**
 * 原生解码通道的**开机自检**。
 *
 * 为什么需要它：
 * 有些机型（实测 Xiaomi 25102RKBEC / Android 17）虽然系统里声明了 AV1 解码器
 * （`c2.qti.av1.decoder` 甚至声明 8192×8192），但 `ImageDecoder` 每次都在
 * **创建解码器**这一步失败，而且要等满 **4 秒**才报错：
 *
 *   Failed to create image decoder with message 'invalid input' Input contained an error.
 *
 * 结果是每张图都白等 4 秒再回退软解。用一张内置的 64×64 AVIF 做一次自检，
 * 就能在**用户点开图片之前**判断这台机的原生通道到底能不能用：
 *   · 能用 → 正常约 30~120ms
 *   · 不能用 → 固定约 4000ms
 * 两者差一个数量级，判定非常可靠。结论永久缓存，换机/系统升级后可在设置里重测。
 */
object NativeSelfTest {

    enum class State(val code: Int) {
        /** 还没测过 */
        UNKNOWN(0),

        /** 原生通道可用 */
        OK(1),

        /** 原生通道不可用（解码器创建失败或超时） */
        UNAVAILABLE(2)
    }

    /** 自检超时：正常机器 100ms 内完成，坏机器固定 4s，6s 足够区分 */
    private const val TIMEOUT_MS = 6_000L

    private val mutex = Mutex()

    @Volatile
    private var running: Boolean = false

    fun stateOf(caps: DeviceCapabilities): State =
        when (caps.nativeSelfTest) {
            State.OK.code -> State.OK
            State.UNAVAILABLE.code -> State.UNAVAILABLE
            else -> State.UNKNOWN
        }

    /**
     * 若尚未得出结论，跑一次自检并把结果写进能力表。
     * 同一进程内多次调用只会真正执行一次。
     */
    suspend fun ensure(context: Context, caps: DeviceCapabilities): State {
        val known = stateOf(caps)
        if (known != State.UNKNOWN) return known
        mutex.withLock {
            val again = stateOf(caps)
            if (again != State.UNKNOWN) return again
            if (running) return State.UNKNOWN
            running = true
            try {
                return run(context, caps)
            } finally {
                running = false
            }
        }
    }

    /** 强制执行一次（设置里的"重新学习"会用到） */
    suspend fun run(context: Context, caps: DeviceCapabilities): State {
        val bytes = runCatching {
            context.assets.open("selftest.avif").use { it.readBytes() }
        }.getOrNull()
        if (bytes == null) {
            AppLog.w("原生自检：内置样本缺失，跳过")
            return State.UNKNOWN
        }
        val started = System.currentTimeMillis()
        val outcome = runCatching { decodeNativeOnce(bytes) }
        val ms = System.currentTimeMillis() - started
        val state = outcome.fold(
            onSuccess = { bmp ->
                bmp.recycle()
                AppLog.i("原生自检：可用，64×64 样本 ${ms}ms")
                State.OK
            },
            onFailure = { t ->
                val message = t.message ?: t::class.java.simpleName
                AppLog.w("原生自检：不可用，64×64 样本失败 ${ms}ms，原因：$message")
                State.UNAVAILABLE
            }
        )
        caps.nativeSelfTest = state.code
        caps.nativeSelfTestMs = ms.toInt()
        if (state == State.UNAVAILABLE) {
            // 原生整体不可用时，尺寸学习没有意义，清掉避免误导判断
            caps.clearSizeLearning()
        }
        return state
    }

    /** 最小的一次原生解码（不做缩放、不设目标尺寸） */
    fun decodeNativeOnce(bytes: ByteArray): Bitmap {
        val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
        return ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = false
        }
    }
}
