package com.agallary.av.media

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * 零拷贝实况视频切片数据源：
 * 直接通过 `ParcelFileDescriptor` + `FileChannel` 将 ExoPlayer 的读取窗口锁定在原文件的
 * `[segment.offset, segment.offset + segment.length)` 区间内，彻底免去把 8K / 100MB 实况视频
 * 先拷贝到 cacheDir 临时文件的磁盘 I/O 与延迟，同时严格屏蔽尾部被裁切的 SEF / LIVE_ / vivo uuid 字节。
 */
@OptIn(UnstableApi::class)
class MotionPhotoSliceDataSource(
    private val context: Context,
    private val sourceUri: Uri,
    private val segment: MotionPhoto.Segment
) : BaseDataSource(/* isNetwork = */ false) {

    private var pfd: ParcelFileDescriptor? = null
    private var inputStream: FileInputStream? = null
    private var channel: FileChannel? = null
    private var readPos: Long = 0L
    private var bytesRemaining: Long = 0L
    private var opened: Boolean = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        try {
            val descriptor = MotionPhoto.openReadPfd(context, sourceUri)
                ?: throw IOException("无法打开实况源文件描述符: $sourceUri")
            val fis = FileInputStream(descriptor.fileDescriptor)
            val ch = fis.channel
            val fileSize = ch.size()
            if (fileSize <= 0L || segment.offset < 0L || segment.length <= 0L || segment.end > fileSize) {
                runCatching { ch.close() }
                runCatching { fis.close() }
                runCatching { descriptor.close() }
                throw IOException("实况切片越界: offset=${segment.offset} len=${segment.length} fileSize=$fileSize")
            }

            if (dataSpec.position < 0L || dataSpec.position > segment.length) {
                runCatching { ch.close() }
                runCatching { fis.close() }
                runCatching { descriptor.close() }
                throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            }

            val avail = segment.length - dataSpec.position
            bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                minOf(dataSpec.length, avail)
            } else {
                avail
            }
            readPos = segment.offset + dataSpec.position
            pfd = descriptor
            inputStream = fis
            channel = ch
            opened = true
            transferStarted(dataSpec)
            return bytesRemaining
        } catch (e: DataSourceException) {
            throw e
        } catch (e: IOException) {
            throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val ch = channel ?: return C.RESULT_END_OF_INPUT
        val toRead = minOf(length.toLong(), bytesRemaining).toInt()
        val n = try {
            ch.read(ByteBuffer.wrap(buffer, offset, toRead), readPos)
        } catch (e: IOException) {
            throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        }
        if (n <= 0) return C.RESULT_END_OF_INPUT
        readPos += n
        bytesRemaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri = sourceUri

    override fun close() {
        runCatching { channel?.close() }
        runCatching { inputStream?.close() }
        runCatching { pfd?.close() }
        channel = null
        inputStream = null
        pfd = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    class Factory(
        private val context: Context,
        private val sourceUri: Uri,
        private val segment: MotionPhoto.Segment
    ) : DataSource.Factory {
        private val appContext = context.applicationContext
        override fun createDataSource(): DataSource =
            MotionPhotoSliceDataSource(appContext, sourceUri, segment)
    }

    companion object {
        /** 快速检查该 Uri 是否支持 FileChannel 随机切片直播（seekable 且边界合法） */
        fun canStream(context: Context, uri: Uri, segment: MotionPhoto.Segment): Boolean {
            if (segment.offset < 0L || segment.length <= 0L) return false
            val pfd = MotionPhoto.openReadPfd(context, uri) ?: return false
            return runCatching {
                pfd.use { descriptor ->
                    FileInputStream(descriptor.fileDescriptor).channel.use { ch ->
                        val size = ch.size()
                        size > 0L && segment.end <= size
                    }
                }
            }.getOrDefault(false)
        }
    }
}
