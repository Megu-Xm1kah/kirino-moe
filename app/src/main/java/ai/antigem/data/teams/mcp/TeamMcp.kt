package ai.antigem.data.teams.mcp

import ai.antigem.BuildConfig
import ai.antigem.data.teams.TeamCore
import ai.antigem.data.teams.TeamSecret
import org.json.JSONArray
import org.json.JSONObject

/**
 * `team_mcp`: the tools a team member has (docs/teams/10-storage-and-tools.md § team_mcp). Served by the app's local
 * server at `/team/s/<token>` (a member's own server: Claude, Codex) and `/team` (one shared entry: OpenCode names the
 * calling session in `_meta`, Antigravity and DeepSeek Harness pass `me`). A call only counts while that member's turn
 * runs. Debug builds also serve `/team/admin` (tools for testing Teams over adb before its screens exist).
 */
object TeamMcp {

    const val INSTRUCTIONS = "Your tools as a member of the user's AI company in Kirino: who your colleagues are, your tasks, and " +
        "your memory. Only for team members; other chats are refused."

    private const val PROTOCOL = "2025-06-18"

    /** One HTTP request to `/team…` → (status, JSON body; "" = no body). */
    suspend fun handleHttp(path: String, method: String, body: String): Pair<Int, String> {
        if (method != "POST") return 405 to error(null, -32600, "Use POST for MCP requests").toString()
        val admin = path == "/team/admin"
        if (admin && !BuildConfig.DEBUG) return 404 to "{\"error\": \"Not Found\"}"
        val pathToken = path.removePrefix("/team/s/").takeIf { path.startsWith("/team/s/") }
        val trimmed = body.trim()
        if (trimmed.startsWith("[")) {
            val batch = runCatching { JSONArray(trimmed) }.getOrNull() ?: return 200 to error(null, -32700, "Parse error").toString()
            val out = JSONArray()
            for (i in 0 until batch.length()) {
                val r = batch.optJSONObject(i) ?: continue
                if (r.has("id")) out.put(one(r, pathToken, admin))
            }
            return if (out.length() == 0) 202 to "" else 200 to out.toString()
        }
        val req = runCatching { JSONObject(trimmed) }.getOrNull() ?: return 200 to error(null, -32700, "Parse error").toString()
        if (!req.has("id")) return 202 to ""
        return 200 to one(req, pathToken, admin).toString()
    }

    private suspend fun one(req: JSONObject, pathToken: String?, admin: Boolean): JSONObject {
        val id = req.opt("id")
        return try {
            when (req.optString("method")) {
                "initialize" -> ok(id, JSONObject().apply {
                    put("protocolVersion", req.optJSONObject("params")?.optString("protocolVersion")?.takeIf { it.isNotBlank() } ?: PROTOCOL)
                    put("capabilities", JSONObject().put("tools", JSONObject()))
                    put("serverInfo", JSONObject().put("name", if (admin) "team_admin" else "team_mcp").put("version", "1"))
                    put("instructions", if (admin) TeamAdminTools.INSTRUCTIONS else INSTRUCTIONS)
                })
                "ping" -> ok(id, JSONObject())
                "tools/list" -> ok(id, JSONObject().put("tools", if (admin) TeamAdminTools.tools() else TeamTools.tools()))
                "tools/call" -> {
                    val params = req.optJSONObject("params") ?: JSONObject()
                    val name = params.optString("name")
                    val args = params.optJSONObject("arguments") ?: JSONObject()
                    if (admin) return ok(id, TeamAdminTools.call(name, args))
                    val sessionId = caller(pathToken, args, params.optJSONObject("_meta"))
                        ?: return ok(id, TeamTools.refuse("Not a team member's chat: these tools only work for Kirino team members."))
                    val member = TeamCore.memberOfSession(sessionId)
                        ?: return ok(id, TeamTools.refuse("Not a team member's chat: these tools only work for Kirino team members."))
                    // checked on every call: turning Teams MCP off also closes sessions that are already open
                    if (!TeamCore.teamMcpEnabled(member.agentKind)) {
                        return ok(id, TeamTools.refuse("Teams tools are turned off for ${member.name}'s agent right now."))
                    }
                    if (!TeamCore.isTurnLive(sessionId)) return ok(id, TeamTools.refuse("Not a team member's turn right now."))
                    ok(id, TeamTools.call(sessionId, name, args))
                }
                else -> error(id, -32601, "Method not found: ${req.optString("method")}")
            }
        } catch (t: Throwable) {
            error(id, -32603, "Internal error: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    /** Which member session is calling: the token in the path, `me`, or OpenCode's session id in `_meta`. */
    private fun caller(pathToken: String?, args: JSONObject, meta: JSONObject?): String? {
        pathToken?.let { return TeamSecret.verify(it) }
        args.optString("me").takeIf { it.isNotBlank() }?.let { me -> TeamSecret.verify(me)?.let { return it } }
        val ocSession = meta?.optString("ai.opencode/sessionID")?.takeIf { it.isNotBlank() } ?: return null
        return TeamCore.sessionIdOfNative(ocSession)
    }

    private fun ok(id: Any?, result: JSONObject) = JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL).put("result", result)

    private fun error(id: Any?, code: Int, message: String) = JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL)
        .put("error", JSONObject().put("code", code).put("message", message))
}
