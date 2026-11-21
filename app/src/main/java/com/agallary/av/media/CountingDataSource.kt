package com.agallary.av.media

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener

/**
 * 统计读取字节数的 DataSource —— 用来算"真实时码率"。
 *
 * ExoPlayer 的 `Format.bitrate` 对本地文件常常是 0（容器里没写），而且即使有也是**整轨平均值**，
 * 播放过程中永远不变，看起来就像"码率不动"。真正能反映实时码率的只有"这段时间实际喂进去多少字节"，
 * 而字节数是 DataSource 层唯一能拿到的地方（Renderer 只暴露帧数、不暴露字节数）。
 *
 * 所以包一层统计 read() 的返回值，UI 每 800ms 取一次差值除以时间，就是瞬时码率。
 */
@OptIn(UnstableApi::class)
class CountingDataSource(private val delegate: DataSource) : DataSource {

    companion object {
        /** 累计读到的字节数（多实例共享，同一个播放器只用一个） */
        @Volatile
        var totalBytes: Long = 0L
            private set

        fun reset() {
            totalBytes = 0L
        }

        fun bytesSince(snapshot: Long): Long = (totalBytes - snapshot).coerceAtLeast(0)

        class Factory(private val upstream: DataSource.Factory) : DataSource.Factory {
            override fun createDataSource(): DataSource = CountingDataSource(upstream.createDataSource())
        }
    }

    private var reads = 0

    override fun open(dataSpec: DataSpec): Long = delegate.open(dataSpec)

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val read = delegate.read(buffer, offset, length)
        if (read > 0) {
            totalBytes += read
            reads++
            if (reads % 64 == 0) {
                com.agallary.util.AppLog.i("字节统计：read=$reads 累计=${totalBytes / 1024}KB")
            }
        }
        return read
    }

    override fun close() = delegate.close()

    override fun getUri(): Uri? = delegate.uri

    override fun getResponseHeaders(): Map<String, List<String>> = delegate.responseHeaders

    override fun addTransferListener(transferListener: TransferListener) = delegate.addTransferListener(transferListener)
}
