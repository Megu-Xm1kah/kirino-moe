package ai.antigem.data.box

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * BoxRegistry's multi-box storage rules on the JVM unit-test runtime.
 *
 * What runs here: the per-box key slots ([BoxRegistry.hasInstaBoxKey], [BoxRegistry.forgetInstaBoxKey],
 * [BoxRegistry.loadInstaBoxKey]) and the guards that return before persisting. What cannot run here:
 * anything that serializes the box list or encrypts a key. The JVM runtime only has the stubbed
 * android.jar (no Robolectric), so org.json returns default values and Android Keystore does not
 * exist. Migration, box persistence and save/load of a key need an instrumented/Robolectric run;
 * no new test dependencies are added for them.
 */
class BoxRegistryTest {
    private val context = FakeContext()

    @Before
    fun markStoreMigrated() {
        // The registry would otherwise migrate the legacy slots and serialize the box list on first
        // use, which the stubbed org.json of the JVM runtime cannot do.
        cloud().edit().putBoolean("boxes_migrated", true).apply()
    }

    // ---------------------------------------------------------------- keys

    @Test
    fun boxKeys_areStoredPerBox() {
        cloud().edit()
            .putString("box_key_first", "blob-first")
            .putString("box_key_second", "blob-second")
            .apply()
        val registry = newRegistry()

        assertTrue(registry.hasInstaBoxKey("first"))
        assertTrue(registry.hasInstaBoxKey("second"))
        assertFalse(registry.hasInstaBoxKey("third"))
    }

    @Test
    fun forget_dropsOnlyThatBoxKey() {
        cloud().edit()
            .putString("box_key_first", "blob-first")
            .putString("box_key_second", "blob-second")
            .apply()
        val registry = newRegistry()

        registry.forgetInstaBoxKey("first")

        assertFalse(registry.hasInstaBoxKey("first"))
        assertTrue(registry.hasInstaBoxKey("second"))
        assertEquals("blob-second", cloud().getString("box_key_second", null))
    }

    @Test
    fun forgetLastKey_leavesNoKeySlots() {
        cloud().edit().putString("box_key_only", "blob-only").apply()
        val registry = newRegistry()

        registry.forgetInstaBoxKey("only")

        assertFalse(registry.hasInstaBoxKey("only"))
        assertTrue(cloud().all.keys.none { it.startsWith("box_key_") })
    }

    @Test
    fun load_isNull_whenNoKeyIsSaved() {
        assertNull(newRegistry().loadInstaBoxKey("first"))
    }

    // ---------------------------------------------------------------- boxes

    @Test
    fun activeId_fallsBackToDefault_whenStoreIsEmpty() {
        val registry = newRegistry()

        assertTrue(registry.boxes.value.isEmpty())
        assertNull(registry.active.value)
        assertEquals("kirino-lab", registry.activeId.value)
    }

    @Test
    fun remove_refusesTheLastBox() {
        val registry = newRegistry()
        seed(registry, listOf(box("only")), active = "only")

        registry.remove("only")

        assertEquals(listOf("only"), registry.boxes.value.map { it.id })
        assertEquals("only", registry.activeId.value)
        assertEquals("only", registry.active.value?.id)
    }

    @Test
    fun remove_ignoresUnknownId() {
        val registry = newRegistry()
        seed(registry, listOf(box("first"), box("second")), active = "first")

        registry.remove("missing")

        assertEquals(listOf("first", "second"), registry.boxes.value.map { it.id })
        assertEquals("first", registry.activeId.value)
    }

    @Test
    fun setActive_ignoresUnknownId() {
        val registry = newRegistry()
        seed(registry, listOf(box("first"), box("second")), active = "first")

        registry.setActive("missing")

        assertEquals("first", registry.activeId.value)
    }

    @Test
    fun upsert_ignoresBlankId() {
        val registry = newRegistry()

        registry.upsert(Box(id = "   ", name = "ignored", instaboxMachine = "", dshUrl = "", dshToken = ""))

        assertTrue(registry.boxes.value.isEmpty())
    }

    // ---------------------------------------------------------------- helpers

    private fun cloud(): FakePrefs = context.prefs("cloud_desktop")

    private fun newRegistry(): BoxRegistry =
        BoxRegistry::class.java
            .getDeclaredConstructor(Context::class.java)
            .apply { isAccessible = true }
            .newInstance(context)

    private fun box(id: String) = Box(id = id, name = id, instaboxMachine = "", dshUrl = "", dshToken = "")

    /** Sets the registry's in-memory state, since the JVM runtime cannot read or write the box list. */
    private fun seed(registry: BoxRegistry, boxes: List<Box>, active: String) {
        setFlow(registry, "_boxes", boxes)
        setFlow(registry, "_activeId", active)
        setFlow(registry, "_active", boxes.firstOrNull { it.id == active })
    }

    private fun <T> setFlow(registry: BoxRegistry, name: String, value: T) {
        val field = BoxRegistry::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (field.get(registry) as MutableStateFlow<T>).value = value
    }
}

/** A Context over in-memory prefs: enough for the registry, with no Robolectric. */
private class FakeContext : ContextWrapper(null) {
    private val files = mutableMapOf<String, FakePrefs>()

    fun prefs(name: String): FakePrefs = files.getOrPut(name) { FakePrefs() }

    override fun getApplicationContext(): Context = this

    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = prefs(name)
}

/** SharedPreferences backed by a map; [apply] and [commit] both write immediately. */
private class FakePrefs : SharedPreferences {
    private val values = mutableMapOf<String, Any?>()

    override fun getAll(): MutableMap<String, *> = HashMap(values)
    override fun getString(key: String?, defValue: String?): String? = values[key] as? String ?: defValue
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
        @Suppress("UNCHECKED_CAST")
        return values[key] as? MutableSet<String> ?: defValues
    }
    override fun getInt(key: String?, defValue: Int): Int = values[key] as? Int ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = values[key] as? Long ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = values[key] as? Float ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
    override fun contains(key: String?): Boolean = values.containsKey(key)
    override fun edit(): SharedPreferences.Editor = Editor()
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

    private inner class Editor : SharedPreferences.Editor {
        private val writes = mutableMapOf<String, Any?>()
        private val removals = mutableSetOf<String>()
        private var clear = false

        override fun putString(key: String, value: String?): SharedPreferences.Editor = apply { writes[key] = value }
        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = apply { writes[key] = values }
        override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply { writes[key] = value }
        override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply { writes[key] = value }
        override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply { writes[key] = value }
        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply { writes[key] = value }
        override fun remove(key: String): SharedPreferences.Editor = apply { removals += key }
        override fun clear(): SharedPreferences.Editor = apply { clear = true }

        override fun commit(): Boolean {
            apply()
            return true
        }

        override fun apply() {
            if (clear) values.clear()
            removals.forEach { values.remove(it) }
            writes.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
        }
    }
}
