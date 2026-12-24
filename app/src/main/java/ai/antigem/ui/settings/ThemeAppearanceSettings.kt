package ai.antigem.ui.settings

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.i18n.L
import ai.antigem.theme.AppTheme
import ai.antigem.theme.BuiltInThemes
import ai.antigem.theme.LocalWindowColors
import ai.antigem.theme.SurfaceKind
import ai.antigem.theme.SurfaceStyle
import ai.antigem.theme.ThemeAppearance
import ai.antigem.theme.ThemeDraftPreview
import ai.antigem.theme.themeHasArt
import ai.antigem.ui.settings.search.SearchableSetting
import ai.antigem.ui.settings.search.searchableSetting
import kotlin.math.roundToInt

private enum class AppearanceSurface { CHAT, SIDEBAR, TERMINAL }

private fun ThemeAppearance.surfaceStyle(surface: AppearanceSurface): SurfaceStyle =
    when (surface) {
        AppearanceSurface.CHAT -> chat
        AppearanceSurface.SIDEBAR -> sidebar
        AppearanceSurface.TERMINAL -> terminal
    } ?: SurfaceStyle()

private fun ThemeAppearance.withSurfaceStyle(surface: AppearanceSurface, style: SurfaceStyle?): ThemeAppearance =
    when (surface) {
        AppearanceSurface.CHAT -> copy(chat = style?.takeUnless { it.isEmpty() })
        AppearanceSurface.SIDEBAR -> copy(sidebar = style?.takeUnless { it.isEmpty() })
        AppearanceSurface.TERMINAL -> copy(terminal = style?.takeUnless { it.isEmpty() })
    }

private fun round1(value: Float): String = ((value * 10).roundToInt() / 10f).toString()
private fun round2(value: Float): String {
    val rounded = (value * 100).roundToInt() / 100f
    return (if (rounded == 0f) 0f else rounded).toString()
}

/**
 * Settings → Themes: per-surface appearance (wallpaper, framing, ambient effect and material) plus chat density
 * and bubble style for the theme on screen.
 *
 * Edits the shared appearance draft owned by [ThemeGallery], so unsaved font choices and unrelated appearance
 * fields are kept together. Nothing is written until Save is tapped; Reset overrides clears the draft back to
 * inherited values, also only applied by Save. For built-in themes Save opens a named custom copy dialog instead
 * of touching the original or the Light/Dark/Auto mode.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ThemeAppearanceSettings(
    cardBg: Color,
    theme: AppTheme,
    appearance: ThemeAppearance,
    onUpdate: ((ThemeAppearance) -> ThemeAppearance) -> Unit,
    dirty: Boolean,
    onSave: () -> Unit,
    onReset: () -> Unit
) {
    var surface by remember { mutableStateOf(AppearanceSurface.CHAT) }
    val style = appearance.surfaceStyle(surface)
    val drawnWallpapers = remember { BuiltInThemes.all.filter { themeHasArt(it.id) } }
    val hasThemeImage = theme.wallpaper == AppTheme.WALLPAPER_IMAGE
    val blurSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    fun updateStyle(transform: (SurfaceStyle) -> SurfaceStyle) {
        onUpdate { app -> app.withSurfaceStyle(surface, transform(app.surfaceStyle(surface)).bounded()) }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column {
            Text(
                L.settings.themeAppearance.title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                L.settings.themeAppearance.hint,
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
            )
        }

        Surface(
            shape = RoundedCornerShape(12.dp),
            color = cardBg,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SearchableSetting(
                    SettingsSection.THEMES,
                    L.settings.themeAppearance.surface,
                    hint = L.settings.themeAppearance.surfaceHint,
                    keywords = "chat sidebar terminal surface"
                ) {
                    Column {
                        Text(
                            L.settings.themeAppearance.surface,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth().selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            AppearanceChoice(L.settings.themeAppearance.chat, surface == AppearanceSurface.CHAT) { surface = AppearanceSurface.CHAT }
                            AppearanceChoice(L.settings.themeAppearance.sidebar, surface == AppearanceSurface.SIDEBAR) { surface = AppearanceSurface.SIDEBAR }
                            AppearanceChoice(L.settings.themeAppearance.terminal, surface == AppearanceSurface.TERMINAL) { surface = AppearanceSurface.TERMINAL }
                        }
                    }
                }

                // Live preview of the unsaved draft for the selected surface; read-only, never touches the active theme.
                val surfaceKind = when (surface) {
                    AppearanceSurface.CHAT -> SurfaceKind.CHAT
                    AppearanceSurface.SIDEBAR -> SurfaceKind.SIDEBAR
                    AppearanceSurface.TERMINAL -> SurfaceKind.TERMINAL
                }
                ThemeDraftPreview(
                    theme = theme,
                    appearance = appearance,
                    surface = surfaceKind,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp)
                )

                SearchableSetting(
                    SettingsSection.THEMES,
                    L.settings.themeAppearance.wallpaper,
                    hint = L.settings.themeAppearance.wallpaperHint,
                    keywords = "background image drawn none inherit surface"
                ) {
                    Column {
                        var drawnMenu by remember { mutableStateOf(false) }
                        val drawnId = style.wallpaper
                            ?.takeIf { it.startsWith(AppTheme.WALLPAPER_ART) }
                            ?.removePrefix(AppTheme.WALLPAPER_ART)
                            ?.takeIf { themeHasArt(it) }
                        val drawnName = drawnId?.let { id -> drawnWallpapers.firstOrNull { it.id == id }?.name ?: id }
                        Text(
                            L.settings.themeAppearance.wallpaper,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(6.dp))
                        FlowRow(
                            modifier = Modifier.fillMaxWidth().selectableGroup(),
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
                        Spacer(Modifier.height(6.dp))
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
                            Spacer(Modifier.height(4.dp))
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
                        onChange = { value -> updateStyle { it.copy(fade = value) } }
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
                        onChange = { value -> updateStyle { it.copy(zoom = value) } }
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
                        onChange = { value -> updateStyle { it.copy(offsetX = value) } }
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
                        onChange = { value -> updateStyle { it.copy(offsetY = value) } }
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
                        onChange = { value -> updateStyle { it.copy(vignette = value) } }
                    )
                }

                SearchableSetting(
                    SettingsSection.THEMES,
                    L.settings.themeAppearance.ambient,
                    hint = L.settings.themeAppearance.ambientHint,
                    keywords = "ambient stars dust sparkles aurora effect"
                ) {
                    Column {
                        Text(
                            L.settings.themeAppearance.ambient,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(6.dp))
                        FlowRow(
                            modifier = Modifier.fillMaxWidth().selectableGroup(),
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

                // The terminal has no material layer: hide its material controls, while its persisted fields
                // (opacity, borderDp, cornerDp, blurDp) stay untouched in the draft and on save.
                if (surface != AppearanceSurface.TERMINAL) {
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
                            format = { L.settings.themeAppearance.valuePercent((it * 100).roundToInt()) },
                            onChange = { value -> updateStyle { it.copy(opacity = value) } }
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
                            format = { L.settings.themeAppearance.valueDp(round1(it)) },
                            onChange = { value -> updateStyle { it.copy(borderDp = value) } }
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
                            format = { L.settings.themeAppearance.valueDp(round1(it)) },
                            onChange = { value -> updateStyle { it.copy(cornerDp = value) } }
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
                                format = { L.settings.themeAppearance.valueDp(round1(it)) },
                                enabled = blurSupported,
                                onChange = { value -> updateStyle { it.copy(blurDp = value) } }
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
        }

        Surface(
            shape = RoundedCornerShape(12.dp),
            color = cardBg,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Column {
                    Text(
                        L.settings.themeAppearance.chatStyleTitle,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        L.settings.themeAppearance.chatStyleHint,
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                }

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
                            modifier = Modifier.fillMaxWidth().selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            AppearanceChoice(L.settings.themeAppearance.inherited, appearance.density == null) {
                                onUpdate { it.copy(density = null) }
                            }
                            AppearanceChoice(L.settings.themeAppearance.densityCompact, appearance.density == "compact") {
                                onUpdate { it.copy(density = "compact") }
                            }
                            AppearanceChoice(L.settings.themeAppearance.densityNormal, appearance.density == "normal") {
                                onUpdate { it.copy(density = "normal") }
                            }
                            AppearanceChoice(L.settings.themeAppearance.densityCozy, appearance.density == "cozy") {
                                onUpdate { it.copy(density = "cozy") }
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
                            modifier = Modifier.fillMaxWidth().selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            AppearanceChoice(L.settings.themeAppearance.inherited, appearance.bubbleStyle == null) {
                                onUpdate { it.copy(bubbleStyle = null) }
                            }
                            AppearanceChoice(L.settings.themeAppearance.bubbleSolid, appearance.bubbleStyle == "solid") {
                                onUpdate { it.copy(bubbleStyle = "solid") }
                            }
                            AppearanceChoice(L.settings.themeAppearance.bubbleGlass, appearance.bubbleStyle == "glass") {
                                onUpdate { it.copy(bubbleStyle = "glass") }
                            }
                            AppearanceChoice(L.settings.themeAppearance.bubbleOutlined, appearance.bubbleStyle == "outlined") {
                                onUpdate { it.copy(bubbleStyle = "outlined") }
                            }
                            AppearanceChoice(L.settings.themeAppearance.bubbleGradient, appearance.bubbleStyle == "gradient") {
                                onUpdate { it.copy(bubbleStyle = "gradient") }
                            }
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = onReset,
                enabled = !appearance.isEmpty(),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .searchableSetting(
                        SettingsSection.THEMES,
                        L.settings.themeAppearance.resetOverrides,
                        hint = L.settings.themeAppearance.resetHint,
                        keywords = "reset clear appearance overrides"
                    )
            ) {
                Text(L.settings.themeAppearance.resetOverrides, fontSize = 12.5.sp)
            }
            Button(
                onClick = onSave,
                enabled = dirty,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .searchableSetting(
                        SettingsSection.THEMES,
                        L.settings.themeAppearance.save,
                        hint = L.settings.themeAppearance.saveHint,
                        keywords = "save apply appearance fonts"
                    )
            ) {
                Text(L.settings.themeAppearance.save, fontSize = 12.5.sp)
            }
        }
    }
}

@Composable
private fun AppearanceChoice(label: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val windowColors = LocalWindowColors.current
    Text(
        text = label,
        fontSize = 12.5.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        color = when {
            !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
            selected -> windowColors.primary
            else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
        },
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) windowColors.primary.copy(alpha = 0.14f) else Color.Transparent)
            .border(
                1.dp,
                if (selected) windowColors.primary.copy(alpha = 0.45f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                RoundedCornerShape(14.dp)
            )
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    )
}

@Composable
private fun AppearanceSlider(
    title: String,
    value: Float?,
    inheritedValue: Float,
    range: ClosedFloatingPointRange<Float>,
    format: (Float) -> String,
    enabled: Boolean = true,
    onChange: (Float?) -> Unit
) {
    val windowColors = LocalWindowColors.current
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                title,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.45f),
                modifier = Modifier.weight(1f)
            )
            Text(
                if (value == null) L.settings.themeAppearance.inherited else format(value),
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
            )
            if (value != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    L.settings.themeAppearance.clearOverride,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = windowColors.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onChange(null) }
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
        Slider(
            value = value ?: inheritedValue,
            onValueChange = { if (enabled) onChange(it.coerceIn(range.start, range.endInclusive)) },
            valueRange = range,
            enabled = enabled,
            colors = SliderDefaults.colors(thumbColor = windowColors.primary, activeTrackColor = windowColors.primary),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/** Named custom copy dialog for built-in themes (shared by the font and appearance save actions). */
@Composable
internal fun AppearanceCopyDialog(theme: AppTheme, onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by remember(theme.id) { mutableStateOf(L.settings.themeFonts.copyDefaultName(theme.name)) }
    var showNameError by remember(theme.id) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(L.settings.themeFonts.builtInCopyTitle, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    L.settings.themeFonts.builtInCopyBody(theme.name),
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(60); if (it.isNotBlank()) showNameError = false },
                    label = { Text(L.settings.themeFonts.copyNameLabel) },
                    singleLine = true,
                    isError = showNameError,
                    modifier = Modifier.fillMaxWidth()
                )
                if (showNameError) {
                    Text(
                        L.settings.themeFonts.nameRequired,
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val trimmed = name.trim()
                if (trimmed.isBlank()) showNameError = true else onCreate(trimmed)
            }) { Text(L.settings.themeFonts.createCopy) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.common.cancel) } }
    )
}
