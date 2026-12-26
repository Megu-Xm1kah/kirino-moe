package ai.antigem.ui.files

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.DataObject
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.FontDownload
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import ai.antigem.data.clipboard.SafeClipboard
import ai.antigem.data.files.ExplorerEntry
import ai.antigem.data.files.ExplorerSide
import ai.antigem.data.files.ExplorerSource
import ai.antigem.data.files.ExplorerStat
import ai.antigem.data.files.FileExplorerApi
import ai.antigem.data.files.FileKind
import ai.antigem.data.files.FileKinds
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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

// ---------------- Twig-style pure state & formatting helpers ----------------

/** Toggles the single open inline properties panel path: closes if already open, opens otherwise. */
internal fun toggleInlinePropertiesPath(current: String?, target: String): String? {
    if (target.isBlank()) return null
    return if (current == target) null else target
}

/** Formats an exact byte count with thousands separators, e.g. `1,731 bytes` or `1 byte`. */
internal fun formatExactBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    val grouped = NumberFormat.getIntegerInstance(Locale.US).format(safe)
    return if (safe == 1L) "$grouped byte" else "$grouped bytes"
}

/** Formats human size alongside exact bytes, e.g. `1.7 KB (1,731 bytes)`. */
internal fun formatSizeWithExactBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return if (safe < 1024L) {
        formatExactBytes(safe)
    } else {
        "${FileKinds.formatSize(safe)} (${formatExactBytes(safe)})"
    }
}

/** Formats a folder's child counts concisely, e.g. `2 folders, 3 files` or `Empty`. */
internal fun formatFolderContains(dirs: Int, files: Int, partial: Boolean = false): String {
    val d = dirs.coerceAtLeast(0)
    val f = files.coerceAtLeast(0)
    if (d == 0 && f == 0) return if (partial) "Empty (partial)" else "Empty"
    val parts = buildList {
        if (d > 0) add(if (d == 1) "1 folder" else "$d folders")
        if (f > 0) add(if (f == 1) "1 file" else "$f files")
    }
    return parts.joinToString(", ") + if (partial) " (partial)" else ""
}

/**
 * Fallback 10-character POSIX permission string from [java.io.File] owner flags when full POSIX
 * attributes are unavailable (e.g. `drwx------` or `-rw-------`).
 */
internal fun formatUnixPermissions(
    canRead: Boolean,
    canWrite: Boolean,
    canExecute: Boolean,
    isDir: Boolean
): String {
    val prefix = if (isDir) 'd' else '-'
    val r = if (canRead) 'r' else '-'
    val w = if (canWrite) 'w' else '-'
    val x = if (canExecute) 'x' else '-'
    return "$prefix$r$w$x------"
}

/** Computes a 4-digit octal permission string from a POSIX permission set, e.g. `0755`. */
internal fun formatPosixOctal(perms: Set<PosixFilePermission>): String {
    var owner = 0
    var group = 0
    var other = 0
    if (PosixFilePermission.OWNER_READ in perms) owner += 4
    if (PosixFilePermission.OWNER_WRITE in perms) owner += 2
    if (PosixFilePermission.OWNER_EXECUTE in perms) owner += 1
    if (PosixFilePermission.GROUP_READ in perms) group += 4
    if (PosixFilePermission.GROUP_WRITE in perms) group += 2
    if (PosixFilePermission.GROUP_EXECUTE in perms) group += 1
    if (PosixFilePermission.OTHERS_READ in perms) other += 4
    if (PosixFilePermission.OTHERS_WRITE in perms) other += 2
    if (PosixFilePermission.OTHERS_EXECUTE in perms) other += 1
    return "0$owner$group$other"
}

// ---------------- icon tile / thumbnail ----------------

private val TwigDocBlue = Color(0xFF4C9AFF)
private val TwigCodeLavender = Color(0xFFA78BFA)
private val TwigCodeCyan = Color(0xFF38BDF8)
private val TwigArchiveOrange = Color(0xFFFB923C)
private val TwigExecGreen = Color(0xFF3DDC84)
private val TwigImagePink = Color(0xFFF472B6)
private val TwigVideoRed = Color(0xFFF87171)
private val TwigAudioTeal = Color(0xFF2DD4BF)
private val TwigPdfRed = Color(0xFFEF5350)
private val TwigFontIndigo = Color(0xFF818CF8)
private val TwigBinarySlate = Color(0xFF94A3B8)

private fun twigFilledIcon(kind: FileKind, name: String, expandedFolder: Boolean): ImageVector = when (kind) {
    FileKind.FOLDER -> if (expandedFolder) Icons.Filled.FolderOpen else Icons.Filled.Folder
    FileKind.CODE -> when (FileKinds.extOf(name)) {
        "sh", "bash", "zsh", "fish", "bat", "ps1" -> Icons.Filled.Terminal
        "html", "htm" -> Icons.Filled.Description
        else -> Icons.Filled.Code
    }
    FileKind.TEXT, FileKind.MARKDOWN, FileKind.DOCUMENT -> Icons.Filled.Description
    FileKind.DATA -> Icons.Filled.DataObject
    FileKind.IMAGE -> Icons.Filled.Image
    FileKind.VIDEO -> Icons.Filled.Movie
    FileKind.AUDIO -> Icons.Filled.MusicNote
    FileKind.ARCHIVE -> Icons.Filled.FolderZip
    FileKind.PDF -> Icons.Filled.PictureAsPdf
    FileKind.APK -> Icons.Filled.Android
    FileKind.FONT -> Icons.Filled.FontDownload
    FileKind.BINARY -> Icons.AutoMirrored.Filled.InsertDriveFile
}

/** Folders follow the active theme's primary color instead of a hardcoded amber. */
@Composable
private fun twigIconTint(kind: FileKind, name: String): Color = when (kind) {
    FileKind.FOLDER -> MaterialTheme.colorScheme.primary
    FileKind.TEXT, FileKind.MARKDOWN, FileKind.DOCUMENT -> TwigDocBlue
    FileKind.CODE -> when (FileKinds.extOf(name)) {
        "sh", "bash", "zsh", "fish", "bat", "ps1" -> TwigExecGreen
        "html", "htm" -> TwigDocBlue
        "kt", "kts", "java", "scala", "groovy", "gradle" -> TwigCodeLavender
        else -> TwigCodeCyan
    }
    FileKind.DATA -> TwigCodeCyan
    FileKind.IMAGE -> TwigImagePink
    FileKind.VIDEO -> TwigVideoRed
    FileKind.AUDIO -> TwigAudioTeal
    FileKind.ARCHIVE -> TwigArchiveOrange
    FileKind.PDF -> TwigPdfRed
    FileKind.APK -> TwigExecGreen
    FileKind.FONT -> TwigFontIndigo
    FileKind.BINARY -> TwigBinarySlate
}

/**
 * Bare filled Twig-style icon (no background box container) or clean clipped image thumbnail when
 * [thumbnails] is enabled for an image file.
 */
@Composable
internal fun EntryIcon(
    entry: ExplorerEntry,
    size: Dp,
    thumbnails: Boolean,
    corner: Dp = 8.dp,
    fillParent: Boolean = false,
    expandedFolder: Boolean = false
) {
    val kind = entry.kind
    val tint = twigIconTint(kind, entry.name)
    val shape = RoundedCornerShape(corner)
    val showThumb = thumbnails && kind == FileKind.IMAGE && !entry.name.endsWith(".svg", true)
    val baseModifier = if (fillParent) Modifier.fillMaxSize() else Modifier.size(size)

    Box(
        modifier = baseModifier,
        contentAlignment = Alignment.Center
    ) {
        val bareIcon: @Composable () -> Unit = {
            Icon(
                imageVector = twigFilledIcon(kind, entry.name, expandedFolder),
                contentDescription = null,
                tint = tint,
                modifier = if (fillParent) Modifier.size(size * 0.65f) else Modifier.size(size)
            )
        }
        if (showThumb) {
            val context = LocalContext.current
            // the phone tab's files are read here, not through the bridge; cloud files come from the remote
            // host through the cloud source (with its auth headers), never as local files
            val side = LocalExplorerSide.current
            val onPhone = side == ExplorerSide.PHONE
            val onCloud = side == ExplorerSide.CLOUD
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
                loading = { bareIcon() },
                error = { bareIcon() },
                modifier = Modifier.fillMaxSize().clip(shape)
            )
        } else {
            bareIcon()
        }
        if (entry.symlink) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .size((size * 0.42f).coerceAtLeast(11.dp))
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Outlined.Link,
                    contentDescription = L.files.explorerComponents.link,
                    tint = tint,
                    modifier = Modifier.size((size * 0.30f).coerceAtLeast(8.dp))
                )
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
    inspected: Boolean = false,
    onToggleInspect: (() -> Unit)? = null,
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
            .padding(start = if (onToggleInspect != null) 2.dp else 10.dp, end = 2.dp, top = 8.dp, bottom = 8.dp)
            .alpha(if (dimmed || cut) 0.45f else if (entry.hidden) 0.7f else 1f),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onToggleInspect != null) {
            IconButton(onClick = onToggleInspect, modifier = Modifier.size(28.dp)) {
                Icon(
                    imageVector = if (inspected) Icons.Outlined.KeyboardArrowDown else Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                    contentDescription = L.common.details,
                    tint = if (inspected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        EntryIcon(entry, 28.dp, thumbnails, corner = 6.dp)
        Spacer(Modifier.width(12.dp))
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

// ---------------- Twig-style inline Properties panel ----------------

private enum class InlinePropertiesTab { GENERAL, UNIX }

private data class InlineEntryDetails(
    val stat: ExplorerStat? = null,
    val modeString: String? = null,
    val modeOctal: String? = null,
    val readable: Boolean? = null,
    val writable: Boolean? = null,
    val executable: Boolean? = null,
    val symlinkTarget: String? = null,
    val loaded: Boolean = false
)

private suspend fun inspectInlineEntry(entry: ExplorerEntry, side: ExplorerSide): InlineEntryDetails =
    withContext(Dispatchers.IO) {
        val stat = try {
            ExplorerSource.of(side).stat(entry.path).getOrNull()
        } catch (_: Throwable) {
            null
        }
        var modeStr = stat?.mode?.takeIf { it.isNotBlank() }
        var octalStr = stat?.modeOctal?.takeIf { it.isNotBlank() }
        var readable: Boolean? = stat?.readable
        var writable: Boolean? = stat?.writable
        var executable: Boolean? = stat?.executable
        var symlinkTarget: String? = stat?.symlinkTarget?.takeIf { it.isNotBlank() }

        val localReadable = side == ExplorerSide.PHONE || FileExplorerApi.isLocallyReadable(entry.path)
        if (localReadable && (modeStr == null || readable == null || writable == null || executable == null || (entry.symlink && symlinkTarget == null))) {
            try {
                val f = File(entry.path)
                if (f.exists()) {
                    if (readable == null) readable = f.canRead()
                    if (writable == null) writable = f.canWrite()
                    if (executable == null) executable = f.canExecute()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        val p = f.toPath()
                        if (modeStr == null || octalStr == null) {
                            try {
                                val perms = Files.getPosixFilePermissions(p)
                                val prefix = if (f.isDirectory) "d" else "-"
                                if (modeStr == null) modeStr = prefix + PosixFilePermissions.toString(perms)
                                if (octalStr == null) octalStr = formatPosixOctal(perms)
                            } catch (_: Throwable) {
                                // non-POSIX filesystem (e.g. FAT/FUSE): fall back below
                            }
                        }
                        if (symlinkTarget == null) {
                            try {
                                if (Files.isSymbolicLink(p)) {
                                    symlinkTarget = Files.readSymbolicLink(p).toString()
                                }
                            } catch (_: Throwable) {
                                // ignore unreadable link target
                            }
                        }
                    }
                    if (modeStr == null) {
                        modeStr = formatUnixPermissions(
                            canRead = readable ?: false,
                            canWrite = writable ?: false,
                            canExecute = executable ?: false,
                            isDir = entry.isDir
                        )
                    }
                }
            } catch (_: Throwable) {
                // never crash on restricted paths or API quirks
            }
        }
        InlineEntryDetails(
            stat = stat,
            modeString = modeStr ?: entry.mode.takeIf { it.isNotBlank() },
            modeOctal = octalStr,
            readable = readable,
            writable = writable,
            executable = executable,
            symlinkTarget = symlinkTarget,
            loaded = true
        )
    }

/**
 * Compact Twig-style inline Properties card (`General | Unix`) rendered directly beneath a row.
 */
@Composable
internal fun InlinePropertiesPanel(
    entry: ExplorerEntry,
    depth: Int = 0,
    onClose: () -> Unit,
    onCopied: (String) -> Unit = {},
    onEnterFolder: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val side = LocalExplorerSide.current
    var tab by remember(entry.path) { mutableStateOf(InlinePropertiesTab.GENERAL) }
    val details by produceState(initialValue = InlineEntryDetails(), key1 = entry.path, key2 = side) {
        value = inspectInlineEntry(entry, side)
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = (depth * 14 + 6).dp, end = 6.dp, top = 2.dp, bottom = 6.dp)
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                InlinePropTabChip("General", tab == InlinePropertiesTab.GENERAL) {
                    tab = InlinePropertiesTab.GENERAL
                }
                Spacer(Modifier.width(6.dp))
                InlinePropTabChip("Unix", tab == InlinePropertiesTab.UNIX) {
                    tab = InlinePropertiesTab.UNIX
                }
                Spacer(Modifier.weight(1f))
                if (entry.isDir && onEnterFolder != null) {
                    IconButton(onClick = onEnterFolder, modifier = Modifier.size(26.dp)) {
                        Icon(
                            Icons.Filled.FolderOpen,
                            contentDescription = L.common.open,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Spacer(Modifier.width(2.dp))
                }
                IconButton(onClick = onClose, modifier = Modifier.size(26.dp)) {
                    Icon(
                        Icons.Outlined.Close,
                        contentDescription = L.common.close,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            HorizontalDivider(
                Modifier.padding(vertical = 4.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
            )
            val stat = details.stat
            when (tab) {
                InlinePropertiesTab.GENERAL -> {
                    InlinePropRow(
                        label = "Name",
                        value = entry.name,
                        onCopy = {
                            if (SafeClipboard.copy(context, "name", entry.name)) onCopied("Name copied")
                        }
                    )
                    InlinePropRow(
                        label = "Path",
                        value = entry.path,
                        mono = true,
                        onCopy = {
                            if (SafeClipboard.copy(context, "path", entry.path)) onCopied("Path copied")
                        }
                    )
                    val typeLabel = if (entry.isDir) {
                        "Folder"
                    } else {
                        stat?.mime?.takeIf { it.isNotBlank() }
                            ?: FileKinds.extOf(entry.name).takeIf { it.isNotBlank() }?.let { "${entry.kind.label} (.${it})" }
                            ?: entry.kind.label
                    }
                    InlinePropRow(label = "Type", value = typeLabel)
                    if (entry.isDir) {
                        val containsText = when {
                            stat != null -> formatFolderContains(stat.dirs, stat.files, stat.partial)
                            !details.loaded -> L.files.explorerDialogs.calculating
                            entry.childCount > 0 -> if (entry.childCount == 1) "1 item" else "${entry.childCount} items"
                            else -> "—"
                        }
                        InlinePropRow(label = "Contains", value = containsText)
                    }
                    val sizeText = when {
                        entry.isDir && stat != null ->
                            FileKinds.formatSize(stat.size) + if (stat.partial) " (partial)" else ""
                        entry.isDir && !details.loaded -> L.files.explorerDialogs.calculating
                        entry.isDir -> "—"
                        else -> formatSizeWithExactBytes(stat?.size ?: entry.size)
                    }
                    InlinePropRow(label = "Size", value = sizeText)
                    InlinePropRow(
                        label = "Modified",
                        value = formatModified(stat?.modTime?.takeIf { it > 0 } ?: entry.modTime).ifBlank { "—" }
                    )
                    InlinePropRow(
                        label = "Writable",
                        value = details.writable?.let { if (it) "Yes" else "No" } ?: if (!details.loaded) "…" else "—"
                    )
                }
                InlinePropertiesTab.UNIX -> {
                    val permText = when {
                        details.modeString != null && details.modeOctal != null ->
                            "${details.modeString}  (${details.modeOctal})"
                        details.modeString != null -> details.modeString!!
                        !details.loaded -> "…"
                        else -> "—"
                    }
                    InlinePropRow(label = "Permissions", value = permText, mono = true)
                    InlinePropRow(
                        label = "Readable",
                        value = details.readable?.let { if (it) "Yes" else "No" } ?: if (!details.loaded) "…" else "—"
                    )
                    InlinePropRow(
                        label = "Writable",
                        value = details.writable?.let { if (it) "Yes" else "No" } ?: if (!details.loaded) "…" else "—"
                    )
                    InlinePropRow(
                        label = "Executable",
                        value = details.executable?.let { if (it) "Yes" else "No" } ?: if (!details.loaded) "…" else "—"
                    )
                    val link = details.symlinkTarget
                    if (!link.isNullOrBlank()) {
                        InlinePropRow(
                            label = "Symlink",
                            value = link,
                            mono = true,
                            onCopy = {
                                if (SafeClipboard.copy(context, "symlink", link)) onCopied("Symlink target copied")
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InlinePropTabChip(label: String, active: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(7.dp),
        color = if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else Color.Transparent
    ) {
        Text(
            label,
            fontSize = 11.5.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun InlinePropRow(
    label: String,
    value: String,
    mono: Boolean = false,
    onCopy: (() -> Unit)? = null
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label,
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
            modifier = Modifier.width(74.dp)
        )
        Text(
            value,
            fontSize = 11.5.sp,
            fontFamily = if (mono) FontFamily.Monospace else null,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (onCopy != null) {
            IconButton(onClick = onCopy, modifier = Modifier.size(24.dp)) {
                Icon(
                    Icons.Outlined.ContentCopy,
                    contentDescription = "Copy $label",
                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

// ---------------- Twig-style tree ----------------

/** A quick place in the tree's collapsible roots bar: a phone folder, the bridge home or the Cloud workspace. */
internal data class TreeQuickRoot(val label: String, val side: ExplorerSide, val path: String)

/**
 * One Twig-style tree row:
 * - Leading `>` chevron toggles the compact inline Properties panel for any folder or file.
 * - Bare filled icon (no container box); folders take the theme primary, expanded ones the open folder icon.
 * - Folder sub-metadata under the name, subtle right-aligned size + date, and 1-tap checkmark.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TreeEntryRow(
    entry: ExplorerEntry,
    depth: Int,
    expandedNow: Boolean,
    inspected: Boolean,
    isSelected: Boolean,
    thumbnails: Boolean,
    expandedChildren: List<ExplorerEntry>? = null,
    onToggleInspect: () -> Unit,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    onQuickCheck: () -> Unit
) {
    val rowBg = when {
        isSelected -> MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
        expandedNow -> MaterialTheme.colorScheme.primary.copy(alpha = 0.06f)
        else -> Color.Transparent
    }
    val modDate = remember(entry.modTime) { formatModified(entry.modTime) }
    val folderMeta = remember(entry.isDir, entry.childCount, expandedChildren) {
        if (!entry.isDir) {
            ""
        } else if (expandedChildren != null) {
            val dirs = expandedChildren.count { it.isDir }
            val files = expandedChildren.size - dirs
            formatFolderContains(dirs, files)
        } else {
            when {
                entry.childCount > 1000 -> "1000+ items"
                entry.childCount == 1 -> "1 item"
                entry.childCount > 1 -> "${entry.childCount} items"
                else -> L.files.explorerComponents.empty
            }
        }
    }

    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = (depth * 14).dp)
            .then(
                if (depth > 0) {
                    Modifier.padding(start = 2.dp)
                } else {
                    Modifier
                }
            )
            .clip(RoundedCornerShape(8.dp))
            .background(rowBg)
            .combinedClickable(onClick = onClick, onLongClick = onLongPress)
            .padding(start = 6.dp, end = 4.dp, top = 5.dp, bottom = 5.dp)
            .alpha(if (entry.hidden) 0.72f else 1f),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onToggleInspect, modifier = Modifier.size(24.dp)) {
            Icon(
                imageVector = if (inspected) Icons.Outlined.KeyboardArrowDown else Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = L.common.details,
                tint = if (inspected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                modifier = Modifier.size(17.dp)
            )
        }
        EntryIcon(
            entry = entry,
            size = 26.dp,
            thumbnails = thumbnails,
            corner = 6.dp,
            expandedFolder = expandedNow
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                entry.name,
                fontSize = 14.sp,
                fontWeight = when {
                    expandedNow -> FontWeight.Bold
                    entry.isDir -> FontWeight.SemiBold
                    else -> FontWeight.Normal
                },
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (entry.isDir && folderMeta.isNotBlank()) {
                Text(
                    folderMeta,
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.width(6.dp))
        Column(horizontalAlignment = Alignment.End) {
            if (!entry.isDir) {
                Text(
                    FileKinds.formatSize(entry.size),
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                    maxLines = 1
                )
            }
            if (modDate.isNotBlank()) {
                Text(
                    modDate,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                    maxLines = 1
                )
            }
        }
        IconButton(onClick = onQuickCheck, modifier = Modifier.size(30.dp)) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = if (isSelected) L.common.selected else L.common.open,
                tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.48f),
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
 * whose subfolders expand inline on tap (loaded on demand), whose `>` button opens a compact inline
 * Properties panel (`General | Unix`), and whose images show as a dense thumbnail grid.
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
    onPickQuickRoot: (TreeQuickRoot) -> Unit = {},
    inspectedPath: String? = null,
    onToggleInspect: (ExplorerEntry) -> Unit = {},
    onCloseInspect: () -> Unit = {},
    onCopiedMessage: (String) -> Unit = {}
) {
    val side = LocalExplorerSide.current
    val windowColors = LocalWindowColors.current
    val folderName = rootPath.trimEnd('/').substringAfterLast('/').ifBlank { "/" }
    // the deepest folder whose children are shown in the tree, on this side; `null` when nothing is expanded
    val prefix = "${side.name}|"
    val listed = remember(rootEntries, expanded) {
        (rootEntries + expanded.values.flatten()).associateBy { it.path }
    }
    val deepest = remember(expanded, listed) {
        expanded.keys.asSequence()
            .filter { it.startsWith(prefix) && it.length > prefix.length }
            .mapNotNull { listed[it.removePrefix(prefix)] }
            .maxByOrNull { it.path.length }
    }
    val base = rootPath.trimEnd('/')
    val crumbs = remember(deepest, base) {
        (deepest?.path ?: base).removePrefix(base).trim('/').split('/').filter { it.isNotBlank() }
    }

    Column(modifier = modifier) {
        TreePathBar(
            crumbs = crumbs,
            inside = deepest != null && crumbs.isNotEmpty(),
            onUp = if (deepest != null) {
                { onToggleExpand(deepest) }
            } else {
                null
            }
        )
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 96.dp)
        ) {
            if (quickRoots.isNotEmpty()) {
                item(key = "quick_roots") {
                    LazyRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        items(quickRoots, key = { "${it.side.name}|${it.path}" }) { r ->
                            Surface(
                                onClick = { onPickQuickRoot(r) },
                                shape = RoundedCornerShape(50),
                                color = windowColors.surface.copy(alpha = 0.55f),
                                border = BorderStroke(0.75.dp, windowColors.border.copy(alpha = 0.22f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        when (r.side) {
                                            ExplorerSide.PHONE -> Icons.Outlined.PhoneAndroid
                                            ExplorerSide.CLOUD -> Icons.Filled.Cloud
                                            ExplorerSide.BRIDGE -> Icons.Outlined.Computer
                                        },
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp),
                                        tint = if (r.side == ExplorerSide.CLOUD) Color(0xFF38BDF8) else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Spacer(Modifier.width(5.dp))
                                    Text(
                                        text = r.label,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }
                }
            }
            // the current folder: soft frosted frame, its children indented inside
            item(key = "tree_root") {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(windowColors.background.copy(alpha = 0.52f))
                        .border(BorderStroke(0.75.dp, windowColors.border.copy(alpha = 0.22f)), RoundedCornerShape(10.dp))
                        .padding(vertical = 4.dp, horizontal = 2.dp)
                ) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.FolderOpen, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                folderName,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                rootPath,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                                maxLines = 1,
                                overflow = TextOverflow.MiddleEllipsis
                            )
                    }
            }
        }
        treeGroups(
            rootEntries, 0, expanded, loading, side, inspectedPath, selected, thumbnails,
            TreeGroupCallbacks(
                onToggleExpand = onToggleExpand,
                onOpenFile = onOpenFile,
                onLongPress = onLongPress,
                onQuickCheck = onQuickCheck,
                onToggleInspect = onToggleInspect,
                onCloseInspect = onCloseInspect,
                onCopiedMessage = onCopiedMessage,
                onOpenFolder = onOpenFolder,
                onPreviewImage = onPreviewImage
            )
        )
        }
    }
}

/**
 * Pinned parent-path bar above the tree. While nothing is expanded it names the current folder; inside an
 * expanded folder it shows the relative parent segments (`home › projects`) and a collapse action.
 */
@Composable
private fun TreePathBar(
    crumbs: List<String>,
    inside: Boolean,
    onUp: (() -> Unit)?
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (inside) Icons.Filled.FolderOpen else Icons.Filled.Folder,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
            modifier = Modifier.size(16.dp)
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = crumbs.joinToString(" › "),
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.88f),
            maxLines = 1,
            overflow = TextOverflow.MiddleEllipsis,
            modifier = Modifier.weight(1f)
        )
        if (onUp != null) {
            IconButton(onClick = onUp, modifier = Modifier.size(24.dp)) {
                Icon(
                    Icons.Outlined.KeyboardArrowUp,
                    contentDescription = L.common.collapse,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

/** Per-folder rendering callbacks threaded through the recursive tree groups. */
private class TreeGroupCallbacks(
    val onToggleExpand: (ExplorerEntry) -> Unit,
    val onOpenFile: (ExplorerEntry) -> Unit,
    val onLongPress: (ExplorerEntry) -> Unit,
    val onQuickCheck: (ExplorerEntry) -> Unit,
    val onToggleInspect: (ExplorerEntry) -> Unit,
    val onCloseInspect: () -> Unit,
    val onCopiedMessage: (String) -> Unit,
    val onOpenFolder: (ExplorerEntry) -> Unit,
    val onPreviewImage: (ExplorerEntry) -> Unit
)

/**
 * Recursive slice of the tree. An expanded folder becomes a `TreeFolderGroup` whose frame spans from its
 * header row down to its last child, including nested expansions, image grids and loading rows.
 */
private fun LazyListScope.treeGroups(
    entries: List<ExplorerEntry>,
    depth: Int,
    expanded: Map<String, List<ExplorerEntry>>,
    loading: Set<String>,
    side: ExplorerSide,
    inspectedPath: String?,
    selected: Set<String>,
    thumbnails: Boolean,
    c: TreeGroupCallbacks
) {
    val images = entries.filter { !it.isDir && FileKinds.of(it.name) == FileKind.IMAGE }
    entries.forEach { e ->
        if (!e.isDir && FileKinds.of(e.name) == FileKind.IMAGE) return@forEach
        val key = "${side.name}|${e.path}"
        val children = expanded[key]
        if (children != null) {
            item(key) {
                TreeFolderGroup(e, children, depth, expanded, loading, side, inspectedPath, selected, thumbnails, c)
            }
        } else {
            item(key) {
                TreeRowAndInspect(e, depth, null, inspectedPath, selected, thumbnails, c)
            }
        }
    }
    if (images.isNotEmpty()) {
        item("images:${side.name}|${images.first().path}") {
            TreeImageGrid(images, depth, selected, c.onQuickCheck, c.onPreviewImage)
        }
    }
}

/** One expanded folder framed with all its rows: the accent stripe runs header -> last child. */
@Composable
private fun TreeFolderGroup(
    entry: ExplorerEntry,
    children: List<ExplorerEntry>,
    depth: Int,
    expanded: Map<String, List<ExplorerEntry>>,
    loading: Set<String>,
    side: ExplorerSide,
    inspectedPath: String?,
    selected: Set<String>,
    thumbnails: Boolean,
    c: TreeGroupCallbacks
) {
    val shape = RoundedCornerShape(10.dp)
    val accent = MaterialTheme.colorScheme.primary
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = (depth * 14 + 4).dp, end = 4.dp, top = 2.dp, bottom = 4.dp)
            .clip(shape)
            .background(accent.copy(alpha = 0.05f))
            .border(1.dp, accent.copy(alpha = 0.35f), shape)
            .drawBehind {
                drawLine(
                    color = accent,
                    start = Offset(2.dp.toPx(), 8.dp.toPx()),
                    end = Offset(2.dp.toPx(), size.height - 8.dp.toPx()),
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
            .padding(start = 4.dp, end = 2.dp, top = 2.dp, bottom = 2.dp)
    ) {
        TreeRowAndInspect(entry, depth, children, inspectedPath, selected, thumbnails, c)
        val key = "${side.name}|${entry.path}"
        if (key in loading) {
            TreeLoadingRow()
        } else {
            TreeNestedGroups(children, depth + 1, expanded, loading, side, inspectedPath, selected, thumbnails, c)
        }
    }
}

/** The rows under one expanded folder, composed directly so the enclosing frame wraps them. */
@Composable
private fun TreeNestedGroups(
    entries: List<ExplorerEntry>,
    depth: Int,
    expanded: Map<String, List<ExplorerEntry>>,
    loading: Set<String>,
    side: ExplorerSide,
    inspectedPath: String?,
    selected: Set<String>,
    thumbnails: Boolean,
    c: TreeGroupCallbacks
) {
    val images = entries.filter { !it.isDir && FileKinds.of(it.name) == FileKind.IMAGE }
    entries.forEach { e ->
        if (!e.isDir && FileKinds.of(e.name) == FileKind.IMAGE) return@forEach
        val key = "${side.name}|${e.path}"
        val children = expanded[key]
        androidx.compose.runtime.key(key) {
            if (children != null) {
                TreeFolderGroup(e, children, depth, expanded, loading, side, inspectedPath, selected, thumbnails, c)
            } else {
                TreeRowAndInspect(e, depth, null, inspectedPath, selected, thumbnails, c)
            }
        }
    }
    if (images.isNotEmpty()) {
        androidx.compose.runtime.key("images:${side.name}|${images.first().path}") {
            TreeImageGrid(images, depth, selected, c.onQuickCheck, c.onPreviewImage)
        }
    }
}

/** A loading row for a folder whose listing is still on its way. */
@Composable
private fun TreeLoadingRow() {
    Row(
        Modifier.fillMaxWidth().padding(start = 28.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(8.dp))
        Text(L.common.loading, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f))
    }
}

/** One tree row plus its inline Properties panel, shared by every level of the recursive tree. */
@Composable
private fun TreeRowAndInspect(
    entry: ExplorerEntry,
    depth: Int,
    expandedChildren: List<ExplorerEntry>?,
    inspectedPath: String?,
    selected: Set<String>,
    thumbnails: Boolean,
    c: TreeGroupCallbacks
) {
    val isInspected = inspectedPath == entry.path
    if (entry.isDir) {
        TreeEntryRow(
            entry = entry,
            depth = depth,
            expandedNow = expandedChildren != null,
            inspected = isInspected,
            isSelected = entry.path in selected,
            thumbnails = thumbnails,
            expandedChildren = expandedChildren,
            onToggleInspect = { c.onToggleInspect(entry) },
            onClick = { c.onToggleExpand(entry) },
            onLongPress = { c.onLongPress(entry) },
            onQuickCheck = { c.onQuickCheck(entry) }
        )
        AnimatedVisibility(
            visible = isInspected,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            InlinePropertiesPanel(
                entry = entry,
                depth = depth,
                onClose = c.onCloseInspect,
                onCopied = c.onCopiedMessage,
                onEnterFolder = {
                    c.onCloseInspect()
                    c.onOpenFolder(entry)
                }
            )
        }
    } else {
        TreeEntryRow(
            entry = entry,
            depth = depth,
            expandedNow = false,
            inspected = isInspected,
            isSelected = entry.path in selected,
            thumbnails = thumbnails,
            onToggleInspect = { c.onToggleInspect(entry) },
            onClick = { c.onOpenFile(entry) },
            onLongPress = { c.onLongPress(entry) },
            onQuickCheck = { c.onQuickCheck(entry) }
        )
        AnimatedVisibility(
            visible = isInspected,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            InlinePropertiesPanel(
                entry = entry,
                depth = depth,
                onClose = c.onCloseInspect,
                onCopied = c.onCopiedMessage
            )
        }
    }
}
        TreeGroupCallbacks(
            onToggleExpand = onToggleExpand,
            onOpenFile = onOpenFile,
            onLongPress = onLongPress,
            onQuickCheck = onQuickCheck,
            onToggleInspect = onToggleInspect,
            onCloseInspect = onCloseInspect,
            onCopiedMessage = onCopiedMessage,
            onOpenFolder = onOpenFolder,
            onPreviewImage = onPreviewImage
        )
    )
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
        Text(
            text = label,
            fontSize = 9.5.sp,
            maxLines = 1,
            softWrap = false,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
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
    val windowColors = LocalWindowColors.current
    Column(
        Modifier
            .width(54.dp)
            .fillMaxHeight()
            .background(windowColors.surface.copy(alpha = 0.65f))
            .verticalScroll(rememberScrollState())
            .padding(vertical = 4.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        RailAction(Icons.Outlined.ArrowUpward, L.common.back, enabled) { onUp() }
        RailAction(Icons.Outlined.Sort, "Sort", enabled) { onSort() }
        RailAction(Icons.Outlined.Refresh, L.common.refresh, enabled) { onRefresh() }
        RailAction(Icons.Outlined.NoteAdd, "New", enabled) { onNew() }
        RailAction(Icons.Outlined.ContentCopy, L.common.copy, enabled) { onCopy() }
        RailAction(Icons.AutoMirrored.Outlined.DriveFileMove, "Move", enabled) { onMove() }
        RailAction(Icons.Outlined.FolderZip, "Zip", enabled) { onCompress() }
        RailAction(Icons.Outlined.DriveFileRenameOutline, L.common.rename, enabled && canRename) { onRename() }
        RailAction(Icons.Outlined.Delete, L.common.delete, enabled) { onDelete() }
        RailAction(Icons.Outlined.Search, L.common.search, enabled) { onSearch() }
        RailAction(Icons.Outlined.Share, L.common.share, enabled) { onShare() }
        if (onAskAgent != null) RailAction(Icons.Outlined.SmartToy, "Ask", enabled) { onAskAgent() }
    }
}
