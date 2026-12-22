package ai.antigem.data.agent.opencode

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** OpenCode choices the app remembers: the model for new chats, the agent (build / plan) and the approval mode. */
class OpenCodePreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("opencode_prefs", Context.MODE_PRIVATE)

    private val _model = MutableStateFlow(prefs.getString(KEY_MODEL, "").orEmpty())
    /** "provider/model" for new chats; blank = OpenCode's default. */
    val model: StateFlow<String> = _model.asStateFlow()

    private val _agent = MutableStateFlow(prefs.getString(KEY_AGENT, "build") ?: "build")
    val agent: StateFlow<String> = _agent.asStateFlow()

    private val _permissionMode = MutableStateFlow(prefs.getString(KEY_MODE, MODE_ASK) ?: MODE_ASK)
    /** [MODE_DEFAULT], [MODE_ASK] or [MODE_AUTO]. */
    val permissionMode: StateFlow<String> = _permissionMode.asStateFlow()

    private val _stallTimeoutMs = MutableStateFlow(prefs.getLong(KEY_STALL_TIMEOUT, DEFAULT_STALL_TIMEOUT_MS))
    /** How long a turn may wait on the model without any answer before the app stops it. */
    val stallTimeoutMs: StateFlow<Long> = _stallTimeoutMs.asStateFlow()

    private val _hiddenModels = MutableStateFlow(prefs.getStringSet(KEY_HIDDEN_MODELS, null)?.toSet().orEmpty())
    /** "provider/model" ids turned off in Settings → OpenCode → Providers: left out of the model picker. */
    val hiddenModels: StateFlow<Set<String>> = _hiddenModels.asStateFlow()

    private val _hiddenProviders = MutableStateFlow(prefs.getStringSet(KEY_HIDDEN_PROVIDERS, null)?.toSet().orEmpty())
    /** Provider ids turned off: none of their models are in the picker (each model keeps its own on/off). */
    val hiddenProviders: StateFlow<Set<String>> = _hiddenProviders.asStateFlow()

    fun setHiddenModels(ids: Set<String>) {
        prefs.edit().putStringSet(KEY_HIDDEN_MODELS, ids.toSet()).apply()
        _hiddenModels.value = ids.toSet()
    }

    fun setHiddenProviders(ids: Set<String>) {
        prefs.edit().putStringSet(KEY_HIDDEN_PROVIDERS, ids.toSet()).apply()
        _hiddenProviders.value = ids.toSet()
    }

    fun setModel(id: String) {
        prefs.edit().putString(KEY_MODEL, id).apply()
        _model.value = id
    }

    fun setAgent(id: String) {
        prefs.edit().putString(KEY_AGENT, id).apply()
        _agent.value = id
    }

    fun setPermissionMode(mode: String) {
        prefs.edit().putString(KEY_MODE, mode).apply()
        _permissionMode.value = mode
    }

    fun setStallTimeout(ms: Long) {
        prefs.edit().putLong(KEY_STALL_TIMEOUT, ms).apply()
        _stallTimeoutMs.value = ms
    }

    /** The provider chip last picked in the model picker (a provider id); blank = All. */
    fun pickerProvider(): String = prefs.getString(KEY_PICKER_PROVIDER, "").orEmpty()

    fun setPickerProvider(id: String) {
        prefs.edit().putString(KEY_PICKER_PROVIDER, id).apply()
    }

    /** The top tab last picked in the model picker ("all", "pinned", "custom"). */
    fun pickerTab(): String = prefs.getString(KEY_PICKER_TAB, "all").orEmpty().ifBlank { "all" }

    fun setPickerTab(tab: String) {
        prefs.edit().putString(KEY_PICKER_TAB, tab).apply()
    }

    /** Pinned model ids (`provider/model`) shown in the Pinned tab and floated to the top of their provider. */
    fun pinnedModels(): Set<String> = prefs.getStringSet(KEY_PINNED_MODELS, emptySet())?.toSet().orEmpty()

    fun togglePinnedModel(id: String): Set<String> {
        val next = pinnedModels().toMutableSet()
        if (!next.add(id)) next.remove(id)
        prefs.edit().putStringSet(KEY_PINNED_MODELS, next).apply()
        return next
    }

    /** The thinking level last picked for [modelId] (one of its OpenCode variants: "high", "none"…); null = its default. */
    fun variantFor(modelId: String): String? = prefs.getString(KEY_VARIANT_PREFIX + modelId, null)

    fun setVariant(modelId: String, variant: String?) {
        if (modelId.isBlank()) return
        prefs.edit().apply {
            if (variant == null) remove(KEY_VARIANT_PREFIX + modelId) else putString(KEY_VARIANT_PREFIX + modelId, variant)
        }.apply()
    }

    companion object {
        private const val KEY_VARIANT_PREFIX = "variant:"
        private const val KEY_MODEL = "model"
        private const val KEY_AGENT = "agent"
        private const val KEY_MODE = "permission_mode"
        private const val KEY_HIDDEN_MODELS = "hidden_models"
        private const val KEY_HIDDEN_PROVIDERS = "hidden_providers"
        private const val KEY_PICKER_PROVIDER = "picker_provider"
        private const val KEY_PICKER_TAB = "picker_tab"
        private const val KEY_PINNED_MODELS = "pinned_models"
        private const val KEY_STALL_TIMEOUT = "stall_timeout_ms"

        /** Silence while waiting for the model before the turn is stopped, the old fixed value. */
        const val DEFAULT_STALL_TIMEOUT_MS = 90_000L

        /** The choices offered in Settings: 90 s up to 1 h. */
        val STALL_TIMEOUT_CHOICES = listOf(90_000L, 300_000L, 900_000L, 1_800_000L, 3_600_000L)

        /** OpenCode's own rules (its config and the agent's; most tools run without asking). */
        const val MODE_DEFAULT = "default"
        /** Ask before commands, file edits and web access; reading the project is allowed. */
        const val MODE_ASK = "ask"
        /** Allow everything without asking. */
        const val MODE_AUTO = "auto"
    }
}
