package ai.antigem.ui.teams

import androidx.compose.ui.graphics.Color
import ai.antigem.data.teams.Member

/** The fixed choices offered in the member editor, as stored in look.color. */
val memberColorChoices = listOf(
    "#7FD1B9", "#8AB4F8", "#F2B880", "#E6E6E6", "#C792EA", "#F28FAD", "#A8D08D", "#FFD166"
)

/**
 * Fixed colors for member names and @mentions. They never follow the app theme: a member keeps the
 * same color in every theme, so mentions stay recognizable. A stored look color wins, otherwise the
 * palette picks by the member's id (stable across restarts, no migration needed).
 */
private val memberPalette = memberColorChoices.map { Color(android.graphics.Color.parseColor(it)) }

fun Member.accentColor(): Color {
    val stored = look.color.trim()
    if (stored.isNotEmpty()) {
        runCatching {
            Color(android.graphics.Color.parseColor(if (stored.startsWith("#")) stored else "#$stored"))
        }.getOrNull()?.let { return it }
    }
    return memberPalette[(id.hashCode() and Int.MAX_VALUE) % memberPalette.size]
}
