package ai.antigem.ui.models

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.domain.model.AiModel
import ai.antigem.domain.model.QuotaWindowUi

/** Top-level tab for multi-provider model sheets (OpenCode, DSH). */
internal val LocalCompactModelPicker = androidx.compose.runtime.staticCompositionLocalOf { false }

@Composable
internal fun CompactModelPickerColumn(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    CompositionLocalProvider(LocalCompactModelPicker provides true) {
        Column(modifier = modifier, content = content)
    }
}

enum class ModelPickerTab(val key: String, val label: String) {
    PINNED("pinned", "Pinned"),
    ALL("all", "All"),
    CUSTOM("custom", "Custom");

    companion object {
        fun fromKey(key: String?): ModelPickerTab = entries.firstOrNull { it.key == key } ?: ALL
    }
}

/** One provider group in [buildGroupedModelSections], with pinned models already floated to the top. */
data class ProviderModelSection(
    val providerId: String,
    val providerName: String,
    val models: List<AiModel>,
    val pinnedCount: Int
)

/**
 * Filters and groups [models] for the given [tab] and search [query].
 *
 * - [ModelPickerTab.PINNED]: returns only pinned models (flat order preserved, grouped under one synthetic section).
 * - [ModelPickerTab.CUSTOM]: keeps only providers in [customProviderIds], floating pinned models to the top of each provider.
 * - [ModelPickerTab.ALL]: keeps all providers, floating pinned models to the top of each provider.
 */
fun buildGroupedModelSections(
    models: List<AiModel>,
    providerIdOf: (AiModel) -> String,
    tab: ModelPickerTab,
    query: String,
    pinnedIds: Set<String>,
    customProviderIds: Set<String>
): List<ProviderModelSection> {
    val q = query.trim()
    val matching = if (q.isEmpty()) models else models.filter { m ->
        m.displayName.contains(q, ignoreCase = true) ||
            m.id.contains(q, ignoreCase = true) ||
            m.baseName.contains(q, ignoreCase = true) ||
            m.description.contains(q, ignoreCase = true)
    }

    if (tab == ModelPickerTab.PINNED) {
        val pinned = matching.filter { it.id in pinnedIds }
        if (pinned.isEmpty()) return emptyList()
        return listOf(
            ProviderModelSection(
                providerId = "__pinned__",
                providerName = "Pinned",
                models = pinned,
                pinnedCount = pinned.size
            )
        )
    }

    val grouped = matching.groupBy { providerIdOf(it) }
    val filteredGroups = if (tab == ModelPickerTab.CUSTOM) {
        grouped.filterKeys { it in customProviderIds }
    } else {
        grouped
    }

    return filteredGroups.map { (providerId, list) ->
        val (pinned, unpinned) = list.partition { it.id in pinnedIds }
        val ordered = pinned + unpinned
        val name = list.firstOrNull()?.baseName?.ifBlank { providerId } ?: providerId
        ProviderModelSection(
            providerId = providerId,
            providerName = name,
            models = ordered,
            pinnedCount = pinned.size
        )
    }
}

/** 3-tab fixed segmented bar (`Pinned` | `All` | `Custom`) with counts and zero horizontal scrolling. */
@Composable
fun ModelPickerTabRow(
    selected: ModelPickerTab,
    pinnedCount: Int,
    allCount: Int,
    customCount: Int,
    accent: Color,
    modifier: Modifier = Modifier,
    onSelect: (ModelPickerTab) -> Unit
) {
    val compact = LocalCompactModelPicker.current
    val counts = mapOf(
        ModelPickerTab.PINNED to pinnedCount,
        ModelPickerTab.ALL to allCount,
        ModelPickerTab.CUSTOM to customCount
    )
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(if (compact) 10.dp else 14.dp),
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
    ) {
        Row(Modifier.padding(3.dp)) {
            ModelPickerTab.entries.forEach { tab ->
                val isOn = tab == selected
                val count = counts[tab] ?: 0
                Surface(
                    shape = RoundedCornerShape(if (compact) 10.dp else 12.dp),
                    color = if (isOn) accent.copy(alpha = 0.14f) else Color.Transparent,
                    border = if (isOn) BorderStroke(1.dp, accent.copy(alpha = 0.55f)) else null,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(if (compact) 10.dp else 12.dp))
                        .clickable(role = Role.Tab) { onSelect(tab) }
                        .then(if (compact) Modifier.semantics { this.selected = isOn } else Modifier)
                ) {
                    Row(
                        modifier = if (compact) Modifier
                            .heightIn(min = if (ai.antigem.ui.components.LocalTalkBackOn.current) 48.dp else 32.dp)
                            .padding(horizontal = 4.dp)
                        else Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            tab.label,
                            modifier = if (compact) Modifier.weight(1f, fill = false) else Modifier,
                            fontSize = if (compact) 12.sp else 12.5.sp,
                            fontWeight = if (isOn) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (isOn) accent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (count > 0) {
                            Spacer(Modifier.width(5.dp))
                            Text(
                                count.toString(),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (isOn) accent.copy(alpha = 0.85f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun NestedModelItem(nested: Boolean, active: Boolean, accent: Color, content: @Composable () -> Unit) {
    if (!nested) {
        content()
        return
    }
    val rail = if (active) accent.copy(alpha = 0.35f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)
    Box(Modifier.drawBehind {
        val x = 4.dp.toPx()
        drawLine(rail, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
    }.padding(start = 10.dp)) {
        content()
    }
}

/** Collapsible provider header row with model count, pin count, active dot, chevron, and optional quota pills. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProviderAccordionHeader(
    name: String,
    count: Int,
    pinnedCount: Int,
    expanded: Boolean,
    hasSelected: Boolean,
    accent: Color,
    quotaWindows: List<QuotaWindowUi> = emptyList(),
    balanceBadge: String? = null,
    headerAction: (@Composable () -> Unit)? = null,
    subtitleBadge: (@Composable () -> Unit)? = null,
    onToggle: () -> Unit
) {
    val compact = LocalCompactModelPicker.current
    Surface(
        shape = RoundedCornerShape(if (compact) 10.dp else 12.dp),
        color = if (hasSelected) accent.copy(alpha = 0.08f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = if (compact) null else BorderStroke(
            1.dp,
            if (hasSelected) accent.copy(alpha = 0.35f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = if (compact) 4.dp else 8.dp, bottom = if (compact) 0.dp else 4.dp)
            .clip(RoundedCornerShape(if (compact) 10.dp else 12.dp))
            .clickable(onClick = onToggle)
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = if (compact) 8.dp else 12.dp, vertical = if (compact) 2.dp else 9.dp)) {
            Row(Modifier.heightIn(min = if (compact) 48.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (hasSelected) {
                            Box(
                                Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(accent)
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            name,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (hasSelected) accent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        val models = if (count == 1) "1 model" else "$count models"
                        Text(
                            if (pinnedCount > 0) "$models · ★ $pinnedCount" else models,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                        subtitleBadge?.invoke()
                    }
                }
                if (!balanceBadge.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = accent.copy(alpha = 0.14f)
                    ) {
                        Text(
                            balanceBadge,
                            maxLines = if (compact) 2 else Int.MAX_VALUE,
                            overflow = TextOverflow.Ellipsis,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = accent,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                }
                headerAction?.invoke()
                val rotation = animateFloatAsState(if (expanded) 180f else 0f, label = "provider")
                Icon(
                    Icons.Outlined.ExpandMore,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                    modifier = Modifier.size(18.dp).rotate(rotation.value)
                )
            }
            if (quotaWindows.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    quotaWindows.forEach { QuotaMeter(it) }
                }
            }
        }
    }
}

/** Compact star/pin toggle button for model rows. */
@Composable
fun ModelPinButton(
    pinned: Boolean,
    accent: Color,
    onToggle: () -> Unit
) {
    IconButton(
        onClick = onToggle,
        modifier = Modifier.size(if (LocalCompactModelPicker.current) 48.dp else 32.dp)
    ) {
        Icon(
            imageVector = if (pinned) Icons.Filled.Star else Icons.Outlined.StarOutline,
            contentDescription = if (pinned) "Unpin model" else "Pin model",
            tint = if (pinned) accent else MaterialTheme.colorScheme.onSurface.copy(alpha = if (LocalCompactModelPicker.current) 0.60f else 0.35f),
            modifier = Modifier.size(18.dp)
        )
    }
}
