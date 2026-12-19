package ai.antigem.data.nativecore

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The native fuzzy and substring ranker (`rust/kirino-core/src/search.rs`, `nucleo-matcher`) behind JNI.
 *
 * [Hit]s are `(index, score)` pairs over the candidate list, best first. Null when the library is missing or a
 * payload is invalid, so callers keep their own filtering.
 */
object NativeSearch {
    /** Magic and format version of the hit list: "KSE" + version 1. Must match `search::SEARCH_MAGIC`. */
    private const val MAGIC = 0x4B534501

    /** A ranked candidate: its position in the input list and its match score. */
    data class Hit(val index: Int, val score: Long)

    @JvmStatic
    private external fun nativeFuzzyRank(pattern: String, candidates: Array<String>, topK: Int): ByteArray?

    @JvmStatic
    private external fun nativeSubstringRank(pattern: String, candidates: Array<String>, topK: Int): ByteArray?

    /** Fuzzy ranking; an empty pattern matches every candidate with score 0. */
    fun fuzzyRank(pattern: String, candidates: List<String>, topK: Int = 50): List<Hit>? =
        rank(pattern, candidates, topK, substring = false)

    /** Contiguous substring ranking. */
    fun substringRank(pattern: String, candidates: List<String>, topK: Int = 50): List<Hit>? =
        rank(pattern, candidates, topK, substring = true)

    private fun rank(pattern: String, candidates: List<String>, topK: Int, substring: Boolean): List<Hit>? {
        if (!KirinoCoreLib.isAvailable) return null
        val array = candidates.toTypedArray()
        val bytes = runCatching {
            if (substring) nativeSubstringRank(pattern, array, topK) else nativeFuzzyRank(pattern, array, topK)
        }.getOrNull() ?: return null
        return runCatching { decode(bytes) }.getOrNull()
    }

    private fun decode(bytes: ByteArray): List<Hit>? {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (buffer.int != MAGIC) return null
        val count = buffer.int
        // every hit takes an index and a score, so a count larger than the payload is corrupt
        if (count < 0 || count > bytes.size / 8) return null
        val hits = ArrayList<Hit>(count)
        repeat(count) {
            val index = buffer.int
            // scores are u32 in Rust; keep them unsigned in a Long
            val score = buffer.int.toLong() and 0xFFFFFFFFL
            if (index < 0) return null
            hits.add(Hit(index, score))
        }
        if (buffer.hasRemaining()) return null
        return hits
    }
}
