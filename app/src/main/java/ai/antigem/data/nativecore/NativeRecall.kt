package ai.antigem.data.nativecore

import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The native hybrid recall ranker (`rust/kirino-core/src/recall.rs`) behind JNI: BM25 over document text plus
 * cosine similarity over vectors, mixed by weight.
 *
 * The request travels as one JSON document and the answer as `(index, score)` pairs. Null when the library is
 * missing or a payload is invalid, so callers keep their own ordering.
 */
object NativeRecall {
    /** Magic and format version of the hit list: "KRE" + version 1. Must match `recall::RECALL_MAGIC`. */
    private const val MAGIC = 0x4B524501

    /** A local document: its text and, when available, its embedding. */
    data class Document(val text: String, val vector: List<Float> = emptyList())

    /** One recalled document: its position in the input list and its hybrid score. */
    data class Hit(val index: Int, val score: Float)

    @JvmStatic
    private external fun nativeRecall(requestJson: String): ByteArray?

    /**
     * Ranks [documents] for [query] and returns the best [topK] with a positive score. [queryVector] enables the
     * cosine half; documents without a vector of the same size only get their BM25 score.
     */
    fun recall(
        query: String,
        documents: List<Document>,
        topK: Int = 10,
        bm25Weight: Double = 1.0,
        cosineWeight: Double = 1.0,
        queryVector: List<Float> = emptyList()
    ): List<Hit>? {
        if (!KirinoCoreLib.isAvailable) return null
        // NaN / Infinity are not JSON: the JSONObject version failed on them too (no ranking)
        if (!bm25Weight.isFinite() || !cosineWeight.isFinite()) return null
        if (queryVector.any { !it.isFinite() } || documents.any { d -> d.vector.any { !it.isFinite() } }) return null
        // Written by hand: the JSONObject/JSONArray tree would hold a copy of every text and vector, and its
        // toString another one, before JNI copies the request into Rust.
        val request = StringBuilder(64 + query.length + documents.sumOf { it.text.length + 32 * it.vector.size })
            .append("{\"query\":").append(JSONObject.quote(query))
            .append(",\"topK\":").append(topK)
            .append(",\"bm25Weight\":").append(bm25Weight)
            .append(",\"cosineWeight\":").append(cosineWeight)
        if (queryVector.isNotEmpty()) {
            request.append(",\"queryVector\":[")
            queryVector.forEachIndexed { i, v -> if (i > 0) request.append(','); request.append(v) }
            request.append(']')
        }
        request.append(",\"documents\":[")
        documents.forEachIndexed { i, document ->
            if (i > 0) request.append(',')
            request.append("{\"text\":").append(JSONObject.quote(document.text))
            if (document.vector.isNotEmpty()) {
                request.append(",\"vector\":[")
                document.vector.forEachIndexed { j, v -> if (j > 0) request.append(','); request.append(v) }
                request.append(']')
            }
            request.append('}')
        }
        request.append("]}")
        val bytes = runCatching { nativeRecall(request.toString()) }.getOrNull() ?: return null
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
            val score = buffer.float
            if (index < 0 || !score.isFinite()) return null
            hits.add(Hit(index, score))
        }
        if (buffer.hasRemaining()) return null
        return hits
    }
}
