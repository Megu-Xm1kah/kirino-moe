package ai.antigem.data.agent.fx

import android.content.Context
import ai.antigem.data.agent.dsh.DshPreferences
import ai.antigem.data.box.BoxRegistry
import ai.antigem.data.preferences.AuthPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * fx choices the app remembers: which provider a new connection runs ([PROVIDER_NANO] or [PROVIDER_SAIL]), the
 * model and effort picked last, and the ACP permission mode.
 *
 * fx runs on the selected machine's existing bridge, so its URL and token are read live from the active Box
 * ([BoxRegistry]) - never stored again here - with this phone's own bridge when no Box is configured. Reading
 * live matters: switching machines changes them at once, while a prefs flow would keep the old host.
 */
class FxPreferences(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val registry: BoxRegistry get() = BoxRegistry.of(appContext)

    /** The active Box's bridge URL/token, or the legacy single-box slots while no Box exists. */
    private fun boxBridge(): Pair<String, String> {
        val box = registry.active.value
        if (box != null && box.dshUrl.isNotBlank()) return box.dshUrl.trim() to box.dshToken.trim()
        return DshPreferences.legacyRemoteUrl(appContext).trim() to DshPreferences.legacyRemoteToken(appContext).trim()
    }

    /** Whether a machine (Box) bridge is configured; otherwise this phone's own bridge is used. */
    fun isBoxConfigured(): Boolean = boxBridge().first.isNotBlank()

    /** The bridge to dial: the active Box's, or this phone's own bridge when no Box is configured. */
    fun bridgeUrl(): String = boxBridge().first.ifBlank { AuthPreferences.currentBridgeHttpUrl.trim() }

    /** The bridge token: the Box's, or blank for this phone's bridge (its loopback routes need none). */
    fun bridgeToken(): String = if (isBoxConfigured()) boxBridge().second else ""

    /** Whether a bridge (a Box's or this phone's) can be dialed at all. */
    fun isBridgeConfigured(): Boolean = bridgeUrl().isNotBlank()

    private val _provider = MutableStateFlow(normalizeProvider(prefs.getString(KEY_PROVIDER, null)))
    /** The provider new fx processes run with: [PROVIDER_NANO] or [PROVIDER_SAIL]. */
    val provider: StateFlow<String> = _provider.asStateFlow()

    fun setProvider(value: String) {
        val provider = normalizeProvider(value)
        prefs.edit().putString(KEY_PROVIDER, provider).apply()
        _provider.value = provider
    }

    private val _model = MutableStateFlow(prefs.getString(KEY_MODEL, "").orEmpty())
    /** The ACP model id picked last; blank = the agent's own choice. */
    val model: StateFlow<String> = _model.asStateFlow()

    fun setModel(id: String) {
        val value = id.trim()
        prefs.edit().putString(KEY_MODEL, value).apply()
        _model.value = value
    }

    private val _effort = MutableStateFlow(prefs.getString(KEY_EFFORT, "").orEmpty())
    /** The reasoning effort picked last; blank = the model's default. Applied only when fx advertises an effort option. */
    val effort: StateFlow<String> = _effort.asStateFlow()

    fun setEffort(effort: String) {
        val value = effort.trim()
        prefs.edit().putString(KEY_EFFORT, value).apply()
        _effort.value = value
    }

    private val _permissionMode = MutableStateFlow(normalizeMode(prefs.getString(KEY_PERMISSION_MODE, null)))
    /**
     * ACP session mode: [MODE_ASK] (the default, every action that needs it asks), [MODE_AUTO] (fx reviews it
     * itself) or [MODE_FULL_ACCESS]. Ask is the only fail-closed default.
     */
    val permissionMode: StateFlow<String> = _permissionMode.asStateFlow()

    fun setPermissionMode(mode: String) {
        val value = normalizeMode(mode)
        prefs.edit().putString(KEY_PERMISSION_MODE, value).apply()
        _permissionMode.value = value
    }

    companion object {
        const val PROVIDER_NANO = "nano"
        const val PROVIDER_SAIL = "sail"
        val PROVIDERS = listOf(PROVIDER_NANO, PROVIDER_SAIL)

        const val MODE_ASK = "ask"
        const val MODE_AUTO = "auto"
        const val MODE_FULL_ACCESS = "full-access"
        val MODES = listOf(MODE_ASK, MODE_AUTO, MODE_FULL_ACCESS)

        private const val PREFS = "fx_prefs"
        private const val KEY_PROVIDER = "provider"
        private const val KEY_MODEL = "model"
        private const val KEY_EFFORT = "effort"
        private const val KEY_PERMISSION_MODE = "permission_mode"

        /** Unknown or missing values fall back to the safe choice: nano and ask. */
        fun normalizeProvider(value: String?): String {
            val v = value?.trim()?.lowercase().orEmpty()
            return if (v in PROVIDERS) v else PROVIDER_NANO
        }

        fun normalizeMode(value: String?): String {
            val v = value?.trim()?.lowercase().orEmpty()
            return if (v in MODES) v else MODE_ASK
        }
    }
}
