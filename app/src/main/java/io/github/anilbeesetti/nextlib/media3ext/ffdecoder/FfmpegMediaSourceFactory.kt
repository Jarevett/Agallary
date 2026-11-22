package io.github.anilbeesetti.nextlib.media3ext.ffdecoder

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaExtractor
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import java.io.IOException

/**
 * 用 FFmpeg（libavformat）解封装的 MediaSource —— 专门伺候 Media3 自带 Extractor 不认的容器：
 * **Ogg(.ogv/.oga/.ogg)、ASF(.wmv/.wma)、MPEG-PS(.mpg/.vob)**，顺带覆盖所有自包含格式。
 *
 * 这是 NextLib 原版 `FfmpegMediaSourceFactory` 的精简重写：解封装路径去掉了字幕/ASS 附件那套包装，
 * 只保留"主视频轨 + 音频轨"。注意 libass.so 仍然随包发布：libmedia3ext.so 链接了它（NEEDED），
 * 而且 NextRenderersFactory 会创建 FfmpegTextRenderer。要去掉它得改渲染器并重编 aar。
 */
@UnstableApi
class FfmpegMediaSourceFactory(private val dataSources: DataSource.Factory) {

    fun createMediaSource(item: MediaItem): MediaSource {
        // Media3 1.11 会在同一线程上"先建 DataSource 再建 extractor"，这里用 ThreadLocal 配对。
        val pending = ThreadLocal<ReopeningDataSource>()
        val factory = DataSource.Factory {
            check(pending.get() == null) { "Unconsumed FFmpeg source reader" }
            ReopeningDataSource(dataSources.createDataSource()).also(pending::set)
        }
        val primary = item.buildUpon()
            .setSubtitleConfigurations(emptyList())
            .setClippingConfiguration(MediaItem.ClippingConfiguration.UNSET)
            .build()
        return ProgressiveMediaSource.Factory(factory, ProgressiveMediaExtractor.Factory { _ ->
            val source = checkNotNull(pending.get()) { "FFmpeg extractor requires its loader's reader" }
            pending.remove()
            FfmpegProgressiveMediaExtractor(source)
        }).createMediaSource(primary)
    }
}

/**
 * FFmpeg 的 seek 是"重新打开 + 从关键帧重读"，必须复用同一个 DataSource（保留 headers / URI 授权 /
 * 请求边界），所以包一层可重开的代理。
 */
@UnstableApi
internal class ReopeningDataSource(private val delegate: DataSource) : DataSource {
    private lateinit var request: DataSpec
    private var end = C.LENGTH_UNSET.toLong()
    var position = 0L
        private set
    var length = C.LENGTH_UNSET.toLong()
        private set
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        request = dataSpec
        position = dataSpec.position
        opened = true
        val remaining = delegate.open(dataSpec)
        end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) C.LENGTH_UNSET.toLong()
        else Math.addExact(dataSpec.position, dataSpec.length)
        length = if (remaining == C.LENGTH_UNSET.toLong()) C.LENGTH_UNSET.toLong()
        else Math.addExact(position, remaining)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        if (length == 0) 0
        else if (end != C.LENGTH_UNSET.toLong() && position == end) C.RESULT_END_OF_INPUT
        else delegate.read(buffer, offset, length).also { if (it > 0) position += it }

    fun seek(offset: Long): Long {
        if (offset < request.position || (end != C.LENGTH_UNSET.toLong() && offset > end)) {
            throw IOException("FFmpeg seek outside request: $offset")
        }
        if (offset == position) return position
        close()
        position = offset
        if (end != C.LENGTH_UNSET.toLong() && offset == end) return position
        val spec = request.buildUpon().setPosition(offset).setLength(
            if (end == C.LENGTH_UNSET.toLong()) C.LENGTH_UNSET.toLong() else end - offset,
        ).build()
        opened = true
        delegate.open(spec)
        return position
    }

    override fun close() {
        if (opened) { opened = false; delegate.close() }
    }

    override fun getUri(): Uri? = delegate.uri
    override fun getResponseHeaders(): Map<String, List<String>> = delegate.responseHeaders
    override fun addTransferListener(transferListener: TransferListener) = delegate.addTransferListener(transferListener)
}
