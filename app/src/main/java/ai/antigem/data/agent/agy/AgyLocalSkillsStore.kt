package ai.antigem.data.agent.agy

import ai.antigem.data.context.GlobalContext
import ai.antigem.data.remote.dto.GlobalScopeDto
import ai.antigem.data.remote.dto.InstalledPluginDto
import ai.antigem.data.remote.dto.InstalledSkillDto
import ai.antigem.data.remote.dto.SkillDefinitionDto
import ai.antigem.data.remote.dto.SkillScopeDto
import ai.antigem.data.remote.dto.WorkspaceScopeDto
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File

/**
 * Local filesystem discovery for Antigravity skills and plugins under ACP.
 * Reads ~/.gemini/skills, ~/.gemini/config/plugins, ~/.gemini/antigravity-cli/builtin/skills,
 * and workspace skill directories directly without needing the Cascade hub.
 */
internal object AgyLocalSkillsStore {

    fun defaultHomeDir(): File {
        val envHome = System.getenv("HOME")?.takeIf { it.isNotBlank() }?.let(::File)
        if (envHome != null && File(envHome, ".gemini").isDirectory) return envHome
        return File(GlobalContext.appFilesDir, "home")
    }

    fun discoverInstalledPlugins(homeDir: File = defaultHomeDir()): List<InstalledPluginDto> {
        val pluginsRoot = File(homeDir, ".gemini/config/plugins")
        if (!pluginsRoot.isDirectory) return emptyList()
        val dirs = pluginsRoot.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name.lowercase() } ?: return emptyList()
        return dirs.mapNotNull { dir -> parsePluginDir(dir) }
    }

    fun discoverSkills(
        scope: String = "GLOBAL",
        workspacePath: String? = null,
        homeDir: File = defaultHomeDir()
    ): List<SkillDefinitionDto> {
        val all = mutableListOf<SkillDefinitionDto>()
        val wsPath = workspacePath?.removePrefix("file://")?.takeIf { it.isNotBlank() }

        if (scope == "WORKSPACE" || scope == "ALL") {
            if (wsPath != null) {
                val wsDir = File(wsPath)
                listOf(File(wsDir, ".gemini/skills"), File(wsDir, ".agents/skills")).forEach { root ->
                    findSkillFiles(root).forEach { file ->
                        val parsed = parseSkillFile(file)
                        all += SkillDefinitionDto(
                            path = file.absolutePath,
                            name = parsed.name,
                            displayName = parsed.name,
                            description = parsed.description,
                            content = parsed.content,
                            isBuiltin = false,
                            baseDir = file.parentFile?.absolutePath.orEmpty(),
                            discoveredIn = root.absolutePath,
                            discoveryCategory = "DISCOVERY_CATEGORY_WORKSPACE",
                            scope = SkillScopeDto(workspaceScope = WorkspaceScopeDto(workspaceUri = wsPath))
                        )
                    }
                }
            }
        }

        if (scope == "GLOBAL" || scope == "ALL") {
            val userSkillsRoot = File(homeDir, ".gemini/skills")
            findSkillFiles(userSkillsRoot).forEach { file ->
                val parsed = parseSkillFile(file)
                all += SkillDefinitionDto(
                    path = file.absolutePath,
                    name = parsed.name,
                    displayName = parsed.name,
                    description = parsed.description,
                    content = parsed.content,
                    isBuiltin = false,
                    baseDir = file.parentFile?.absolutePath.orEmpty(),
                    discoveredIn = userSkillsRoot.absolutePath,
                    discoveryCategory = "DISCOVERY_CATEGORY_GLOBAL",
                    scope = SkillScopeDto(globalScope = GlobalScopeDto())
                )
            }

            discoverInstalledPlugins(homeDir).forEach { plugin ->
                val pluginLabel = plugin.displayName.ifBlank { plugin.name }
                plugin.skills.forEach { skill ->
                    all += SkillDefinitionDto(
                        path = skill.path,
                        name = skill.name,
                        displayName = skill.name,
                        description = skill.description,
                        content = skill.content,
                        isBuiltin = false,
                        pluginName = pluginLabel,
                        logo = plugin.logo.ifBlank { null },
                        baseDir = skill.baseDir,
                        discoveredIn = plugin.path,
                        discoveryCategory = "DISCOVERY_CATEGORY_INSTALLED",
                        scope = SkillScopeDto(globalScope = GlobalScopeDto())
                    )
                }
            }

            val builtinRoot = File(homeDir, ".gemini/antigravity-cli/builtin/skills")
            findSkillFiles(builtinRoot).forEach { file ->
                val parsed = parseSkillFile(file)
                all += SkillDefinitionDto(
                    path = file.absolutePath,
                    name = parsed.name,
                    displayName = parsed.name,
                    description = parsed.description,
                    content = parsed.content,
                    isBuiltin = true,
                    baseDir = file.parentFile?.absolutePath.orEmpty(),
                    discoveredIn = builtinRoot.absolutePath,
                    discoveryCategory = "DISCOVERY_CATEGORY_BUILTIN",
                    scope = SkillScopeDto(globalScope = GlobalScopeDto())
                )
            }
        }

        val seen = LinkedHashMap<String, SkillDefinitionDto>()
        for (skill in all) {
            seen.putIfAbsent(skill.name.lowercase(), skill)
        }
        return seen.values.sortedBy { it.name.lowercase() }
    }

    fun deleteInstalledPlugin(pluginId: String, homeDir: File = defaultHomeDir()): Result<Unit> = runCatching {
        val pluginsRoot = File(homeDir, ".gemini/config/plugins").canonicalFile
        require(pluginsRoot.isDirectory) { "Plugins directory not found." }
        val dirs = pluginsRoot.listFiles()?.filter { it.isDirectory }.orEmpty()
        val match = dirs.firstOrNull { dir ->
            dir.name == pluginId || parsePluginJson(dir)?.str("name") == pluginId
        } ?: error("Plugin not found: $pluginId")
        val target = match.canonicalFile
        require(target.parentFile == pluginsRoot) { "Refusing to delete path outside plugins directory." }
        check(target.deleteRecursively()) { "Failed to delete plugin directory: ${target.name}" }
    }

    private fun parsePluginJson(dir: File): JsonObject? {
        val manifest = File(dir, "plugin.json")
        if (!manifest.isFile) return null
        return runCatching { Json.parseToJsonElement(manifest.readText()) as? JsonObject }.getOrNull()
    }

    private fun JsonObject.str(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun parsePluginDir(dir: File): InstalledPluginDto? {
        val json = parsePluginJson(dir)
        val skillsRoot = File(dir, "skills")
        val skillFiles = findSkillFiles(skillsRoot)
        if (json == null && skillFiles.isEmpty()) return null
        val name = json?.str("name")?.takeIf { it.isNotBlank() } ?: dir.name
        val displayName = json?.str("displayName")?.takeIf { it.isNotBlank() } ?: name
        val description = json?.str("description").orEmpty()
        val version = json?.str("version").orEmpty()
        val rawLogo = json?.str("logo").orEmpty()
        val logo = when {
            rawLogo.isBlank() -> ""
            rawLogo.startsWith("http://") || rawLogo.startsWith("https://") || rawLogo.startsWith("/") -> rawLogo
            else -> File(dir, rawLogo).takeIf { it.isFile }?.absolutePath.orEmpty()
        }
        val skills = skillFiles.map { file ->
            val parsed = parseSkillFile(file)
            InstalledSkillDto(
                name = parsed.name,
                description = parsed.description,
                path = file.absolutePath,
                content = parsed.content,
                baseDir = file.parentFile?.absolutePath.orEmpty(),
                scope = SkillScopeDto(globalScope = GlobalScopeDto())
            )
        }
        return InstalledPluginDto(
            name = name,
            displayName = displayName,
            description = description,
            version = version,
            logo = logo,
            path = dir.absolutePath,
            isGlobal = true,
            skills = skills
        )
    }

    private fun findSkillFiles(root: File, maxDepth: Int = 3): List<File> {
        if (!root.isDirectory) return emptyList()
        val results = mutableListOf<File>()
        fun walk(dir: File, depth: Int) {
            if (depth > maxDepth) return
            val entries = dir.listFiles()?.sortedBy { it.name.lowercase() } ?: return
            for (entry in entries) {
                when {
                    entry.isFile && entry.name.equals("SKILL.md", ignoreCase = true) -> results += entry
                    entry.isDirectory && !entry.name.startsWith(".") && entry.name != "node_modules" -> walk(entry, depth + 1)
                }
            }
        }
        walk(root, 0)
        return results
    }

    private data class ParsedSkill(val name: String, val description: String, val content: String)

    private fun parseSkillFile(file: File): ParsedSkill {
        val content = runCatching { file.readText() }.getOrDefault("")
        var name = ""
        var description = ""
        val lines = content.lines()
        if (lines.firstOrNull()?.trim() == "---") {
            val end = lines.drop(1).indexOfFirst { it.trim() == "---" }
            if (end >= 0) {
                val fm = lines.subList(1, end + 1)
                var i = 0
                while (i < fm.size) {
                    val line = fm[i]
                    val colon = line.indexOf(':')
                    if (colon > 0 && !line.startsWith(" ") && !line.startsWith("\t")) {
                        val key = line.substring(0, colon).trim().lowercase()
                        var value = line.substring(colon + 1).trim()
                        if (value == "|" || value == ">" || value == "|-" || value == ">-") {
                            val block = mutableListOf<String>()
                            i++
                            while (i < fm.size && (fm[i].startsWith(" ") || fm[i].startsWith("\t") || fm[i].isBlank())) {
                                block += fm[i].trim()
                                i++
                            }
                            value = block.filter { it.isNotEmpty() }.joinToString(" ")
                            if (key == "name") name = unquote(value)
                            if (key == "description") description = unquote(value)
                            continue
                        }
                        if (key == "name") name = unquote(value)
                        if (key == "description") description = unquote(value)
                    }
                    i++
                }
            }
        }
        if (name.isBlank()) name = file.parentFile?.name?.takeIf { it.isNotBlank() && it != "skills" } ?: file.nameWithoutExtension
        if (description.isBlank()) {
            description = lines.firstOrNull { it.isNotBlank() && !it.trim().startsWith("#") && it.trim() != "---" }?.trim().orEmpty()
        }
        return ParsedSkill(name = name, description = description, content = content)
    }

    private fun unquote(raw: String): String {
        val s = raw.trim()
        return if (s.length >= 2 && ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'")))) {
            s.substring(1, s.length - 1).trim()
        } else s
    }
}
