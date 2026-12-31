package ai.antigem.data.chat

import java.util.UUID
import org.json.JSONObject

internal data class WorkerConfig(
    val model: String? = null,
    val effort: String? = null,
    val display: String? = null,
    val mode: String? = null,
    val target: String? = null
) {
    fun asDispatch(action: String) = JSONObject().apply {
        put("version", 1)
        put("event", UUID.randomUUID().toString())
        put("action", action)
        put("model", model)
        put("effort", effort)
        put("display", display?.takeUnless { it == model || it.isBlank() })
        put("mode", mode)
        put("target", target)
    }
}
