package ai.antigem.data.remote

/**
 * Turns custom slash commands into instructions for the model when a message is sent.
 * Each expansion is wrapped in an `<antigem-expansion command="…">` block; [collapse] puts the command back for
 * display, so the chat shows what the user typed even after the history is reloaded from the backend.
 */
object PromptExpansion {
    private const val TAG = "antigem-expansion"
    private val TOKEN = Regex("(?<=^|\\s)/([A-Za-z0-9][A-Za-z0-9_-]{0,47})(?=\\s|$)")
    private val BLOCK = Regex("<$TAG command=\"([^\"]*)\">[\\s\\S]*?</$TAG>")

    /** [jarvis]: the message goes to a Jarvis chat. Kept for callers; no expansion depends on it now. */
    fun expand(text: String, jarvis: Boolean = false): String {
        if (!text.contains('/')) return text
        val out = StringBuilder()
        var last = 0
        for (match in TOKEN.findAll(text)) {
            if (match.range.first < last) continue
            val token = match.groupValues[1]
            val command = CustomSlashCommands.find(token) ?: continue
            out.append(text, last, match.range.first)
            if (command.expansion.contains("\$ARGUMENTS")) {
                // The command takes the rest of the message as its arguments
                val args = text.substring(match.range.last + 1).trim()
                out.append(block(if (args.isEmpty()) match.value else "${match.value} $args", command.expansion.replace("\$ARGUMENTS", args)))
                return out.toString()
            }
            out.append(block(match.value, command.expansion))
            last = match.range.last + 1
        }
        if (last == 0) return text
        return out.append(text, last, text.length).toString()
    }

    /** Where [text] (as the user typed it) has a custom command that expands. For highlighting. */
    fun commandRanges(text: String): List<IntRange> {
        if (!text.contains('/')) return emptyList()
        return TOKEN.findAll(text).filter { match -> CustomSlashCommands.find(match.groupValues[1]) != null }
            .map { it.range }.toList()
    }

    fun collapse(text: String): String =
        if (!text.contains("<$TAG ")) text else BLOCK.replace(text) { unescape(it.groupValues[1]) }

    private val ATTACHED_FILES = Regex("<attached-files>[\\s\\S]*?</attached-files>")

    /**
     * A chat title (or history preview) without the app's hidden blocks. A title made from a prompt (the bridge's
     * first-prompt title, an agent's own title, a cut-off preview) can still carry one, even cut off half-way.
     */
    fun cleanTitle(title: String): String {
        if (!title.contains("<$TAG") && !title.contains("<attached-files>")) return title
        return collapse(title)
            .replace(ATTACHED_FILES, "")
            .substringBefore("<$TAG")
            .substringBefore("<attached-files>")
            .trim()
    }

    private fun block(command: String, body: String) = "<$TAG command=\"${escape(command)}\">\n$body\n</$TAG>"

    /** Instructions for the model that the chat never shows (the block collapses to nothing for display). */
    fun hidden(body: String) = block("", body)

    /** The hidden line that tells an agent which chat it runs in: chat_new requires it as a started chat's parent, chat_prompt as the sender. */
    fun chatIdentity(chatId: String?) = chatId?.takeIf { it.isNotBlank() }?.let {
        hidden("Your chat id: $it - pass it as parent to chat_new and as from to chat_prompt; parent is required, and a chat you start is never a root.")
    }

    /** [body] goes to the model, the chat shows only [label] in its place (e.g. a one-line summary of Jarvis' events). */
    fun labeled(label: String, body: String) = block(label, body.replace("</$TAG>", "</$TAG\u2060>"))

    fun baseSlashItems(): List<SlashCommandItem> = CustomSlashCommands.slashItems()

    private fun escape(value: String) = value.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")
    private fun unescape(value: String) = value.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&")
}
