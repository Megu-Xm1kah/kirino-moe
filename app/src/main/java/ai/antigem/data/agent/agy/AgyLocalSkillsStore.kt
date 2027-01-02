package ai.antigem.data.agent.agy

import ai.antigem.data.context.GlobalContext
import ai.antigem.data.remote.HostFileUri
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
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * Local filesystem discovery for Antigravity skills and plugins under ACP.
 * Reads ~/.gemini/skills, ~/.gemini/config/plugins, ~/.gemini/antigravity-cli/builtin/skills,
 * and workspace skill directories directly when running on the phone's built-in environment.
 */
internal object AgyLocalSkillsStore {

    private val BLOCK_SCALAR_HEADER = Regex("^[|>][+-]?\\d*$|^[|>]\\d*[+-]?$")

    /** True only when the active host is the phone's built-in Termux environment (not remote/PC/chroot). */
    fun isLocalHostAvailable(): Boolean = GlobalContext.canReadAppFiles

    fun defaultHomeDir(): File {
        val envHome = System.getenv("HOME")?.takeIf { it.isNotBlank() }?.let(::File)
        val raw = if (envHome != null && File(envHome, ".gemini").isDirectory) envHome else File(GlobalContext.appFilesDir, "home")
        return runCatching { raw.canonicalFile }.getOrDefault(raw)
    }

    fun discoverInstalledPlugins(homeDir: File = defaultHomeDir()): List<InstalledPluginDto> {
        val home = runCatching { homeDir.canonicalFile }.getOrDefault(homeDir)
        val pluginsRoot = File(home, ".gemini/config/plugins")
        if (!pluginsRoot.isDirectory) return emptyList()
        val dirs = pluginsRoot.listFiles()
            ?.filter { it.isDirectory && !it.name.startsWith(".") }
            ?.sortedBy { it.name.lowercase() }
            ?: return emptyList()
        return dirs.mapNotNull { dir -> parsePluginDir(dir) }
    }

    fun discoverSkills(
        scope: String = "GLOBAL",
        workspacePath: String? = null,
        homeDir: File = defaultHomeDir()
    ): List<SkillDefinitionDto> {
        val home = runCatching { homeDir.canonicalFile }.getOrDefault(homeDir)
        val all = mutableListOf<SkillDefinitionDto>()
        val wsPath = workspacePath?.takeIf { it.isNotBlank() }?.let { HostFileUri.toPath(it) }?.takeIf { it.isNotBlank() }

        if (scope == "WORKSPACE" || scope == "ALL") {
            if (wsPath != null) {
                val wsDir = File(wsPath)
                listOf(File(wsDir, ".gemini/skills"), File(wsDir, ".agents/skills")).forEach { root ->
                    findSkillFiles(root).forEach { file ->
                        val canonical = runCatching { file.canonicalFile }.getOrDefault(file)
                        val parsed = parseSkillFile(canonical)
                        all += SkillDefinitionDto(
                            path = canonical.absolutePath,
                            name = parsed.name,
                            displayName = parsed.name,
                            description = parsed.description,
                            content = parsed.content,
                            isBuiltin = false,
                            baseDir = canonical.parentFile?.absolutePath.orEmpty(),
                            discoveredIn = root.absolutePath,
                            discoveryCategory = "DISCOVERY_CATEGORY_WORKSPACE",
                            scope = SkillScopeDto(workspaceScope = WorkspaceScopeDto(workspaceUri = wsPath))
                        )
                    }
                }
            }
        }

        if (scope == "GLOBAL" || scope == "ALL") {
            val userSkillsRoot = File(home, ".gemini/skills")
            findSkillFiles(userSkillsRoot).forEach { file ->
                val canonical = runCatching { file.canonicalFile }.getOrDefault(file)
                val parsed = parseSkillFile(canonical)
                all += SkillDefinitionDto(
                    path = canonical.absolutePath,
                    name = parsed.name,
                    displayName = parsed.name,
                    description = parsed.description,
                    content = parsed.content,
                    isBuiltin = false,
                    baseDir = canonical.parentFile?.absolutePath.orEmpty(),
                    discoveredIn = userSkillsRoot.absolutePath,
                    discoveryCategory = "DISCOVERY_CATEGORY_GLOBAL",
                    scope = SkillScopeDto(globalScope = GlobalScopeDto())
                )
            }

            discoverInstalledPlugins(home).forEach { plugin ->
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

            val builtinRoot = File(home, ".gemini/antigravity-cli/builtin/skills")
            findSkillFiles(builtinRoot).forEach { file ->
                val canonical = runCatching { file.canonicalFile }.getOrDefault(file)
                val parsed = parseSkillFile(canonical)
                all += SkillDefinitionDto(
                    path = canonical.absolutePath,
                    name = parsed.name,
                    displayName = parsed.name,
                    description = parsed.description,
                    content = parsed.content,
                    isBuiltin = true,
                    baseDir = canonical.parentFile?.absolutePath.orEmpty(),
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
        val home = runCatching { homeDir.canonicalFile }.getOrDefault(homeDir)
        val pluginsRoot = File(home, ".gemini/config/plugins").canonicalFile
        require(pluginsRoot.isDirectory) { "Plugins directory not found." }
        val dirs = pluginsRoot.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }.orEmpty()
        val match = dirs.firstOrNull { it.name == pluginId }
            ?: dirs.firstOrNull { parsePluginJson(it)?.str("name") == pluginId }
            ?: error("Plugin not found: $pluginId")
        val targetPath = match.toPath()
        if (Files.isSymbolicLink(targetPath)) {
            require(targetPath.parent?.toRealPath() == pluginsRoot.toPath()) {
                "Refusing to delete symlink outside plugins directory."
            }
            Files.delete(targetPath)
            return@runCatching
        }
        val target = match.canonicalFile
        require(target.parentFile == pluginsRoot) { "Refusing to delete path outside plugins directory." }
        deleteTreeNoFollow(target.toPath())
        check(!target.exists()) { "Failed to delete plugin directory: ${target.name}" }
    }

    /** Deletes a directory tree without following symbolic links inside it. */
    private fun deleteTreeNoFollow(root: Path) {
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.deleteIfExists(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                Files.deleteIfExists(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    private fun parsePluginJson(dir: File): JsonObject? {
        val manifest = File(dir, "plugin.json")
        if (!manifest.isFile) return null
        return runCatching { Json.parseToJsonElement(manifest.readText()) as? JsonObject }.getOrNull()
    }

    private fun JsonObject.str(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun parsePluginDir(dir: File): InstalledPluginDto? {
        val canonicalDir = runCatching { dir.canonicalFile }.getOrDefault(dir)
        val json = parsePluginJson(canonicalDir)
        val skillsRoot = File(canonicalDir, "skills")
        val skillFiles = findSkillFiles(skillsRoot)
        if (json == null && skillFiles.isEmpty()) return null
        val name = json?.str("name")?.takeIf { it.isNotBlank() } ?: canonicalDir.name
        val displayName = json?.str("displayName")?.takeIf { it.isNotBlank() } ?: name
        val description = json?.str("description").orEmpty()
        val version = json?.str("version").orEmpty()
        val rawLogo = json?.str("logo").orEmpty()
        val logo = when {
            rawLogo.isBlank() -> ""
            rawLogo.startsWith("http://") || rawLogo.startsWith("https://") -> rawLogo
            else -> runCatching {
                val candidate = if (rawLogo.startsWith("/")) File(rawLogo).canonicalFile else File(canonicalDir, rawLogo).canonicalFile
                if (candidate.isFile && candidate.toPath().startsWith(canonicalDir.toPath())) candidate.absolutePath else ""
            }.getOrDefault("")
        }
        val skills = skillFiles.map { file ->
            val canonical = runCatching { file.canonicalFile }.getOrDefault(file)
            val parsed = parseSkillFile(canonical)
            InstalledSkillDto(
                name = parsed.name,
                description = parsed.description,
                path = canonical.absolutePath,
                content = parsed.content,
                baseDir = canonical.parentFile?.absolutePath.orEmpty(),
                scope = SkillScopeDto(globalScope = GlobalScopeDto())
            )
        }
        return InstalledPluginDto(
            name = name,
            displayName = displayName,
            description = description,
            version = version,
            logo = logo,
            path = canonicalDir.absolutePath,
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
        var bodyStartIndex = 0
        val lines = content.lines()
        if (lines.firstOrNull()?.trim() == "---") {
            val end = lines.drop(1).indexOfFirst { it.trim() == "---" }
            if (end >= 0) {
                bodyStartIndex = end + 2
                val fm = lines.subList(1, end + 1)
                var i = 0
                while (i < fm.size) {
                    val line = fm[i]
                    val colon = line.indexOf(':')
                    if (colon > 0 && !line.startsWith(" ") && !line.startsWith("\t")) {
                        val key = line.substring(0, colon).trim().lowercase()
                        var value = line.substring(colon + 1).trim()
                        if (BLOCK_SCALAR_HEADER.matches(value)) {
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
            description = lines.drop(bodyStartIndex)
                .firstOrNull { it.isNotBlank() && !it.trim().startsWith("#") && it.trim() != "---" }
                ?.trim()
                .orEmpty()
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
