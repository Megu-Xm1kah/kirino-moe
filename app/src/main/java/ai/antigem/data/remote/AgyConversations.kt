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
    data class Summary(val count: Int, val totalBytes: Long)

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
        Summary(reply.getJSONArray("conversations").length(), reply.getLong("totalBytes"))
    }

    suspend fun compact(dryRun: Boolean, undo: Boolean = false, deleteBackups: Boolean = false) = runCatching {
        request("/compact", JSONObject().put("ids", JSONArray()).put("dryRun", dryRun)
            .put("undo", undo).put("deleteBackups", deleteBackups)).getString("output")
    }

    suspend fun clean(dryRun: Boolean) = runCatching {
        request("/clean", JSONObject().put("olderThan", "30d").put("dryRun", dryRun)).getString("output")
    }
}
