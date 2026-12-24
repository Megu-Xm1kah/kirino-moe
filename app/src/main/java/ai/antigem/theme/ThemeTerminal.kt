package ai.antigem.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.termux.terminal.TerminalColors
import com.termux.terminal.TextStyle

/**
 * Puts the theme's terminal colors (terminal_bg, terminal_fg, terminal_cursor, ansi_0…ansi_15) into the terminal
 * emulator: its shared color scheme is what every session starts from, and running sessions are reset to it so they
 * repaint in the new colors at once. [version] changes after each update, so terminal views know to redraw.
 */
object ThemeTerminal {
    @Volatile private var applied: ThemeColors? = null
    var version by mutableIntStateOf(0)
        private set

    private fun hex(c: Color) = "#%06X".format(c.toArgb() and 0xFFFFFF)

    fun apply(c: ThemeColors) {
        if (applied === c) return
        applied = c
        runCatching {
            val p = java.util.Properties()
            p["foreground"] = hex(c.terminalFg)
            p["background"] = hex(c.terminalBg)
            p["cursor"] = hex(c.terminalCursor)
            c.ansi.forEachIndexed { i, v -> p["color$i"] = "#%06X".format(v and 0xFFFFFF) }
            com.termux.terminal.TerminalColors.COLOR_SCHEME.updateWith(p)
            ai.antigem.data.local.LocalTerminalManager.sessions.value.forEach { s ->
                runCatching { s.terminalSession.emulator?.mColors?.reset() }
            }
        }
        version++
    }

    /**
     * Per-view palette overrides for a scoped window (0 means "leave the emulator/global default alone").
     *
     * This only builds a plain array for TerminalView's draw palette: it never writes to a session/emulator or to
     * the static `TerminalColors.COLOR_SCHEME`. Indices 0..15 are the theme's ANSI colors, and the three special
     * slots are foreground, background and cursor.
     */
    fun scopedOverrides(colors: ThemeColors): IntArray {
        // Use the dependency's actual array size, not an internal length constant.
        val out = TerminalColors().mCurrentColors
        java.util.Arrays.fill(out, 0)
        val ansi = colors.ansi
        val count = minOf(ansi.size, 16)
        for (i in 0 until count) out[i] = ansi[i]
        out[TextStyle.COLOR_INDEX_FOREGROUND] = colors.terminalFg.toArgb()
        out[TextStyle.COLOR_INDEX_BACKGROUND] = colors.terminalBg.toArgb()
        out[TextStyle.COLOR_INDEX_CURSOR] = colors.terminalCursor.toArgb()
        return out
    }

    /**
     * The per-view palette overrides for the current window, or null when the window uses the global theme
     * ([ThemeManager.themeFor] for [LocalIsDarkTheme.current] has the same id as [LocalWindowTheme.current]).
     */
    @Composable
    fun rememberScopedPalette(): IntArray? {
        val windowTheme = LocalWindowTheme.current
        val globalTheme = ThemeManager.themeFor(LocalIsDarkTheme.current)
        if (windowTheme.id == globalTheme.id) return null
        val colors = LocalWindowColors.current
        return remember(colors) { scopedOverrides(colors) }
    }
}
