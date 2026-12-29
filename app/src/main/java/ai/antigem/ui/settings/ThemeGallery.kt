package ai.antigem.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Landscape
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.WarningAmber
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import ai.antigem.ui.drawer.FocusMenu as DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.theme.AppTheme
import ai.antigem.theme.BuiltInThemes
import ai.antigem.theme.LocalWindowColors
import ai.antigem.theme.ThemeAppearance
import ai.antigem.theme.ThemeManager
import ai.antigem.i18n.L
import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import ai.antigem.ui.settings.search.searchTarget
import ai.antigem.ui.settings.search.SearchableSetting
import ai.antigem.ui.settings.search.SettingsSearchNav
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.OutlinedTextField
import ai.antigem.ui.settings.search.searchableSetting
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.a11yMinTouchTarget
import kotlinx.coroutines.launch

/**
 * Settings → Themes: pick the light theme and the dark theme from previews of every built-in and custom theme.
 * Light / Dark / Auto (the mode cards above) decides which of the two shows.
 */
@Composable
fun ThemeGallery(
    cardBg: Color,
    themeMode: String,
    onSetThemeMode: (String) -> Unit,
    extraLayoutContent: (@Composable () -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lightId = ThemeManager.lightId
    val darkId = ThemeManager.darkId
    val custom = ThemeManager.customThemes
    val all = remember(custom) { ThemeManager.all() }
    var toDelete by remember { mutableStateOf<AppTheme?>(null) }
    var renameTarget by remember { mutableStateOf<AppTheme?>(null) }
    var favorites by remember { mutableStateOf(ThemeGalleryFavorites.load(context)) }
    var showLight by rememberSaveable { mutableStateOf(false) }
    var showDark by rememberSaveable { mutableStateOf(false) }

    // One draft for fonts and all other appearance controls so saving one never drops the other's unsaved choices.
    // Keyed by the theme id (not object identity) so renaming the active theme preserves the unsaved draft.
    val activeTheme = ThemeManager.current
    val savedAppearance = activeTheme.appearance ?: ThemeAppearance()
    var appearanceDraft by remember(activeTheme.id) { mutableStateOf(savedAppearance) }
    var showCopyDialog by remember(activeTheme.id) { mutableStateOf(false) }
    var colorEdits by remember(activeTheme.id, activeTheme.colors) { mutableStateOf(activeTheme.colors) }
    var bundles by remember { mutableStateOf(false) }
    var dark by rememberSaveable(ThemeManager.isDark) { mutableStateOf(ThemeManager.isDark) }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(ThemeFilter.ALL) }
    val target = SettingsSearchNav.target
    LaunchedEffect(target?.token) {
        if (target?.section != SettingsSection.THEMES) return@LaunchedEffect
        if (target.title == L.settings.themeBundles.exportTitle || target.title == L.settings.themeBundles.importTitle) {
            bundles = true
            return@LaunchedEffect
        }
        val match = all.firstOrNull { it.name == target.title }
        dark = when (target.title) {
            L.settings.themeGallery.darkTheme -> true
            L.settings.themeGallery.lightTheme -> false
            else -> match?.dark ?: return@LaunchedEffect
        }
        query = ""
        filter = ThemeFilter.ALL
        if (match != null) {
            if (dark) showDark = true else showLight = true
        }
    }
    val appearanceDirty = appearanceDraft != savedAppearance
    val fontsDirty = appearanceDraft.uiFont != savedAppearance.uiFont ||
        appearanceDraft.chatFont != savedAppearance.chatFont ||
        appearanceDraft.monoFont != savedAppearance.monoFont ||
        appearanceDraft.typography != savedAppearance.typography

    fun pick(t: AppTheme) {
        // a fixed mode switches to the picked theme's side so it shows at once; Auto keeps following the system
        ThemeManager.select(t, switchMode = false)
        val wantMode = if (t.dark) "DARK" else "LIGHT"
        if (themeMode != "SYSTEM" && themeMode != wantMode) onSetThemeMode(wantMode)
    }

    fun saveDraft(draft: ThemeAppearance = appearanceDraft) {
        val t = activeTheme
        if (t.builtIn) {
            showCopyDialog = true
            return
        }
        val appearance = draft.bounded().takeUnless { it.isEmpty() }
        ThemeManager.saveCustom(t.copy(colors = colorEdits, appearance = appearance))
        Toast.makeText(context, L.settings.themeAppearance.saved, Toast.LENGTH_SHORT).show()
    }

    fun toggleThemeFavorite(t: AppTheme) {
        val next = toggleFavorite(favorites, t.id)
        favorites = next
        ThemeGalleryFavorites.save(context, next)
    }

    fun createCustomCopy(name: String) {
        val t = activeTheme
        val draft = appearanceDraft.bounded()
        showCopyDialog = false
        scope.launch {
            duplicateThemeApp(t.copy(colors = colorEdits), name, draft)
                .onSuccess {
                    // The copy is not selected silently; the active built-in theme keeps its own saved look.
                    appearanceDraft = savedAppearance
                    colorEdits = activeTheme.colors
                    Toast.makeText(context, L.settings.themeFonts.copyCreated, Toast.LENGTH_SHORT).show()
                }
                .onFailure {
                    Toast.makeText(context, L.settings.themeGallery.themeDuplicateFailed, Toast.LENGTH_LONG).show()
                }
        }
    }

    fun duplicateTheme(t: AppTheme) {
        scope.launch {
            duplicateThemeApp(t, L.settings.themeFonts.copyDefaultName(t.name))
                .onSuccess {
                    Toast.makeText(context, L.settings.themeGallery.themeDuplicated, Toast.LENGTH_SHORT).show()
                }
                .onFailure {
                    Toast.makeText(context, L.settings.themeGallery.themeDuplicateFailed, Toast.LENGTH_LONG).show()
                }
        }
    }

    fun renameTheme(t: AppTheme, newName: String) {
        val updated = renameCustomTheme(t, newName) ?: return
        runCatching { ThemeManager.saveCustom(updated) }
            .onSuccess { Toast.makeText(context, L.settings.themeGallery.themeRenamed, Toast.LENGTH_SHORT).show() }
            .onFailure { Toast.makeText(context, L.settings.themeGallery.themeRenameFailed, Toast.LENGTH_LONG).show() }
    }

    val lightThemes = remember(all, favorites) { favoritesFirst(all.filter { !it.dark }, favorites) }
    val darkThemes = remember(all, favorites) { favoritesFirst(all.filter { it.dark }, favorites) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ThemeAppearanceSettings(
            cardBg = cardBg,
            theme = remember(activeTheme, colorEdits) { activeTheme.copy(colors = colorEdits) },
            appearance = appearanceDraft,
            dirty = appearanceDirty || colorEdits != activeTheme.colors,
            onDuplicate = { duplicateTheme(activeTheme) },
            onOpenBundles = { bundles = true },
            onSaveColors = { colorEdits = it },
            themeMode = themeMode,
            onSetThemeMode = onSetThemeMode,
            onPickTheme = ::pick,
            extraLayoutContent = extraLayoutContent,
            onSave = { updated ->
                val bounded = updated.bounded()
                appearanceDraft = bounded
                saveDraft(bounded)
            }
        )
        if (bundles) {
            ai.antigem.ui.drawer.FocusDialog(onDismissRequest = { bundles = false }) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ThemeBundleSettings(theme = activeTheme, cardBg = cardBg)
                }
            }
        }

        SearchableSetting(SettingsSection.THEMES, L.settings.studio.library) {
            Text(L.settings.studio.library, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }
        Row(Modifier.fillMaxWidth().background(cardBg, CircleShape).padding(4.dp)) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                SearchableSetting(SettingsSection.THEMES, L.settings.themeGallery.darkTheme,
                    hint = L.settings.themeGallery.usedInDarkModeAndBy, keywords = "colors palette night") {
                    AppearanceChoice("${L.settings.dialog.dark} (${darkThemes.size})", dark) { dark = true }
                }
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                SearchableSetting(SettingsSection.THEMES, L.settings.themeGallery.lightTheme,
                    hint = L.settings.themeGallery.usedInLightModeAndBy, keywords = "colors palette day") {
                    AppearanceChoice("${L.settings.dialog.light} (${lightThemes.size})", !dark) { dark = false }
                }
            }
        }
        OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            placeholder = { Text(L.settings.studio.searchThemes) }, shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().searchableSetting(SettingsSection.THEMES, L.settings.studio.searchThemes)
        )
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ThemeFilter.values().forEach { item ->
                val label = when (item) {
                    ThemeFilter.ALL -> L.settings.studio.filterAll
                    ThemeFilter.FAVORITES -> L.settings.studio.filterFavorites
                    ThemeFilter.CUSTOM -> L.settings.studio.filterCustom
                    ThemeFilter.BUILT_IN -> L.settings.studio.filterBuiltIn
                    ThemeFilter.WALLPAPERS -> L.settings.studio.filterWallpapers
                }
                AppearanceChoice(label, filter == item) { filter = item }
            }
        }
        val results = remember(dark, darkThemes, lightThemes, query, filter, favorites) {
            filterThemes(if (dark) darkThemes else lightThemes, query, filter, favorites)
        }
        if (results.isEmpty()) Text(L.settings.studio.noMatchingThemes, Modifier.padding(16.dp))
        else ThemeGrid(
            themes = results,
            selectedId = if (dark) darkId else lightId,
            cardBg = cardBg,
            favorites = favorites,
            showAll = if (dark) showDark else showLight,
            onToggleShowAll = { if (dark) showDark = !showDark else showLight = !showLight },
            onPick = ::pick,
            onFavorite = ::toggleThemeFavorite,
            onRename = { renameTarget = it },
            onDuplicate = ::duplicateTheme,
            onDelete = { toDelete = it }
        )

        SearchableSetting(SettingsSection.THEMES, L.settings.studio.details) {
            Text(L.settings.studio.details, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }
        ChatWallpaperCard(cardBg)
        ThemeFontSettings(
            cardBg = cardBg,
            appearance = appearanceDraft,
            dirty = fontsDirty,
            onSave = { updated ->
                val bounded = updated.bounded()
                appearanceDraft = bounded
                saveDraft(bounded)
            }
        )
        ThemePerformanceSettings()
        ThemeOverrideSettings(cardBg = cardBg)
        CompanionSettingsEntry(cardBg = cardBg)
        Text(
            L.settings.themeGallery.makeYourOwnAddTheTheme,
            fontSize = 11.5.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
        )
    }

    toDelete?.let { t ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text(L.settings.themeGallery.deleteThemeTitle(t.name)) },
            text = { Text(L.settings.themeGallery.thisCustomThemeIsRemovedIf) },
            confirmButton = {
                TextButton(onClick = {
                    if (t.id in favorites) {
                        val next = favorites - t.id
                        favorites = next
                        ThemeGalleryFavorites.save(context, next)
                    }
                    ThemeManager.deleteCustom(t.id)
                    toDelete = null
                }) { Text(L.common.delete) }
            },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text(L.common.cancel) } }
        )
    }

    renameTarget?.let { target ->
        ThemeRenameDialog(
            theme = target,
            onDismiss = { renameTarget = null },
            onRename = { newName -> renameTheme(target, newName) }
        )
    }

    if (showCopyDialog) {
        AppearanceCopyDialog(
            theme = activeTheme,
            onDismiss = { showCopyDialog = false },
            onCreate = { name -> createCustomCopy(name) }
        )
    }
}

internal enum class ThemeFilter { ALL, FAVORITES, CUSTOM, BUILT_IN, WALLPAPERS }

internal fun filterThemes(
    themes: List<AppTheme>,
    query: String,
    filter: ThemeFilter,
    favorites: Set<String>
): List<AppTheme> {
    val term = query.trim()
    return themes.filter { theme ->
        (theme.name.contains(term, true) || theme.about.contains(term, true) || theme.id.contains(term, true)) &&
            when (filter) {
                ThemeFilter.ALL -> true
                ThemeFilter.FAVORITES -> theme.id in favorites
                ThemeFilter.CUSTOM -> !theme.builtIn
                ThemeFilter.BUILT_IN -> theme.builtIn
                ThemeFilter.WALLPAPERS -> ai.antigem.theme.themeHasWallpaper(theme)
            }
    }
}

private const val COLLAPSED_THEME_LIMIT = 6

private fun collapsedThemeSlice(
    themes: List<AppTheme>,
    selectedId: String,
    favorites: Set<String>,
    limit: Int = COLLAPSED_THEME_LIMIT
): List<AppTheme> {
    if (themes.size <= limit) return themes
    val prioritized = buildList {
        themes.firstOrNull { it.id == selectedId }?.let { add(it) }
        themes.forEach { if (it.id in favorites && it.id != selectedId) add(it) }
        themes.forEach { if (it.id != selectedId && it.id !in favorites) add(it) }
    }
    return prioritized.take(limit)
}

@Composable
private fun ThemeGrid(
    themes: List<AppTheme>,
    selectedId: String,
    cardBg: Color,
    favorites: Set<String>,
    showAll: Boolean,
    onToggleShowAll: () -> Unit,
    onPick: (AppTheme) -> Unit,
    onFavorite: (AppTheme) -> Unit,
    onRename: (AppTheme) -> Unit,
    onDuplicate: (AppTheme) -> Unit,
    onDelete: (AppTheme) -> Unit
) {
    val windowColors = LocalWindowColors.current
    val canCollapse = themes.size > COLLAPSED_THEME_LIMIT
    val visibleThemes = remember(themes, selectedId, favorites, showAll) {
        if (showAll || !canCollapse) themes else collapsedThemeSlice(themes, selectedId, favorites)
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        visibleThemes.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                row.forEach { t ->
                    val itemModifier = Modifier.weight(1f)
                    key(t.id) {
                        ThemeCard(
                            t = t,
                            selected = t.id == selectedId,
                            cardBg = cardBg,
                            modifier = itemModifier,
                            onClick = { onPick(t) },
                            onDelete = if (t.builtIn) null else ({ onDelete(t) }),
                            favorite = t.id in favorites,
                            onFavorite = { onFavorite(t) },
                            onRename = if (t.builtIn) null else ({ onRename(t) }),
                            onDuplicate = { onDuplicate(t) }
                        )
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        if (canCollapse) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    onClick = onToggleShowAll,
                    shape = RoundedCornerShape(999.dp),
                    color = windowColors.surface.copy(alpha = 0.65f),
                    border = BorderStroke(0.75.dp, windowColors.border.copy(alpha = 0.25f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = if (showAll) "Show fewer" else "Show all ${themes.size} themes",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Icon(
                            imageVector = if (showAll) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * A small live preview: the theme's background, a card with text lines and a button, your bubble, and status dots.
 * Also used by the floating [ThemeQuickPanel].
 */
@Composable
internal fun ThemeCard(
    t: AppTheme,
    selected: Boolean,
    cardBg: Color,
    modifier: Modifier,
    onClick: () -> Unit,
    onDelete: (() -> Unit)?,
    favorite: Boolean = false,
    onFavorite: (() -> Unit)? = null,
    onRename: (() -> Unit)? = null,
    onDuplicate: (() -> Unit)? = null
) {
    val c = remember(t) { ThemeManager.resolvedColors(t).mapValues { Color(it.value.toInt()) } }
    fun col(k: String, d: Color = Color.Gray) = c[k] ?: d
    val accent = MaterialTheme.colorScheme.primary
    val windowColors = LocalWindowColors.current
    val shape = RoundedCornerShape(18.dp)
    val warnings = remember(t) { themeContrastWarnings(t) }
    var showWarnings by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    val hasMenu = onRename != null || onDuplicate != null || onDelete != null
    Column(
        modifier
            // a theme opened from Settings search
            .searchTarget(SettingsSection.THEMES, t.name)
            .clip(shape)
            .background(cardBg)
            .border(if (selected) 2.dp else 1.dp, if (selected) accent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f), shape)
            .clickable { onClick() }
    ) {
        // the theme's background and wallpaper thumbnail, then the sample UI on top
        Box(Modifier.fillMaxWidth().height(100.dp).background(col("background"))) {
            ThemeCardThumbnail(
                theme = t,
                baseColor = col("background"),
                modifier = Modifier.matchParentSize()
            )
            Box(Modifier.fillMaxSize().padding(8.dp)) {
                // a card with two text lines and a button
                Column(
                    Modifier.fillMaxWidth(0.62f).clip(RoundedCornerShape(10.dp)).background(col("card", col("surface"))).padding(7.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Box(Modifier.fillMaxWidth(0.8f).height(5.dp).clip(RoundedCornerShape(50)).background(col("on_background")))
                    Box(Modifier.fillMaxWidth(0.55f).height(4.dp).clip(RoundedCornerShape(50)).background(col("text_secondary", col("on_surface_variant"))))
                    Box(Modifier.width(30.dp).height(10.dp).clip(RoundedCornerShape(50)).background(col("primary")))
                }
                // your message bubble
                Box(
                    Modifier.align(Alignment.CenterEnd).width(38.dp).height(16.dp)
                        .clip(RoundedCornerShape(7.dp)).background(col("user_bubble", col("surface_variant")))
                )
                // a code strip and the status colors
                Row(Modifier.align(Alignment.BottomStart), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier.clip(RoundedCornerShape(4.dp)).background(col("code_bg")).padding(horizontal = 4.dp, vertical = 3.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        listOf("syntax_keyword", "syntax_string", "syntax_function").forEach { k ->
                            Box(Modifier.width(9.dp).height(3.dp).clip(RoundedCornerShape(50)).background(col(k)))
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                    listOf("success", "warning", "danger", "info").forEach { k ->
                        Box(Modifier.padding(end = 3.dp).size(7.dp).clip(CircleShape).background(col(k)))
                    }
                }
                Row(Modifier.align(Alignment.TopEnd), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    val badges = buildList {
                        if (BuiltInThemes.recommendedRank(t) == 0) add(Icons.Filled.Star to L.settings.themeGallery.defaultTheme)
                        if (ai.antigem.theme.themeHasWallpaper(t)) add(Icons.Filled.Landscape to L.settings.chatWallpaper.withAWallpaper)
                        if (!t.builtIn) add(Icons.Filled.Brush to L.settings.themeGallery.customTheme)
                    }
                    badges.forEach { (icon, label) ->
                        Icon(icon, label, Modifier.size(18.dp).background(accent, CircleShape).padding(3.dp),
                            tint = MaterialTheme.colorScheme.onPrimary)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                t.name,
                fontSize = 12.5.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            if (warnings.isNotEmpty()) {
                ThemeCardIconButton(
                    icon = Icons.Outlined.WarningAmber,
                    description = L.settings.themeGallery.contrastWarningCount(warnings.size),
                    tint = windowColors.warning
                ) { showWarnings = true }
            }
            if (onFavorite != null) {
                ThemeCardIconButton(
                    icon = if (favorite) Icons.Filled.Star else Icons.Outlined.StarBorder,
                    description = if (favorite) L.settings.themeGallery.removeFavorite else L.settings.themeGallery.addFavorite,
                    tint = if (favorite) accent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                ) { onFavorite() }
            }
            if (hasMenu) {
                Box {
                    ThemeCardIconButton(
                        icon = Icons.Filled.MoreVert,
                        description = L.common.more,
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    ) { menuOpen = true }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        if (onRename != null) {
                            DropdownMenuItem(
                                text = { Text(L.common.rename) },
                                onClick = {
                                    menuOpen = false
                                    onRename()
                                }
                            )
                        }
                        if (onDuplicate != null) {
                            DropdownMenuItem(
                                text = { Text(L.settings.themeGallery.duplicateTheme) },
                                onClick = {
                                    menuOpen = false
                                    onDuplicate()
                                }
                            )
                        }
                        if (onDelete != null) {
                            DropdownMenuItem(
                                text = { Text(L.common.delete) },
                                onClick = {
                                    menuOpen = false
                                    onDelete()
                                }
                            )
                        }
                    }
                }
            }
            if (selected) Icon(Icons.Filled.CheckCircle, L.common.inUse, tint = accent, modifier = Modifier.size(18.dp))
        }
    }

    if (showWarnings) {
        AlertDialog(
            onDismissRequest = { showWarnings = false },
            title = {
                Text(
                    L.settings.themeGallery.contrastWarningsTitle,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        L.settings.themeGallery.contrastWarningsHint,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                    )
                    warnings.forEach { warning ->
                        Text("• $warning", fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showWarnings = false }) { Text(L.common.close) }
            }
        )
    }
}

@Composable
private fun ThemeCardIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    tint: Color,
    onClick: () -> Unit
) {
    Box(
        Modifier
            .a11yMinTouchTarget(LocalTalkBackOn.current)
            .size(20.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = tint,
            modifier = Modifier.size(18.dp)
        )
    }
}
