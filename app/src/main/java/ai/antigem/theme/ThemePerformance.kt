package ai.antigem.theme

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.max

/**
 * User-local performance switches. They are stored on this device only, default to off (effects
 * enabled) and never modify theme files or system reduced-motion settings.
 */
object ThemePerformance {
    const val PREFS_NAME = "theme_performance"
    const val KEY_PAUSE_AMBIENT_ANIMATIONS = "pause_ambient_animations"
    const val KEY_DISABLE_MATERIAL_BLUR = "disable_material_blur"
    const val DEFAULT_PAUSE_AMBIENT_ANIMATIONS = false
    const val DEFAULT_DISABLE_MATERIAL_BLUR = false

    private val flows = HashMap<String, MutableStateFlow<Boolean>>()

    private fun prefs(context: Context): SharedPreferences =
        (context.applicationContext ?: context)
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun defaultValue(key: String): Boolean = when (key) {
        KEY_PAUSE_AMBIENT_ANIMATIONS -> DEFAULT_PAUSE_AMBIENT_ANIMATIONS
        KEY_DISABLE_MATERIAL_BLUR -> DEFAULT_DISABLE_MATERIAL_BLUR
        else -> false
    }

    @Synchronized
    private fun observe(context: Context, key: String): StateFlow<Boolean> {
        flows[key]?.let { return it }
        val prefs = prefs(context)
        val flow = MutableStateFlow(prefs.getBoolean(key, defaultValue(key)))
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { shared, changedKey ->
            if (changedKey == null || changedKey == key) {
                flow.value = shared.getBoolean(key, defaultValue(key))
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        // SharedPreferences keeps listeners weakly; the flow keeps the listener alive for this app process.
        flows[key] = flow
        keepAlive[key] = listener
        return flow
    }

    @Synchronized
    private fun write(context: Context, key: String, value: Boolean) {
        val prefs = prefs(context)
        prefs.edit().putBoolean(key, value).apply()
        flows[key]?.value = value
    }

    private val keepAlive = HashMap<String, SharedPreferences.OnSharedPreferenceChangeListener>()

    fun isAmbientAnimationsPaused(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PAUSE_AMBIENT_ANIMATIONS, DEFAULT_PAUSE_AMBIENT_ANIMATIONS)

    fun setAmbientAnimationsPaused(context: Context, paused: Boolean) =
        write(context, KEY_PAUSE_AMBIENT_ANIMATIONS, paused)

    fun observeAmbientAnimationsPaused(context: Context): StateFlow<Boolean> =
        observe(context, KEY_PAUSE_AMBIENT_ANIMATIONS)

    fun isMaterialBlurDisabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_DISABLE_MATERIAL_BLUR, DEFAULT_DISABLE_MATERIAL_BLUR)

    fun setMaterialBlurDisabled(context: Context, disabled: Boolean) =
        write(context, KEY_DISABLE_MATERIAL_BLUR, disabled)

    fun observeMaterialBlurDisabled(context: Context): StateFlow<Boolean> =
        observe(context, KEY_DISABLE_MATERIAL_BLUR)
}

/**
 * Whether ambient effects may run their animation clock. Platform reduced motion, inspection mode
 * and a paused lifecycle always win; the user switch only pauses motion, leaving the static scene
 * and the theme's ambient choice intact.
 */
internal fun shouldAnimateAmbient(
    inspection: Boolean,
    platformReducedMotion: Boolean,
    pauseAmbientAnimations: Boolean,
    lifecycleStarted: Boolean
): Boolean =
    !inspection && !platformReducedMotion && !pauseAmbientAnimations && lifecycleStarted

/**
 * Whether the real backdrop-blur path may run. The expensive path is skipped entirely when the
 * user disabled material blur, when no positive blur was requested, or below Android 12.
 */
internal fun shouldUseMaterialBackdropBlur(
    blurDp: Dp?,
    disableMaterialBlur: Boolean,
    sdkInt: Int
): Boolean {
    if (disableMaterialBlur) return false
    if (blurDp == null || blurDp <= 0.dp) return false
    return sdkInt >= Build.VERSION_CODES.S
}

/**
 * Readable fill used when a requested material blur cannot run (disabled by the user or
 * unsupported). Opaque fills keep the existing fallback tint; glassier fills are raised to at least
 * the readable fallback tint so content stays legible.
 */
internal fun materialBlurFallbackFill(fill: Color, opacity: Float?): Color {
    val requested = opacity
        ?.takeIf { it.isFinite() }
        ?.coerceIn(0f, 1f)
    if (requested != null && requested <= 0f) return fill.copy(alpha = 0f)
    val fillAlpha = fill.alpha.coerceIn(0f, 1f)
    if (fillAlpha <= 0f) return fill.copy(alpha = 0f)
    val alpha = if (fillAlpha < 1f) {
        max(fillAlpha, MATERIAL_BLUR_FALLBACK_TINT) * (requested ?: 1f)
    } else {
        fillAlpha * (requested ?: MATERIAL_BLUR_FALLBACK_TINT)
    }
    return fill.copy(alpha = alpha.coerceIn(0f, 1f))
}

/** Readable fallback alpha for a requested material blur. */
internal const val MATERIAL_BLUR_FALLBACK_TINT = 0.88f

/** The current window's "Pause ambient animations" switch, reactive to changes. */
@Composable
internal fun rememberAmbientAnimationsPaused(): Boolean {
    val context = LocalContext.current
    val state = remember(context) { ThemePerformance.observeAmbientAnimationsPaused(context) }
    return state.collectAsState().value
}

/**
 * The current window's "Disable material blur" switch, reactive to changes. Drawer and other
 * callers can use this without touching image blur.
 */
@Composable
fun rememberMaterialBlurDisabled(): Boolean {
    val context = LocalContext.current
    val state = remember(context) { ThemePerformance.observeMaterialBlurDisabled(context) }
    return state.collectAsState().value
}
