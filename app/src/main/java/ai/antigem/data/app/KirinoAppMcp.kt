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
 * The headless tools act on the app's own objects (the shared chat view model and the page state
 * MainActivity publishes to [JarvisController.screen]), so they work while the app is in the background:
 * where the app is, switching pages, opening a settings page and reading app state.
 * Live UI tools (snapshot, element refs, taps, typing, input lock) come in a later phase.
 * Served by AndroidLocalBridgeServer at /app, and included in the aggregated Kirino Ultra Max endpoint.
 */
object KirinoAppMcp {

    const val INSTRUCTIONS = "Controls the Kirino app itself, headless: read where the app is (app_screen), " +
        "read app state (app_state), switch pages (app_navigate), open a Settings page (app_open_settings), " +
        "and return to the chat page (app_home). Call these directly by name. " +
        "The app must be running on this phone; nothing here touches other apps (that is android_automation_mcp)."

    /** The pages MainActivity can show; the same names jarvis_open_screen accepts. */
    private val PAGES = listOf("chat", "ide", "terminal", "browser", "notes", "files", "run", "teams", "network")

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

    fun tools(): JSONArray = JSONArray().apply {
        put(tool("app_screen",
            "Where the app is: the visible page, plus any page or Settings section requested but not shown yet."))
        put(tool("app_state",
            "App-wide state: theme, the chat on screen, whether an answer is streaming, the enabled agents."))
        put(tool("app_navigate",
            "Switch the app to a page. The user sees the page change.",
            listOf("page"), "page" to prop("string", "The page to show", PAGES)))
        put(tool("app_open_settings",
            "Open a Settings page. Goes back to the chat page first, then opens it.",
            listOf("section"),
            "section" to prop("string", "Section name, e.g. jarvis, appearance, mcp, themes, terminal, commands, github, agents")))
        put(tool("app_home",
            "Drop any pending page or Settings request and show the chat page."))
    }

    fun call(context: Context, name: String, args: JSONObject): JSONObject {
        val vm = ChatViewModelHolder.get(context.applicationContext as Application)
        return when (name) {
            "app_screen" -> screen(vm)
            "app_state" -> state(vm)
            "app_navigate" -> navigate(context, vm, args)
            "app_open_settings" -> openSettings(vm, args)
            "app_home" -> home(vm)
            else -> error("Unknown app tool \"$name\".")
        }
    }

    private fun screen(vm: ChatViewModel) = json(JSONObject().apply {
        put("page", JarvisController.screen.value)
        vm.requestedViewMode.value?.let { put("pending_page", it) }
        vm.requestedSettingsSection.value?.let { put("pending_settings", it) }
    })

    private fun state(vm: ChatViewModel) = json(JSONObject().apply {
        put("page", JarvisController.screen.value)
        put("theme", vm.themeMode.value)
        put("streaming", vm.isStreaming.value)
        put("agents", JSONArray().apply { vm.enabledAgents.value.forEach { put(it.name.lowercase()) } })
        val chat = vm.currentConversation.value
        put("chat", if (chat == null) JSONObject.NULL else JSONObject().apply {
            put("id", chat.id)
            put("title", chat.title)
            put("agent", chat.agent.name.lowercase())
            put("running", chat.isRunning)
        })
    })

    private fun navigate(context: Context, vm: ChatViewModel, args: JSONObject): JSONObject {
        val page = args.optString("page").trim().lowercase()
        if (page !in PAGES) return error("Unknown page \"$page\". Pages: ${PAGES.joinToString()}.")
        if (page == "network" && !NetcapFeature.isActive(context)) {
            return error("The Network page needs the Network Interceptor, which is not active.")
        }
        // a Settings page asked for earlier must not open later, when the app returns to chat
        vm.consumeRequestedSettingsSection()
        vm.requestViewMode(page.uppercase())
        return text("Asked the app to show the $page page.")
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
        return text("Opened Settings → ${section.title}.")
    }

    private fun home(vm: ChatViewModel): JSONObject {
        vm.consumeRequestedSettingsSection()
        vm.consumeRequestedViewMode()
        vm.requestViewMode("CHAT")
        return text("Cleared pending page requests and asked for the chat page.")
    }

    private fun json(o: JSONObject) = text(o.toString(2))
    private fun text(message: String) = JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))
    private fun error(message: String) = text(message).put("isError", true)
}
