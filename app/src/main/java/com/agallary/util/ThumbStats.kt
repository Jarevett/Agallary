package com.agallary.util

import android.content.ContentProviderClient
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Point
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.DeadObjectException
import android.os.Environment
import android.os.OperationCanceledException
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import coil3.BitmapImage
import coil3.Extras
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.disk.DiskCache
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.imageLoader
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.request.SuccessResult
import coil3.size.Precision
import coil3.size.pxOrElse
import coil3.toAndroidUri
import com.agallary.BuildConfig
import com.agallary.data.MediaItem
import com.agallary.data.thumbUri
import com.agallary.decode.AvifItemExtractor
import com.agallary.decode.AvifProbe
import com.agallary.decode.AvifTiledRegionDecoder
import com.agallary.decode.DeviceCapabilities
import com.agallary.decode.GlFrameReader
import com.agallary.decode.HeicDecoder
import com.agallary.decode.NativeSelfTest
import com.agallary.decode.RawDecoder
import com.agallary.decode.SoftwareDecoders
import com.agallary.decode.SystemDecoder
import com.agallary.decode.TiffDecoder
import com.agallary.format.FormatSniffer
import com.agallary.format.ImageFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FileWriter
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.Semaphore as JSemaphore
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt



/**
 * 缩略图来源统计（内存命中 / 本地磁盘命中 / 现场生成 / 预加载）。
 */
object ThumbStats {
    private const val WINDOW = 512
    private const val MAX_DISK_KEYS = 512

    private val memHits = AtomicInteger(0)
    private val diskHits = AtomicInteger(0)
    private val diskMs = AtomicLong(0)
    private val genCount = AtomicInteger(0)
    private val genMs = AtomicLong(0)
    private val genFetchMs = AtomicLong(0)
    private val tiers = ConcurrentHashMap<String, AtomicInteger>()
    private val loads = AtomicInteger(0)
    private val diskSamples = Ring(WINDOW)
    private val genSamples = Ring(WINDOW)

    private val diskKeys = ConcurrentHashMap.newKeySet<String>()
    private val diskFetchMs = AtomicLong(0)
    private val writes = AtomicInteger(0)
    private val prefetchCount = AtomicInteger(0)
    private val cancelledInFlight = AtomicInteger(0)
    private val cancelSignalled = AtomicInteger(0)

    private class Ring(n: Int) {
        private val buf = LongArray(n)
        private var count = 0
        private var next = 0

        @Synchronized
        fun add(v: Long) {
            buf[next] = v
            next = (next + 1) % buf.size
            if (count < buf.size) count++
        }

        @Synchronized
        fun snapshot(): LongArray = buf.copyOf(count)
    }

    private val statsExecutor = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(2),
        { r -> Thread(r, "ThumbStats").apply { priority = Thread.MIN_PRIORITY; isDaemon = true } },
        ThreadPoolExecutor.DiscardPolicy()
    )

    fun memoryHit() { if (AppLog.verbose) memHits.incrementAndGet() }

    fun prefetched() { if (AppLog.verbose) prefetchCount.incrementAndGet() }

    fun diskHit(key: String, ms: Long) {
        if (!AppLog.verbose) return
        if (diskKeys.size >= MAX_DISK_KEYS) diskKeys.clear()
        diskKeys += key
        diskFetchMs.addAndGet(ms)
    }

    fun consumeDiskHit(key: String): Boolean = AppLog.verbose && diskKeys.remove(key)

    fun written() { if (AppLog.verbose) writes.incrementAndGet() }

    fun cancelled(signalled: Boolean) {
        cancelledInFlight.incrementAndGet()
        if (signalled) cancelSignalled.incrementAndGet()
    }

    fun generated(tier: String, ms: Long) {
        if (!AppLog.verbose) return
        tiers.getOrPut(tier) { AtomicInteger(0) }.incrementAndGet()
        genFetchMs.addAndGet(ms)
    }

    fun loaded(fromDisk: Boolean, ms: Long) {
        if (!AppLog.verbose) return
        if (fromDisk) { diskHits.incrementAndGet(); diskMs.addAndGet(ms); diskSamples.add(ms) }
        else { genCount.incrementAndGet(); genMs.addAndGet(ms); genSamples.add(ms) }
        if (loads.incrementAndGet() % 20 == 0) statsExecutor.execute { log("periodic") }
    }

    private fun p(sorted: LongArray, q: Double): Long =
        if (sorted.isEmpty()) 0 else sorted[((sorted.size - 1) * q).toInt()]

    fun log(reason: String) {
        if (!AppLog.verbose) return
        val d = diskHits.get()
        val g = genCount.get()
        val ds = diskSamples.snapshot().also { it.sort() }
        val gs = genSamples.snapshot().also { it.sort() }
        AppLog.i(
            "[Thumb] stats($reason) mem=${memHits.get()} prefetched=${prefetchCount.get()} " +
                "disk=$d avg=${if (d > 0) diskMs.get() / d else 0}ms " +
                "p50=${p(ds, 0.5)} p90=${p(ds, 0.9)} | gen=$g avg=${if (g > 0) genMs.get() / g else 0}ms " +
                "p50=${p(gs, 0.5)} p90=${p(gs, 0.9)} fetchAvg=${if (g > 0) genFetchMs.get() / g else 0}ms " +
                "diskFetchAvg=${if (d > 0) diskFetchMs.get() / d else 0}ms written=${writes.get()} " +
                "cancelledInFlight=${cancelledInFlight.get()}(signalled=${cancelSignalled.get()}) " +
                "tiers=${tiers.mapValues { it.value.get() }} diskEnabled=${ThumbnailFetcher.diskEnabled} " +
                "(p50/p90 取最近 $WINDOW 次)"
        )
    }
}
