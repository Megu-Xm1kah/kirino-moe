package ai.antigem.companion.mascot

import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Visual effect categories rendered by [MascotParticleSystem]. */
enum class MascotParticleKind {
    IMPACT_RING,
    STAR_SPARK,
    HEART,
    MUSIC_NOTE,
    STEAM_PUFF,
    DUST_PUFF,
    DIZZY_STAR,
}

/**
 * Lightweight, bounded-pool particle VFX engine (max [MAX_PARTICLES] slots, zero per-frame
 * allocations) that renders pixel-art-friendly impacts, speed trails, dizzy halos, angry puffs,
 * pet hearts/notes, and landing dust on both Android [Canvas] and Compose [DrawScope].
 */
class MascotParticleSystem {

    private class Slot {
        var active: Boolean = false
        var kind: MascotParticleKind = MascotParticleKind.STAR_SPARK
        var x: Float = 0f
        var y: Float = 0f
        var vx: Float = 0f
        var vy: Float = 0f
        var age: Float = 0f
        var lifetime: Float = 0.5f
        var size: Float = 8f
        var colorArgb: Int = COLOR_GOLD
        var orbitCenterX: Float = 0f
        var orbitCenterY: Float = 0f
        var orbitRadiusX: Float = 0f
        var orbitRadiusY: Float = 0f
        var orbitAngle: Float = 0f
        var orbitSpeed: Float = 0f
    }

    private val pool = Array(MAX_PARTICLES) { Slot() }
    private var cursor = 0
    private var seedCounter = 1

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val androidPath = android.graphics.Path()

    val activeCount: Int
        get() {
            var count = 0
            for (slot in pool) if (slot.active) count++
            return count
        }

    fun clear() {
        for (slot in pool) slot.active = false
    }

    /** Advances all active particles by [dtSeconds]. Returns `true` if any particle remains active. */
    fun step(dtSeconds: Float): Boolean {
        val dt = dtSeconds.coerceIn(0f, 0.05f)
        var anyActive = false
        for (slot in pool) {
            if (!slot.active) continue
            slot.age += dt
            if (slot.age >= slot.lifetime) {
                slot.active = false
                continue
            }
            anyActive = true
            when (slot.kind) {
                MascotParticleKind.DIZZY_STAR -> {
                    slot.orbitAngle += slot.orbitSpeed * dt
                    slot.x = slot.orbitCenterX + cos(slot.orbitAngle) * slot.orbitRadiusX
                    slot.y = slot.orbitCenterY + sin(slot.orbitAngle) * slot.orbitRadiusY
                }
                MascotParticleKind.IMPACT_RING -> Unit
                MascotParticleKind.STAR_SPARK -> {
                    slot.vx *= (1f - 2.6f * dt).coerceAtLeast(0f)
                    slot.vy *= (1f - 2.6f * dt).coerceAtLeast(0f)
                    slot.x += slot.vx * dt
                    slot.y += slot.vy * dt
                }
                MascotParticleKind.DUST_PUFF -> {
                    slot.vx *= (1f - 3.2f * dt).coerceAtLeast(0f)
                    slot.vy -= 20f * dt
                    slot.x += slot.vx * dt
                    slot.y += slot.vy * dt
                }
                MascotParticleKind.STEAM_PUFF,
                MascotParticleKind.HEART,
                MascotParticleKind.MUSIC_NOTE -> {
                    slot.x += slot.vx * dt
                    slot.y += slot.vy * dt
                }
            }
        }
        return anyActive
    }

    fun emitBounceImpact(cx: Float, cy: Float, impactStrength: Float = 1f) {
        val strength = impactStrength.coerceIn(0.4f, 2f)
        spawn(
            kind = MascotParticleKind.IMPACT_RING,
            x = cx,
            y = cy,
            vx = 0f,
            vy = 0f,
            lifetime = 0.32f,
            size = 24f * strength,
            colorArgb = COLOR_LAVENDER,
        )
        val sparkCount = if (strength >= 1.2f) 7 else 5
        for (i in 0 until sparkCount) {
            val angle = (2.0 * PI * i / sparkCount + nextJitter() * 0.25).toFloat()
            val speed = (95f + 55f * (i % 3)) * strength
            spawn(
                kind = MascotParticleKind.STAR_SPARK,
                x = cx,
                y = cy,
                vx = cos(angle) * speed,
                vy = sin(angle) * speed,
                lifetime = 0.36f + 0.05f * (i % 3),
                size = 6.5f + 1.5f * (i % 2),
                colorArgb = if (i % 2 == 0) COLOR_GOLD else COLOR_SKY,
            )
        }
    }

    fun emitSpeedTrail(cx: Float, cy: Float) {
        val jitterX = nextJitter() * 10f
        val jitterY = nextJitter() * 10f
        spawn(
            kind = MascotParticleKind.STAR_SPARK,
            x = cx + jitterX,
            y = cy + jitterY,
            vx = nextJitter() * 25f,
            vy = nextJitter() * 25f,
            lifetime = 0.26f,
            size = 5.5f,
            colorArgb = if (seedCounter % 2 == 0) COLOR_GOLD else COLOR_LAVENDER,
        )
    }

    fun emitPetBurst(cx: Float, cy: Float) {
        for (i in 0 until 3) {
            val spread = (i - 1) * 28f
            spawn(
                kind = MascotParticleKind.HEART,
                x = cx + (i - 1) * 14f,
                y = cy - 10f,
                vx = spread,
                vy = -68f - i * 10f,
                lifetime = 0.65f,
                size = 8.5f,
                colorArgb = COLOR_ROSE,
            )
        }
        for (i in 0 until 2) {
            spawn(
                kind = MascotParticleKind.MUSIC_NOTE,
                x = cx + if (i == 0) -20f else 20f,
                y = cy - 6f,
                vx = if (i == 0) -18f else 18f,
                vy = -58f,
                lifetime = 0.72f,
                size = 7.5f,
                colorArgb = COLOR_GOLD,
            )
        }
    }

    fun emitAngryPuff(cx: Float, cy: Float) {
        for (i in 0 until 4) {
            val dir = if (i % 2 == 0) -1f else 1f
            spawn(
                kind = MascotParticleKind.STEAM_PUFF,
                x = cx + dir * (16f + (i / 2) * 8f),
                y = cy - 14f,
                vx = dir * (22f + i * 6f),
                vy = -44f - (i % 2) * 14f,
                lifetime = 0.58f,
                size = 9f + (i % 2) * 2f,
                colorArgb = if (i % 2 == 0) COLOR_STEAM else COLOR_CORAL,
            )
        }
    }

    fun emitDizzyStars(cx: Float, cy: Float) {
        val count = 3
        for (i in 0 until count) {
            val slot = acquireSlot()
            slot.active = true
            slot.kind = MascotParticleKind.DIZZY_STAR
            slot.age = 0f
            slot.lifetime = 1.65f
            slot.size = 7.5f
            slot.colorArgb = if (i == 0) COLOR_GOLD else COLOR_SKY
            slot.orbitCenterX = cx
            slot.orbitCenterY = cy
            slot.orbitRadiusX = 26f
            slot.orbitRadiusY = 9f
            slot.orbitAngle = (2.0 * PI * i / count).toFloat()
            slot.orbitSpeed = 5.4f
            slot.x = cx + cos(slot.orbitAngle) * slot.orbitRadiusX
            slot.y = cy + sin(slot.orbitAngle) * slot.orbitRadiusY
        }
    }

    fun emitLandDust(cx: Float, bottomY: Float) {
        for (i in 0 until 4) {
            val dir = if (i < 2) -1f else 1f
            val speed = 34f + (i % 2) * 26f
            spawn(
                kind = MascotParticleKind.DUST_PUFF,
                x = cx + dir * (8f + (i % 2) * 6f),
                y = bottomY - 4f,
                vx = dir * speed,
                vy = -12f,
                lifetime = 0.38f,
                size = 6.5f + (i % 2) * 2f,
                colorArgb = COLOR_DUST,
            )
        }
    }

    fun drawOnAndroidCanvas(canvas: Canvas) {
        for (slot in pool) {
            if (!slot.active) continue
            val t = (slot.age / slot.lifetime).coerceIn(0f, 1f)
            val alpha = ((1f - t) * 255f).toInt().coerceIn(0, 255)
            if (alpha <= 0) continue

            when (slot.kind) {
                MascotParticleKind.IMPACT_RING -> {
                    strokePaint.color = withAlpha(slot.colorArgb, alpha)
                    strokePaint.strokeWidth = (3f * (1f - t * 0.6f)).coerceAtLeast(1f)
                    val radius = slot.size * (0.35f + 0.9f * t)
                    canvas.drawCircle(slot.x, slot.y, radius, strokePaint)
                }
                MascotParticleKind.STAR_SPARK,
                MascotParticleKind.DIZZY_STAR -> {
                    val starAlpha = if (slot.kind == MascotParticleKind.DIZZY_STAR && t < 0.8f) 240 else alpha
                    fillPaint.color = withAlpha(slot.colorArgb, starAlpha)
                    val r = slot.size * if (slot.kind == MascotParticleKind.DIZZY_STAR) 1f else (1f - 0.45f * t)
                    drawStarAndroid(canvas, slot.x, slot.y, r)
                }
                MascotParticleKind.HEART -> {
                    fillPaint.color = withAlpha(slot.colorArgb, alpha)
                    drawHeartAndroid(canvas, slot.x, slot.y, slot.size * (0.85f + 0.25f * t))
                }
                MascotParticleKind.MUSIC_NOTE -> {
                    fillPaint.color = withAlpha(slot.colorArgb, alpha)
                    strokePaint.color = withAlpha(slot.colorArgb, alpha)
                    strokePaint.strokeWidth = 2f
                    val r = slot.size * 0.42f
                    canvas.drawCircle(slot.x, slot.y, r, fillPaint)
                    canvas.drawLine(slot.x + r * 0.8f, slot.y, slot.x + r * 0.8f, slot.y - slot.size * 1.4f, strokePaint)
                    canvas.drawLine(slot.x + r * 0.8f, slot.y - slot.size * 1.4f, slot.x + r * 2.1f, slot.y - slot.size * 1.1f, strokePaint)
                }
                MascotParticleKind.STEAM_PUFF,
                MascotParticleKind.DUST_PUFF -> {
                    fillPaint.color = withAlpha(slot.colorArgb, (alpha * 0.82f).toInt())
                    val r = slot.size * (0.65f + 0.65f * t)
                    canvas.drawCircle(slot.x, slot.y, r, fillPaint)
                }
            }
        }
    }

    fun drawOnCompose(scope: DrawScope) {
        for (slot in pool) {
            if (!slot.active) continue
            val t = (slot.age / slot.lifetime).coerceIn(0f, 1f)
            val alpha = (1f - t).coerceIn(0f, 1f)
            if (alpha <= 0.01f) continue
            val baseColor = Color(slot.colorArgb)

            when (slot.kind) {
                MascotParticleKind.IMPACT_RING -> {
                    scope.drawCircle(
                        color = baseColor.copy(alpha = alpha),
                        radius = slot.size * (0.35f + 0.9f * t),
                        center = Offset(slot.x, slot.y),
                        style = Stroke(width = (3f * (1f - t * 0.6f)).coerceAtLeast(1f)),
                    )
                }
                MascotParticleKind.STAR_SPARK,
                MascotParticleKind.DIZZY_STAR -> {
                    val starAlpha = if (slot.kind == MascotParticleKind.DIZZY_STAR && t < 0.8f) 0.95f else alpha
                    val r = slot.size * if (slot.kind == MascotParticleKind.DIZZY_STAR) 1f else (1f - 0.45f * t)
                    val path = Path().apply {
                        moveTo(slot.x, slot.y - r)
                        lineTo(slot.x + r * 0.35f, slot.y - r * 0.35f)
                        lineTo(slot.x + r, slot.y)
                        lineTo(slot.x + r * 0.35f, slot.y + r * 0.35f)
                        lineTo(slot.x, slot.y + r)
                        lineTo(slot.x - r * 0.35f, slot.y + r * 0.35f)
                        lineTo(slot.x - r, slot.y)
                        lineTo(slot.x - r * 0.35f, slot.y - r * 0.35f)
                        close()
                    }
                    scope.drawPath(path, color = baseColor.copy(alpha = starAlpha))
                }
                MascotParticleKind.HEART -> {
                    val s = slot.size * (0.85f + 0.25f * t)
                    val path = Path().apply {
                        moveTo(slot.x, slot.y + s * 0.7f)
                        cubicTo(slot.x - s * 1.1f, slot.y + s * 0.1f, slot.x - s * 0.9f, slot.y - s * 0.8f, slot.x, slot.y - s * 0.25f)
                        cubicTo(slot.x + s * 0.9f, slot.y - s * 0.8f, slot.x + s * 1.1f, slot.y + s * 0.1f, slot.x, slot.y + s * 0.7f)
                        close()
                    }
                    scope.drawPath(path, color = baseColor.copy(alpha = alpha))
                }
                MascotParticleKind.MUSIC_NOTE -> {
                    val c = baseColor.copy(alpha = alpha)
                    val r = slot.size * 0.42f
                    scope.drawCircle(color = c, radius = r, center = Offset(slot.x, slot.y))
                    scope.drawLine(
                        color = c,
                        start = Offset(slot.x + r * 0.8f, slot.y),
                        end = Offset(slot.x + r * 0.8f, slot.y - slot.size * 1.4f),
                        strokeWidth = 2f,
                    )
                    scope.drawLine(
                        color = c,
                        start = Offset(slot.x + r * 0.8f, slot.y - slot.size * 1.4f),
                        end = Offset(slot.x + r * 2.1f, slot.y - slot.size * 1.1f),
                        strokeWidth = 2f,
                    )
                }
                MascotParticleKind.STEAM_PUFF,
                MascotParticleKind.DUST_PUFF -> {
                    scope.drawCircle(
                        color = baseColor.copy(alpha = alpha * 0.82f),
                        radius = slot.size * (0.65f + 0.65f * t),
                        center = Offset(slot.x, slot.y),
                    )
                }
            }
        }
    }

    private fun drawStarAndroid(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        androidPath.reset()
        androidPath.moveTo(cx, cy - r)
        androidPath.lineTo(cx + r * 0.35f, cy - r * 0.35f)
        androidPath.lineTo(cx + r, cy)
        androidPath.lineTo(cx + r * 0.35f, cy + r * 0.35f)
        androidPath.lineTo(cx, cy + r)
        androidPath.lineTo(cx - r * 0.35f, cy + r * 0.35f)
        androidPath.lineTo(cx - r, cy)
        androidPath.lineTo(cx - r * 0.35f, cy - r * 0.35f)
        androidPath.close()
        canvas.drawPath(androidPath, fillPaint)
    }

    private fun drawHeartAndroid(canvas: Canvas, cx: Float, cy: Float, s: Float) {
        androidPath.reset()
        androidPath.moveTo(cx, cy + s * 0.7f)
        androidPath.cubicTo(cx - s * 1.1f, cy + s * 0.1f, cx - s * 0.9f, cy - s * 0.8f, cx, cy - s * 0.25f)
        androidPath.cubicTo(cx + s * 0.9f, cy - s * 0.8f, cx + s * 1.1f, cy + s * 0.1f, cx, cy + s * 0.7f)
        androidPath.close()
        canvas.drawPath(androidPath, fillPaint)
    }

    private fun spawn(
        kind: MascotParticleKind,
        x: Float,
        y: Float,
        vx: Float,
        vy: Float,
        lifetime: Float,
        size: Float,
        colorArgb: Int,
    ) {
        val slot = acquireSlot()
        slot.active = true
        slot.kind = kind
        slot.x = x
        slot.y = y
        slot.vx = vx
        slot.vy = vy
        slot.age = 0f
        slot.lifetime = lifetime.coerceAtLeast(0.05f)
        slot.size = size
        slot.colorArgb = colorArgb
    }

    private fun acquireSlot(): Slot {
        for (i in pool.indices) {
            val idx = (cursor + i) % pool.size
            if (!pool[idx].active) {
                cursor = (idx + 1) % pool.size
                return pool[idx]
            }
        }
        val reused = pool[cursor]
        cursor = (cursor + 1) % pool.size
        return reused
    }

    private fun nextJitter(): Float {
        seedCounter = (seedCounter * 1_664_525 + 1_013_904_223)
        return ((seedCounter and 0xFFFF) / 32767.5f) - 1f
    }

    private fun withAlpha(argb: Int, alpha: Int): Int =
        (argb and 0x00FFFFFF) or ((alpha.coerceIn(0, 255)) shl 24)

    companion object {
        const val MAX_PARTICLES: Int = 48

        private const val COLOR_GOLD = 0xFFFFD54F.toInt()
        private const val COLOR_LAVENDER = 0xFFC7B3FF.toInt()
        private const val COLOR_SKY = 0xFF7DD3FC.toInt()
        private const val COLOR_ROSE = 0xFFFF6B9D.toInt()
        private const val COLOR_CORAL = 0xFFFF8A80.toInt()
        private const val COLOR_STEAM = 0xFFF8FAFC.toInt()
        private const val COLOR_DUST = 0xFFE2E8F0.toInt()
    }
}
