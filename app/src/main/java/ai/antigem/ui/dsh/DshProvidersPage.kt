package ai.antigem.ui.dsh

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import ai.antigem.ui.drawer.FocusSheet as ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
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
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.ui.drawer.FocusDialog as Dialog
import androidx.compose.ui.window.DialogProperties
import ai.antigem.data.agent.dsh.DshBuiltinProvider
import ai.antigem.data.agent.dsh.DshConfig
import ai.antigem.data.agent.dsh.DshCustomModel
import ai.antigem.data.agent.dsh.DshCustomProvider
import ai.antigem.data.agent.dsh.DshFetchedModel
import ai.antigem.data.agent.dsh.DshModel
import ai.antigem.data.agent.dsh.DshProviderTestResult
import ai.antigem.data.agent.dsh.DshSettings
import ai.antigem.i18n.L
import ai.antigem.ui.settings.SettingsSection
import ai.antigem.ui.settings.search.searchableSetting
import ai.antigem.theme.LocalWindowColors
import ai.antigem.ui.claude.ClaudeCard
import ai.antigem.ui.components.AppToastHelper
import ai.antigem.ui.components.ChatToastType
import ai.antigem.ui.components.DshAccent
import ai.antigem.ui.components.mergedIntoRow
import ai.antigem.ui.components.toggleRowSemantics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.a11yMinTouchTarget

private fun providersToast(msg: String, ok: Boolean = true) =
    AppToastHelper.showToast(msg, if (ok) ChatToastType.SUCCESS else ChatToastType.ERROR)

// i18n: off
/** The bridge's rules (pkg/dsh/config.go): custom provider ids, and header names pi-ai can send. */
private val PROV_CUSTOM_ID = Regex("^[a-z][a-z0-9-]{0,31}\$")
private val PROV_HEADER_NAME = Regex("^[!#\$%&'*+.^_`|~0-9A-Za-z-]+\$")

/** cache_retention values; blank = the API's default. */
private val PROV_CACHE_VALUES = listOf("", "none", "short", "long")

/** "128k" / "1.5m" / "200000" → tokens; blank → 0; null when it is not a number. */
private fun parseTokenCount(text: String): Int? {
    val t = text.trim().lowercase().replace(",", "").replace("_", "")
    if (t.isEmpty()) return 0
    val mult = when {
        t.endsWith("m") -> 1_000_000.0
        t.endsWith("k") -> 1000.0
        else -> 1.0
    }
    val n = t.trimEnd('k', 'm').toDoubleOrNull() ?: return null
    val v = n * mult
    if (v < 0 || v > Int.MAX_VALUE) return null
    return v.toInt()
}

/** 131072 → "131K", 1048576 → "1M". */
private fun tokenShort(n: Long): String = when {
    n >= 1_000_000 -> {
        val tenths = Math.round(n / 100_000.0)
        if (tenths % 10 == 0L) "${tenths / 10}M" else "${tenths / 10}.${tenths % 10}M"
    }
    n >= 1000 -> "${(n + 500) / 1000}K"
    else -> n.toString()
}

private fun Long.toIntTokens(): Int = coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()

/** A number field's text: blank for 0. */
private fun countText(n: Int) = if (n > 0) n.toString() else ""

private fun headersToText(h: Map<String, String>) = h.entries.joinToString("\n") { "${it.key}: ${it.value}" }

private fun compatOn(compat: Map<String, JsonElement>, key: String): Boolean = (compat[key] as? JsonPrimitive)?.booleanOrNull == true
// i18n: on

/** "Name: value" lines → headers, or what is wrong with the first line that is not one. */
private fun parseHeaderLines(text: String): Pair<Map<String, String>, String?> {
    val out = linkedMapOf<String, String>()
    for (raw in text.lines()) {
        val line = raw.trim()
        if (line.isEmpty()) continue
        val i = line.indexOf(':')
        val name = if (i > 0) line.substring(0, i).trim() else ""
        if (!PROV_HEADER_NAME.matches(name)) return emptyMap<String, String>() to L.dsh.providers.headerLinesLookLikeNameValue(line)
        out[name] = line.substring(i + 1).trim()
    }
    return out to null
}

private fun apiLabel(api: String): String = when (api.ifBlank { DshCustomProvider.API_CHAT }) {
    DshCustomProvider.API_RESPONSES -> L.dsh.providers.openaiResponses
    DshCustomProvider.API_ANTHROPIC -> L.dsh.providers.anthropicMessages
    DshCustomProvider.API_GEMINI -> L.dsh.providers.gemini
    else -> L.dsh.providers.openaiChatCompletions
}

private fun baseUrlExample(api: String): String = when (api) {
    DshCustomProvider.API_ANTHROPIC -> "https://api.anthropic.com"
    DshCustomProvider.API_GEMINI -> "https://generativelanguage.googleapis.com/v1beta"
    else -> "https://api.example.com/v1"
}

private fun baseUrlHint(api: String): String = when (api) {
    DshCustomProvider.API_RESPONSES -> L.dsh.providers.requestsGoToTheBaseUrl
    DshCustomProvider.API_ANTHROPIC -> L.dsh.providers.withOrWithoutV1RequestsGo
    DshCustomProvider.API_GEMINI -> L.dsh.providers.itEndsInV1betaLikeGoogles
    else -> L.dsh.providers.requestsGoToTheBaseUrl2
}

private fun cacheLabel(value: String): String = when (value) {
    "none" -> L.common.off
    "short" -> L.dsh.providers.short
    "long" -> L.dsh.providers.long
    else -> L.dsh.providers.apiDefault
}

/** What each compat switch does (pi-ai's switches for endpoints that differ from the API they copy). */
private fun compatHint(key: String): String = when (key) {
    "supportsStore" -> L.dsh.providers.sendsTheStoreField
    "supportsDeveloperRole" -> L.dsh.providers.sendsTheSystemPromptWithThe
    "supportsReasoningEffort" -> L.dsh.providers.sendsTheReasoningEffortTheChat
    "supportsUsageInStreaming" -> L.dsh.providers.asksForTokenUsageAtThe
    "supportsFinishReason" -> L.dsh.providers.theStreamSaysWhyAReply
    "requiresToolResultName" -> L.dsh.providers.toolResultsCarryTheToolsName
    "requiresAssistantAfterToolResult" -> L.dsh.providers.anAssistantMessageHasToFollow
    "requiresThinkingAsText" -> L.dsh.providers.earlierThinkingGoesBackAsPlain
    "requiresReasoningContentOnAssistantMessages" -> L.dsh.providers.earlierReasoningGoesBackOnAssistant
    "supportsThinkingTokenBudget" -> L.dsh.providers.takesAThinkingTokenBudget
    "supportsStrictMode", "supportsStrictTools" -> L.dsh.providers.takesStrictToolSchemas
    "supportsLongCacheRetention" -> L.dsh.providers.takesLongPromptCaching
    "supportsMaxOutputTokens" -> L.dsh.providers.sendsTheMaxOutputTokens
    "supportsEagerToolInputStreaming" -> L.dsh.providers.streamsToolInputWhileItIs
    "supportsCacheControlOnTools" -> L.dsh.providers.takesCacheMarksOnToolDefinitions
    "supportsTemperature" -> L.dsh.providers.takesATemperature
    "allowEmptySignature" -> L.dsh.providers.acceptsThinkingWithoutASignature
    else -> ""
}

private fun providerDisplayName(cfg: DshConfig, id: String, models: List<DshModel>): String =
    cfg.providers.firstOrNull { it.id == id }?.name
        ?: cfg.custom_providers.firstOrNull { it.id == id }?.let { it.name.ifBlank { it.id } }
        ?: models.firstOrNull { it.provider == id }?.providerName?.takeIf { it.isNotBlank() }
        ?: id

private fun liveModelDetails(m: DshModel): String {
    val parts = mutableListOf<String>()
    if (m.name.isNotBlank() && m.name != m.id) parts += m.id
    if (m.contextWindow > 0) {
        val ctx = tokenShort(m.contextWindow)
        parts += L.dsh.providers.contextCtx(ctx)
    }
    if (m.maxTokens > 0) {
        val out = tokenShort(m.maxTokens)
        parts += L.dsh.providers.outputOut(out)
    }
    if ("image" in m.input) parts += L.dsh.providers.images
    if (m.efforts.isNotEmpty()) parts += m.efforts.joinToString(", ")
    return parts.joinToString(" · ")
}

private fun customModelDetails(m: DshCustomModel): String {
    val parts = mutableListOf<String>()
    if (m.name.isNotBlank()) parts += m.id
    if (m.context > 0) {
        val ctx = tokenShort(m.context.toLong())
        parts += L.dsh.providers.contextCtx(ctx)
    } else {
        parts += L.dsh.providers.contextDefault
    }
    if (m.max_tokens > 0) {
        val out = tokenShort(m.max_tokens.toLong())
        parts += L.dsh.providers.outputOut(out)
    }
    if (m.images) parts += L.dsh.providers.images
    if (m.efforts.isNotEmpty()) parts += m.efforts.joinToString(", ")
    return parts.joinToString(" · ")
}

private fun fetchedDetails(m: DshFetchedModel, added: Boolean): String {
    val parts = mutableListOf<String>()
    if (m.name.isNotBlank()) parts += m.id
    if (m.context > 0) {
        val ctx = tokenShort(m.context)
        parts += L.dsh.providers.contextCtx(ctx)
    }
    if (m.max_tokens > 0) {
        val out = tokenShort(m.max_tokens)
        parts += L.dsh.providers.outputOut(out)
    }
    if (m.images) parts += L.dsh.providers.images
    if (m.efforts.isNotEmpty()) parts += m.efforts.joinToString(", ")
    if (added) parts += L.common.added
    return parts.joinToString(" · ")
}

private fun DshFetchedModel.toCustomModel() = DshCustomModel(
    id = id, name = name, context = context.toIntTokens(), max_tokens = max_tokens.toIntTokens(), images = images,
    efforts = efforts.filter { it in DshSettings.THINKING_LEVELS }
)

/** A saved model with what it lacks filled in from the endpoint's list. */
private fun mergeFetched(m: DshCustomModel, f: DshFetchedModel) = m.copy(
    name = m.name.ifBlank { f.name },
    context = m.context.takeIf { it > 0 } ?: f.context.toIntTokens(),
    max_tokens = m.max_tokens.takeIf { it > 0 } ?: f.max_tokens.toIntTokens(),
    images = m.images || f.images,
    efforts = m.efforts.ifEmpty { f.efforts.filter { it in DshSettings.THINKING_LEVELS } }
)

/**
 * Settings → DeepSeek Harness → Providers: dsh's default model, the built-in providers' keys and the custom providers
 * (any endpoint speaking OpenAI chat completions / Responses, Anthropic Messages or Gemini). Everything is kept by the
 * bridge (`/api/dsh/config`); a change while dsh runs applies when it restarts (by itself, once no reply runs).
 */
@Composable
fun DshProvidersPage(backend: ai.antigem.data.agent.dsh.DshChatBackend) {
    val windowColors = LocalWindowColors.current
    val settings = backend.settings
    val scope = rememberCoroutineScope()
    val config by settings.config.collectAsState()
    val loadError by settings.error.collectAsState()
    val restartPending by settings.restartPending.collectAsState()
    val models by backend.models.collectAsState()
    var editing by remember { mutableStateOf<DshCustomProvider?>(null) }
    var keyFor by remember { mutableStateOf<DshBuiltinProvider?>(null) }
    var toDelete by remember { mutableStateOf<DshCustomProvider?>(null) }
    var picking by remember { mutableStateOf(false) }
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)

    LaunchedEffect(Unit) {
        settings.refresh()
        if (backend.models.value.isEmpty()) backend.refreshModels()
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(L.dsh.providers.providersAndKeys, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(
                    L.dsh.providers.whereDeepseekHarnessGetsItsModels,
                    fontSize = 11.5.sp, lineHeight = 15.sp, color = muted
                )
            }
            if (config == null && loadError == null) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = DshAccent)
            } else {
                IconButton(onClick = {
                    settings.refresh()
                    scope.launch { backend.refreshModels() }
                }) { Icon(Icons.Outlined.Refresh, L.common.refresh) }
            }
        }
        if (restartPending) ProvNote(L.dsh.providers.savedDeepseekHarnessRestartsWithIt, DshAccent)
        loadError?.let { ProvNote(it, windowColors.danger) }
        val cfg = config
        if (cfg != null) {
            ProvDefaultModelCard(cfg, models, settings, onChange = { picking = true })
            ProvBuiltinCard(cfg, onOpen = { keyFor = it })
            ProvCustomCard(cfg, onAdd = { editing = DshCustomProvider() }, onEdit = { editing = it }, onDelete = { toDelete = it })
        }
    }

    val loaded = config ?: return
    keyFor?.let { p -> ProvKeyDialog(p, loaded, settings, onDismiss = { keyFor = null }) }
    if (picking) {
        ProvDefaultModelSheet(
            loaded, models,
            onRefresh = { scope.launch { backend.refreshModels() } },
            onDismiss = { picking = false }
        ) { provider, model, efforts ->
            picking = false
            // keep the effort when the new model has it, else the model's default
            val keep = loaded.reasoning_effort.takeIf { it.isNotBlank() && it in efforts }.orEmpty()
            settings.setDefaultModel(provider, model, keep) { err ->
                if (err == null) providersToast(L.dsh.providers.defaultModelModel(model)) else providersToast(err, ok = false)
            }
        }
    }
    editing?.let { p -> ProvEditor(p, loaded, backend, onDismiss = { editing = null }) }
    toDelete?.let { p -> ProvDeleteDialog(p, loaded, settings, onDismiss = { toDelete = null }) }
}

@Composable
private fun ProvNote(text: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(12.dp), color = color.copy(alpha = 0.1f), border = BorderStroke(1.dp, color.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(text, fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp))
    }
}

@Composable
private fun ProvTag(text: String, color: Color = MaterialTheme.colorScheme.onSurface) {
    Text(
        text, fontSize = 10.5.sp, color = color.copy(alpha = 0.8f),
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(color.copy(alpha = 0.08f)).padding(horizontal = 7.dp, vertical = 3.dp)
    )
}

@Composable
private fun ProvSection(title: String, subtitle: String, content: @Composable () -> Unit) {
    ClaudeCard {
        Text(title, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        Text(subtitle, fontSize = 11.5.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
        Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

// ---------------------------------------------------------------- default model

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProvDefaultModelCard(cfg: DshConfig, models: List<DshModel>, settings: DshSettings, onChange: () -> Unit) {
    val windowColors = LocalWindowColors.current
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
    val chipColors = FilterChipDefaults.filterChipColors(selectedContainerColor = DshAccent.copy(alpha = 0.2f))
    val live = models.firstOrNull { it.provider == cfg.provider && it.id == cfg.model }
    val custom = cfg.custom_providers.firstOrNull { it.id == cfg.provider }?.models?.firstOrNull { it.id == cfg.model }
    val providerName = providerDisplayName(cfg, cfg.provider, models)
    val modelName = live?.name?.takeIf { it.isNotBlank() } ?: custom?.name?.takeIf { it.isNotBlank() } ?: cfg.model
    val efforts = live?.efforts?.takeIf { it.isNotEmpty() } ?: custom?.efforts.orEmpty()
    val effortChoices = if (cfg.reasoning_effort.isNotBlank() && cfg.reasoning_effort !in efforts) efforts + cfg.reasoning_effort else efforts
    val defaultEffort = live?.defaultEffort.orEmpty()
    var effortSaving by remember { mutableStateOf(false) }
    var titles by remember(cfg.model_titles) { mutableStateOf(cfg.model_titles) }
    val savedMax = cfg.max_tokens
    var maxText by remember(savedMax) { mutableStateOf(countText(savedMax)) }
    var maxSaving by remember { mutableStateOf(false) }
    val maxValue = if (maxText.isBlank()) 0 else maxText.toIntOrNull()

    fun setEffort(e: String) {
        if (effortSaving || e == cfg.reasoning_effort) return
        effortSaving = true
        settings.setDefaultModel(cfg.provider, cfg.model, e) { err ->
            effortSaving = false
            if (err != null) providersToast(err, ok = false)
        }
    }

    fun setTitles(on: Boolean) {
        titles = on
        settings.setModelTitles(on) { err ->
            if (err != null) {
                titles = !on
                providersToast(err, ok = false)
            }
        }
    }

    ClaudeCard(Modifier.searchableSetting(
        SettingsSection.DSH_PAGE, L.dsh.providers.defaultModel, hint = L.dsh.providers.usedWhenDeepseekHarnessStartsAnd,
        keywords = "model picker new chats", page = "PROVIDERS"
    )) {
        Text(L.dsh.providers.defaultModel, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        Text(
            L.dsh.providers.usedWhenDeepseekHarnessStartsAnd,
            fontSize = 11.5.sp, lineHeight = 15.sp, color = muted
        )
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onChange).padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(modelName.ifBlank { providerName }, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val modelId = cfg.model
                Text(
                    if (modelName != modelId && modelId.isNotBlank()) "$providerName · $modelId" else providerName,
                    fontSize = 11.sp, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            TextButton(onClick = onChange) { Text(L.dsh.providers.change, color = DshAccent) }
        }
        if (cfg.providers.any { it.id == cfg.provider } && !cfg.hasKey(cfg.provider)) {
            Text(L.dsh.providers.noKeySavedForProvidernameAdd(providerName), fontSize = 11.5.sp, color = windowColors.warning)
        }

        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                L.dsh.providers.reasoningEffort, fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp,
                modifier = Modifier.searchableSetting(SettingsSection.DSH_PAGE, L.dsh.providers.reasoningEffort, keywords = "thinking level", page = "PROVIDERS")
            )
            if (effortSaving) {
                Spacer(Modifier.width(8.dp))
                CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp, color = DshAccent)
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = cfg.reasoning_effort.isBlank(), onClick = { setEffort("") }, colors = chipColors,
                label = { Text(if (defaultEffort.isNotBlank()) L.dsh.providers.defaultDefaulteffort(defaultEffort) else L.common.default) }
            )
            effortChoices.forEach { e ->
                FilterChip(selected = cfg.reasoning_effort == e, onClick = { setEffort(e) }, colors = chipColors, label = { Text(e) })
            }
        }
        if (efforts.isEmpty()) {
            Text(
                if (models.isEmpty()) L.dsh.providers.theModelsEffortLevelsShowWhile else L.dsh.providers.thisModelHasNoEffortLevels,
                fontSize = 11.sp, color = muted
            )
        }

        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                maxText, { maxText = it.filter(Char::isDigit).take(9) }, label = { Text(L.dsh.providers.maxOutputTokens) }, singleLine = true,
                isError = maxValue == null, placeholder = { Text("32768") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.searchableSetting(
                    SettingsSection.DSH_PAGE, L.dsh.providers.maxOutputTokens, hint = L.dsh.providers.theMostOneReplyMayWrite,
                    keywords = "limit length reply", page = "PROVIDERS"
                ).weight(1f),
                supportingText = { Text(L.dsh.providers.theMostOneReplyMayWrite) }
            )
            if (maxValue != null && maxValue != savedMax) {
                Spacer(Modifier.width(6.dp))
                TextButton(enabled = !maxSaving, onClick = {
                    maxSaving = true
                    settings.setMaxTokens(maxValue) { err ->
                        maxSaving = false
                        if (err == null) {
                            // blank saves the bridge's default: show the number it keeps
                            maxText = countText(settings.config.value?.max_tokens ?: maxValue)
                            providersToast(L.dsh.providers.maxOutputTokensSaved)
                        } else {
                            providersToast(err, ok = false)
                        }
                    }
                }) { Text(if (maxSaving) L.common.saving else L.common.save, color = DshAccent) }
            }
        }

        Row(
            Modifier.searchableSetting(
                SettingsSection.DSH_PAGE, L.dsh.providers.chatTitlesByTheModel, hint = L.dsh.providers.oneSmallExtraRequestPerChat,
                keywords = "name rename automatic", page = "PROVIDERS"
            ).fillMaxWidth().padding(top = 4.dp).toggleRowSemantics(titles, { setTitles(it) }),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(L.dsh.providers.chatTitlesByTheModel, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Text(L.dsh.providers.oneSmallExtraRequestPerChat, fontSize = 11.sp, color = muted)
            }
            Switch(
                checked = titles, onCheckedChange = { setTitles(it) },
                colors = SwitchDefaults.colors(checkedTrackColor = DshAccent), modifier = Modifier.mergedIntoRow()
            )
        }
    }
}

/** Picks dsh's default model: every provider's models (from the running dsh), or a typed model id. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ProvDefaultModelSheet(
    cfg: DshConfig,
    models: List<DshModel>,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
    onPick: (provider: String, model: String, efforts: List<String>) -> Unit
) {
    val windowColors = LocalWindowColors.current
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
    val chipColors = FilterChipDefaults.filterChipColors(selectedContainerColor = DshAccent.copy(alpha = 0.2f))
    val listed = remember(models) { models.filter { it.error.isNullOrBlank() && it.id.isNotBlank() }.groupBy { it.provider } }
    val errors = remember(models) { models.filter { !it.error.isNullOrBlank() }.associate { it.provider to it.error.orEmpty() } }
    val order = cfg.providers.map { it.id } + cfg.custom_providers.map { it.id }
    // providers that can answer: listed by dsh, with a key, custom ones (a key is optional) and the current one
    val ids = (order.filter { id -> id in listed || cfg.hasKey(id) || id == cfg.provider || cfg.custom_providers.any { it.id == id } } +
        listed.keys.filter { it !in order }).distinct()
    var provider by remember { mutableStateOf(if (cfg.provider in ids) cfg.provider else ids.firstOrNull().orEmpty()) }
    var query by remember { mutableStateOf("") }
    var typed by remember { mutableStateOf("") }
    val all = listed[provider].orEmpty()
    val shown = all.filter { query.isBlank() || it.id.contains(query, true) || it.name.contains(query, true) }.distinctBy { it.id }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.background,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 16.dp).navigationBarsPadding().imePadding(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(L.dsh.providers.defaultModel, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                IconButton(onClick = onRefresh) { Icon(Icons.Outlined.Refresh, L.common.refresh) }
            }
            if (ids.isEmpty()) Text(L.dsh.providers.addAKeyToAProvider, fontSize = 12.5.sp, color = muted)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ids.forEach { id ->
                    FilterChip(
                        selected = provider == id, onClick = { provider = id; query = "" }, colors = chipColors,
                        label = { Text(providerDisplayName(cfg, id, models)) }
                    )
                }
            }
            if (all.size > 8) {
                OutlinedTextField(
                    query, { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    leadingIcon = { Icon(Icons.Outlined.Search, null, Modifier.size(18.dp)) },
                    placeholder = { Text(L.common.search) }
                )
            }
            errors[provider]?.let { e -> Text(L.dsh.providers.itsModelsCouldNotBeListed(e), fontSize = 11.5.sp, color = windowColors.warning) }
            if (all.isEmpty() && provider.isNotBlank()) {
                Text(
                    if (models.isEmpty()) L.dsh.providers.theModelListIsKnownWhile
                    else L.dsh.providers.noModelsListedForThisProvider,
                    fontSize = 12.sp, color = muted
                )
            }
            if (shown.isNotEmpty()) {
                // a lazy list of its own height: a provider can have hundreds of models (OpenRouter has over 400)
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
                    items(shown, key = { it.id }) { m ->
                        val selected = m.provider == cfg.provider && m.id == cfg.model
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                                .clickable { onPick(m.provider.ifBlank { provider }, m.id, m.efforts) }
                                .padding(horizontal = 6.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    m.name.ifBlank { m.id }, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                                )
                                Text(liveModelDetails(m), fontSize = 10.5.sp, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (selected) Icon(Icons.Outlined.CheckCircle, null, tint = DshAccent, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
            if (provider.isNotBlank()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                val providerName = providerDisplayName(cfg, provider, models)
                Text(L.dsh.providers.orTypeAModelIdOf(providerName), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                val example = cfg.providers.firstOrNull { it.id == provider }?.default_model.orEmpty()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        typed, { typed = it.trim() }, singleLine = true, modifier = Modifier.weight(1f),
                        placeholder = { Text(example.ifBlank { L.dsh.providers.modelId }) },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                    )
                    TextButton(enabled = typed.isNotBlank(), onClick = {
                        val known = cfg.custom_providers.firstOrNull { it.id == provider }?.models?.firstOrNull { it.id == typed }?.efforts
                            ?: listed[provider]?.firstOrNull { it.id == typed }?.efforts
                        onPick(provider, typed, known.orEmpty())
                    }) { Text(L.dsh.providers.use, color = DshAccent) }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- built-in providers

@Composable
private fun ProvBuiltinCard(cfg: DshConfig, onOpen: (DshBuiltinProvider) -> Unit) {
    val windowColors = LocalWindowColors.current
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
    var showAll by remember { mutableStateOf(false) }
    val all = cfg.providers
    // the bridge lists DeepSeek and OpenRouter first; the rest open on demand (those with a key stay in view)
    val short = all.filterIndexed { i, p -> i < 6 || cfg.hasKey(p.id) || p.id == cfg.provider }
    val shown = if (showAll) all else short
    ClaudeCard(Modifier.searchableSetting(
        SettingsSection.DSH_PAGE, L.dsh.providers.builtInProviders, hint = L.dsh.providers.tapOneToAddItsKey,
        keywords = "api key deepseek openrouter", page = "PROVIDERS"
    )) {
        Text(L.dsh.providers.builtInProviders, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        Text(
            L.dsh.providers.tapOneToAddItsKey,
            fontSize = 11.5.sp, lineHeight = 15.sp, color = muted
        )
        if (all.isEmpty()) Text(L.dsh.providers.theServerListedNoProvidersUpdate, fontSize = 12.sp, color = muted, modifier = Modifier.padding(top = 8.dp))
        shown.forEach { p ->
            HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
            val has = cfg.hasKey(p.id)
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { onOpen(p) }.padding(horizontal = 2.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.Key, null, tint = if (has) windowColors.success else muted, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            p.name, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (p.id == cfg.provider) {
                            Spacer(Modifier.width(6.dp))
                            ProvTag(L.common.default, DshAccent)
                        }
                    }
                    Text(p.env, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace, color = muted)
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    if (has) L.dsh.providers.keySet else L.dsh.providers.noKey, fontSize = 11.5.sp, color = if (has) windowColors.success else muted,
                    fontWeight = if (has) FontWeight.SemiBold else FontWeight.Normal
                )
            }
        }
        if (all.size > short.size) {
            TextButton(onClick = { showAll = !showAll }) {
                Text(if (showAll) L.dsh.providers.showFewer else L.dsh.providers.showAllAllcountProviders(all.size), color = DshAccent, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun ProvKeyDialog(p: DshBuiltinProvider, cfg: DshConfig, settings: DshSettings, onDismiss: () -> Unit) {
    val windowColors = LocalWindowColors.current
    val context = LocalContext.current
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
    val has = p.env in cfg.keys_set
    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val sharedWith = cfg.providers.filter { it.env == p.env && it.id != p.id }.joinToString(", ") { it.name }
    val name = p.name
    val env = p.env

    fun saveKey(value: String) {
        busy = true
        error = null
        settings.setKey(env, value) { err ->
            busy = false
            if (err == null) {
                providersToast(if (value.isBlank()) L.dsh.providers.removedTheNameKey(name) else L.dsh.providers.savedTheNameKey(name))
                onDismiss()
            } else {
                error = err
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(name, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (has) L.dsh.providers.aKeyIsSavedPasteA else L.dsh.providers.noKeySavedYet, fontSize = 13.sp)
                OutlinedTextField(
                    key, { key = it }, label = { Text(L.common.apiKey) }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth()
                )
                Text(L.dsh.providers.keptOnTheServerAsEnv(env), fontSize = 11.sp, color = muted)
                if (sharedWith.isNotEmpty()) Text(L.dsh.providers.alsoUsedBySharedwith(sharedWith), fontSize = 11.sp, color = muted)
                if (p.id == "anthropic") {
                    Text(L.dsh.providers.theRightChoiceForAnthropicsOwn, fontSize = 11.5.sp, color = DshAccent)
                }
                if (p.key_url.isNotBlank()) {
                    TextButton(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(p.key_url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            }.onFailure { providersToast(L.dsh.providers.noAppCanOpenThePage, ok = false) }
                        },
                        contentPadding = PaddingValues(horizontal = 0.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.size(16.dp), tint = DshAccent)
                        Spacer(Modifier.width(6.dp))
                        Text(L.dsh.providers.getAKey, color = DshAccent)
                    }
                }
                error?.let { Text(it, fontSize = 12.sp, color = windowColors.danger) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && key.isNotBlank(), onClick = { saveKey(key) }) {
                Text(if (busy) L.common.saving else L.common.save, color = DshAccent)
            }
        },
        dismissButton = {
            Row {
                if (has) TextButton(enabled = !busy, onClick = { saveKey("") }) { Text(L.dsh.providers.removeKey, color = windowColors.danger) }
                TextButton(onClick = onDismiss) { Text(L.common.cancel) }
            }
        }
    )
}

// ---------------------------------------------------------------- custom providers

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProvCustomCard(
    cfg: DshConfig,
    onAdd: () -> Unit,
    onEdit: (DshCustomProvider) -> Unit,
    onDelete: (DshCustomProvider) -> Unit
) {
    val windowColors = LocalWindowColors.current
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
    ClaudeCard(Modifier.searchableSetting(
        SettingsSection.DSH_PAGE, L.dsh.providers.customProviders, hint = L.dsh.providers.anyOtherEndpointAGatewaySail,
        keywords = "endpoint base url gateway", page = "PROVIDERS"
    )) {
        Text(L.dsh.providers.customProviders, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        Text(
            L.dsh.providers.anyOtherEndpointAGatewaySail,
            fontSize = 11.5.sp, lineHeight = 15.sp, color = muted
        )
        if (cfg.custom_providers.isEmpty()) Text(L.dsh.providers.noneYet, fontSize = 12.sp, color = muted, modifier = Modifier.padding(top = 8.dp))
        cfg.custom_providers.forEach { p ->
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
            val title = p.name.ifBlank { p.id }
            val count = p.models.size
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).clickable { onEdit(p) }) {
                    Text(title, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(p.base_url, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    FlowRow(
                        Modifier.padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ProvTag(apiLabel(p.api))
                        ProvTag(if (count == 1) "1 model" else "$count models")
                        if (cfg.hasKey(p.id)) ProvTag(L.dsh.providers.keySet, windowColors.success) else ProvTag(L.dsh.providers.noKey)
                        if (cfg.provider == p.id) ProvTag(L.common.default, DshAccent)
                        if (p.apiType == DshCustomProvider.API_ANTHROPIC && compatOn(p.compat, DshCustomProvider.COMPAT_ADAPTIVE_THINKING)) {
                            ProvTag(L.dsh.providers.adaptiveThinking)
                        }
                    }
                }
                IconButton(onClick = { onEdit(p) }) { Icon(Icons.Outlined.Edit, L.common.edit) }
                IconButton(onClick = { onDelete(p) }) { Icon(Icons.Outlined.Delete, L.common.delete, tint = windowColors.danger.copy(alpha = 0.8f)) }
            }
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(onClick = onAdd) {
            Icon(Icons.Outlined.Add, null, Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(L.dsh.providers.addAProvider)
        }
    }
}

@Composable
private fun ProvDeleteDialog(p: DshCustomProvider, cfg: DshConfig, settings: DshSettings, onDismiss: () -> Unit) {
    val windowColors = LocalWindowColors.current
    val scope = rememberCoroutineScope()
    val title = p.name.ifBlank { p.id }
    // the bridge refuses a default route whose provider is gone
    val isDefault = cfg.provider == p.id
    var busy by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Remove $title?", fontWeight = FontWeight.Bold) },
        text = {
            Text(
                if (isDefault) L.dsh.providers.itIsTheDefaultModelsProvider
                else L.dsh.providers.itsModelsAndItsSavedKey,
                fontSize = 13.5.sp
            )
        },
        confirmButton = {
            TextButton(enabled = !isDefault && !busy, onClick = {
                busy = true
                val list = (settings.config.value ?: cfg).custom_providers.filter { it.id != p.id }
                // saveCustomProviders turns the list into JSON: keep that off the main thread
                scope.launch(Dispatchers.Default) {
                    settings.saveCustomProviders(list) { err ->
                        busy = false
                        if (err == null) {
                            providersToast(L.dsh.providers.removedTitle(title))
                            onDismiss()
                        } else {
                            providersToast(err, ok = false)
                        }
                    }
                }
            }) { Text(L.common.remove, color = windowColors.danger) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.common.cancel) } }
    )
}

@Composable
private fun ProvTestResult(r: DshProviderTestResult) {
    val windowColors = LocalWindowColors.current
    val color = if (r.ok) windowColors.success else windowColors.danger
    val faint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
    Surface(
        shape = RoundedCornerShape(10.dp), color = color.copy(alpha = 0.1f), border = BorderStroke(1.dp, color.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.Top) {
            Icon(if (r.ok) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline, null, tint = color, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val ms = r.latency_ms
                if (r.ok) {
                    Text(L.dsh.providers.connectedInMsMs(ms), fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp)
                    val model = r.model
                    val reply = r.reply.take(120).ifBlank { "…" }
                    Text(L.dsh.providers.modelAnsweredReply(model, reply), fontSize = 11.5.sp)
                } else {
                    Text(L.dsh.providers.connectionFailed, fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp)
                    if (r.status > 0) {
                        val status = r.status
                        Text(L.dsh.providers.httpStatusAfterMsMs(status, ms), fontSize = 11.5.sp)
                    }
                    if (r.error.isNotBlank()) Text(r.error, fontSize = 11.5.sp)
                    if (r.hint.isNotBlank()) Text(r.hint, fontSize = 11.5.sp, color = faint)
                }
                if (r.url.isNotBlank()) Text(r.url, fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = faint)
            }
        }
    }
}

/** Adds or edits one custom provider; saving replaces the bridge's whole custom provider list. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProvEditor(
    initial: DshCustomProvider,
    cfg: DshConfig,
    backend: ai.antigem.data.agent.dsh.DshChatBackend,
    onDismiss: () -> Unit
) {
    val windowColors = LocalWindowColors.current
    val settings = backend.settings
    val scope = rememberCoroutineScope()
    val isNew = initial.id.isBlank()
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
    val chipColors = FilterChipDefaults.filterChipColors(selectedContainerColor = DshAccent.copy(alpha = 0.2f))
    val switchColors = SwitchDefaults.colors(checkedTrackColor = DshAccent)

    var name by remember { mutableStateOf(initial.name) }
    var api by remember { mutableStateOf(initial.apiType) }
    var baseUrl by remember { mutableStateOf(initial.base_url) }
    var key by remember { mutableStateOf("") }
    var keySaved by remember { mutableStateOf(!isNew && cfg.hasKey(initial.id)) }
    var removingKey by remember { mutableStateOf(false) }
    var headers by remember { mutableStateOf(headersToText(initial.headers)) }
    var compat by remember { mutableStateOf(initial.compat) }
    var models by remember { mutableStateOf(initial.models) }
    var newModel by remember { mutableStateOf("") }
    var defCtx by remember { mutableStateOf(countText(initial.default_context)) }
    var defMax by remember { mutableStateOf(countText(initial.default_max_tokens)) }
    var defImages by remember { mutableStateOf(initial.default_images) }
    var cache by remember { mutableStateOf(initial.cache_retention) }
    var timeout by remember { mutableStateOf(countText(initial.timeout_sec)) }
    var idleTimeout by remember { mutableStateOf(countText(initial.idle_timeout_sec)) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<DshProviderTestResult?>(null) }
    var fetching by remember { mutableStateOf(false) }
    var fetched by remember { mutableStateOf<List<DshFetchedModel>?>(null) }
    var fetchError by remember { mutableStateOf<String?>(null) }
    var editingModel by remember { mutableStateOf<DshCustomModel?>(null) }

    val taken = remember(cfg) { (cfg.providers.map { it.id } + cfg.custom_providers.map { it.id }.filter { it != initial.id }).toSet() }
    // a new provider's id comes from its name; it never changes after that (its key is saved under it)
    val id = if (isNew) DshSettings.customIdFor(name, taken) else initial.id
    val adaptive = compatOn(compat, DshCustomProvider.COMPAT_ADAPTIVE_THINKING)

    /** [value] null: not set (the API's own default); true / false: sent as set. */
    fun setCompat(k: String, value: Boolean?) {
        val next = compat.toMutableMap()
        if (value == null) next.remove(k) else next[k] = JsonPrimitive(value)
        compat = next
    }

    /** The provider as the form shows it, or the first problem ([strict]: all that saving needs, like the bridge checks). */
    fun build(strict: Boolean): Pair<DshCustomProvider?, String?> {
        val n = name.trim()
        if (strict && n.isEmpty()) return null to L.dsh.providers.giveTheProviderAName
        if (strict && !PROV_CUSTOM_ID.matches(id)) {
            return null to L.dsh.providers.theIdIdDoesNotWork(id)
        }
        if (strict && id in taken) return null to L.dsh.providers.theIdIdIsAlreadyUsed(id)
        val url = baseUrl.trim().trimEnd('/')
        if (!url.startsWith("http://") && !url.startsWith("https://")) return null to L.dsh.providers.theBaseUrlMustStartWith
        if (url.contains('?') || url.contains('#')) return null to L.dsh.providers.theBaseUrlCannotHaveA
        val (h, headerError) = parseHeaderLines(headers)
        if (headerError != null) return null to headerError
        val ctx = parseTokenCount(defCtx) ?: return null to L.dsh.providers.theDefaultContextWindowMustBe
        val max = parseTokenCount(defMax) ?: return null to L.dsh.providers.theDefaultMaxOutputMustBe
        val t = if (timeout.isBlank()) 0 else timeout.toIntOrNull() ?: return null to L.dsh.providers.theTimeoutMustBeANumber
        val idle = if (idleTimeout.isBlank()) 0 else idleTimeout.toIntOrNull() ?: return null to L.dsh.providers.theIdleTimeoutMustBeA
        if (strict && models.isEmpty()) return null to L.dsh.providers.addAtLeastOneModelFetch
        // only the switches this API has (the bridge refuses others); settings made by hand stay while the API is the same
        val allowed = DshCustomProvider.compatSwitches(api)
        val keptCompat = compat.filterKeys { it in allowed || (api == initial.apiType && it in initial.compat) }
        return initial.copy(
            id = if (strict) id else initial.id, name = n, base_url = url, api = api, headers = h, compat = keptCompat,
            models = models, default_context = ctx, default_max_tokens = max, default_images = defImages,
            cache_retention = cache, timeout_sec = t, idle_timeout_sec = idle
        ) to null
    }

    fun runTest(model: String) {
        val (p, err) = build(strict = false)
        if (p == null) {
            testResult = DshProviderTestResult(error = err.orEmpty())
            return
        }
        testing = true
        testResult = null
        val typedKey = key
        scope.launch {
            val r = withContext(Dispatchers.IO) { backend.client.testProvider(p, typedKey, model) }
            testing = false
            testResult = r.getOrElse { DshProviderTestResult(model = model, error = it.message ?: L.dsh.providers.theTestDidNotRun) }
        }
    }

    fun runFetch() {
        val (p, err) = build(strict = false)
        if (p == null) {
            fetchError = err
            return
        }
        fetchError = null
        fetching = true
        val typedKey = key
        scope.launch {
            val r = withContext(Dispatchers.IO) { backend.client.fetchModels(p, typedKey) }
            fetching = false
            r.onSuccess { out ->
                if (out.success && out.models.isNotEmpty()) fetched = out.models
                else fetchError = out.error?.takeIf { it.isNotBlank() } ?: L.dsh.providers.theEndpointListedNoModels
            }.onFailure { fetchError = it.message ?: L.dsh.providers.couldNotFetchTheModels }
        }
    }

    fun save() {
        val (p, err) = build(strict = true)
        if (p == null) {
            error = err
            return
        }
        val current = (settings.config.value ?: cfg).custom_providers
        if (isNew && current.any { it.id == p.id }) {
            val takenId = p.id
            error = L.dsh.providers.theIdTakenidIsAlreadyUsed(takenId)
            return
        }
        val list = if (current.any { it.id == p.id }) current.map { if (it.id == p.id) p else it } else current + p
        val typedKey = key.trim()
        saving = true
        error = null
        // saveCustomProviders turns the list into JSON: keep that off the main thread
        scope.launch(Dispatchers.Default) {
            settings.saveCustomProviders(list, if (typedKey.isNotEmpty()) mapOf(p.id to typedKey) else emptyMap()) { e ->
                saving = false
                if (e == null) {
                    val savedName = p.name
                    providersToast(L.dsh.providers.savedSavedname(savedName))
                    onDismiss()
                } else {
                    error = e
                    providersToast(e, ok = false)
                }
            }
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, L.common.close) }
                    val title = initial.name.ifBlank { initial.id }
                    Text(
                        if (isNew) L.dsh.providers.addAProvider else L.dsh.providers.editTitle(title), fontWeight = FontWeight.Bold, fontSize = 17.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                    )
                    TextButton(enabled = !saving && name.isNotBlank() && baseUrl.isNotBlank(), onClick = { save() }) {
                        Text(if (saving) L.common.saving else L.common.save, color = DshAccent, fontWeight = FontWeight.Bold)
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    error?.let { Text(it, fontSize = 12.5.sp, color = windowColors.danger, fontWeight = FontWeight.SemiBold) }

                    // ---- connection
                    ProvSection(L.dsh.providers.connection, L.dsh.providers.whereDeepseekHarnessSendsTheRequests) {
                        val idNote = when {
                            !isNew -> L.dsh.providers.idId(id)
                            name.isBlank() -> L.dsh.providers.theIdIsMadeFromThe
                            else -> L.dsh.providers.idIdMadeFromTheName(id)
                        }
                        OutlinedTextField(
                            name, { name = it }, label = { Text(L.common.name) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                            supportingText = { Text(idNote) }
                        )
                        Text(L.dsh.providers.apiType, fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            DshCustomProvider.APIS.forEach { a ->
                                FilterChip(selected = api == a, onClick = { api = a }, colors = chipColors, label = { Text(apiLabel(a)) })
                            }
                        }
                        if (api == DshCustomProvider.API_ANTHROPIC) {
                            Surface(
                                shape = RoundedCornerShape(12.dp), color = DshAccent.copy(alpha = 0.08f),
                                border = BorderStroke(1.dp, DshAccent.copy(alpha = 0.35f)), modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    Modifier.padding(12.dp).toggleRowSemantics(adaptive, { setCompat(DshCustomProvider.COMPAT_ADAPTIVE_THINKING, if (it) true else null) }),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(L.dsh.providers.adaptiveThinking, fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                                        Text(
                                            L.dsh.providers.newerClaudeModelsNeedItWithout,
                                            fontSize = 11.5.sp, lineHeight = 15.sp, color = muted
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Switch(
                                        checked = adaptive, onCheckedChange = { setCompat(DshCustomProvider.COMPAT_ADAPTIVE_THINKING, if (it) true else null) },
                                        colors = switchColors, modifier = Modifier.mergedIntoRow()
                                    )
                                }
                            }
                            Text(
                                L.dsh.providers.forAnthropicsOwnApiUseThe,
                                fontSize = 11.5.sp, color = if (baseUrl.contains("api.anthropic.com")) windowColors.warning else muted
                            )
                        }
                        OutlinedTextField(
                            baseUrl, { baseUrl = it.trim() }, label = { Text(L.dsh.providers.baseUrl) }, singleLine = true,
                            placeholder = { Text(baseUrlExample(api)) }, modifier = Modifier.fillMaxWidth(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            supportingText = { Text(baseUrlHint(api)) }
                        )
                        OutlinedTextField(
                            key, { key = it }, label = { Text(L.common.apiKey) }, singleLine = true,
                            placeholder = { Text(if (keySaved) L.dsh.providers.savedKeyUnchanged else L.dsh.providers.noneForALocalServer) },
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            modifier = Modifier.fillMaxWidth(),
                            supportingText = {
                                Text(if (keySaved) L.dsh.providers.blankKeepsTheSavedKey else L.dsh.providers.optionalAServerThatNeedsNo)
                            }
                        )
                        if (keySaved) {
                            TextButton(
                                enabled = !removingKey,
                                onClick = {
                                    removingKey = true
                                    settings.clearCustomKey(initial.id) { err ->
                                        removingKey = false
                                        if (err == null) {
                                            keySaved = false
                                            providersToast(L.dsh.providers.removedTheSavedKey)
                                        } else {
                                            providersToast(err, ok = false)
                                        }
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 0.dp)
                            ) { Text(L.dsh.providers.removeSavedKey, color = windowColors.danger) }
                        }
                        OutlinedTextField(
                            headers, { headers = it }, label = { Text(L.dsh.providers.headersOneNameValuePerLine) }, minLines = 1, maxLines = 6,
                            placeholder = { Text("HTTP-Referer: https://example.com") },
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), modifier = Modifier.fillMaxWidth()
                        )
                        val testTarget = models.firstOrNull()?.id ?: newModel.trim()
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(enabled = !testing && baseUrl.isNotBlank() && testTarget.isNotBlank(), onClick = { runTest(testTarget) }) {
                                Icon(Icons.Outlined.NetworkCheck, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(L.dsh.providers.test)
                            }
                            Spacer(Modifier.width(10.dp))
                            if (testing) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = DshAccent)
                        }
                        Text(
                            if (testTarget.isBlank()) L.dsh.providers.addAModelToTestThe else L.dsh.providers.sendsOneShortMessageToTesttarget(testTarget),
                            fontSize = 11.sp, color = muted
                        )
                        testResult?.let { ProvTestResult(it) }
                    }

                    // ---- models
                    val modelCount = models.size
                    ProvSection(
                        if (modelCount == 1) "1 model" else "$modelCount models",
                        L.dsh.providers.theChatsModelPickerShowsThese
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(enabled = !fetching && baseUrl.isNotBlank(), onClick = { runFetch() }) {
                                Icon(Icons.Outlined.CloudDownload, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(L.dsh.providers.fetchModels)
                            }
                            Spacer(Modifier.width(10.dp))
                            if (fetching) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = DshAccent)
                        }
                        fetchError?.let { msg ->
                            Surface(
                                shape = RoundedCornerShape(10.dp), color = windowColors.danger.copy(alpha = 0.1f),
                                border = BorderStroke(1.dp, windowColors.danger.copy(alpha = 0.35f)), modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(L.dsh.providers.couldNotFetchTheModels2, fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp)
                                    Text(msg, fontSize = 11.5.sp)
                                }
                            }
                        }
                        models.forEach { m ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).clickable { editingModel = m }.padding(vertical = 4.dp)) {
                                    Text(m.name.ifBlank { m.id }, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        customModelDetails(m), fontSize = 10.5.sp, fontFamily = FontFamily.Monospace, color = muted,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis
                                    )
                                }
                                TextButton(
                                    enabled = !testing && baseUrl.isNotBlank(), onClick = { runTest(m.id) },
                                    contentPadding = PaddingValues(horizontal = 8.dp)
                                ) { Text(L.dsh.providers.test, color = DshAccent, fontSize = 12.sp) }
                                IconButton(onClick = { editingModel = m }, modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(32.dp)) {
                                    Icon(Icons.Outlined.Edit, L.common.edit, Modifier.size(16.dp))
                                }
                                IconButton(onClick = { models = models.filter { it.id != m.id } }, modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(32.dp)) {
                                    Icon(Icons.Outlined.Close, L.common.remove, Modifier.size(16.dp))
                                }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                newModel, { newModel = it.trim() }, singleLine = true, modifier = Modifier.weight(1f),
                                placeholder = { Text(L.dsh.providers.modelId, fontSize = 12.sp) },
                                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                            )
                            val canAdd = newModel.isNotBlank() && models.none { it.id == newModel }
                            IconButton(enabled = canAdd, onClick = {
                                models = models + DshCustomModel(id = newModel)
                                newModel = ""
                            }) { Icon(Icons.Outlined.Add, L.dsh.providers.addTheModel, tint = if (canAdd) DshAccent else muted) }
                        }
                    }

                    // ---- models that are not listed
                    ProvSection(L.dsh.providers.modelsNotListed, L.dsh.providers.anyModelIdOfThisProvider) {
                        OutlinedTextField(
                            defCtx, { defCtx = it }, label = { Text(L.dsh.providers.contextWindow) }, singleLine = true,
                            isError = parseTokenCount(defCtx) == null, placeholder = { Text("128k") }, modifier = Modifier.fillMaxWidth(),
                            supportingText = { Text(L.dsh.providers.tokensLike131072Or128kBlank) }
                        )
                        OutlinedTextField(
                            defMax, { defMax = it }, label = { Text(L.dsh.providers.maxOutputTokens) }, singleLine = true,
                            isError = parseTokenCount(defMax) == null, placeholder = { Text("32k") }, modifier = Modifier.fillMaxWidth()
                        )
                        Row(Modifier.fillMaxWidth().toggleRowSemantics(defImages, { defImages = it }), verticalAlignment = Alignment.CenterVertically) {
                            Text(L.dsh.providers.readsImages, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, modifier = Modifier.weight(1f))
                            Switch(checked = defImages, onCheckedChange = { defImages = it }, colors = switchColors, modifier = Modifier.mergedIntoRow())
                        }
                    }

                    // ---- requests
                    ProvSection(L.dsh.providers.requests, L.dsh.providers.promptCachingAndTimeLimits) {
                        Text(L.dsh.providers.promptCache, fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            PROV_CACHE_VALUES.forEach { v ->
                                FilterChip(selected = cache == v, onClick = { cache = v }, colors = chipColors, label = { Text(cacheLabel(v)) })
                            }
                        }
                        OutlinedTextField(
                            timeout, { timeout = it.filter(Char::isDigit).take(6) }, label = { Text(L.dsh.providers.requestTimeoutSeconds) }, singleLine = true,
                            placeholder = { Text(L.common.default) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            idleTimeout, { idleTimeout = it.filter(Char::isDigit).take(6) }, label = { Text(L.dsh.providers.streamIdleTimeoutSeconds) },
                            singleLine = true, placeholder = { Text(L.common.default) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth(),
                            supportingText = { Text(L.dsh.providers.endsAReplyWhoseStreamSent) }
                        )
                    }

                    // ---- compatibility switches of this API type
                    val switches = DshCustomProvider.compatSwitches(api).filter { it != DshCustomProvider.COMPAT_ADAPTIVE_THINKING }
                    val byHand = if (api == initial.apiType) compat.keys.filter { it !in DshCustomProvider.compatSwitches(api) } else emptyList()
                    if (switches.isNotEmpty() || byHand.isNotEmpty()) {
                        ProvSection(
                            L.dsh.providers.compatibility,
                            L.dsh.providers.switchesForEndpointsThatDifferFrom
                        ) {
                            // each one: not set (the API's default), on or off (Sail, for one, needs supportsStore off)
                            switches.forEach { k ->
                                val v = (compat[k] as? JsonPrimitive)?.booleanOrNull
                                Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                                    Text(k, fontSize = 12.5.sp, fontFamily = FontFamily.Monospace)
                                    val hint = compatHint(k)
                                    if (hint.isNotEmpty()) Text(hint, fontSize = 11.sp, color = muted)
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        listOf(null to L.common.default, true to L.common.on, false to L.common.off).forEach { (value, label) ->
                                            FilterChip(
                                                selected = v == value && (value != null || compat[k] == null),
                                                onClick = { setCompat(k, value) },
                                                label = { Text(label, fontSize = 11.5.sp) },
                                                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = DshAccent.copy(alpha = 0.2f))
                                            )
                                        }
                                    }
                                }
                            }
                            if (byHand.isNotEmpty()) {
                                val names = byHand.joinToString(", ")
                                Text(L.dsh.providers.alsoKeptAsSetByHand(names), fontSize = 11.sp, color = muted)
                            }
                        }
                    }
                    Text(L.dsh.providers.savingRestartsDeepseekHarnessWithIt, fontSize = 11.sp, color = muted)
                }
            }
        }
    }

    editingModel?.let { m ->
        ProvModelDialog(m, onDismiss = { editingModel = null }) { updated ->
            models = models.map { if (it.id == m.id) updated else it }
            editingModel = null
        }
    }

    fetched?.let { list ->
        ProvFetchedDialog(name.ifBlank { baseUrl }, list, models, onDismiss = { fetched = null }) { picked ->
            // fill in what the saved models lack, then add the new ones
            val byId = list.associateBy { it.id }
            models = models.map { m -> byId[m.id]?.let { f -> mergeFetched(m, f) } ?: m } +
                picked.filter { p -> models.none { it.id == p.id } }.map { it.toCustomModel() }
            fetched = null
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProvModelDialog(model: DshCustomModel, onDismiss: () -> Unit, onSave: (DshCustomModel) -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
    val chipColors = FilterChipDefaults.filterChipColors(selectedContainerColor = DshAccent.copy(alpha = 0.2f))
    var name by remember { mutableStateOf(model.name) }
    var ctx by remember { mutableStateOf(countText(model.context)) }
    var out by remember { mutableStateOf(countText(model.max_tokens)) }
    var images by remember { mutableStateOf(model.images) }
    var efforts by remember { mutableStateOf(model.efforts.toSet()) }
    val values = remember { mutableStateMapOf<String, String>().apply { putAll(model.effort_values) } }
    var showValues by remember { mutableStateOf(model.effort_values.isNotEmpty()) }
    val ctxValue = parseTokenCount(ctx)
    val outValue = parseTokenCount(out)
    val ordered = DshSettings.THINKING_LEVELS.filter { it in efforts }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(model.id, fontWeight = FontWeight.Bold, fontSize = 15.sp, fontFamily = FontFamily.Monospace) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text(L.dsh.providers.displayNameOptional) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    ctx, { ctx = it }, label = { Text(L.dsh.providers.contextWindowTokens) }, singleLine = true, isError = ctxValue == null,
                    placeholder = { Text("128k") }, modifier = Modifier.fillMaxWidth(),
                    supportingText = { Text(L.dsh.providers.blankTheProvidersDefaultForModels) }
                )
                OutlinedTextField(
                    out, { out = it }, label = { Text(L.dsh.providers.maxOutputTokens) }, singleLine = true, isError = outValue == null,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(Modifier.fillMaxWidth().toggleRowSemantics(images, { images = it }), verticalAlignment = Alignment.CenterVertically) {
                    Text(L.dsh.providers.readsImages, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Switch(
                        checked = images, onCheckedChange = { images = it },
                        colors = SwitchDefaults.colors(checkedTrackColor = DshAccent), modifier = Modifier.mergedIntoRow()
                    )
                }
                Text(L.dsh.providers.reasoningEfforts, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Text(L.dsh.providers.theLevelsThisModelTakesNone, fontSize = 11.sp, color = muted)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DshSettings.THINKING_LEVELS.forEach { e ->
                        FilterChip(
                            selected = e in efforts, colors = chipColors, label = { Text(e) },
                            onClick = { efforts = if (e in efforts) efforts - e else efforts + e }
                        )
                    }
                }
                if (ordered.isNotEmpty()) {
                    TextButton(onClick = { showValues = !showValues }, contentPadding = PaddingValues(horizontal = 0.dp)) {
                        Text(if (showValues) L.dsh.providers.hideTheNamesSent else L.dsh.providers.theEndpointNamesTheLevelsDifferently, color = DshAccent, fontSize = 12.5.sp)
                    }
                    if (showValues) {
                        Text(L.dsh.providers.eachLevelIsSentUnderIts, fontSize = 11.sp, color = muted)
                        ordered.forEach { e ->
                            val wire = if (e == "off") "none" else e // i18n: keep
                            OutlinedTextField(
                                values[e].orEmpty(), { values[e] = it }, label = { Text(e) }, placeholder = { Text(wire) },
                                singleLine = true, modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = ctxValue != null && outValue != null, onClick = {
                onSave(
                    model.copy(
                        name = name.trim(), context = ctxValue ?: 0, max_tokens = outValue ?: 0, images = images, efforts = ordered,
                        effort_values = ordered.mapNotNull { e -> values[e]?.trim()?.takeIf { it.isNotEmpty() }?.let { e to it } }.toMap()
                    )
                )
            }) { Text(L.common.ok, color = DshAccent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.common.cancel) } }
    )
}

/** "Fetch models": the endpoint's list to tick models from (what each can do, and where that is known from). */
@Composable
private fun ProvFetchedDialog(
    providerName: String,
    models: List<DshFetchedModel>,
    current: List<DshCustomModel>,
    onDismiss: () -> Unit,
    onAdd: (List<DshFetchedModel>) -> Unit
) {
    val existing = remember(current) { current.map { it.id }.toSet() }
    var picked by remember { mutableStateOf(emptySet<String>()) }
    var query by remember { mutableStateOf("") }
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
    val windowColors = LocalWindowColors.current
    val shown = models.filter { query.isBlank() || it.id.contains(query, true) || it.name.contains(query, true) }.distinctBy { it.id }
    val count = models.size
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("$providerName: $count models", fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (models.size > 8) {
                    OutlinedTextField(query, { query = it }, placeholder = { Text(L.common.search) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                Row {
                    TextButton(onClick = { picked = picked + shown.map { it.id }.filter { it !in existing } }) { Text(L.common.selectAll) }
                    TextButton(onClick = { picked = picked - shown.map { it.id }.toSet() }) { Text(L.common.clear) }
                }
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    items(shown, key = { it.id }) { m ->
                        val added = m.id in existing
                        val checked = added || m.id in picked
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                                .clickable(enabled = !added) { picked = if (m.id in picked) picked - m.id else picked + m.id }
                                .semantics { role = Role.Checkbox; toggleableState = ToggleableState(checked) },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = checked, onCheckedChange = null, enabled = !added,
                                colors = CheckboxDefaults.colors(checkedColor = DshAccent), modifier = Modifier.mergedIntoRow()
                            )
                            Spacer(Modifier.width(6.dp))
                            Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                                Text(m.name.ifBlank { m.id }, fontSize = 13.sp)
                                Text(fetchedDetails(m, added), fontSize = 10.5.sp, fontFamily = FontFamily.Monospace, color = muted)
                                if (m.no_tools) Text(L.dsh.providers.cannotCallToolsWhichDeepseekHarness, fontSize = 10.5.sp, color = windowColors.warning)
                                if (m.detected.isNotBlank()) {
                                    val from = m.detected
                                    Text(L.dsh.providers.knownFromFrom(from), fontSize = 10.sp, color = muted)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val n = picked.size
            TextButton(onClick = { onAdd(models.filter { it.id in picked }) }) {
                Text(if (n == 0) L.dsh.providers.updateDetails else L.dsh.providers.addN(n), color = DshAccent)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.common.cancel) } }
    )
}
