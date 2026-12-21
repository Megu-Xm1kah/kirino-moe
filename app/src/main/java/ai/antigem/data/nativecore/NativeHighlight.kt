package ai.antigem.data.nativecore

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The native IDE syntax highlighter (`rust/kirino-core/src/highlight.rs`) behind JNI.
 *
 * Spans use the same token kinds as `CodeSyntaxHighlighter.kt` and UTF-16 indices into the text. The engine is
 * incremental: it remembers each line's end state (inside a block comment or a string) and only rescans the
 * lines an edit can change. One handle is kept per open file in a small LRU, so closed editors release theirs.
 *
 * When the library is missing (32-bit phones, host tests) or a call fails, [spans] returns null and
 * `CodeSyntaxHighlighter` keeps using its Kotlin highlighter.
 */
object NativeHighlight {
    // Token kinds: must match highlight::HighlightKind.
    const val STRING = 0
    const val TAG = 1
    const val PROPERTY = 2
    const val NUMBER = 3
    const val CONTROL_KEYWORD = 4
    const val KEYWORD = 5
    const val TYPE = 6
    const val FUNCTION = 7
    const val COMMENT = 8

    /** Magic and format version: "KMH" + version 1. Must match `highlight::HIGHLIGHT_MAGIC`. */
    private const val MAGIC = 0x4B4D4801

    /** How many files keep a native engine (the least recently used one is released first). */
    private const val MAX_SESSIONS = 8

    /** One highlighted range: a UTF-16 code unit range `[start, end)` in the file. */
    data class Span(val kind: Int, val start: Int, val end: Int)

    @JvmStatic
    private external fun nativeCreate(ext: String): Long

    @JvmStatic
    private external fun nativeUpdate(handle: Long, text: String): ByteArray?

    @JvmStatic
    private external fun nativeDestroy(handle: Long)

    private class Session(val ext: String, @Volatile var handle: Long) : AutoCloseable {
        /** Last successful update: the same text again (a recomposition, a re-measure) skips the JNI copy. */
        var lastText: String? = null
        var lastSpans: List<Span>? = null

        override fun close() {
            // The session monitor also guards nativeUpdate: an eviction can never destroy the engine
            // between a caller's handle read and its use.
            synchronized(this) {
                val h = handle
                handle = 0L
                if (h != 0L) runCatching { nativeDestroy(h) }
            }
        }
    }

    // one engine per file, most recently used last; the eldest is closed when the map grows past the limit
    private val sessions = object : LinkedHashMap<String, Session>(MAX_SESSIONS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Session>): Boolean {
            if (size > MAX_SESSIONS) {
                eldest.value.close()
                return true
            }
            return false
        }
    }

    /**
     * Highlights [text] for [fileKey] (a file name) in language [ext], reusing the lines unchanged since the
     * previous call for the same file. Null when the library is missing or the payload is invalid.
     */
    fun spans(fileKey: String, text: String, ext: String): List<Span>? {
        if (!KirinoCoreLib.isAvailable) return null
        val session = synchronized(sessions) {
            val existing = sessions[fileKey]
            if (existing != null && existing.handle != 0L && existing.ext == ext) {
                existing
            } else {
                existing?.close()
                val handle = runCatching { nativeCreate(ext) }.getOrDefault(0L)
                if (handle == 0L) return null
                Session(ext, handle).also { sessions[fileKey] = it }
            }
        }
        // Only the unchanged-text case is free here: the engine rescans just the lines an edit touched, but JNI
        // still copies the whole file per call. Sending only the changed lines needs nativeUpdate to take a start
        // line (rust/kirino-core/src/{lib.rs,highlight.rs}).
        val cached = synchronized(session) { if (session.lastText == text) session.lastSpans else null }
        if (cached != null) return cached
        val bytes = synchronized(session) {
            val handle = session.handle
            if (handle == 0L) null else runCatching { nativeUpdate(handle, text) }.getOrNull()
        } ?: return null
        val spans = runCatching { decode(bytes) }.getOrNull() ?: return null
        synchronized(session) {
            session.lastText = text
            session.lastSpans = spans
        }
        return spans
    }

    private fun decode(bytes: ByteArray): List<Span>? {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (buffer.int != MAGIC) return null
        val count = buffer.int
        // every span takes nine bytes, so a count larger than the payload is corrupt
        if (count < 0 || count > bytes.size / 9) return null
        val spans = ArrayList<Span>(count)
        repeat(count) {
            val kind = buffer.get().toInt() and 0xFF
            val start = buffer.int
            val end = buffer.int
            if (start < 0 || end < start) return null
            spans.add(Span(kind, start, end))
        }
        if (buffer.hasRemaining()) return null
        return spans
    }
}
