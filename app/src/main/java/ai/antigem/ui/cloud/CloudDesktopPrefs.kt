package ai.antigem.ui.cloud

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import ai.antigem.data.box.BoxRegistry
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** One custom Quick Key: a button [label] that sends the keystroke [combo]. */
data class QuickKeyItem(val label: String, val combo: String)

/**
 * Cloud Desktop settings: the machine name, the viewer preferences and the InstaBox private key.
 *
 * The key is only ever stored encrypted: an AES/GCM key made by Android Keystore wraps it, and that
 * key's material never leaves the phone's security chip. No file on the phone holds the key in
 * plaintext, and it is never written to a saved state bundle or an intent.
 */
object CloudDesktopPrefs {
    const val DEFAULT_MACHINE = "kirino-lab"

    /** Fragment values the viewer reads; "auto" fits the desktop to the window. */
    const val RESOLUTION_AUTO = "auto"
    const val RESOLUTION_720 = "1280x720"
    const val RESOLUTION_1080 = "1920x1080"
    const val RESOLUTION_KEEP = "keep"
    val RESOLUTIONS = listOf(RESOLUTION_AUTO, RESOLUTION_720, RESOLUTION_1080, RESOLUTION_KEEP)

    /** The unified desktop resolution both providers use; old "auto"/"keep" values migrate to it. */
    const val DEFAULT_RESOLUTION = "1600x900"
    val RESOLUTION_PRESETS = listOf("1280x720", "1600x900", "1920x1080")

    const val DEFAULT_SPEED = 1.4f

    val DEFAULT_QUICK_KEYS = listOf(
        QuickKeyItem("Shot", "print"),
        QuickKeyItem("XFCE", "alt+f11"),
        QuickKeyItem("Full", "f11")
    )

    const val DEFAULT_COLAB_SESSION = "xfce"
    const val DEFAULT_COLAB_PORT = 6080
    const val DEFAULT_COLAB_RESOLUTION = DEFAULT_RESOLUTION
    val COLAB_RESOLUTION_PRESETS = RESOLUTION_PRESETS

    internal const val PREFS = "cloud_desktop"
    private const val KEY_MACHINE = "machine"
    private const val KEY_SECRET = "private_key"
    private const val KEY_SPEED = "speed"
    private const val KEY_RESOLUTION = "resolution"
    private const val KEY_RECONNECT = "reconnect"
    private const val KEY_KEEP_RAIL_OPEN = "keep_rail_open"
    private const val KEY_KEEP_QUICK_OPEN = "keep_quick_open"
    private const val KEY_SHOW_SCROLL_STRIP = "show_scroll_strip"
    private const val KEY_QUICK_KEYS = "quick_keys"
    private const val KEY_COLAB_SESSION = "colab_session"
    private const val KEY_COLAB_GPU = "colab_gpu"
    private const val KEY_COLAB_PORT = "colab_port"
    private const val KEY_COLAB_CUSTOM_URL = "colab_custom_url"
    private const val KEY_COLAB_HIGH_MEM = "colab_high_mem"
    private const val KEY_COLAB_RESOLUTION = "colab_resolution"

    private const val KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "cloud_desktop_private_key"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---------------------------------------------------------------- machine and viewer

    /** The active box's InstaBox machine; the old single-box slot is read only while no box exists. */
    fun machine(context: Context): String {
        val active = BoxRegistry.of(context).active.value
        if (active != null) {
            return active.instaboxMachine.trim().takeIf { it.isNotEmpty() } ?: DEFAULT_MACHINE
        }
        return legacyMachine(context) ?: DEFAULT_MACHINE
    }

    fun setMachine(context: Context, machine: String) {
        val value = machine.trim().ifEmpty { DEFAULT_MACHINE }
        val registry = BoxRegistry.of(context)
        val active = registry.active.value
        if (active != null) {
            registry.updateInstaBoxMachine(active.id, value)
        } else {
            prefs(context).edit().putString(KEY_MACHINE, value).apply()
        }
    }

    fun speed(context: Context): Float =
        prefs(context).getFloat(KEY_SPEED, DEFAULT_SPEED).coerceIn(0.5f, 3f)

    fun setSpeed(context: Context, speed: Float) {
        prefs(context).edit().putFloat(KEY_SPEED, speed.coerceIn(0.5f, 3f)).apply()
    }

    /** Parses a "WxH" resolution ("x"/"X", trimmed), or null when malformed or out of range. */
    fun parseResolution(raw: String): Pair<Int, Int>? {
        val parts = raw.trim().split('x', 'X')
        if (parts.size != 2) return null
        val w = parts[0].trim().toIntOrNull() ?: return null
        val h = parts[1].trim().toIntOrNull() ?: return null
        if (w !in 640..3840 || h !in 480..2160) return null
        return w to h
    }

    fun resolution(context: Context): String {
        val parsed = prefs(context).getString(KEY_RESOLUTION, null)
            ?.let { parseResolution(it) }
        return parsed?.let { "${it.first}x${it.second}" } ?: DEFAULT_RESOLUTION
    }

    fun setResolution(context: Context, value: String) {
        val parsed = parseResolution(value) ?: return
        prefs(context).edit()
            .putString(KEY_RESOLUTION, "${parsed.first}x${parsed.second}")
            .apply()
    }

    fun reconnect(context: Context): Boolean =
        prefs(context).getBoolean(KEY_RECONNECT, true)

    fun setReconnect(context: Context, reconnect: Boolean) {
        prefs(context).edit().putBoolean(KEY_RECONNECT, reconnect).apply()
    }

    fun keepRailOpen(context: Context): Boolean =
        prefs(context).getBoolean(KEY_KEEP_RAIL_OPEN, false)

    fun setKeepRailOpen(context: Context, keep: Boolean) {
        prefs(context).edit().putBoolean(KEY_KEEP_RAIL_OPEN, keep).apply()
    }

    fun keepQuickOpen(context: Context): Boolean =
        prefs(context).getBoolean(KEY_KEEP_QUICK_OPEN, false)

    fun setKeepQuickOpen(context: Context, keep: Boolean) {
        prefs(context).edit().putBoolean(KEY_KEEP_QUICK_OPEN, keep).apply()
    }

    fun showScrollStrip(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SHOW_SCROLL_STRIP, true)

    fun setShowScrollStrip(context: Context, show: Boolean) {
        prefs(context).edit().putBoolean(KEY_SHOW_SCROLL_STRIP, show).apply()
    }

    /**
     * The custom Quick Keys, or [DEFAULT_QUICK_KEYS] when none were ever saved. An empty list
     * means the user cleared them all.
     */
    fun quickKeys(context: Context): List<QuickKeyItem> {
        val stored = prefs(context)
        if (!stored.contains(KEY_QUICK_KEYS)) return DEFAULT_QUICK_KEYS
        val raw = stored.getString(KEY_QUICK_KEYS, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    add(QuickKeyItem(item.optString("label"), item.optString("combo")))
                }
            }
        }.getOrDefault(emptyList())
    }

    fun setQuickKeys(context: Context, items: List<QuickKeyItem>) {
        val array = JSONArray()
        items.forEach { item ->
            array.put(JSONObject().put("label", item.label).put("combo", item.combo))
        }
        prefs(context).edit().putString(KEY_QUICK_KEYS, array.toString()).apply()
    }

    /**
     * The Quick Keys as the viewer URL parameter: `label:combo` entries joined with commas.
     * Commas and colons are stripped from both parts (they are the separators), the combo is
     * trimmed and lowercased, and entries with a blank combo are skipped.
     */
    fun encodeQuickKeysParam(items: List<QuickKeyItem>): String =
        items.mapNotNull { item ->
            val combo = item.combo.replace(",", "").replace(":", "").trim().lowercase()
            if (combo.isEmpty()) {
                null
            } else {
                val label = item.label.replace(",", "").replace(":", "").trim()
                "$label:$combo"
            }
        }.joinToString(",")

    // ---------------------------------------------------------------- Colab

    fun colabSession(context: Context): String =
        prefs(context).getString(KEY_COLAB_SESSION, null)?.trim()?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_COLAB_SESSION

    fun setColabSession(context: Context, session: String) {
        prefs(context).edit()
            .putString(KEY_COLAB_SESSION, session.trim().ifEmpty { DEFAULT_COLAB_SESSION })
            .apply()
    }

    /** "" is the CPU Standard runtime; "T4" is the T4 GPU one. */
    fun colabGpu(context: Context): String =
        prefs(context).getString(KEY_COLAB_GPU, "").orEmpty().trim()

    fun setColabGpu(context: Context, gpu: String) {
        prefs(context).edit().putString(KEY_COLAB_GPU, gpu.trim()).apply()
    }

    fun colabHighMem(context: Context): Boolean =
        prefs(context).getBoolean(KEY_COLAB_HIGH_MEM, false)

    fun setColabHighMem(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_COLAB_HIGH_MEM, enabled).apply()
    }

    /**
     * Whether the high-RAM machine shape exists for [accelerator]: CPU ("") and T4/G4/A100/H100
     * support it; L4 and the TPUs ("TPU:V5E1", "TPU:V6E1") do not.
     */
    fun colabSupportsHighMem(accelerator: String): Boolean =
        accelerator.trim().lowercase() !in setOf("l4", "tpu:v5e1", "tpu:v6e1")

    fun colabPort(context: Context): Int =
        prefs(context).getInt(KEY_COLAB_PORT, DEFAULT_COLAB_PORT).coerceIn(1, 65535)

    fun setColabPort(context: Context, port: Int) {
        prefs(context).edit().putInt(KEY_COLAB_PORT, port.coerceIn(1, 65535)).apply()
    }

    /** Alias of [parseResolution]: both providers share the one resolution parser. */
    fun parseColabResolution(raw: String): Pair<Int, Int>? = parseResolution(raw)

    fun colabResolution(context: Context): String = resolution(context)

    fun setColabResolution(context: Context, value: String) = setResolution(context, value)

    fun colabCustomUrl(context: Context): String =
        prefs(context).getString(KEY_COLAB_CUSTOM_URL, "").orEmpty().trim()

    /**
     * Whether [url] may be stored in plaintext preferences: blank, or an http/https/ws/wss URL
     * with no embedded userinfo (`@` in the authority) and no credential-bearing query
     * parameter (`token`, `key`, …). A custom URL must never carry credentials into [prefs].
     */
    fun isSafeColabCustomUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return true
        val prefix = listOf("http://", "https://", "ws://", "wss://")
            .firstOrNull { trimmed.startsWith(it, ignoreCase = true) } ?: return false
        val authority = trimmed.substring(prefix.length)
            .takeWhile { it != '/' && it != '?' && it != '#' }
        if (authority.contains('@')) return false
        val query = trimmed.substringAfter('?', "").substringBefore('#')
        if (query.isEmpty()) return true
        val sensitive = setOf(
            "token", "key", "api_key", "apikey", "secret", "auth", "password",
            "colab-runtime-proxy-token"
        )
        return query.split('&').all { part ->
            part.substringBefore('=').trim().lowercase() !in sensitive
        }
    }

    fun setColabCustomUrl(context: Context, url: String) {
        val trimmed = url.trim()
        if (!isSafeColabCustomUrl(trimmed)) {
            throw IllegalArgumentException("Custom URL must not include embedded credentials or tokens.")
        }
        prefs(context).edit().putString(KEY_COLAB_CUSTOM_URL, trimmed).apply()
    }

    // ---------------------------------------------------------------- private key

    /** The old single-box machine slot; only migration and the empty-registry fallback read it. */
    internal fun legacyMachine(context: Context): String? =
        prefs(context).getString(KEY_MACHINE, null)?.trim()?.takeIf { it.isNotEmpty() }

    /** The old single-box encrypted key blob; it is never deleted. */
    internal fun legacyKeyBlob(context: Context): String? =
        prefs(context).getString(KEY_SECRET, null)?.takeIf { it.isNotEmpty() }

    /** Whether the active box has a key (it can still fail to decrypt if its Keystore key is gone). */
    fun hasKey(context: Context): Boolean {
        val registry = BoxRegistry.of(context)
        val active = registry.active.value
        return if (active != null) registry.hasInstaBoxKey(active.id)
        else !legacyKeyBlob(context).isNullOrEmpty()
    }

    /**
     * The active box's saved key, decrypted, or null when none is saved or it can't be read any more (the
     * Keystore key was deleted, or the stored text was changed). The caller should not keep it.
     */
    fun loadKey(context: Context): String? {
        val registry = BoxRegistry.of(context)
        val active = registry.active.value
        return if (active != null) registry.loadInstaBoxKey(active.id)
        else legacyKeyBlob(context)?.let { decryptKeyBlob(it) }
    }

    /** Encrypts and stores [key] for the active box; the plaintext is not written anywhere. */
    fun saveKey(context: Context, key: String) {
        val registry = BoxRegistry.of(context)
        val active = registry.active.value
        if (active != null) {
            registry.saveInstaBoxKey(active.id, key)
        } else {
            prefs(context).edit().putString(KEY_SECRET, encryptKeyBlob(key)).apply()
        }
    }

    /** Drops the active box's saved key and, when no box has one left, the Keystore key that wraps it. */
    fun forgetKey(context: Context) {
        val registry = BoxRegistry.of(context)
        val active = registry.active.value
        if (active != null) {
            registry.forgetInstaBoxKey(active.id)
        } else {
            prefs(context).edit().remove(KEY_SECRET).apply()
            deleteWrappingKey()
        }
    }

    /** Encrypts [key] with the app's Keystore wrapping key and returns the Base64 blob. */
    internal fun encryptKeyBlob(key: String): String {
        val plain = key.trim().toByteArray(Charsets.UTF_8)
        try {
            require(plain.isNotEmpty()) { "The private key is empty" }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, wrappingKey(create = true) ?: error("No Keystore key"))
            val iv = cipher.iv
            check(iv.size == IV_BYTES) { "Unexpected IV" }
            val encrypted = cipher.doFinal(plain)
            return Base64.encodeToString(iv + encrypted, Base64.NO_WRAP)
        } finally {
            plain.fill(0)
        }
    }

    /** Decrypts a blob made by [encryptKeyBlob], or null when it can't be read any more. */
    internal fun decryptKeyBlob(blob: String): String? = runCatching {
        val bytes = Base64.decode(blob, Base64.NO_WRAP)
        require(bytes.size > IV_BYTES)
        val key = wrappingKey(create = false) ?: return@runCatching null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
        String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES), Charsets.UTF_8)
    }.getOrNull()

    /** Drops the Keystore key that wraps every saved key blob; they cannot be recovered. */
    internal fun deleteWrappingKey() {
        runCatching {
            KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(ALIAS)
        }
    }

    /** Everything the setup screen edits, saved at once; a non-blank [key] replaces the saved one. */
    fun save(
        context: Context,
        machine: String,
        speed: Float,
        resolution: String,
        reconnect: Boolean,
        key: String?
    ) {
        setMachine(context, machine)
        setSpeed(context, speed)
        setResolution(context, resolution)
        setReconnect(context, reconnect)
        if (!key.isNullOrBlank()) saveKey(context, key)
    }

    // ---------------------------------------------------------------- Keystore

    /** The AES/GCM wrapping key; with [create] false it is only read, never made. */
    @Synchronized
    private fun wrappingKey(create: Boolean): SecretKey? {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey?.let { return it }
        if (!create) return null
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }
}
