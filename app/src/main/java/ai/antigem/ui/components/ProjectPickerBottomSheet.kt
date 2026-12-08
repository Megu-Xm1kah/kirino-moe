package ai.antigem.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.FolderSpecial
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import ai.antigem.data.daemon.ProjectItem
import ai.antigem.data.preferences.WorkspacePins
import ai.antigem.theme.ClaudeTerracotta
import ai.antigem.i18n.L

@Composable
fun ProjectPickerDialog(
    projects: List<ProjectItem>,
    activeProject: ProjectItem?,
    onSelectProject: (ProjectItem?) -> Unit,
    onBrowseFolder: () -> Unit,
    onCloneRepo: (() -> Unit)? = null,
    onRefresh: (() -> Unit)? = null,
    /** Long-press a workspace: it leaves the list, the folder itself stays on disk. */
    onHideProject: ((ProjectItem) -> Unit)? = null,
    /** Long-press → "New chats start here" (null: none, the picker asks). */
    defaultProjectPath: String? = null,
    onSetDefaultProject: ((ProjectItem?) -> Unit)? = null,
    /** The + pill: browse a folder, then pin it to the row. */
    onAddFolder: (() -> Unit)? = null,
    /** Extra items at the top of the list (the Antigravity cloud projects). */
    cloudSection: (androidx.compose.foundation.lazy.LazyListScope.() -> Unit)? = null,
    /** A cloud project is picked: no local choice shows as selected. */
    cloudSelected: Boolean = false,
    onDismiss: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val parentPath = WorkspacePins.parent(context).absolutePath
    var listVersion by remember { mutableIntStateOf(0) }
    val pills = remember(context, listVersion, projects) { WorkspacePins.list(context) }
    val defaultPill = pills.firstOrNull { it.second == defaultProjectPath }
        ?: projects.firstOrNull { it.path == defaultProjectPath }?.let { it.name to it.path }
    val otherPills = pills.filterNot { it.second == defaultProjectPath }
    val workspaceFolders = remember(pills, parentPath) {
        pills.filter { (_, path) -> path == parentPath || java.io.File(path).parent == parentPath }
            .sortedWith(compareBy({ it.second != parentPath }, { it.first.lowercase() }))
    }
    val shortcutScroll = rememberLazyListState()
    LaunchedEffect(defaultProjectPath) { shortcutScroll.scrollToItem(0) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        val currentOnDismiss by rememberUpdatedState(onDismiss)
        Box(
            modifier = Modifier
                .fillMaxSize()
                // a tap outside the card closes it. A raw tap, not clickable: TalkBack would get one big unlabeled
                // button over the screen (Back closes the dialog for it)
                .pointerInput(Unit) { detectTapGestures { currentOnDismiss() } },
            contentAlignment = Alignment.Center
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)),
                modifier = Modifier
                    .widthIn(max = 400.dp)
                    .fillMaxWidth(0.90f)
                    .fillMaxHeight(0.72f)
                    // consume taps on the dialog itself (a raw tap: a clickable made the whole card one TalkBack
                    // item whose double-tap did nothing)
                    .pointerInput(Unit) { detectTapGestures { } }
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(18.dp)
                ) {
                    // Header Row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(ClaudeTerracotta.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.FolderSpecial,
                                contentDescription = null,
                                tint = ClaudeTerracotta,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = L.components.projectPickerBottom.selectWorkspace,
                                fontSize = 16.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.semantics { heading() }
                            )
                            Text(
                                text = L.components.projectPickerBottom.availableWorkspaces(pills.size),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (onRefresh != null) {
                            IconButton(
                                onClick = {
                                    listVersion++
                                    onRefresh()
                                },
                                modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(32.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = L.common.refresh,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                        }
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = L.common.close,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // List of Workspaces / Projects
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    cloudSection?.invoke(this)
                    // Option 1: General / No Workspace
                    item {
                        val isSelected = !cloudSelected && (activeProject == null || activeProject.path.isBlank())
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (isSelected) ClaudeTerracotta.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.32f),
                            border = BorderStroke(
                                1.5.dp,
                                if (isSelected) ClaudeTerracotta.copy(alpha = 0.7f) else Color.Transparent
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                // TalkBack: "Selected" / "Not selected"
                                .semantics { this.selected = isSelected }
                                .clickable {
                                    onSelectProject(null)
                                    onDismiss()
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(if (isSelected) ClaudeTerracotta.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Public,
                                        contentDescription = null,
                                        tint = if (isSelected) ClaudeTerracotta else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = L.components.projectPickerBottom.generalNoWorkspace,
                                            fontSize = 13.5.sp,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        if (isSelected) {
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = ClaudeTerracotta.copy(alpha = 0.2f)
                                            ) {
                                                Text(
                                                    text = L.common.active,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = ClaudeTerracotta,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        text = L.components.projectPickerBottom.chatWithoutAttachingToADirectory,
                                        fontSize = 11.5.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
                                    )
                                }
                                if (isSelected) {
                                    Box(
                                        modifier = Modifier
                                            .size(24.dp)
                                            .clip(CircleShape)
                                            .background(ClaudeTerracotta),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Check,
                                            // the row already says "Selected"
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    val workspaceChoice: @Composable (Pair<String, String>, Boolean) -> Unit = { pill, compact ->
                        val (name, path) = pill
                        val isSelected = !cloudSelected && activeProject?.path == path
                        val isDefault = defaultProjectPath == path
                        var menuOpen by remember { mutableStateOf(false) }
                        val proj = ProjectItem(name = name, path = path, isCustom = false)
                        Box(if (compact) Modifier else Modifier.fillMaxWidth()) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (isSelected) ClaudeTerracotta.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.32f),
                                border = BorderStroke(1.dp, if (isSelected) ClaudeTerracotta.copy(alpha = 0.7f) else Color.Transparent)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .then(if (compact) Modifier.widthIn(max = 220.dp) else Modifier.fillMaxWidth())
                                        .semantics { selected = isSelected }
                                        .combinedClickable(
                                            onClick = {
                                                onSelectProject(proj)
                                                onDismiss()
                                            },
                                            onLongClick = { menuOpen = true }
                                        )
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Folder,
                                        contentDescription = null,
                                        tint = if (isSelected) ClaudeTerracotta else MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = if (compact) name.substringAfterLast('/').ifEmpty { "~" } else name,
                                        fontSize = 12.5.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = !compact)
                                    )
                                    if (isDefault) {
                                        Spacer(Modifier.width(8.dp))
                                        Text(L.common.default, style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                if (onSetDefaultProject != null) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                if (isDefault) L.components.projectPickerBottom.clearDefaultForNewChats
                                                else L.components.projectPickerBottom.defaultForNewChats
                                            )
                                        },
                                        onClick = {
                                            menuOpen = false
                                            onSetDefaultProject(if (isDefault) null else proj)
                                        }
                                    )
                                }
                                if (path != parentPath) {
                                    val pinned = WorkspacePins.isPinned(context, path)
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                if (pinned) L.components.projectPickerBottom.unpinFromProjects
                                                else L.components.projectPickerBottom.pinToProjects
                                            )
                                        },
                                        onClick = {
                                            menuOpen = false
                                            if (pinned) WorkspacePins.unpin(context, path)
                                            else WorkspacePins.pin(context, path)
                                            listVersion++
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(L.components.projectPickerBottom.removeFromTheList) },
                                        onClick = {
                                            menuOpen = false
                                            WorkspacePins.hide(context, path)
                                            if (defaultProjectPath == path) onSetDefaultProject?.invoke(null)
                                            onHideProject?.invoke(proj)
                                            listVersion++
                                        }
                                    )
                                }
                            }
                        }
                    }

                    // The default leads the shortcut row. The full list below always starts at ~/projects.
                    item {
                        Text(
                            text = L.components.projectPickerBottom.projects,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp)
                        )
                        LazyRow(
                            state = shortcutScroll,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            defaultPill?.let { pill ->
                                item(key = "default:${pill.second}") { workspaceChoice(pill, true) }
                                if (otherPills.isNotEmpty() || onAddFolder != null) {
                                    item(key = "default-divider") {
                                        Box(Modifier.height(36.dp), contentAlignment = Alignment.Center) {
                                            VerticalDivider(Modifier.height(22.dp))
                                        }
                                    }
                                }
                            }
                            items(otherPills, key = { it.second }) { pill -> workspaceChoice(pill, true) }
                            if (onAddFolder != null) {
                                item {
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.32f)
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .clickable { onAddFolder() }
                                                .padding(horizontal = 12.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Add,
                                                contentDescription = null,
                                                tint = ClaudeTerracotta,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = L.components.projectPickerBottom.addFolder,
                                                fontSize = 12.5.sp,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    items(workspaceFolders, key = { "folder:${it.second}" }) { folder ->
                        workspaceChoice(folder, false)
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))

                // Bottom Action: Clone a public git repository into home
                if (onCloneRepo != null) {
                    OutlinedButton(
                        onClick = {
                            onDismiss()
                            onCloneRepo()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, ClaudeTerracotta.copy(alpha = 0.6f))
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CloudDownload,
                            contentDescription = null,
                            tint = ClaudeTerracotta,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = L.components.projectPickerBottom.useGitRepository,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = ClaudeTerracotta
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }

                // Bottom Action: Add / Browse Folder in File Manager
                Button(
                    onClick = {
                        onDismiss()
                        onBrowseFolder()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = ClaudeTerracotta)
                ) {
                    Icon(
                        imageVector = Icons.Default.FolderOpen,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = L.components.projectPickerBottom.browseOrOpenOtherFolder,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                }
            }
        }
    }
}
