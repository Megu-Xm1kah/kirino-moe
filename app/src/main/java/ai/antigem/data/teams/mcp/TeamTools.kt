package ai.antigem.data.teams.mcp

import ai.antigem.data.teams.TeamCore
import ai.antigem.data.teams.run.Persona
import org.json.JSONArray
import org.json.JSONObject

/**
 * The member tools (Phase 0: team_info, team_note; the rest come with their phases, docs/teams/11-phases.md). The tool
 * list is the same for every member, byte for byte; refusals come at call time.
 */
object TeamTools {

    fun tools(): JSONArray = JSONArray().apply {
        put(tool("team_info",
            "Who is who in your company: your colleagues (role, what they do, what they are doing now, your notes about them), " +
                "your teams, and you. Optional `about` = a colleague's or team's name for details of just that one.",
            JSONObject().put("about", JSONObject().put("type", "string").put("description", "A colleague's or team's name (optional)"))))
        put(tool("team_message",
            "Write to a colleague, a team or a chat. to=a colleague's name: a private side chat (the user can read it); their " +
                "answer comes back to you as your next turn where you asked, so end your turn after sending if you need it. " +
                "to=a team's name: posted in that team's chat for its lead. to=the name of a chat you are in: posted there.",
            JSONObject()
                .put("to", JSONObject().put("type", "string").put("description", "A colleague's name, a team's name, or a chat you are in"))
                .put("text", JSONObject().put("type", "string").put("description", "Your message: short and complete")),
            listOf("to", "text")))
        put(tool("team_task",
            "Tasks: the one way to hand out work. action=create (to: a colleague or a team's name, title, brief: self-contained, " +
                "done_when, needs: task numbers that must be done first, reviewer: a colleague who checks it) — their report comes " +
                "back to you where you asked, so end your turn after handing out. On your own task: action=finish (summary), " +
                "action=ask (question for your requester), action=block (reason), action=update (note). action=answer (task, answer) " +
                "answers a colleague's question about a task you gave. action=reassign / cancel (task, to) for tasks you gave. " +
                "action=list: your tasks.",
            JSONObject()
                .put("action", JSONObject().put("type", "string").put("enum", JSONArray(listOf("create", "finish", "ask", "block", "update", "answer", "reassign", "cancel", "list"))))
                .put("to", JSONObject().put("type", "string").put("description", "create / reassign: a colleague's or team's name"))
                .put("title", JSONObject().put("type", "string"))
                .put("brief", JSONObject().put("type", "string").put("description", "What to do, complete on its own"))
                .put("done_when", JSONObject().put("type", "string"))
                .put("needs", JSONObject().put("type", "string").put("description", "Task numbers that must be done first, comma separated"))
                .put("reviewer", JSONObject().put("type", "string"))
                .put("task", JSONObject().put("type", "string").put("description", "A task number (answer, reassign, cancel)"))
                .put("summary", JSONObject().put("type", "string"))
                .put("question", JSONObject().put("type", "string"))
                .put("answer", JSONObject().put("type", "string"))
                .put("reason", JSONObject().put("type", "string"))
                .put("note", JSONObject().put("type", "string")),
            listOf("action")))
        put(tool("team_later",
            "Suggest a routine to the user: work you would do at set times (for example when the user asks for something every " +
                "morning). Nothing is scheduled unless the user accepts it in the app, so never promise it will run. when: \"every " +
                "weekday 9:00\", \"every day 18:30\", \"every monday 9:00\", \"every 3 hours\", \"tomorrow 9:00\", \"in 2 hours\". " +
                "instructions: what to do on each run, complete on its own (if nothing is new, the run answers NOTHING NEW).",
            JSONObject()
                .put("when", JSONObject().put("type", "string"))
                .put("title", JSONObject().put("type", "string").put("description", "A short name"))
                .put("instructions", JSONObject().put("type", "string"))
                .put("post_to", JSONObject().put("type", "string").put("description", "A chat you are in for the results (optional)"))
                .put("notify_me", JSONObject().put("type", "boolean").put("description", "The user gets a notification for each result")),
            listOf("when", "instructions")))
        put(tool("team_note",
            "Your memory and growth. action=add saves one short line: about=\"me\" (a fact for yourself), \"lesson\" (how you will " +
                "work from now on, e.g. after the user or a reviewer corrected you), a colleague's name (how they work, what you agreed), " +
                "\"you\" (something every member should know about the user), \"team\" (leads: suggest a rule for your team; the user " +
                "accepts it), or a topic word (a topic note). action=forget removes your line containing text (same about). " +
                "action=search finds earlier notes. Never save secrets (keys, passwords, tokens).",
            JSONObject()
                .put("action", JSONObject().put("type", "string").put("enum", JSONArray(listOf("add", "forget", "search"))).put("description", "add (default), forget or search"))
                .put("about", JSONObject().put("type", "string").put("description", "me | lesson | you | team | a colleague's name | a topic word"))
                .put("text", JSONObject().put("type", "string").put("description", "The note (add) or words to look for (search)")),
            listOf("text")))
    }

    private fun tool(name: String, description: String, props: JSONObject, required: List<String> = emptyList()) = JSONObject().apply {
        put("name", name)
        put("description", description)
        // the shared entries (Antigravity, DeepSeek Harness) identify the caller with `me`
        props.put("me", JSONObject().put("type", "string").put("description", "Your member token, only if your instructions gave you one"))
        put("inputSchema", JSONObject().put("type", "object").put("properties", props).apply {
            if (required.isNotEmpty()) put("required", JSONArray(required))
        })
    }

    fun call(sessionId: String, name: String, args: JSONObject): JSONObject {
        val me = TeamCore.memberOfSession(sessionId) ?: return refuse("Your member was deleted.")
        return when (name) {
            "team_info" -> text(info(me.id, args.optString("about").trim()))
            "team_note" -> ai.antigem.data.teams.growth.MemberNotes.call(me, sessionId, args).let { (ok, msg) -> if (ok) text(msg) else refuse(msg) }
            "team_task" -> TeamTaskTool.call(me, sessionId, args)
            "team_later" -> ai.antigem.data.teams.timers.Routines.suggest(me, sessionId, args.optString("when"), args.optString("title"),
                args.optString("instructions"), args.optString("post_to").takeIf { it.isNotBlank() }, args.optBoolean("notify_me"))
                .let { (ok, msg) -> if (ok) text(msg) else refuse(msg) }
            "team_message" -> {
                val to = args.optString("to").trim()
                val text = args.optString("text").trim()
                if (to.isEmpty() || text.isEmpty()) return refuse("Give to and text.")
                if (!TeamCore.allowMessage(me.id)) return refuse("Too many messages in a short time. Wait a minute, or finish your turn.")
                // what a member writes is redacted like its notes: a token or key must not land in a chat
                text(ai.antigem.data.teams.chats.ChatEngine.memberWrites(me, sessionId, to, redact(text).take(4_000)))
            }
            else -> refuse("Unknown tool $name.")
        }
    }

    private fun info(memberId: String, about: String): String {
        val members = TeamCore.members.value
        val teams = TeamCore.teams.value
        val me = members.first { it.id == memberId }
        val notes = Persona.peopleNotes(TeamCore.files.readMemberFile(memberId, "PEOPLE.md"))
        if (about.isNotEmpty()) {
            members.firstOrNull { it.name.equals(about, true) }?.let { c ->
                return buildString {
                    appendLine("${c.name}${if (c.role.isNotBlank()) " · ${c.role}" else ""}")
                    if (c.about.isNotBlank()) appendLine(c.about)
                    appendLine("Agent: ${ai.antigem.data.teams.health.MemberHealth.agentName(c.agentKind)}")
                    appendLine("Now: ${TeamCore.stateLine(c.id)}")
                    val ts = teams.filter { it.id in c.teams }.joinToString { it.name }
                    if (ts.isNotBlank()) appendLine("Teams: $ts")
                    notes[c.name.lowercase()]?.let { appendLine("Your notes: $it") }
                    ai.antigem.data.teams.growth.Growth.statsLine(memberId, c.id)?.let { appendLine("Facts (by the app): $it") }
                }.trim()
            }
            teams.firstOrNull { it.name.equals(about, true) }?.let { t ->
                return buildString {
                    appendLine(t.name)
                    if (t.purpose.isNotBlank()) appendLine(t.purpose)
                    appendLine("Lead: ${members.firstOrNull { it.id == t.lead }?.name ?: "none"}")
                    appendLine("Members: ${members.filter { it.id in t.members }.joinToString { it.name }}")
                }.trim()
            }
            return "Nobody and no team is called \"$about\". Colleagues: ${members.filter { it.id != memberId }.joinToString { it.name }.ifBlank { "none yet" }}."
        }
        return buildString {
            appendLine("You: ${me.name}${if (me.role.isNotBlank()) " · ${me.role}" else ""}")
            val myTeams = teams.filter { it.id in me.teams }
            appendLine("Your teams: ${myTeams.joinToString { it.name }.ifBlank { "none yet" }}")
            appendLine()
            val others = members.filter { it.id != memberId }
            if (others.isEmpty()) appendLine("Colleagues: none yet.")
            else {
                appendLine("Colleagues:")
                for (c in others) {
                    append("- ${c.name}")
                    if (c.role.isNotBlank()) append(" · ${c.role}")
                    append(" · ${TeamCore.stateLine(c.id)}")
                    appendLine()
                    notes[c.name.lowercase()]?.let { appendLine("  Your notes: $it") }
                    ai.antigem.data.teams.growth.Growth.statsLine(memberId, c.id)?.let { appendLine("  Facts (by the app): $it") }
                }
            }
            val chats = TeamCore.chats().filter { memberId in it.memberIds }
            if (chats.isNotEmpty()) {
                appendLine()
                appendLine("Your chats: " + chats.joinToString { it.title })
            }
            appendLine()
            val mine = TeamCore.db.tasks().filter { it.owner == memberId && !it.settled }
            if (mine.isEmpty()) appendLine("Your open tasks: none.")
            else {
                appendLine("Your open tasks:")
                mine.forEach { appendLine("- #${it.num} ${it.title} · ${ai.antigem.data.teams.tasks.TaskEngine.statusWord(it.status)}") }
            }
        }.trim()
    }

    private val secretRe = listOf(
        Regex("(?i)(sk|pk|rk)-[a-z0-9_-]{16,}"), Regex("gh[pousr]_[A-Za-z0-9]{20,}"), Regex("AKIA[0-9A-Z]{16}"),
        Regex("(?i)(password|passwd|pwd|secret|token|api[_-]?key)\\s*[:=]\\s*\\S+"), Regex("\\b\\d{4}[ -]?\\d{4}[ -]?\\d{4}[ -]?\\d{4}\\b"),
        Regex("eyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}")
    )

    /** Keys, passwords, tokens and card numbers never reach a note (docs/teams/09-safety.md § Secrets). */
    fun redact(s: String): String = secretRe.fold(s) { acc, re -> re.replace(acc, "[secret removed]") }

    fun text(s: String): JSONObject = JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", s)))
    fun refuse(s: String): JSONObject = text(s).put("isError", true)
}
