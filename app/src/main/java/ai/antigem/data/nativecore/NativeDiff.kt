package ai.antigem.data.nativecore

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The native line and word diff engine (`rust/kirino-core/src/diff.rs`, the `similar` crate) behind JNI.
 *
 * Line ops carry line indices; word ops carry UTF-16 ranges in the old and the new line, ready for an
 * AnnotatedString. Null when the library is missing or a payload is invalid.
 */
object NativeDiff {
    // Tags: must match diff::DiffTag.
    const val EQUAL = 0
    const val INSERT = 1
    const val DELETE = 2
    const val REPLACE = 3

    /** Magic and format version: "KDF" + version 1. Must match `diff::DIFF_MAGIC`. */
    private const val MAGIC = 0x4B444601

    /** One line-level op: line indices and counts. */
    data class LineOp(val tag: Int, val oldStart: Int, val oldLen: Int, val newStart: Int, val newLen: Int)

    /** One word-level op: UTF-16 ranges in the old and the new line. */
    data class WordOp(val tag: Int, val oldStart: Int, val oldEnd: Int, val newStart: Int, val newEnd: Int)

    @JvmStatic
    private external fun nativeDiffLines(oldText: String, newText: String, patience: Boolean): ByteArray?

    @JvmStatic
    private external fun nativeDiffWords(oldText: String, newText: String): ByteArray?

    /** Line diff with Myers ([patience] false) or Patience (true). */
    fun diffLines(oldText: String, newText: String, patience: Boolean = true): List<LineOp>? {
        if (!KirinoCoreLib.isAvailable) return null
        val bytes = runCatching { nativeDiffLines(oldText, newText, patience) }.getOrNull() ?: return null
        return runCatching {
            val values = decode(bytes) ?: return null
            values.map { LineOp(it[0], it[1], it[2], it[3], it[4]) }
        }.getOrNull()
    }

    /** Word diff of two lines (Unicode word boundaries), with UTF-16 ranges. */
    fun diffWords(oldText: String, newText: String): List<WordOp>? {
        if (!KirinoCoreLib.isAvailable) return null
        val bytes = runCatching { nativeDiffWords(oldText, newText) }.getOrNull() ?: return null
        return runCatching {
            val values = decode(bytes) ?: return null
            values.map { WordOp(it[0], it[1], it[2], it[3], it[4]) }
        }.getOrNull()
    }

    /** Decodes `magic, count, then five values per op (tag first)`. */
    private fun decode(bytes: ByteArray): List<IntArray>? {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (buffer.int != MAGIC) return null
        val count = buffer.int
        // every op takes a tag plus four ints, so a count larger than the payload is corrupt
        if (count < 0 || count > bytes.size / 17) return null
        val ops = ArrayList<IntArray>(count)
        repeat(count) {
            val tag = buffer.get().toInt() and 0xFF
            val values = intArrayOf(tag, buffer.int, buffer.int, buffer.int, buffer.int)
            if (values.any { it < 0 }) return null
            ops.add(values)
        }
        if (buffer.hasRemaining()) return null
        return ops
    }
}
