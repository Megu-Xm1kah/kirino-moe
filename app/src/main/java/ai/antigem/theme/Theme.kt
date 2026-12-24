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
import android.content.ContextWrapper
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

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return current as? Activity
}

@Composable
fun GeminiTheme(
    darkTheme: Boolean = isSystemInDarkThemeRobust(),
    scope: ThemeScope = ThemeScope(),
    content: @Composable () -> Unit
) {
    val view = LocalView.current
    val activity = view.context.findActivity()
    val isPrimaryWindow = activity is ai.antigem.MainActivity
    val isFloatingWindow = activity is ai.antigem.ui.bubble.FloatingChatActivity
    // Only the primary window publishes the global dark side, global default terminal colors and global state.
    // Scoped / secondary windows resolve their own theme and never write any global value.
    if (isPrimaryWindow) ThemeManager.setEffectiveDark(darkTheme)
    val fallbackTheme = ThemeManager.themeFor(darkTheme)
    // this window's theme: its chat/project overrides (if any), else the global theme for this side
    val activeTheme = ThemeOverrides.resolve(scope, darkTheme, fallbackTheme)
    val colorScheme = ThemeManager.schemeOf(activeTheme)
    // the resolved colors for this explicit theme, without swapping any global singleton
    val themeColors = ThemeManager.colorsOf(activeTheme)
    if (isPrimaryWindow) {
        val globalColors = ThemeManager.colorsOf(fallbackTheme)
        SideEffect { ThemeTerminal.apply(globalColors) }
    }

    if (!view.isInEditMode && activity != null && !isFloatingWindow) {
        SideEffect {
            val window = activity.window
            if (!isPrimaryWindow) {
                // MainActivity's scoped DisposableEffect owns the status/navigation bar colors and icon brightness
                // (including the terminal view); only other hosts set them here.
                // Transparent, not the theme colour: the app paints its own background behind the status bar
                // (edge-to-edge), so the drawer and its scrim can extend over it. On targetSdk 28 an opaque colour
                // is drawn on top of the app and hid the top of the drawer.
                window.statusBarColor = android.graphics.Color.TRANSPARENT
                window.navigationBarColor = colorScheme.background.toArgb()
                val insetsController = WindowCompat.getInsetsController(window, view)
                insetsController.isAppearanceLightStatusBars = !darkTheme
                insetsController.isAppearanceLightNavigationBars = !darkTheme
            }
            // what shows behind the app during transitions: the theme, not the white splash layer
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(colorScheme.background.toArgb()))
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
    val themeId = activeTheme.id
    val appearance = activeTheme.appearance
    val uiFont = appearance?.uiFont
    val monoFont = appearance?.monoFont
    val chatFont = appearance?.chatFont
    val uiTuning = appearance?.typography?.get(UI_FONT_TUNING_KEY)
    val chatTuning = appearance?.typography?.get(CHAT_FONT_TUNING_KEY)
    val codeTuning = appearance?.typography?.get(CODE_FONT_TUNING_KEY)
    // the theme's own typography (ThemeExtras) stays the base; the theme's uiFont (preset or local font:<id>)
    // overrides only the family, keeping every style's weight, size and line height. Keyed by the values so editing
    // the same custom theme refreshes the fonts.
    val baseTypography = androidx.compose.runtime.remember(themeId) { ThemeExtras.typographyFor(themeId) }
    val uiFontFamily = ThemeFonts.rememberThemeFont(
        uiFont,
        uiTuning?.weight,
        uiTuning?.italic
    )
    val typography = androidx.compose.runtime.remember(baseTypography, uiFontFamily, uiTuning) {
        ThemeFonts.withFontFamily(baseTypography, uiFontFamily).withFontTuning(uiTuning)
    }
    val chatFontFamily = ThemeFonts.rememberThemeFont(
        chatFont,
        chatTuning?.weight,
        chatTuning?.italic
    )
    val monoFontFamily = ThemeFonts.rememberThemeFont(
        monoFont,
        codeTuning?.weight,
        codeTuning?.italic
    ) ?: androidx.compose.ui.text.font.FontFamily.Monospace
    val provided = buildList {
        add(LocalIsDarkTheme provides darkTheme)
        add(LocalThemeScope provides scope)
        add(LocalWindowTheme provides activeTheme)
        add(LocalWindowColors provides themeColors)
        add(ai.antigem.i18n.LocalLanguageVersion provides languageVersion)
        add(androidx.compose.ui.platform.LocalClipboard provides safeClipboard)
        add(LocalChatFontFamily provides chatFontFamily)
        add(LocalChatFontTuning provides chatTuning)
        add(LocalCodeFontTuning provides codeTuning)
        add(LocalMonoFontFamily provides monoFontFamily)
        if (rtl) add(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Rtl)
    }.toTypedArray()
    CompositionLocalProvider(*provided) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography,
            content = content
        )
    }
}
