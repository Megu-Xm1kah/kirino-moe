package ai.antigem.theme

import android.content.Context
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ThemeOverridesTest {
    @get:Rule
    val compose = createComposeRule()

    private class TestKeys {
        private val prefix = "theme_android_test_${UUID.randomUUID()}"
        private val chats = mutableListOf<String>()
        private val projects = mutableListOf<String>()

        fun chat(name: String): String = "$prefix:chat:$name".also { chats += it }
        fun project(name: String): String = "$prefix:project:$name".also { projects += it }

        fun cleanup() {
            chats.forEach { ThemeOverrides.forgetChat(it) }
            projects.forEach { ThemeOverrides.forgetProject(it) }
        }
    }

    private data class GlobalSnapshot(
        val lightId: String,
        val darkId: String,
        val isDark: Boolean,
        val currentId: String
    )

    private fun globalSnapshot() = GlobalSnapshot(
        ThemeManager.lightId,
        ThemeManager.darkId,
        ThemeManager.isDark,
        ThemeManager.current.id
    )

    private fun theme(id: String): AppTheme = ThemeManager.all().first { it.id == id }

    @Test
    fun resolve_chatBeatsProjectBeatsFallback_andUpdatesReactively() {
        val keys = TestKeys()
        try {
            val chat = keys.chat("precedence")
            val project = keys.project("precedence")
            val fallback = theme("sky")
            ThemeOverrides.setChat(chat, false, "lavender")
            ThemeOverrides.setProject(project, false, "mint")

            val seen = AtomicReference<String?>()
            val before = globalSnapshot()
            compose.setContent {
                val resolved = ThemeOverrides.resolve(
                    scope = ThemeScope(chatId = chat, projectKey = project),
                    dark = false,
                    fallback = fallback
                )
                SideEffect { seen.set(resolved.id) }
            }
            compose.waitUntil(timeoutMillis = 5_000) { seen.get() == "lavender" }

            compose.runOnIdle { ThemeOverrides.setChat(chat, false, null) }
            compose.waitUntil(timeoutMillis = 5_000) { seen.get() == "mint" }

            compose.runOnIdle { ThemeOverrides.setProject(project, false, null) }
            compose.waitUntil(timeoutMillis = 5_000) { seen.get() == fallback.id }

            compose.runOnIdle { ThemeOverrides.setChat(chat, false, "sakura") }
            compose.waitUntil(timeoutMillis = 5_000) { seen.get() == "sakura" }

            assertEquals(before, globalSnapshot())
        } finally {
            keys.cleanup()
        }
    }

    @Test
    fun resolve_lightAndDarkSidesMatchIndependently() {
        val keys = TestKeys()
        try {
            val chat = keys.chat("sides")
            val project = keys.project("sides")
            ThemeOverrides.setChat(chat, false, "lavender")
            ThemeOverrides.setProject(project, true, "nord")
            val lightFallback = theme("sky")
            val darkFallback = theme("discord")

            val lightSeen = AtomicReference<String?>()
            val darkSeen = AtomicReference<String?>()
            compose.setContent {
                val scope = ThemeScope(chatId = chat, projectKey = project)
                val light = ThemeOverrides.resolve(scope, dark = false, fallback = lightFallback)
                val dark = ThemeOverrides.resolve(scope, dark = true, fallback = darkFallback)
                SideEffect {
                    lightSeen.set(light.id)
                    darkSeen.set(dark.id)
                }
            }
            compose.waitUntil(timeoutMillis = 5_000) { lightSeen.get() != null && darkSeen.get() != null }
            assertEquals("lavender", lightSeen.get())
            assertEquals("nord", darkSeen.get())
        } finally {
            keys.cleanup()
        }
    }

    @Test
    fun resolve_skipsWrongSideAndMissingIdsWithoutDeletingThem() {
        val keys = TestKeys()
        try {
            val chat = keys.chat("invalid")
            val project = keys.project("invalid")
            val darkFallback = theme("discord")
            // lavender is a light theme stored on the dark side: wrong darkness.
            ThemeOverrides.setChat(chat, true, "lavender")
            ThemeOverrides.setProject(project, true, "nord")

            val seen = AtomicReference<String?>()
            compose.setContent {
                val resolved = ThemeOverrides.resolve(
                    scope = ThemeScope(chatId = chat, projectKey = project),
                    dark = true,
                    fallback = darkFallback
                )
                SideEffect { seen.set(resolved.id) }
            }
            compose.waitUntil(timeoutMillis = 5_000) { seen.get() == "nord" }
            assertEquals("lavender", ThemeOverrides.chatIdFor(chat, true))

            compose.runOnIdle {
                ThemeOverrides.setChat(chat, true, "theme_id_that_does_not_exist")
                ThemeOverrides.setProject(project, true, null)
            }
            compose.waitUntil(timeoutMillis = 5_000) { seen.get() == darkFallback.id }
            assertEquals("theme_id_that_does_not_exist", ThemeOverrides.chatIdFor(chat, true))
        } finally {
            keys.cleanup()
        }
    }

    @Test
    fun overrides_persistToSharedPreferencesAndRemapAndForgetStayKeyed() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ThemeOverrides.init(context)
        val keys = TestKeys()
        try {
            val oldId = keys.chat("old")
            val newId = keys.chat("new")
            val project = keys.project("same")
            ThemeOverrides.setChat(oldId, false, "lavender")
            ThemeOverrides.setChat(oldId, true, "nord")
            ThemeOverrides.setChat(newId, false, "sakura")
            ThemeOverrides.setProject(project, false, "mint")

            val prefs = context.getSharedPreferences("theme_overrides", Context.MODE_PRIVATE)
            val persistedChat = prefs.getString("chat", null).orEmpty()
            val persistedProject = prefs.getString("project", null).orEmpty()
            assertTrue(persistedChat.contains(oldId))
            assertTrue(persistedChat.contains("lavender"))
            assertTrue(persistedProject.contains(project))
            assertTrue(persistedProject.contains("mint"))

            assertTrue(ThemeOverrides.remapChat(oldId, newId))
            assertNull(ThemeOverrides.chatIdFor(oldId, false))
            assertNull(ThemeOverrides.chatIdFor(oldId, true))
            assertEquals("sakura", ThemeOverrides.chatIdFor(newId, false))
            assertEquals("nord", ThemeOverrides.chatIdFor(newId, true))
            assertFalse(ThemeOverrides.remapChat(oldId, newId))
            assertEquals("sakura", ThemeOverrides.chatIdFor(newId, false))
            assertEquals("nord", ThemeOverrides.chatIdFor(newId, true))

            assertTrue(ThemeOverrides.forgetChat(newId))
            assertNull(ThemeOverrides.chatIdFor(newId, false))
            assertNull(ThemeOverrides.chatIdFor(newId, true))
            assertEquals("mint", ThemeOverrides.projectIdFor(project, false))
        } finally {
            keys.cleanup()
        }
    }
}
