package ai.antigem.theme

import android.content.ContentResolver
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.LinearEasing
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
    val colorMode: String
)

internal class AmbientScene(val effect: String, val motes: List<AmbientMote>)

object AmbientEffects {
    const val NONE = "none"
    const val STARS = "stars"
    const val DUST = "dust"
    const val SPARKLES = "sparkles"
    const val AURORA = "aurora"
    const val FIREFLIES = "fireflies"
    const val RAIN = "rain"
    const val GRID = "grid"

    private val names = setOf(STARS, DUST, SPARKLES, AURORA, FIREFLIES, RAIN, GRID)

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
            style.ambientColorMode ?: "theme"
        )
    }

    /** Whether [surface] asks for an ambient effect right now. */
    @Composable
    fun hasAmbient(surface: SurfaceKind): Boolean = effectOf(LocalWindowTheme.current, surface) != null

    /** The fixed particle layout for [effect] (the same every time for a given effect). */
    internal fun sceneFor(effect: String, density: Float = 1f): AmbientScene {
        val seed = when (effect) {
            STARS -> 7919
            DUST -> 104729
            SPARKLES -> 1299709
            else -> 15485863
        }
        val rnd = Random(seed)
        val baseCount = when (effect) {
            STARS -> 34
            DUST -> 26
            SPARKLES -> 18
            FIREFLIES -> 15
            RAIN -> 48
            else -> 0
        }
        val count = if (baseCount == 0) 0 else (baseCount * density).roundToInt().coerceIn(4, 120)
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
        return AmbientScene(effect, motes)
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
    val pauseAmbientAnimations = rememberAmbientAnimationsPaused()
    val animate = shouldAnimateAmbient(
        inspection = inspection,
        platformReducedMotion = reducedMotion,
        pauseAmbientAnimations = pauseAmbientAnimations,
        lifecycleStarted = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    )
    val phaseState: State<Float>? = if (animate) key(params.speed) {
        val transition = rememberInfiniteTransition(label = "ambient_preview")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = (24000f / params.speed).roundToInt().coerceIn(4000, 96000), easing = LinearEasing),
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
            "accent" -> when (index % 3) {
                0 -> primary
                1 -> secondary
                else -> tertiary
            }
            else -> natural
        }
        return color.copy(alpha = (alpha * params.intensity).coerceIn(0f, 0.85f))
    }
    fun glow(c: Offset, radius: Float, color: Color) {
        val brush = Brush.radialGradient(listOf(color, color.copy(alpha = 0f)), c, radius)
        drawCircle(brush, radius, c)
    }
    clipRect {
        when (scene.effect) {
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
                val c = Offset(m.x * w, m.y * h)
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
                    AmbientEffects.RAIN -> {
                        val len = unit * (8f + 14f * m.size)
                        val y = ((m.y + phase * (6 + 3 * m.cycle)) % 1f) * (h + len) - len
                        val x = ((m.x - y * 0.22f / w) % 1f + 1f) % 1f * w
                        val delta = Offset(-len * 0.22f, len)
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
