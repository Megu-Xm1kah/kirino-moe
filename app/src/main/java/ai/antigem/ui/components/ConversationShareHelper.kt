package ai.antigem.ui.components

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.util.Log
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.core.content.FileProvider
import ai.antigem.data.remote.AgyHubClient
import ai.antigem.domain.chat.TrajectoryEngine
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import exa.language_server_pb.Step
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import ai.antigem.i18n.L

data class SharedConversationData(
    val title: String,
    val conversationId: String,
    val exportedAt: String,
    val modelId: String = "gemini",
    val messages: List<ChatMessage>,
    val rawSteps: List<Step> = emptyList()
)

object ConversationShareHelper {
    private const val TAG = "ConversationShare"

    suspend fun shareConversation(
        context: Context,
        conversationId: String,
        title: String,
        /** Set for a Claude / OpenCode / Codex chat (loads from that agent); null for Antigravity (loads from the hub). */
        loadAgentMessages: (suspend () -> List<ChatMessage>)? = null,
        agyHubClient: AgyHubClient = AgyHubClient(),
        snackbarHostState: SnackbarHostState? = null
    ) = withContext(Dispatchers.IO) {
        var pending: File? = null
        var published: File? = null
        try {
            val cacheDir = File(context.cacheDir, "shared_chats").apply { mkdirs() }
            // Recipients open the URI asynchronously. Retire old copies on subsequent shares.
            val cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000
            cacheDir.listFiles()?.filter { it.isFile && it.lastModified() < cutoff }?.forEach { it.delete() }
            val staged = File.createTempFile("export-", ".part", cacheDir)
            pending = staged
            val bridgeArchiveRes = ai.antigem.data.remote.AgyBridgeService.instance
                .downloadConversationArchive(conversationId, staged)
            val fileName = if (bridgeArchiveRes.isSuccess) {
                File(bridgeArchiveRes.getOrThrow().filename).name.also {
                    require(it.isNotBlank() && it != "." && it != "..")
                }
            } else {
                // Fallback to client-side trajectory assembly if bridge server is unreachable
                var rawSteps: List<Step>? = null
                val messages: List<ChatMessage> = if (loadAgentMessages != null) {
                    loadAgentMessages()
                } else {
                    val stepsRes = agyHubClient.getCascadeTrajectorySteps(conversationId)
                    if (stepsRes.isSuccess) {
                        val steps = stepsRes.getOrThrow()
                        rawSteps = steps
                        val engine = TrajectoryEngine()
                        engine.ingestStepsDirect(steps, conversationId)
                    } else {
                        withContext(Dispatchers.Main) {
                            AppToastHelper.showToast(L.components.conversationShareHelper.failedToLoadConversationValue(stepsRes.exceptionOrNull()?.message), ChatToastType.ERROR)
                        }
                        return@withContext
                    }
                }

                if (messages.isEmpty()) {
                    withContext(Dispatchers.Main) {
                        AppToastHelper.showToast(L.components.conversationShareHelper.noMessagesToShare, ChatToastType.INFO)
                    }
                    return@withContext
                }

                val sanitizedTitle = title.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(40).ifBlank { "conversation" }
                val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val fn = "${sanitizedTitle}_${timeStamp}.antigem"
                staged.bufferedWriter().use { generateAntigemJsonl(title, conversationId, rawSteps, messages, it) }
                fn
            }

            val shareFile = File(cacheDir, fileName)
            check(staged.renameTo(shareFile))
            published = shareFile
            val savedFileName = saveToDownloadsExports(context, fileName, shareFile)

            val shareUri = try {
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", shareFile)
            } catch (e: Exception) {
                Log.e(TAG, "FileProvider error: ${e.message}", e)
                Uri.fromFile(shareFile)
            }

            withContext(Dispatchers.Main) {
                if (launchShareChooser(context, shareUri, title, fileName)) published = null
                if (savedFileName == null) return@withContext

                if (snackbarHostState != null) {
                    kotlinx.coroutines.CoroutineScope(Dispatchers.Main).launch {
                        snackbarHostState.showSnackbar(
                            message = L.components.conversationShareHelper.savedfilenameSavedToDownloadsAntigem(savedFileName),
                            duration = SnackbarDuration.Short
                        )
                    }
                } else {
                    AppToastHelper.showToast(L.components.conversationShareHelper.savedfilenameSavedToDownloadsAntigem(savedFileName), ChatToastType.SUCCESS)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Share failed: ${e.message}", e)
            withContext(Dispatchers.Main) {
                AppToastHelper.showToast(L.components.conversationShareHelper.shareErrorMessage(e.message), ChatToastType.ERROR)
            }
        } finally {
            pending?.delete()
            published?.delete()
        }
    }

    private fun launchShareChooser(context: Context, uri: Uri, title: String, fileName: String): Boolean {
        try {
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "application/octet-stream"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "$title (Kirino Trajectory)")
                putExtra(Intent.EXTRA_TEXT, "Kirino Chat Trajectory: $title")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val chooser = Intent.createChooser(shareIntent, L.components.conversationShareHelper.shareAntigemChat).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            return true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to launch share chooser: ${e.message}")
            AppToastHelper.showToast(L.components.conversationShareHelper.couldNotOpenShareChooser, ChatToastType.ERROR)
            return false
        }
    }

    private fun saveToDownloadsExports(context: Context, fileName: String, source: File): String? {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val contentValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/AntiGem/Exports")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                val itemUri = checkNotNull(resolver.insert(collection, contentValues))
                try {
                    checkNotNull(resolver.openOutputStream(itemUri)).use { out ->
                        source.inputStream().use { it.copyTo(out) }
                    }
                    contentValues.clear()
                    contentValues.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    check(resolver.update(itemUri, contentValues, null, null) > 0)
                } catch (e: Exception) {
                    resolver.delete(itemUri, null, null)
                    throw e
                }
            } else {
                val downloadsDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "AntiGem/Exports")
                if (!downloadsDir.exists()) downloadsDir.mkdirs()
                val targetFile = File(downloadsDir, fileName)
                val partial = File.createTempFile("export-", ".part", downloadsDir)
                try {
                    source.copyTo(partial, overwrite = true)
                    check(partial.renameTo(targetFile))
                } finally {
                    partial.delete()
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed saving to Downloads/AntiGem/Exports: ${e.message}", e)
            return null
        }
        return fileName
    }

    private fun generateAntigemJsonl(
        title: String,
        conversationId: String,
        rawSteps: List<Step>?,
        messages: List<ChatMessage>,
        sb: java.io.Writer
    ) {
        val dateStr = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(Date())

        // Header Line
        val header = JSONObject().apply {
            put("version", 1)
            put("format", "antigem_trajectory")
            put("title", title)
            put("conversation_id", conversationId)
            put("exported_at", dateStr)
            put("step_count", rawSteps?.size ?: messages.size)
        }
        sb.append(header.toString()).append("\n")

        if (!rawSteps.isNullOrEmpty()) {
            rawSteps.forEachIndexed { idx, step ->
                val encodedBytes = Step.ADAPTER.encode(step)
                val base64 = Base64.encodeToString(encodedBytes, Base64.NO_WRAP)
                val lineObj = JSONObject().apply {
                    put("type", "proto_step")
                    put("index", idx)
                    put("data", base64)
                }
                sb.append(lineObj.toString()).append("\n")
            }
        } else {
            for (msg in messages) {
                val lineObj = JSONObject().apply {
                    put("type", "chat_message")
                    put("id", msg.id)
                    put("role", msg.role.name)
                    put("content", msg.content)
                    put("createdAt", msg.createdAt)
                }
                sb.append(lineObj.toString()).append("\n")
            }
        }

    }

    /**
     * Parses an incoming .antigem or .jsonl stream into SharedConversationData.
     */
    fun parseSharedConversation(inputStream: InputStream): SharedConversationData {
        val reader = BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8))
        var title = L.components.conversationShareHelper.sharedConversation
        var conversationId = "shared_${System.currentTimeMillis()}"
        var exportedAt = ""
        val steps = mutableListOf<Step>()
        val fallbackMessages = mutableListOf<ChatMessage>()

        reader.useLines { lines ->
            for (line in lines) {
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                try {
                    val json = JSONObject(trimmed)
                    if (json.optString("format") == "antigem_trajectory" || json.has("version")) {
                        title = json.optString("title", title)
                        conversationId = json.optString("conversation_id", conversationId)
                        exportedAt = json.optString("exported_at", "")
                        continue
                    }

                    val type = json.optString("type")
                    if (type == "proto_step" && json.has("data")) {
                        val base64 = json.getString("data")
                        val bytes = Base64.decode(base64, Base64.NO_WRAP)
                        val step = Step.ADAPTER.decode(bytes)
                        steps.add(step)
                    } else if (type == "chat_message" || json.has("role")) {
                        val id = json.optString("id", "msg_${System.currentTimeMillis()}_${fallbackMessages.size}")
                        val roleStr = json.optString("role", "ASSISTANT")
                        val role = try { MessageRole.valueOf(roleStr) } catch (_: Exception) { MessageRole.ASSISTANT }
                        val content = json.optString("content", json.optString("text", ""))
                        val createdAt = json.optLong("createdAt", json.optLong("timestamp", System.currentTimeMillis()))
                        fallbackMessages.add(
                            ChatMessage(
                                id = id,
                                conversationId = conversationId,
                                role = role,
                                content = content,
                                createdAt = createdAt
                            )
                        )
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Error parsing jsonl line: ${e.message}")
                }
            }
        }

        val messages = if (steps.isNotEmpty()) {
            val engine = TrajectoryEngine()
            engine.ingestStepsDirect(steps, conversationId)
        } else {
            fallbackMessages
        }

        return SharedConversationData(
            title = title,
            conversationId = conversationId,
            exportedAt = exportedAt,
            messages = messages,
            rawSteps = steps
        )
    }
}
