package ai.antigem.theme

import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.Conversation
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM-safe tests for project-key normalization and the in-memory override store. Nothing here initializes
 * Android preferences or resolves Compose locals; instrumentation tests cover those.
 */
class ThemeScopeTest {
    private class TestKeys {
        private val prefix = "theme_jvm_test_${UUID.randomUUID()}"
        private val chats = mutableListOf<String>()
        private val projects = mutableListOf<String>()

        fun chat(name: String): String = "$prefix:chat:$name".also { chats += it }
        fun project(name: String): String = "$prefix:project:$name".also { projects += it }

        fun cleanup() {
            chats.forEach { ThemeOverrides.forgetChat(it) }
            projects.forEach { ThemeOverrides.forgetProject(it) }
        }
    }

    private fun conversation(
        id: String = "conv",
        title: String = "Existing chat",
        workspaceUri: String = "",
        cloudProjectId: String? = null,
        agent: AgentKind = AgentKind.AGY
    ) = Conversation(
        id = id,
        title = title,
        workspaceUri = workspaceUri,
        cloudProjectId = cloudProjectId,
        agent = agent
    )

    @Test
    fun projectKey_localFolderUsesNormalizedHostFileUriFolderKey() {
        val plain = conversation(workspaceUri = "file:///home/me/My%20App/")
        assertEquals("local:/home/me/My App", projectKeyOf(plain))

        val samePathUnencoded = conversation(workspaceUri = "/home/me/My App")
        assertEquals(projectKeyOf(plain), projectKeyOf(samePathUnencoded))

        val windows = conversation(workspaceUri = "file:///c:/Users/Me/My%20App")
        assertEquals("local:c:/users/me/my app", projectKeyOf(windows))
    }

    @Test
    fun projectKey_cloudIdIsDistinctFromAFolderWithTheSameText() {
        val cloud = conversation(id = "c1", workspaceUri = "file:///project-x", cloudProjectId = "project-x")
        val local = conversation(id = "c2", workspaceUri = "file:///project-x")
        assertEquals("cloud:project-x", projectKeyOf(cloud))
        assertEquals("local:/project-x", projectKeyOf(local))
        assertNotEquals(projectKeyOf(cloud), projectKeyOf(local))
    }

    @Test
    fun projectKey_hostNamespacesKeepSamePathOnDifferentHostsDistinct() {
        val local = conversation(workspaceUri = "file:///data/workspace/repo")
        val boxA = conversation(workspaceUri = "file:///data/workspace/repo")
        val boxB = conversation(workspaceUri = "file:///data/workspace/repo")

        assertEquals("local:/data/workspace/repo", projectKeyOf(local))
        assertEquals(
            "box:box-a:/data/workspace/repo",
            projectKeyOf(boxA, isRemote = true, hostId = "box-a")
        )
        assertEquals(
            "box:box-b:/data/workspace/repo",
            projectKeyOf(boxB, isRemote = true, hostId = "box-b")
        )
        assertNotEquals(
            projectKeyOf(boxA, isRemote = true, hostId = "box-a"),
            projectKeyOf(boxB, isRemote = true, hostId = "box-b")
        )
        assertEquals(
            "box:default:/data/workspace/repo",
            projectKeyOf(boxA, isRemote = true, hostId = null)
        )
    }

    @Test
    fun projectKey_freshChatUsesReliableFallbackButEstablishedChatDoesNot() {
        val fresh = conversation(id = "codex-new-1", title = "New Chat")
        assertEquals(
            "local:/home/me/Fresh",
            projectKeyOf(fresh, activeProjectPath = "/home/me/Fresh")
        )
        assertEquals(
            "box:box-a:/data/workspace/remote",
            projectKeyOf(
                fresh,
                selectedCloudWorkspace = "/data/workspace/remote",
                isRemote = true,
                hostId = "box-a",
                activeProjectPath = "/home/me/ignored"
            )
        )
        // An empty local on-device chat has no project, even when a project is active.
        assertNull(
            projectKeyOf(
                conversation(id = "local-new-1", title = "New Chat", agent = AgentKind.LOCAL),
                activeProjectPath = "/home/me/Fresh"
            )
        )
        // An established chat without a workspace must not inherit the global active project.
        assertNull(
            projectKeyOf(
                conversation(id = "existing", title = "Refactor"),
                activeProjectPath = "/home/me/Fresh"
            )
        )
        assertNull(projectKeyOf(null, activeProjectPath = "/home/me/Fresh"))
    }

    @Test
    fun overrides_lightAndDarkAreIndependentAndClearingOneKeepsTheOther() {
        val keys = TestKeys()
        try {
            val chat = keys.chat("sides")
            ThemeOverrides.setChat(chat, false, "lavender")
            ThemeOverrides.setChat(chat, true, "nord")
            assertEquals("lavender", ThemeOverrides.chatIdFor(chat, false))
            assertEquals("nord", ThemeOverrides.chatIdFor(chat, true))

            ThemeOverrides.setChat(chat, false, null)
            assertNull(ThemeOverrides.chatIdFor(chat, false))
            assertEquals("nord", ThemeOverrides.chatIdFor(chat, true))

            ThemeOverrides.setChat(chat, true, "   ")
            assertNull(ThemeOverrides.chatIdFor(chat, true))
        } finally {
            keys.cleanup()
        }
    }

    @Test
    fun overrides_chatAndProjectNamespacesAreIsolated() {
        val keys = TestKeys()
        try {
            val chatKey = keys.chat("shared")
            val projectKey = keys.project("shared")
            // Deliberately use the same test suffix in both maps; they must not alias.
            ThemeOverrides.setChat(chatKey, false, "lavender")
            ThemeOverrides.setProject(projectKey, false, "mint")
            assertEquals("lavender", ThemeOverrides.chatIdFor(chatKey, false))
            assertEquals("mint", ThemeOverrides.projectIdFor(projectKey, false))

            ThemeOverrides.forgetChat(chatKey)
            assertNull(ThemeOverrides.chatIdFor(chatKey, false))
            assertEquals("mint", ThemeOverrides.projectIdFor(projectKey, false))

            ThemeOverrides.forgetProject(projectKey)
            assertNull(ThemeOverrides.projectIdFor(projectKey, false))
        } finally {
            keys.cleanup()
        }
    }

    @Test
    fun overrides_repeatedRemapIsIdempotentAndKeepsDestinationPerSide() {
        val keys = TestKeys()
        try {
            val oldId = keys.chat("old")
            val newId = keys.chat("new")
            ThemeOverrides.setChat(oldId, false, "lavender")
            ThemeOverrides.setChat(oldId, true, "nord")
            ThemeOverrides.setChat(newId, false, "sakura")

            assertTrue(ThemeOverrides.remapChat(oldId, newId))
            assertNull(ThemeOverrides.chatIdFor(oldId, false))
            assertNull(ThemeOverrides.chatIdFor(oldId, true))
            assertEquals("sakura", ThemeOverrides.chatIdFor(newId, false)) // destination wins on its side
            assertEquals("nord", ThemeOverrides.chatIdFor(newId, true)) // missing destination side follows

            assertFalse(ThemeOverrides.remapChat(oldId, newId)) // repeated: source is gone
            assertEquals("sakura", ThemeOverrides.chatIdFor(newId, false))
            assertEquals("nord", ThemeOverrides.chatIdFor(newId, true))
        } finally {
            keys.cleanup()
        }
    }

    @Test
    fun overrides_remapWithMissingSourceLeavesDestinationUntouched() {
        val keys = TestKeys()
        try {
            val missing = keys.chat("missing")
            val dest = keys.chat("dest")
            ThemeOverrides.setChat(dest, false, "sakura")
            ThemeOverrides.setChat(dest, true, "nord")

            assertFalse(ThemeOverrides.remapChat(missing, dest))
            assertEquals("sakura", ThemeOverrides.chatIdFor(dest, false))
            assertEquals("nord", ThemeOverrides.chatIdFor(dest, true))
        } finally {
            keys.cleanup()
        }
    }

    @Test
    fun overrides_forgetChatRemovesOnlyThatChat() {
        val keys = TestKeys()
        try {
            val chatA = keys.chat("forget-a")
            val chatB = keys.chat("forget-b")
            ThemeOverrides.setChat(chatA, false, "lavender")
            ThemeOverrides.setChat(chatB, false, "sakura")

            assertTrue(ThemeOverrides.forgetChat(chatA))
            assertNull(ThemeOverrides.chatIdFor(chatA, false))
            assertEquals("sakura", ThemeOverrides.chatIdFor(chatB, false))
            assertFalse(ThemeOverrides.forgetChat(chatA))
        } finally {
            keys.cleanup()
        }
    }
}
