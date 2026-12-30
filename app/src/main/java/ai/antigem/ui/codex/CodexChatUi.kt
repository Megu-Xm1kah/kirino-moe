package ai.antigem.ui.codex

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.outlined.Schedule
import ai.antigem.data.agent.codex.CodexRateLimits
import ai.antigem.ui.models.quotaLeftColor
import kotlin.math.roundToInt
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.PanTool
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import ai.antigem.ui.drawer.FocusMenu as DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import ai.antigem.ui.drawer.FocusSheet as ModalBottomSheet
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.agent.codex.CodexChatBackend
import ai.antigem.data.agent.codex.CodexContextReading
import ai.antigem.data.agent.codex.CodexPending
import ai.antigem.data.agent.codex.CodexPreferences
import ai.antigem.data.agent.codex.CodexTranscript
import ai.antigem.data.agent.a
import ai.antigem.data.agent.o
import ai.antigem.data.agent.str
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.ChatMessage
import ai.antigem.ui.agents.AgentSheetHeader
import ai.antigem.ui.agents.ApprovalChoice
import ai.antigem.ui.agents.ApprovalItem
import ai.antigem.ui.claude.ControlChip
import ai.antigem.ui.claude.UsageBar
import ai.antigem.ui.components.CompactContextMeter
import ai.antigem.ui.components.RestoredContextText
import ai.antigem.ui.components.rememberHarnessContext
import ai.antigem.ui.components.ContextDisplay
import ai.antigem.ui.components.CodexAccent
import ai.antigem.theme.LocalWindowColors
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import ai.antigem.i18n.L

/**
 * Codex's approval requests as approval-panel items: allow once, allow for the rest of the session (or always allow
 * the command prefix Codex suggests), or deny with an optional note that Codex gets right away. [messages]: the chat,
 * where a file change's diff is (its request does not carry it).
 */
fun codexApprovalItems(pending: List<CodexPending>, backend: CodexChatBackend, messages: List<ChatMessage>): List<ApprovalItem> =
    pending.map { p ->
        val prm = p.params
        val tool = p.itemId?.let { id -> CodexTranscript.safeId(id) }?.let { id -> messages.asReversed().firstNotNullOfOrNull { m -> m.toolCalls.firstOrNull { it.id == id } } }
        val reason = prm.str("reason")
        val deny: (String?) -> Unit = { backend.deny(p.key, it) }
        when (p.method) {
            "item/commandExecution/requestApproval", "execCommandApproval" -> {
                val network = prm.o("networkApprovalContext")
                val command = prm.str("command")?.let { CodexTranscript.unwrapShell(it) }
                    ?: prm.a("command")?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.joinToString(" ")
                    ?: tool?.command.orEmpty()
                val rule = prm.a("proposedExecpolicyAmendment")?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
                ApprovalItem(
                    key = p.key,
                    agent = AgentKind.CODEX,
                    icon = if (network != null) Icons.Outlined.Language else Icons.Outlined.Terminal,
                    title = if (network != null) L.codex.chatUi.allowNetworkAccess else L.common.runACommand,
                    subtitle = network?.let { "${it.str("protocol").orEmpty()} ${it.str("host").orEmpty()}".trim() } ?: prm.str("cwd"),
                    preview = command.takeIf { it.isNotBlank() }?.let { "$ $it" },
                    reason = reason,
                    primary = ApprovalChoice(L.common.allow) { backend.approve(p.key) },
                    always = buildList {
                        add(ApprovalChoice(L.codex.chatUi.allowForThisSession, L.codex.chatUi.codexAsksAgainAfterARestart) { backend.approve(p.key, always = true) })
                        if (rule.isNotEmpty()) add(ApprovalChoice(L.codex.chatUi.alwaysAllowRule(rule.joinToString(" ")), L.codex.chatUi.codexSavesThisRule) { backend.approveRule(p.key) })
                    },
                    denyPlaceholder = L.codex.chatUi.tellCodexWhatToDoInstead,
                    onDeny = deny
                )
            }
            "item/fileChange/requestApproval", "applyPatchApproval" -> ApprovalItem(
                key = p.key,
                agent = AgentKind.CODEX,
                icon = Icons.Outlined.EditNote,
                title = L.codex.chatUi.changeFiles,
                subtitle = tool?.command,
                target = prm.str("grantRoot")?.let { L.codex.chatUi.writeAccessToValue(it) },
                preview = tool?.output?.takeIf { it.isNotBlank() }?.lines()?.take(80)?.joinToString("\n") { line ->
                    // the panel colors "+ " / "- " lines
                    when {
                        line.startsWith("+") && !line.startsWith("+ ") -> "+ " + line.drop(1)
                        line.startsWith("-") && !line.startsWith("- ") -> "- " + line.drop(1)
                        else -> line
                    }
                },
                reason = reason,
                primary = ApprovalChoice(L.common.allow) { backend.approve(p.key) },
                always = listOf(ApprovalChoice(L.codex.chatUi.allowEditsForThisSession, L.codex.chatUi.codexAsksAgainAfterARestart) { backend.approve(p.key, always = true) }),
                denyPlaceholder = L.codex.chatUi.tellCodexWhatToDoInstead,
                onDeny = deny
            )
            "item/permissions/requestApproval" -> ApprovalItem(
                key = p.key,
                agent = AgentKind.CODEX,
                icon = Icons.Outlined.Lock,
                title = L.codex.chatUi.grantMoreAccess,
                subtitle = prm.str("cwd"),
                preview = prm.o("permissions")?.toString(),
                reason = reason,
                primary = ApprovalChoice(L.codex.chatUi.allowForThisTurn) { backend.approve(p.key) },
                always = listOf(ApprovalChoice(L.codex.chatUi.allowForThisSession) { backend.approve(p.key, always = true) }),
                onDeny = deny
            )
            "mcpServer/elicitation/request" -> ApprovalItem(
                key = p.key,
                agent = AgentKind.CODEX,
                icon = Icons.Outlined.Extension,
                title = prm.str("title") ?: L.codex.chatUi.nameAsks(prm.str("serverName") ?: L.codex.chatUi.anMcpServer),
                subtitle = prm.str("serverName"),
                target = prm.str("url"),
                reason = prm.str("message") ?: prm.str("description"),
                primary = ApprovalChoice(L.common.continueText) { backend.approve(p.key) },
                onDeny = deny
            )
            else -> ApprovalItem(
                key = p.key,
                agent = AgentKind.CODEX,
                icon = Icons.Outlined.Shield,
                title = L.codex.chatUi.allowThis,
                subtitle = p.method,
                reason = reason,
                primary = ApprovalChoice(L.common.allow) { backend.approve(p.key) },
                onDeny = deny
            )
        }
    }

fun codexModeLabel(mode: String): String = when (mode) {
    CodexPreferences.MODE_READ_ONLY -> L.codex.chatUi.readOnly
    CodexPreferences.MODE_ASK -> L.common.askFirst
    CodexPreferences.MODE_FULL -> L.codex.chatUi.fullAccess
    else -> L.common.auto
}

fun codexModeDescription(mode: String): String = when (mode) {
    CodexPreferences.MODE_READ_ONLY -> L.codex.chatUi.readsTheProjectAsksBeforeChanging
    CodexPreferences.MODE_ASK -> L.codex.chatUi.editsFilesInTheProjectAsks
    CodexPreferences.MODE_FULL -> L.codex.chatUi.noSandboxAndNoQuestionsCodex
    else -> L.codex.chatUi.codexsDefaultEditsAndRunsCommands
}

@Composable
fun codexModeColor(mode: String): androidx.compose.ui.graphics.Color {
    val windowColors = LocalWindowColors.current
    return when (mode) {
        CodexPreferences.MODE_FULL -> windowColors.warning
        CodexPreferences.MODE_READ_ONLY -> windowColors.accentTeal
        else -> CodexAccent
    }
}

fun codexModeIcon(mode: String): ImageVector = when (mode) {
    CodexPreferences.MODE_READ_ONLY -> Icons.Outlined.Lock
    CodexPreferences.MODE_ASK -> Icons.Outlined.PanTool
    CodexPreferences.MODE_FULL -> Icons.Outlined.WarningAmber
    else -> Icons.Outlined.VerifiedUser
}

fun codexEffortLabel(effort: String): String = when (effort) {
    "" -> L.common.default
    "xhigh" -> L.codex.chatUi.extraHigh
    else -> effort.replaceFirstChar { it.uppercase() }
}

/** Codex chat controls above the input: reasoning effort, approval mode, and the retry notice. */
@Composable
fun CodexControlsStrip(backend: CodexChatBackend) {
    CompositionLocalProvider(ai.antigem.ui.components.LocalCompactHarness provides true) {
        CodexControlsContent(backend)
    }
}

@Composable
private fun CodexControlsContent(backend: CodexChatBackend) {
    val windowColors = LocalWindowColors.current
    val efforts by backend.efforts.collectAsState()
    val effort by backend.effort.collectAsState()
    val mode by backend.permissionMode.collectAsState()
    val notice by backend.notice.collectAsState()
    val plan by backend.planMode.collectAsState()
    val lastPlan by backend.lastPlan.collectAsState()
    val running by backend.isStreaming.collectAsState()
    val currentChat by backend.currentConversation.collectAsState()
    val selectedModel by backend.selectedModelId.collectAsState()
    val account by backend.contextAccount.collectAsState()
    val messages by backend.messages.collectAsState()
    val loading by backend.isLoadingConversation.collectAsState()
    val scope = currentChat?.takeIf { !loading && it.agent == AgentKind.CODEX }?.let {
        backend.contextScope(it.id, selectedModel, account, messages)
    }
    val window = rememberHarnessContext(scope, backend.contextFeed) { it.used to (it.limit ?: 0L) }
    val context = window.live
    val canChangeHistory = !running && messages.isNotEmpty()
    var effortSheet by remember { mutableStateOf(false) }
    var modeSheet by remember { mutableStateOf(false) }
    var reviewSheet by remember { mutableStateOf(false) }
    var contextDialog by remember(currentChat?.id) { mutableStateOf(false) }
    var confirmCompact by remember(currentChat?.id) { mutableStateOf(false) }
    var showMore by remember(currentChat?.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        notice?.let {
            Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(11.dp), strokeWidth = 1.5.dp, color = CodexAccent)
                Spacer(Modifier.width(6.dp))
                Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        val contextFirst = ai.antigem.ui.drawer.panelOptions().contextFirst
        val fraction = context?.fraction
        val showContext = context != null && context.used > 0L && fraction != null
        val usageChip: @Composable () -> Unit = {
            CompactContextMeter(
                fraction = fraction ?: window.restored?.fraction,
                restored = window.restored != null,
                fresh = context == null && !running && !loading && messages.isEmpty() && (currentChat?.stepCount ?: 0) == 0,
                onClick = { contextDialog = true }
            )
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (contextFirst) usageChip()
            if (plan && lastPlan != null && !running) ControlChip(
                text = L.codex.chatUi.implementPlan,
                icon = Icons.Outlined.PlayArrow,
                color = windowColors.success,
                highlighted = true,
                onClick = { backend.implementPlan() }
            )
            ControlChip(
                text = if (plan) L.codex.chatUi.planMode else L.codex.chatUi.plan,
                icon = Icons.Outlined.Lightbulb,
                color = ai.antigem.ui.components.HarnessMode,
                highlighted = plan,
                onClick = { backend.setPlanMode(!plan) }
            )
            ControlChip(
                text = codexModeLabel(mode),
                icon = Icons.Outlined.Shield,
                highlighted = mode == CodexPreferences.MODE_FULL,
                color = ai.antigem.ui.components.HarnessPermission,
                onClick = { modeSheet = true }
            )
            val reasoningLabel = L.codex.chatUi.reasoningCodexeffortlabel(codexEffortLabel(effort))
            if (efforts.isNotEmpty()) ControlChip(
                text = codexEffortLabel(effort),
                modifier = Modifier.semantics { contentDescription = reasoningLabel },
                icon = Icons.Outlined.Psychology,
                color = ai.antigem.ui.components.HarnessEffort,
                highlighted = effort == "high" || effort == "xhigh" || effort == "max" || effort == "ultra",
                onClick = { effortSheet = true }
            )
            if (!contextFirst) usageChip()
            ai.antigem.ui.chat.PromptsChip()
            Box {
                ControlChip(text = L.common.more, icon = Icons.Outlined.MoreHoriz, onClick = { showMore = true })
                DropdownMenu(expanded = showMore, onDismissRequest = { showMore = false }) {
                    if (!running) DropdownMenuItem(
                        text = { Text(L.codex.chatUi.review) },
                        leadingIcon = { Icon(Icons.Outlined.Search, null, Modifier.size(16.dp)) },
                        onClick = { showMore = false; reviewSheet = true }
                    )
                    DropdownMenuItem(
                        text = { Text(L.drawer.chatHistoryDrawer.forkConversation, fontSize = 13.sp, fontWeight = FontWeight.Medium) },
                        leadingIcon = { Icon(Icons.Outlined.AccountTree, null, Modifier.size(16.dp)) },
                        enabled = canChangeHistory,
                        onClick = {
                            showMore = false
                            currentChat?.id?.let(backend::forkConversation)
                        }
                    )
                    if (!showContext) DropdownMenuItem(
                        text = { Text(L.chat.agyChatControls.compactNow, fontSize = 13.sp, fontWeight = FontWeight.Medium) },
                        leadingIcon = { Icon(Icons.Outlined.Compress, null, Modifier.size(16.dp)) },
                        enabled = canChangeHistory,
                        onClick = { showMore = false; confirmCompact = true }
                    )
                }
            }
        }
    }
    if (contextDialog) CodexContextDialog(
        context,
        window.restored,
        canChangeHistory && context != null && window.restored == null,
        onCompact = {
            contextDialog = false
            confirmCompact = true
        }
    ) { contextDialog = false }
    if (confirmCompact) AlertDialog(
        onDismissRequest = { confirmCompact = false },
        title = { Text(L.chat.agyChatControls.compactThisChat) },
        text = { Text(L.codex.chatUi.compactDescription) },
        confirmButton = {
            TextButton(enabled = canChangeHistory, onClick = { confirmCompact = false; backend.compact() }) {
                Text(L.chat.agyChatControls.compact)
            }
        },
        dismissButton = { TextButton(onClick = { confirmCompact = false }) { Text(L.common.cancel) } }
    )
    if (reviewSheet) CodexReviewDialog(backend, onClose = { reviewSheet = false })
    if (effortSheet) {
        ai.antigem.ui.claude.ClaudePickerSheet(L.common.reasoning, L.codex.chatUi.howLongCodexThinksBeforeAnswering, { effortSheet = false }, agent = AgentKind.CODEX) {
            efforts.forEach { e ->
                ai.antigem.ui.claude.PickerOption(
                    title = codexEffortLabel(e),
                    description = when (e) {
                        "low", "minimal", "none" -> L.codex.chatUi.fastAnswersForSimpleTasks
                        "medium" -> L.codex.chatUi.balancedTheUsualChoice
                        "high" -> L.codex.chatUi.thinksLongerOnHardProblemsUses
                        else -> L.codex.chatUi.longestThinkingUsesTheMostOf
                    },
                    color = CodexAccent,
                    selected = e == effort,
                    icon = Icons.Outlined.Psychology,
                    onClick = { backend.selectEffort(e); effortSheet = false }
                )
            }
            SheetNote(L.codex.chatUi.appliesToTheNextMessageAnd)
        }
    }
    // a model of another provider was picked in this chat: asked here (the strip is on screen with every Codex chat)
    CodexProviderSwitchDialog(backend)
    if (modeSheet) {
        ai.antigem.ui.claude.ClaudePickerSheet(L.common.approvals, L.codex.chatUi.whatCodexAsksBeforeDoing, { modeSheet = false }, agent = AgentKind.CODEX) {
            CodexPreferences.MODES.forEach { m ->
                ai.antigem.ui.claude.PickerOption(
                    title = codexModeLabel(m),
                    description = codexModeDescription(m),
                    color = codexModeColor(m),
                    selected = m == mode,
                    icon = codexModeIcon(m),
                    onClick = { backend.setPermissionMode(m); modeSheet = false }
                )
            }
            SheetNote(L.codex.chatUi.appliesToTheNextMessageOf)
        }
    }
}

/**
 * Moving a chat that already ran to another provider: Codex continues it as a copy there (the whole history is sent
 * to the new provider with the next message) and archives the old one. A new chat is usually the better choice.
 */
@Composable
fun CodexProviderSwitchDialog(backend: CodexChatBackend) {
    val windowColors = LocalWindowColors.current
    val sw by backend.pendingProviderSwitch.collectAsState()
    val pending = sw ?: return
    var wait by remember(pending) { mutableStateOf(3) }
    LaunchedEffect(pending) {
        while (wait > 0) {
            kotlinx.coroutines.delay(1_000)
            wait--
        }
    }
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
    AlertDialog(
        onDismissRequest = { backend.cancelProviderSwitch() },
        title = { Text(L.codex.providers.switchProviderInThisChat, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(L.codex.providers.thisChatRunsOnFromMovingIt(pending.fromLabel, pending.toLabel), fontSize = 13.5.sp)
                Text(L.codex.providers.codexKeepsAChatOnOneProvider, fontSize = 13.sp, color = muted)
                Text(L.codex.providers.theWholeConversationIsSentAgain, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = windowColors.danger)
                Text(L.codex.providers.startingANewChatIsUsuallyBetter, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
            }
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                androidx.compose.material3.Button(
                    onClick = { backend.startNewChatWithPendingModel() },
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = CodexAccent, contentColor = androidx.compose.ui.graphics.Color.White)
                ) { Text(L.codex.providers.startANewChatWithIt) }
                TextButton(onClick = { backend.cancelProviderSwitch() }) { Text(L.common.cancel) }
                TextButton(onClick = { backend.confirmProviderSwitch() }, enabled = wait == 0) {
                    Text(
                        L.codex.providers.moveThisChat + if (wait > 0) " ($wait)" else "",
                        color = if (wait == 0) windowColors.danger else windowColors.danger.copy(alpha = 0.4f),
                        fontSize = 12.5.sp
                    )
                }
            }
        }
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

private data class CodexMeter(val label: String, val percent: Int, val reset: String?)

private fun codexDuration(minutes: Long): String {
    val days = minutes / 1440
    val hours = minutes / 60 % 24
    val mins = minutes % 60
    val units = L.models.modelSelectorBottom
    return when {
        days > 0 && hours > 0 -> units.daysDHoursH(days, hours)
        days > 0 -> units.daysD(days)
        hours > 0 && mins > 0 -> units.hoursHMinsM(hours, mins)
        hours > 0 -> units.hoursH(hours)
        else -> units.minsM(mins)
    }
}

private fun codexMeters(limits: CodexRateLimits?, now: Long): List<CodexMeter> =
    listOfNotNull(limits?.primary, limits?.secondary).mapNotNull { window ->
        if (!window.usedPercent.isFinite()) return@mapNotNull null
        CodexMeter(
            label = window.windowMinutes?.let(::codexDuration) ?: L.codex.chatUi.limit,
            percent = (100.0 - window.usedPercent).coerceIn(0.0, 100.0).roundToInt(),
            reset = window.resetsAt?.let { target ->
                val seconds = target - now
                if (seconds <= 0) L.codex.settings.resetsNow
                else codexDuration((seconds + 59) / 60)
            }
        )
    }

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun CodexLimitMeter(meter: CodexMeter, compact: Boolean, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val fraction = meter.percent / 100f
    val tint = quotaLeftColor(fraction, LocalWindowColors.current)
    Column(modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.Start)
        ) {
            Text(meter.label, color = colors.onBackground, fontWeight = FontWeight.SemiBold,
                fontSize = if (compact) 13.sp else 16.sp, modifier = Modifier.weight(1f))
            Text(L.codex.chatUi.percentRemaining(meter.percent), color = tint,
                fontWeight = FontWeight.Bold, fontSize = if (compact) 13.sp else 16.sp)
        }
        val pill = RoundedCornerShape(50)
        Box(Modifier.fillMaxWidth().height(if (compact) 5.dp else 8.dp)
            .background(colors.onBackground.copy(alpha = 0.13f), pill)) {
            if (fraction > 0f) Box(Modifier.fillMaxWidth(fraction).height(if (compact) 5.dp else 8.dp)
                .background(tint, pill))
        }
        meter.reset?.let { reset ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Schedule, null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
                Spacer(Modifier.width(4.dp))
                Text(reset, color = colors.onSurfaceVariant, fontSize = if (compact) 12.sp else 13.sp,
                    lineHeight = 17.sp)
            }
        }
    }
}

@Composable
private fun CodexLimitsSummary(meters: List<CodexMeter>, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(14.dp))
            .background(colors.primary.copy(alpha = 0.09f))
            .clickable(role = Role.Button, onClickLabel = L.codex.settings.usageLimits, onClick = onClick)
            .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${L.codex.providers.chatgpt} · ${L.codex.chatUi.limits}", Modifier.weight(1f),
                fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.onBackground)
            Icon(Icons.Outlined.Info, null, Modifier.size(18.dp), tint = colors.primary)
        }
        if (meters.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                meters.forEach { CodexLimitMeter(it, compact = true, modifier = Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun CodexContextDialog(
    reading: CodexContextReading?,
    restored: ContextDisplay?,
    canCompact: Boolean,
    onCompact: () -> Unit,
    onDismiss: () -> Unit
) {
    val format = java.text.NumberFormat.getIntegerInstance()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(L.claude.chatControls.contextWindow) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (restored != null) {
                    RestoredContextText(restored)
                } else if (reading == null) {
                    Text(L.claude.chatControls.contextUsageShowsOnceThisChat)
                } else {
                    val fraction = reading.fraction
                    val limit = reading.limit
                    if (fraction != null && limit != null) {
                        Text(L.codex.chatUi.lastRequestOfWindow(format.format(reading.used), format.format(limit)))
                        UsageBar(L.claude.chatControls.used, fraction, null)
                    } else Text(L.codex.chatUi.lastRequestTokens(format.format(reading.used)))
                    reading.input?.let { Text(L.codex.chatUi.contextInputTokens(format.format(it))) }
                    if (reading.cached > 0) Text(L.codex.chatUi.contextCachedTokens(format.format(reading.cached)))
                    reading.output?.let { Text(L.codex.chatUi.contextOutputTokens(format.format(it))) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(L.common.close) } },
        dismissButton = {
            if (canCompact && reading != null && restored == null) TextButton(onClick = onCompact) { Text(L.chat.agyChatControls.compactNow) }
        }
    )
}

@Composable
private fun CodexChatLimitsDialog(backend: CodexChatBackend, meters: List<CodexMeter>, onDismiss: () -> Unit) {
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(backend) {
        backend.refreshRateLimits()
        loading = false
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.background,
        title = { Text(L.codex.settings.usageLimits, fontSize = 20.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                when {
                    meters.isNotEmpty() -> meters.forEach { CodexLimitMeter(it, compact = false) }
                    loading -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = CodexAccent)
                    else -> Text(L.codex.settings.noLimitsReportedForThisAccount)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(L.common.close) } }
    )
}

private enum class ReviewTarget(val title: String, val hint: String? = null) {
    CHANGES("Uncommitted changes"),
    BRANCH("Compare with branch", "Branch name"),
    COMMIT("Specific commit", "Commit ID"),
    CUSTOM("Custom instructions", "What should Codex review?")
}

@Composable
private fun CodexReviewDialog(backend: CodexChatBackend, onClose: () -> Unit) {
    var target by remember { mutableStateOf(ReviewTarget.CHANGES) }
    var input by remember(target) { mutableStateOf("") }
    var refs by remember(target) { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    LaunchedEffect(target) {
        val path = backend.reviewWorkspace() ?: return@LaunchedEffect
        val git = ai.antigem.data.daemon.GitApiClient
        refs = when (target) {
            ReviewTarget.BRANCH -> git.getBranches(path).filterNot { it.isCurrent }.map { it.name to it.name }
            ReviewTarget.COMMIT -> git.getLog(path, limit = 20).map { it.hash to "${it.shortHash}  ${it.message}" }
            else -> emptyList()
        }
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Review changes") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                ReviewTarget.entries.forEach { option ->
                    Row(
                        Modifier.fillMaxWidth().selectable(
                            selected = target == option, role = Role.RadioButton, onClick = { target = option }
                        ).padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        androidx.compose.material3.RadioButton(selected = target == option, onClick = null)
                        Spacer(Modifier.width(8.dp))
                        Text(option.title)
                    }
                }
                target.hint?.let { hint ->
                    androidx.compose.material3.OutlinedTextField(
                        value = input, onValueChange = { input = it }, label = { Text(hint) },
                        singleLine = target != ReviewTarget.CUSTOM, modifier = Modifier.fillMaxWidth()
                    )
                }
                if (refs.isNotEmpty()) Column(Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState())) {
                    refs.forEach { (value, label) ->
                        TextButton(onClick = { input = value }) {
                            Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = target.hint == null || input.isNotBlank(),
                onClick = {
                    when (target) {
                        ReviewTarget.CHANGES -> backend.startReview(null)
                        ReviewTarget.BRANCH -> backend.reviewBranch(input.trim())
                        ReviewTarget.COMMIT -> backend.reviewCommit(input.trim())
                        ReviewTarget.CUSTOM -> backend.startReview(input.trim())
                    }
                    onClose()
                }
            ) { Text("Start review") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(L.common.cancel) } }
    )
}

/** Codex's model picker: the models the signed-in account can use, under the plan's usage limits. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CodexModelSheet(backend: CodexChatBackend, onOpenSettings: () -> Unit, onDismiss: () -> Unit) {
    val models by backend.availableModels.collectAsState()
    val selected by backend.selectedModelId.collectAsState()
    val refreshing by backend.isRefreshingModels.collectAsState()
    val error by backend.modelsError.collectAsState()
    val limits by backend.rateLimits.collectAsState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    // the provider chip last picked ("" = All); a provider that is gone shows All
    var filter by remember { mutableStateOf(backend.prefs.pickerProvider()) }
    LaunchedEffect(Unit) {
        backend.refreshModels()
        backend.refreshRateLimits()
    }
    // Both surfaces use the same clock, including while a refresh is in flight.
    var now by remember { mutableStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(limits) {
        do {
            now = System.currentTimeMillis() / 1000
            val next = listOfNotNull(limits?.primary?.resetsAt, limits?.secondary?.resetsAt)
                .filter { it > now }.minOfOrNull { (it - now - 1) % 60 + 1 } ?: break
            kotlinx.coroutines.delay(next * 1000)
        } while (true)
    }
    val meters = codexMeters(limits, now)
    var limitsDialog by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.background,
        tonalElevation = 0.dp,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        ai.antigem.ui.models.CompactModelPickerColumn(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 16.dp).navigationBarsPadding()) {
            AgentSheetHeader(
                AgentKind.CODEX,
                title = L.common.selectModel,
                detail = null,
                refreshing = refreshing,
                onRefresh = {
                    // the models and the plan limits shown above them
                    backend.refreshModels()
                    scope.launch { backend.refreshRateLimits() }
                }
            )
            CodexLimitsSummary(meters) { limitsDialog = true }
            if (limitsDialog) CodexChatLimitsDialog(backend, meters) { limitsDialog = false }
            // Codex's own models (under the plan's limits) and one group per custom provider ("@provider/model")
            val own = remember(models) { models.filter { ai.antigem.data.agent.codex.codexProviderOf(it.id).isEmpty() } }
            val byProvider = remember(models) { models.filter { ai.antigem.data.agent.codex.codexProviderOf(it.id).isNotEmpty() }.groupBy { ai.antigem.data.agent.codex.codexProviderOf(it.id) } }
            // one chip per group, shown once there are two: a provider's models are a tap away instead of a long scroll
            val chips = if (byProvider.size + (if (own.isNotEmpty()) 1 else 0) < 2) emptyList() else {
                listOf(ai.antigem.ui.models.ProviderChip("", L.models.providerFilter.all, models.size)) +
                    (if (own.isNotEmpty()) listOf(ai.antigem.ui.models.ProviderChip(OWN_MODELS, L.codex.providers.chatgpt, own.size, own.any { it.id == selected })) else emptyList()) +
                    byProvider.map { (id, list) -> ai.antigem.ui.models.ProviderChip(id, list.first().baseName.ifBlank { id }, list.size, list.any { it.id == selected }) }
            }
            val shownProvider = filter.takeIf { f -> chips.any { it.key == f } }.orEmpty()
            fun matches(m: ai.antigem.domain.model.AiModel) =
                query.isBlank() || m.displayName.contains(query, true) || m.id.contains(query, true) || m.description.contains(query, true)
            val ownShown = if (shownProvider.isEmpty() || shownProvider == OWN_MODELS) own.filter(::matches) else emptyList()
            val custom = byProvider.filterKeys { shownProvider.isEmpty() || it == shownProvider }
                .mapValues { (_, list) -> list.filter(::matches) }.filterValues { it.isNotEmpty() }
            if (models.size > 8) {
                val colors = MaterialTheme.colorScheme
                val searchLabel = L.codex.providers.searchModels
                BasicTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
                    cursorBrush = SolidColor(CodexAccent),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .semantics { contentDescription = searchLabel },
                    decorationBox = { field ->
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Row(
                                Modifier.fillMaxWidth().background(colors.onSurface.copy(alpha = 0.06f), RoundedCornerShape(10.dp))
                                    .heightIn(min = 40.dp).padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Outlined.Search, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                                Spacer(Modifier.width(8.dp))
                                Box(Modifier.weight(1f)) {
                                    if (query.isEmpty()) Text(searchLabel, fontSize = 13.sp, color = colors.onSurfaceVariant,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    field()
                                }
                            }
                        }
                    }
                )
            }
            if (chips.isNotEmpty()) {
                ai.antigem.ui.models.ProviderFilterRow(chips, shownProvider, CodexAccent) {
                    filter = it
                    backend.prefs.setPickerProvider(it)
                }
                Spacer(Modifier.height(4.dp))
            }
            error?.let { Text(it, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 6.dp)) }
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 520.dp)) {
                items(ownShown, key = { it.id }) { m ->
                    val efforts = backend.effortsOf(m.id)
                    val modes = listOf("default", "plan")
                    val profileState = ai.antigem.ui.models.rememberModelProfile(
                        ai.antigem.domain.model.AgentKind.CODEX, m.id, efforts
                    )
                    CodexModelRow(
                        m = m,
                        isOn = m.id == selected,
                        profileControl = {
                            ai.antigem.ui.models.ModelDefaultsRow(
                                state = profileState,
                                modes = modes,
                                efforts = efforts,
                                accent = CodexAccent
                            )
                        }
                    ) {
                        val profile = profileState.profile
                        backend.selectModel(m.id)
                        profile.mode?.let { backend.setPlanMode(it == "plan") }
                        profile.effort?.let { backend.selectEffort(it) }
                        onDismiss()
                    }
                }
                custom.forEach { (_, list) ->
                    val providerName = list.first().baseName
                    item(key = "provider:" + ai.antigem.data.agent.codex.codexProviderOf(list.first().id)) {
                        Text(
                            L.codex.providers.providerNameCountModels(providerName, list.size),
                            fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = CodexAccent,
                            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp, start = 4.dp)
                        )
                    }
                    items(list, key = { it.id }) { m ->
                        val efforts = backend.effortsOf(m.id)
                        val modes = listOf("default", "plan")
                        val profileState = ai.antigem.ui.models.rememberModelProfile(
                            ai.antigem.domain.model.AgentKind.CODEX, m.id, efforts
                        )
                        CodexModelRow(
                            m = m,
                            isOn = m.id == selected,
                            profileControl = {
                                ai.antigem.ui.models.ModelDefaultsRow(
                                    state = profileState,
                                    modes = modes,
                                    efforts = efforts,
                                    accent = CodexAccent
                                )
                            }
                        ) {
                            val profile = profileState.profile
                            backend.selectModel(m.id)
                            profile.mode?.let { backend.setPlanMode(it == "plan") }
                            profile.effort?.let { backend.selectEffort(it) }
                            onDismiss()
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            TextButton(onClick = { onDismiss(); onOpenSettings() }) {
                Icon(Icons.Outlined.Settings, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(L.codex.chatUi.codexAccountAndSettings)
            }
        }
    }
}

/** The model picker's chip of Codex's own models (no provider id has an underscore). */
private const val OWN_MODELS = "_own"

/** One model of the picker; [onPick] selects it. */
@Composable
private fun CodexModelRow(
    m: ai.antigem.domain.model.AiModel,
    isOn: Boolean,
    profileControl: (@Composable () -> Unit)? = null,
    onPick: () -> Unit
) {
    var expanded by remember(m.id) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().padding(vertical = if (isOn) 4.dp else 0.dp).clip(RoundedCornerShape(10.dp))
            .background(if (isOn) colors.primary.copy(alpha = 0.14f) else colors.background)
    ) {
        Row(
            Modifier.fillMaxWidth().then(
                if (isOn) Modifier.selectable(selected = true, role = Role.RadioButton, onClick = onPick) else Modifier
            ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                Modifier.weight(1f).heightIn(min = 52.dp)
                    .then(if (isOn) Modifier else Modifier.selectable(selected = false, role = Role.RadioButton, onClick = onPick))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.Center
            ) {
                Text(m.displayName + if (m.isDefault) " · ${L.common.default}" else "",
                    color = colors.onSurface, fontSize = 14.sp, lineHeight = 19.sp,
                    fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (m.description.isNotBlank()) Text(
                    m.description, fontSize = 11.5.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
            if (isOn) {
                Icon(Icons.Outlined.Check, null, tint = colors.primary,
                    modifier = Modifier.padding(15.dp).size(18.dp))
            } else if (profileControl != null) {
                val action = if (expanded) L.common.collapse else L.common.expand
                IconButton(onClick = { expanded = !expanded }, modifier = Modifier.size(48.dp)) {
                    Icon(
                        if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = "$action · ${L.common.default} · ${m.displayName}",
                        tint = if (expanded) CodexAccent else colors.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
        if ((isOn || expanded) && profileControl != null) {
            Box(Modifier.padding(horizontal = 10.dp).padding(bottom = 6.dp)) { profileControl() }
        }
    }
    HorizontalDivider(color = colors.onSurface.copy(alpha = 0.08f))
}
