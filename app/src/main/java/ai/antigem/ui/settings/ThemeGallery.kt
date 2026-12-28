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
import ai.antigem.ui.settings.search.searchableSetting
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.a11yMinTouchTarget
import kotlinx.coroutines.launch

/**
 * Settings → Themes: pick the light theme and the dark theme from previews of every built-in and custom theme.
 * Light / Dark / Auto (the mode cards above) decides which of the two shows.
 */
@Composable
fun ThemeGallery(cardBg: Color, themeMode: String, onSetThemeMode: (String) -> Unit) {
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
    var showCopyDialog by remember { mutableStateOf(false) }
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
        ThemeManager.saveCustom(t.copy(appearance = appearance))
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
            duplicateThemeApp(t, name, draft)
                .onSuccess {
                    // The copy is not selected silently; the active built-in theme keeps its own saved look.
                    appearanceDraft = savedAppearance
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
        val activeColors = remember(activeTheme) { ThemeManager.schemeOf(activeTheme) }
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(36.dp).background(activeColors.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Brush, null, tint = activeColors.onPrimaryContainer, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(10.dp))
            Text(
                L.settings.studio.activeTheme(activeTheme.name),
                modifier = Modifier.weight(1f),
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            TextButton(
                onClick = { duplicateTheme(activeTheme) },
                modifier = Modifier.searchableSetting(SettingsSection.THEMES, L.settings.studio.duplicate)
            ) { Text(L.settings.studio.duplicate) }
        }
        ThemeAppearanceSettings(
            cardBg = cardBg,
            theme = activeTheme,
            appearance = appearanceDraft,
            dirty = appearanceDirty,
            onSave = { updated ->
                val bounded = updated.bounded()
                appearanceDraft = bounded
                saveDraft(bounded)
            }
        )
        ThemeBundleSettings(theme = activeTheme, cardBg = cardBg)

        SearchableSetting(SettingsSection.THEMES, L.settings.studio.library) {
            Text(L.settings.studio.library, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }
        SearchableSetting(
            SettingsSection.THEMES, L.settings.themeGallery.lightTheme, hint = L.settings.themeGallery.usedInLightModeAndBy,
            keywords = "colors palette day"
        ) {
            GalleryHeader(L.settings.themeGallery.lightTheme, L.settings.themeGallery.usedInLightModeAndBy)
        }
        ThemeGrid(
            themes = lightThemes,
            selectedId = lightId,
            cardBg = cardBg,
            favorites = favorites,
            showAll = showLight,
            onToggleShowAll = { showLight = !showLight },
            onPick = ::pick,
            onFavorite = ::toggleThemeFavorite,
            onRename = { renameTarget = it },
            onDuplicate = ::duplicateTheme,
            onDelete = { toDelete = it }
        )
        SearchableSetting(
            SettingsSection.THEMES, L.settings.themeGallery.darkTheme, hint = L.settings.themeGallery.usedInDarkModeAndBy,
            keywords = "colors palette night"
        ) {
            GalleryHeader(L.settings.themeGallery.darkTheme, L.settings.themeGallery.usedInDarkModeAndBy)
        }
        ThemeGrid(
            themes = darkThemes,
            selectedId = darkId,
            cardBg = cardBg,
            favorites = favorites,
            showAll = showDark,
            onToggleShowAll = { showDark = !showDark },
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

@Composable
private fun GalleryHeader(title: String, hint: String) {
    Column {
        Text(title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
        Text(hint, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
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
                    Modifier.fillMaxWidth(0.72f).clip(RoundedCornerShape(8.dp)).background(col("card", col("surface"))).padding(7.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Box(Modifier.fillMaxWidth(0.8f).height(5.dp).clip(RoundedCornerShape(50)).background(col("on_background")))
                    Box(Modifier.fillMaxWidth(0.55f).height(4.dp).clip(RoundedCornerShape(50)).background(col("text_secondary", col("on_surface_variant"))))
                    Box(Modifier.width(30.dp).height(10.dp).clip(RoundedCornerShape(50)).background(col("primary")))
                }
                // your message bubble
                Box(
                    Modifier.align(Alignment.TopEnd).width(34.dp).height(14.dp)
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
                // the default theme of its side: a small star in the preview's corner (no text badge, so every card
                // keeps the same height)
                if (BuiltInThemes.recommendedRank(t) == 0) {
                    Box(
                        Modifier.align(Alignment.TopEnd).offset(x = 4.dp, y = (-4).dp).size(18.dp)
                            .clip(CircleShape).background(accent)
                            .border(1.5.dp, col("background"), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Filled.Star, L.settings.themeGallery.defaultTheme, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(11.dp))
                    }
                }
                // a theme with a wallpaper (a "world"): a small landscape in the same corner (never the default and never
                // custom, so it meets neither badge)
                if (ai.antigem.theme.themeHasWallpaper(t)) {
                    Box(
                        Modifier.align(Alignment.TopEnd).offset(x = 4.dp, y = (-4).dp).size(18.dp)
                            .clip(CircleShape).background(accent)
                            .border(1.5.dp, col("background"), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Filled.Landscape, L.settings.chatWallpaper.withAWallpaper, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(11.dp))
                    }
                }
                // a custom theme: a small brush in the same corner (a custom theme is never the default, so the two never
                // meet), instead of a "Custom" text line that made its card taller than the others
                if (!t.builtIn) {
                    Box(
                        Modifier.align(Alignment.TopEnd).offset(x = 4.dp, y = (-4).dp).size(18.dp)
                            .clip(CircleShape).background(MaterialTheme.colorScheme.tertiary)
                            .border(1.5.dp, col("background"), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Filled.Brush, L.settings.themeGallery.customTheme, tint = MaterialTheme.colorScheme.onTertiary, modifier = Modifier.size(11.dp))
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
