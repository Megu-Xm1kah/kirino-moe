package ai.antigem.ui.drawer

import ai.antigem.data.preferences.TrashedChats
import ai.antigem.domain.model.AgentKind
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import ai.antigem.ui.agents.AgentMark
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.a11yMinTouchTarget
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Restore
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The Trash: deleted chats stay here, with their agent data intact, for [TrashedChats.KEEP_MS]. */
@Composable
internal fun TrashDrawerContent(
    entries: List<TrashedChats.Entry>,
    onRestore: (TrashedChats.Entry) -> Unit,
    onDeleteForever: (TrashedChats.Entry) -> Unit,
    onEmptyTrash: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val windowColors = LocalWindowColors.current
    var deleteTarget by remember { mutableStateOf<TrashedChats.Entry?>(null) }
    var confirmEmpty by remember { mutableStateOf(false) }

    LazyColumn(modifier = modifier.fillMaxSize()) {
        item(key = "trash_banner") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = null,
                    tint = windowColors.primary,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = L.drawer.chatHistoryDrawer.trashCount(entries.size),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = windowColors.primary,
                    modifier = Modifier.weight(1f)
                )
                if (entries.isNotEmpty()) {
                    Text(
                        text = L.drawer.chatHistoryDrawer.emptyTrash,
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.9f),
                        modifier = Modifier
                            .a11yMinTouchTarget(LocalTalkBackOn.current)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { confirmEmpty = true }
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                    Spacer(modifier = Modifier.width(2.dp))
                }
                Text(
                    text = L.drawer.chatHistoryDrawer.backToChats,
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    modifier = Modifier
                        .a11yMinTouchTarget(LocalTalkBackOn.current)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onBack)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }

        if (entries.isEmpty()) {
            item(key = "trash_empty") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 40.dp, start = 24.dp, end = 24.dp),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Text(
                        text = L.drawer.chatHistoryDrawer.trashEmpty,
                        textAlign = TextAlign.Center,
                        fontSize = 13.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                    )
                }
            }
        }

        items(entries, key = { it.id }) { entry ->
            TrashRow(
                entry = entry,
                onRestore = { onRestore(entry) },
                onDeleteForever = { deleteTarget = entry }
            )
        }
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = {
                Text(
                    text = L.drawer.chatHistoryDrawer.deleteForeverTitle,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
            },
            text = {
                Text(
                    text = L.drawer.chatHistoryDrawer.deleteForeverBody(target.title),
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        deleteTarget = null
                        onDeleteForever(target)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(L.drawer.chatHistoryDrawer.deleteForever, fontSize = 13.sp)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text(L.common.cancel, fontSize = 13.sp)
                }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(18.dp)
        )
    }

    if (confirmEmpty) {
        AlertDialog(
            onDismissRequest = { confirmEmpty = false },
            title = {
                Text(
                    text = L.drawer.chatHistoryDrawer.emptyTrashTitle,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
            },
            text = {
                Text(
                    text = L.drawer.chatHistoryDrawer.emptyTrashBody,
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmEmpty = false
                        onEmptyTrash()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(L.drawer.chatHistoryDrawer.emptyTrash, fontSize = 13.sp)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmEmpty = false }) {
                    Text(L.common.cancel, fontSize = 13.sp)
                }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(18.dp)
        )
    }
}

@Composable
private fun TrashRow(
    entry: TrashedChats.Entry,
    onRestore: () -> Unit,
    onDeleteForever: () -> Unit
) {
    val agent = remember(entry.agent) { AgentKind.entries.firstOrNull { it.name == entry.agent } }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (agent != null) {
            AgentMark(agent, size = 18.dp)
        } else {
            Icon(
                imageVector = Icons.Outlined.Archive,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entry.title.ifBlank { L.drawer.chatHistoryDrawer.thisConversation },
                fontSize = 13.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = L.drawer.chatHistoryDrawer.deletedAgo(formatRelativeTime(entry.deletedAt)),
                fontSize = 10.5.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
            )
        }
        Box(
            modifier = Modifier
                .a11yMinTouchTarget(LocalTalkBackOn.current)
                .size(36.dp)
                .clip(CircleShape)
                .clickable(onClick = onRestore),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Outlined.Restore,
                contentDescription = L.drawer.chatHistoryDrawer.restore,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(17.dp)
            )
        }
        Box(
            modifier = Modifier
                .a11yMinTouchTarget(LocalTalkBackOn.current)
                .size(36.dp)
                .clip(CircleShape)
                .clickable(onClick = onDeleteForever),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Delete,
                contentDescription = L.drawer.chatHistoryDrawer.deleteForever,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(17.dp)
            )
        }
    }
}
