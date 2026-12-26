package ai.antigem.companion.overlay

import ai.antigem.companion.mascot.CompanionAwarenessLevel
import ai.antigem.companion.mascot.DragShakeDetector
import ai.antigem.companion.mascot.HardSlamTracker
import ai.antigem.companion.mascot.MascotParticleSystem
import ai.antigem.companion.mascot.MascotPhysics
import ai.antigem.companion.mascot.MascotPoint
import ai.antigem.companion.mascot.MascotPreferences
import ai.antigem.companion.mascot.MascotSettings
import ai.antigem.companion.mascot.RawVelocityTracker
import ai.antigem.companion.mascot.shouldPlayMascotSfx
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionSystemOverlayLogicTest {

    @Test
    fun restEdgeFreeFloatsInMiddleAndPeeksOnlyWithinEdgeStrip() {
        // Screen area [0, 1080), sprite width 200 -> maxX = 880, edgeStrip = 48px.
        assertEquals(OverlayRestEdge.PEEK_LEFT, resolveOverlayRestEdge(x = 0, width = 200, areaLeft = 0, areaRight = 1080, edgeStripPx = 48))
        assertEquals(OverlayRestEdge.PEEK_LEFT, resolveOverlayRestEdge(x = 48, width = 200, areaLeft = 0, areaRight = 1080, edgeStripPx = 48))
        // Away from both edges -> stays FREE (no forced edge dock!).
        assertEquals(OverlayRestEdge.FREE, resolveOverlayRestEdge(x = 49, width = 200, areaLeft = 0, areaRight = 1080, edgeStripPx = 48))
        assertEquals(OverlayRestEdge.FREE, resolveOverlayRestEdge(x = 440, width = 200, areaLeft = 0, areaRight = 1080, edgeStripPx = 48))
        assertEquals(OverlayRestEdge.FREE, resolveOverlayRestEdge(x = 831, width = 200, areaLeft = 0, areaRight = 1080, edgeStripPx = 48))
        // Within right strip -> PEEK_RIGHT.
        assertEquals(OverlayRestEdge.PEEK_RIGHT, resolveOverlayRestEdge(x = 832, width = 200, areaLeft = 0, areaRight = 1080, edgeStripPx = 48))
        assertEquals(OverlayRestEdge.PEEK_RIGHT, resolveOverlayRestEdge(x = 880, width = 200, areaLeft = 0, areaRight = 1080, edgeStripPx = 48))
    }

    @Test
    fun stepOverlayFlingDecaysAndBouncesOffAllFourWalls() {
        // Free-space decay reduces velocity smoothly.
        val glide = stepOverlayFling(
            x = 400f, y = 600f,
            vx = 1000f, vy = -500f,
            minX = 0f, maxX = 880f, minY = 0f, maxY = 1600f,
            dtSeconds = 1f / 60f,
        )
        assertFalse(glide.bouncedHorizontal)
        assertFalse(glide.bouncedVertical)
        assertFalse(glide.settled)
        assertTrue(glide.x > 400f)
        assertTrue(glide.y < 600f)
        assertTrue(glide.vx in 0f..1000f)

        // Right wall bounce reflects vx negative with restitution.
        val rightBounce = stepOverlayFling(
            x = 875f, y = 600f,
            vx = 1500f, vy = 0f,
            minX = 0f, maxX = 880f, minY = 0f, maxY = 1600f,
            dtSeconds = 1f / 60f,
        )
        assertTrue(rightBounce.bouncedHorizontal)
        assertEquals(880f, rightBounce.x, 0.001f)
        assertTrue(rightBounce.vx < 0f)
        assertTrue(rightBounce.impactSpeed > 1000f)

        // Left wall bounce reflects vx positive.
        val leftBounce = stepOverlayFling(
            x = 2f, y = 600f,
            vx = -1200f, vy = 0f,
            minX = 0f, maxX = 880f, minY = 0f, maxY = 1600f,
            dtSeconds = 1f / 60f,
        )
        assertTrue(leftBounce.bouncedHorizontal)
        assertEquals(0f, leftBounce.x, 0.001f)
        assertTrue(leftBounce.vx > 0f)

        // Top and bottom wall bounces reflect vy.
        val topBounce = stepOverlayFling(
            x = 400f, y = 2f,
            vx = 0f, vy = -1200f,
            minX = 0f, maxX = 880f, minY = 0f, maxY = 1600f,
            dtSeconds = 1f / 60f,
        )
        assertTrue(topBounce.bouncedVertical)
        assertEquals(0f, topBounce.y, 0.001f)
        assertTrue(topBounce.vy > 0f)

        val bottomBounce = stepOverlayFling(
            x = 400f, y = 1598f,
            vx = 0f, vy = 1200f,
            minX = 0f, maxX = 880f, minY = 0f, maxY = 1600f,
            dtSeconds = 1f / 60f,
        )
        assertTrue(bottomBounce.bouncedVertical)
        assertEquals(1600f, bottomBounce.y, 0.001f)
        assertTrue(bottomBounce.vy < 0f)
    }

    @Test
    fun velocityTiltAndFastFlingSurprisedThreshold() {
        assertEquals(0f, computeOverlayVelocityTilt(0f), 0.001f)
        assertEquals(0f, computeOverlayVelocityTilt(Float.NaN), 0.001f)
        assertEquals(OVERLAY_MAX_TILT_DEGREES, computeOverlayVelocityTilt(5000f), 0.001f)
        assertEquals(-OVERLAY_MAX_TILT_DEGREES, computeOverlayVelocityTilt(-5000f), 0.001f)

        assertFalse(isFastOverlayFling(1000f, 500f))
        assertTrue(isFastOverlayFling(1500f, 0f))
        assertTrue(isFastOverlayFling(1000f, 1100f))
        assertFalse(isFastOverlayFling(Float.NaN, 2000f))
    }

    @Test
    fun peekMirrorFlipsOnRightHalfOnly() {
        assertFalse(shouldMirrorPeek(x = 0, width = 200, areaLeft = 0, areaRight = 1080))
        assertFalse(shouldMirrorPeek(x = 439, width = 200, areaLeft = 0, areaRight = 1080))
        assertTrue(shouldMirrorPeek(x = 440, width = 200, areaLeft = 0, areaRight = 1080))
        assertTrue(shouldMirrorPeek(x = 880, width = 200, areaLeft = 0, areaRight = 1080))
    }

    @Test
    fun spriteFrameIndexWrapsAndRespectsQuietMode() {
        assertEquals(4, spriteFrameCount(bitmapWidth = 512, bitmapHeight = 128))
        assertEquals(1, spriteFrameCount(bitmapWidth = 128, bitmapHeight = 128))
        assertEquals(1, spriteFrameCount(bitmapWidth = 0, bitmapHeight = 128))

        assertEquals(1, nextSpriteFrameIndex(currentIndex = 0, frameCount = 4, quiet = false))
        assertEquals(2, nextSpriteFrameIndex(currentIndex = 1, frameCount = 4, quiet = false))
        assertEquals(3, nextSpriteFrameIndex(currentIndex = 2, frameCount = 4, quiet = false))
        assertEquals(0, nextSpriteFrameIndex(currentIndex = 3, frameCount = 4, quiet = false))

        // Quiet mode always holds frame 0.
        assertEquals(0, nextSpriteFrameIndex(currentIndex = 0, frameCount = 4, quiet = true))
        assertEquals(0, nextSpriteFrameIndex(currentIndex = 2, frameCount = 4, quiet = true))
    }

    @Test
    fun overlayPositionRoundTripsNormalizedAcrossEdgesCenterInsetsAndZeroSpan() {
        val eps = 0.002f
        // Insets: area [40, 100] .. [1040, 1900], sprite 200x200 -> availW = 800, availH = 1600.
        val cases = listOf(
            MascotPoint(0f, 0f) to (40 to 100),
            MascotPoint(1f, 1f) to (840 to 1700),
            MascotPoint(0.5f, 0.5f) to (440 to 900),
            MascotPoint(0.25f, 0.75f) to (240 to 1300),
        )
        for ((norm, expectedPx) in cases) {
            val px = normalizedToOverlayPx(
                normalized = norm,
                width = 200,
                height = 200,
                areaLeft = 40,
                areaTop = 100,
                areaRight = 1040,
                areaBottom = 1900,
            )
            assertEquals(expectedPx, px)

            val back = overlayPxToNormalized(
                x = px.first,
                y = px.second,
                width = 200,
                height = 200,
                areaLeft = 40,
                areaTop = 100,
                areaRight = 1040,
                areaBottom = 1900,
            )
            assertEquals(norm.x, back.x, eps)
            assertEquals(norm.y, back.y, eps)
        }

        // Zero / negative available span never divides by zero or produces NaN.
        val zeroSpanNorm = overlayPxToNormalized(
            x = 40, y = 100, width = 300, height = 300,
            areaLeft = 40, areaTop = 100, areaRight = 240, areaBottom = 200,
        )
        assertEquals(0f, zeroSpanNorm.x, 0f)
        assertEquals(0f, zeroSpanNorm.y, 0f)

        val zeroSpanPx = normalizedToOverlayPx(
            normalized = MascotPoint(0.5f, 0.5f), width = 300, height = 300,
            areaLeft = 40, areaTop = 100, areaRight = 240, areaBottom = 200,
        )
        assertEquals(40 to 100, zeroSpanPx)
    }

    @Test
    fun tapActionMapsSingleDoubleAndTripleTaps() {
        assertEquals(OverlayTapAction.NONE, resolveOverlayTapAction(0))
        assertEquals(OverlayTapAction.NONE, resolveOverlayTapAction(-1))
        assertEquals(OverlayTapAction.OPEN_MINI_SHEET, resolveOverlayTapAction(1))
        assertEquals(OverlayTapAction.OPEN_APP, resolveOverlayTapAction(2))
        assertEquals(OverlayTapAction.RANDOM_INTERACTION, resolveOverlayTapAction(3))
        assertEquals(OverlayTapAction.RANDOM_INTERACTION, resolveOverlayTapAction(5))
    }

    @Test
    fun randomOverlayInteractionNeverRepeatsLastConsecutively() {
        var last: OverlayInteraction? = null
        for (seed in -10..30) {
            val picked = pickRandomOverlayInteraction(last, seed)
            assertNotEquals(last, picked)
            last = picked
        }
    }

    @Test
    fun soundEffectsGateRespectsToggleQuietHoursAndRinger() {
        assertTrue(shouldPlayMascotSfx(soundEnabled = true, quietMode = false, inQuietHours = false, ringerNormal = true))
        assertFalse(shouldPlayMascotSfx(soundEnabled = false, quietMode = false, inQuietHours = false, ringerNormal = true))
        assertFalse(shouldPlayMascotSfx(soundEnabled = true, quietMode = true, inQuietHours = false, ringerNormal = true))
        assertFalse(shouldPlayMascotSfx(soundEnabled = true, quietMode = false, inQuietHours = true, ringerNormal = true))
        assertFalse(shouldPlayMascotSfx(soundEnabled = true, quietMode = false, inQuietHours = false, ringerNormal = false))
    }

    @Test
    fun clampOverlayPositionReclampsAfterScreenRotation() {
        // Portrait bottom-right (880, 1800) rotated into landscape [0, 0]..[2000, 1080] with 200x200 sprite -> y clamped to 880.
        assertEquals(
            880 to 880,
            clampOverlayPosition(
                x = 880, y = 1800, width = 200, height = 200,
                areaLeft = 0, areaTop = 0, areaRight = 2000, areaBottom = 1080,
            ),
        )
        // Out-of-bounds negative coordinates clamp to area insets.
        assertEquals(
            40 to 80,
            clampOverlayPosition(
                x = -50, y = 10, width = 200, height = 200,
                areaLeft = 40, areaTop = 80, areaRight = 1040, areaBottom = 1880,
            ),
        )
        // With horizontalTuckPx enabled, x may tuck past left/right edges while y stays strictly inside safe bars!
        assertEquals(
            -32 to 80,
            clampOverlayPosition(
                x = -200, y = -100, width = 200, height = 200,
                areaLeft = 40, areaTop = 80, areaRight = 1040, areaBottom = 1880,
                horizontalTuckPx = 72,
            ),
        )
        assertEquals(
            912 to 1680,
            clampOverlayPosition(
                x = 1200, y = 2200, width = 200, height = 200,
                areaLeft = 40, areaTop = 80, areaRight = 1040, areaBottom = 1880,
                horizontalTuckPx = 72,
            ),
        )
        // Peek orientation: left edge flips horizontally so she faces inward; right edge stays unflipped.
        assertFalse(shouldMirrorOverlayPeek(OverlayRestEdge.PEEK_LEFT))
        assertTrue(shouldMirrorOverlayPeek(OverlayRestEdge.PEEK_RIGHT))
        assertFalse(shouldMirrorOverlayPeek(OverlayRestEdge.FREE))
    }

    @Test
    fun roamGateRespectsAllSafetyFlags() {
        assertTrue(
            shouldRunOverlayRoam(
                roamEnabled = true,
                quietMode = false,
                inQuietHours = false,
                awarenessLevel = CompanionAwarenessLevel.AWARE,
                screenOn = true,
                dragging = false,
                flinging = false,
                cardOpen = false,
            ),
        )
        assertTrue(
            shouldRunOverlayRoam(
                roamEnabled = true,
                quietMode = false,
                inQuietHours = false,
                awarenessLevel = CompanionAwarenessLevel.EXPRESSIVE,
                screenOn = true,
                dragging = false,
                flinging = false,
                cardOpen = false,
            ),
        )
        assertFalse(shouldRunOverlayRoam(false, false, false, CompanionAwarenessLevel.AWARE, true, false, false, false))
        assertFalse(shouldRunOverlayRoam(true, true, false, CompanionAwarenessLevel.AWARE, true, false, false, false))
        assertFalse(shouldRunOverlayRoam(true, false, true, CompanionAwarenessLevel.AWARE, true, false, false, false))
        assertFalse(shouldRunOverlayRoam(true, false, false, CompanionAwarenessLevel.SILENT, true, false, false, false))
        assertFalse(shouldRunOverlayRoam(true, false, false, CompanionAwarenessLevel.AWARE, false, false, false, false))
        assertFalse(shouldRunOverlayRoam(true, false, false, CompanionAwarenessLevel.AWARE, true, true, false, false))
        assertFalse(shouldRunOverlayRoam(true, false, false, CompanionAwarenessLevel.AWARE, true, false, true, false))
        assertFalse(shouldRunOverlayRoam(true, false, false, CompanionAwarenessLevel.AWARE, true, false, false, true))
    }

    @Test
    fun roamDelayBoundsMatchAwarenessLevels() {
        for (seed in -5..25) {
            val expr = nextOverlayRoamDelayMs(CompanionAwarenessLevel.EXPRESSIVE, seed)
            assertTrue("EXPRESSIVE delay out of range: $expr", expr in 10_000L..18_000L)

            val aware = nextOverlayRoamDelayMs(CompanionAwarenessLevel.AWARE, seed)
            assertTrue("AWARE delay out of range: $aware", aware in 14_000L..24_000L)

            assertEquals(Long.MAX_VALUE, nextOverlayRoamDelayMs(CompanionAwarenessLevel.SILENT, seed))
        }
    }

    @Test
    fun chaoticRoamActionsAndSupermanMirrorAndFightHandBehaveAsExpected() {
        val allActions = OverlayRoamAction.entries.toSet()
        assertTrue(OverlayRoamAction.SUPERMAN_CRUISE in allActions)
        assertTrue(OverlayRoamAction.PINBALL_ZOOMIES in allActions)
        assertTrue(OverlayRoamAction.EDGE_SLIDE in allActions)
        assertTrue(OverlayRoamAction.SELF_YEET_FLIP in allActions)

        val pinball = computeRoamImpulse(
            OverlayRoamAction.PINBALL_ZOOMIES, posX = 50f, posY = 600f,
            areaLeft = 0f, areaTop = 0f, areaRight = 1080f, areaBottom = 1920f, sizePx = 200f, seed = 100,
        )
        val pinballSpeed = kotlin.math.hypot(pinball.first, pinball.second)
        assertTrue("Pinball speed out of range: $pinballSpeed", pinballSpeed in 1_790f..2_410f)

        val yeet = computeRoamImpulse(
            OverlayRoamAction.SELF_YEET_FLIP, posX = 400f, posY = 800f,
            areaLeft = 0f, areaTop = 0f, areaRight = 1080f, areaBottom = 1920f, sizePx = 200f, seed = 3,
        )
        assertTrue("Expected upward yeet impulse, got ${yeet.second}", yeet.second < -500f)

        assertTrue(computeSupermanFlightMirror(-100f))
        assertFalse(computeSupermanFlightMirror(0f))
        assertFalse(computeSupermanFlightMirror(100f))

        // Base ~25% chance when recentSlams == 0, ~55% when recentSlams > 0.
        assertEquals(25, (0 until 100).count { shouldFightHand(recentSlams = 0, seed = it) })
        assertEquals(55, (0 until 100).count { shouldFightHand(recentSlams = 2, seed = it) })
    }

    @Test
    fun roamActionNeverRepeatsAndImpulseTargetsFartherEdge() {
        var last: OverlayRoamAction? = null
        for (seed in -10..30) {
            val action = pickOverlayRoamAction(last, seed)
            assertNotEquals(last, action)
            last = action
        }

        // On left half (x = 50 in [0..1080]) -> ZOOM_ACROSS and CROSS_TO_OPPOSITE_EDGE push right (+vx).
        val zoomRight = computeRoamImpulse(
            OverlayRoamAction.ZOOM_ACROSS, posX = 50f, posY = 600f,
            areaLeft = 0f, areaTop = 0f, areaRight = 1080f, areaBottom = 1920f, sizePx = 200f, seed = 42,
        )
        assertTrue(zoomRight.first in 1_400f..2_200f)

        val crossLeft = computeRoamImpulse(
            OverlayRoamAction.CROSS_TO_OPPOSITE_EDGE, posX = 820f, posY = 600f,
            areaLeft = 0f, areaTop = 0f, areaRight = 1080f, areaBottom = 1920f, sizePx = 200f, seed = 7,
        )
        assertTrue(crossLeft.first in -1_500f..-1_100f)

        assertEquals(
            0f to 0f,
            computeRoamImpulse(
                OverlayRoamAction.NAP_SLEEP, posX = 400f, posY = 600f,
                areaLeft = 0f, areaTop = 0f, areaRight = 1080f, areaBottom = 1920f, sizePx = 200f, seed = 1,
            ),
        )
    }

    @Test
    fun rawVelocityTrackerMeasuresScreenSpaceFlingVelocity() {
        val tracker = RawVelocityTracker(alpha = 0.5f)
        tracker.addSample(100f, 500f, 1000L)
        tracker.addSample(140f, 480f, 1016L) // +2500 px/s X, -1250 px/s Y
        tracker.addSample(180f, 460f, 1032L)
        tracker.addSample(220f, 440f, 1048L)
        assertTrue("Expected positive screen-space vx > 1500, got ${tracker.vx}", tracker.vx > 1_500f)
        assertTrue("Expected negative screen-space vy < -700, got ${tracker.vy}", tracker.vy < -700f)

        // Stale pause (>180ms) clears stale fling momentum.
        tracker.addSample(221f, 440f, 1400L)
        assertEquals(0f, tracker.vx, 0.001f)
        assertEquals(0f, tracker.vy, 0.001f)
    }

    @Test
    fun particleSystemEmitsStepsAndExpiresCleanly() {
        val vfx = MascotParticleSystem()
        assertEquals(0, vfx.activeCount)

        vfx.emitBounceImpact(100f, 100f, 1.4f)
        vfx.emitDizzyStars(100f, 60f)
        vfx.emitAngryPuff(100f, 50f)
        vfx.emitLandDust(100f, 180f)
        assertTrue(vfx.activeCount > 0)
        assertTrue(vfx.activeCount <= MascotParticleSystem.MAX_PARTICLES)

        // Advance 2.5 seconds in 50ms steps -> all particles expire.
        repeat(50) { vfx.step(0.05f) }
        assertEquals(0, vfx.activeCount)
    }

    @Test
    fun mascotSettingsSystemOverlayDefaultsFalseAndSurvivesSanitize() {
        val defaults = MascotSettings()
        assertFalse(defaults.systemOverlayEnabled)

        val enabled = MascotPreferences.sanitize(MascotSettings(systemOverlayEnabled = true, sizeDp = 500))
        assertTrue(enabled.systemOverlayEnabled)
        assertEquals(MascotPreferences.MAX_SIZE_DP, enabled.sizeDp)
    }

    @Test
    fun fastThrowSpinCompletesFull360AndShortestUprightRecovery() {
        val initialSpin = MascotPhysics.fastThrowAngularVelocity(2_800f, 0f)
        assertTrue("Expected >= 720 deg/s, was $initialSpin", kotlin.math.abs(initialSpin) >= 720f)

        var rot = 0f
        var ang = initialSpin
        repeat(90) {
            val (nextRot, nextAng) = MascotPhysics.stepSpin(rot, ang, 1f / 60f)
            rot = nextRot
            ang = nextAng
        }
        assertTrue("Expected full 360+ rotation over flight, was $rot", rot >= 360f)

        val boosted = MascotPhysics.computeBounceSpinBoost(1_900f, ang, -1f)
        assertTrue("Expected bounce spin boost < -360, was $boosted", boosted <= -360f)

        assertEquals(10f, MascotPhysics.shortestAngleToUpright(370f), 0.001f)
        assertEquals(-10f, MascotPhysics.shortestAngleToUpright(350f), 0.001f)
        assertEquals(0f, MascotPhysics.shortestAngleToUpright(720f), 0.001f)
        assertEquals(10f, MascotPhysics.shortestAngleToUpright(-350f), 0.001f)
    }
}
