package ai.antigem.ui.studio

import ai.antigem.data.agent.ModelProfile
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.ThinkingPreference
import ai.antigem.i18n.L
import androidx.compose.ui.draw.clipToBounds
import ai.antigem.theme.AppTheme
import ai.antigem.theme.CHAT_FONT_TUNING_KEY
import ai.antigem.theme.CODE_FONT_TUNING_KEY
import ai.antigem.theme.ChatPreviewScenario
import ai.antigem.theme.ComponentStyles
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
import ai.antigem.theme.SurfaceMaterial
import ai.antigem.theme.SurfaceWallpaper
import ai.antigem.theme.ThemeAppearance
import ai.antigem.theme.ThemeDraftPreview
import ai.antigem.theme.ThemeExtras
import ai.antigem.theme.ThemeFonts
import ai.antigem.theme.ThemeManager
import ai.antigem.theme.UI_FONT_TUNING_KEY
import ai.antigem.theme.chatPartBackground
import ai.antigem.theme.componentMaterial
import ai.antigem.theme.pageWallpaper
import ai.antigem.theme.rememberMaterialBlurDisabled
import ai.antigem.theme.sidebarWallpaper
import ai.antigem.theme.surfaceAmbient
import ai.antigem.theme.withFontTuning
import ai.antigem.ui.agents.AgentMark
import ai.antigem.ui.chat.ChatFeedCache
import ai.antigem.ui.chat.ChatFeedItem
import ai.antigem.ui.chat.ChatViewModelHolder
import ai.antigem.ui.chat.StepGroupPill
import ai.antigem.ui.chat.stepRailX
import ai.antigem.ui.chat.StepGroups
import ai.antigem.ui.claude.ControlChip
import ai.antigem.ui.components.AssistantMessageFooter
import ai.antigem.ui.components.ChatInputBar
import ai.antigem.ui.components.MarkdownBlock
import ai.antigem.ui.components.MarkdownBlockView
import ai.antigem.ui.components.ThinkingAccordion
import ai.antigem.ui.components.UserMessageBubble
import ai.antigem.ui.components.WaveDivider
import ai.antigem.ui.drawer.DETACHED_DRAWER_CORNER_DP
import ai.antigem.ui.drawer.FocusTarget
import ai.antigem.ui.drawer.PanelMode
import ai.antigem.ui.drawer.panelOptions
import ai.antigem.ui.drawer.scrim
import ai.antigem.ui.models.ActiveModelBadge
import ai.antigem.ui.models.ModelDefaultsRow
import ai.antigem.ui.models.ModelProfileState
import ai.antigem.ui.settings.SettingsRowGroup
import ai.antigem.ui.settings.SettingsRowItem
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DataUsage
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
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

internal fun StudioDataSource.liveDrawer(scene: PreviewScene): FocusTarget? =
    if (this != StudioDataSource.LIVE_CHAT) null else when (scene) {
        PreviewScene.SIDEBAR -> FocusTarget.History
        PreviewScene.CORE -> FocusTarget.Core
        else -> null
    }

@Composable
internal fun StudioLivePreview(
    theme: AppTheme,
    appearance: ThemeAppearance,
    scene: PreviewScene,
    scenario: ChatPreviewScenario,
    dataSource: StudioDataSource,
    interactive: Boolean,
    modifier: Modifier = Modifier
) {
    val drawer = dataSource.liveDrawer(scene)
    if ((scene == PreviewScene.CORE && drawer == null) || scene == PreviewScene.TERMINAL) {
        ThemeDraftPreview(
            theme = theme,
            appearance = appearance,
            scene = scene,
            modifier = modifier,
            fullScreen = true,
            scenario = scenario,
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
                PreviewScene.CHAT -> RealChatPreviewCanvas(
                    scenario = scenario,
                    dataSource = dataSource,
                    interactive = interactive
                )
                PreviewScene.SIDEBAR -> ShowcaseHistoryPreview(scenario)
                PreviewScene.SETTINGS -> RealSettingsPreviewCanvas()
                PreviewScene.SHEET -> RealSheetOverlayPreview(
                    scenario = scenario,
                    dataSource = dataSource
                )
                PreviewScene.DIALOG -> RealDialogOverlayPreview(
                    scenario = scenario,
                    dataSource = dataSource
                )
                PreviewScene.CORE, PreviewScene.TERMINAL -> Unit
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
private fun RealChatPreviewCanvas(
    scenario: ChatPreviewScenario,
    dataSource: StudioDataSource,
    interactive: Boolean
) {
    if (dataSource == StudioDataSource.LIVE_CHAT) {
        LiveChatCanvas(interactive)
        return
    }
    val windowColors = LocalWindowColors.current
    val scheme = MaterialTheme.colorScheme
    val messages = remember(scenario) { StudioShowcaseData.showcaseMessages(scenario) }
    val title = "Kirino theme studio"
    val agent = AgentKind.AGY
    val openStepGroups = remember(dataSource, scenario) {
        mutableStateMapOf<String, Boolean>().apply {
            // Start expanded in Tools scenario so tool cards + timeline rail are immediately visible.
            if (scenario == ChatPreviewScenario.TOOLS) put("steps_block_studio_a_tools_0", true)
        }
    }
    val rawFeed = remember(messages) {
        ChatFeedCache.buildFeedItems(
            messages = messages,
            selectedModelId = StudioShowcaseData.previewModel.id,
            dividers = true,
            modelName = { id ->
                when (id) {
                    "gemini-neon-high" -> "Gemini Neon (High)"
                    "claude-opus-5-5" -> "Claude Opus 5.5"
                    else -> id.substringAfterLast('/')
                }
            }
        )
    }
    val feedItems = remember(rawFeed, openStepGroups.toMap(), messages) {
        StepGroups.apply(
            items = rawFeed,
            enabled = true,
            minSteps = 2,
            expandedKeys = openStepGroups.keys.toSet(),
            messages = messages
        )
    }
    val listState = rememberLazyListState()
    val inputState = rememberTextFieldState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(scheme.background)
            .pageWallpaper()
    ) {
        // Real top bar chrome matching ChatScreen's ChatTopBar tokens & component material.
        val topBarColor = chatPartBackground()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .componentMaterial(ComponentStyles.TOP_BAR, RectangleShape, topBarColor)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(Icons.Outlined.Menu, null, tint = scheme.onSurface, modifier = Modifier.size(20.dp))
            AgentMark(agent, size = 20.dp)
            Text(
                text = title,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = scheme.onSurface.copy(alpha = 0.07f),
                border = BorderStroke(1.dp, scheme.onSurface.copy(alpha = 0.10f))
            ) {
                Row(
                    Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Outlined.FolderOpen, null, tint = windowColors.primary, modifier = Modifier.size(13.dp))
                    Text(
                        "kirino",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = scheme.onSurface
                    )
                }
            }
            Icon(Icons.Outlined.GridView, null, tint = scheme.onSurface.copy(alpha = 0.78f), modifier = Modifier.size(18.dp))
            Icon(Icons.Outlined.AutoAwesome, null, tint = scheme.onSurface.copy(alpha = 0.78f), modifier = Modifier.size(18.dp))
            Icon(Icons.Outlined.Add, null, tint = scheme.onSurface.copy(alpha = 0.78f), modifier = Modifier.size(19.dp))
        }

        // Real scrollable chat feed using production ChatFeedItem renderers.
        LazyColumn(
            state = listState,
            userScrollEnabled = interactive,
            contentPadding = PaddingValues(top = 6.dp, bottom = 10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            items(feedItems, key = { it.key }, contentType = { it.contentType }) { feedItem ->
                when (feedItem) {
                    is ChatFeedItem.Divider -> WaveDivider(label = feedItem.label)
                    is ChatFeedItem.User -> UserMessageBubble(
                        message = feedItem.message,
                        isLastUserMessage = false,
                        canEdit = false
                    )
                    is ChatFeedItem.AssistantThinking -> Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 2.dp)
                    ) {
                        ThinkingAccordion(
                            thoughtText = feedItem.thoughtText,
                            durationMs = feedItem.durationMs,
                            isStreaming = feedItem.isStreaming
                        )
                    }
                    is ChatFeedItem.StepGroup -> StepGroupPill(
                        group = feedItem,
                        onToggle = {
                            if (interactive) {
                                if (openStepGroups.remove(feedItem.key) == null) openStepGroups[feedItem.key] = true
                            }
                        },
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                    is ChatFeedItem.AssistantBlock -> {
                        val end = feedItem.timelineEnd
                        val progress = feedItem.block is MarkdownBlock.Paragraph
                        val rail = scheme.primary.copy(alpha = 0.35f)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .then(
                                    if (end == null) Modifier else Modifier.drawBehind {
                                        val rtl = layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl
                                        val x = stepRailX()
                                        val y = center.y
                                        drawLine(rail, Offset(x, 0f), Offset(x, if (end) y else size.height), 1.5.dp.toPx())
                                        if (!progress) {
                                            drawLine(rail, Offset(x, y), Offset(x + (if (rtl) -10f else 10f).dp.toPx(), y), 1.5.dp.toPx())
                                            drawCircle(rail, 3.dp.toPx(), Offset(x, y))
                                        }
                                    }.padding(start = if (progress) 30.dp else 24.dp)
                                )
                                .padding(vertical = 2.dp)
                        ) {
                            MarkdownBlockView(
                                block = feedItem.block,
                                isStreaming = false
                            )
                        }
                    }
                    is ChatFeedItem.AssistantFooter -> AssistantMessageFooter(
                        message = feedItem.message,
                        showStats = true,
                        modifier = if (!feedItem.onTimeline) Modifier else Modifier.drawBehind {
                            val x = stepRailX(16.dp)
                            val rail = scheme.primary.copy(alpha = 0.35f)
                            drawLine(rail, Offset(x, 0f), Offset(x, size.height), 1.5.dp.toPx())
                        }.padding(start = 30.dp),
                        canRetry = false
                    )
                    else -> Unit
                }
            }
        }

        // Real control chips strip right above the real ChatInputBar.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ControlChip(
                text = "Turbo",
                icon = Icons.Outlined.Bolt,
                color = windowColors.success,
                highlighted = true
            )
            ControlChip(
                text = "Thinking · High",
                icon = Icons.Outlined.Psychology,
                color = windowColors.primary,
                highlighted = true
            )
            ControlChip(
                text = "Context 48%",
                icon = Icons.Outlined.DataUsage,
                color = windowColors.success
            )
            ControlChip(
                text = "Prompts",
                icon = Icons.Outlined.Tune,
                color = scheme.onSurface.copy(alpha = 0.78f)
            )
        }

        // Real ChatInputBar (sandboxed: no-op callbacks, and inert when preview is non-interactive).
        Box(Modifier.fillMaxWidth()) {
            ChatInputBar(
                selectedModel = StudioShowcaseData.previewModel,
                quota = null,
                thinkingPreference = ThinkingPreference(),
                textFieldState = inputState,
                onOpenModelSelector = {},
                onOpenThinkingSelector = {},
                isStreaming = false,
                onSendMessage = {},
                onStopStreaming = {},
                voiceEnabled = false,
                voiceNotesEnabled = false
            )
            if (!interactive) {
                Box(
                    Modifier
                        .matchParentSize()
                        .pointerInput(Unit) { detectTapGestures { } }
                )
            }
        }
    }
}

@Composable
private fun ShowcaseHistoryPreview(scenario: ChatPreviewScenario) {
    val scheme = MaterialTheme.colorScheme
    val windowColors = LocalWindowColors.current
    val draftTheme = LocalWindowTheme.current
    val panels = panelOptions()
    val detached = panels.history != PanelMode.Classic
    val sidebarStyle = SurfaceWallpaper.styleOf(draftTheme, SurfaceKind.SIDEBAR)
    val sidebarMaterial = SurfaceMaterial.materialOf(draftTheme, SurfaceKind.SIDEBAR)
    val sidebarShape: Shape = if (detached) {
        RoundedCornerShape(sidebarStyle?.cornerDp?.coerceIn(0f, 48f)?.dp ?: DETACHED_DRAWER_CORNER_DP.dp)
    } else {
        DrawerBackdrop.sheetShape(DrawerBackdrop.cornerRadius(sidebarMaterial))
    }
    val focus = panels.resolved(FocusTarget.History)
    val scrimAllowed = DrawerBackdrop.contentBlurAllowed(rememberMaterialBlurDisabled() || panels.eco)
    val conversations = StudioShowcaseData.showcaseConversations

    Box(Modifier.fillMaxSize()) {
        RealChatPreviewCanvas(scenario, StudioDataSource.SHOWCASE, interactive = false)
        Box(
            Modifier
                .fillMaxSize()
                .background(focus.scrim(scrimAllowed))
                .pointerInput(Unit) { detectTapGestures { } }
        )
        Surface(
            shape = sidebarShape,
            color = scheme.surface.copy(alpha = sidebarMaterial.opacity ?: 0.94f),
            border = BorderStroke(1.dp, scheme.onSurface.copy(alpha = 0.10f)),
            modifier = Modifier
                .fillMaxHeight()
                .widthIn(max = 310.dp)
                .fillMaxWidth(0.80f)
                .padding(if (detached) 10.dp else 0.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .sidebarWallpaper()
                    .surfaceAmbient(SurfaceKind.SIDEBAR)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        L.settings.studio.sceneHistory,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    Surface(
                        shape = CircleShape,
                        color = windowColors.primary.copy(alpha = 0.14f)
                    ) {
                        Icon(
                            Icons.Outlined.Add,
                            null,
                            tint = windowColors.primary,
                            modifier = Modifier.padding(6.dp).size(16.dp)
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = scheme.onSurface.copy(alpha = 0.06f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Outlined.Search, null, tint = scheme.onSurface.copy(alpha = 0.5f), modifier = Modifier.size(16.dp))
                        Text("Search chats", fontSize = 12.5.sp, color = scheme.onSurface.copy(alpha = 0.5f))
                    }
                }
                HorizontalDivider(color = scheme.onSurface.copy(alpha = 0.08f))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    conversations.forEachIndexed { idx, conv ->
                        val active = idx == 0
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (active) windowColors.primary.copy(alpha = 0.14f) else Color.Transparent,
                            border = if (active) BorderStroke(1.dp, windowColors.primary.copy(alpha = 0.35f)) else null,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(9.dp)
                            ) {
                                AgentMark(conv.agent, size = 18.dp)
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        conv.title,
                                        fontSize = 13.sp,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                        color = scheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (conv.modelId.isNotBlank()) {
                                        Text(
                                            conv.modelId.substringAfterLast('/'),
                                            fontSize = 11.sp,
                                            color = scheme.onSurface.copy(alpha = 0.55f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                if (conv.isRunning) {
                                    Box(Modifier.size(7.dp).clip(CircleShape).background(windowColors.success))
                                }
                            }
                        }
                    }
                }
            }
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
private fun RealSheetOverlayPreview(
    scenario: ChatPreviewScenario,
    dataSource: StudioDataSource
) {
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
        RealChatPreviewCanvas(scenario = scenario, dataSource = dataSource, interactive = false)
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
private fun RealDialogOverlayPreview(
    scenario: ChatPreviewScenario,
    dataSource: StudioDataSource
) {
    val scheme = MaterialTheme.colorScheme
    val windowColors = LocalWindowColors.current
    val panels = panelOptions()
    val focus = panels.resolved(FocusTarget.Dialog)
    val scrimAllowed = DrawerBackdrop.contentBlurAllowed(rememberMaterialBlurDisabled() || panels.eco)

    Box(Modifier.fillMaxSize()) {
        RealChatPreviewCanvas(scenario = scenario, dataSource = dataSource, interactive = false)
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
