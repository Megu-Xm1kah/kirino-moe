package ai.antigem.ui.models

import ai.antigem.i18n.L
import ai.antigem.data.agent.ModelProfile
import ai.antigem.domain.model.AgentKind
import ai.antigem.ui.drawer.FocusMenu
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
internal fun ModelDefaults(kind: AgentKind, id: String, modes: List<String>, efforts: List<String>,
                           effortNames: Map<String, String> = emptyMap(),
                           newChat: ((ModelProfile) -> Unit)? = null): ModelProfile {
    val context = LocalContext.current
    var profile by remember(kind, id) { mutableStateOf(ModelProfile.read(context, kind, id)) }
    var menu by remember(kind, id) { mutableStateOf("") }
    val mode = profile.mode
    val effort = profile.effort?.takeIf { it in efforts }
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (field in listOf("mode", "effort")) {
            val options = if (field == "mode") modes else efforts
            if (options.isEmpty()) continue
            val value = if (field == "mode") mode else effort
            val label = if (field == "mode") L.chat.profile.mode else L.chat.profile.effort
            Box(Modifier.weight(1f, fill = false)) {
                TextButton(onClick = { menu = field }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    val display = if (field == "effort") value?.let { effortNames[it] ?: it } ?: L.common.auto
                        else value ?: L.chat.profile.keep
                    Text("$label · $display ▾", maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelMedium)
                }
                if (menu == field) FocusMenu(expanded = true, onDismissRequest = { menu = "" }) {
                    val resets: List<String?> = if (field == "mode") listOf(null, "") else listOf(null)
                    for (choice in (resets + options).distinct()) {
                        val name = when (choice) {
                            null -> L.common.auto
                            "" -> L.chat.profile.keep
                            else -> effortNames[choice] ?: choice
                        }
                        DropdownMenuItem(text = { Text(name) }, onClick = {
                            ModelProfile.save(context, kind, id, field, choice)
                            profile = ModelProfile.read(context, kind, id)
                            menu = ""
                        })
                    }
                }
            }
        }
        if (mode == "notools" && newChat != null) TextButton(onClick = { newChat(ModelProfile(mode, effort)) }) {
            Text(L.chat.screen.newChat, style = MaterialTheme.typography.labelMedium)
        }
    }
    return ModelProfile(mode, effort)
}
