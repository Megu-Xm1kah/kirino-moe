package ai.antigem.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.antigem.data.remote.SlashCommandItem
import ai.antigem.domain.model.AgentKind
import ai.antigem.i18n.L
import ai.antigem.ui.components.accent
import ai.antigem.ui.components.label

internal data class SlashMenuEntry(val item: SlashCommandItem, val agent: AgentKind?) {
    val key: String get() = "${agent?.name.orEmpty()}:${item.command.lowercase()}"
}

private enum class SlashFilter { ALL, GLOBAL, AGENT }

private fun AgentKind.slashLabel() = if (this == AgentKind.AGY) "AGY" else label()

private fun sourceIcon(agent: AgentKind?) = when (agent) {
    null -> Icons.Outlined.Public
    AgentKind.AGY -> Icons.Outlined.AutoAwesome
    AgentKind.CODEX -> Icons.Outlined.Code
    else -> Icons.Outlined.Terminal
}

@Composable
internal fun SlashCommandOverlay(
    items: List<SlashMenuEntry>,
    agent: AgentKind,
    query: String,
    onPick: (SlashCommandItem) -> Unit,
    modifier: Modifier = Modifier,
    searchText: String? = null,
    onQueryChange: ((String) -> Unit)? = null,
    onClose: (() -> Unit)? = null,
    runsOnTap: (SlashCommandItem) -> Boolean
) {
    var filter by remember(agent) { mutableStateOf(SlashFilter.ALL) }
    val rows = remember(items, filter) {
        items.distinctBy { it.key }.filter {
            when (filter) {
                SlashFilter.ALL -> true
                SlashFilter.GLOBAL -> it.agent == null
                SlashFilter.AGENT -> it.agent == agent
            }
        }
    }
    val listState = rememberLazyListState()
    LaunchedEffect(filter, query) { listState.scrollToItem(0) }
    Surface(
        modifier = modifier.fillMaxWidth().semantics { paneTitle = L.chat.slashCommandOverlay.commands },
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 8.dp
    ) {
        Column {
            if (searchText != null && onQueryChange != null) {
                Row(
                    Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = searchText,
                        onValueChange = onQueryChange,
                        placeholder = { Text(L.chat.slashCommandOverlay.searchCommands) },
                        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    if (onClose != null) IconButton(onClick = onClose) {
                        Icon(Icons.Outlined.Close, contentDescription = L.common.close)
                    }
                }
            }
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val labels = listOf(
                    SlashFilter.ALL to L.chat.slashCommandOverlay.allSources,
                    SlashFilter.GLOBAL to L.chat.slashCommandOverlay.global,
                    SlashFilter.AGENT to agent.slashLabel()
                )
                for ((source, label) in labels) {
                    FilterChip(
                        selected = filter == source,
                        onClick = { filter = source },
                        label = { Text(label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            selectedLabelColor = MaterialTheme.colorScheme.onSurface
                        )
                    )
                }
            }
            if (rows.isEmpty()) {
                Text(
                    if (query.isBlank()) L.chat.slashCommandOverlay.noCommandsHere else L.chat.slashCommandOverlay.noMatches,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp)
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 248.dp),
                    contentPadding = PaddingValues(bottom = 6.dp)
                ) {
                    items(rows, key = { it.key }) { entry ->
                        SlashRow(entry, runsOnTap(entry.item)) { onPick(entry.item) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SlashRow(entry: SlashMenuEntry, runs: Boolean, onClick: () -> Unit) {
    val item = entry.item
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 6.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(
                role = Role.Button,
                onClickLabel = if (item.type == "app") L.chat.slashCommandOverlay.opensInTheApp
                    else if (runs) L.chat.slashCommandOverlay.runCommand else null,
                onClick = onClick
            )
            .heightIn(min = 48.dp)
            .padding(horizontal = 8.dp, vertical = 7.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                item.command,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            SourceTag(entry.agent)
        }
        val description = listOfNotNull(
            item.argumentHint.takeIf { it.isNotBlank() },
            item.description.takeIf { it.isNotBlank() }
        ).joinToString(" · ")
        if (description.isNotBlank()) Text(
            description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp)
        )
    }
}

@Composable
private fun SourceTag(agent: AgentKind?) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(6.dp), color = colors.surfaceContainerHigh) {
        Row(
            Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(sourceIcon(agent), contentDescription = null,
                tint = agent?.accent() ?: colors.onSurfaceVariant, modifier = Modifier.size(12.dp))
            Text(
                agent?.slashLabel() ?: L.chat.slashCommandOverlay.global,
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}
