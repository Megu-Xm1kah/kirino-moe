package ai.antigem.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.domain.model.McpToolInfo
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors

/**
 * One configured MCP server, the same in every agent's settings: its name, where it runs, its status, the on/off
 * switch, Edit and Remove. [details] (a URL, headers, tools) opens under it when the user taps the row, so the
 * compact screens stay compact and the card one keeps what it had.
 */
@Composable
internal fun McpServerRow(
    name: String,
    accent: Color,
    detail: String = "",
    status: String = "",
    statusColor: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
    badges: List<String> = emptyList(),
    error: String? = null,
    busy: Boolean = false,
    checked: Boolean = true,
    togglesEnabled: Boolean = true,
    onToggle: ((Boolean) -> Unit)? = null,
    onEdit: (() -> Unit)? = null,
    onRemove: (() -> Unit)? = null,
    onRefresh: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    details: (@Composable () -> Unit)? = null
) {
    var open by remember(name) { mutableStateOf(false) }
    val expandable = details != null
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .then(if (expandable) Modifier.clickable { open = !open } else Modifier)
                .padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Outlined.Hub, null, tint = accent, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    name, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                if (detail.isNotBlank()) {
                    Text(
                        detail, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    badges.forEach { badge ->
                        Surface(
                            shape = RoundedCornerShape(5.dp),
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f),
                            modifier = Modifier.padding(end = 5.dp)
                        ) {
                            Text(
                                badge, fontSize = 9.sp, fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                            )
                        }
                    }
                    if (status.isNotBlank()) Text(status, fontSize = 11.sp, color = statusColor)
                }
                error?.let {
                    Text(
                        it, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.error,
                        maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (busy) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = accent)
            } else if (onToggle != null) {
                Switch(
                    checked = checked,
                    onCheckedChange = onToggle,
                    enabled = togglesEnabled,
                    colors = SwitchDefaults.colors(checkedTrackColor = accent),
                    // TalkBack: which one this turns on or off
                    modifier = Modifier.semantics { contentDescription = name }
                )
            }
            onRefresh?.let {
                IconButton(onClick = it) { Icon(Icons.Outlined.Refresh, L.common.refresh) }
            }
            onEdit?.let { TextButton(onClick = it) { Text(L.common.edit) } }
            onRemove?.let {
                IconButton(onClick = it) {
                    Icon(Icons.Outlined.Delete, L.common.remove, tint = MaterialTheme.colorScheme.error)
                }
            }
            if (expandable) {
                IconButton(onClick = { open = !open }) {
                    Icon(
                        if (open) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown, null,
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                    )
                }
            }
        }
        if (expandable && open) {
            Column(Modifier.padding(start = 26.dp, top = 4.dp, bottom = 2.dp)) { details?.invoke() }
        }
    }
}

@Composable
internal fun McpToolsAccordion(tools: List<McpToolInfo>) {
    if (tools.isEmpty()) return
    val windowColors = LocalWindowColors.current
    var expanded by remember { mutableStateOf(false) }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable { expanded = !expanded },
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(
                        imageVector = Icons.Default.Build,
                        contentDescription = null,
                        tint = windowColors.primary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = L.settings.dialog.discoveredTools(tools.size),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    modifier = Modifier.size(16.dp)
                )
            }
            if (expanded) {
                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                )
                tools.forEach { tool ->
                    Column(modifier = Modifier.padding(vertical = 4.dp)) {
                        Text(
                            text = tool.name,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            color = windowColors.primary
                        )
                        if (tool.description.isNotBlank()) {
                            Text(
                                text = tool.description,
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * The inside of an MCP settings page's top card: what the agent can call, where its MCP config lives, and the two
 * actions (test & refresh, add a server). Each page wraps it in its own card and passes its accent color.
 */
@Composable
internal fun McpHeaderContent(
    accent: Color,
    title: String,
    configPath: String,
    description: String,
    loading: Boolean,
    onRefresh: () -> Unit,
    onAdd: () -> Unit,
    refreshModifier: Modifier = Modifier,
    addModifier: Modifier = Modifier,
    addEnabled: Boolean = true
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(
            Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)).background(accent.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Outlined.Hub, null, tint = accent, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                title, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                configPath, fontSize = 11.sp, fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
    }
    Spacer(Modifier.height(10.dp))
    Text(
        description, fontSize = 12.5.sp, lineHeight = 17.sp,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
    )
    Spacer(Modifier.height(10.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = onRefresh,
            modifier = refreshModifier.weight(1f),
            shape = RoundedCornerShape(10.dp),
            enabled = !loading,
            contentPadding = PaddingValues(vertical = 10.dp, horizontal = 12.dp)
        ) {
            if (loading) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = accent)
            } else {
                Icon(Icons.Outlined.Refresh, null, modifier = Modifier.size(16.dp))
            }
            Spacer(Modifier.width(6.dp))
            Text(L.common.refresh, fontSize = 13.sp)
        }
        Button(
            onClick = onAdd,
            modifier = addModifier.weight(1f),
            shape = RoundedCornerShape(10.dp),
            colors = ButtonDefaults.buttonColors(containerColor = accent),
            enabled = addEnabled,
            contentPadding = PaddingValues(vertical = 10.dp, horizontal = 12.dp)
        ) {
            Icon(Icons.Outlined.Add, null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(L.settings.dialog.addServer, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
    }
}
