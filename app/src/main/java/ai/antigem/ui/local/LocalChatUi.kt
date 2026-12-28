package ai.antigem.ui.local

import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.DataUsage
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.agent.local.LocalAgentPreferences
import ai.antigem.data.agent.local.LocalChatBackend
import ai.antigem.data.agent.local.LocalChatSettings
import ai.antigem.data.localllm.LocalLlmEngine
import ai.antigem.data.localllm.LocalLlmModel
import ai.antigem.domain.model.AgentKind
import ai.antigem.ui.claude.ClaudeCard
import ai.antigem.ui.claude.ClaudePickerSheet
import ai.antigem.ui.claude.ControlChip
import ai.antigem.ui.claude.PickerOption
import ai.antigem.ui.components.LocalAccent
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import ai.antigem.ui.settings.SettingsSection
import ai.antigem.ui.settings.search.searchableSetting

/** 8192 → "8K", 32000 → "32K", 2140 → "2.1K", 512 → "512". */
private fun short(tokens: Int): String = when {
    tokens >= 1000 && tokens % 1024 == 0 -> "${tokens / 1024}K"
    tokens >= 10_000 -> "${tokens / 1000}K"
    tokens >= 1000 -> "%.1fK".format(tokens / 1000.0)
    else -> tokens.toString()
}

private val CONTEXT_SIZES = listOf(2048, 4096, 8192, 16384, 32000)
private val REPLY_SIZES = listOf(512, 1024, 2048, 4096, 0)

/** The color of a fill level: calm, then a warning near the compaction point, then full. */
@Composable
private fun levelColor(fraction: Float, compactAt: Float): Color {
    val windowColors = LocalWindowColors.current
    return when {
        fraction >= 0.95f -> MaterialTheme.colorScheme.error
        fraction >= compactAt - 0.1f -> windowColors.warning
        else -> LocalAccent
    }
}

/**
 * The Local chat's controls above the input: how full the model's context is (tap for details and Compact), Compact,
 * Thinking (models that can), and the chat settings (system prompt, sampling, context size, auto-compact).
 */
@Composable
fun LocalControlsStrip(backend: LocalChatBackend) {
    val used by backend.contextUsed.collectAsState()
    val status by backend.status.collectAsState()
    val selected by backend.selectedModelId.collectAsState()
    val settings by backend.prefs.settings.collectAsState()
    val notice by backend.notice.collectAsState()
    val streaming by backend.isStreaming.collectAsState()
    val messages by backend.messages.collectAsState()
    val engine by LocalLlmEngine.state.collectAsState()
    val model = status?.models?.firstOrNull { it.id == selected && it.installed }
    val ctx = model?.context ?: 0
    var contextSheet by remember { mutableStateOf(false) }
    var settingsSheet by remember { mutableStateOf(false) }
    var confirmCompact by remember { mutableStateOf(false) }

    // 4dp like the Claude and Antigravity rows: the input area keeps its height when switching agents
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
        // loading the model into memory is slow the first time: say so (the chat's own spinner covers the rest)
        val line = notice
            ?: engine.loading?.let { L.local.chatUi.loadingValueIntoValue2MemoryThe(it, (status?.backend ?: "gpu").uppercase()) }

        line?.let {
            Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(11.dp), strokeWidth = 1.5.dp, color = LocalAccent)
                Spacer(Modifier.width(6.dp))
                Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (ctx > 0) {
                val f = (used.toFloat() / ctx).coerceIn(0f, 1f)
                ControlChip(
                    text = "${short(used)} / ${short(ctx)} · ${(f * 100).toInt()}%",
                    icon = Icons.Outlined.DataUsage,
                    color = levelColor(f, settings.compactAtPercent / 100f),
                    highlighted = f >= settings.compactAtPercent / 100f - 0.1f,
                    onClick = { contextSheet = true }
                )
            }
            if (messages.size > 1) {
                ControlChip(
                    text = L.local.chatUi.compact,
                    icon = Icons.Outlined.Compress,
                    onClick = if (streaming) null else ({ confirmCompact = true })
                )
            }
            if (model?.thinking == true) {
                ControlChip(
                    text = if (settings.thinking) L.local.chatUi.thinking else L.local.chatUi.noThinking,
                    icon = Icons.Outlined.Lightbulb,
                    color = if (settings.thinking) LocalAccent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    highlighted = settings.thinking,
                    onClick = { backend.prefs.update { it.copy(thinking = !it.thinking) } }
                )
            }
            ControlChip(text = L.local.chatUi.settings, icon = Icons.Outlined.Tune, onClick = { settingsSheet = true })
            ai.antigem.ui.chat.PromptsChip()
        }
    }

    if (contextSheet) {
        ClaudePickerSheet(L.local.chatUi.context, L.local.chatUi.howMuchOfTheModelsMemory, { contextSheet = false }, agent = AgentKind.LOCAL) {
            val f = if (ctx > 0) (used.toFloat() / ctx).coerceIn(0f, 1f) else 0f
            Text(
                L.local.chatUi.thisChatHoldsAboutValueOf("%,d".format(used), "%,d".format(ctx), (f * 100).toInt()),
                fontSize = 13.sp
            )
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth().height(6.dp), color = levelColor(f, settings.compactAtPercent / 100f))
            Spacer(Modifier.height(8.dp))
            Note(
                if (settings.autoCompact) L.local.chatUi.whenItReachesCompactatpercentOlder(settings.compactAtPercent)
                else L.local.chatUi.autoCompactIsOffWhenThe
            )
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = { contextSheet = false; confirmCompact = true },
                enabled = !streaming && messages.size > 1,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = LocalAccent)
            ) {
                androidx.compose.material3.Icon(Icons.Outlined.Compress, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text(L.local.chatUi.compactNow)
            }
            if (model != null) {
                Spacer(Modifier.height(14.dp))
                ContextSizePicker(model) { backend.setContextSize(it) }
            }
        }
    }
    if (settingsSheet) {
        ClaudePickerSheet(L.local.chatUi.chatSettings, L.local.chatUi.howTheOnDeviceModelAnswers, { settingsSheet = false }, agent = AgentKind.LOCAL) {
            LocalChatSettingsPanel(backend.prefs, model, onContextSize = { backend.setContextSize(it) })
        }
    }
    if (confirmCompact) {
        AlertDialog(
            onDismissRequest = { confirmCompact = false },
            icon = { androidx.compose.material3.Icon(Icons.Outlined.Compress, null, tint = LocalAccent) },
            title = { Text(L.local.chatUi.compactThisChat) },
            text = {
                Text(
                    L.local.chatUi.theModelWritesAShortSummary,
                    fontSize = 13.5.sp, lineHeight = 19.sp
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmCompact = false; backend.compact() }) { Text(L.local.chatUi.compact, color = LocalAccent) }
            },
            dismissButton = { TextButton(onClick = { confirmCompact = false }) { Text(L.local.chatUi.cancel) } }
        )
    }
}

@Composable
private fun Note(text: String) {
    Text(text, fontSize = 11.5.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
}

@Composable
private fun SectionTitle(title: String, detail: String) {
    Text(title, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
    Note(detail)
    Spacer(Modifier.height(4.dp))
}

@Composable
private fun ChoiceChips(options: List<Pair<Int, String>>, selected: Int, onSelect: (Int) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { (value, label) ->
            FilterChip(
                selected = value == selected,
                onClick = { if (value != selected) onSelect(value) },
                label = { Text(label, fontSize = 12.sp) },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = LocalAccent.copy(alpha = 0.2f))
            )
        }
    }
}

@Composable
private fun ContextSizePicker(model: LocalLlmModel, onSelect: (Int) -> Unit) {
    SectionTitle(
        L.local.chatUi.contextWindow,
        L.local.chatUi.howMuchOfTheChatThe(model.name, short(model.max_context))
    )
    val options = (CONTEXT_SIZES.filter { it <= model.max_context } + listOfNotNull(model.max_context.takeIf { it in 1..32000 } )).distinct().sorted()
    ChoiceChips(options.map { it to short(it) }, model.context, onSelect)
}

/**
 * A sampling setting with a slider; "Default" leaves it to the model (its value from Google's model list is shown).
 */
@Composable
private fun SamplingRow(
    title: String,
    detail: String,
    value: Float?,
    modelDefault: Float?,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    format: (Float) -> String,
    onChange: (Float?) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, modifier = Modifier.weight(1f))
        Text(
            if (value == null) L.local.chatUi.defaultValue((modelDefault?.let { " (${format(it)})" } ?: "")) else format(value),
            fontSize = 12.5.sp, color = if (value == null) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f) else LocalAccent
        )
        if (value != null) TextButton(onClick = { onChange(null) }) { Text(L.local.chatUi.reset, fontSize = 12.sp) }
    }
    Note(detail)
    Slider(
        value = (value ?: modelDefault ?: range.start).coerceIn(range),
        onValueChange = { onChange(it) },
        valueRange = range,
        steps = steps,
        colors = SliderDefaults.colors(thumbColor = LocalAccent, activeTrackColor = LocalAccent)
    )
}

@Composable
private fun SwitchRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
            Note(detail)
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onChange, colors = SwitchDefaults.colors(checkedTrackColor = LocalAccent))
    }
}

/**
 * Every setting of the Local chat, explained. [model]: the open chat's model (its defaults and context size; null in
 * Settings, where the context size is set per model in the model list instead).
 */
@Composable
fun LocalChatSettingsPanel(prefs: LocalAgentPreferences, model: LocalLlmModel?, onContextSize: ((Int) -> Unit)? = null) {
    val s by prefs.settings.collectAsState()
    var draft by remember { mutableStateOf(s.systemPrompt) }
    LaunchedEffect(s.systemPrompt) { draft = s.systemPrompt }
    var advanced by remember { mutableStateOf(false) }
    fun set(change: (LocalChatSettings) -> LocalChatSettings) = prefs.update(change)
    val divider = @Composable { HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)) }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // ---- what the model is told
        SectionTitle(L.local.chatUi.systemPrompt, L.local.chatUi.whatTheModelReadsBeforeEvery)
        OutlinedTextField(
            value = draft, onValueChange = { draft = it },
            modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 8, textStyle = MaterialTheme.typography.bodySmall
        )
        Row {
            TextButton(enabled = draft.trim() != s.systemPrompt, onClick = { set { it.copy(systemPrompt = draft.trim()) } }) { Text(L.local.chatUi.save) }
            TextButton(enabled = s.systemPrompt != LocalChatSettings.DEFAULT_SYSTEM_PROMPT, onClick = {
                set { it.copy(systemPrompt = LocalChatSettings.DEFAULT_SYSTEM_PROMPT) }
            }) { Text(L.local.chatUi.resetToDefault) }
        }
        divider()

        // ---- how much it holds and writes
        if (model != null && onContextSize != null) {
            ContextSizePicker(model, onContextSize)
            Spacer(Modifier.height(4.dp))
        }
        SectionTitle(L.local.chatUi.replyLength, L.local.chatUi.theLongestAnswerTheModelWrites)
        ChoiceChips(REPLY_SIZES.map { it to if (it == 0) L.local.chatUi.noLimit else short(it) }, s.maxOutput) { v -> set { it.copy(maxOutput = v) } }
        divider()

        // ---- thinking and compaction
        if (model == null || model.thinking) {
            SwitchRow(
                L.local.chatUi.thinking,
                L.local.chatUi.theModelReasonsStepByStep,
                s.thinking
            ) { v -> set { it.copy(thinking = v) } }
        }
        SwitchRow(
            L.local.chatUi.autoCompact,
            L.local.chatUi.whenTheChatFillsCompactatpercentOf(s.compactAtPercent),
            s.autoCompact
        ) { v -> set { it.copy(autoCompact = v) } }
        if (s.autoCompact) {
            Slider(
                value = s.compactAtPercent.toFloat(),
                onValueChange = { v -> set { it.copy(compactAtPercent = v.toInt()) } },
                valueRange = 50f..95f, steps = 8,
                colors = SliderDefaults.colors(thumbColor = LocalAccent, activeTrackColor = LocalAccent)
            )
        }
        divider()

        // ---- sampling: most people never change it, so it stays folded
        val custom = s.temperature != null || s.topK != null || s.topP != null
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { advanced = !advanced }.padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(L.local.chatUi.advancedWordChoice, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                Note(if (custom) L.local.chatUi.customTemperatureTopKOrTop else L.local.chatUi.temperatureTopKAndTopP)
            }
            androidx.compose.material3.Icon(
                if (advanced) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null,
                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
            )
        }
        if (advanced) {
            SamplingRow(
                L.local.chatUi.temperature,
                L.local.chatUi.howRandomTheWordsAreLow,
                s.temperature?.toFloat(), model?.temperature?.toFloat()?.takeIf { it > 0f }, 0f..2f, 39, { "%.2f".format(it) }
            ) { v -> set { it.copy(temperature = v?.toDouble()) } }
            SamplingRow(
                "Top-K",
                L.local.chatUi.eachNextWordIsPickedFrom,
                s.topK?.toFloat(), model?.top_k?.toFloat()?.takeIf { it > 0f }, 1f..100f, 98, { it.toInt().toString() }
            ) { v -> set { it.copy(topK = v?.toInt()) } }
            SamplingRow(
                "Top-P",
                L.local.chatUi.eachNextWordIsPickedFrom2,
                s.topP?.toFloat(), model?.top_p?.toFloat()?.takeIf { it > 0f }, 0.05f..1f, 18, { "%.2f".format(it) }
            ) { v -> set { it.copy(topP = v?.toDouble()) } }
            Note(L.local.chatUi.aChangeHereStartsTheModels)
            if (custom) {
                TextButton(onClick = { set { it.copy(temperature = null, topK = null, topP = null) } }) { Text(L.local.chatUi.resetAllToTheModelsDefaults) }
            }
        }
    }
}

/** What a model reads, in a few words ("Text, images"); audio is not used by the app yet. */
fun localModelInputs(m: LocalLlmModel): String =
    if (m.images) L.local.chatUi.readsTextAndImagesValue((if (m.audio) L.local.chatUi.audioNotInTheAppYet else "")) else L.local.chatUi.textOnly

/** The model picker of a Local chat: the downloaded models, what each reads, the one in memory (unload), more models. */
@Composable
fun LocalModelSheet(backend: LocalChatBackend, onOpenSettings: () -> Unit, onDismiss: () -> Unit) {
    val models by backend.availableModels.collectAsState()
    val selected by backend.selectedModelId.collectAsState()
    val status by backend.status.collectAsState()
    val engine by LocalLlmEngine.state.collectAsState()
    LaunchedEffect(Unit) { backend.refreshModels() }
    ClaudePickerSheet(L.local.chatUi.model, L.local.chatUi.modelsDownloadedToThisPhoneEach, onDismiss, agent = AgentKind.LOCAL) {
        if (models.isEmpty()) {
            Note(L.local.chatUi.noModelDownloadedYet)
        }
        models.forEach { m ->
            val info = status?.models?.firstOrNull { it.id == m.id }
            PickerOption(
                title = m.displayName,
                description = listOfNotNull(
                    info?.let { localModelInputs(it) },
                    info?.let { L.local.chatUi.contextShort(short(it.context)) },
                    when (m.displayName) {
                        engine.loading -> L.local.chatUi.loading
                        engine.loadedModel -> L.local.chatUi.inMemory
                        else -> null
                    }
                ).joinToString(" · "),
                color = LocalAccent,
                selected = m.id == selected,
                icon = Icons.Outlined.Memory,
                onClick = { backend.selectModel(m.id); onDismiss() }
            )
        }
        // the model in memory takes a lot of RAM: it can be freed here (it loads again with the next message)
        val busy = engine.loading ?: engine.loadedModel
        if (busy != null) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (engine.loading != null) L.local.chatUi.loadingBusyIntoMemory(busy)
                    else L.local.chatUi.busyIsInMemoryBackendIt(busy, engine.backend?.uppercase()),
                    fontSize = 11.5.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { LocalLlmEngine.unload() }) { Text(if (engine.loading != null) L.local.chatUi.stop else L.local.chatUi.unload) }
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = { onDismiss(); onOpenSettings() }, shape = RoundedCornerShape(12.dp)) {
            androidx.compose.material3.Icon(Icons.Outlined.Download, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text(L.local.chatUi.downloadModels)
        }
    }
}

/** Settings → On-device: the chat settings, then the runtime and the models. */
@Composable
fun LocalAgentSettingsScreen() {
    val context = LocalContext.current
    val prefs = remember { LocalAgentPreferences.get(context) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        ClaudeCard(Modifier.searchableSetting(
            SettingsSection.LOCAL, L.local.chatUi.chatSettings, keywords = "system prompt reply length temperature compact"
        )) {
            Text(L.local.chatUi.chatSettings, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Spacer(Modifier.height(8.dp))
            LocalChatSettingsPanel(prefs, model = null)
        }
        LocalModelsPage(onModelsChanged = { ai.antigem.ui.chat.ChatViewModelHolder.peek()?.localBackend?.refreshModels() })
        Spacer(Modifier.height(24.dp))
    }
}

// ChatScreen's content lambdas already hold as many values as the JVM allows (255): one more captured local there
// breaks the app at runtime (a NullPointerException in a generated lambda). So ChatScreen reaches the Local agent
// through these, which read the app's one ChatViewModel and capture nothing.

/** The chat on screen is an on-device chat. */
@Composable
fun isLocalChatOnScreen(): Boolean =
    ai.antigem.ui.chat.ChatViewModelHolder.peek()?.activeAgent?.collectAsState()?.value == AgentKind.LOCAL

/** Where the Local agent stands (downloads, server), for the chat screen. */
@Composable
fun localStateOnScreen(): ai.antigem.data.agent.local.LocalState =
    ai.antigem.ui.chat.ChatViewModelHolder.peek()?.localBackend?.state?.collectAsState()?.value
        ?: ai.antigem.data.agent.local.LocalState.CHECKING

/** Opens Settings → On-device. */
fun openLocalSettings() {
    ai.antigem.ui.chat.ChatViewModelHolder.peek()?.requestSettingsSection(ai.antigem.ui.settings.SettingsSection.LOCAL.name)
}

/** The Local chat's controls strip, for the chat screen. */
@Composable
fun LocalControlsStripOnScreen() {
    ai.antigem.ui.chat.ChatViewModelHolder.peek()?.localBackend?.let { LocalControlsStrip(it) }
}
