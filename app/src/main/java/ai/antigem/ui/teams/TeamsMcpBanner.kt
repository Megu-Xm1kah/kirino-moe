package ai.antigem.ui.teams

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.teams.TeamCore
import ai.antigem.data.teams.health.MemberHealth
import ai.antigem.i18n.L

/**
 * The room's one-line setup hint: a member whose harness has no Teams MCP grant cannot see colleagues or take tasks.
 * Compact and non-blocking (the chat keeps working); Enable answers the same question the Needs item asks.
 */
@Composable
fun TeamsMcpBanner(chatId: String) {
    val version by TeamCore.version.collectAsState()
    // company is read for the grant itself: saving it does not bump version
    val company by TeamCore.company.collectAsState()
    val chat = remember(chatId, version) { TeamCore.chat(chatId) } ?: return
    val used = remember(chat, version) { chat.memberIds.mapNotNull { TeamCore.member(it)?.agentKindOrNull }.distinct() }
    val missing = remember(used, company) { TeamCore.memberHarnesses.filter { it in used && !TeamCore.teamMcpEnabled(it) } }
    var hidden by rememberSaveable(chatId) { mutableStateOf(false) }
    if (missing.isEmpty() || hidden) return
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        for (agent in missing) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    Modifier.padding(start = 10.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Outlined.Groups, contentDescription = null, modifier = Modifier.size(15.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        L.teams.mcpBanner.needs(MemberHealth.agentName(agent)),
                        fontSize = 11.5.sp, maxLines = 1,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                    )
                    TextButton(onClick = { TeamCore.setTeamMcpEnabled(agent, true) }) {
                        Text(L.teams.mcpBanner.enable, fontSize = 11.5.sp)
                    }
                    IconButton(onClick = { hidden = true }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Outlined.Close, contentDescription = L.teams.mcpBanner.hide, modifier = Modifier.size(14.dp))
                    }
                }
            }
        }
    }
}
