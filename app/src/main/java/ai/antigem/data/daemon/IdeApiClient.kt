package ai.antigem.data.daemon

import android.util.Log
import ai.antigem.data.files.FileExplorerApi
import ai.antigem.data.preferences.AuthPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import ai.antigem.i18n.L

data class ProjectItem(
    val name: String,
    val path: String,
    val isCustom: Boolean = false
)

fun mergeProjects(
    conversations: List<ai.antigem.domain.model.Conversation> = emptyList(),
    daemonProjects: List<ProjectItem> = emptyList(),
    activeProject: ProjectItem? = null
): List<ProjectItem> {
    val list = mutableListOf<ProjectItem>()
    // one entry per folder however it is spelled (`file:///c:/My%20App` from a chat, `c:\My App` from the bridge)
    val seenPaths = mutableSetOf<String>()
    val bridgePaths = daemonProjects.filter { it.path.isNotBlank() }
        .associate { ai.antigem.data.remote.HostFileUri.folderKey(it.path) to it.path }

    // 1. Only the folders the bridge lists (~/projects and its folders on this phone): a chat's old workspace
    //    does not keep a folder in the picker after it is renamed or deleted.

    // 2. Add daemon & saved projects
    daemonProjects.forEach { proj ->
        if (proj.path.isNotBlank() && seenPaths.add(ai.antigem.data.remote.HostFileUri.folderKey(proj.path))) {
            list.add(proj)
        }
    }

    // 3. Add active project if not already present
    activeProject?.let {
        if (it.path.isNotBlank() && seenPaths.add(ai.antigem.data.remote.HostFileUri.folderKey(it.path))) {
            list.add(it)
        }
    }

    return list
}

data class FsItemNode(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val size: Long = 0,
    val modTime: Long = 0,
    val ext: String = ""
)

data class FileNode(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val size: Long = 0,
    val children: List<FileNode> = emptyList()
)

data class FileReadResult(
    val content: String,
    val category: String = "text", // "text", "image", "binary"
    val mimeType: String = "text/plain"
)

/** A file read with a size limit: its text, or why there is none. */
sealed class FileReadOutcome {
    /** [size]: bytes read. */
    data class Ok(val result: FileReadResult, val size: Long) : FileReadOutcome()

    /** Bigger than the limit ([size] is -1 when the bridge did not say). Nothing past the limit was downloaded. */
    data class TooLarge(val size: Long, val category: String) : FileReadOutcome()
    data class Failed(val message: String) : FileReadOutcome()
}

/** One folder of the IDE sidebar's tree (see [IdeApiClient.listTreeLevel]). */
sealed class TreeLevelResult {
    /**
     * [etag] goes back with the next check of the folder. [truncated]: the folder has more entries than the bridge sends.
     * [legacy]: an older bridge sent the whole tree under the folder, so entries carry their children.
     */
    data class Listing(val entries: List<FileNode>, val etag: String?, val truncated: Boolean, val legacy: Boolean) : TreeLevelResult()
    object NotModified : TreeLevelResult()
    data class Failed(val message: String) : TreeLevelResult()
}

data class SearchMatch(
    val path: String,
    val lineNumber: Int,
    val lineText: String
)

data class FsBrowseResult(
    val currentPath: String = "",
    val parentPath: String = "",
    val homePath: String = "",
    val directories: List<ProjectItem> = emptyList(),
    val items: List<FsItemNode> = emptyList()
)

sealed class FileSaveResult {
    data class Success(val path: String, val hash: String) : FileSaveResult()
    data class Conflict(val diskHash: String, val diskContent: String, val message: String) : FileSaveResult()
    data class Error(val message: String) : FileSaveResult()
}

fun computeSha256(content: String): String {
    val md = java.security.MessageDigest.getInstance("SHA-256")
    val bytes = md.digest(content.toByteArray(Charsets.UTF_8))
    return bytes.joinToString("") { "%02x".format(it) }
}

object IdeApiClient {
    private const val TAG = "IdeApiClient"

    /** Marks an IDE path that lives on the Cloud (dsh-bridge) host instead of this phone/the local bridge. */
    const val CLOUD_PATH_PREFIX = "cloud://"

    fun isCloudPath(path: String): Boolean = path.startsWith(CLOUD_PATH_PREFIX)

    /** Wraps a remote path (`/data/workspace/x.kt`) as an IDE path (`cloud:///data/workspace/x.kt`). */
    fun toCloudIdePath(remotePath: String): String =
        if (isCloudPath(remotePath)) remotePath else "$CLOUD_PATH_PREFIX${remotePath.trimStart()}"

    /** The remote path of a Cloud IDE path; any other path is returned unchanged. */
    fun stripCloudPrefix(path: String): String =
        if (isCloudPath(path)) path.removePrefix(CLOUD_PATH_PREFIX) else path
    var baseUrl: String
        get() = AuthPreferences.currentBridgeHttpUrl
        set(value) { AuthPreferences.currentBridgeHttpUrl = value }

    val okHttpClient: OkHttpClient get() = ai.antigem.data.remote.AgyBridgeService.instance.client
    private val client: OkHttpClient get() = okHttpClient

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    /** [readFileDetailed] refuses files above this: text this big would already strain the app's memory. */
    const val READ_SAFETY_CAP_BYTES = 32L * 1024 * 1024

    /**
     * Runs the call so that cancelling the coroutine also aborts the request. A plain execute() keeps downloading after
     * the screen that asked has moved on, so repeated taps used to stack up whole-file downloads.
     */
    private suspend fun <T> Call.executeCancellable(block: (Response) -> T): T = coroutineScope {
        val call = this@executeCancellable
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        val canceller = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!finished.get()) call.cancel()
            }
        }
        try {
            withContext(Dispatchers.IO) { call.execute().use(block) }
        } finally {
            finished.set(true)
            canceller.cancel()
        }
    }

    private fun errorText(response: Response): String =
        runCatching { JSONObject(response.body?.string().orEmpty()).optString("error") }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: L.daemon.ideApiClient.theIdeBridgeAnsweredCode(response.code)

    suspend fun checkHealth(): Boolean = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url("$baseUrl/api/health")
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                response.isSuccessful
            }
        } catch (e: Exception) {
            Log.e(TAG, "checkHealth failed: ${e.message}")
            false
        }
    }

    suspend fun getProjects(): List<ProjectItem> = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url("$baseUrl/api/projects")
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext emptyList()
                val bodyStr = response.body?.string() ?: return@withContext emptyList()
                val list = mutableListOf<ProjectItem>()
                if (bodyStr.trim().startsWith("[")) {
                    val jsonArr = JSONArray(bodyStr)
                    for (i in 0 until jsonArr.length()) {
                        val obj = jsonArr.getJSONObject(i)
                        list.add(
                            ProjectItem(
                                name = obj.getString("name"),
                                path = obj.getString("path"),
                                isCustom = obj.optBoolean("isCustom", false)
                            )
                        )
                    }
                } else {
                    val jsonObj = JSONObject(bodyStr)
                    val jsonArr = jsonObj.optJSONArray("projects") ?: JSONArray()
                    for (i in 0 until jsonArr.length()) {
                        val obj = jsonArr.getJSONObject(i)
                        list.add(
                            ProjectItem(
                                name = obj.getString("name"),
                                path = obj.getString("path"),
                                isCustom = obj.optBoolean("isCustom", false)
                            )
                        )
                    }
                }
                list
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error fetching projects", e)
            emptyList()
        }
    }

    suspend fun addSavedProject(path: String, name: String = ""): Boolean = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("path", path)
                put("name", name)
            }.toString()
            val request = Request.Builder()
                .url("$baseUrl/api/projects/add")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(request).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            Log.e(TAG, "addSavedProject failed: ${e.message}")
            false
        }
    }

    suspend fun removeSavedProject(path: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("path", path)
            }.toString()
            val request = Request.Builder()
                .url("$baseUrl/api/projects/remove")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(request).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            Log.e(TAG, "removeSavedProject failed: ${e.message}")
            false
        }
    }

    /** Long-press a workspace in Select Workspace: it leaves the list, the folder itself stays on disk. */
    suspend fun hideProject(path: String, hidden: Boolean = true): Boolean = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("path", path)
                put("hidden", hidden)
            }.toString()
            val request = Request.Builder()
                .url("$baseUrl/api/projects/hide")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(request).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            Log.e(TAG, "hideProject failed: ${e.message}")
            false
        }
    }

    suspend fun createProject(name: String, template: String, path: String? = null): ProjectItem? = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("name", name)
                put("template", template)
                if (!path.isNullOrBlank()) {
                    put("path", path)
                }
            }.toString()

            val request = Request.Builder()
                .url("$baseUrl/api/projects/create")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val bodyStr = response.body?.string() ?: return@withContext null
                val obj = JSONObject(bodyStr)
                ProjectItem(name = obj.getString("name"), path = obj.getString("path"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error creating project", e)
            null
        }
    }

    suspend fun browseDirectory(dir: String? = null): FsBrowseResult? = withContext(Dispatchers.IO) {
        try {
            val url = if (!dir.isNullOrBlank()) {
                "$baseUrl/api/fs/browse?dir=${java.net.URLEncoder.encode(dir, "UTF-8")}"
            } else {
                "$baseUrl/api/fs/browse"
            }
            val request = Request.Builder().url(url).get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val bodyStr = response.body?.string() ?: return@withContext null
                val obj = JSONObject(bodyStr)
                val current = obj.optString("currentPath", "")
                val parent = obj.optString("parentPath", "")
                val home = obj.optString("homePath", "")
                val dirsArr = obj.optJSONArray("directories") ?: JSONArray()
                val dirs = mutableListOf<ProjectItem>()
                for (i in 0 until dirsArr.length()) {
                    val d = dirsArr.getJSONObject(i)
                    dirs.add(ProjectItem(d.optString("name"), d.optString("path")))
                }
                val itemsArr = obj.optJSONArray("items") ?: JSONArray()
                val items = mutableListOf<FsItemNode>()
                for (i in 0 until itemsArr.length()) {
                    val itemObj = itemsArr.getJSONObject(i)
                    items.add(
                        FsItemNode(
                            name = itemObj.optString("name"),
                            path = itemObj.optString("path"),
                            isDir = itemObj.optBoolean("isDir"),
                            size = itemObj.optLong("size", 0),
                            modTime = itemObj.optLong("modTime", 0),
                            ext = itemObj.optString("ext", "")
                        )
                    )
                }
                FsBrowseResult(current, parent, home, dirs, items)
            }
        } catch (e: Exception) {
            Log.e(TAG, "browseDirectory failed: ${e.message}")
            null
        }
    }

    suspend fun createDirectory(path: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("path", path)
            }.toString()
            val request = Request.Builder()
                .url("$baseUrl/api/fs/mkdir")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(request).execute().use { response ->
                response.isSuccessful
            }
        } catch (e: Exception) {
            Log.e(TAG, "createDirectory failed: ${e.message}")
            false
        }
    }

    suspend fun getFileTree(dir: String? = null): List<FileNode> = withContext(Dispatchers.IO) {
        try {
            val url = if (!dir.isNullOrBlank()) "$baseUrl/api/tree?dir=${java.net.URLEncoder.encode(dir, "UTF-8")}" else "$baseUrl/api/tree"
            val request = Request.Builder()
                .url(url)
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext emptyList()
                val bodyStr = response.body?.string() ?: return@withContext emptyList()
                parseFileNodes(JSONArray(bodyStr))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error getting file tree", e)
            emptyList()
        }
    }

    private fun parseFileNodes(array: JSONArray): List<FileNode> {
        val list = mutableListOf<FileNode>()
        for (i in 0 until array.length()) {
            val obj = array.getJSONObject(i)
            val childrenArr = obj.optJSONArray("children")
            val children = if (childrenArr != null) parseFileNodes(childrenArr) else emptyList()

            list.add(
                FileNode(
                    name = obj.getString("name"),
                    path = obj.getString("path"),
                    isDir = obj.getBoolean("isDir"),
                    size = obj.optLong("size", 0),
                    children = children
                )
            )
        }
        return list
    }

    /**
     * One folder's entries for the IDE sidebar (folders come without children). With the [etag] of the last listing an
     * unchanged folder answers [TreeLevelResult.NotModified] without the bridge reading it.
     */
    suspend fun listTreeLevel(dir: String, etag: String?): TreeLevelResult {
        val url = "$baseUrl/api/tree?depth=1&dir=${java.net.URLEncoder.encode(dir, "UTF-8")}"
        val request = Request.Builder().url(url).get().apply { if (!etag.isNullOrBlank()) header("If-None-Match", etag) }.build()
        return try {
            client.newCall(request).executeCancellable { response ->
                when {
                    response.code == 304 -> TreeLevelResult.NotModified
                    !response.isSuccessful -> TreeLevelResult.Failed(errorText(response))
                    else -> TreeLevelResult.Listing(
                        entries = parseFileNodes(JSONArray(response.body?.string().orEmpty())),
                        etag = response.header("ETag"),
                        truncated = response.header("X-Tree-Truncated") == "1",
                        legacy = response.header("X-Tree-Depth") != "1"
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Listing $dir failed: ${e.message}")
            TreeLevelResult.Failed(L.daemon.ideApiClient.theIdeBridgeIsNotReachable)
        }
    }

    /**
     * Reads a file as text, refusing anything over [maxBytes]: the bridge answers 413 before sending it (an older bridge
     * sends it anyway and the read stops one byte past the limit), so nothing bigger is ever held in memory.
     */
    suspend fun readFileLimited(path: String, maxBytes: Long): FileReadOutcome {
        if (isCloudPath(path)) return readCloudFileLimited(stripCloudPrefix(path), maxBytes)
        val url = "$baseUrl/api/file/read?path=${java.net.URLEncoder.encode(path, "UTF-8")}&max=$maxBytes"
        return try {
            client.newCall(Request.Builder().url(url).get().build()).executeCancellable { response ->
                val category = response.header("X-File-Category")
                val declared = response.header("X-File-Size")?.toLongOrNull()
                val body = response.body
                when {
                    response.code == 413 -> FileReadOutcome.TooLarge(declared ?: -1, category.orEmpty())
                    !response.isSuccessful || body == null -> FileReadOutcome.Failed(errorText(response))
                    (declared ?: body.contentLength()) > maxBytes ->
                        FileReadOutcome.TooLarge(declared ?: body.contentLength(), category.orEmpty())
                    else -> {
                        val source = body.source()
                        if (source.request(maxBytes + 1)) {
                            FileReadOutcome.TooLarge(-1, category.orEmpty())
                        } else {
                            val bytes = source.readByteArray()
                            val text = String(bytes, body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8)
                            val cat = category ?: if (text.contains('\u0000')) "binary" else "text"
                            val mime = response.header("X-File-Mime") ?: response.header("Content-Type") ?: "text/plain"
                            FileReadOutcome.Ok(FileReadResult(content = text, category = cat, mimeType = mime), bytes.size.toLong())
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error reading file: $path", e)
            FileReadOutcome.Failed(e.message ?: L.daemon.ideApiClient.readFailed)
        }
    }

    /**
     * Reads a file from the Cloud (dsh-bridge) host into a temporary file, then decodes it as strict UTF-8.
     * The temp file is always deleted; nothing over [maxBytes] is kept, and binary/invalid UTF-8 content is
     * reported as a binary [FileReadOutcome.Ok] instead of being mangled.
     */
    /** Thrown from the download progress callback to stop a Cloud file that grows past its limit. */
    private class CloudFileTooLarge(val size: Long) : java.io.IOException("file too large")

    private suspend fun readCloudFileLimited(remotePath: String, maxBytes: Long): FileReadOutcome {
        var temp: File? = null
        return try {
            // ask first: a file the host already reports as too big is never downloaded at all
            val stat = FileExplorerApi.cloud.stat(remotePath).getOrNull()
            if (stat != null && stat.size > maxBytes) return FileReadOutcome.TooLarge(stat.size, "text")
            val tmp = withContext(Dispatchers.IO) {
                File.createTempFile("cloud_ide_", ".tmp").also { temp = it }
            }
            // and enforce the limit while it streams: a stale or lying size must never fill the disk.
            // download() catches exceptions from its progress callback and turns them into an FsResult,
            // so the size abort is recognised from that error (and the temp length as a fallback).
            val r = try {
                FileExplorerApi.cloud.download(remotePath, tmp) { done, _ ->
                    if (done > maxBytes) throw CloudFileTooLarge(done)
                }
            } catch (_: CloudFileTooLarge) {
                return FileReadOutcome.TooLarge(maxBytes + 1, if (isProbablyBinary(tmp)) "binary" else "text")
            }
            if (!r.ok) {
                if (r.error?.contains("too large") == true || tmp.length() > maxBytes) {
                    return FileReadOutcome.TooLarge(maxBytes + 1, if (isProbablyBinary(tmp)) "binary" else "text")
                }
                return FileReadOutcome.Failed(r.error ?: L.daemon.ideApiClient.readFailed)
            }
            if (tmp.length() > maxBytes) {
                return FileReadOutcome.TooLarge(tmp.length(), if (isProbablyBinary(tmp)) "binary" else "text")
            }
            val bytes = withContext(Dispatchers.IO) { tmp.readBytes() }
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            val text = try {
                decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
            } catch (_: java.nio.charset.CharacterCodingException) {
                // not valid UTF-8: a binary file, never a mangled edit buffer
                return FileReadOutcome.Ok(
                    FileReadResult(
                        content = String(bytes, Charsets.ISO_8859_1),
                        category = "binary",
                        mimeType = "application/octet-stream"
                    ),
                    bytes.size.toLong()
                )
            }
            val binary = text.contains('\u0000')
            FileReadOutcome.Ok(
                FileReadResult(
                    content = text,
                    category = if (binary) "binary" else "text",
                    mimeType = if (binary) "application/octet-stream" else "text/plain"
                ),
                bytes.size.toLong()
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error reading cloud file: $remotePath", e)
            FileReadOutcome.Failed(e.message ?: L.daemon.ideApiClient.readFailed)
        } finally {
            temp?.let { runCatching { it.delete() } }
        }
    }

    /** A cheap binary sniff: a NUL byte in the first 4 KB. */
    private fun isProbablyBinary(file: File): Boolean = try {
        val buf = ByteArray(4096)
        val n = file.inputStream().use { it.read(buf) }
        n > 0 && buf.copyOf(n).any { it == 0.toByte() }
    } catch (_: Exception) {
        false
    }

    /** The file's text, or null when it cannot be read or is over [READ_SAFETY_CAP_BYTES]. */
    suspend fun readFileDetailed(path: String): FileReadResult? =
        (readFileLimited(path, READ_SAFETY_CAP_BYTES) as? FileReadOutcome.Ok)?.result
    suspend fun readFile(path: String): String? = readFileDetailed(path)?.content

    suspend fun saveFileDetailed(
        path: String,
        content: String,
        expectedHash: String? = null,
        force: Boolean = false
    ): FileSaveResult = withContext(Dispatchers.IO) {
        if (isCloudPath(path)) return@withContext saveCloudFile(stripCloudPrefix(path), content, expectedHash, force)
        try {
            val payload = kotlinx.serialization.json.buildJsonObject {
                put("path", kotlinx.serialization.json.JsonPrimitive(path))
                put("content", kotlinx.serialization.json.JsonPrimitive(content))
                if (!expectedHash.isNullOrBlank()) {
                    put("expectedHash", kotlinx.serialization.json.JsonPrimitive(expectedHash))
                }
                if (force) {
                    put("force", kotlinx.serialization.json.JsonPrimitive(true))
                }
            }.toString()
            Log.d(TAG, "[saveFileDetailed] Sending save request: url=$baseUrl/api/file/save, path='$path', contentLength=${content.length}, force=$force, expectedHash=$expectedHash")
            val request = Request.Builder()
                .url("$baseUrl/api/file/save")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(request).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                Log.d(TAG, "[saveFileDetailed] Response code=${response.code}, body=$bodyStr")
                if (response.code == 409) {
                    val json = try { JSONObject(bodyStr) } catch (_: Exception) { JSONObject() }
                    val diskHash = json.optString("diskHash")
                    val diskContent = json.optString("diskContent")
                    val msg = json.optString("message", "File on disk has been modified externally")
                    FileSaveResult.Conflict(diskHash = diskHash, diskContent = diskContent, message = msg)
                } else if (response.isSuccessful) {
                    val json = try { JSONObject(bodyStr) } catch (_: Exception) { JSONObject() }
                    val hash = json.optString("hash").ifBlank { computeSha256(content) }
                    FileSaveResult.Success(path = path, hash = hash)
                } else {
                    FileSaveResult.Error("Save failed with HTTP ${response.code}: $bodyStr")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error saving file: $path", e)
            FileSaveResult.Error(e.message ?: "Network error saving file")
        }
    }

    /**
     * Writes [content] to the Cloud (dsh-bridge) host. Uploads the UTF-8 bytes with `conflict=overwrite`
     * (the editor already resolved conflicts against the tab's hash); a hash mismatch is reported as a
     * [FileSaveResult.Conflict] with the current disk text so the editor's normal conflict UI applies.
     */
    private suspend fun saveCloudFile(
        remotePath: String,
        content: String,
        expectedHash: String?,
        force: Boolean
    ): FileSaveResult {
        return try {
            // the same conflict rule as a local save: the disk copy may not have changed under the editor.
            // If the existing remote file cannot be read or verified, NEVER overwrite blindly (no silent
            // data loss): abort with an error unless the overwrite was explicitly forced.
            if (!force && !expectedHash.isNullOrBlank()) {
                val current = readFileLimited(toCloudIdePath(remotePath), READ_SAFETY_CAP_BYTES)
                when (current) {
                    is FileReadOutcome.Ok -> {
                        val diskHash = computeSha256(current.result.content)
                        if (diskHash != expectedHash) {
                            return FileSaveResult.Conflict(
                                diskHash = diskHash,
                                diskContent = current.result.content,
                                message = "File on disk has been modified externally"
                            )
                        }
                    }
                    is FileReadOutcome.TooLarge ->
                        return FileSaveResult.Error("The file on the Cloud host is too large to verify before saving; review it and try again")
                    is FileReadOutcome.Failed ->
                        return FileSaveResult.Error("Could not verify the file on the Cloud host before saving: ${current.message}")
                }
            }
            val bytes = content.toByteArray(Charsets.UTF_8)
            val upload = FileExplorerApi.cloud.upload(
                input = { java.io.ByteArrayInputStream(bytes) },
                length = bytes.size.toLong(),
                targetPath = remotePath,
                conflict = "overwrite"
            )
            if (upload.ok) {
                FileSaveResult.Success(path = toCloudIdePath(remotePath), hash = computeSha256(content))
            } else {
                FileSaveResult.Error(upload.error ?: "Cloud save failed")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error saving cloud file: $remotePath", e)
            FileSaveResult.Error(e.message ?: "Network error saving file")
        }
    }

    suspend fun saveFile(
        path: String,
        content: String,
        expectedHash: String? = null,
        force: Boolean = false
    ): Boolean {
        return saveFileDetailed(path, content, expectedHash, force) is FileSaveResult.Success
    }

    suspend fun patchFile(path: String, startLine: Int, endLine: Int, replacement: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("path", path)
                put("startLine", startLine)
                put("endLine", endLine)
                put("replacement", replacement)
            }.toString()
            val request = Request.Builder()
                .url("$baseUrl/api/file/patch")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(request).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            Log.e(TAG, "Error patching file: $path", e)
            false
        }
    }

    suspend fun createFileOrDir(path: String, isDir: Boolean): Boolean = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("path", path)
                put("isDir", isDir)
            }.toString()
            val request = Request.Builder()
                .url("$baseUrl/api/file/create")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(request).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            false
        }
    }

    suspend fun deleteFileOrDir(path: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("path", path)
            }.toString()
            val request = Request.Builder()
                .url("$baseUrl/api/file/delete")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(request).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            false
        }
    }

    suspend fun renameFileOrDir(path: String, newPath: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("path", path)
                put("newPath", newPath)
            }.toString()
            val request = Request.Builder()
                .url("$baseUrl/api/file/rename")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(request).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            false
        }
    }

    suspend fun copyFileOrDir(sourcePath: String, targetPath: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("sourcePath", sourcePath)
                put("targetPath", targetPath)
            }.toString()
            val request = Request.Builder()
                .url("$baseUrl/api/file/copy")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(request).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            Log.e(TAG, "copyFileOrDir failed: ${e.message}")
            false
        }
    }

    suspend fun searchCode(query: String, dir: String? = null): List<SearchMatch> = withContext(Dispatchers.IO) {
        try {
            val encodedQ = java.net.URLEncoder.encode(query, "UTF-8")
            val url = if (!dir.isNullOrBlank()) {
                "$baseUrl/api/search?q=$encodedQ&dir=${java.net.URLEncoder.encode(dir, "UTF-8")}"
            } else {
                "$baseUrl/api/search?q=$encodedQ"
            }

            val request = Request.Builder().url(url).get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext emptyList()
                val bodyStr = response.body?.string() ?: return@withContext emptyList()
                val array = JSONArray(bodyStr)
                val matches = mutableListOf<SearchMatch>()
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    matches.add(
                        SearchMatch(
                            path = obj.getString("path"),
                            lineNumber = obj.getInt("lineNumber"),
                            lineText = obj.getString("lineText")
                        )
                    )
                }
                matches
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun getEffectiveConfigPath(): String {
        return "~/.gemini/config/mcp_config.json"
    }

    suspend fun getMcpConfig(): String? = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder().url("$baseUrl/api/mcp/config").get().build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string() ?: return@use null
                    if (body.trim().startsWith("{")) {
                        val obj = JSONObject(body)
                        if (obj.has("content")) return@withContext obj.getString("content")
                        return@withContext body
                    }
                    return@withContext body
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "getMcpConfig via /api/mcp/config failed: ${e.message}")
        }
        // Only the bridge knows which AGY configuration belongs to this host.
        null
    }

    suspend fun saveMcpConfig(content: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("content", content)
            }.toString()
            val req = Request.Builder()
                .url("$baseUrl/api/mcp/config")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) return@withContext true
            }
        } catch (e: Exception) {
            Log.w(TAG, "saveMcpConfig via /api/mcp/config failed: ${e.message}")
        }
        // Never mirror a failed write into a legacy profile.
        false
    }

    /** `GET /api/mcp/agy-tools`: enabled tools per AGY MCP server (empty on older bridges). */
    suspend fun getAgyMcpTools(): Map<String, List<ai.antigem.domain.model.McpToolInfo>> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder().url("$baseUrl/api/mcp/agy-tools").get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext emptyMap()
                val body = resp.body?.string() ?: return@withContext emptyMap()
                val obj = runCatching { JSONObject(body) }.getOrNull() ?: return@withContext emptyMap()
                if (!obj.optBoolean("success", false)) return@withContext emptyMap()
                val toolsObj = obj.optJSONObject("tools") ?: return@withContext emptyMap()
                val result = linkedMapOf<String, List<ai.antigem.domain.model.McpToolInfo>>()
                val keys = toolsObj.keys()
                while (keys.hasNext()) {
                    val server = keys.next()
                    val arr = toolsObj.optJSONArray(server) ?: continue
                    val tools = mutableListOf<ai.antigem.domain.model.McpToolInfo>()
                    for (i in 0 until arr.length()) {
                        val t = arr.optJSONObject(i) ?: continue
                        val name = t.optString("name").trim()
                        if (name.isEmpty()) continue
                        tools.add(ai.antigem.domain.model.McpToolInfo(
                            name = name,
                            description = t.optString("description"),
                            inputSchema = t.optString("inputSchema")
                        ))
                    }
                    result[server] = tools
                }
                return@withContext result
            }
        } catch (e: Exception) {
            Log.w(TAG, "getAgyMcpTools via /api/mcp/agy-tools failed: ${e.message}")
        }
        emptyMap()
    }
}
