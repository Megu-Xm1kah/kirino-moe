package ai.antigem.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import ai.antigem.i18n.L

/**
 * One app theme: a name, whether it is dark, and its colors by token (see [ThemeTokens]).
 *
 * Built-in themes carry their own colors. A custom theme (made in the app or by a model through theme_mcp) stores only
 * what it changes on top of [base]; everything else comes from the base, and colors that depend on a changed one
 * (e.g. the primary container on a new primary) are worked out again ([ThemeTokens.derive]).
 */
data class AppTheme(
    val id: String,
    val name: String,
    val dark: Boolean,
    val about: String = "",
    val builtIn: Boolean = false,
    /** Custom themes: the theme they build on. */
    val base: String? = null,
    /** Token → ARGB. Built-in: the theme's colors. Custom: only the changed ones. */
    val colors: Map<String, Long> = emptyMap(),
    /**
     * A custom theme's wallpaper: "art:<id>" (the drawn wallpaper of the built-in theme <id>, see ThemeExtras) or
     * [WALLPAPER_IMAGE] (its own picture, kept by ChatWallpaper). Null: none (a built-in theme's art goes by its id).
     */
    val wallpaper: String? = null,
    /** How much the theme's background covers its own picture, 0..0.95 (raised to what readability needs). */
    val wallpaperFade: Float? = null,
    /**
     * Per-surface look (chat, sidebar, terminal): wallpaper, fade, zoom, offsets and vignette. Null (or a null field)
     * keeps the app's existing behavior; see [ThemeAppearance].
     */
    val appearance: ThemeAppearance? = null
) {
    companion object {
        const val WALLPAPER_IMAGE = "image"
        const val WALLPAPER_ART = "art:"
    }
}

/** Every color a theme can set, with what it is used for. */
object ThemeTokens {
    class Token(val key: String, val group: String, val about: String)

    /** Material color slots (the whole UI reads these). */
    val material = listOf(
        Token("primary", "accent", L.theme.appTheme.mainAccentButtonsSelectedItemsLinks),
        Token("on_primary", "accent", L.theme.appTheme.textAndIconsOnPrimary),
        Token("primary_container", "accent", L.theme.appTheme.softAccentFillSelectedChipsHighlighted),
        Token("on_primary_container", "accent", L.theme.appTheme.textOnPrimaryContainer),
        Token("secondary", "accent", L.theme.appTheme.secondAccentPressedDarkerAccentSecondary),
        Token("on_secondary", "accent", L.theme.appTheme.textOnSecondary),
        Token("secondary_container", "accent", L.theme.appTheme.softFillOfTheSecondAccent),
        Token("on_secondary_container", "accent", L.theme.appTheme.textOnSecondaryContainer),
        Token("tertiary", "accent", L.theme.appTheme.thirdAccentBadgesSpecialHighlights),
        Token("on_tertiary", "accent", L.theme.appTheme.textOnTertiary),
        Token("tertiary_container", "accent", L.theme.appTheme.softFillOfTheThirdAccent),
        Token("on_tertiary_container", "accent", L.theme.appTheme.textOnTertiaryContainer),
        Token("background", "surface", L.theme.appTheme.screenBackgroundBehindEverything),
        Token("on_background", "text", L.theme.appTheme.mainTextOnTheBackground),
        Token("surface", "surface", L.theme.appTheme.defaultSurfaceTopBarsSheetsThe),
        Token("on_surface", "text", L.theme.appTheme.mainTextOnSurfacesUsedAlmost),
        Token("surface_variant", "surface", L.theme.appTheme.raisedOrTintedSurfaceInputsChips),
        Token("on_surface_variant", "text", L.theme.appTheme.secondaryTextAndIconsHintsCaptions),
        Token("surface_container_lowest", "surface", L.theme.appTheme.lowestContainerLevel),
        Token("surface_container_low", "surface", L.theme.appTheme.lowContainerLevel),
        Token("surface_container", "surface", L.theme.appTheme.containerLevelMenusCards),
        Token("surface_container_high", "surface", L.theme.appTheme.highContainerLevelDialogsRaisedMenus),
        Token("surface_container_highest", "surface", L.theme.appTheme.highestContainerLevel),
        Token("outline", "line", L.theme.appTheme.strongBordersTextFieldsOutlinedButtons),
        Token("outline_variant", "line", L.theme.appTheme.subtleDividersAndCardBorders),
        Token("error", "status", L.theme.appTheme.errorsMaterialComponents),
        Token("on_error", "status", L.theme.appTheme.textOnError),
        Token("error_container", "status", L.theme.appTheme.softErrorFill),
        Token("on_error_container", "status", L.theme.appTheme.textOnErrorContainer),
        Token("inverse_surface", "surface", L.theme.appTheme.snackbarsAndToastsBackground),
        Token("inverse_on_surface", "text", L.theme.appTheme.textOnInverseSurface),
        Token("inverse_primary", "accent", L.theme.appTheme.accentOnInverseSurface)
    )

    /** AntiGem's own colors (cards, chat, code, status). */
    val app = listOf(
        Token("card", "surface", L.theme.appTheme.cardsAndPanelsSettingsCardsPickers),
        Token("text_secondary", "text", L.theme.appTheme.secondaryTextInAntigemsOwnScreens),
        Token("user_bubble", "chat", L.theme.appTheme.yourMessagesInTheChat),
        Token("thinking_bg", "chat", L.theme.appTheme.thinkingSummaryBlocksInTheChat),
        Token("code_bg", "code", L.theme.appTheme.codeBlockBackgroundInChats),
        Token("code_text", "code", L.theme.appTheme.plainCodeTextOnCodeBg),
        Token("success", "status", L.theme.appTheme.successRunningOkOnlinePositiveQuota),
        Token("warning", "status", L.theme.appTheme.warningsWaitingQuotaRunningLow),
        Token("danger", "status", L.theme.appTheme.failuresStopAndDeleteButtonsOffline),
        Token("info", "status", L.theme.appTheme.informationLinksToOtherPlacesThe),
        Token("accent_alt", "accent", L.theme.appTheme.extraAccentForSpecialFeaturesPurple),
        Token("syntax_keyword", "code", L.theme.appTheme.codeKeywordsIfFunClass),
        Token("syntax_type", "code", L.theme.appTheme.codeTypesAndClassNames),
        Token("syntax_string", "code", L.theme.appTheme.codeStrings),
        Token("syntax_number", "code", L.theme.appTheme.codeNumbers),
        Token("syntax_comment", "code", L.theme.appTheme.codeComments),
        Token("syntax_function", "code", L.theme.appTheme.codeFunctionNames),
        Token("syntax_annotation", "code", L.theme.appTheme.codeAnnotationsAndDecorators),
        Token("syntax_punctuation", "code", L.theme.appTheme.codePunctuationAndOperators),
        Token("syntax_control", "code", "Code: control keywords (return, if, for); default = syntax_keyword"),
        Token("syntax_tag", "code", L.theme.appTheme.codeHtmlXmlTags),
        Token("syntax_attribute", "code", L.theme.appTheme.codeAttributesAndProperties),
        Token("border", "line", L.theme.appTheme.bordersOfCardsInputsAndChips),
        Token("fill", "surface", L.theme.appTheme.subtleFillsIconCirclesInactiveChips),
        Token("success_container", "status", L.theme.appTheme.softSuccessBackgroundAddedFilesOk),
        Token("warning_container", "status", L.theme.appTheme.softWarningBackgroundModifiedFiles),
        Token("danger_container", "status", L.theme.appTheme.softDangerBackgroundErrorsDeletedFiles),
        Token("info_container", "status", L.theme.appTheme.softInfoBackgroundTipsRenamedFiles),
        Token("accent_indigo", "accent", L.theme.appTheme.decorativeIndigoBackupsSomeSettings),
        Token("accent_teal", "accent", L.theme.appTheme.decorativeTealCyanUtilitiesTools),
        Token("accent_pink", "accent", L.theme.appTheme.decorativePink),
        Token("editor_bg", "editor", L.theme.appTheme.ideEditorDiffAndLogViewers),
        Token("editor_panel", "editor", L.theme.appTheme.ideSidePanelsTabBarToolbars),
        Token("editor_text", "editor", L.theme.appTheme.idePlainText),
        Token("editor_muted", "editor", L.theme.appTheme.ideLineNumbersAndHints),
        Token("editor_border", "editor", L.theme.appTheme.ideBordersAndSeparators),
        Token("editor_selection", "editor", L.theme.appTheme.ideSelectionAndSearchMatches),
        Token("editor_line", "editor", L.theme.appTheme.ideCurrentLineInactiveTab),
        Token("editor_added_bg", "editor", L.theme.appTheme.diffAddedLineBackground),
        Token("editor_added_text", "editor", L.theme.appTheme.diffAddedLineText),
        Token("editor_removed_bg", "editor", L.theme.appTheme.diffRemovedLineBackground),
        Token("editor_removed_text", "editor", L.theme.appTheme.diffRemovedLineText),
        Token("editor_info_bg", "editor", L.theme.appTheme.diffHunkHeaderBackground),
        Token("editor_info_text", "editor", L.theme.appTheme.diffHunkHeaderText),
        Token("terminal_bg", "terminal", L.theme.appTheme.terminalBackground),
        Token("terminal_fg", "terminal", L.theme.appTheme.terminalText),
        Token("terminal_cursor", "terminal", L.theme.appTheme.terminalCursor)
    ) + (0..15).map { Token("ansi_$it", "terminal", L.theme.appTheme.terminalAnsiColorValueValue2(it, ansiNames[it])) }

    private val ansiNames get() = listOf("black", "red", "green", "yellow", "blue", "magenta", "cyan", "white",
        L.theme.appTheme.brightBlack, L.theme.appTheme.brightRed, L.theme.appTheme.brightGreen, L.theme.appTheme.brightYellow, L.theme.appTheme.brightBlue, L.theme.appTheme.brightMagenta, L.theme.appTheme.brightCyan, L.theme.appTheme.brightWhite)

    val all = material + app
    val keys: Set<String> = all.map { it.key }.toSet()
    private val materialKeys = material.map { it.key }.toSet()
    fun isMaterial(key: String) = key in materialKeys

    /** The colors a new theme should set; the rest is worked out from them. */
    val seeds = listOf(
        "background", "surface", "card", "surface_variant", "on_background", "on_surface_variant",
        "primary", "secondary", "tertiary", "success", "warning", "danger", "info", "code_bg",
        "syntax_keyword", "syntax_type", "syntax_string", "syntax_number", "syntax_comment", "syntax_function",
        "syntax_annotation", "syntax_punctuation"
    )

    // ---------------------------------------------------------------- deriving dependent colors

    private val White = Color.White
    private val Black = Color(0xFF111111)

    /** Text color for a fill: whichever of near-black and white reads better on it. */
    fun on(c: Color): Color = if (contrast(c, Black) >= contrast(c, White)) Black else White

    private class Rule(val key: String, val sources: List<String>, val compute: (Map<String, Long>, Boolean) -> Color)

    private fun Map<String, Long>.c(key: String) = Color(getValue(key).toInt())

    private val rules = listOf(
        Rule("on_primary", listOf("primary")) { m, _ -> on(m.c("primary")) },
        Rule("primary_container", listOf("primary", "surface")) { m, d -> lerp(m.c("surface"), m.c("primary"), if (d) 0.30f else 0.18f) },
        Rule("on_primary_container", listOf("primary")) { m, d -> lerp(m.c("primary"), if (d) White else Black, if (d) 0.35f else 0.45f) },
        Rule("inverse_primary", listOf("primary")) { m, _ -> m.c("primary") },
        Rule("on_secondary", listOf("secondary")) { m, _ -> on(m.c("secondary")) },
        Rule("secondary_container", listOf("secondary", "surface")) { m, d -> lerp(m.c("surface"), m.c("secondary"), if (d) 0.30f else 0.18f) },
        Rule("on_secondary_container", listOf("secondary")) { m, d -> lerp(m.c("secondary"), if (d) White else Black, if (d) 0.35f else 0.45f) },
        Rule("on_tertiary", listOf("tertiary")) { m, _ -> on(m.c("tertiary")) },
        Rule("tertiary_container", listOf("tertiary", "surface")) { m, d -> lerp(m.c("surface"), m.c("tertiary"), if (d) 0.30f else 0.18f) },
        Rule("on_tertiary_container", listOf("tertiary")) { m, d -> lerp(m.c("tertiary"), if (d) White else Black, if (d) 0.35f else 0.45f) },
        Rule("on_surface", listOf("on_background")) { m, _ -> m.c("on_background") },
        Rule("text_secondary", listOf("on_surface_variant")) { m, _ -> m.c("on_surface_variant") },
        Rule("outline", listOf("on_surface_variant", "background")) { m, _ -> lerp(m.c("on_surface_variant"), m.c("background"), 0.25f) },
        Rule("outline_variant", listOf("on_background", "background")) { m, d -> lerp(m.c("background"), m.c("on_background"), if (d) 0.18f else 0.14f) },
        Rule("surface_container_lowest", listOf("background")) { m, d -> lerp(m.c("background"), if (d) Color.Black else White, if (d) 0.3f else 0.6f) },
        Rule("surface_container_low", listOf("background", "card")) { m, _ -> lerp(m.c("background"), m.c("card"), 0.5f) },
        Rule("surface_container", listOf("card")) { m, _ -> m.c("card") },
        Rule("surface_container_high", listOf("card", "on_background")) { m, d -> lerp(m.c("card"), m.c("on_background"), if (d) 0.06f else 0.04f) },
        Rule("surface_container_highest", listOf("card", "on_background")) { m, d -> lerp(m.c("card"), m.c("on_background"), if (d) 0.10f else 0.07f) },
        Rule("inverse_surface", listOf("on_background")) { m, _ -> m.c("on_background") },
        Rule("inverse_on_surface", listOf("background")) { m, _ -> m.c("background") },
        Rule("error", listOf("danger")) { m, _ -> m.c("danger") },
        Rule("on_error", listOf("danger")) { m, _ -> on(m.c("danger")) },
        Rule("error_container", listOf("danger", "surface")) { m, d -> lerp(m.c("surface"), m.c("danger"), if (d) 0.28f else 0.15f) },
        Rule("on_error_container", listOf("danger")) { m, d -> lerp(m.c("danger"), if (d) White else Black, if (d) 0.3f else 0.4f) },
        Rule("user_bubble", listOf("surface_variant")) { m, _ -> m.c("surface_variant") },
        Rule("thinking_bg", listOf("surface_variant", "background")) { m, _ -> lerp(m.c("surface_variant"), m.c("background"), 0.45f) },
        Rule("code_text", listOf("code_bg")) { m, _ -> if (m.c("code_bg").luminance() < 0.5f) Color(0xFFE6E6E6) else Color(0xFF1F2328) },
        Rule("accent_alt", listOf("tertiary")) { m, _ -> m.c("tertiary") },
        Rule("syntax_control", listOf("syntax_keyword")) { m, _ -> m.c("syntax_keyword") },
        Rule("syntax_tag", listOf("syntax_function")) { m, _ -> m.c("syntax_function") },
        Rule("syntax_attribute", listOf("syntax_type")) { m, _ -> m.c("syntax_type") },
        Rule("border", listOf("card", "on_background")) { m, d -> lerp(m.c("card"), m.c("on_background"), if (d) 0.14f else 0.11f) },
        Rule("fill", listOf("card", "on_background")) { m, d -> lerp(m.c("card"), m.c("on_background"), if (d) 0.07f else 0.05f) },
        Rule("success_container", listOf("success", "surface")) { m, d -> lerp(m.c("surface"), m.c("success"), if (d) 0.18f else 0.12f) },
        Rule("warning_container", listOf("warning", "surface")) { m, d -> lerp(m.c("surface"), m.c("warning"), if (d) 0.18f else 0.12f) },
        Rule("danger_container", listOf("danger", "surface")) { m, d -> lerp(m.c("surface"), m.c("danger"), if (d) 0.18f else 0.12f) },
        Rule("info_container", listOf("info", "surface")) { m, d -> lerp(m.c("surface"), m.c("info"), if (d) 0.18f else 0.12f) },
        Rule("accent_indigo", listOf("info", "accent_alt")) { m, _ -> lerp(m.c("info"), m.c("accent_alt"), 0.5f) },
        Rule("accent_teal", listOf("info", "success")) { m, _ -> lerp(m.c("info"), m.c("success"), 0.45f) },
        Rule("accent_pink", listOf("danger", "accent_alt")) { m, _ -> lerp(m.c("danger"), m.c("accent_alt"), 0.4f) },
        Rule("editor_bg", listOf("code_bg")) { m, _ -> m.c("code_bg") },
        Rule("editor_text", listOf("code_text")) { m, _ -> m.c("code_text") },
        Rule("editor_panel", listOf("editor_bg", "editor_text")) { m, _ -> lerp(m.c("editor_bg"), m.c("editor_text"), 0.05f) },
        Rule("editor_line", listOf("editor_bg", "editor_text")) { m, _ -> lerp(m.c("editor_bg"), m.c("editor_text"), 0.08f) },
        Rule("editor_border", listOf("editor_bg", "editor_text")) { m, _ -> lerp(m.c("editor_bg"), m.c("editor_text"), 0.15f) },
        Rule("editor_muted", listOf("editor_bg", "editor_text")) { m, _ -> lerp(m.c("editor_bg"), m.c("editor_text"), 0.5f) },
        Rule("editor_selection", listOf("editor_bg", "primary")) { m, _ -> lerp(m.c("editor_bg"), m.c("primary"), 0.32f) },
        Rule("editor_added_bg", listOf("editor_bg", "success")) { m, _ -> lerp(m.c("editor_bg"), m.c("success"), 0.22f) },
        Rule("editor_added_text", listOf("editor_text", "success")) { m, _ -> lerp(m.c("success"), m.c("editor_text"), 0.5f) },
        Rule("editor_removed_bg", listOf("editor_bg", "danger")) { m, _ -> lerp(m.c("editor_bg"), m.c("danger"), 0.22f) },
        Rule("editor_removed_text", listOf("editor_text", "danger")) { m, _ -> lerp(m.c("danger"), m.c("editor_text"), 0.5f) },
        Rule("editor_info_bg", listOf("editor_bg", "info")) { m, _ -> lerp(m.c("editor_bg"), m.c("info"), 0.18f) },
        Rule("editor_info_text", listOf("editor_text", "info")) { m, _ -> lerp(m.c("info"), m.c("editor_text"), 0.3f) },
        Rule("terminal_bg", listOf("code_bg")) { m, _ -> m.c("code_bg") },
        Rule("terminal_fg", listOf("code_text")) { m, _ -> m.c("code_text") },
        Rule("terminal_cursor", listOf("primary")) { m, _ -> m.c("primary") },
        Rule("ansi_0", listOf("terminal_bg", "terminal_fg")) { m, _ -> lerp(m.c("terminal_bg"), m.c("terminal_fg"), 0.18f) },
        Rule("ansi_1", listOf("danger")) { m, _ -> m.c("danger") },
        Rule("ansi_2", listOf("success")) { m, _ -> m.c("success") },
        Rule("ansi_3", listOf("warning")) { m, _ -> m.c("warning") },
        Rule("ansi_4", listOf("info")) { m, _ -> m.c("info") },
        Rule("ansi_5", listOf("accent_alt")) { m, _ -> m.c("accent_alt") },
        Rule("ansi_6", listOf("accent_teal")) { m, _ -> m.c("accent_teal") },
        Rule("ansi_7", listOf("terminal_bg", "terminal_fg")) { m, _ -> lerp(m.c("terminal_fg"), m.c("terminal_bg"), 0.15f) },
        Rule("ansi_8", listOf("terminal_bg", "terminal_fg")) { m, _ -> lerp(m.c("terminal_bg"), m.c("terminal_fg"), 0.45f) },
        Rule("ansi_9", listOf("ansi_1")) { m, _ -> lerp(m.c("ansi_1"), White, 0.25f) },
        Rule("ansi_10", listOf("ansi_2")) { m, _ -> lerp(m.c("ansi_2"), White, 0.25f) },
        Rule("ansi_11", listOf("ansi_3")) { m, _ -> lerp(m.c("ansi_3"), White, 0.25f) },
        Rule("ansi_12", listOf("ansi_4")) { m, _ -> lerp(m.c("ansi_4"), White, 0.25f) },
        Rule("ansi_13", listOf("ansi_5")) { m, _ -> lerp(m.c("ansi_5"), White, 0.25f) },
        Rule("ansi_14", listOf("ansi_6")) { m, _ -> lerp(m.c("ansi_6"), White, 0.25f) },
        Rule("ansi_15", listOf("terminal_fg")) { m, _ -> m.c("terminal_fg") }
    )

    /**
     * Works out again every color that depends on one of [changed] (and was not set explicitly in [changed] itself),
     * in an order where a worked-out color can feed the next one.
     */
    fun derive(map: MutableMap<String, Long>, changed: Set<String>, dark: Boolean) {
        val touched = changed.toMutableSet()
        for (r in rules) {
            if (r.key in changed) continue
            if (r.sources.none { it in touched }) continue
            if (r.sources.any { it !in map }) continue
            map[r.key] = r.compute(map, dark).toArgb().toLong() and 0xFFFFFFFFL
            touched += r.key
        }
    }

    /** The Material color scheme of a resolved theme: slots it does not set stay at Material's own defaults. */
    fun scheme(colors: Map<String, Long>, dark: Boolean): ColorScheme {
        val b = if (dark) darkColorScheme() else lightColorScheme()
        fun c(k: String, d: Color) = colors[k]?.let { Color(it.toInt()) } ?: d
        return b.copy(
            primary = c("primary", b.primary), onPrimary = c("on_primary", b.onPrimary),
            primaryContainer = c("primary_container", b.primaryContainer), onPrimaryContainer = c("on_primary_container", b.onPrimaryContainer),
            inversePrimary = c("inverse_primary", b.inversePrimary),
            secondary = c("secondary", b.secondary), onSecondary = c("on_secondary", b.onSecondary),
            secondaryContainer = c("secondary_container", b.secondaryContainer), onSecondaryContainer = c("on_secondary_container", b.onSecondaryContainer),
            tertiary = c("tertiary", b.tertiary), onTertiary = c("on_tertiary", b.onTertiary),
            tertiaryContainer = c("tertiary_container", b.tertiaryContainer), onTertiaryContainer = c("on_tertiary_container", b.onTertiaryContainer),
            background = c("background", b.background), onBackground = c("on_background", b.onBackground),
            surface = c("surface", b.surface), onSurface = c("on_surface", b.onSurface),
            surfaceVariant = c("surface_variant", b.surfaceVariant), onSurfaceVariant = c("on_surface_variant", b.onSurfaceVariant),
            surfaceTint = Color.Transparent,
            inverseSurface = c("inverse_surface", b.inverseSurface), inverseOnSurface = c("inverse_on_surface", b.inverseOnSurface),
            error = c("error", b.error), onError = c("on_error", b.onError),
            errorContainer = c("error_container", b.errorContainer), onErrorContainer = c("on_error_container", b.onErrorContainer),
            outline = c("outline", b.outline), outlineVariant = c("outline_variant", b.outlineVariant),
            surfaceContainerLowest = c("surface_container_lowest", b.surfaceContainerLowest),
            surfaceContainerLow = c("surface_container_low", b.surfaceContainerLow),
            surfaceContainer = c("surface_container", b.surfaceContainer),
            surfaceContainerHigh = c("surface_container_high", b.surfaceContainerHigh),
            surfaceContainerHighest = c("surface_container_highest", b.surfaceContainerHighest)
        )
    }

    /** WCAG contrast ratio of two colors (1 = none, 21 = black on white). */
    fun contrast(a: Color, b: Color): Float {
        val la = a.luminance() + 0.05f
        val lb = b.luminance() + 0.05f
        return if (la > lb) la / lb else lb / la
    }

    /** Readability problems of a resolved theme, in plain words (empty = fine). */
    fun check(colors: Map<String, Long>): List<String> {
        fun c(k: String) = colors[k]?.let { Color(it.toInt()) }
        val pairs = listOf(
            Triple("on_background", "background", 4.5f), Triple("on_surface", "surface", 4.5f),
            Triple("on_surface", "card", 4.5f), Triple("on_surface_variant", "surface", 3f),
            Triple("text_secondary", "background", 3f), Triple("on_primary", "primary", 3f),
            Triple("primary", "background", 2.5f), Triple("on_surface", "user_bubble", 4.5f),
            Triple("code_text", "code_bg", 4.5f), Triple("syntax_comment", "code_bg", 2.5f),
            Triple("danger", "background", 2.5f), Triple("success", "background", 2.5f),
            Triple("editor_text", "editor_bg", 4.5f), Triple("editor_muted", "editor_bg", 2.5f),
            Triple("editor_added_text", "editor_added_bg", 4f), Triple("editor_removed_text", "editor_removed_bg", 4f),
            Triple("terminal_fg", "terminal_bg", 4.5f), Triple("on_background", "fill", 4.5f)
        )
        return pairs.mapNotNull { (fg, bg, min) ->
            val f = c(fg) ?: return@mapNotNull null
            val b = c(bg) ?: return@mapNotNull null
            val r = contrast(f, b)
            if (r < min) L.theme.appTheme.fgOnBgHasContrastValue(fg, bg, "%.1f".format(r), min) else null
        }
    }

    fun hex(argb: Long): String = "#%08X".format(argb and 0xFFFFFFFFL)

    /** "#RRGGBB", "#AARRGGBB", "RRGGBB" or "0xAARRGGBB" → ARGB, or null. */
    fun parse(text: String): Long? {
        val t = text.trim().removePrefix("#").removePrefix("0x").removePrefix("0X")
        if (!t.matches(Regex("[0-9a-fA-F]{6}|[0-9a-fA-F]{8}"))) return null
        val v = t.toLong(16)
        return if (t.length == 6) (0xFF000000L or v) else v
    }
}

/** The themes that come with the app. */
object BuiltInThemes {
    const val LIGHT_DEFAULT = "antigem_light"
    const val DARK_DEFAULT = "discord"
    /** The original AntiGem dark look (no longer the default; the id stays so a saved choice still finds it). */
    private const val ANTIGEM_DARK = "antigem_dark"

    /** How many themes at the top of each side's list are marked as recommended (the first is the default). */
    const val RECOMMENDED_COUNT = 3

    private val oneDarkSyntax = listOf(0xFFC678DD, 0xFFE5C07B, 0xFF98C379, 0xFFD19A66, 0xFF7F848E, 0xFF61AFEF, 0xFFE5C07B, 0xFFABB2BF)
    private val syntaxKeys = listOf("syntax_keyword", "syntax_type", "syntax_string", "syntax_number", "syntax_comment", "syntax_function", "syntax_annotation", "syntax_punctuation")

    /** The original AntiGem look, exactly as before themes existed (other Material slots stay at Material's defaults). */
    private fun antigem(dark: Boolean) = AppTheme(
        id = if (dark) ANTIGEM_DARK else LIGHT_DEFAULT,
        name = if (dark) L.theme.appTheme.amberNight else L.theme.appTheme.porcelain,
        dark = dark, builtIn = true,
        about = if (dark) L.theme.appTheme.antigemsOriginalWarmDarkLookWith else L.theme.appTheme.antigemsOriginalCleanLightLookWith,
        colors = buildMap {
            put("primary", 0xFFD97706); put("secondary", 0xFFB45309); put("on_primary", 0xFFFFFFFF)
            if (dark) {
                put("background", 0xFF181816); put("surface", 0xFF181816); put("on_background", 0xFFF5F5F4); put("on_surface", 0xFFF5F5F4)
                put("surface_variant", 0xFF32312D)
                put("card", 0xFF232320); put("text_secondary", 0xFFA8A29E); put("user_bubble", 0xFF32312D); put("thinking_bg", 0xFF282724)
            } else {
                put("background", 0xFFF9F9FB); put("surface", 0xFFF9F9FB); put("on_background", 0xFF1C1917); put("on_surface", 0xFF1C1917)
                put("surface_variant", 0xFFE8EAED)
                put("card", 0xFFFFFFFF); put("text_secondary", 0xFF78716C); put("user_bubble", 0xFFE8EAED); put("thinking_bg", 0xFFF1F3F5)
            }
            put("code_bg", 0xFF1E1E1C); put("code_text", 0xFFF5F5F4)
            put("success", 0xFF16A34A); put("warning", 0xFFD97706); put("danger", 0xFFDC2626); put("info", 0xFF3B82F6); put("accent_alt", 0xFF8B5CF6)
            syntaxKeys.zip(oneDarkSyntax).forEach { (k, v) -> put(k, v) }
            put("syntax_control", 0xFFC678DD); put("syntax_tag", 0xFFE06C75); put("syntax_attribute", 0xFFD19A66)
            if (dark) {
                put("border", 0xFF34332F); put("fill", 0xFF2C2C2A)
                put("success_container", 0xFF143324); put("warning_container", 0xFF451A03); put("danger_container", 0xFF381919); put("info_container", 0xFF1E2A44)
            } else {
                put("border", 0xFFE5E7EB); put("fill", 0xFFF3F4F6)
                put("success_container", 0xFFE8F5E9); put("warning_container", 0xFFFFF3E0); put("danger_container", 0xFFFEF2F2); put("info_container", 0xFFE3F2FD)
            }
            put("accent_indigo", 0xFF6366F1); put("accent_teal", 0xFF00ACC1); put("accent_pink", 0xFFEC4899)
            // the IDE's VS Code-style editor and the black terminal, as before
            put("editor_bg", 0xFF1E1E1E); put("editor_panel", 0xFF252526); put("editor_text", 0xFFD4D4D4); put("editor_muted", 0xFF888888)
            put("editor_border", 0xFF3C3C3C); put("editor_selection", 0xFF264F78); put("editor_line", 0xFF2D2D2D)
            put("editor_added_bg", 0xFF1B4728); put("editor_added_text", 0xFFB9F6CA); put("editor_removed_bg", 0xFF4B1E1E); put("editor_removed_text", 0xFFFFCDD2)
            put("editor_info_bg", 0xFF1E293B); put("editor_info_text", 0xFF90CAF9)
            put("terminal_bg", 0xFF000000); put("terminal_fg", 0xFFFFFFFF); put("terminal_cursor", 0xFFFFFFFF)
            listOf(0xFF000000, 0xFFCD0000, 0xFF00CD00, 0xFFCDCD00, 0xFF6495ED, 0xFFCD00CD, 0xFF00CDCD, 0xFFE5E5E5,
                0xFF7F7F7F, 0xFFFF0000, 0xFF00FF00, 0xFFFFFF00, 0xFF5C5CFF, 0xFFFF00FF, 0xFF00FFFF, 0xFFFFFFFF).forEachIndexed { i, v -> put("ansi_$i", v) }
        }
    )

    /** Every color set by hand (first made as a custom theme in the app, then exported). The default dark theme before Discord. */
    private fun midnightAurora() = AppTheme(
        id = "midnight_aurora", name = L.theme.appTheme.midnightAurora, dark = true, builtIn = true,
        about = L.theme.appTheme.deepInkBlueMidnightWithLuminous,
        colors = linkedMapOf(
            "primary" to 0xFFA78BFA, "on_primary" to 0xFF14102B, "primary_container" to 0xFF373256, "on_primary_container" to 0xFFC4B5FE,
            "secondary" to 0xFF7C6AE6, "on_secondary" to 0xFF111111, "secondary_container" to 0xFF2C2A52, "on_secondary_container" to 0xFFA6A0F2,
            "tertiary" to 0xFF5EEAD4, "on_tertiary" to 0xFF111111, "tertiary_container" to 0xFF28494D, "on_tertiary_container" to 0xFFA2F2E3,
            "background" to 0xFF0A0B14, "on_background" to 0xFFE8EAF6, "surface" to 0xFF0F111C, "on_surface" to 0xFFE8EAF6,
            "surface_variant" to 0xFF1C2033, "on_surface_variant" to 0xFF9AA1BF, "surface_container_lowest" to 0xFF030408,
            "surface_container_low" to 0xFF0F111D, "surface_container" to 0xFF151826, "surface_container_high" to 0xFF1F2231,
            "surface_container_highest" to 0xFF262938, "outline" to 0xFF3A4066, "outline_variant" to 0xFF23283F, "error" to 0xFFFB7185,
            "on_error" to 0xFF111111, "error_container" to 0xFF492B38, "on_error_container" to 0xFFFF9EA9, "inverse_surface" to 0xFFE8EAF6,
            "inverse_on_surface" to 0xFF0A0B14, "inverse_primary" to 0xFFA78BFA, "card" to 0xFF151826, "text_secondary" to 0xFF9AA1BF,
            "user_bubble" to 0xFF252A47, "thinking_bg" to 0xFF12152A, "code_bg" to 0xFF0C0E19, "code_text" to 0xFFD6DBF5, "success" to 0xFF4ADE80,
            "warning" to 0xFFFBBF24, "danger" to 0xFFFB7185, "info" to 0xFF60A5FA, "accent_alt" to 0xFFC084FC, "syntax_keyword" to 0xFFC4A7FF,
            "syntax_type" to 0xFF5EEAD4, "syntax_string" to 0xFF9AE6B4, "syntax_number" to 0xFFFFB86B, "syntax_comment" to 0xFF5B6285,
            "syntax_function" to 0xFF7DB5FF, "syntax_annotation" to 0xFFF4A9D8, "syntax_punctuation" to 0xFF8991B3, "syntax_control" to 0xFFC4A7FF,
            "syntax_tag" to 0xFF7DB5FF, "syntax_attribute" to 0xFF5EEAD4, "border" to 0xFF2D313F, "fill" to 0xFF212432,
            "success_container" to 0xFF1C302E, "warning_container" to 0xFF322D27, "danger_container" to 0xFF34222E, "info_container" to 0xFF1D283E,
            "accent_indigo" to 0xFF818CF8, "accent_teal" to 0xFF2DD4BF, "accent_pink" to 0xFFF472B6, "editor_bg" to 0xFF0C0E19,
            "editor_panel" to 0xFF141622, "editor_text" to 0xFFD6DBF5, "editor_muted" to 0xFF676B7E, "editor_border" to 0xFF252735,
            "editor_selection" to 0xFF373258, "editor_line" to 0xFF191B27, "editor_added_bg" to 0xFF1C3530, "editor_added_text" to 0xFF9CDEBD,
            "editor_removed_bg" to 0xFF39232F, "editor_removed_text" to 0xFFEFAABD, "editor_info_bg" to 0xFF1A253B, "editor_info_text" to 0xFF86B6FA,
            "terminal_bg" to 0xFF0C0E19, "terminal_fg" to 0xFFD6DBF5, "terminal_cursor" to 0xFFA78BFA, "ansi_0" to 0xFF2A2D3A,
            "ansi_1" to 0xFFFB7185, "ansi_2" to 0xFF4ADE80, "ansi_3" to 0xFFFBBF24, "ansi_4" to 0xFF60A5FA, "ansi_5" to 0xFFC084FC,
            "ansi_6" to 0xFF2DD4BF, "ansi_7" to 0xFFB3B8D0, "ansi_8" to 0xFF5D6173, "ansi_9" to 0xFFFF97A3, "ansi_10" to 0xFF85E7A1,
            "ansi_11" to 0xFFFDD072, "ansi_12" to 0xFF89BCFD, "ansi_13" to 0xFFCFA4FF, "ansi_14" to 0xFF79DFCF, "ansi_15" to 0xFFD6DBF5
        )
    )

    /**
     * Discord's dark look: greys sampled from the Discord app (made darker so the app's dimmed text stays readable),
     * blurple accent, yellow mentions. The colors below are set by hand; the IDE editor, the terminal and the soft
     * status fills are worked out from them.
     */
    private fun discord(): AppTheme {
        val m = mutableMapOf(
            "background" to 0xFF121214, "surface" to 0xFF1A1A1E, "card" to 0xFF222327, "surface_variant" to 0xFF26272C,
            "on_background" to 0xFFFFFFFF, "on_surface" to 0xFFFFFFFF, "on_surface_variant" to 0xFFB5B6BC, "text_secondary" to 0xFFB5B6BC,
            "primary" to 0xFF5865F2, "on_primary" to 0xFFFFFFFF, "primary_container" to 0xFF2D305E, "on_primary_container" to 0xFFE0E3FF,
            "secondary" to 0xFF4752C4, "on_secondary" to 0xFFFFFFFF, "tertiary" to 0xFF1ABC9C,
            "accent_alt" to 0xFF94A8FF, "inverse_primary" to 0xFF94A8FF,
            "success" to 0xFF23A55A, "warning" to 0xFFF0B232, "danger" to 0xFFF23F43, "info" to 0xFF00A8FC,
            // red buttons (Exit, Delete): Discord's own button red with white text. Worked out from danger, the text
            // came out black (the brighter red has more contrast with black), which looks wrong on a red button
            "error" to 0xFFDA373C, "on_error" to 0xFFFFFFFF,
            "surface_container_lowest" to 0xFF0E0E10, "surface_container_low" to 0xFF121214, "surface_container" to 0xFF222327,
            "surface_container_high" to 0xFF28292E, "surface_container_highest" to 0xFF2E2F35,
            "outline" to 0xFF4E5058, "outline_variant" to 0xFF2A2B30, "border" to 0xFF2E2F35, "fill" to 0xFF2A2B30,
            "user_bubble" to 0xFF2E2F35, "thinking_bg" to 0xFF121214, "warning_container" to 0xFF2F2A22,
            "inverse_surface" to 0xFF3E3F45, "inverse_on_surface" to 0xFFF3F3F4,
            "accent_indigo" to 0xFF7984F5, "accent_teal" to 0xFF1ABC9C, "accent_pink" to 0xFFEB459E,
            "code_bg" to 0xFF0F0F11, "code_text" to 0xFFF3F3F4,
            "syntax_keyword" to 0xFF94A8FF, "syntax_type" to 0xFF1ABC9C, "syntax_string" to 0xFF57F287, "syntax_number" to 0xFFF0B232,
            "syntax_comment" to 0xFF80848E, "syntax_function" to 0xFF00A8FC, "syntax_annotation" to 0xFFEB459E,
            "syntax_punctuation" to 0xFFC5C6CA, "syntax_tag" to 0xFFF23F43, "syntax_attribute" to 0xFFF0B232
        )
        ThemeTokens.derive(m, m.keys.toSet(), true)
        return AppTheme(
            id = "discord", name = L.theme.appTheme.discord, dark = true, builtIn = true,
            about = L.theme.appTheme.discordsDarkLookDeepGreysA, colors = m
        )
    }

    /** A full theme from a few colors; everything else is worked out ([ThemeTokens.derive]). */
    private fun seeded(
        id: String, name: String, about: String, dark: Boolean,
        bg: Long, surface: Long, card: Long, variant: Long, text: Long, muted: Long,
        primary: Long, secondary: Long, tertiary: Long, success: Long, warning: Long, danger: Long, info: Long,
        codeBg: Long, syntax: List<Long>
    ): AppTheme {
        val m = mutableMapOf(
            "background" to bg, "surface" to surface, "card" to card, "surface_variant" to variant,
            "on_background" to text, "on_surface_variant" to muted, "primary" to primary, "secondary" to secondary,
            "tertiary" to tertiary, "success" to success, "warning" to warning, "danger" to danger, "info" to info, "code_bg" to codeBg
        )
        syntaxKeys.zip(syntax).forEach { (k, v) -> m[k] = v }
        ThemeTokens.derive(m, m.keys.toSet(), dark)
        return AppTheme(id = id, name = name, dark = dark, about = about, builtIn = true, colors = m)
    }

    val all: List<AppTheme> by lazy {
        listOf(
            // light, best first: the first is the default and the first RECOMMENDED_COUNT are marked as recommended. The
            // themes with a wallpaper come right after the default (TEST)
            antigem(false),
            seeded("lavender", L.theme.appTheme.lavender, L.theme.appTheme.softLilacWithAVioletAccent, false,
                0xFFF8F6FD, 0xFFF8F6FD, 0xFFFFFFFF, 0xFFECE7F8, 0xFF241B3A, 0xFF655B7F,
                0xFF7C3AED, 0xFFA855F7, 0xFFDB2777, 0xFF15803D, 0xFFB45309, 0xFFDC2626, 0xFF2563EB,
                0xFF1E1830, listOf(0xFFD8B4FE, 0xFFFDE68A, 0xFFA7F3D0, 0xFFFDBA74, 0xFF7E7396, 0xFF93C5FD, 0xFFFDE68A, 0xFFE4DDF5)),
            // the light worlds: a wallpaper drawn behind the chat and the sidebar (ThemeExtras, ThemeArt), after the two best plain ones
            seeded("mountain_mist", L.theme.appTheme.mountainMist, L.theme.appTheme.mistyMountainRidgesUnderAPale, false,
                0xFFEEF2F6, 0xFFEEF2F6, 0xFFFFFFFF, 0xFFE0E7EE, 0xFF1E2A36, 0xFF556677,
                0xFF3B6E8F, 0xFF5B8C7A, 0xFF8A6FB0, 0xFF2F7D4F, 0xFFB7791F, 0xFFC62828, 0xFF2F6FB5,
                0xFF1B2733, listOf(0xFFC4A7E7, 0xFF8EC5E8, 0xFFB5D49A, 0xFFF4B183, 0xFF7C8B99, 0xFF9CC3E6, 0xFFF2D58A, 0xFFDCE3EA)
            ).whiteOnRedButtons().lightTerminal(),
            seeded("sunny_sky", L.theme.appTheme.sunnySky, L.theme.appTheme.aSoftBlueSkyWithAWarmSun, false,
                0xFFF2F7FC, 0xFFF2F7FC, 0xFFFFFFFF, 0xFFE3ECF6, 0xFF1C2733, 0xFF566576,
                0xFF2F7DD1, 0xFFE58E2A, 0xFF7C6FD6, 0xFF2F8A4C, 0xFFB7791F, 0xFFC62828, 0xFF2F6FB5,
                0xFF1B2430, listOf(0xFFC4A7E7, 0xFF8EC5E8, 0xFFB5D49A, 0xFFF4B183, 0xFF7C8B99, 0xFF9CC3E6, 0xFFF2D58A, 0xFFDCE3EA)
            ).whiteOnRedButtons().lightTerminal(),
            seeded("green_meadow", L.theme.appTheme.greenMeadow, L.theme.appTheme.rollingGreenHillsWithTinyFlowers, false,
                0xFFF4F8F1, 0xFFF4F8F1, 0xFFFFFFFF, 0xFFE3EDDC, 0xFF1E2A1F, 0xFF59685A,
                0xFF3F8F4F, 0xFFD08A1E, 0xFF8E6FC9, 0xFF2F8A4C, 0xFFB7791F, 0xFFC62828, 0xFF2F6FB5,
                0xFF1B261D, listOf(0xFFC4A7E7, 0xFF8EC5E8, 0xFFB5D49A, 0xFFF4B183, 0xFF7C8B99, 0xFF9CC3E6, 0xFFF2D58A, 0xFFDCE3EA)
            ).whiteOnRedButtons().lightTerminal(),
            seeded("seaside", L.theme.appTheme.seaside, L.theme.appTheme.aSandyShoreSoftWavesAndSeagulls, false,
                0xFFF3F8FA, 0xFFF3F8FA, 0xFFFFFFFF, 0xFFE0ECF1, 0xFF17262E, 0xFF536873,
                0xFF1C8FB0, 0xFFE0784A, 0xFF7C6FD6, 0xFF2F8A4C, 0xFFB7791F, 0xFFC62828, 0xFF2F6FB5,
                0xFF15232B, listOf(0xFFC4A7E7, 0xFF8EC5E8, 0xFFB5D49A, 0xFFF4B183, 0xFF7C8B99, 0xFF9CC3E6, 0xFFF2D58A, 0xFFDCE3EA)
            ).whiteOnRedButtons().lightTerminal(),
            seeded("desert_dawn", L.theme.appTheme.desertDawn, L.theme.appTheme.aBigSoftSunRisingOverSand, false,
                0xFFFBF5EE, 0xFFFBF5EE, 0xFFFFFFFF, 0xFFF1E6D8, 0xFF2B2118, 0xFF6E5E4E,
                0xFFC2652A, 0xFFB8862A, 0xFF8E6FC9, 0xFF2F8A4C, 0xFFB7791F, 0xFFC62828, 0xFF2F6FB5,
                0xFF2B2118, listOf(0xFFC4A7E7, 0xFF8EC5E8, 0xFFB5D49A, 0xFFF4B183, 0xFF7C8B99, 0xFF9CC3E6, 0xFFF2D58A, 0xFFDCE3EA)
            ).whiteOnRedButtons().lightTerminal(),
            seeded("lavender_fields", L.theme.appTheme.lavenderFields, L.theme.appTheme.rowsOfLavenderRunningToThe, false,
                0xFFF8F5FC, 0xFFF8F5FC, 0xFFFFFFFF, 0xFFECE6F6, 0xFF241D33, 0xFF625A75,
                0xFF7C5CC4, 0xFFC2588F, 0xFF3F8F7F, 0xFF2F8A4C, 0xFFB7791F, 0xFFC62828, 0xFF2F6FB5,
                0xFF211B2E, listOf(0xFFC4A7E7, 0xFF8EC5E8, 0xFFB5D49A, 0xFFF4B183, 0xFF7C8B99, 0xFF9CC3E6, 0xFFF2D58A, 0xFFDCE3EA)
            ).whiteOnRedButtons().lightTerminal(),
            seeded("autumn_leaves", L.theme.appTheme.autumnLeaves, L.theme.appTheme.aLeafyBranchFallingLeavesAnd, false,
                0xFFFBF6F0, 0xFFFBF6F0, 0xFFFFFFFF, 0xFFF2E8DC, 0xFF2A1F17, 0xFF6E5D4F,
                0xFFC0562B, 0xFFB57A1F, 0xFF8A6E3C, 0xFF2F8A4C, 0xFFB7791F, 0xFFC62828, 0xFF2F6FB5,
                0xFF2A1F17, listOf(0xFFC4A7E7, 0xFF8EC5E8, 0xFFB5D49A, 0xFFF4B183, 0xFF7C8B99, 0xFF9CC3E6, 0xFFF2D58A, 0xFFDCE3EA)
            ).whiteOnRedButtons().lightTerminal(),
            seeded("sky", L.theme.appTheme.sky, L.theme.appTheme.crispAiryLightBlue, false,
                0xFFF5F8FC, 0xFFF5F8FC, 0xFFFFFFFF, 0xFFE3EBF5, 0xFF0F1B2D, 0xFF52637A,
                0xFF2563EB, 0xFF0EA5E9, 0xFF7C3AED, 0xFF16A34A, 0xFFB45309, 0xFFDC2626, 0xFF0284C7,
                0xFF0F172A, listOf(0xFFC792EA, 0xFFFFCB6B, 0xFFA3E4A1, 0xFFF9A87A, 0xFF64748B, 0xFF82AAFF, 0xFFFFCB6B, 0xFFCBD5E1)),
            seeded("sakura", L.theme.appTheme.sakura, L.theme.appTheme.softCherryBlossomPinkWithA, false,
                0xFFFFF7F9, 0xFFFFF7F9, 0xFFFFFFFF, 0xFFFBE4EA, 0xFF3B1F2B, 0xFF7F5A68,
                0xFFDB2777, 0xFFC026D3, 0xFF7C3AED, 0xFF15803D, 0xFFB45309, 0xFFDC2626, 0xFF2563EB,
                0xFF2A1520, listOf(0xFFF472B6, 0xFFFCD34D, 0xFF86EFAC, 0xFFFDBA74, 0xFF9C7B88, 0xFF93C5FD, 0xFFFCD34D, 0xFFF3E8EE)),
            seeded("mint", L.theme.appTheme.mint, L.theme.appTheme.freshCleanLightGreen, false,
                0xFFF4FBF8, 0xFFF4FBF8, 0xFFFFFFFF, 0xFFDDF2EA, 0xFF10231B, 0xFF4B6858,
                0xFF059669, 0xFF0D9488, 0xFF7C3AED, 0xFF15803D, 0xFFB45309, 0xFFDC2626, 0xFF0369A1,
                0xFF0F1E19, listOf(0xFFC4B5FD, 0xFFFDE68A, 0xFFA7F3D0, 0xFFFDBA74, 0xFF6B8A7A, 0xFF7DD3FC, 0xFFFDE68A, 0xFFD1E7DD)),
            seeded("linen", L.theme.appTheme.linen, L.theme.appTheme.warmMinimalOffWhiteWithA, false,
                0xFFFBF8F3, 0xFFFBF8F3, 0xFFFFFFFF, 0xFFF0EBE3, 0xFF26211C, 0xFF6F6861,
                0xFFC2410C, 0xFFEA580C, 0xFF7C3AED, 0xFF15803D, 0xFFB45309, 0xFFDC2626, 0xFF1D4ED8,
                0xFF1F1B18, listOf(0xFFE4A7F0, 0xFFF2CC8F, 0xFFB7D99A, 0xFFF5A97F, 0xFF8A8078, 0xFF8FC2F0, 0xFFF2CC8F, 0xFFE6DED5)),
            seeded("paper", L.theme.appTheme.paper, L.theme.appTheme.warmSepiaPaperWithARust, false,
                0xFFF7F1E3, 0xFFF7F1E3, 0xFFFFFAEF, 0xFFECE3CE, 0xFF2B2418, 0xFF6E6250,
                0xFF9A3412, 0xFFB45309, 0xFF4D7C0F, 0xFF4D7C0F, 0xFFB45309, 0xFFB91C1C, 0xFF1D4ED8,
                0xFF2B2418, listOf(0xFFF0A6CA, 0xFFF2D58A, 0xFFB5D49A, 0xFFF4B183, 0xFF8C7F67, 0xFF9CC3E6, 0xFFF2D58A, 0xFFE8DFCC)),
            seeded("solarized_light", L.theme.appTheme.solarizedLight, L.theme.appTheme.theClassicLowGlareCreamPalette, false,
                0xFFFDF6E3, 0xFFFDF6E3, 0xFFFFFBEF, 0xFFEEE8D5, 0xFF073642, 0xFF586E75,
                0xFF268BD2, 0xFF2AA198, 0xFF6C71C4, 0xFF859900, 0xFFB58900, 0xFFDC322F, 0xFF268BD2,
                0xFF002B36, listOf(0xFF859900, 0xFFB58900, 0xFF2AA198, 0xFFD33682, 0xFF657B83, 0xFF268BD2, 0xFFCB4B16, 0xFF93A1A1)),
            // dark: the same
            discord(),
            seeded("obsidian", L.theme.appTheme.obsidian, L.theme.appTheme.refinedDeepBlackWithLayeredSurfaces, true,
                0xFF0D0E12, 0xFF0D0E12, 0xFF16181D, 0xFF1F2229, 0xFFECEDF0, 0xFF9297A3,
                0xFF8B9CFF, 0xFF6E7FF3, 0xFFC4A1FF, 0xFF4ADE80, 0xFFF5B454, 0xFFF87171, 0xFF60A5FA,
                0xFF111318, listOf(0xFFC4A1FF, 0xFF7DD3FC, 0xFF9FE2B0, 0xFFF9B98A, 0xFF5E6573, 0xFF8BB4FF, 0xFFF5D08A, 0xFFB8BDC8)),
            // the dark worlds: a wallpaper drawn behind the chat and the sidebar (ThemeExtras, ThemeArt), after the two best plain ones
            seeded("starry_night", L.theme.appTheme.starryNight, L.theme.appTheme.aNavySkyFullOfStarsWith, true,
                0xFF0B1026, 0xFF0B1026, 0xFF141B38, 0xFF1C2547, 0xFFEEF1FF, 0xFFA3ABD1,
                0xFF8EA8FF, 0xFFB69CFF, 0xFFFFD580, 0xFF5EE0A0, 0xFFFFD166, 0xFFFF6B81, 0xFF7CC4FF,
                0xFF080C1D, listOf(0xFFB69CFF, 0xFF8EC5FF, 0xFFA7F3D0, 0xFFFFD580, 0xFF6F78A3, 0xFF8EA8FF, 0xFFFFD580, 0xFFD5DAF5)
            ).whiteOnRedButtons(),
            seeded("nebula", L.theme.appTheme.nebula, L.theme.appTheme.violetAndMagentaCloudsOfGasStars, true,
                0xFF0E0A1F, 0xFF0E0A1F, 0xFF181331, 0xFF221B42, 0xFFF1ECFF, 0xFFA9A1C9,
                0xFFC084FC, 0xFFF472B6, 0xFF67E8F9, 0xFF4ADE80, 0xFFFBBF24, 0xFFFB7185, 0xFF7DD3FC,
                0xFF0A0717, listOf(0xFFF472B6, 0xFF67E8F9, 0xFFA7F3D0, 0xFFFDBA74, 0xFF7C7399, 0xFFC084FC, 0xFFFDE68A, 0xFFDDD6F3)
            ).whiteOnRedButtons(),
            seeded("moonlit_lake", L.theme.appTheme.moonlitLake, L.theme.appTheme.aFullMoonShimmeringOnAStill, true,
                0xFF0A1424, 0xFF0A1424, 0xFF122036, 0xFF1A2A44, 0xFFEAF0FA, 0xFF9AA9C0,
                0xFF93C5FD, 0xFFC4B5FD, 0xFFFDE68A, 0xFF4ADE80, 0xFFFBBF24, 0xFFFB7185, 0xFF7DD3FC,
                0xFF07101D, listOf(0xFFC4B5FD, 0xFF7DD3FC, 0xFFA7F3D0, 0xFFFDE68A, 0xFF6B7A93, 0xFF93C5FD, 0xFFFDE68A, 0xFFD5DEEB)
            ).whiteOnRedButtons(),
            seeded("ocean_dusk", L.theme.appTheme.oceanDusk, L.theme.appTheme.aSunsetGlowOverCalmWaves, true,
                0xFF0D1726, 0xFF0D1726, 0xFF14213A, 0xFF1B2C47, 0xFFE8F1FF, 0xFF9DB0C8,
                0xFF4FC3F7, 0xFFFF9E7A, 0xFFC4A1FF, 0xFF4ADE80, 0xFFFBBF24, 0xFFFB7185, 0xFF67E8F9,
                0xFF0A111D, listOf(0xFFC4A1FF, 0xFF7DD3FC, 0xFFA7F3D0, 0xFFFFB38A, 0xFF6B7F99, 0xFF4FC3F7, 0xFFFDE68A, 0xFFD3DEEC)
            ).whiteOnRedButtons(),
            seeded("firefly_forest", L.theme.appTheme.fireflyForest, L.theme.appTheme.tallTreesAndFirefliesGlowingIn, true,
                0xFF0B1610, 0xFF0B1610, 0xFF13221A, 0xFF1B2E23, 0xFFE7F3EA, 0xFF9BB3A2,
                0xFFA3E635, 0xFF4ADE80, 0xFFFDE047, 0xFF4ADE80, 0xFFFBBF24, 0xFFF87171, 0xFF7DD3FC,
                0xFF08110C, listOf(0xFFC4B5FD, 0xFFFDE047, 0xFFA3E635, 0xFFFDBA74, 0xFF6B8474, 0xFF86EFAC, 0xFFFDE68A, 0xFFD3E4D8)
            ).whiteOnRedButtons(),
            seeded("dune_night", L.theme.appTheme.duneNight, L.theme.appTheme.desertDunesUnderWarmStarsAnd, true,
                0xFF140F1F, 0xFF140F1F, 0xFF1E1730, 0xFF2A2040, 0xFFF5EEE6, 0xFFB3A69C,
                0xFFF5B971, 0xFFE88B5A, 0xFFA78BFA, 0xFF86EFAC, 0xFFFCD34D, 0xFFFB7185, 0xFF93C5FD,
                0xFF0E0A17, listOf(0xFFE88B5A, 0xFFA78BFA, 0xFFA7F3D0, 0xFFF5B971, 0xFF857A8C, 0xFF93C5FD, 0xFFFCD34D, 0xFFE6DCD3)
            ).whiteOnRedButtons(),
            seeded("neon_skyline", L.theme.appTheme.neonSkyline, L.theme.appTheme.aSynthwaveSunBehindACityOf, true,
                0xFF0F0B1E, 0xFF0F0B1E, 0xFF19132E, 0xFF241B40, 0xFFF1EDFF, 0xFFA7A0C8,
                0xFFF472B6, 0xFF22D3EE, 0xFFA78BFA, 0xFF4ADE80, 0xFFFACC15, 0xFFFB7185, 0xFF22D3EE,
                0xFF0A0715, listOf(0xFFF472B6, 0xFF22D3EE, 0xFFA7F3D0, 0xFFFACC15, 0xFF7A7399, 0xFFA78BFA, 0xFFFDBA74, 0xFFDCD6F2)
            ).whiteOnRedButtons(),
            seeded("deep_sea", L.theme.appTheme.deepSea, L.theme.appTheme.lightRaysBubblesAndKelpInThe, true,
                0xFF04161F, 0xFF04161F, 0xFF0A2230, 0xFF102D3D, 0xFFE2F5F8, 0xFF8FB3BC,
                0xFF22D3EE, 0xFF2DD4BF, 0xFFA5B4FC, 0xFF4ADE80, 0xFFFBBF24, 0xFFFB7185, 0xFF67E8F9,
                0xFF03111A, listOf(0xFFA5B4FC, 0xFF67E8F9, 0xFF86EFAC, 0xFFFDBA74, 0xFF5E8590, 0xFF22D3EE, 0xFFFDE68A, 0xFFCDE5EA)
            ).whiteOnRedButtons(),
            seeded("ember_peaks", L.theme.appTheme.emberPeaks, L.theme.appTheme.volcanicPeaksAGlowingHorizonAnd, true,
                0xFF140C0A, 0xFF140C0A, 0xFF1E1412, 0xFF2A1C18, 0xFFF6EAE4, 0xFFB59E94,
                0xFFFB923C, 0xFFF43F5E, 0xFFFBBF24, 0xFF4ADE80, 0xFFFBBF24, 0xFFF87171, 0xFF7DD3FC,
                0xFF0E0807, listOf(0xFFF43F5E, 0xFFFBBF24, 0xFFBEF264, 0xFFFB923C, 0xFF8A766E, 0xFFFDBA74, 0xFFFDE68A, 0xFFEADBD4)
            ).whiteOnRedButtons(),
            seeded("winter_night", L.theme.appTheme.winterNight, L.theme.appTheme.snowFallingOverPinesAndA, true,
                0xFF0B1220, 0xFF0B1220, 0xFF131C2E, 0xFF1B263B, 0xFFEEF3FA, 0xFF9DAAC0,
                0xFF93C5FD, 0xFFC7D2FE, 0xFFE0F2FE, 0xFF6EE7B7, 0xFFFDE68A, 0xFFFB7185, 0xFF7DD3FC,
                0xFF080E1A, listOf(0xFFC7D2FE, 0xFF7DD3FC, 0xFF6EE7B7, 0xFFFDE68A, 0xFF6C7A90, 0xFF93C5FD, 0xFFFDBA74, 0xFFDCE3EE)
            ).whiteOnRedButtons(),
            seeded("twilight_peaks", L.theme.appTheme.twilightPeaks, L.theme.appTheme.theLastPinkLightBehindPurple, true,
                0xFF120F24, 0xFF120F24, 0xFF1C1834, 0xFF262145, 0xFFF2EEFF, 0xFFA8A2C8,
                0xFFC4B5FD, 0xFFF9A8D4, 0xFFFDBA74, 0xFF6EE7B7, 0xFFFCD34D, 0xFFFB7185, 0xFF93C5FD,
                0xFF0C0A1A, listOf(0xFFF9A8D4, 0xFF93C5FD, 0xFF6EE7B7, 0xFFFDBA74, 0xFF7B7599, 0xFFC4B5FD, 0xFFFCD34D, 0xFFDDD8F0)
            ).whiteOnRedButtons(),
            midnightAurora(),
            seeded("graphite", L.theme.appTheme.graphite, L.theme.appTheme.warmCharcoalWithAGlowingAmber, true,
                0xFF121212, 0xFF121212, 0xFF1B1B1C, 0xFF262628, 0xFFEDEBE8, 0xFFA29E98,
                0xFFF0A04B, 0xFFD9822B, 0xFFB794F4, 0xFF5BD18A, 0xFFF4C152, 0xFFEF6B6B, 0xFF6CB4F2,
                0xFF161616, listOf(0xFFC678DD, 0xFFE5C07B, 0xFF98C379, 0xFFD19A66, 0xFF6B717D, 0xFF61AFEF, 0xFFE5C07B, 0xFFABB2BF)),
            seeded("midnight", L.theme.appTheme.midnight, L.theme.appTheme.pureBlackForOledScreensWith, true,
                0xFF000000, 0xFF000000, 0xFF0F1115, 0xFF1A1D24, 0xFFECEFF4, 0xFF9AA3B2,
                0xFF22D3EE, 0xFF0891B2, 0xFFA78BFA, 0xFF22C55E, 0xFFF59E0B, 0xFFF43F5E, 0xFF60A5FA,
                0xFF0A0C10, listOf(0xFFC792EA, 0xFFFFCB6B, 0xFFC3E88D, 0xFFF78C6C, 0xFF5C6370, 0xFF82AAFF, 0xFFFFCB6B, 0xFFA6ACCD)),
            seeded("high_contrast", L.theme.appTheme.highContrast, L.theme.appTheme.maximumReadabilityWhiteOnBlackWith, true,
                0xFF000000, 0xFF000000, 0xFF0D0D0D, 0xFF1F1F1F, 0xFFFFFFFF, 0xFFD4D4D4,
                0xFFFFD60A, 0xFF00E5FF, 0xFFFF6EFF, 0xFF00E676, 0xFFFFC400, 0xFFFF5252, 0xFF40C4FF,
                0xFF000000, listOf(0xFFFF6EFF, 0xFFFFD60A, 0xFF00E676, 0xFFFF9E40, 0xFFBDBDBD, 0xFF40C4FF, 0xFFFFD60A, 0xFFFFFFFF)),
            antigem(true),
            seeded("mocha", L.theme.appTheme.mocha, L.theme.appTheme.cozyPastelDarkLavenderPinkAnd, true,
                0xFF1E1E2E, 0xFF1E1E2E, 0xFF252536, 0xFF313244, 0xFFCDD6F4, 0xFFA6ADC8,
                0xFFCBA6F7, 0xFFF5C2E7, 0xFF89B4FA, 0xFFA6E3A1, 0xFFF9E2AF, 0xFFF38BA8, 0xFF89DCEB,
                0xFF181825, listOf(0xFFCBA6F7, 0xFFF9E2AF, 0xFFA6E3A1, 0xFFFAB387, 0xFF7F849C, 0xFF89B4FA, 0xFFF5C2E7, 0xFFBAC2DE)),
            seeded("neon_city", L.theme.appTheme.neonCity, L.theme.appTheme.nightTimeCityBluesWithElectric, true,
                0xFF1A1B26, 0xFF1A1B26, 0xFF1F2335, 0xFF292E42, 0xFFC0CAF5, 0xFF8B93B8,
                0xFF7AA2F7, 0xFFBB9AF7, 0xFF7DCFFF, 0xFF9ECE6A, 0xFFE0AF68, 0xFFF7768E, 0xFF7DCFFF,
                0xFF16161E, listOf(0xFFBB9AF7, 0xFF2AC3DE, 0xFF9ECE6A, 0xFFFF9E64, 0xFF6A72A0, 0xFF7AA2F7, 0xFFE0AF68, 0xFFA9B1D6)),
            seeded("aurora", L.theme.appTheme.aurora, L.theme.appTheme.northernLightsTealAndVioletOver, true,
                0xFF0B1118, 0xFF0B1118, 0xFF121A23, 0xFF1A2530, 0xFFE3ECF2, 0xFF8DA2B3,
                0xFF2DD4BF, 0xFF34D399, 0xFFA78BFA, 0xFF4ADE80, 0xFFFBBF24, 0xFFFB7185, 0xFF67E8F9,
                0xFF0A1016, listOf(0xFFA78BFA, 0xFFFDE68A, 0xFF86EFAC, 0xFFFDBA74, 0xFF5B6F80, 0xFF67E8F9, 0xFFFDE68A, 0xFFCBD9E3)),
            seeded("nord", L.theme.appTheme.nord, L.theme.appTheme.calmArcticBlueGrey, true,
                0xFF2E3440, 0xFF2E3440, 0xFF3B4252, 0xFF434C5E, 0xFFECEFF4, 0xFFA3ADC2,
                0xFF88C0D0, 0xFF81A1C1, 0xFFB48EAD, 0xFFA3BE8C, 0xFFEBCB8B, 0xFFBF616A, 0xFF5E81AC,
                0xFF272C36, listOf(0xFF81A1C1, 0xFF8FBCBB, 0xFFA3BE8C, 0xFFB48EAD, 0xFF6E7A94, 0xFF88C0D0, 0xFFD08770, 0xFFECEFF4)),
            seeded("dracula", L.theme.appTheme.dracula, L.theme.appTheme.darkPurpleWithVividPinkGreen, true,
                0xFF282A36, 0xFF282A36, 0xFF303241, 0xFF44475A, 0xFFF8F8F2, 0xFFA9ADCB,
                0xFFBD93F9, 0xFFFF79C6, 0xFF8BE9FD, 0xFF50FA7B, 0xFFFFB86C, 0xFFFF5555, 0xFF8BE9FD,
                0xFF21222C, listOf(0xFFFF79C6, 0xFF8BE9FD, 0xFFF1FA8C, 0xFFBD93F9, 0xFF7282B5, 0xFF50FA7B, 0xFFFFB86C, 0xFFF8F8F2)),
            seeded("velvet", L.theme.appTheme.velvet, L.theme.appTheme.duskyRoseAndSoftVioletOn, true,
                0xFF191724, 0xFF191724, 0xFF1F1D2E, 0xFF26233A, 0xFFE0DEF4, 0xFF9A96B5,
                0xFFEBBCBA, 0xFFC4A7E7, 0xFF9CCFD8, 0xFF95D5A7, 0xFFF6C177, 0xFFEB6F92, 0xFF9CCFD8,
                0xFF16141F, listOf(0xFFC4A7E7, 0xFF9CCFD8, 0xFFF6C177, 0xFFEBBCBA, 0xFF6E6A86, 0xFFEA9A97, 0xFFF6C177, 0xFFBDB9D6)),
            seeded("ocean", L.theme.appTheme.deepOcean, L.theme.appTheme.deepNavyWithASkyBlue, true,
                0xFF0B1426, 0xFF0B1426, 0xFF111D33, 0xFF1A2942, 0xFFE2E8F0, 0xFF94A3B8,
                0xFF38BDF8, 0xFF6366F1, 0xFFF472B6, 0xFF34D399, 0xFFFBBF24, 0xFFFB7185, 0xFF38BDF8,
                0xFF070E1C, listOf(0xFFC084FC, 0xFFFCD34D, 0xFF86EFAC, 0xFFFDBA74, 0xFF64748B, 0xFF7DD3FC, 0xFFFCD34D, 0xFFCBD5E1)),
            seeded("ember", L.theme.appTheme.ember, L.theme.appTheme.retroWarmDarkToastedBrownsWith, true,
                0xFF1D2021, 0xFF1D2021, 0xFF282828, 0xFF32302F, 0xFFEBDBB2, 0xFFA89984,
                0xFFFE8019, 0xFFFABD2F, 0xFFD3869B, 0xFFB8BB26, 0xFFFABD2F, 0xFFFB4934, 0xFF83A598,
                0xFF1A1C1D, listOf(0xFFFB4934, 0xFFFABD2F, 0xFFB8BB26, 0xFFD3869B, 0xFF928374, 0xFF8EC07C, 0xFFFE8019, 0xFFEBDBB2)),
            seeded("forest", L.theme.appTheme.forest, L.theme.appTheme.darkPineGreenWithAFresh, true,
                0xFF0F1A14, 0xFF0F1A14, 0xFF16241C, 0xFF1E3127, 0xFFE6F0E9, 0xFF9DB5A6,
                0xFF4ADE80, 0xFF2DD4BF, 0xFFFACC15, 0xFF4ADE80, 0xFFFBBF24, 0xFFF87171, 0xFF60A5FA,
                0xFF0A120E, listOf(0xFFC4B5FD, 0xFFFDE68A, 0xFFA7F3D0, 0xFFFDBA74, 0xFF6A8777, 0xFF7DD3FC, 0xFFFDE68A, 0xFFCBD5D1)),
            seeded("sunset", L.theme.appTheme.sunset, L.theme.appTheme.warmPlumDuskWithAnOrange, true,
                0xFF1C1020, 0xFF1C1020, 0xFF26162B, 0xFF342036, 0xFFF6E7EF, 0xFFC2A3B4,
                0xFFFB923C, 0xFFF472B6, 0xFFC084FC, 0xFF4ADE80, 0xFFFBBF24, 0xFFF43F5E, 0xFF818CF8,
                0xFF140A17, listOf(0xFFF472B6, 0xFFFDE047, 0xFFBEF264, 0xFFFB923C, 0xFF8A7083, 0xFF93C5FD, 0xFFFDE047, 0xFFE5D4DE)),
            seeded("solarized_dark", L.theme.appTheme.solarizedDark, L.theme.appTheme.theClassicLowGlareTealBlack, true,
                0xFF002B36, 0xFF002B36, 0xFF073642, 0xFF0B4452, 0xFFEEE8D5, 0xFF93A1A1,
                0xFF268BD2, 0xFF2AA198, 0xFF6C71C4, 0xFF859900, 0xFFB58900, 0xFFDC322F, 0xFF2AA198,
                0xFF00212B, listOf(0xFF859900, 0xFFB58900, 0xFF2AA198, 0xFFD33682, 0xFF6C8288, 0xFF268BD2, 0xFFCB4B16, 0xFF93A1A1))
        )
    }

    /** Red buttons (Exit, Delete) with white text on a deep red, whatever the theme's brighter red works out to. */
    private fun AppTheme.whiteOnRedButtons() = copy(colors = colors + mapOf("error" to 0xFFDA373C, "on_error" to 0xFFFFFFFF))

    /**
     * A light terminal, for the light themes with a wallpaper. The wallpaper shows through the terminal
     * (ThemeExtras.terminalWallpaper): over a light picture the dark terminal of the other light themes became a mid
     * grey on which neither the text nor the colored names (folders, links, programs) could be read. This one is light
     * like the chat: the theme's background and text, and the program colors are the theme's own red, green, yellow,
     * blue and teal (and a magenta), darkened until they read on that background. Bold text is drawn in the bright
     * colors (TerminalRenderer), so those are the same colors, not lighter ones; "white" is the theme's grey text.
     */
    private fun AppTheme.lightTerminal(): AppTheme {
        fun c(k: String) = Color(colors.getValue(k).toInt())
        val bg = c("background")
        val fg = c("on_background")
        fun readable(color: Color): Color {
            var out = color
            var t = 0f
            while (ThemeTokens.contrast(out, bg) < 5f && t < 1f) {
                t += 0.04f
                out = lerp(color, Color.Black, t)
            }
            return out
        }
        val red = readable(c("danger"))
        val green = readable(c("success"))
        val yellow = readable(c("warning"))
        val blue = readable(c("info"))
        val magenta = readable(Color(0xFFA626A4))
        val cyan = readable(c("accent_teal"))
        val ansi = listOf(fg, red, green, yellow, blue, magenta, cyan, readable(c("on_surface_variant")),
            lerp(fg, bg, 0.45f), red, green, yellow, blue, magenta, cyan, fg)
        val m = colors.toMutableMap()
        m["terminal_bg"] = colors.getValue("background")
        m["terminal_fg"] = colors.getValue("on_background")
        m["terminal_cursor"] = colors.getValue("primary")
        ansi.forEachIndexed { i, v -> m["ansi_$i"] = v.toArgb().toLong() and 0xFFFFFFFFL }
        return copy(colors = m)
    }

    fun default(dark: Boolean): AppTheme = all.first { it.id == if (dark) DARK_DEFAULT else LIGHT_DEFAULT }

    /**
     * A built-in theme's place among the recommended ones of its side: 0 = the default (also the top pick),
     * 1 and 2 = the next recommended ones; null when it is not one of them (or a custom theme).
     */
    fun recommendedRank(theme: AppTheme): Int? {
        if (!theme.builtIn) return null
        val i = all.filter { it.dark == theme.dark }.indexOfFirst { it.id == theme.id }
        return i.takeIf { it in 0 until RECOMMENDED_COUNT }
    }
}
