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
class LocalChatStore internal constructor(private val dir: File) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, "local_chats"))
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private data class Entry(val summary: LocalChat, val images: Set<String>, val size: Long, val modified: Long)
    private val index = mutableMapOf<File, Entry>()
    private var sweepNeeded = true

    private fun remember(f: File, chat: LocalChat): Entry {
        val images = chat.messages.flatMapTo(mutableSetOf()) { it.images }
        val entry = Entry(chat.copy(messages = emptyList()), images, f.length(), f.lastModified())
        if (index.put(f, entry)?.images?.any { it !in images } == true) sweepNeeded = true
        return entry
    }

    private fun file(id: String) = File(dir, id.replace(Regex("[^A-Za-z0-9_.-]"), "_") + ".json")

    /** Only summaries and image references survive a cold scan. Never sweep an incomplete index. */
    @Synchronized fun list(): List<LocalChat> {
        val files = dir.listFiles { f -> f.name.endsWith(".json") } ?: return emptyList()
        if (index.keys.retainAll(files.toSet())) sweepNeeded = true
        val summaries = files.mapNotNull { f ->
            index[f]?.takeIf { it.size == f.length() && it.modified == f.lastModified() }?.summary
                ?: runCatching { remember(f, json.decodeFromString(LocalChat.serializer(), f.readText())).summary }.getOrNull()
        }
        if (sweepNeeded && summaries.size == files.size) {
            val used = index.values.flatMapTo(mutableSetOf()) { it.images }
            val media = mediaDir.listFiles()
            if (media != null) {
                sweepNeeded = false
                for (f in media) {
                    if (f.isFile && f.extension == "jpg" && f.absolutePath !in used && !f.delete()) sweepNeeded = true
                }
            }
        }
        return summaries.sortedByDescending { it.updatedAt }
    }

    fun load(id: String): LocalChat? = file(id).takeIf { it.isFile }?.let { f ->
        runCatching { json.decodeFromString(LocalChat.serializer(), f.readText()) }.getOrNull()
    }

    @Synchronized fun save(chat: LocalChat) {
        val f = file(chat.id)
        val tmp = File.createTempFile("chat", ".tmp", dir)
        try {
            tmp.writeText(json.encodeToString(LocalChat.serializer(), chat))
            if (!tmp.renameTo(f)) throw java.io.IOException("Cannot replace local chat")
            remember(f, chat)
        } finally {
            tmp.delete()
        }
    }

    @Synchronized fun delete(id: String) {
        val f = file(id)
        if (f.exists() && !f.delete()) throw java.io.IOException("Cannot delete local chat")
        index.remove(f)
        sweepNeeded = true
    }

    private val mediaDir = File(dir, "media").apply { mkdirs() }

    /** Keeps an image the user sent (shrunk to at most 1536 px, JPEG) and returns its path; null when it can't be read. */
    fun saveImage(bytes: ByteArray): String? {
        var bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val scale = 1536f / maxOf(bmp.width, bmp.height)
        if (scale < 1f) bmp = android.graphics.Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1), (bmp.height * scale).toInt().coerceAtLeast(1), true)
        val f = File(mediaDir, java.util.UUID.randomUUID().toString() + ".jpg")
        return runCatching {
            f.outputStream().use { check(bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it)) }
            sweepNeeded = true
            f.absolutePath
        }.onFailure { f.delete() }.getOrNull()
    }
}
