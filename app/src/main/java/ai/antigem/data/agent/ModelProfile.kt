package ai.antigem.data.agent

import android.content.Context
import ai.antigem.domain.model.AgentKind

/** Provider-qualified model ids. A blank stored mode explicitly keeps the current session mode. */
data class ModelProfile(val mode: String?, val effort: String?) {
    companion object {
        private fun prefs(context: Context) = context.getSharedPreferences("model_profiles_v1", Context.MODE_PRIVATE)

        fun read(context: Context, kind: AgentKind, id: String): ModelProfile {
            val key = "${kind.name}/$id"
            val suggested = when {
                kind != AgentKind.OPENCODE || id.isBlank() -> null
                id.substringBefore('/') == "gemini-web" || id == "chatgpt-web/gpt-6.2-instant" -> "notools"
                else -> "build"
            }
            val p = prefs(context)
            return ModelProfile(p.getString("mode/$key", suggested)?.ifBlank { null },
                p.getString("effort/$key", null)?.ifBlank { null })
        }

        fun hasSavedMode(context: Context, kind: AgentKind, id: String): Boolean =
            prefs(context).contains("mode/${kind.name}/$id")

        fun save(context: Context, kind: AgentKind, id: String, field: String, value: String?) {
            prefs(context).edit().putString("$field/${kind.name}/$id", value).apply()
        }
    }
}
