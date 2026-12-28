package ai.antigem.data.remote

import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.i18n.L
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

object AgyConversations {
    data class Conversation(
        val id: String,
        val title: String,
        val sizeBytes: Long,
        val modified: String,
        val status: String
    )

    data class Summary(val conversations: List<Conversation>, val totalBytes: Long) {
        val count get() = conversations.size
    }

    private suspend fun request(path: String, body: JSONObject? = null) = withContext(Dispatchers.IO) {
        val base = AuthPreferences.currentBridgeHttpUrl.trimEnd('/')
        val request = Request.Builder().url("$base/api/agy/conversations$path")
        if (body != null) request.post(body.toString().toRequestBody("application/json".toMediaType()))
        AgyBridgeService.instance.client.newCall(request.build()).execute().use { response ->
            val reply = JSONObject(response.body?.string().orEmpty())
            if (!response.isSuccessful || !reply.optBoolean("success")) {
                error(reply.optString("error").ifBlank { L.agents.agyStorageCard.failure })
            }
            reply
        }
    }

    suspend fun summary(): Result<Summary> = runCatching {
        val reply = request("")
        val rows = reply.getJSONArray("conversations")
        val conversations = List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            Conversation(
                id = row.getString("id"),
                title = row.optString("title"),
                sizeBytes = row.getLong("sizeBytes"),
                modified = row.optString("modified"),
                status = row.optString("status")
            )
        }
        Summary(conversations, reply.getLong("totalBytes"))
    }

    suspend fun compact(
        dryRun: Boolean,
        undo: Boolean = false,
        deleteBackups: Boolean = false,
        ids: List<String> = emptyList()
    ) = runCatching {
        require(!undo || ids.isNotEmpty())
        request("/compact", JSONObject().put("ids", JSONArray(ids)).put("dryRun", dryRun)
            .put("undo", undo).put("deleteBackups", deleteBackups)).getString("output")
    }

    suspend fun clean(dryRun: Boolean) = runCatching {
        request("/clean", JSONObject().put("ids", JSONArray()).put("olderThan", "30d")
            .put("dryRun", dryRun)).getString("output")
    }
}
