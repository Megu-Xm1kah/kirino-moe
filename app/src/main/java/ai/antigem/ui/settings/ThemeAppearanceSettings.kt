package ai.antigem.ui.settings

import ai.antigem.theme.PreviewScene
import ai.antigem.theme.ChatPreviewScenario
import ai.antigem.theme.ThemeDraftPreview
import ai.antigem.theme.ChatPreviewDisplay
import ai.antigem.theme.previewUiFontMultiplier
import ai.antigem.ui.studio.StudioDataSource
import ai.antigem.ui.studio.StudioLivePreview
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Density
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.FilledTonalButton
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberSliderState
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
import ai.antigem.theme.LocalWindowColors
import ai.antigem.theme.ThemeAppearance
import ai.antigem.ui.settings.search.SearchableSetting
import ai.antigem.ui.settings.search.searchableSetting

/**
 * Settings → Themes: a compact launcher for the full-screen appearance editor. The editor edits a local working
 * copy, so closing it keeps the shared font draft untouched and only Save applies the result.
 */
@Composable
fun ThemeAppearanceSettings(
    cardBg: Color,
    theme: AppTheme,
    appearance: ThemeAppearance,
    dirty: Boolean,
    onSave: (ThemeAppearance) -> Unit,
    onSaveColors: ((Map<String, Long>) -> Unit)? = null,
    onOpenFonts: (() -> Unit)? = null,
    onDuplicate: (() -> Unit)? = null,
    onOpenBundles: (() -> Unit)? = null,
    themeMode: String? = null,
    onSetThemeMode: ((String) -> Unit)? = null,
    onPickTheme: ((AppTheme) -> Unit)? = null,
    extraLayoutContent: (@Composable () -> Unit)? = null
) {
    var open by remember { mutableStateOf(false) }
    SearchableSetting(
        SettingsSection.THEMES,
        L.settings.themeAppearance.title,
        hint = L.settings.themeAppearance.hint,
        keywords = "appearance wallpaper material ambient font density bubbles theme editor"
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = cardBg,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                var scene by remember { mutableStateOf(PreviewScene.CHAT) }
                var scenario by remember { mutableStateOf(ChatPreviewScenario.RICH) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(L.settings.studio.activeTheme(theme.name), Modifier.weight(1f), fontWeight = FontWeight.Bold)
                    Text(
                        if (theme.builtIn) L.settings.studio.filterBuiltIn else L.settings.studio.custom,
                        Modifier.background(MaterialTheme.colorScheme.secondaryContainer, CircleShape)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                var source by remember { mutableStateOf(StudioDataSource.LIVE_CHAT) }
                AppearancePreview(theme, appearance, scene, scenario, source, { source = it })
                PreviewChoices(scene, scenario, { scene = it }, { scenario = it },
                    includeDialog = true, showScenarios = source == StudioDataSource.SHOWCASE)
                Column {
                    if (dirty) {
                        Text(
                            L.settings.themeAppearance.unsavedChanges,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = LocalWindowColors.current.primary
                        )
                    }
                }
                Button(
                    onClick = { open = true },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().height(48.dp).searchableSetting(
                        SettingsSection.THEMES,
                        L.settings.themeAppearance.openEditor,
                        hint = L.settings.themeAppearance.openEditorHint,
                        keywords = "customize appearance editor"
                    )
                ) {
                    Icon(Icons.Outlined.Tune, null, Modifier.size(19.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(L.settings.studio.openStudio, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (onDuplicate != null) FilledTonalButton(onDuplicate,
                        Modifier.weight(1f).searchableSetting(SettingsSection.THEMES, L.settings.studio.duplicate),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(4.dp)
                    ) { Text(L.settings.studio.duplicate, fontSize = 12.sp) }
                    if (onOpenBundles != null) FilledTonalButton(onOpenBundles,
                        Modifier.weight(1f).searchableSetting(SettingsSection.THEMES, L.settings.studio.bundlesAction),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(4.dp)
                    ) { Text(L.settings.studio.bundlesAction, fontSize = 12.sp) }
                }
            }
        }
    }
    if (open) {
        AppearanceEditorDialog(
            theme = theme,
            initialAppearance = appearance,
            galleryDirty = dirty,
            onDismiss = { open = false },
            onSaveColors = onSaveColors,
            onOpenFonts = onOpenFonts,
            themeMode = themeMode,
            onSetThemeMode = onSetThemeMode,
            onPickTheme = onPickTheme,
            extraLayoutContent = extraLayoutContent,
            onSave = { updated ->
                open = false
                onSave(updated)
            }
        )
    }
}

@Composable
internal fun AppearancePreview(
    theme: AppTheme,
    appearance: ThemeAppearance,
    scene: PreviewScene,
    scenario: ChatPreviewScenario,
    source: StudioDataSource,
    onSource: (StudioDataSource) -> Unit,
    chatDisplay: ChatPreviewDisplay? = null
) {
    var expanded by remember { mutableStateOf(false) }
    val live = source == StudioDataSource.LIVE_CHAT
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AppearanceChoice(L.nativestudio.live, live) { onSource(StudioDataSource.LIVE_CHAT) }
            AppearanceChoice(L.nativestudio.demo, !live) { onSource(StudioDataSource.SHOWCASE) }
        }
        IconButton(onClick = { expanded = true }) {
            Icon(Icons.Outlined.OpenInFull, L.components.codeBlock.fullscreen)
        }
    }
    val canvas: @Composable () -> Unit = {
        if (!live && chatDisplay != null) {
            ThemeDraftPreview(theme, appearance, scene, Modifier.fillMaxSize(), fullScreen = true,
                scenario = scenario, interactive = expanded, chatDisplay = chatDisplay, showDockedBar = false)
        } else {
            val density = LocalDensity.current
            val ratio = chatDisplay?.let { previewUiFontMultiplier(it) } ?: 1f
            CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale * ratio)) {
                StudioLivePreview(theme, appearance, scene, scenario, source, interactive = expanded,
                    modifier = Modifier.fillMaxSize())
            }
        }
    }
    val height = (LocalConfiguration.current.screenHeightDp * .46f).coerceIn(300f, 460f).dp
    Box(Modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(14.dp)).clearAndSetSemantics { }) {
        if (!expanded) canvas()
        // Block embedded controls without consuming the parent settings scroll.
        Box(Modifier.matchParentSize().pointerInput(Unit) {
            awaitPointerEventScope { while (true) awaitPointerEvent() }
        })
    }
    if (expanded) {
        Dialog(onDismissRequest = { expanded = false }, properties = DialogProperties(
            usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOn
        )) {
            Surface(Modifier.fillMaxSize()) {
                Column {
                    TextButton(onClick = { expanded = false }, modifier = Modifier.align(Alignment.End)) {
                        Text(L.common.close)
                    }
                    Box(Modifier.weight(1f).fillMaxWidth()) { canvas() }
                }
            }
        }
    }
}

@Composable
internal fun PreviewChoices(
    scene: PreviewScene,
    scenario: ChatPreviewScenario,
    onScene: (PreviewScene) -> Unit,
    onScenario: (ChatPreviewScenario) -> Unit,
    includeDialog: Boolean = false,
    showScenarios: Boolean = true
) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        listOf(
            PreviewScene.CHAT to L.settings.studio.sceneChat,
            PreviewScene.SIDEBAR to L.settings.studio.sceneHistory,
            PreviewScene.CORE to L.settings.studio.sceneCore,
            PreviewScene.SHEET to L.settings.studio.sceneSheet,
            PreviewScene.SETTINGS to L.settings.studio.sceneSettings,
            PreviewScene.TERMINAL to L.settings.studio.sceneTerminal,
            PreviewScene.DIALOG to L.settings.studio.sceneDialog
        ).forEach { (item, label) ->
            if (includeDialog || item != PreviewScene.DIALOG) AppearanceChoice(label, scene == item) { onScene(item) }
        }
    }
    if (showScenarios && scene in listOf(PreviewScene.CHAT, PreviewScene.SIDEBAR, PreviewScene.CORE, PreviewScene.SHEET, PreviewScene.DIALOG)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            listOf(
                ChatPreviewScenario.RICH to L.settings.studio.scenarioRich,
                ChatPreviewScenario.THINKING to L.settings.studio.scenarioThinking,
                ChatPreviewScenario.TOOLS to L.settings.studio.scenarioTools,
                ChatPreviewScenario.CODE to L.settings.studio.scenarioCode,
                ChatPreviewScenario.CONVERSATION to L.settings.studio.scenarioConversation
            ).forEach { (item, label) -> AppearanceChoice(label, scenario == item) { onScenario(item) } }
        }
    }
}

@Composable
internal fun AppearanceChoice(label: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val windowColors = LocalWindowColors.current
    Text(
        text = label,
        fontSize = 12.5.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        color = when {
            !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
            selected -> MaterialTheme.colorScheme.onPrimaryContainer
            else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
        },
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(
                1.dp,
                if (selected) windowColors.primary.copy(alpha = 0.55f) else Color.Transparent,
                RoundedCornerShape(14.dp)
            )
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 8.dp)
    )
}

@Composable
internal fun AppearanceSlider(
    title: String,
    value: Float?,
    inheritedValue: Float,
    range: ClosedFloatingPointRange<Float>,
    format: (Float) -> String,
    numericSpec: AppearanceNumericSpec = AppearanceNumericSpec(),
    inheritedDisplay: String? = null,
    enabled: Boolean = true,
    onChange: (Float?) -> Unit,
    onClear: (() -> Unit)? = null,
    onChangeFinished: (() -> Unit)? = null
) {
    val windowColors = LocalWindowColors.current
    var editValue by remember { mutableStateOf(false) }
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 0.6f else 0.3f)
    val interactionSource = remember { MutableInteractionSource() }
    val currentValue = (value ?: inheritedValue).coerceIn(range.start, range.endInclusive)
    val sliderState = rememberSliderState(value = currentValue, trackRange = range)
    sliderState.value = currentValue
    val sliderColors = SliderDefaults.colors(
        thumbColor = windowColors.primary,
        activeTrackColor = windowColors.primary,
        inactiveTrackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f),
        disabledThumbColor = windowColors.primary.copy(alpha = 0.35f),
        disabledActiveTrackColor = windowColors.primary.copy(alpha = 0.25f),
        disabledInactiveTrackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    )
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
                if (value == null) {
                    L.settings.themeAppearance.inheritedEffective(inheritedDisplay ?: format(currentValue))
                } else format(value),
                fontSize = 11.5.sp,
                fontWeight = if (value == null) FontWeight.Normal else FontWeight.SemiBold,
                color = if (value != null && enabled) windowColors.primary else muted,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(windowColors.primary.copy(alpha = if (value == null) .05f else .12f))
                    .clickable(enabled = enabled, role = Role.Button) { editValue = true }
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            )
            if (value != null) {
                Spacer(Modifier.width(4.dp))
                IconButton(
                    onClick = { if (onClear != null) onClear() else onChange(null) },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(Icons.Outlined.RestartAlt, L.settings.themeAppearance.clearOverride,
                        tint = windowColors.primary, modifier = Modifier.size(19.dp))
                }
            }
        }
        Slider(
            state = sliderState,
            onValueChange = { if (enabled) onChange(it.coerceIn(range.start, range.endInclusive)) },
            modifier = Modifier.fillMaxWidth().height(48.dp).semantics { contentDescription = title },
            enabled = enabled,
            onValueChangeFinished = onChangeFinished,
            colors = sliderColors,
            interactionSource = interactionSource,
            thumb = {
                Box(
                    Modifier
                        .size(22.dp)
                        .border(3.dp, MaterialTheme.colorScheme.surface, CircleShape)
                        .clip(CircleShape)
                        .background(if (enabled) windowColors.primary else windowColors.primary.copy(alpha = 0.35f))
                )
            },
            track = { state ->
                SliderDefaults.Track(
                    sliderState = state,
                    modifier = Modifier.height(7.dp),
                    enabled = enabled,
                    colors = sliderColors
                )
            }
        )
    }
    if (editValue) {
        AppearanceNumericEntryDialog(
            title = title,
            initialValue = value ?: inheritedValue,
            spec = numericSpec,
            range = range,
            onDismiss = { editValue = false },
            onConfirm = { newValue ->
                editValue = false
                onChange(newValue)
                onChangeFinished?.invoke()
            }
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
