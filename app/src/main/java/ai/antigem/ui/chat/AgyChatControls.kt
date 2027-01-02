package ai.antigem.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DataUsage
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Shield
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import ai.antigem.ui.drawer.FocusMenu as DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.AiModel
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import ai.antigem.ui.claude.ClaudePickerSheet
import ai.antigem.ui.claude.ControlChip
import ai.antigem.ui.claude.PickerOption
import ai.antigem.ui.claude.UsageBar
import ai.antigem.ui.claude.usageColor
import ai.antigem.ui.components.AgyAccent
import ai.antigem.ui.components.RestoredContextText
import ai.antigem.ui.components.rememberHarnessContext
import ai.antigem.ui.components.ContextDisplay
import ai.antigem.ui.components.HarnessContext
import exa.language_server_pb.ContextWindowUsage

internal const val AGY_CONTEXT_WINDOW = 256_000

// thinking levels low to high; one the app doesn't know goes last
private fun levelRank(m: AiModel): Int = when (m.levelKey.lowercase()) {
    "minimal" -> 0
    "low" -> 1
    "medium", "med" -> 2
    "high" -> 3
    "xhigh" -> 4
    "max" -> 5
    else -> 6
}

private fun tokens(n: Int): String = when {
    n >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", n / 1_000_000.0)
    n >= 1000 -> "${n / 1000}k"
    else -> n.toString()
}

/** AGY session permissions, model level and context usage. */
@Composable
fun AgyControlsStrip(
    viewModel: ChatViewModel,
    isCloud: Boolean,
    hubOnline: Boolean,
    onOpenPermissionSettings: () -> Unit,
    onCompact: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val windowColors = LocalWindowColors.current
    val pending by viewModel.pendingApprovals.collectAsState()
    val models by viewModel.enabledModels.collectAsState()
    val selectedId by viewModel.selectedModelId.collectAsState()
    val remote by viewModel.activeRemoteTarget.collectAsState()
    val window = rememberAgyContext(viewModel)
    val studio = LocalStudioReadOnly.current
    var levelSheet by remember { mutableStateOf(false) }
    var contextDialog by remember { mutableStateOf(false) }
    var browserDialog by remember { mutableStateOf(false) }
    var showMore by remember { mutableStateOf(false) }

    val model = models.firstOrNull { it.id == selectedId }
    val levels = remember(models, model?.groupKey) {
        model?.groupKey?.takeIf { it.isNotBlank() }?.let { g -> models.filter { it.groupKey == g }.sortedBy(::levelRank) }.orEmpty()
    }
    val usage = window.live
    // the chosen model's own limit: switching models changes it at once (fallback to hardcoded 256k window)
    val maxTokens = model?.contextLimit?.takeIf { !remote && it > 0 } ?: AGY_CONTEXT_WINDOW
    // an agy older than AntiGem needs: asks to update it (Settings → Account & CLI), before the strip may leave early
    if (!studio) ai.antigem.ui.agents.AgyUpdateDialog(hubOnline) { viewModel.requestSettingsSection("AGY_CLI") }
    // Browser chip: agy's own web page for local chats (a cloud chat runs in Google's cloud)
    val browserChip = !isCloud

    Row(
        modifier = modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val contextFirst = ai.antigem.ui.drawer.panelOptions().contextFirst
        val fraction = usage?.takeIf { it.estimated_tokens_used > 0 && maxTokens > 0 }
            ?.let { it.estimated_tokens_used.toDouble() / maxTokens } ?: window.restored?.fraction
        val usageChip: @Composable () -> Unit = {
            if (fraction != null) {
                ControlChip(
                    text = (if (window.restored != null) "~" else "") + L.chat.agyChatControls.contextPercent((fraction * 100).toInt()),
                    icon = Icons.Outlined.DataUsage,
                    color = usageColor(fraction, windowColors),
                    onClick = { contextDialog = true }
                )
            }
        }
        if (contextFirst) usageChip()
        if (!studio) {
            ControlChip(
                text = if (pending.isEmpty()) L.common.permissions else "${L.common.permissions} (${pending.size})",
                icon = Icons.Outlined.Shield,
                color = if (pending.isEmpty()) windowColors.accentTeal else windowColors.warning,
                highlighted = pending.isNotEmpty(),
                onClick = onOpenPermissionSettings
            )
        }
        if (model != null && levels.size > 1) {
            ControlChip(
                text = L.chat.agyChatControls.thinkingLevel(model.tier?.ifBlank { null } ?: model.levelKey),
                icon = Icons.Outlined.Psychology,
                color = AgyAccent,
                highlighted = true,
                onClick = { levelSheet = true }
            )
        }
        if (!contextFirst) usageChip()
        PromptsChip()
        if (browserChip) Box {
            ControlChip(text = L.common.more, icon = Icons.Outlined.MoreHoriz, onClick = { showMore = true })
            DropdownMenu(expanded = showMore, onDismissRequest = { showMore = false }) {
                DropdownMenuItem(
                    text = { Text(L.chat.agyChatControls.browser) },
                    onClick = { showMore = false; browserDialog = true }
                )
            }
        }
    }

    if (levelSheet && model != null) {
        ClaudePickerSheet(L.common.thinking, L.chat.agyChatControls.howLongBasenameThinks(model.baseName.ifBlank { model.displayName }), { levelSheet = false }, agent = AgentKind.AGY) {
            levels.forEachIndexed { index, m ->
                PickerOption(
                    title = m.tier?.ifBlank { null } ?: m.levelKey,
                    description = m.description.ifBlank { m.displayName },
                    color = AgyAccent,
                    selected = m.id == selectedId,
                    leading = { LevelBars(index + 1, levels.size, AgyAccent) },
                    onClick = {
                        levelSheet = false
                        viewModel.selectModel(m.id)
                    }
                )
            }
        }
    }

    if (contextDialog) AgyContextDialog(usage, maxTokens, onCompact, window.restored) { contextDialog = false }

    if (browserDialog) {
        // a chat the hub knows (one with messages) opens at /c/<id>; a new one at the web page's home
        val cascadeId = viewModel.currentConversation.value?.id?.takeIf { viewModel.messages.value.isNotEmpty() }
        AgyBrowserDialog(cascadeId) { browserDialog = false }
    }
}

/** Signal-style meter: [filled] of [total] bars (decoration: the option's title names the level). */
@Composable
private fun LevelBars(filled: Int, total: Int, color: Color) {
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        for (i in 1..total) {
            Box(
                Modifier.width(3.dp).height((5 + i * 13 / total).dp).clip(RoundedCornerShape(1.dp))
                    .background(if (i <= filled) color else color.copy(alpha = 0.22f))
            )
        }
    }
}

/**
 * The Antigravity chat's context window (`/context`, the context chip): tokens used of the model's window and what
 * fills it, as the hub last reported. [modelLimit]: the chosen model's window when known (0: the hub's), so a model
 * switch shows its window before its first reply. [onCompact]: a button that sends `/compact`, after a confirmation
 * (an accidental tap would summarize the chat).
 */
@Composable
internal fun rememberAgyContext(viewModel: ChatViewModel): HarnessContext<ContextWindowUsage> {
    val remote by viewModel.activeRemoteTarget.collectAsState()
    val chat by viewModel.currentConversation.collectAsState()
    val loading by viewModel.isLoadingConversation.collectAsState()
    val model by viewModel.selectedModelId.collectAsState()
    val models by viewModel.enabledModels.collectAsState()
    val capacity = if (remote) 0 else models.firstOrNull { it.id == model }?.contextLimit ?: 0
    val id = chat?.takeIf { !loading && it.agent == AgentKind.AGY }?.id
    val scope = if (remote) {
        val backend = viewModel.remoteAgyBackend
        val account by backend.contextAccount.collectAsState()
        val rows by backend.messages.collectAsState()
        id?.let { backend.contextScope(it, model, account, rows) }
    } else {
        val backend = viewModel.agyBackend
        val auth by backend.agyAuthInfo.collectAsState()
        val rows by backend.messages.collectAsState()
        id?.let { backend.contextScope(it, model, auth, rows) }
    }
    val feed = if (remote) viewModel.remoteAgyBackend.contextFeed else viewModel.agyBackend.contextFeed
    return rememberHarnessContext(scope, feed) {
        it.estimated_tokens_used.toLong() to (capacity.takeIf { n -> n > 0 } ?: AGY_CONTEXT_WINDOW).toLong()
    }
}

@Composable
internal fun AgyContextDialog(
    usage: ContextWindowUsage?, modelLimit: Int, onCompact: (() -> Unit)?,
    restored: ContextDisplay? = null,
    onDismiss: () -> Unit
) {
    var confirmCompact by remember { mutableStateOf(false) }
    val canCompact = onCompact != null && (usage != null || restored != null)
    if (confirmCompact && canCompact) {
        AlertDialog(
            onDismissRequest = { confirmCompact = false },
            title = { Text(L.chat.agyChatControls.compactThisChat, fontWeight = FontWeight.Bold) },
            text = { Text(L.chat.agyChatControls.antigravitySummarizesTheConversationSo, fontSize = 13.sp) },
            confirmButton = { TextButton(onClick = { onDismiss(); onCompact() }) { Text(L.chat.agyChatControls.compact) } },
            dismissButton = { TextButton(onClick = { confirmCompact = false }) { Text(L.common.cancel) } }
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(L.claude.chatControls.contextWindow, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (restored != null) {
                    RestoredContextText(restored)
                    if (onCompact != null) {
                        Text(
                            L.claude.chatControls.sendCompactToSummarizeTheConversation,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }
                } else if (usage == null || usage.estimated_tokens_used < 0) {
                    val capacity = modelLimit.takeIf { it > 0 } ?: AGY_CONTEXT_WINDOW
                    if (capacity > 0) Text(L.dsh.chatUi.tokensTokens(java.text.NumberFormat.getIntegerInstance().format(capacity)))
                    Text(L.claude.chatControls.contextUsageShowsOnceThisChat, fontSize = 13.sp)
                } else {
                    val max = modelLimit.takeIf { it > 0 } ?: AGY_CONTEXT_WINDOW
                    if (max <= 0) {
                        Text(L.claude.chatControls.used + " " + L.dsh.chatUi.tokensTokens(tokens(usage.estimated_tokens_used)))
                        return@Column
                    }
                    val fraction = usage.estimated_tokens_used.toDouble() / max
                    Text(
                        L.claude.chatControls.compacttokensOfCompacttokens2TokensUsed(tokens(usage.estimated_tokens_used), tokens(max), (fraction * 100).toInt()),
                        fontSize = 13.sp
                    )
                    UsageBar(L.claude.chatControls.used, fraction, null)
                    if (usage.max_context_tokens > max) {
                        Text(
                            "Model window: ${tokens(usage.max_context_tokens)}",
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                        )
                    }
                    if (usage.estimated_after_compaction) {
                        Text(
                            L.chat.agyChatControls.estimatedAfterTheLastCompactionExact,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                        )
                    }
                    val nonEmptyGroups = usage.token_groups.filter { it.num_tokens > 0 }
                    if (nonEmptyGroups.isNotEmpty()) {
                        HorizontalDivider(Modifier.padding(vertical = 4.dp))
                        nonEmptyGroups.sortedByDescending { it.num_tokens }.forEach { g ->
                            TokenRow(g.name, g.num_tokens, nested = false)
                            g.children.filter { it.num_tokens > 0 }.sortedByDescending { it.num_tokens }.forEach { c ->
                                TokenRow(c.name, c.num_tokens, nested = true)
                            }
                        }
                    }
                    if (onCompact != null) {
                        Text(
                            L.claude.chatControls.sendCompactToSummarizeTheConversation,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (canCompact) {
                TextButton(onClick = { confirmCompact = true }) { Text(L.chat.agyChatControls.compactNow) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.common.close) } }
    )
}

/** One part of the context and its tokens; TalkBack reads the row as one item. */
@Composable
private fun TokenRow(name: String, count: Int, nested: Boolean) {
    Row(
        Modifier.fillMaxWidth().padding(start = if (nested) 12.dp else 0.dp).semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(name, fontSize = if (nested) 12.sp else 12.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (nested) 0.75f else 1f))
        Text(tokens(count), fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
    }
}
