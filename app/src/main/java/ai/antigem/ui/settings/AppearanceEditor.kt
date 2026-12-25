package ai.antigem.ui.settings

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Compare
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import ai.antigem.i18n.L
import ai.antigem.theme.AppTheme
import ai.antigem.theme.BuiltInThemes
import ai.antigem.theme.ChatWallpaper
import ai.antigem.theme.LocalWindowColors
import ai.antigem.theme.SurfaceKind
import ai.antigem.theme.SurfaceStyle
import ai.antigem.theme.SurfaceWallpaper
import ai.antigem.theme.ThemeAppearance
import ai.antigem.theme.ThemeDraftPreview
import ai.antigem.theme.componentOverride
import ai.antigem.theme.WallpaperEffects
import ai.antigem.theme.WallpaperImage
import ai.antigem.theme.themeHasArt
import ai.antigem.theme.wallpaperCropGestures
import ai.antigem.ui.settings.search.SearchableSetting
import ai.antigem.ui.settings.search.searchableSetting
import kotlin.math.roundToInt

/**
 * Full-screen appearance editor. It owns a local working copy (with bounded undo/redo) so the shared draft,
 * including unsaved font choices, stays untouched until Save; closing with unsaved changes asks before discarding.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AppearanceEditorDialog(
    theme: AppTheme,
    initialAppearance: ThemeAppearance,
    galleryDirty: Boolean = false,
    onDismiss: () -> Unit,
    onSave: (ThemeAppearance) -> Unit
) {
    val windowColors = LocalWindowColors.current
    val initial = remember(theme.id, initialAppearance) { initialAppearance.bounded() }
    val history = remember(initial) { AppearanceUndoHistory(initial) }
    var working by remember(initial) { mutableStateOf(initial) }
    var surface by remember { mutableStateOf(AppearanceSurface.CHAT) }
    var selectedComponent by remember(surface) { mutableStateOf<String?>(null) }
    var compareOriginal by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    val drawnWallpapers = remember { BuiltInThemes.all.filter { themeHasArt(it.id) } }
    val hasThemeImage = theme.wallpaper == AppTheme.WALLPAPER_IMAGE
    val blurSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val localDirty = working != initial
    val canSave = localDirty || galleryDirty
    val hasAppearanceOverrides = working != working.withoutAppearanceOverrides()

    fun commitAppearance(next: ThemeAppearance, coalesceKey: String? = null) {
        val bounded = next.bounded()
        if (bounded == working) return
        history.record(working, bounded, coalesceKey)
        working = bounded
    }

    fun commitStyle(nextStyle: SurfaceStyle, coalesceKey: String? = null) {
        commitAppearance(working.withSurfaceStyle(surface, nextStyle.bounded()), coalesceKey)
    }

    fun updateStyle(coalesceKey: String? = null, transform: (SurfaceStyle) -> SurfaceStyle) {
        commitStyle(transform(working.surfaceStyle(surface)).bounded(), coalesceKey)
    }

    fun undo() {
        history.undo()?.let { working = it }
    }

    fun redo() {
        history.redo()?.let { working = it }
    }

    fun requestClose() {
        if (localDirty) confirmDiscard = true else onDismiss()
    }

    val style = working.surfaceStyle(surface)
    val surfaceKind = surface.toSurfaceKind()
    val displayed = resolveDisplayed(theme, working, surfaceKind)
    val picture = displayed?.picture
    val displayedImage = displayed?.let { imageToDraw(it.picture, it.style) }
    val previewAspect = displayedImage?.let { aspectOf(it) }
    val previewAppearance = if (compareOriginal) initial else working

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
            BoxWithConstraints(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding()
            ) {
                val previewHeight: Dp = when {
                    maxHeight < 360.dp -> 54.dp
                    maxHeight < 480.dp -> 72.dp
                    maxHeight < 640.dp -> 96.dp
                    else -> 116.dp
                }
                Column(Modifier.fillMaxSize()) {
                    // Fixed top bar: close, undo/redo, compare and explicit save.
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { requestClose() }) {
                            Icon(Icons.Outlined.Close, L.settings.themeAppearance.closeEditor)
                        }
                        Text(
                            L.settings.themeAppearance.editorTitle,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { undo() }, enabled = history.canUndo) {
                            Icon(Icons.AutoMirrored.Filled.Undo, L.settings.themeAppearance.undo)
                        }
                        IconButton(onClick = { redo() }, enabled = history.canRedo) {
                            Icon(Icons.AutoMirrored.Filled.Redo, L.settings.themeAppearance.redo)
                        }
                        IconButton(onClick = { compareOriginal = !compareOriginal }) {
                            Icon(
                                Icons.Outlined.Compare,
                                L.settings.themeAppearance.compareOriginal,
                                tint = if (compareOriginal) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                            )
                        }
                        TextButton(
                            onClick = { onSave(working.bounded()) },
                            enabled = canSave,
                            modifier = Modifier.searchableSetting(
                                SettingsSection.THEMES,
                                L.settings.themeAppearance.save,
                                hint = L.settings.themeAppearance.saveHint,
                                keywords = "save apply appearance fonts"
                            )
                        ) {
                            Text(
                                L.common.save,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                color = if (canSave) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
                            )
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))

                    // Pinned surface tabs and compact live preview.
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AppearanceChoice(L.settings.themeAppearance.chat, surface == AppearanceSurface.CHAT) { surface = AppearanceSurface.CHAT }
                        AppearanceChoice(L.settings.themeAppearance.sidebar, surface == AppearanceSurface.SIDEBAR) { surface = AppearanceSurface.SIDEBAR }
                        AppearanceChoice(L.settings.themeAppearance.terminal, surface == AppearanceSurface.TERMINAL) { surface = AppearanceSurface.TERMINAL }
                    }
                    val gestureModifier = if (!compareOriginal && previewAspect != null) {
                        Modifier.wallpaperCropGestures(
                            imageAspect = previewAspect,
                            style = style,
                            onChange = { updated ->
                                val next = working.withSurfaceStyle(surface, updated.bounded())
                                val bucket = System.currentTimeMillis() / 800L
                                commitAppearance(next, "crop:${surface.name}:$bucket")
                            }
                        )
                    } else Modifier
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .height(previewHeight)
                            .clip(RoundedCornerShape(12.dp))
                            .then(gestureModifier)
                    ) {
                        ThemeDraftPreview(
                            theme = theme,
                            appearance = previewAppearance,
                            surface = surfaceKind,
                            modifier = Modifier.fillMaxWidth().height(previewHeight)
                        )
                        if (compareOriginal) {
                            Text(
                                L.settings.themeAppearance.showingOriginal,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(6.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color.Black.copy(alpha = 0.55f))
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))

                    // Only the controls below scroll; the preview, tabs and top bar stay fixed.
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        SearchableSetting(
                            SettingsSection.THEMES,
                            L.settings.themeAppearance.wallpaper,
                            hint = L.settings.themeAppearance.wallpaperHint,
                            keywords = "background image drawn none inherit surface"
                        ) {
                            EditorCard {
                                EditorSectionHeader(L.settings.themeAppearance.wallpaper, L.settings.themeAppearance.wallpaperHint)
                                var drawnMenu by remember { mutableStateOf(false) }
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
                            }
                        }

                        if (picture != null) {
                            EditorCard {
                                EditorSectionHeader(
                                    L.settings.themeAppearance.pictureAdjustments,
                                    L.settings.themeAppearance.pictureAdjustmentsHint
                                )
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

                        SearchableSetting(
                            SettingsSection.THEMES,
                            L.settings.themeAppearance.ambient,
                            hint = L.settings.themeAppearance.ambientHint,
                            keywords = "ambient stars dust sparkles aurora effect"
                        ) {
                            EditorCard {
                                EditorSectionHeader(L.settings.themeAppearance.ambient, L.settings.themeAppearance.ambientHint)
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    AppearanceChoice(L.settings.themeAppearance.inherited, style.ambient == null) {
                                        updateStyle { it.copy(ambient = null) }
                                    }
                                    SurfaceStyle.AMBIENTS.forEach { ambient ->
                                        val label = when (ambient) {
                                            "none" -> L.settings.themeAppearance.ambientNone
                                            "stars" -> L.settings.themeAppearance.ambientStars
                                            "dust" -> L.settings.themeAppearance.ambientDust
                                            "sparkles" -> L.settings.themeAppearance.ambientSparkles
                                            "aurora" -> L.settings.themeAppearance.ambientAurora
                                            else -> ambient
                                        }
                                        AppearanceChoice(label, style.ambient == ambient) {
                                            updateStyle { it.copy(ambient = ambient) }
                                        }
                                    }
                                }
                            }
                        }

                        // The terminal has no material layer: hide its material/border controls, while its persisted fields
                        // (opacity, borderDp, cornerDp, blurDp, borderMode, border colors, borderOpacity) stay untouched.
                        if (surface != AppearanceSurface.TERMINAL) {
                            EditorCard {
                                EditorSectionHeader(
                                    L.settings.themeAppearance.materialTitle,
                                    L.settings.themeAppearance.materialHint
                                )
                                AppearanceMaterialSliders(
                                    style = style,
                                    effectiveStyle = null,
                                    prefix = surface.name,
                                    blurSupported = blurSupported,
                                    onStyleUpdate = { coalesceKey, transform -> updateStyle(coalesceKey, transform) },
                                    onCoalesceFinished = { history.endCoalescing() }
                                )
                            }

                            EditorCard {
                                EditorSectionHeader(
                                    L.settings.themeAppearance.borderStyleTitle,
                                    L.settings.themeAppearance.borderStyleHint
                                )
                                if (style.borderDp == 0f) {
                                    Text(
                                        L.settings.themeAppearance.borderWidthZeroHint,
                                        fontSize = 11.5.sp,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                                    )
                                }
                                AppearanceBorderControls(
                                    style = style,
                                    effectiveStyle = null,
                                    prefix = surface.name,
                                    onStyleUpdate = { coalesceKey, transform -> updateStyle(coalesceKey, transform) },
                                    onCoalesceFinished = { history.endCoalescing() }
                                )
                            }
                        }

                        // Surface tint applies to every surface; components can override it independently.
                        EditorCard {
                            EditorSectionHeader(
                                L.settings.themeAppearance.tintTitle,
                                L.settings.themeAppearance.tintHint
                            )
                            AppearanceTintControls(
                                style = style,
                                effectiveStyle = null,
                                prefix = surface.name,
                                onStyleUpdate = { coalesceKey, transform -> updateStyle(coalesceKey, transform) },
                                onCoalesceFinished = { history.endCoalescing() }
                            )
                        }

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

                        EditorCard {
                            EditorSectionHeader(
                                L.settings.themeAppearance.chatStyleTitle,
                                L.settings.themeAppearance.chatStyleHint
                            )
                            SearchableSetting(
                                SettingsSection.THEMES,
                                L.settings.themeAppearance.density,
                                hint = L.settings.themeAppearance.densityHint,
                                keywords = "chat spacing compact normal cozy density"
                            ) {
                                Column {
                                    Text(
                                        L.settings.themeAppearance.density,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Spacer(Modifier.height(6.dp))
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
                                Column {
                                    Text(
                                        L.settings.themeAppearance.bubbles,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Spacer(Modifier.height(6.dp))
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

                        OutlinedButton(
                            onClick = { commitAppearance(working.withoutAppearanceOverrides()) },
                            enabled = hasAppearanceOverrides,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .searchableSetting(
                                    SettingsSection.THEMES,
                                    L.settings.themeAppearance.resetOverrides,
                                    hint = L.settings.themeAppearance.resetHint,
                                    keywords = "reset clear appearance overrides"
                                )
                        ) {
                            Text(L.settings.themeAppearance.resetOverrides, fontSize = 12.5.sp)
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
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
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
            inheritedValue = 1f,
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
            inheritedValue = 0f,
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
            inheritedValue = 0f,
            range = SurfaceStyle.CORNER_DP_MIN..SurfaceStyle.CORNER_DP_MAX,
            format = formatDp,
            numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.DP),
            inheritedDisplay = effectiveStyle?.let { formatDp(it.cornerDp ?: 0f) },
            onChange = { value -> onStyleUpdate("slider:$prefix:cornerDp") { it.copy(cornerDp = value) } },
            onClear = { onStyleUpdate(null) { it.copy(cornerDp = null) } },
            onChangeFinished = onCoalesceFinished
        )
    }
    SearchableSetting(
        SettingsSection.THEMES,
        L.settings.themeAppearance.blur,
        hint = L.settings.themeAppearance.blurHint,
        keywords = "material blur glass backdrop"
    ) {
        Column {
            AppearanceSlider(
                title = L.settings.themeAppearance.blur,
                value = style.blurDp,
                inheritedValue = 0f,
                range = SurfaceStyle.BLUR_DP_MIN..SurfaceStyle.BLUR_DP_MAX,
                format = formatDp,
                numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.DP),
                inheritedDisplay = effectiveStyle?.let { formatDp(it.blurDp ?: 0f) },
                enabled = blurSupported,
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
            inheritedValue = 1f,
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
            inheritedValue = 1f,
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

private fun round1(value: Float): String = ((value * 10).roundToInt() / 10f).toString()
private fun round2(value: Float): String {
    val rounded = (value * 100).roundToInt() / 100f
    return (if (rounded == 0f) 0f else rounded).toString()
}
