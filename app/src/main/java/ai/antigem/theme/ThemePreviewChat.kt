package ai.antigem.theme

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.i18n.L
import ai.antigem.ui.drawer.panelOptions
import ai.antigem.ui.agents.AgentMark
import ai.antigem.domain.model.AgentKind
import ai.antigem.ui.claude.ControlChip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

@Composable
internal fun FullScreenChatSample(
    scheme: androidx.compose.material3.ColorScheme,
    topBar: PreviewComponent,
    composer: PreviewComponent,
    bubbles: PreviewComponent,
    code: PreviewComponent,
    bubbleMaterial: ChatBubbleMaterial,
    hasWallpaper: Boolean,
    card: Color,
    border: Color,
    fonts: PreviewFonts,
    scenario: ChatPreviewScenario,
    interactive: Boolean,
    tokens: Map<String, Long>,
    chatDisplay: ChatPreviewDisplay,
    thinking: PreviewComponent,
    tools: PreviewComponent
) {
    val local = LocalDensity.current
    val ratio = chatDisplay.fontScale / chatDisplay.appFontScale.coerceAtLeast(.1f)
    val topMaterial = topBar.material
    val composerMaterial = composer.material
    val topShape: Shape = topMaterial.cornerDp?.let { DrawerBackdrop.headerShape(it) } ?: RectangleShape
    val composerShape = composerMaterial.cornerDp?.let { RoundedCornerShape(it) } ?: RoundedCornerShape(24.dp)
    val topBlurFallback = (topMaterial.blurDp ?: 0.dp) > 0.dp
    val topFill = SurfaceMaterial.withOpacity(
        scheme.background,
        topMaterial.opacity ?: when {
            topBlurFallback -> 0.80f
            hasWallpaper -> 0f
            else -> 1f
        }
    )
    val composerBlurFallback = (composerMaterial.blurDp ?: 0.dp) > 0.dp
    val composerFill = SurfaceMaterial.withOpacity(
        card,
        composerMaterial.opacity ?: if (composerBlurFallback) 0.80f else 1f
    )
    val borderColor = scheme.outline.copy(alpha = 0.7f)
    val bubbleShape = SurfaceMaterial.bubbleShape(bubbleMaterial)
    val bubbleBorderFallback = when (bubbleMaterial.style) {
        BubbleStyle.OUTLINED -> scheme.outline.copy(alpha = 0.7f)
        BubbleStyle.GLASS -> scheme.onSurface.copy(alpha = 0.18f)
        else -> scheme.onSurface.copy(alpha = 0.22f)
    }
    val bubbleBorderWidth = SurfaceMaterial.borderWidth(bubbleMaterial)
    val bubbleFallbackWidth = if (bubbleBorderWidth > 0.dp || bubbleMaterial.style == BubbleStyle.OUTLINED) bubbleBorderWidth.takeIf { it > 0.dp } ?: 1.dp else 0.dp
    val gap = when (bubbleMaterial.density) {
        ChatDensity.COMPACT -> 6.dp
        ChatDensity.NORMAL -> 10.dp
        ChatDensity.COZY -> 14.dp
    }
    val density = bubbleMaterial.density
    val bubblePadH = when (density) {
        ChatDensity.COMPACT -> 10.dp
        ChatDensity.NORMAL -> 14.dp
        ChatDensity.COZY -> 16.dp
    }
    val bubblePadV = when (density) {
        ChatDensity.COMPACT -> 6.dp
        ChatDensity.NORMAL -> 9.dp
        ChatDensity.COZY -> 12.dp
    }
    val chatSmall = fonts.chat(MaterialTheme.typography.bodySmall)
    val codeStyle = fonts.code(MaterialTheme.typography.bodySmall)
    val codeShape = RoundedCornerShape(code.material.cornerDp ?: 12.dp)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val short = maxHeight < 300.dp
        val wide = maxWidth >= 360.dp
        val prefs = rememberPreviewPrefs()
        val header = remember(prefs) { prefs.getChatHeaderItemsSync() }
        Column(Modifier.fillMaxSize().then(if (short) Modifier.verticalScroll(rememberScrollState()) else Modifier)) {
            if (!prefs.getChatHeaderHiddenSync()) Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .drawBehind {
                        drawSurfaceMaterial(
                            shape = topShape,
                            fill = topFill,
                            borderWidth = 0.dp,
                            borderColor = Color.Transparent
                        )
                    }
                    .appearanceTintBehind(topBar.tint, topShape)
                    .appearanceBorder(
                        style = topBar.style,
                        edge = AppearanceEdge.HEADER,
                        shape = topShape,
                        fallbackColor = borderColor,
                        fallbackWidth = 0.dp
                    )
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(Icons.Outlined.Menu, null, tint = scheme.onSurface, modifier = Modifier.size(21.dp))
                AgentMark(AgentKind.CODEX, size = 18.dp)
                Text(L.settings.studio.sampleTitle, Modifier.weight(1f), style = fonts.ui(MaterialTheme.typography.titleSmall),
                    fontWeight = FontWeight.Bold, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (wide) ControlChip("kirino", icon = Icons.Outlined.Info, color = scheme.primary)
                if ("core" in header) Icon(Icons.Outlined.Dashboard, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                Icon(if (panelOptions().companionShortcut) Icons.Outlined.AutoAwesome else Icons.Outlined.PictureInPictureAlt,
                    null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                if ("newchat" in header) Icon(Icons.Outlined.Add, null, tint = scheme.onSurface, modifier = Modifier.size(21.dp))
            }
            CompositionLocalProvider(LocalDensity provides Density(local.density, local.fontScale * ratio)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (short) Modifier else Modifier.weight(1f).verticalScroll(rememberScrollState()))
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(gap)
                ) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        Text(
                            text = when (scenario) {
                                ChatPreviewScenario.TOOLS -> "Update the panel defaults and run the tests."
                                ChatPreviewScenario.THINKING -> "How should the drawer handle blur?"
                                else -> L.settings.studio.sampleRequest
                            },
                            modifier = Modifier
                                .fillMaxWidth(0.72f)
                                .chatBubbleBackground(bubbleMaterial)
                                .background(token(tokens, "user_bubble", Color.Transparent).let {
                                    it.copy(alpha = it.alpha * bubbleMaterial.opacity * when (bubbleMaterial.style) {
                                        BubbleStyle.OUTLINED -> .25f
                                        BubbleStyle.GLASS -> .55f
                                        else -> 1f
                                    })
                                }, bubbleShape)
                                .appearanceTintBehind(bubbles.tint, bubbleShape)
                                .appearanceBorder(
                                    style = bubbles.style,
                                    edge = AppearanceEdge.COMPONENT,
                                    shape = bubbleShape,
                                    fallbackColor = bubbleBorderFallback,
                                    fallbackWidth = bubbleFallbackWidth
                                )
                                .padding(horizontal = bubblePadH, vertical = bubblePadV),
                            style = chatSmall,
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                            color = scheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    val rich = scenario == ChatPreviewScenario.RICH
                    val reasoning = scenario == ChatPreviewScenario.THINKING
                    val actions = scenario == ChatPreviewScenario.TOOLS
                    if (reasoning || rich) {
                        Step("Thought for 3.4s", Icons.Outlined.Psychology, thinking, interactive, reasoning,
                            token(tokens, "thinking_bg", scheme.surfaceContainerLow)) {
                            Text("Check the panel settings first. If blur is unavailable, keep the text readable with a stronger scrim.",
                                style = chatSmall, color = scheme.onSurfaceVariant)
                        }
                    }
                    val grouped = chatDisplay.groupAgentSteps || reasoning
                    val steps: @Composable () -> Unit = {
                        ToolSteps(tokens, tools, interactive, actions)
                    }
                    if (grouped) {
                        Step("3 agent steps · 4.2s", Icons.Outlined.Layers, tools, interactive, actions, card) { steps() }
                    } else if (actions || rich) steps()
                    Text(when {
                        reasoning -> "Use the panel radius when supported and fall back to dimming on older devices."
                        actions -> "The tests passed. Ready to preview the changes."
                        else -> L.settings.studio.sampleReply
                    }, style = chatSmall, color = scheme.onSurface)
                    if (rich || scenario == ChatPreviewScenario.CODE) {
                        Text("A reusable greeting", fontWeight = FontWeight.Bold, style = chatSmall)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("• Add ", style = chatSmall)
                            Text("greet()", Modifier.background(scheme.surfaceVariant, RoundedCornerShape(5.dp))
                                .padding(horizontal = 5.dp), style = codeStyle)
                            Text(" to Main.kt", style = chatSmall)
                        }
                        Text("• Pass the number of guests", style = chatSmall)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(codeShape)
                                .background(token(tokens, "code_bg", card), codeShape)
                                .previewAppearanceComponent(
                                    component = code,
                                    shape = codeShape,
                                    fallbackFill = token(tokens, "code_bg", card),
                                    borderFallbackColor = border.copy(alpha = 0.6f)
                                )
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text("KOTLIN", Modifier.weight(1f), style = fonts.ui(MaterialTheme.typography.labelSmall),
                                    color = scheme.primary, fontWeight = FontWeight.Bold)
                                Icon(Icons.Outlined.OpenInFull, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(15.dp))
                                Icon(Icons.Outlined.ContentCopy, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(15.dp))
                            }
                            Box(Modifier.fillMaxWidth().height(1.dp).background(border.copy(alpha = .4f)))
                            Spacer(Modifier.height(5.dp))
                            val ink = token(tokens, "code_text", scheme.onSurface)
                            Text(buildAnnotatedString {
                                fun part(kind: String, source: String, fallback: Color = ink) {
                                    withStyle(SpanStyle(color = token(tokens, "syntax_$kind", fallback))) { append(source) }
                                }
                                part("comment", "// Welcome guests\n", scheme.onSurfaceVariant)
                                part("annotation", "@JvmOverloads\n", scheme.tertiary)
                                part("keyword", "fun ", scheme.primary)
                                part("function", "greet", scheme.secondary)
                                part("punctuation", "(")
                                append("count: ")
                                part("type", "Int", scheme.tertiary)
                                append(" = ")
                        part("number", "1", scheme.secondary)
                        part("punctuation", ") {\n    ")
                                part("control", "if ", scheme.primary)
                                part("punctuation", "(")
                                append("count > ")
                                part("number", "0", scheme.secondary)
                                part("punctuation", ") ")
                                part("function", "println", scheme.secondary)
                                part("punctuation", "(")
                                part("string", "\"Hello!\"", scheme.tertiary)
                                part("punctuation", ")\n}")
                            }, style = codeStyle, color = ink, fontFamily = LocalMonoFontFamily.current)
                        }
                        Row(Modifier.height(IntrinsicSize.Min)) {
                            Spacer(Modifier.fillMaxHeight().width(3.dp).background(scheme.primary))
                            Text("Only positive counts print a greeting.", Modifier.padding(start = 10.dp),
                                style = chatSmall, color = scheme.onSurfaceVariant)
                        }
                    } else if (scenario == ChatPreviewScenario.CONVERSATION) {
                        Text("What will I see?", Modifier.align(Alignment.End).chatBubbleBackground(bubbleMaterial)
                            .padding(bubblePadH, bubblePadV), style = chatSmall)
                        Text("The terminal prints “Hello!” on its own line.", style = chatSmall)
                    }
                    if (chatDisplay.showMessageStats) Text(
                        "↓ 614 · ↑ 789 · 94% cache · 4.2s" + if (chatDisplay.showReplyCost) " · \$0.012" else "",
                        color = scheme.onSurfaceVariant, style = codeStyle, fontSize = 11.sp
                    )
                }
            }
            val options = panelOptions()
            val first = chatDisplay.contextFirst ?: options.contextFirst
            val dense = chatDisplay.densePills
            val chipScale = when {
                dense == null || dense == options.dense -> 1f
                dense -> .83f
                else -> 1.18f
            }
            CompositionLocalProvider(LocalDensity provides Density(local.density * chipScale, local.fontScale)) {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (first) ControlChip(L.chat.agyChatControls.contextPercent(65), icon = Icons.Outlined.DataUsage, color = scheme.tertiary)
                    ControlChip(L.codex.chatUi.plan, icon = Icons.Outlined.Lightbulb, color = scheme.tertiary)
                    ControlChip(L.settings.studio.sampleAccess, icon = Icons.Outlined.WarningAmber, color = scheme.secondary, highlighted = true)
                    ControlChip(L.codex.chatUi.reasoningCodexeffortlabel("Max"), icon = Icons.Outlined.Psychology, color = scheme.primary, highlighted = true)
                    if (!first) ControlChip(L.chat.agyChatControls.contextPercent(65), icon = Icons.Outlined.DataUsage, color = scheme.tertiary)
                    ControlChip(L.codex.chatUi.limits, icon = Icons.Outlined.Info, color = scheme.onSurfaceVariant)
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                        .drawBehind {
                            drawSurfaceMaterial(
                                shape = composerShape,
                                fill = composerFill,
                                borderWidth = 0.dp,
                                borderColor = Color.Transparent
                            )
                        }
                        .appearanceTintBehind(composer.tint, composerShape)
                        .appearanceBorder(
                            style = composer.style,
                            edge = AppearanceEdge.COMPONENT,
                            shape = composerShape,
                            fallbackColor = border.copy(alpha = 0.75f),
                            fallbackWidth = 1.dp
                        )
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(15.dp)
                ) {
                    Text(L.chat.screen.askAQuestionBrainstormIdeasOr, style = fonts.chat(MaterialTheme.typography.bodyMedium),
                        color = scheme.onSurfaceVariant.copy(alpha = .72f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Outlined.Add, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                        Icon(Icons.Outlined.Lock, null, tint = scheme.primary, modifier = Modifier.size(19.dp))
                        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                            ControlChip("GPT-6.3-Astra", icon = Icons.Outlined.AutoAwesome, color = scheme.onSurface)
                            ControlChip("/", color = scheme.onSurfaceVariant)
                            ControlChip("3", icon = Icons.Outlined.Layers, color = scheme.primary)
                        }
                        Icon(Icons.Outlined.ArrowUpward, null, tint = scheme.onPrimary,
                            modifier = Modifier.size(34.dp).background(scheme.primary, CircleShape).padding(6.dp))
                    }
                }
            }
            }
        }
    }

@Composable
private fun Step(
    label: String, icon: ImageVector, component: PreviewComponent, interactive: Boolean,
    expanded: Boolean, fill: Color, badge: String = "", accent: Color = MaterialTheme.colorScheme.primary,
    body: @Composable ColumnScope.() -> Unit
) {
    var open by remember(label, expanded) { mutableStateOf(expanded) }
    val shape = RoundedCornerShape(component.material.cornerDp ?: 14.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(fill)
        .previewAppearanceComponent(component, shape, fill, MaterialTheme.colorScheme.outline)) {
        Row(Modifier.fillMaxWidth().clickable(enabled = interactive) { open = !open }.padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (open) Icons.Outlined.ExpandMore else Icons.Outlined.ChevronRight, null, Modifier.size(16.dp))
            Icon(icon, null, Modifier.size(18.dp), tint = accent)
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
            if (badge.isNotEmpty()) Text(badge, Modifier.background(accent.copy(alpha = .12f), CircleShape)
                .padding(6.dp, 2.dp), color = accent, style = MaterialTheme.typography.labelSmall)
        }
        if (open) Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp), content = body)
    }
}

@Composable
private fun ToolSteps(tokens: Map<String, Long>, style: PreviewComponent, interactive: Boolean, actions: Boolean) {
    val c = MaterialTheme.colorScheme
    val success = token(tokens, "success", c.tertiary)
    val danger = token(tokens, "danger", c.error)
    val mono = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalMonoFontFamily.current)
    Step("PanelOptions.kt", Icons.Outlined.Edit, style, interactive, actions, c.surfaceContainerLow, "+14 -6", success) {
        for ((kind, line) in listOf("removed" to "- val radius = 8", "added" to "+ val radius = 16")) {
            val ink = if (kind == "added") success else danger
            Text(line, Modifier.fillMaxWidth().background(token(tokens, "editor_${kind}_bg", ink.copy(alpha = .12f)))
                .padding(4.dp), color = token(tokens, "editor_${kind}_text", ink), style = mono)
        }
    }
    Step("./gradlew testDebugUnitTest", Icons.Outlined.Terminal, style, interactive, actions,
        c.surfaceContainerLow, "exit 0", token(tokens, "info", c.primary)) {
        Text("42 tests passed\nBUILD SUCCESSFUL", style = mono)
    }
    var decision by remember { mutableStateOf("") }
    Step("theme_render · 4 views", Icons.Outlined.Language, style, interactive, actions,
        c.surfaceContainerLow, decision.ifEmpty { if (actions) "Pending" else "MCP" },
        when (decision) {
            "Approved" -> success
            "Rejected" -> danger
            else -> token(tokens, "warning", c.secondary)
        }) {
        Text("Render Chat, History, Core and Settings", style = mono)
        if (actions && decision.isEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((title, color) in listOf("Approve" to c.primary, "Reject" to danger)) {
                Text(title, Modifier.clip(CircleShape).background(color.copy(alpha = .14f))
                    .clickable(enabled = interactive) { decision = if (title == "Reject") "Rejected" else "Approved" }
                    .padding(14.dp, 7.dp), color = color, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}
