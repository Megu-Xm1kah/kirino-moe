package ai.antigem.data.automation

import android.content.Context
import ai.antigem.data.attention.AttentionHub
import ai.antigem.data.teams.TeamCore
import ai.antigem.data.teams.timers.Routines
import org.json.JSONArray
import org.json.JSONObject

/**
 * automation_mcp: the app's automation surface, without the page. `schedule_*` keep a persisted list of prompts and
 * commands that run later (see [AutomationScheduler]); `routine_trigger` runs a Teams routine now; `attention_post`
 * puts a banner or a notification in front of the user.
 *
 * Served by AndroidLocalBridgeServer at /automation and included in the aggregated Kirino Ultra Max endpoint.
 * Jobs run only while Kirino runs, like Teams routines: a time missed while it was closed is skipped, never replayed.
 */
object AutomationMcp {

    const val INSTRUCTIONS = "Automates the Kirino app: schedule_create schedules a prompt (into a chat, or a new " +
        "background chat) or a shell command with at (once), every (an interval) or cron (5 fields); schedule_list " +
        "shows the pending jobs and schedule_cancel removes one. routine_trigger runs a Teams routine now. " +
        "attention_post shows the user a banner (and with notify a notification). Jobs run while Kirino runs; " +
        "a job that came due while it was closed runs once when it next starts. Only the user's own device: " +
        "nothing here reaches another phone."

    private fun prop(type: String, description: String, enum: List<String>? = null) = JSONObject().apply {
        put("type", type)
        put("description", description)
        enum?.let { put("enum", JSONArray(it)) }
    }

    private fun tool(name: String, description: String, required: List<String> = emptyList(), vararg props: Pair<String, JSONObject>) =
        JSONObject().apply {
            put("name", name)
            put("description", description)
            put("inputSchema", JSONObject().apply {
                put("type", "object")
                put("properties", JSONObject().apply { props.forEach { (k, v) -> put(k, v) } })
                if (required.isNotEmpty()) put("required", JSONArray(required))
            })
        }

    fun tools(): JSONArray = ai.antigem.data.remote.KirinoMcpAccess.annotate(JSONArray().apply {
        put(tool("schedule_create",
            "Schedule a prompt or a shell command to run later, on an interval, or on a cron. Jobs run while Kirino " +
                "runs (like Teams routines); a job that came due while it was closed runs once when it next starts. " +
                "A prompt goes into the chat named by chat_id, or starts a new background chat on agent. Returns the " +
                "job with its id and next time.",
            listOf("action"),
            "action" to prop("string", "What runs: prompt (send text to a chat) or command (run a shell command)", listOf("prompt", "command")),
            "prompt" to prop("string", "The text to send (action=prompt)"),
            "command" to prop("string", "The shell command to run in Kirino's Linux environment (action=command)"),
            "chat_id" to prop("string", "The chat a prompt goes into (default: start a new background chat)"),
            "agent" to prop("string", "For a new chat: agy, claude, opencode, codex, dsh (default opencode)"),
            "at" to prop("string", "Run once: an ISO time (2026-12-12T09:30), or \"in 10 minutes\""),
            "every" to prop("string", "Repeat: an interval such as \"30 minutes\", \"2 hours\", \"1 day\" (at least a minute)"),
            "cron" to prop("string", "Repeat: a 5-field cron, minute hour day month weekday, e.g. \"0 9 * * 1-5\""),
            "timezone" to prop("string", "IANA zone for a wall-clock at or a cron (default: the phone's)"),
            "name" to prop("string", "A short label for the list (default: the first line)")
        ))
        put(tool("schedule_list", "The pending scheduled jobs, soonest first, with the current time and each job's next run."))
        put(tool("schedule_cancel", "Cancel a scheduled job by id (schedule_list gives the ids).", listOf("id"),
            "id" to prop("string", "The job id, job_…")))
        put(tool("routine_trigger",
            "Run a Teams routine now, like its Run now button: even when paused, with the usual checks (member able to work, " +
                "not already running). Needs Teams to be on. Takes the routine id, or its title.",
            listOf("id"),
            "id" to prop("string", "The routine id (r_…), or its title")))
        put(tool("attention_post",
            "Show the user a banner inside the app, and with notify a notification too. Use it for something they should " +
                "see now; it is not a chat message.",
            listOf("title", "text"),
            "title" to prop("string", "The banner's title, short"),
            "text" to prop("string", "The message"),
            "notify" to prop("boolean", "Also post an Android notification (default false: the in-app banner only)"),
            "chat_id" to prop("string", "Tie it to a chat: tapping the banner opens that chat (optional)")))
    })

    fun call(context: Context, name: String, args: JSONObject): JSONObject = runCatching {
        when (name) {
            "schedule_create" -> json(AutomationScheduler.create(context, args))
            "schedule_list" -> json(AutomationScheduler.list(context))
            "schedule_cancel" -> json(AutomationScheduler.cancel(context, args.optString("id").trim()))
            "routine_trigger" -> routine(args)
            "attention_post" -> attention(args)
            else -> error("Unknown tool $name")
        }
    }.getOrElse { error("$name failed: ${it.message ?: it.javaClass.simpleName}") }

    private fun routine(args: JSONObject): JSONObject {
        val id = args.optString("id").trim()
        if (id.isBlank()) return error("Pass id: the routine id or its title.")
        check(TeamCore.attached) { "Teams is not on in this app right now." }
        val routine = Routines.get(id) ?: Routines.list().firstOrNull { it.title.equals(id, ignoreCase = true) }
            ?: return error("No routine with id or title \"$id\".")
        Routines.runNow(routine.id).getOrThrow() // getOrThrow throws the Result's failure; a Result is not a Throwable itself
        return json(JSONObject().put("id", routine.id).put("title", routine.title).put("triggered", true)
            .put("member", TeamCore.member(routine.memberId)?.name.orEmpty()))
    }

    private fun attention(args: JSONObject): JSONObject {
        val title = args.optString("title").trim()
        val text = args.optString("text").trim()
        if (title.isBlank()) return error("Pass title.")
        if (text.isBlank()) return error("Pass text.")
        val notify = args.optBoolean("notify")
        val chatId = args.optString("chat_id").trim()
        val posted = AttentionHub.post(title, text, notify, chatId.takeIf { it.isNotBlank() })
        return json(JSONObject().put("posted", posted).put("notify", notify)
            .put("note", if (posted) "" else "The app's attention display is not running, so nothing was shown."))
    }

    private fun json(o: JSONObject) = text(o.toString(2))
    private fun text(message: String) = JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))
    private fun error(message: String) = text(message).put("isError", true)
}
