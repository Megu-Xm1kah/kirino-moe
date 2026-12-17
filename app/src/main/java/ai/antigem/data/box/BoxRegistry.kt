package ai.antigem.data.box

import android.content.Context
import ai.antigem.data.agent.dsh.DshPreferences
import ai.antigem.ui.cloud.CloudDesktopPrefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Every machine the app can talk to, and which one is active.
 *
 * One application-scoped instance ([of]) owns the list, so every caller sees the same active box. A
 * box's InstaBox private key is stored as one encrypted blob per box in the [CloudDesktopPrefs] prefs
 * file, all wrapped by the same Android Keystore alias (one alias can wrap many blobs).
 *
 * On first use the old single-box slots ([CloudDesktopPrefs] machine/key and [DshPreferences] remote
 * URL/token) migrate into one "kirino-lab" box. The old slots are never deleted: they are only read
 * as a fallback while the registry has no boxes.
 */
class BoxRegistry private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(CloudDesktopPrefs.PREFS, Context.MODE_PRIVATE)

    /** Serializes every registry read-modify-write; state, flows and persistence move together. */
    private val lock = Any()

    private val _boxes = MutableStateFlow<List<Box>>(emptyList())
    val boxes: StateFlow<List<Box>> = _boxes.asStateFlow()

    private val _activeId = MutableStateFlow(DEFAULT_ID)

    /** The active box's id; never blank, even when every box was removed. */
    val activeId: StateFlow<String> = _activeId.asStateFlow()

    private val _active = MutableStateFlow<Box?>(null)

    /** The active box, or null when every box was removed (the old single-box slots are then the fallback). */
    val active: StateFlow<Box?> = _active.asStateFlow()

    init {
        synchronized(lock) {
            val stored = readBoxesLocked()
            if (stored.isEmpty() && !prefs.getBoolean(KEY_MIGRATED, false)) {
                persistLocked(listOf(migrateLocked()), DEFAULT_ID)
            } else {
                val saved = prefs.getString(KEY_ACTIVE, null)?.trim().orEmpty()
                val active = saved.takeIf { id -> stored.any { it.id == id } }
                    ?: stored.firstOrNull()?.id
                    ?: DEFAULT_ID
                publishLocked(stored, active)
            }
        }
    }

    // ---------------------------------------------------------------- boxes

    /** Adds [box], or replaces the box with the same id; it becomes active when none is. */
    fun upsert(box: Box) {
        synchronized(lock) {
            val id = box.id.trim()
            if (id.isEmpty()) return
            val clean = box.copy(id = id, name = box.name.trim().ifEmpty { id })
            val current = _boxes.value
            val next = if (current.any { it.id == id }) {
                current.map { if (it.id == id) clean else it }
            } else {
                current + clean
            }
            val active = _activeId.value.takeIf { a -> next.any { it.id == a } } ?: id
            persistLocked(next, active)
        }
    }

    /**
     * Drops the box [id]; its encrypted key blob is left for [forgetInstaBoxKey]. The last box is never
     * removed: the app always keeps one target, so nothing falls back to the old single-box slots.
     */
    fun remove(id: String) {
        synchronized(lock) {
            val current = _boxes.value
            if (current.size <= 1) return
            val next = current.filterNot { it.id == id }
            if (next.size == current.size) return
            val active = _activeId.value.takeIf { a -> a != id && next.any { it.id == a } }
                ?: next.firstOrNull()?.id
                ?: DEFAULT_ID
            persistLocked(next, active)
        }
    }

    /** Makes [id] active; unknown ids are ignored. */
    fun setActive(id: String) {
        synchronized(lock) {
            if (_boxes.value.none { it.id == id } || _activeId.value == id) return
            persistLocked(_boxes.value, id)
        }
    }

    fun updateDshHost(id: String, url: String, token: String) {
        synchronized(lock) {
            val current = _boxes.value
            if (current.none { it.id == id }) return
            val next = current.map {
                if (it.id == id) it.copy(dshUrl = url.trim(), dshToken = token.trim()) else it
            }
            persistLocked(next, _activeId.value)
        }
    }

    fun updateInstaBoxMachine(id: String, machine: String) {
        synchronized(lock) {
            val current = _boxes.value
            if (current.none { it.id == id }) return
            val next = current.map {
                if (it.id == id) it.copy(instaboxMachine = machine.trim()) else it
            }
            persistLocked(next, _activeId.value)
        }
    }

    // ---------------------------------------------------------------- InstaBox keys

    /** Encrypts and stores [key] for [id]; the plaintext is not written anywhere. */
    fun saveInstaBoxKey(id: String, key: String) {
        val blob = CloudDesktopPrefs.encryptKeyBlob(key)
        synchronized(lock) { prefs.edit().putString(keySlot(id), blob).apply() }
    }

    /** [id]'s saved key, decrypted, or null when none is saved or it can't be read any more. */
    fun loadInstaBoxKey(id: String): String? {
        val blob = synchronized(lock) { prefs.getString(keySlot(id), null) } ?: return null
        return CloudDesktopPrefs.decryptKeyBlob(blob)
    }

    fun hasInstaBoxKey(id: String): Boolean =
        synchronized(lock) { !prefs.getString(keySlot(id), null).isNullOrEmpty() }

    /** Drops only [id]'s blob; the shared Keystore alias goes only when no blob is left. */
    fun forgetInstaBoxKey(id: String) {
        val noKeysLeft = synchronized(lock) {
            prefs.edit().remove(keySlot(id)).apply()
            prefs.all.keys.none { it.startsWith(KEY_PREFIX) && !prefs.getString(it, null).isNullOrEmpty() }
        }
        if (noKeysLeft) CloudDesktopPrefs.deleteWrappingKey()
    }

    // ---------------------------------------------------------------- storage

    private fun keySlot(id: String) = "$KEY_PREFIX$id"

    /**
     * The old single-box config as one box. The encrypted key blob is copied as-is (the same Keystore
     * alias wraps it), and the old slots stay in place.
     */
    private fun migrateLocked(): Box {
        CloudDesktopPrefs.legacyKeyBlob(appContext)?.let { blob ->
            prefs.edit().putString(keySlot(DEFAULT_ID), blob).apply()
        }
        return Box(
            id = DEFAULT_ID,
            name = DEFAULT_ID,
            instaboxMachine = CloudDesktopPrefs.legacyMachine(appContext) ?: CloudDesktopPrefs.DEFAULT_MACHINE,
            dshUrl = DshPreferences.legacyRemoteUrl(appContext),
            dshToken = DshPreferences.legacyRemoteToken(appContext),
        )
    }

    private fun readBoxesLocked(): List<Box> {
        val raw = prefs.getString(KEY_BOXES, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val id = item.optString("id").trim()
                    if (id.isEmpty()) continue
                    add(
                        Box(
                            id = id,
                            name = item.optString("name").trim().ifEmpty { id },
                            instaboxMachine = item.optString("instaboxMachine"),
                            dshUrl = item.optString("dshUrl"),
                            dshToken = item.optString("dshToken"),
                        )
                    )
                }
            }.distinctBy { it.id }
        }.getOrDefault(emptyList())
    }

    private fun persistLocked(list: List<Box>, activeId: String) {
        val array = JSONArray()
        list.forEach { box ->
            array.put(
                JSONObject()
                    .put("id", box.id)
                    .put("name", box.name)
                    .put("instaboxMachine", box.instaboxMachine)
                    .put("dshUrl", box.dshUrl)
                    .put("dshToken", box.dshToken)
            )
        }
        prefs.edit()
            .putString(KEY_BOXES, array.toString())
            .putString(KEY_ACTIVE, activeId)
            .putBoolean(KEY_MIGRATED, true)
            .apply()
        publishLocked(list, activeId)
    }

    private fun publishLocked(list: List<Box>, activeId: String) {
        _boxes.value = list
        _activeId.value = activeId
        _active.value = list.firstOrNull { it.id == activeId }
    }

    companion object {
        private const val DEFAULT_ID = "kirino-lab"
        private const val KEY_BOXES = "boxes"
        private const val KEY_ACTIVE = "active_box"
        private const val KEY_MIGRATED = "boxes_migrated"
        private const val KEY_PREFIX = "box_key_"

        @Volatile
        private var instance: BoxRegistry? = null

        /** The one registry for this process; [context] is only used to reach the application context. */
        fun of(context: Context): BoxRegistry {
            instance?.let { return it }
            return synchronized(this) {
                instance ?: BoxRegistry(context.applicationContext).also { instance = it }
            }
        }
    }
}
