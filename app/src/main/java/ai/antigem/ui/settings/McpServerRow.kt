package ai.antigem.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.i18n.L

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
