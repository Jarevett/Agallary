package com.agallary.av.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.agallary.MainActivity
import com.agallary.R
import com.agallary.util.AppLog

/**
 * 轻量级视频后台/息屏保活桥接器：
 * 连接当前活跃 [com.agallary.av.ui.PlayerScreen] 与 [VideoBackgroundService] 通知栏操作按钮，
 * 通过 token 校验防止旧播放器在 onDispose 时误清空新播放器的回调。
 */
internal object VideoBackgroundBridge {
    private val lock = Any()
    private var ownerToken: Int = 0
    private var onPauseCallback: (() -> Unit)? = null
    private var onStopCallback: (() -> Unit)? = null

    fun register(token: Int, onPause: () -> Unit, onStop: () -> Unit) {
        synchronized(lock) {
            ownerToken = token
            onPauseCallback = onPause
            onStopCallback = onStop
        }
    }

    fun unregister(token: Int) {
        synchronized(lock) {
            if (ownerToken == token) {
                ownerToken = 0
                onPauseCallback = null
                onStopCallback = null
            }
        }
    }

    fun dispatchPause() {
        val cb = synchronized(lock) { onPauseCallback }
        runCatching { cb?.invoke() }
    }

    fun dispatchStop() {
        val cb = synchronized(lock) { onStopCallback }
        runCatching { cb?.invoke() }
    }
}

/**
 * 前台服务（FGS）启动/停止竞态保护状态机（纯逻辑，支持 JVM 单元测试）：
 *
 * Android 12–14 (API 31–34) 严格要求每次 `Context.startForegroundService()` 必须在窗口期内执行
 * `Service.startForeground()`；若在 `onStartCommand` 到达前直接调用 `stopService()`，或短时间内重复
 * `startForegroundService()` 后紧接 `stopService()`，系统会直接抛出
 * `ForegroundServiceDidNotStartInTimeException` 强杀进程。
 *
 * 状态机不变量：
 * 1. 当 `pendingFgsCount > 0` 时禁止再次 `startForegroundService()`，且禁止直接 `stopService()`，
 *    `stop()` 改为标记 `pendingStop = true` 延迟到 `onStartCommand` 完成 `startForeground()` 后立刻退出；
 * 2. 当 `isForegroundActive == true` 时重复 `start()` 仅就地刷新通知，不再发出新的 FGS 令牌；
 * 3. `ACTION_PAUSE`/`ACTION_STOP` 若遇未履约的 `pendingFgsCount > 0`，也先 `startForeground()` 再安全停止。
 */
internal class FgsLifecycleGate {
    enum class StartAction { START_FGS, UPDATE_NOTIFICATION, NO_OP }
    enum class StopAction { STOP_NOW, DEFER_UNTIL_FOREGROUND, NO_OP }
    data class CommandPlan(
        val mustCallStartForeground: Boolean,
        val shouldStopAfterForeground: Boolean
    )

    private val lock = Any()
    private var pendingFgsCount: Int = 0
    private var isForegroundActive: Boolean = false
    private var pendingStop: Boolean = false
    private var lastTitle: String = ""
    private var lastIsAudio: Boolean = false
    private var lastIsLooping: Boolean = false

    fun onRequestStart(title: String, isAudio: Boolean, isLooping: Boolean = false): StartAction = synchronized(lock) {
        val effectiveLooping = isAudio && isLooping
        val changed = title != lastTitle || isAudio != lastIsAudio || effectiveLooping != lastIsLooping
        lastTitle = title
        lastIsAudio = isAudio
        lastIsLooping = effectiveLooping
        pendingStop = false
        when {
            isForegroundActive -> if (changed) StartAction.UPDATE_NOTIFICATION else StartAction.NO_OP
            pendingFgsCount > 0 -> StartAction.NO_OP
            else -> {
                pendingFgsCount = 1
                StartAction.START_FGS
            }
        }
    }

    fun onStartFgsFailed() = synchronized(lock) {
        pendingFgsCount = (pendingFgsCount - 1).coerceAtLeast(0)
        if (pendingFgsCount == 0 && !isForegroundActive) {
            pendingStop = false
        }
    }

    fun onRequestStop(): StopAction = synchronized(lock) {
        when {
            pendingFgsCount > 0 -> {
                pendingStop = true
                StopAction.DEFER_UNTIL_FOREGROUND
            }
            isForegroundActive -> {
                pendingStop = false
                isForegroundActive = false
                StopAction.STOP_NOW
            }
            else -> {
                pendingStop = false
                StopAction.NO_OP
            }
        }
    }

    fun onStartCommand(isStartAction: Boolean, isStopAction: Boolean): CommandPlan = synchronized(lock) {
        val hadPendingFgs = pendingFgsCount > 0
        val mustPromote = isStartAction || (hadPendingFgs && !isForegroundActive)
        val shouldStop = isStopAction || pendingStop
        CommandPlan(
            mustCallStartForeground = mustPromote,
            shouldStopAfterForeground = shouldStop
        )
    }

    fun onForegroundPromoted(isStartAction: Boolean, shouldStopAfter: Boolean): Boolean = synchronized(lock) {
        if (isStartAction || pendingFgsCount > 0) {
            pendingFgsCount = (pendingFgsCount - 1).coerceAtLeast(0)
        }
        isForegroundActive = true
        val stopNow = (shouldStopAfter || pendingStop) && pendingFgsCount == 0
        if (stopNow) {
            pendingStop = false
            isForegroundActive = false
        }
        stopNow
    }

    fun onForegroundPromoteFailed(isStartAction: Boolean) = synchronized(lock) {
        if (isStartAction || pendingFgsCount > 0) {
            pendingFgsCount = (pendingFgsCount - 1).coerceAtLeast(0)
        }
        isForegroundActive = false
        if (pendingFgsCount == 0) pendingStop = false
    }

    fun onStopActionHandled() = synchronized(lock) {
        isForegroundActive = false
        if (pendingFgsCount == 0) pendingStop = false
    }

    fun onServiceDestroyed() = synchronized(lock) {
        isForegroundActive = false
    }

    fun latestMeta(): Pair<String, Boolean> = synchronized(lock) { lastTitle to lastIsAudio }

    fun latestLooping(): Boolean = synchronized(lock) { lastIsAudio && lastIsLooping }
}

/**
 * 音视频后台与息屏播放保活前台服务（`foregroundServiceType="mediaPlayback"`）：
 *
 * - 纯音频在切后台/息屏时默认持续播放；视频仅在用户开启「视频后台与息屏继续播放」时启动；
 * - 切回前台、暂停、播完或退出播放页时安全停止，零后台常驻、零 Android 12–14 FGS 超时崩溃；
 * - 通知栏提供点击返回画面、暂停与停止操作，静默低优先级渠道（无提示音/震动）。
 */
class VideoBackgroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        activeInstance = this
        val action = intent?.action
        val isPause = action == ACTION_PAUSE
        val isStop = action == ACTION_STOP
        val isStart = !isPause && !isStop
        val plan = gate.onStartCommand(isStartAction = isStart, isStopAction = isPause || isStop)

        val (latestTitle, latestIsAudio) = gate.latestMeta()
        val title = latestTitle.takeIf { it.isNotBlank() }
            ?: intent?.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() }
            ?: getString(R.string.media_bg_video_title_default)
        val isAudio = if (latestTitle.isNotBlank()) {
            latestIsAudio
        } else {
            intent?.getBooleanExtra(EXTRA_IS_AUDIO, false) == true
        }
        val isLooping = isAudio && (
            if (latestTitle.isNotBlank()) {
                gate.latestLooping()
            } else {
                intent?.getBooleanExtra(EXTRA_IS_LOOPING, false) == true
            }
            )

        var stopNow = plan.shouldStopAfterForeground
        if (plan.mustCallStartForeground) {
            ensureChannel()
            val notification = buildNotification(title, isAudio, isLooping)
            val promoted = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                    )
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
                true
            }.onFailure { e ->
                gate.onForegroundPromoteFailed(isStartAction = isStart)
                AppLog.w("[BgService] startForeground 失败：${e.javaClass.simpleName}: ${e.message}")
            }.getOrDefault(false)

            if (!promoted) {
                if (isPause) VideoBackgroundBridge.dispatchPause()
                if (isStop) VideoBackgroundBridge.dispatchStop()
                stopSelf()
                return START_NOT_STICKY
            }

            stopNow = gate.onForegroundPromoted(
                isStartAction = isStart,
                shouldStopAfter = plan.shouldStopAfterForeground
            )
            AppLog.i("[BgService] foreground_active isAudio=$isAudio isLooping=$isLooping stopNow=$stopNow title=$title")
        }

        if (isPause) {
            AppLog.i("[BgService] action=pause")
            VideoBackgroundBridge.dispatchPause()
        } else if (isStop) {
            AppLog.i("[BgService] action=stop")
            VideoBackgroundBridge.dispatchStop()
        }

        if (stopNow) {
            if (!plan.mustCallStartForeground) {
                gate.onStopActionHandled()
            }
            AppLog.i("[BgService] stop_self afterForeground=${plan.mustCallStartForeground} action=${action ?: "deferred"}")
            stopForegroundCompat()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (activeInstance === this) {
            activeInstance = null
        }
        gate.onServiceDestroyed()
        stopForegroundCompat()
        super.onDestroy()
    }

    private fun updateNotificationInPlace(title: String, isAudio: Boolean, isLooping: Boolean = false) {
        runCatching {
            ensureChannel()
            val nm = getSystemService(NotificationManager::class.java) ?: return
            nm.notify(NOTIFICATION_ID, buildNotification(title, isAudio, isLooping))
            AppLog.i("[BgService] notify_updated isAudio=$isAudio isLooping=$isLooping title=$title")
        }
    }

    private fun stopForegroundCompat() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.media_bg_video_channel),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.media_bg_video_channel_desc)
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(title: String, isAudio: Boolean = false, isLooping: Boolean = false): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pausePi = PendingIntent.getService(
            this,
            1,
            Intent(this, VideoBackgroundService::class.java).setAction(ACTION_PAUSE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPi = PendingIntent.getService(
            this,
            2,
            Intent(this, VideoBackgroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val contentText = when {
            isAudio && isLooping -> "${getString(R.string.media_bg_audio_text)} · ${getString(R.string.media_audio_loop)}"
            isAudio -> getString(R.string.media_bg_audio_text)
            else -> getString(R.string.media_bg_video_text)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(contentText)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(openPi)
            .addAction(android.R.drawable.ic_media_pause, getString(R.string.media_action_pause), pausePi)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, getString(R.string.media_action_stop), stopPi)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "agallary_bg_video"
        private const val NOTIFICATION_ID = 17301
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_IS_AUDIO = "extra_is_audio"
        private const val EXTRA_IS_LOOPING = "extra_is_looping"
        private const val ACTION_START = "com.agallary.action.BG_VIDEO_START"
        private const val ACTION_PAUSE = "com.agallary.action.BG_VIDEO_PAUSE"
        private const val ACTION_STOP = "com.agallary.action.BG_VIDEO_STOP"

        private val gate = FgsLifecycleGate()

        @Volatile
        private var activeInstance: VideoBackgroundService? = null

        fun start(context: Context, title: String, isAudio: Boolean = false, isLooping: Boolean = false) {
            val effectiveLooping = isAudio && isLooping
            when (gate.onRequestStart(title, isAudio, effectiveLooping)) {
                FgsLifecycleGate.StartAction.NO_OP -> {
                    AppLog.i("[BgService] start_dedup isAudio=$isAudio isLooping=$effectiveLooping title=$title")
                }
                FgsLifecycleGate.StartAction.UPDATE_NOTIFICATION -> {
                    activeInstance?.updateNotificationInPlace(title, isAudio, effectiveLooping)
                }
                FgsLifecycleGate.StartAction.START_FGS -> {
                    val appCtx = context.applicationContext
                    val intent = Intent(appCtx, VideoBackgroundService::class.java).apply {
                        action = ACTION_START
                        putExtra(EXTRA_TITLE, title)
                        putExtra(EXTRA_IS_AUDIO, isAudio)
                        putExtra(EXTRA_IS_LOOPING, effectiveLooping)
                    }
                    runCatching {
                        ContextCompat.startForegroundService(appCtx, intent)
                        AppLog.i("[BgService] start isAudio=$isAudio isLooping=$effectiveLooping title=$title")
                    }.onFailure { e ->
                        gate.onStartFgsFailed()
                        AppLog.w("[BgService] start 失败（系统后台限制）：${e.javaClass.simpleName}: ${e.message}")
                    }
                }
            }
        }

        fun stop(context: Context) {
            when (gate.onRequestStop()) {
                FgsLifecycleGate.StopAction.NO_OP -> Unit
                FgsLifecycleGate.StopAction.DEFER_UNTIL_FOREGROUND -> {
                    AppLog.i("[BgService] stop_deferred awaiting startForeground")
                }
                FgsLifecycleGate.StopAction.STOP_NOW -> {
                    val appCtx = context.applicationContext
                    runCatching {
                        appCtx.stopService(Intent(appCtx, VideoBackgroundService::class.java))
                        AppLog.i("[BgService] stop")
                    }
                }
            }
        }
    }
}
