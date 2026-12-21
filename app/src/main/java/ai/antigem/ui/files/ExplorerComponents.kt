package ai.antigem.ui.files

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import ai.antigem.data.files.ExplorerEntry
import ai.antigem.data.files.FileExplorerApi
import ai.antigem.data.files.FileKind
import ai.antigem.data.files.FileKinds
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import ai.antigem.i18n.L
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription

// ---------------- formatting ----------------

internal fun formatModified(millis: Long): String {
    if (millis <= 0) return ""
    val now = Calendar.getInstance()
    val then = Calendar.getInstance().apply { timeInMillis = millis }
    val sameYear = now.get(Calendar.YEAR) == then.get(Calendar.YEAR)
    val sameDay = sameYear && now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)
    val pattern = when {
        sameDay -> "HH:mm"
        sameYear -> "MMM d, HH:mm"
        else -> "MMM d, yyyy"
    }
    // date patterns stay code; only "Today" is a text
    val shown = SimpleDateFormat(pattern, Locale.getDefault()).format(Date(millis))
    return if (sameDay) L.files.explorerComponents.todayTime(shown) else shown
}

internal fun entrySubtitle(e: ExplorerEntry): String = if (e.isDir) {
    val count = when {
        e.childCount > 1000 -> "1000+ items"
        e.childCount == 1 -> "1 item"
        e.childCount > 1 -> "${e.childCount} items"
        else -> L.files.explorerComponents.empty
    }
    listOf(count, formatModified(e.modTime)).filter { it.isNotBlank() }.joinToString("  ·  ")
} else {
    listOf(FileKinds.formatSize(e.size), formatModified(e.modTime)).filter { it.isNotBlank() }.joinToString("  ·  ")
}

/**
 * [entrySubtitle] remembered per entry: a row recomposes on every scroll frame and selection change, while its
 * date (two Calendars and a SimpleDateFormat) and item count stay the same.
 */
@Composable
internal fun rememberEntrySubtitle(e: ExplorerEntry): String = remember(e) { entrySubtitle(e) }

// ---------------- icon tile / thumbnail ----------------

@Composable
internal fun EntryIcon(entry: ExplorerEntry, size: Dp, thumbnails: Boolean, corner: Dp = 12.dp, fillParent: Boolean = false) {
    val folderColor = MaterialTheme.colorScheme.primary
    val kind = entry.kind
    val tint = FileKinds.color(kind, entry.name, folderColor)
    val shape = RoundedCornerShape(corner)
    val showThumb = thumbnails && kind == FileKind.IMAGE && !entry.name.endsWith(".svg", true)
    Box(
        modifier = (if (fillParent) Modifier.fillMaxSize() else Modifier.size(size))
            .clip(shape)
            .background(tint.copy(alpha = if (kind == FileKind.FOLDER) 0.16f else 0.13f)),
        contentAlignment = Alignment.Center
    ) {
        val fallback: @Composable () -> Unit = {
            Icon(
                imageVector = if (kind == FileKind.FOLDER && entry.childCount > 0) Icons.Outlined.Folder else FileKinds.icon(kind, entry.name),
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(size * 0.52f)
            )
        }
        if (showThumb) {
            val context = LocalContext.current
            // the phone tab's files are read here, not through the bridge; cloud files come from the remote
            // host through the cloud source (with its auth headers), never as local files
            val side = LocalExplorerSide.current
            val onPhone = side == ai.antigem.data.files.ExplorerSide.PHONE
            val onCloud = side == ai.antigem.data.files.ExplorerSide.CLOUD
            val model = remember(entry.path, entry.modTime, onCloud) {
                if (onCloud) {
                    val builder = ImageRequest.Builder(context).data(FileExplorerApi.cloud.rawUrl(entry.path)).size(256).crossfade(true)
                    FileExplorerApi.cloud.authHeaders().forEach { (k, v) -> builder.addHeader(k, v) }
                    builder.build()
                } else {
                    val src: Any = if (onPhone || FileExplorerApi.isLocallyReadable(entry.path)) File(entry.path) else FileExplorerApi.rawUrl(entry.path)
                    ImageRequest.Builder(context).data(src).size(256).crossfade(true).build()
                }
            }
            SubcomposeAsyncImage(
                model = model,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                loading = { fallback() },
                error = { fallback() },
                modifier = Modifier.fillMaxSize()
            )
        } else {
            fallback()
        }
        if (entry.symlink) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(2.dp)
                    .size(size * 0.36f)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Outlined.Link, contentDescription = L.files.explorerComponents.link, tint = tint, modifier = Modifier.size(size * 0.26f))
            }
        }
    }
}

@Composable
private fun SelectionMark(selected: Boolean) {
    val scale by animateFloatAsState(if (selected) 1f else 0.85f, label = "sel")
    if (selected) {
        Box(Modifier.size(24.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.Check, null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(16.dp * scale))
        }
    } else {
        Surface(shape = CircleShape, color = Color.Transparent, border = BorderStroke(1.6.dp, MaterialTheme.colorScheme.outline), modifier = Modifier.size(22.dp)) {}
    }
}

/** What TalkBack offers on a tap: Open, or (while selecting) Select / Deselect. */
private fun entryClickLabel(selecting: Boolean, selected: Boolean): String = when {
    !selecting -> L.common.open
    selected -> L.files.explorerComponents.deselect
    else -> L.files.explorerComponents.select
}

/** TalkBack: "Selected" / "Not selected" while selecting, "Cut" while the entry waits to be pasted. Semantics only. */
private fun Modifier.entryStateSemantics(selecting: Boolean, selected: Boolean, cut: Boolean): Modifier =
    if (!selecting && !cut) this else semantics {
        if (selecting) this.selected = selected
        if (cut) stateDescription = L.files.fileExplorer.cut
    }

// ---------------- list row ----------------

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun EntryRow(
    entry: ExplorerEntry,
    selected: Boolean,
    selecting: Boolean,
    thumbnails: Boolean,
    dimmed: Boolean,
    cut: Boolean,
    subtitleOverride: String? = null,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onMore: () -> Unit
) {
    val bg = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f) else Color.Transparent
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 1.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .combinedClickable(
                onClickLabel = entryClickLabel(selecting, selected),
                onLongClickLabel = if (selected) L.files.explorerComponents.deselect else L.files.explorerComponents.select,
                onClick = onClick,
                onLongClick = onLongClick
            )
            .entryStateSemantics(selecting, selected, cut)
            .padding(start = 10.dp, end = 2.dp, top = 8.dp, bottom = 8.dp)
            .alpha(if (dimmed || cut) 0.45f else if (entry.hidden) 0.7f else 1f),
        verticalAlignment = Alignment.CenterVertically
    ) {
        EntryIcon(entry, 42.dp, thumbnails)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                entry.name,
                fontSize = 15.sp,
                fontWeight = if (entry.isDir) FontWeight.SemiBold else FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                subtitleOverride ?: rememberEntrySubtitle(entry),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (selecting) {
            Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) { SelectionMark(selected) }
        } else {
            IconButton(onClick = onMore) {
                Icon(Icons.Outlined.MoreVert, contentDescription = L.files.explorerComponents.moreForName(entry.name), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

// ---------------- grid tile ----------------

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun EntryTile(
    entry: ExplorerEntry,
    selected: Boolean,
    selecting: Boolean,
    thumbnails: Boolean,
    dimmed: Boolean,
    cut: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceContainerLow,
        border = if (selected) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = Modifier
            .fillMaxWidth()
            .padding(4.dp)
            .clip(RoundedCornerShape(18.dp))
            .combinedClickable(
                onClickLabel = entryClickLabel(selecting, selected),
                onLongClickLabel = if (selected) L.files.explorerComponents.deselect else L.files.explorerComponents.select,
                onClick = onClick,
                onLongClick = onLongClick
            )
            .entryStateSemantics(selecting, selected, cut)
            .alpha(if (dimmed || cut) 0.45f else if (entry.hidden) 0.7f else 1f)
    ) {
        Box(Modifier.fillMaxWidth()) {
            // fill the cell: every tile is the same width, so icons and names line up whatever the name's length
            Column(Modifier.fillMaxWidth().padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                EntryIcon(entry, 64.dp, thumbnails, corner = 16.dp)
                Spacer(Modifier.height(8.dp))
                Text(
                    entry.name,
                    fontSize = 12.5.sp,
                    fontWeight = if (entry.isDir) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 2,
                    minLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    lineHeight = 15.sp,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    if (entry.isDir) rememberEntrySubtitle(entry).substringBefore("  ·") else FileKinds.formatSize(entry.size),
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            AnimatedVisibility(selecting, enter = fadeIn() + scaleIn(), exit = fadeOut() + scaleOut(), modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)) {
                SelectionMark(selected)
            }
        }
    }
}

// ---------------- breadcrumbs ----------------

internal data class Crumb(val label: String, val path: String, val icon: ImageVector? = null)

internal fun crumbsFor(path: String, home: String): List<Crumb> {
    val clean = path.trimEnd('/').ifBlank { "/" }
    val storage = listOf("/storage/emulated/0", "/sdcard").firstOrNull { clean == it || clean.startsWith("$it/") }
    val (root, rootPath) = when {
        home.isNotBlank() && (clean == home || clean.startsWith("$home/")) -> Crumb(L.common.home, home, Icons.Outlined.Home) to home
        storage != null -> Crumb(L.files.explorerComponents.internalStorage, storage, Icons.Outlined.PhoneAndroid) to storage
        else -> Crumb(L.common.root, "/", Icons.Outlined.Storage) to "/"
    }
    val rest = clean.removePrefix(rootPath).trim('/').split('/').filter { it.isNotBlank() }
    val crumbs = mutableListOf(root)
    var acc = rootPath.trimEnd('/')
    rest.forEach { seg ->
        acc = "$acc/$seg"
        crumbs += Crumb(seg, acc)
    }
    return crumbs
}

@Composable
internal fun BreadcrumbBar(
    crumbs: List<Crumb>,
    onPlaces: () -> Unit,
    onCrumb: (Crumb) -> Unit,
    onCopyPath: () -> Unit
) {
    val scroll = rememberScrollState()
    LaunchedEffect(crumbs) { scroll.animateScrollTo(scroll.maxValue) }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            onClick = onPlaces,
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
            modifier = Modifier.size(36.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.SdStorage, contentDescription = L.files.explorerComponents.places, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(19.dp))
            }
        }
        Spacer(Modifier.width(8.dp))
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier
                .weight(1f)
                .height(36.dp)
        ) {
            Row(
                Modifier
                    .horizontalScroll(scroll, overscrollEffect = ai.antigem.ui.components.rememberBouncyOverscrollEffect())
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                crumbs.forEachIndexed { i, c ->
                    val last = i == crumbs.lastIndex
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(9.dp))
                            .then(if (last) Modifier.background(MaterialTheme.colorScheme.surface) else Modifier)
                            .combinedClickableCompat(onClick = { onCrumb(c) }, onLongClick = onCopyPath, onLongClickLabel = L.files.explorerDialogs.copyPath)
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        c.icon?.let {
                            Icon(it, null, modifier = Modifier.size(15.dp), tint = if (last) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(5.dp))
                        }
                        Text(
                            c.label,
                            fontSize = 13.sp,
                            fontWeight = if (last) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (last) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                    if (!last) {
                        Icon(
                            Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                            null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.outline
                        )
                    }
                }
            }
        }
    }
}

// [onLongClickLabel]: what TalkBack calls the long press ("Copy path" instead of "long press")
@OptIn(ExperimentalFoundationApi::class)
internal fun Modifier.combinedClickableCompat(onClick: () -> Unit, onLongClick: () -> Unit, onLongClickLabel: String? = null): Modifier =
    this.combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = onLongClickLabel)

// ---------------- small pieces ----------------

@Composable
internal fun SectionLabel(text: String) {
    Text(
        text.uppercase(),
        fontSize = 11.sp,
        letterSpacing = 0.8.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 22.dp, top = 12.dp, bottom = 4.dp)
    )
}

@Composable
internal fun EmptyState(icon: ImageVector, title: String, body: String, action: (@Composable () -> Unit)? = null) {
    Column(
        Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            Modifier
                .size(84.dp)
                .clip(RoundedCornerShape(26.dp))
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp))
        }
        Spacer(Modifier.height(16.dp))
        Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(body, fontSize = 13.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (action != null) {
            Spacer(Modifier.height(18.dp))
            action()
        }
    }
}

/** A round icon + label button used in the action sheet's quick row. */
@Composable
internal fun QuickAction(icon: ImageVector, label: String, tint: Color = MaterialTheme.colorScheme.primary, onClick: () -> Unit) {
    Column(
        Modifier
            .width(68.dp)
            .clip(RoundedCornerShape(14.dp))
            .combinedClickableCompat(onClick = onClick, onLongClick = onClick)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(15.dp))
                .background(tint.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.height(6.dp))
        Text(label, fontSize = 11.5.sp, maxLines = 1, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
internal fun SheetRow(icon: ImageVector, title: String, subtitle: String? = null, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant, titleColor: Color = MaterialTheme.colorScheme.onSurface, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .combinedClickableCompat(onClick = onClick, onLongClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, color = titleColor, fontWeight = FontWeight.Medium)
            if (subtitle != null) Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ---------------- Twig-style tree ----------------

/** A quick place in the tree's collapsible roots bar: a phone folder, the bridge home or the Cloud workspace. */
internal data class TreeQuickRoot(val label: String, val side: ai.antigem.data.files.ExplorerSide, val path: String)

/** One rendered line of the tree: a folder/file row, an inline image grid, or a loading placeholder. */
private sealed interface TreeRow {
    val depth: Int
    data class Folder(val entry: ExplorerEntry, override val depth: Int) : TreeRow
    data class File(val entry: ExplorerEntry, override val depth: Int) : TreeRow
    data class Images(val entries: List<ExplorerEntry>, override val depth: Int) : TreeRow
    data class Loading(override val depth: Int) : TreeRow
}

/** Flattens the expanded folders under [entries] into tree rows: subfolders and non-image files first, images last. */
private fun flattenTree(
    entries: List<ExplorerEntry>,
    depth: Int,
    expanded: Map<String, List<ExplorerEntry>>,
    side: ai.antigem.data.files.ExplorerSide,
    loading: Set<String>
): List<TreeRow> {
    val out = mutableListOf<TreeRow>()
    val images = mutableListOf<ExplorerEntry>()
    for (e in entries) {
        if (!e.isDir && FileKinds.of(e.name) == FileKind.IMAGE) {
            images += e
            continue
        }
        if (e.isDir) {
            out += TreeRow.Folder(e, depth)
            val key = "${side.name}|${e.path}"
            val children = expanded[key]
            if (children != null) {
                out += if (key in loading) listOf(TreeRow.Loading(depth + 1)) else flattenTree(children, depth + 1, expanded, side, loading)
            }
        } else {
            out += TreeRow.File(e, depth)
        }
    }
    if (images.isNotEmpty()) out += TreeRow.Images(images, depth)
    return out
}

/** One compact tree line: expand chevron, icon, name + metadata, and the 1-tap quick checkmark on the right. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TreeEntryRow(
    entry: ExplorerEntry,
    depth: Int,
    expandedNow: Boolean,
    isSelected: Boolean,
    thumbnails: Boolean,
    onToggleExpand: () -> Unit,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    onQuickCheck: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = (depth * 14).dp)
            .clip(RoundedCornerShape(8.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongPress)
            .padding(start = 2.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (entry.isDir) {
            IconButton(onClick = onToggleExpand, modifier = Modifier.size(22.dp)) {
                Icon(
                    imageVector = if (expandedNow) Icons.Outlined.KeyboardArrowDown else Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                    contentDescription = if (expandedNow) L.common.close else L.common.open,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    modifier = Modifier.size(18.dp)
                )
            }
        } else {
            Spacer(Modifier.width(22.dp))
        }
        EntryIcon(entry, 22.dp, thumbnails = thumbnails, corner = 6.dp)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                entry.name,
                fontSize = 13.sp,
                fontWeight = if (entry.isDir) FontWeight.Medium else FontWeight.Normal,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                rememberEntrySubtitle(entry),
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.62f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        IconButton(onClick = onQuickCheck, modifier = Modifier.size(30.dp)) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = if (isSelected) L.common.selected else L.common.open,
                tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f),
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

/** A dense 4-column square thumbnail grid for the images of one folder in the tree. */
@Composable
private fun TreeImageGrid(
    images: List<ExplorerEntry>,
    depth: Int,
    selected: Set<String>,
    onQuickCheck: (ExplorerEntry) -> Unit,
    onPreview: (ExplorerEntry) -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(start = (depth * 14 + 22).dp, end = 2.dp, top = 2.dp, bottom = 6.dp)) {
        images.chunked(4).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                row.forEach { e ->
                    Box(
                        Modifier
                            .weight(1f)
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onPreview(e) }
                    ) {
                        EntryIcon(e, 64.dp, thumbnails = true, corner = 6.dp, fillParent = true)
                        Box(
                            Modifier
                                .align(Alignment.TopEnd)
                                .padding(2.dp)
                                .size(18.dp)
                                .clip(CircleShape)
                                .background(if (e.path in selected) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.45f))
                                .clickable { onQuickCheck(e) },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Rounded.Check,
                                contentDescription = if (e.path in selected) L.common.selected else L.common.open,
                                tint = Color.White,
                                modifier = Modifier.size(12.dp)
                            )
                        }
                    }
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

/**
 * The Twig-style tree: a collapsible quick-roots bar, then the current folder as an accented bordered container
 * whose subfolders expand inline (loaded on demand) and whose images show as a dense thumbnail grid.
 */
@Composable
internal fun ExplorerTreePane(
    modifier: Modifier,
    rootPath: String,
    rootEntries: List<ExplorerEntry>,
    expanded: Map<String, List<ExplorerEntry>>,
    loading: Set<String>,
    selected: Set<String>,
    thumbnails: Boolean,
    onToggleExpand: (ExplorerEntry) -> Unit,
    onOpenFolder: (ExplorerEntry) -> Unit,
    onOpenFile: (ExplorerEntry) -> Unit,
    onLongPress: (ExplorerEntry) -> Unit,
    onQuickCheck: (ExplorerEntry) -> Unit,
    onPreviewImage: (ExplorerEntry) -> Unit,
    quickRoots: List<TreeQuickRoot> = emptyList(),
    onPickQuickRoot: (TreeQuickRoot) -> Unit = {}
) {
    val side = LocalExplorerSide.current
    val rows = remember(rootEntries, expanded, loading) { flattenTree(rootEntries, 0, expanded, side, loading) }
    var rootsOpen by remember { mutableStateOf(true) }
    val folderName = rootPath.trimEnd('/').substringAfterLast('/').ifBlank { "/" }

    LazyColumn(modifier = modifier, contentPadding = PaddingValues(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 96.dp)) {
        if (quickRoots.isNotEmpty()) {
            item(key = "quick_roots") {
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { rootsOpen = !rootsOpen }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            if (rootsOpen) Icons.Outlined.KeyboardArrowDown else Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                            null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            L.files.explorerDialogs.places,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                        )
                    }
                    AnimatedVisibility(visible = rootsOpen) {
                        Column {
                            quickRoots.forEach { r ->
                                Row(
                                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onPickQuickRoot(r) }.padding(vertical = 6.dp, horizontal = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        when (r.side) {
                                            ai.antigem.data.files.ExplorerSide.PHONE -> Icons.Outlined.PhoneAndroid
                                            ai.antigem.data.files.ExplorerSide.CLOUD -> Icons.Filled.Cloud
                                            ai.antigem.data.files.ExplorerSide.BRIDGE -> Icons.Outlined.Computer
                                        },
                                        null,
                                        modifier = Modifier.size(15.dp),
                                        tint = if (r.side == ai.antigem.data.files.ExplorerSide.CLOUD) Color(0xFF38BDF8) else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(r.label, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                }
            }
        }
        // the current folder: accented, rounded, its children indented inside
        item(key = "tree_root") {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .border(BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)), RoundedCornerShape(8.dp))
                    .padding(vertical = 4.dp, horizontal = 2.dp)
            ) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.FolderOpen, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(folderName, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(rootPath, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f), maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                    }
                }
                HorizontalDivider(Modifier.padding(horizontal = 6.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))
                rows.forEach { row ->
                    when (row) {
                        is TreeRow.Folder -> TreeEntryRow(
                            entry = row.entry,
                            depth = row.depth,
                            expandedNow = expanded.containsKey("${side.name}|${row.entry.path}"),
                            isSelected = row.entry.path in selected,
                            thumbnails = thumbnails,
                            onToggleExpand = { onToggleExpand(row.entry) },
                            onClick = { if (expanded.containsKey("${side.name}|${row.entry.path}")) onToggleExpand(row.entry) else onOpenFolder(row.entry) },
                            onLongPress = { onLongPress(row.entry) },
                            onQuickCheck = { onQuickCheck(row.entry) }
                        )
                        is TreeRow.File -> TreeEntryRow(
                            entry = row.entry,
                            depth = row.depth,
                            expandedNow = false,
                            isSelected = row.entry.path in selected,
                            thumbnails = thumbnails,
                            onToggleExpand = {},
                            onClick = { onOpenFile(row.entry) },
                            onLongPress = { onLongPress(row.entry) },
                            onQuickCheck = { onQuickCheck(row.entry) }
                        )
                        is TreeRow.Images -> TreeImageGrid(row.entries, row.depth, selected, onQuickCheck, onPreviewImage)
                        is TreeRow.Loading -> {
                            Row(
                                Modifier.fillMaxWidth().padding(start = (row.depth * 14 + 28).dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                                Text(L.common.loading, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** One thumb-reachable action of the right rail: an icon with a tiny label underneath. */
@Composable
private fun RailAction(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 6.dp)
            .alpha(if (enabled) 1f else 0.35f),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(19.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(2.dp))
        Text(label, fontSize = 9.sp, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The compact vertical action rail on the right edge of the tree view. */
@Composable
internal fun ExplorerActionRail(
    enabled: Boolean,
    canRename: Boolean,
    onUp: () -> Unit,
    onSort: () -> Unit,
    onRefresh: () -> Unit,
    onNew: () -> Unit,
    onCopy: () -> Unit,
    onMove: () -> Unit,
    onCompress: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onSearch: () -> Unit,
    onShare: () -> Unit,
    onAskAgent: (() -> Unit)? = null
) {
    Column(
        Modifier
            .width(52.dp)
            .fillMaxHeight()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 4.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        RailAction(Icons.Outlined.ArrowUpward, L.common.back, enabled) { onUp() }
        RailAction(Icons.Outlined.Sort, L.files.fileExplorer.sortView, enabled) { onSort() }
        RailAction(Icons.Outlined.Refresh, L.common.refresh, enabled) { onRefresh() }
        RailAction(Icons.Outlined.NoteAdd, L.common.create, enabled) { onNew() }
        RailAction(Icons.Outlined.ContentCopy, L.common.copy, enabled) { onCopy() }
        RailAction(Icons.AutoMirrored.Outlined.DriveFileMove, L.files.fileExplorer.moveTo, enabled) { onMove() }
        RailAction(Icons.Outlined.FolderZip, L.files.fileExplorer.compressToZip, enabled) { onCompress() }
        RailAction(Icons.Outlined.DriveFileRenameOutline, L.common.rename, enabled && canRename) { onRename() }
        RailAction(Icons.Outlined.Delete, L.common.delete, enabled) { onDelete() }
        RailAction(Icons.Outlined.Search, L.common.search, enabled) { onSearch() }
        RailAction(Icons.Outlined.Share, L.common.share, enabled) { onShare() }
        if (onAskAgent != null) RailAction(Icons.Outlined.SmartToy, "Ask", enabled) { onAskAgent() }
    }
}
