package ai.antigem.data.files

import android.content.Context
import ai.antigem.data.checkpoint.CheckpointFileChange
import ai.antigem.data.checkpoint.CheckpointLaterChat
import ai.antigem.data.checkpoint.CheckpointPreview
import ai.antigem.data.checkpoint.CheckpointProjectInfo
import ai.antigem.data.checkpoint.CheckpointSummary
import ai.antigem.data.checkpoint.CheckpointWarning
import ai.antigem.data.checkpoint.ProjectCheckpoints
import ai.antigem.data.daemon.IdeDaemonManager
import ai.antigem.ui.chat.ChatViewModelHolder
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * files_mcp: the Kirino-specific half of the files and git group.
 *
 * Reading and writing files and git are things a coding harness already does natively, so they are not
 * duplicated here. What only Kirino has is its project checkpoints (the hidden copy of a project's files taken
 * before each chat message, kept by the bridge): this group lists them, restores one, and shows one file's
 * unified diff. A restore is guarded: without confirm it only compares and reports what would change.
 * Served by AndroidLocalBridgeServer at /files, and included in the aggregated Kirino Ultra Max endpoint.
 */
object FilesMcp {

    const val INSTRUCTIONS = "Kirino's own project checkpoints (a hidden copy of a project's files taken before each " +
        "chat message, kept by the bridge). checkpoint_list lists the tracked projects or one project's checkpoints; " +
        "checkpoint_restore compares a checkpoint first and only restores with confirm=true, then reports the files " +
        "put back, the errors and the undo checkpoint; file_diff_show returns one changed file's unified diff and can " +
        "open it as a diff tab in the IDE. Reading and writing files and git are the harness's own tools, not these."

    private const val DEFAULT_LIST_LIMIT = 30
    private const val MAX_LIST_LIMIT = 200
    private const val DEFAULT_DIFF_CHARS = 30_000
    private const val MAX_DIFF_CHARS = 200_000
    /** File names listed in a result: enough to work with, never the whole project. */
    private const val MAX_FILES = 100

    private val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)

    private fun prop(type: String, description: String, enum: List<String>? = null) = JSONObject().apply {
        put("type", type); put("description", description)
        enum?.let { put("enum", JSONArray(it)) }
    }

    private fun tool(
        name: String, description: String, readOnly: Boolean, required: List<String> = emptyList(),
        vararg props: Pair<String, JSONObject>
    ) = JSONObject().apply {
        put("name", name)
        put("description", description)
        put("inputSchema", JSONObject().apply {
            put("type", "object")
            put("properties", JSONObject().apply { props.forEach { (k, v) -> put(k, v) } })
            if (required.isNotEmpty()) put("required", JSONArray(required))
            put("additionalProperties", false)
        })
        put("annotations", JSONObject().put("readOnlyHint", readOnly))
    }

    private val projectProp = prop(
        "string",
        "The project folder, e.g. /data/user/0/kirino.moe/files/home/projects/kirino (default: the project of the chat on screen, when it has one)."
    )
    private val checkpointProp = prop("string", "The checkpoint's id (checkpoint_list lists them).")
    private val confirmProp = prop(
        "boolean",
        "false (default) only compares and reports what would change; true puts the files back. Only after the user agreed."
    )

    fun tools(): JSONArray = ai.antigem.data.remote.KirinoMcpAccess.annotate(JSONArray().apply {
        put(tool("checkpoint_list",
            "List Kirino's project checkpoints. Without project: the active chat's project checkpoints, or with no " +
                "chat open the tracked projects with their checkpoint count, size and last time; all=true (or " +
                "project=\"all\") always lists all tracked projects instead. With project: its checkpoints, newest " +
                "first, with the agent, chat and title each one belongs to.",
            true, emptyList(),
            "project" to projectProp,
            "all" to prop("boolean", "Set true to list all tracked projects instead of the active chat's project."),
            "limit" to prop("number", "How many checkpoints to return (default 30, at most 200).")))
        put(tool("checkpoint_restore",
            "Go back to a checkpoint: puts the project's files back as they were before that message. Without " +
                "confirm=true it only compares and reports the files that would change, the warnings and the chats that " +
                "worked in the project after it; nothing is touched. With confirm=true it restores, reports per-file " +
                "errors, and returns the undo checkpoint the bridge made first. The chat itself is not rewound.",
            false, listOf("id"),
            "project" to projectProp,
            "id" to checkpointProp,
            "confirm" to confirmProp))
        put(tool("file_diff_show",
            "Show one file's unified diff in a checkpoint: the diff between the checkpoint and the file now, as the " +
                "restore preview sees it. Returns the diff text (the chat colours it); open_in_ide=true also opens it " +
                "as a diff tab in the app's IDE.",
            true, listOf("id", "file"),
            "project" to projectProp,
            "id" to checkpointProp,
            "file" to prop("string", "The file's path, relative to the project (as checkpoint_restore's preview lists it)."),
            "open_in_ide" to prop("boolean", "Also open the diff as a tab in the app's IDE (default false)."),
            "max_chars" to prop("number", "Characters of the diff kept (default 30000, at most 200000).")))
    })

    suspend fun call(context: Context, name: String, args: JSONObject): JSONObject = when (name) {
        "checkpoint_list" -> list(args)
        "checkpoint_restore" -> restore(context, args)
        "file_diff_show" -> diff(context, args)
        else -> error("Unknown files tool \"$name\".")
    }

    /** The project of the chat on screen, when the app already knows it (nothing is created to find out). */
    private fun currentProject(): String? =
        runCatching { ProjectCheckpoints.pathOf(ChatViewModelHolder.peek()?.currentConversation?.value?.workspaceUri) }.getOrNull()

    private fun projectOf(args: JSONObject): String? =
        args.optString("project").trim().ifBlank { currentProject() }?.trimEnd('/')?.ifBlank { "/" }

    private fun noProject() = error("Pass project: the project folder (no chat on screen has one).")

    // ------------------------------------------------------------------ checkpoint_list

    private suspend fun list(args: JSONObject): JSONObject {
        val limit = args.optInt("limit", DEFAULT_LIST_LIMIT).coerceIn(1, MAX_LIST_LIMIT)
        val requested = args.optString("project").trim()
        val listAll = args.optBoolean("all", false) || requested.equals("all", ignoreCase = true) || requested == "*"
        val project = if (listAll) null else projectOf(args)
        if (project == null) {
            return ProjectCheckpoints.projects().fold(
                onSuccess = { projects ->
                    json(JSONObject().apply {
                        put("projects", JSONArray().apply { projects.forEach { put(projectJson(it)) } })
                        put("note", "Pass project to list one project's checkpoints.")
                    })
                },
                onFailure = { error("Could not list the checkpoint projects: ${it.message}") }
            )
        }
        return ProjectCheckpoints.history(project, limit).fold(
            onSuccess = { checkpoints ->
                json(JSONObject().apply {
                    put("project", project)
                    put("count", checkpoints.size)
                    put("checkpoints", JSONArray().apply { checkpoints.forEach { put(checkpointJson(it)) } })
                    if (checkpoints.isEmpty()) put("note", "No checkpoints yet, or the project is not tracked (Settings → Checkpoints).")
                })
            },
            onFailure = { error("Could not list the checkpoints of $project: ${it.message}") }
        )
    }

    private fun projectJson(p: CheckpointProjectInfo) = JSONObject().apply {
        put("path", p.path)
        put("name", p.name)
        put("exists", p.exists)
        put("is_git", p.isGit)
        put("mode", p.mode)
        put("tracked", p.tracked)
        put("count", p.count)
        put("size_bytes", p.sizeBytes)
        put("has_data", p.hasData)
        if (p.lastTime > 0) put("last_time", time(p.lastTime))
        p.reason?.takeIf { it.isNotBlank() }?.let { put("reason", it) }
    }

    private fun checkpointJson(c: CheckpointSummary) = JSONObject().apply {
        put("id", c.id)
        put("time", time(c.time))
        put("kind", c.kind)
        c.agent?.takeIf { it.isNotBlank() }?.let { put("agent", it) }
        c.chatId?.takeIf { it.isNotBlank() }?.let { put("chat_id", it) }
        c.title?.takeIf { it.isNotBlank() }?.let { put("title", it) }
        put("mid_turn", c.midTurn)
        put("late", c.late)
        put("took_ms", c.tookMs)
        c.restoredFrom?.takeIf { it.isNotBlank() }?.let { put("restored_from", it) }
        put("repos", c.repos)
        put("skipped", c.skipped)
    }

    // ------------------------------------------------------------------ checkpoint_restore

    private suspend fun restore(context: Context, args: JSONObject): JSONObject {
        val project = projectOf(args) ?: return noProject()
        val id = args.optString("id").trim()
        if (id.isBlank()) return error("Pass id: the checkpoint to restore (checkpoint_list lists them).")
        val preview = ProjectCheckpoints.preview(project, id).fold(
            onSuccess = { it },
            onFailure = { return error("Could not compare $project with checkpoint $id: ${it.message}") }
        )
        if (!args.optBoolean("confirm", false)) {
            return json(previewJson(project, id, preview).apply {
                put("restored", false)
                put("note", "Nothing was changed. Call checkpoint_restore again with confirm=true to put these files back.")
            })
        }
        if (preview.files.isEmpty()) {
            return json(previewJson(project, id, preview).apply {
                put("restored", false)
                put("note", "No file changes: there is nothing to restore.")
            })
        }
        return ProjectCheckpoints.restore(project, id).fold(
            onSuccess = { result -> json(previewJson(project, id, result).apply { put("restored", true) }) },
            onFailure = { error("Restoring checkpoint $id did not finish: ${it.message}. The project may be partly restored: run checkpoint_restore again without confirm to compare it with the checkpoint, and check checkpoint_list for the pre-restore checkpoint to undo with.") }
        )
    }

    private fun previewJson(project: String, id: String, p: CheckpointPreview) = JSONObject().apply {
        put("project", project)
        put("checkpoint", p.checkpoint.id.ifBlank { id })
        p.checkpoint.title?.takeIf { it.isNotBlank() }?.let { put("title", it) }
        if (p.checkpoint.time > 0) put("checkpoint_time", time(p.checkpoint.time))
        put("files_changed", p.files.size)
        put("modified", p.modified)
        put("deleted", p.deleted)
        put("recreated", p.recreated)
        put("files", JSONArray().apply {
            p.files.take(MAX_FILES).forEach { put(fileJson(it)) }
        })
        if (p.files.size > MAX_FILES) put("files_note", "The first $MAX_FILES of ${p.files.size} files are listed.")
        if (p.kept.isNotEmpty()) put("kept", JSONArray(p.kept.take(MAX_FILES)))
        put("warnings", JSONArray().apply { p.warnings.forEach { put(warningJson(it)) } })
        if (p.laterChats.isNotEmpty()) put("later_chats", JSONArray().apply { p.laterChats.forEach { put(laterChatJson(it)) } })
        if (p.laterInChat > 0) put("later_in_chat", p.laterInChat)
        if (p.errors.isNotEmpty()) put("errors", JSONArray(p.errors))
        p.undoId?.takeIf { it.isNotBlank() }?.let {
            put("undo_id", it)
            put("undo_note", "The bridge saved the files first: checkpoint_restore id=$it puts them back.")
        }
    }

    private fun fileJson(f: CheckpointFileChange) = JSONObject().apply {
        put("path", f.path)
        put("change", f.change)
        put("added", f.added)
        put("removed", f.removed)
        put("binary", f.binary)
    }

    private fun warningJson(w: CheckpointWarning) = JSONObject().apply {
        put("kind", w.kind)
        put("text", w.text)
    }

    private fun laterChatJson(c: CheckpointLaterChat) = JSONObject().apply {
        c.agent?.takeIf { it.isNotBlank() }?.let { put("agent", it) }
        c.chatId?.takeIf { it.isNotBlank() }?.let { put("chat_id", it) }
        c.title?.takeIf { it.isNotBlank() }?.let { put("title", it) }
        if (c.time > 0) put("time", time(c.time))
        put("turns", c.turns)
    }

    // ------------------------------------------------------------------ file_diff_show

    private suspend fun diff(context: Context, args: JSONObject): JSONObject {
        val project = projectOf(args) ?: return noProject()
        val id = args.optString("id").trim()
        if (id.isBlank()) return error("Pass id: the checkpoint (checkpoint_list lists them).")
        val wanted = args.optString("file").trim()
        if (wanted.isBlank()) return error("Pass file: the path, relative to the project.")
        val preview = ProjectCheckpoints.preview(project, id).fold(
            onSuccess = { it },
            onFailure = { return error("Could not compare $project with checkpoint $id: ${it.message}") }
        )
        if (preview.files.isEmpty()) return error("Checkpoint $id changes no file in $project: there is nothing to diff.")
        val change = matchFile(preview.files, wanted) ?: return error(
            "\"$wanted\" is not one of the files checkpoint $id changes. Files: ${preview.files.joinToString { it.path }}"
        )
        if (change.binary) return error("${change.path} is binary: there is no text diff.")
        val text = ProjectCheckpoints.diff(project, id, change.path).fold(
            onSuccess = { it },
            onFailure = { return error("Could not diff ${change.path}: ${it.message}") }
        )
        if (text.isBlank()) return error("The bridge returned no diff for ${change.path}.")
        val max = args.optInt("max_chars", DEFAULT_DIFF_CHARS).coerceIn(1_000, MAX_DIFF_CHARS)
        val shown = if (text.length > max) text.take(max) + "\n… (cut at $max of ${text.length} characters)" else text
        var opened = false
        if (args.optBoolean("open_in_ide", false)) {
            opened = runCatching {
                IdeDaemonManager.openDiffTab(project.trimEnd('/') + "/" + change.path, text, isStaged = false)
            }.isSuccess
        }
        return text(if (opened) "$shown\n\nOpened ${change.path} as a diff tab in the IDE." else shown)
    }

    /** The changed file a request names: its exact path, or the one path that ends with it. */
    private fun matchFile(files: List<CheckpointFileChange>, wanted: String): CheckpointFileChange? {
        val clean = wanted.removePrefix("./").trimStart('/')
        files.firstOrNull { it.path == wanted.trim() || it.path == clean }?.let { return it }
        val byEnd = files.filter { it.path.endsWith("/$clean") }
        return byEnd.singleOrNull()
    }

    // ------------------------------------------------------------------ results

    private fun time(ms: Long): String = if (ms <= 0) "" else synchronized(timeFormat) { timeFormat.format(Date(ms)) }

    private fun json(o: JSONObject) = text(o.toString(2))

    private fun text(message: String) =
        JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))

    private fun error(message: String) = text(message).put("isError", true)
}
