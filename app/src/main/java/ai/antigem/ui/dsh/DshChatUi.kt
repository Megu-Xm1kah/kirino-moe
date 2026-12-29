package ai.antigem.ui.dsh

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.semantics
import ai.antigem.theme.LocalWindowColors
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.PanTool
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DataUsage
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Terminal
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import ai.antigem.ui.drawer.FocusSheet as ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.agent.dsh.DshApprovals
import ai.antigem.data.agent.dsh.DshChatBackend
import ai.antigem.data.agent.dsh.DshPending
import ai.antigem.data.agent.dsh.DshPreferences
import ai.antigem.data.agent.dsh.DshState
import ai.antigem.data.agent.dsh.DshTranscript
import ai.antigem.data.agent.str
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.AiModel
import ai.antigem.domain.model.ChatMessage
import ai.antigem.ui.agents.AgentSheetHeader
import ai.antigem.ui.agents.ApprovalChoice
import ai.antigem.ui.agents.ApprovalItem
import ai.antigem.ui.claude.ControlChip
import ai.antigem.ui.claude.usageColor
import ai.antigem.ui.components.DshAccent
import kotlinx.coroutines.launch
import ai.antigem.i18n.L

/**
 * dsh's approval requests as approval-panel items: allow once, or deny with an optional note dsh gets right away.
 * (Rare on Android: dsh runs with full access there, see Settings → DeepSeek Harness → Permissions.)
 */
fun dshApprovalItems(pending: List<DshPending>, backend: DshChatBackend, messages: List<ChatMessage>): List<ApprovalItem> =
    pending.map { p ->
        // dsh's plan review: the plan as markdown, approve or keep planning (with a note for the model)
        p.planReview?.let { review ->
            return@map ApprovalItem(
                key = p.key,
                agent = AgentKind.DSH,
                icon = Icons.Outlined.Lightbulb,
                title = L.agent.dshTranscript.reviewThePlan,
                subtitle = review.str("question"),
                markdown = review.str("detail"),
                primary = ApprovalChoice(L.attention.notifier.approve) { backend.approve(p.key) },
                denyLabel = L.attention.agentNotifier.keepPlanning,
                denyPlaceholder = L.dsh.chatUi.whatShouldChangeInThePlan,
                onDeny = { backend.deny(p.key, it) }
            )
        }
        val tool = p.callId?.let { DshTranscript.safeId(it) }?.let { id ->
            messages.asReversed().firstNotNullOfOrNull { m -> m.toolCalls.firstOrNull { it.id == id } }
        }
        val name = p.toolName.ifBlank { tool?.name.orEmpty() }
        val (icon, title) = dshApprovalTitle(name)
        val shell = name == "bash" || name == "pwsh"
        ApprovalItem(
            key = p.key,
            agent = AgentKind.DSH,
            icon = icon,
            title = title,
            subtitle = name.takeIf { it.isNotBlank() }?.let { if (it.startsWith("mcp__")) it.removePrefix("mcp__").replace("__", " · ") else it },
            target = tool?.filePath,
            preview = when {
                shell -> tool?.command?.takeIf { it.isNotBlank() }?.let { "$ $it" }
                tool?.toolType == ai.antigem.domain.model.ToolType.EDIT_FILE -> tool.output.takeIf { it.isNotBlank() }?.lines()?.take(40)?.joinToString("\n")
                else -> tool?.command?.takeIf { it.isNotBlank() && it != tool.filePath }
            },
            // (the reason is AntiGem's own approval mode: the chip shows it)
            reason = p.reason?.takeIf { !it.startsWith("Ask first") && !it.startsWith("Auto-accept edits") },
            primary = ApprovalChoice(L.dsh.chatUi.allowOnce) { backend.approve(p.key) },
            always = if (name.isBlank()) emptyList() else listOf(ApprovalChoice(L.dsh.chatUi.alwaysAllowTool(dshToolLabel(name)), L.dsh.chatUi.asksAgainInOtherChats) { backend.allowAlways(p.key) }),
            denyPlaceholder = L.dsh.chatUi.tellDeepseekHarnessWhatToDo,
            onDeny = { backend.deny(p.key, it) }
        )
    }

/** Icon and title of an approval for dsh's tool [name]. */
private fun dshApprovalTitle(name: String): Pair<androidx.compose.ui.graphics.vector.ImageVector, String> = when {
    name == "bash" || name == "pwsh" || name.startsWith("terminal_") || name == "job_kill" -> Icons.Outlined.Terminal to L.common.runACommand
    name == "write" -> Icons.Outlined.EditNote to L.opencode.chatUi.createAFile
    name == "edit" || name == "apply_patch" || name == "str_replace_editor" -> Icons.Outlined.EditNote to L.opencode.chatUi.changeAFile
    name == "web_fetch" -> Icons.Outlined.Language to L.opencode.chatUi.fetchAWebPage
    name == "web_search" -> Icons.Outlined.Language to L.common.searchTheWeb
    name.startsWith("mcp__") -> Icons.Outlined.Hub to L.dsh.chatUi.useAnMcpTool
    name.isBlank() -> Icons.Outlined.Shield to L.dsh.chatUi.allowThis
    else -> Icons.Outlined.Shield to "Allow ${name}?"
}

/** A tool as "Always allow …" names it ("commands", an MCP tool as server · tool). */
private fun dshToolLabel(name: String): String = when {
    name.startsWith("mcp__") -> name.removePrefix("mcp__").replace("__", " · ")
    else -> name
}

fun dshApprovalLabel(mode: String): String = when (mode) {
    DshApprovals.FULL -> L.dsh.chatUi.fullAccess
    DshApprovals.EDITS -> L.dsh.chatUi.autoAcceptEdits
    else -> L.dsh.chatUi.askFirst
}

fun dshApprovalDescription(mode: String): String = when (mode) {
    DshApprovals.FULL -> L.dsh.chatUi.fullDescription
    DshApprovals.EDITS -> L.dsh.chatUi.editsDescription
    else -> L.dsh.chatUi.askFirstDescription
}

fun dshApprovalIcon(mode: String): androidx.compose.ui.graphics.vector.ImageVector = when (mode) {
    DshApprovals.FULL -> Icons.Outlined.WarningAmber
    DshApprovals.EDITS -> Icons.Outlined.EditNote
    else -> Icons.Outlined.PanTool
}

@Composable
fun dshApprovalColor(mode: String): Color {
    val windowColors = LocalWindowColors.current
    return when (mode) {
        DshApprovals.FULL -> windowColors.danger
        DshApprovals.EDITS -> windowColors.success
        else -> DshAccent
    }
}

/** A reasoning effort as the chips and sheets name it. */
fun dshEffortLabel(effort: String): String = when (effort) {
    "" -> L.dsh.chatUi.default
    "off" -> L.common.off
    "xhigh" -> L.dsh.chatUi.extraHigh
    else -> effort.replaceFirstChar { it.uppercase() }
}

/** "42K / 1M" */
private fun tokens(n: Long) = DshChatBackend.tokenLabel(n)

/**
 * dsh chat controls above the input: plan mode, reasoning effort, the context meter, the to-do list, browser access
 * and the prompt list.
 */
@Composable
fun DshControlsStrip(backend: DshChatBackend) {
    val windowColors = LocalWindowColors.current
    val efforts by backend.efforts.collectAsState()
    val effort by backend.effort.collectAsState()
    val plan by backend.planMode.collectAsState()
    val approvalMode by backend.approvalMode.collectAsState()
    val todos by backend.todos.collectAsState()
    val context by backend.contextInfo.collectAsState()
    val restartPending by backend.settings.restartPending.collectAsState()
    var modeSheet by remember { mutableStateOf(false) }
    var approvalsSheet by remember { mutableStateOf(false) }
    var effortSheet by remember { mutableStateOf(false) }
    var contextSheet by remember { mutableStateOf(false) }
    var todoSheet by remember { mutableStateOf(false) }
    var browserDialog by remember { mutableStateOf(false) }
    // 4dp like the other agents' rows: the input area keeps its height when switching agents
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
        if (restartPending) {
            Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Info, null, tint = DshAccent, modifier = Modifier.size(12.dp))
                Spacer(Modifier.width(6.dp))
                Text(L.dsh.chatUi.newSettingsApplyWhenDeepseekHarness, fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            // Code / Plan: a picker, so the chip always says which one is on
            ControlChip(
                text = if (plan) L.dsh.chatUi.plan else L.dsh.chatUi.code,
                icon = if (plan) Icons.Outlined.Lightbulb else Icons.Outlined.Code,
                color = if (plan) windowColors.accentTeal else DshAccent,
                highlighted = plan,
                onClick = { modeSheet = true }
            )
            ControlChip(
                text = dshApprovalLabel(approvalMode),
                icon = dshApprovalIcon(approvalMode),
                color = if (approvalMode == DshApprovals.FULL) dshApprovalColor(approvalMode) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                highlighted = approvalMode == DshApprovals.FULL,
                onClick = { approvalsSheet = true }
            )
            if (efforts.isNotEmpty()) ControlChip(
                text = L.dsh.chatUi.reasoningDsheffortlabel(dshEffortLabel(effort)),
                icon = Icons.Outlined.Psychology,
                color = DshAccent,
                highlighted = effort == "high" || effort == "xhigh" || effort == "max",
                onClick = { effortSheet = true }
            )
            val used = context.tokens
            val window = context.window
            if (used > 0 || window > 0) {
                val share = if (window > 0 && used > 0) (used * 100 / window).toInt() else -1
                ControlChip(
                    text = when {
                        share >= 0 -> L.dsh.chatUi.contextPercent(share)
                        used > 0 -> L.dsh.chatUi.contextTokens(tokens(used))
                        else -> L.dsh.chatUi.context
                    },
                    icon = Icons.Outlined.DataUsage,
                    color = if (share >= 0) usageColor(share / 100.0, windowColors) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                    highlighted = share >= 80,
                    onClick = { contextSheet = true }
                )
            }
            if (todos.isNotEmpty()) {
                val done = todos.count { it.second == "completed" }
                ControlChip(
                    text = L.dsh.chatUi.toDosDoneTodoscount(done, todos.size),
                    icon = Icons.Outlined.Checklist,
                    color = if (done == todos.size) windowColors.success else DshAccent,
                    onClick = { todoSheet = true }
                )
            }
            ControlChip(
                text = L.dsh.chatUi.browser,
                icon = Icons.Outlined.Language,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                onClick = { browserDialog = true }
            )
            ai.antigem.ui.chat.PromptsChip()
        }
    }
    if (effortSheet) {
        ai.antigem.ui.claude.ClaudePickerSheet(L.dsh.chatUi.reasoning, L.dsh.chatUi.howLongTheModelThinksBefore, { effortSheet = false }, agent = AgentKind.DSH) {
            (listOf("") + efforts).forEach { e ->
                ai.antigem.ui.claude.PickerOption(
                    title = dshEffortLabel(e),
                    description = when (e) {
                        "" -> L.dsh.chatUi.theModelsOwnDefault
                        "off" -> L.dsh.chatUi.thinkingOffDescription
                        "minimal", "low" -> L.dsh.chatUi.fastAnswersForSimpleTasks
                        "medium" -> L.dsh.chatUi.balancedTheUsualChoice
                        "high" -> L.dsh.chatUi.thinksLongerOnHardProblemsMore
                        else -> L.dsh.chatUi.longestThinkingUsesTheMostTokens
                    },
                    color = DshAccent,
                    selected = e == effort,
                    icon = Icons.Outlined.Psychology,
                    onClick = { backend.selectEffort(e); effortSheet = false }
                )
            }
            SheetNote(L.dsh.chatUi.appliesToTheChatsNextMessage)
        }
    }
    if (contextSheet) {
        val streaming by backend.isStreaming.collectAsState()
        DshContextDialog(context, canCompact = !streaming, onCompact = { backend.compact() }) { contextSheet = false }
    }
    if (modeSheet) {
        ai.antigem.ui.claude.ClaudePickerSheet(L.dsh.chatUi.mode, L.dsh.chatUi.howItWorksOnThisChat, { modeSheet = false }, agent = AgentKind.DSH) {
            ai.antigem.ui.claude.PickerOption(
                title = L.dsh.chatUi.code, description = L.dsh.chatUi.codeDescription, color = DshAccent, selected = !plan,
                icon = Icons.Outlined.Code, onClick = { if (plan) backend.setPlanMode(false); modeSheet = false }
            )
            ai.antigem.ui.claude.PickerOption(
                title = L.dsh.chatUi.plan, description = L.dsh.chatUi.planDescription, color = windowColors.accentTeal,
                selected = plan, icon = Icons.Outlined.Lightbulb, onClick = { if (!plan) backend.setPlanMode(true); modeSheet = false }
            )
            SheetNote(L.dsh.chatUi.planNote)
        }
    }
    if (approvalsSheet) {
        ai.antigem.ui.claude.ClaudePickerSheet(L.dsh.chatUi.approvals, L.dsh.chatUi.whatItAsksBefore, { approvalsSheet = false }, agent = AgentKind.DSH) {
            DshApprovals.MODES.forEach { m ->
                ai.antigem.ui.claude.PickerOption(
                    title = dshApprovalLabel(m), description = dshApprovalDescription(m), color = dshApprovalColor(m),
                    selected = m == approvalMode, icon = dshApprovalIcon(m),
                    onClick = { backend.setApprovalMode(m); approvalsSheet = false }
                )
            }
            SheetNote(L.dsh.chatUi.approvalsNote)
        }
    }
    if (todoSheet) {
        ai.antigem.ui.claude.ClaudePickerSheet(L.dsh.chatUi.toDos, L.dsh.chatUi.theListTheAgentKeepsWhile, { todoSheet = false }, agent = AgentKind.DSH) {
            todos.forEach { (text, status) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp, horizontal = 4.dp), verticalAlignment = Alignment.Top) {
                    Text(when (status) { "completed" -> "☑"; "in_progress" -> "◐"; else -> "☐" }, fontSize = 15.sp, color = DshAccent)
                    Spacer(Modifier.width(8.dp))
                    Text(text, fontSize = 13.5.sp, lineHeight = 18.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (status == "completed") 0.55f else 0.9f))
                }
            }
        }
    }
    if (browserDialog) {
        DshBrowserDialog(backend, backend.currentConversation.value?.id) { browserDialog = false }
    }
}

/**
 * The dsh chat's context window (the context chip), like the other agents' dialog: tokens of the model's last request
 * against its window, what they were, and "Compact now" (after a confirmation: an accidental tap would summarize the
 * chat).
 */
@Composable
fun DshContextDialog(info: DshTranscript.ContextInfo, canCompact: Boolean, onCompact: () -> Unit, onDismiss: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(L.chat.agyChatControls.compactThisChat, fontWeight = FontWeight.Bold) },
            text = { Text(L.dsh.chatUi.compactConfirmText, fontSize = 13.sp) },
            confirmButton = { TextButton(onClick = { onDismiss(); onCompact() }) { Text(L.chat.agyChatControls.compact) } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(L.common.cancel) } }
        )
        return
    }
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(L.claude.chatControls.contextWindow, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val used = info.tokens
                if (used <= 0) {
                    Text(if (info.compacted) L.dsh.chatUi.compactedSizeLater else L.claude.chatControls.contextUsageShowsOnceThisChat, fontSize = 13.sp)
                } else {
                    if (info.window > 0) {
                        val fraction = used.toDouble() / info.window
                        Text(L.claude.chatControls.compacttokensOfCompacttokens2TokensUsed(tokens(used), tokens(info.window), (fraction * 100).toInt()), fontSize = 13.sp)
                        ai.antigem.ui.claude.UsageBar(L.claude.chatControls.used, fraction, null)
                    } else Text(L.dsh.chatUi.tokensTokens(tokens(used)), fontSize = 13.sp)
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    listOf(L.dsh.chatUi.newInput to info.input, L.dsh.chatUi.cacheRead to info.cacheRead,
                        L.dsh.chatUi.cacheWrite to info.cacheWrite, L.dsh.chatUi.replyTokens to info.output)
                        .filter { it.second > 0 }
                        .forEach { (name, n) ->
                            Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(name, fontSize = 12.5.sp)
                                Text(tokens(n), fontSize = 12.5.sp, color = muted)
                            }
                        }
                    Text(L.dsh.chatUi.fromLastRequest, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
                    Text(L.claude.chatControls.sendCompactToSummarizeTheConversation, fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f), modifier = Modifier.padding(top = 4.dp))
                }
            }
        },
        confirmButton = { if (canCompact && info.tokens > 0) TextButton(onClick = { confirm = true }) { Text(L.chat.agyChatControls.compactNow) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.common.close) } }
    )
}

@Composable
private fun SheetNote(text: String) {
    Row(Modifier.padding(top = 4.dp, start = 4.dp, end = 4.dp), verticalAlignment = Alignment.Top) {
        Icon(Icons.Outlined.Info, null, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f), modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, fontSize = 11.5.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
    }
}

/**
 * Browser access: dsh's own web UI (the same chats, the same process), opened on this chat through dsh's login link.
 * Off → offer to turn it on; just turned on while a reply runs → offer the restart (it stops the reply).
 */
@Composable
fun DshBrowserDialog(backend: DshChatBackend, sessionId: String?, onDismiss: () -> Unit) {
    val windowColors = LocalWindowColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(true) }
    var link by remember { mutableStateOf<ai.antigem.data.agent.dsh.DshWebLink?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    // a chat that exists only in the app yet has nothing to open
    val chat = sessionId?.takeIf { id -> backend.conversations.value.any { it.id == id } }
    suspend fun load() {
        loading = true
        error = null
        backend.client.webLink(chat)
            .onSuccess { link = it; if (!it.success && it.web_enabled && !it.restart_required) error = it.error }
            .onFailure { error = it.message }
        loading = false
    }
    LaunchedEffect(Unit) { load() }
    val remote = ai.antigem.data.preferences.AuthPreferences.currentRemoteMode
    val dshRunning = backend.status.collectAsState().value?.running == true
    val l = link
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Language, null, tint = DshAccent) },
        title = { Text(L.dsh.chatUi.openInABrowser, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    // (the button below shows the progress: one spinner only)
                    loading -> Text(if (dshRunning) L.dsh.chatUi.askingDeepseekHarnessForTheLink else L.dsh.chatUi.startingForWebPage,
                        fontSize = 13.sp, lineHeight = 18.sp)
                    l != null && !l.web_enabled -> Text(
                        L.dsh.chatUi.browserAccessIsOffTurnedOn,
                        fontSize = 13.sp, lineHeight = 18.sp
                    )
                    l != null && l.restart_required -> Text(
                        L.dsh.chatUi.deepseekHarnessHasToRestartTo,
                        fontSize = 13.sp, lineHeight = 18.sp
                    )
                    l != null && l.success -> {
                        Text(if (chat != null) L.dsh.chatUi.dshsWebPageOpensOnThis else
                            L.dsh.chatUi.dshsWebPageOpensOnIts, fontSize = 13.sp, lineHeight = 18.sp)
                        if (remote) Text(L.dsh.chatUi.theServerRunsOnAnotherMachine, fontSize = 12.sp,
                            color = windowColors.warning)
                    }
                }
                error?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            // while something runs the button says what (the old action stays hidden until it is done)
            val progress = when {
                busy && l != null && !l.web_enabled -> L.dsh.chatUi.turningOn
                busy -> L.dsh.chatUi.restarting
                loading -> L.dsh.chatUi.opening
                else -> null
            }
            when {
                progress != null -> Button(onClick = {}, enabled = false) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                    Spacer(Modifier.width(8.dp))
                    Text(progress)
                }
                l != null && !l.web_enabled -> Button(
                    onClick = {
                        busy = true
                        backend.settings.setWeb(true) { err ->
                            busy = false
                            if (err != null) error = err else scope.launch { load() }
                        }
                    },
                    enabled = !busy,
                    colors = ButtonDefaults.buttonColors(containerColor = DshAccent, contentColor = Color.White)
                ) { Text(L.dsh.chatUi.turnOn) }
                l != null && l.restart_required -> Button(
                    onClick = {
                        busy = true
                        backend.restartServer { err ->
                            busy = false
                            if (err != null) error = err else scope.launch { load() }
                        }
                    },
                    enabled = !busy,
                    colors = ButtonDefaults.buttonColors(containerColor = DshAccent, contentColor = Color.White)
                ) { Text(L.dsh.chatUi.restartNow) }
                l != null && l.success && l.url.isNotBlank() -> Column(horizontalAlignment = Alignment.End) {
                    Button(
                        onClick = {
                            ai.antigem.ui.browser.BrowserSessionManager.instance.openUrl(l.url, newTab = true)
                            ai.antigem.ui.chat.ChatViewModelHolder.peek()?.requestViewMode("BROWSER")
                            onDismiss()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = DshAccent, contentColor = Color.White)
                    ) {
                        Icon(Icons.Outlined.OpenInBrowser, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(L.dsh.chatUi.inTheAppsBrowser)
                    }
                    TextButton(onClick = {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(l.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        onDismiss()
                    }) { Text(L.dsh.chatUi.inYourBrowser) }
                    TextButton(onClick = {
                        (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                            ?.setPrimaryClip(ClipData.newPlainText("DeepSeek Harness", l.url))
                        ai.antigem.ui.components.AppToastHelper.showToast(L.dsh.chatUi.linkCopied, ai.antigem.ui.components.ChatToastType.SUCCESS)
                        onDismiss()
                    }) {
                        Icon(Icons.Outlined.ContentCopy, null, Modifier.size(15.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(L.dsh.chatUi.copyTheLink)
                    }
                }
                else -> TextButton(onClick = { scope.launch { load() } }, enabled = !loading) { Text(L.dsh.chatUi.tryAgain) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.dsh.chatUi.close) } }
    )
}

/** dsh's model picker: Pinned / All / Custom tabs, collapsible provider accordions, per-model pinning, and search. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DshModelSheet(backend: DshChatBackend, onOpenSettings: () -> Unit, onDismiss: () -> Unit) {
    val models by backend.availableModels.collectAsState()
    val selected by backend.selectedModelId.collectAsState()
    val refreshing by backend.isRefreshingModels.collectAsState()
    val error by backend.modelsError.collectAsState()
    val live by backend.models.collectAsState()
    val config by backend.settings.config.collectAsState()
    var query by remember { mutableStateOf("") }
    var tab by remember { mutableStateOf(ai.antigem.ui.models.ModelPickerTab.fromKey(backend.prefs.pickerTab())) }
    var pinnedIds by remember { mutableStateOf(backend.prefs.pinnedModels()) }
    val activeProviderId = DshPreferences.providerOf(selected)
    var expandedProviders by remember { mutableStateOf(if (activeProviderId.isNotEmpty()) setOf(activeProviderId) else emptySet()) }
    // the list comes from the running dsh: read it (starting dsh) when the picker opens without it
    LaunchedEffect(Unit) { if (live.isEmpty()) backend.refreshModels() }

    val customProviderIds = remember(config) { config?.custom_providers?.map { it.id }?.toSet().orEmpty() }
    val pinnedCount = remember(models, pinnedIds) { models.count { it.id in pinnedIds } }
    val customCount = remember(models, customProviderIds) { models.count { DshPreferences.providerOf(it.id) in customProviderIds } }
    val sections = remember(models, tab, query, pinnedIds, customProviderIds) {
        ai.antigem.ui.models.buildGroupedModelSections(
            models = models,
            providerIdOf = { DshPreferences.providerOf(it.id) },
            tab = tab,
            query = query,
            pinnedIds = pinnedIds,
            customProviderIds = customProviderIds
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.background,
        tonalElevation = 0.dp,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 16.dp).navigationBarsPadding()) {
            AgentSheetHeader(
                AgentKind.DSH,
                title = L.dsh.chatUi.selectModel,
                detail = if (models.isNotEmpty()) "${models.size} models" else null,
                refreshing = refreshing,
                onRefresh = { backend.refreshModels() }
            )
            Spacer(Modifier.height(10.dp))
            if (models.size > 8) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    leadingIcon = { Icon(Icons.Outlined.Search, null) }, placeholder = { Text(L.dsh.chatUi.searchModels) },
                    shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
            }
            ai.antigem.ui.models.ModelPickerTabRow(
                selected = tab,
                pinnedCount = pinnedCount,
                allCount = models.size,
                customCount = customCount,
                accent = DshAccent,
                onSelect = {
                    tab = it
                    backend.prefs.setPickerTab(it.key)
                }
            )
            Spacer(Modifier.height(8.dp))
            if (live.isEmpty() && refreshing) Text(L.dsh.chatUi.startingDeepseekHarnessToListIts, fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f), modifier = Modifier.padding(vertical = 4.dp))
            error?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(vertical = 6.dp)) }
            if (models.isEmpty() && !refreshing) Text(
                L.dsh.chatUi.noModelsYetAddAProviders,
                fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp)
            )
            if (sections.isEmpty() && models.isNotEmpty()) {
                val emptyText = when {
                    query.isNotBlank() -> "No models match \"$query\"."
                    tab == ai.antigem.ui.models.ModelPickerTab.PINNED -> "No pinned models yet. Tap the star on any model to pin it here."
                    tab == ai.antigem.ui.models.ModelPickerTab.CUSTOM -> "No custom providers configured yet."
                    else -> ""
                }
                if (emptyText.isNotEmpty()) {
                    Text(
                        emptyText,
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                        modifier = Modifier.padding(vertical = 12.dp, horizontal = 4.dp)
                    )
                }
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp)) {
                sections.forEach { section ->
                    val isFlatPinned = tab == ai.antigem.ui.models.ModelPickerTab.PINNED
                    val isExpanded = isFlatPinned || query.isNotBlank() || sections.size == 1 || section.providerId in expandedProviders
                    if (!isFlatPinned) {
                        item(key = "provider:${section.providerId}") {
                            ai.antigem.ui.models.ProviderAccordionHeader(
                                name = section.providerName,
                                count = section.models.size,
                                pinnedCount = section.pinnedCount,
                                expanded = isExpanded,
                                hasSelected = section.models.any { it.id == selected },
                                accent = DshAccent,
                                onToggle = {
                                    expandedProviders = if (section.providerId in expandedProviders) {
                                        expandedProviders - section.providerId
                                    } else {
                                        expandedProviders + section.providerId
                                    }
                                }
                            )
                        }
                    }
                    if (isExpanded) {
                        items(section.models, key = { "${tab.key}:${it.id}" }) { m ->
                            ai.antigem.ui.models.NestedModelItem(!isFlatPinned, m.id == selected, DshAccent) {
                                val efforts = backend.effortsOf(m.id)
                                val modes = listOf("default", "plan")
                                val profileState = ai.antigem.ui.models.rememberModelProfile(
                                    ai.antigem.domain.model.AgentKind.DSH, m.id, efforts
                                )
                                DshModelRow(
                                    m = m,
                                    isOn = m.id == selected,
                                    isPinned = m.id in pinnedIds,
                                    showProviderPrefix = isFlatPinned,
                                    profileControl = {
                                        ai.antigem.ui.models.ModelDefaultsRow(
                                            state = profileState,
                                            modes = modes,
                                            efforts = efforts,
                                            accent = DshAccent,
                                            note = if (profileState.profile.mode != null) ai.antigem.i18n.L.chat.profile.command else null
                                        )
                                    },
                                    onTogglePin = { pinnedIds = backend.prefs.togglePinnedModel(m.id) },
                                    onPick = {
                                        val profile = profileState.profile
                                        backend.selectModel(m.id)
                                        profile.effort?.let { backend.selectEffort(it) }
                                        profile.mode?.let {
                                            if (backend.planMode.value != (it == "plan")) backend.setPlanMode(it == "plan")
                                        }
                                        onDismiss()
                                    }
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            TextButton(onClick = { onDismiss(); onOpenSettings() }) {
                Icon(Icons.Outlined.Settings, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(L.dsh.chatUi.providersAndKeys)
            }
        }
    }
}

@Composable
private fun DshModelRow(
    m: AiModel,
    isOn: Boolean,
    isPinned: Boolean,
    showProviderPrefix: Boolean,
    profileControl: (@Composable () -> Unit)? = null,
    onTogglePin: () -> Unit,
    onPick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (isOn) DshAccent.copy(alpha = 0.1f) else MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, if (isOn) DshAccent.copy(alpha = 0.6f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.5.dp).clip(RoundedCornerShape(14.dp)).selectable(selected = isOn, role = Role.RadioButton, onClick = onPick)
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 8.dp, top = 9.dp, bottom = 9.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(m.displayName, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOf(
                            m.baseName.takeIf { showProviderPrefix && it.isNotBlank() },
                            DshPreferences.modelOf(m.id).takeIf { it != m.displayName },
                            m.description.ifBlank { null }
                        ).filterNotNull().joinToString(" · "),
                        fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f), maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                }
                if (m.supportsImages == true) Icon(Icons.Outlined.Image, L.dsh.chatUi.readsImages, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f), modifier = Modifier.size(16.dp))
                if (m.supportsThinking) {
                    Spacer(Modifier.width(4.dp))
                    Icon(Icons.Outlined.Psychology, L.dsh.chatUi.reasoning, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f), modifier = Modifier.size(16.dp))
                }
                ai.antigem.ui.models.ModelPinButton(pinned = isPinned, accent = DshAccent, onToggle = onTogglePin)
                if (isOn) {
                    Spacer(Modifier.width(2.dp))
                    Icon(Icons.Outlined.Check, null, tint = DshAccent, modifier = Modifier.size(20.dp))
                }
            }
            if (profileControl != null) {
                Spacer(Modifier.height(7.dp))
                Box(Modifier.padding(end = 6.dp)) {
                    profileControl()
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------------------------------
// ChatScreen's content lambdas already hold as many values as the JVM allows (255): one more captured local there
// breaks the app at runtime. So ChatScreen reaches DeepSeek Harness through these, which read the app's one
// ChatViewModel (or app-wide state) and capture nothing.

/** What ChatScreen asks of the settings dialog for dsh (the page to open on). */
object DshScreen {
    /** The DeepSeek Harness page Settings opens on next (null: its page list). */
    var settingsPage by mutableStateOf<DshSettingsPage?>(null)
}

/** Opens Settings → DeepSeek Harness ([page]: one of its pages). */
fun openDshSettings(page: DshSettingsPage? = null) {
    DshScreen.settingsPage = page
    ai.antigem.ui.chat.ChatViewModelHolder.peek()?.requestSettingsSection(
        (if (page != null) ai.antigem.ui.settings.SettingsSection.DSH_PAGE else ai.antigem.ui.settings.SettingsSection.DSH).name
    )
}

/** The chat on screen is a DeepSeek Harness chat. */
@Composable
fun isDshChatOnScreen(): Boolean =
    ai.antigem.ui.chat.ChatViewModelHolder.peek()?.activeAgent?.collectAsState()?.value == AgentKind.DSH

/** The same, outside composition (a click or send handler). */
fun dshChatOnScreenNow(): Boolean =
    ai.antigem.ui.chat.ChatViewModelHolder.peek()?.currentConversation?.value?.agent == AgentKind.DSH

/** Where DeepSeek Harness stands (installed, server), for the chat screen. */
@Composable
fun dshStateOnScreen(): DshState =
    ai.antigem.ui.chat.ChatViewModelHolder.peek()?.dshBackend?.state?.collectAsState()?.value ?: DshState.CHECKING

/** The dsh chat's controls strip, for the chat screen. (No reinstall prompt: dsh is remote now, not a local install.) */
@Composable
fun DshControlsStripOnScreen() {
    ai.antigem.ui.chat.ChatViewModelHolder.peek()?.dshBackend?.let {
        DshControlsStrip(it)
    }
}

/** dsh's model picker, for the chat screen. */
@Composable
fun DshModelSheetOnScreen(onDismiss: () -> Unit) {
    val b = ai.antigem.ui.chat.ChatViewModelHolder.peek()?.dshBackend ?: return
    DshModelSheet(b, onOpenSettings = { openDshSettings(DshSettingsPage.PROVIDERS) }, onDismiss = onDismiss)
}

/**
 * A dsh "/" command of the app ("/model", "/settings", "/mcp", "/new") typed or picked in a dsh chat: done here.
 * [openModelPicker] shows the model sheet. False when [text] is not one (or the chat on screen is not dsh's).
 */
fun runDshAppCommand(text: String, openModelPicker: () -> Unit): Boolean {
    if (!dshChatOnScreenNow()) return false
    val vm = ai.antigem.ui.chat.ChatViewModelHolder.peek() ?: return false
    val cmd = vm.dshBackend.appCommand(text) ?: return false
    when (cmd) {
        DshChatBackend.AppCommand.MODEL_PICKER -> openModelPicker()
        DshChatBackend.AppCommand.SETTINGS -> openDshSettings()
        DshChatBackend.AppCommand.MCP -> openDshSettings(DshSettingsPage.MCP)
        DshChatBackend.AppCommand.NEW_CHAT -> vm.startNewChat(AgentKind.DSH)
    }
    return true
}

/** The setup card a fresh dsh chat shows while dsh can't be used (not installed, server off…). */
@Composable
fun DshSetupPromptOnScreen(entry: ai.antigem.ui.agents.AgentStatusEntry?, onServerLogs: () -> Unit) {
    val state = dshStateOnScreen()
    ai.antigem.ui.agents.AgentSetupPrompt(
        agent = AgentKind.DSH,
        title = when (state) {
            DshState.CHECKING -> L.dsh.chatUi.startingDeepseekHarness
            DshState.NOT_INSTALLED -> L.dsh.chatUi.deepseekHarnessIsNotInstalled
            else -> L.dsh.chatUi.deepseekHarnessIsUnavailable
        },
        message = if (state == DshState.CHECKING) L.dsh.chatUi.waitingForTheServerToCome else entry?.detail ?: state.label,
        statusColor = entry?.color,
        actionLabel = entry?.action?.label,
        onAction = { entry?.action?.onClick?.invoke() },
        secondaryLabel = if (state == DshState.CHECKING) null else L.dsh.chatUi.serverLogs,
        onSecondary = onServerLogs
    )
}

/** Settings rows that open a dsh page from the chat (install, providers). */
@Composable
fun DshProvidersHint() {
    OutlinedButton(onClick = { openDshSettings(DshSettingsPage.PROVIDERS) }, shape = RoundedCornerShape(12.dp)) { Text(L.dsh.chatUi.providersAndKeys) }
}
