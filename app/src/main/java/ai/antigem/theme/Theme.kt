package ai.antigem.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import android.app.UiModeManager
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
val LocalIsDarkTheme = staticCompositionLocalOf { false }

/** The chat/project scope this window resolved its theme for. */
val LocalThemeScope = staticCompositionLocalOf { ThemeScope() }

/** The theme of this window (after chat > project > global resolution). */
val LocalWindowTheme = staticCompositionLocalOf<AppTheme> { ThemeManager.current }

/** The resolved colors of [LocalWindowTheme], for surfaces that used the global palette. */
val LocalWindowColors = staticCompositionLocalOf<ThemeColors> { ThemeManager.colors }

@Composable
fun isAppInDarkTheme(): Boolean = LocalIsDarkTheme.current

@Composable
fun isSystemInDarkThemeRobust(): Boolean {
    val context = LocalContext.current
    val composeIsDark = isSystemInDarkTheme()

    var secureNightMode by remember {
        mutableIntStateOf(
            try {
                Settings.Secure.getInt(context.contentResolver, "ui_night_mode", -1)
            } catch (e: Exception) {
                -1
            }
        )
    }

    DisposableEffect(context) {
        val uri = Settings.Secure.getUriFor("ui_night_mode")
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                try {
                    secureNightMode = Settings.Secure.getInt(context.contentResolver, "ui_night_mode", -1)
                } catch (e: Exception) {
                    // Ignore
                }
            }
        }
        try {
            context.contentResolver.registerContentObserver(uri, false, observer)
        } catch (e: Exception) {
            // Ignore
        }
        onDispose {
            try {
                context.contentResolver.unregisterContentObserver(observer)
            } catch (e: Exception) {
                // Ignore
            }
        }
    }

    val uiModeManager = remember(context) {
        context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
    }
    val isMgrDark = uiModeManager?.nightMode == UiModeManager.MODE_NIGHT_YES

    return when {
        secureNightMode == 2 -> true
        secureNightMode == 1 -> false
        isMgrDark -> true
        else -> composeIsDark
    }
}

@Composable
fun GeminiTheme(
    darkTheme: Boolean = isSystemInDarkThemeRobust(),
    scope: ThemeScope = ThemeScope(),
    content: @Composable () -> Unit
) {
    // the light or dark theme the user picked (Settings → Themes, or theme_mcp); see ThemeManager
    ThemeManager.setEffectiveDark(darkTheme)
    val windowTheme = ThemeOverrides.resolve(scope, darkTheme, ThemeManager.themeFor(darkTheme))
    val colorScheme = ThemeManager.schemeOf(windowTheme)
    // the terminal emulator takes its colors from the theme too
    val themeColors = ThemeManager.colorsOf(windowTheme)
    SideEffect { ThemeTerminal.apply(themeColors) }

    val view = LocalView.current
    if (!view.isInEditMode) {
        val activity = view.context as? Activity
        if (activity != null && activity !is ai.antigem.ui.bubble.FloatingChatActivity) {
            SideEffect {
                val window = activity.window
                // Transparent, not the theme colour: the app paints its own background behind the status bar
                // (edge-to-edge), so the drawer and its scrim can extend over it. On targetSdk 28 an opaque colour
                // is drawn on top of the app and hid the top of the drawer.
                window.statusBarColor = android.graphics.Color.TRANSPARENT
                window.navigationBarColor = colorScheme.background.toArgb()
                // what shows behind the app during transitions: the theme, not the white splash layer
                window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(colorScheme.background.toArgb()))
                val insetsController = WindowCompat.getInsetsController(window, view)
                insetsController.isAppearanceLightStatusBars = !darkTheme
                insetsController.isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }

    // the app language (Settings → Language, or language_mcp): a new value redraws every screen once in the new
    // language, keeping its state; a right-to-left language turns the layout around
    val languageVersion = ai.antigem.i18n.LanguageManager.version
    val rtl = ai.antigem.i18n.LanguageManager.isRtl
    // Compose's own copies (selected text, text fields) skip text too big for the clipboard instead of crashing
    val context = androidx.compose.ui.platform.LocalContext.current
    val platformClipboard = androidx.compose.ui.platform.LocalClipboard.current
    val safeClipboard = androidx.compose.runtime.remember(context, platformClipboard) {
        if (platformClipboard is ai.antigem.data.clipboard.SafeComposeClipboard) platformClipboard
        else ai.antigem.data.clipboard.SafeComposeClipboard(context, platformClipboard)
    }
    val provided = buildList {
        add(LocalIsDarkTheme provides darkTheme)
        add(LocalThemeScope provides scope)
        add(LocalWindowTheme provides windowTheme)
        add(LocalWindowColors provides themeColors)
        add(ai.antigem.i18n.LocalLanguageVersion provides languageVersion)
        add(androidx.compose.ui.platform.LocalClipboard provides safeClipboard)
        if (rtl) add(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Rtl)
    }.toTypedArray()
    // the theme's font, for the few themes that have one (TEST, see ThemeExtras)
    val themeId = windowTheme.id
    val typography = androidx.compose.runtime.remember(themeId) { ThemeExtras.typographyFor(themeId) }
    CompositionLocalProvider(*provided) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography,
            content = content
        )
    }
}
