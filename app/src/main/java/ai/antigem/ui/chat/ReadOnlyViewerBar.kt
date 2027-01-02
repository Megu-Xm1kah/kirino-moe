package ai.antigem.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.i18n.L
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.Conversation
import ai.antigem.domain.model.MessageRole
import ai.antigem.ui.agents.AgentMark
import ai.antigem.ui.components.formatCallbackModel
import ai.antigem.ui.components.label
import ai.antigem.ui.components.rememberHarnessContext
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.a11yMinTouchTarget
import ai.antigem.ui.teams.readableAccentOn

private data class WorkerInfo(val model: String, val effort: String?, val context: String?)

private fun contextLabel(used: Long?, limit: Long?, restored: Double?): String? {
    val live = if (used != null && limit != null && limit > 0) used.toDouble() / limit else null
    val fraction = live ?: restored ?: return null
    return (if (live == null) "~" else "") + L.chat.agyChatControls.contextPercent((fraction * 100).toInt())
}

@Composable
private fun threadEffort(vm: ChatViewModel, id: String): String? {
    val context = LocalContext.current.applicationContext
    fun read() = vm.codexPrefs.effortOf(id)?.takeIf { it.isNotBlank() }
    val effort = remember(vm, id) { mutableStateOf(read()) }
    DisposableEffect(context, vm, id) {
        // CodexPreferences can update a thread independently of the shared backend flow.
        val prefs = context.getSharedPreferences("codex_prefs", Context.MODE_PRIVATE)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> effort.value = read() }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        effort.value = read()
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return effort.value
}

@Composable
private fun workerInfo(vm: ChatViewModel, chat: Conversation): WorkerInfo {
    val id = chat.id
    val rows = vm.messages.collectAsState().value
    val loading = vm.isLoadingConversation.collectAsState().value
    val draft = ai.antigem.data.chat.PendingChatDrafts.configOf(id)
    val reply = rows.lastOrNull { it.conversationId == id && it.role == MessageRole.ASSISTANT }
    // A selected model can still belong to the previous screen. Only use chat-owned evidence.
    val recorded = if (chat.agent == AgentKind.AGY && !vm.remoteAgyBackend.isBoxChat(id))
        vm.agyBackend.recordedModelOfChat(id) else null
    val model = recorded.orEmpty().ifBlank { chat.modelId }.ifBlank { draft?.model.orEmpty() }
        .ifBlank { reply?.tokenUsage?.model.orEmpty() }.ifBlank { reply?.modelId.orEmpty() }
    val catalog = vm.enabledModels.collectAsState().value
    val entry = catalog.firstOrNull { model.isNotBlank() && (it.id == model || it.key == model) }
    val ready = !loading && model.isNotBlank()
    fun matchesModel(candidate: String) = candidate.isNotBlank() &&
        (candidate == model || candidate == entry?.id || candidate == entry?.key)
    var effort = draft?.effort?.takeIf { it.isNotBlank() && (draft.model.isBlank() || matchesModel(draft.model)) }
    val context = when (chat.agent) {
        AgentKind.CODEX -> {
            val backend = vm.codexBackendFor(id)
            val owner = backend.contextAccount.collectAsState().value
            val scope = if (ready) backend.contextScope(id, model, owner, rows) else null
            val window = rememberHarnessContext(scope, backend.contextFeed) { it.used to (it.limit ?: 0L) }
            // The shared effort flow isn't cleared when a thread has no saved effort.
            effort = threadEffort(vm, id) ?: effort
            contextLabel(window.live?.used, window.live?.limit, window.restored?.fraction)
        }
        AgentKind.OPENCODE -> {
            val backend = vm.openCodeBackendFor(id)
            val owners = backend.contextAccounts.collectAsState().value
            val scope = if (ready) backend.contextScope(id, model, owners, rows) else null
            val window = rememberHarnessContext(scope, backend.contextFeed) { it.used to it.limit }
            if (ready && backend.currentConversation.collectAsState().value?.id == id &&
                !backend.isLoadingConversation.collectAsState().value &&
                matchesModel(backend.selectedModelId.collectAsState().value)
            ) effort = backend.variant.collectAsState().value?.takeIf { it.isNotBlank() } ?: effort
            contextLabel(window.live?.used, window.live?.limit, window.restored?.fraction)
        }
        else -> {
            effort = entry?.levelKey?.takeIf { it.isNotBlank() } ?: effort
            if (ready && matchesModel(vm.selectedModelId.collectAsState().value)) {
                val window = rememberAgyContext(vm)
                val limit = entry?.contextLimit?.takeIf { it > 0 && !vm.remoteAgyBackend.isBoxChat(id) }
                contextLabel(window.live?.estimated_tokens_used?.toLong(),
                    limit?.toLong() ?: window.live?.max_context_tokens?.toLong(), window.restored?.fraction)
            } else null
        }
    }
    val display = entry?.displayName?.takeIf { it.isNotBlank() } ?: model
    val info = formatCallbackModel(display, effort ?: formatCallbackModel(model).effort)
    return WorkerInfo(info.model.ifBlank { chat.agent.label() }, info.effort, context)
}

@Composable
private fun WorkerPanel(
    agent: AgentKind, info: WorkerInfo, parent: String?, busy: Boolean,
    onStop: () -> Unit, onTakeOver: () -> Unit, modifier: Modifier
) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val talkBack = LocalTalkBackOn.current
    val panelBg = colors.onSurface.copy(alpha = 0.045f).compositeOver(colors.background)
    val stopBg = colors.error.copy(alpha = 0.16f).compositeOver(panelBg)
    val stopTint = colors.error.readableAccentOn(stopBg)
    val takeOverBg = colors.primary.copy(alpha = 0.16f).compositeOver(panelBg)
    val takeOverAccent = colors.primary.readableAccentOn(takeOverBg)

    Surface(
        modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(14.dp),
        color = panelBg,
        contentColor = colors.onSurface,
        border = BorderStroke(0.75.dp, colors.outlineVariant.copy(alpha = 0.6f))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AgentMark(agent, size = 20.dp)
                Text(
                    text = info.model,
                    modifier = Modifier.weight(1f),
                    style = type.labelLarge.copy(fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                info.effort?.let {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = colors.onSurface.copy(alpha = 0.07f),
                        modifier = Modifier.widthIn(max = 84.dp)
                    ) {
                        Text(
                            text = it,
                            style = type.labelSmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                info.context?.let {
                    Text(
                        text = it,
                        style = type.labelSmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Lock,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = buildString {
                        append(L.chat.screen.readOnlyManaged)
                        if (parent != null) append(" · ").append(L.chat.screen.readOnlyUnder(parent))
                    },
                    modifier = Modifier.weight(1f),
                    style = type.labelSmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (busy) {
                    Surface(
                        onClick = onStop,
                        shape = CircleShape,
                        color = stopBg,
                        contentColor = stopTint,
                        modifier = Modifier
                            .a11yMinTouchTarget(talkBack)
                            .size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Stop,
                                contentDescription = L.common.stop,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
                Surface(
                    onClick = onTakeOver,
                    shape = RoundedCornerShape(10.dp),
                    color = takeOverBg,
                    contentColor = takeOverAccent,
                    border = BorderStroke(0.75.dp, takeOverAccent.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .a11yMinTouchTarget(talkBack)
                        .heightIn(min = 34.dp)
                ) {
                    Box(modifier = Modifier.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                        Text(
                            text = L.chat.screen.takeOver,
                            style = type.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ReadOnlyViewerBar(
    vm: ChatViewModel,
    chat: Conversation?,
    parentTitle: String?,
    busy: Boolean,
    onStop: () -> Unit,
    onTakeOver: () -> Unit,
    modifier: Modifier = Modifier
) {
    val talkBack = LocalTalkBackOn.current
    val parent = parentTitle?.takeIf { it.isNotBlank() }
    if (chat == null || chat.readOnly) return
    if (chat.agent == AgentKind.AGY || chat.agent == AgentKind.CODEX || chat.agent == AgentKind.OPENCODE) {
        key(chat.id, chat.agent) {
            WorkerPanel(chat.agent, workerInfo(vm, chat), parent, busy, onStop, onTakeOver, modifier)
        }
        return
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 8.dp, top = 5.dp, bottom = 5.dp)
                .heightIn(min = 28.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(15.dp)
            )
            Text(
                text = buildString {
                    append(L.chat.screen.readOnlyManaged)
                    if (parent != null) append(" · ").append(L.chat.screen.readOnlyUnder(parent))
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (busy) {
                // the same compact stop shape as the composer's, only while the chat is working
                Surface(
                    onClick = onStop,
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier
                        .a11yMinTouchTarget(talkBack)
                        .size(28.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Stop,
                            contentDescription = L.common.stop,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }
            Surface(
                onClick = onTakeOver,
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier
                    .a11yMinTouchTarget(talkBack)
                    .heightIn(min = 28.dp)
            ) {
                Box(modifier = Modifier.padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
                    Text(
                        text = L.chat.screen.takeOver,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
