package ai.antigem.data.agent

import ai.antigem.domain.model.AgentKind

/**
 * The chat modes Kirino exposes per harness: the mode pills only. Approval and autonomy policies
 * (Allow all, Turbo, auto, dontAsk, bypassPermissions…) are never modes here, so an agent can
 * switch how a chat works but never how much it is allowed to do.
 */
object ChatModes {
    data class Option(val id: String, val name: String, val description: String = "")

    private val CODEX = listOf(Option("default", "Default"), Option("plan", "Plan"))
    private val CLAUDE = listOf(
        Option("default", "Manual"),
        Option("plan", "Plan")
    )
    private val DSH = listOf(Option("default", "Default"), Option("plan", "Plan"))

    /** OpenCode's agents that always exist; its own agents are read from the backend. */
    val OPEN_CODE_FALLBACK = listOf(Option("build", "Build"), Option("plan", "Plan"))

    fun optionsFor(kind: AgentKind): List<Option> = when (kind) {
        AgentKind.OPENCODE -> OPEN_CODE_FALLBACK
        AgentKind.CODEX -> CODEX
        AgentKind.CLAUDE -> CLAUDE
        AgentKind.DSH -> DSH
        // (fx's ACP session options come from the backend itself, not from this static list)
        AgentKind.AGY, AgentKind.FX, AgentKind.LOCAL -> emptyList()
    }

    /**
     * The canonical id of [raw] for [kind] (its id or name, any case), or null when that mode does not exist.
     * OpenCode keeps the id as given: its own agents are named by the backend, not here.
     */
    fun resolve(kind: AgentKind, raw: String): String? {
        val clean = raw.trim()
        if (clean.isBlank()) return null
        optionsFor(kind).firstOrNull { it.id.equals(clean, true) || it.name.equals(clean, true) }?.let { return it.id }
        return clean.takeIf { kind == AgentKind.OPENCODE }
    }
}
