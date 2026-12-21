package ai.antigem.data.agent.fx

import android.content.Context
import ai.antigem.data.agent.dsh.DshPreferences
import ai.antigem.data.box.BoxRegistry
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.preferences.SecretAtRest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

/**
 * One provider the bridge's `GET /api/fx/providers` lists: its id (what a launch asks for), a display label,
 * the models fx's own config names for it, and the reasoning levels each model offers (an entry per model,
 * empty when a model offers none; no entry while the bridge has not answered yet). It never carries a key,
 * a base URL, a header or an effort request fragment.
 */
data class FxProviderInfo(
    val id: String,
    val label: String,
    val models: List<String> = emptyList(),
    val modelEfforts: Map<String, List<String>> = emptyMap()
)

/**
 * Loopback only (`127.0.0.1`, `localhost`, `::1`): the address of this phone's own bridge, never a LAN host, a
 * Box or a tunnel-looking name.
 */
internal fun fxIsPhoneHost(host: String): Boolean {
    val h = host.trim().removePrefix("[").removeSuffix("]").lowercase()
    return h == "127.0.0.1" || h == "localhost" || h == "::1" || h == "0:0:0:0:0:0:0:1"
}

/**
 * The phone bridge URL fx may dial. The configured one is used only while it is this phone's loopback
 * address and remote mode (a PC, an SSH tunnel or a server) is off; otherwise [defaultLocalUrl] (the Go
 * bridge's own loopback default) is used when it is loopback too. A remote URL is never returned, so the
 * phone's credential never leaves this phone, and a custom local port is kept when it is the configured one.
 */
internal fun fxPhoneBridgeUrl(url: String, remoteMode: Boolean, defaultLocalUrl: String = ""): String {
    fun loopbackOf(value: String): String? {
        val candidate = value.trim()
        if (candidate.isEmpty()) return null
        val host = runCatching { java.net.URI(candidate).host }.getOrNull().orEmpty()
        return candidate.takeIf { fxIsPhoneHost(host) }
    }
    if (!remoteMode) loopbackOf(url)?.let { return it }
    return loopbackOf(defaultLocalUrl) ?: ""
}

/**
 * fx choices the app remembers: which provider a new connection runs (any provider the bridge lists; [PROVIDER_NANO]
 * and [PROVIDER_SAIL] are the legacy fallbacks), the model, effort and speed picked last, and the ACP permission mode.
 *
 * [remote] picks the machine this instance talks to, with no fallback: true is only the selected Box's bridge,
 * false is only this phone's own bridge. The Box URL and token are read live from the active Box
 * ([BoxRegistry]) so switching machines changes them at once.
 *
 * The provider/model/effort/mode choices are shared by both instances (they describe fx, not a machine); the
 * connection, its sessions and its history live in each [FxChatBackend] instance.
 */
class FxPreferences(context: Context, val remote: Boolean = false) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val registry: BoxRegistry get() = BoxRegistry.of(appContext)

    /** The active Box's bridge URL/token, or the legacy single-box slots while no Box exists. */
    private fun boxBridge(): Pair<String, String> {
        val box = registry.active.value
        if (box != null && box.dshUrl.isNotBlank()) return box.dshUrl.trim() to box.dshToken.trim()
        return DshPreferences.legacyRemoteUrl(appContext).trim() to DshPreferences.legacyRemoteToken(appContext).trim()
    }

    /** The bridge this instance dials: the Box's for a remote one, this phone's otherwise. Never the other. */
    private fun bridge(): Pair<String, String> {
        if (!remote) return bridgeFor(false, "", "", phoneBridgeUrl())
        val box = boxBridge()
        return bridgeFor(true, box.first, box.second, "")
    }

    /**
     * This phone's own bridge URL: the configured loopback one, else the Go bridge's loopback default. A
     * remote-mode URL (PC, SSH tunnel, server) is never dialed with the phone's credential.
     */
    private fun phoneBridgeUrl(): String =
        fxPhoneBridgeUrl(
            AuthPreferences.currentBridgeHttpUrl,
            AuthPreferences.currentRemoteMode,
            AuthPreferences.DEFAULT_BRIDGE_HTTP_URL
        )

    private val syncPrefs by lazy {
        appContext.getSharedPreferences("anti_gem_sync_prefs", Context.MODE_PRIVATE)
    }

    /**
     * The framed header of this phone bridge's own token: a PC override's token is never sent to it. The
     * token is read from the slot AuthPreferences saves, without constructing another AuthPreferences
     * (whose init would republish global settings). Blank when no phone token is saved.
     */
    fun phoneFramedHeader(): String {
        // a token saved before SecretAtRest is plain text: read() encrypts it in place and returns it unchanged
        val token = SecretAtRest.read(syncPrefs, "security_token")
        if (token.isBlank()) return ""
        return AuthPreferences.buildFramedHeader(token)
    }

    fun bridgeUrl(): String = bridge().first

    /** The bearer token for a Box bridge; blank on this phone, whose bridge takes the app's framed token header. */
    fun bridgeToken(): String = bridge().second

    /** Both together, read as one snapshot (a machine switch between two reads never mixes hosts). */
    fun bridgeTarget(): Pair<String, String> = bridge()

    /** Whether a bridge can be dialed at all (a remote instance needs a configured Box). */
    fun isBridgeConfigured(): Boolean = bridgeUrl().isNotBlank()

    // the old global slots move to the provider that was current, and the legacy provider
    // aliases share one slot, before any flow reads them
    init {
        migrateLegacyChoices()
        migrateProviderAliases()
    }

    private val _provider = MutableStateFlow(normalizeProvider(prefs.getString(KEY_PROVIDER, null)))
    /** The provider new fx processes run with: any provider the bridge lists, [PROVIDER_NANO] by default. */
    val provider: StateFlow<String> = _provider.asStateFlow()

    fun setProvider(value: String) {
        val provider = normalizeProvider(value)
        prefs.edit().putString(KEY_PROVIDER, provider).apply()
        _provider.value = provider
        // every provider keeps its own model and effort
        _model.value = currentModel()
        _effort.value = currentEffort()
    }

    /** The provider as saved now: the phone and Box instances share one file, so a flow can lag behind it. */
    fun currentProvider(): String = normalizeProvider(prefs.getString(KEY_PROVIDER, null))

    private val _model = MutableStateFlow(currentModel())
    /** The ACP model id picked last for the current provider; blank = the agent's own choice. */
    val model: StateFlow<String> = _model.asStateFlow()

    fun setModel(id: String) {
        val value = id.trim()
        prefs.edit().putString(KEY_MODEL_PREFIX + canonicalProvider(currentProvider()), value).apply()
        _model.value = value
    }

    /** The model saved for the current provider, read live (a model id belongs to one provider). */
    fun currentModel(): String = prefs.getString(KEY_MODEL_PREFIX + canonicalProvider(currentProvider()), "").orEmpty()

    private val _effort = MutableStateFlow(currentEffort())
    /**
     * The reasoning effort picked last; blank = the model's default. Applied live when fx advertises an
     * effort option, else as the launch flag of the next process.
     */
    val effort: StateFlow<String> = _effort.asStateFlow()

    fun setEffort(effort: String) {
        val value = normalizeEffort(effort)
        prefs.edit().putString(KEY_EFFORT_PREFIX + canonicalProvider(currentProvider()), value).apply()
        _effort.value = value
    }

    /** The effort saved for the current provider, read live (see [currentModel]). */
    fun currentEffort(): String = normalizeEffort(prefs.getString(KEY_EFFORT_PREFIX + canonicalProvider(currentProvider()), null))

    private val _speed = MutableStateFlow(currentSpeed())
    /**
     * The speed picked last: [SPEED_STANDARD], [SPEED_FAST] or [SPEED_ULTRAFAST]. It is a launch flag
     * (`--fast` / `--ultrafast`), so a change needs a new fx process.
     */
    val speed: StateFlow<String> = _speed.asStateFlow()

    fun setSpeed(speed: String) {
        val value = normalizeSpeed(speed)
        prefs.edit().putString(KEY_SPEED, value).apply()
        _speed.value = value
    }

    /** The speed as saved now (see [currentProvider]). */
    fun currentSpeed(): String = normalizeSpeed(prefs.getString(KEY_SPEED, null))

    private val _permissionMode = sharedPermissionMode(prefs.getString(KEY_PERMISSION_MODE, null))
    /**
     * ACP session mode: [MODE_ASK] (the default, every action that needs it asks), [MODE_AUTO] (fx reviews it
     * itself) or [MODE_FULL_ACCESS]. Ask is the only fail-closed default; the flow is shared by every instance.
     */
    val permissionMode: StateFlow<String> = _permissionMode.asStateFlow()

    fun setPermissionMode(mode: String) {
        val value = normalizeMode(mode)
        prefs.edit().putString(KEY_PERMISSION_MODE, value).apply()
        _permissionMode.value = value
    }

    /** The permission mode as saved now (see [currentProvider]). */
    fun currentPermissionMode(): String = normalizeMode(prefs.getString(KEY_PERMISSION_MODE, null))

    /** One-time move of the old global model/effort slots to the provider that was current. */
    private fun migrateLegacyChoices() {
        val provider = canonicalProvider(prefs.getString(KEY_PROVIDER, null))
        val legacyModel = prefs.getString(KEY_MODEL, null)
        val legacyEffort = prefs.getString(KEY_EFFORT, null)
        if (legacyModel == null && legacyEffort == null) return
        val edit = prefs.edit()
        if (legacyModel != null && !prefs.contains(KEY_MODEL_PREFIX + provider)) edit.putString(KEY_MODEL_PREFIX + provider, legacyModel)
        if (legacyEffort != null && !prefs.contains(KEY_EFFORT_PREFIX + provider)) edit.putString(KEY_EFFORT_PREFIX + provider, legacyEffort)
        // the global slots are gone: another provider can never inherit them
        edit.remove(KEY_MODEL).remove(KEY_EFFORT).apply()
    }

    /**
     * [PROVIDER_NANO] is the legacy alias of [PROVIDER_NANO_TARGET]: their model, effort and option
     * list move to the one canonical key, so switching between the two names keeps them.
     */
    private fun migrateProviderAliases() {
        val legacy = PROVIDER_NANO
        val canonical = canonicalProvider(legacy)
        if (legacy == canonical) return
        val edit = prefs.edit()
        var moved = false
        for (prefix in listOf(KEY_MODEL_PREFIX, KEY_EFFORT_PREFIX, KEY_CONFIG_PREFIX)) {
            val value = prefs.getString(prefix + legacy, null) ?: continue
            // the canonical slot wins when both exist
            if (!prefs.contains(prefix + canonical)) edit.putString(prefix + canonical, value)
            edit.remove(prefix + legacy)
            moved = true
        }
        if (moved) edit.apply()
    }

    // ---- the last option list a provider advertised (the picker before any session exists)

    private val configLock = Any()
    private val cachedConfigs = HashMap<String, List<FxConfigOption>>()

    /**
     * The options the last session on [provider] advertised, or empty when none ran yet. fx 0.0.20 has no
     * `session/options`, so this cache is what fills the model picker of a chat before its first message.
     */
    fun cachedConfig(provider: String = currentProvider()): List<FxConfigOption> {
        val key = canonicalProvider(provider)
        synchronized(configLock) {
            cachedConfigs[key]?.let { return it }
            val raw = prefs.getString(KEY_CONFIG_PREFIX + key, null) ?: return emptyList()
            val list = runCatching {
                FxJson.decodeFromString(ListSerializer(FxConfigOption.serializer()), raw)
            }.getOrDefault(emptyList())
            cachedConfigs[key] = list
            return list
        }
    }

    /** Remembers a session's options for the next chat on [provider] (lists are provider-specific). */
    fun saveConfig(provider: String, options: List<FxConfigOption>) {
        if (options.isEmpty()) return
        val key = canonicalProvider(provider)
        synchronized(configLock) { cachedConfigs[key] = options }
        val raw = FxJson.encodeToString(ListSerializer(FxConfigOption.serializer()), options)
        prefs.edit().putString(KEY_CONFIG_PREFIX + key, raw).apply()
    }

    companion object {
        const val PROVIDER_NANO = "nano"
        const val PROVIDER_SAIL = "sail"
        /** fx-ds's own name for the provider [PROVIDER_NANO] is a legacy alias of. */
        const val PROVIDER_NANO_TARGET = "nanogpt-custom"
        /** The default list before the bridge answers (or while it is offline): the legacy pair. */
        val PROVIDERS = listOf(PROVIDER_NANO, PROVIDER_SAIL)

        /** The bridge's provider id shape: one safe argv word (no slash, space or leading dash). */
        private val PROVIDER_ID = Regex("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$")

        const val MODE_ASK = "ask"
        const val MODE_AUTO = "auto"
        const val MODE_FULL_ACCESS = "full-access"
        val MODES = listOf(MODE_ASK, MODE_AUTO, MODE_FULL_ACCESS)

        const val SPEED_STANDARD = "standard"
        const val SPEED_FAST = "fast"
        const val SPEED_ULTRAFAST = "ultrafast"
        val SPEEDS = listOf(SPEED_STANDARD, SPEED_FAST, SPEED_ULTRAFAST)

        /**
         * The levels offered only while no bridge answer names any: the generic ladder. As soon as the
         * bridge lists a provider, that provider's per-model levels replace this list wholesale (a model
         * that offers none shows only Auto). "auto" is fx's own default (no flag).
         */
        val EFFORT_FALLBACK = listOf("none", "minimal", "low", "medium", "high", "xhigh", "max")
        val LAUNCH_EFFORTS = listOf("auto") + EFFORT_FALLBACK

        /** One reasoning level name as a launch flag may carry it (declared levels keep their casing). */
        private val EFFORT_TOKEN = Regex("^[A-Za-z][A-Za-z0-9_-]{0,31}$")

        private const val PREFS = "fx_prefs"
        private const val KEY_PROVIDER = "provider"
        /** The old global slots (migrated to the current provider's key) and the per-provider ones. */
        private const val KEY_MODEL = "model"
        private const val KEY_EFFORT = "effort"
        private const val KEY_MODEL_PREFIX = "model_"
        private const val KEY_EFFORT_PREFIX = "effort_"
        private const val KEY_PERMISSION_MODE = "permission_mode"
        private const val KEY_SPEED = "speed"
        private const val KEY_CONFIG_PREFIX = "config_"

        /** One permission mode for the whole process: every backend instance (phone, Box, Teams) sees a change. */
        private val sharedMode = MutableStateFlow(MODE_ASK)
        @Volatile private var sharedModeLoaded = false

        private fun sharedPermissionMode(saved: String?): MutableStateFlow<String> {
            synchronized(sharedMode) {
                if (!sharedModeLoaded) {
                    sharedMode.value = normalizeMode(saved)
                    sharedModeLoaded = true
                }
            }
            return sharedMode
        }

        /**
         * The bridge URL and token for one instance: a remote one takes only the Box's, a phone one only this
         * phone's URL (no bearer token: its bridge takes the app's framed header). A missing Box is never
         * replaced by the phone, and an empty or whitespace Box address yields no bridge at all (both parts
         * blank, never a bare token).
         */
        fun bridgeFor(remote: Boolean, boxUrl: String, boxToken: String, phoneUrl: String): Pair<String, String> {
            if (!remote) return phoneUrl.trim() to ""
            val url = boxUrl.trim()
            return if (url.isEmpty()) "" to "" else url to boxToken.trim()
        }

        /**
         * The provider as fx-ds gets it: trimmed and of the bridge's safe shape. Every valid id keeps its
         * exact case, like the bridge's own check (a configured `Others` or `NANO` is never folded into
         * `others` / `nano`); only a blank or unsafe value falls back to [PROVIDER_NANO].
         */
        fun normalizeProvider(value: String?): String {
            val v = value?.trim().orEmpty()
            return if (PROVIDER_ID.matches(v)) v else PROVIDER_NANO
        }

        /**
         * The key a provider's saved model, effort and cached options live under: [PROVIDER_NANO] is the
         * legacy alias of [PROVIDER_NANO_TARGET], so both names read and write the same slot.
         */
        fun canonicalProvider(value: String?): String {
            val id = normalizeProvider(value)
            return if (id == PROVIDER_NANO) PROVIDER_NANO_TARGET else id
        }

        fun normalizeMode(value: String?): String {
            val v = value?.trim()?.lowercase().orEmpty()
            return if (v in MODES) v else MODE_ASK
        }

        /**
         * A saved effort: trimmed, and the known launch levels in their canonical lowercase. Any other value
         * (an ACP-only level) is kept as it came; blank is fx's default.
         */
        fun normalizeEffort(value: String?): String {
            val v = value?.trim().orEmpty()
            return LAUNCH_EFFORTS.firstOrNull { it.equals(v, ignoreCase = true) } ?: v
        }

        /**
         * [effort] as the bridge's `--effort` takes it, or "" for fx's default (blank or "auto"). Any
         * level-shaped name passes: the bridge checks it against the running model's configured levels
         * (the static ladder would reject levels a model legitimately offers, like "none" or a custom
         * name, and accept ones it does not). Canonical ladder names go out lowercase (normalizeEffort
         * already folds them); a custom level keeps its declared casing.
         */
        fun launchEffort(effort: String?): String {
            val value = normalizeEffort(effort)
            if (value.isEmpty() || value.equals("auto", ignoreCase = true)) return ""
            return value.takeIf { EFFORT_TOKEN.matches(it) }.orEmpty()
        }

        fun normalizeSpeed(value: String?): String {
            val v = value?.trim()?.lowercase().orEmpty()
            return if (v in SPEEDS) v else SPEED_STANDARD
        }
    }
}
