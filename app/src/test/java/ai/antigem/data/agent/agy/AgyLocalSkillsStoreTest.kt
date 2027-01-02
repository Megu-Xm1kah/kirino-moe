package ai.antigem.data.agent.agy

import ai.antigem.data.context.GlobalContext
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AgyLocalSkillsStoreTest {

    @Test
    fun globalContextRenameMovesDraftFingerprintToRealSessionId() {
        val draftId = "draft-test-rename-1"
        val realId = "real-session-rename-1"
        GlobalContext.forget(draftId)
        GlobalContext.forget(realId)

        GlobalContext.markSent(draftId, "fp123")
        assertEquals("fp123", GlobalContext.sentFingerprint(draftId))
        assertNull(GlobalContext.sentFingerprint(realId))

        GlobalContext.rename(draftId, realId)

        assertNull(GlobalContext.sentFingerprint(draftId))
        assertEquals("fp123", GlobalContext.sentFingerprint(realId))

        GlobalContext.forget(realId)
    }

    @Test
    fun discoversLocalSkillsPluginsAndDeletesSafely() {
        val home = Files.createTempDirectory("agy-local-skills-test").toFile()
        val workspace = Files.createTempDirectory("agy-workspace-test").toFile()
        try {
            // Global skill
            val globalSkillDir = File(home, ".gemini/skills/my-global")
            globalSkillDir.mkdirs()
            File(globalSkillDir, "SKILL.md").writeText(
                """
                ---
                name: my-global
                description: "Global skill description"
                ---
                # Global Skill
                """.trimIndent()
            )

            // Builtin skill
            val builtinSkillDir = File(home, ".gemini/antigravity-cli/builtin/skills/my-builtin")
            builtinSkillDir.mkdirs()
            File(builtinSkillDir, "SKILL.md").writeText(
                """
                ---
                name: my-builtin
                description: >
                  Multiline builtin
                  description text
                ---
                # Builtin
                """.trimIndent()
            )

            // Installed plugin + skill + logo
            val pluginDir = File(home, ".gemini/config/plugins/sample-plugin")
            File(pluginDir, "assets").mkdirs()
            File(pluginDir, "assets/logo.png").writeBytes(byteArrayOf(1, 2, 3))
            File(pluginDir, "plugin.json").writeText(
                """
                {
                  "name": "sample-plugin",
                  "displayName": "Sample Plugin",
                  "version": "1.2.3",
                  "description": "Plugin desc",
                  "logo": "assets/logo.png"
                }
                """.trimIndent()
            )
            val pluginSkillDir = File(pluginDir, "skills/plugin-skill")
            pluginSkillDir.mkdirs()
            File(pluginSkillDir, "SKILL.md").writeText(
                """
                ---
                name: plugin-skill
                description: From sample plugin
                ---
                Body
                """.trimIndent()
            )

            // Workspace skill
            val wsSkillDir = File(workspace, ".gemini/skills/ws-only")
            wsSkillDir.mkdirs()
            File(wsSkillDir, "SKILL.md").writeText(
                """
                ---
                name: ws-only
                description: Workspace skill
                ---
                Body
                """.trimIndent()
            )

            val plugins = AgyLocalSkillsStore.discoverInstalledPlugins(home)
            assertEquals(1, plugins.size)
            assertEquals("sample-plugin", plugins[0].name)
            assertEquals("Sample Plugin", plugins[0].displayName)
            assertEquals("1.2.3", plugins[0].version)
            assertTrue(plugins[0].logo.endsWith("assets/logo.png"))
            assertEquals(1, plugins[0].skills.size)
            assertEquals("plugin-skill", plugins[0].skills[0].name)

            val globalSkills = AgyLocalSkillsStore.discoverSkills("GLOBAL", workspace.absolutePath, home)
            assertEquals(listOf("my-builtin", "my-global", "plugin-skill"), globalSkills.map { it.name })
            assertEquals("Multiline builtin description text", globalSkills.first { it.name == "my-builtin" }.description)
            assertEquals("Sample Plugin", globalSkills.first { it.name == "plugin-skill" }.pluginName)

            val wsSkills = AgyLocalSkillsStore.discoverSkills("WORKSPACE", workspace.absolutePath, home)
            assertEquals(listOf("ws-only"), wsSkills.map { it.name })

            val allSkills = AgyLocalSkillsStore.discoverSkills("ALL", workspace.absolutePath, home)
            assertEquals(listOf("my-builtin", "my-global", "plugin-skill", "ws-only"), allSkills.map { it.name })

            // Path traversal must fail
            assertTrue(AgyLocalSkillsStore.deleteInstalledPlugin("../skills", home).isFailure)
            assertTrue(globalSkillDir.isDirectory)

            // Valid delete removes plugin
            assertTrue(AgyLocalSkillsStore.deleteInstalledPlugin("sample-plugin", home).isSuccess)
            assertFalse(pluginDir.exists())
            assertTrue(AgyLocalSkillsStore.discoverInstalledPlugins(home).isEmpty())
        } finally {
            home.deleteRecursively()
            workspace.deleteRecursively()
        }
    }
}
