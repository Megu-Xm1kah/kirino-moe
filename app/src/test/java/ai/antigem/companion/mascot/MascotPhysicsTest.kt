package ai.antigem.companion.mascot

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MascotPhysicsTest {
    private val eps = 0.001f
    private val bounds = MascotBounds(left = 0f, top = 100f, right = 1000f, bottom = 1800f)
    private val w = 200f
    private val h = 200f

    private fun resolve(
        x: Float,
        y: Float,
        composerInset: Float = 0f,
        safe: MascotBounds = bounds,
        spriteW: Float = w,
        spriteH: Float = h,
    ) = resolveMascotDock(
        positionPx = Offset(x, y),
        spriteWidthPx = spriteW,
        spriteHeightPx = spriteH,
        safeBounds = safe,
        composerInsetPx = composerInset,
        edgeThresholdPx = 40f,
        bottomThresholdPx = 60f,
    )

    @Test
    fun nearLeftEdgePeeksLeftWithInwardTilt() {
        val result = resolve(x = 20f, y = 600f)
        assertEquals(MascotDockState.PEEK_LEFT, result.state)
        assertEquals(-MascotPhysics.PEEK_HIDDEN_FRACTION * w, result.positionPx.x, eps)
        assertEquals(600f, result.positionPx.y, eps)
        assertEquals(10f, result.tiltDegrees, eps)
        val visible = (result.positionPx.x + w - bounds.left) / w
        assertTrue("more than 60% must stay visible, was $visible", visible > 0.6f)
    }

    @Test
    fun nearRightEdgePeeksRightMirrored() {
        val result = resolve(x = bounds.right - w - 10f, y = 600f)
        assertEquals(MascotDockState.PEEK_RIGHT, result.state)
        assertEquals(bounds.right - w + MascotPhysics.PEEK_HIDDEN_FRACTION * w, result.positionPx.x, eps)
        assertEquals(-10f, result.tiltDegrees, eps)
        val visible = (bounds.right - result.positionPx.x) / w
        assertTrue("more than 60% must stay visible, was $visible", visible > 0.6f)
    }

    @Test
    fun nearBottomPerchesOnComposerOnlyWithComposerInset() {
        val nearBottomY = bounds.bottom - h - 30f
        val perched = resolve(x = 400f, y = nearBottomY, composerInset = 120f)
        assertEquals(MascotDockState.COMPOSER_PERCH, perched.state)
        assertEquals(bounds.bottom - h, perched.positionPx.y, eps)
        assertEquals(400f, perched.positionPx.x, eps)
        assertEquals(0f, perched.tiltDegrees, eps)

        val noComposer = resolve(x = 400f, y = nearBottomY, composerInset = 0f)
        assertEquals(MascotDockState.FREE, noComposer.state)
        assertEquals(nearBottomY, noComposer.positionPx.y, eps)
    }

    @Test
    fun awayFromEdgesStaysFree() {
        val result = resolve(x = 400f, y = 600f, composerInset = 120f)
        assertEquals(MascotDockState.FREE, result.state)
        assertEquals(Offset(400f, 600f), result.positionPx)
        assertEquals(0f, result.tiltDegrees, eps)
    }

    @Test
    fun edgePeekTakesPriorityOverComposerPerch() {
        val result = resolve(x = 0f, y = bounds.bottom - h, composerInset = 120f)
        assertEquals(MascotDockState.PEEK_LEFT, result.state)
        assertEquals(bounds.bottom - h, result.positionPx.y, eps)
    }

    @Test
    fun narrowBoundsPickTheCloserEdge() {
        val narrow = MascotBounds(0f, 0f, 260f, 1000f)
        // Both edges are within the 40px threshold; the closer one wins and ties go left.
        assertEquals(MascotDockState.PEEK_LEFT, resolve(x = 25f, y = 300f, safe = narrow).state)
        assertEquals(MascotDockState.PEEK_LEFT, resolve(x = 30f, y = 300f, safe = narrow).state)
        assertEquals(MascotDockState.PEEK_RIGHT, resolve(x = 35f, y = 300f, safe = narrow).state)
    }

    @Test
    fun zeroBoundsAndZeroSpriteAreSafeAndFree() {
        val empty = resolve(x = 5f, y = 5f, composerInset = 50f, safe = MascotBounds.Empty)
        assertEquals(MascotDockState.FREE, empty.state)
        assertEquals(0f, empty.positionPx.x, eps)
        assertEquals(0f, empty.positionPx.y, eps)

        val zeroSprite = resolve(x = 0f, y = 600f, spriteW = 0f, spriteH = 0f)
        assertEquals(MascotDockState.FREE, zeroSprite.state)

        val nan = resolve(x = Float.NaN, y = 600f)
        assertEquals(MascotDockState.FREE, nan.state)
    }

    @Test
    fun squashScaleRestsAtOneAndSquashesAtPeak() {
        assertEquals(MascotScale(1f, 1f), MascotPhysics.squashScale(0f))
        val peak = MascotPhysics.squashScale(1f)
        assertEquals(1.12f, peak.x, eps)
        assertEquals(0.88f, peak.y, eps)
    }

    @Test
    fun dragTiltIsProportionalAndClamped() {
        assertEquals(0f, MascotPhysics.dragTilt(0f), eps)
        assertTrue(MascotPhysics.dragTilt(500f) > 0f)
        assertTrue(MascotPhysics.dragTilt(-500f) < 0f)
        assertEquals(12f, MascotPhysics.dragTilt(100_000f), eps)
        assertEquals(-12f, MascotPhysics.dragTilt(-100_000f), eps)
        assertEquals(0f, MascotPhysics.dragTilt(Float.NaN), eps)
    }

    @Test
    fun breathScaleStaysInRange() {
        assertEquals(0.985f, MascotPhysics.breathScaleY(-1f), eps)
        assertEquals(1.015f, MascotPhysics.breathScaleY(1f), eps)
        assertEquals(1.015f, MascotPhysics.breathScaleY(5f), eps)
    }

    @Test
    fun burstParticlesAreDeterministicAndUpward() {
        val a = MascotPhysics.burstParticles(sparkles = 8, hearts = 2)
        val b = MascotPhysics.burstParticles(sparkles = 8, hearts = 2)
        assertEquals(a, b)
        assertEquals(8, a.count { it.kind == MascotParticle.Kind.SPARKLE })
        assertEquals(2, a.count { it.kind == MascotParticle.Kind.HEART })
        a.filter { it.kind == MascotParticle.Kind.HEART }.forEach {
            assertTrue("hearts rise", it.directionY < 0f)
        }
        a.forEach { p ->
            val len = kotlin.math.sqrt(p.directionX * p.directionX + p.directionY * p.directionY)
            assertEquals(1f, len, eps)
        }
        assertTrue(MascotPhysics.burstParticles(sparkles = -1, hearts = -1).isEmpty())
    }

    @Test
    fun particleProgressHonoursDelay() {
        assertEquals(0f, MascotPhysics.particleProgress(0.1f, 0.2f), eps)
        assertEquals(1f, MascotPhysics.particleProgress(1f, 0.2f), eps)
        assertEquals(0.5f, MascotPhysics.particleProgress(0.5f, 0f), eps)
    }

    @Test
    fun flingThreshold() {
        assertTrue(MascotPhysics.isFling(1500f, 0f))
        assertTrue(!MascotPhysics.isFling(300f, 300f))
    }

    @Test
    fun stepFlingDecaysAndSettlesFreeInMiddle() {
        var x = 300f
        var y = 600f
        var vx = 800f
        var vy = 400f
        var settled = false
        for (i in 0 until 240) {
            val step = MascotPhysics.stepFling(
                x = x, y = y, vx = vx, vy = vy,
                minX = 0f, maxX = 800f, minY = 100f, maxY = 1600f,
                dtSeconds = 1f / 60f,
            )
            x = step.x
            y = step.y
            vx = step.vx
            vy = step.vy
            if (step.settled) {
                settled = true
                break
            }
        }
        assertTrue("Fling should settle within 4s", settled)
        assertEquals(0f, vx, eps)
        assertEquals(0f, vy, eps)
        assertTrue(x in 350f..750f)
        assertEquals(MascotDockState.FREE, resolve(x = x, y = y).state)
    }

    @Test
    fun stepFlingBouncesElasticallyOffAllFourEdges() {
        val right = MascotPhysics.stepFling(
            x = 795f, y = 500f, vx = 2000f, vy = 0f,
            minX = 0f, maxX = 800f, minY = 100f, maxY = 1600f,
            dtSeconds = 1f / 60f,
        )
        assertTrue(right.bouncedHorizontal)
        assertEquals(800f, right.x, eps)
        assertTrue(right.vx < 0f)
        assertTrue(right.impactSpeed >= MascotPhysics.STRONG_BOUNCE_SPEED_PX_S)

        val top = MascotPhysics.stepFling(
            x = 400f, y = 102f, vx = 0f, vy = -2000f,
            minX = 0f, maxX = 800f, minY = 100f, maxY = 1600f,
            dtSeconds = 1f / 60f,
        )
        assertTrue(top.bouncedVertical)
        assertEquals(100f, top.y, eps)
        assertTrue(top.vy > 0f)
    }

    @Test
    fun fastThrowSpinAndDecayBehaveSmoothly() {
        assertEquals(0f, MascotPhysics.fastThrowAngularVelocity(1_000f, 200f), eps)
        val spinRight = MascotPhysics.fastThrowAngularVelocity(2_800f, 0f)
        assertTrue("Expected fast throw spin >= 720 deg/s, was $spinRight", spinRight >= 720f)
        val spinLeft = MascotPhysics.fastThrowAngularVelocity(-2_800f, 0f)
        assertTrue("Expected fast throw spin <= -720 deg/s, was $spinLeft", spinLeft <= -720f)

        val (rot, nextAng) = MascotPhysics.stepSpin(0f, spinRight, 1f / 60f)
        assertTrue(rot > 0f)
        assertTrue(nextAng in 0f..spinRight)
    }

    @Test
    fun bounceSpinBoostKicksOnStrongBouncesOnly() {
        // Below 1100 px/s impact leaves angular velocity unchanged.
        assertEquals(200f, MascotPhysics.computeBounceSpinBoost(900f, 200f, 1f), eps)

        // Strong impact adds a lively spin kick in bounceDir.
        val boostedRight = MascotPhysics.computeBounceSpinBoost(1_800f, 0f, 1f)
        assertTrue("Expected strong bounce kick in 360..720, was $boostedRight", boostedRight in 360f..720f)

        val boostedLeft = MascotPhysics.computeBounceSpinBoost(2_400f, 500f, -1f)
        assertTrue("Expected bounce to flip and boost spin <= -720, was $boostedLeft", boostedLeft <= -720f)
    }

    @Test
    fun shortestAngleToUprightNormalizesIntoShortestArc() {
        assertEquals(10f, MascotPhysics.shortestAngleToUpright(370f), eps)
        assertEquals(-10f, MascotPhysics.shortestAngleToUpright(350f), eps)
        assertEquals(0f, MascotPhysics.shortestAngleToUpright(720f), eps)
        assertEquals(10f, MascotPhysics.shortestAngleToUpright(-350f), eps)
        assertEquals(0f, MascotPhysics.shortestAngleToUpright(Float.NaN), eps)
    }

    @Test
    fun shakeDetectorTriggersAngryAfterRapidReversals() {
        val detector = DragShakeDetector(minReversalDeltaPx = 20f, windowMs = 850L, requiredReversals = 4)
        assertTrue(!detector.onMove(100f, 1000L))
        assertTrue(!detector.onMove(140f, 1080L)) // right
        assertTrue(!detector.onMove(100f, 1160L)) // rev 1 (left)
        assertTrue(!detector.onMove(140f, 1240L)) // rev 2 (right)
        assertTrue(!detector.onMove(100f, 1320L)) // rev 3 (left)
        assertTrue(detector.onMove(140f, 1400L))  // rev 4 (right) -> angry!
    }

    @Test
    fun hardSlamTrackerEscalatesToAngryOnThreeSlamsWithinWindow() {
        val tracker = HardSlamTracker(windowMs = 5_000L, thresholdCount = 3)
        assertTrue(!tracker.recordSlam(1_000L))
        assertTrue(!tracker.recordSlam(2_500L))
        assertTrue(tracker.recordSlam(4_200L))

        // After escalation, old slams outside 5s expire cleanly.
        assertTrue(!tracker.recordSlam(10_000L))
        assertTrue(!tracker.recordSlam(16_000L))
        assertTrue(!tracker.recordSlam(18_000L))
        assertTrue(tracker.recordSlam(19_500L))
    }

    @Test
    fun edgePeekOffsetAndTuckedXComputeSideBezelTuck() {
        val spriteSize = 200f
        val expectedTuck = spriteSize * MascotPhysics.EDGE_PEEK_TUCK_FRACTION

        // Left strip -> tucks left by -36% of sprite width.
        assertEquals(-expectedTuck, MascotPhysics.computeEdgePeekOffsetPx(0f, spriteSize, 1080f), eps)
        assertEquals(-expectedTuck, MascotPhysics.computeEdgePeekOffsetPx(0.06f, spriteSize, 1080f), eps)

        // Right strip -> tucks right by +36% of sprite width.
        assertEquals(expectedTuck, MascotPhysics.computeEdgePeekOffsetPx(0.94f, spriteSize, 1080f), eps)
        assertEquals(expectedTuck, MascotPhysics.computeEdgePeekOffsetPx(1f, spriteSize, 1080f), eps)

        // Free-float in middle -> zero tuck.
        assertEquals(0f, MascotPhysics.computeEdgePeekOffsetPx(0.5f, spriteSize, 1080f), eps)
        assertEquals(0f, MascotPhysics.computeEdgePeekOffsetPx(0.2f, spriteSize, 1080f), eps)

        // Tucked window X with 28px padding margin.
        assertEquals(
            -28f - expectedTuck,
            MascotPhysics.computeEdgeTuckedX(MascotDockState.PEEK_LEFT, spriteSize, 0f, 1080f, marginPx = 28f),
            eps,
        )
        assertEquals(
            1080f - spriteSize - 28f + expectedTuck,
            MascotPhysics.computeEdgeTuckedX(MascotDockState.PEEK_RIGHT, spriteSize, 0f, 1080f, marginPx = 28f),
            eps,
        )
    }

    @Test
    fun inAppRoamDelayAndActionNeverRepeat() {
        var last: InAppRoamAction? = null
        for (seed in -10..30) {
            val delayMs = MascotPhysics.nextInAppRoamDelayMs(seed)
            assertTrue("Roam delay out of range: $delayMs", delayMs in 10_000L..24_000L)
            val action = MascotPhysics.pickInAppRoamAction(last, seed)
            assertTrue("Action repeated: $action", action != last)
            last = action
        }
    }

    @Test
    fun supermanCruisePointStartsEndsAndBobsSmoothly() {
        val start = MascotPhysics.computeSupermanCruisePoint(100f, 500f, 700f, 200f, progress = 0f)
        assertEquals(100f, start.first, eps)
        assertEquals(500f, start.second, eps)

        val end = MascotPhysics.computeSupermanCruisePoint(100f, 500f, 700f, 200f, progress = 1f)
        assertEquals(700f, end.first, eps)
        assertEquals(200f, end.second, eps)

        val mid = MascotPhysics.computeSupermanCruisePoint(100f, 500f, 700f, 200f, progress = 0.5f)
        assertEquals(400f, mid.first, eps)

        assertTrue(MascotPhysics.shouldMirrorSupermanFlight(-150f))
        assertTrue(!MascotPhysics.shouldMirrorSupermanFlight(150f))
        assertTrue(!MascotPhysics.shouldMirrorSupermanFlight(0f))
    }

    @Test
    fun handFightResistanceAndJitterBehaveCorrectly() {
        assertTrue(MascotPhysics.shouldResistDrag(recentSlams = 0, seed = 10))
        assertTrue(!MascotPhysics.shouldResistDrag(recentSlams = 0, seed = 40))
        // Recent slams boost resistance chance to 55%.
        assertTrue(MascotPhysics.shouldResistDrag(recentSlams = 2, seed = 40))
        assertTrue(!MascotPhysics.shouldResistDrag(recentSlams = 2, seed = 70))

        val (jx, jy) = MascotPhysics.computeHandFightJitterPx(elapsedMs = 120L, amplitudePx = 12f)
        assertTrue(kotlin.math.abs(jx) <= 12f + eps)
        assertTrue(kotlin.math.abs(jy) <= 12f + eps)
    }
}
