package ai.antigem.companion.mascot

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/** Visual style of the floating companion card. */
enum class CompanionCardStyle(val id: String) {
    GLASS("glass"),
    SOLID("solid"),
    MINIMAL("minimal");

    companion object {
        /** Resolves a persisted [id]; unknown or missing ids fall back to [GLASS]. */
        fun fromId(id: String?): CompanionCardStyle = entries.firstOrNull { it.id == id } ?: GLASS
    }
}

/**
 * User-facing mascot settings. Position is deliberately not part of this class: the normalized
 * settled position is stored separately (see [MascotPreferences.currentPosition] /
 * [MascotPreferences.updatePosition]).
 */
data class MascotSettings(
    val enabled: Boolean = false,
    val sizeDp: Int = 80,
    val opacity: Float = 1f,
    val quiet: Boolean = false,
    val cardStyle: CompanionCardStyle = CompanionCardStyle.GLASS,
    /** Companion card surface opacity, clamped to 0.45..1. */
    val cardOpacity: Float = 0.86f,
    /** Soft frosted backdrop radius behind the card in dp, clamped to 0..28. */
    val cardBlurDp: Float = 16f,
    /** `#RRGGBB` accent tint for the card; empty follows the active theme. */
    val cardTintHex: String = "",
    /** Speech cloud opacity, clamped to 0.5..1. */
    val bubbleOpacity: Float = 0.92f,
)

/** Parses `#RRGGBB` into an opaque [Color]; null for blank or invalid input. */
fun parseCompanionTintColor(hex: String): Color? {
    val t = hex.trim()
    if (t.length != 7 || t[0] != '#') return null
    val rgb = t.substring(1).toIntOrNull(16) ?: return null
    if (t.substring(1).any { Character.digit(it, 16) < 0 }) return null
    return Color(0xFF000000.toInt() or rgb)
}

/**
 * Persistence for the Gemini Chan mascot.
 *
 * Settings (enabled, size, opacity, quiet) live in their own SharedPreferences file, and the
 * normalized settled position lives in a second file with its own keys, so updating one never
 * clobbers the other. The position defaults near the right edge ([DEFAULT_POSITION]) and is only
 * written when the overlay reports a settled drag/fling (or reset explicitly).
 */
object MascotPreferences {
    const val PREFS_SETTINGS = "mascot_settings"
    const val PREFS_POSITION = "mascot_position"

    const val DEFAULT_SIZE_DP = 80
    const val MIN_SIZE_DP = 48
    const val MAX_SIZE_DP = 160
    const val DEFAULT_OPACITY = 1f
    const val MIN_OPACITY = 0.1f

    /** Default normalized position: right edge, three quarters down. */
    val DEFAULT_POSITION = MascotPoint(1f, 0.75f)

    private const val KEY_ENABLED = "enabled"
    private const val KEY_SIZE_DP = "size_dp"
    private const val KEY_OPACITY = "opacity"
    private const val KEY_QUIET = "quiet"
    private const val KEY_CARD_STYLE = "card_style"
    private const val KEY_CARD_OPACITY = "card_opacity"
    private const val KEY_CARD_BLUR_DP = "card_blur_dp"
    private const val KEY_CARD_TINT_HEX = "card_tint_hex"
    private const val KEY_BUBBLE_OPACITY = "bubble_opacity"
    private const val KEY_POSITION_X = "x"
    private const val KEY_POSITION_Y = "y"

    /** Current settings, kept in sync with SharedPreferences while composed. */
    @Composable
    fun current(): MascotSettings {
        val context = LocalContext.current.applicationContext
        val prefs = remember(context) {
            context.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
        }
        var value by remember(prefs) { mutableStateOf(read(prefs)) }
        DisposableEffect(prefs) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
                value = read(prefs)
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            value = read(prefs)
            onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }
        return value
    }

    /** Persists [value] (sanitized) to the settings file only; position is untouched. */
    fun update(context: Context, value: MascotSettings) {
        val clean = sanitize(value)
        context.applicationContext
            .getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, clean.enabled)
            .putInt(KEY_SIZE_DP, clean.sizeDp)
            .putFloat(KEY_OPACITY, clean.opacity)
            .putBoolean(KEY_QUIET, clean.quiet)
            .putString(KEY_CARD_STYLE, clean.cardStyle.id)
            .putFloat(KEY_CARD_OPACITY, clean.cardOpacity)
            .putFloat(KEY_CARD_BLUR_DP, clean.cardBlurDp)
            .putString(KEY_CARD_TINT_HEX, clean.cardTintHex)
            .putFloat(KEY_BUBBLE_OPACITY, clean.bubbleOpacity)
            .apply()
    }

    /** Synchronous read of the persisted settings (defaults when absent). */
    fun read(context: Context): MascotSettings =
        read(context.applicationContext.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE))

    /** Current normalized settled position, kept in sync with SharedPreferences while composed. */
    @Composable
    fun currentPosition(): MascotPoint {
        val context = LocalContext.current.applicationContext
        val prefs = remember(context) {
            context.getSharedPreferences(PREFS_POSITION, Context.MODE_PRIVATE)
        }
        var value by remember(prefs) { mutableStateOf(readPosition(prefs)) }
        DisposableEffect(prefs) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
                value = readPosition(prefs)
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            value = readPosition(prefs)
            onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }
        return value
    }

    /** Persists the normalized settled position (clamped to 0..1) in the position file only. */
    fun updatePosition(context: Context, value: MascotPoint) {
        val clean = safeNormalized(value)
        context.applicationContext
            .getSharedPreferences(PREFS_POSITION, Context.MODE_PRIVATE)
            .edit()
            .putFloat(KEY_POSITION_X, clean.x)
            .putFloat(KEY_POSITION_Y, clean.y)
            .apply()
    }

    /** Restores [DEFAULT_POSITION] by removing the stored coordinates. */
    fun resetPosition(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_POSITION, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_POSITION_X)
            .remove(KEY_POSITION_Y)
            .apply()
    }

    /** Synchronous read of the persisted normalized position (defaults to [DEFAULT_POSITION]). */
    fun readPosition(context: Context): MascotPoint =
        readPosition(context.applicationContext.getSharedPreferences(PREFS_POSITION, Context.MODE_PRIVATE))

    /** Sanitizes settings: size within [MIN_SIZE_DP]..[MAX_SIZE_DP], opacity within [MIN_OPACITY]..1. */
    fun sanitize(value: MascotSettings): MascotSettings = value.copy(
        sizeDp = value.sizeDp.coerceIn(MIN_SIZE_DP, MAX_SIZE_DP),
        opacity = if (value.opacity.isFinite()) {
            value.opacity.coerceIn(MIN_OPACITY, 1f)
        } else {
            DEFAULT_OPACITY
        },
        cardOpacity = value.cardOpacity.finiteOr(0.86f).coerceIn(0.45f, 1f),
        cardBlurDp = value.cardBlurDp.finiteOr(16f).coerceIn(0f, 28f),
        cardTintHex = parseCompanionTintColor(value.cardTintHex)
            ?.let { value.cardTintHex.trim().uppercase() }
            ?: "",
        bubbleOpacity = value.bubbleOpacity.finiteOr(0.92f).coerceIn(0.5f, 1f),
    )

    private fun Float.finiteOr(fallback: Float): Float = if (isFinite()) this else fallback

    private fun read(prefs: SharedPreferences): MascotSettings = sanitize(
        MascotSettings(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            sizeDp = prefs.getInt(KEY_SIZE_DP, DEFAULT_SIZE_DP),
            opacity = prefs.getFloat(KEY_OPACITY, DEFAULT_OPACITY),
            quiet = prefs.getBoolean(KEY_QUIET, false),
            cardStyle = CompanionCardStyle.fromId(prefs.getString(KEY_CARD_STYLE, null)),
            cardOpacity = prefs.getFloat(KEY_CARD_OPACITY, 0.86f),
            cardBlurDp = prefs.getFloat(KEY_CARD_BLUR_DP, 16f),
            cardTintHex = prefs.getString(KEY_CARD_TINT_HEX, "") ?: "",
            bubbleOpacity = prefs.getFloat(KEY_BUBBLE_OPACITY, 0.92f),
        ),
    )

    private fun readPosition(prefs: SharedPreferences): MascotPoint {
        if (!prefs.contains(KEY_POSITION_X) || !prefs.contains(KEY_POSITION_Y)) return DEFAULT_POSITION
        return safeNormalized(
            MascotPoint(
                x = prefs.getFloat(KEY_POSITION_X, DEFAULT_POSITION.x),
                y = prefs.getFloat(KEY_POSITION_Y, DEFAULT_POSITION.y),
            ),
        )
    }

    private fun safeNormalized(point: MascotPoint): MascotPoint = MascotPoint(
        x = if (point.x.isFinite()) point.x.coerceIn(0f, 1f) else DEFAULT_POSITION.x,
        y = if (point.y.isFinite()) point.y.coerceIn(0f, 1f) else DEFAULT_POSITION.y,
    )
}
