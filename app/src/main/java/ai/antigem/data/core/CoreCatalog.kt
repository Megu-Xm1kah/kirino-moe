package ai.antigem.data.core

import android.content.Context
import ai.antigem.data.local.LocalEnvironmentManager
import java.io.File

/** Which machine a Core path lives on. */
enum class CoreScope { PHONE, LAB }

/** What a Core entry is: authored, generated from a source, a copy, or the live file itself. */
enum class CoreRole { SOURCE, GENERATED, COPY, LIVE }

/** Extra markers a tile can show. KEYS is static; MISSING and SYNCED come from CoreStatus / DriftCheck. */
enum class CoreBadge { KEYS, MISSING, SYNCED }

/** The groups of the Files tab, in display order. "Added by you" is the pin store, not the catalog. */
enum class CoreGroup { RULES, HARNESS_CONFIGS, SKILLS_COMMANDS, MEMORY, SYNC_TOOLING, GENERATED }

enum class CoreEntryKind { FILE, FOLDER }

/**
 * One built-in Core file or folder, on both machines when [labPath] is set. Paths are absolute and already resolved
 * from the real home directory, so nothing here contains a hard-coded phone home or app id.
 */
data class CoreCatalogEntry(
    val id: String,
    val label: String,
    val group: CoreGroup,
    val kind: CoreEntryKind,
    val phonePath: String?,
    val labPath: String?,
    val role: CoreRole,
    /** The lab machine's role when it differs (DSH is a phone copy but the box's live config). */
    val labRole: CoreRole = role,
    val badges: Set<CoreBadge> = emptySet(),
    /** Optional entries hide when absent; required ones stay with a muted Missing state. */
    val optional: Boolean = false
) {
    fun pathFor(scope: CoreScope): String? = if (scope == CoreScope.LAB) labPath else phonePath
    fun roleFor(scope: CoreScope): CoreRole = if (scope == CoreScope.LAB) labRole else role
    val hasKeys: Boolean get() = CoreBadge.KEYS in badges
    val paired: Boolean get() = phonePath != null && labPath != null
}

/**
 * The built-in Core catalog from `docs/right-sidebar.md`, plus the Never listed set.
 *
 * Phone paths are always expanded from the home directory passed in ([home]); the lab home is fixed at
 * [LAB_HOME]. Nothing reads file contents: entries are names, roles and paths only.
 */
object CoreCatalog {
    /** kirino-lab's home. Phone paths always come from the real home, never from a constant. */
    const val LAB_HOME = "/data/home"

    fun home(context: Context): File = LocalEnvironmentManager.getHomeDir(context)

    /** Expands a leading `~` (or `~/`) against [home]; other paths are returned unchanged. */
    fun expand(path: String, home: File): String = when {
        path == "~" -> home.absolutePath
        path.startsWith("~/") -> File(home, path.removePrefix("~/")).absolutePath
        else -> path
    }

    /** Every built-in entry, with phone and lab paths resolved and Never listed paths filtered out. */
    fun entries(home: File): List<CoreCatalogEntry> =
        SPECS.map { it.resolve(home) }
            .filter { entry ->
                (entry.phonePath == null || !isNeverListed(entry.phonePath, CoreScope.PHONE)) &&
                    (entry.labPath == null || !isNeverListed(entry.labPath, CoreScope.LAB))
            }

    fun entry(id: String, home: File): CoreCatalogEntry? = entries(home).firstOrNull { it.id == id }

    // ---------------------------------------------------------------- Never listed

    /**
     * Credential stores and app internals that never appear in the catalog, search or pin suggestions. A user can
     * still pick one by hand in the picker (then it shows a Keys badge), so this is not a pin guard.
     *
     * Matching is by path suffix below any home, because the home is resolved at runtime and must not be hard-coded.
     */
    fun isNeverListed(path: String, scope: CoreScope): Boolean {
        if (path.isBlank()) return false
        val p = path.replace('\\', '/').trimEnd('/')
        if (isAppInternal(p)) return true
        val relative = when (scope) {
            CoreScope.PHONE -> NEVER_LISTED_PHONE
            CoreScope.LAB -> NEVER_LISTED_LAB
        }
        if (relative.any { under(p, it) }) return true
        // opencode.db, opencode.db-wal, opencode.db-shm: one runtime database family.
        return scope == CoreScope.PHONE && (
            p.startsWith(".local/share/opencode/opencode.db") ||
                p.contains("/.local/share/opencode/opencode.db")
            )
    }

    /** True when [path] is [relative] itself, is written `~/relative`, or sits below it. */
    private fun under(path: String, relative: String): Boolean {
        val r = relative.trimEnd('/')
        return path == r || path == "~/$r" || path.endsWith("/$r") || path.contains("/$r/")
    }

    /** The app's own private stores, matched without the package id. */
    private fun isAppInternal(path: String): Boolean =
        (path.endsWith(".xml") && (path.contains("/shared_prefs/") || path.startsWith("shared_prefs/"))) ||
            path.endsWith("auth_prefs.preferences_pb")

    private val NEVER_LISTED_PHONE = listOf(
        ".codex/auth.json",
        ".antigem_bridge/csrf_token.txt",
        ".dsh/.credentials.yaml",
        ".local/share/keyrings",
        ".gemini/jetski-standalone-oauth-token",
        ".gemini/antigem-accounts",
        ".config/antigravity/credential-user-scope",
        ".config/gh/hosts.yml",
        ".config/antigem/device-access",
        ".config/langsearch/config.json",
        ".config/opencode/service.json"
    )

    private val NEVER_LISTED_LAB = listOf(
        ".config/dsh-bridge/token",
        ".config/dsh-bridge/private_url",
        ".codex/auth.json"
    )

    // ---------------------------------------------------------------- specs

    private val KEYS = setOf(CoreBadge.KEYS)

    /**
     * Paths are `~`-relative: the phone side resolves them against [home], the lab side against [LAB_HOME]. A null
     * [lab] means the entry exists on the phone only.
     */
    private data class Spec(
        val id: String,
        val label: String,
        val group: CoreGroup,
        val kind: CoreEntryKind,
        val phone: String,
        val lab: String? = phone,
        val role: CoreRole = CoreRole.SOURCE,
        val labRole: CoreRole = role,
        val badges: Set<CoreBadge> = emptySet(),
        val optional: Boolean = false
    ) {
        fun resolve(home: File): CoreCatalogEntry = CoreCatalogEntry(
            id = id,
            label = label,
            group = group,
            kind = kind,
            phonePath = CoreCatalog.expand(phone, home),
            labPath = lab?.let { CoreCatalog.expand(it, File(CoreCatalog.LAB_HOME)) },
            role = role,
            labRole = labRole,
            badges = badges,
            optional = optional
        )
    }

    private val SPECS = listOf(
        // Rules
        Spec("rules.agents", "Core agent rules", CoreGroup.RULES, CoreEntryKind.FILE, "~/.agents/AGENTS.core.md"),
        Spec("rules.harness", "Harness rule deltas", CoreGroup.RULES, CoreEntryKind.FOLDER, "~/.agents/harness/"),
        Spec("rules.configMap", "Config map", CoreGroup.RULES, CoreEntryKind.FILE, "~/helpers/CONFIG-MAP.md"),

        // Harness configs
        Spec("rules.agy", "Antigravity instructions", CoreGroup.RULES, CoreEntryKind.FILE, "~/.agents/harness/agy.md", lab = null),
        Spec("rules.codex", "Codex instructions", CoreGroup.RULES, CoreEntryKind.FILE, "~/.agents/harness/codex.md", lab = null),
        Spec("rules.opencode", "OpenCode instructions", CoreGroup.RULES, CoreEntryKind.FILE, "~/.agents/harness/opencode.md", lab = null),
        Spec("rules.dsh", "DSH instructions", CoreGroup.RULES, CoreEntryKind.FILE, "~/.agents/harness/dsh.md", lab = null),
        Spec("config.agy", "Antigravity settings", CoreGroup.HARNESS_CONFIGS, CoreEntryKind.FILE, "~/.gemini/config/config.json", lab = null, badges = KEYS),
        Spec("config.opencode", "OpenCode config", CoreGroup.HARNESS_CONFIGS, CoreEntryKind.FILE, "~/.config/opencode/opencode.jsonc", badges = KEYS),
        Spec("config.opencodeBridge", "OpenCode bridge config", CoreGroup.HARNESS_CONFIGS, CoreEntryKind.FILE, "~/.antigem_bridge/opencode/opencode.json", lab = null, role = CoreRole.GENERATED, badges = KEYS),
        Spec("config.dsh", "DSH config", CoreGroup.HARNESS_CONFIGS, CoreEntryKind.FILE, "~/.local/share/dsh/config.json", role = CoreRole.COPY, labRole = CoreRole.LIVE, badges = KEYS),
        Spec("config.codex", "Codex config", CoreGroup.HARNESS_CONFIGS, CoreEntryKind.FILE, "~/.codex/config.toml", badges = KEYS),
        Spec("config.agyMcp", "AGY MCP config", CoreGroup.HARNESS_CONFIGS, CoreEntryKind.FILE, "~/.gemini/config/mcp_config.json", lab = "~/.gemini/antigravity/mcp_config.json", badges = KEYS),
        Spec("config.claude", "Claude settings", CoreGroup.HARNESS_CONFIGS, CoreEntryKind.FILE, "~/.claude/settings.json", lab = null, optional = true),

        // Skills and commands
        Spec("skills.hub", "Skills hub", CoreGroup.SKILLS_COMMANDS, CoreEntryKind.FOLDER, "~/.agents/skills/"),
        Spec("commands.antigem", "Custom slash commands", CoreGroup.SKILLS_COMMANDS, CoreEntryKind.FOLDER, "~/.antigem/commands/"),
        Spec("commands.opencode", "OpenCode slash commands", CoreGroup.SKILLS_COMMANDS, CoreEntryKind.FOLDER, "~/.config/opencode/commands/"),
        Spec("skills.deps", "Dependency rules", CoreGroup.SKILLS_COMMANDS, CoreEntryKind.FILE, "~/.config/opencode/DEPS.md", lab = null),

        // Memory
        Spec("memory.index", "Memory index", CoreGroup.MEMORY, CoreEntryKind.FILE, "~/.antigem/memory/INDEX.md"),
        Spec("memory.global", "Global memories", CoreGroup.MEMORY, CoreEntryKind.FOLDER, "~/.antigem/memory/global/"),
        Spec("memory.projects", "Project memories", CoreGroup.MEMORY, CoreEntryKind.FOLDER, "~/.antigem/memory/projects/"),

        // Sync and tooling
        Spec("sync.hub", "Sync hub", CoreGroup.SYNC_TOOLING, CoreEntryKind.FOLDER, "~/projects/agent-dotfiles/", lab = null),
        Spec("sync.helpers", "Helpers", CoreGroup.SYNC_TOOLING, CoreEntryKind.FOLDER, "~/helpers/"),

        // Generated copies (folded in the UI)
        Spec("generated.rulesOpencode", "OpenCode rules", CoreGroup.GENERATED, CoreEntryKind.FILE, "~/.config/opencode/AGENTS.md", role = CoreRole.GENERATED),
        Spec("generated.rulesCodex", "Codex rules", CoreGroup.GENERATED, CoreEntryKind.FILE, "~/.codex/AGENTS.md", role = CoreRole.GENERATED),
        Spec("generated.rulesDsh", "DSH rules", CoreGroup.GENERATED, CoreEntryKind.FILE, "~/.dsh/AGENTS.md", role = CoreRole.GENERATED),
        Spec("generated.rulesAgy", "AGY rules", CoreGroup.GENERATED, CoreEntryKind.FILE, "~/.gemini/AGENTS.md", role = CoreRole.GENERATED),
        Spec("generated.skillsOpencode", "OpenCode skill copies", CoreGroup.GENERATED, CoreEntryKind.FOLDER, "~/.config/opencode/skills/", role = CoreRole.GENERATED),
        Spec("generated.skillsDsh", "DSH skill copies", CoreGroup.GENERATED, CoreEntryKind.FOLDER, "~/.dsh/skills/", role = CoreRole.GENERATED),
        Spec("generated.skillsCodex", "Codex skill copies", CoreGroup.GENERATED, CoreEntryKind.FOLDER, "~/.codex/skills/", role = CoreRole.GENERATED),
        Spec("generated.skillsAgy", "AGY skill copies", CoreGroup.GENERATED, CoreEntryKind.FOLDER, "~/.gemini/skills/", role = CoreRole.GENERATED),
        Spec("generated.agyMcpTwin", "AGY MCP twin", CoreGroup.GENERATED, CoreEntryKind.FILE, "~/.gemini/antigravity/mcp_config.json", lab = null, role = CoreRole.GENERATED, badges = KEYS)
    )
}
