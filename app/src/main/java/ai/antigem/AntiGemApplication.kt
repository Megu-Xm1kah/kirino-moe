package ai.antigem

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import ai.antigem.data.adb.AdbConnectManager
import ai.antigem.data.updater.UpdateCheckWorker
import com.telemetrydeck.sdk.Signal
import com.telemetrydeck.sdk.SignalCache
import com.telemetrydeck.sdk.TelemetryDeck
import com.telemetrydeck.sdk.TelemetryDeckSessionManagerProvider
import com.telemetrydeck.sdk.TelemetryDeckSignalProcessor
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class AntiGemApplication : Application(), coil.ImageLoaderFactory, androidx.work.Configuration.Provider {
    /**
     * WorkManager sets itself up from this on its first use (its startup provider entry is removed in the manifest).
     * Android sometimes creates the app without running the startup providers first (seen when it started the
     * process only for the Automation accessibility service), and then the update-check scheduling in [onCreate]
     * crashed with "WorkManager is not initialized properly".
     */
    override val workManagerConfiguration: androidx.work.Configuration
        get() = androidx.work.Configuration.Builder().build()

    /**
     * Images that live on the bridge (a server's files, attachments) need the security header, which Coil's
     * default client does not send. Only requests to the bridge address get it.
     */
    override fun newImageLoader(): coil.ImageLoader {
        val client = okhttp3.OkHttpClient.Builder().proxySelector(ai.antigem.data.remote.core.LocalDirectProxySelector)
            // A NETWORK interceptor, re-run on every redirect hop: credentials are (re)decided per request and
            // stripped anywhere the exact match fails, so they can never follow a cross-origin redirect.
            .addNetworkInterceptor { chain ->
                val req = chain.request()
                // Remote DSH pictures: exact scheme+host+port+path of the configured bridge's attachment
                // endpoint gets both auth headers (instabox Bearer when the URL carries _token, X-Dsh-Token
                // always) and never a credential in the query (instabox answers ?_token= with a 303). Checked
                // before the local bridge: a transcript URL is built from the remote base, whatever host that is.
                val (remoteUrl, remoteToken) = ai.antigem.data.agent.dsh.DshPreferences.remoteSnapshot()
                val remoteBase = remoteUrl.trim().toHttpUrlOrNull()
                val dshBase = remoteBase?.takeIf { base ->
                    remoteToken.isNotBlank() &&
                        req.url.scheme == base.scheme && req.url.host == base.host && req.url.port == base.port &&
                        req.url.encodedPath == base.encodedPath.trimEnd('/') + "/api/dsh/attachment"
                }
                val bridge = ai.antigem.data.preferences.AuthPreferences.currentBridgeHttpUrl.toHttpUrlOrNull()
                val sameServer = bridge != null &&
                    req.url.scheme == bridge.scheme && req.url.host == bridge.host && req.url.port == bridge.port
                chain.proceed(
                    when {
                        dshBase != null -> {
                            val clean = req.url.newBuilder().removeAllQueryParameters("_token").removeAllQueryParameters("token").build()
                            ai.antigem.data.agent.dsh.dshApplyAuth(req.newBuilder().url(clean), dshBase, remoteToken).build()
                        }
                        sameServer -> req.newBuilder()
                            .header(ai.antigem.data.preferences.AuthPreferences.currentFramedHeader, "true")
                            .apply { ai.antigem.data.preferences.AuthPreferences.edgeHeader()?.let { (n, v) -> header(n, v) } }
                            .build()
                        else -> req.newBuilder()
                            .removeHeader("Authorization")
                            .removeHeader("X-Dsh-Token")
                            .removeHeader(ai.antigem.data.preferences.AuthPreferences.currentFramedHeader)
                            .apply { ai.antigem.data.preferences.AuthPreferences.edgeHeader()?.let { (n, _) -> removeHeader(n) } }
                            .build()
                    }
                )
            }
            .build()
        return coil.ImageLoader.Builder(this)
            .okHttpClient(client)
            // decoded pictures kept for instant redraw: a share of the heap, not Coil's default quarter (with largeHeap
            // that quarter of the large heap could hold well over 100 MB of chat screenshots)
            .memoryCache { coil.memory.MemoryCache.Builder(this).maxSizePercent(IMAGE_MEMORY_SHARE).build() }
            .build()
    }

    /**
     * Android is short of memory, or the app went to the background: drops what can be rebuilt without the user
     * noticing. The open chat keeps its parsed messages (its list stays smooth); other chats' parsed messages go, and
     * the formatted-text / code caches shrink. Coil and the chat's web views trim themselves.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        @Suppress("DEPRECATION")
        val keep = when {
            // in the background and Android wants memory back
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> 0.25f
            // the app's screen was just left: only other chats go (coming back must stay instant)
            level == android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> 1f
            // on screen, but the phone is running low
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> 0.5f
            else -> return
        }
        ai.antigem.ui.chat.ChatFeedCache.trimToCurrent()
        // the open chat's newest part goes to disk: it shows at once if the process is ended and the chat opened again
        @Suppress("DEPRECATION")
        if (level == android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) ai.antigem.ui.chat.ChatTails.onAppHidden()
        if (keep < 1f) {
            // other chats' newest parts kept in memory (their copies on disk stay)
            ai.antigem.ui.chat.ChatTails.trimMemory()
            ai.antigem.ui.components.CodeBlockCache.trim(keep)
            ai.antigem.ui.components.MarkdownTextCache.trim(keep)
            // the theme cards' pictures: drawn again (off the main thread) when a theme picker is opened
            ai.antigem.theme.trimThemeCardWallpapers()
            // the pages' shared wallpaper (Notes, Files…): drawn again (off the main thread) when one shows
            ai.antigem.theme.trimPageWallpaper()
        }
    }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        // before anything can start WebView: the folder it keeps its data in, so an old AntiGem process that is stuck
        // closing (still holding WebView's lock) can't make WebView fail to start
        ai.antigem.ui.browser.WebViewDataDir.choose(this)
    }

    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    override fun onCreate() {
        // Compose 1.13 smart selection (long-press grows to the whole phone number / address / link) writes the
        // phone's suggested range into the selection unchecked: a reversed range crashed drawing the highlight
        // ("Start(69) or End(34) is out of range"). Off before any Compose code loads; plain select / copy stay.
        androidx.compose.foundation.ComposeFoundationFlags.isSmartSelectionEnabled = false
        super.onCreate()
        ai.antigem.data.agent.agy.AgyProfiles.init(this)
        // a crash opens the crash screen (with the report) instead of the app just vanishing
        ai.antigem.crash.CrashHandler.install(this)
        // the crash screen's own process needs none of the startup below
        if (ai.antigem.crash.CrashHandler.isCrashProcess(this)) return
        // Cloud Desktop has its own process (:clouddesktop in the manifest), out of reach of the main process's
        // WebView debugging: it needs the theme and the language for its window, none of the services below.
        // WebViewDataDir already gave this process its own WebView folder (attachBaseContext).
        if (isCloudDesktopProcess()) {
            ai.antigem.theme.ThemeManager.init(this)
            ai.antigem.i18n.LanguageManager.init(this)
            return
        }
        // loads the saved server addresses, Remote mode and the SSH key into memory before anything connects
        ai.antigem.data.preferences.AuthPreferences(this)
        // whether replies show their cost (Settings → Appearance), from the prefs file just read
        ai.antigem.data.preferences.ReplyCostSetting.init(this)
        // how the app talks to the Antigravity hub: gRPC, or its WebSocket once gRPC is gone (saved mode, default AUTO)
        ai.antigem.data.remote.core.hubws.HubTransport.init(this)
        // where chat pictures that arrive as data are kept as files (its trim runs in the background)
        ai.antigem.data.media.InlineMediaStore.init(this)
        // the chosen light / dark themes and the custom ones, before the first screen draws
        ai.antigem.theme.ThemeManager.init(this)
        // per-chat and per-project theme overrides, loaded before any settings write
        ai.antigem.theme.ThemeOverrides.init(this)
        // the chat wallpaper choice (the user's picture, if any, loads in the background)
        ai.antigem.theme.ChatWallpaper.init(this)
        // the app language (Settings → Language), from its cache, before the first screen draws
        ai.antigem.i18n.LanguageManager.init(this)
        UpdateCheckWorker.schedule(this)
        // mini app reminders and exact-time tasks: alarms again (Android may have dropped them), off the main thread
        ai.antigem.data.miniapps.MiniAppScheduler.rearmAsync(this)
        // automation_mcp's scheduled prompts and commands: stored deadlines kept, overdue ones run, off the main thread
        Thread { ai.antigem.data.automation.AutomationScheduler.start(this) }.start()
        Thread { ai.antigem.ui.miniapps.MiniAppShortcuts.migrate(this) }.start()
        // Reconnects adb when Wireless debugging turns back on (it gets a new port every time)
        AdbConnectManager.init(this)
        // ADB / Shizuku / root: which one Android Automation uses, and Shizuku's binder listeners
        ai.antigem.data.adb.DeviceAccess.init(this)
        // the rooted Ubuntu chroot runtime: its installs and which one is in use (no root call here)
        ai.antigem.data.local.chroot.ChrootManager.init(this)
        // the normal APK installed over the chroot one: back to AntiGem's environment (the chroot can't run here)
        ai.antigem.data.local.chroot.ChrootManager.leaveIfNotInThisBuild(this)
        ai.antigem.data.ssh.SshSessionFactory.init(this)
        // Connect to PC: the paired PCs and the one in use (AuthPreferences reads the latter on its own too)
        ai.antigem.data.pc.PcConnect.init(this)
        // the cloud project new Antigravity chats start in (Remote Agents), before the first chat is created
        ai.antigem.data.agent.agy.AgyCloud.init(this)
        // Forks build with their own key, so only official release APKs report real usage.
        if (!BuildConfig.DEBUG && !isOfficialRelease()) return
        TelemetryDeck.start(
            this,
            TelemetryDeck.Builder()
                .appID("5BE26330-812A-4293-AFB7-F5C98EAE4B82")
                .namespace("ai.antigem")
                .defaultUser(SimpleTelemetryId.getUniqueUserId(this))
                .testMode(BuildConfig.DEBUG)
                .showDebugLogs(BuildConfig.DEBUG)
                // Only installs and updates are reported (the free plan counts every signal): nothing per app open,
                // and no session tracking (the SDK's would send a signal per open and time how long the app is used)
                .sendNewSessionBeganSignal(false)
                .sessionProvider(NoSessionTracking())
                // the SDK's own file cache crashes the app when storage is full (see SafeSignalCache)
                .signalCache(SafeSignalCache(cacheDir))
        )
        reportInstallOrUpdate()
    }

    /**
     * One signal per install ("App.installed") and per update ("App.updated"); TelemetryDeck adds the app version,
     * Android version and device to it. The version last reported is remembered, so each one is sent only once.
     */
    private fun reportInstallOrUpdate() = runCatching {
        val info = packageManager.getPackageInfo(packageName, 0)
        val version = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode
        else @Suppress("DEPRECATION") info.versionCode.toLong()
        val prefs = getSharedPreferences("telemetry_device_prefs", MODE_PRIVATE)
        val reported = prefs.getLong("reported_version_code", -1L)
        if (reported == version) return@runCatching
        // nothing reported yet: a fresh install, or an update from a version that didn't report updates
        val installed = reported == -1L && info.firstInstallTime == info.lastUpdateTime
        val params = if (reported == -1L) emptyMap() else mapOf("previousVersionCode" to reported.toString())
        TelemetryDeck.signal(if (installed) "App.installed" else "App.updated", params, null, null)
        prefs.edit().putLong("reported_version_code", version).apply()
    }

    /** Session tracking that does nothing: keeps one session ID per app start, sends no signals. */
    private class NoSessionTracking : TelemetryDeckSessionManagerProvider {
        private var sessionId: UUID = UUID.randomUUID()
        override fun register(ctx: Context?, client: TelemetryDeckSignalProcessor) {}
        override fun stop() {}
        override fun getCurrentSessionID(): UUID = sessionId
        override fun startNewSession(sessionID: UUID) { sessionId = sessionID }
        override fun setFirstSessionID(sessionID: UUID) { sessionId = sessionID }
    }

    /**
     * Stands in for the SDK's PersistentSignalCache, which writes cache/telemetrydeck.json at start and on every send
     * tick without catching errors: with storage full (ENOSPC) its background timer threw and crashed the app.
     * Same file and format (signals queued by older versions are still sent), but a failed read or write is ignored
     * (the signals stay in memory), and the file is written only when the queue changes.
     */
    private class SafeSignalCache(dir: File) : SignalCache {
        private val file = File(dir, "telemetrydeck.json")
        private val serializer = ListSerializer(Signal.serializer())
        private val queue: MutableList<Signal> =
            runCatching { Json.decodeFromString(serializer, file.readText()) }.getOrDefault(emptyList()).toMutableList()

        @Synchronized override fun add(signal: Signal) {
            queue += signal
            save()
        }

        @Synchronized override fun empty(): List<Signal> {
            if (queue.isEmpty()) return emptyList()
            val all = queue.toList()
            queue.clear()
            save()
            return all
        }

        @Synchronized override fun count(): Int = queue.size

        private fun save() {
            runCatching { file.writeText(Json.encodeToString(serializer, queue)) }
        }
    }

    /** True in the `:clouddesktop` process, which hosts only Cloud Desktop (see AndroidManifest.xml). */
    private fun isCloudDesktopProcess(): Boolean = processName().endsWith(CLOUD_DESKTOP_PROCESS_SUFFIX)

    /**
     * This process's name. [Application.getProcessName] is Android 9+; on older phones the name comes from
     * /proc/self/cmdline, the same fallback the crash handler uses.
     */
    private fun processName(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Application.getProcessName()
        else runCatching { File("/proc/self/cmdline").readText().trimEnd('\u0000') }.getOrDefault(packageName)

    private fun isOfficialRelease(): Boolean = runCatching {
        val signatures: Array<Signature>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo ?: return false
            if (info.hasMultipleSigners()) info.apkContentsSigners else info.signingCertificateHistory
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES).signatures
        }
        signatures.orEmpty().any { sig ->
            MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
                .joinToString("") { "%02X".format(it) } == RELEASE_CERT_SHA256
        }
    }.getOrDefault(false)

    private companion object {
        // SHA-256 of the release.jks certificate (alias "antigem"). Public, safe to commit.
        const val RELEASE_CERT_SHA256 = "CCF2C681063BA941641519E4EAC7F024E92880CCD06EED5070DAA9717380F315"

        /** The process Cloud Desktop runs in (the manifest's android:process). */
        const val CLOUD_DESKTOP_PROCESS_SUFFIX = ":clouddesktop"
    }
}

/** Share of the app's memory class Coil may use for decoded images (its default is 0.25). */
private const val IMAGE_MEMORY_SHARE = 0.15
