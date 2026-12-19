package ai.antigem.data.nativecore

import org.json.JSONArray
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
        val request = runCatching {
            JSONObject().apply {
                put("query", query)
                put("topK", topK)
                put("bm25Weight", bm25Weight)
                put("cosineWeight", cosineWeight)
                if (queryVector.isNotEmpty()) put("queryVector", JSONArray(queryVector))
                put("documents", JSONArray().apply {
                    documents.forEach { document ->
                        put(JSONObject().apply {
                            put("text", document.text)
                            if (document.vector.isNotEmpty()) put("vector", JSONArray(document.vector))
                        })
                    }
                })
            }.toString()
        }.getOrNull() ?: return null
        val bytes = runCatching { nativeRecall(request) }.getOrNull() ?: return null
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
