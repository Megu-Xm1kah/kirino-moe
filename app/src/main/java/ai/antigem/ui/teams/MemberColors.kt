package ai.antigem.ui.teams

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import ai.antigem.data.teams.Member

/**
 * The fixed choices offered in the member editor, as stored in look.color.
 * Ordered so neighbouring palette slots differ in hue (warm → cool → neutral), which keeps
 * members that land on adjacent slots easy to tell apart.
 */
val memberColorChoices = listOf(
    "#E5738F", // rose
    "#3FB59A", // teal
    "#D98A3D", // orange
    "#5B8FE8", // blue
    "#C9A227", // amber
    "#A874D8", // violet
    "#6FAF52", // green
    "#9AA0A6" // neutral
)

/**
 * Fixed colors for member names and @mentions. They never follow the app theme: a member keeps the
 * same color in every theme, so mentions stay recognizable. A stored look color wins, otherwise the
 * palette picks by the member's id (stable across restarts, no migration needed).
 */
private val memberPalette = memberColorChoices.map { Color(android.graphics.Color.parseColor(it)) }

/** FNV-1a: better spread than String.hashCode, so ids that differ only slightly rarely share a slot. */
private fun stableSlot(id: String, size: Int): Int {
    var hash = 0x811C9DC5.toInt()
    for (ch in id) {
        hash = hash xor ch.code
        hash *= 0x01000193
    }
    return (hash and Int.MAX_VALUE) % size
}

fun Member.accentColor(): Color {
    val stored = look.color.trim()
    if (stored.isNotEmpty()) {
        runCatching {
            Color(android.graphics.Color.parseColor(if (stored.startsWith("#")) stored else "#$stored"))
        }.getOrNull()?.let { return it }
    }
    return memberPalette[stableSlot(id, memberPalette.size)]
}

/** WCAG contrast ratio between two opaque colors (1 = identical, 21 = black on white). */
private fun contrastRatio(a: Color, b: Color): Float {
    val la = a.luminance()
    val lb = b.luminance()
    return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
}

/**
 * The same hue, darkened (on light surfaces) or lightened (on dark ones) only as far as needed to
 * reach [minContrast] against [surface]. Member identity stays recognizable, but amber and green
 * remain readable as text instead of washing out on white.
 */
fun Color.readableAccentOn(surface: Color, minContrast: Float = 4.5f): Color {
    if (contrastRatio(this, surface) >= minContrast) return this
    val target = if (contrastRatio(Color.Black, surface) >= contrastRatio(Color.White, surface)) {
        Color.Black
    } else {
        Color.White
    }
    var result = this
    repeat(16) {
        val next = Color(
            red = result.red + (target.red - result.red) * 0.12f,
            green = result.green + (target.green - result.green) * 0.12f,
            blue = result.blue + (target.blue - result.blue) * 0.12f,
            alpha = result.alpha
        )
        if (contrastRatio(next, surface) >= minContrast) return next
        result = next
    }
    return result
}

/** [accentColor] made safe as text on [surface]. */
fun Member.readableAccentColor(surface: Color): Color = accentColor().readableAccentOn(surface)
