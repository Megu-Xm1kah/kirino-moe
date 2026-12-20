package ai.antigem.data.local.chroot

import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.i18n.L
import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking

/**
 * The registry of the Ubuntu chroots on this phone: which rootfs folders AntiGem knows about and which one is the
 * runtime (the [installs] and [activePath] flows), their persistence, and the environment switch that follows them.
 *
 * It runs no root command: everything that talks to chrootctl is in [ChrootExec]. [ChrootManager] is the public API.
 */
object ChrootRegistry {
    private const val TAG = "ChrootManager"
    private const val KEY_INSTALLS = "installs"
    private const val KEY_ACTIVE = "active_path"
    private const val KEY_EXIT = "exit_behavior"

    private val _installs = MutableStateFlow<List<ChrootInstall>>(emptyList())
    val installs: StateFlow<List<ChrootInstall>> = _installs.asStateFlow()

    private val _activePath = MutableStateFlow<String?>(null)
    val activePath: StateFlow<String?> = _activePath.asStateFlow()

    @Volatile
    private var initialized = false
    private lateinit var appContext: Context

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            appContext = context.applicationContext
            val p = chrootPrefs(appContext)
            var list = ChrootInstall.listFromJson(p.getString(KEY_INSTALLS, null))
            var active = p.getString(KEY_ACTIVE, null)
            // the first chroot version: rootfs at /data/local/ubuntu, chosen with environment_type, nothing saved here
            if (list.isEmpty() && AuthPreferences(appContext).isChrootModeSync()) {
                list = listOf(
                    ChrootInstall(
                        path = ChrootManager.LEGACY_DIR, name = "ubuntu", os = "Ubuntu", arch = ChrootManager.defaultArch(),
                        user = AuthPreferences(appContext).getChrootUsernameSync(), uid = -1,
                        source = L.local.chrootManager.firstChrootVersion, createdAt = 0L, legacy = true
                    )
                )
                active = ChrootManager.LEGACY_DIR
                p.edit().putString(KEY_INSTALLS, ChrootInstall.listToJson(list)).putString(KEY_ACTIVE, active).apply()
            }
            _installs.value = list
            _activePath.value = active?.takeIf { a -> list.any { it.path == a } }
            initialized = true
        }
        // a chroot left running by the last app process (or entered by a terminal only) follows the network too
        if (isActive(appContext)) ChrootExec.watchDns(appContext)
    }

    private fun saveInstalls(context: Context, list: List<ChrootInstall>) {
        _installs.value = list
        chrootPrefs(context).edit().putString(KEY_INSTALLS, ChrootInstall.listToJson(list)).apply()
        // the file picker's "Kirino Ubuntu" location follows the installs
        ai.antigem.data.files.AntiGemDocumentsProvider.notifyRootsChanged(context)
    }

    /** Replaces the install list (e.g. with the refreshed details of a scan): persists it like any other change. */
    fun replaceInstalls(context: Context, list: List<ChrootInstall>) = saveInstalls(context, list)

    /** Refreshes the known installs from a [ChrootExec.scan] result: manifest details, a legacy install's os/arch. */
    fun refreshFromScan(context: Context, found: List<ChrootFound>) {
        init(context)
        val known = _installs.value.map { inst ->
            val f = found.firstOrNull { it.path == inst.path } ?: return@map inst
            if (f.hasManifest) f.toInstall() else inst.copy(os = f.os.ifBlank { inst.os }, arch = f.arch, legacy = true)
        }
        if (known != _installs.value) saveInstalls(context, known)
    }

    fun activeInstall(context: Context): ChrootInstall? {
        init(context)
        val path = _activePath.value ?: return null
        return _installs.value.firstOrNull { it.path == path }
    }

    /** The chroot is the phone's runtime and one is installed: the bridge and the terminals run in it. */
    fun isActive(context: Context): Boolean =
        AuthPreferences(context).isChrootModeSync() && activeInstall(context) != null

    /** [isActive] for code without a context (false before [init], which the Application calls). */
    fun isActiveNow(): Boolean = initialized && isActive(appContext)

    /** [activeInstall] for code without a context. */
    fun activeInstallNow(): ChrootInstall? = if (initialized) activeInstall(appContext) else null

    /** Makes [install] the runtime of this phone (Termux stays installed; switching back is one tap). */
    suspend fun activate(context: Context, install: ChrootInstall) {
        init(context)
        if (_installs.value.none { it.path == install.path }) saveInstalls(context, _installs.value + install)
        _activePath.value = install.path
        chrootPrefs(context).edit().putString(KEY_ACTIVE, install.path).apply()
        ai.antigem.data.files.AntiGemDocumentsProvider.notifyRootsChanged(context)
        val auth = AuthPreferences(context)
        auth.setEnvironmentType(ChrootManager.ENV_CHROOT)
        auth.applyLocalRuntimeUrls(chroot = true)
        auth.setChrootUsername(install.user)
        auth.setLocalToolsInstalled(true, "chroot:${install.name}")
        auth.setLocalToolsEnabled(true)
        auth.setTerminalToolEnabled(true)
    }

    /** Back to the Termux environment (the chroot keeps its files). */
    suspend fun useTermux(context: Context) {
        val auth = AuthPreferences(context)
        auth.setEnvironmentType(ChrootManager.ENV_TERMUX)
        auth.applyLocalRuntimeUrls(chroot = false)
    }

    /**
     * The normal build has no Linux bridge, so the chroot can't run in it, and Settings doesn't offer it there. When
     * the normal APK was installed over the chroot one, the phone goes back to AntiGem's own environment (once, at
     * app start) instead of trying a chroot that can never start. The chroot and its files stay as they are, for when
     * the chroot build is installed again.
     */
    fun leaveIfNotInThisBuild(context: Context) {
        if (ai.antigem.BuildConfig.HAS_CHROOT || !AuthPreferences(context).isChrootModeSync()) return
        Log.i(TAG, "this build has no Ubuntu chroot: the phone runs on Kirino's environment again")
        runBlocking { useTermux(context) }
    }

    fun setSelected(context: Context, path: String) {
        init(context)
        if (_installs.value.any { it.path == path }) {
            _activePath.value = path
            chrootPrefs(context).edit().putString(KEY_ACTIVE, path).apply()
            ai.antigem.data.files.AntiGemDocumentsProvider.notifyRootsChanged(context)
        }
    }

    /** Removes an install from AntiGem's list without touching its files. */
    fun forget(context: Context, path: String) {
        init(context)
        saveInstalls(context, _installs.value.filterNot { it.path == path })
        if (_activePath.value == path) {
            _activePath.value = _installs.value.firstOrNull()?.path
            chrootPrefs(context).edit().putString(KEY_ACTIVE, _activePath.value).apply()
            ai.antigem.data.files.AntiGemDocumentsProvider.notifyRootsChanged(context)
        }
    }

    fun exitBehavior(context: Context): ChrootExitBehavior =
        runCatching { ChrootExitBehavior.valueOf(chrootPrefs(context).getString(KEY_EXIT, null) ?: "") }
            .getOrDefault(ChrootExitBehavior.KEEP_RUNNING)

    fun setExitBehavior(context: Context, behavior: ChrootExitBehavior) {
        chrootPrefs(context).edit().putString(KEY_EXIT, behavior.name).apply()
    }

    fun addOrUpdate(context: Context, install: ChrootInstall) {
        init(context)
        saveInstalls(context, _installs.value.filterNot { it.path == install.path } + install)
    }
}

/** The shared preferences of the chroot runtime ("antigem_chroot"). */
internal fun chrootPrefs(context: Context) =
    context.applicationContext.getSharedPreferences("antigem_chroot", Context.MODE_PRIVATE)
