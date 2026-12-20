package ai.antigem.data.local.chroot

import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.i18n.L
import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.OutputStream

/**
 * The rooted Ubuntu chroot runtime (the third way to run the bridge and the agents, next to Termux and a server).
 *
 * Everything that touches mounts, processes or files of the rootfs goes through chrootctl.sh (assets/chroot), run
 * as root with `su -c`. The app never reads the rootfs itself: root-owned folders under /data/local are not readable
 * by the app on every phone, so what it needs (installs, status, sizes) comes from chrootctl's output.
 *
 * This object is the public API and the observable surface; the work is split into [ChrootExec] (su, the chrootctl
 * protocol, status parsing and the root-side lifecycle), [ChrootRegistry] (installs and the active selection) and
 * [ChrootBackup] (SAF backup writing). The 29 callers outside this package keep using ChrootManager only.
 */
object ChrootManager {
    const val BASE_DIR = "/data/local/antigem"
    const val LEGACY_DIR = "/data/local/ubuntu"
    const val BRIDGE_IN_CHROOT = "/usr/local/bin/agy_ide_bridge"

    private val PLAIN_PATH = Regex("^/[A-Za-z0-9._/-]*$")
    private val USER_NAME = Regex("^[a-z_][a-z0-9_-]{0,30}$")
    private val INSTALL_NAME = Regex("^[A-Za-z0-9._-]{1,40}$")
    private val DNS = Regex("^[0-9a-fA-F.:]{2,45}$")

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // ------------------------------------------------------------------ observable state

    val installs: StateFlow<List<ChrootInstall>> get() = ChrootRegistry.installs
    val activePath: StateFlow<String?> get() = ChrootRegistry.activePath
    val status: StateFlow<ChrootStatus?> get() = ChrootExec.status
    val usage: StateFlow<ChrootUsage?> get() = ChrootExec.usage
    val probe: StateFlow<ChrootProbe?> get() = ChrootExec.probe

    private val _found = MutableStateFlow<List<ChrootFound>?>(null)
    /** The last scan of the phone (null: not scanned yet). */
    val found: StateFlow<List<ChrootFound>?> = _found.asStateFlow()

    // UI progress surface: the chroot page collects task/clearTask to show a root task's live log. It stays on the
    // facade because that is the only home that does not change the callers (moving it to the UI would need an API
    // change in ChrootSettingsScreens); it holds no runtime state.
    private val _task = MutableStateFlow<ChrootTask?>(null)
    val task: StateFlow<ChrootTask?> = _task.asStateFlow()

    // ------------------------------------------------------------------ registry

    fun init(context: Context) = ChrootRegistry.init(context)

    fun activeInstall(context: Context): ChrootInstall? = ChrootRegistry.activeInstall(context)

    /** The chroot is the phone's runtime and one is installed: the bridge and the terminals run in it. */
    fun isActive(context: Context): Boolean = ChrootRegistry.isActive(context)

    /** [isActive] for code without a context (false before [init], which the Application calls). */
    fun isActiveNow(): Boolean = ChrootRegistry.isActiveNow()

    /** [activeInstall] for code without a context. */
    fun activeInstallNow(): ChrootInstall? = ChrootRegistry.activeInstallNow()

    /** Makes [install] the runtime of this phone (Termux stays installed; switching back is one tap). */
    suspend fun activate(context: Context, install: ChrootInstall) = ChrootRegistry.activate(context, install)

    /** Back to the Termux environment (the chroot keeps its files). */
    suspend fun useTermux(context: Context) = ChrootRegistry.useTermux(context)

    /** At app start: back to AntiGem's own environment when this build has no Ubuntu chroot. */
    fun leaveIfNotInThisBuild(context: Context) = ChrootRegistry.leaveIfNotInThisBuild(context)

    fun setSelected(context: Context, path: String) = ChrootRegistry.setSelected(context, path)

    /** Removes an install from AntiGem's list without touching its files. */
    fun forget(context: Context, path: String) = ChrootRegistry.forget(context, path)

    fun exitBehavior(context: Context): ChrootExitBehavior = ChrootRegistry.exitBehavior(context)

    fun setExitBehavior(context: Context, behavior: ChrootExitBehavior) = ChrootRegistry.setExitBehavior(context, behavior)

    fun addOrUpdate(context: Context, install: ChrootInstall) = ChrootRegistry.addOrUpdate(context, install)

    // ------------------------------------------------------------------ checks

    fun isPlainPath(path: String) = PLAIN_PATH.matches(path) && !path.contains("..") && !path.contains("//")
    fun isUserName(name: String) = USER_NAME.matches(name)
    fun isInstallName(name: String) = INSTALL_NAME.matches(name) && name != "." && name != ".."
    fun isDnsServer(value: String) = DNS.matches(value)

    /** A phone folder to share: absolute, any name (spaces too) but none of the separators of chroot.conf. */
    fun isBindSource(path: String): Boolean {
        val p = path.trimEnd('/')
        return p.startsWith("/") && p.length in 2..400 && p.none { it == '|' || it == ';' || it.code < 32 } &&
            p.split('/').none { it == ".." || it == "." }
    }

    /** Why [target] cannot hold a shared folder inside the chroot (null: it can). */
    fun bindTargetProblem(target: String, user: String?): String? {
        val t = target.trimEnd('/')
        if (!t.startsWith("/") || !isPlainPath(t)) return L.local.chrootManager.useAFullPathInsideUbuntu
        if (t.split('/').any { it == "." || it == ".." }) return L.local.chrootManager.noOrInThePath
        if (t in CHROOT_SYSTEM_DIRS || (user != null && t == "/home/$user")) return L.local.chrootManager.tIsAFolderUbuntuNeeds(t, if (user != null) "/home/$user/photos" else "/mnt/photos")
        val top = "/" + t.split('/').getOrElse(1) { "" }
        if (top in CHROOT_NO_BIND_TOPS) return L.local.chrootManager.nothingCanBeSharedInsideTop(top)
        return null
    }

    private val CHROOT_SYSTEM_DIRS = setOf("", "/", "/bin", "/boot", "/dev", "/etc", "/lib", "/lib32", "/lib64", "/libx32", "/proc", "/run",
        "/sbin", "/sys", "/usr", "/var", "/tmp", "/home", "/root", "/mnt", "/media", "/opt", "/srv", "/sdcard", "/storage")
    private val CHROOT_NO_BIND_TOPS = setOf("/bin", "/boot", "/dev", "/etc", "/lib", "/lib32", "/lib64", "/libx32", "/proc", "/run",
        "/sbin", "/sys", "/usr", "/sdcard", "/storage")

    /** A folder a rootfs may be installed in (chrootctl checks it again, with its list of system folders). */
    fun validateRootPath(path: String): String? {
        val p = path.trimEnd('/')
        return when {
            !isPlainPath(p) -> L.local.chrootManager.useOnlyLettersDigitsAndIn
            !p.startsWith("/data/") -> L.local.chrootManager.theRootfsMustBeOnData
            p.split('/').size < 4 -> L.local.chrootManager.pickAFolderOfItsOwn(BASE_DIR)
            p == BASE_DIR || p.startsWith("/data/media") || p.startsWith("/data/local/tmp") || p.startsWith("/data/adb") ->
                L.local.chrootManager.thatFolderIsUsedByAndroid
            else -> null
        }
    }

    /** The app-storage location: deleted with the app (uninstall or Clear data). */
    fun appStorageDir(context: Context, name: String): String = File(context.filesDir, "chroot/$name").absolutePath

    fun isInAppStorage(context: Context, path: String): Boolean {
        val pkg = context.packageName
        return path.startsWith(context.filesDir.parentFile!!.absolutePath + "/") ||
            path.startsWith("/data/data/$pkg/") || Regex("^/data/user/\\d+/${Regex.escape(pkg)}/").containsMatchIn(path)
    }

    fun defaultArch(): String = if (ai.antigem.BuildConfig.TARGET_ABI == "x86_64") "x86_64" else "aarch64"

    // ------------------------------------------------------------------ API types

    data class SuResult(val exitCode: Int, val out: List<String>, val err: String) {
        val ok: Boolean get() = exitCode == 0
        fun values(): Map<String, String> = out.mapNotNull { line ->
            val i = line.indexOf('=')
            if (i > 0 && !line.startsWith("MOUNT|") && !line.startsWith("PROC|")) line.substring(0, i) to line.substring(i + 1) else null
        }.toMap()
        fun message(): String = err.lineSequence().map { it.removePrefix("ERROR: ").trim() }.filter { it.isNotEmpty() }
            .lastOrNull() ?: out.lastOrNull() ?: "exit code $exitCode"
    }

    data class StartResult(val ok: Boolean, val message: String, val bridgeUpdated: Boolean, val bridgePid: Int?)

    enum class BackupFormat(val ext: String, val mime: String, val label: String) {
        GZIP("tar.gz", "application/gzip", ".tar.gz (fast)"),
        XZ("tar.xz", "application/x-xz", ".tar.xz (smaller, slow)")
    }

    // ------------------------------------------------------------------ exec (su + chrootctl)

    fun b64(text: String): String = ChrootExec.b64(text)

    fun ctlFile(context: Context): File = ChrootExec.ctlFile(context)

    fun ctlLine(context: Context, args: List<String>): String = ChrootExec.ctlLine(context, args)

    suspend fun runCtl(
        context: Context,
        args: List<String>,
        stdin: ((OutputStream) -> Unit)? = null,
        onLine: ((String) -> Unit)? = null,
        timeoutMs: Long = 120_000L
    ): SuResult = ChrootExec.runCtl(context, args, stdin, onLine, timeoutMs)

    suspend fun checkRoot(): Boolean = ChrootExec.checkRoot()

    suspend fun probe(context: Context): ChrootProbe = ChrootExec.probe(context)

    // ------------------------------------------------------------------ discovery

    /** Looks for rootfs folders on the phone (the registry, the folders in /data/local/antigem, the first version's folder, [extraPath]). */
    suspend fun scan(context: Context, extraPath: String? = null): List<ChrootFound> {
        ChrootRegistry.init(context)
        val found = ChrootExec.scan(context, extraPath)
        _found.value = found
        ChrootRegistry.refreshFromScan(context, found)
        return found
    }

    /**
     * Takes over a rootfs that has no AntiGem manifest (the first chroot version's /data/local/ubuntu, or another
     * tool's): writes the manifest and the settings, registers it and moves its user to AntiGem's uid.
     */
    suspend fun adopt(context: Context, found: ChrootFound, user: String, onLine: ((String) -> Unit)? = null): Result<ChrootInstall> =
        ChrootExec.adopt(context, found, user, onLine)

    // ------------------------------------------------------------------ lifecycle

    /** The phone's DNS servers (written to the chroot's resolv.conf when its DNS is automatic). */
    fun androidDns(context: Context): List<String> = ChrootExec.androidDns(context)

    /** Rewrites the chroot's resolv.conf when the phone's default network changes. Registered once. */
    fun watchDns(context: Context) = ChrootExec.watchDns(context)

    /** Writes the phone's current DNS servers into the active chroot's resolv.conf when they changed. */
    suspend fun refreshDns(context: Context) = ChrootExec.refreshDns(context)

    /**
     * Mounts the chroot (when not mounted), writes its DNS and time zone, and with [withBridge] puts this app
     * version's bridge into it. Moves the user to AntiGem's uid first when the app's uid changed (reinstall).
     */
    suspend fun start(context: Context, install: ChrootInstall? = activeInstall(context), withBridge: Boolean = false,
                      onLine: ((String) -> Unit)? = null): StartResult =
        ChrootExec.start(context, install, withBridge, onLine)

    /** Stops every process of the chroot and unmounts it. */
    suspend fun stop(context: Context, install: ChrootInstall? = activeInstall(context)): SuResult =
        ChrootExec.stop(context, install)

    suspend fun refreshStatus(context: Context, install: ChrootInstall? = activeInstall(context)): ChrootStatus? =
        ChrootExec.refreshStatus(context, install)

    suspend fun refreshUsage(context: Context, install: ChrootInstall? = activeInstall(context)): ChrootUsage? =
        ChrootExec.refreshUsage(context, install)

    suspend fun unmount(context: Context, mountPoint: String, install: ChrootInstall? = activeInstall(context)): SuResult =
        ChrootExec.unmount(context, mountPoint, install)

    /** Every mount under [install] in every mount namespace on the phone (what Delete unmounts first): pid to mount point. */
    suspend fun mountsEverywhere(context: Context, install: ChrootInstall): Result<List<Pair<Int, String>>> =
        ChrootExec.mountsEverywhere(context, install)

    suspend fun killProcess(context: Context, pid: Int, install: ChrootInstall? = activeInstall(context)): SuResult =
        ChrootExec.killProcess(context, pid, install)

    /** Deletes the rootfs (chrootctl refuses while anything inside it is mounted, in any namespace). */
    suspend fun delete(context: Context, install: ChrootInstall, onLine: ((String) -> Unit)? = null): SuResult =
        ChrootExec.delete(context, install, onLine)

    /**
     * Reopens the app, e.g. after the chroot in use was deleted: the bridge, agents and terminals then start in AntiGem's
     * environment. Writes the settings saved with apply() first, which exit() would otherwise lose.
     */
    fun reopenApp(context: Context) {
        chrootPrefs(context).edit().commit()
        AuthPreferences(context).flushSync()
        ai.antigem.data.pc.PcConnect.reopen(context)
    }

    suspend fun writeMeta(context: Context, root: String, name: String, content: String): SuResult =
        ChrootExec.writeMeta(context, root, name, content)

    suspend fun saveConfig(context: Context, install: ChrootInstall, config: ChrootConfig): SuResult =
        ChrootExec.saveConfig(context, install, config)

    /** Runs [script] as root inside the chroot (mounting it first); [onLine] gets its output. */
    suspend fun execAsRoot(context: Context, root: String, script: String, onLine: ((String) -> Unit)? = null,
                           timeoutMs: Long = 60 * 60_000L): SuResult =
        ChrootExec.execAsRoot(context, root, script, onLine, timeoutMs)

    /**
     * Copies the file [path] of the chroot (read as root) to [dest] in the app's own storage, e.g. an APK built in the
     * chroot for Android's installer: the app cannot read the rootfs itself.
     */
    suspend fun copyOut(context: Context, install: ChrootInstall, path: String, dest: File): SuResult =
        ChrootExec.copyOut(context, install, path, dest)

    /** Runs [script] as root in the chroot and hands its (binary) output to [consume], e.g. a tar of a folder. */
    suspend fun streamAsRoot(context: Context, install: ChrootInstall, script: String, consume: (java.io.InputStream) -> Unit): SuResult =
        ChrootExec.streamAsRoot(context, install, script, consume)

    // ------------------------------------------------------------------ the bridge

    /** This app's Linux build of the bridge (a static binary), unpacked once per app version. */
    fun linuxBridgeFile(context: Context): File? = ChrootExec.linuxBridgeFile(context)

    /** Starts the bridge in the chroot as its user, detached (it outlives the app when the exit setting keeps it). */
    suspend fun startBridge(context: Context, command: String, install: ChrootInstall? = activeInstall(context)): SuResult =
        ChrootExec.startBridge(context, command, install)

    suspend fun stopBridge(context: Context, install: ChrootInstall? = activeInstall(context)): SuResult =
        ChrootExec.stopBridge(context, install)

    // ------------------------------------------------------------------ terminals

    /**
     * Arguments of a terminal session (/system/bin/sh) that runs [command] in the chroot as its user, or a login
     * shell when there is none. [cwd] is a folder inside the chroot.
     */
    fun terminalArgs(context: Context, cwd: String?, command: String?, execShellAfterCommand: Boolean, term: String = "xterm-256color"): Array<String> =
        ChrootExec.terminalArgs(context, cwd, command, execShellAfterCommand, term)

    /** A terminal that follows the bridge's log (the Server Runner session while the bridge runs detached). */
    fun bridgeLogArgs(context: Context): Array<String> = ChrootExec.bridgeLogArgs(context)

    // ------------------------------------------------------------------ backups

    /**
     * Backs [install] up into [dest] (a document the user picked): chrootctl streams a tar of the rootfs (owners kept,
     * without /proc, /sdcard, shared folders …), compressed here. [clean]: a shareable image without homes and logins.
     * [shaDest] gets "<sha256>  <name>". A failed backup's file is removed.
     */
    suspend fun backup(context: Context, install: ChrootInstall, dest: Uri, format: BackupFormat, clean: Boolean,
                       totalKbHint: Long?, shaDest: Uri? = null, shaName: String? = null, onLine: (String) -> Unit): SuResult =
        ChrootBackup.backup(context, install, dest, format, clean, totalKbHint, shaDest, shaName, onLine)

    /**
     * A clean image for the "Kirino Ubuntu (prebuilt)" source: [ChrootInstaller.prebuiltAsset] plus its .sha256,
     * created in the folder [treeUri] the user picked.
     */
    suspend fun exportCleanImage(context: Context, install: ChrootInstall, treeUri: Uri, totalKbHint: Long?, onLine: (String) -> Unit): SuResult =
        ChrootBackup.exportCleanImage(context, install, treeUri, totalKbHint, onLine)

    // ------------------------------------------------------------------ tasks (UI progress)

    /** Runs a root task with its log shown on the chroot page. */
    fun runTask(context: Context, title: String, block: suspend ((String) -> Unit) -> SuResult) {
        if (_task.value?.running == true) return
        _task.value = ChrootTask(title)
        scope.launch {
            val r = try {
                block { line -> _task.value = _task.value?.let { t -> t.copy(lines = (t.lines + line).takeLast(2000)) } }
            } catch (e: Exception) {
                SuResult(-1, emptyList(), e.message ?: e.toString())
            }
            if (!r.ok && r.err.isNotBlank()) {
                _task.value = _task.value?.let { it.copy(lines = (it.lines + "ERROR: ${r.message()}").takeLast(2000)) }
            }
            _task.value = _task.value?.copy(running = false, exitCode = r.exitCode)
            refreshStatus(context)
        }
    }

    fun clearTask() {
        if (_task.value?.running != true) _task.value = null
    }

    // ------------------------------------------------------------------ app exit

    /**
     * AntiGem is exiting (notification / drawer Exit): applies the chosen exit behavior. Blocks for a few seconds at
     * most (it runs right before the process ends).
     */
    /** A choice made in the Exit dialog for this one exit (null: the saved setting). */
    @Volatile
    var exitOverride: ChrootExitBehavior? = null

    fun onAppExit(context: Context) {
        if (!isActive(context)) return
        val behavior = exitOverride ?: exitBehavior(context)
        exitOverride = null
        if (behavior == ChrootExitBehavior.KEEP_RUNNING) return
        runBlocking {
            withTimeoutOrNull(6_000L) {
                when (behavior) {
                    ChrootExitBehavior.STOP_BRIDGE -> stopBridge(context)
                    ChrootExitBehavior.STOP_ALL -> stop(context)
                    else -> Unit
                }
            }
        }
    }

    /** Stops everything of the chroot (before the app's data is cleared, a reset, or switching to Termux). */
    fun stopAllBlocking(context: Context, timeoutMs: Long = 8_000L) {
        if (activeInstall(context) == null) return
        runBlocking { withTimeoutOrNull(timeoutMs) { stop(context) } }
    }

    const val ENV_TERMUX = "TERMUX"
    const val ENV_CHROOT = "UBUNTU_CHROOT"
}
