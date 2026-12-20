package ai.antigem.data.notes

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

enum class NoteKind(val id: String) {
    NOTE("note"),
    TODO("todo");

    companion object {
        fun from(value: String?): NoteKind? = entries.firstOrNull { it.id.equals(value?.trim(), ignoreCase = true) }
    }
}

data class TodoItem(
    val id: String = newId(),
    val text: String = "",
    val done: Boolean = false
)

data class Note(
    val id: String = newId(),
    val kind: NoteKind = NoteKind.NOTE,
    val title: String = "",
    val text: String = "",
    val items: List<TodoItem> = emptyList(),
    val pinned: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt
) {
    val doneCount: Int get() = items.count { it.done }
    val isEmpty: Boolean get() = title.isBlank() && text.isBlank() && items.all { it.text.isBlank() }
}

private fun newId(): String = UUID.randomUUID().toString().replace("-", "").take(12)

/**
 * Notes and to-do lists, shared by the Notes screen and notes_mcp (AndroidLocalBridgeServer /notes).
 * Everything lives in memory as a StateFlow and is written to filesDir/notes/notes.json shortly after each change.
 */
object NotesRepository {
    private const val TAG = "NotesRepository"
    private const val SAVE_DELAY_MS = 400L

    private val lock = Any()
    private val saveLock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _notes = MutableStateFlow<List<Note>>(emptyList())
    val notes: StateFlow<List<Note>> = _notes.asStateFlow()

    @Volatile
    private var file: File? = null
    private var saveJob: Job? = null

    /** notes.json could not be read: nothing is written over it until [resolveCorrupt] (the user decided). */
    @Volatile
    private var corrupt = false

    /** The verified copy of the unreadable notes.json (null: none could be made). */
    @Volatile
    private var corruptBackup: File? = null

    /** True while an unreadable notes.json is kept and no change is saved (see [resolveCorrupt]). */
    val isCorrupt: Boolean get() = corrupt

    fun init(context: Context) {
        if (file != null) return
        synchronized(lock) {
            if (file != null) return
            val dir = File(context.applicationContext.filesDir, "notes").apply { mkdirs() }
            val f = File(dir, "notes.json")
            if (f.exists()) {
                try {
                    _notes.value = parse(f.readText())
                } catch (t: Throwable) {
                    // never start empty over an unreadable file: a copy is made and verified first (a silent
                    // empty start followed by a save would replace it), and saves stay off until the user decides
                    val aside = File(dir, "notes.corrupt-${System.currentTimeMillis()}.json")
                    val kept = verifiedCopy(f, aside)
                    corrupt = true
                    corruptBackup = aside.takeIf { kept }
                    if (kept) {
                        _notes.value = emptyList()
                        Log.w(TAG, "Could not read notes; kept a verified copy at ${aside.name}, starting empty (saving is off)", t)
                    } else {
                        Log.e(TAG, "Could not read notes and could not keep a verified copy: not saving over it", t)
                    }
                }
            }
            file = f
        }
    }

    /** A copy of [from] at [to], checked byte for byte (streamed: the bad file may be large). */
    private fun verifiedCopy(from: File, to: File): Boolean = runCatching {
        from.copyTo(to, overwrite = true)
        to.length() == from.length() &&
            java.security.MessageDigest.isEqual(sha256(from), sha256(to))
    }.getOrDefault(false)

    private fun sha256(f: File): ByteArray {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        f.inputStream().buffered().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest()
    }

    /**
     * The user's "retry" on an unreadable notes.json: parses it again. True when it read now (saving resumes);
     * false keeps everything as it is (the file is still unreadable).
     */
    fun retryCorrupt(): Boolean {
        synchronized(lock) {
            val f = file ?: return false
            if (!corrupt) return true
            return try {
                _notes.value = parse(f.readText())
                corrupt = false
                corruptBackup = null
                Log.i(TAG, "Notes file read again: saving resumes")
                true
            } catch (t: Throwable) {
                Log.w(TAG, "Notes file still unreadable", t)
                false
            }
        }
    }

    /**
     * The user chose "keep the backup and start fresh" for an unreadable notes.json: the verified backup stays
     * next to it and what is in memory now is saved over it. Returns false when there is no verified backup
     * (only [retryCorrupt] can help then) or nothing was corrupt.
     */
    fun resolveCorrupt(): Boolean {
        synchronized(lock) {
            if (!corrupt) return false
            if (corruptBackup?.isFile != true) return false
            corrupt = false
        }
        // the decision takes effect now: the in-memory notes replace the unreadable file
        scheduleSave()
        return true
    }

    // ---------------- reads ----------------

    fun get(id: String): Note? = _notes.value.firstOrNull { it.id == id }

    // ---------------- writes (each returns the stored result) ----------------

    fun create(
        kind: NoteKind,
        title: String = "",
        text: String = "",
        items: List<String> = emptyList(),
        pinned: Boolean = false
    ): Note {
        val now = System.currentTimeMillis()
        val note = Note(
            kind = kind,
            title = title,
            text = text,
            items = items.filter { it.isNotBlank() }.map { TodoItem(text = it.trim()) },
            pinned = pinned,
            createdAt = now,
            updatedAt = now
        )
        mutate { it + note }
        return note
    }

    /** Applies [change] to the note and bumps updatedAt. Returns null when there is no such note. */
    fun update(id: String, change: (Note) -> Note): Note? {
        var result: Note? = null
        mutate { list ->
            list.map { n ->
                if (n.id == id) change(n).copy(id = n.id, createdAt = n.createdAt, updatedAt = System.currentTimeMillis()).also { result = it } else n
            }
        }
        return result
    }

    fun delete(id: String): Note? {
        var removed: Note? = null
        mutate { list ->
            removed = list.firstOrNull { it.id == id }
            list.filterNot { it.id == id }
        }
        return removed
    }

    /** Puts back a deleted note as it was (for undo). */
    fun restore(note: Note) {
        mutate { list -> if (list.any { it.id == note.id }) list else list + note }
    }

    // ---------------- export / import (the Notes list's ⋮ menu) ----------------

    /** Every note in the notes.json format, for the user to keep as a file outside the app. */
    fun exportJson(): String = synchronized(lock) { serialize(_notes.value) }

    data class ImportResult(val added: Int, val updated: Int)

    /**
     * Merges a file made by [exportJson]: a note that isn't here yet is added, a note that is here keeps the newer copy
     * (by updatedAt). Nothing is deleted, so importing the same file twice changes nothing.
     */
    fun importJson(raw: String): Result<ImportResult> = runCatching {
        requireNotNull(JSONObject(raw).optJSONArray("notes")) { "Not a notes file" }
        val incoming = parse(raw).associateBy { it.id }
        var added = 0
        var updated = 0
        mutate { list ->
            val known = list.mapTo(HashSet()) { it.id }
            val merged = list.map { n ->
                val other = incoming[n.id]
                if (other != null && other.updatedAt > n.updatedAt) other.also { updated++ } else n
            }
            val fresh = incoming.values.filter { it.id !in known }
            added = fresh.size
            merged + fresh
        }
        ImportResult(added, updated)
    }

    private fun mutate(block: (List<Note>) -> List<Note>) {
        synchronized(lock) { _notes.value = block(_notes.value) }
        scheduleSave()
    }

    // ---------------- persistence ----------------

    private fun scheduleSave() {
        synchronized(lock) {
            // the unreadable file is kept: a change must not be written over it before the user decides
            if (corrupt) return
            saveJob?.cancel()
            saveJob = scope.launch {
                delay(SAVE_DELAY_MS)
                saveNow()
            }
        }
    }

    private fun saveNow() {
        if (corrupt) return
        val f = file ?: return
        // one save at a time, and a unique temp file: an older snapshot can never overwrite a newer one
        synchronized(saveLock) {
            if (corrupt) return
            val json = synchronized(lock) { serialize(_notes.value) }
            runCatching {
                val tmp = File(f.parentFile, "notes.json.${System.nanoTime()}.tmp")
                tmp.writeText(json)
                if (!tmp.renameTo(f)) {
                    f.writeText(json)
                    tmp.delete()
                }
            }.onFailure { Log.w(TAG, "Could not save notes", it) }
        }
    }

    fun toJson(note: Note, includeBody: Boolean = true): JSONObject = JSONObject().apply {
        put("id", note.id)
        put("kind", note.kind.id)
        put("title", note.title)
        if (includeBody) put("text", note.text)
        if (note.kind == NoteKind.TODO || note.items.isNotEmpty()) {
            if (includeBody) {
                put("items", JSONArray().apply {
                    note.items.forEachIndexed { index, item ->
                        put(JSONObject().apply {
                            put("id", item.id)
                            put("index", index)
                            put("text", item.text)
                            put("done", item.done)
                        })
                    }
                })
            }
            put("items_total", note.items.size)
            put("items_done", note.doneCount)
        }
        put("pinned", note.pinned)
        put("created_at", note.createdAt)
        put("updated_at", note.updatedAt)
    }

    private fun serialize(list: List<Note>): String = JSONObject().apply {
        put("version", 1)
        put("notes", JSONArray().apply { list.forEach { put(toJson(it)) } })
    }.toString()

    private fun parse(raw: String): List<Note> {
        val arr = JSONObject(raw).optJSONArray("notes") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val items = o.optJSONArray("items")?.let { a ->
                (0 until a.length()).mapNotNull { j ->
                    a.optJSONObject(j)?.let { t ->
                        TodoItem(id = t.optString("id").ifBlank { newId() }, text = t.optString("text"), done = t.optBoolean("done"))
                    }
                }
            } ?: emptyList()
            val created = o.optLong("created_at", System.currentTimeMillis())
            Note(
                id = o.optString("id").ifBlank { newId() },
                kind = NoteKind.from(o.optString("kind")) ?: NoteKind.NOTE,
                title = o.optString("title"),
                text = o.optString("text"),
                items = items,
                pinned = o.optBoolean("pinned"),
                createdAt = created,
                updatedAt = o.optLong("updated_at", created)
            )
        }
    }
}
