package ai.antigem.ui.components

import ai.antigem.domain.model.ChatAttachment
import ai.antigem.domain.model.ToolCall
import ai.antigem.domain.model.ToolType

private const val SHELL_LABEL_MAX_CHARS = 52
private const val SHELL_PATTERN_MAX_CHARS = 24
private const val SHELL_PATTERN_CAP_CHARS = 22
private const val SHELL_TARGET_MAX_CHARS = 22

private val BOILERPLATE_COMMANDS = setOf(
    "cd", "pushd", "popd", "export", "unset", "local", "declare", "typeset", "readonly", "shopt", "true", ":"
)
private val TAIL_PIPE_COMMANDS = setOf(
    "head", "tail", "wc", "sort", "uniq", "cut", "tr", "tee", "cat", "nl", "column", "fmt", "fold", "less", "more"
)
private val SEARCH_COMMANDS = setOf("rg", "grep", "egrep", "fgrep", "ag", "fd", "find")
private val SIMPLE_FILE_COMMANDS = setOf("cat", "head", "tail", "wc", "stat", "file", "mkdir", "touch", "du", "tree")
private val SUBCOMMAND_TOOLS = setOf(
    "cargo", "rustup", "helm", "poetry", "dotnet", "flutter", "dart", "tmux", "deno"
)
private val GIT_TWO_LEVEL = setOf("worktree", "submodule", "stash", "remote", "notes", "lfs", "bisect", "sparse-checkout")
private val GH_TWO_LEVEL = setOf(
    "run", "pr", "issue", "repo", "release", "workflow", "auth", "gist", "secret", "variable",
    "cache", "label", "project", "ruleset", "codespace", "extension", "ssh-key", "gpg-key"
)
private val DOCKER_TWO_LEVEL = setOf(
    "compose", "container", "image", "volume", "network", "system", "builder", "buildx",
    "context", "manifest", "plugin", "swarm", "service", "stack", "node", "secret", "config"
)
private val GO_TWO_LEVEL = setOf("mod", "work", "tool")
private val KUBECTL_RESOURCE_VERBS = setOf("get", "describe", "logs", "delete", "edit", "scale", "rollout")
private val SYSTEMCTL_UNIT_VERBS = setOf("status", "restart", "start", "stop", "reload", "enable", "disable", "is-active")
private val PKG_TARGET_VERBS = setOf("install", "add", "remove", "uninstall", "upgrade", "show", "info")

private val GIT_VALUE_FLAGS = setOf("-C", "-c", "--git-dir", "--work-tree", "--namespace", "--super-prefix", "--config-env")
private val ADB_VALUE_FLAGS = setOf("-s", "-t", "-H", "-P", "-L")
private val PKG_VALUE_FLAGS = setOf("-C", "--dir", "--filter", "--prefix", "--workspace", "-F")
private val GRADLE_VALUE_FLAGS = setOf("-x", "--exclude-task", "-p", "--project-dir", "-b", "--build-file", "-c", "--settings-file", "-I", "--init-script", "-g", "--gradle-user-home")
private val KUBECTL_VALUE_FLAGS = setOf("-n", "--namespace", "--context", "--kubeconfig", "-s", "--server", "--cluster", "--user", "-o", "--output", "-l", "--selector", "-c", "--container", "--tail", "--since", "-f", "--filename")
private val SYSTEMCTL_VALUE_FLAGS = setOf("-n", "--lines", "-H", "--host", "-M", "--machine", "-t", "--type", "-p", "--property", "-o", "--output")
private val TMUX_VALUE_FLAGS = setOf("-L", "-S", "-f", "-T")
private val SSH_VALUE_FLAGS = setOf("-i", "-p", "-l", "-F", "-J", "-L", "-R", "-D", "-o", "-c", "-b", "-E", "-S", "-W", "-B", "-I", "-m", "-O", "-Q", "-w")
private val CURL_VALUE_FLAGS = setOf(
    "-A", "--user-agent", "-b", "--cookie", "-c", "--cookie-jar", "-C", "--continue-at",
    "-d", "--data", "--data-ascii", "--data-raw", "--data-binary", "--data-urlencode",
    "-D", "--dump-header", "-e", "--referer", "-E", "--cert", "--cert-type", "--key", "--key-type",
    "-F", "--form", "--form-string", "-H", "--header", "--proxy-header",
    "-K", "--config", "-m", "--max-time", "--connect-timeout", "-o", "--output", "--output-dir",
    "-P", "--ftp-port", "--ftp-account", "--ftp-alternative-to-user", "--ftp-method", "-Q", "--quote",
    "-r", "--range", "--rate", "-t", "--telnet-option", "-T", "--upload-file",
    "-u", "--user", "--pass", "-U", "--proxy-user", "--proxy-pass",
    "-w", "--write-out", "-x", "--proxy", "--preproxy", "--proxy1.0", "-X", "--request", "--request-target",
    "-y", "--speed-limit", "-Y", "--speed-time", "-z", "--time-cond",
    "--json", "--resolve", "--connect-to", "--cacert", "--capath", "--ciphers", "--curves",
    "--crlfile", "--oauth2-bearer", "--aws-sigv4", "--retry", "--retry-delay", "--retry-max-time",
    "--pinnedpubkey", "--pubkey", "--hostpubmd5", "--hostpubsha256",
    "--abstract-unix-socket", "--unix-socket", "--interface", "--local-port", "--dns-servers",
    "--dns-interface", "--dns-ipv4-addr", "--dns-ipv6-addr", "--doh-url", "--noproxy",
    "--proxy-cacert", "--proxy-capath", "--proxy-cert", "--proxy-cert-type", "--proxy-ciphers",
    "--proxy-client-cert", "--proxy-client-key", "--proxy-crlfile", "--proxy-key", "--proxy-key-type",
    "--proxy-pinnedpubkey", "--proxy-service-name", "--proxy-tls13-ciphers", "--proxy-tlsauthtype",
    "--proxy-tlspassword", "--proxy-tlsuser", "--socks4", "--socks4a", "--socks5",
    "--socks5-gssapi-service", "--socks5-hostname",
    "--limit-rate", "--max-filesize", "--max-redirs", "--netrc-file", "--proto", "--proto-default",
    "--proto-redir", "--service-name", "--sasl-authzid", "--login-options",
    "--mail-auth", "--mail-from", "--mail-rcpt", "--etag-compare", "--etag-save", "--hsts",
    "--alt-svc", "--stderr", "--trace", "--trace-ascii", "--variable",
    "--tls-max", "--tls13-ciphers", "--tlsauthtype", "--tlspassword", "--tlsuser",
    "--create-file-mode", "--keepalive-time", "--keepalive-cnt", "--expect100-timeout",
    "--happy-eyeballs-timeout-ms", "--haproxy-clientip", "--vlan-priority", "--url",
    "--url-query", "--parallel-max", "--engine", "--delegation", "--ip-tos",
    "--ftp-ssl-ccc-mode", "--tftp-blksize", "--random-file", "--trace-config", "--wdebug"
)
private val WGET_VALUE_FLAGS = setOf(
    "-O", "--output-document", "-o", "--output-file", "-a", "--append-output", "-i", "--input-file",
    "-P", "--directory-prefix", "-B", "--base", "-U", "--user-agent",
    "-T", "--timeout", "-t", "--tries", "-w", "--wait", "--waitretry", "-Q", "--quota",
    "--limit-rate", "--dns-timeout", "--connect-timeout", "--read-timeout", "--bind-address",
    "-e", "--execute", "--header", "--referer",
    "--user", "--password", "--http-user", "--http-password", "--ftp-user", "--ftp-password",
    "--proxy-user", "--proxy-password", "--load-cookies", "--save-cookies",
    "--post-data", "--post-file", "--body-data", "--body-file", "--method",
    "-l", "--level", "-A", "--accept", "-R", "--reject", "-D", "--domains",
    "--exclude-domains", "--follow-tags", "--ignore-tags", "-I", "--include-directories",
    "-X", "--exclude-directories", "--cut-dirs", "--default-page",
    "--ca-certificate", "--ca-directory", "--certificate", "--private-key",
    "--certificate-type", "--private-key-type", "--crl-file", "--pinnedpubkey",
    "--random-file", "--egd-file", "--secure-protocol", "--ciphers", "--tls-version",
    "--dns-servers", "--prefer-family", "--max-redirect", "--restrict-file-names",
    "--local-encoding", "--remote-encoding", "--compression",
    "--warc-file", "--warc-header", "--warc-max-size", "--warc-cdx", "--warc-dedup", "--warc-tempdir",
    "--rejected-log", "--config", "--retry-on-http-error", "--use-askpass", "--hsts-file",
    "--https-proxy", "--ftp-proxy"
)
private val FILE_CMD_VALUE_FLAGS = setOf(
    "-n", "-c", "--lines", "--bytes", "-s", "--sleep-interval", "--pid", "-m", "--mode",
    "--format", "--printf", "-d", "--max-depth", "-B", "--block-size", "-t", "--threshold",
    "--exclude", "--exclude-from", "-L", "-P", "-I", "-o", "--charset", "--filelimit",
    "-r", "--date", "--reference", "-f", "-F", "-e"
)
private val SEARCH_VALUE_FLAGS = setOf(
    "-A", "-B", "-C", "-g", "-t", "-T", "-m", "-M", "-f", "-r", "-j", "-G", "-p", "-d", "-D", "-S", "-c",
    "--glob", "--iglob", "--type", "--type-not", "--max-count", "--max-depth", "--context", "--after-context",
    "--before-context", "--file", "--replace", "--threads", "--encoding", "--color", "--colour", "--colors",
    "--engine", "--sort", "--sortr", "--path-separator", "--pre", "--pre-glob", "--ignore-file",
    "--include", "--exclude", "--exclude-dir", "--exclude-from", "--label", "--binary-files", "--devices",
    "--directories", "--ignore", "--depth", "--workers", "--extension", "--size", "--changed-within",
    "--changed-before", "--search-path", "--base-directory", "--exec", "--exec-batch", "-x", "-X"
)
private val FIND_PATTERN_FLAGS = setOf("-name", "-iname", "-path", "-ipath", "-regex", "-iregex")
private val LS_VALUE_FLAGS = setOf("-I", "--ignore", "--hide", "--color", "--format", "--sort", "--time", "--time-style", "-T", "-w", "--width")
private val DIVIDER_ECHO = Regex("""^[-=*#~\s]+.*$""")
private val LABEL_ECHO = Regex("""^[A-Z0-9_]{2,20}[:=].*$""")
private val STATUS_ECHO = Regex("""^(?i)(ok|done|pass(ed)?|fail(ed)?|exit(?:[\s:=_-].*)?|status(?:[\s:=_-].*)?)$""")
private val REDIR_TOKEN = Regex("""^(?:\d*(?:>>?|<<?-?|<>|>&[\d-]+|<&[\d-]+)|&>>?).*$""")
private val STANDALONE_REDIR = Regex("""^(?:\d*(?:>>?|<<?-?|<>)|&>>?)$""")
private val SUBCOMMAND_WORD = Regex("""^[a-zA-Z][a-zA-Z0-9_.:-]*$""")
private val SAFE_HOST = Regex("""^(?:[a-zA-Z0-9](?:[a-zA-Z0-9-]*[a-zA-Z0-9])?(?:\.[a-zA-Z0-9](?:[a-zA-Z0-9-]*[a-zA-Z0-9])?)*|\[[0-9a-fA-F:]+\])$""")
private val PLUS_N_SUFFIX = Regex(""" \+\d+$""")

private data class ShellSegment(val text: String, val connector: String)
private data class ShellToken(val text: String, val quoted: Boolean)

/** Header only. Never use this abbreviated text for approval, copying or execution. */
internal fun shellCardLabel(command: String): String = shellCardLabelInternal(command, depth = 0)

private val EXECUTE_TOOL_CALL = Regex("""\btools\.([a-zA-Z0-9_-]+)\.([a-zA-Z0-9_-]+)\s*\(""")
private val INNER_CALL_LINE = Regex("""^↳\s+([a-zA-Z0-9_.:/-]+)""")
private val MCP_ARG_HINT = Regex(""""(?:url|query|path|file_path|filePath|title|name|id|chat_id|command)"\s*:\s*"([^"\n]{1,80})"""")

/** Ordered distinct tool names invoked inside an OpenCode `execute` code-mode block. */
internal fun extractExecuteToolCalls(code: String, output: String): List<String> {
    val found = LinkedHashSet<String>()
    for (line in output.lineSequence().take(40)) {
        val m = INNER_CALL_LINE.find(line.trim()) ?: continue
        val raw = m.groupValues[1].trim()
        if (raw.isNotEmpty() && raw != "?") found += raw
    }
    if (found.isEmpty()) {
        for (m in EXECUTE_TOOL_CALL.findAll(code)) {
            found += "${m.groupValues[1]}.${m.groupValues[2]}"
        }
    }
    return found.toList()
}

private fun compactMcpTarget(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
        return extractSafeHostname(trimmed) ?: trimmed.take(32)
    }
    return if (trimmed.length > 36) trimmed.take(35) + "…" else trimmed
}

private fun shortMcpMethod(raw: String): String {
    val clean = raw.removePrefix("mcp__").removePrefix("mcp_")
        .replace("__", " · ")
    val method = when {
        '.' in clean -> clean.substringAfterLast('.')
        " · " in clean -> clean.substringAfterLast(" · ")
        clean.startsWith("kirino_") -> clean.removePrefix("kirino_")
        else -> clean
    }
    return method.trim().ifBlank { raw }
}

/** Header-only concise label for MCP and OpenCode code-mode (`execute`) tool calls. */
internal fun mcpCardLabel(call: ToolCall): String {
    if (call.name.equals("execute", ignoreCase = true)) {
        val invoked = extractExecuteToolCalls(call.command, call.output)
        return when {
            invoked.size == 1 -> {
                val single = invoked[0]
                if ('.' in single) {
                    val server = single.substringBefore('.')
                    val method = single.substringAfter('.')
                    "$server · $method"
                } else {
                    shortMcpMethod(single)
                }
            }
            invoked.size == 2 -> invoked.joinToString(", ") { shortMcpMethod(it) }
            invoked.size > 2 -> "${shortMcpMethod(invoked[0])}, ${shortMcpMethod(invoked[1])} +${invoked.size - 2}"
            else -> {
                val firstMeaningful = call.command.lineSequence()
                    .map { it.trim() }
                    .firstOrNull { it.isNotEmpty() && !it.startsWith("//") && !it.startsWith("const ") && !it.startsWith("let ") }
                firstMeaningful?.take(SHELL_LABEL_MAX_CHARS) ?: "JS script"
            }
        }
    }

    val rawCmd = call.command.trim()
    val firstLine = rawCmd.lineSequence().firstOrNull()?.trim().orEmpty()
        .removePrefix("MCP Tool ").removePrefix("mcp tool ").trim()
    val baseName = when {
        call.name.isNotBlank() && call.name !in setOf("call_mcp_tool", "mcp_tool", "mcp", "execute", "tool") ->
            call.name.removePrefix("mcp__").replace("__", " · ")
        firstLine.isNotBlank() -> firstLine.substringBefore('(').trim()
        else -> "MCP"
    }
    val argHint = MCP_ARG_HINT.find(rawCmd)?.groupValues?.getOrNull(1)?.let(::compactMcpTarget)
        ?: if (firstLine.isNotBlank() && !firstLine.equals(baseName, ignoreCase = true) &&
            !firstLine.equals(call.name, ignoreCase = true) &&
            !firstLine.startsWith("{") && !firstLine.startsWith("[")) {
            compactMcpTarget(firstLine.substringAfter('(', "").removeSuffix(")").ifBlank { firstLine })
        } else null
    val combined = if (!argHint.isNullOrBlank() && !baseName.contains(argHint, ignoreCase = true)) {
        "$baseName · $argHint"
    } else baseName
    return truncateShellLabel(combined, SHELL_LABEL_MAX_CHARS)
}

/** A single literal command's arguments, or null for a compound shell invocation. */
internal fun singleShellWords(command: String): List<String>? {
    val segments = splitShellSegments(command)
    if (segments.size > 1) return null
    return segments.firstOrNull()?.let { tokenizeShellSegment(it.text).map { token -> token.text } }.orEmpty()
}

private fun shellCardLabelInternal(command: String, depth: Int): String {
    val text = command.trim()
    if (text.isEmpty()) return "…"
    val segments = splitShellSegments(text)
    if (segments.isEmpty()) return "…"

    var fallback: String? = null
    val meaningful = mutableListOf<String>()
    for (seg in segments) {
        val tokens = tokenizeShellSegment(seg.text)
        if (tokens.isEmpty()) continue
        val unwrapped = unwrapShellPrefixes(tokens)
        if (unwrapped.isEmpty()) continue
        val cmd = unwrapped[0].text.substringAfterLast('/').ifEmpty { unwrapped[0].text }
        val args = unwrapped.drop(1)
        val summary = summarizeShellCommand(cmd, args, depth) ?: continue
        if (fallback == null) fallback = summary

        if (seg.connector == "|" && cmd in TAIL_PIPE_COMMANDS) continue
        if (seg.connector == "||" && (cmd == "true" || cmd == ":" || cmd == "echo")) continue
        if (isBoilerplateCommand(cmd, args)) continue

        if (meaningful.lastOrNull() != summary) {
            meaningful += summary
        }
    }

    val result = when {
        meaningful.isEmpty() -> fallback ?: "…"
        meaningful.size <= 2 -> meaningful.joinToString(", ")
        else -> "${meaningful[0]}, ${meaningful[1]} +${meaningful.size - 2}"
    }
    return truncateShellLabel(result, SHELL_LABEL_MAX_CHARS)
}

private fun splitShellSegments(text: String): List<ShellSegment> {
    val segments = mutableListOf<ShellSegment>()
    val buf = StringBuilder()
    var connector = ""
    var inSingle = false
    var inDouble = false
    var inBacktick = false
    var escaped = false
    var parenDepth = 0
    val pendingHeredocs = ArrayDeque<Pair<String, Boolean>>()

    fun flush(nextConnector: String) {
        val s = buf.toString().trim()
        if (s.isNotEmpty()) segments += ShellSegment(s, connector)
        buf.setLength(0)
        connector = nextConnector
    }

    var i = 0
    while (i < text.length) {
        val ch = text[i]
        if (escaped) {
            escaped = false
            buf.append(ch)
            i++
            continue
        }
        if (ch == '\\' && !inSingle) {
            val next = text.getOrNull(i + 1)
            if (next == '\n') {
                i += 2
                continue
            }
            if (next == '\r' && text.getOrNull(i + 2) == '\n') {
                i += 3
                continue
            }
            escaped = true
            buf.append(ch)
            i++
            continue
        }
        if (inSingle) {
            if (ch == '\'') inSingle = false
            buf.append(ch)
            i++
            continue
        }
        if (inDouble) {
            if (ch == '"') inDouble = false
            buf.append(ch)
            i++
            continue
        }
        if (inBacktick) {
            if (ch == '`') inBacktick = false
            buf.append(ch)
            i++
            continue
        }
        when (ch) {
            '\'' -> {
                inSingle = true
                buf.append(ch)
                i++
            }
            '"' -> {
                inDouble = true
                buf.append(ch)
                i++
            }
            '`' -> {
                inBacktick = true
                buf.append(ch)
                i++
            }
            '(' -> {
                parenDepth++
                buf.append(ch)
                i++
            }
            ')' -> {
                if (parenDepth > 0) parenDepth--
                buf.append(ch)
                i++
            }
            '#' -> {
                val prev = buf.lastOrNull()
                if (prev == null || prev.isWhitespace()) {
                    while (i < text.length && text[i] != '\n') i++
                } else {
                    buf.append(ch)
                    i++
                }
            }
            '<' -> {
                if (text.getOrNull(i + 1) == '<' && text.getOrNull(i + 2) != '<') {
                    buf.append("<<")
                    i += 2
                    val stripTabs = text.getOrNull(i) == '-'
                    if (stripTabs) {
                        buf.append('-')
                        i++
                    }
                    while (i < text.length && (text[i] == ' ' || text[i] == '\t')) {
                        buf.append(text[i])
                        i++
                    }
                    val delim = StringBuilder()
                    var dQuote: Char? = null
                    while (i < text.length) {
                        val c = text[i]
                        if (dQuote != null) {
                            buf.append(c)
                            if (c == dQuote) dQuote = null else delim.append(c)
                            i++
                        } else if (c == '\'' || c == '"') {
                            dQuote = c
                            buf.append(c)
                            i++
                        } else if (c == '\\' && i + 1 < text.length) {
                            buf.append(c).append(text[i + 1])
                            delim.append(text[i + 1])
                            i += 2
                        } else if (c.isWhitespace() || c in ";&|<>()") {
                            break
                        } else {
                            buf.append(c)
                            delim.append(c)
                            i++
                        }
                    }
                    if (delim.isNotEmpty()) pendingHeredocs.addLast(delim.toString() to stripTabs)
                } else {
                    buf.append(ch)
                    i++
                }
            }
            '\n' -> {
                if (pendingHeredocs.isNotEmpty()) {
                    i++
                    while (i < text.length && pendingHeredocs.isNotEmpty()) {
                        val lineEnd = text.indexOf('\n', i).let { if (it < 0) text.length else it }
                        val rawLine = text.substring(i, lineEnd).trimEnd('\r')
                        val (delim, stripTabs) = pendingHeredocs.first()
                        val candidate = if (stripTabs) rawLine.trimStart('\t') else rawLine
                        if (candidate == delim) pendingHeredocs.removeFirst()
                        i = if (lineEnd < text.length) lineEnd + 1 else text.length
                    }
                    if (parenDepth == 0) flush("\n")
                } else if (parenDepth == 0) {
                    flush("\n")
                    i++
                } else {
                    buf.append(ch)
                    i++
                }
            }
            ';' -> {
                if (parenDepth == 0) {
                    flush(";")
                    i++
                } else {
                    buf.append(ch)
                    i++
                }
            }
            '&' -> {
                val prev = text.getOrNull(i - 1)
                val next = text.getOrNull(i + 1)
                when {
                    parenDepth > 0 -> {
                        buf.append(ch)
                        i++
                    }
                    prev == '>' || prev == '<' -> {
                        buf.append(ch)
                        i++
                    }
                    next == '>' -> {
                        buf.append("&>")
                        i += 2
                    }
                    next == '&' -> {
                        flush("&&")
                        i += 2
                    }
                    else -> {
                        flush(";")
                        i++
                    }
                }
            }
            '|' -> {
                if (parenDepth > 0) {
                    buf.append(ch)
                    i++
                } else {
                    val next = text.getOrNull(i + 1)
                    when (next) {
                        '|' -> {
                            flush("||")
                            i += 2
                        }
                        '&' -> {
                            flush("|")
                            i += 2
                        }
                        else -> {
                            flush("|")
                            i++
                        }
                    }
                }
            }
            else -> {
                buf.append(ch)
                i++
            }
        }
    }
    flush("")
    return segments
}

private fun tokenizeShellSegment(segment: String): List<ShellToken> {
    val raw = mutableListOf<ShellToken>()
    val buf = StringBuilder()
    var hasToken = false
    var quoted = false
    var inSingle = false
    var inDouble = false
    var escaped = false
    var parenDepth = 0
    var i = 0

    fun emit() {
        if (hasToken) {
            raw += ShellToken(buf.toString(), quoted)
            buf.setLength(0)
            hasToken = false
            quoted = false
        }
    }

    while (i < segment.length) {
        val ch = segment[i]
        if (escaped) {
            escaped = false
            buf.append(ch)
            hasToken = true
            i++
            continue
        }
        if (ch == '\\' && !inSingle) {
            escaped = true
            hasToken = true
            i++
            continue
        }
        if (inSingle) {
            if (ch == '\'') inSingle = false else buf.append(ch)
            i++
            continue
        }
        if (inDouble) {
            if (ch == '"') inDouble = false else buf.append(ch)
            i++
            continue
        }
        when {
            ch == '\'' -> {
                if (!hasToken) quoted = true
                inSingle = true
                hasToken = true
                i++
            }
            ch == '"' -> {
                if (!hasToken) quoted = true
                inDouble = true
                hasToken = true
                i++
            }
            ch == '(' -> {
                parenDepth++
                buf.append(ch)
                hasToken = true
                i++
            }
            ch == ')' -> {
                if (parenDepth > 0) parenDepth--
                buf.append(ch)
                hasToken = true
                i++
            }
            ch.isWhitespace() && parenDepth == 0 -> {
                emit()
                i++
            }
            ch == '#' && !hasToken -> break
            else -> {
                buf.append(ch)
                hasToken = true
                i++
            }
        }
    }
    emit()

    // Filter out shell redirections (e.g. "2>/dev/null", ">", "out.txt", "2>&1", "<<'PY'")
    val filtered = mutableListOf<ShellToken>()
    var idx = 0
    while (idx < raw.size) {
        val tok = raw[idx]
        if (!tok.quoted && STANDALONE_REDIR.matches(tok.text)) {
            idx += 2
            continue
        }
        if (!tok.quoted && REDIR_TOKEN.matches(tok.text)) {
            idx++
            continue
        }
        filtered += tok
        idx++
    }
    return filtered
}

private fun unwrapShellPrefixes(tokens: List<ShellToken>): List<ShellToken> {
    var i = 0
    while (i < tokens.size) {
        val t = tokens[i]
        if (!t.quoted && ENV_ASSIGN.containsMatchIn(t.text)) {
            i++
            continue
        }
        val base = t.text.substringAfterLast('/').ifEmpty { t.text }
        when (base) {
            "env" -> {
                i++
                while (i < tokens.size) {
                    val cur = tokens[i]
                    if (!cur.quoted && cur.text == "--") {
                        i++
                        break
                    }
                    if (!cur.quoted && cur.text in setOf("-u", "-C", "-S", "--unset", "--chdir", "--split-string")) {
                        i += 2
                        continue
                    }
                    if (!cur.quoted && (cur.text.startsWith("-") || ENV_ASSIGN.containsMatchIn(cur.text))) {
                        i++
                        continue
                    }
                    break
                }
            }
            "timeout" -> {
                i++
                while (i < tokens.size && !tokens[i].quoted && tokens[i].text.startsWith("-")) {
                    val f = tokens[i].text
                    i += if (f in setOf("-k", "-s", "--kill-after", "--signal")) 2 else 1
                }
                // Skip duration argument (e.g. 30, 10s, 5m)
                if (i < tokens.size) i++
            }
            "nice" -> {
                i++
                if (i < tokens.size && !tokens[i].quoted && tokens[i].text == "-n") {
                    i += 2
                } else if (i < tokens.size && !tokens[i].quoted && tokens[i].text.startsWith("-")) {
                    i++
                }
            }
            "command" -> {
                val next = tokens.getOrNull(i + 1)
                if (next != null && !next.quoted && (next.text == "-v" || next.text == "-V")) break
                i++
                if (i < tokens.size && !tokens[i].quoted && tokens[i].text == "-p") i++
            }
            "time", "nohup", "exec", "builtin" -> {
                i++
                if (base == "time" && i < tokens.size && !tokens[i].quoted && tokens[i].text == "-p") i++
            }
            "sudo" -> {
                i++
                while (i < tokens.size && !tokens[i].quoted && tokens[i].text.startsWith("-")) {
                    val f = tokens[i].text
                    i += if (f in setOf("-u", "-g", "-C", "-p", "-h", "-r", "-t", "-U")) 2 else 1
                }
            }
            else -> break
        }
    }
    return if (i < tokens.size) tokens.subList(i, tokens.size) else emptyList()
}

private fun isBoilerplateCommand(cmd: String, args: List<ShellToken>): Boolean {
    if (cmd in BOILERPLATE_COMMANDS) return true
    if (cmd == "set" && args.firstOrNull()?.let { !it.quoted && (it.text.startsWith("-") || it.text.startsWith("+")) } == true) {
        return true
    }
    if (cmd == "echo") {
        val msg = args.dropWhile { !it.quoted && it.text in setOf("-n", "-e", "-E") }
            .joinToString(" ") { it.text }.trim()
        if (msg.isEmpty() || DIVIDER_ECHO.matches(msg) || LABEL_ECHO.matches(msg) || STATUS_ECHO.matches(msg)) return true
    }
    return false
}

private fun summarizeShellCommand(cmd: String, args: List<ShellToken>, depth: Int): String? {
    val cleanCmd = cmd.trim()
    if (cleanCmd.isEmpty()) return null
    val shortCmd = cleanCmd.take(24)

    return when (cleanCmd) {
        "git" -> summarizeGit(args)
        "gh" -> summarizeGh(args)
        "docker" -> summarizeDocker(args)
        "kubectl" -> summarizeKubectl(args)
        "systemctl" -> summarizeSystemctl(args)
        "tmux" -> firstSubcommand(args, TMUX_VALUE_FLAGS)?.let { "tmux $it" } ?: "tmux"
        "ssh" -> summarizeSsh(args)
        "curl" -> summarizeNetwork("curl", args, CURL_VALUE_FLAGS)
        "wget" -> summarizeNetwork("wget", args, WGET_VALUE_FLAGS)
        "gradlew", "gradle" -> summarizeGradle(cleanCmd, args)
        "pnpm", "npm", "yarn", "bun" -> summarizePkgManager(cleanCmd, args)
        "npx", "pnpx", "bunx" -> summarizeNpx(cleanCmd, args)
        "go" -> summarizeGo(args)
        "make" -> summarizeMake(args)
        "cmake" -> summarizeCmake(args)
        "uv" -> summarizeUv(args)
        "pip", "pip3" -> firstSubcommand(args, setOf("-r", "--requirement", "-c", "--constraint", "-e", "--editable", "-t", "--target"))?.let { "$cleanCmd $it" } ?: cleanCmd
        "pkg", "apt", "apt-get", "brew" -> summarizeSystemPkg(cleanCmd, args)
        "python", "python3" -> summarizePython(cleanCmd, args)
        "pytest" -> summarizePytest(args)
        "node", "tsx" -> summarizeScriptRunner(cleanCmd, args, setOf("-r", "--require", "--loader", "--import", "--env-file"), evalFlags = setOf("-e", "--eval", "-p", "--print"))
        "bash", "sh", "zsh" -> summarizeShellWrapper(cleanCmd, args, depth)
        "rish" -> summarizeDashCWrapper("rish", args, depth, emptySet())
        "su" -> summarizeDashCWrapper("su", args, depth, setOf("-s", "-g"))
        "adb" -> summarizeAdb(args, depth)
        "ls" -> extractLsTarget(args)?.let { "ls $it" } ?: "ls"
        in SEARCH_COMMANDS -> summarizeSearch(cleanCmd, args)
        in SIMPLE_FILE_COMMANDS -> extractPositionalTarget(args, FILE_CMD_VALUE_FLAGS)?.let { "$cleanCmd $it" } ?: cleanCmd
        "rm" -> extractPositionalTarget(args, emptySet())?.let { "rm $it" } ?: "rm"
        "chmod", "chown" -> summarizeChmodChown(cleanCmd, args)
        "sed" -> summarizeSedAwk("sed", args, setOf("-e", "-f", "--expression", "--file"))
        "awk" -> summarizeSedAwk("awk", args, setOf("-f", "--file"), extraValueFlags = setOf("-F", "-v", "--field-separator", "--assign"))
        "cp", "mv" -> summarizeCpMv(cleanCmd, args)
        "tar" -> summarizeTar(args)
        "unzip", "zip" -> summarizeZip(cleanCmd, args)
        in SUBCOMMAND_TOOLS -> firstSubcommand(args, emptySet())?.let { "$cleanCmd $it" } ?: cleanCmd
        else -> shortCmd
    }
}

private fun summarizeGit(args: List<ShellToken>): String {
    val (first, rest) = firstSubcommandWithRest(args, GIT_VALUE_FLAGS)
    if (first == null) return "git"
    if (first in GIT_TWO_LEVEL) {
        val second = firstSubcommand(rest, emptySet())
        if (second != null) return "git $first $second"
    }
    return "git $first"
}

private fun summarizeGh(args: List<ShellToken>): String {
    val (first, rest) = firstSubcommandWithRest(args, emptySet())
    if (first == null) return "gh"
    if (first in GH_TWO_LEVEL) {
        val second = firstSubcommand(rest, emptySet())
        if (second != null) return "gh $first $second"
    }
    return "gh $first"
}

private fun summarizeDocker(args: List<ShellToken>): String {
    val (first, rest) = firstSubcommandWithRest(args, setOf("-H", "--host", "-c", "--context", "--config", "-l", "--log-level"))
    if (first == null) return "docker"
    if (first in DOCKER_TWO_LEVEL) {
        val second = firstSubcommand(rest, setOf("-f", "--file", "-p", "--project-name", "--env-file", "--profile"))
        if (second != null) return "docker $first $second"
    }
    if (first == "logs") {
        val target = firstPositionalWord(rest, setOf("-n", "--tail", "--since", "--until"))
        if (target != null && target.length <= SHELL_TARGET_MAX_CHARS) return "docker logs $target"
    }
    return "docker $first"
}

private fun summarizeKubectl(args: List<ShellToken>): String {
    val (first, rest) = firstSubcommandWithRest(args, KUBECTL_VALUE_FLAGS)
    if (first == null) return "kubectl"
    if (first in KUBECTL_RESOURCE_VERBS) {
        val target = firstPositionalWord(rest, KUBECTL_VALUE_FLAGS)
        if (target != null && target.length <= SHELL_TARGET_MAX_CHARS) return "kubectl $first $target"
    }
    return "kubectl $first"
}

private fun summarizeSystemctl(args: List<ShellToken>): String {
    val (first, rest) = firstSubcommandWithRest(args, SYSTEMCTL_VALUE_FLAGS)
    if (first == null) return "systemctl"
    if (first in SYSTEMCTL_UNIT_VERBS) {
        val unit = firstPositionalWord(rest, SYSTEMCTL_VALUE_FLAGS)?.removeSuffix(".service")
        if (unit != null && unit.length <= SHELL_TARGET_MAX_CHARS) return "systemctl $first $unit"
    }
    return "systemctl $first"
}

private fun summarizeSsh(args: List<ShellToken>): String {
    val raw = firstPositionalWord(args, SSH_VALUE_FLAGS) ?: return "ssh"
    val host = raw.substringAfterLast('@').trim()
    return if (host.length in 1..28 && SAFE_HOST.matches(host)) "ssh $host" else "ssh"
}

private fun summarizeNetwork(cmd: String, args: List<ShellToken>, valueFlags: Set<String>): String {
    var url: String? = null
    var i = 0
    while (i < args.size) {
        val tok = args[i]
        if (!tok.quoted && tok.text == "--") {
            url = args.getOrNull(i + 1)?.text
            break
        }
        if (!tok.quoted && tok.text == "--url" && i + 1 < args.size) {
            url = args[i + 1].text
            break
        }
        if (!tok.quoted && tok.text.startsWith("--url=")) {
            url = tok.text.substringAfter("=")
            break
        }
        if (!tok.quoted && tok.text.startsWith("-")) {
            val isCombinedValueFlag = !tok.text.startsWith("--") && tok.text.length > 2 &&
                "-${tok.text.last()}" in valueFlags
            val skipVal = (tok.text in valueFlags && !tok.text.contains('=')) || isCombinedValueFlag
            i += if (skipVal) 2 else 1
            continue
        }
        url = tok.text
        break
    }
    val host = url?.let(::extractSafeHostname)
    return if (host != null) "$cmd $host" else cmd
}

private fun extractSafeHostname(rawUrl: String): String? {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return null
    val withoutScheme = when {
        trimmed.startsWith("https://", ignoreCase = true) -> trimmed.substring(8)
        trimmed.startsWith("http://", ignoreCase = true) -> trimmed.substring(7)
        trimmed.startsWith("ftp://", ignoreCase = true) -> trimmed.substring(6)
        trimmed.contains("://") -> trimmed.substringAfter("://")
        else -> trimmed
    }
    val authority = withoutScheme
        .substringBefore('/')
        .substringBefore('?')
        .substringBefore('#')
        .substringAfterLast('@')
    if (authority.isEmpty()) return null
    val host = if (authority.startsWith("[")) {
        val end = authority.indexOf(']')
        if (end > 0) authority.substring(0, end + 1) else return null
    } else {
        authority.substringBefore(':')
    }
    return host.takeIf { it.length in 1..32 && SAFE_HOST.matches(it) }
}

private fun summarizeGradle(cmd: String, args: List<ShellToken>): String {
    var i = 0
    while (i < args.size) {
        val tok = args[i]
        if (!tok.quoted && tok.text.startsWith("-")) {
            val skipVal = tok.text in GRADLE_VALUE_FLAGS && !tok.text.contains('=')
            i += if (skipVal) 2 else 1
            continue
        }
        val task = tok.text.substringAfterLast(':').trim()
        if (task.length in 1..28 && SUBCOMMAND_WORD.matches(task)) {
            return "$cmd $task"
        }
        break
    }
    return cmd
}

private fun summarizePkgManager(cmd: String, args: List<ShellToken>): String {
    val (first, rest) = firstSubcommandWithRest(args, PKG_VALUE_FLAGS, maxLen = 20)
    if (first == null) {
        if (cmd == "bun") {
            val script = extractPositionalTarget(args, PKG_VALUE_FLAGS)
            if (script != null) return "bun $script"
        }
        return cmd
    }
    if (first == "run" || first == "exec" || first == "dlx") {
        val next = firstSubcommand(rest, emptySet(), maxLen = 20)
        if (next != null) return "$cmd $next"
    }
    if (cmd == "bun" && (first.endsWith(".ts") || first.endsWith(".tsx") || first.endsWith(".js") || first.endsWith(".mjs"))) {
        val base = shortTargetBasename(first)
        if (base != null) return "bun $base"
    }
    return "$cmd $first"
}

private fun summarizeNpx(cmd: String, args: List<ShellToken>): String {
    val tool = firstPositionalWord(args, setOf("-p", "--package", "-c", "--call", "--cache", "--userconfig"))
        ?.substringAfterLast('/')
        ?.let { name ->
            val at = name.indexOf('@', startIndex = 1)
            if (at > 0) name.substring(0, at) else name
        }
    return if (tool != null && tool.length in 1..20) "$cmd $tool" else cmd
}

private fun summarizeGo(args: List<ShellToken>): String {
    val (first, rest) = firstSubcommandWithRest(args, emptySet())
    if (first == null) return "go"
    if (first in GO_TWO_LEVEL) {
        val second = firstSubcommand(rest, emptySet())
        if (second != null) return "go $first $second"
    }
    if (first == "run") {
        val target = extractPositionalTarget(rest, setOf("-tags", "-ldflags", "-gcflags", "-exec"))
        if (target != null) return "go run $target"
    }
    return "go $first"
}

private fun summarizeMake(args: List<ShellToken>): String {
    var i = 0
    while (i < args.size) {
        val tok = args[i]
        if (!tok.quoted && tok.text.startsWith("-")) {
            val skipVal = tok.text in setOf("-C", "-f", "--file", "--makefile", "-j", "--jobs", "-I", "-o", "-W") && !tok.text.contains('=')
            i += if (skipVal) 2 else 1
            continue
        }
        if (!tok.quoted && ENV_ASSIGN.containsMatchIn(tok.text)) {
            i++
            continue
        }
        val target = tok.text.trim()
        return if (target.length in 1..20 && SUBCOMMAND_WORD.matches(target)) "make $target" else "make"
    }
    return "make"
}

private fun summarizeCmake(args: List<ShellToken>): String {
    for (tok in args) {
        if (!tok.quoted && (tok.text == "--build" || tok.text == "--install")) {
            return "cmake ${tok.text}"
        }
    }
    return "cmake"
}

private fun summarizeUv(args: List<ShellToken>): String {
    val (first, rest) = firstSubcommandWithRest(args, setOf("--directory", "--project", "--python", "-p", "--cache-dir"))
    if (first == null) return "uv"
    if (first == "run") {
        val next = firstSubcommand(rest, setOf("--with", "-w", "--python", "-p", "--extra", "--group"), maxLen = 20)
        if (next != null) return "uv $next"
    }
    if (first == "pip" || first == "tool" || first == "python" || first == "venv") {
        val second = firstSubcommand(rest, emptySet())
        if (second != null) return "uv $first $second"
    }
    return "uv $first"
}

private fun summarizeSystemPkg(cmd: String, args: List<ShellToken>): String {
    val (first, rest) = firstSubcommandWithRest(args, setOf("-o", "-c", "-t"))
    if (first == null) return cmd
    if (first in PKG_TARGET_VERBS) {
        val pkg = firstPositionalWord(rest, setOf("-o", "-c", "-t"))
        if (pkg != null && pkg.length in 1..22 && SUBCOMMAND_WORD.matches(pkg)) {
            return "$cmd $first $pkg"
        }
    }
    return "$cmd $first"
}

private fun summarizePython(cmd: String, args: List<ShellToken>): String {
    var i = 0
    while (i < args.size) {
        val tok = args[i]
        if (!tok.quoted && tok.text == "-c") return cmd
        if (!tok.quoted && tok.text == "-m" && i + 1 < args.size) {
            val mod = args[i + 1].text.trim()
            if (mod == "pytest") return summarizePytest(args.subList(i + 2, args.size))
            return if (mod.length in 1..20 && SUBCOMMAND_WORD.matches(mod)) "$cmd -m $mod" else cmd
        }
        if (!tok.quoted && tok.text == "-") return cmd
        if (!tok.quoted && tok.text.startsWith("-")) {
            val skipVal = tok.text in setOf("-W", "-X") && !tok.text.contains('=')
            i += if (skipVal) 2 else 1
            continue
        }
        val script = shortTargetBasename(tok.text)
        return if (script != null) "$cmd $script" else cmd
    }
    return cmd
}

private fun summarizePytest(args: List<ShellToken>): String {
    val raw = firstPositionalWord(args, setOf("-k", "-m", "-o", "-c", "--tb", "--maxfail", "-n", "--rootdir", "--confcutdir", "--ignore", "--deselect"))
    val target = raw?.substringBefore("::")?.let { shortTargetBasename(it) }
    return if (target != null) "pytest $target" else "pytest"
}

private fun summarizeScriptRunner(
    cmd: String,
    args: List<ShellToken>,
    valueFlags: Set<String>,
    evalFlags: Set<String>
): String {
    var i = 0
    while (i < args.size) {
        val tok = args[i]
        if (!tok.quoted && tok.text in evalFlags) return cmd
        if (!tok.quoted && tok.text.startsWith("-")) {
            val skipVal = tok.text in valueFlags && !tok.text.contains('=')
            i += if (skipVal) 2 else 1
            continue
        }
        val script = shortTargetBasename(tok.text)
        return if (script != null) "$cmd $script" else cmd
    }
    return cmd
}

private fun summarizeShellWrapper(cmd: String, args: List<ShellToken>, depth: Int): String {
    var i = 0
    while (i < args.size) {
        val tok = args[i]
        if (!tok.quoted && tok.text.startsWith("-") && tok.text != "-") {
            if (tok.text == "-c" || (tok.text.length in 2..4 && !tok.text.startsWith("--") && 'c' in tok.text)) {
                val script = args.getOrNull(i + 1)?.text
                if (script != null && depth < 2) {
                    val inner = shellCardLabelInternal(script, depth + 1)
                    if (inner.isNotEmpty() && inner != "…") return "$cmd $inner"
                }
                return cmd
            }
            val skipVal = tok.text == "-o" || tok.text == "+o"
            i += if (skipVal) 2 else 1
            continue
        }
        val script = shortTargetBasename(tok.text)
        return if (script != null) "$cmd $script" else cmd
    }
    return cmd
}

private fun summarizeDashCWrapper(cmd: String, args: List<ShellToken>, depth: Int, valueFlags: Set<String>): String {
    var i = 0
    while (i < args.size) {
        val tok = args[i]
        if (!tok.quoted && tok.text == "-c") {
            val innerCmd = args.getOrNull(i + 1)?.text
            if (innerCmd != null && depth < 2) {
                val inner = shellCardLabelInternal(innerCmd, depth + 1)
                if (inner.isNotEmpty() && inner != "…") return "$cmd $inner"
            }
            return "$cmd -c"
        }
        if (!tok.quoted && tok.text.startsWith("-")) {
            val skipVal = tok.text in valueFlags && !tok.text.contains('=')
            i += if (skipVal) 2 else 1
            continue
        }
        i++
    }
    return cmd
}

private fun summarizeAdb(args: List<ShellToken>, depth: Int): String {
    val (sub, rest) = firstSubcommandWithRest(args, ADB_VALUE_FLAGS)
    if (sub == null) return "adb"
    if (sub == "shell" && rest.isNotEmpty() && depth < 2) {
        var i = 0
        while (i < rest.size && !rest[i].quoted && rest[i].text.startsWith("-")) {
            i += if (rest[i].text == "-e") 2 else 1
        }
        val shellArgs = if (i < rest.size) rest.subList(i, rest.size) else emptyList()
        if (shellArgs.size == 1) {
            val inner = shellCardLabelInternal(shellArgs[0].text, depth + 1)
            if (inner.isNotEmpty() && inner != "…") return "adb shell $inner"
        } else if (shellArgs.isNotEmpty()) {
            val unwrapped = unwrapShellPrefixes(shellArgs)
            val innerCmd = unwrapped.firstOrNull()?.text?.substringAfterLast('/')?.take(20)
            if (!innerCmd.isNullOrEmpty()) return "adb shell $innerCmd"
        }
    }
    return "adb $sub"
}

private fun summarizeChmodChown(cmd: String, args: List<ShellToken>): String {
    var skipModeOrOwner = true
    var i = 0
    while (i < args.size) {
        val tok = args[i]
        if (!tok.quoted && tok.text == "--") {
            i++
            break
        }
        if (!tok.quoted && tok.text.startsWith("--reference=")) {
            skipModeOrOwner = false
            i++
            continue
        }
        if (!tok.quoted && tok.text == "--reference") {
            skipModeOrOwner = false
            i += 2
            continue
        }
        if (!tok.quoted && tok.text.startsWith("-")) {
            i++
            continue
        }
        if (skipModeOrOwner) {
            skipModeOrOwner = false
            i++
            continue
        }
        val target = shortTargetBasename(tok.text)
        return if (target != null) "$cmd $target" else cmd
    }
    return cmd
}

private fun summarizeSedAwk(
    cmd: String,
    args: List<ShellToken>,
    scriptFlags: Set<String>,
    extraValueFlags: Set<String> = emptySet()
): String {
    var hasScriptFlag = false
    var skippedProgram = false
    var i = 0
    while (i < args.size) {
        val tok = args[i]
        if (!tok.quoted && tok.text == "--") {
            i++
            break
        }
        if (!tok.quoted && tok.text.startsWith("-")) {
            val isScript = tok.text in scriptFlags || scriptFlags.any { tok.text.startsWith("$it=") }
            if (isScript) hasScriptFlag = true
            val skipVal = (tok.text in scriptFlags || tok.text in extraValueFlags) && !tok.text.contains('=')
            i += if (skipVal) 2 else 1
            continue
        }
        if (!hasScriptFlag && !skippedProgram) {
            skippedProgram = true
            i++
            continue
        }
        val target = shortTargetBasename(tok.text)
        return if (target != null) "$cmd $target" else cmd
    }
    return cmd
}

private fun summarizeCpMv(cmd: String, args: List<ShellToken>): String {
    val valueFlags = setOf("-t", "--target-directory", "-S", "--suffix", "--backup")
    val positionals = mutableListOf<String>()
    var i = 0
    while (i < args.size) {
        val tok = args[i]
        if (!tok.quoted && tok.text == "--") {
            positionals += args.subList(i + 1, args.size).map { it.text }
            break
        }
        if (!tok.quoted && (tok.text == "-t" || tok.text == "--target-directory") && i + 1 < args.size) {
            val target = shortTargetBasename(args[i + 1].text)
            return if (target != null) "$cmd $target" else cmd
        }
        if (!tok.quoted && tok.text.startsWith("-")) {
            val skipVal = tok.text in valueFlags && !tok.text.contains('=')
            i += if (skipVal) 2 else 1
            continue
        }
        positionals += tok.text
        i++
    }
    val dest = positionals.lastOrNull()?.let { shortTargetBasename(it) }
        ?: positionals.firstOrNull()?.let { shortTargetBasename(it) }
    return if (dest != null) "$cmd $dest" else cmd
}

private fun summarizeTar(args: List<ShellToken>): String {
    var i = 0
    while (i < args.size) {
        val tok = args[i]
        if (!tok.quoted && tok.text.startsWith("--file=")) {
            val target = shortTargetBasename(tok.text.substringAfter("="))
            return if (target != null) "tar $target" else "tar"
        }
        if (!tok.quoted && (tok.text == "-f" || tok.text == "--file") && i + 1 < args.size) {
            val target = shortTargetBasename(args[i + 1].text)
            return if (target != null) "tar $target" else "tar"
        }
        if (!tok.quoted && tok.text == "-C") {
            i += 2
            continue
        }
        if (!tok.quoted && !tok.text.startsWith("--") && (tok.text.startsWith("-") || i == 0) && tok.text.endsWith("f") && i + 1 < args.size) {
            val target = shortTargetBasename(args[i + 1].text)
            return if (target != null) "tar $target" else "tar"
        }
        i++
    }
    return "tar"
}

private fun summarizeZip(cmd: String, args: List<ShellToken>): String {
    val target = extractPositionalTarget(args, setOf("-d", "-x", "-i", "-b", "-P"))
    return if (target != null) "$cmd $target" else cmd
}

private fun summarizeSearch(cmd: String, args: List<ShellToken>): String {
    if (cmd == "find") {
        var i = 0
        var firstDir: String? = null
        while (i < args.size) {
            val tok = args[i]
            if (!tok.quoted && tok.text in FIND_PATTERN_FLAGS && i + 1 < args.size) {
                val pattern = cleanSearchPattern(args[i + 1].text)
                if (pattern != null) return "find \"$pattern\""
                i += 2
                continue
            }
            if (firstDir == null && !tok.quoted && !tok.text.startsWith("-") && tok.text !in setOf("!", "(", ")")) {
                firstDir = shortTargetBasename(tok.text)
            }
            i++
        }
        return if (firstDir != null) "find $firstDir" else "find"
    }

    var rawPattern: String? = null
    var targetPath: String? = null
    var afterDoubleDash = false
    var i = 0
    while (i < args.size) {
        val tok = args[i]
        if (!afterDoubleDash && !tok.quoted && tok.text == "--") {
            afterDoubleDash = true
            i++
            continue
        }
        if (!afterDoubleDash && !tok.quoted && tok.text.startsWith("-")) {
            if ((tok.text == "-e" || tok.text == "--regexp") && i + 1 < args.size) {
                if (rawPattern == null) rawPattern = args[i + 1].text
                i += 2
                continue
            }
            if (tok.text.startsWith("--regexp=")) {
                if (rawPattern == null) rawPattern = tok.text.substringAfter("=")
                i++
                continue
            }
            val skipVal = tok.text in SEARCH_VALUE_FLAGS && !tok.text.contains('=')
            i += if (skipVal) 2 else 1
            continue
        }
        if (rawPattern == null) {
            rawPattern = tok.text
        } else if (targetPath == null) {
            targetPath = shortTargetBasename(tok.text)
            break
        }
        i++
    }

    val pattern = rawPattern?.let(::cleanSearchPattern)
    if (pattern != null) return "$cmd \"$pattern\""
    return if (targetPath != null) "$cmd $targetPath" else cmd
}

private fun cleanSearchPattern(raw: String): String? {
    val cleaned = raw.replace(COMMAND_SPACES, " ").trim()
    if (cleaned.isEmpty() || cleaned == "." || cleaned == "*" || cleaned.length > SHELL_PATTERN_MAX_CHARS) return null
    return if (cleaned.length > SHELL_PATTERN_CAP_CHARS) cleaned.take(SHELL_PATTERN_CAP_CHARS - 1) + "…" else cleaned
}

private fun firstSubcommand(args: List<ShellToken>, valueFlags: Set<String>, maxLen: Int = 16): String? =
    firstSubcommandWithRest(args, valueFlags, maxLen).first

private fun firstSubcommandWithRest(
    args: List<ShellToken>,
    valueFlags: Set<String>,
    maxLen: Int = 16
): Pair<String?, List<ShellToken>> {
    var i = 0
    while (i < args.size) {
        val tok = args[i]
        if (!tok.quoted && tok.text == "--") {
            i++
            break
        }
        if (!tok.quoted && tok.text.startsWith("-")) {
            val skipVal = tok.text in valueFlags && !tok.text.contains('=')
            i += if (skipVal) 2 else 1
            continue
        }
        val word = tok.text
        return if (word.length in 1..maxLen && SUBCOMMAND_WORD.matches(word)) {
            word to args.subList(i + 1, args.size)
        } else {
            null to emptyList()
        }
    }
    return null to emptyList()
}

private fun firstPositionalWord(args: List<ShellToken>, valueFlags: Set<String>): String? {
    var i = 0
    while (i < args.size) {
        val tok = args[i]
        if (!tok.quoted && tok.text == "--") {
            return args.getOrNull(i + 1)?.text?.trim()?.takeIf { it.isNotEmpty() }
        }
        if (!tok.quoted && tok.text.startsWith("-")) {
            val skipVal = tok.text in valueFlags && !tok.text.contains('=')
            i += if (skipVal) 2 else 1
            continue
        }
        return tok.text.trim().takeIf { it.isNotEmpty() }
    }
    return null
}

private fun extractPositionalTarget(args: List<ShellToken>, valueFlags: Set<String>): String? =
    firstPositionalWord(args, valueFlags)?.let { shortTargetBasename(it) }

private fun extractLsTarget(args: List<ShellToken>): String? =
    extractPositionalTarget(args, LS_VALUE_FLAGS)

private fun shortTargetBasename(raw: String, maxLen: Int = SHELL_TARGET_MAX_CHARS): String? {
    val arg = raw.trim()
    if (arg.isEmpty() || arg == "-" || arg == "." || arg == "./" || arg == ".." || arg == "~" || arg == "/") return null
    if (arg.startsWith("http://", ignoreCase = true) || arg.startsWith("https://", ignoreCase = true)) return null
    if (arg.any { it in "*?[\n\r\$" }) return null
    val hadSlash = arg.endsWith("/")
    val base = arg.trimEnd('/').substringAfterLast('/')
    if (base.isEmpty() || base == "." || base == ".." || base.length > maxLen) return null
    return if (hadSlash) "$base/" else base
}

private fun truncateShellLabel(label: String, maxChars: Int): String {
    if (label.length <= maxChars) return label
    val suffixMatch = PLUS_N_SUFFIX.find(label)
    if (suffixMatch != null && maxChars > suffixMatch.value.length + 4) {
        val suffix = suffixMatch.value
        val budget = maxChars - suffix.length - 1
        val head = label.substring(0, budget).trimEnd(' ', ',', '"')
        return "$head…$suffix"
    }
    return label.substring(0, maxChars - 1).trimEnd(' ', ',') + "…"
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
