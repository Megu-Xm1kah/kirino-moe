package ai.antigem.ui.settings

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.layout
import kotlinx.coroutines.launch
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Button
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Compare
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.Visibility
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import ai.antigem.ui.drawer.FocusMenu as DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.ui.drawer.FocusDialog as Dialog
import androidx.compose.ui.window.DialogProperties
import ai.antigem.i18n.L
import ai.antigem.theme.AppTheme
import ai.antigem.theme.AmbientEffects
import ai.antigem.theme.BuiltInThemes
import ai.antigem.theme.ChatWallpaper
import ai.antigem.theme.LocalWindowColors
import ai.antigem.theme.SurfaceKind
import ai.antigem.theme.SurfaceMaterial
import ai.antigem.theme.SurfaceStyle
import ai.antigem.theme.SurfaceWallpaper
import ai.antigem.theme.ThemeAppearance
import ai.antigem.theme.ThemeDraftPreview
import ai.antigem.theme.PreviewScene
import ai.antigem.theme.ChatPreviewScenario
import ai.antigem.theme.toPreviewScene
import ai.antigem.theme.ThemeTypography
import ai.antigem.theme.ThemeManager
import ai.antigem.theme.fontForRole
import ai.antigem.theme.tuningForRole
import ai.antigem.theme.componentOverride
import ai.antigem.theme.WallpaperEffects
import ai.antigem.theme.WallpaperImage
import ai.antigem.theme.themeHasArt
import ai.antigem.theme.wallpaperCropGestures
import ai.antigem.ui.settings.search.SearchableSetting
import ai.antigem.ui.settings.search.searchableSetting
import ai.antigem.ui.studio.DualSidebarContainer
import ai.antigem.ui.studio.StudioDataSource
import androidx.compose.foundation.selection.selectable
import ai.antigem.ui.studio.StudioDrawerSide
import ai.antigem.ui.studio.StudioLivePreview
import kotlin.math.roundToInt

internal fun PreviewScene.inspectorSurface(): AppearanceSurface = when (this) {
    PreviewScene.CORE, PreviewScene.SIDEBAR -> AppearanceSurface.SIDEBAR
    PreviewScene.TERMINAL -> AppearanceSurface.TERMINAL
    else -> AppearanceSurface.CHAT
}

private enum class AppearanceCategory { EFFECTS, WALLPAPER, SURFACE, COLORS, FOCUS, FONTS, COMPONENTS, LAYOUT, MORE }

private fun categoryLabel(category: AppearanceCategory): String = when (category) {
    AppearanceCategory.EFFECTS -> L.settings.studio.effectsTab
    AppearanceCategory.COLORS -> L.settings.studio.paletteTab
    AppearanceCategory.FOCUS -> L.settings.studio.focusTab
    AppearanceCategory.FONTS -> L.settings.studio.fontsTab
    AppearanceCategory.WALLPAPER -> L.settings.themeAppearance.wallpaper
    AppearanceCategory.SURFACE -> L.settings.themeAppearance.surface
    AppearanceCategory.COMPONENTS -> L.settings.themeAppearance.componentTitle
    AppearanceCategory.LAYOUT -> "Layout"
    AppearanceCategory.MORE -> "More"
}

private fun categoryIcon(category: AppearanceCategory) = when (category) {
    AppearanceCategory.EFFECTS -> Icons.Outlined.AutoAwesome
    AppearanceCategory.WALLPAPER -> Icons.Outlined.Wallpaper
    AppearanceCategory.SURFACE -> Icons.Outlined.Layers
    AppearanceCategory.COLORS -> Icons.Outlined.Palette
    AppearanceCategory.FOCUS -> Icons.Outlined.BlurOn
    AppearanceCategory.FONTS -> Icons.Outlined.TextFields
    AppearanceCategory.COMPONENTS -> Icons.Outlined.Widgets
    AppearanceCategory.LAYOUT -> Icons.Outlined.DashboardCustomize
    AppearanceCategory.MORE -> Icons.Outlined.Tune
}

private fun sceneLabel(scene: PreviewScene): String = when (scene) {
    PreviewScene.CHAT -> L.settings.themeAppearance.chat
    PreviewScene.SIDEBAR -> L.settings.studio.sceneHistory
    PreviewScene.CORE -> L.settings.studio.sceneCore
    PreviewScene.SHEET -> L.settings.studio.sceneSheet
    PreviewScene.SETTINGS -> L.settings.studio.sceneSettings
    PreviewScene.TERMINAL -> L.settings.themeAppearance.terminal
    PreviewScene.DIALOG -> L.settings.studio.sceneDialog
}

private fun sceneIcon(scene: PreviewScene) = when (scene) {
    PreviewScene.CHAT -> Icons.Outlined.ChatBubbleOutline
    PreviewScene.SIDEBAR -> Icons.Outlined.History
    PreviewScene.CORE -> Icons.Outlined.Apps
    PreviewScene.SHEET -> Icons.Outlined.VerticalSplit
    PreviewScene.SETTINGS -> Icons.Outlined.Settings
    PreviewScene.TERMINAL -> Icons.Outlined.Terminal
    PreviewScene.DIALOG -> Icons.Outlined.DynamicFeed
}

private fun scopeLabel(surface: AppearanceSurface): String = when (surface) {
    AppearanceSurface.GLOBAL -> "Global"
    AppearanceSurface.CHAT -> L.settings.themeAppearance.chat
    AppearanceSurface.SIDEBAR -> L.settings.themeAppearance.sidebar
    AppearanceSurface.TERMINAL -> L.settings.themeAppearance.terminal
}

/**
 * Full-screen Theme & Appearance Studio. Renders real Kirino UI composables full-screen (backed by either
 * the rich Showcase fixture or a read-only snapshot of the user's live chat) with two detached sidebars
 * accessible by swiping from anywhere on screen: Left for scenes/themes/scopes, Right for unified inspector controls.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AppearanceEditorDialog(
    theme: AppTheme,
    initialAppearance: ThemeAppearance,
    galleryDirty: Boolean = false,
    onDismiss: () -> Unit,
    onSave: (ThemeAppearance) -> Unit,
    onSaveColors: ((Map<String, Long>) -> Unit)? = null,
    onOpenFonts: (() -> Unit)? = null,
    themeMode: String? = null,
    onSetThemeMode: ((String) -> Unit)? = null,
    onPickTheme: ((AppTheme) -> Unit)? = null,
    initialCategory: Int = 0,
    extraLayoutContent: (@Composable () -> Unit)? = null
) {
    val windowColors = LocalWindowColors.current
    val initial = remember(theme.id, initialAppearance) { initialAppearance.bounded() }
    val history = remember(theme.id, initial, theme.colors) { AppearanceUndoHistory(initial, initialColors = theme.colors) }
    var working by remember(theme.id, initial, theme.colors) { mutableStateOf(initial) }
    var surface by remember { mutableStateOf(AppearanceSurface.CHAT) }
    var category by remember {
        mutableStateOf(AppearanceCategory.entries.getOrElse(initialCategory) { AppearanceCategory.EFFECTS })
    }
    var activeSide by remember { mutableStateOf(StudioDrawerSide.NONE) }
    var chromeHidden by remember { mutableStateOf(false) }
    var cropMode by remember { mutableStateOf(false) }
    var dataSource by remember { mutableStateOf(StudioDataSource.LIVE_CHAT) }
    var themeQuery by remember { mutableStateOf("") }
    var pendingThemeSwitch by remember { mutableStateOf<AppTheme?>(null) }
    val sectionScroll = androidx.compose.runtime.key(surface, category) { rememberScrollState() }
    val leftScroll = rememberScrollState()
    var selectedComponent by remember(surface) { mutableStateOf<String?>(null) }
    var compareOriginal by remember { mutableStateOf(false) }
    var previewScene by remember { mutableStateOf(PreviewScene.CHAT) }
    var chatScenario by remember { mutableStateOf(ChatPreviewScenario.RICH) }
    var editingFonts by remember { mutableStateOf(false) }
    var workingColors by remember(theme.id, initial, theme.colors) { mutableStateOf(theme.colors) }
    val hasColorChanges = workingColors != theme.colors
    val previewTheme = remember(theme, workingColors, compareOriginal) {
        if (compareOriginal) theme else theme.copy(colors = workingColors)
    }
    var confirmDiscard by remember { mutableStateOf(false) }
    var drawnMenu by remember { mutableStateOf(false) }
    val drawnWallpapers = remember { BuiltInThemes.all.filter { themeHasArt(it.id) } }
    val hasThemeImage = theme.wallpaper == AppTheme.WALLPAPER_IMAGE
    val blurSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val localDirty = working != initial || hasColorChanges
    val canSave = localDirty || galleryDirty
    val hasAppearanceOverrides = working != working.withoutAppearanceOverrides()

    fun commitAppearance(next: ThemeAppearance, coalesceKey: String? = null) {
        val bounded = next.bounded()
        if (bounded == working) return
        val previous = StudioDraftSnapshot(working, workingColors)
        working = history.recordDraft(previous, previous.copy(appearance = bounded), coalesceKey).appearance
    }

    fun commitColors(nextColors: Map<String, Long>, coalesceKey: String?) {
        val previous = StudioDraftSnapshot(working, workingColors)
        workingColors = history.recordDraft(previous, previous.copy(colors = nextColors), coalesceKey).colors
    }

    fun commitStyle(nextStyle: SurfaceStyle, coalesceKey: String? = null) {
        commitAppearance(working.withSurfaceStyle(surface, nextStyle.bounded()), coalesceKey)
    }

    fun updateStyle(coalesceKey: String? = null, transform: (SurfaceStyle) -> SurfaceStyle) {
        commitStyle(transform(working.surfaceStyle(surface)).bounded(), coalesceKey)
    }

    fun undo() {
        history.undoDraft()?.let {
            working = it.appearance
            workingColors = it.colors
        }
    }

    fun redo() {
        history.redoDraft()?.let {
            working = it.appearance
            workingColors = it.colors
        }
    }

    fun requestClose() {
        if (cropMode) {
            cropMode = false
            return
        }
        if (activeSide != StudioDrawerSide.NONE) {
            activeSide = StudioDrawerSide.NONE
            return
        }
        if (canSave) confirmDiscard = true else onDismiss()
    }

    if (editingFonts) {
        FontEditorDialog(
            initialAppearance = working,
            galleryDirty = canSave,
            onDismiss = { editingFonts = false },
            onSave = { updated ->
                commitAppearance(updated)
                editingFonts = false
            }
        )
    }

    val style = working.surfaceStyle(surface)
    val inherited = if (surface == AppearanceSurface.GLOBAL) null else working.global
    val effective = inherited?.mergeWith(style) ?: style
    val radius = SurfaceMaterial.resolveBlurDp(effective.blurDp, effective.blurEnabled)?.value ?: 0f
    val surfaceKind = surface.toSurfaceKind()
    val draft = if (compareOriginal) initial else working
    val previewAppearance = if (surface == AppearanceSurface.GLOBAL) draft.copy(chat = null) else draft
    val displayed = resolveDisplayed(theme, previewAppearance, surfaceKind)
    val picture = displayed?.picture
    val displayedImage = displayed?.let { imageToDraw(it.picture, it.style) }
    val previewAspect = displayedImage?.let { aspectOf(it) }
    val canResetScope = !style.isEmpty()

    Dialog(
        onDismissRequest = { requestClose() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false
        )
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
                val canCrop = !compareOriginal &&
                    cropMode &&
                    previewScene.inspectorSurface().toSurfaceKind() == surfaceKind &&
                    previewAspect != null
                val cropBaseStyle = displayed?.style ?: effective
                val gestureModifier = if (canCrop) {
                    Modifier.wallpaperCropGestures(
                        imageAspect = previewAspect!!,
                        style = cropBaseStyle,
                        onChange = { updated ->
                            val localWithCrop = working.surfaceStyle(surface).copy(
                                zoom = updated.zoom,
                                offsetX = updated.offsetX,
                                offsetY = updated.offsetY
                            )
                            val next = working.withSurfaceStyle(surface, localWithCrop.bounded())
                            val bucket = System.currentTimeMillis() / 800L
                            commitAppearance(next, "crop:${surface.name}:$bucket")
                        }
                    )
                } else Modifier

                DualSidebarContainer(
                    activeSide = activeSide,
                    onActiveSideChange = { activeSide = it },
                    gesturesEnabled = !canCrop,
                    leftSidebar = {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "Studio",
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    theme.name,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = windowColors.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(windowColors.primary.copy(alpha = 0.14f))
                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                                IconButton(
                                    onClick = { activeSide = StudioDrawerSide.NONE },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Outlined.Close, null, Modifier.size(18.dp))
                                }
                            }

                            HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .verticalScroll(leftScroll),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                // Preview data source: Showcase all-elements fixture vs Live Chat read-only snapshot.
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        L.nativestudio.source,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.7.sp,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                                    )
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f))
                                            .padding(3.dp),
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        listOf(
                                            StudioDataSource.LIVE_CHAT to L.nativestudio.live,
                                            StudioDataSource.SHOWCASE to L.nativestudio.demo
                                        ).forEach { (src, label) ->
                                            val active = dataSource == src
                                            Box(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .clip(RoundedCornerShape(9.dp))
                                                    .background(if (active) windowColors.primary.copy(alpha = 0.18f) else Color.Transparent)
                                                    .selectable(active, role = androidx.compose.ui.semantics.Role.RadioButton) { dataSource = src }
                                                    .padding(vertical = 10.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    label,
                                                    fontSize = 12.sp,
                                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                                    color = if (active) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
                                                )
                                            }
                                        }
                                    }
                                }

                                // Scenes (real production composables).
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        "SCENE",
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.7.sp,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                                    )
                                    val scenes = listOf(
                                        PreviewScene.CHAT,
                                        PreviewScene.SIDEBAR,
                                        PreviewScene.SETTINGS,
                                        PreviewScene.SHEET,
                                        PreviewScene.DIALOG,
                                        PreviewScene.CORE,
                                        PreviewScene.TERMINAL
                                    )
                                    scenes.chunked(2).forEach { pair ->
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            pair.forEach { sc ->
                                                val active = previewScene == sc
                                                Surface(
                                                    onClick = {
                                                        previewScene = sc
                                                        surface = sc.inspectorSurface()
                                                        cropMode = false
                                                        activeSide = StudioDrawerSide.NONE
                                                    },
                                                    shape = RoundedCornerShape(10.dp),
                                                    color = if (active) windowColors.primary.copy(alpha = 0.16f)
                                                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f),
                                                    border = BorderStroke(
                                                        1.dp,
                                                        if (active) windowColors.primary.copy(alpha = 0.45f)
                                                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                                                    ),
                                                    modifier = Modifier.weight(1f)
                                                ) {
                                                    Row(
                                                        Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                    ) {
                                                        Icon(
                                                            sceneIcon(sc),
                                                            null,
                                                            tint = if (active) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                                                            modifier = Modifier.size(15.dp)
                                                        )
                                                        Text(
                                                            sceneLabel(sc),
                                                            fontSize = 12.sp,
                                                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                                            color = if (active) windowColors.primary else MaterialTheme.colorScheme.onSurface,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                    }
                                                }
                                            }
                                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                                        }
                                    }

                                    if (previewScene == PreviewScene.CHAT && dataSource == StudioDataSource.SHOWCASE) {
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                            verticalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            ChatPreviewScenario.entries.forEach { sc ->
                                                val label = when (sc) {
                                                    ChatPreviewScenario.RICH -> L.settings.studio.scenarioRich
                                                    ChatPreviewScenario.THINKING -> L.settings.studio.scenarioThinking
                                                    ChatPreviewScenario.TOOLS -> L.settings.studio.scenarioTools
                                                    ChatPreviewScenario.CODE -> L.settings.studio.scenarioCode
                                                    ChatPreviewScenario.CONVERSATION -> L.settings.studio.scenarioConversation
                                                }
                                                AppearanceChoice(label, chatScenario == sc) {
                                                    chatScenario = sc
                                                }
                                            }
                                        }
                                    }
                                }

                                // Edit Scope (Global / Chat / Sidebar / Terminal).
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        "EDIT SCOPE",
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.7.sp,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        AppearanceSurface.entries.forEach { sc ->
                                            ScopeChip(
                                                label = scopeLabel(sc),
                                                selected = surface == sc,
                                                hasOverrides = !working.surfaceStyle(sc).isEmpty(),
                                                onClick = {
                                                    surface = sc
                                                    previewScene = sc.toSurfaceKind().toPreviewScene()
                                                    selectedComponent = null
                                                    if (sc == AppearanceSurface.GLOBAL && category == AppearanceCategory.COMPONENTS) {
                                                        category = AppearanceCategory.EFFECTS
                                                    }
                                                }
                                            )
                                        }
                                    }
                                }

                                // Light / Dark / System mode + live theme switcher right inside Studio.
                                if (onSetThemeMode != null && themeMode != null) {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            L.settings.dialog.colorTheme.uppercase(),
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            letterSpacing = 0.7.sp,
                                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                                        )
                                        Row(
                                            Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f))
                                                .padding(3.dp),
                                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                                        ) {
                                            listOf(
                                                "SYSTEM" to L.settings.dialog.autoSystem,
                                                "LIGHT" to L.settings.dialog.light,
                                                "DARK" to L.settings.dialog.dark
                                            ).forEach { (m, label) ->
                                                val sel = themeMode.equals(m, ignoreCase = true)
                                                Box(
                                                    Modifier
                                                        .weight(1f)
                                                        .clip(RoundedCornerShape(9.dp))
                                                        .background(if (sel) windowColors.primary.copy(alpha = 0.18f) else Color.Transparent)
                                                        .clickable { onSetThemeMode(m) }
                                                        .padding(vertical = 6.dp),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Text(
                                                        label,
                                                        fontSize = 11.5.sp,
                                                        fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium,
                                                        color = if (sel) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                                                        maxLines = 1
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                if (onPickTheme != null) {
                                    val allThemes = remember(ThemeManager.customThemes) { ThemeManager.all() }
                                    val filteredThemes = remember(allThemes, themeQuery) {
                                        val q = themeQuery.trim()
                                        if (q.isEmpty()) allThemes else allThemes.filter {
                                            it.name.contains(q, ignoreCase = true) || it.id.contains(q, ignoreCase = true)
                                        }
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            L.common.themes.uppercase(),
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            letterSpacing = 0.7.sp,
                                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                                        )
                                        OutlinedTextField(
                                            value = themeQuery,
                                            onValueChange = { themeQuery = it },
                                            singleLine = true,
                                            placeholder = { Text(L.settings.studio.searchThemes, fontSize = 12.sp) },
                                            shape = RoundedCornerShape(12.dp),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        filteredThemes.forEach { t ->
                                            val isCurrent = t.id == theme.id
                                            val previewCols = remember(t) { ThemeManager.colorsOf(t) }
                                            Surface(
                                                onClick = {
                                                    if (t.id != theme.id) {
                                                        if (canSave) pendingThemeSwitch = t
                                                        else onPickTheme(t)
                                                    }
                                                },
                                                shape = RoundedCornerShape(10.dp),
                                                color = if (isCurrent) windowColors.primary.copy(alpha = 0.14f)
                                                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.04f),
                                                border = BorderStroke(
                                                    1.dp,
                                                    if (isCurrent) windowColors.primary.copy(alpha = 0.45f)
                                                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)
                                                ),
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                Row(
                                                    Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                ) {
                                                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                                        Box(Modifier.size(10.dp).clip(CircleShape).background(previewCols.background).border(0.5.dp, previewCols.onBackground.copy(alpha = 0.25f), CircleShape))
                                                        Box(Modifier.size(10.dp).clip(CircleShape).background(previewCols.primary))
                                                        Box(Modifier.size(10.dp).clip(CircleShape).background(previewCols.accentAlt))
                                                    }
                                                    Text(
                                                        t.name,
                                                        fontSize = 12.5.sp,
                                                        fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                                                        color = MaterialTheme.colorScheme.onSurface,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f)
                                                    )
                                                    Text(
                                                        if (t.dark) L.settings.dialog.dark else L.settings.dialog.light,
                                                        fontSize = 10.sp,
                                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    },
                    rightSidebar = {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "Inspector",
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f)
                                )
                                ScopeChip(
                                    label = scopeLabel(surface),
                                    selected = true,
                                    hasOverrides = canResetScope,
                                    onClick = {
                                        val entries = AppearanceSurface.entries
                                        val next = entries[(entries.indexOf(surface) + 1) % entries.size]
                                        surface = next
                                        previewScene = next.toSurfaceKind().toPreviewScene()
                                        selectedComponent = null
                                        if (next == AppearanceSurface.GLOBAL && category == AppearanceCategory.COMPONENTS) {
                                            category = AppearanceCategory.EFFECTS
                                        }
                                    }
                                )
                                Spacer(Modifier.width(4.dp))
                                IconButton(
                                    onClick = { activeSide = StudioDrawerSide.NONE },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Outlined.Close, null, Modifier.size(18.dp))
                                }
                            }

                            // Unified inspector category rail.
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val categories = AppearanceCategory.entries.filterNot {
                                    (surface == AppearanceSurface.GLOBAL && it == AppearanceCategory.COMPONENTS) ||
                                        (onSaveColors == null && it == AppearanceCategory.COLORS) ||
                                        (extraLayoutContent == null && it == AppearanceCategory.LAYOUT)
                                }
                                categories.forEach { item ->
                                    val active = category == item
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(
                                                if (active) windowColors.primary.copy(alpha = 0.15f)
                                                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f)
                                            )
                                            .border(
                                                1.dp,
                                                if (active) windowColors.primary.copy(alpha = 0.42f)
                                                else Color.Transparent,
                                                RoundedCornerShape(10.dp)
                                            )
                                            .clickable {
                                                category = item
                                                if (item == AppearanceCategory.FOCUS && previewScene == PreviewScene.TERMINAL) {
                                                    previewScene = PreviewScene.SIDEBAR
                                                    surface = AppearanceSurface.SIDEBAR
                                                }
                                                if (item == AppearanceCategory.WALLPAPER &&
                                                    previewScene.inspectorSurface().toSurfaceKind() != surfaceKind) {
                                                    previewScene = surfaceKind.toPreviewScene()
                                                }
                                            }
                                            .padding(horizontal = 9.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Icon(
                                            categoryIcon(item),
                                            null,
                                            tint = if (active) windowColors.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Text(
                                            categoryLabel(item),
                                            fontSize = 11.5.sp,
                                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                            color = if (active) windowColors.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }

                            HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .verticalScroll(sectionScroll)
                                    .padding(vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                when (category) {
                                    AppearanceCategory.COLORS -> AppearancePaletteEditor(
                                        baseTheme = theme, workingColors = workingColors, onChange = { commitColors(it, null) }
                                    )
                                    AppearanceCategory.FOCUS -> EditorCard {
                                        Surface(
                                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                                            shape = RoundedCornerShape(10.dp)
                                        ) {
                                            Row(
                                                Modifier.fillMaxWidth().padding(10.dp),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Icon(Icons.Outlined.Info, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Text(L.workspacePanel.focusNow, style = MaterialTheme.typography.labelMedium)
                                            }
                                        }
                                        OverlaySettings()
                                    }
                                    AppearanceCategory.FONTS -> EditorCard {
                                        listOf(
                                            ThemeTypography.ROLE_UI to L.settings.themeFonts.roleUi,
                                            ThemeTypography.ROLE_CHAT to L.settings.themeFonts.roleChat,
                                            ThemeTypography.ROLE_CODE to L.settings.themeFonts.roleCode
                                        ).forEach { (role, label) ->
                                            val font = working.fontForRole(role) ?: L.settings.themeFonts.inherited
                                            val tuning = working.tuningForRole(role)
                                            Text("$label · $font", style = MaterialTheme.typography.labelLarge)
                                            Text(listOfNotNull(
                                                "${((tuning.scale ?: 1f) * 100).roundToInt()}%",
                                                tuning.weight?.let { "${L.settings.themeFonts.weight} $it" },
                                                L.settings.themeFonts.italic.takeIf { tuning.italic == true },
                                                tuning.letterSpacingSp?.let { "$it sp" },
                                                tuning.lineHeightScale?.let { "$it×" }
                                            ).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                                        }
                                        Button(
                                            onClick = { if (onOpenFonts == null) editingFonts = true else onOpenFonts() },
                                            modifier = Modifier.searchableSetting(SettingsSection.THEMES, L.settings.themeFonts.openEditor)
                                        ) { Text(L.settings.themeFonts.openEditor) }
                                    }
                                    AppearanceCategory.LAYOUT -> {
                                        extraLayoutContent?.invoke()
                                    }
                                    AppearanceCategory.MORE -> {
                                        ThemePerformanceSettings()
                                        ThemeOverrideSettings(cardBg = MaterialTheme.colorScheme.surfaceContainerLow)
                                        ThemeBundleSettings(theme = previewTheme, cardBg = MaterialTheme.colorScheme.surfaceContainerLow)
                                    }
                                    AppearanceCategory.EFFECTS -> {
                                        SearchableSetting(
                                            SettingsSection.THEMES,
                                            L.settings.themeAppearance.blur,
                                            hint = L.settings.themeAppearance.blurHint,
                                            keywords = "material blur glass backdrop toggle enable disable"
                                        ) {
                                            EditorCard {
                                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    Text(L.settings.themeAppearance.blur, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                                    TriStateChoices(
                                                        value = style.blurEnabled,
                                                        inheritLabel = L.settings.themeAppearance.inherited
                                                    ) { enabled -> updateStyle { it.copy(blurEnabled = enabled) } }
                                                }
                                                SearchableSetting(SettingsSection.THEMES, L.settings.studio.radius) {
                                                    AppearanceSlider(
                                                        title = L.settings.studio.radius,
                                                        value = style.blurDp,
                                                        inheritedValue = radius,
                                                        range = SurfaceStyle.BLUR_DP_MIN..SurfaceStyle.BLUR_DP_MAX,
                                                        format = { L.settings.themeAppearance.valueDp(round1(it)) },
                                                        numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.DP),
                                                        inheritedDisplay = L.settings.themeAppearance.valueDp(round1(radius)),
                                                        enabled = blurSupported && effective.blurEnabled != false,
                                                        onChange = { value -> updateStyle("slider:${surface.name}:blurDp") { it.copy(blurDp = value) } },
                                                        onClear = { updateStyle { it.copy(blurDp = null) } },
                                                        onChangeFinished = { history.endCoalescing() }
                                                    )
                                                }
                                                if (!blurSupported) {
                                                    Text(
                                                        L.settings.themeAppearance.blurUnsupported,
                                                        fontSize = 11.5.sp,
                                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                                                    )
                                                }
                                            }
                                        }

                                        SearchableSetting(
                                            SettingsSection.THEMES,
                                            L.settings.themeAppearance.ambient,
                                            hint = L.settings.themeAppearance.ambientHint,
                                            keywords = "ambient stars dust sparkles aurora fireflies rain grid effect toggle enable disable"
                                        ) {
                                            AmbientCard(theme, working, surface, style, ::updateStyle) {
                                                history.endCoalescing()
                                            }
                                        }

                                        if (surface == AppearanceSurface.GLOBAL || surface == AppearanceSurface.CHAT) {
                                            SheetSection(
                                                L.settings.themeAppearance.chatStyleTitle,
                                                L.settings.themeAppearance.chatStyleHint
                                            ) {
                                                SearchableSetting(
                                                    SettingsSection.THEMES,
                                                    L.settings.themeAppearance.density,
                                                    hint = L.settings.themeAppearance.densityHint,
                                                    keywords = "chat spacing compact normal cozy density"
                                                ) {
                                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                        Text(
                                                            L.settings.themeAppearance.density,
                                                            fontSize = 13.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = MaterialTheme.colorScheme.onSurface
                                                        )
                                                        FlowRow(
                                                            modifier = Modifier.fillMaxWidth(),
                                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                                        ) {
                                                            AppearanceChoice(L.settings.themeAppearance.inherited, working.density == null) {
                                                                commitAppearance(working.copy(density = null))
                                                            }
                                                            AppearanceChoice(L.settings.themeAppearance.densityCompact, working.density == "compact") {
                                                                commitAppearance(working.copy(density = "compact"))
                                                            }
                                                            AppearanceChoice(L.settings.themeAppearance.densityNormal, working.density == "normal") {
                                                                commitAppearance(working.copy(density = "normal"))
                                                            }
                                                            AppearanceChoice(L.settings.themeAppearance.densityCozy, working.density == "cozy") {
                                                                commitAppearance(working.copy(density = "cozy"))
                                                            }
                                                        }
                                                    }
                                                }
                                                SearchableSetting(
                                                    SettingsSection.THEMES,
                                                    L.settings.themeAppearance.bubbles,
                                                    hint = L.settings.themeAppearance.bubblesHint,
                                                    keywords = "chat bubbles style solid glass outlined gradient"
                                                ) {
                                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                        Text(
                                                            L.settings.themeAppearance.bubbles,
                                                            fontSize = 13.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = MaterialTheme.colorScheme.onSurface
                                                        )
                                                        FlowRow(
                                                            modifier = Modifier.fillMaxWidth(),
                                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                                        ) {
                                                            AppearanceChoice(L.settings.themeAppearance.inherited, working.bubbleStyle == null) {
                                                                commitAppearance(working.copy(bubbleStyle = null))
                                                            }
                                                            AppearanceChoice(L.settings.themeAppearance.bubbleSolid, working.bubbleStyle == "solid") {
                                                                commitAppearance(working.copy(bubbleStyle = "solid"))
                                                            }
                                                            AppearanceChoice(L.settings.themeAppearance.bubbleGlass, working.bubbleStyle == "glass") {
                                                                commitAppearance(working.copy(bubbleStyle = "glass"))
                                                            }
                                                            AppearanceChoice(L.settings.themeAppearance.bubbleOutlined, working.bubbleStyle == "outlined") {
                                                                commitAppearance(working.copy(bubbleStyle = "outlined"))
                                                            }
                                                            AppearanceChoice(L.settings.themeAppearance.bubbleGradient, working.bubbleStyle == "gradient") {
                                                                commitAppearance(working.copy(bubbleStyle = "gradient"))
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    AppearanceCategory.WALLPAPER -> {
                                        if (previewAspect != null) {
                                            OutlinedButton(
                                                onClick = {
                                                    previewScene = surfaceKind.toPreviewScene()
                                                    cropMode = true
                                                    activeSide = StudioDrawerSide.NONE
                                                },
                                                shape = RoundedCornerShape(10.dp),
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                Icon(Icons.Outlined.Crop, null, Modifier.size(16.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("Crop wallpaper on live canvas", fontSize = 12.5.sp)
                                            }
                                        }
                                        ChatWallpaperCard(MaterialTheme.colorScheme.surfaceContainerLow)
                                        SearchableSetting(
                                            SettingsSection.THEMES,
                                            L.settings.themeAppearance.wallpaper,
                                            hint = L.settings.themeAppearance.wallpaperHint,
                                            keywords = "background image drawn none inherit surface"
                                        ) {
                                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Text(
                                                    L.settings.themeAppearance.wallpaper,
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                                val drawnId = style.wallpaper
                                                    ?.takeIf { it.startsWith(AppTheme.WALLPAPER_ART) }
                                                    ?.removePrefix(AppTheme.WALLPAPER_ART)
                                                    ?.takeIf { themeHasArt(it) }
                                                val drawnName = drawnId?.let { id -> drawnWallpapers.firstOrNull { it.id == id }?.name ?: id }
                                                FlowRow(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    AppearanceChoice(L.settings.themeAppearance.inherited, style.wallpaper == null) {
                                                        updateStyle { it.copy(wallpaper = null) }
                                                    }
                                                    AppearanceChoice(L.settings.themeAppearance.none, style.wallpaper == SurfaceStyle.WALLPAPER_NONE) {
                                                        updateStyle { it.copy(wallpaper = SurfaceStyle.WALLPAPER_NONE) }
                                                    }
                                                    AppearanceChoice(
                                                        L.settings.themeAppearance.themeImage,
                                                        style.wallpaper == AppTheme.WALLPAPER_IMAGE,
                                                        enabled = hasThemeImage
                                                    ) {
                                                        updateStyle { it.copy(wallpaper = AppTheme.WALLPAPER_IMAGE) }
                                                    }
                                                }
                                                Box {
                                                    OutlinedButton(
                                                        onClick = { drawnMenu = true },
                                                        shape = RoundedCornerShape(10.dp)
                                                    ) {
                                                        Text(
                                                            if (drawnName != null) L.settings.themeAppearance.drawnWallpaperValue(drawnName)
                                                            else L.settings.themeAppearance.drawnWallpaper,
                                                            fontSize = 12.5.sp
                                                        )
                                                    }
                                                    DropdownMenu(expanded = drawnMenu, onDismissRequest = { drawnMenu = false }) {
                                                        drawnWallpapers.forEach { wallpaper ->
                                                            DropdownMenuItem(
                                                                text = { Text(wallpaper.name) },
                                                                onClick = {
                                                                    updateStyle { it.copy(wallpaper = AppTheme.WALLPAPER_ART + wallpaper.id) }
                                                                    drawnMenu = false
                                                                }
                                                            )
                                                        }
                                                    }
                                                }
                                                if (!hasThemeImage) {
                                                    Text(
                                                        L.settings.themeAppearance.themeImageUnavailable,
                                                        fontSize = 11.5.sp,
                                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                                                    )
                                                }
                                            }
                                        }

                                        SearchableSetting(
                                            SettingsSection.THEMES,
                                            L.settings.themeAppearance.fade,
                                            hint = L.settings.themeAppearance.fadeHint,
                                            keywords = "wallpaper cover opacity fade"
                                        ) {
                                            AppearanceSlider(
                                                title = L.settings.themeAppearance.fade,
                                                value = style.fade,
                                                inheritedValue = 0.5f,
                                                range = SurfaceStyle.FADE_MIN..SurfaceStyle.FADE_MAX,
                                                format = { L.settings.themeAppearance.valuePercent((it * 100).roundToInt()) },
                                                numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.PERCENT),
                                                onChange = { value -> updateStyle("slider:${surface.name}:fade") { it.copy(fade = value) } },
                                                onClear = { updateStyle { it.copy(fade = null) } },
                                                onChangeFinished = { history.endCoalescing() }
                                            )
                                        }
                                        SearchableSetting(
                                            SettingsSection.THEMES,
                                            L.settings.themeAppearance.zoom,
                                            hint = L.settings.themeAppearance.zoomHint,
                                            keywords = "scale picture wallpaper zoom"
                                        ) {
                                            AppearanceSlider(
                                                title = L.settings.themeAppearance.zoom,
                                                value = style.zoom,
                                                inheritedValue = 1f,
                                                range = SurfaceStyle.ZOOM_MIN..SurfaceStyle.ZOOM_MAX,
                                                format = { L.settings.themeAppearance.valueZoom(round1(it)) },
                                                numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.ZOOM),
                                                onChange = { value -> updateStyle("slider:${surface.name}:zoom") { it.copy(zoom = value) } },
                                                onClear = { updateStyle { it.copy(zoom = null) } },
                                                onChangeFinished = { history.endCoalescing() }
                                            )
                                        }
                                        SearchableSetting(
                                            SettingsSection.THEMES,
                                            L.settings.themeAppearance.vignette,
                                            hint = L.settings.themeAppearance.vignetteHint,
                                            keywords = "edges dark vignette"
                                        ) {
                                            AppearanceSlider(
                                                title = L.settings.themeAppearance.vignette,
                                                value = style.vignette,
                                                inheritedValue = 0f,
                                                range = SurfaceStyle.VIGNETTE_MIN..SurfaceStyle.VIGNETTE_MAX,
                                                format = { L.settings.themeAppearance.valuePercent((it * 100).roundToInt()) },
                                                numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.PERCENT),
                                                onChange = { value -> updateStyle("slider:${surface.name}:vignette") { it.copy(vignette = value) } },
                                                onClear = { updateStyle { it.copy(vignette = null) } },
                                                onChangeFinished = { history.endCoalescing() }
                                            )
                                        }
                                        SearchableSetting(
                                            SettingsSection.THEMES,
                                            L.settings.themeAppearance.offsetX,
                                            hint = L.settings.themeAppearance.offsetXHint,
                                            keywords = "horizontal offset pan focus"
                                        ) {
                                            AppearanceSlider(
                                                title = L.settings.themeAppearance.offsetX,
                                                value = style.offsetX,
                                                inheritedValue = 0f,
                                                range = SurfaceStyle.OFFSET_MIN..SurfaceStyle.OFFSET_MAX,
                                                format = { L.settings.themeAppearance.valueNumber(round2(it)) },
                                                numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.NUMBER, signed = true),
                                                onChange = { value -> updateStyle("slider:${surface.name}:offsetX") { it.copy(offsetX = value) } },
                                                onClear = { updateStyle { it.copy(offsetX = null) } },
                                                onChangeFinished = { history.endCoalescing() }
                                            )
                                        }
                                        SearchableSetting(
                                            SettingsSection.THEMES,
                                            L.settings.themeAppearance.offsetY,
                                            hint = L.settings.themeAppearance.offsetYHint,
                                            keywords = "vertical offset pan focus"
                                        ) {
                                            AppearanceSlider(
                                                title = L.settings.themeAppearance.offsetY,
                                                value = style.offsetY,
                                                inheritedValue = 0f,
                                                range = SurfaceStyle.OFFSET_MIN..SurfaceStyle.OFFSET_MAX,
                                                format = { L.settings.themeAppearance.valueNumber(round2(it)) },
                                                numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.NUMBER, signed = true),
                                                onChange = { value -> updateStyle("slider:${surface.name}:offsetY") { it.copy(offsetY = value) } },
                                                onClear = { updateStyle { it.copy(offsetY = null) } },
                                                onChangeFinished = { history.endCoalescing() }
                                            )
                                        }

                                        if (picture != null) {
                                            SheetSection(
                                                L.settings.themeAppearance.pictureAdjustments,
                                                L.settings.themeAppearance.pictureAdjustmentsHint
                                            ) {
                                                SearchableSetting(
                                                    SettingsSection.THEMES,
                                                    L.settings.themeAppearance.wallpaperBlur,
                                                    hint = L.settings.themeAppearance.wallpaperBlurHint,
                                                    keywords = "picture wallpaper blur soft background"
                                                ) {
                                                    AppearanceSlider(
                                                        title = L.settings.themeAppearance.wallpaperBlur,
                                                        value = style.wallpaperBlurDp,
                                                        inheritedValue = 0f,
                                                        range = SurfaceStyle.WALLPAPER_BLUR_DP_MIN..SurfaceStyle.WALLPAPER_BLUR_DP_MAX,
                                                        format = { L.settings.themeAppearance.valueDp(round1(it)) },
                                                        numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.DP),
                                                        onChange = { value -> updateStyle("slider:${surface.name}:wallpaperBlurDp") { it.copy(wallpaperBlurDp = value) } },
                                                        onClear = { updateStyle { it.copy(wallpaperBlurDp = null) } },
                                                        onChangeFinished = { history.endCoalescing() }
                                                    )
                                                }
                                                SearchableSetting(
                                                    SettingsSection.THEMES,
                                                    L.settings.themeAppearance.brightness,
                                                    hint = L.settings.themeAppearance.brightnessHint,
                                                    keywords = "picture wallpaper brightness light dark"
                                                ) {
                                                    AppearanceSlider(
                                                        title = L.settings.themeAppearance.brightness,
                                                        value = style.brightness,
                                                        inheritedValue = 1f,
                                                        range = SurfaceStyle.BRIGHTNESS_MIN..SurfaceStyle.BRIGHTNESS_MAX,
                                                        format = { L.settings.themeAppearance.valuePercent((it * 100).roundToInt()) },
                                                        numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.PERCENT),
                                                        onChange = { value -> updateStyle("slider:${surface.name}:brightness") { it.copy(brightness = value) } },
                                                        onClear = { updateStyle { it.copy(brightness = null) } },
                                                        onChangeFinished = { history.endCoalescing() }
                                                    )
                                                }
                                                SearchableSetting(
                                                    SettingsSection.THEMES,
                                                    L.settings.themeAppearance.saturation,
                                                    hint = L.settings.themeAppearance.saturationHint,
                                                    keywords = "picture wallpaper saturation color vivid muted"
                                                ) {
                                                    AppearanceSlider(
                                                        title = L.settings.themeAppearance.saturation,
                                                        value = style.saturation,
                                                        inheritedValue = 1f,
                                                        range = SurfaceStyle.SATURATION_MIN..SurfaceStyle.SATURATION_MAX,
                                                        format = { L.settings.themeAppearance.valuePercent((it * 100).roundToInt()) },
                                                        numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.PERCENT),
                                                        onChange = { value -> updateStyle("slider:${surface.name}:saturation") { it.copy(saturation = value) } },
                                                        onClear = { updateStyle { it.copy(saturation = null) } },
                                                        onChangeFinished = { history.endCoalescing() }
                                                    )
                                                }
                                                SearchableSetting(
                                                    SettingsSection.THEMES,
                                                    L.settings.themeAppearance.dim,
                                                    hint = L.settings.themeAppearance.dimHint,
                                                    keywords = "picture wallpaper dim darken shade"
                                                ) {
                                                    AppearanceSlider(
                                                        title = L.settings.themeAppearance.dim,
                                                        value = style.dim,
                                                        inheritedValue = 0f,
                                                        range = SurfaceStyle.DIM_MIN..SurfaceStyle.DIM_MAX,
                                                        format = { L.settings.themeAppearance.valuePercent((it * 100).roundToInt()) },
                                                        numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.PERCENT),
                                                        onChange = { value -> updateStyle("slider:${surface.name}:dim") { it.copy(dim = value) } },
                                                        onClear = { updateStyle { it.copy(dim = null) } },
                                                        onChangeFinished = { history.endCoalescing() }
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    AppearanceCategory.SURFACE -> {
                                        SearchableSetting(SettingsSection.THEMES, L.settings.studio.materialLooks) {
                                            EditorCard {
                                                Text(L.settings.studio.materialLooks, fontWeight = FontWeight.Bold)
                                                StudioRail {
                                                    SearchableSetting(SettingsSection.THEMES, L.settings.studio.glassLook) {
                                                        AppearanceChoice(L.settings.studio.glassLook, false) {
                                                            updateStyle { it.copy(opacity = 0.66f, blurEnabled = true, blurDp = 18f,
                                                                borderDp = 1f, borderOpacity = 0.32f, cornerDp = 22f) }
                                                        }
                                                    }
                                                    SearchableSetting(SettingsSection.THEMES, L.settings.studio.inkLook) {
                                                        AppearanceChoice(L.settings.studio.inkLook, false) {
                                                            updateStyle { it.copy(opacity = 1f, blurEnabled = false, borderDp = 0f, cornerDp = 6f) }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        if (surface != AppearanceSurface.TERMINAL) {
                                            SheetSection(
                                                L.settings.themeAppearance.materialTitle,
                                                L.settings.themeAppearance.materialHint
                                            ) {
                                                AppearanceMaterialSliders(
                                                    style = style,
                                                    effectiveStyle = inherited,
                                                    prefix = surface.name,
                                                    blurSupported = blurSupported,
                                                    showBlur = false,
                                                    onStyleUpdate = { coalesceKey, transform -> updateStyle(coalesceKey, transform) },
                                                    onCoalesceFinished = { history.endCoalescing() }
                                                )
                                            }
                                            SheetSection(
                                                L.settings.themeAppearance.borderStyleTitle,
                                                L.settings.themeAppearance.borderStyleHint
                                            ) {
                                                if (style.borderDp == 0f) {
                                                    Text(
                                                        L.settings.themeAppearance.borderWidthZeroHint,
                                                        fontSize = 11.5.sp,
                                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                                                    )
                                                }
                                                AppearanceBorderControls(
                                                    style = style,
                                                    effectiveStyle = inherited,
                                                    prefix = surface.name,
                                                    onStyleUpdate = { coalesceKey, transform -> updateStyle(coalesceKey, transform) },
                                                    onCoalesceFinished = { history.endCoalescing() }
                                                )
                                            }
                                        }
                                        SheetSection(
                                            L.settings.themeAppearance.tintTitle,
                                            L.settings.themeAppearance.tintHint
                                        ) {
                                            AppearanceTintControls(
                                                style = style,
                                                effectiveStyle = inherited,
                                                prefix = surface.name,
                                                onStyleUpdate = { coalesceKey, transform -> updateStyle(coalesceKey, transform) },
                                                onCoalesceFinished = { history.endCoalescing() }
                                            )
                                        }
                                    }

                                    AppearanceCategory.COMPONENTS -> {
                                        AppearanceComponentSection(
                                            surface = surface,
                                            appearance = working,
                                            selectedKey = selectedComponent,
                                            onSelect = { selectedComponent = it },
                                            onStyleUpdate = { componentKey, coalesceKey, transform ->
                                                val raw = working.componentOverride(componentKey) ?: SurfaceStyle()
                                                val updated = working.withComponentOverride(componentKey, transform(raw))
                                                commitAppearance(updated, coalesceKey)
                                            },
                                            onClear = { componentKey ->
                                                commitAppearance(working.withComponentOverride(componentKey, null))
                                            },
                                            onCoalesceFinished = { history.endCoalescing() },
                                            blurSupported = blurSupported
                                        )
                                    }
                                }
                            }

                            HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    L.settings.studio.scopeReset,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (canResetScope) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f),
                                    modifier = Modifier
                                        .searchableSetting(SettingsSection.THEMES, L.settings.studio.scopeReset)
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(enabled = canResetScope) {
                                            commitAppearance(working.withSurfaceStyle(surface, null))
                                        }
                                        .padding(horizontal = 8.dp, vertical = 5.dp)
                                )
                                Text(
                                    L.settings.themeAppearance.resetOverrides,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (hasAppearanceOverrides) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(enabled = hasAppearanceOverrides) {
                                            commitAppearance(working.withoutAppearanceOverrides())
                                        }
                                        .searchableSetting(
                                            SettingsSection.THEMES,
                                            L.settings.themeAppearance.resetOverrides,
                                            hint = L.settings.themeAppearance.resetHint,
                                            keywords = "reset clear appearance overrides"
                                        )
                                        .padding(horizontal = 8.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }
                ) {
                    // Full-viewport real Kirino UI canvas!
                    Box(Modifier.fillMaxSize().clipToBounds()) {
                        StudioLivePreview(
                            theme = previewTheme,
                            appearance = previewAppearance,
                            scene = previewScene,
                            scenario = chatScenario,
                            dataSource = dataSource,
                            interactive = !compareOriginal && !canCrop,
                            modifier = Modifier.fillMaxSize().then(gestureModifier)
                        )

                        // Floating compact top bar (hideable for 100% unobstructed UI inspection).
                        if (canCrop) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f),
                                border = BorderStroke(1.dp, windowColors.primary.copy(alpha = 0.45f)),
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = 10.dp)
                            ) {
                                Row(
                                    Modifier.padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        "Drag or pinch to crop wallpaper",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Button(
                                        onClick = {
                                            cropMode = false
                                            activeSide = StudioDrawerSide.RIGHT
                                        },
                                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                        modifier = Modifier.height(30.dp)
                                    ) {
                                        Text("Done", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        } else if (chromeHidden) {
                            Row(
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Surface(
                                    onClick = { activeSide = StudioDrawerSide.LEFT },
                                    shape = RoundedCornerShape(999.dp),
                                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f))
                                ) {
                                    Row(
                                        Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Icon(Icons.Outlined.Layers, null, Modifier.size(14.dp))
                                        Text(sceneLabel(previewScene), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Surface(
                                        onClick = { chromeHidden = false },
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f))
                                    ) {
                                        Icon(Icons.Outlined.Visibility, null, Modifier.padding(7.dp).size(15.dp))
                                    }
                                    Surface(
                                        onClick = { activeSide = StudioDrawerSide.RIGHT },
                                        shape = RoundedCornerShape(999.dp),
                                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f))
                                    ) {
                                        Row(
                                            Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            Icon(Icons.Outlined.Tune, null, Modifier.size(14.dp))
                                            Text("Edit", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.84f))
                                    .border(
                                        1.dp,
                                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.11f),
                                        RoundedCornerShape(18.dp)
                                    )
                                    .padding(horizontal = 2.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(onClick = { requestClose() }, modifier = Modifier.size(36.dp)) {
                                    Icon(Icons.Outlined.Close, L.settings.themeAppearance.closeEditor, modifier = Modifier.size(18.dp))
                                }
                                Surface(
                                    onClick = { activeSide = StudioDrawerSide.LEFT },
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Row(
                                        Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Icon(sceneIcon(previewScene), null, tint = windowColors.primary, modifier = Modifier.size(14.dp))
                                        Text(
                                            if (compareOriginal) L.settings.themeAppearance.showingOriginal
                                            else "${sceneLabel(previewScene)} · ${if (dataSource == StudioDataSource.LIVE_CHAT) L.nativestudio.live else L.nativestudio.demo}",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                                IconButton(onClick = { undo() }, enabled = history.canUndo, modifier = Modifier.size(34.dp)) {
                                    Icon(Icons.AutoMirrored.Filled.Undo, L.settings.themeAppearance.undo, modifier = Modifier.size(17.dp))
                                }
                                IconButton(onClick = { redo() }, enabled = history.canRedo, modifier = Modifier.size(34.dp)) {
                                    Icon(Icons.AutoMirrored.Filled.Redo, L.settings.themeAppearance.redo, modifier = Modifier.size(17.dp))
                                }
                                IconButton(
                                    onClick = { compareOriginal = !compareOriginal },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        Icons.Outlined.Compare,
                                        L.settings.themeAppearance.compareOriginal,
                                        tint = if (compareOriginal) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f),
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                                IconButton(
                                    onClick = { chromeHidden = true },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        Icons.Outlined.VisibilityOff,
                                        L.settings.studio.peek,
                                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f),
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                                IconButton(
                                    onClick = { activeSide = StudioDrawerSide.RIGHT },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        Icons.Outlined.Tune,
                                        L.settings.studio.expandPanel,
                                        tint = windowColors.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Button(
                                    onClick = {
                                        onSaveColors?.invoke(workingColors)
                                        onSave(working.bounded())
                                    },
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 11.dp, vertical = 0.dp),
                                    enabled = canSave,
                                    modifier = Modifier
                                        .height(32.dp)
                                        .padding(end = 3.dp)
                                        .searchableSetting(
                                            SettingsSection.THEMES,
                                            L.settings.themeAppearance.save,
                                            hint = L.settings.themeAppearance.saveHint,
                                            keywords = "save apply appearance fonts"
                                        )
                                ) {
                                    Text(
                                        L.common.save,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text(L.settings.themeAppearance.discardTitle, fontWeight = FontWeight.Bold) },
            text = { Text(L.settings.themeAppearance.discardBody, fontSize = 12.5.sp) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscard = false
                    onDismiss()
                }) { Text(L.settings.themeAppearance.discard) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) {
                    Text(L.settings.themeAppearance.keepEditing)
                }
            }
        )
    }

    pendingThemeSwitch?.let { nextTheme ->
        AlertDialog(
            onDismissRequest = { pendingThemeSwitch = null },
            title = { Text(L.settings.themeAppearance.discardTitle, fontWeight = FontWeight.Bold) },
            text = { Text(L.settings.themeAppearance.discardBody, fontSize = 12.5.sp) },
            confirmButton = {
                TextButton(onClick = {
                    val target = nextTheme
                    pendingThemeSwitch = null
                    onPickTheme?.invoke(target)
                }) { Text(L.settings.themeAppearance.discard) }
            },
            dismissButton = {
                TextButton(onClick = { pendingThemeSwitch = null }) {
                    Text(L.settings.themeAppearance.keepEditing)
                }
            }
        )
    }
}

@Composable
private fun ScopeChip(
    label: String,
    selected: Boolean,
    hasOverrides: Boolean,
    onClick: () -> Unit
) {
    val windowColors = LocalWindowColors.current
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) windowColors.primary.copy(alpha = 0.14f) else Color.Transparent)
            .border(
                1.dp,
                if (selected) windowColors.primary.copy(alpha = 0.45f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                RoundedCornerShape(14.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = when {
                selected -> windowColors.primary
                else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
            },
            maxLines = 1
        )
        if (hasOverrides) {
            Spacer(Modifier.width(5.dp))
            Box(Modifier.size(6.dp).clip(CircleShape).background(windowColors.primary))
        }
    }
}

@Composable
private fun TriStateChoices(
    value: Boolean?,
    inheritLabel: String,
    onChange: (Boolean?) -> Unit
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        AppearanceChoice(inheritLabel, value == null) { onChange(null) }
        AppearanceChoice(L.settings.studio.enabledLabel, value == true) { onChange(true) }
        AppearanceChoice(L.settings.studio.disabledLabel, value == false) { onChange(false) }
    }
}

@Composable
private fun SheetSection(
    title: String,
    hint: String? = null,
    content: @Composable () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column {
            Text(
                title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (hint != null) {
                Text(
                    hint,
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                )
            }
        }
        content()
    }
}

@Composable
internal fun EditorCard(content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(9.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            content()
        }
    }
}

@Composable
internal fun EditorSectionHeader(title: String, hint: String) {
    Column {
        Text(
            title,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            hint,
            fontSize = 11.5.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
        )
    }
}

/** Reusable material sliders for a surface or a raw component override. */
@Composable
internal fun AppearanceMaterialSliders(
    style: SurfaceStyle,
    effectiveStyle: SurfaceStyle?,
    prefix: String,
    blurSupported: Boolean,
    showBlur: Boolean = true,
    blurTriState: Boolean = false,
    onStyleUpdate: (String?, (SurfaceStyle) -> SurfaceStyle) -> Unit,
    onCoalesceFinished: () -> Unit
) {
    val formatPercent: (Float) -> String = { L.settings.themeAppearance.valuePercent((it * 100).roundToInt()) }
    val formatDp: (Float) -> String = { L.settings.themeAppearance.valueDp(round1(it)) }
    SearchableSetting(
        SettingsSection.THEMES,
        L.settings.themeAppearance.opacity,
        hint = L.settings.themeAppearance.opacityHint,
        keywords = "material opacity transparency"
    ) {
        AppearanceSlider(
            title = L.settings.themeAppearance.opacity,
            value = style.opacity,
            inheritedValue = effectiveStyle?.opacity ?: 1f,
            range = SurfaceStyle.OPACITY_MIN..SurfaceStyle.OPACITY_MAX,
            format = formatPercent,
            numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.PERCENT),
            inheritedDisplay = effectiveStyle?.let { formatPercent(it.opacity ?: 1f) },
            onChange = { value -> onStyleUpdate("slider:$prefix:opacity") { it.copy(opacity = value) } },
            onClear = { onStyleUpdate(null) { it.copy(opacity = null) } },
            onChangeFinished = onCoalesceFinished
        )
    }
    SearchableSetting(
        SettingsSection.THEMES,
        L.settings.themeAppearance.border,
        hint = L.settings.themeAppearance.borderHint,
        keywords = "material border width outline"
    ) {
        AppearanceSlider(
            title = L.settings.themeAppearance.border,
            value = style.borderDp,
            inheritedValue = effectiveStyle?.borderDp ?: 0f,
            range = SurfaceStyle.BORDER_DP_MIN..SurfaceStyle.BORDER_DP_MAX,
            format = formatDp,
            numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.DP),
            inheritedDisplay = effectiveStyle?.let { formatDp(it.borderDp ?: 0f) },
            onChange = { value -> onStyleUpdate("slider:$prefix:borderDp") { it.copy(borderDp = value) } },
            onClear = { onStyleUpdate(null) { it.copy(borderDp = null) } },
            onChangeFinished = onCoalesceFinished
        )
    }
    SearchableSetting(
        SettingsSection.THEMES,
        L.settings.themeAppearance.corners,
        hint = L.settings.themeAppearance.cornersHint,
        keywords = "material corner radius shape"
    ) {
        AppearanceSlider(
            title = L.settings.themeAppearance.corners,
            value = style.cornerDp,
            inheritedValue = effectiveStyle?.cornerDp ?: 0f,
            range = SurfaceStyle.CORNER_DP_MIN..SurfaceStyle.CORNER_DP_MAX,
            format = formatDp,
            numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.DP),
            inheritedDisplay = effectiveStyle?.let { formatDp(it.cornerDp ?: 0f) },
            onChange = { value -> onStyleUpdate("slider:$prefix:cornerDp") { it.copy(cornerDp = value) } },
            onClear = { onStyleUpdate(null) { it.copy(cornerDp = null) } },
            onChangeFinished = onCoalesceFinished
        )
    }
    if (showBlur) {
        SearchableSetting(
            SettingsSection.THEMES,
            L.settings.themeAppearance.blur,
            hint = L.settings.themeAppearance.blurHint,
            keywords = "material blur glass backdrop toggle enable disable"
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (blurTriState) {
                    TriStateChoices(
                        value = style.blurEnabled,
                        inheritLabel = L.settings.themeAppearance.inherited
                    ) { enabled -> onStyleUpdate(null) { it.copy(blurEnabled = enabled) } }
                }
                AppearanceSlider(
                    title = L.settings.themeAppearance.blur,
                    value = style.blurDp,
                    inheritedValue = if (blurTriState && style.blurEnabled == true) SurfaceMaterial.DEFAULT_BLUR_DP else 0f,
                    range = SurfaceStyle.BLUR_DP_MIN..SurfaceStyle.BLUR_DP_MAX,
                    format = formatDp,
                    numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.DP),
                    inheritedDisplay = effectiveStyle?.let { formatDp(it.blurDp ?: 0f) }
                        ?: if (blurTriState && style.blurEnabled == true) formatDp(SurfaceMaterial.DEFAULT_BLUR_DP) else null,
                    enabled = blurSupported && style.blurEnabled != false,
                    onChange = { value -> onStyleUpdate("slider:$prefix:blurDp") { it.copy(blurDp = value) } },
                    onClear = { onStyleUpdate(null) { it.copy(blurDp = null) } },
                    onChangeFinished = onCoalesceFinished
                )
                if (!blurSupported) {
                    Text(
                        L.settings.themeAppearance.blurUnsupported,
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                    )
                }
            }
        }
    }
}

/** Reusable border controls for a surface or a raw component override. */
@Composable
internal fun AppearanceBorderControls(
    style: SurfaceStyle,
    effectiveStyle: SurfaceStyle?,
    prefix: String,
    onStyleUpdate: (String?, (SurfaceStyle) -> SurfaceStyle) -> Unit,
    onCoalesceFinished: () -> Unit
) {
    val formatPercent: (Float) -> String = { L.settings.themeAppearance.valuePercent((it * 100).roundToInt()) }
    val inheritedBorderColor = effectiveStyle?.let { effective ->
        effective.borderColor?.let { L.settings.themeAppearance.inheritedEffective(it) }
            ?: L.settings.themeAppearance.inherited
    }
    val inheritedBorderEndColor = effectiveStyle?.let { effective ->
        effective.borderEndColor?.let { L.settings.themeAppearance.inheritedEffective(it) }
            ?: L.settings.themeAppearance.inherited
    }
    SearchableSetting(
        SettingsSection.THEMES,
        L.settings.themeAppearance.borderMode,
        hint = L.settings.themeAppearance.borderModeHint,
        keywords = "border mode style adaptive separator outline inner glow gradient none"
    ) {
        Column {
            Text(
                L.settings.themeAppearance.borderMode,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (effectiveStyle != null && style.borderMode == null) {
                Text(
                    L.settings.themeAppearance.inheritedEffective(
                        borderModeLabel(effectiveStyle.borderMode ?: SurfaceStyle.BORDER_MODE_ADAPTIVE)
                    ),
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                )
            }
            Spacer(Modifier.height(6.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                AppearanceChoice(L.settings.themeAppearance.inherited, style.borderMode == null) {
                    onStyleUpdate(null) { it.copy(borderMode = null) }
                }
                SurfaceStyle.BORDER_MODES.forEach { mode ->
                    AppearanceChoice(borderModeLabel(mode), style.borderMode == mode) {
                        onStyleUpdate(null) { it.copy(borderMode = mode) }
                    }
                }
            }
        }
    }
    SearchableSetting(
        SettingsSection.THEMES,
        L.settings.themeAppearance.borderColor,
        hint = L.settings.themeAppearance.borderColorHint,
        keywords = "border color hex palette swatch"
    ) {
        BorderColorControl(
            label = L.settings.themeAppearance.borderColor,
            value = style.borderColor,
            inheritedLabel = inheritedBorderColor,
            onChange = { color -> onStyleUpdate(null) { it.copy(borderColor = color) } }
        )
    }
    SearchableSetting(
        SettingsSection.THEMES,
        L.settings.themeAppearance.borderEndColor,
        hint = L.settings.themeAppearance.borderEndColorHint,
        keywords = "border end color gradient hex palette swatch"
    ) {
        BorderColorControl(
            label = L.settings.themeAppearance.borderEndColor,
            value = style.borderEndColor,
            inheritedLabel = inheritedBorderEndColor,
            onChange = { color -> onStyleUpdate(null) { it.copy(borderEndColor = color) } }
        )
    }
    SearchableSetting(
        SettingsSection.THEMES,
        L.settings.themeAppearance.borderOpacity,
        hint = L.settings.themeAppearance.borderOpacityHint,
        keywords = "border opacity alpha percent"
    ) {
        AppearanceSlider(
            title = L.settings.themeAppearance.borderOpacity,
            value = style.borderOpacity,
            inheritedValue = effectiveStyle?.borderOpacity ?: 1f,
            range = SurfaceStyle.BORDER_OPACITY_MIN..SurfaceStyle.BORDER_OPACITY_MAX,
            format = formatPercent,
            numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.PERCENT),
            inheritedDisplay = effectiveStyle?.let { formatPercent(it.borderOpacity ?: 1f) },
            onChange = { value -> onStyleUpdate("slider:$prefix:borderOpacity") { it.copy(borderOpacity = value) } },
            onClear = { onStyleUpdate(null) { it.copy(borderOpacity = null) } },
            onChangeFinished = onCoalesceFinished
        )
    }
}

/** Reusable tint controls for a surface or a raw component override. */
@Composable
internal fun AppearanceTintControls(
    style: SurfaceStyle,
    effectiveStyle: SurfaceStyle?,
    prefix: String,
    onStyleUpdate: (String?, (SurfaceStyle) -> SurfaceStyle) -> Unit,
    onCoalesceFinished: () -> Unit
) {
    val formatPercent: (Float) -> String = { L.settings.themeAppearance.valuePercent((it * 100).roundToInt()) }
    val inheritedTintColor = effectiveStyle?.let { effective ->
        effective.tintColor?.let { L.settings.themeAppearance.inheritedEffective(it) }
            ?: L.settings.themeAppearance.inherited
    }
    SearchableSetting(
        SettingsSection.THEMES,
        L.settings.themeAppearance.tintColor,
        hint = L.settings.themeAppearance.tintColorHint,
        keywords = "tint color hex palette swatch"
    ) {
        BorderColorControl(
            label = L.settings.themeAppearance.tintColor,
            value = style.tintColor,
            inheritedLabel = inheritedTintColor,
            onChange = { color -> onStyleUpdate(null) { it.copy(tintColor = color) } }
        )
    }
    SearchableSetting(
        SettingsSection.THEMES,
        L.settings.themeAppearance.tintOpacity,
        hint = L.settings.themeAppearance.tintOpacityHint,
        keywords = "tint opacity alpha percent"
    ) {
        AppearanceSlider(
            title = L.settings.themeAppearance.tintOpacity,
            value = style.tintOpacity,
            inheritedValue = effectiveStyle?.tintOpacity ?: 1f,
            range = SurfaceStyle.TINT_OPACITY_MIN..SurfaceStyle.TINT_OPACITY_MAX,
            format = formatPercent,
            numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.PERCENT),
            inheritedDisplay = effectiveStyle?.let { formatPercent(it.tintOpacity ?: 1f) },
            onChange = { value -> onStyleUpdate("slider:$prefix:tintOpacity") { it.copy(tintOpacity = value) } },
            onClear = { onStyleUpdate(null) { it.copy(tintOpacity = null) } },
            onChangeFinished = onCoalesceFinished
        )
    }
}

internal val AppearanceBorderPalette = listOf(
    "#FFFFFF", "#000000", "#FF4FD8", "#8B5CF6", "#00ACC1", "#22C55E", "#F59E0B", "#EF4444"
)

internal fun borderModeLabel(mode: String): String = when (mode) {
    SurfaceStyle.BORDER_MODE_NONE -> L.settings.themeAppearance.borderModeNone
    SurfaceStyle.BORDER_MODE_SEPARATOR -> L.settings.themeAppearance.borderModeSeparator
    SurfaceStyle.BORDER_MODE_OUTLINE -> L.settings.themeAppearance.borderModeOutline
    SurfaceStyle.BORDER_MODE_INNER_GLOW -> L.settings.themeAppearance.borderModeInnerGlow
    SurfaceStyle.BORDER_MODE_GRADIENT -> L.settings.themeAppearance.borderModeGradient
    SurfaceStyle.BORDER_MODE_ADAPTIVE -> L.settings.themeAppearance.borderModeAdaptive
    else -> mode
}

private fun borderSwatchColor(hex: String): Color {
    val rgb = hex.removePrefix("#").toLongOrNull(16) ?: 0L
    return Color((0xFF000000L or (rgb and 0xFFFFFFL)).toInt())
}

@Composable
internal fun BorderColorControl(
    label: String,
    value: String?,
    inheritedLabel: String? = null,
    onChange: (String?) -> Unit
) {
    val windowColors = LocalWindowColors.current
    var text by remember(value) { mutableStateOf(value.orEmpty()) }
    val trimmed = text.trim()
    val normalized = SurfaceStyle.normalizeBorderColor(trimmed)
    val invalid = trimmed.isNotEmpty() && normalized == null
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { raw ->
                val next = raw.take(7)
                text = next
                if (next.isBlank()) {
                    onChange(null)
                } else {
                    SurfaceStyle.normalizeBorderColor(next)?.let { onChange(it) }
                }
            },
            label = { Text(label) },
            placeholder = { Text(inheritedLabel ?: L.settings.themeAppearance.inherited) },
            singleLine = true,
            isError = invalid,
            supportingText = if (invalid) {
                { Text(L.settings.themeAppearance.borderColorInvalid) }
            } else null,
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                L.settings.themeAppearance.borderPalette,
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
            )
            Spacer(Modifier.width(8.dp))
            FlowRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                AppearanceBorderPalette.forEach { hex ->
                    val selected = value == hex
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(borderSwatchColor(hex))
                            .border(
                                if (selected) 2.dp else 1.dp,
                                if (selected) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f),
                                CircleShape
                            )
                            .semantics { contentDescription = hex }
                            .clickable {
                                text = hex
                                onChange(hex)
                            }
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AppearanceColorWheel(
                value = value,
                label = label,
                onChange = { chosen ->
                    text = chosen
                    onChange(chosen)
                }
            )
        }
        if (value != null) {
            Text(
                L.settings.themeAppearance.clearOverride,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = windowColors.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable {
                        text = ""
                        onChange(null)
                    }
                    .padding(horizontal = 6.dp, vertical = 4.dp)
            )
        }
    }
}

private class DisplayedWallpaper(val picture: WallpaperImage, val style: SurfaceStyle?)

/**
 * Resolves the picture actually drawn by [ThemeDraftPreview] for [surface], mirroring its wallpaper resolution so
 * crop gestures use the displayed image's own aspect ratio.
 */
internal fun resolveDisplayedWallpaper(
    theme: AppTheme,
    appearance: ThemeAppearance,
    surface: SurfaceKind
): WallpaperImage? = resolveDisplayed(theme, appearance, surface)?.picture

private fun resolveDisplayed(
    theme: AppTheme,
    appearance: ThemeAppearance,
    surface: SurfaceKind
): DisplayedWallpaper? {
    val draftTheme = theme.copy(appearance = appearance)
    if (surface == SurfaceKind.TERMINAL) {
        if (!ChatWallpaper.inTerminal) return null
        val style = SurfaceWallpaper.styleOf(draftTheme, SurfaceKind.TERMINAL)
        val framing = SurfaceWallpaper.framingOf(style)
        val effects = WallpaperEffects.from(style, ChatWallpaper.soften)
        return if (!framing.customized && !effects.customized) {
            pictureFor(draftTheme, SurfaceKind.CHAT)?.let {
                DisplayedWallpaper(it, SurfaceWallpaper.styleOf(draftTheme, SurfaceKind.CHAT))
            }
        } else {
            pictureFor(draftTheme, SurfaceKind.TERMINAL)?.let { DisplayedWallpaper(it, style) }
        }
    }
    val style = SurfaceWallpaper.styleOf(draftTheme, surface)
    return pictureFor(draftTheme, surface)?.let { DisplayedWallpaper(it, style) }
}

private fun pictureFor(theme: AppTheme, surface: SurfaceKind): WallpaperImage? {
    if (ChatWallpaper.mode == ChatWallpaper.Mode.NONE) return null
    val framing = SurfaceWallpaper.framingOf(SurfaceWallpaper.styleOf(theme, surface))
    val override = framing.wallpaper?.trim()?.takeIf { it.isNotEmpty() }
    if (override != null && override.equals(SurfaceStyle.WALLPAPER_NONE, ignoreCase = true)) return null
    val isImage = override == AppTheme.WALLPAPER_IMAGE
    val artId = override?.takeIf { it.startsWith(AppTheme.WALLPAPER_ART) }?.removePrefix(AppTheme.WALLPAPER_ART)
    if (artId != null) return null
    val own = ChatWallpaper.themeImageOf(theme, if (isImage) AppTheme.WALLPAPER_IMAGE else theme.wallpaper)
    val user = ChatWallpaper.userImage
    val defaultPicture = if (ChatWallpaper.mode == ChatWallpaper.Mode.PICTURE && user != null) user else own
    return if (isImage) own else defaultPicture
}

/** The bitmap [ThemeDraftPreview] shows for a picture, including an explicit zero blur. */
internal fun imageToDraw(picture: WallpaperImage, style: SurfaceStyle?): ImageBitmap =
    WallpaperEffects.from(style, ChatWallpaper.soften).imageOf(picture)

private fun aspectOf(image: ImageBitmap): Float? =
    if (image.width > 0 && image.height > 0) image.width.toFloat() / image.height.toFloat() else null

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StudioRail(content: @Composable () -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
}

@Composable
private fun LookTile(label: String, effect: String, selected: Boolean, apply: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val color = when (effect) {
        "snow" -> Color(0xFF92D8FF)
        "petals" -> Color(0xFFFF96BC)
        else -> Color(0xFFBA9CFF)
    }
    val gradient = androidx.compose.ui.graphics.Brush.linearGradient(listOf(color.copy(alpha = .42f),
        scheme.surfaceContainerHigh, color.copy(alpha = .12f)))
    val shape = RoundedCornerShape(14.dp)
    Row(Modifier.clip(shape).background(gradient)
        .border(1.dp, color.copy(alpha = if (selected) .85f else .24f), shape)
        .clickable(onClick = apply).padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(when (effect) {
            "snow" -> Icons.Outlined.AcUnit
            "petals" -> Icons.Outlined.LocalFlorist
            else -> Icons.Outlined.AutoAwesome
        }, null, tint = scheme.onSurface, modifier = Modifier.size(16.dp))
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

private fun effectLabel(effect: String?): String = when (effect) {
    "none" -> L.settings.themeAppearance.ambientNone
    "stars" -> L.settings.themeAppearance.ambientStars
    "dust" -> L.settings.themeAppearance.ambientDust
    "sparkles" -> L.settings.themeAppearance.ambientSparkles
    "aurora" -> L.settings.themeAppearance.ambientAurora
    "fireflies" -> L.settings.themeAppearance.ambientFireflies
    "rain" -> L.settings.themeAppearance.ambientRain
    "grid" -> L.settings.themeAppearance.ambientGrid
    "snow" -> L.settings.studio.snow
    "ripples" -> L.settings.studio.ripples
    "bubbles" -> L.settings.studio.bubbles
    "embers" -> L.settings.studio.embers
    "matrix" -> L.settings.studio.matrix
    "waves" -> L.settings.studio.waves
    "orbits" -> L.settings.studio.orbits
    "constellations" -> L.settings.studio.constellations
    "confetti" -> L.settings.studio.confetti
    "diamonds" -> L.settings.studio.diamonds
    "sonar" -> L.settings.studio.sonar
    "procedural" -> L.workspacePanel.procedural
    "petals" -> L.settings.studio.petals
    "bokeh" -> L.settings.studio.bokeh
    "comets" -> L.settings.studio.comets
    else -> L.settings.themeAppearance.ambientNone
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AmbientCard(
    theme: AppTheme,
    working: ThemeAppearance,
    surface: AppearanceSurface,
    style: SurfaceStyle,
    update: (String?, (SurfaceStyle) -> SurfaceStyle) -> Unit,
    finish: () -> Unit
) {
    // Global edits must preview the global layer without chat overrides.
    val appearance = if (surface == AppearanceSurface.GLOBAL) ThemeAppearance(global = style) else working
    val params = AmbientEffects.paramsOf(theme.copy(appearance = appearance), surface.toSurfaceKind())
    val cleared = style.copy(
        ambient = null, ambientEnabled = null, ambientIntensity = null, ambientDensity = null,
        ambientSpeed = null, ambientSize = null, ambientColorMode = null,
        ambientAlpha = null, ambientDrift = null, layers = null
    )
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(L.settings.themeAppearance.ambient, Modifier.weight(1f), fontWeight = FontWeight.Bold)
                if (style != cleared) {
                    SearchableSetting(SettingsSection.THEMES, L.settings.themeAppearance.ambientReset) {
                        TextButton(onClick = { update(null) { cleared } }) {
                            Text(L.settings.themeAppearance.ambientReset)
                        }
                    }
                }
            }
            TriStateChoices(value = style.ambientEnabled, inheritLabel = L.settings.themeAppearance.inherited) { enabled ->
                update(null) { it.copy(ambientEnabled = enabled) }
            }
            SearchableSetting(SettingsSection.THEMES, L.settings.studio.looks) {
                Column {
                    Text(L.settings.studio.looks, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    StudioRail {
                        SearchableSetting(SettingsSection.THEMES, L.settings.studio.frost) {
                            LookTile(L.settings.studio.frost, "snow", params?.effect == "snow") {
                                update(null) { it.copy(ambientEnabled = true, ambient = "snow", ambientColorMode = "mono",
                                    ambientSpeed = 0.65f, ambientDrift = -0.22f, ambientAlpha = 1f,
                                    ambientDensity = 1f, ambientIntensity = 1f, ambientSize = 1f) }
                            }
                        }
                        SearchableSetting(SettingsSection.THEMES, L.settings.studio.bloom) {
                            LookTile(L.settings.studio.bloom, "petals", params?.effect == "petals") {
                                update(null) { it.copy(ambientEnabled = true, ambient = "petals", ambientColorMode = "duo",
                                    ambientSpeed = 0.8f, ambientDrift = 0.3f, ambientAlpha = 1f,
                                    ambientDensity = 1f, ambientIntensity = 1f, ambientSize = 1f) }
                            }
                        }
                        SearchableSetting(SettingsSection.THEMES, L.settings.studio.prism) {
                            LookTile(L.settings.studio.prism, "bokeh", params?.effect == "bokeh") {
                                update(null) { it.copy(ambientEnabled = true, ambient = "bokeh", ambientColorMode = "rainbow",
                                    ambientSpeed = 0.5f, ambientDrift = 0.12f, ambientAlpha = 1f,
                                    ambientDensity = 1f, ambientIntensity = 1f, ambientSize = 1f) }
                            }
                        }
                    }
                }
            }
            val source = if (surface == AppearanceSurface.GLOBAL) null else working.global?.ambient
            var choosing by remember(surface) { mutableStateOf(false) }
            val current = style.ambient?.let { effectLabel(it) }
                ?: L.settings.themeAppearance.inheritedEffective(effectLabel(source))
            OutlinedButton(onClick = { choosing = !choosing }, modifier = Modifier.fillMaxWidth()
                .searchableSetting(SettingsSection.THEMES, L.settings.studio.pattern,
                    keywords = "particles rain snow petals waves aurora glow")) {
                Icon(Icons.Outlined.AutoAwesome, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(L.settings.studio.pattern, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(current, fontWeight = FontWeight.Bold, maxLines = 2)
                }
                Icon(if (choosing) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
            }
            androidx.compose.animation.AnimatedVisibility(visible = choosing) {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    (listOf<String?>(null) + SurfaceStyle.AMBIENTS).forEach { effect ->
                        val label = if (effect == null) L.settings.themeAppearance.inheritedEffective(effectLabel(source))
                            else effectLabel(effect)
                        AppearanceChoice(label, style.ambient == effect) {
                            update(null) {
                                it.copy(ambient = effect, ambientEnabled = when (effect) {
                                    null -> null
                                    SurfaceStyle.AMBIENT_NONE -> false
                                    else -> true
                                })
                            }
                            choosing = false
                        }
                    }
                }
            }
            if (params == null) return@Column
            if (params.effect == "procedural") {
                val layers = params.layers ?: ai.antigem.theme.ParticleLayer.defaults
                var recipe by remember(surface, layers) {
                    mutableStateOf(org.json.JSONArray(layers.map { it.json() }).toString(2))
                }
                var failure by remember(surface, layers) { mutableStateOf<String?>(null) }
                OutlinedTextField(recipe, { recipe = it; failure = null },
                    modifier = Modifier.fillMaxWidth().searchableSetting(SettingsSection.THEMES, L.workspacePanel.layerJson),
                    label = { Text(L.workspacePanel.layerJson) }, minLines = 3, maxLines = 8, isError = failure != null)
                failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                FlowRow {
                    Button({
                        runCatching { ai.antigem.theme.ParticleLayer.parse(org.json.JSONArray(recipe)) }
                            .onSuccess { parsed -> update(null) { it.copy(layers = parsed) } }
                            .onFailure { failure = it.message ?: L.workspacePanel.failed }
                    }, Modifier.searchableSetting(SettingsSection.THEMES, L.workspacePanel.applyLayers)) {
                        Text(L.workspacePanel.applyLayers)
                    }
                    TextButton({ update(null) { it.copy(layers = null) } },
                        Modifier.searchableSetting(SettingsSection.THEMES, L.workspacePanel.resetLayers)) {
                        Text(L.workspacePanel.resetLayers)
                    }
                }
            }
            SearchableSetting(SettingsSection.THEMES, L.settings.studio.alpha) {
                AppearanceSlider(
                    title = L.settings.studio.alpha,
                    value = style.ambientAlpha,
                    inheritedValue = params.alpha,
                    inheritedDisplay = L.settings.themeAppearance.valuePercent((params.alpha * 100).roundToInt()),
                    range = 0f..1f,
                    format = { L.settings.themeAppearance.valuePercent((it * 100).roundToInt()) },
                    numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.PERCENT),
                    onChange = { value -> update("slider:${surface.name}:ambientAlpha") { it.copy(ambientAlpha = value) } },
                    onClear = { update(null) { it.copy(ambientAlpha = null) } },
                    onChangeFinished = finish
                )
            }
            if (params.effect != "grid" && params.effect != "aurora") {
                SearchableSetting(SettingsSection.THEMES, L.settings.studio.drift) {
                    AppearanceSlider(
                        title = L.settings.studio.drift,
                        value = style.ambientDrift,
                        inheritedValue = params.drift,
                        inheritedDisplay = L.settings.themeAppearance.valuePercent((params.drift * 100).roundToInt()),
                        range = -1f..1f,
                        format = { L.settings.themeAppearance.valuePercent((it * 100).roundToInt()) },
                        numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.PERCENT),
                        onChange = { value -> update("slider:${surface.name}:ambientDrift") { it.copy(ambientDrift = value) } },
                        onClear = { update(null) { it.copy(ambientDrift = null) } },
                        onChangeFinished = finish
                    )
            }
            }
            SearchableSetting(SettingsSection.THEMES, L.settings.themeAppearance.ambientIntensity) {
                AppearanceSlider(
                    title = L.settings.themeAppearance.ambientIntensity,
                    value = style.ambientIntensity,
                    inheritedValue = params.intensity,
                    inheritedDisplay = L.settings.themeAppearance.valuePercent((params.intensity * 100).roundToInt()),
                    range = SurfaceStyle.AMBIENT_INTENSITY_MIN..SurfaceStyle.AMBIENT_INTENSITY_MAX,
                    format = { L.settings.themeAppearance.valuePercent((it * 100).roundToInt()) },
                    numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.PERCENT),
                    onChange = { value -> update("slider:${surface.name}:ambientIntensity") { it.copy(ambientIntensity = value) } },
                    onClear = { update(null) { it.copy(ambientIntensity = null) } },
                    onChangeFinished = finish
                )
            }
            SearchableSetting(SettingsSection.THEMES, L.settings.themeAppearance.ambientDensity) {
                AppearanceSlider(
                    title = L.settings.themeAppearance.ambientDensity,
                    value = style.ambientDensity,
                    inheritedValue = params.density,
                    inheritedDisplay = L.settings.themeAppearance.valuePercent((params.density * 100).roundToInt()),
                    range = SurfaceStyle.AMBIENT_DENSITY_MIN..SurfaceStyle.AMBIENT_DENSITY_MAX,
                    format = { L.settings.themeAppearance.valuePercent((it * 100).roundToInt()) },
                    numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.PERCENT),
                    onChange = { value -> update("slider:${surface.name}:ambientDensity") { it.copy(ambientDensity = value) } },
                    onClear = { update(null) { it.copy(ambientDensity = null) } },
                    onChangeFinished = finish
                )
            }
            SearchableSetting(SettingsSection.THEMES, L.settings.themeAppearance.ambientSpeed) {
                AppearanceSlider(
                    title = L.settings.themeAppearance.ambientSpeed,
                    value = style.ambientSpeed,
                    inheritedValue = params.speed,
                    inheritedDisplay = L.settings.themeAppearance.valuePercent((params.speed * 100).roundToInt()),
                    range = SurfaceStyle.AMBIENT_SPEED_MIN..SurfaceStyle.AMBIENT_SPEED_MAX,
                    format = { L.settings.themeAppearance.valuePercent((it * 100).roundToInt()) },
                    numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.PERCENT),
                    onChange = { value -> update("slider:${surface.name}:ambientSpeed") { it.copy(ambientSpeed = value) } },
                    onClear = { update(null) { it.copy(ambientSpeed = null) } },
                    onChangeFinished = finish
                )
            }
            SearchableSetting(SettingsSection.THEMES, L.settings.themeAppearance.ambientSize) {
                AppearanceSlider(
                    title = L.settings.themeAppearance.ambientSize,
                    value = style.ambientSize,
                    inheritedValue = params.size,
                    inheritedDisplay = L.settings.themeAppearance.valuePercent((params.size * 100).roundToInt()),
                    range = SurfaceStyle.AMBIENT_SIZE_MIN..SurfaceStyle.AMBIENT_SIZE_MAX,
                    format = { L.settings.themeAppearance.valuePercent((it * 100).roundToInt()) },
                    numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.PERCENT),
                    onChange = { value -> update("slider:${surface.name}:ambientSize") { it.copy(ambientSize = value) } },
                    onClear = { update(null) { it.copy(ambientSize = null) } },
                    onChangeFinished = finish
                )
            }
            SearchableSetting(SettingsSection.THEMES, L.settings.themeAppearance.ambientColorMode) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(L.settings.themeAppearance.ambientColorMode, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    StudioRail {
                        AppearanceChoice(L.settings.themeAppearance.inherited, style.ambientColorMode == null) {
                            update(null) { it.copy(ambientColorMode = null) }
                        }
                        SurfaceStyle.AMBIENT_COLOR_MODES.forEach { mode ->
                            val label = when (mode) {
                                "accent" -> L.settings.themeAppearance.ambientAccent
                                "duo" -> L.settings.studio.duo
                                "rainbow" -> L.settings.studio.rainbow
                                "mono" -> L.settings.themeAppearance.ambientMono
                                else -> L.settings.themeAppearance.ambientTheme
                            }
                            AppearanceChoice(label, style.ambientColorMode == mode) {
                                update(null) { it.copy(ambientColorMode = mode) }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun studioAnchor(fraction: Float, velocity: Float): Float {
    val projected = fraction - velocity.coerceIn(-2f, 2f) * .13f
    return when {
        projected < .22f -> .08f
        projected < .52f -> .36f
        else -> .68f
    }
}

private fun round1(value: Float): String = ((value * 10).roundToInt() / 10f).toString()
private fun round2(value: Float): String {
    val rounded = (value * 100).roundToInt() / 100f
    return (if (rounded == 0f) 0f else rounded).toString()
}
