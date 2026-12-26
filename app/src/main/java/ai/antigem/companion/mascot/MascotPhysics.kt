package ai.antigem.companion.mascot

import androidx.compose.ui.geometry.Offset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** Where the mascot rests after a drag/fling settles. */
enum class MascotDockState { FREE, PEEK_LEFT, PEEK_RIGHT, COMPOSER_PERCH }

/** Playful interaction milestones reported to hosts through `onMetaInteraction`. */
enum class MascotMetaEvent { PETTED, DOCKED_EDGE, PERCHED_COMPOSER, FLUNG }

/** Autonomous chaotic roam actions for the in-app [MascotOverlay]. */
enum class InAppRoamAction {
    SUPERMAN_CRUISE,
    PINBALL_ZOOMIES,
    EDGE_SNEAK_PEEK,
    SELF_YEET_FLIP,
    PLAY_TRICK,
}

/**
 * Result of [resolveMascotDock]: the dock [state], the sprite top-left [positionPx] to rest at
 * (may lie partly outside the safe bounds while peeking) and the resting [tiltDegrees].
 */
data class MascotDockResult(
    val state: MascotDockState,
    val positionPx: Offset,
    val tiltDegrees: Float,
)

/** Horizontal/vertical scale pair used for squash-and-stretch. */
data class MascotScale(val x: Float, val y: Float)

/** Result of one 2D fling physics step with exponential air friction and 4-wall elastic bounce. */
data class MascotFlingStep(
    val x: Float,
    val y: Float,
    val vx: Float,
    val vy: Float,
    val bouncedHorizontal: Boolean,
    val bouncedVertical: Boolean,
    val impactSpeed: Float,
    val settled: Boolean,
)

/** One reaction burst particle, in sprite-relative units (multiply by the sprite size). */
data class MascotParticle(
    val kind: Kind,
    /** Unit direction vector the particle travels along. */
    val directionX: Float,
    val directionY: Float,
    /** Travel distance at full progress, as a fraction of the sprite's smaller dimension. */
    val distance: Float,
    /** Particle size as a fraction of the sprite's smaller dimension. */
    val size: Float,
    /** Progress fraction (0..1) at which this particle starts appearing. */
    val delay: Float,
) {
    enum class Kind { SPARKLE, HEART }
}

/**
 * Pure physics, docking and reaction math for the mascot overlay. No Android framework calls, so
 * everything here is unit-testable on the JVM.
 */
object MascotPhysics {
    /** Fraction of the sprite width that hides past the screen edge while peeking (`peek.png` has ~11% side margin). */
    const val PEEK_HIDDEN_FRACTION: Float = 0.14f

    /** Fraction of the sprite width tucked past the bezel for side-edge peek docking so `peek.png` sits flush. */
    const val EDGE_PEEK_TUCK_FRACTION: Float = 0.14f

    /** Normalized horizontal strip width at each screen edge that triggers side-edge peek tucking. */
    const val EDGE_PEEK_STRIP_FRACTION: Float = 0.06f

    /** Resting tilt (degrees) while peeking from the left edge; the right edge mirrors it. */
    const val PEEK_TILT_DEGREES: Float = 10f

    /** Maximum dangle rotation (degrees) while dragging. */
    const val MAX_DRAG_TILT_DEGREES: Float = 12f

    /** Degrees of dangle per 1000 px/s of horizontal drag velocity. */
    const val DRAG_TILT_PER_1000_PX_S: Float = 6f

    /** Peak squash on landing / pet: `scaleX = 1 + amount`, `scaleY = 1 - amount`. */
    const val SQUASH_AMOUNT: Float = 0.12f

    /** Release speed (px/s) above which a drag release counts as a fling. */
    const val FLING_SPEED_PX_S: Float = 1200f

    /** Maximum fling speed (px/s) clamped on release. */
    const val MAX_FLING_SPEED_PX_S: Float = 5_500f

    /** Exponential air-friction rate (1/s) for 2D fling glide (`decay = exp(-FLING_FRICTION * dt)`). */
    const val FLING_FRICTION: Float = 3.4f

    /** Velocity restitution factor on elastic wall bounce across all 4 screen edges. */
    const val WALL_BOUNCE_RESTITUTION: Float = 0.58f

    /** Speed (px/s) below which a 2D fling glide comes to rest. */
    const val FLING_SETTLE_SPEED_PX_S: Float = 40f

    /** Wall impact speed (px/s) above which a bounce triggers a strong-impact reaction. */
    const val STRONG_BOUNCE_SPEED_PX_S: Float = 750f

    /** Release speed (px/s) above which a fast throw imparts mid-air spin and whoosh SFX. */
    const val FAST_THROW_SPIN_SPEED_PX_S: Float = 1_300f

    /** Wall impact speed (px/s) above which a wall slam stuns Gemini Chan into `dizzy`. */
    const val HARD_SLAM_SPEED_PX_S: Float = 1_800f

    /** Exponential decay rate (1/s) for mid-air spin angular velocity. */
    const val SPIN_FRICTION: Float = 1.65f

    /** Breathing scaleY amplitude (`0.985..1.015`). */
    const val BREATH_SCALE_AMPLITUDE: Float = 0.015f

    /**
     * Squash-and-stretch scale for an animated squash [amount] (1 = full squash, 0 = rest,
     * negative = stretch overshoot from a bouncy spring). Volume-preserving-ish and never
     * collapses below a small positive scale.
     */
    fun squashScale(amount: Float): MascotScale {
        val a = amount.coerceIn(-1.5f, 1.5f) * SQUASH_AMOUNT
        return MascotScale(x = (1f + a).coerceAtLeast(0.5f), y = (1f - a).coerceAtLeast(0.5f))
    }

    /** Breathing scaleY for a breathing [phase] in `-1..1`. */
    fun breathScaleY(phase: Float): Float = 1f + BREATH_SCALE_AMPLITUDE * phase.coerceIn(-1f, 1f)

    /** Dangle rotation proportional to horizontal drag velocity, clamped to ±[MAX_DRAG_TILT_DEGREES]. */
    fun dragTilt(velocityX: Float): Float {
        if (velocityX.isNaN()) return 0f
        return (velocityX / 1000f * DRAG_TILT_PER_1000_PX_S)
            .coerceIn(-MAX_DRAG_TILT_DEGREES, MAX_DRAG_TILT_DEGREES)
    }

    /** Exponential low-pass smoothing of a velocity sample (alpha in 0..1, higher = snappier). */
    fun smoothVelocity(previous: Float, sample: Float, alpha: Float = 0.35f): Float {
        if (sample.isNaN() || sample.isInfinite()) return previous
        val a = alpha.coerceIn(0f, 1f)
        return previous + (sample - previous) * a
    }

    /** True when a release velocity is fast enough to count as a fling. */
    fun isFling(velocityX: Float, velocityY: Float, thresholdPxPerSecond: Float = FLING_SPEED_PX_S): Boolean {
        val speed = sqrt(velocityX * velocityX + velocityY * velocityY)
        return !speed.isNaN() && speed >= thresholdPxPerSecond
    }

    /**
     * Computes an initial mid-air spin angular velocity (deg/s) for fast throws (`speed > 1300 px/s`),
     * scaling up to `540..1440 deg/s` for full 360°+ cartwheel rotations, returning `0f` for gentle
     * drags or slow throws.
     */
    fun fastThrowAngularVelocity(vx: Float, vy: Float): Float {
        if (!vx.isFinite() || !vy.isFinite()) return 0f
        val speed = hypot(vx, vy)
        if (speed <= FAST_THROW_SPIN_SPEED_PX_S) return 0f
        val sign = if (vx < 0f) -1f else 1f
        val normalized = ((speed - FAST_THROW_SPIN_SPEED_PX_S) / 2_700f).coerceIn(0f, 1f)
        return sign * (540f + normalized * 900f)
    }

    /**
     * Adds a lively spin kick (`±360..720 deg/s`) on high-speed wall bounces (`impactSpeed > 1100 px/s`)
     * in the direction of [bounceDir].
     */
    internal fun computeBounceSpinBoost(
        impactSpeed: Float,
        currentAngularVel: Float,
        bounceDir: Float,
    ): Float {
        val base = if (currentAngularVel.isFinite()) currentAngularVel else 0f
        if (!impactSpeed.isFinite() || impactSpeed <= 1_100f) return base
        val dir = if (bounceDir < 0f) -1f else 1f
        val normalized = ((impactSpeed - 1_100f) / 1_900f).coerceIn(0f, 1f)
        val kick = dir * (360f + normalized * 360f)
        val carried = abs(base) * 0.45f * dir
        return (carried + kick).coerceIn(-1_800f, 1_800f)
    }

    /**
     * Normalizes an accumulated rotation [angleDeg] into `-180..180` so upright recovery always
     * takes the shortest arc back to `0°` instead of unwinding multiple full turns backward.
     */
    internal fun shortestAngleToUpright(angleDeg: Float): Float {
        if (!angleDeg.isFinite()) return 0f
        var normalized = angleDeg % 360f
        if (normalized > 180f) normalized -= 360f
        if (normalized < -180f) normalized += 360f
        return if (normalized == -0f) 0f else normalized
    }

    /**
     * Integrates mid-air spin [rotationDeg] and exponentially decays [angularVelocityDegPerSec].
     * Returns `(nextRotationDeg, nextAngularVelocityDegPerSec)`.
     */
    fun stepSpin(
        rotationDeg: Float,
        angularVelocityDegPerSec: Float,
        dtSeconds: Float,
        friction: Float = SPIN_FRICTION,
    ): Pair<Float, Float> {
        val dt = dtSeconds.coerceIn(0f, 0.05f)
        val decayed = if (angularVelocityDegPerSec.isFinite()) {
            angularVelocityDegPerSec * exp(-friction * dt)
        } else {
            0f
        }
        val nextAngular = if (abs(decayed) < 12f) 0f else decayed
        val nextRot = (if (rotationDeg.isFinite()) rotationDeg else 0f) + nextAngular * dt
        return nextRot to nextAngular
    }

    /**
     * Advances a 2D fling glide by [dtSeconds] with frame-rate-independent exponential air friction
     * and elastic bounces off all 4 walls `[minX..maxX] x [minY..maxY]`.
     */
    fun stepFling(
        x: Float,
        y: Float,
        vx: Float,
        vy: Float,
        minX: Float,
        maxX: Float,
        minY: Float,
        maxY: Float,
        dtSeconds: Float,
        friction: Float = FLING_FRICTION,
        restitution: Float = WALL_BOUNCE_RESTITUTION,
        settleSpeedPxPerSecond: Float = FLING_SETTLE_SPEED_PX_S,
    ): MascotFlingStep {
        val dt = dtSeconds.coerceIn(0f, 0.05f)
        val decay = exp(-friction * dt)
        var nextVx = if (vx.isFinite()) vx * decay else 0f
        var nextVy = if (vy.isFinite()) vy * decay else 0f
        var nextX = (if (x.isFinite()) x else minX) + nextVx * dt
        var nextY = (if (y.isFinite()) y else minY) + nextVy * dt

        var bouncedH = false
        var bouncedV = false
        var impact = 0f

        val loX = minOf(minX, maxX)
        val hiX = maxOf(minX, maxX)
        val loY = minOf(minY, maxY)
        val hiY = maxOf(minY, maxY)

        if (nextX < loX) {
            nextX = loX
            if (nextVx < 0f) {
                impact = maxOf(impact, abs(nextVx))
                nextVx = -nextVx * restitution
                bouncedH = true
            }
        } else if (nextX > hiX) {
            nextX = hiX
            if (nextVx > 0f) {
                impact = maxOf(impact, abs(nextVx))
                nextVx = -nextVx * restitution
                bouncedH = true
            }
        }

        if (nextY < loY) {
            nextY = loY
            if (nextVy < 0f) {
                impact = maxOf(impact, abs(nextVy))
                nextVy = -nextVy * restitution
                bouncedV = true
            }
        } else if (nextY > hiY) {
            nextY = hiY
            if (nextVy > 0f) {
                impact = maxOf(impact, abs(nextVy))
                nextVy = -nextVy * restitution
                bouncedV = true
            }
        }

        val speed = hypot(nextVx, nextVy)
        val settled = speed < settleSpeedPxPerSecond
        if (settled) {
            nextVx = 0f
            nextVy = 0f
        }
        return MascotFlingStep(
            x = nextX,
            y = nextY,
            vx = nextVx,
            vy = nextVy,
            bouncedHorizontal = bouncedH,
            bouncedVertical = bouncedV,
            impactSpeed = impact,
            settled = settled,
        )
    }

    /**
     * Deterministic pet/poke burst: [sparkles] sparkles fanned around the upper half (golden-angle
     * spacing so the burst looks organic yet is identical every time) plus [hearts] hearts rising
     * almost straight up.
     */
    fun burstParticles(sparkles: Int = 8, hearts: Int = 2): List<MascotParticle> {
        val out = ArrayList<MascotParticle>(sparkles.coerceAtLeast(0) + hearts.coerceAtLeast(0))
        val golden = (PI * (3.0 - sqrt(5.0))).toFloat()
        for (i in 0 until sparkles.coerceAtLeast(0)) {
            // Spread over a 220 degree arc centred on "up" (-90 deg in screen space).
            val t = ((i * golden) / (2f * PI.toFloat())) % 1f
            val angle = (-90f + (t - 0.5f) * 220f) * (PI.toFloat() / 180f)
            out += MascotParticle(
                kind = MascotParticle.Kind.SPARKLE,
                directionX = cos(angle),
                directionY = sin(angle),
                distance = 0.38f + 0.14f * ((i * 7) % 5) / 4f,
                size = 0.045f + 0.02f * ((i * 3) % 4) / 3f,
                delay = 0.08f * (i % 3),
            )
        }
        val heartCount = hearts.coerceAtLeast(0)
        for (i in 0 until heartCount) {
            val spread = if (heartCount == 1) 0f else (i.toFloat() / (heartCount - 1) - 0.5f) * 40f
            val angle = (-90f + spread) * (PI.toFloat() / 180f)
            out += MascotParticle(
                kind = MascotParticle.Kind.HEART,
                directionX = cos(angle),
                directionY = sin(angle),
                distance = 0.55f,
                size = 0.1f,
                delay = 0.1f * i,
            )
        }
        return out
    }

    /**
     * Local progress (0..1) of a particle with [delay] at overall burst [progress]; 0 before it
     * starts.
     */
    fun particleProgress(progress: Float, delay: Float): Float {
        val d = delay.coerceIn(0f, 0.95f)
        if (progress <= d) return 0f
        return ((progress - d) / (1f - d)).coerceIn(0f, 1f)
    }

    /**
     * Docked sprite top-left for [state], keeping the current [positionPx] on the free axis.
     * `FREE` (and any state when the bounds or sprite are degenerate) just clamps into [bounds].
     */
    fun dockedPosition(
        state: MascotDockState,
        positionPx: Offset,
        spriteWidthPx: Float,
        spriteHeightPx: Float,
        bounds: MascotBounds,
    ): Offset {
        val clamped = bounds.clamp(MascotPoint(positionPx.x, positionPx.y), spriteWidthPx, spriteHeightPx)
        if (!isUsable(spriteWidthPx, spriteHeightPx, bounds)) return Offset(clamped.x, clamped.y)
        val peek = spriteWidthPx * PEEK_HIDDEN_FRACTION
        return when (state) {
            MascotDockState.FREE -> Offset(clamped.x, clamped.y)
            MascotDockState.PEEK_LEFT -> Offset(bounds.left - peek, clamped.y)
            MascotDockState.PEEK_RIGHT -> Offset(bounds.right - spriteWidthPx + peek, clamped.y)
            MascotDockState.COMPOSER_PERCH -> Offset(
                clamped.x,
                (bounds.bottom - spriteHeightPx).coerceAtLeast(bounds.top),
            )
        }
    }

    /** Resting tilt in degrees for a dock [state]. */
    fun dockTilt(state: MascotDockState): Float = when (state) {
        MascotDockState.PEEK_LEFT -> PEEK_TILT_DEGREES
        MascotDockState.PEEK_RIGHT -> -PEEK_TILT_DEGREES
        MascotDockState.FREE, MascotDockState.COMPOSER_PERCH -> 0f
    }

    /**
     * Horizontal peek tuck offset in pixels for a normalized resting [posX] (`0f..1f`):
     * - Within the left edge strip (`posX <= peekStripFraction`) -> `-spriteSizePx * EDGE_PEEK_TUCK_FRACTION`
     * - Within the right edge strip (`posX >= 1f - peekStripFraction`) -> `+spriteSizePx * EDGE_PEEK_TUCK_FRACTION`
     * - Free-floating away from both edges -> `0f`
     */
    fun computeEdgePeekOffsetPx(
        posX: Float,
        spriteSizePx: Float,
        screenWidthPx: Float,
        peekStripFraction: Float = EDGE_PEEK_STRIP_FRACTION,
    ): Float {
        if (!posX.isFinite() || !spriteSizePx.isFinite() || !screenWidthPx.isFinite()) return 0f
        if (spriteSizePx <= 0f || screenWidthPx <= 0f) return 0f
        val strip = peekStripFraction.coerceIn(0f, 0.45f)
        val tuck = spriteSizePx * EDGE_PEEK_TUCK_FRACTION
        return when {
            posX <= strip -> -tuck
            posX >= 1f - strip -> tuck
            else -> 0f
        }
    }

    /**
     * Target window top-left X coordinate (px) when tucked into [edge], accounting for an optional
     * transparent [marginPx] around the sprite inside a padded overlay window.
     */
    fun computeEdgeTuckedX(
        edge: MascotDockState,
        spriteSizePx: Float,
        areaLeftPx: Float,
        areaRightPx: Float,
        marginPx: Float = 0f,
    ): Float {
        val tuck = spriteSizePx.coerceAtLeast(0f) * EDGE_PEEK_TUCK_FRACTION
        return when (edge) {
            MascotDockState.PEEK_LEFT -> areaLeftPx - marginPx - tuck
            MascotDockState.PEEK_RIGHT -> areaRightPx - spriteSizePx - marginPx + tuck
            MascotDockState.FREE, MascotDockState.COMPOSER_PERCH -> areaLeftPx
        }
    }

    /** Next autonomous in-app roam delay in milliseconds (`10_000L..24_000L`). */
    fun nextInAppRoamDelayMs(seed: Int): Long =
        10_000L + Math.floorMod(seed, 14_001).toLong()

    /**
     * Picks the next [InAppRoamAction] without repeating [last], weighted to favor
     * [InAppRoamAction.SUPERMAN_CRUISE] and [InAppRoamAction.PINBALL_ZOOMIES].
     */
    fun pickInAppRoamAction(last: InAppRoamAction?, seed: Int): InAppRoamAction {
        val weighted = listOf(
            InAppRoamAction.SUPERMAN_CRUISE,
            InAppRoamAction.SUPERMAN_CRUISE,
            InAppRoamAction.PINBALL_ZOOMIES,
            InAppRoamAction.PINBALL_ZOOMIES,
            InAppRoamAction.EDGE_SNEAK_PEEK,
            InAppRoamAction.SELF_YEET_FLIP,
            InAppRoamAction.PLAY_TRICK,
        )
        val candidates = if (last != null) weighted.filter { it != last } else weighted
        return candidates[Math.floorMod(seed, candidates.size)]
    }

    /**
     * Computes a smooth ease-in-out position with a gentle vertical sine wave for slow, free
     * Superman-style cruising from `(startX, startY)` to `(targetX, targetY)`.
     */
    fun computeSupermanCruisePoint(
        startX: Float,
        startY: Float,
        targetX: Float,
        targetY: Float,
        progress: Float,
        bobAmplitudePx: Float = 22f,
    ): Pair<Float, Float> {
        val p = progress.coerceIn(0f, 1f)
        val eased = p * p * (3f - 2f * p)
        val x = startX + (targetX - startX) * eased
        val waveEnvelope = sin(p * PI.toFloat())
        val bob = sin(p * 2f * PI.toFloat()) * bobAmplitudePx * waveEnvelope
        val y = startY + (targetY - startY) * eased - bob
        return x to y
    }

    /** `fly.png` faces right when unflipped, so mirror horizontally when flying left (`vx < 0f`). */
    fun shouldMirrorSupermanFlight(vx: Float): Boolean = vx < 0f

    /**
     * Rolls whether Gemini Chan playfully resists being dragged (~25% base chance, ~55% if she
     * recently suffered hard wall slams).
     */
    fun shouldResistDrag(recentSlams: Int, seed: Int): Boolean {
        val roll = Math.floorMod(seed, 100)
        val threshold = if (recentSlams > 0) 55 else 25
        return roll < threshold
    }

    /**
     * Playful rapid sinusoidal struggle wiggle offset `(dx, dy)` in pixels while fighting the
     * user's hand during a drag.
     */
    fun computeHandFightJitterPx(elapsedMs: Long, amplitudePx: Float): Pair<Float, Float> {
        val amp = amplitudePx.coerceAtLeast(0f)
        val t = elapsedMs.coerceAtLeast(0L).toFloat()
        val dx = sin(t * 0.048f) * amp
        val dy = cos(t * 0.062f) * (amp * 0.65f)
        return dx to dy
    }

    internal fun isUsable(spriteWidthPx: Float, spriteHeightPx: Float, bounds: MascotBounds): Boolean =
        spriteWidthPx > 0f && spriteHeightPx > 0f &&
            bounds.width > 0f && bounds.height > 0f &&
            !spriteWidthPx.isNaN() && !spriteHeightPx.isNaN()
}

/**
 * Resolves where the mascot docks after a drag/fling settles at [positionPx] (sprite top-left).
 *
 * - Within [edgeThresholdPx] of the left safe edge -> [MascotDockState.PEEK_LEFT]: ~38% of the
 *   sprite hides past the edge (so >60% stays visible and tappable) with a `+10` degree inward tilt.
 * - Within [edgeThresholdPx] of the right safe edge -> [MascotDockState.PEEK_RIGHT] (mirrored,
 *   `-10` degrees). If both edges qualify (narrow bounds) the closer edge wins; ties go left.
 * - Else, when [composerInsetPx] > 0 and within [bottomThresholdPx] of the bottom safe bound ->
 *   [MascotDockState.COMPOSER_PERCH]: flush on top of the composer bar, no tilt.
 * - Else -> [MascotDockState.FREE] at the clamped position.
 *
 * Degenerate input (empty bounds, zero/NaN sprite size) always resolves to `FREE`.
 */
fun resolveMascotDock(
    positionPx: Offset,
    spriteWidthPx: Float,
    spriteHeightPx: Float,
    safeBounds: MascotBounds,
    composerInsetPx: Float,
    edgeThresholdPx: Float,
    bottomThresholdPx: Float,
): MascotDockResult {
    val clamped = safeBounds.clamp(MascotPoint(positionPx.x, positionPx.y), spriteWidthPx, spriteHeightPx)
    val free = MascotDockResult(MascotDockState.FREE, Offset(clamped.x, clamped.y), 0f)
    if (!MascotPhysics.isUsable(spriteWidthPx, spriteHeightPx, safeBounds)) return free
    if (positionPx.x.isNaN() || positionPx.y.isNaN()) return free

    val edge = edgeThresholdPx.coerceAtLeast(0f)
    val leftGap = clamped.x - safeBounds.left
    val rightGap = safeBounds.right - (clamped.x + spriteWidthPx)
    val nearLeft = leftGap <= edge
    val nearRight = rightGap <= edge
    val state = when {
        nearLeft && nearRight -> if (abs(leftGap) <= abs(rightGap)) MascotDockState.PEEK_LEFT else MascotDockState.PEEK_RIGHT
        nearLeft -> MascotDockState.PEEK_LEFT
        nearRight -> MascotDockState.PEEK_RIGHT
        composerInsetPx > 0f &&
            safeBounds.bottom - (clamped.y + spriteHeightPx) <= bottomThresholdPx.coerceAtLeast(0f) ->
            MascotDockState.COMPOSER_PERCH
        else -> MascotDockState.FREE
    }
    if (state == MascotDockState.FREE) return free
    return MascotDockResult(
        state = state,
        positionPx = MascotPhysics.dockedPosition(state, positionPx, spriteWidthPx, spriteHeightPx, safeBounds),
        tiltDegrees = MascotPhysics.dockTilt(state),
    )
}

/**
 * Screen-space EMA velocity tracker using `(rawX, rawY, timeMs)`.
 *
 * Unlike Android's window-local `VelocityTracker` (which reads zero velocity when a floating
 * `WindowManager` window moves underneath the finger), this tracker computes true screen-space
 * release speed in pixels/second.
 */
class RawVelocityTracker(private val alpha: Float = 0.45f) {
    private var hasLast = false
    private var lastX = 0f
    private var lastY = 0f
    private var lastTimeMs = 0L

    var vx: Float = 0f
        private set
    var vy: Float = 0f
        private set

    fun reset() {
        hasLast = false
        lastX = 0f
        lastY = 0f
        lastTimeMs = 0L
        vx = 0f
        vy = 0f
    }

    fun addSample(rawX: Float, rawY: Float, timeMs: Long) {
        if (!rawX.isFinite() || !rawY.isFinite()) return
        if (!hasLast) {
            hasLast = true
            lastX = rawX
            lastY = rawY
            lastTimeMs = timeMs
            vx = 0f
            vy = 0f
            return
        }
        val dtMs = timeMs - lastTimeMs
        if (dtMs <= 0L) return
        if (dtMs > 180L) {
            // Finger paused too long before release: decay stale velocity cleanly.
            vx = 0f
            vy = 0f
        } else {
            val instVx = (rawX - lastX) * 1000f / dtMs.toFloat()
            val instVy = (rawY - lastY) * 1000f / dtMs.toFloat()
            val a = alpha.coerceIn(0.05f, 1f)
            vx += (instVx - vx) * a
            vy += (instVy - vy) * a
        }
        lastX = rawX
        lastY = rawY
        lastTimeMs = timeMs
    }
}

/**
 * Detects rapid horizontal shake reversals while dragging (e.g. `>= 4` reversals within `850ms`)
 * to trigger Gemini Chan's pouty/angry reaction.
 */
class DragShakeDetector(
    private val minReversalDeltaPx: Float = 24f,
    private val windowMs: Long = 850L,
    private val requiredReversals: Int = 4,
) {
    private var hasLast = false
    private var anchorX = 0f
    private var lastDirection = 0
    private val reversalTimes = ArrayDeque<Long>()

    fun reset() {
        hasLast = false
        anchorX = 0f
        lastDirection = 0
        reversalTimes.clear()
    }

    /** Records a horizontal drag position at [timeMs]; returns `true` when a shake burst triggers. */
    fun onMove(x: Float, timeMs: Long): Boolean {
        if (!x.isFinite()) return false
        if (!hasLast) {
            hasLast = true
            anchorX = x
            lastDirection = 0
            return false
        }
        val dx = x - anchorX
        if (abs(dx) < minReversalDeltaPx) return false
        val dir = if (dx > 0f) 1 else -1
        anchorX = x
        if (lastDirection != 0 && dir != lastDirection) {
            reversalTimes.addLast(timeMs)
            while (reversalTimes.isNotEmpty() && timeMs - reversalTimes.first() > windowMs) {
                reversalTimes.removeFirst()
            }
            lastDirection = dir
            if (reversalTimes.size >= requiredReversals) {
                reversalTimes.clear()
                return true
            }
        } else {
            lastDirection = dir
        }
        return false
    }
}

/**
 * Tracks repeated hard wall slams within a rolling window (e.g. `3` slams within `5000ms`) so
 * repeated bonks escalate from `dizzy` to pouty `angry`.
 */
class HardSlamTracker(
    private val windowMs: Long = 5_000L,
    private val thresholdCount: Int = 3,
) {
    private val timestamps = ArrayDeque<Long>()

    fun reset() {
        timestamps.clear()
    }

    /** Records one hard slam at [timeMs]; returns `true` when the escalation threshold is reached. */
    fun recordSlam(timeMs: Long): Boolean {
        timestamps.addLast(timeMs)
        while (timestamps.isNotEmpty() && timeMs - timestamps.first() > windowMs) {
            timestamps.removeFirst()
        }
        if (timestamps.size >= thresholdCount) {
            timestamps.clear()
            return true
        }
        return false
    }
}
