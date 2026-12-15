package com.agallary.av.ui

import android.content.pm.ActivityInfo
import androidx.media3.common.Player
import com.agallary.av.media.MediaCapability
import com.agallary.av.media.MediaInfo
import com.agallary.model.ScreenOrientation
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 播放器锁屏自动沉浸状态机（纯逻辑，支持 JVM 单元测试，需求 #2）。
 *
 * 交互契约：
 * - 锁定时先短暂展示解锁胶囊（[LOCK_PILL_AUTO_HIDE_MS] = 2.5s），随后淡出缩放进入完全无遮挡全屏沉浸；
 * - 锁定沉浸中轻触屏幕，解锁胶囊优雅浮现并重新计时 2.5s 后自动隐藏；再次轻触屏幕可立即收起；
 * - 点击解锁胶囊后恢复正常控制栏。
 */
internal object PlayerLockLogic {

    const val LOCK_PILL_AUTO_HIDE_MS = 2_500L

    data class State(
        val locked: Boolean = false,
        val lockPillVisible: Boolean = false,
        val controlsVisible: Boolean = true,
        val revealGeneration: Int = 0
    )

    fun onLock(state: State): State = state.copy(
        locked = true,
        lockPillVisible = true,
        controlsVisible = false,
        revealGeneration = state.revealGeneration + 1
    )

    fun onUnlock(state: State): State = state.copy(
        locked = false,
        lockPillVisible = false,
        controlsVisible = true
    )

    /** 锁定态下点击画面：隐藏态则唤出并重计自动隐藏，可见态则立即收起回归沉浸 */
    fun onSurfaceTap(state: State): State {
        if (!state.locked) {
            return state.copy(controlsVisible = !state.controlsVisible)
        }
        return if (!state.lockPillVisible) {
            state.copy(
                lockPillVisible = true,
                revealGeneration = state.revealGeneration + 1
            )
        } else {
            state.copy(lockPillVisible = false)
        }
    }

    /** 仅当自动隐藏计时对应的 generation 仍匹配且仍处于锁定态时隐藏 */
    fun onAutoHideTimeout(state: State, expectedGeneration: Int): State {
        if (!state.locked || !state.lockPillVisible || state.revealGeneration != expectedGeneration) {
            return state
        }
        return state.copy(lockPillVisible = false)
    }
}

/**
 * 播放器整机横竖屏切换与杜比视界视口几何计算（纯逻辑，支持 JVM 单元测试，需求 #3）。
 */
internal object PlayerOrientationLogic {

    enum class ResizeMode { FIT, ZOOM, FILL }

    data class ViewportRect(
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
        val videoAspect: Float
    )

    /** 点击旋转按钮后目标 Activity 方向：竖屏 → 传感器横屏，横屏 → 竖屏 */
    fun toggleTargetOrientation(isCurrentlyLandscape: Boolean): Int =
        if (isCurrentlyLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }

    /** 将用户设置里的屏幕方向偏好映射到 ActivityInfo 常量 */
    fun baselineOrientation(pref: ScreenOrientation): Int = when (pref) {
        ScreenOrientation.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        ScreenOrientation.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        ScreenOrientation.SYSTEM -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

    /** 规范化任意角度到 {0, 90, 180, 270} */
    fun normalizeRotation(degrees: Int): Int {
        val m = ((degrees % 360) + 360) % 360
        return when {
            m in 45 until 135 -> 90
            m in 135 until 225 -> 180
            m in 225 until 315 -> 270
            else -> 0
        }
    }

    /**
     * 计算视频有效显示宽高比：
     * - Media3 的 `VideoSize` 在 `unappliedRotationDegrees == 0` 时已按旋转后方向给出 `width × height`；
     * - 仅当解码器未应用旋转（`unappliedRotationDegrees == 90/270`）时才交换宽高；
     * - 同时考虑非方形像素比 `pixelWidthHeightRatio`。
     */
    fun effectiveDisplayAspect(
        videoWidth: Int,
        videoHeight: Int,
        unappliedRotationDegrees: Int,
        pixelWidthHeightRatio: Float = 1f
    ): Float {
        if (videoWidth <= 0 || videoHeight <= 0) return 0f
        val sar = if (pixelWidthHeightRatio > 0f && pixelWidthHeightRatio.isFinite()) pixelWidthHeightRatio else 1f
        val rot = normalizeRotation(unappliedRotationDegrees)
        val swapped = rot == 90 || rot == 270
        val effW = if (swapped) videoHeight.toFloat() else videoWidth.toFloat() * sar
        val effH = if (swapped) videoWidth.toFloat() * sar else videoHeight.toFloat()
        return (effW / effH.coerceAtLeast(1f)).coerceAtLeast(0.01f)
    }

    /** 计算 OpenGL 渲染视口（FIT 居中留黑边 / ZOOM 居中裁切铺满 / FILL 拉伸铺满） */
    fun computeViewport(
        viewWidth: Int,
        viewHeight: Int,
        videoWidth: Int,
        videoHeight: Int,
        unappliedRotationDegrees: Int,
        pixelWidthHeightRatio: Float = 1f,
        resizeMode: ResizeMode = ResizeMode.FIT
    ): ViewportRect {
        val vw = viewWidth.coerceAtLeast(1)
        val vh = viewHeight.coerceAtLeast(1)
        val viewAspect = vw.toFloat() / vh.toFloat()
        val videoAspect = effectiveDisplayAspect(videoWidth, videoHeight, unappliedRotationDegrees, pixelWidthHeightRatio)
            .takeIf { it > 0f } ?: viewAspect

        if (resizeMode == ResizeMode.FILL) {
            return ViewportRect(0, 0, vw, vh, videoAspect)
        }

        val vpW: Int
        val vpH: Int
        if (resizeMode == ResizeMode.ZOOM) {
            if (videoAspect > viewAspect) {
                vpH = vh
                vpW = (vh * videoAspect).roundToInt().coerceAtLeast(1)
            } else {
                vpW = vw
                vpH = (vw / videoAspect).roundToInt().coerceAtLeast(1)
            }
        } else {
            // FIT
            if (videoAspect > viewAspect) {
                vpW = vw
                vpH = (vw / videoAspect).roundToInt().coerceIn(1, vh)
            } else {
                vpH = vh
                vpW = (vh * videoAspect).roundToInt().coerceIn(1, vw)
            }
        }
        val vpX = (vw - vpW) / 2
        val vpY = (vh - vpH) / 2
        return ViewportRect(vpX, vpY, vpW, vpH, videoAspect)
    }

    /**
     * 诊断用：从 SurfaceTexture.getTransformMatrix(4×4 列主序) 识别底层是否已内含 0/90/180/270° 旋转。
     * 注意 Android SurfaceTexture 默认自带 Y 轴翻转（m[5] < 0）。
     */
    fun detectTexMatrixRotation(m: FloatArray): Int {
        if (m.size < 16) return 0
        val a = m[0] // col0.x
        val b = m[1] // col0.y
        val c = m[4] // col1.x
        val d = m[5] // col1.y (standard unrotated OES has a>0, d<0)
        return when {
            abs(a) >= abs(b) && abs(d) >= abs(c) -> if (a >= 0f) 0 else 180
            b > 0f && c > 0f -> 90
            b < 0f && c < 0f -> 270
            b < 0f && c > 0f -> 90
            else -> 270
        }
    }
}

/**
 * 播放器左上角信息行精简格式化（纯逻辑，支持 JVM 单元测试，需求 #10）：
 * - 视频页隐藏容器格式（MP4/MKV/MOV 等）；
 * - HEVC/H.265 → H.265，VVC/H.266 → H.266，AVC/H.264 → H.264；
 * - 杜比视界统一显示为 `Dolby Vision`，不再重复拼接 `杜比视界 P5`；
 * - 纯音频页保留简洁编码/容器名。
 */
internal object VideoBadgeFormatter {

    fun formatTopBadge(info: MediaInfo, subtitleName: String? = null): String {
        val parts = ArrayList<String>(4)
        val video = info.video
        val audio = info.audioTracks.firstOrNull()

        if (video != null) {
            val videoLabel = when {
                video.dolbyVision || video.mime.equals("video/dolby-vision", ignoreCase = true) -> "Dolby Vision"
                !MediaCapability.isUnknownMime(video.mime) || video.codecTag.isNotBlank() ->
                    MediaCapability.codecLabel(video.mime, video.codecTag)
                else -> ""
            }
            if (videoLabel.isNotBlank()) parts.add(videoLabel)
        } else {
            // 纯音频：保留容器或编码（不重复）
            val container = info.container.trim()
            if (container.isNotEmpty()) parts.add(container)
        }

        if (audio != null) {
            val audioLabel = MediaCapability.codecLabel(audio.mime, audio.codecTag, audio.pcmEncoding)
            if (audioLabel.isNotBlank() && parts.none { it.equals(audioLabel, ignoreCase = true) }) {
                parts.add(audioLabel)
            }
        }

        if (!subtitleName.isNullOrBlank()) {
            parts.add("字幕: $subtitleName")
        }
        return parts.joinToString(" · ")
    }
}

/**
 * 运行期轨道合并器（2.1.0）：
 * 将 ExoPlayer `onTracksChanged` 提供的真实解码格式（MP4/MKV/TS/AVI/FFmpeg 解封装结果）
 * 合并进 `MediaInfo`，彻底消除 `MediaExtractor` 漏轨或上报 `audio/x-unknown` 导致的 `"unknown"` 显示。
 */
internal object MediaInfoTrackMerger {

    fun mergeLiveTracks(
        base: MediaInfo,
        liveAudioTracks: List<com.agallary.av.media.TrackInfo>,
        liveVideoTrack: com.agallary.av.media.TrackInfo? = null
    ): MediaInfo {
        if (liveAudioTracks.isEmpty() && liveVideoTrack == null) return base

        val mergedVideo = when {
            base.video == null && liveVideoTrack != null && !MediaCapability.isUnknownMime(liveVideoTrack.mime) ->
                liveVideoTrack
            base.video != null && liveVideoTrack != null -> {
                val v = base.video
                val useLiveMime = MediaCapability.isUnknownMime(v.mime) && !MediaCapability.isUnknownMime(liveVideoTrack.mime)
                v.copy(
                    mime = if (useLiveMime) liveVideoTrack.mime else v.mime,
                    codecTag = v.codecTag.ifBlank { liveVideoTrack.codecTag },
                    width = if (v.width > 0) v.width else liveVideoTrack.width,
                    height = if (v.height > 0) v.height else liveVideoTrack.height,
                    frameRate = if (v.frameRate > 0f) v.frameRate else liveVideoTrack.frameRate,
                    bitrate = if (v.bitrate > 0) v.bitrate else liveVideoTrack.bitrate
                )
            }
            else -> base.video
        }

        val mergedAudios = if (liveAudioTracks.isEmpty()) {
            base.audioTracks
        } else if (base.audioTracks.isEmpty()) {
            liveAudioTracks
        } else {
            val count = maxOf(base.audioTracks.size, liveAudioTracks.size)
            ArrayList<com.agallary.av.media.TrackInfo>(count).apply {
                for (i in 0 until count) {
                    val b = base.audioTracks.getOrNull(i)
                    val l = liveAudioTracks.getOrNull(i)
                    when {
                        b == null && l != null -> add(l)
                        b != null && l == null -> add(b)
                        b != null && l != null -> {
                            val replaceMime = MediaCapability.isUnknownMime(b.mime) &&
                                (!MediaCapability.isUnknownMime(l.mime) || l.codecTag.isNotBlank())
                            // 若 ExoPlayer 识别出更具体的变体（如 audio/eac3 → audio/eac3-joc 或 audio/vnd.dts → audio/vnd.dts.hd），优先采用
                            val preferSpecific = (b.mime.equals("audio/eac3", true) && l.mime.equals("audio/eac3-joc", true)) ||
                                (b.mime.equals("audio/vnd.dts", true) && l.mime.startsWith("audio/vnd.dts.", true))
                            add(
                                b.copy(
                                    mime = if (replaceMime || preferSpecific) l.mime else b.mime,
                                    codecTag = l.codecTag.ifBlank { b.codecTag },
                                    channels = if (b.channels > 0) b.channels else l.channels,
                                    sampleRate = if (b.sampleRate > 0) b.sampleRate else l.sampleRate,
                                    bitrate = if (b.bitrate > 0) b.bitrate else l.bitrate,
                                    language = b.language ?: l.language,
                                    pcmEncoding = if (l.pcmEncoding > 0) l.pcmEncoding else b.pcmEncoding
                                )
                            )
                        }
                    }
                }
            }
        }

        return if (mergedVideo == base.video && mergedAudios == base.audioTracks) {
            base
        } else {
            base.copy(video = mergedVideo, audioTracks = mergedAudios)
        }
    }
}

/**
 * 播放器防熄屏策略（纯逻辑，支持 JVM 单元测试，需求 #17）：
 * - 仅在视频（横竖屏皆适用）处于播放态且不在画中画模式时保持屏幕常亮；
 * - 暂停、播放结束、纯音频或退出播放页时立即释放常亮标志。
 */
internal object PlayerKeepScreenOnLogic {
    fun shouldKeepScreenOn(hasVideo: Boolean, isPlaying: Boolean, inPip: Boolean = false): Boolean =
        hasVideo && isPlaying && !inPip
}

/**
 * 视频后台与息屏继续播放策略（纯逻辑，支持 JVM 单元测试，1.7.3）：
 * - 开关关闭（默认）：`ON_STOP` 一律暂停播放并释放前台服务与本地唤醒锁；
 * - 开关开启且正在播放：`ON_STOP`（Home / 切应用 / 电源键息屏）不暂停，按需启动 `mediaPlayback`
 *   前台服务并分离视频 Surface（防 TextureView / DV GLES 在息屏后阻塞 MediaCodec），回到前台无缝重绑画面；
 * - 主动退出播放页（返回 / 划离）：无条件停止播放并关闭前台服务，绝不泄漏后台声音。
 */
internal object PlayerBackgroundLogic {

    fun shouldKeepPlayingOnStop(
        backgroundVideoPlay: Boolean,
        isPlaying: Boolean,
        inPip: Boolean = false
    ): Boolean = isPlaying && (backgroundVideoPlay || inPip)

    fun shouldStartForegroundService(
        backgroundVideoPlay: Boolean,
        isPlaying: Boolean,
        isChangingConfigurations: Boolean = false,
        inPip: Boolean = false
    ): Boolean = backgroundVideoPlay && isPlaying && !isChangingConfigurations && !inPip

    fun shouldDetachVideoSurfaceOnBackground(
        hasVideo: Boolean,
        keepPlayingInBackground: Boolean,
        inPip: Boolean = false
    ): Boolean = hasVideo && keepPlayingInBackground && !inPip

    fun shouldUseWakeLock(backgroundVideoPlay: Boolean): Boolean = backgroundVideoPlay

    fun shouldStopPlaybackOnExit(): Boolean = true
}

/**
 * 音频单曲循环策略与状态机（纯逻辑，支持 JVM 单元测试，2.4.4）：
 * - 仅在纯音频播放（`hasVideo == false`）时显示「循环」按钮并允许开启单曲循环；
 * - 视频播放时隐藏按钮且强制映射为 `Player.REPEAT_MODE_OFF`；
 * - 单曲循环开启映射为 `Player.REPEAT_MODE_ONE`，关闭映射为 `Player.REPEAT_MODE_OFF`；
 * - 若当前音轨已自然播放至 `STATE_ENDED` 时用户点击开启循环，则立即从头重新起播；
 * - 后台/息屏单曲循环在循环边界短暂缓冲（`playWhenReady && STATE_BUFFERING`）时不得误停前台保活服务。
 */
internal object AudioLoopLogic {

    data class State(
        val enabled: Boolean = false
    ) {
        val repeatMode: Int
            get() = toRepeatMode(enabled = enabled, hasVideo = false)
    }

    fun shouldShowLoopButton(hasVideo: Boolean): Boolean = !hasVideo

    fun toggle(state: State, hasVideo: Boolean = false): State =
        if (hasVideo) State(enabled = false) else state.copy(enabled = !state.enabled)

    fun resolveEffectiveEnabled(enabled: Boolean, hasVideo: Boolean): Boolean =
        !hasVideo && enabled

    fun toRepeatMode(enabled: Boolean, hasVideo: Boolean = false): Int =
        if (resolveEffectiveEnabled(enabled, hasVideo)) {
            Player.REPEAT_MODE_ONE
        } else {
            Player.REPEAT_MODE_OFF
        }

    fun repeatModeName(repeatMode: Int): String = when (repeatMode) {
        Player.REPEAT_MODE_ONE -> "ONE"
        Player.REPEAT_MODE_ALL -> "ALL"
        else -> "OFF"
    }

    fun shouldRestartOnEnable(
        enabled: Boolean,
        hasVideo: Boolean,
        playbackState: Int
    ): Boolean = resolveEffectiveEnabled(enabled, hasVideo) && playbackState == Player.STATE_ENDED

    /**
     * 后台 `onIsPlayingChanged(false)` 时判断是否应停止前台服务：
     * - 未在后台时直接返回 false；
     * - 单曲循环或常规播放中处于 `playWhenReady == true` 的瞬时缓冲/循环回绕期，必须保持前台服务存活；
     * - 仅当主动暂停/失焦（`!playWhenReady`）或已结束/空闲（`STATE_ENDED` / `STATE_IDLE`）时停止前台服务。
     */
    fun shouldStopBackgroundServiceOnNotPlaying(
        inBackground: Boolean,
        playWhenReady: Boolean,
        playbackState: Int,
        repeatMode: Int
    ): Boolean {
        if (!inBackground) return false
        if (playWhenReady && (playbackState == Player.STATE_BUFFERING ||
                (repeatMode == Player.REPEAT_MODE_ONE && playbackState == Player.STATE_READY))
        ) {
            return false
        }
        return !playWhenReady || playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE
    }
}

/**
 * 横屏自适应布局策略（纯逻辑，支持 JVM 单元测试）：
 * - 信息面板（MetadataSheet / MediaInfoSheet）在宽屏横屏（>= 600dp）下自动双栏排布；
 * - 统一管理横屏状态栏隐藏、紧凑控件尺寸预算与遮挡率评估。
 */
internal object LandscapeLayoutPolicy {
    const val SHEET_TWO_COLUMN_MIN_WIDTH_DP = 600
    const val VIEWER_LANDSCAPE_TOP_PILL_HEIGHT_DP = 40
    const val VIEWER_LANDSCAPE_RAIL_WIDTH_DP = 46
    const val PLAYER_LANDSCAPE_DOCK_HEIGHT_DP = 50
    const val SHELL_LANDSCAPE_TOP_BAR_HEIGHT_DP = 46
    const val SHELL_LANDSCAPE_NAV_HEIGHT_DP = 46

    fun isLandscapeDimensions(widthDp: Int, heightDp: Int): Boolean = widthDp > heightDp

    fun useTwoColumnSheet(isLandscape: Boolean, screenWidthDp: Int): Boolean =
        isLandscape && screenWidthDp >= SHEET_TWO_COLUMN_MIN_WIDTH_DP

    fun <T> partitionTwoColumns(items: List<T>): Pair<List<T>, List<T>> {
        val left = ArrayList<T>((items.size + 1) / 2)
        val right = ArrayList<T>(items.size / 2)
        items.forEachIndexed { index, item ->
            if (index % 2 == 0) left.add(item) else right.add(item)
        }
        return left to right
    }
}
