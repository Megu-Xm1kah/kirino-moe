package ai.antigem.ui.components

import ai.antigem.ui.drawer.FocusMenu as DropdownMenu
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
import androidx.compose.material.icons.filled.Cloud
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
import ai.antigem.ui.drawer.FocusDialog as Dialog
import androidx.compose.ui.window.DialogProperties
import ai.antigem.data.daemon.ProjectItem
import ai.antigem.data.preferences.WorkspacePins
import ai.antigem.theme.LocalWindowColors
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
    /** Long-press → "New chats start here" (null restores the projects folder). */
    defaultProjectPath: String? = null,
    onSetDefaultProject: ((ProjectItem?) -> Unit)? = null,
    /** The + pill: browse a folder, then pin it to the row. */
    onAddFolder: ((String) -> Unit)? = null,
    initialFolderPath: String? = null,
    /** Extra items at the top of the list (the Antigravity cloud projects). */
    cloudSection: (androidx.compose.foundation.lazy.LazyListScope.() -> Unit)? = null,
    /** A cloud project is picked: no local choice shows as selected. */
    cloudSelected: Boolean = false,
    onDismiss: () -> Unit,
    /** Cloud workspace picker (Box/DSH): list [remoteWorkspaces] instead of the phone folders. */
    remoteBoxMode: Boolean = false,
    remoteWorkspaces: List<String> = emptyList(),
    isLoadingRemoteWorkspaces: Boolean = false
) {
    val windowColors = LocalWindowColors.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val parentPath = WorkspacePins.parent(context).absolutePath
    val defaultPath = defaultProjectPath ?: parentPath
    val defaultPill = WorkspacePins.label(context, defaultPath) to defaultPath
    var listVersion by remember { mutableIntStateOf(0) }
    val otherPills = remember(context, listVersion, defaultPath) {
        (listOf(parentPath) + WorkspacePins.pins(context))
            .distinct()
            .filter { it != defaultPath && (it == parentPath || java.io.File(it).isDirectory) }
            .map { WorkspacePins.label(context, it) to it }
    }
    var rootPath by remember { mutableStateOf(initialFolderPath ?: defaultPath) }
    val visibleRoot = rootPath.takeIf { it == defaultPath || otherPills.any { pill -> pill.second == it } } ?: defaultPath
    val workspaceFolders = remember(context, visibleRoot, listVersion, projects) {
        WorkspacePins.folders(context, visibleRoot)
    }
    val shortcutScroll = rememberLazyListState()
    LaunchedEffect(defaultPath) { shortcutScroll.scrollToItem(0) }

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
                                .background(if (remoteBoxMode) Color(0xFF38BDF8).copy(alpha = 0.14f) else windowColors.primary.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (remoteBoxMode) Icons.Filled.Cloud else Icons.Outlined.FolderSpecial,
                                contentDescription = null,
                                tint = if (remoteBoxMode) Color(0xFF38BDF8) else windowColors.primary,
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
                                text = when {
                                    remoteBoxMode && isLoadingRemoteWorkspaces && remoteWorkspaces.isEmpty() -> L.common.loading
                                    remoteBoxMode -> L.components.projectPickerBottom.availableWorkspaces(remoteWorkspaces.size)
                                    else -> L.components.projectPickerBottom.availableWorkspaces(workspaceFolders.size)
                                },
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
                            color = if (isSelected) windowColors.primary.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.32f),
                            border = BorderStroke(
                                1.5.dp,
                                if (isSelected) windowColors.primary.copy(alpha = 0.7f) else Color.Transparent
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
                                        .background(if (isSelected) windowColors.primary.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Public,
                                        contentDescription = null,
                                        tint = if (isSelected) windowColors.primary else MaterialTheme.colorScheme.onSurfaceVariant,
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
                                                color = windowColors.primary.copy(alpha = 0.2f)
                                            ) {
                                                Text(
                                                    text = L.common.active,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = windowColors.primary,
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
                                            .background(windowColors.primary),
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
                        val isSelected = if (compact) visibleRoot == path else !cloudSelected && activeProject?.path == path
                        val isDefault = defaultPath == path
                        var menuOpen by remember { mutableStateOf(false) }
                        val proj = ProjectItem(name = name, path = path, isCustom = false)
                        Box(if (compact) Modifier else Modifier.fillMaxWidth()) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (isSelected) windowColors.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.32f),
                                border = BorderStroke(1.dp, if (isSelected) windowColors.primary.copy(alpha = 0.7f) else Color.Transparent)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .then(if (compact) Modifier.widthIn(max = 220.dp) else Modifier.fillMaxWidth())
                                        .semantics { selected = isSelected }
                                        .combinedClickable(
                                            onClick = {
                                                if (compact) {
                                                    rootPath = path
                                                } else {
                                                    onSelectProject(proj)
                                                    onDismiss()
                                                }
                                            },
                                            onLongClick = { menuOpen = true }
                                        )
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Folder,
                                        contentDescription = null,
                                        tint = if (isSelected) windowColors.primary else MaterialTheme.colorScheme.primary,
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
                                if (onSetDefaultProject != null && !(isDefault && path == parentPath)) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                if (isDefault) L.components.projectPickerBottom.clearDefaultForNewChats
                                                else L.components.projectPickerBottom.defaultForNewChats
                                            )
                                        },
                                        onClick = {
                                            menuOpen = false
                                            onSetDefaultProject(if (isDefault || path == parentPath) null else proj)
                                            rootPath = if (isDefault) parentPath else path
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
                                            if (isDefault) onSetDefaultProject?.invoke(null)
                                            onHideProject?.invoke(proj)
                                            listVersion++
                                        }
                                    )
                                }
                            }
                        }
                    }

                    if (remoteBoxMode) {
                        // Cloud workspaces live on the Box: no phone folders, shortcuts or pinning here.
                        if (isLoadingRemoteWorkspaces && remoteWorkspaces.isEmpty()) {
                            item(key = "remote-loading") {
                                Box(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                                }
                            }
                        } else {
                            items(remoteWorkspaces, key = { "remote:$it" }) { dir ->
                                val isSelected = !cloudSelected && activeProject?.path == dir
                                val label = when {
                                    dir == "/data/workspace" -> "workspace"
                                    dir.startsWith("/data/workspace/") -> "workspace/" + dir.removePrefix("/data/workspace/")
                                    else -> dir
                                }
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (isSelected) windowColors.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.32f),
                                    border = BorderStroke(1.dp, if (isSelected) windowColors.primary.copy(alpha = 0.7f) else Color.Transparent),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .semantics { selected = isSelected }
                                        .clickable {
                                            onSelectProject(ProjectItem(name = dir.substringAfterLast('/').ifBlank { dir }, path = dir))
                                            onDismiss()
                                        }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Folder,
                                            contentDescription = null,
                                            tint = if (isSelected) windowColors.primary else MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = label,
                                            fontSize = 12.5.sp,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                    // The default leads the shortcut row, and the list shows the selected root.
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
                            item(key = "default:${defaultPill.second}") { workspaceChoice(defaultPill, true) }
                            if (otherPills.isNotEmpty() || onAddFolder != null) {
                                item(key = "default-divider") {
                                    Box(Modifier.height(36.dp), contentAlignment = Alignment.Center) {
                                        VerticalDivider(Modifier.height(22.dp))
                                    }
                                }
                            }
                            items(otherPills, key = { it.second }) { pill -> workspaceChoice(pill, true) }
                            if (onAddFolder != null) {
                                item {
                                    IconButton(
                                        onClick = { onAddFolder(visibleRoot) },
                                        modifier = Modifier.size(40.dp),
                                        colors = IconButtonDefaults.iconButtonColors(
                                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.32f)
                                        )
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Add,
                                            contentDescription = L.components.projectPickerBottom.addFolder,
                                            tint = windowColors.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                    items(workspaceFolders, key = { "folder:${it.second}" }) { folder ->
                        workspaceChoice(folder, false)
                    }
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))

                // Bottom Action: Clone a public git repository into home (phone storage only)
                if (onCloneRepo != null && !remoteBoxMode) {
                    OutlinedButton(
                        onClick = {
                            onDismiss()
                            onCloneRepo()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, windowColors.primary.copy(alpha = 0.6f))
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CloudDownload,
                            contentDescription = null,
                            tint = windowColors.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = L.components.projectPickerBottom.useGitRepository,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = windowColors.primary
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }

                // Bottom Action: Add / Browse Folder in File Manager (phone storage only)
                if (!remoteBoxMode) {
                Button(
                    onClick = {
                        onDismiss()
                        onBrowseFolder()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = windowColors.primary)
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
}
