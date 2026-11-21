package com.agallary.av.media

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory

/**
 * 多音轨"合并播放"的支持代码。
 *
 * 【为什么不是一条管线搞定】
 * ExoPlayer 只有一个音频渲染器 + 一个 AudioSink（保证音画同步、音焦点、音量统一），
 * 框架层面不支持同一时刻渲染两条音轨。想做真正的多轨混音，得自己写 AudioSink
 * 把两路 PCM 混在一起 —— 那等于重写音频渲染链路。
 *
 * 【现在的做法】
 * 主播放器放视频 + 第一条选中音轨；其余每选一条就额外起一个**纯音频播放器**
 * （禁用视频轨），让 Android 的混音器把多路输出混起来，和"同时开两个音乐 App"同理。
 * 主播放器负责进度/倍速/播放状态，附加播放器跟随，漂移超过阈值就 seek 纠正。
 *
 * 代价：多一份解码开销与一点同步误差（±100ms 级），换来实现简单、行为可预期。
 */
object AudioMix {

    /** 最多再叠 2 条（三条以上同时播，扬声器动态范围和 CPU 都吃不消） */
    const val MAX_EXTRA_TRACKS = 2

    /** 把 Tracks 里的音频轨按"组 → 轨"顺序摊平，索引与界面列表一一对应 */
    fun flatten(tracks: Tracks): List<TrackRef> {
        val out = ArrayList<TrackRef>()
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) {
                out.add(TrackRef(group, i))
            }
        }
        return out
    }

    data class TrackRef(val group: Tracks.Group, val index: Int) {
        val mediaTrackGroup get() = group.mediaTrackGroup
        val format get() = group.getTrackFormat(index)
    }

    /** 给某个播放器指定要渲染的音频轨 */
    fun applySelection(player: Player, ref: TrackRef) {
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .addOverride(TrackSelectionOverride(ref.mediaTrackGroup, ref.index))
            .build()
    }

    /**
     * 构造一条"只放音频"的附加播放器：渲染第 [targetIndex] 条音轨（按 [flatten] 的顺序）。
     * 轨道信息要等 prepare 后才有，所以在 onTracksChanged 里应用选择。
     */
    fun buildExtraPlayer(
        context: Context,
        mediaItem: MediaItem,
        decision: MediaCapability.Decision,
        targetIndex: Int,
        startPosition: Long,
        startPlaying: Boolean,
        volume: Float
    ): ExoPlayer {
        var applied = false
        val factory = NextRenderersFactory(context)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
            .setMediaCodecSelector(MediaCapability.BoundarySelector(decision))

        val player = ExoPlayer.Builder(context)
            .setRenderersFactory(factory)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ false // 音焦点由主播放器统一管理
            )
            .setHandleAudioBecomingNoisy(false)
            .build()

        player.setMediaItem(mediaItem)
        // 附加播放器不出画面，把视频轨整体禁用，省一份解码
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
            .build()
        player.volume = volume

        player.addListener(object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                if (applied) return
                val flat = flatten(tracks)
                if (targetIndex < flat.size) {
                    applySelection(player, flat[targetIndex])
                    applied = true
                }
            }
        })

        player.prepare()
        if (startPosition > 0) player.seekTo(startPosition)
        player.playWhenReady = startPlaying
        return player
    }
}
