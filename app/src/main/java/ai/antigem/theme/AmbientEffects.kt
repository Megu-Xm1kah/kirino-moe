package ai.antigem.theme

import android.content.ContentResolver
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sqrt
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.drawscope.clipRect
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** One procedural ambient particle in normalized surface coordinates (0..1 on both axes). */
internal data class AmbientMote(
    val x: Float,
    val y: Float,
    val size: Float,
    val phase: Float,
    val cycle: Int,
    val drift: Float
)

data class AmbientParams(
    val effect: String,
    val intensity: Float,
    val density: Float,
    val speed: Float,
    val size: Float,
    val colorMode: String,
    val drift: Float = 0f,
    val alpha: Float = 1f,
    val layers: List<ParticleLayer>? = null
)

internal class AmbientScene(val effect: String, val motes: List<AmbientMote>)
internal val LocalWorkspacePaused = androidx.compose.runtime.compositionLocalOf { false }

// A window owns its clocks. Only mounted, animating surfaces hold a lease.
// Register after composition so a discarded composition cannot leak a running job.
internal class AmbientClocks(private val scope: CoroutineScope) {
    private class Clock(val phase: State<Float>, val job: Job, var users: Int = 1)
    private val clocks = mutableMapOf<Int, Clock>()

    private fun acquire(period: Int): State<Float> {
        clocks[period]?.let { it.users++; return it.phase }
        val phase = Animatable(0f)
        val job = scope.launch {
            phase.animateTo(1f, infiniteRepeatable(
                animation = tween(durationMillis = period, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ))
        }
        val clock = Clock(phase.asState(), job)
        clocks[period] = clock
        return clock.phase
    }

    @Composable
    fun phase(period: Int): State<Float>? {
        var state by remember(this, period) { mutableStateOf<State<Float>?>(null) }
        DisposableEffect(this, period) {
            state = acquire(period)
            onDispose {
                val clock = clocks.getValue(period)
                clock.users--
                if (clock.users == 0) {
                    clocks.remove(period)
                    clock.job.cancel()
                }
            }
        }
        return state
    }
}

internal val LocalAmbientClocks = androidx.compose.runtime.staticCompositionLocalOf<AmbientClocks?> { null }

@Composable
internal fun rememberAmbientClocks(): AmbientClocks {
    val scope = rememberCoroutineScope()
    return remember(scope) { AmbientClocks(scope) }
}

object AmbientEffects {
    const val NONE = "none"
    const val STARS = "stars"
    const val DUST = "dust"
    const val SPARKLES = "sparkles"
    const val AURORA = "aurora"
    const val FIREFLIES = "fireflies"
    const val RAIN = "rain"
    const val GRID = "grid"

    private val names = SurfaceStyle.AMBIENTS.toSet() - SurfaceStyle.AMBIENT_NONE

    /** The normalized effect name, or null when nothing should be drawn. */
    fun normalize(value: String?): String? {
        val v = value?.trim()?.lowercase().orEmpty()
        if (v.isEmpty() || v == NONE) return null
        return v.takeIf { it in names }
    }

    /** The ambient effect of [surface] on [theme], or null for inherit / none / disabled / unknown. */
    fun effectOf(theme: AppTheme, surface: SurfaceKind): String? =
        paramsOf(theme, surface)?.effect

    fun paramsOf(theme: AppTheme, surface: SurfaceKind): AmbientParams? {
        val style = SurfaceWallpaper.styleOf(theme, surface)?.bounded() ?: return null
        if (style.ambientEnabled == false) return null
        return AmbientParams(
            normalize(style.ambient) ?: return null,
            style.ambientIntensity ?: 1f,
            style.ambientDensity ?: 1f,
            style.ambientSpeed ?: 1f,
            style.ambientSize ?: 1f,
            style.ambientColorMode ?: "theme",
            style.ambientDrift ?: 0f,
            style.ambientAlpha ?: 1f, style.layers
        )
    }

    /** Whether [surface] asks for an ambient effect right now. */
    @Composable
    fun hasAmbient(surface: SurfaceKind): Boolean = effectOf(LocalWindowTheme.current, surface) != null

    // Share immutable layouts across preview tiles. Bound retention while scrubbing density.
    private val scenes = LinkedHashMap<Pair<String, Int>, AmbientScene>(24, .75f, true)

    /** The fixed particle layout for [effect] (the same every time for a given effect). */
    internal fun sceneFor(effect: String, density: Float = 1f): AmbientScene {
        val seed = when (effect) {
            STARS -> 7919
            DUST -> 104729
            SPARKLES -> 1299709
            else -> 15485863
        }
        val baseCount = when (effect) {
            STARS -> 34
            DUST -> 26
            SPARKLES -> 18
            FIREFLIES -> 15
            RAIN -> 48
            "snow" -> 42
            "petals" -> 21
            "bokeh" -> 12
            "comets" -> 10
            "ripples", "orbits", "sonar" -> 8
            "matrix", "bubbles", "diamonds" -> 16
            "constellations", "embers", "confetti" -> 28
            "waves" -> 5
            "procedural" -> 120
            else -> 0
        }
        val count = if (baseCount == 0) 0 else (baseCount * density).roundToInt().coerceIn(4, 120)
        val cacheKey = effect to count
        synchronized(scenes) { scenes[cacheKey] }?.let { return it }
        val rnd = Random(seed)
        val motes = List(count) { index ->
            AmbientMote(
                x = rnd.nextFloat(),
                y = rnd.nextFloat(),
                size = rnd.nextFloat(),
                phase = rnd.nextFloat(),
                cycle = 1 + (index % 2),
                drift = 0.02f + rnd.nextFloat() * 0.04f
            )
        }
        return AmbientScene(effect, motes).also { result ->
            synchronized(scenes) {
                scenes[cacheKey] = result
                if (scenes.size > 24) scenes.remove(scenes.keys.first())
            }
        }
    }
}

/**
 * Draws [surface]'s ambient effect from [SurfaceStyle.ambient] behind the content of this element, over its solid
 * background or wallpaper. Nothing (and no animation clock) is added when the effect is null, [AmbientEffects.NONE]
 * or the platform asks for reduced motion; the clock also pauses while the app is not at least STARTED or when the
 * user-local "Pause ambient animations" switch is on. Pausing keeps the static scene and the theme's ambient choice.
 *
 * Only the draw phase reads the animated phase, so frames do not recompose the content.
 */
@Composable
fun Modifier.surfaceAmbient(
    surface: SurfaceKind,
    base: Color = LocalWindowColors.current.background
): Modifier {
    val theme = LocalWindowTheme.current
    return ambientPreview(AmbientEffects.paramsOf(theme, surface) ?: return this, base)
}

@Composable
internal fun Modifier.ambientPreview(
    params: AmbientParams,
    base: Color,
    primary: Color = LocalWindowColors.current.primary,
    secondary: Color = LocalWindowColors.current.secondary,
    tertiary: Color = LocalWindowColors.current.tertiary
): Modifier {
    val inspection = LocalInspectionMode.current
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val reducedMotion = rememberReducedMotion()
    val pauseAmbientAnimations = rememberAmbientAnimationsPaused() || LocalWorkspacePaused.current ||
        ai.antigem.ui.drawer.overlayPaused()
    val animate = shouldAnimateAmbient(
        inspection = inspection,
        platformReducedMotion = reducedMotion,
        pauseAmbientAnimations = pauseAmbientAnimations,
        lifecycleStarted = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    )
    val clocks = LocalAmbientClocks.current
    val period = (24000f / params.speed).roundToInt().coerceIn(4000, 96000)
    val phaseState: State<Float>? = if (animate && clocks != null) {
        clocks.phase(period)
    } else if (animate) key(params.speed) {
        val transition = rememberInfiniteTransition(label = "ambient_preview")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = period, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "ambient_phase_preview"
        )
    } else null
    val scene = remember(params.effect, params.density) { AmbientEffects.sceneFor(params.effect, params.density) }
    return this.drawBehind {
        // Read inside drawBehind: each frame invalidates only this draw node, never its content.
        val phase = phaseState?.value ?: 0f
        drawAmbientScene(scene, params, phase, base, primary, secondary, tertiary)
    }
}

internal fun DrawScope.drawAmbientStatic(
    params: AmbientParams,
    base: Color,
    primary: Color,
    secondary: Color,
    tertiary: Color
) = drawAmbientScene(
    AmbientEffects.sceneFor(params.effect, params.density), params, 0f, base, primary, secondary, tertiary
)

private const val TAU = 6.2831855f

private fun DrawScope.drawAmbientScene(
    scene: AmbientScene, params: AmbientParams, phase: Float,
    base: Color, primary: Color, secondary: Color, tertiary: Color
) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    val dark = base.luminance() < 0.5f
    val tint = if (dark) Color(0xFFFFF7E8) else Color(0xFF1F2937)
    val unit = 1.dp.toPx() * params.size
    fun paint(index: Int, alpha: Float, natural: Color = tint): Color {
        val color = when (params.colorMode) {
            "mono" -> if (dark) Color.White else Color.Black
            "duo" -> if (index % 2 == 0) primary else secondary
            "rainbow" -> Color.hsv((index * 137f) % 360f, 0.62f, if (dark) 1f else 0.7f)
            "accent" -> when (index % 3) {
                0 -> primary
                1 -> secondary
                else -> tertiary
            }
            else -> natural
        }
        return color.copy(alpha = (alpha * params.intensity).coerceIn(0f, 0.85f) * params.alpha)
    }
    fun glow(c: Offset, radius: Float, color: Color) {
        val brush = Brush.radialGradient(listOf(color, color.copy(alpha = 0f)), c, radius)
        drawCircle(brush, radius, c)
    }
    clipRect {
        when (scene.effect) {
            "procedural" -> {
                var cursor = 0
                for (layer in params.layers ?: ParticleLayer.defaults) {
                    val dx = layer.dx
                    val dy = layer.dy
                    val custom = layer.argb?.let { Color(it) }
                    val count = layer.particles(params.density)
                    repeat(count) { j ->
                        val mote = scene.motes[(cursor++ + layer.seed) % scene.motes.size]
                        val t = phase * layer.cycles + mote.phase + layer.seed * .00037f
                        val a = t * TAU
                        val pulse = .6f + .4f * sin(a)
                        var x = ((mote.x + layer.seed * .00137f) % 1f) * w + unit * 24f * params.drift * sin(a)
                        var y = ((mote.y + layer.seed * .00271f) % 1f) * h
                        when (layer.motion) {
                            "flow" -> {
                                val step = t - kotlin.math.floor(t)
                                x = ((x + step * dx * w) % w + w) % w
                                y = ((y + step * dy * h) % h + h) % h
                            }
                            "orbit" -> { x += unit * layer.length * kotlin.math.cos(a); y += unit * layer.length * sin(a) }
                            "float" -> y += unit * layer.length * sin(a)
                        }
                        val center = Offset(x, y)
                        val r = unit * layer.radius * (.55f + mote.size * .45f)
                        if (r <= 0f) return@repeat
                        val alpha = layer.alpha * when (layer.motion) {
                            "pulse" -> pulse
                            "flow" -> (1f - kotlin.math.cos(a)) * .5f
                            else -> 1f
                        }
                        val color = custom?.copy(alpha = (alpha * params.intensity * params.alpha).coerceIn(0f, 1f))
                            ?: paint(j, alpha, primary)
                        if (layer.glow > 0f) drawCircle(color.copy(alpha = color.alpha * layer.glow * .25f), r * 2.6f, center)
                        when (layer.shape) {
                            "ring" -> drawCircle(color, r, center, style = androidx.compose.ui.graphics.drawscope.Stroke(unit))
                            "streak" -> drawLine(color, center, center + Offset(dx, dy) * (unit * layer.length), r)
                            "diamond" -> {
                                val u = Offset(r, 0f)
                                val v = Offset(0f, r)
                                drawLine(color, center - u, center + v, unit)
                                drawLine(color, center + v, center + u, unit)
                                drawLine(color, center + u, center - v, unit)
                                drawLine(color, center - v, center - u, unit)
                            }
                            "cross" -> {
                                val u = Offset(r, 0f)
                                val v = Offset(-u.y, u.x)
                                drawLine(color, center - u, center + u, unit)
                                drawLine(color, center - v, center + v, unit)
                            }
                            else -> drawCircle(color, r, center)
                        }
                    }
                }
            }
            AmbientEffects.GRID -> {
                val gap = max(22.dp.toPx() / sqrt(params.density), sqrt(w * h / 1800f))
                for (row in 0..(h / gap).toInt()) {
                    val y = (h % gap) / 2 + row * gap
                    for (col in 0..(w / gap).toInt()) {
                        val x = (w % gap) / 2 + col * gap
                        val wave = 0.5f + 0.5f * sin(TAU * (x / w + y / h - phase * 3))
                        drawCircle(paint(row + col, 0.07f + 0.15f * wave * wave), unit * (0.65f + wave * 0.35f), Offset(x, y))
                    }
                }
            }
            AmbientEffects.AURORA -> {
                val count = (3 * params.density).roundToInt().coerceIn(1, 8)
                val palette = listOf(primary, secondary, tertiary)
                repeat(count) { i ->
                    val angle = TAU * (phase + i * 0.23f)
                    val c = Offset(w * ((i + 0.5f) / count + 0.1f * sin(angle)), h * (0.25f + 0.12f * sin(angle + 2f)))
                    val alpha = (0.065f + 0.02f * sin(angle)) * (if (dark) 1f else 0.65f)
                    glow(c, max(w, h) * 0.52f * params.size, paint(i, alpha, palette[i % 3]))
                }
            }
            else -> scene.motes.forEachIndexed { i, m ->
                val angle = TAU * (phase * m.cycle + m.phase)
                val pulse = 0.5f + 0.5f * sin(angle * 2)
                val c = Offset(m.x * w + params.drift * unit * 32f * sin(angle), m.y * h)
                val natural = if (m.size > 0.72f) primary else tint
                when (scene.effect) {
                    AmbientEffects.STARS -> {
                        val r = max(0.8f, m.size * min(w, h) * 0.0022f) * params.size
                        val alpha = 0.06f + 0.18f * pulse
                        if (m.size > 0.72f) glow(c, 5 * r, paint(i, alpha * 0.45f, primary))
                        drawCircle(paint(i, alpha), r, c)
                    }
                    AmbientEffects.DUST, AmbientEffects.FIREFLIES -> {
                        val pos = c + Offset(w * m.drift * sin(angle), h * m.drift * sin(angle + 1.3f))
                        if (scene.effect == AmbientEffects.DUST) {
                            drawCircle(paint(i, 0.05f + 0.09f * pulse, natural), unit * (0.4f + m.size), pos)
                        } else {
                            val warm = if (dark) Color(0xFFFFDA74) else Color(0xFFB66705)
                            val radius = unit * (1f + m.size + 0.5f * pulse)
                            glow(pos, radius * 6, paint(i, 0.08f + 0.18f * pulse, warm))
                            drawCircle(paint(i, 0.15f + 0.38f * pulse, warm), radius, pos)
                        }
                    }
                    AmbientEffects.SPARKLES -> {
                        val len = unit * (2f + 2f * pulse * m.size)
                        val alpha = 0.06f + 0.2f * pulse * pulse
                        val color = paint(i, alpha, natural)
                        glow(c, len * 2.2f, paint(i, alpha * 0.35f, natural))
                        drawLine(color, c - Offset(len, 0f), c + Offset(len, 0f), unit)
                        drawLine(color, c - Offset(0f, len), c + Offset(0f, len), unit)
                    }
                    "waves" -> {
                        val mid = h * (i + 1f) / (scene.motes.size + 1)
                        var prev = Offset(0f, mid + unit * 12f * sin(angle))
                        for (j in 1..48) {
                            val next = Offset(w * j / 48f, mid + unit * 12f *
                                sin(angle + TAU * j / 48f * (1.5f + params.drift)))
                            drawLine(paint(i, 0.16f, primary), prev, next, unit * 1.2f)
                            prev = next
                        }
                    }
                    "ripples", "sonar" -> {
                        val t = (m.phase + phase * m.cycle) % 1f
                        val r = unit * (2f + t * 42f)
                        val color = paint(i, (1f - t) * 0.32f, secondary)
                        drawCircle(color, r, c, style = androidx.compose.ui.graphics.drawscope.Stroke(unit))
                        if (scene.effect == "sonar") {
                            drawLine(color, c, c + Offset(sin(angle), sin(angle + TAU / 4f)) * r, unit)
                            drawCircle(color, unit * 2f, c)
                        }
                    }
                    "orbits" -> {
                        val r = unit * (10f + 30f * m.size)
                        drawCircle(paint(i, 0.09f), r, c, style = androidx.compose.ui.graphics.drawscope.Stroke(unit))
                        drawCircle(paint(i, 0.5f, primary), unit * 2f, c + Offset(sin(angle), sin(angle + TAU / 4f)) * r)
                        drawCircle(paint(i, 0.28f, secondary), unit * 3f, c)
                    }
                    "constellations" -> {
                        drawCircle(paint(i, 0.2f + pulse * 0.5f), unit * 1.6f, c)
                        if (i % 4 != 0) {
                            val prev = scene.motes[i - 1]
                            val x = prev.x * w + params.drift * unit * 32f * sin(TAU * (phase * prev.cycle + prev.phase))
                            drawLine(paint(i, 0.13f, primary), c, Offset(x, prev.y * h), unit * 0.6f)
                        }
                    }
                    "diamonds" -> {
                        val dx = Offset(unit * (2f + pulse * 4f), 0f)
                        val dy = Offset(0f, unit * 8f)
                        val color = paint(i, 0.12f + pulse * 0.25f, tertiary)
                        drawLine(color, c - dx, c - dy, unit)
                        drawLine(color, c - dy, c + dx, unit)
                        drawLine(color, c + dx, c + dy, unit)
                        drawLine(color, c + dy, c - dx, unit)
                    }
                    "matrix", "bubbles", "embers", "confetti",
                    "snow", "petals", "bokeh", "comets" -> {
                        val travel = (m.y + phase * m.cycle) % 1f
                        val rises = scene.effect == "bokeh" || scene.effect == "bubbles" || scene.effect == "embers"
                        val y = (if (rises) 1f - travel else travel) * h
                        val sway = sin(angle) * unit * 14f
                        val slope = params.drift + if (scene.effect == "comets") -0.8f else 0f
                        val x = ((m.x * w + slope * y + sway) % w + w) % w
                        val point = Offset(x, y)
                        val radius = unit * (1f + m.size * 2f)
                        val fade = sin(TAU * 0.5f * travel).coerceAtLeast(0f)
                        when (scene.effect) {
                            "bubbles" -> {
                                drawCircle(paint(i, fade * 0.25f, secondary), radius * 4f, point,
                                    style = androidx.compose.ui.graphics.drawscope.Stroke(unit))
                                drawCircle(paint(i, fade * 0.48f), unit, point - Offset(radius, radius * 2f))
                            }
                            "embers" -> {
                                drawCircle(paint(i, fade * 0.13f, Color(0xFFFF6010)), radius * 2f, point)
                                drawCircle(paint(i, fade * 0.7f, Color(0xFFFFB444)), radius * pulse, point)
                            }
                            "confetti" -> drawLine(paint(i, fade * 0.48f, if (i % 2 == 0) primary else tertiary),
                                point, point + Offset(sin(angle), sin(angle + TAU / 4f)) * unit * 6f, unit * 3f)
                            "matrix" -> for (j in 0..6) {
                                val bit = point - Offset(0f, j * unit * 8f)
                                val color = paint(i, fade * (7 - j) * 0.07f, Color(0xFF38D891))
                                if ((i + j) % 3 == 0) {
                                    drawCircle(color, unit * 2f, bit, style = androidx.compose.ui.graphics.drawscope.Stroke(unit))
                                } else drawLine(color, bit, bit + Offset(0f, unit * 4f), unit)
                            }
                            "snow" -> drawCircle(paint(i, fade * 0.55f), radius, point)
                            "petals" -> {
                                val tip = point + Offset(radius * sin(angle) * 2f, radius)
                                drawLine(paint(i, fade * 0.52f, secondary), point, tip, radius)
                                drawCircle(paint(i, fade * 0.4f, primary), radius * 0.65f, point)
                            }
                            "bokeh" -> {
                                drawCircle(paint(i, fade * 0.07f, primary), radius * 10f, point)
                                drawCircle(paint(i, fade * 0.09f, secondary), radius * 8f, point)
                            }
                            else -> {
                                val step = Offset(slope, 1f) * (unit * 6f)
                                for (j in 0..5) {
                                    drawLine(paint(i, fade * (6 - j) * 0.06f, primary),
                                        point - step * j.toFloat(), point - step * (j + 1f), unit)
                                }
                                drawCircle(paint(i, fade * 0.8f), radius, point)
                            }
                        }
                    }
                    AmbientEffects.RAIN -> {
                        val len = unit * (8f + 14f * m.size)
                        val y = ((m.y + phase * (6 + 3 * m.cycle)) % 1f) * (h + len) - len
                        val slope = 0.22f - params.drift
                        val x = ((m.x - y * slope / w) % 1f + 1f) % 1f * w
                        val delta = Offset(-len * slope, len)
                        val color = paint(i, 0.08f + 0.12f * m.size, natural)
                        val start = Offset(x, y)
                        drawLine(color, start, start + delta, unit * 0.65f)
                        if (x < -delta.x + unit) {
                            val wrapped = start + Offset(w, 0f)
                            drawLine(color, wrapped, wrapped + delta, unit * 0.65f)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    val resolver = remember(context) { context.contentResolver }
    var reduced by remember { mutableStateOf(readReducedMotion(resolver)) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduced = readReducedMotion(resolver)
            }
        }
        try {
            resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
        } catch (_: Throwable) {
        }
        onDispose {
            try {
                resolver.unregisterContentObserver(observer)
            } catch (_: Throwable) {
            }
        }
    }
    return reduced
}

private fun readReducedMotion(resolver: ContentResolver): Boolean =
    runCatching { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)
