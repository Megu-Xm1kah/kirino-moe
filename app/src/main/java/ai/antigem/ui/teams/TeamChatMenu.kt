package ai.antigem.ui.teams

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.teams.TeamCore
import ai.antigem.domain.model.Conversation
import ai.antigem.ui.chat.ChatViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import ai.antigem.i18n.L

/** A chat handed to a member from the chat's ⋮ menu (docs/teams/03-conversations.md § DMs). */
object TeamChatMenu {
    data class Action(val adopt: Boolean, val conv: Conversation, val task: Boolean = false)
    val action = MutableStateFlow<Action?>(null)
}

/** The Teams items of a chat's ⋮ menu: "Continue with a member…" and "Make this chat a member's…". */
@Composable
fun TeamChatMenuItems(conv: Conversation, onClose: () -> Unit) {
    val members by TeamCore.members.collectAsState()
    if (!TeamCore.attached || members.isEmpty() || conv.readOnly) return
    val owner = TeamCore.memberOfChat(conv.id)
    if (owner != null) {
        // a member's chat: continue it in a fresh chat that starts with a summary (docs/teams/02-runtime.md § Fresh chats)
        HorizontalDivider(modifier = Modifier, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
        DropdownMenuItem(
            text = { Text(L.teams.teamChatMenu.startFreshNow, fontSize = 13.5.sp) },
            leadingIcon = { Icon(Icons.Outlined.Groups, contentDescription = null, modifier = Modifier.size(18.dp)) },
            onClick = {
                onClose()
                if (TeamCore.startFreshNext(conv.id)) ai.antigem.ui.components.AppToastHelper.showToast(
                    L.teams.teamChatMenu.yourNextMessageContinuesInA, ai.antigem.ui.components.ChatToastType.INFO)
            }
        )
        return
    }
    HorizontalDivider(modifier = Modifier, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
    DropdownMenuItem(
        text = { Text(L.teams.teamChatMenu.continueWithAMember, fontSize = 13.5.sp) },
        leadingIcon = { Icon(Icons.Outlined.Groups, contentDescription = null, modifier = Modifier.size(18.dp)) },
        onClick = { onClose(); TeamChatMenu.action.value = TeamChatMenu.Action(adopt = false, conv = conv) }
    )
    DropdownMenuItem(
        text = { Text(L.teams.teamChatMenu.giveAsTask, fontSize = 13.5.sp) },
        leadingIcon = { Icon(Icons.Outlined.Groups, contentDescription = null, modifier = Modifier.size(18.dp)) },
        onClick = { onClose(); TeamChatMenu.action.value = TeamChatMenu.Action(adopt = false, conv = conv, task = true) }
    )
    if (members.any { it.agentKindOrNull == conv.agent }) DropdownMenuItem(
        text = { Text(L.teams.teamChatMenu.makeThisChatAMembers, fontSize = 13.5.sp) },
        leadingIcon = { Icon(Icons.Outlined.PersonAdd, contentDescription = null, modifier = Modifier.size(18.dp)) },
        onClick = { onClose(); TeamChatMenu.action.value = TeamChatMenu.Action(adopt = true, conv = conv) }
    )
}

/** The member picker those items open (lives on the chat screen: the menu itself closes first). */
@Composable
fun TeamChatMenuDialogs(vm: ChatViewModel) {
    val action by TeamChatMenu.action.collectAsState()
    val a = action ?: return
    if (a.task) {
        val msgs = if (vm.currentConversation.value?.id == a.conv.id) vm.messages.value else emptyList()
        val tail = remember(a) { ai.antigem.data.teams.run.FreshChats.transcriptOf(msgs, maxChars = 6_000) }
        NewTaskDialog(presetBrief = L.teams.teamChatMenu.takeOverTheWorkOfMy(a.conv.title.take(60), tail),
            onDismiss = { TeamChatMenu.action.value = null }, onCreated = { TeamsNav.openTask(it) })
        return
    }
    val members by TeamCore.members.collectAsState()
    val choices = if (a.adopt) members.filter { it.agentKindOrNull == a.conv.agent } else members
    MemberPickDialog(choices, onDismiss = { TeamChatMenu.action.value = null }) { m ->
        TeamChatMenu.action.value = null
        if (a.adopt) {
            TeamCore.adoptChat(a.conv.id, m.id)
                .onSuccess { ai.antigem.ui.components.AppToastHelper.showToast(L.teams.teamChatMenu.thisChatIsNowNameS(m.name), ai.antigem.ui.components.ChatToastType.INFO) }
                .onFailure { ai.antigem.ui.components.AppToastHelper.showToast(it.message ?: L.teams.teamChatMenu.couldNotHandOverTheChat, ai.antigem.ui.components.ChatToastType.ERROR) }
        } else {
            val msgs = if (vm.currentConversation.value?.id == a.conv.id) vm.messages.value else emptyList()
            TeamCore.continueWith(m.id, a.conv, msgs)
        }
    }
}
