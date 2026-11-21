package com.agallary.decode

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.SystemClock
import com.radzivon.bartoshyk.avif.coder.Coder
import com.radzivon.bartoshyk.avif.coder.PreferredColorConfig
import com.agallary.AgallaryApp
import com.agallary.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer

/**
 * 通道标定：**同一个解码任务，两条通道各跑一遍，谁快用谁**。
 *
 * 为什么需要它：以前默认「系统原生一定比软解快」，实测并不成立 ——
 * 天玑 8100（Note 11T Pro+）上，同一张 4000×3000：
 *   · ImageDecoder 469ms
 *   · 内置 libavif（3.0.0，多线程）204~224ms
 * 软解快一倍。而骁龙 25102RKBEC 上 ImageDecoder 根本用不了，只能走直连/软解。
 *
 * 所以这里不写死任何机型：开机时用内置的 1024×768 样本各解 3 次取最快值，
 * 差距超过 15% 就把「AUTO 优先走软解」记进能力表，之后照此执行。
 * 换版本或点「重新学习本机解码能力」会重新标定。
 */
object ChannelCalibration {

    private const val SAMPLE = "calib.avif"

    /** 软解要快出这个比例才改策略，避免测量噪声导致来回摇摆 */
    private const val MARGIN = 0.85

    suspend fun ensure(caps: DeviceCapabilities): Int = withContext(Dispatchers.Default) {
        val known = caps.channelPref
        if (known != 0) return@withContext known

        // 原生通道本身就是坏的，没什么可比的
        if (NativeSelfTest.stateOf(caps) == NativeSelfTest.State.UNAVAILABLE) {
            caps.channelPref = PREF_NATIVE // 不需要改策略，直连会接管
            AppLog.i("通道标定：原生通道不可用，跳过比较")
            return@withContext caps.channelPref
        }

        val bytes = runCatching {
            AgallaryApp.context.assets.open(SAMPLE).use { it.readBytes() }
        }.getOrNull() ?: return@withContext 0

        val nativeMs = runCatching { bestOf(3) { decodeNative(bytes) } }.getOrNull()
        val softMs = runCatching { bestOf(3) { decodeSoftware(bytes) } }.getOrNull()
        if (nativeMs == null || softMs == null) {
            AppLog.w("通道标定：测量失败（原生=$nativeMs 软解=$softMs），保持默认")
            return@withContext 0
        }

        val preferSoft = softMs < nativeMs * MARGIN
        caps.channelPref =
            if (preferSoft) PREF_SOFTWARE else PREF_NATIVE
        AppLog.i(
            "通道标定：原生 ${nativeMs}ms、软解 ${softMs}ms → " +
                (if (preferSoft) "AUTO 优先软解" else "AUTO 优先原生")
        )
        caps.channelPref
    }

    private inline fun bestOf(times: Int, block: () -> Unit): Long {
        var best = Long.MAX_VALUE
        repeat(times) {
            val started = SystemClock.elapsedRealtime()
            block()
            val elapsed = SystemClock.elapsedRealtime() - started
            if (elapsed < best) best = elapsed
        }
        return best
    }

    private fun decodeNative(bytes: ByteArray) {
        val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = false
        }
        bitmap.recycle()
    }

    private fun decodeSoftware(bytes: ByteArray) {
        val bitmap: Bitmap = Coder().decode(bytes, PreferredColorConfig.RGBA_8888)
        bitmap.recycle()
    }
}
