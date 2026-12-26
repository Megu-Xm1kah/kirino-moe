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

/** The static description of one ambient effect: its name and its fixed particles (aurora has none). */
internal class AmbientScene(val effect: String, val motes: List<AmbientMote>)

/**
 * Lightweight procedural ambient backgrounds for the chat, sidebar and terminal.
 *
 * [SurfaceStyle.ambient] picks one of [STARS], [DUST], [SPARKLES] or [AURORA]; null and [NONE] draw nothing and
 * start no animation clock. The effects are transparent overlays drawn behind content over a solid background or
 * a wallpaper, with low alpha so text stays readable.
 */
object AmbientEffects {
    const val NONE = "none"
    const val STARS = "stars"
    const val DUST = "dust"
    const val SPARKLES = "sparkles"
    const val AURORA = "aurora"

    private val names = setOf(STARS, DUST, SPARKLES, AURORA)

    /** The normalized effect name, or null when nothing should be drawn. */
    fun normalize(value: String?): String? {
        val v = value?.trim()?.lowercase().orEmpty()
        if (v.isEmpty() || v == NONE) return null
        return v.takeIf { it in names }
    }

    /** The ambient effect of [surface] on [theme], or null for inherit / none / disabled / unknown. */
    fun effectOf(theme: AppTheme, surface: SurfaceKind): String? {
        val style = SurfaceWallpaper.styleOf(theme, surface) ?: return null
        if (style.ambientEnabled == false) return null
        return normalize(style.ambient)
    }

    /** Whether [surface] asks for an ambient effect right now. */
    @Composable
    fun hasAmbient(surface: SurfaceKind): Boolean = effectOf(LocalWindowTheme.current, surface) != null

    /** The fixed particle layout for [effect] (the same every time for a given effect). */
    internal fun sceneFor(effect: String): AmbientScene {
        val seed = when (effect) {
            STARS -> 7919
            DUST -> 104729
            SPARKLES -> 1299709
            else -> 15485863
        }
        val rnd = Random(seed)
        val count = when (effect) {
            STARS -> 34
            DUST -> 26
            SPARKLES -> 18
            else -> 0
        }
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
    val effect = AmbientEffects.effectOf(theme, surface) ?: return this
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
    val phaseState: State<Float>? = if (animate) {
        val transition = rememberInfiniteTransition(label = "ambient_${surface.name.lowercase()}")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 24000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "ambient_phase_${surface.name.lowercase()}"
        )
    } else null
    val scene = remember(effect) { AmbientEffects.sceneFor(effect) }
    val colors = LocalWindowColors.current
    val primary = colors.primary
    val secondary = colors.secondary
    val tertiary = colors.tertiary
    return this.drawBehind {
        // Read inside drawBehind: each frame invalidates only this draw node, never its content.
        val phase = phaseState?.value ?: 0f
        drawAmbientScene(scene, phase, base, primary, secondary, tertiary)
    }
}

/**
 * Draws [effect] once, statically (phase 0), for bounded previews: no animation clock and no ThemeManager state.
 */
internal fun DrawScope.drawAmbientStatic(
    effect: String?,
    base: Color,
    primary: Color,
    secondary: Color,
    tertiary: Color
) {
    val normalized = AmbientEffects.normalize(effect) ?: return
    drawAmbientScene(
        AmbientEffects.sceneFor(normalized),
        0f,
        base,
        primary,
        secondary,
        tertiary
    )
}

/** Draws one ambient scene at [phase] (0..1 over one loop). */
private fun DrawScope.drawAmbientScene(
    scene: AmbientScene,
    phase: Float,
    base: Color,
    primary: Color,
    secondary: Color,
    tertiary: Color
) {
    if (size.width <= 0f || size.height <= 0f) return
    val dark = base.luminance() < 0.5f
    val tint = if (dark) Color(0xFFFFF7E8) else Color(0xFF1F2937)
    when (scene.effect) {
        AmbientEffects.STARS -> drawAmbientStars(scene, phase, tint, primary)
        AmbientEffects.DUST -> drawAmbientDust(scene, phase, tint, primary)
        AmbientEffects.SPARKLES -> drawAmbientSparkles(scene, phase, tint, primary)
        AmbientEffects.AURORA -> drawAmbientAurora(phase, base, primary, secondary, tertiary)
    }
}

private fun DrawScope.drawAmbientStars(scene: AmbientScene, phase: Float, tint: Color, primary: Color) {
    val minSide = min(size.width, size.height)
    val twoPi = 2f * PI.toFloat()
    for (m in scene.motes) {
        val wave = 0.5f + 0.5f * sin((phase * m.cycle + m.phase) * twoPi)
        val alpha = 0.06f + 0.18f * wave
        val c = Offset(m.x * size.width, m.y * size.height)
        val r = max(0.8f, m.size * minSide * 0.0022f)
        if (m.size > 0.72f) {
            drawCircle(
                Brush.radialGradient(listOf(primary.copy(alpha = alpha * 0.45f), Color.Transparent), c, r * 5f),
                r * 5f,
                c
            )
        }
        drawCircle(tint.copy(alpha = alpha), r, c)
    }
}

private fun DrawScope.drawAmbientDust(scene: AmbientScene, phase: Float, tint: Color, primary: Color) {
    val minSide = min(size.width, size.height)
    val twoPi = 2f * PI.toFloat()
    for (m in scene.motes) {
        val wave = (phase * m.cycle + m.phase) * twoPi
        val x = (m.x + sin(wave) * m.drift).coerceIn(0f, 1f)
        val y = (m.y + sin(wave * 0.5f + 1.3f) * m.drift * 1.5f).coerceIn(0f, 1f)
        val alpha = 0.05f + 0.09f * (0.5f + 0.5f * sin(wave))
        val r = max(0.9f, m.size * minSide * 0.0032f)
        drawCircle(if (m.size > 0.7f) primary.copy(alpha = alpha * 0.8f) else tint.copy(alpha = alpha), r, Offset(x * size.width, y * size.height))
    }
}

private fun DrawScope.drawAmbientSparkles(scene: AmbientScene, phase: Float, tint: Color, primary: Color) {
    val minSide = min(size.width, size.height)
    val twoPi = 2f * PI.toFloat()
    val stroke = 1.dp.toPx()
    for (m in scene.motes) {
        val wave = 0.5f + 0.5f * sin((phase * m.cycle + m.phase) * twoPi)
        val pulse = wave * wave
        val alpha = 0.06f + 0.20f * pulse
        val c = Offset(m.x * size.width, m.y * size.height)
        val len = max(2f * stroke, m.size * minSide * 0.006f * (0.45f + pulse))
        val color = if (m.size > 0.75f) primary.copy(alpha = alpha) else tint.copy(alpha = alpha)
        drawCircle(Brush.radialGradient(listOf(color.copy(alpha = alpha * 0.35f), Color.Transparent), c, len * 2.2f), len * 2.2f, c)
        drawLine(color, Offset(c.x - len, c.y), Offset(c.x + len, c.y), strokeWidth = stroke)
        drawLine(color, Offset(c.x, c.y - len), Offset(c.x, c.y + len), strokeWidth = stroke)
    }
}

private fun DrawScope.drawAmbientAurora(phase: Float, base: Color, primary: Color, secondary: Color, tertiary: Color) {
    val twoPi = 2f * PI.toFloat()
    val wave = sin(phase * twoPi)
    val wave2 = sin(phase * twoPi + 1.9f)
    val colors = listOf(primary, secondary, tertiary)
    val dark = base.luminance() < 0.5f
    for (i in 0 until 3) {
        val dir = if (i % 2 == 0) 1f else -1f
        val cx = size.width * (0.20f + 0.30f * i) + wave * size.width * 0.10f * dir
        val cy = size.height * (0.18f + 0.10f * (i % 2)) + wave2 * size.height * 0.05f
        val radius = max(size.width, size.height) * (0.46f + 0.05f * i)
        val breathe = 0.5f + 0.5f * sin((phase + i * 0.23f) * twoPi)
        val alpha = (0.045f + 0.035f * breathe) * if (dark) 1f else 0.65f
        drawCircle(
            Brush.radialGradient(
                colors = listOf(colors[i].copy(alpha = alpha), colors[i].copy(alpha = alpha * 0.35f), Color.Transparent),
                center = Offset(cx, cy),
                radius = radius
            ),
            radius,
            Offset(cx, cy)
        )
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
