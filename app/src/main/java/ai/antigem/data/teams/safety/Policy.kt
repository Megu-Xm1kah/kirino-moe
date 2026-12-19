package ai.antigem.data.teams.safety

import ai.antigem.data.nativecore.NativeScrub
import ai.antigem.data.teams.Access

/**
 * What a member may do without asking (docs/teams/09-safety.md § The approval broker). Pure code, unit-tested
 * (TeamsPhase4Test). The broker asks this for every approval a member's agent raises.
 */
object Policy {

    enum class Decision { ALLOW, ASK, DENY }

    /** Actions that reach outside: they ask at every level unless the user chose "Always" for that member and key. */
    private val outward = listOf(
        Regex("\\bgit\\s+push\\b"), Regex("\\bgh\\s+(pr|issue|release|repo)\\s+(create|merge|delete|edit|close)"),
        Regex("\\b(npm|pnpm|yarn)\\s+publish\\b"), Regex("\\bcargo\\s+publish\\b"), Regex("\\btwine\\s+upload\\b"),
        Regex("\\bdocker\\s+push\\b"), Regex("\\bcurl\\b.*(-X\\s*(POST|PUT|DELETE|PATCH)|--data|\\s-d\\s|--upload-file)", RegexOption.IGNORE_CASE),
        Regex("\\b(ssh|scp|rsync|sftp)\\s"), Regex("\\bkubectl\\s+(apply|delete|create)\\b"), Regex("\\bterraform\\s+(apply|destroy)\\b"),
        Regex("\\b(sendmail|mail|mutt)\\s"), Regex("\\bfirebase\\s+deploy\\b"), Regex("\\bvercel\\b.*--prod"), Regex("\\bfly\\s+deploy\\b")
    )
    /** MCP tool names that send, post, pay or deploy. */
    private val outwardTool = Regex("(send|post|publish|deploy|pay|purchase|tweet|email|message_user|create_(issue|pr|pull))", RegexOption.IGNORE_CASE)

    /** Risky on this machine: they ask at Edit and Auto, run at Full. */
    private val risky = listOf(
        Regex("\\brm\\s+(-\\w*[rf]|--recursive|--force)"), Regex("\\bsudo\\b"), Regex("\\bsu\\s"), Regex("--force\\b"), Regex("\\s-f\\s.*\\bpush\\b"),
        Regex("\\bchmod\\s+-R\\b"), Regex("\\bchown\\s+-R\\b"), Regex("\\b(kill|pkill|killall)\\b"), Regex("\\bdd\\s+if="), Regex("\\bmkfs\\b"),
        Regex("\\breset\\s+--hard\\b"), Regex("\\bgit\\s+clean\\s+-\\w*f"), Regex("\\bcurl\\b.*\\|\\s*(ba)?sh"), Regex("\\bwget\\b.*\\|\\s*(ba)?sh"),
        Regex("\\b(pip|pip3)\\s+install\\b"), Regex("\\bnpm\\s+(i|install)\\s+-g\\b"), Regex("\\b(apt|apt-get|pkg|dnf|pacman)\\s+(install|remove)\\b"),
        Regex(">\\s*/(etc|usr|system|data/(?!local/tmp))")
    )
    private val readTools = setOf("read", "grep", "glob", "search", "web", "ls", "list", "view", "find", "fetch")
    /** The member tools of the team MCP server (TeamTools), whatever prefix the harness gives them. */
    private val teamToolNames = setOf("team_info", "team_message", "team_task", "team_later", "team_note")

    /**
     * The bare member tool name when [name] is a team tool id: `team_info`, `mcp__team__team_info` (Claude), `team_team_info`
     * (Codex), `antigem_team_team_info` (OpenCode, AGY, DSH), `mcp_antigem_team_team_info` (DSH). Null for anything else.
     */
    private fun teamToolName(name: String): String? {
        val n = name.trim().lowercase()
        for (tool in teamToolNames) {
            if (n == tool) return tool
            for (prefix in listOf("mcp__team__", "mcp_team_", "mcp_antigem_team_", "antigem_team_", "team_")) {
                if (n == prefix + tool) return tool
            }
        }
        return null
    }

    /** A team tool call reported as a summary string ("team_message to=…"): the name plus arguments. */
    private fun teamToolCallText(text: String): Boolean {
        val x = text.trim().lowercase()
        val head = x.substringBefore(' ').substringBefore('(').substringBefore(':')
        return teamToolName(head) != null
    }

    /** True only when the tool itself is one of the team tools, never because command text mentions a team name. */
    private fun isTeamToolCall(tool: String, text: String): Boolean {
        if (teamToolName(tool) != null) return true
        val t = tool.trim().lowercase()
        // AGY and generic MCP approvals report the tool kind as "mcp"/"call_mcp_tool" and the tool name in the text.
        if (t.isEmpty() || t == "mcp" || t == "call_mcp_tool") return teamToolCallText(text)
        return false
    }

    // `scrub.rs` mirrors these rule lists one by one (including the redirect exception); the Kotlin path below
    // stays the fallback when the library is missing (32-bit phones, host tests) or a native call fails.
    // Non-ASCII text always takes Kotlin: Unicode whitespace and word boundaries must match Android's Pattern.
    fun isOutward(tool: String, text: String): Boolean {
        if (tool.any { it.code > 0x7F } || text.any { it.code > 0x7F }) return kotlinIsOutward(tool, text)
        return NativeScrub.isOutward(tool, text) ?: kotlinIsOutward(tool, text)
    }

    fun isRisky(text: String): Boolean {
        if (text.any { it.code > 0x7F }) return risky.any { it.containsMatchIn(text) }
        return NativeScrub.isRisky(text) ?: risky.any { it.containsMatchIn(text) }
    }

    private fun kotlinIsOutward(tool: String, text: String): Boolean =
        outward.any { it.containsMatchIn(text) } || (tool.startsWith("mcp") && outwardTool.containsMatchIn(text))

    /**
     * The decision for one request: [kind] approval / question / plan, [tool] the agent's tool kind (bash, edit, read, mcp…),
     * [text] the command, path or tool name. [alwaysKeys]: the member's "Always allow" keys.
     */
    fun decide(access: String, kind: String, tool: String, text: String, alwaysKeys: Set<String> = emptySet()): Decision {
        // questions and plans are for a person: the requester or the user
        if (kind != "approval") return Decision.ASK
        val t = tool.lowercase()
        // Only the real team tool calls never ask: command text mentioning a team name must not grant access.
        if (isTeamToolCall(tool, text)) return Decision.ALLOW
        if (keyOf(tool, text) in alwaysKeys) return Decision.ALLOW
        val isRead = readTools.any { t.contains(it) }
        if (isOutward(t, text)) return Decision.ASK
        return when (access) {
            Access.TALK -> Decision.DENY
            Access.READ -> if (isRead) Decision.ALLOW else Decision.DENY
            Access.EDIT, Access.AUTO -> if (isRisky(text)) Decision.ASK else Decision.ALLOW
            Access.FULL -> Decision.ALLOW
            else -> Decision.ASK
        }
    }

    /**
     * "Always allow" key: the command's first two words for shell commands ("git push"), else the tool name. A leading
     * "cd <dir> &&" is skipped (changing folder is not the action). A chained, piped, redirected, substituted or
     * multi-line command is remembered exactly: a key of its first words would let "git status; <anything>" or
     * "cd x && <anything>" run unasked later.
     */
    fun keyOf(tool: String, text: String): String {
        val t = tool.lowercase()
        if (!(t.contains("bash") || t.contains("shell") || t.contains("run") || t.contains("command") || t.contains("exec"))) return "Tool(${tool.trim()})"
        val cmd = text.trim().replace(leadingCd, "")
        if (compound.containsMatchIn(cmd)) return "Bash($cmd)"
        return "Bash(" + cmd.split(Regex("\\s+")).take(2).joinToString(" ") + ")"
    }

    private val leadingCd = Regex("^(\\s*cd\\s+[^\\s;&|<>`]+\\s*&&)+\\s*")
    private val compound = Regex("[;&|<>`\\n]|\\$\\(")

    /** Outward commands a member's Claude must ask for even in auto modes (permissions.ask via the bridge's crew setup). */
    val CLAUDE_ASK_RULES = listOf(
        "Bash(git push:*)", "Bash(gh pr create:*)", "Bash(gh pr merge:*)", "Bash(gh issue create:*)", "Bash(gh release create:*)",
        "Bash(npm publish:*)", "Bash(pnpm publish:*)", "Bash(yarn publish:*)", "Bash(cargo publish:*)", "Bash(docker push:*)",
        "Bash(ssh:*)", "Bash(scp:*)", "Bash(rsync:*)", "Bash(kubectl apply:*)", "Bash(terraform apply:*)"
    )

    /** OpenCode: shell commands that ask (last matching rule wins, so these come after the allow rules). */
    val OPENCODE_ASK_PREFIXES = listOf("git push", "gh pr create", "gh pr merge", "gh issue create", "npm publish", "pnpm publish",
        "cargo publish", "docker push", "ssh", "scp", "rsync", "kubectl apply", "terraform apply")
}
