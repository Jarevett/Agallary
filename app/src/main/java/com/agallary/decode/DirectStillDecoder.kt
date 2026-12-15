package com.agallary.decode

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.SystemClock
import android.view.Surface
import com.agallary.util.AppLog
import com.agallary.util.PerfTrace
import java.nio.ByteBuffer

/**
 * 第三条解码通道：**直连 MediaCodec 解 AVIF 静帧**。
 *
 * 为什么需要它：部分 ROM 上 `ImageDecoder` 的 AVIF 通路整体坏掉（实测
 * Xiaomi 25102RKBEC / Android 17：任何 AVIF 都固定卡 4 秒后报
 * `Failed to create image decoder`），但同一台机器上 `video/av01` 的
 * 厂商解码器完全正常。此时唯一的出路是自己取码流、自己喂解码器。
 *
 * 做法（三步，全部在本机实测过）：
 *   1. [AvifItemExtractor] 从容器里取主图的 extents（码流）与 av1C（csd-0）；
 *   2. `MediaCodec` 按 `video/av01` 解一帧到 [GlFrameReader] 的 Surface；
 *      带 Alpha 时再开一路解码器解 auxl 辅助图；
 *   3. GPU 采样 external texture，YUV→RGB 与缩放一次完成，读回成 Bitmap。
 *
 * 实测（25102RKBEC，1200×2608 屏幕）：
 *   1024×768 → 71ms｜4000×3000 → 450ms｜7678×4314（缩到 6109×3432）→ 1.5s
 *   同一台机软解分别是 600ms / 1726ms / 11157ms。
 *
 * 线程约束：整个 [decode] 必须在同一个线程上跑完（EGL 上下文与 SurfaceTexture 都是线程绑定的）。
 */
object DirectStillDecoder {

    private const val MIME = "video/av01"

    /** 送帧阶段最多等多久（解码器拿不到输入缓冲通常意味着它已经不工作了） */
    private const val FEED_TIMEOUT_US = 5_000_000L

    /** 等第一帧输出 */
    private const val FRAME_TIMEOUT_MS = 10_000L

    /** 纹理取帧的超时（帧已经渲染完，正常只要几毫秒） */
    private const val TEXTURE_TIMEOUT_MS = 2_000L

    /**
     * 解码器能接受的最小边长。
     *
     * 实测：64×64 在 `configure` 阶段就抛 `IllegalArgumentException`（native_configure 失败），
     * 128×128 / 192 / 256 全部正常。这里取 128 作为安全下限，更小的图交给软解
     * （反正只有几百微秒）。
     */
    const val MIN_EDGE = 128

    /**
     * 直连通道的失败。
     * @param fatal 解码器**创建**就失败 —— 这台机器的直连通道本身不通，永久停用
     * @param sizeUnsupported 只是这个尺寸不支持（create 成功、configure 被拒）——
     *        把该尺寸记进缓存即可，不能连累其它尺寸
     */
    class Failure(
        message: String,
        val fatal: Boolean = false,
        val sizeUnsupported: Boolean = false
    ) : Exception(message)

    data class Output(
        val bitmap: Bitmap,
        /** 是否成功合成了 Alpha（false 表示按不透明处理） */
        val alpha: Boolean,
        /** 容器里有 Alpha，但这台机的直连通道解不出来 */
        val alphaFailed: Boolean,
        val srcWidth: Int,
        val srcHeight: Int,
        /** 从送帧到拿到帧的耗时 */
        val decodeMs: Long,
        /** GPU 渲染 + 读回的耗时 */
        val blitMs: Long
    )

    /**
     * 解一张 AVIF。
     * @param budgetPx 位图像素预算（超过则在 GPU 里缩放）
     */
    fun decode(
        bytes: ByteArray,
        budgetPx: Long,
        trace: PerfTrace? = null,
        allowAlpha: Boolean = true,
        codecName: String? = null,
        parsedHint: AvifItemExtractor.Result? = null
    ): Output {
        val container = parsedHint ?: AvifItemExtractor.parse(bytes)
        val item = container.primary
        // allowAlpha=false：本机已知解不了 monochrome 辅助图，别再浪费一次 configure
        val alphaItem = container.alpha?.takeIf { it.hasPayload && allowAlpha }
        val dst = fitBudget(item.width, item.height, budgetPx)
        val gl = GlFrameReader(item.width, item.height, dst.first, dst.second)
        var colorCodec: MediaCodec? = null
        var alphaCodec: MediaCodec? = null
        try {
            gl.init(alphaItem != null)
            trace?.mark("直连就绪")
            AppLog.i("直连步骤：GL 就绪（Alpha=${alphaItem != null}）")

            val decodeStart = SystemClock.elapsedRealtime()

            // 串行解码：先 Alpha 再主图。8K 下同时开两个硬件解码器，
            // 第二个实例几秒后会失效（实测 Invalid to call at Released state）。
            var alphaOk = false
            var alphaFailed = false
            if (alphaItem != null) {
                // Alpha 解不出来不该拖累整张图：降级成不透明（快照纹理初始化就是全白），
                // 总比为了透明度退回 10 秒的软解强。
                try {
                    val alphaPayload = AvifItemExtractor.payloadOf(bytes, alphaItem)
                    gl.resetAlphaFrameReady()
                    alphaCodec = start(alphaItem, alphaPayload, gl.alphaOutputSurface!!)
                    AppLog.i("直连步骤：Alpha 解码器已启动（${alphaItem.width}×${alphaItem.height}）")
                    if (!awaitFirstFrame(alphaCodec, FRAME_TIMEOUT_MS)) {
                        throw Failure("Alpha 辅助图解码超时")
                    }
                    if (!gl.awaitNewAlphaFrame(TEXTURE_TIMEOUT_MS)) throw Failure("Alpha 取纹理超时")
                    // 快照到普通纹理后就能把这一路解码器放掉，给主图腾出硬件实例
                    gl.snapshotAlpha()
                    alphaOk = true
                    AppLog.i("直连步骤：Alpha 已快照")
                } catch (t: Throwable) {
                    alphaFailed = true
                    AppLog.w("Alpha 辅助图解码失败，本张按不透明处理：${t.message ?: t::class.java.simpleName}")
                } finally {
                    releaseCodec(alphaCodec)
                    alphaCodec = null
                }
            }

            val colorPayload = AvifItemExtractor.payloadOf(bytes, item)
            gl.resetColorFrameReady()
            colorCodec = start(item, colorPayload, gl.surface, codecName)
            AppLog.i("直连步骤：主图解码器已启动（${item.width}×${item.height}）")
            if (!awaitFirstFrame(colorCodec, FRAME_TIMEOUT_MS)) {
                throw Failure("主图解码超时（${FRAME_TIMEOUT_MS}ms 没有输出帧）")
            }
            if (!gl.awaitNewColorFrame(TEXTURE_TIMEOUT_MS)) throw Failure("主图取纹理超时")

            val decodeMs = SystemClock.elapsedRealtime() - decodeStart
            trace?.mark("直连出帧")

            releaseCodec(colorCodec)
            colorCodec = null

            val blitStart = SystemClock.elapsedRealtime()
            val rawBitmap = gl.renderAndRead()
            val bitmap = if (item.rotationDegrees != 0 || item.mirrorAxis >= 0) {
                HdrNativeDecoder.applyAvifOrientation(rawBitmap, item.rotationDegrees, item.mirrorAxis)
            } else rawBitmap
            val blitMs = SystemClock.elapsedRealtime() - blitStart
            trace?.mark("直连读回")

            val swapped = item.rotationDegrees % 180 != 0
            val dispSrcW = if (swapped) item.height else item.width
            val dispSrcH = if (swapped) item.width else item.height
            AppLog.i(
                "直连硬解成功：${dispSrcW}×${dispSrcH} → ${bitmap.width}×${bitmap.height}" +
                    "，Alpha=${alphaItem != null}，解码 ${decodeMs}ms，读回 ${blitMs}ms"
            )
            return Output(
                bitmap = bitmap,
                alpha = alphaOk,
                alphaFailed = alphaFailed,
                srcWidth = dispSrcW,
                srcHeight = dispSrcH,
                decodeMs = decodeMs,
                blitMs = blitMs
            )
        } finally {
            runCatching { releaseCodec(colorCodec) }
            runCatching { releaseCodec(alphaCodec) }
            runCatching { gl.release() }
        }
    }

    /** 是否值得尝试直连（只看容器头，不碰设备） */
    fun containerEligible(container: AvifProbe.ContainerInfo?): Boolean {
        if (container == null) return false
        if (container.grid) return false
        return container.maxEdge >= MIN_EDGE
    }

    // ------------------------------------------------------------------ 解码器

    private fun start(
        item: AvifItemExtractor.Item,
        payload: ByteArray,
        surface: Surface,
        codecName: String? = null
    ): MediaCodec {
        val format = MediaFormat.createVideoFormat(MIME, item.width, item.height).apply {
            setByteBuffer("csd-0", ByteBuffer.wrap(csdFor(item, payload)))
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, payload.size + 8192)
        }
        val codec = try {
            if (codecName != null) MediaCodec.createByCodecName(codecName)
            else MediaCodec.createDecoderByType(MIME)
        } catch (t: Throwable) {
            throw Failure("创建 AV1 解码器失败：${t.message ?: t::class.java.simpleName}", fatal = true)
        }
        try {
            codec.configure(format, surface, null, 0)
            codec.start()
        } catch (t: Throwable) {
            runCatching { codec.release() }
            throw Failure(
                "配置解码器失败（${item.width}×${item.height}）：${t.message ?: t::class.java.simpleName}",
                fatal = false,
                sizeUnsupported = true
            )
        }
        try {
            feedOneFrame(codec, payload)
        } catch (t: Throwable) {
            runCatching { releaseCodec(codec) }
            throw t
        }
        return codec
    }

    /**
     * csd-0 用容器里的 av1C。
     *
     * 坑：libavif 之类编码器常把序列头放在 item 码流里，av1C 的 configOBUs 是空的，
     * 此时把码流里的序列头 OBU 追加到 csd-0 后面 —— 实测两种情况都能解，
     * 但补上更利于硬件解码器初始化。
     */
    private fun csdFor(item: AvifItemExtractor.Item, payload: ByteArray): ByteArray {
        val av1c = item.av1c
            ?: throw Failure("容器里没有 av1C 配置", fatal = true)
        if (av1c.size > 4) return av1c
        val seq = AvifItemExtractor.sequenceHeaderObu(payload) ?: return av1c
        return av1c + seq
    }

    private fun feedOneFrame(codec: MediaCodec, payload: ByteArray) {
        val index = codec.dequeueInputBuffer(FEED_TIMEOUT_US)
        if (index < 0) throw Failure("解码器 ${FEED_TIMEOUT_US / 1000}ms 内没有给输入缓冲（可能已卡死）")
        val buffer = codec.getInputBuffer(index) ?: throw Failure("输入缓冲为空")
        buffer.clear()
        if (buffer.capacity() < payload.size) {
            throw Failure("输入缓冲 ${buffer.capacity()}B 装不下码流 ${payload.size}B")
        }
        buffer.put(payload)
        codec.queueInputBuffer(index, 0, payload.size, 0L, MediaCodec.BUFFER_FLAG_KEY_FRAME)

        // 静帧只有一帧，补一个 EOS 让解码器把帧吐出来
        val eos = codec.dequeueInputBuffer(FEED_TIMEOUT_US)
        if (eos >= 0) {
            codec.queueInputBuffer(eos, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        }
    }

    /** 等解码器把第一帧渲染到 Surface 上（过滤 0 字节 EOS/配置缓冲，防止 Exynos 解码器出黑帧） */
    private fun awaitFirstFrame(codec: MediaCodec, timeoutMs: Long): Boolean {
        val info = MediaCodec.BufferInfo()
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            val index = codec.dequeueOutputBuffer(info, 2_000)
            if (index >= 0) {
                val render = info.size > 0
                codec.releaseOutputBuffer(index, render)
                if (render) return true
                if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return false
            }
        }
        return false
    }

    private fun releaseCodec(codec: MediaCodec?) {
        if (codec == null) return
        runCatching { codec.stop() }
        runCatching { codec.release() }
    }

    /** 按位图预算算输出尺寸；不需要缩放时原样返回 */
    fun fitBudget(width: Int, height: Int, budgetPx: Long): Pair<Int, Int> {
        val pixels = width.toLong() * height
        if (pixels <= budgetPx) return width to height
        val scale = kotlin.math.sqrt(budgetPx.toDouble() / pixels.toDouble())
        return maxOf(1, (width * scale).toInt()) to maxOf(1, (height * scale).toInt())
    }
}
