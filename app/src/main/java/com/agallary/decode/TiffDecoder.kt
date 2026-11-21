package com.agallary.decode

import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import com.agallary.util.AppLog
import com.agallary.util.PerfTrace
import java.util.zip.Inflater

/**
 * 自包含的 TIFF 解码器（只读，不依赖任何第三方库）。
 *
 * 为什么自己写：Android 没有系统 TIFF 支持；能找到的 JNI 库（Android-TiffBitmapFactory）
 * 早已停更，so 不保证在 Android 15+ 的 16KB page 设备上能加载。纯 Java 的 mil.nga/tiff
 * 3.x 只暴露底层 Raster，且体积大。TIFF 的基线格式其实不复杂，自己实现可控性最好。
 *
 * 支持范围（覆盖绝大多数真实文件：扫描件、相机导出、截图工具）：
 *  · 压缩：无压缩 / LZW / Deflate(8,32946) / PackBits
 *  · 光度：RGB(2)、BlackIsZero(1)、WhiteIsZero(0)、Palette(3)
 *  · 位深：8bit、16bit（16bit 取高字节降为 8bit）
 *  · 通道：1 / 3 / 4（第 4 通道按 Alpha 处理）
 *  · 排布：chunky(planar=1)、多 strip、可选水平差分预测(predictor=2)
 *  · 方向：1/3/6/8（会做一次旋转）
 *
 * 不支持：tiled TIFF、JPEG/CCITT 压缩、BigTIFF、planar=2、CMYK。
 * 遇到这些会抛出带明确原因的异常，由上层提示"暂不支持"。
 */
object TiffDecoder {

    private const val TAG_WIDTH = 256
    private const val TAG_HEIGHT = 257
    private const val TAG_BITS = 258
    private const val TAG_COMPRESSION = 259
    private const val TAG_PHOTOMETRIC = 262
    private const val TAG_STRIP_OFFSETS = 273
    private const val TAG_SAMPLES = 277
    private const val TAG_ROWS_PER_STRIP = 278
    private const val TAG_STRIP_BYTES = 279
    private const val TAG_PLANAR = 284
    private const val TAG_PREDICTOR = 317
    private const val TAG_COLOR_MAP = 320
    private const val TAG_TILE_WIDTH = 322
    private const val TAG_ORIENTATION = 274

    private const val COMPRESSION_NONE = 1
    private const val COMPRESSION_LZW = 5
    private const val COMPRESSION_DEFLATE = 8
    private const val COMPRESSION_DEFLATE_OLD = 32946
    private const val COMPRESSION_PACKBITS = 32773

    fun decode(bytes: ByteArray, budgetBytes: Long, trace: PerfTrace? = null): DecodedImage {
        val started = SystemClock.elapsedRealtime()
        val reader = ByteReader(bytes)
        val little = when (reader.u16(0)) {
            0x4949 -> true
            0x4D4D -> false
            else -> throw IllegalStateException("不是 TIFF 文件")
        }
        reader.littleEndian = little
        val magic = reader.u16(2)
        if (magic == 43) throw IllegalStateException("暂不支持 BigTIFF")
        if (magic != 42) throw IllegalStateException("TIFF 头损坏")

        val ifdOffset = reader.u32(4).toInt()
        val tags = readIfd(reader, ifdOffset)

        if (tags.containsKey(TAG_TILE_WIDTH)) throw IllegalStateException("暂不支持分块(tiled) TIFF")

        val width = tags.int(TAG_WIDTH) ?: throw IllegalStateException("TIFF 缺少宽度")
        val height = tags.int(TAG_HEIGHT) ?: throw IllegalStateException("TIFF 缺少高度")
        val samples = tags.int(TAG_SAMPLES) ?: 1
        val bitsList = tags.ints(TAG_BITS)
        val bits = if (bitsList.isEmpty()) 8 else bitsList[0]
        val compression = tags.int(TAG_COMPRESSION) ?: COMPRESSION_NONE
        val photometric = tags.int(TAG_PHOTOMETRIC) ?: 2
        val planar = tags.int(TAG_PLANAR) ?: 1
        val predictor = tags.int(TAG_PREDICTOR) ?: 1
        val orientation = tags.int(TAG_ORIENTATION) ?: 1
        val rowsPerStrip = (tags.int(TAG_ROWS_PER_STRIP) ?: height).let {
            if (it <= 0) height else it
        }
        val stripOffsets = tags.ints(TAG_STRIP_OFFSETS).map { it.toLong() }
        val stripCounts = tags.ints(TAG_STRIP_BYTES).map { it.toLong() }
        if (stripOffsets.isEmpty()) throw IllegalStateException("TIFF 缺少数据段")
        if (planar != 1) throw IllegalStateException("暂不支持 planar=$planar 的 TIFF")
        if (bits != 8 && bits != 16) throw IllegalStateException("暂不支持 ${bits}bit 的 TIFF")
        if (photometric == 5) throw IllegalStateException("暂不支持 CMYK 的 TIFF")

        val bytesPerSample = bits / 8
        val rowBytes = width * samples * bytesPerSample

        // 输出尺寸：超预算就按行/列最近邻采样，避免先解全图再缩放
        val target = BitmapBudget.target(width, height, budgetBytes / 4)
        val outW = target?.first ?: width
        val outH = target?.second ?: height
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)

        val colorMap = tags.ints(TAG_COLOR_MAP).takeIf { photometric == 3 }
        val columnMap = IntArray(outW) { (it.toLong() * width / outW).toInt() }

        var outRow = 0
        for ((index, offset) in stripOffsets.withIndex()) {
            val count = stripCounts.getOrNull(index) ?: (rowBytes * rowsPerStrip).toLong()
            val raw = bytes.copyOfRange(offset.toInt(), (offset + count).toInt().coerceAtMost(bytes.size))
            val strip = decompress(raw, compression, rowBytes * rowsPerStrip)
            val rowsInStrip = minOf(rowsPerStrip, height - index * rowsPerStrip)

            for (r in 0 until rowsInStrip) {
                // 采样：这一源行是否需要落到输出
                val srcRow = index * rowsPerStrip + r
                val mappedOutRow = (srcRow.toLong() * outH / height).toInt()
                if (mappedOutRow < 0 || mappedOutRow >= outH) continue
                // 只画第一行落到的输出行（最近邻），避免重复计算
                if (mappedOutRow < outRow) continue

                val rowStart = r * rowBytes
                if (rowStart + rowBytes > strip.size) break
                if (predictor == 2) undoHorizontalPredictor(strip, rowStart, width, samples, bytesPerSample, little)

                val pixels = IntArray(outW)
                for (x in 0 until outW) {
                    val sx = columnMap[x]
                    val p = rowStart + sx * samples * bytesPerSample
                    pixels[x] = pixelAt(strip, p, samples, bytesPerSample, photometric, colorMap, little)
                }
                out.setPixels(pixels, 0, outW, 0, mappedOutRow, outW, 1)
                outRow = mappedOutRow + 1
            }
        }

        trace?.mark("软解完成")
        val rotated = applyOrientation(out, orientation)
        AppLog.i(
            "TIFF 解码完成：${width}×$height ${bits}bit/${samples}ch 压缩=$compression " +
                "→ ${rotated.width}×${rotated.height}，${SystemClock.elapsedRealtime() - started}ms"
        )
        return DecodedImage(
            bitmap = rotated,
            srcWidth = width,
            srcHeight = height,
            scaled = outW != width || outH != height,
            detail = "内置 TIFF 解码器"
        )
    }

    // ---------------------------------------------------------------- IFD 解析

    private fun readIfd(reader: ByteReader, offset: Int): Map<Int, Entry> {
        val count = reader.u16(offset)
        val map = HashMap<Int, Entry>(count)
        for (i in 0 until count) {
            val base = offset + 2 + i * 12
            val tag = reader.u16(base)
            val type = reader.u16(base + 2)
            val n = reader.u32(base + 4).toInt()
            val valueOffset = base + 8
            val entry = Entry(reader, type, n, valueOffset)
            map[tag] = entry
        }
        return map
    }

    private class Entry(
        private val reader: ByteReader,
        private val type: Int,
        private val count: Int,
        private val valueOffset: Int
    ) {
        /** 类型大小：1=BYTE,2=ASCII,3=SHORT,4=LONG,5=RATIONAL */
        private val unit = when (type) {
            1, 2 -> 1
            3 -> 2
            4 -> 4
            5 -> 8
            else -> 1
        }

        private fun base(): Int {
            val total = unit * count
            // 超过 4 字节时，字段里存的是偏移
            return if (total <= 4) valueOffset else reader.u32(valueOffset).toInt()
        }

        fun ints(): List<Int> {
            if (count <= 0 || count > 1 shl 20) return emptyList()
            val b = base()
            return when (type) {
                1 -> (0 until count).map { reader.u8(b + it) }
                3 -> (0 until count).map { reader.u16(b + it * 2) }
                4 -> (0 until count).map { reader.u32(b + it * 4).toInt() }
                else -> emptyList()
            }
        }

        fun int(): Int? = ints().firstOrNull()
    }

    private fun Map<Int, Entry>.int(tag: Int): Int? = this[tag]?.int()
    private fun Map<Int, Entry>.ints(tag: Int): List<Int> = this[tag]?.ints() ?: emptyList()

    // ---------------------------------------------------------------- 解压

    private fun decompress(raw: ByteArray, compression: Int, expected: Int): ByteArray =
        when (compression) {
            COMPRESSION_NONE -> raw
            COMPRESSION_LZW -> lzwDecode(raw)
            COMPRESSION_DEFLATE, COMPRESSION_DEFLATE_OLD -> inflate(raw, expected)
            COMPRESSION_PACKBITS -> packBits(raw)
            else -> throw IllegalStateException("暂不支持 TIFF 压缩方式 $compression")
        }

    private fun inflate(raw: ByteArray, expected: Int): ByteArray {
        val inflater = Inflater()
        inflater.setInput(raw)
        val out = ByteArray(expected.coerceAtLeast(raw.size * 4))
        var written = 0
        try {
            while (!inflater.finished() && written < out.size) {
                val n = inflater.inflate(out, written, out.size - written)
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                }
                written += n
            }
        } finally {
            inflater.end()
        }
        return if (written == out.size) out else out.copyOf(written)
    }

    private fun packBits(raw: ByteArray): ByteArray {
        val sink = ByteSink(raw.size * 3)
        var i = 0
        while (i < raw.size) {
            val n = raw[i].toInt()
            i++
            when {
                n >= 0 -> {
                    val len = n + 1
                    val take = minOf(len, raw.size - i)
                    sink.write(raw, i, take)
                    i += take
                }
                n != -128 -> {
                    val len = 1 - n
                    if (i < raw.size) {
                        val v = raw[i]
                        i++
                        repeat(len) { sink.write(v) }
                    }
                }
            }
        }
        return sink.toByteArray()
    }

    /**
     * TIFF 的 LZW：9~12 位变长码，256=Clear、257=EOI，EarlyChange=1。
     *
     * 用「前缀表 + 后缀表 + 首字节表」表示字典，输出写进可增长字节数组。
     * 早期版本用 ArrayList<Byte> 存字典和输出，8000×6000 的图直接吃掉 320MB 被 OOM 打断 —— 
     * 装箱 + 扩容是主因，这里全部改成原始类型。
     */
    private fun lzwDecode(raw: ByteArray): ByteArray {
        val sink = ByteSink(raw.size * 4)
        val prefix = IntArray(4096)
        val suffix = ByteArray(4096)
        val first = ByteArray(4096)
        val stack = ByteArray(4096)

        var dictSize = 258
        var codeSize = 9
        var prevCode = -1

        fun resetDict() {
            for (i in 0 until 256) {
                prefix[i] = -1
                suffix[i] = i.toByte()
                first[i] = i.toByte()
            }
            dictSize = 258
            codeSize = 9
            prevCode = -1
        }
        resetDict()

        var bitPos = 0
        val totalBits = raw.size * 8

        fun readCode(): Int {
            if (bitPos + codeSize > totalBits) return -1
            var code = 0
            var k = 0
            while (k < codeSize) {
                val byteIndex = (bitPos + k) shr 3
                val bitIndex = 7 - ((bitPos + k) and 7)
                code = (code shl 1) or ((raw[byteIndex].toInt() shr bitIndex) and 1)
                k++
            }
            bitPos += codeSize
            return code
        }

        fun emit(code: Int) {
            var c = code
            var depth = 0
            while (c >= 0 && depth < 4096) {
                stack[depth++] = suffix[c]
                c = prefix[c]
            }
            var i = depth - 1
            while (i >= 0) {
                sink.write(stack[i])
                i--
            }
        }

        while (true) {
            val code = readCode()
            if (code < 0 || code == 257) break
            if (code == 256) {
                resetDict()
                continue
            }
            if (prevCode == -1) {
                if (code > 255) break
                sink.write(suffix[code])
                prevCode = code
                continue
            }
            val firstByte: Byte
            if (code < dictSize) {
                firstByte = first[code]
                emit(code)
            } else {
                firstByte = first[prevCode]
                emit(prevCode)
                sink.write(firstByte)
            }
            if (dictSize < 4096) {
                prefix[dictSize] = prevCode
                suffix[dictSize] = firstByte
                first[dictSize] = first[prevCode]
                dictSize++
            }
            prevCode = code
            if (dictSize + 1 >= (1 shl codeSize) && codeSize < 12) codeSize++
        }
        return sink.toByteArray()
    }

    /** 可增长的字节缓冲：避免 ArrayList<Byte> 的装箱与扩容开销 */
    private class ByteSink(initial: Int) {
        private var buf = ByteArray(initial.coerceIn(1024, 1 shl 26))
        private var size = 0

        private fun ensure(extra: Int) {
            if (size + extra <= buf.size) return
            var cap = buf.size
            while (cap < size + extra) cap = cap shl 1
            buf = buf.copyOf(cap)
        }

        fun write(b: Byte) {
            ensure(1)
            buf[size++] = b
        }

        fun write(src: ByteArray, offset: Int, length: Int) {
            if (length <= 0) return
            ensure(length)
            System.arraycopy(src, offset, buf, size, length)
            size += length
        }

        fun toByteArray(): ByteArray = if (size == buf.size) buf else buf.copyOf(size)
    }

    // ---------------------------------------------------------------- 像素

    /** 水平差分预测：每行按通道累加还原 */
    private fun undoHorizontalPredictor(
        data: ByteArray,
        rowStart: Int,
        width: Int,
        samples: Int,
        bytesPerSample: Int,
        little: Boolean
    ) {
        if (bytesPerSample == 1) {
            var i = rowStart + samples
            val end = rowStart + width * samples
            while (i < end) {
                data[i] = (data[i] + data[i - samples]).toByte()
                i++
            }
        } else {
            // 16bit：从第 2 个像素开始，逐样本加
            for (x in 1 until width) {
                for (s in 0 until samples) {
                    val p = rowStart + (x * samples + s) * 2
                    val prev = rowStart + ((x - 1) * samples + s) * 2
                    val cur = readU16(data, p, little)
                    val pv = readU16(data, prev, little)
                    writeU16(data, p, (cur + pv) and 0xFFFF, little)
                }
            }
        }
    }

    private fun pixelAt(
        data: ByteArray,
        p: Int,
        samples: Int,
        bytesPerSample: Int,
        photometric: Int,
        colorMap: List<Int>?,
        little: Boolean
    ): Int {
        fun sample(index: Int): Int {
            val at = p + index * bytesPerSample
            return if (bytesPerSample == 1) data[at].toInt() and 0xFF
            else readU16(data, at, little) shr 8
        }

        return when {
            photometric == 3 && colorMap != null -> {
                // 调色板：ColorMap 是三段等长的 16bit 表
                val idx = sample(0)
                val size = colorMap.size / 3
                if (idx < size) {
                    val r = (colorMap[idx] shr 8) and 0xFF
                    val g = (colorMap[size + idx] shr 8) and 0xFF
                    val b = (colorMap[2 * size + idx] shr 8) and 0xFF
                    argb(0xFF, r, g, b)
                } else 0xFF000000.toInt()
            }
            photometric == 0 -> {
                // WhiteIsZero：0 表示白
                val g = 255 - sample(0)
                argb(0xFF, g, g, g)
            }
            samples >= 3 -> {
                val a = if (samples >= 4) sample(3) else 0xFF
                argb(a, sample(0), sample(1), sample(2))
            }
            else -> {
                val g = sample(0)
                argb(0xFF, g, g, g)
            }
        }
    }

    private fun argb(a: Int, r: Int, g: Int, b: Int): Int =
        (a shl 24) or (r shl 16) or (g shl 8) or b

    private fun applyOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            3 -> matrix.postRotate(180f)
            6 -> matrix.postRotate(90f)
            8 -> matrix.postRotate(270f)
            else -> return bitmap
        }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

    private fun readU16(b: ByteArray, p: Int, little: Boolean): Int =
        if (little) (b[p].toInt() and 0xFF) or ((b[p + 1].toInt() and 0xFF) shl 8)
        else ((b[p].toInt() and 0xFF) shl 8) or (b[p + 1].toInt() and 0xFF)

    private fun writeU16(b: ByteArray, p: Int, v: Int, little: Boolean) {
        if (little) {
            b[p] = (v and 0xFF).toByte()
            b[p + 1] = ((v shr 8) and 0xFF).toByte()
        } else {
            b[p] = ((v shr 8) and 0xFF).toByte()
            b[p + 1] = (v and 0xFF).toByte()
        }
    }

    /** 小端/大端可切换的字节读取器 */
    private class ByteReader(private val b: ByteArray) {
        var littleEndian: Boolean = true

        fun u8(p: Int): Int = if (p in b.indices) b[p].toInt() and 0xFF else 0

        fun u16(p: Int): Int {
            if (p + 1 >= b.size) return 0
            return if (littleEndian) (b[p].toInt() and 0xFF) or ((b[p + 1].toInt() and 0xFF) shl 8)
            else ((b[p].toInt() and 0xFF) shl 8) or (b[p + 1].toInt() and 0xFF)
        }

        fun u32(p: Int): Long {
            if (p + 3 >= b.size) return 0
            return if (littleEndian) {
                (b[p].toLong() and 0xFF) or
                    ((b[p + 1].toLong() and 0xFF) shl 8) or
                    ((b[p + 2].toLong() and 0xFF) shl 16) or
                    ((b[p + 3].toLong() and 0xFF) shl 24)
            } else {
                ((b[p].toLong() and 0xFF) shl 24) or
                    ((b[p + 1].toLong() and 0xFF) shl 16) or
                    ((b[p + 2].toLong() and 0xFF) shl 8) or
                    (b[p + 3].toLong() and 0xFF)
            }
        }
    }
}
