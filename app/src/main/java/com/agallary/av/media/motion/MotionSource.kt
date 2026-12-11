package com.agallary.av.media.motion

import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * 统一随机读取抽象：让 `ByteArray` 与 `FileChannel` 共用同一套零耦合策略引擎，
 * 保证 JVM 单测（双通道对照）与 Android 生产流式检测行为 100% 一致且 O(1) 堆占用。
 */
internal interface MotionSource {
    val size: Long
    fun readRange(offset: Long, length: Int): ByteArray?
}

internal class ByteArrayMotionSource(private val data: ByteArray) : MotionSource {
    override val size: Long = data.size.toLong()

    override fun readRange(offset: Long, length: Int): ByteArray? {
        if (offset < 0L || length <= 0 || offset >= size) return null
        val start = offset.toInt()
        val end = minOf(data.size.toLong(), offset + length).toInt()
        if (end <= start) return null
        return data.copyOfRange(start, end)
    }
}

internal class FileChannelMotionSource(
    private val channel: FileChannel,
    override val size: Long = channel.size()
) : MotionSource {

    override fun readRange(offset: Long, length: Int): ByteArray? {
        if (offset < 0L || length <= 0 || offset >= size) return null
        val want = minOf(length.toLong(), size - offset).toInt()
        if (want <= 0) return null
        val buf = ByteArray(want)
        val bb = ByteBuffer.wrap(buf)
        var pos = offset
        while (bb.hasRemaining()) {
            val n = channel.read(bb, pos)
            if (n <= 0) break
            pos += n
        }
        val got = bb.position()
        return when {
            got <= 0 -> null
            got == want -> buf
            else -> buf.copyOf(got)
        }
    }
}

internal object BinaryIo {
    fun readU16Be(b: ByteArray, at: Int): Int =
        ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)

    fun readU16Le(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)

    fun readU32Be(b: ByteArray, at: Int): Long =
        ((b[at].toLong() and 0xFF) shl 24) or
            ((b[at + 1].toLong() and 0xFF) shl 16) or
            ((b[at + 2].toLong() and 0xFF) shl 8) or
            (b[at + 3].toLong() and 0xFF)

    fun readU32Le(b: ByteArray, at: Int): Long =
        (b[at].toLong() and 0xFF) or
            ((b[at + 1].toLong() and 0xFF) shl 8) or
            ((b[at + 2].toLong() and 0xFF) shl 16) or
            ((b[at + 3].toLong() and 0xFF) shl 24)

    fun readU64Be(b: ByteArray, at: Int): Long =
        (readU32Be(b, at) shl 32) or (readU32Be(b, at + 4) and 0xFFFF_FFFFL)

    fun readUintBe(b: ByteArray, at: Int, byteCount: Int): Long {
        var v = 0L
        for (i in 0 until byteCount) {
            v = (v shl 8) or (b[at + i].toLong() and 0xFF)
        }
        return v
    }

    fun ascii(b: ByteArray, at: Int, len: Int): String {
        if (at < 0 || len <= 0 || at + len > b.size) return ""
        return String(b, at, len, Charsets.US_ASCII)
    }

    fun isPrintableAscii4(b: ByteArray, at: Int): Boolean {
        if (at < 0 || at + 4 > b.size) return false
        for (i in 0 until 4) {
            val c = b[at + i].toInt() and 0xFF
            if (c < 32 || c > 126) return false
        }
        return true
    }

    fun indexOf(haystack: ByteArray, needle: ByteArray, from: Int = 0, to: Int = haystack.size): Int {
        if (needle.isEmpty()) return from
        val limit = minOf(to, haystack.size) - needle.size
        var i = maxOf(0, from)
        val first = needle[0]
        while (i <= limit) {
            if (haystack[i] == first) {
                var ok = true
                for (j in 1 until needle.size) {
                    if (haystack[i + j] != needle[j]) {
                        ok = false
                        break
                    }
                }
                if (ok) return i
            }
            i++
        }
        return -1
    }

    fun contains(haystack: ByteArray, needle: ByteArray, from: Int = 0, to: Int = haystack.size): Boolean =
        indexOf(haystack, needle, from, to) >= 0
}
