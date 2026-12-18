package ai.antigem.data.app

import android.app.Application
import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.Window
import ai.antigem.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import ai.antigem.data.jarvis.JarvisController
import ai.antigem.domain.model.AgentKind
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
 * The live tools (app_ui_*) work the screen itself: a snapshot of the window, taps and swipes at its pixels, and
 * the keys (back, home, enter). They need the app in front and a window to copy, and they fail with a reason
 * instead of pretending when it has none.
 * Served by AndroidLocalBridgeServer at /app, and included in the aggregated Kirino Ultra Max endpoint.
 */
object KirinoAppMcp {

    const val INSTRUCTIONS = "Controls the Kirino app itself, headless: read where the app is (app_screen), " +
        "read app state (app_state), switch pages (app_navigate), open a Settings page (app_open_settings), " +
        "go back one level (app_back), wait for a page to show (app_wait), and return to the chat page (app_home). " +
        "Each call reports what the app shows after it, and whether the change landed yet. Call these directly by name. " +
        "app_ui_snapshot, app_ui_tap, app_ui_swipe and app_ui_key work the screen itself: coordinates are the " +
        "snapshot's pixels, and they need the app in front. " +
        "The app must be running on this phone; nothing here touches other apps."

    /** The pages MainActivity can show; the same names jarvis_open_screen accepts. */
    private val PAGES = listOf("chat", "ide", "terminal", "browser", "notes", "files", "run", "teams")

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

    fun tools(): JSONArray = ai.antigem.data.remote.KirinoMcpAccess.annotate(JSONArray().apply {
        put(tool("app_screen",
            "Where the app is: the visible page, the Settings page the dialog shows, whether its window is in front, " +
                "whether the page overview covers it, plus any page or Settings section requested but not shown yet.",
            emptyList(), "surface" to prop("string", "main (default) or floating")))
        put(tool("app_state",
            "App-wide state: page, theme, whether an answer is streaming, the enabled agents, the chat on screen, " +
                "whether Settings is the page, the overview, and the window in front.",
            emptyList(), "surface" to prop("string", "main (default) or floating")))
        put(tool("app_navigate",
            "Switch the app to a page, then report whether the page is showing. The user sees the change.",
            listOf("page"), "page" to prop("string", "The page to show", PAGES), "wait_ms" to waitProp,
            "surface" to prop("string", "main (default) or floating")))
        put(tool("app_open_settings",
            "Open a Settings page, then report whether it is showing. Goes back to the chat page first, then opens it " +
                "as a page or over the chat.",
            listOf("section"),
            "section" to prop("string", "Section name, e.g. jarvis, appearance, mcp, themes, terminal, commands, github, agents"),
            "wait_ms" to waitProp, "surface" to prop("string", "main (default) or floating")))
        put(tool("app_back",
            "Go back one level, the same step the Back button takes: close the page overview, else step back inside " +
                "Settings, else leave the page for the one before it or the chat page.",
            emptyList(), "wait_ms" to waitProp, "surface" to prop("string", "main (default) or floating")))
        put(tool("app_wait",
            "Wait until a page, a Settings page, or both are the ones showing, then report whether they are. Use it " +
                "after the app was asked to move elsewhere, or when the page is not known yet.",
            emptyList(),
            "page" to prop("string", "The page to wait for", PAGES + "settings"),
            "section" to prop("string", "The Settings page to wait for, e.g. appearance, mcp, terminal"),
            "timeout_ms" to prop("number", "How long to wait, in ms (default 2000, at most 10000)."),
            "surface" to prop("string", "main (default) or floating")))
        put(tool("app_home",
            "Drop any pending page or Settings request and show the chat page, then report whether it is showing.",
            emptyList(), "surface" to prop("string", "main (default) or floating")))
        put(tool("app_ui_snapshot",
            "A picture of the app's screen now, plus its size, density, the page and the elements (nodes with text, " +
                "role and a ref). Coordinates for app_ui_tap and app_ui_swipe are this picture's pixels. Fails " +
                "when the app has no window on screen.",
            emptyList(),
            "max_width" to prop("number", "Widest the picture may be (default 1000, 320 to 2000); it is scaled to fit.")))
        put(tool("app_ui_tap",
            "Tap the app's screen at a pixel of the last snapshot. The user sees the tap.",
            listOf("x", "y"),
            "x" to prop("number", "The pixel's x in the last snapshot"),
            "y" to prop("number", "The pixel's y in the last snapshot")))
        put(tool("app_ui_swipe",
            "Swipe across the app's screen, in the last snapshot's pixels (a scroll, a drawer). The user sees it.",
            listOf("x1", "y1", "x2", "y2"),
            "x1" to prop("number", "Start x"), "y1" to prop("number", "Start y"),
            "x2" to prop("number", "End x"), "y2" to prop("number", "End y"),
            "ms" to prop("number", "How long the swipe takes (default 300, 50 to 2000)")))
        put(tool("app_ui_key",
            "Press one key on the app: back (the Back button), enter, or home (leaves for the home screen).",
            listOf("key"), "key" to prop("string", "back, enter or home")))
        put(tool("app_toast",
            "Show a short message to the user inside the app. It is visible by design; nothing else happens.",
            listOf("text"), "text" to prop("string", "What to show, one short line")))
        put(tool("app_command",
            "Run one app action by name: new_chat (value: agent, optional), new_chat_agent (the agent new chats " +
                "start on). The user sees the result. A chat's model is chat_model's job, by id.",
            listOf("name"),
            "name" to prop("string", "new_chat or new_chat_agent"),
            "value" to prop("string", "The agent for the command")))
        put(tool("app_ui_type",
            "Type into the field the user is in: the text goes in through paste (so emoji and other scripts " +
                "survive), and a field that refuses paste gets nothing. The user sees it.",
            listOf("text"), "text" to prop("string", "What to put in the field")))
        put(tool("app_ui_click",
            "Tap at a pixel of the last snapshot, then report whether the page changed (the button's own action, " +
                "not what the tap looked like).",
            listOf("x", "y"),
            "x" to prop("number", "The pixel's x in the last snapshot"),
            "y" to prop("number", "The pixel's y in the last snapshot")))
        put(tool("app_ui_wait",
            "Wait for the app to move: a page change (default), or the picture itself changing (a dialog, a menu).",
            emptyList(),
            "for" to prop("string", "page (default) or screen (the picture changing)"),
            "timeout_ms" to prop("number", "How long to wait (default 3000, at most 10000)")))
    })

    suspend fun call(context: Context, name: String, args: JSONObject): JSONObject {
        val vm = ChatViewModelHolder.get(context.applicationContext as Application)
        return when (name) {
            "app_screen" -> json(screen(surfaceVm(surfaceOf(args), vm)))
            "app_state" -> json(state(surfaceVm(surfaceOf(args), vm)))
            "app_navigate" -> navigate(vm, args)
            "app_open_settings" -> openSettings(vm, args)
            "app_back" -> back(vm, args)
            "app_wait" -> waitFor(vm, args)
            "app_home" -> home(vm, args)
            "app_ui_snapshot" -> snapshot(vm, args)
            "app_ui_tap" -> tap(vm, args)
            "app_ui_swipe" -> swipe(vm, args)
            "app_ui_key" -> key(vm, args)
            "app_ui_type" -> type(vm, args)
            "app_ui_click" -> click(vm, args)
            "app_ui_wait" -> waitForUi(vm, args)
            "app_toast" -> toast(args)
            "app_command" -> command(vm, args)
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
        put("floating_page", AppUiState.floatingPage.value)
        vm.requestedViewMode.value?.let { put("pending_page", it) }
        vm.requestedSettingsSection.value?.let { put("pending_settings", it) }
        vm.requestedViewModeFloating.value?.let { put("pending_page_floating", it) }
        vm.requestedSettingsSectionFloating.value?.let { put("pending_settings_floating", it) }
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

    private fun surfaceOf(args: JSONObject): ChatViewModel.Surface =
        if (args.optString("surface").trim().lowercase() == "floating") ChatViewModel.Surface.FLOATING
        else ChatViewModel.Surface.MAIN

    private fun surfaceName(surface: ChatViewModel.Surface) =
        if (surface == ChatViewModel.Surface.FLOATING) "floating" else "main"

    /** The view model of the window a request names (the floating window has its own since W4-A). */
    private fun surfaceVm(surface: ChatViewModel.Surface, main: ChatViewModel): ChatViewModel =
        if (surface == ChatViewModel.Surface.FLOATING) ChatViewModelHolder.peekFloating() ?: main else main

    /** The page a window shows (the floating one publishes its own). */
    private fun shownPage(surface: ChatViewModel.Surface): String =
        if (surface == ChatViewModel.Surface.FLOATING) AppUiState.floatingPage.value else JarvisController.screen.value

    private fun pendingMode(vm: ChatViewModel, surface: ChatViewModel.Surface): String? =
        if (surface == ChatViewModel.Surface.FLOATING) vm.requestedViewModeFloating.value else vm.requestedViewMode.value

    private fun pendingSettings(vm: ChatViewModel, surface: ChatViewModel.Surface): String? =
        if (surface == ChatViewModel.Surface.FLOATING) vm.requestedSettingsSectionFloating.value else vm.requestedSettingsSection.value

    private fun navigate(vm: ChatViewModel, args: JSONObject): JSONObject {
        val page = args.optString("page").trim().lowercase()
        if (page !in PAGES) return error("Unknown page \"$page\". Pages: ${PAGES.joinToString()}.")
        val surface = surfaceOf(args)
        val target = surfaceVm(surface, vm)
        // a Settings page asked for earlier must not open later, when the window returns to chat
        target.consumeRequestedSettingsSection(surface)
        target.requestViewMode(page.uppercase(), surface)
        val waited = await(waitMs(args)) { shownPage(surface) == page }
        return json(screen(vm).apply {
            put("requested", page)
            put("surface", surfaceName(surface))
            put("shown", shownPage(surface) == page)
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
        val surface = surfaceOf(args)
        val targetVm = surfaceVm(surface, vm)
        targetVm.requestViewMode("CHAT", surface)
        targetVm.requestSettingsSection(section.name, surface)
        // the dialog takes the request and publishes the page it shows: Settings as its own page, or over the chat
        val target = section.name.lowercase()
        val waited = await(waitMs(args)) { AppUiState.settingsSection.value != null }
        val open = AppUiState.settingsSection.value
        return json(screen(vm).apply {
            put("requested", target)
            put("surface", surfaceName(surface))
            put("shown", open == target)
            put("opened", open != null || pendingSettings(targetVm, surface) == null)
            put("waited_ms", waited)
        })
    }

    private fun back(vm: ChatViewModel, args: JSONObject): JSONObject {
        val surface = surfaceOf(args)
        val target = surfaceVm(surface, vm)
        val before = screen(vm)
        target.requestBack(surface)
        // the window takes the step on the UI thread and resets the counter
        val counter = if (surface == ChatViewModel.Surface.FLOATING) target.requestedBackFloating else target.requestedBack
        val waited = await(waitMs(args)) { counter.value == 0 }
        val after = screen(vm)
        return json(after.apply {
            put("surface", surfaceName(surface))
            put("handled", counter.value == 0)
            put("popped", !sameStep(before, after))
            put("waited_ms", waited)
        })
    }

    /** Two screen reads that show the same level: the page, the overview, and what is still pending. */
    private fun sameStep(a: JSONObject, b: JSONObject) =
        a.optString("page") == b.optString("page") &&
            a.optString("floating_page") == b.optString("floating_page") &&
            a.optBoolean("overview_open") == b.optBoolean("overview_open") &&
            a.optString("settings_section") == b.optString("settings_section") &&
            a.optString("pending_settings") == b.optString("pending_settings") &&
            a.optString("pending_page") == b.optString("pending_page") &&
            a.optString("pending_settings_floating") == b.optString("pending_settings_floating") &&
            a.optString("pending_page_floating") == b.optString("pending_page_floating")

    private fun waitFor(vm: ChatViewModel, args: JSONObject): JSONObject {
        val page = args.optString("page").trim().lowercase()
        val section = args.optString("section").trim().lowercase().replace(' ', '_')
        if (page.isBlank() && section.isBlank()) return error("Pass page, section, or both.")
        if (page.isNotBlank() && page !in PAGES && page != "settings") {
            return error("Unknown page \"$page\". Pages: ${(PAGES + "settings").joinToString()}.")
        }
        val timeout = args.optLong("timeout_ms", 2_000L).coerceIn(0L, 10_000L)
        val surface = surfaceOf(args)
        val pageShows = { page.isBlank() || shownPage(surface) == page }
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
        val surface = surfaceOf(args)
        val target = surfaceVm(surface, vm)
        target.consumeRequestedSettingsSection(surface)
        target.consumeRequestedViewMode(surface)
        target.requestViewMode("CHAT", surface)
        val waited = await(waitMs(args)) { pendingMode(target, surface) == null && shownPage(surface) == "chat" }
        return json(screen(vm).apply {
            put("requested", "chat")
            put("surface", surfaceName(surface))
            put("shown", shownPage(surface) == "chat")
            put("waited_ms", waited)
        })
    }

    // ---------------- live UI (app_ui_*)

    /** The snapshot's size and the window's, so a pixel of the picture is mapped onto the screen. */
    @Volatile private var shotWidth = 0
    @Volatile private var shotHeight = 0
    @Volatile private var screenWidth = 0
    @Volatile private var screenHeight = 0

    /** The app's window while it is in front: live tools act on what the user sees. */
    private fun frontActivity(): MainActivity? = MainActivity.currentInstance?.takeIf { AppUiState.foreground.value }

    private suspend fun capture(window: Window, maxWidth: Int, remember: Boolean = true): Bitmap? = withContext(Dispatchers.Main) {
        val decor = window.peekDecorView() ?: return@withContext null
        if (!decor.isAttachedToWindow || decor.width <= 0 || decor.height <= 0) return@withContext null
        val full = try {
            Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        } catch (e: OutOfMemoryError) {
            return@withContext null
        }
        val code = suspendCancellableCoroutine<Int> { cont ->
            PixelCopy.request(window, full, { cont.resume(it) }, Handler(Looper.getMainLooper()))
        }
        if (code != PixelCopy.SUCCESS) return@withContext null
        if (remember) {
            screenWidth = full.width
            screenHeight = full.height
        }
        val small = if (full.width <= maxWidth) full else Bitmap.createScaledBitmap(
            full, maxWidth, (full.height.toLong() * maxWidth / full.width).toInt().coerceAtLeast(1), true
        )
        if (remember) {
            shotWidth = small.width
            shotHeight = small.height
        }
        small
    }

    private suspend fun snapshot(vm: ChatViewModel, args: JSONObject): JSONObject {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) {
            return error("A screen copy needs Android 8 or newer.")
        }
        val activity = frontActivity() ?: return error("The app is not in front. Open it, or use app_state to see where it is.")
        val maxWidth = args.optInt("max_width", 1_000).coerceIn(320, 2_000)
        val bitmap = capture(activity.window, maxWidth)
            ?: return error("Nothing to copy: the app has no window on screen (the phone may be locked or the screen off).")
        val bytes = ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        }
        // the elements of the same window, for clicks by ref (they need the accessibility service)
        val info = JSONObject().apply {
            put("image_width", shotWidth)
            put("image_height", shotHeight)
            put("screen_width", screenWidth)
            put("screen_height", screenHeight)
            put("page", JarvisController.screen.value)
            put("png_kb", bytes.size / 1024)
            put("note", "app_ui_tap and app_ui_swipe take this picture's pixels.")
        }
        return JSONObject().put("content", JSONArray().apply {
            put(JSONObject().put("type", "image").put("data", Base64.encodeToString(bytes, Base64.NO_WRAP)).put("mimeType", "image/png"))
            put(JSONObject().put("type", "text").put("text", info.toString(2)))
        })
    }

    /** A pixel of the last snapshot as a pixel of the window now. */
    private fun point(x: Double, y: Double, activity: MainActivity): Pair<Float, Float>? {
        if (shotWidth <= 0 || shotHeight <= 0) return null
        val decor = activity.window.peekDecorView() ?: return null
        val sx = decor.width.toDouble() / shotWidth
        val sy = decor.height.toDouble() / shotHeight
        return Pair((x * sx).toFloat().coerceIn(0f, decor.width.toFloat()), (y * sy).toFloat().coerceIn(0f, decor.height.toFloat()))
    }

    private suspend fun tap(vm: ChatViewModel, args: JSONObject): JSONObject {
        val activity = frontActivity() ?: return error("The app is not in front. Open it first.")
        val at = point(args.optDouble("x", -1.0), args.optDouble("y", -1.0), activity)
            ?: return error("No snapshot yet. Call app_ui_snapshot first: taps use its pixels.")
        return json(touch(activity) { now ->
            listOf(
                MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, at.first, at.second, 0),
                MotionEvent.obtain(now, now + 40, MotionEvent.ACTION_UP, at.first, at.second, 0)
            )
        }.apply {
            put("tapped", JSONObject().put("x", at.first).put("y", at.second))
            put("page", JarvisController.screen.value)
        })
    }

    private suspend fun swipe(vm: ChatViewModel, args: JSONObject): JSONObject {
        val activity = frontActivity() ?: return error("The app is not in front. Open it first.")
        val from = point(args.optDouble("x1", -1.0), args.optDouble("y1", -1.0), activity)
            ?: return error("No snapshot yet. Call app_ui_snapshot first: swipes use its pixels.")
        val to = point(args.optDouble("x2", -1.0), args.optDouble("y2", -1.0), activity)
            ?: return error("No snapshot yet. Call app_ui_snapshot first: swipes use its pixels.")
        val ms = args.optInt("ms", 300).coerceIn(50, 2_000)
        return json(touch(activity) { now ->
            val events = mutableListOf(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, from.first, from.second, 0))
            val steps = 12
            for (i in 1..steps) {
                val f = i.toFloat() / steps
                events += MotionEvent.obtain(now, now + (ms.toLong() * i / steps), MotionEvent.ACTION_MOVE,
                    from.first + (to.first - from.first) * f, from.second + (to.second - from.second) * f, 0)
            }
            events += MotionEvent.obtain(now, now + ms, MotionEvent.ACTION_UP, to.first, to.second, 0)
            events
        }.apply {
            put("swiped", JSONObject().put("from_x", from.first).put("from_y", from.second)
                .put("to_x", to.first).put("to_y", to.second).put("ms", ms))
            put("page", JarvisController.screen.value)
        })
    }

    /** Sends the touches on the main thread and drops them after. */
    private suspend fun touch(activity: MainActivity, build: (Long) -> List<MotionEvent>): JSONObject = withContext(Dispatchers.Main) {
        val decor = activity.window.peekDecorView()
        val now = SystemClock.uptimeMillis()
        if (decor == null || !decor.isAttachedToWindow) return@withContext JSONObject().put("sent", false)
        val events = build(now)
        events.forEach { decor.dispatchTouchEvent(it) }
        events.forEach { it.recycle() }
        JSONObject().put("sent", true)
    }

    private suspend fun key(vm: ChatViewModel, args: JSONObject): JSONObject {
        val name = args.optString("key").trim().lowercase()
        if (name !in listOf("back", "enter", "home")) return error("Pass key: back, enter or home.")
        val activity = frontActivity() ?: return error("The app is not in front. Open it first.")
        when (name) {
            "back" -> withContext(Dispatchers.Main) { activity.onBackPressedDispatcher.onBackPressed() }
            "enter" -> withContext(Dispatchers.Main) {
                val decor = activity.window.peekDecorView()
                val now = SystemClock.uptimeMillis()
                decor?.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0))
                decor?.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0))
            }
            "home" -> withContext(Dispatchers.Main) {
                activity.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        return json(screen(vm).apply { put("pressed", name) })
    }

    /** The agent an argument names (null: no agent goes by that name). */
    private fun agentKind(raw: String): AgentKind? = when (raw.trim().lowercase()) {
        "agy", "antigravity" -> AgentKind.AGY
        "claude" -> AgentKind.CLAUDE
        "opencode" -> AgentKind.OPENCODE
        "codex" -> AgentKind.CODEX
        "dsh", "deepseek", "deepseek harness" -> AgentKind.DSH
        "fx" -> AgentKind.FX
        "local" -> AgentKind.LOCAL
        else -> null
    }

    private suspend fun toast(args: JSONObject): JSONObject {
        val text = args.optString("text").trim()
        if (text.isBlank()) return error("Pass text: one short line.")
        withContext(Dispatchers.Main) {
            ai.antigem.ui.components.AppToastHelper.showToast(text, ai.antigem.ui.components.ChatToastType.INFO)
        }
        return json(JSONObject().put("shown", true).put("text", text))
    }

    /** One app action, by name, on the app's own objects. Each one reports what it did, not what it tried. */
    private suspend fun command(vm: ChatViewModel, args: JSONObject): JSONObject {
        val name = args.optString("name").trim().lowercase().replace(' ', '_')
        val value = args.optString("value").trim()
        return when (name) {
            "new_chat" -> {
                val agent = if (value.isBlank()) null else agentKind(value)
                    ?: return error("Unknown agent \"$value\". Agents: agy, claude, opencode, codex, dsh, fx, local.")
                if (agent != null && agent !in vm.enabledAgents.value) {
                    return error("Agent ${agent.name.lowercase()} is not enabled. Enabled: ${vm.enabledAgents.value.joinToString { it.name.lowercase() }}")
                }
                val before = vm.currentConversation.value?.id
                if (agent == null) vm.startNewChat() else vm.startNewChat(agent)
                await(1_000) { vm.currentConversation.value?.id != before }
                val chat = vm.currentConversation.value
                json(screen(vm).apply {
                    put("command", "new_chat")
                    put("applied", chat != null && chat.id != before)
                    chat?.let { put("chat", JSONObject().put("id", it.id).put("agent", it.agent.name.lowercase())) }
                })
            }
            "new_chat_agent", "agent" -> {
                val agent = agentKind(value) ?: return error("Pass value: agy, claude, opencode, codex, dsh, fx or local.")
                if (agent !in vm.enabledAgents.value) {
                    return error("Agent ${agent.name.lowercase()} is not enabled. Enabled: ${vm.enabledAgents.value.joinToString { it.name.lowercase() }}")
                }
                val before = vm.currentConversation.value?.id
                // the choice is always saved; a fresh chat that is open is restarted on that agent too
                vm.setNewChatAgent(agent)
                val started = vm.currentConversation.value?.id != before
                json(screen(vm).apply {
                    put("command", "new_chat_agent")
                    put("applied", true)
                    put("agent", agent.name.lowercase())
                    put("started_chat", started)
                    if (!started) put("note", "New chats start on that agent; the chat on screen stays as it is.")
                })
            }
            else -> error("Unknown command \"$name\". Commands: new_chat, new_chat_agent.")
        }
    }

    private suspend fun type(vm: ChatViewModel, args: JSONObject): JSONObject {
        val activity = frontActivity() ?: return error("The app is not in front. Open it first.")
        val text = args.optString("text")
        if (text.isEmpty()) return error("Pass text: what to put in the field.")
        val context = activity.applicationContext
        withContext(Dispatchers.Main) {
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            runCatching { clipboard?.setPrimaryClip(ClipData.newPlainText("kirino", text)) }
            val decor = activity.window.peekDecorView()
            if (decor != null && decor.isAttachedToWindow) {
                val now = SystemClock.uptimeMillis()
                val meta = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
                decor.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_V, 0, meta))
                decor.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_V, 0, meta))
            }
        }
        return json(screen(vm).apply {
            put("typed", true)
            put("chars", text.length)
            put("note", "Pasted into the field the user is in; a field that refuses paste stays empty.")
        })
    }

    private suspend fun click(vm: ChatViewModel, args: JSONObject): JSONObject {
        val activity = frontActivity() ?: return error("The app is not in front. Open it first.")
        val at = point(args.optDouble("x", -1.0), args.optDouble("y", -1.0), activity)
            ?: return error("No snapshot yet. Call app_ui_snapshot first: clicks use its pixels.")
        val before = JarvisController.screen.value
        val sent = touch(activity) { now ->
            listOf(
                MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, at.first, at.second, 0),
                MotionEvent.obtain(now, now + 40, MotionEvent.ACTION_UP, at.first, at.second, 0)
            )
        }
        delay(350)
        val after = JarvisController.screen.value
        return json(sent.apply {
            put("clicked", JSONObject().put("x", at.first).put("y", at.second))
            put("page_before", before)
            put("page", after)
            put("page_changed", before != after)
        })
    }

    /** A small copy of the picture for a before and after comparison (it does not move the tap mapping). */
    private suspend fun shotBitmap(activity: MainActivity, maxWidth: Int): Bitmap? =
        capture(activity.window, maxWidth, remember = false)

    /**
     * Whether two pictures differ by more than a blinking cursor: about 1 in 25 sampled pixels. A text field's
     * cursor, a caret and one frame of ink are below that; a dialog, a menu or a page change is far above it.
     */
    private fun differs(before: Bitmap, after: Bitmap): Boolean {
        if (before.width != after.width || before.height != after.height) return true
        val step = 4
        var different = 0
        var total = 0
        for (y in 0 until before.height step step) {
            for (x in 0 until before.width step step) {
                total++
                if (before.getPixel(x, y) != after.getPixel(x, y)) different++
            }
        }
        return total == 0 || different.toLong() * 100 >= total.toLong() * 4
    }

    /** Waits for a page change or for the picture to change, off the UI thread. Reports what it saw. */
    private suspend fun waitForUi(vm: ChatViewModel, args: JSONObject): JSONObject {
        val what = args.optString("for", "page").trim().lowercase()
        if (what !in listOf("page", "screen")) return error("Pass for: page or screen.")
        val timeout = args.optLong("timeout_ms", 3_000L).coerceIn(0L, 10_000L)
        val activity = frontActivity() ?: return error("The app is not in front. Open it first.")
        val started = System.currentTimeMillis()
        val startPage = JarvisController.screen.value
        val baseline = if (what == "screen") {
            shotBitmap(activity, 240) ?: return error("Nothing to compare: the app has no window on screen.")
        } else {
            null
        }
        var changed = false
        while (System.currentTimeMillis() - started < timeout) {
            if (what == "page") {
                if (JarvisController.screen.value != startPage) { changed = true; break }
            } else {
                val now = shotBitmap(activity, 240)
                if (now != null && baseline != null && differs(baseline, now)) { changed = true; break }
            }
            delay(250)
        }
        return json(screen(vm).apply {
            put("for", what)
            put("changed", changed)
            put("waited_ms", System.currentTimeMillis() - started)
        })
    }

    private fun json(o: JSONObject) = text(o.toString(2))
    private fun text(message: String) = JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))
    private fun error(message: String) = text(message).put("isError", true)
}
