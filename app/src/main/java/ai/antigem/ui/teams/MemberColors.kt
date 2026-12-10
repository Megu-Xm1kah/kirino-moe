package ai.antigem.ui.teams

import androidx.compose.ui.graphics.Color
import ai.antigem.data.teams.Member

/**
 * Fixed colors for member names and @mentions. They never follow the app theme: a member keeps the
 * same color in every theme, so mentions stay recognizable. A stored look color wins, otherwise the
 * palette picks by the member's id (stable across restarts, no migration needed).
 */
private val memberPalette = listOf(
    Color(0xFF7FD1B9), // mint
    Color(0xFF8AB4F8), // blue
    Color(0xFFF2B880), // orange
    Color(0xFFE6E6E6), // white
    Color(0xFFC792EA), // violet
    Color(0xFFF28FAD), // pink
    Color(0xFFA8D08D), // green
    Color(0xFFFFD166)  // amber
)

fun Member.accentColor(): Color {
    val stored = look.color.trim()
    if (stored.isNotEmpty()) {
        runCatching {
            Color(android.graphics.Color.parseColor(if (stored.startsWith("#")) stored else "#$stored"))
        }.getOrNull()?.let { return it }
    }
    return memberPalette[(id.hashCode() and Int.MAX_VALUE) % memberPalette.size]
}
