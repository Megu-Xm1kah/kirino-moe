package ai.antigem.ui.drawer

import ai.antigem.data.preferences.DrawerSwipePrefs
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.a11yMinTouchTarget
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Unarchive
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The circle that replaces the harness mark on a row while selecting. */
@Composable
internal fun SelectionCheck(checked: Boolean) {
    val windowColors = LocalWindowColors.current
    Box(
        modifier = Modifier
            .size(18.dp)
            .clip(CircleShape)
            .background(if (checked) windowColors.primary else Color.Transparent)
            .border(
                width = 1.5.dp,
                color = if (checked) windowColors.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                shape = CircleShape
            ),
        contentAlignment = Alignment.Center
    ) {
        if (checked) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(13.dp)
            )
        }
    }
}

/** Replaces the drawer's brand row while selecting: exit, the count, and select all. */
@Composable
internal fun SelectionHeader(
    count: Int,
    selectAllCount: Int,
    allSelected: Boolean,
    onClose: () -> Unit,
    onSelectAll: () -> Unit
) {
    val windowColors = LocalWindowColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 2.dp, top = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .a11yMinTouchTarget(LocalTalkBackOn.current)
                .size(36.dp)
                .clip(CircleShape)
                .clickable(onClick = onClose),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = L.common.close,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                modifier = Modifier.size(19.dp)
            )
        }
        Text(
            text = L.drawer.chatHistoryDrawer.selectionCount(count),
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .weight(1f)
                .padding(start = 4.dp)
        )
        Text(
            text = if (allSelected) L.drawer.chatHistoryDrawer.deselectAll
            else L.drawer.chatHistoryDrawer.selectAllCount(selectAllCount),
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = windowColors.primary,
            modifier = Modifier
                .a11yMinTouchTarget(LocalTalkBackOn.current)
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onSelectAll)
                .padding(horizontal = 8.dp, vertical = 6.dp)
        )
    }
}

/** The bottom bar while selecting: the batch actions, each with a label. */
@Composable
internal fun SelectionActionRow(
    archivedView: Boolean,
    allPinned: Boolean,
    onDelete: () -> Unit,
    onArchive: () -> Unit,
    onPin: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SelectionAction(Icons.Default.Delete, L.common.delete, MaterialTheme.colorScheme.error, onDelete)
        SelectionAction(
            if (archivedView) Icons.Outlined.Unarchive else Icons.Outlined.Archive,
            if (archivedView) L.drawer.chatHistoryDrawer.unarchive else L.drawer.chatHistoryDrawer.archive,
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
            onArchive
        )
        SelectionAction(
            Icons.Outlined.PushPin,
            if (allPinned) L.drawer.chatHistoryDrawer.unpin else L.drawer.chatHistoryDrawer.pin,
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
            onPin
        )
    }
}

@Composable
private fun RowScope.SelectionAction(icon: ImageVector, label: String, tint: Color, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .weight(1f)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = tint
        )
    }
}

/** Confirms moving a selection to the Trash, naming what goes and what is kept. */
@Composable
internal fun BatchTrashDialog(
    chatCount: Int,
    subChatCount: Int,
    runningCount: Int,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val windowColors = LocalWindowColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.error.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(24.dp)
                )
            }
        },
        title = {
            Text(
                text = L.drawer.chatHistoryDrawer.moveToTrashTitle,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
        },
        text = {
            Column {
                Text(
                    text = L.drawer.chatHistoryDrawer.selectionSummary(chatCount, subChatCount),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 20.sp
                )
                if (runningCount > 0) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = L.drawer.chatHistoryDrawer.runningChatsKept(runningCount),
                        style = MaterialTheme.typography.bodyMedium,
                        color = windowColors.warning,
                        lineHeight = 20.sp
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = L.drawer.chatHistoryDrawer.moveToTrashBody,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    lineHeight = 17.sp
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                shape = RoundedCornerShape(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = L.drawer.chatHistoryDrawer.moveToTrash,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.5.sp
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shape = RoundedCornerShape(10.dp)) {
                Text(L.common.cancel, fontSize = 13.5.sp)
            }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(18.dp)
    )
}

/** Edits the drawer's swipe directions and their actions. */
@Composable
internal fun SwipeActionsDialog(
    config: DrawerSwipePrefs.Config,
    onRight: (Boolean, DrawerSwipePrefs.Action) -> Unit,
    onLeft: (Boolean, DrawerSwipePrefs.Action) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = L.drawer.chatHistoryDrawer.swipeActions,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
        },
        text = {
            Column {
                Text(
                    text = L.drawer.chatHistoryDrawer.swipeActionsHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 17.sp
                )
                Spacer(modifier = Modifier.height(14.dp))
                SwipeDirectionEditor(
                    title = L.drawer.chatHistoryDrawer.swipeRight,
                    enabled = config.rightEnabled,
                    action = config.rightAction,
                    onEnabled = { onRight(it, config.rightAction) },
                    onAction = { onRight(config.rightEnabled, it) }
                )
                Spacer(modifier = Modifier.height(12.dp))
                SwipeDirectionEditor(
                    title = L.drawer.chatHistoryDrawer.swipeLeft,
                    enabled = config.leftEnabled,
                    action = config.leftAction,
                    onEnabled = { onLeft(it, config.leftAction) },
                    onAction = { onLeft(config.leftEnabled, it) }
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(L.common.done, fontSize = 13.5.sp)
            }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(18.dp)
    )
}

@Composable
private fun SwipeDirectionEditor(
    title: String,
    enabled: Boolean,
    action: DrawerSwipePrefs.Action,
    onEnabled: (Boolean) -> Unit,
    onAction: (DrawerSwipePrefs.Action) -> Unit
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            Switch(checked = enabled, onCheckedChange = onEnabled)
        }
        if (enabled) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SwipeActionChip(L.drawer.chatHistoryDrawer.pin, action == DrawerSwipePrefs.Action.PIN) {
                    onAction(DrawerSwipePrefs.Action.PIN)
                }
                SwipeActionChip(L.drawer.chatHistoryDrawer.archive, action == DrawerSwipePrefs.Action.ARCHIVE) {
                    onAction(DrawerSwipePrefs.Action.ARCHIVE)
                }
                SwipeActionChip(L.drawer.chatHistoryDrawer.moveToTrash, action == DrawerSwipePrefs.Action.TRASH) {
                    onAction(DrawerSwipePrefs.Action.TRASH)
                }
            }
        }
    }
}

@Composable
private fun SwipeActionChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val windowColors = LocalWindowColors.current
    Text(
        text = label,
        fontSize = 11.5.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        color = if (selected) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) windowColors.primary.copy(alpha = 0.14f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp)
    )
}
