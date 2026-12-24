package ai.antigem.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.antigem.data.checkpoint.ProjectCheckpoints
import ai.antigem.ui.chat.ChatViewModel

/**
 * Which chat / project a window is showing. Used only to resolve that window's theme; it is never stored as a
 * global "active" scope, so a secondary window cannot change the main window's theme.
 */
data class ThemeScope(
    val chatId: String? = null,
    val projectKey: String? = null
)

/** The scope of the window being composed (empty outside a window/theme). */
val LocalThemeScope = staticCompositionLocalOf<ThemeScope> { ThemeScope() }

/** The resolved theme of this window; falls back to the global current theme outside GeminiTheme. */
val LocalWindowTheme = staticCompositionLocalOf<AppTheme> { ThemeManager.current }

/** The resolved colors of this window's theme; falls back to the global current colors outside GeminiTheme. */
val LocalWindowColors = staticCompositionLocalOf<ThemeColors> { ThemeManager.colors }

/**
 * Resolves the theme for a window: a chat override wins over a project override, which wins over [fallback]. Stored
 * overrides are per dark/light side and reference a theme id; missing or wrong-side themes fall through to the next
 * candidate and finally [fallback]. Never changes global selection or dark state.
 */
@Composable
fun rememberWindowThemeScope(viewModel: ChatViewModel): ThemeScope {
    val conversation by viewModel.currentConversation.collectAsStateWithLifecycle()
    val chatId = conversation?.id?.takeIf { it.isNotBlank() }
    val projectKey = conversation?.workspaceUri?.let { ProjectCheckpoints.pathOf(it) }?.takeIf { it.isNotBlank() }
    return remember(chatId, projectKey) { ThemeScope(chatId = chatId, projectKey = projectKey) }
}

/**
 * Per-chat and per-project theme overrides. Stored in the app's private `app_themes` preferences (the same file
 * ThemeManager already initializes), with an in-memory fallback for contexts before initialization.
 */
object ThemeOverrides {
    private const val PREFIX = "window_theme_override_"
    private val chatMemory = HashMap<String, String>()
    private val projectMemory = HashMap<String, String>()
    private var revision by mutableStateOf(0L)

    private fun key(kind: String, dark: Boolean, id: String): String =
        "$PREFIX${kind}_${if (dark) "dark" else "light"}_$id"

    private fun read(kind: String, dark: Boolean, id: String, memory: Map<String, String>): String? {
        if (id.isBlank()) return null
        val k = key(kind, dark, id)
        val stored = ThemeManager.windowThemePreferences()?.getString(k, null) ?: memory[k]
        return stored?.takeIf { it.isNotBlank() }
    }

    private fun write(kind: String, dark: Boolean, id: String, themeId: String?, memory: MutableMap<String, String>) {
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return
        val k = key(kind, dark, cleanId)
        val cleanTheme = themeId?.trim()?.takeIf { it.isNotEmpty() }
        val prefs = ThemeManager.windowThemePreferences()
        if (cleanTheme == null) {
            memory.remove(k)
            prefs?.edit()?.remove(k)?.apply()
        } else {
            memory[k] = cleanTheme
            prefs?.edit()?.putString(k, cleanTheme)?.apply()
        }
        revision++
    }

    /**
     * The theme for [scope] on the [dark] side: this chat's override, else this project's override, else [fallback].
     * Reads override and theme-manager state so the composable refreshes when either changes.
     */
    @Composable
    fun resolve(scope: ThemeScope, dark: Boolean, fallback: AppTheme): AppTheme {
        // Subscribe to override changes (the value itself is not needed)
        @Suppress("UNUSED_VARIABLE")
        val revisionNow = revision
        val ids = listOfNotNull(
            scope.chatId?.takeIf { it.isNotBlank() }?.let { chatIdFor(it, dark) },
            scope.projectKey?.takeIf { it.isNotBlank() }?.let { projectIdFor(it, dark) }
        )
        val all = ThemeManager.all()
        for (id in ids) {
            val theme = all.firstOrNull { it.id == id } ?: continue
            if (theme.dark == dark) return theme
        }
        return fallback
    }

    /** Sets (or clears with null) the theme for one chat on the light or dark side. */
    @Synchronized
    fun setChat(id: String, dark: Boolean, themeId: String?) = write("chat", dark, id, themeId, chatMemory)

    /** Sets (or clears with null) the theme for one project on the light or dark side. */
    @Synchronized
    fun setProject(key: String, dark: Boolean, themeId: String?) = write("project", dark, key, themeId, projectMemory)

    /** The stored theme id for chat [id] on the [dark] side, or null. */
    @Synchronized
    fun chatIdFor(id: String, dark: Boolean): String? = read("chat", dark, id, chatMemory)

    /** The stored theme id for project [key] on the [dark] side, or null. */
    @Synchronized
    fun projectIdFor(key: String, dark: Boolean): String? = read("project", dark, key, projectMemory)
}
