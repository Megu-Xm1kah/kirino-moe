package ai.antigem.data.agent.agy

import ai.antigem.data.context.GlobalContext
import ai.antigem.data.memory.AgentMemory
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AgyLocalSkillsStoreTest {

    @Test
    fun globalContextRenameEdgeCasesAndPromotion() {
        val draftId = "draft-test-rename-1"
        val realId = "real-session-rename-1"
        val existingId = "existing-session-1"
        GlobalContext.forget(draftId)
        GlobalContext.forget(realId)
        GlobalContext.forget(existingId)

        GlobalContext.markSent(draftId, "fp123")
        GlobalContext.markSent(existingId, "keep-me")

        // Null, blank, same-ID, and missing-oldId must be no-ops and never clobber existingId
        GlobalContext.rename(null, existingId)
        GlobalContext.rename("", existingId)
        GlobalContext.rename(existingId, existingId)
        GlobalContext.rename("missing-id", existingId)
        assertEquals("keep-me", GlobalContext.sentFingerprint(existingId))

        // Valid draft -> real promotion moves fingerprint cleanly
        GlobalContext.rename(draftId, realId)
        assertNull(GlobalContext.sentFingerprint(draftId))
        assertEquals("fp123", GlobalContext.sentFingerprint(realId))

        GlobalContext.forget(realId)
        GlobalContext.forget(existingId)
    }

    @Test
    fun agentMemoryRenameMovesHeldBackResendEntry() {
        val draftId = "draft-mem-1"
        val realId = "real-mem-1"
        AgentMemory.markSent(draftId)
        AgentMemory.markSent(realId)

        AgentMemory.forget(draftId)
        assertTrue(AgentMemory.needsResend(draftId))
        assertFalse(AgentMemory.needsResend(realId))

        AgentMemory.rename(draftId, realId)
        assertFalse(AgentMemory.needsResend(draftId))
        assertTrue(AgentMemory.needsResend(realId))

        AgentMemory.markSent(realId)
    }

    @Test
    fun discoversSkillsFrontmatterScopesAndEncodedWorkspaceUri() {
        val home = Files.createTempDirectory("agy-local-skills-test").toFile()
        val workspaceParent = Files.createTempDirectory("agy-workspace-parent").toFile()
        val workspace = File(workspaceParent, "My Project").apply { mkdirs() }
        try {
            // Global skill with frontmatter missing description -> falls back to markdown body, not frontmatter line
            val noDescDir = File(home, ".gemini/skills/no-desc")
            noDescDir.mkdirs()
            File(noDescDir, "SKILL.md").writeText(
                """
                ---
                name: no-desc
                ---
                # Heading
                Real body description line.
                """.trimIndent()
            )

            // Global skill with >+ block scalar
            val blockDir = File(home, ".gemini/skills/block-scalar")
            blockDir.mkdirs()
            File(blockDir, "SKILL.md").writeText(
                """
                ---
                name: block-scalar
                description: >+
                  Folded keep
                  description
                ---
                Body
                """.trimIndent()
            )

            // Global skill with duplicate name (should be overridden by workspace skill when scope=ALL)
            val dupGlobal = File(home, ".gemini/skills/shared-name")
            dupGlobal.mkdirs()
            File(dupGlobal, "SKILL.md").writeText(
                """
                ---
                name: shared-name
                description: Global version
                ---
                Global
                """.trimIndent()
            )

            // Workspace skill with same name (case-insensitive) + no frontmatter fallback
            val dupWs = File(workspace, ".gemini/skills/Shared-Name")
            dupWs.mkdirs()
            File(dupWs, "SKILL.md").writeText(
                """
                # Workspace Skill
                Workspace version wins.
                """.trimIndent()
            )

            val encodedUri = "file://${workspace.absolutePath.replace(" ", "%20")}"
            val allSkills = AgyLocalSkillsStore.discoverSkills("ALL", encodedUri, home)
            val byName = allSkills.associateBy { it.name.lowercase() }

            assertEquals("Real body description line.", byName["no-desc"]?.description)
            assertEquals("Folded keep description", byName["block-scalar"]?.description)
            assertEquals("Workspace version wins.", byName["shared-name"]?.description)
            assertEquals("DISCOVERY_CATEGORY_WORKSPACE", byName["shared-name"]?.discoveryCategory)
        } finally {
            home.deleteRecursively()
            workspaceParent.deleteRecursively()
        }
    }

    @Test
    fun pluginsSkipDotDirsEnforceLogoContainmentAndDeleteWithoutFollowingSymlinks() {
        val home = Files.createTempDirectory("agy-plugin-safety-test").toFile()
        val outsideDir = Files.createTempDirectory("agy-outside-target").toFile()
        try {
            val outsideSecret = File(outsideDir, "keep.txt").apply { writeText("do not delete") }
            val outsideLogo = File(outsideDir, "evil.png").apply { writeBytes(byteArrayOf(9, 9)) }

            val pluginsRoot = File(home, ".gemini/config/plugins").apply { mkdirs() }
            // Dot-directory must be skipped
            File(pluginsRoot, ".hidden-plugin").apply {
                mkdirs()
                File(this, "plugin.json").writeText("""{"name":"hidden"}""")
            }

            // Malformed plugin.json with no skills must be skipped cleanly
            File(pluginsRoot, "broken-plugin").apply {
                mkdirs()
                File(this, "plugin.json").writeText("{not valid json")
            }

            // Valid plugin with traversal logo + symlink pointing outside pluginsRoot
            val pluginDir = File(pluginsRoot, "sample-plugin").apply { mkdirs() }
            File(pluginDir, "plugin.json").writeText(
                """
                {
                  "name": "sample-plugin",
                  "displayName": "Sample Plugin",
                  "version": "1.0.0",
                  "logo": "${outsideLogo.absolutePath}"
                }
                """.trimIndent()
            )
            val skillsDir = File(pluginDir, "skills/my-skill").apply { mkdirs() }
            File(skillsDir, "SKILL.md").writeText("---\nname: my-skill\ndescription: ok\n---\nBody")
            val linkInsidePlugin = File(pluginDir, "external-link").toPath()
            Files.createSymbolicLink(linkInsidePlugin, outsideDir.toPath())

            // Exact dir name match must take precedence over another dir's plugin.json "name"
            val spoofDir = File(pluginsRoot, "aaa-spoof").apply { mkdirs() }
            File(spoofDir, "plugin.json").writeText("""{"name":"real-target"}""")
            val realDir = File(pluginsRoot, "real-target").apply { mkdirs() }
            File(realDir, "plugin.json").writeText("""{"name":"other"}""")

            val plugins = AgyLocalSkillsStore.discoverInstalledPlugins(home)
            val sample = plugins.firstOrNull { it.name == "sample-plugin" }
            assertNotNull(sample)
            assertEquals("Outside logo path must be rejected", "", sample!!.logo)
            assertTrue(plugins.none { it.name == "hidden" })

            // Path traversal must fail
            assertTrue(AgyLocalSkillsStore.deleteInstalledPlugin("../skills", home).isFailure)

            // Deleting sample-plugin must remove pluginDir WITHOUT deleting outsideSecret through the symlink
            assertTrue(AgyLocalSkillsStore.deleteInstalledPlugin("sample-plugin", home).isSuccess)
            assertFalse(pluginDir.exists())
            assertTrue("External symlink target must survive plugin deletion", outsideSecret.isFile)

            // Deleting "real-target" must delete real-target/, not aaa-spoof/
            assertTrue(AgyLocalSkillsStore.deleteInstalledPlugin("real-target", home).isSuccess)
            assertFalse(realDir.exists())
            assertTrue(spoofDir.isDirectory)
        } finally {
            home.deleteRecursively()
            outsideDir.deleteRecursively()
        }
    }
}
