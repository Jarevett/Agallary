package com.agallary.ui.components

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.Motion
import com.agallary.util.AppLog
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.pow
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Predictive back support tier by Android API level:
 * - [LEGACY_CALLBACK] (API 29–32): standard non-progressive [BackHandler].
 * - [SYSTEM_BACK_TO_HOME_ONLY] (API 33 / Android 13): system predictive back-to-home works when root
 *   has no enabled back handler; in-app screens continue to use standard [BackHandler].
 * - [FULL_PREDICTIVE] (API 34+ / Android 14+): system back-to-home at root plus genuine progressive
 *   [PredictiveBackHandler] animations for in-app sub-screens, viewer/player host, and sheets.
 */
enum class PredictiveBackMode {
    LEGACY_CALLBACK,
    SYSTEM_BACK_TO_HOME_ONLY,
    FULL_PREDICTIVE
}

/** Swipe edge reported by `BackEventCompat.swipeEdge` (`0 = EDGE_LEFT`, `1 = EDGE_RIGHT`). */
enum class BackSwipeEdge {
    LEFT,
    RIGHT
}

/** Visual tuning profile per surface type. */
enum class PredictiveBackStyle(
    val minScale: Float,
    val maxCornerRadiusDp: Float,
    val maxShiftXDp: Float,
    val maxShiftYDp: Float,
    val maxScrimAlpha: Float,
    val minUnderlyingScale: Float,
    val minContentAlpha: Float
) {
    SUB_SCREEN(
        minScale = 0.90f,
        maxCornerRadiusDp = 28f,
        maxShiftXDp = 24f,
        maxShiftYDp = 0f,
        maxScrimAlpha = 0.24f,
        minUnderlyingScale = 0.97f,
        minContentAlpha = 1f
    ),
    VIEWER(
        minScale = 0.88f,
        maxCornerRadiusDp = 32f,
        maxShiftXDp = 28f,
        maxShiftYDp = 0f,
        maxScrimAlpha = 0.36f,
        minUnderlyingScale = 0.965f,
        minContentAlpha = 1f
    ),
    SHEET(
        minScale = 0.92f,
        maxCornerRadiusDp = 24f,
        maxShiftXDp = 18f,
        maxShiftYDp = 20f,
        maxScrimAlpha = 0.20f,
        minUnderlyingScale = 1f,
        minContentAlpha = 0.88f
    )
}

@Immutable
data class PredictiveBackCapability(
    val sdkInt: Int,
    val mode: PredictiveBackMode
) {
    val supportsSystemBackToHome: Boolean get() = mode != PredictiveBackMode.LEGACY_CALLBACK
    val supportsInAppProgress: Boolean get() = mode == PredictiveBackMode.FULL_PREDICTIVE
}

@Immutable
data class PredictiveBackTransform(
    val progress: Float,
    val scale: Float,
    val cornerRadiusDp: Float,
    val translationXDp: Float,
    val translationYDp: Float,
    val contentAlpha: Float,
    val scrimAlpha: Float,
    val underlyingScale: Float
) {
    val isActive: Boolean get() = progress > ACTIVE_EPSILON

    companion object {
        const val ACTIVE_EPSILON = 0.001f

        val Identity = PredictiveBackTransform(
            progress = 0f,
            scale = 1f,
            cornerRadiusDp = 0f,
            translationXDp = 0f,
            translationYDp = 0f,
            contentAlpha = 1f,
            scrimAlpha = 0f,
            underlyingScale = 1f
        )
    }
}

/**
 * Pure policy and transform math for Android Predictive Back gestures (JVM-testable).
 */
object PredictiveBackPolicy {
    /** Android 13 (Tiramisu): `enableOnBackInvokedCallback` unlocks native predictive back-to-home. */
    const val MIN_BACK_TO_HOME_API = 33

    /** Android 14 (UpsideDownCake): `OnBackAnimationCallback` / `PredictiveBackHandler` progress callbacks. */
    const val MIN_IN_APP_PROGRESS_API = 34

    /** Matches `androidx.activity.BackEventCompat.EDGE_LEFT`. */
    const val COMPAT_EDGE_LEFT = 0

    /** Matches `androidx.activity.BackEventCompat.EDGE_RIGHT`. */
    const val COMPAT_EDGE_RIGHT = 1

    fun capability(sdkInt: Int): PredictiveBackCapability {
        val mode = when {
            sdkInt >= MIN_IN_APP_PROGRESS_API -> PredictiveBackMode.FULL_PREDICTIVE
            sdkInt >= MIN_BACK_TO_HOME_API -> PredictiveBackMode.SYSTEM_BACK_TO_HOME_ONLY
            else -> PredictiveBackMode.LEGACY_CALLBACK
        }
        return PredictiveBackCapability(sdkInt = sdkInt, mode = mode)
    }

    fun shouldUsePredictiveBackHandler(sdkInt: Int): Boolean =
        capability(sdkInt).supportsInAppProgress

    fun swipeEdgeFromCompat(compatEdge: Int): BackSwipeEdge =
        if (compatEdge == COMPAT_EDGE_RIGHT) BackSwipeEdge.RIGHT else BackSwipeEdge.LEFT

    /**
     * Returns true when an in-app handler must intercept Back (i.e. not at clean root Home).
     * When false at root Home, no BackHandler/PredictiveBackHandler should be enabled so API 33+
     * runs the native system predictive back-to-home animation seamlessly.
     */
    fun shouldInterceptRootBack(
        stackDepth: Int,
        hasActiveSelection: Boolean,
        hasActiveOverlay: Boolean
    ): Boolean = stackDepth > 1 || hasActiveSelection || hasActiveOverlay

    /**
     * Returns true when root back is passed straight through to the Android 13+ system
     * back-to-home predictive transition.
     */
    fun isRootBackToHomePassthrough(
        sdkInt: Int,
        stackDepth: Int,
        hasActiveSelection: Boolean,
        hasActiveOverlay: Boolean
    ): Boolean = capability(sdkInt).supportsSystemBackToHome &&
        !shouldInterceptRootBack(
            stackDepth = stackDepth,
            hasActiveSelection = hasActiveSelection,
            hasActiveOverlay = hasActiveOverlay
        )

    /** Smooth decelerating progress curve matching Material 3 predictive back feel. */
    fun easeProgress(rawProgress: Float): Float {
        if (!rawProgress.isFinite() || rawProgress <= 0f) return 0f
        if (rawProgress >= 1f) return 1f
        return 1f - (1f - rawProgress).pow(1.6f)
    }

    /**
     * Computes visual transform parameters for a given predictive back [progress] (`0f..1f`),
     * [swipeEdge] (left edge shifts surface rightward; right edge shifts leftward), and [style].
     */
    fun computeTransform(
        progress: Float,
        swipeEdge: BackSwipeEdge,
        style: PredictiveBackStyle = PredictiveBackStyle.SUB_SCREEN,
        reduceMotion: Boolean = false
    ): PredictiveBackTransform {
        if (!progress.isFinite() || progress <= PredictiveBackTransform.ACTIVE_EPSILON) {
            return PredictiveBackTransform.Identity
        }
        val clamped = progress.coerceIn(0f, 1f)
        val eased = easeProgress(clamped)
        if (reduceMotion) {
            return PredictiveBackTransform(
                progress = clamped,
                scale = 1f - 0.03f * eased,
                cornerRadiusDp = 16f * eased,
                translationXDp = 0f,
                translationYDp = 0f,
                contentAlpha = 1f - 0.12f * eased,
                scrimAlpha = (1f - eased) * style.maxScrimAlpha * 0.5f,
                underlyingScale = 1f
            )
        }
        // Swiping from LEFT edge pulls surface toward the right (+X); RIGHT edge pulls toward the left (-X).
        val edgeSign = if (swipeEdge == BackSwipeEdge.LEFT) 1f else -1f
        val scale = 1f - (1f - style.minScale) * eased
        val cornerRadiusDp = style.maxCornerRadiusDp * eased
        val translationXDp = edgeSign * style.maxShiftXDp * eased
        val translationYDp = style.maxShiftYDp * eased
        val contentAlpha = 1f - (1f - style.minContentAlpha) * eased
        val scrimAlpha = (1f - eased) * style.maxScrimAlpha
        val underlyingScale = style.minUnderlyingScale + (1f - style.minUnderlyingScale) * eased
        return PredictiveBackTransform(
            progress = clamped,
            scale = scale,
            cornerRadiusDp = cornerRadiusDp,
            translationXDp = translationXDp,
            translationYDp = translationYDp,
            contentAlpha = contentAlpha,
            scrimAlpha = scrimAlpha,
            underlyingScale = underlyingScale
        )
    }

    /** Convenience helper for computing underlying revealed-layer scale directly from raw progress. */
    fun underlyingRevealScale(
        progress: Float,
        style: PredictiveBackStyle = PredictiveBackStyle.SUB_SCREEN,
        reduceMotion: Boolean = false
    ): Float = computeTransform(
        progress = progress,
        swipeEdge = BackSwipeEdge.LEFT,
        style = style,
        reduceMotion = reduceMotion
    ).underlyingScale

    /** Convenience helper for computing backdrop scrim alpha directly from raw progress. */
    fun backdropScrimAlpha(
        progress: Float,
        style: PredictiveBackStyle = PredictiveBackStyle.SUB_SCREEN,
        reduceMotion: Boolean = false
    ): Float = computeTransform(
        progress = progress,
        swipeEdge = BackSwipeEdge.LEFT,
        style = style,
        reduceMotion = reduceMotion
    ).scrimAlpha
}

/**
 * Lambda provider exposing the active enclosing [PredictiveBackContainer]'s raw progress (`0f..1f`)
 * so child overlays/chrome can read it inside `graphicsLayer {}` without triggering recomposition.
 */
val LocalPredictiveBackProgress = compositionLocalOf<() -> Float> { { 0f } }

/**
 * Reusable Android 14+ (API 34+) progressive predictive-back container with graceful fallback to
 * standard [BackHandler] on API 29–33.
 *
 * - Reads animated progress strictly in draw/layer phases (`graphicsLayer` / `drawBehind`) for zero
 *   recomposition during 60/120Hz edge-swipe drags.
 * - On gesture cancel (`CancellationException`), launches a smooth spring/tween recovery on the
 *   container's own [rememberCoroutineScope] (not the cancelled `PredictiveBackHandler` job).
 * - On gesture commit, retains the committed visual transform while the enclosing exit transition
 *   unmounts the screen (avoiding a 1-frame snap back to full screen).
 */
@Composable
fun PredictiveBackContainer(
    enabled: Boolean,
    onBack: () -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
    style: PredictiveBackStyle = PredictiveBackStyle.SUB_SCREEN,
    drawBackdropScrim: Boolean = true,
    scrimBaseColor: Color = Color.Black,
    onProgressChange: ((Float) -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val capability = remember { PredictiveBackPolicy.capability(Build.VERSION.SDK_INT) }
    val reduceMotion = LocalGlass.current.reduceMotion
    val progressAnim = remember { Animatable(0f) }
    var swipeEdge by remember { mutableStateOf(BackSwipeEdge.LEFT) }
    var committed by remember { mutableStateOf(false) }
    val uiScope = rememberCoroutineScope()
    var recoveryJob by remember { mutableStateOf<Job?>(null) }

    val latestOnBack by rememberUpdatedState(onBack)
    val latestOnProgress by rememberUpdatedState(onProgressChange)
    val latestReduceMotion by rememberUpdatedState(reduceMotion)
    val progressProvider = remember(progressAnim) { { progressAnim.value } }

    DisposableEffect(Unit) {
        onDispose {
            recoveryJob?.cancel()
            latestOnProgress?.invoke(0f)
        }
    }

    LaunchedEffect(enabled) {
        if (!enabled && !committed && progressAnim.value > 0f) {
            recoveryJob?.cancel()
            progressAnim.snapTo(0f)
            latestOnProgress?.invoke(0f)
        }
    }

    if (capability.supportsInAppProgress) {
        PredictiveBackHandler(enabled = enabled) { progressFlow ->
            recoveryJob?.cancel()
            recoveryJob = null
            committed = false
            var started = false
            var lastProgress = 0f
            var lastLoggedBucket = -1
            var edge = BackSwipeEdge.LEFT
            try {
                progressFlow.collect { event ->
                    val p = event.progress.coerceIn(0f, 1f)
                    edge = PredictiveBackPolicy.swipeEdgeFromCompat(event.swipeEdge)
                    swipeEdge = edge
                    if (!started) {
                        started = true
                        AppLog.i("[PredictiveBack] start tag=$tag edge=${edge.name} style=${style.name}")
                    }
                    lastProgress = p
                    progressAnim.snapTo(p)
                    latestOnProgress?.invoke(p)
                    val bucket = (p * 4f).toInt().coerceIn(0, 4)
                    if (bucket > lastLoggedBucket && p > 0.02f) {
                        lastLoggedBucket = bucket
                        val tf = PredictiveBackPolicy.computeTransform(p, edge, style, latestReduceMotion)
                        AppLog.i(
                            String.format(
                                Locale.US,
                                "[PredictiveBack] progress tag=%s p=%.2f edge=%s scale=%.3f corner=%.1fdp shiftX=%.1fdp",
                                tag,
                                p,
                                edge.name,
                                tf.scale,
                                tf.cornerRadiusDp,
                                tf.translationXDp
                            )
                        )
                    }
                }
                committed = true
                AppLog.i(
                    String.format(
                        Locale.US,
                        "[PredictiveBack] commit tag=%s edge=%s lastProgress=%.2f",
                        tag,
                        edge.name,
                        lastProgress
                    )
                )
                latestOnBack()
                // Guard against screens that stay mounted after onBack (e.g. deferred pop or veto).
                recoveryJob = uiScope.launch {
                    delay(550L)
                    if (committed) {
                        committed = false
                        val spec = if (latestReduceMotion) {
                            Motion.standard<Float>(Motion.REDUCE)
                        } else {
                            Motion.gentleSpring()
                        }
                        progressAnim.animateTo(0f, spec) {
                            latestOnProgress?.invoke(value)
                        }
                        latestOnProgress?.invoke(0f)
                    }
                }
            } catch (ce: CancellationException) {
                AppLog.i(
                    String.format(
                        Locale.US,
                        "[PredictiveBack] cancel tag=%s edge=%s lastProgress=%.2f",
                        tag,
                        edge.name,
                        lastProgress
                    )
                )
                committed = false
                recoveryJob?.cancel()
                recoveryJob = uiScope.launch {
                    val spec = if (latestReduceMotion) {
                        Motion.standard<Float>(Motion.REDUCE)
                    } else {
                        Motion.gentleSpring()
                    }
                    progressAnim.animateTo(0f, spec) {
                        latestOnProgress?.invoke(value)
                    }
                    latestOnProgress?.invoke(0f)
                }
                throw ce
            }
        }
    } else {
        BackHandler(enabled = enabled) {
            AppLog.i("[PredictiveBack] legacy_commit tag=$tag sdk=${capability.sdkInt} mode=${capability.mode.name}")
            latestOnBack()
        }
    }

    CompositionLocalProvider(LocalPredictiveBackProgress provides progressProvider) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .then(
                    if (drawBackdropScrim) {
                        Modifier.drawBehind {
                            val scrimAlpha = PredictiveBackPolicy.backdropScrimAlpha(
                                progress = progressAnim.value,
                                style = style,
                                reduceMotion = reduceMotion
                            )
                            if (scrimAlpha > 0.001f) {
                                drawRect(color = scrimBaseColor.copy(alpha = scrimAlpha))
                            }
                        }
                    } else {
                        Modifier
                    }
                )
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val tf = PredictiveBackPolicy.computeTransform(
                            progress = progressAnim.value,
                            swipeEdge = swipeEdge,
                            style = style,
                            reduceMotion = reduceMotion
                        )
                        if (tf.isActive) {
                            scaleX = tf.scale
                            scaleY = tf.scale
                            translationX = tf.translationXDp.dp.toPx()
                            translationY = tf.translationYDp.dp.toPx()
                            alpha = tf.contentAlpha
                            if (tf.cornerRadiusDp > 0.5f) {
                                shape = RoundedCornerShape(tf.cornerRadiusDp.dp)
                                clip = true
                            } else {
                                clip = false
                            }
                        } else {
                            scaleX = 1f
                            scaleY = 1f
                            translationX = 0f
                            translationY = 0f
                            alpha = 1f
                            clip = false
                        }
                    },
                content = content
            )
        }
    }
}
