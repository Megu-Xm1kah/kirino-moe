package ai.antigem.ui.files

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import ai.antigem.data.files.ExplorerEntry
import ai.antigem.data.files.ExplorerPrefs
import ai.antigem.data.files.ExplorerSide
import ai.antigem.data.files.ExplorerSource
import ai.antigem.data.files.FileExplorerApi
import ai.antigem.data.files.FileKind
import ai.antigem.data.files.FileKinds
import ai.antigem.data.files.FileOpener
import ai.antigem.data.files.FileProbe
import ai.antigem.data.files.IdeFileLauncher
import ai.antigem.data.files.OpenChoice
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.ui.components.AppToastHelper
import ai.antigem.ui.components.ChatToastType
import ai.antigem.ui.components.FullscreenVideo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import ai.antigem.i18n.L

/** A hidden folder anywhere in the path (~/.ssh, ~/.claude, .git…), or AntiGem's own data outside the home folder. */
internal fun isPrivateFilePath(context: Context, path: String): Boolean {
    val clean = path.removePrefix("file://").trimEnd('/')
    if (clean.split('/').dropLast(1).any { it.startsWith(".") && it != "." && it != ".." }) return true
    if (clean.substringAfterLast('/').startsWith(".")) return true
    val data = runCatching { File(context.applicationInfo.dataDir).canonicalPath }.getOrNull() ?: return false
    val home = runCatching { ai.antigem.data.local.LocalEnvironmentManager.getHomeDir(context).canonicalPath }.getOrNull() ?: return false
    val canon = runCatching { File(clean).canonicalPath }.getOrDefault(clean)
    return (canon == data || canon.startsWith("$data/")) && !(canon == home || canon.startsWith("$home/"))
}

/**
 * Opens file paths tapped outside the Files screen (chat messages, tool output, artifacts). Text opens straight in the
 * code editor; anything else (video, audio, PDF, archive, binary) shows the same "Open with" sheet as Files, so a video
 * plays in the user's own player instead of being loaded into the editor. Text vs not-text is read from the file's
 * first bytes, not its extension. Draw [FileLinkOpenerHost] once next to where [open] is called.
 */
@Stable
class FileLinkOpener internal constructor(private val context: Context, private val scope: CoroutineScope) {

    internal var onOpenedInIde: () -> Unit = {}
    internal var onPreviewMarkdown: (path: String) -> Unit = {}
    internal var onShowFolder: ((path: String) -> Unit)? = null
    /** Which side's files this opener was remembered on (the Files screen provides it; chat links default to the bridge). */
    internal var side: ExplorerSide = ExplorerSide.BRIDGE

    /** Cloud files (the cloud tab, or a remote-workspace path tapped in chat) never go through the phone bridge. */
    internal fun useCloudApi(path: String): Boolean =
        side == ExplorerSide.CLOUD || path == "/data/workspace" || path.startsWith("/data/workspace/")

    /** Probes a cloud path on the remote host (the phone bridge cannot see it); mirrors FileProbe's bridge branch. */
    private suspend fun probeCloud(path: String, name: String): FileProbe.Result =
        ExplorerSource.of(ExplorerSide.CLOUD).stat(path).fold(
            onSuccess = { s ->
                if (s.isDir) FileProbe.Result.Folder(s.path.ifBlank { path })
                else {
                    val textual = when (s.category) {
                        "text" -> true
                        "image", "binary" -> false
                        else -> FileKinds.of(name).isTextual // older bridge: fall back to the extension
                    }
                    val mime = s.sniffedMime.substringBefore(';').trim()
                        .takeIf { it.isNotBlank() && it != "application/octet-stream" && it != "text/plain" }
                        ?: s.mime.ifBlank { FileKinds.mimeOf(name) }
                    FileProbe.Result.Found(s.path.ifBlank { path }, name, s.size, textual, mime, local = false)
                }
            },
            onFailure = { FileProbe.Result.Unavailable(it.message?.takeIf { m -> m.isNotBlank() } ?: L.files.fileLinkOpener.couldNotOpenName(name)) }
        )

    /** Downloads a cloud file into the same cache FileOpener uses, so previews and shares hand a local file over. */
    private suspend fun cloudCacheFile(f: FileProbe.Result.Found): Result<File> {
        // keyed by side and host as well as path: a cloud file and a bridge file at the same path never share a
        // cache slot; a cloud link tapped in chat (side still Bridge) keys as CLOUD with the cloud host
        val cacheKey = if (useCloudApi(f.path)) "CLOUD|${FileExplorerApi.cloud.hostKey()}|${f.path}"
            else "${side.name}|${AuthPreferences.currentBridgeHttpUrl}|${f.path}"
        val dir = File(context.cacheDir, "explorer_open/${Integer.toHexString(cacheKey.hashCode())}").apply { mkdirs() }
        val dest = File(dir, f.name.ifBlank { "file" })
        if (dest.exists() && f.size >= 0 && dest.length() == f.size) return Result.success(dest)
        val res = FileExplorerApi.cloud.download(f.path, dest) { done, total ->
            val t = if (total > 0) total else f.size
            if (t > 0) progress = (done.toFloat() / t).coerceIn(0f, 1f)
        }
        return if (res.ok) Result.success(dest) else Result.failure(Exception(res.error ?: "Download failed"))
    }

    private suspend fun previewLocalFile(f: FileProbe.Result.Found): File? {
        busy = "Preparing ${f.name}…"
        progress = null
        val r = try { cloudCacheFile(f) } finally { busy = null }
        return r.onFailure { toast(it.message ?: L.files.fileLinkOpener.couldNotOpenName(f.name)) }.getOrNull()
    }

    internal var busy by mutableStateOf<String?>(null)
    internal var progress by mutableStateOf<Float?>(null)
    internal var sheet by mutableStateOf<SheetRequest?>(null)
    internal var archive by mutableStateOf<FileProbe.Result.Found?>(null)
    internal var extractTo by mutableStateOf<FileProbe.Result.Found?>(null)
    /** A picture shown in the built-in viewer (the same one as for images in a chat). */
    internal var image by mutableStateOf<FileProbe.Result.Found?>(null)
    private var job: Job? = null

    internal data class SheetRequest(val file: FileProbe.Result.Found, val ide: Boolean = true)

    /** A tapped path: text opens in the editor, anything else asks how to open it. */
    fun open(path: String) = start(path, alwaysAsk = false)

    /** Always shows the choices, text files included ("Open with…"). */
    fun openWith(path: String) = start(path, alwaysAsk = true)

    private fun start(path: String, alwaysAsk: Boolean) {
        if (job?.isActive == true || sheet != null) return
        val name = path.trimEnd('/').substringAfterLast('/').ifBlank { path }
        launchJob {
            busy = "Opening $name…"
            progress = null
            val r = try {
                if (useCloudApi(path)) probeCloud(path, name) else FileProbe.probe(path)
            } finally { busy = null }
            when (r) {
                is FileProbe.Result.Unavailable -> toast(r.message)
                is FileProbe.Result.Folder -> onShowFolder?.invoke(r.path) ?: toast(L.files.fileLinkOpener.nameIsAFolder(name))
                is FileProbe.Result.Found -> {
                    // a file in a hidden or private folder (keys, logins, app data) never goes to another app on a
                    // remembered choice: the user picks each time
                    val remembered = ExplorerPrefs.rememberedChoice(FileKinds.extOf(r.name))
                        ?.takeUnless { (it == OpenChoice.EXTERNAL || it == OpenChoice.SHARE) && isPrivateFilePath(context, r.path) }
                    when {
                        alwaysAsk -> sheet = SheetRequest(r)
                        r.textual -> openInIde(r, force = false)
                        remembered != null && (remembered == OpenChoice.EXTERNAL || (remembered == OpenChoice.PREVIEW &&
                            canPreview(r) && (FileKinds.of(r.name) in setOf(FileKind.IMAGE, FileKind.VIDEO) ||
                                FileKinds.isBrowsableArchive(r.name)))) -> performNow(r, remembered)
                        else -> sheet = SheetRequest(r)
                    }
                }
            }
        }
    }


    /** Archive contents and extraction run on the bridge, which cannot see a file only this phone has. */
    internal fun canPreview(f: FileProbe.Result.Found): Boolean =
        f.textual || FileKinds.of(f.name) == FileKind.MARKDOWN || FileKinds.of(f.name) == FileKind.VIDEO || FileKinds.of(f.name) == FileKind.IMAGE ||
            !f.local || !AuthPreferences.isRemoteEndpoint()

    internal fun perform(f: FileProbe.Result.Found, choice: OpenChoice) = launchJob { performNow(f, choice) }

    private suspend fun performNow(f: FileProbe.Result.Found, choice: OpenChoice) {
        when (choice) {
            // the sheet already warned when it is not text, so no second question
            OpenChoice.IDE -> openInIde(f, force = !f.textual)
            OpenChoice.EXTERNAL -> openExternal(f)
            OpenChoice.SHARE -> share(f)
            OpenChoice.PREVIEW -> when (FileKinds.of(f.name)) {
                FileKind.MARKDOWN -> if (useCloudApi(f.path)) previewLocalFile(f)?.let { onPreviewMarkdown(it.absolutePath) }
                    else onPreviewMarkdown(f.path)
                FileKind.VIDEO -> if (useCloudApi(f.path)) previewLocalFile(f)?.let { FullscreenVideo.play(context, it.absolutePath, f.name) }
                    else FullscreenVideo.play(context, f.path, f.name)
                FileKind.IMAGE -> if (useCloudApi(f.path)) previewLocalFile(f)?.let { image = f.copy(path = it.absolutePath) }
                    else image = f
                else -> archive = f
            }
        }
    }

    private suspend fun share(f: FileProbe.Result.Found) {
        busy = "Preparing ${f.name}…"
        progress = null
        val uri = try { uriOf(f) } finally { busy = null }
        uri.onSuccess { FileOpener.share(context, listOf(it to f.name))?.let(::toast) }
            .onFailure { toast(it.message ?: L.files.fileLinkOpener.couldNotShareName(f.name)) }
    }

    /** A content uri other apps can read: a file on this phone directly, a bridge or cloud file copied here first. */
    private suspend fun uriOf(f: FileProbe.Result.Found) =
        if (useCloudApi(f.path)) cloudCacheFile(f).map { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it) }
        else if (f.local) runCatching { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", File(f.path)) }
        else FileOpener.uriFor(context, f.path, f.size) { progress = it }

    private fun launchJob(block: suspend () -> Unit) {
        if (job?.isActive == true) return
        job = scope.launch {
            try {
                block()
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (error: Exception) {
                toast(error.message?.takeIf { it.isNotBlank() } ?: L.files.fileLinkOpener.couldNotOpenName(""))
            } finally {
                busy = null
            }
        }
    }

    private suspend fun openInIde(f: FileProbe.Result.Found, force: Boolean) {
        if (useCloudApi(f.path) && !f.textual) {
            // a Cloud binary has no editor: preview the downloaded copy loc/save it elsewhere
            val local = previewLocalFile(f) ?: return
            if (FileKinds.of(f.name) == FileKind.MARKDOWN) {
                onPreviewMarkdown(local.absolutePath)
            } else {
                runCatching { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", local) }
                    .onSuccess { uri -> FileOpener.view(context, uri, f.name, contentMime = f.mime)?.let(::toast) }
                    .onFailure { toast(it.message ?: L.files.fileLinkOpener.couldNotOpenName(f.name)) }
            }
            return
        }
        if (useCloudApi(f.path)) {
            // Cloud text/code: the IDE reads and saves cloud:// paths natively (no phone copy needed)
            busy = "Opening ${f.name}…"
            progress = null
            val outcome = try {
                IdeFileLauncher.open(ai.antigem.data.daemon.IdeApiClient.toCloudIdePath(f.path), f.name, f.size, force, textual = f.textual)
            } finally {
                busy = null
            }
            when (outcome) {
                is IdeFileLauncher.Outcome.Opened -> onOpenedInIde()
                // not text after all (or the IDE could not take it): the cached preview still opens
                is IdeFileLauncher.Outcome.NeedsConfirm -> previewLocalFile(f)?.let { local ->
                    runCatching { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", local) }
                        .onSuccess { uri -> FileOpener.view(context, uri, f.name, contentMime = f.mime)?.let(::toast) }
                        .onFailure { toast(it.message ?: L.files.fileLinkOpener.couldNotOpenName(f.name)) }
                }
                is IdeFileLauncher.Outcome.Failed -> previewLocalFile(f)?.let { local ->
                    runCatching { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", local) }
                        .onSuccess { uri -> FileOpener.view(context, uri, f.name, contentMime = f.mime)?.let(::toast) }
                        .onFailure { toast(it.message ?: L.files.fileLinkOpener.couldNotOpenName(f.name)) }
                }
            }
            return
        }
        busy = "Opening ${f.name}…"
        progress = null
        val outcome = try {
            if (f.local) IdeFileLauncher.openLocal(f.path, f.name, f.size, f.textual, f.mime, force)
            else IdeFileLauncher.open(f.path, f.name, f.size, force, textual = f.textual)
        } finally {
            busy = null
        }
        when (outcome) {
            is IdeFileLauncher.Outcome.Opened -> onOpenedInIde()
            // the bridge read it and found binary content after all
            is IdeFileLauncher.Outcome.NeedsConfirm -> sheet = SheetRequest(f.copy(textual = false))
            is IdeFileLauncher.Outcome.Failed -> {
                toast(outcome.message)
                // too big for the editor: another app may still open it
                if (!IdeFileLauncher.fitsEditor(f.name, f.size, f.textual)) sheet = SheetRequest(f, ide = false)
            }
        }
    }

    private suspend fun openExternal(f: FileProbe.Result.Found) {
        busy = "Preparing ${f.name}…"
        progress = null
        val uri = try { uriOf(f) } finally { busy = null }
        uri.onSuccess { FileOpener.view(context, it, f.name, contentMime = f.mime)?.let(::toast) }
            .onFailure { toast(it.message ?: L.files.fileLinkOpener.couldNotOpenName(f.name)) }
    }

    internal fun extract(f: FileProbe.Result.Found, targetDir: String?) = launchJob {
        busy = "Extracting ${f.name}…"
        progress = null
        val r = try {
            if (useCloudApi(f.path)) FileExplorerApi.cloud.extract(f.path, targetDir) else FileExplorerApi.extract(f.path, targetDir)
        } finally { busy = null }
        if (r.ok) {
            AppToastHelper.showToast(L.files.fileLinkOpener.extractedRcountFiles(r.count), ChatToastType.SUCCESS)
            r.path?.let { dir -> onShowFolder?.invoke(dir) }
        } else {
            toast(r.error ?: L.files.fileLinkOpener.extractFailed)
        }
    }

    internal fun cancel() {
        job?.cancel()
        busy = null
        progress = null
    }

    private fun toast(message: String) = AppToastHelper.showToast(message, ChatToastType.ERROR)
}

/**
 * [onOpenedInIde] runs after a file opened in the editor (switch to the IDE). [onPreviewMarkdown] shows the Markdown
 * viewer. [onShowFolder] opens a folder in Files; without it, tapping a folder path just says it is a folder.
 */
@Composable
fun rememberFileLinkOpener(
    onOpenedInIde: () -> Unit,
    onPreviewMarkdown: (path: String) -> Unit,
    onShowFolder: ((path: String) -> Unit)? = null
): FileLinkOpener {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val opener = remember(context, scope) { FileLinkOpener(context, scope) }
    opener.onOpenedInIde = onOpenedInIde
    opener.onPreviewMarkdown = onPreviewMarkdown
    opener.onShowFolder = onShowFolder
    opener.side = LocalExplorerSide.current
    return opener
}

@Composable
fun FileLinkOpenerHost(opener: FileLinkOpener) {
    opener.sheet?.let { req ->
        val f = req.file
        val entry = remember(f) { ExplorerEntry(f.name, f.path, isDir = false, size = f.size) }
        OpenWithSheet(
            entry = entry,
            ideAvailable = req.ide && (f.textual || !opener.useCloudApi(f.path)),
            contentIsText = f.textual,
            allowPreview = opener.canPreview(f),
            onChoose = { choice, rememberIt ->
                opener.sheet = null
                val ext = FileKinds.extOf(f.name)
                if (rememberIt && ext.isNotBlank()) {
                    ExplorerPrefs.rememberChoice(ext, choice)
                    AppToastHelper.showToast(".$ext files now open with: ${choice.label}. Change it in Files › Sort & view.", ChatToastType.INFO)
                }
                opener.perform(f, choice)
            },
            onDismiss = { opener.sheet = null }
        )
    }

    opener.archive?.let { f ->
        val entry = remember(f) { ExplorerEntry(f.name, f.path, isDir = false, size = f.size) }
        ArchiveSheet(
            entry = entry,
            onExtractHere = { opener.archive = null; opener.extract(f, null) },
            onExtractTo = { opener.archive = null; opener.extractTo = f },
            onDismiss = { opener.archive = null },
            side = if (opener.useCloudApi(f.path)) ExplorerSide.CLOUD else opener.side
        )
    }

    opener.image?.let { f ->
        ai.antigem.ui.components.FullScreenImageDialog(imageUrl = f.path, title = f.name, onDismiss = { opener.image = null })
    }

    opener.extractTo?.let { f ->
        FileExplorerDialog(
            stateKey = "destination",
            initialPath = f.path.substringBeforeLast('/', "").ifBlank { null },
            title = L.files.fileLinkOpener.extractNameTo(f.name),
            confirmLabel = L.common.extractHere,
            showClipboard = false,
            fixedSide = if (opener.useCloudApi(f.path)) ExplorerSide.CLOUD else opener.side,
            onConfirmFolder = { dest -> opener.extractTo = null; opener.extract(f, dest) },
            onDismiss = { opener.extractTo = null }
        )
    }

    opener.busy?.let { label ->
        // quick checks finish before this shows, so taps on small files do not flash a dialog
        var visible by remember(label) { mutableStateOf(false) }
        LaunchedEffect(label) {
            delay(350)
            visible = true
        }
        if (visible) BusyDialog(label, opener.progress, onCancel = opener::cancel)
    }
}

@Composable
private fun BusyDialog(label: String, progress: Float?, onCancel: () -> Unit) {
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(dismissOnClickOutside = false)) {
        Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.widthIn(min = 260.dp, max = 360.dp)) {
            Column(Modifier.padding(start = 22.dp, end = 22.dp, top = 22.dp, bottom = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (progress == null) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                    } else {
                        CircularProgressIndicator(progress = { progress }, modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                    }
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(label, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.MiddleEllipsis)
                        if (progress != null) {
                            Text(L.files.fileLinkOpener.valueCopyingToThisPhone((progress * 100).toInt()), fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (progress != null) {
                    Spacer(Modifier.height(14.dp))
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                }
                TextButton(onClick = onCancel, modifier = Modifier.align(Alignment.End).padding(top = 6.dp)) { Text(L.common.cancel) }
            }
        }
    }
}
