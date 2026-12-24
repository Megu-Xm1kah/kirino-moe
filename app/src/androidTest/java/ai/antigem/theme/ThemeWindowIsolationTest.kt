package ai.antigem.theme

import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Compose-level isolation across two simultaneously composed windows. Uses the W1 providers
 * (LocalWindowTheme / LocalWindowColors) supplied by gemini/engine.
 */
@RunWith(AndroidJUnit4::class)
class ThemeWindowIsolationTest {
    @get:Rule
    val compose = createComposeRule()

    private class TestKeys {
        private val prefix = "theme_window_test_${UUID.randomUUID()}"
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

    private fun expected(id: String): String {
        val t = theme(id)
        return "${t.id}:${ThemeManager.schemeOf(t).primary}"
    }

    @Test
    fun twoChatWindows_changeOneLeavesTheOtherAndGlobalUnchanged() {
        val keys = TestKeys()
        try {
            val chatA = keys.chat("a")
            val chatB = keys.chat("b")
            ThemeOverrides.setChat(chatA, false, "lavender")
            ThemeOverrides.setChat(chatB, false, "sakura")
            val seen = ConcurrentHashMap<String, String>()
            val before = globalSnapshot()

            compose.setContent {
                GeminiTheme(darkTheme = false, scope = ThemeScope(chatId = chatA)) {
                    val t = LocalWindowTheme.current
                    val c = LocalWindowColors.current
                    SideEffect { seen["A"] = "${t.id}:${c.primary}" }
                    Text("A")
                }
                GeminiTheme(darkTheme = false, scope = ThemeScope(chatId = chatB)) {
                    val t = LocalWindowTheme.current
                    val c = LocalWindowColors.current
                    SideEffect { seen["B"] = "${t.id}:${c.primary}" }
                    Text("B")
                }
            }
            compose.waitUntil(timeoutMillis = 5_000) { seen["A"] != null && seen["B"] != null }
            assertEquals(expected("lavender"), seen["A"])
            assertEquals(expected("sakura"), seen["B"])
            val bBefore = seen["B"]

            compose.runOnIdle { ThemeOverrides.setChat(chatA, false, "mint") }
            compose.waitUntil(timeoutMillis = 5_000) { seen["A"]?.startsWith("mint:") == true }
            assertEquals(expected("mint"), seen["A"])
            assertEquals(bBefore, seen["B"])
            assertEquals(before, globalSnapshot())
        } finally {
            keys.cleanup()
        }
    }

    @Test
    fun twoWindows_sameScopeResolveMatchingLightAndDarkSides() {
        val keys = TestKeys()
        try {
            val chat = keys.chat("sides")
            ThemeOverrides.setChat(chat, false, "lavender")
            ThemeOverrides.setChat(chat, true, "nord")
            val seen = ConcurrentHashMap<String, String>()
            val before = globalSnapshot()

            compose.setContent {
                GeminiTheme(darkTheme = false, scope = ThemeScope(chatId = chat)) {
                    val t = LocalWindowTheme.current
                    SideEffect { seen["light"] = "${t.id}:${isAppInDarkTheme()}" }
                    Text("Light")
                }
                GeminiTheme(darkTheme = true, scope = ThemeScope(chatId = chat)) {
                    val t = LocalWindowTheme.current
                    SideEffect { seen["dark"] = "${t.id}:${isAppInDarkTheme()}" }
                    Text("Dark")
                }
            }
            compose.waitUntil(timeoutMillis = 5_000) { seen["light"] != null && seen["dark"] != null }
            assertEquals("lavender:false", seen["light"])
            assertEquals("nord:true", seen["dark"])
            assertEquals(before, globalSnapshot())
        } finally {
            keys.cleanup()
        }
    }

    @Test
    fun twoProjectWindows_changeOneLeavesTheOtherAndGlobalUnchanged() {
        val keys = TestKeys()
        try {
            val projectA = keys.project("a")
            val projectB = keys.project("b")
            ThemeOverrides.setProject(projectA, false, "lavender")
            ThemeOverrides.setProject(projectB, false, "mint")
            val seen = ConcurrentHashMap<String, String>()
            val before = globalSnapshot()

            compose.setContent {
                GeminiTheme(darkTheme = false, scope = ThemeScope(projectKey = projectA)) {
                    val t = LocalWindowTheme.current
                    val c = LocalWindowColors.current
                    SideEffect { seen["A"] = "${t.id}:${c.primary}" }
                    Text("A")
                }
                GeminiTheme(darkTheme = false, scope = ThemeScope(projectKey = projectB)) {
                    val t = LocalWindowTheme.current
                    val c = LocalWindowColors.current
                    SideEffect { seen["B"] = "${t.id}:${c.primary}" }
                    Text("B")
                }
            }
            compose.waitUntil(timeoutMillis = 5_000) { seen["A"] != null && seen["B"] != null }
            assertEquals(expected("lavender"), seen["A"])
            assertEquals(expected("mint"), seen["B"])
            val bBefore = seen["B"]

            compose.runOnIdle { ThemeOverrides.setProject(projectA, false, "sakura") }
            compose.waitUntil(timeoutMillis = 5_000) { seen["A"]?.startsWith("sakura:") == true }
            assertEquals(expected("sakura"), seen["A"])
            assertEquals(bBefore, seen["B"])
            assertEquals(before, globalSnapshot())
        } finally {
            keys.cleanup()
        }
    }
}
