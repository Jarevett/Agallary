package com.agallary

import com.agallary.ui.components.BackSwipeEdge
import com.agallary.ui.components.PredictiveBackMode
import com.agallary.ui.components.PredictiveBackPolicy
import com.agallary.ui.components.PredictiveBackStyle
import com.agallary.ui.components.PredictiveBackTransform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for v2.4.4 Android Predictive Back Gesture support:
 * - API version gating (API 29..36)
 * - Root Home passthrough rules
 * - Progressive transform math (0..1, left vs right edge, cancel reset, reduceMotion, styles)
 */
class PredictiveBack244Test {

    @Test
    fun versionGating_api29To32_usesLegacyCallback() {
        for (sdk in 29..32) {
            val cap = PredictiveBackPolicy.capability(sdk)
            assertEquals("sdk=$sdk", PredictiveBackMode.LEGACY_CALLBACK, cap.mode)
            assertFalse("sdk=$sdk back-to-home", cap.supportsSystemBackToHome)
            assertFalse("sdk=$sdk in-app progress", cap.supportsInAppProgress)
            assertFalse("sdk=$sdk handler flag", PredictiveBackPolicy.shouldUsePredictiveBackHandler(sdk))
        }
    }

    @Test
    fun versionGating_api33_supportsSystemBackToHomeOnly() {
        val cap = PredictiveBackPolicy.capability(33)
        assertEquals(PredictiveBackMode.SYSTEM_BACK_TO_HOME_ONLY, cap.mode)
        assertTrue(cap.supportsSystemBackToHome)
        assertFalse(cap.supportsInAppProgress)
        assertFalse(PredictiveBackPolicy.shouldUsePredictiveBackHandler(33))
    }

    @Test
    fun versionGating_api34To36_enablesFullPredictiveBack() {
        for (sdk in 34..36) {
            val cap = PredictiveBackPolicy.capability(sdk)
            assertEquals("sdk=$sdk", PredictiveBackMode.FULL_PREDICTIVE, cap.mode)
            assertTrue("sdk=$sdk back-to-home", cap.supportsSystemBackToHome)
            assertTrue("sdk=$sdk in-app progress", cap.supportsInAppProgress)
            assertTrue("sdk=$sdk handler flag", PredictiveBackPolicy.shouldUsePredictiveBackHandler(sdk))
        }
    }

    @Test
    fun rootPassthrough_cleanHomePassesThroughOnApi33PlusOnly() {
        assertFalse(
            PredictiveBackPolicy.shouldInterceptRootBack(
                stackDepth = 1,
                hasActiveSelection = false,
                hasActiveOverlay = false
            )
        )
        for (sdk in 29..32) {
            assertFalse(
                "sdk=$sdk should not report system back-to-home passthrough",
                PredictiveBackPolicy.isRootBackToHomePassthrough(
                    sdkInt = sdk,
                    stackDepth = 1,
                    hasActiveSelection = false,
                    hasActiveOverlay = false
                )
            )
        }
        for (sdk in 33..36) {
            assertTrue(
                "sdk=$sdk should allow native system back-to-home at clean root",
                PredictiveBackPolicy.isRootBackToHomePassthrough(
                    sdkInt = sdk,
                    stackDepth = 1,
                    hasActiveSelection = false,
                    hasActiveOverlay = false
                )
            )
        }
    }

    @Test
    fun rootPassthrough_interceptedWhenSubScreenSelectionOrOverlayActive() {
        for (sdk in 29..36) {
            assertTrue(PredictiveBackPolicy.shouldInterceptRootBack(2, false, false))
            assertFalse(PredictiveBackPolicy.isRootBackToHomePassthrough(sdk, 2, false, false))

            assertTrue(PredictiveBackPolicy.shouldInterceptRootBack(1, true, false))
            assertFalse(PredictiveBackPolicy.isRootBackToHomePassthrough(sdk, 1, true, false))

            assertTrue(PredictiveBackPolicy.shouldInterceptRootBack(1, false, true))
            assertFalse(PredictiveBackPolicy.isRootBackToHomePassthrough(sdk, 1, false, true))
        }
    }

    @Test
    fun transformMath_zeroNegativeAndNaNReturnIdentity() {
        val cases = listOf(0f, -0.5f, Float.NaN, Float.NEGATIVE_INFINITY, 0.0005f)
        for (p in cases) {
            val tf = PredictiveBackPolicy.computeTransform(p, BackSwipeEdge.LEFT, PredictiveBackStyle.SUB_SCREEN)
            assertEquals("progress=$p", PredictiveBackTransform.Identity, tf)
            assertFalse("progress=$p inactive", tf.isActive)
        }
    }

    @Test
    fun transformMath_monotonicProgressionAndClampingAcrossStyles() {
        val steps = listOf(0.05f, 0.25f, 0.50f, 0.75f, 1.0f)
        for (style in PredictiveBackStyle.entries) {
            var prev = PredictiveBackTransform.Identity
            for (p in steps) {
                val cur = PredictiveBackPolicy.computeTransform(p, BackSwipeEdge.LEFT, style)
                assertTrue("$style p=$p active", cur.isActive)
                assertTrue("$style scale decreases", cur.scale <= prev.scale)
                assertTrue("$style corner increases", cur.cornerRadiusDp >= prev.cornerRadiusDp)
                assertTrue("$style shiftX increases", cur.translationXDp >= prev.translationXDp)
                if (prev.isActive) {
                    assertTrue("$style scrim fades down", cur.scrimAlpha <= prev.scrimAlpha + 1e-5f)
                    assertTrue("$style underlying scale grows", cur.underlyingScale >= prev.underlyingScale - 1e-5f)
                }
                prev = cur
            }
            // Exact endpoints at progress = 1.0f and clamped > 1.0f
            val atOne = PredictiveBackPolicy.computeTransform(1f, BackSwipeEdge.LEFT, style)
            val overOne = PredictiveBackPolicy.computeTransform(1.8f, BackSwipeEdge.LEFT, style)
            assertEquals(atOne, overOne)
            assertEquals(style.minScale, atOne.scale, 1e-4f)
            assertEquals(style.maxCornerRadiusDp, atOne.cornerRadiusDp, 1e-4f)
            assertEquals(style.maxShiftXDp, atOne.translationXDp, 1e-4f)
            assertEquals(style.maxShiftYDp, atOne.translationYDp, 1e-4f)
            assertEquals(style.minContentAlpha, atOne.contentAlpha, 1e-4f)
            assertEquals(0f, atOne.scrimAlpha, 1e-4f)
            assertEquals(1f, atOne.underlyingScale, 1e-4f)
        }
    }

    @Test
    fun transformMath_leftVsRightEdgeAreSymmetricOppositeDirections() {
        assertEquals(BackSwipeEdge.LEFT, PredictiveBackPolicy.swipeEdgeFromCompat(PredictiveBackPolicy.COMPAT_EDGE_LEFT))
        assertEquals(BackSwipeEdge.RIGHT, PredictiveBackPolicy.swipeEdgeFromCompat(PredictiveBackPolicy.COMPAT_EDGE_RIGHT))

        val left = PredictiveBackPolicy.computeTransform(0.5f, BackSwipeEdge.LEFT, PredictiveBackStyle.SUB_SCREEN)
        val right = PredictiveBackPolicy.computeTransform(0.5f, BackSwipeEdge.RIGHT, PredictiveBackStyle.SUB_SCREEN)

        assertTrue("left swipe shifts right (+X)", left.translationXDp > 0f)
        assertTrue("right swipe shifts left (-X)", right.translationXDp < 0f)
        assertEquals(left.translationXDp, -right.translationXDp, 1e-4f)
        assertEquals(left.scale, right.scale, 1e-4f)
        assertEquals(left.cornerRadiusDp, right.cornerRadiusDp, 1e-4f)
        assertEquals(left.scrimAlpha, right.scrimAlpha, 1e-4f)
    }

    @Test
    fun transformMath_cancelResetRestoresIdentity() {
        val mid = PredictiveBackPolicy.computeTransform(0.65f, BackSwipeEdge.RIGHT, PredictiveBackStyle.VIEWER)
        assertTrue(mid.isActive)
        assertTrue(mid.scale < 0.95f)
        assertTrue(mid.cornerRadiusDp > 15f)
        assertTrue(mid.translationXDp < -10f)

        val reset = PredictiveBackPolicy.computeTransform(0f, BackSwipeEdge.RIGHT, PredictiveBackStyle.VIEWER)
        assertEquals(PredictiveBackTransform.Identity, reset)
        assertFalse(reset.isActive)
        assertEquals(1f, reset.scale, 1e-6f)
        assertEquals(0f, reset.cornerRadiusDp, 1e-6f)
        assertEquals(0f, reset.translationXDp, 1e-6f)
        assertEquals(0f, reset.scrimAlpha, 1e-6f)
        assertEquals(1f, reset.underlyingScale, 1e-6f)
    }

    @Test
    fun transformMath_reduceMotionEliminatesShiftsAndSoftensScale() {
        val reduced = PredictiveBackPolicy.computeTransform(
            progress = 1f,
            swipeEdge = BackSwipeEdge.LEFT,
            style = PredictiveBackStyle.VIEWER,
            reduceMotion = true
        )
        assertTrue(reduced.isActive)
        assertEquals(0f, reduced.translationXDp, 1e-6f)
        assertEquals(0f, reduced.translationYDp, 1e-6f)
        assertEquals(1f, reduced.underlyingScale, 1e-6f)
        assertEquals(0.97f, reduced.scale, 1e-4f)
        assertEquals(0.88f, reduced.contentAlpha, 1e-4f)
    }

    @Test
    fun transformMath_sheetStyleIncludesVerticalShiftAndSubtleFade() {
        val sheetMid = PredictiveBackPolicy.computeTransform(0.5f, BackSwipeEdge.LEFT, PredictiveBackStyle.SHEET)
        val screenMid = PredictiveBackPolicy.computeTransform(0.5f, BackSwipeEdge.LEFT, PredictiveBackStyle.SUB_SCREEN)

        assertTrue(sheetMid.translationYDp > 0f)
        assertTrue(sheetMid.contentAlpha < 1f)
        assertEquals(0f, screenMid.translationYDp, 1e-6f)
        assertEquals(1f, screenMid.contentAlpha, 1e-6f)
    }
}
