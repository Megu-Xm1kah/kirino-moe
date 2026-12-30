package ai.antigem.ui.opencode

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.NoteAdd
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import ai.antigem.ui.components.LocalCompactHarness
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.outlined.Rule
import androidx.compose.material.icons.outlined.PanTool
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.CircularProgressIndicator
import ai.antigem.ui.drawer.FocusMenu as DropdownMenu
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.agent.opencode.OpenCodeChatBackend
import ai.antigem.data.agent.opencode.OpenCodePreferences
import ai.antigem.data.agent.opencode.OpenCodeTranscript
import ai.antigem.domain.model.AgentKind
import ai.antigem.ui.agents.ApprovalChoice
import ai.antigem.ui.agents.ApprovalItem
import ai.antigem.ui.claude.ControlChip
import ai.antigem.ui.claude.UsageBar
import ai.antigem.ui.components.CompactContextMeter
import ai.antigem.ui.components.RestoredContextText
import ai.antigem.ui.components.rememberHarnessContext
import ai.antigem.ui.components.HarnessContext
import ai.antigem.data.agent.opencode.OpenCodeContextUsage
import ai.antigem.ui.components.OpenCodeAccent
import ai.antigem.theme.LocalWindowColors
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import ai.antigem.i18n.L

/**
 * OpenCode's permission requests as approval-panel items: allow once, always allow (OpenCode remembers the pattern
 * it suggests, e.g. `git *`), or deny with an optional note for the agent.
 */
fun openCodeApprovalItems(pending: List<OpenCodeTranscript.Permission>, backend: OpenCodeChatBackend): List<ApprovalItem> =
    pending.map { p ->
        val (icon, title) = permissionTitle(p.action)
        val res = p.resources.joinToString("\n")
        val diff = listOf("diff", "patch").firstNotNullOfOrNull { (p.metadata[it] as? JsonPrimitive)?.contentOrNull }
        ApprovalItem(
            key = p.id,
            agent = AgentKind.OPENCODE,
            icon = icon,
            title = title,
            subtitle = p.action,
            target = if (p.action == "shell") null else res.ifBlank { null },
            preview = when {
                p.action == "shell" -> p.resources.joinToString("\n") { "$ $it" }
                !diff.isNullOrBlank() -> diff.lines().take(60).joinToString("\n")
                else -> null
            },
            primary = ApprovalChoice(L.common.allow) { backend.replyPermission(p.id, "once") },
            always = if (p.save.isEmpty()) listOf(ApprovalChoice(L.opencode.chatUi.alwaysAllowAction(p.action)) { backend.replyPermission(p.id, "always") })
            else listOf(ApprovalChoice(L.opencode.chatUi.alwaysAllowValue(p.save.joinToString(", ")), L.opencode.chatUi.opencodeRemembersThisForTheProject) { backend.replyPermission(p.id, "always") }),
            denyPlaceholder = L.opencode.chatUi.tellOpencodeWhatToDoInstead,
            onDeny = { backend.replyPermission(p.id, "reject", it) }
        )
    }

private fun permissionTitle(action: String): Pair<ImageVector, String> = when (action) {
    "shell", "bash" -> Icons.Outlined.Terminal to L.common.runACommand
    "edit" -> Icons.Outlined.EditNote to L.opencode.chatUi.changeAFile
    "write" -> Icons.AutoMirrored.Outlined.NoteAdd to L.opencode.chatUi.createAFile
    "webfetch" -> Icons.Outlined.Language to L.opencode.chatUi.fetchAWebPage
    "websearch" -> Icons.Outlined.TravelExplore to L.common.searchTheWeb
    "read", "list", "glob", "grep" -> Icons.Outlined.FolderOpen to L.opencode.chatUi.readThis
    "external_directory" -> Icons.Outlined.FolderOpen to L.opencode.chatUi.workOutsideTheProject
    "skill" -> Icons.Outlined.Extension to L.opencode.chatUi.useASkill
    else -> Icons.Outlined.Shield to L.opencode.chatUi.allowAction(action)
}

fun openCodeModeLabel(mode: String): String = when (mode) {
    OpenCodePreferences.MODE_AUTO -> L.opencode.chatUi.allowAll
    OpenCodePreferences.MODE_DEFAULT -> L.opencode.chatUi.opencodeRules
    else -> L.common.askFirst
}

fun openCodeModeDescription(mode: String): String = when (mode) {
    OpenCodePreferences.MODE_AUTO -> L.opencode.chatUi.commandsEditsAndWebAccessRun
    OpenCodePreferences.MODE_DEFAULT -> L.opencode.chatUi.opencodesOwnRulesFromItsConfig
    else -> L.opencode.chatUi.askBeforeCommandsFileChangesAnd
}

/** Icon and color of an approval mode (chip and sheet). */
@Composable
fun openCodeModeColor(mode: String): androidx.compose.ui.graphics.Color {
    val windowColors = LocalWindowColors.current
    return when (mode) {
        OpenCodePreferences.MODE_AUTO -> windowColors.warning
        OpenCodePreferences.MODE_DEFAULT -> windowColors.accentAlt
        else -> OpenCodeAccent
    }
}

fun openCodeModeIcon(mode: String): ImageVector = when (mode) {
    OpenCodePreferences.MODE_AUTO -> Icons.Outlined.WarningAmber
    OpenCodePreferences.MODE_DEFAULT -> Icons.Outlined.Rule
    else -> Icons.Outlined.PanTool
}

/** Icon of an OpenCode agent (Build / Plan / the user's own). */
fun openCodeAgentIcon(id: String): ImageVector = when (id) {
    "plan" -> Icons.Outlined.Lightbulb
    "build" -> Icons.Outlined.SmartToy
    else -> Icons.Outlined.Psychology
}

private fun openCodeAgentDescription(a: ai.antigem.data.agent.opencode.OpenCodeAgent): String = when (a.id) {
    "build" -> L.opencode.chatUi.makesChangesEditsFilesAndRuns
    "plan" -> L.opencode.chatUi.readOnlyExploresTheCodeAnd
    else -> a.description.ifBlank { L.opencode.chatUi.yourOwnAgentFromTheOpencode }
}

/** OpenCode chat controls above the input: agent (Build / Plan), approval mode, effort and thinking, and the retry / compaction notice. */
internal val pickerEmerald: Color
    @Composable get() = if (MaterialTheme.colorScheme.surface.luminance() > 0.45f) Color(0xFF006748) else OpenCodeAccent

@Composable
fun OpenCodeControlsStrip(backend: OpenCodeChatBackend) {
    val windowColors = LocalWindowColors.current
    val agents by backend.agents.collectAsState()
    val agent by backend.agent.collectAsState()
    val mode by backend.permissionMode.collectAsState()
    val notice by backend.notice.collectAsState()
    val selectedModel by backend.selectedModelId.collectAsState()
    val models by backend.allModels.collectAsState()
    val variantsByModel by backend.modelVariants.collectAsState()
    val variant by backend.variant.collectAsState()
    val window = currentContextReading(backend)
    val contextUsage = window.live
    var agentSheet by remember { mutableStateOf(false) }
    var modeSheet by remember { mutableStateOf(false) }
    var effortSheet by remember { mutableStateOf(false) }
    var contextDialog by remember { mutableStateOf(false) }
    val chat by backend.currentConversation.collectAsState()
    val messages by backend.messages.collectAsState()
    val loading by backend.isLoadingConversation.collectAsState()
    val running by backend.isStreaming.collectAsState()
    var showMore by remember(chat?.id) { mutableStateOf(false) }
    var sideQuestion by remember { mutableStateOf(false) }
    // thinking levels of the chat's model: "none" (where the model has it) is the Thinking switch, the rest are Effort
    val model = models.firstOrNull { it.id == selectedModel }
    val variants = variantsByModel[selectedModel].orEmpty()
    val canTurnOff = "none" in variants
    val levels = variants.filter { it != "none" }
    val thinkingOff = variant == "none"
    CompositionLocalProvider(LocalCompactHarness provides true) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
            notice?.let {
                Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(11.dp), strokeWidth = 1.5.dp, color = OpenCodeAccent)
                    Spacer(Modifier.width(6.dp))
                    Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                val contextFirst = ai.antigem.ui.drawer.panelOptions().contextFirst
                val usageChip: @Composable () -> Unit = {
                    CompactContextMeter(
                        fraction = contextUsage?.takeIf { it.limit > 0 && it.used >= 0 }?.fraction ?: window.restored?.fraction,
                        restored = window.restored != null,
                        fresh = contextUsage == null && !running && !loading && messages.isEmpty() && (chat?.stepCount ?: 0) == 0,
                        onClick = { contextDialog = true }
                    )
                }
                if (contextFirst) usageChip()
                // a Teams member chat runs a hidden crew agent: no agent chip to change
                if (!agent.startsWith("crew-")) {
                    val name = agents.firstOrNull { it.id == agent }?.name ?: agent
                    ControlChip(
                        text = name.replaceFirstChar { it.uppercase() },
                        icon = openCodeAgentIcon(agent),
                        color = ai.antigem.ui.components.HarnessMode,
                        highlighted = agent != "build",
                        onClick = { agentSheet = true }
                    )
                }
                ControlChip(
                    text = openCodeModeLabel(mode),
                    icon = Icons.Outlined.Shield,
                    highlighted = mode == OpenCodePreferences.MODE_AUTO,
                    color = ai.antigem.ui.components.HarnessPermission,
                    onClick = { modeSheet = true }
                )
                if (levels.isNotEmpty()) {
                    val level = variant?.takeIf { it != "none" }
                    ControlChip(
                        text = ai.antigem.ui.claude.effortLabel(level),
                        icon = Icons.Outlined.Speed,
                        color = ai.antigem.ui.components.HarnessEffort,
                        highlighted = level != null,
                        onClick = { effortSheet = true }
                    )
                }
                if (canTurnOff) {
                    ControlChip(
                        text = if (thinkingOff) L.opencode.chatUi.noThinking else L.common.thinking,
                        icon = Icons.Outlined.Lightbulb,
                        color = if (thinkingOff) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f) else ai.antigem.ui.components.HarnessEffort,
                        highlighted = !thinkingOff,
                        onClick = { backend.setVariant(if (thinkingOff) null else "none") }
                    )
                }
                if (!contextFirst) usageChip()
                ai.antigem.ui.chat.PromptsChip()
                Box {
                    ControlChip(text = L.common.more, icon = Icons.Outlined.MoreHoriz, onClick = { showMore = true })
                    DropdownMenu(expanded = showMore, onDismissRequest = { showMore = false }) {
                        DropdownMenuItem(
                            text = { Text(L.opencode.chatUi.sideQuestion) },
                            leadingIcon = { Icon(Icons.Outlined.Info, null, Modifier.size(16.dp)) },
                            onClick = { showMore = false; sideQuestion = true }
                        )
                    }
                }
            }
        }
    }
    if (effortSheet) {
        ai.antigem.ui.claude.ClaudeEffortSheet(
            levels = levels,
            current = variant?.takeIf { it != "none" },
            onSelect = { backend.setVariant(it) },
            onDismiss = { effortSheet = false },
            agent = AgentKind.OPENCODE,
            color = pickerEmerald,
            detail = L.opencode.chatUi.howHardValueThinksOnEach(model?.displayName ?: L.opencode.chatUi.theModel)
        )
    }
    if (agentSheet) {
        LaunchedEffect(Unit) { backend.refreshAgents() }
        val list = agents.ifEmpty {
            listOf(
                ai.antigem.data.agent.opencode.OpenCodeAgent("build", "build", ""),
                ai.antigem.data.agent.opencode.OpenCodeAgent("plan", "plan", "")
            )
        }
        ai.antigem.ui.claude.ClaudePickerSheet(L.opencode.chatUi.agent, L.opencode.chatUi.whoWorksOnThisChat, { agentSheet = false }, agent = AgentKind.OPENCODE) {
            list.forEach { a ->
                ai.antigem.ui.claude.PickerOption(
                    title = a.name.replaceFirstChar { it.uppercase() },
                    description = openCodeAgentDescription(a),
                    color = if (a.id == "plan") windowColors.accentTeal else OpenCodeAccent,
                    selected = a.id == agent,
                    icon = openCodeAgentIcon(a.id),
                    onClick = { backend.selectAgent(a.id); agentSheet = false }
                )
            }
            SheetNote(L.opencode.chatUi.switchingAppliesToTheNextMessage)
        }
    }
    if (modeSheet) {
        ai.antigem.ui.claude.ClaudePickerSheet(L.common.approvals, L.opencode.chatUi.whatOpencodeAsksBeforeDoing, { modeSheet = false }, agent = AgentKind.OPENCODE) {
            listOf(OpenCodePreferences.MODE_ASK, OpenCodePreferences.MODE_AUTO, OpenCodePreferences.MODE_DEFAULT).forEach { m ->
                ai.antigem.ui.claude.PickerOption(
                    title = openCodeModeLabel(m),
                    description = openCodeModeDescription(m),
                    color = openCodeModeColor(m),
                    selected = m == mode,
                    icon = openCodeModeIcon(m),
                    onClick = { backend.setPermissionMode(m); modeSheet = false }
                )
            }
            SheetNote(L.opencode.chatUi.appliesToThisChatRightAway)
        }
    }
    if (contextDialog) OpenCodeContextDialog(backend) { contextDialog = false }
    if (sideQuestion) OpenCodeSideQuestionDialog(backend) { sideQuestion = false }
}

@Composable
fun OpenCodeSideQuestionDialog(backend: OpenCodeChatBackend, initialQuestion: String = "", onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    var question by remember(initialQuestion) { mutableStateOf(initialQuestion) }
    var answer by remember { mutableStateOf("") }
    var failure by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Ask a side question") },
        text = {
            Column(
                Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                androidx.compose.material3.OutlinedTextField(
                    value = question, onValueChange = { question = it }, label = { Text("Question") },
                    enabled = !running, modifier = Modifier.fillMaxWidth()
                )
                if (running) CircularProgressIndicator(Modifier.size(20.dp))
                if (answer.isNotBlank()) androidx.compose.foundation.text.selection.SelectionContainer { Text(answer) }
                if (failure.isNotBlank()) Text(failure, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = !running && question.isNotBlank(), onClick = {
                running = true
                answer = ""
                failure = ""
                scope.launch {
                    try {
                        backend.askSideQuestion(question).onSuccess { answer = it }
                            .onFailure { failure = it.message ?: "Could not ask OpenCode" }
                    } finally {
                        running = false
                    }
                }
            }) { Text("Ask") }
        },
        dismissButton = {
            Row {
                if (answer.isNotBlank()) TextButton(onClick = {
                    ai.antigem.data.clipboard.SafeClipboard.copy(context, "OpenCode answer", answer)
                }) { Text("Copy") }
                TextButton(onClick = onDismiss) { Text(L.common.close) }
            }
        }
    )
}

/** This chat's context window: how full it is and what fills it, in OpenCode's own buckets. */
@Composable
private fun currentContextReading(backend: OpenCodeChatBackend): HarnessContext<OpenCodeContextUsage> {
    val chat by backend.currentConversation.collectAsState()
    val model by backend.selectedModelId.collectAsState()
    val owners by backend.contextAccounts.collectAsState()
    val messages by backend.messages.collectAsState()
    val loading by backend.isLoadingConversation.collectAsState()
    val scope = chat?.takeIf { !loading && it.agent == AgentKind.OPENCODE }?.let {
        backend.contextScope(it.id, model, owners, messages)
    }
    return rememberHarnessContext(scope, backend.contextFeed) { it.used to it.limit }
}

@Composable
fun OpenCodeContextDialog(backend: OpenCodeChatBackend, onDismiss: () -> Unit) {
    val window = currentContextReading(backend)
    val chat by backend.currentConversation.collectAsState()
    val usage = window.live
    val compacting by backend.isCompacting.collectAsState()
    LaunchedEffect(Unit) { backend.refreshContextUsage() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(L.opencode.chatUi.contextWindow, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val u = usage
                if (window.restored != null) {
                    RestoredContextText(window.restored)
                } else if (u == null || u.used < 0) {
                    if (u != null && u.limit > 0) Text(L.dsh.chatUi.tokensTokens(compactTokens(u.limit)))
                    Text(L.opencode.chatUi.contextShowsOnceStarted, fontSize = 13.sp)
                } else {
                    if (u.limit > 0) {
                        Text(
                            L.opencode.chatUi.contextTokensOf(compactTokens(u.used), compactTokens(u.limit), (u.fraction * 100).toInt()),
                            fontSize = 13.sp
                        )
                        UsageBar(L.opencode.chatUi.used, u.fraction, null)
                    } else Text(L.opencode.chatUi.used + " " + L.dsh.chatUi.tokensTokens(compactTokens(u.used)))
                    if (u.compactionTrigger in 1 until u.limit) {
                        Text(
                            L.opencode.chatUi.compactsAt(compactTokens(u.compactionTrigger)),
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                        )
                    }
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    u.buckets.forEach { bucket ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(openCodeBucketLabel(bucket.id), fontSize = 12.5.sp)
                            Text(
                                compactTokens(bucket.tokens),
                                fontSize = 12.5.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                FilledTonalButton(
                    onClick = { backend.compactNow() },
                    enabled = !compacting && usage != null && chat?.id?.let(backend::canCompactNow) == true,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (compacting) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 1.5.dp)
                    else Icon(Icons.Outlined.Compress, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (compacting) L.agent.openCodeChatBackend.compactingTheConversation
                        else L.opencode.chatUi.compactNow
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { backend.refreshContextUsage() }) { Text(L.common.refresh) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.common.close) } }
    )
}

private fun compactTokens(n: Long): String = when {
    n >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", n / 1_000_000.0)
    n >= 1000 -> "${n / 1000}k"
    else -> n.toString()
}

/** OpenCode's bucket ids as the words they stand for (an id this build does not know shows as "Other"). */
private fun openCodeBucketLabel(id: String): String = when (id) {
    "baseline" -> L.opencode.chatUi.bucketBaseline
    "system" -> L.opencode.chatUi.bucketSystem
    "tools" -> L.opencode.chatUi.bucketTools
    "cm_catalog" -> L.opencode.chatUi.bucketCatalog
    "skills" -> L.opencode.chatUi.bucketSkills
    "agents_global" -> L.opencode.chatUi.bucketAgentsGlobal
    "agents_local" -> L.opencode.chatUi.bucketAgentsLocal
    "mcp" -> L.opencode.chatUi.bucketMcp
    "codemode" -> L.opencode.chatUi.bucketCodemode
    "chat" -> L.opencode.chatUi.bucketChat
    "reasoning" -> L.opencode.chatUi.bucketReasoning
    "shell" -> L.opencode.chatUi.bucketShell
    "files" -> L.opencode.chatUi.bucketFiles
    "images" -> L.opencode.chatUi.bucketImages
    "media" -> L.opencode.chatUi.bucketMedia
    else -> L.opencode.chatUi.bucketOther
}

@Composable
private fun SheetNote(text: String) {
    Row(Modifier.padding(top = 4.dp, start = 4.dp, end = 4.dp), verticalAlignment = Alignment.Top) {
        androidx.compose.material3.Icon(Icons.Outlined.Info, null, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f), modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, fontSize = 11.5.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
    }
}
