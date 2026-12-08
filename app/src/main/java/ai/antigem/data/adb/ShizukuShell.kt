package ai.antigem.data.adb

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.util.Log
import ai.antigem.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.io.InputStream
import java.io.OutputStream
import kotlin.coroutines.resume

/**
 * Shizuku mode: commands run as the shell user (or root, when Shizuku was started with root) through Shizuku, with no
 * adb pairing. AntiGem asks Shizuku for permission once; then Shizuku starts [DeviceShellService] (from this APK) in a
 * process of its own, which runs the commands.
 *
 * Shizuku itself has to be running: without root it stops at every reboot and is started again in the Shizuku app.
 */
object ShizukuShell {
    private const val TAG = "ShizukuShell"
    const val PACKAGE = "moe.shizuku.privileged.api"
    private const val PERMISSION_REQUEST = 4320
    const val DOWNLOAD_URL = "https://shizuku.rikka.app/download/"

    data class Status(
        /** The Shizuku app is installed. Not needed when another app (e.g. FolkPatch) runs a Shizuku service. */
        val installed: Boolean = false,
        /**
         * The Shizuku app is installed but frozen, disabled, suspended or hidden: Shizuku counts as off then, even when
         * a Shizuku server process still answers (a leftover one keeps running when the app is frozen).
         */
        val appOff: Boolean = false,
        /** Shizuku's service is running (its binder answers). */
        val running: Boolean = false,
        /** Shizuku older than v11: its API is not supported. */
        val tooOld: Boolean = false,
        val granted: Boolean = false,
        /** The user tapped Deny in Shizuku's permission dialog (cleared by the next request). */
        val denied: Boolean = false,
        /** 0 when Shizuku runs as root, 2000 as the shell user, -1 unknown. */
        val uid: Int = -1,
        val version: Int = 0
    ) {
        val ready: Boolean get() = running && !tooOld && granted
        val userLabel: String get() = when (uid) { 0 -> "root"; 2000 -> "shell"; -1 -> "unknown"; else -> "uid $uid" }
    }

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    private lateinit var appContext: Context
    private val bindLock = Mutex()
    @Volatile private var service: IBinder? = null
    private var connection: ServiceConnection? = null

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        runCatching {
            // Shizuku hands its binder to the app's ShizukuProvider when either of them starts
            Shizuku.addBinderReceivedListenerSticky { refresh() }
            Shizuku.addBinderDeadListener {
                service = null
                refresh()
            }
            Shizuku.addRequestPermissionResultListener { requestCode, result ->
                if (requestCode == PERMISSION_REQUEST) refresh(denied = result != PackageManager.PERMISSION_GRANTED)
            }
        }.onFailure { Log.w(TAG, "Shizuku listeners: ${it.message}") }
        refresh()
    }

    fun isInstalled(context: Context = appContext): Boolean = appState(context) != AppState.MISSING

    private enum class AppState { MISSING, OFF, ON }

    /** Whether the Shizuku app is installed for this user, and turned on (not frozen, disabled, suspended or hidden). */
    @Suppress("DEPRECATION")
    private fun appState(context: Context): AppState {
        val pm = context.packageManager
        // hidden (frozen by "hide") apps are only found with MATCH_UNINSTALLED_PACKAGES
        val info = runCatching { pm.getApplicationInfo(PACKAGE, PackageManager.MATCH_UNINSTALLED_PACKAGES) }.getOrNull() ?: return AppState.MISSING
        if (info.flags and android.content.pm.ApplicationInfo.FLAG_INSTALLED == 0) return AppState.MISSING
        val hidden = runCatching { pm.getApplicationInfo(PACKAGE, 0) }.isFailure
        val setting = runCatching { pm.getApplicationEnabledSetting(PACKAGE) }.getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        val disabled = !info.enabled || setting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
            setting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER || setting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED
        val suspended = info.flags and android.content.pm.ApplicationInfo.FLAG_SUSPENDED != 0
        return if (hidden || disabled || suspended) AppState.OFF else AppState.ON
    }

    fun refresh(denied: Boolean? = null) {
        if (!::appContext.isInitialized) return
        val app = appState(appContext)
        val appOff = app == AppState.OFF
        if (appOff && !_status.value.appOff) {
            // turned off while our helpers run: stop them too
            stopHelper()
            stopVScreenHelper()
        }
        val running = !appOff && runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val tooOld = running && runCatching { Shizuku.isPreV11() }.getOrDefault(false)
        val usable = running && !tooOld
        val granted = usable && runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
        _status.value = Status(
            installed = app != AppState.MISSING,
            appOff = appOff,
            running = running,
            tooOld = tooOld,
            granted = granted,
            denied = !granted && (denied ?: _status.value.denied),
            uid = if (usable) runCatching { Shizuku.getUid() }.getOrDefault(-1) else -1,
            version = if (usable) runCatching { Shizuku.getVersion() }.getOrDefault(0) else 0
        )
    }

    /** Shows Shizuku's permission dialog. False when Shizuku isn't running (nothing to ask). */
    fun requestPermission(): Boolean {
        refresh(denied = false)
        val s = _status.value
        if (!s.running || s.tooOld) return false
        if (s.granted) return true
        return runCatching { Shizuku.requestPermission(PERMISSION_REQUEST); true }
            .onFailure { Log.w(TAG, "requestPermission: ${it.message}") }.getOrDefault(false)
    }

    /** Opens the Shizuku app; its App info when it is turned off (to turn it on), its download page when it isn't installed. */
    fun openShizuku(context: Context) {
        val intent = when (appState(context)) {
            AppState.ON -> context.packageManager.getLaunchIntentForPackage(PACKAGE)
            AppState.OFF -> Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", PACKAGE, null))
            AppState.MISSING -> null
        } ?: Intent(Intent.ACTION_VIEW, Uri.parse(DOWNLOAD_URL))
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    /** Why commands can't run through Shizuku now, or null when they can. */
    fun notReadyMessage(): String? {
        refresh()
        val s = _status.value
        // the service counts, not the app: root managers like FolkPatch run their own Shizuku service without the
        // Shizuku app, so a missing app only matters when no service answers either
        return when {
            s.appOff -> "The Shizuku app is frozen or turned off. Ask the user to turn it back on (unfreeze it) and start Shizuku, or to pick ADB or Root in Kirino → Settings → ADB Connect."
            !s.running && !s.installed -> "No Shizuku service found. Install Shizuku (${DOWNLOAD_URL}) and start it, or turn on the Shizuku service of the root manager (e.g. FolkPatch); then allow Kirino in Kirino → Settings → ADB Connect → Shizuku."
            !s.running -> "Shizuku is not running. Open the Shizuku app and start it (after every reboot unless the phone is rooted)."
            s.tooOld -> "This Shizuku is too old (before v11). Update Shizuku."
            !s.granted && !s.installed -> "Kirino has no Shizuku permission yet. Open Kirino → Settings → ADB Connect → Shizuku and tap Allow Kirino; if no dialog appears, allow Kirino in the authorized apps list of the app that runs the Shizuku service (e.g. FolkPatch)."
            !s.granted -> "Kirino has no Shizuku permission yet. Open Kirino → Settings → ADB Connect → Shizuku and tap Grant."
            else -> null
        }
    }

    // ---------------- the helper service ----------------

    private fun serviceArgs(): Shizuku.UserServiceArgs = userServiceArgs(DeviceShellService::class.java.name, "device_shell")

    private fun userServiceArgs(className: String, tag: String): Shizuku.UserServiceArgs {
        // a new APK (update or debug install) must replace a helper still running the old code
        val updated = runCatching { appContext.packageManager.getPackageInfo(appContext.packageName, 0).lastUpdateTime }.getOrDefault(0L)
        return Shizuku.UserServiceArgs(ComponentName(appContext.packageName, className))
            .tag(tag)
            .processNameSuffix(tag)
            .daemon(false)
            .debuggable(BuildConfig.DEBUG)
            .version(((updated / 1000) % Int.MAX_VALUE).toInt())
    }

    /** The running helper, started (and waited for) when needed. */
    private suspend fun helper(): IBinder = bindLock.withLock {
        notReadyMessage()?.let { throw IllegalStateException(it) }
        service?.takeIf { it.pingBinder() }?.let { return it }
        bindUserService(serviceArgs(), "Kirino's helper", { connection = it }, { service = it })
    }

    /**
     * Binds a user service of this APK through Shizuku and waits (20 s) for its binder. [onConnection] gets the
     * connection (for unbinding), [onService] the binder and null when it disconnects.
     */
    private suspend fun bindUserService(
        args: Shizuku.UserServiceArgs,
        what: String,
        onConnection: (ServiceConnection) -> Unit,
        onService: (IBinder?) -> Unit
    ): IBinder {
        notReadyMessage()?.let { throw IllegalStateException(it) }
        val binder = withTimeoutOrNull(20_000) {
            suspendCancellableCoroutine<IBinder> { cont ->
                val conn = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                        if (binder == null || !binder.pingBinder()) return
                        onService(binder)
                        if (cont.isActive) cont.resume(binder)
                    }
                    override fun onServiceDisconnected(name: ComponentName?) {
                        onService(null)
                    }
                }
                onConnection(conn)
                // Shizuku delivers the connection on the main thread; binding from it too keeps the order simple
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    runCatching { Shizuku.bindUserService(args, conn) }
                        .onFailure { e -> if (cont.isActive) cont.resumeWith(Result.failure(IllegalStateException("Shizuku: ${e.message}"))) }
                }
            }
        }
        return binder ?: throw IllegalStateException("Shizuku didn't start $what within 20 seconds. Restart Shizuku and try again.")
    }

    // ---------------- the virtual screen helper (docs/vscreen) ----------------

    private val vscreenLock = Mutex()
    @Volatile private var vscreenService: IBinder? = null
    private var vscreenConnection: ServiceConnection? = null

    private fun vscreenArgs() = userServiceArgs(ai.antigem.data.vscreen.VScreenService::class.java.name, "vscreen")

    /** Starts the virtual screen helper ([ai.antigem.data.vscreen.VScreenService]) through Shizuku. */
    suspend fun bindVScreenHelper(): IBinder = vscreenLock.withLock {
        notReadyMessage()?.let { throw IllegalStateException(it) }
        vscreenService?.takeIf { it.pingBinder() }?.let { return it }
        bindUserService(vscreenArgs(), "the virtual screen helper", { vscreenConnection = it }, { vscreenService = it })
    }

    /** Stops the virtual screen helper's process (Shizuku asks it to destroy itself). */
    fun stopVScreenHelper() {
        val conn = vscreenConnection ?: return
        vscreenConnection = null
        vscreenService = null
        runCatching { Shizuku.unbindUserService(vscreenArgs(), conn, true) }
    }

    /** Stops the helper process (it is started again by the next command). */
    fun stopHelper() {
        val conn = connection ?: return
        connection = null
        service = null
        runCatching { Shizuku.unbindUserService(serviceArgs(), conn, true) }
    }

    /** The user the helper runs as (2000 shell, 0 root), asked from the helper itself. */
    suspend fun helperUid(): Int = withContext(Dispatchers.IO) {
        val b = helper()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(DeviceShellService.DESCRIPTOR)
            b.transact(DeviceShellService.TRANSACTION_PING, data, reply, 0)
            reply.readException()
            reply.readInt()
        } finally {
            data.recycle(); reply.recycle()
        }
    }

    /** Starts `sh -c [script]` in the helper. */
    suspend fun start(script: String): DeviceAccess.RunningCommand = withContext(Dispatchers.IO) {
        val b = helper()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        val (id, fds) = try {
            data.writeInterfaceToken(DeviceShellService.DESCRIPTOR)
            data.writeString(script)
            b.transact(DeviceShellService.TRANSACTION_RUN, data, reply, 0)
            reply.readException()
            val id = reply.readInt()
            id to (reply.createTypedArray(ParcelFileDescriptor.CREATOR) ?: throw IllegalStateException("The Shizuku helper returned no pipes"))
        } finally {
            data.recycle(); reply.recycle()
        }
        val status = ParcelFileDescriptor.AutoCloseInputStream(fds[2])
        object : DeviceAccess.RunningCommand {
            override val input: OutputStream = ParcelFileDescriptor.AutoCloseOutputStream(fds[0])
            override val output: InputStream = ParcelFileDescriptor.AutoCloseInputStream(fds[1])
            override fun waitFor(): Int = status.use { it.bufferedReader().readLine()?.trim()?.toIntOrNull() ?: -1 }
            override fun kill() {
                val d = Parcel.obtain()
                val r = Parcel.obtain()
                try {
                    d.writeInterfaceToken(DeviceShellService.DESCRIPTOR)
                    d.writeInt(id)
                    b.transact(DeviceShellService.TRANSACTION_KILL, d, r, 0)
                } catch (_: Exception) {
                } finally {
                    d.recycle(); r.recycle()
                }
            }
        }
    }
}
