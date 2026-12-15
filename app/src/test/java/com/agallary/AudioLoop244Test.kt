package com.agallary

import androidx.media3.common.Player
import com.agallary.av.media.FgsLifecycleGate
import com.agallary.av.ui.AudioLoopLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.4.4 音频单曲循环（「循环」按钮与后台/息屏单曲循环保活）单元测试（纯 JVM，无设备依赖）。
 */
class AudioLoop244Test {

    @Test
    fun loopButton_isOnlyVisibleForAudioPlayback() {
        assertTrue(AudioLoopLogic.shouldShowLoopButton(hasVideo = false))
        assertFalse(AudioLoopLogic.shouldShowLoopButton(hasVideo = true))
    }

    @Test
    fun toggleStateMachine_flipsForAudioAndForcesOffForVideo() {
        val initial = AudioLoopLogic.State()
        assertFalse(initial.enabled)
        assertEquals(Player.REPEAT_MODE_OFF, initial.repeatMode)

        val enabled = AudioLoopLogic.toggle(initial, hasVideo = false)
        assertTrue(enabled.enabled)
        assertEquals(Player.REPEAT_MODE_ONE, enabled.repeatMode)

        val disabledAgain = AudioLoopLogic.toggle(enabled, hasVideo = false)
        assertFalse(disabledAgain.enabled)
        assertEquals(Player.REPEAT_MODE_OFF, disabledAgain.repeatMode)

        // Video playback must never enable single-track loop
        val videoToggleFromOff = AudioLoopLogic.toggle(initial, hasVideo = true)
        assertFalse(videoToggleFromOff.enabled)
        val videoToggleFromOn = AudioLoopLogic.toggle(enabled, hasVideo = true)
        assertFalse(videoToggleFromOn.enabled)
    }

    @Test
    fun repeatModeMapping_andLogNames_matchExoPlayerConstants() {
        assertEquals(
            Player.REPEAT_MODE_ONE,
            AudioLoopLogic.toRepeatMode(enabled = true, hasVideo = false)
        )
        assertEquals(
            Player.REPEAT_MODE_OFF,
            AudioLoopLogic.toRepeatMode(enabled = false, hasVideo = false)
        )
        // Video always maps to REPEAT_MODE_OFF regardless of state
        assertEquals(
            Player.REPEAT_MODE_OFF,
            AudioLoopLogic.toRepeatMode(enabled = true, hasVideo = true)
        )
        assertEquals(
            Player.REPEAT_MODE_OFF,
            AudioLoopLogic.toRepeatMode(enabled = false, hasVideo = true)
        )

        assertEquals("ONE", AudioLoopLogic.repeatModeName(Player.REPEAT_MODE_ONE))
        assertEquals("ALL", AudioLoopLogic.repeatModeName(Player.REPEAT_MODE_ALL))
        assertEquals("OFF", AudioLoopLogic.repeatModeName(Player.REPEAT_MODE_OFF))
    }

    @Test
    fun restartOnEnable_onlyTriggersWhenEndedAudioTurnsLoopOn() {
        assertTrue(
            AudioLoopLogic.shouldRestartOnEnable(
                enabled = true,
                hasVideo = false,
                playbackState = Player.STATE_ENDED
            )
        )
        assertFalse(
            AudioLoopLogic.shouldRestartOnEnable(
                enabled = true,
                hasVideo = false,
                playbackState = Player.STATE_READY
            )
        )
        assertFalse(
            AudioLoopLogic.shouldRestartOnEnable(
                enabled = false,
                hasVideo = false,
                playbackState = Player.STATE_ENDED
            )
        )
        assertFalse(
            AudioLoopLogic.shouldRestartOnEnable(
                enabled = true,
                hasVideo = true,
                playbackState = Player.STATE_ENDED
            )
        )
    }

    @Test
    fun backgroundServiceGuard_keepsServiceAliveAcrossLoopWrapBuffering_andStopsOnPauseOrEnd() {
        // Not in background -> never stop from background guard
        assertFalse(
            AudioLoopLogic.shouldStopBackgroundServiceOnNotPlaying(
                inBackground = false,
                playWhenReady = false,
                playbackState = Player.STATE_ENDED,
                repeatMode = Player.REPEAT_MODE_OFF
            )
        )

        // Background audio loop transient buffering / wrap-around must NOT stop FGS
        assertFalse(
            AudioLoopLogic.shouldStopBackgroundServiceOnNotPlaying(
                inBackground = true,
                playWhenReady = true,
                playbackState = Player.STATE_BUFFERING,
                repeatMode = Player.REPEAT_MODE_ONE
            )
        )
        assertFalse(
            AudioLoopLogic.shouldStopBackgroundServiceOnNotPlaying(
                inBackground = true,
                playWhenReady = true,
                playbackState = Player.STATE_READY,
                repeatMode = Player.REPEAT_MODE_ONE
            )
        )

        // Explicit pause in background (e.g. notification pause or audio focus loss) stops FGS
        assertTrue(
            AudioLoopLogic.shouldStopBackgroundServiceOnNotPlaying(
                inBackground = true,
                playWhenReady = false,
                playbackState = Player.STATE_READY,
                repeatMode = Player.REPEAT_MODE_ONE
            )
        )

        // Natural end with repeat OFF stops FGS
        assertTrue(
            AudioLoopLogic.shouldStopBackgroundServiceOnNotPlaying(
                inBackground = true,
                playWhenReady = true,
                playbackState = Player.STATE_ENDED,
                repeatMode = Player.REPEAT_MODE_OFF
            )
        )

        // Idle player in background stops FGS
        assertTrue(
            AudioLoopLogic.shouldStopBackgroundServiceOnNotPlaying(
                inBackground = true,
                playWhenReady = true,
                playbackState = Player.STATE_IDLE,
                repeatMode = Player.REPEAT_MODE_ONE
            )
        )
    }

    @Test
    fun fgsLifecycleGate_tracksAudioLoopMetadataAndUpdatesNotificationOnChange() {
        val gate = FgsLifecycleGate()
        assertEquals(
            FgsLifecycleGate.StartAction.START_FGS,
            gate.onRequestStart("track.flac", isAudio = true, isLooping = false)
        )
        assertFalse(gate.latestLooping())
        val plan = gate.onStartCommand(isStartAction = true, isStopAction = false)
        assertTrue(plan.mustCallStartForeground)
        assertFalse(gate.onForegroundPromoted(isStartAction = true, shouldStopAfter = plan.shouldStopAfterForeground))

        // Enabling loop while service is active triggers in-place notification update
        assertEquals(
            FgsLifecycleGate.StartAction.UPDATE_NOTIFICATION,
            gate.onRequestStart("track.flac", isAudio = true, isLooping = true)
        )
        assertTrue(gate.latestLooping())

        // Duplicate request with same loop flag is a no-op
        assertEquals(
            FgsLifecycleGate.StartAction.NO_OP,
            gate.onRequestStart("track.flac", isAudio = true, isLooping = true)
        )

        // Video never reports looping metadata
        assertEquals(
            FgsLifecycleGate.StartAction.UPDATE_NOTIFICATION,
            gate.onRequestStart("movie.mp4", isAudio = false, isLooping = true)
        )
        assertFalse(gate.latestLooping())
    }
}
