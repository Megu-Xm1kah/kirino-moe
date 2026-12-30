package ai.antigem.ui.components

import ai.antigem.domain.model.ChatAttachment
import ai.antigem.domain.model.ToolCall
import ai.antigem.domain.model.ToolType

private val commandHead = Regex("""(?:[A-Za-z_]\w*=\S+\s+)*(?:[\w./+-]*/)?([\w.+-]+)(?:[ \t]+([a-z][a-z0-9-]*))?""")
private val subcommandTools = setOf("git", "gh", "npm", "pnpm", "yarn", "cargo", "docker", "go")

/** Header only. Never use this abbreviated text for approval, copying or execution. */
internal fun shellCardLabel(command: String): String {
    val text = command.trim()
    val head = commandHead.matchAt(text, 0)
    val name = head?.groupValues?.get(1)?.take(24) ?: "…"
    val verb = head?.groupValues?.get(2).orEmpty()
    val label = if (name in subcommandTools && verb.length in 1..16) "$name $verb" else name
    var quote: Char? = null
    var escaped = false
    for ((index, ch) in text.withIndex()) {
        when {
            escaped -> escaped = false
            ch == '\\' && quote != '\'' -> escaped = true
            quote != null -> if (ch == quote) quote = null
            ch == '\'' || ch == '"' -> quote = ch
            ch == '&' && text.getOrNull(index - 1) in listOf('>', '<') -> continue
            ch in ";&|\n" && index < text.lastIndex -> return "$label + …"
        }
    }
    return label
}

// Accept only literal arguments and known grep flags. Shell operators, expansions,
// redirections, wrappers and diagnostic output must retain the original failure.
private val plainGrep = Regex(
    """[ \t]*(?:/usr/bin/|/bin/)?grep(?:[ \t]+-[inrRFHEhwx]+)*[ \t]+(?:--[ \t]+)?(?:[\w./+:]+|'[^'\r\n]+'|"[^"\r\n$\\`]+")(?:[ \t]+[\w./+][\w./+:-]*)*[ \t]*"""
)

internal fun isGrepNoMatch(call: ToolCall): Boolean =
    call.toolType == ToolType.BASH && call.exitCode == 1 &&
        (call.status == "FAILED" || call.status == "SUCCESS") &&
        !call.detailPending && call.output.isEmpty() && call.images.isEmpty() &&
        plainGrep.matches(call.command)

/**
 * Text helpers of the tool cards: what a card shows under its pictures, a read page's text, the pictures a shell
 * command made or looked at.
 */

/** The text a tool returns with a picture and nothing else to say ("Showing binary file of type image/jpeg"…). */
private val IMAGE_FILLER = Regex(
    "(?is)\\s*(showing binary file of type \\S+|image read successfully\\.?|\\[image]|\\(file inspected by model\\)|" +
        "read image file[^\\n]*|image file read[^\\n]*)\\s*"
)

/** True when [output] says nothing the card's pictures do not already show. */
internal fun isImageFiller(output: String): Boolean = output.isBlank() || IMAGE_FILLER.matches(output)

/**
 * A web page as text: the tags' indentation taken off each line and runs of empty lines kept to one, so the preview
 * shows the page's words instead of a screen of blank space.
 */
internal fun tidyPageText(text: String): String {
    val out = StringBuilder()
    var blank = 0
    for (raw in text.lineSequence()) {
        val line = raw.trim()
        if (line.isEmpty()) {
            blank++
            continue
        }
        if (out.isNotEmpty()) out.append(if (blank > 0) "\n\n" else "\n")
        out.append(line)
        blank = 0
    }
    return out.toString()
}

private val IMAGE_NAME_ONLY = Regex("image(_\\d+)?", RegexOption.IGNORE_CASE)
internal val LINE_RANGE = Regex("\\s*\\(lines [^)]*\\)$")

/** A picture's label: the read file's name when the agent only numbered it ("image_1"). */
internal fun pictureLabel(name: String, command: String, count: Int): String {
    if (count != 1 || !IMAGE_NAME_ONLY.matches(name)) return name
    val file = command.replace(LINE_RANGE, "").substringAfterLast('/').trim()
    return file.takeIf { it.isNotBlank() && IMAGE_PATH_END.containsMatchIn(it) } ?: name
}

private val IMAGE_PATH_END = Regex("\\.(png|jpe?g|webp|gif|bmp)$", RegexOption.IGNORE_CASE)

/** Absolute image paths (a glob like "*.png" is no file). */
private val ABS_IMAGE_PATH = Regex("(?<![\\w/~.:-])((?:/|~/)[^\\s'\"`:;|&<>()*?]+\\.(?:png|jpe?g|webp|gif))(?![\\w.])", RegexOption.IGNORE_CASE)

/** Commands that only list, count, search or delete files: the pictures they name were not looked at. */
private val NO_PICTURE_COMMANDS = setOf(
    "ls", "find", "du", "stat", "rm", "wc", "file", "grep", "rg", "head", "tail", "sort", "mkdir", "chmod", "chown",
    "touch", "test", "[", "md5sum", "sha256sum", "basename", "dirname", "realpath", "exiftool", "identify"
)
/** A file name without a folder ("shot_1.png", "img/a.jpg"): resolved against the folder of a leading cd. */
private val BARE_IMAGE_NAME = Regex("[\\w.-][\\w./-]*\\.(?:png|jpe?g|webp|gif)", RegexOption.IGNORE_CASE)
private val SEGMENT_SPLIT = Regex("&&|\\|\\||[;|\\n]")
private val ENV_ASSIGN = Regex("^[A-Za-z_][A-Za-z0-9_]*=")

/** An output line that says a picture was made: "Saved: /…/cat.png", "wrote …", "→ …". */
private val SAVED_LINE = Regex("(?i)\\b(saved|wrote|written|created|generated|exported|downloaded|output)\\b|→|->")

/**
 * The image files a shell command looked at or made: paths in its commands (only the target of a cp or mv; none of a
 * command that only lists, counts or deletes files) and paths on output lines that say a file was saved. A plain
 * listing of files ("ls -t" of a screenshots folder) shows no pictures.
 */
internal fun shellImagePaths(command: String, output: String, home: String?): List<String> {
    // "cd <folder> && tool a.png": bare names after it are files of that folder
    var folder: String? = null
    val fromCommand = command.split(SEGMENT_SPLIT).flatMap { seg ->
        val words = seg.trim().split(COMMAND_SPACES).dropWhile { ENV_ASSIGN.containsMatchIn(it) || it == "sudo" || it == "nohup" }
        val tool = words.firstOrNull()?.trim('"', '\'')?.substringAfterLast('/').orEmpty()
        if (tool == "cd") {
            folder = words.getOrNull(1)?.trim('"', '\'')?.takeIf { it.startsWith("/") || it.startsWith("~/") }?.trimEnd('/')
            return@flatMap emptyList()
        }
        val bare = folder?.let { dir ->
            words.drop(1).map { it.trim('"', '\'') }.filter { BARE_IMAGE_NAME.matches(it) }.map { "$dir/$it" }
        }.orEmpty()
        val paths = ABS_IMAGE_PATH.findAll(seg).map { it.groupValues[1] }.toList() + bare
        when {
            tool in NO_PICTURE_COMMANDS -> emptyList()
            tool == "cp" || tool == "mv" -> listOfNotNull(paths.lastOrNull())
            else -> paths
        }
    }
    val fromOutput = output.lineSequence().filter { SAVED_LINE.containsMatchIn(it) }
        .flatMap { line -> ABS_IMAGE_PATH.findAll(line).map { it.groupValues[1] } }.toList()
    return (fromCommand + fromOutput)
        .mapNotNull { p -> if (p.startsWith("~/")) home?.let { it.trimEnd('/') + p.substring(1) } else p }
        .distinct()
        .take(12)
}

/** Runs of white space between a command's words (made once, not per segment). */
private val COMMAND_SPACES = Regex("\\s+")

/** The app's home folder in a path (any app id: the agents run in the main app, this may be the debug one). */
private val APP_HOME = Regex("^/data/(?:user/\\d+|data)/[^/]+/files/home(?=/|$)")

/**
 * A path as a card shows it: relative to the chat's project folder when it is inside it, "~/…" in the home folder,
 * else as it is.
 */
internal fun shortPath(path: String, project: String?): String {
    val p = path.removePrefix("file://").let { if (it.length > 1) it.trimEnd('/') else it }
    val proj = project?.removePrefix("file://")?.trimEnd('/')?.takeIf { it.isNotBlank() }
    if (proj != null) {
        if (p == proj) return "./"
        if (p.startsWith("$proj/")) return p.removePrefix("$proj/")
    }
    APP_HOME.find(p)?.let { return "~" + p.substring(it.value.length) }
    return p
}

/** A short path's folder ("~/projects/app/", shortened in the middle when long) and its name. */
internal fun splitPath(short: String, maxFolder: Int = 40): Pair<String, String> {
    val i = short.trimEnd('/').lastIndexOf('/')
    if (i < 0) return "" to short
    var folder = short.substring(0, i + 1)
    val name = short.substring(i + 1)
    if (folder.length > maxFolder) {
        val parts = folder.trimEnd('/').split('/')
        if (parts.size > 4) folder = (parts.take(2) + "…" + parts.takeLast(2)).joinToString("/") + "/"
    }
    return folder to name
}

/** The folder all of [paths] are in, shortened like [shortPath]; null when they are in different folders. */
internal fun commonFolder(paths: List<String>, project: String?): String? {
    val folders = paths.map { shortPath(it, project).substringBeforeLast('/', "") }.distinct()
    return folders.singleOrNull()?.takeIf { it.isNotBlank() }?.let { "$it/" }
}

/** The pictures a shell card shows: images named in it that are files on this phone. */
internal fun shellImages(command: String, output: String, home: String?): List<ChatAttachment> =
    shellImagePaths(command, output, home)
        .filter { runCatching { java.io.File(it).let { f -> f.isFile && f.canRead() && f.length() > 0 } }.getOrDefault(false) }
        .map { p ->
            ChatAttachment(
                id = "shell_img_" + p.hashCode(),
                name = p.substringAfterLast('/'),
                path = p,
                isImage = true,
                localUri = "file://$p",
                mimeType = when (p.substringAfterLast('.').lowercase()) {
                    "png" -> "image/png"
                    "webp" -> "image/webp"
                    "gif" -> "image/gif"
                    else -> "image/jpeg"
                }
            )
        }

/** How much of a shell card's output is searched for pictures: its end (where "Saved to x.png" lines are). */
internal const val SHELL_PICTURE_SCAN_CHARS = 32_000

/** How much of a failed command's output its folded card reads for its last lines. */
internal const val FAILED_TAIL_CHARS = 16_000

/**
 * The pictures of shell cards, found once per card and output: the search (a regex over the output, a file check per
 * name) runs off the main thread, and a card scrolled back into view finds its answer here without searching again.
 */
internal object ShellImageCache {
    private val found = object : LinkedHashMap<String, List<ChatAttachment>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<ChatAttachment>>?) = size > 256
    }

    /** A card's key: its id, its command and its output, told apart by length and end (no pass over all of it). */
    fun key(id: String, command: String, output: String): String =
        "$id|${command.hashCode()}|${output.length}|${output.takeLast(64).hashCode()}"

    @Synchronized
    fun get(key: String): List<ChatAttachment>? = found[key]

    @Synchronized
    fun put(key: String, images: List<ChatAttachment>) {
        found[key] = images
    }
}

/** Lines a card shows before "Show all N lines" (an edit's diff gets more: it is what the card was opened for). */
internal const val CARD_FOLD_LINES = 12
internal const val CARD_FOLD_DIFF_LINES = 40

/** The first [n] lines of [text] (all of it when it has no more than [n] + 3: folding three lines helps nobody). */
internal fun headLines(text: String, n: Int): String {
    var i = -1
    repeat(n) { i = text.indexOf('\n', i + 1); if (i < 0) return text }
    return text.substring(0, i)
}

/** The last [n] lines of [text]: where a failed command says why. */
internal fun tailLines(text: String, n: Int): String {
    var i = text.length
    repeat(n) { i = text.lastIndexOf('\n', i - 1); if (i < 0) return text }
    return text.substring(i + 1)
}

internal fun lineCount(text: String): Int = text.count { it == '\n' } + 1

/** [text] with a line-number gutter ("  12 │ code") counting from [first]; the gutter's width comes back too. */
internal fun numberLines(text: String, first: Int): Pair<String, Int> {
    val lines = text.split('\n')
    val width = (first + lines.size - 1).toString().length
    val out = StringBuilder(text.length + lines.size * (width + 3))
    lines.forEachIndexed { i, line ->
        if (i > 0) out.append('\n')
        out.append((first + i).toString().padStart(width)).append(" │ ").append(line)
    }
    return out.toString() to width + 3
}
