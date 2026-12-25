package ai.antigem.data.remote

import org.junit.Assert.assertEquals
import org.junit.Test

class CloudOrchParentSyncTest {

    @Test
    fun collectsParentLinksAcrossAllAgentTypes() {
        val registry = listOf(
            RegistryChat(id = "oc-child", agent = "opencode", parent = "parent-1"),
            RegistryChat(id = "codex-child", agent = "codex", parent = "parent-1"),
            RegistryChat(id = "dsh-child", agent = "dsh", parent = "  parent-2  "),
            RegistryChat(id = "agy-child", agent = "agy", parent = "parent-2"),
            RegistryChat(id = "root-chat", agent = "opencode", parent = ""),
            RegistryChat(id = "   ", agent = "dsh", parent = "parent-1"),
        )

        val links = CloudOrchRegistryClient.collectCloudParentLinks(
            registry = registry,
            forgotten = emptySet(),
            existingLinks = emptyMap(),
        )

        assertEquals(
            listOf(
                "parent-1" to "oc-child",
                "parent-1" to "codex-child",
                "parent-2" to "dsh-child",
                "parent-2" to "agy-child",
            ),
            links,
        )
    }

    @Test
    fun skipsForgottenIds() {
        val registry = listOf(
            RegistryChat(id = "deleted-child", agent = "opencode", parent = "parent-1"),
            RegistryChat(id = "active-child", agent = "codex", parent = "parent-1"),
        )

        val links = CloudOrchRegistryClient.collectCloudParentLinks(
            registry = registry,
            forgotten = setOf("deleted-child"),
            existingLinks = emptyMap(),
        )

        assertEquals(listOf("parent-1" to "active-child"), links)
    }

    @Test
    fun doesNotOverwriteExistingLinks() {
        val registry = listOf(
            RegistryChat(id = "reparented-child", agent = "dsh", parent = "daemon-parent"),
            RegistryChat(id = "new-child", agent = "opencode", parent = "daemon-parent"),
        )

        val links = CloudOrchRegistryClient.collectCloudParentLinks(
            registry = registry,
            forgotten = emptySet(),
            existingLinks = mapOf("reparented-child" to "manual-parent"),
        )

        assertEquals(listOf("daemon-parent" to "new-child"), links)
    }

    @Test
    fun skipsSelfLinksAndDirectTwoNodeCycles() {
        val registry = listOf(
            RegistryChat(id = "self-chat", agent = "codex", parent = "self-chat"),
            // existingLinks already has b -> a, so a -> b would form a 2-node cycle
            RegistryChat(id = "a", agent = "opencode", parent = "b"),
            // batch-internal 2-node cycle: c -> d is accepted, d -> c is skipped
            RegistryChat(id = "c", agent = "dsh", parent = "d"),
            RegistryChat(id = "d", agent = "dsh", parent = "c"),
        )

        val links = CloudOrchRegistryClient.collectCloudParentLinks(
            registry = registry,
            forgotten = emptySet(),
            existingLinks = mapOf("b" to "a"),
        )

        assertEquals(listOf("d" to "c"), links)
    }
}
