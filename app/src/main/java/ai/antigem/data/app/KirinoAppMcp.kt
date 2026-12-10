package ai.antigem.data.app

import android.app.Application
import android.content.Context
import ai.antigem.data.jarvis.JarvisController
import ai.antigem.data.netcap.NetcapFeature
import ai.antigem.ui.chat.ChatViewModel
import ai.antigem.ui.chat.ChatViewModelHolder
import ai.antigem.ui.settings.SettingsSection
import org.json.JSONArray
import org.json.JSONObject

/**
 * app_mcp: the Kirino app itself as an MCP surface.
 *
 * The headless tools act on the app's own objects (the shared chat view model, the page state MainActivity publishes
 * to [JarvisController.screen], and the flags in [AppUiState]), so they work while the app is in the background:
 * where the app is, switching pages, going back, opening a settings page and reading app state.
 * A page switch is applied by the UI on its next composition, so the tools that move the app wait for it to land
 * and report whether it did instead of claiming it did.
 * Live UI tools (snapshot, element refs, taps, typing, input lock) come in a later phase.
 * Served by AndroidLocalBridgeServer at /app, and included in the aggregated Kirino Ultra Max endpoint.
 */
object KirinoAppMcp {

    const val INSTRUCTIONS = "Controls the Kirino app itself, headless: read where the app is (app_screen), " +
        "read app state (app_state), switch pages (app_navigate), open a Settings page (app_open_settings), " +
        "go back one level (app_back), wait for a page to show (app_wait), and return to the chat page (app_home). " +
        "Each call reports what the app shows after it, and whether the change landed yet. Call these directly by name. " +
        "The app must be running on this phone; nothing here touches other apps (that is android_automation_mcp)."

    /** The pages MainActivity can show; the same names jarvis_open_screen accepts. */
    private val PAGES = listOf("chat", "ide", "terminal", "browser", "notes", "files", "run", "teams", "network")

    /** A page switch is applied by the UI on its next composition: 600 ms is plenty, and never more than 3 s. */
    private const val DEFAULT_WAIT_MS = 600L
    private const val MAX_WAIT_MS = 3_000L
    private const val WAIT_STEP_MS = 50L

    private fun prop(type: String, description: String, enum: List<String>? = null) = JSONObject().apply {
        put("type", type); put("description", description)
        enum?.let { put("enum", JSONArray(it)) }
    }

    private fun tool(name: String, description: String, required: List<String> = emptyList(), vararg props: Pair<String, JSONObject>) = JSONObject().apply {
        put("name", name)
        put("description", description)
        put("inputSchema", JSONObject().apply {
            put("type", "object")
            put("properties", JSONObject().apply { props.forEach { (k, v) -> put(k, v) } })
            if (required.isNotEmpty()) put("required", JSONArray(required))
        })
    }

    private val waitProp = prop("number", "How long to wait for the app to show it, in ms (default 600, at most 3000).")

    fun tools(): JSONArray = JSONArray().apply {
        put(tool("app_screen",
            "Where the app is: the visible page, the Settings page the dialog shows, whether its window is in front, " +
                "whether the page overview covers it, plus any page or Settings section requested but not shown yet."))
        put(tool("app_state",
            "App-wide state: page, theme, whether an answer is streaming, the enabled agents, the chat on screen, " +
                "whether Settings is the page, the overview, and the window in front."))
        put(tool("app_navigate",
            "Switch the app to a page, then report whether the page is showing. The user sees the change.",
            listOf("page"), "page" to prop("string", "The page to show", PAGES), "wait_ms" to waitProp))
        put(tool("app_open_settings",
            "Open a Settings page, then report whether it is showing. Goes back to the chat page first, then opens it " +
                "as a page or over the chat.",
            listOf("section"),
            "section" to prop("string", "Section name, e.g. jarvis, appearance, mcp, themes, terminal, commands, github, agents"),
            "wait_ms" to waitProp))
        put(tool("app_back",
            "Go back one level, the same step the Back button takes: close the page overview, else step back inside " +
                "Settings, else leave the page for the one before it or the chat page.",
            emptyList(), "wait_ms" to waitProp))
        put(tool("app_wait",
            "Wait until a page, a Settings page, or both are the ones showing, then report whether they are. Use it " +
                "after the app was asked to move elsewhere, or when the page is not known yet.",
            emptyList(),
            "page" to prop("string", "The page to wait for", PAGES + "settings"),
            "section" to prop("string", "The Settings page to wait for, e.g. appearance, mcp, terminal"),
            "timeout_ms" to prop("number", "How long to wait, in ms (default 2000, at most 10000).")))
        put(tool("app_home",
            "Drop any pending page or Settings request and show the chat page, then report whether it is showing."))
    }

    fun call(context: Context, name: String, args: JSONObject): JSONObject {
        val vm = ChatViewModelHolder.get(context.applicationContext as Application)
        return when (name) {
            "app_screen" -> json(screen(vm))
            "app_state" -> json(state(vm))
            "app_navigate" -> navigate(context, vm, args)
            "app_open_settings" -> openSettings(vm, args)
            "app_back" -> back(vm, args)
            "app_wait" -> waitFor(vm, args)
            "app_home" -> home(vm, args)
            else -> error("Unknown app tool \"$name\".")
        }
    }

    private fun waitMs(args: JSONObject) = args.optLong("wait_ms", DEFAULT_WAIT_MS).coerceIn(0L, MAX_WAIT_MS)

    /** Polls until [done] or the timeout, off the UI thread. Returns how long it waited. */
    private fun await(timeoutMs: Long, done: () -> Boolean): Long {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            if (done()) break
            Thread.sleep(WAIT_STEP_MS)
        }
        return System.currentTimeMillis() - start
    }

    /** The page the app shows, plus what it was asked for and has not shown yet. */
    private fun screen(vm: ChatViewModel) = JSONObject().apply {
        put("page", JarvisController.screen.value)
        put("foreground", AppUiState.foreground.value)
        put("overview_open", AppUiState.overview.value)
        AppUiState.settingsSection.value?.let { put("settings_section", it) }
        vm.requestedViewMode.value?.let { put("pending_page", it) }
        vm.requestedSettingsSection.value?.let { put("pending_settings", it) }
    }

    private fun state(vm: ChatViewModel) = JSONObject().apply {
        put("page", JarvisController.screen.value)
        put("theme", vm.themeMode.value)
        put("streaming", vm.isStreaming.value)
        put("foreground", AppUiState.foreground.value)
        put("settings_open", JarvisController.screen.value == "settings" || AppUiState.settingsSection.value != null)
        put("overview_open", AppUiState.overview.value)
        AppUiState.settingsSection.value?.let { put("settings_section", it) }
        put("agents", JSONArray().apply { vm.enabledAgents.value.forEach { put(it.name.lowercase()) } })
        val chat = vm.currentConversation.value
        put("chat", if (chat == null) JSONObject.NULL else JSONObject().apply {
            put("id", chat.id)
            put("title", chat.title)
            put("agent", chat.agent.name.lowercase())
            put("running", chat.isRunning)
        })
    }

    private fun navigate(context: Context, vm: ChatViewModel, args: JSONObject): JSONObject {
        val page = args.optString("page").trim().lowercase()
        if (page !in PAGES) return error("Unknown page \"$page\". Pages: ${PAGES.joinToString()}.")
        if (page == "network" && !NetcapFeature.isActive(context)) {
            return error("The Network page needs the Network Interceptor, which is not active.")
        }
        // a Settings page asked for earlier must not open later, when the app returns to chat
        vm.consumeRequestedSettingsSection()
        vm.requestViewMode(page.uppercase())
        val waited = await(waitMs(args)) { JarvisController.screen.value == page }
        return json(screen(vm).apply {
            put("requested", page)
            put("shown", JarvisController.screen.value == page)
            put("waited_ms", waited)
        })
    }

    private fun openSettings(vm: ChatViewModel, args: JSONObject): JSONObject {
        val want = args.optString("section").trim().lowercase().replace(' ', '_')
        if (want.isBlank()) return error("Pass section: a Settings page name, e.g. jarvis, appearance, mcp.")
        val all = SettingsSection.values().filter {
            it != SettingsSection.CLAUDE_PAGE && it != SettingsSection.TERMUX_ONLY && it != SettingsSection.MAIN
        }
        val section = all.firstOrNull { it.name.lowercase() == want }
            ?: all.firstOrNull { it.title.lowercase().contains(want.replace('_', ' ')) }
            ?: all.firstOrNull { it.name.lowercase().contains(want) || want.contains(it.name.lowercase()) }
            ?: return error("No Settings page \"$want\". Pages: ${all.joinToString { it.name.lowercase() }}.")
        vm.requestViewMode("CHAT")
        vm.requestSettingsSection(section.name)
        // the dialog takes the request and publishes the page it shows: Settings as its own page, or over the chat
        val target = section.name.lowercase()
        val waited = await(waitMs(args)) { AppUiState.settingsSection.value != null }
        val open = AppUiState.settingsSection.value
        return json(screen(vm).apply {
            put("requested", target)
            put("shown", open == target)
            put("opened", open != null || vm.requestedSettingsSection.value == null)
            put("waited_ms", waited)
        })
    }

    private fun back(vm: ChatViewModel, args: JSONObject): JSONObject {
        val before = screen(vm)
        vm.requestBack()
        // MainActivity takes the step on the UI thread and resets the counter
        val waited = await(waitMs(args)) { vm.requestedBack.value == 0 }
        val after = screen(vm)
        return json(after.apply {
            put("handled", vm.requestedBack.value == 0)
            put("popped", !sameStep(before, after))
            put("waited_ms", waited)
        })
    }

    /** Two screen reads that show the same level: the page, the overview, and what is still pending. */
    private fun sameStep(a: JSONObject, b: JSONObject) =
        a.optString("page") == b.optString("page") &&
            a.optBoolean("overview_open") == b.optBoolean("overview_open") &&
            a.optString("settings_section") == b.optString("settings_section") &&
            a.optString("pending_settings") == b.optString("pending_settings") &&
            a.optString("pending_page") == b.optString("pending_page")

    private fun waitFor(vm: ChatViewModel, args: JSONObject): JSONObject {
        val page = args.optString("page").trim().lowercase()
        val section = args.optString("section").trim().lowercase().replace(' ', '_')
        if (page.isBlank() && section.isBlank()) return error("Pass page, section, or both.")
        if (page.isNotBlank() && page !in PAGES && page != "settings") {
            return error("Unknown page \"$page\". Pages: ${(PAGES + "settings").joinToString()}.")
        }
        val timeout = args.optLong("timeout_ms", 2_000L).coerceIn(0L, 10_000L)
        val pageShows = { page.isBlank() || JarvisController.screen.value == page }
        val sectionShows = { section.isBlank() || AppUiState.settingsSection.value == section }
        val waited = await(timeout) { pageShows() && sectionShows() }
        return json(screen(vm).apply {
            if (page.isNotBlank()) put("requested", page)
            if (section.isNotBlank()) put("requested_section", section)
            put("shown", pageShows() && sectionShows())
            put("waited_ms", waited)
        })
    }

    private fun home(vm: ChatViewModel, args: JSONObject): JSONObject {
        vm.consumeRequestedSettingsSection()
        vm.consumeRequestedViewMode()
        vm.requestViewMode("CHAT")
        val waited = await(waitMs(args)) {
            vm.requestedViewMode.value == null && JarvisController.screen.value == "chat"
        }
        return json(screen(vm).apply {
            put("requested", "chat")
            put("shown", JarvisController.screen.value == "chat")
            put("waited_ms", waited)
        })
    }

    private fun json(o: JSONObject) = text(o.toString(2))
    private fun text(message: String) = JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))
    private fun error(message: String) = text(message).put("isError", true)
}
