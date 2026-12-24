package ai.antigem.theme

import androidx.compose.runtime.staticCompositionLocalOf

/** The scope of the window being composed (empty outside a window/theme). */
val LocalThemeScope = staticCompositionLocalOf<ThemeScope> { ThemeScope() }

/** The resolved theme of this window; falls back to the global current theme outside GeminiTheme. */
val LocalWindowTheme = staticCompositionLocalOf<AppTheme> { ThemeManager.current }

/** The resolved colors of this window's theme; falls back to the global current colors outside GeminiTheme. */
val LocalWindowColors = staticCompositionLocalOf<ThemeColors> { ThemeManager.colors }
