package ai.antigem.ui.studio

import ai.antigem.data.agent.ModelProfile
import ai.antigem.domain.model.AgentKind
import ai.antigem.i18n.L
import androidx.compose.ui.draw.clipToBounds
import ai.antigem.theme.AppTheme
import ai.antigem.theme.CHAT_FONT_TUNING_KEY
import ai.antigem.theme.CODE_FONT_TUNING_KEY
import ai.antigem.theme.DrawerBackdrop
import ai.antigem.theme.drawerContentBackdrop
import ai.antigem.theme.hasSurfaceWallpaper
import ai.antigem.theme.rememberSurfaceMaterial
import ai.antigem.theme.themeWallpaper
import ai.antigem.ui.chat.StudioChatContent
import ai.antigem.ui.core.StudioCoreDrawer
import ai.antigem.ui.drawer.StudioHistoryDrawer
import ai.antigem.theme.LocalChatFontFamily
import ai.antigem.theme.LocalChatFontTuning
import ai.antigem.theme.LocalCodeFontTuning
import ai.antigem.theme.LocalIsDarkTheme
import ai.antigem.theme.LocalMonoFontFamily
import ai.antigem.theme.LocalWindowColors
import ai.antigem.theme.LocalWindowTheme
import ai.antigem.theme.PreviewScene
import ai.antigem.theme.SurfaceKind
import ai.antigem.theme.ThemeAppearance
import ai.antigem.theme.ThemeDraftPreview
import ai.antigem.theme.ThemeExtras
import ai.antigem.theme.ThemeFonts
import ai.antigem.theme.ThemeManager
import ai.antigem.theme.UI_FONT_TUNING_KEY
import ai.antigem.theme.pageWallpaper
import ai.antigem.theme.rememberMaterialBlurDisabled
import ai.antigem.theme.withFontTuning
import ai.antigem.ui.agents.AgentMark
import ai.antigem.ui.chat.ChatViewModelHolder
import ai.antigem.ui.drawer.FocusTarget
import ai.antigem.ui.drawer.panelOptions
import ai.antigem.ui.drawer.scrim
import ai.antigem.ui.models.ActiveModelBadge
import ai.antigem.ui.models.ModelDefaultsRow
import ai.antigem.ui.models.ModelProfileState
import ai.antigem.ui.settings.SettingsRowGroup
import ai.antigem.ui.settings.SettingsRowItem
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Provides the draft [AppTheme] and [ThemeAppearance] through the exact same CompositionLocals that
 * `GeminiTheme` installs at runtime, so real Kirino composables render with 100% production fidelity.
 */
@Composable
internal fun DraftThemeScope(
    theme: AppTheme,
    appearance: ThemeAppearance,
    content: @Composable () -> Unit
) {
    val draftTheme = remember(theme, appearance) { theme.copy(appearance = appearance) }
    val scheme = remember(draftTheme) { ThemeManager.schemeOf(draftTheme) }
    val windowColors = remember(draftTheme) { ThemeManager.colorsOf(draftTheme) }
    val uiTuning = appearance.typography?.get(UI_FONT_TUNING_KEY)
    val chatTuning = appearance.typography?.get(CHAT_FONT_TUNING_KEY)
    val codeTuning = appearance.typography?.get(CODE_FONT_TUNING_KEY)
    val baseTypography = remember(draftTheme.id) { ThemeExtras.typographyFor(draftTheme.id) }
    val uiFontFamily = ThemeFonts.rememberThemeFont(appearance.uiFont, uiTuning?.weight, uiTuning?.italic)
    val typography = remember(baseTypography, uiFontFamily, uiTuning) {
        ThemeFonts.withFontFamily(baseTypography, uiFontFamily).withFontTuning(uiTuning)
    }
    val chatFontFamily = ThemeFonts.rememberThemeFont(
        appearance.chatFont ?: appearance.uiFont,
        chatTuning?.weight,
        chatTuning?.italic
    )
    val monoFontFamily = ThemeFonts.rememberThemeFont(
        appearance.monoFont,
        codeTuning?.weight,
        codeTuning?.italic
    ) ?: FontFamily.Monospace

    CompositionLocalProvider(
        ai.antigem.ui.chat.LocalStudioReadOnly provides true,
        LocalIsDarkTheme provides draftTheme.dark,
        LocalWindowTheme provides draftTheme,
        LocalWindowColors provides windowColors,
        LocalChatFontFamily provides chatFontFamily,
        LocalChatFontTuning provides chatTuning,
        LocalCodeFontTuning provides codeTuning,
        LocalMonoFontFamily provides monoFontFamily,
        LocalContentColor provides scheme.onSurface
    ) {
        MaterialTheme(
            colorScheme = scheme,
            typography = typography,
            content = content
        )
    }
}

internal fun liveDrawer(scene: PreviewScene): FocusTarget? =
    when (scene) {
        PreviewScene.SIDEBAR -> FocusTarget.History
        PreviewScene.CORE -> FocusTarget.Core
        else -> null
    }

@Composable
internal fun StudioLivePreview(
    theme: AppTheme,
    appearance: ThemeAppearance,
    scene: PreviewScene,
    interactive: Boolean,
    modifier: Modifier = Modifier
) {
    val drawer = liveDrawer(scene)
    if (scene == PreviewScene.TERMINAL) {
        ThemeDraftPreview(
            theme = theme,
            appearance = appearance,
            scene = scene,
            modifier = modifier,
            fullScreen = true,
            interactive = interactive
        )
        return
    }

    DraftThemeScope(theme = theme, appearance = appearance) {
        val scheme = MaterialTheme.colorScheme
        Box(
            modifier = modifier
                .fillMaxSize()
                .clipToBounds()
                .background(scheme.background)
        ) {
            if (drawer != null) {
                LiveChatCanvas(interactive = false, drawer = drawer)
            } else when (scene) {
                PreviewScene.CHAT -> LiveChatCanvas(interactive)
                PreviewScene.SETTINGS -> RealSettingsPreviewCanvas()
                PreviewScene.SHEET -> RealSheetOverlayPreview()
                PreviewScene.DIALOG -> RealDialogOverlayPreview()
                PreviewScene.SIDEBAR, PreviewScene.CORE, PreviewScene.TERMINAL -> Unit
            }
        }
    }
}

@Composable
private fun LiveChatCanvas(interactive: Boolean, drawer: FocusTarget? = null) {
    val vm = ChatViewModelHolder.peek()
    Box(Modifier.fillMaxSize()) {
        val backdrop = if (drawer == null) Modifier else {
            val panels = panelOptions()
            Modifier.drawerContentBackdrop(
                material = rememberSurfaceMaterial(SurfaceKind.SIDEBAR),
                hasSidebarWallpaper = hasSurfaceWallpaper(SurfaceKind.SIDEBAR),
                drawerVisible = remember(drawer) { mutableStateOf(drawer == FocusTarget.History) },
                materialBlurDisabled = rememberMaterialBlurDisabled() || panels.eco,
                focusDp = panels.resolved(drawer).radius,
                coreOpen = drawer == FocusTarget.Core,
                instant = true,
                exitMs = panels.exitMs
            )
        }
        Box(Modifier.fillMaxSize().then(backdrop).themeWallpaper()) {
            if (vm != null) StudioChatContent(vm, interactive)
        }
        // Each production drawer owns its scrim.
        when (drawer) {
            FocusTarget.History -> StudioHistoryDrawer(vm)
            FocusTarget.Core -> StudioCoreDrawer(vm)
            else -> Unit
        }
    }
}

@Composable
private fun RealSettingsPreviewCanvas() {
    val scheme = MaterialTheme.colorScheme
    val windowColors = LocalWindowColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(scheme.background)
            .pageWallpaper()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            L.settings.dialog.settingsPreferences,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = scheme.onSurface,
            modifier = Modifier.padding(start = 4.dp)
        )
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = windowColors.surface.copy(alpha = 0.78f),
            border = BorderStroke(0.75.dp, windowColors.border.copy(alpha = 0.24f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Outlined.Search, null, tint = windowColors.textSecondary, modifier = Modifier.size(17.dp))
                Text(L.settings.search.searchSettings, fontSize = 13.sp, color = windowColors.textSecondary)
            }
        }
        // Compact 2-column harness preview matching the redesigned Settings home.
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                Triple(AgentKind.AGY, "Antigravity", L.common.ready to windowColors.success),
                Triple(AgentKind.OPENCODE, "OpenCode", L.common.ready to windowColors.success)
            ).forEach { (kind, name, status) ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = windowColors.surface.copy(alpha = 0.80f),
                    border = BorderStroke(0.75.dp, windowColors.border.copy(alpha = 0.22f)),
                    modifier = Modifier.weight(1f)
                ) {
                    Row(
                        Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AgentMark(kind, size = 20.dp)
                        Column(Modifier.weight(1f)) {
                            Text(name, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Box(Modifier.size(6.dp).clip(CircleShape).background(status.second))
                                Text(status.first, fontSize = 10.5.sp, color = status.second, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            }
        }
        SettingsRowGroup(
            items = listOf(
                SettingsRowItem(Icons.Outlined.Palette, windowColors.accentPink, L.settings.dialog.appearance, LocalWindowTheme.current.name) {},
                SettingsRowItem(Icons.Outlined.Dns, windowColors.info, L.settings.dialog.whereAgentsRun, L.settings.dialog.online, windowColors.success) {},
                SettingsRowItem(Icons.Outlined.Terminal, windowColors.accentIndigo, L.common.terminal, L.settings.dialog.local) {},
                SettingsRowItem(Icons.Outlined.SmartToy, windowColors.primary, L.settings.dialog.agents, L.settings.dialog.allAgents) {}
            ),
            cardBg = windowColors.surface.copy(alpha = 0.82f)
        )
    }
}

@Composable
private fun RealSheetOverlayPreview() {
    val scheme = MaterialTheme.colorScheme
    val windowColors = LocalWindowColors.current
    val panels = panelOptions()
    val focus = panels.resolved(FocusTarget.Sheet)
    val scrimAllowed = DrawerBackdrop.contentBlurAllowed(rememberMaterialBlurDisabled() || panels.eco)
    val sampleEfforts = remember { listOf("low", "medium", "high") }
    var sandboxProfile by remember { mutableStateOf(ModelProfile("notools", null)) }
    // Pure in-memory state so interacting with the Studio Sheet preview never mutates real model_profiles_v1 prefs.
    val sampleProfile = remember {
        ModelProfileState(
            read = { sandboxProfile },
            write = { field, value ->
                sandboxProfile = when (field) {
                    "mode" -> sandboxProfile.copy(mode = value?.ifBlank { null })
                    "effort" -> sandboxProfile.copy(effort = value?.ifBlank { null })
                    else -> sandboxProfile
                }
            },
            effortsProvider = { sampleEfforts }
        )
    }

    Box(Modifier.fillMaxSize()) {
        LiveChatCanvas(interactive = false)
        Box(
            Modifier
                .fillMaxSize()
                .background(focus.scrim(scrimAllowed))
                .pointerInput(Unit) { detectTapGestures { } }
        )
        Surface(
            shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
            color = scheme.background,
            border = BorderStroke(1.dp, scheme.onSurface.copy(alpha = 0.10f)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
        ) {
            Column(
                Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    Modifier
                        .align(Alignment.CenterHorizontally)
                        .size(width = 40.dp, height = 4.dp)
                        .clip(CircleShape)
                        .background(scheme.onSurface.copy(alpha = 0.25f))
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AgentMark(AgentKind.OPENCODE, size = 22.dp)
                    Text(L.common.selectModel, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = scheme.onSurface)
                }
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = windowColors.card,
                    border = BorderStroke(1.5.dp, windowColors.primary.copy(alpha = 0.7f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("gemini-helium", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = scheme.onSurface)
                                Text("Gemini Web (local) · 1048K context", fontSize = 11.5.sp, color = scheme.onSurface.copy(alpha = 0.6f))
                            }
                            ActiveModelBadge(windowColors.primary)
                        }
                        Spacer(Modifier.height(7.dp))
                        ModelDefaultsRow(
                            state = sampleProfile,
                            modes = listOf("build", "plan", "notools"),
                            efforts = listOf("low", "medium", "high"),
                            accent = windowColors.primary
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}

@Composable
private fun RealDialogOverlayPreview() {
    val scheme = MaterialTheme.colorScheme
    val windowColors = LocalWindowColors.current
    val panels = panelOptions()
    val focus = panels.resolved(FocusTarget.Dialog)
    val scrimAllowed = DrawerBackdrop.contentBlurAllowed(rememberMaterialBlurDisabled() || panels.eco)

    Box(Modifier.fillMaxSize()) {
        LiveChatCanvas(interactive = false)
        Box(
            Modifier
                .fillMaxSize()
                .background(focus.scrim(scrimAllowed))
                .pointerInput(Unit) { detectTapGestures { } }
        )
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = scheme.surface,
            border = BorderStroke(1.dp, scheme.onSurface.copy(alpha = 0.10f)),
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth(0.86f)
        ) {
            Column(
                Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Outlined.Check, null, tint = windowColors.primary, modifier = Modifier.size(20.dp))
                    Text("Save theme changes?", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = scheme.onSurface)
                }
                Text(
                    "Your updated wallpaper, surface material, typography, and colors will apply immediately across chats and drawers.",
                    fontSize = 13.sp,
                    color = scheme.onSurface.copy(alpha = 0.72f)
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = {}) { Text(L.common.cancel) }
                    Spacer(Modifier.width(6.dp))
                    Button(onClick = {}) { Text(L.common.save) }
                }
            }
        }
    }
}
