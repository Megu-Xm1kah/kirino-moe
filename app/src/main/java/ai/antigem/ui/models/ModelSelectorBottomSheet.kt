package ai.antigem.ui.models

import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import ai.antigem.ui.drawer.FocusSheet as ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.AgyQuotaGroups
import ai.antigem.domain.model.AiModel
import ai.antigem.domain.model.ModelFamily
import ai.antigem.domain.model.ModelGroupPrefs
import ai.antigem.domain.model.ModelQuota
import ai.antigem.domain.model.QuotaAgent
import ai.antigem.domain.model.QuotaGroup
import ai.antigem.domain.model.QuotaSummaryResponse
import ai.antigem.theme.LocalWindowColors
import ai.antigem.ui.agents.AgentSheetHeader
import ai.antigem.ui.components.AgyAccent
import ai.antigem.ui.components.ClaudeAccent
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import ai.antigem.i18n.L

/**
 * Antigravity's model picker, laid out like Claude Code's and OpenCode's: one section per quota group with its
 * 5h / 7d share left on top, then its models, each with a Low / Medium / High selector. The pencil turns on group
 * editing, where any model can be moved to another group (kept on this device, wins over the automatic match).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelSelectorBottomSheet(
    selectedModelId: String,
    availableModels: List<AiModel>,
    @Suppress("UNUSED_PARAMETER") quotas: List<ModelQuota>,
    quotaSummary: QuotaSummaryResponse? = null,
    isRefreshing: Boolean = false,
    onRefresh: () -> Unit = {},
    onSelectModel: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val blue = agyBlue()
    val context = LocalContext.current
    remember { ModelGroupPrefs.init(context) }
    val overrides by ModelGroupPrefs.overrides(QuotaAgent.AGY).collectAsState()
    val pillWindow by ModelGroupPrefs.pillWindow(QuotaAgent.AGY).collectAsState()
    var editing by remember { mutableStateOf(false) }
    var expandedFamily by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }

    val groups = remember(quotaSummary) { AgyQuotaGroups.groups(quotaSummary) }
    var query by remember(availableModels.size >= 8) { mutableStateOf("") }
    val allFamilies = remember(availableModels) { groupModelsByBaseName(availableModels) }
    val families = remember(allFamilies, query) {
        val term = query.trim()
        if (term.isEmpty()) allFamilies else allFamilies.filter { family ->
            family.baseName.contains(term, ignoreCase = true) || family.variants.any { variant ->
                val model = variant.model
                model.displayName.contains(term, ignoreCase = true) ||
                    model.id.contains(term, ignoreCase = true) ||
                    model.description.contains(term, ignoreCase = true)
            }
        }
    }
    // the open chat's thinking level ("high"): picking another model keeps it when that model has it
    val currentLevel = remember(availableModels, selectedModelId) {
        availableModels.firstOrNull { it.id == selectedModelId }?.let { m -> m.levelKey.ifBlank { m.tier.orEmpty() } }.orEmpty()
    }
    val sections = remember(groups, families, overrides) {
        if (groups.isEmpty()) {
            listOf(AgySection(null, families))
        } else {
            val byGroup = families.groupBy { AgyQuotaGroups.groupOf(it.variants.first().model, groups, overrides)?.id }
            groups.mapNotNull { g -> byGroup[g.id]?.let { AgySection(g, it) } } +
                listOfNotNull(byGroup[null]?.let { AgySection(null, it) })
        }
    }
    // the status bar's height, read once: it does not change while the sheet moves
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    // opens at half height like the Claude Code picker; swipe up (or scroll the list) for the full list.
    // Full height while TalkBack is on (a half-open sheet needs a two-finger drag there).
    val sheetState = ai.antigem.ui.components.rememberSheetStateFullUnderTalkBack()
    val scope = rememberCoroutineScope()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.background,
        tonalElevation = 0.dp,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        // The default top inset grows as the sheet's edge enters the status bar, which makes the sheet taller and so
        // moves its resting point: a fast fling then bounced it up and down without end. Instead the sheet's height
        // never depends on its position: no top inset, and at most the height that ends right below the status bar.
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) }
    ) {
      // Back closes the picker in one press. Pulled up to full height, Material3 would first drop it to half height,
      // so it took two presses; at half height its own handler already closes it (with the back-gesture animation).
      BackHandler(enabled = sheetState.currentValue == SheetValue.Expanded) {
          scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
      }
      BoxWithConstraints(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth()
                .heightIn(max = (maxHeight - statusBarTop).coerceAtLeast(0.dp))
                .padding(horizontal = 18.dp)
                .padding(bottom = 16.dp)
                .navigationBarsPadding()
        ) {
            AgentSheetHeader(
                AgentKind.AGY,
                title = L.common.selectModel,
                detail = if (availableModels.isNotEmpty()) L.codex.providers.modelsCount(availableModels.size) else L.models.modelSelectorBottom.noModelsLoaded,
                refreshing = isRefreshing,
                onRefresh = onRefresh,
                actions = if (groups.size > 1) ({ EditGroupsAction(editing, blue) { editing = !editing } }) else null
            )
            when {
                editing -> EditGroupsBanner(blue) { editing = false }
                groups.any { it.fiveHour != null } ->
                    PillWindowRow(pillWindow, blue) { ModelGroupPrefs.setPillWindow(QuotaAgent.AGY, it) }
            }

            if (availableModels.size >= 8) {
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(blue),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp))
                        .heightIn(min = 40.dp)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    decorationBox = { input ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Outlined.Search, L.codex.providers.searchModels, Modifier.size(18.dp))
                            Box(Modifier.weight(1f)) {
                                if (query.isEmpty()) Text(L.codex.providers.searchModels, style = MaterialTheme.typography.bodyMedium)
                                input()
                            }
                            if (query.isNotEmpty()) {
                                IconButton(onClick = { query = "" }, modifier = Modifier.size(30.dp)) {
                                    Icon(Icons.Outlined.Close, L.settings.search.clearSearch, Modifier.size(16.dp))
                                }
                            } else {
                                Spacer(Modifier.size(30.dp))
                            }
                        }
                    }
                )
            }
            if (availableModels.isEmpty()) {
                NoModelsCard()
            } else if (families.isEmpty()) {
                Text(L.files.fileExplorer.noMatches, modifier = Modifier.padding(vertical = 16.dp))
            } else {
                // the list takes the room left under the header, so the sheet only grows to its cap and then scrolls
                LazyColumn(
                    Modifier.fillMaxWidth().weight(1f, fill = false),
                    contentPadding = PaddingValues(bottom = 8.dp)
                ) {
                    sections.forEach { section ->
                        val accent = section.group?.let(::agyGroupColor) ?: blue
                        item(key = "h_${section.group?.id ?: "_none"}") {
                            QuotaGroupHeader(
                                title = section.group?.title ?: L.common.models,
                                accent = accent,
                                count = section.families.size,
                                windows = section.group?.headerWindows.orEmpty(),
                                modifier = Modifier.animateItem()
                            )
                        }
                        items(section.families, key = { "m_${it.baseId}" }) { family ->
                            val key = AgyQuotaGroups.modelKey(family.variants.first().model)
                            val sortedVariants = remember(family) { family.variants.sortedBy { tierRank(it.tierLabel) } }
                            val efforts = remember(sortedVariants) {
                                sortedVariants.map { it.model.id }.takeIf { it.size > 1 }.orEmpty()
                            }
                            val effortNames = remember(sortedVariants) {
                                sortedVariants.associate { it.model.id to levelName(it) }
                            }
                            val profileState = rememberModelProfile(AgentKind.AGY, family.baseId, efforts)
                            AgyModelCard(
                                family = family,
                                selectedModelId = selectedModelId,
                                currentLevel = currentLevel,
                                accent = blue,
                                editing = editing,
                                expanded = expandedFamily == family.baseId,
                                onToggleDefaults = {
                                    expandedFamily = if (expandedFamily == family.baseId) null else family.baseId
                                },
                                profileControl = if (!editing && efforts.isNotEmpty()) {
                                    {
                                        ModelDefaultsRow(
                                            state = profileState,
                                            modes = emptyList(),
                                            efforts = efforts,
                                            accent = blue,
                                            effortNames = effortNames
                                        )
                                    }
                                } else null,
                                groupControl = if (editing) {
                                    {
                                        GroupMoveButton(
                                            current = section.group,
                                            automatic = AgyQuotaGroups.autoGroup(family.variants.first().model, groups),
                                            isMoved = overrides[key] != null && groups.any { it.id == overrides[key] },
                                            groups = groups,
                                            accent = accent,
                                            onPick = { ModelGroupPrefs.setGroup(QuotaAgent.AGY, key, it) }
                                        )
                                    }
                                } else null,
                                onSelect = { id ->
                                    val preferred = family.variants.firstOrNull { it.model.id == profileState.profile.effort }
                                    onSelectModel(preferred?.model?.id ?: id)
                                    onDismiss()
                                },
                                modifier = Modifier.animateItem()
                            )
                        }
                    }
                }
            }
        }
      }
    }
}

private data class AgySection(val group: QuotaGroup?, val families: List<SubGroupedModel>)

private fun agyGroupColor(g: QuotaGroup): Color = when {
    g.id == "argon" || g.title.contains("argon", ignoreCase = true) -> Color(0xFF9B6BDF)
    g.id == "claude_gpt" || g.title.contains("claude", ignoreCase = true) || g.title.contains("gpt", ignoreCase = true) -> ClaudeAccent
    g.id == "gemini" || g.title.contains("gemini", ignoreCase = true) -> AgyAccent
    else -> Color(0xFF14B8A6)
}

@Composable
private fun NoModelsCard() {
    val windowColors = LocalWindowColors.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = windowColors.card,
        modifier = Modifier.fillMaxWidth().padding(top = 14.dp)
    ) {
        Column(Modifier.padding(18.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(L.models.modelSelectorBottom.noModelsLoaded2, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Spacer(Modifier.height(2.dp))
            Text(
                L.models.modelSelectorBottom.connectYourGoogleAccountInSettings,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
            )
        }
    }
}

/**
 * One model as a card, styled like the Claude Code picker's rows. Its thinking levels are listed; the level itself is
 * picked with the chat's Thinking chip.
 */
@Composable
private fun AgyModelCard(
    family: SubGroupedModel,
    selectedModelId: String,
    currentLevel: String,
    accent: Color,
    editing: Boolean,
    expanded: Boolean,
    onToggleDefaults: () -> Unit,
    profileControl: (@Composable () -> Unit)?,
    groupControl: (@Composable () -> Unit)?,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val variants = remember(family) { family.variants.sortedBy { tierRank(it.tierLabel) } }
    val active = variants.firstOrNull { it.model.id == selectedModelId }
    val isActive = active != null
    HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f))
    Surface(
        onClick = { onSelect((active ?: variantWithLevel(variants, currentLevel) ?: defaultVariant(variants)).model.id) },
        enabled = !editing,
        shape = RoundedCornerShape(10.dp),
        color = if (isActive) accent.copy(alpha = 0.10f) else Color.Transparent,
        // TalkBack: "Selected" / "Not selected"
        modifier = modifier.fillMaxWidth().semantics { this.selected = isActive }
    ) {
        Column(Modifier.heightIn(min = 52.dp).padding(horizontal = 10.dp, vertical = 6.dp), verticalArrangement = Arrangement.Center) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        family.baseName,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (family.description.isNotBlank()) {
                        Text(
                            family.description,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (isActive && !editing) {
                    Spacer(Modifier.width(8.dp))
                    Icon(Icons.Outlined.Check, null, Modifier.size(18.dp), tint = accent)
                } else if (profileControl != null) {
                    AgyDefaultsToggle(family.baseName, expanded, onToggleDefaults)
                }
            }
            if (isActive && !editing && variants.size > 1) {
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    variants.forEach { variant ->
                        val selectedLevel = variant == active
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = if (selectedLevel) accent.copy(alpha = 0.14f)
                                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
                        ) {
                            Text(
                                levelName(variant),
                                fontSize = 10.5.sp,
                                lineHeight = 14.sp,
                                color = if (selectedLevel) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }
            if (profileControl != null && (isActive || expanded)) {
                Spacer(Modifier.height(7.dp))
                profileControl()
            }
            if (groupControl != null) {
                Spacer(Modifier.height(10.dp))
                groupControl()
            }
        }
    }
}

@Composable
internal fun AgyDefaultsToggle(name: String, expanded: Boolean, onToggle: () -> Unit) {
    val action = if (expanded) L.common.collapse else L.common.expand
    IconButton(onClick = onToggle, modifier = Modifier.size(40.dp)) {
        Icon(
            if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.Tune,
            contentDescription = "$action · $name · ${L.common.options}",
            tint = agyBlue(),
            modifier = Modifier.size(18.dp)
        )
    }
}

private fun tierRank(label: String): Int = when (label.lowercase()) {
    "low" -> 1
    "medium", "med" -> 2
    "high" -> 3
    else -> 4
}

/** A level's name as shown: the hub's own ("Extra High"), else the translated Low / Medium / High. */
private fun levelName(v: ModelVariant): String = when {
    v.model.levelKey.isNotBlank() -> v.tierLabel.ifBlank { v.model.levelKey }
    tierRank(v.tierLabel) == 1 -> L.models.modelSelectorBottom.low
    tierRank(v.tierLabel) == 2 -> L.models.modelSelectorBottom.medium
    tierRank(v.tierLabel) == 3 -> L.models.modelSelectorBottom.high
    else -> v.tierLabel.ifBlank { v.model.displayName }
}

/** The variant with the chat's current thinking [level] (its id, "high", or its name), if the model has it. */
private fun variantWithLevel(variants: List<ModelVariant>, level: String): ModelVariant? =
    level.takeIf { it.isNotBlank() }?.let { l ->
        variants.firstOrNull { it.model.levelKey.equals(l, ignoreCase = true) } ?: variants.firstOrNull { it.tierLabel.equals(l, ignoreCase = true) }
    }

/** Tapping a card (not a tier) picks the server's default tier, else Medium, else the first. */
private fun defaultVariant(variants: List<ModelVariant>): ModelVariant =
    variants.firstOrNull { it.model.isDefault } ?: variants.firstOrNull { tierRank(it.tierLabel) == 2 } ?: variants.first()

/** One model's tier (High, Medium, Low) as a selectable variant. */
data class ModelVariant(
    val model: AiModel,
    val tierLabel: String
)

/** A model with all its thinking tiers. */
data class SubGroupedModel(
    val baseId: String,
    val baseName: String,
    val description: String,
    val family: ModelFamily,
    val variants: List<ModelVariant>
)

private fun groupModelsByBaseName(models: List<AiModel>): List<SubGroupedModel> {
    val map = LinkedHashMap<String, MutableList<AiModel>>()
    for (model in models) map.getOrPut(AgyQuotaGroups.modelKey(model)) { mutableListOf() }.add(model)

    return map.map { (baseId, modelList) ->
        val first = modelList.first()
        val cleanBaseName = first.baseName.ifBlank {
            first.displayName.replace(Regex("\\s*\\((High|Medium|Low|Med|Thinking)\\)", RegexOption.IGNORE_CASE), "").trim()
        }
        val variants = modelList.map { m ->
            val label = m.tier?.ifBlank { null } ?: when {
                m.key.endsWith("-high", ignoreCase = true) || m.id.endsWith("-high", ignoreCase = true) || m.displayName.contains("High", ignoreCase = true) -> "High"
                m.key.endsWith("-medium", ignoreCase = true) || m.key.endsWith("-med", ignoreCase = true) || m.id.endsWith("-medium", ignoreCase = true) || m.displayName.contains("Medium", ignoreCase = true) -> "Medium"
                m.key.endsWith("-low", ignoreCase = true) || m.id.endsWith("-low", ignoreCase = true) || m.displayName.contains("Low", ignoreCase = true) -> "Low"
                else -> ""
            }
            ModelVariant(m, if (label.equals("Med", ignoreCase = true)) "Medium" else label)
        }
        SubGroupedModel(
            baseId = baseId,
            baseName = cleanBaseName,
            description = first.description,
            family = first.family,
            variants = variants
        )
    }
}

/**
 * Helpers to format clean, modern quota lines like "5h · 15% · 2h 4m" and "Weekly · 85% · 3d 21h".
 */
fun formatCleanCountdown(isoString: String?, rawCountdown: String? = null): String {
    if (!isoString.isNullOrBlank()) {
        try {
            val clean = isoString.substringBefore('.').substringBefore('Z')
            val sdf = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US).apply {
                timeZone = java.util.TimeZone.getTimeZone("UTC")
            }
            val target = sdf.parse(clean)?.time
            if (target != null) {
                val diffMs = target - System.currentTimeMillis()
                if (diffMs <= 0) return L.common.ready
                val totalMins = diffMs / (1000 * 60)
                val days = totalMins / (60 * 24)
                val hours = (totalMins % (60 * 24)) / 60
                val mins = totalMins % 60
                return when {
                    days > 0 && hours > 0 -> L.models.modelSelectorBottom.daysDHoursH(days, hours)
                    days > 0 -> L.models.modelSelectorBottom.daysD(days)
                    hours > 0 && mins > 0 -> L.models.modelSelectorBottom.hoursHMinsM(hours, mins)
                    hours > 0 -> L.models.modelSelectorBottom.hoursH(hours)
                    else -> L.models.modelSelectorBottom.minsM(mins)
                }
            }
        } catch (_: Exception) {}
    }
    if (!rawCountdown.isNullOrBlank()) {
        return rawCountdown.removePrefix("Resets in ").removePrefix("Reset in ").removePrefix("• ").trim()
    }
    return ""
}

fun buildQuotaSummaryLine(
    windowLabel: String,
    fraction: Float?,
    resetTime: String?,
    rawCountdown: String?
): String? {
    if (fraction == null) return null
    val pct = (fraction * 100f).roundToInt().coerceIn(0, 100)
    val time = formatCleanCountdown(resetTime, rawCountdown)
    return if (time.isNotBlank()) {
        "$windowLabel · $pct% · $time"
    } else {
        "$windowLabel · $pct%"
    }
}

@Composable
fun QuotaBadgeChip(
    text: String,
    fraction: Float?,
    modifier: Modifier = Modifier
) {
    val windowColors = LocalWindowColors.current
    val pct = fraction?.let { (it * 100f).roundToInt().coerceIn(0, 100) } ?: 100
    val dotColor = when {
        pct > 50 -> windowColors.success
        pct > 20 -> windowColors.warning
        else -> windowColors.danger
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(6.dp),
        color = dotColor.copy(alpha = 0.10f)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = text,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
                letterSpacing = 0.1.sp
            )
        }
    }
}
