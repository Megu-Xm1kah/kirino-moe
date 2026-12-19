package ai.antigem.data.agent.local

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** One message of a Local chat. [role]: "user", "assistant", or "summary" (a compaction: what replaced the older ones). */
@Serializable
data class LocalMessage(
    val id: String,
    val role: String,
    val content: String,
    val thought: String? = null,
    /** User: images sent with it (JPEG copies in the app's files, see [LocalChatStore.saveImage]). */
    val images: List<String> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    /** Assistant: tokens of the conversation after this answer, and how long it took. */
    val totalTokens: Int = 0,
    val outputTokens: Int = 0,
    val durationMs: Long = 0,
    /** Assistant: the model that wrote it; an answer that ended with an error says so. */
    val modelId: String? = null,
    val error: Boolean = false
)

/**
 * A Local chat as saved on the phone. The model sees [systemPrompt-from-settings] + the last "summary" message (if
 * any) + the user and assistant messages after it; everything before stays only for reading.
 */
@Serializable
data class LocalChat(
    val id: String,
    val title: String,
    val modelId: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val archived: Boolean = false,
    val messages: List<LocalMessage> = emptyList(),
    /** Tokens the model's conversation held after the last answer (0 = not known yet). */
    val lastTokens: Int = 0
) {
    /** Index of the last compaction summary, or -1. */
    val summaryIndex: Int get() = messages.indexOfLast { it.role == "summary" }

    /** What the model sees: the summary (if any) and the user / assistant messages after it, without failed answers. */
    fun visible(): Pair<String?, List<LocalMessage>> {
        val i = summaryIndex
        val summary = if (i >= 0) messages[i].content else null
        return summary to messages.drop(i + 1).filter { (it.role == "user" || it.role == "assistant") && !it.error }
    }
}

/** Local chats, one JSON file each in the app's private files (nothing leaves the phone). */
class LocalChatStore(context: Context) {
    private val dir = File(context.applicationContext.filesDir, "local_chats").apply { mkdirs() }
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    /** Serializes saves of one chat: callers write the same chat from independent IO coroutines. */
    private val saveLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()

    private fun file(id: String) = File(dir, id.replace(Regex("[^A-Za-z0-9_.-]"), "_") + ".json")

    fun list(): List<LocalChat> = dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty()
        .mapNotNull { f -> runCatching { json.decodeFromString(LocalChat.serializer(), f.readText()) }.getOrNull() }
        .sortedByDescending { it.updatedAt }

    fun load(id: String): LocalChat? = file(id).takeIf { it.isFile }?.let { f ->
        runCatching { json.decodeFromString(LocalChat.serializer(), f.readText()) }.getOrNull()
    }

    fun save(chat: LocalChat) {
        val f = file(chat.id)
        val lock = saveLocks.getOrPut(chat.id) { Any() }
        synchronized(lock) {
            val tmp = File(f.parentFile, f.name + "." + System.nanoTime() + ".tmp")
            tmp.writeText(json.encodeToString(LocalChat.serializer(), chat))
            if (!tmp.renameTo(f)) {
                f.writeText(json.encodeToString(LocalChat.serializer(), chat))
                tmp.delete()
            }
        }
    }

    fun delete(id: String) {
        load(id)?.messages?.flatMap { it.images }?.forEach { File(it).delete() }
        file(id).delete()
    }

    private val mediaDir = File(dir, "media").apply { mkdirs() }

    /** Keeps an image the user sent (shrunk to at most 1536 px, JPEG) and returns its path; null when it can't be read. */
    fun saveImage(bytes: ByteArray): String? {
        var bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val scale = 1536f / maxOf(bmp.width, bmp.height)
        if (scale < 1f) bmp = android.graphics.Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1), (bmp.height * scale).toInt().coerceAtLeast(1), true)
        val f = File(mediaDir, java.util.UUID.randomUUID().toString() + ".jpg")
        return runCatching {
            f.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }
            f.absolutePath
        }.getOrNull()
    }
}
