package ai.antigem.ui.teams

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ai.antigem.data.teams.TeamCore
import ai.antigem.i18n.L
import ai.antigem.ui.components.mergedIntoRow

/** New group chat: who is in it and who hosts it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GroupDialog(onDismiss: () -> Unit, onCreated: (String) -> Unit) {
    val members by TeamCore.members.collectAsState()
    var title by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf(emptySet<String>()) }
    var host by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(L.teams.team.newGroup) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text(L.teams.team.nameOptional) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                members.forEach { m ->
                    // TalkBack: one item (name, checked, checkbox); touch is as before
                    Row(Modifier.fillMaxWidth().toggleable(value = m.id in picked, role = Role.Checkbox) { picked = if (m.id in picked) picked - m.id else picked + m.id }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = m.id in picked, onCheckedChange = { picked = if (it) picked + m.id else picked - m.id }, modifier = Modifier.mergedIntoRow())
                        MemberFace(m, 26.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(m.name)
                    }
                }
                if (picked.size > 1) {
                    Text(L.teams.team.hostAnswersWhenNobodyIsNamed, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 10.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        members.filter { it.id in picked }.forEach { m -> FilterChip(selected = host == m.id, onClick = { host = m.id }, label = { Text(m.name) }) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                TeamCore.createGroup(title, members.filter { it.id in picked }.map { it.id }, host).onSuccess { onDismiss(); onCreated(it.id) }.onFailure { error = it.message }
            }) { Text(L.teams.team.create) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.teams.team.cancel) } }
    )
}
