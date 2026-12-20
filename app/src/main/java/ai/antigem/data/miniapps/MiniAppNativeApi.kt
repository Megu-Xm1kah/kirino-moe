package ai.antigem.data.miniapps

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.HapticFeedbackConstants
import ai.antigem.data.clipboard.SafeClipboard
import ai.antigem.data.privatespace.PrivateSpace
import ai.antigem.data.remote.AndroidLocalBridgeServer
import ai.antigem.i18n.L
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/** A row of a native sheet a mini app asked for. */
class MiniAppSheetItem(val id: String, val label: String, val icon: String, val destructive: Boolean)

/** An item of the native media viewer: a file (already permission-checked) or a URL. */
class MiniAppMediaItem(val file: File?, val url: String?, val video: Boolean, val title: String)

/** The background task a page runs: [done] reports its result back to the scheduler. */
interface MiniAppBackgroundRun {
    val runId: String
    fun done(ok: Boolean, error: String)
}

/**
 * What the native API registry may use from the page running it: the app, the page's own stores, and the things
 * only a screen can do (dialogs, pickers, navigation). The page implements it; the registry keeps every argument
 * check and permission decision, so the page itself has no per-API branch.
 */
interface MiniAppApiContext {
    val context: Context
    val app: MiniApp
    val pageId: String
    val isDark: Boolean
    /** sessionStorage of this page: survives reloads, dies with the page (like a browser tab). */
    val session: MutableMap<String, String>
    /** The background task this page runs, if any. */
    val backgroundRun: MiniAppBackgroundRun?
    /** Each MCP server's tools, fetched once per page. */
    val mcpTools: MutableMap<String, JSONArray>

    fun emit(event: String, data: Any?)
    /** [event] to the app's other pages (not this one). */
    fun broadcast(event: String, data: Any?)
    fun permsJson(): JSONObject
    fun log(level: String, message: String)

    fun recentTouch(): Boolean
    fun performHaptic(feedback: Int)
    fun reload()
    fun openDevtools()

    suspend fun requestPermission(name: String): MiniAppPermissions.State
    suspend fun androidPermissions(perms: Array<String>): Boolean
    suspend fun pickFiles(accept: String, multiple: Boolean): List<Uri>
    suspend fun pickFolder(title: String): File?
    suspend fun pickDate(value: String, title: String): String?
    suspend fun pickTime(value: String): String?

    fun toast(text: String, long: Boolean)
    fun setStatusBar(color: String)
    fun push(path: String)
    fun closePage()
    fun closeApp()
    fun showConsole()
    fun startActivity(intent: Intent)
    /** Shares [file] through Android's share sheet. */
    fun shareFile(file: File, type: String)
    /** Opens another mini app (brings it forward when it is already running). */
    fun launchMiniApp(appId: String)

    suspend fun showAlert(title: String, message: String, ok: String)
    suspend fun showConfirm(title: String, message: String, ok: String, cancel: String, destructive: Boolean): Boolean
    suspend fun showPrompt(title: String, message: String, value: String, placeholder: String, ok: String, cancel: String): Any?
    suspend fun showSheet(title: String, items: List<MiniAppSheetItem>): Any?
    suspend fun showMediaViewer(items: List<MiniAppMediaItem>, index: Int): Int?
    suspend fun showMcpCall(server: String, tool: String, description: String, args: String): Any?
    suspend fun typedConfirm(name: String): Boolean

    fun pushPermissions() = emit("perms", permsJson())
}

/**
 * The native API behind the page's `__antigemNative` bridge (the SDK's `AntiGem.*`): one registry of
 * name -> suspend handler that also parses the arguments. The page only checks the origin, parses the
 * envelope ({i, m, p}) and forwards here, so adding an API touches this file and the SDK only.
 */
private typealias NativeApiHandler = suspend (MiniAppApiContext, JSONObject) -> Any?

object MiniAppNativeApi {
    private val handlers = LinkedHashMap<String, NativeApiHandler>()

    /** Every method name the registry answers, in registration order. */
    val methods: List<String> get() = handlers.keys.toList()

    private fun register(vararg names: String, handler: NativeApiHandler) {
        for (name in names) handlers[name] = handler
    }

    /** Runs [method] for [c]; the argument checks and permission decisions are each handler's own. */
    suspend fun call(c: MiniAppApiContext, method: String, p: JSONObject): Any? {
        val handler = handlers[method] ?: throw MiniAppError("NotSupportedError", "Unknown method $method")
        return handler(c, p)
    }

    init {
        // ---- storage
        register("kv") { c, p -> kv(c, p); null }
        register("idb.exec") { c, p ->
            suspendCancellableCoroutine<JSONObject> { cont ->
                MiniAppRuntime.state(c.context, c.app.id).idb.exec(c.pageId, p) { r -> if (cont.isActive) cont.resumeWith(r) }
            }
        }
        // ---- network
        register("net.fetch") { c, p ->
            suspendCancellableCoroutine<Any?> { cont -> MiniAppNet.fetch(c.context, c.app, c.pageId, p) { r -> if (cont.isActive) cont.resumeWith(r) } }
        }
        register("net.abort") { _, p -> MiniAppNet.abort(p.optString("rid")); null }
        register("net.drop") { _, p -> MiniAppNet.cancelStream(p.optString("sid")); null }
        register("ws.open") { c, p -> MiniAppNet.wsOpen(c.context, c.app, c.pageId, p) { c.emit("ws", it) }; null }
        register("ws.send") { c, p -> MiniAppNet.wsSend(c.pageId, p); null }
        register("ws.close") { c, p -> MiniAppNet.wsClose(c.pageId, p); null }
        // ---- files
        for (m in listOf("fs.read", "fs.write", "fs.list", "fs.stat", "fs.exists", "fs.mkdir", "fs.delete", "fs.move")) {
            register(m) { c, p -> withContext(Dispatchers.IO) { MiniAppFs.call(c.context, c.app, m, p) } }
        }
        register("fs.pickFolder") { c, _ -> pickFolder(c) }
        register("fs.folders") { c, _ -> withContext(Dispatchers.IO) { MiniAppFs.folders(c.context, c.app) } }
        register("fs.forgetFolder") { c, p ->
            MiniAppPermissions.removePickedFolder(c.context, c.app, p.optString("path").ifBlank { null })
            c.pushPermissions()
            null
        }
        register("fs.pick") { c, p ->
            val uris = c.pickFiles(p.optString("accept").ifBlank { "*/*" }, p.optBoolean("multiple"))
            withContext(Dispatchers.IO) { MiniAppFs.importUris(c.context, c.app, uris) }
        }
        // ---- permissions
        register("perm.all") { c, _ -> c.permsJson() }
        register("perm.request") { c, p -> c.requestPermission(p.optString("name")).js }
        // ---- native UI
        register("ui.toast") { c, p -> c.toast(p.optString("text"), p.optBoolean("long")); null }
        register("ui.alert") { c, p -> c.showAlert(p.optString("title"), p.optString("message"), p.optString("ok").ifBlank { "OK" }); null }
        register("ui.confirm") { c, p ->
            c.showConfirm(p.optString("title"), p.optString("message"), p.optString("ok").ifBlank { "OK" }, p.optString("cancel").ifBlank { L.common.cancel }, p.optBoolean("destructive"))
        }
        register("ui.prompt") { c, p ->
            c.showPrompt(p.optString("title"), p.optString("message"), p.optString("value"), p.optString("placeholder"), p.optString("ok").ifBlank { "OK" }, p.optString("cancel").ifBlank { L.common.cancel }) ?: JSONObject.NULL
        }
        register("ui.sheet") { c, p ->
            val items = p.optJSONArray("items")?.let { a ->
                (0 until a.length()).mapNotNull { a.optJSONObject(it) }
                    .map { MiniAppSheetItem(it.optString("id"), it.optString("label"), it.optString("icon"), it.optBoolean("destructive")) }
            }.orEmpty()
            c.showSheet(p.optString("title"), items) ?: JSONObject.NULL
        }
        register("ui.date") { c, p -> c.pickDate(p.optString("value"), p.optString("title")) ?: JSONObject.NULL }
        register("ui.time") { c, p -> c.pickTime(p.optString("value")) ?: JSONObject.NULL }
        register("intent.send") { c, p -> sendIntent(c, p) }
        register("device.status") { c, _ -> JSONObject().put("network", MiniAppDeviceStatus.network(c.context)).put("battery", MiniAppDeviceStatus.battery(c.context)) }
        register("ui.viewMedia") { c, p ->
            val items = withContext(Dispatchers.IO) { mediaItems(c, p.optJSONArray("items") ?: throw MiniAppError("TypeError", "\"items\" is required")) }
            if (items.isEmpty()) throw MiniAppError("TypeError", "Nothing to show")
            JSONObject().put("index", c.showMediaViewer(items, p.optInt("index")) ?: 0)
        }
        register("ui.statusBar") { c, p -> c.setStatusBar(p.optString("color")); null }
        // ---- device
        register("device.haptic") { c, p -> haptic(c, p.optString("kind")); null }
        register("device.share") { c, p -> share(c, p); null }
        register("device.copy") { c, p ->
            // only right after a tap, or with the clipboard permission: a page or background task that fills the
            // clipboard on its own can plant a command the user pastes into the terminal later
            if (!c.recentTouch() && MiniAppPermissions.state(c.context, c.app, "clipboard") != MiniAppPermissions.State.GRANTED) {
                throw MiniAppError("NotAllowedError", "device.copy needs a tap by the user right before it (or the clipboard permission)")
            }
            // too big for the clipboard: the user sees the error and the page's promise is rejected
            if (!SafeClipboard.copy(c.context, c.app.name, p.optString("text"))) {
                throw MiniAppError("DataError", "device.copy: the text could not be copied (at most ${SafeClipboard.MAX_CHARS} characters)")
            }
            null
        }
        register("device.paste") { c, _ ->
            MiniAppPermissions.require(c.context, c.app, "clipboard")
            // a secret copied from Private Space is never handed to a mini app
            clipboard(c.context).primaryClip?.takeIf { it.itemCount > 0 && !PrivateSpace.isPrivateClip(it.description) }
                ?.getItemAt(0)?.coerceToText(c.context)?.toString().orEmpty()
        }
        register("device.openUrl") { c, p -> openUrl(c, p.optString("url")); null }
        register("device.info") { c, _ ->
            JSONObject().put("manufacturer", Build.MANUFACTURER).put("model", Build.MODEL).put("android", Build.VERSION.RELEASE)
                .put("sdk", Build.VERSION.SDK_INT).put("dark", c.isDark).put("locale", Locale.getDefault().toLanguageTag())
        }
        // ---- notifications
        register("notify.show") { c, p -> MiniAppPermissions.require(c.context, c.app, "notifications"); withContext(Dispatchers.IO) { MiniAppNotify.show(c.context, c.app, p) } }
        register("notify.channel") { c, p -> MiniAppPermissions.require(c.context, c.app, "notifications"); withContext(Dispatchers.IO) { MiniAppNotify.createChannel(c.context, c.app, p) } }
        register("notify.deleteChannel") { c, p -> MiniAppNotify.deleteChannel(c.context, c.app, p.optString("id")); null }
        register("notify.active") { c, _ -> withContext(Dispatchers.IO) { MiniAppNotify.active(c.context, c.app.id) } }
        register("notify.dismiss") { c, p -> MiniAppNotify.cancel(c.context, c.app.id, p.optString("id").ifBlank { null }); null }
        register("notify.schedule") { c, p -> MiniAppPermissions.require(c.context, c.app, "notifications"); withContext(Dispatchers.IO) { MiniAppScheduler.scheduleReminder(c.context, c.app, p) } }
        register("notify.list") { c, _ -> withContext(Dispatchers.IO) { MiniAppScheduler.listReminders(c.context, c.app.id) } }
        register("notify.cancel") { c, p -> withContext(Dispatchers.IO) { MiniAppScheduler.cancelReminder(c.context, c.app.id, p.optString("id").ifBlank { p.optString("tag") }) }; null }
        register("notify.cancelAll") { c, _ -> withContext(Dispatchers.IO) { MiniAppScheduler.cancelReminder(c.context, c.app.id, null) }; null }
        // ---- cookies (the app's own jar; only for hosts it may reach)
        for (m in listOf("cookies.list", "cookies.set", "cookies.import", "cookies.delete", "cookies.clear")) {
            register(m) { c, p -> withContext(Dispatchers.IO) { cookies(c, m, p) } }
        }
        // ---- background tasks
        register("bg.register") { c, p ->
            MiniAppPermissions.require(c.context, c.app, "background")
            withContext(Dispatchers.IO) { MiniAppScheduler.registerTask(c.context, c.app, p.optString("name"), p.optJSONObject("opts") ?: JSONObject()) }
        }
        register("bg.list") { c, _ -> withContext(Dispatchers.IO) { MiniAppScheduler.listTasks(c.context, c.app.id) } }
        register("bg.cancel") { c, p -> withContext(Dispatchers.IO) { MiniAppScheduler.cancelTask(c.context, c.app.id, p.optString("name").ifBlank { null }) }; null }
        register("bg.run") { c, p ->
            MiniAppPermissions.require(c.context, c.app, "background")
            if (c.app.backgroundScript == null) throw MiniAppError("InvalidStateError", "The manifest has no \"background\" script")
            MiniAppScheduler.runNow(c.context, c.app.id, p.optString("name"), "manual")
            null
        }
        register("bg.done") { c, p ->
            c.backgroundRun?.takeIf { p.optString("runId") == it.runId }?.done(p.optBoolean("ok"), p.optString("error"))
            null
        }
        // ---- navigation
        register("nav.push") { c, p -> c.push(p.optString("path")); null }
        register("nav.back") { c, _ -> c.closePage(); null }
        register("nav.close") { c, _ -> c.closeApp(); null }
        // ---- AntiGem MCP tools
        for (m in listOf("mcp.list", "mcp.call")) register(m) { c, p -> mcp(c, m, p) }
        // ---- dev
        register("dev.console") { c, _ -> c.showConsole(); null }
        register("dev.devtools") { c, _ -> c.openDevtools(); null }
        register("app.reload") { c, _ -> c.reload(); null }
    }

    /** ops: [{a: "l" (localStorage) | "s" (AntiGem.storage) | "ss" (sessionStorage), op: set|del|clear, k, v}] */
    private fun kv(c: MiniAppApiContext, p: JSONObject) {
        val ops = p.optJSONArray("ops") ?: return
        val shared = JSONArray()
        for (i in 0 until ops.length()) {
            val o = ops.optJSONObject(i) ?: continue
            val area = o.optString("a")
            if (area == "ss") {
                // same quota as the persistent store: sessionStorage lives in this process's memory
                when (o.optString("op")) {
                    "set" -> {
                        val k = o.optString("k")
                        val v = o.optString("v")
                        val old = c.session[k]
                        val total = c.session.entries.sumOf { it.key.length.toLong() + it.value.length }
                        val next = total - (old?.let { k.length + it.length } ?: 0) + k.length + v.length
                        if (k.length <= MiniAppKv.MAX_KEY_CHARS && v.length <= MiniAppKv.MAX_VALUE_CHARS &&
                            next <= MiniAppKv.MAX_TOTAL_CHARS && (old != null || c.session.size < MiniAppKv.MAX_KEYS)
                        ) c.session[k] = v
                    }
                    "del" -> c.session.remove(o.optString("k"))
                    "clear" -> c.session.clear()
                }
                continue
            }
            val prefix = "$area:"
            shared.put(when (o.optString("op")) {
                "set" -> JSONObject().put("op", "set").put("k", prefix + o.optString("k")).put("v", o.optString("v"))
                "del" -> JSONObject().put("op", "del").put("k", prefix + o.optString("k"))
                else -> JSONObject().put("op", "clear").put("prefix", prefix)
            })
        }
        if (shared.length() == 0) return
        MiniAppRuntime.state(c.context, c.app.id).kv.apply(shared)
        // other pages of this app keep their copies in sync (and fire `storage` events)
        c.broadcast("kv", JSONObject().put("ops", ops))
    }

    /**
     * AntiGem.intent.send: the user picks which app gets it (mini apps that declared they accept it, or Android's
     * own share sheet). A file goes along as a one-day read grant for that file only.
     */
    private suspend fun sendIntent(c: MiniAppApiContext, p: JSONObject): Any? {
        val action = p.optString("action").ifBlank { "share" }.take(40)
        val file = p.optString("path").takeIf { it.isNotBlank() }?.let { path ->
            withContext(Dispatchers.IO) { MiniAppPermissions.resolve(c.context, c.app, path, MiniAppPermissions.Need.READ) }
                .also { if (!it.isFile) throw MiniAppError("NotFoundError", "No such file: $path") }
        }
        val url = p.optString("url").takeIf { it.isNotBlank() }
        val text = p.optString("text").takeIf { it.isNotBlank() }
        val type = p.optString("type").ifBlank { file?.let { MiniAppNet.guessMime(it.name) } ?: if (url != null) "text/uri-list" else "text/plain" }
        val targets = withContext(Dispatchers.IO) { MiniAppIntents.targets(c.context, action, type) }.filter { it.id != c.app.id }
        val android = action in setOf("share", "view", "open") && (file != null || text != null || url != null)
        val items = targets.map { MiniAppSheetItem(it.id, it.name, if (it.signed) "▣" else "◇", false) } +
            (if (android) listOf(MiniAppSheetItem("__android__", L.miniapps.miniApp.otherApps, "📤", false)) else emptyList())
        if (items.isEmpty()) throw MiniAppError("NotFoundError", "No app accepts \"$action\" for $type")
        val title = when (action) { "share" -> L.miniapps.miniApp.shareWith; "open", "view" -> L.miniapps.miniApp.openWith; "edit" -> L.miniapps.miniApp.editWith; else -> L.miniapps.miniApp.actionWith(action.replaceFirstChar { it.uppercase() }) }
        val pick = c.showSheet(title, items) ?: return JSONObject.NULL
        if (pick == "__android__") {
            when {
                file != null -> c.shareFile(file, type)
                action != "share" && url != null -> openUrl(c, url)
                else -> c.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, listOfNotNull(text, url).joinToString("\n")).putExtra(Intent.EXTRA_SUBJECT, p.optString("title")), title))
            }
            return JSONObject().put("to", "android")
        }
        val target = targets.first { it.id == pick }
        val intent = JSONObject().put("action", action).put("type", type)
            .put("from", JSONObject().put("id", c.app.id).put("name", c.app.name).put("signed", c.app.signed))
        text?.let { intent.put("text", it) }; url?.let { intent.put("url", it) }
        p.optString("title").takeIf { it.isNotBlank() }?.let { intent.put("title", it) }
        p.optJSONObject("data")?.let { intent.put("data", it) }
        if (file != null) { MiniAppPermissions.grantFile(c.context, target, file); intent.put("path", file.path) }
        MiniAppRuntime.deliverIntent(target.id, intent)
        c.launchMiniApp(target.id)
        return JSONObject().put("to", target.id)
    }

    /** Items for the native viewer: paths are permission-checked like AntiGem.fs, URLs like the network layer. */
    private fun mediaItems(c: MiniAppApiContext, a: JSONArray): List<MiniAppMediaItem> = (0 until minOf(a.length(), 5000)).mapNotNull { i ->
        val o = a.opt(i)
        val src = (if (o is JSONObject) o.optString("src") else o?.toString()).orEmpty().trim()
        if (src.isEmpty()) return@mapNotNull null
        val type = (o as? JSONObject)?.optString("type").orEmpty()
        val title = (o as? JSONObject)?.optString("title").orEmpty().ifBlank { src.substringAfterLast('/').substringBefore('?') }
        val video = type == "video" || type != "image" && MiniAppNet.guessMime(src.substringBefore('?')).startsWith("video/")
        when {
            src.startsWith("https://") || src.startsWith("http://") -> {
                val url = src.toHttpUrlOrNull() ?: return@mapNotNull null
                MiniAppPermissions.checkNetwork(c.context, c.app, url.host, url.port)?.let { throw MiniAppError("NotAllowedError", "$src: $it") }
                // the native viewer loads it itself: a name that points to this phone needs the localhost permission too
                val local = runCatching { java.net.InetAddress.getAllByName(url.host).any { MiniAppNet.isLocalAddress(it) } }.getOrDefault(false)
                if (local) MiniAppPermissions.checkLoopback(c.context, c.app, url.port)?.let { throw MiniAppError("NotAllowedError", "$src: $it") }
                MiniAppMediaItem(null, src, video, title)
            }
            src == "data" || src.startsWith("data/") || src.startsWith("app:") || src.startsWith("~/") || src.startsWith("/") ->
                MiniAppMediaItem(MiniAppPermissions.resolve(c.context, c.app, src, MiniAppPermissions.Need.READ), null, video, title)
            else -> {
                // a file of the app itself (for an installed app, only the one that was signed)
                val root = c.app.folder.canonicalFile
                val f = File(root, src).canonicalFile
                if (!f.path.startsWith(root.path + File.separator)) throw MiniAppError("NotAllowedError", "$src is outside the app")
                if (c.app.signed && !MiniAppInstaller.isIntact(c.context, c.app, f.path.removePrefix(root.path + File.separator), f))
                    throw MiniAppError("SecurityError", "$src doesn't match the app's signature")
                MiniAppMediaItem(f, null, video, title)
            }
        }
    }

    /** AntiGem.fs.pickFolder: the user chooses a folder in AntiGem's file explorer; the app gets the manifest's "pick" access to it. */
    private suspend fun pickFolder(c: MiniAppApiContext): Any? {
        val access = c.app.storagePick ?: throw MiniAppError("NotAllowedError", "The manifest doesn't allow picking folders (permissions.storage.pick)")
        val folder = c.pickFolder(L.miniapps.miniApp.chooseAFolderForName(c.app.name)) ?: return JSONObject.NULL
        if (!folder.isDirectory) throw MiniAppError("NotFoundError", "Not a folder: ${folder.path}")
        if (MiniAppPermissions.isProtected(c.context, folder)) throw MiniAppError("NotAllowedError", "${folder.path} is protected")
        // a whole storage root or home: the typed confirmation, as for "all files"
        if (MiniAppPermissions.isBroadFolder(c.context, folder) && !c.typedConfirm("picked:${folder.path}"))
            throw MiniAppError("NotAllowedError", "Access to ${folder.path} was not confirmed")
        MiniAppPermissions.addPickedFolder(c.context, c.app, folder)
        c.pushPermissions()
        return JSONObject().put("path", folder.path).put("access", access)
    }

    private fun cookieUrl(c: MiniAppApiContext, p: JSONObject): HttpUrl? = p.optString("url").takeIf { it.isNotBlank() }?.let { u ->
        val url = u.toHttpUrlOrNull() ?: throw MiniAppError("TypeError", "Invalid URL: $u")
        MiniAppPermissions.checkNetwork(c.context, c.app, url.host, url.port)?.let { throw MiniAppError("NotAllowedError", "Cookies for ${url.host}: $it") }
        url
    }

    private fun parseDate(t: String): Long? = listOf(
        "yyyy-MM-dd'T'HH:mm:ss.SSSX", "yyyy-MM-dd'T'HH:mm:ssX", "yyyy-MM-dd'T'HH:mmX", "yyyy-MM-dd'T'HH:mm:ss", "yyyy-MM-dd",
        "EEE, dd MMM yyyy HH:mm:ss zzz", "EEE MMM dd yyyy HH:mm:ss 'GMT'Z",
    ).firstNotNullOfOrNull { f -> runCatching { java.text.SimpleDateFormat(f, Locale.US).apply { isLenient = false }.parse(t.substringBefore(" (")) }.getOrNull()?.time }

    private fun cookies(c: MiniAppApiContext, m: String, p: JSONObject): Any? {
        val jar = MiniAppNet.cookies(c.context, c.app.id)
        val url = cookieUrl(c, p)
        val now = System.currentTimeMillis()
        fun expiry(): Long = when {
            p.has("maxAge") -> now + p.optLong("maxAge") * 1000
            p.has("expires") -> when (val e = p.opt("expires")) {
                is Number -> e.toLong()
                // a Date that arrived as text (e.g. from a worker), or an ISO / HTTP date
                else -> e.toString().trim().let { t -> t.toLongOrNull() ?: parseDate(t) }
                    ?: throw MiniAppError("TypeError", "\"expires\" must be a Date or epoch ms (got $e)")
            }
            else -> now + MiniAppCookies.DEFAULT_DAYS * 86_400_000L
        }
        return when (m) {
            "cookies.list" -> jar.toJson(if (url != null) jar.forRequest(url) else jar.all())
            "cookies.set" -> {
                url ?: throw MiniAppError("TypeError", "\"url\" is required")
                val b = runCatching {
                    okhttp3.Cookie.Builder().name(p.getString("name")).value(p.optString("value")).path(p.optString("path").ifBlank { "/" }).expiresAt(expiry())
                }.getOrElse { throw MiniAppError("TypeError", "Bad cookie: ${it.message}") }
                val domain = p.optString("domain").trimStart('.')
                if (domain.isNotEmpty()) {
                    if (url.host != domain && !url.host.endsWith(".$domain")) throw MiniAppError("NotAllowedError", "$domain doesn't match ${url.host}")
                    b.domain(domain)
                } else b.hostOnlyDomain(url.host)
                if (p.optBoolean("secure")) b.secure()
                if (p.optBoolean("httpOnly")) b.httpOnly()
                val cookie = b.build()
                jar.save(listOf(cookie)); jar.toJson(listOf(cookie)).optJSONObject(0)
            }
            "cookies.import" -> {
                // a "Cookie:" header copied from a browser: "a=1; b=2"
                url ?: throw MiniAppError("TypeError", "\"url\" is required")
                val until = now + (if (p.has("days")) p.optLong("days") else MiniAppCookies.DEFAULT_DAYS.toLong()) * 86_400_000L
                val list = p.optString("header").removePrefix("Cookie:").split(';').mapNotNull { part ->
                    val k = part.substringBefore('=').trim(); val v = part.substringAfter('=', "").trim()
                    if (k.isEmpty()) null else runCatching { okhttp3.Cookie.Builder().name(k).value(v).hostOnlyDomain(url.host).path("/").expiresAt(until).build() }.getOrNull()
                }
                jar.save(list); list.size
            }
            "cookies.delete" -> jar.delete(url?.host, p.optString("name").ifBlank { null }, p.optString("path").ifBlank { null })
            else -> jar.delete(url?.host, null)
        }
    }

    private suspend fun mcpRaw(c: MiniAppApiContext, server: String, list: Boolean, tool: String = "", args: JSONObject = JSONObject()): Any? {
        val req = JSONObject().put("jsonrpc", "2.0").put("id", 1)
            .put("method", if (list) "tools/list" else "tools/call")
            .put("params", if (list) JSONObject() else JSONObject().put("name", tool).put("arguments", args))
        val res = withContext(Dispatchers.IO) { AndroidLocalBridgeServer.instance.callMcpInProcess(c.context, server, req) }
            ?: throw MiniAppError("NotFoundError", "No MCP server named $server")
        res.optJSONObject("error")?.let { throw MiniAppError("OperationError", it.optString("message")) }
        val result = res.optJSONObject("result") ?: JSONObject()
        return if (list) result.optJSONArray("tools") ?: JSONArray() else result
    }

    /**
     * AntiGem.mcp: only what the manifest declared and the user allowed (the whole server, its read-only tools, or
     * single tools), and, where asked for, the user's OK before each call.
     */
    private suspend fun mcp(c: MiniAppApiContext, m: String, p: JSONObject): Any? {
        val server = p.optString("server").trim()
        if (server in MiniAppMcpAccess.BLOCKED) throw MiniAppError("NotAllowedError", "$server can't be used by mini apps")
        if (!MiniAppMcpAccess.declaresServer(c.app, server)) throw MiniAppError("NotAllowedError", "\"$server\" isn't in the manifest's mcp permissions")
        val all = c.mcpTools[server] ?: (mcpRaw(c, server, list = true) as? JSONArray ?: JSONArray()).also { c.mcpTools[server] = it }
        if (m == "mcp.list") return MiniAppMcpAccess.allowedTools(c.context, c.app, server, all)
        val tool = p.optString("tool").trim()
        val def = (0 until all.length()).mapNotNull { all.optJSONObject(it) }.firstOrNull { it.optString("name") == tool }
            ?: throw MiniAppError("NotFoundError", "$server has no tool \"$tool\"")
        val perm = MiniAppMcpAccess.permissionFor(c.app, server, tool)
            ?: throw MiniAppError("NotAllowedError", "\"$tool\" of $server isn't in the manifest (declare it: \"mcp\": {\"$server\": [\"$tool\"]})")
        var state = MiniAppPermissions.state(c.context, c.app, perm)
        if (state == MiniAppPermissions.State.PROMPT) state = c.requestPermission(perm)
        if (state != MiniAppPermissions.State.GRANTED) throw MiniAppError("NotAllowedError", "\"$perm\" permission is ${state.js}")
        if (!MiniAppMcpAccess.allows(c.context, c.app, server, def)) throw MiniAppError("NotAllowedError", "$tool changes things: ${c.app.name} may only use $server's read-only tools")
        val args = p.optJSONObject("args") ?: JSONObject()
        if (MiniAppMcpAccess.asks(c.context, c.app, server, tool)) {
            val answer = runCatching { c.showMcpCall(server, tool, def.optString("description"), args.toString(2)) }
                .getOrElse { throw MiniAppError("NotAllowedError", "$tool needs your OK before each call, which a background task can't ask for (App info → Ask before each call)") }
            when (answer) {
                "always" -> MiniAppMcpAccess.allowAlways(c.context, c.app, server, tool)
                "once" -> {}
                else -> throw MiniAppError("NotAllowedError", "The user didn't allow $tool")
            }
        }
        return mcpRaw(c, server, list = false, tool = tool, args = args)
    }

    private fun haptic(c: MiniAppApiContext, kind: String) {
        val feedback = when (kind) {
            "medium" -> HapticFeedbackConstants.VIRTUAL_KEY
            "heavy" -> HapticFeedbackConstants.LONG_PRESS
            "selection" -> HapticFeedbackConstants.CLOCK_TICK
            "success" -> if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY
            "warning", "error" -> if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS
            else -> HapticFeedbackConstants.KEYBOARD_TAP
        }
        c.performHaptic(feedback)
    }

    private fun share(c: MiniAppApiContext, p: JSONObject) {
        val text = listOf(p.optString("text"), p.optString("url")).filter { it.isNotBlank() }.joinToString("\n")
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        p.optString("title").takeIf { it.isNotBlank() }?.let { send.putExtra(Intent.EXTRA_SUBJECT, it) }
        c.startActivity(Intent.createChooser(send, p.optString("title").ifBlank { null }))
    }

    private fun clipboard(context: Context) = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    /** Opening a link hands data to the outside world: apps without the network permission ask the user first. */
    suspend fun openUrl(c: MiniAppApiContext, url: String) {
        val uri = Uri.parse(url)
        if (uri.scheme?.lowercase() !in setOf("http", "https", "mailto", "tel")) throw MiniAppError("TypeError", "Only http(s), mailto and tel links")
        if (!MiniAppPermissions.isGranted(c.context, c.app, "network")) {
            val ok = c.showConfirm(L.miniapps.miniApp.openLink, L.miniapps.miniApp.nameWantsToOpenUrl(c.app.name, url), L.common.open, L.common.cancel, false)
            if (!ok) throw MiniAppError("NotAllowedError", "The user did not open the link")
        }
        c.startActivity(Intent(Intent.ACTION_VIEW, uri))
    }
}
