package ai.antigem.ui.settings

import ai.antigem.i18n.L
import ai.antigem.ui.agents.AgentApprovalPanel
import ai.antigem.ui.agents.agyApprovalItems
import ai.antigem.ui.chat.PendingToolApproval
import ai.antigem.ui.components.mergedIntoRow
import ai.antigem.ui.components.toggleRowSemantics
import ai.antigem.ui.settings.search.SearchableSetting
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun CommandsSubScreen(
    pending: List<PendingToolApproval>,
    reply: (PendingToolApproval, Boolean) -> Unit,
    skipPermissions: Boolean = false,
    onSetSkipPermissions: (Boolean) -> Unit = {},
    skipPermissionsSupported: Boolean = true
) {
    val toggle = if (skipPermissionsSupported) onSetSkipPermissions else null
    val checked = skipPermissionsSupported && skipPermissions
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SearchableSetting(
            SettingsSection.COMMANDS, L.settings.dialog.agyAutoApprove,
            hint = L.settings.dialog.agyAutoApproveHint,
            keywords = "AGY auto approve permissions skip dangerous tools"
        ) {
            Row(
                Modifier.fillMaxWidth().toggleRowSemantics(checked, toggle, enabled = skipPermissionsSupported),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(L.settings.dialog.agyAutoApprove, style = MaterialTheme.typography.titleMedium)
                    Text(L.settings.dialog.agyAutoApproveHint, style = MaterialTheme.typography.bodyMedium)
                    if (!skipPermissionsSupported) {
                        Text(L.settings.dialog.agyAutoApproveUnavailable, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = checked,
                    onCheckedChange = toggle,
                    enabled = skipPermissionsSupported,
                    modifier = Modifier.mergedIntoRow()
                )
            }
        }
        SearchableSetting(
            SettingsSection.COMMANDS, L.settings.dialog.acpRequests,
            hint = L.settings.dialog.acpPermissionsHint, keywords = "ACP allow once deny command file"
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(L.settings.dialog.acpRequests, style = MaterialTheme.typography.titleMedium)
                Text(L.settings.dialog.acpPermissionsHint, style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (pending.isEmpty()) {
            Text(L.settings.dialog.acpNoRequests)
        } else {
            AgentApprovalPanel(items = agyApprovalItems(pending, reply))
        }
    }
}
