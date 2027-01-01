package ai.antigem.data.remote

import android.content.Context
import ai.antigem.BuildConfig
import ai.antigem.data.preferences.AuthPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import ai.antigem.data.agent.agy.RemoteAgyClient
import ai.antigem.data.agent.str
import kotlinx.serialization.json.JsonObject
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/**
 * What the connected IDE bridge (local or on a server) says about itself:
 *  - its version, which must be the app's version (the bridge is built with the app's version.json),
 *  - the Antigravity CLI (`agy`) on its machine: where it is, its `agy --version`, and a way to install it.
 */
object BridgeInfo {

    data class AgyCli(
        val installed: Boolean,
        val path: String,
        val version: String,
        /** False when the bridge cannot run its verified install here (Windows, externally pinned, or an operator-configured binary). */
        val installSupported: Boolean = true
    )
    data class Job(
        val kind: String,
        val running: Boolean,
        val exitCode: Int?,
        val id: String,
        /** "updated", "up_to_date", or empty on older bridges / account jobs. */
        val message: String = ""
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    const val appVersion: String = BuildConfig.VERSION_NAME

    private val _version = MutableStateFlow<String?>(null)
    /** Version reported by the connected bridge, or null while unknown / not connected. */
    val version: StateFlow<String?> = _version.asStateFlow()

    private val _agyCli = MutableStateFlow<AgyCli?>(null)
    val agyCli: StateFlow<AgyCli?> = _agyCli.asStateFlow()

    private val _agyError = MutableStateFlow<String?>(null)
    val agyError: StateFlow<String?> = _agyError.asStateFlow()

    private val _job = MutableStateFlow<Job?>(null)
    val job: StateFlow<Job?> = _job.asStateFlow()

    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    private fun base() = AuthPreferences.currentBridgeHttpUrl.trimEnd('/')

    /** Forget what was learned (the bridge went away or is about to restart). */
    fun reset() {
        jobWatch?.cancel()
        jobWatch = null
        _version.value = null
        _agyCli.value = null
        _job.value = null
        _agyError.value = null
    }

    /** Reads the bridge version (cheap; the health endpoint needs no token). */
    fun refreshVersion() {
        scope.launch {
            val v = runCatching {
                val req = Request.Builder().url("${base()}/api/health").get().build()
                AgyBridgeService.instance.fastClient.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) null else JSONObject(r.body?.string().orEmpty()).optString("version").takeIf { it.isNotBlank() }
                }
            }.getOrNull()
            if (v != null) _version.value = v
        }
    }

    fun refreshVersionIfUnknown() {
        if (_version.value == null) refreshVersion()
    }

    private val client by lazy { RemoteAgyClient() }
    private val updating = AtomicBoolean()
    private var jobWatch: kotlinx.coroutines.Job? = null
    private val _changes = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val changes: kotlinx.coroutines.flow.SharedFlow<Unit> = _changes

    internal fun parseJob(snapshot: JsonObject): Job? {
        val job = snapshot["job"] as? JsonObject ?: return null
        val kind = job.str("kind")?.takeIf { it == "install" || it == "update" } ?: return null
        return Job(kind, job.str("running") == "true", job.str("exitCode")?.toIntOrNull(), job.str("id").orEmpty(),
            job.str("message").orEmpty())
    }

    private val versionRe = Regex("""^v?\d+(\.\d+)+\S*$""")

    /** The version from `agy --version` (an older bridge may hand over the startup log line instead: "" then). */
    private fun agyVersionOf(raw: String): String =
        raw.lines().map { it.trim() }.firstOrNull { versionRe.matches(it) } ?: ""

    internal fun parseCli(snapshot: JsonObject) = AgyCli(
        snapshot.str("installed") == "true" && snapshot.str("verified") == "true",
        snapshot.str("path").orEmpty(), agyVersionOf(snapshot.str("version").orEmpty()),
        // Older bridges omit the field: they are gated by the "verified" check instead.
        snapshot.str("installSupported") != "false"
    )

    private const val INSTALL_MANUALLY =
        "Install a verified AGY release manually on the bridge host, set AGY_SHA512 from that trusted executable, then restart the bridge."

    private fun applyAgySnapshot(snapshot: JsonObject): Job? {
        val job = parseJob(snapshot)
        val cli = parseCli(snapshot)
        val previous = _agyCli.value
        val keepExisting = job?.running == true && previous?.installed == true &&
            ("verified" !in snapshot || !cli.installed)
        if (!keepExisting) _agyCli.value = cli
        val shown = _agyCli.value ?: cli
        _agyError.value = when {
            "verified" !in snapshot && job?.running != true ->
                "Update the bridge to install verified AGY releases."
            !shown.installSupported && !shown.installed -> INSTALL_MANUALLY
            else -> null
        }
        return job
    }

    fun refreshAgyCli(replaceRunningJob: Boolean = false, silent: Boolean = false) {
        if (!silent && !_checking.compareAndSet(false, true)) return
        scope.launch {
            val host = base()
            try {
                val snapshot = client.pinned(AuthPreferences.currentBridgeHttpUrl).cli()
                if (host != base()) return@launch
                val job = applyAgySnapshot(snapshot)
                if (replaceRunningJob || !updating.get()) {
                    _job.value = job
                    if (job?.running == true && !updating.get()) watchAgyJob(host)
                }
            } catch (_: Exception) {
                _agyError.value = "Cannot check the verified AGY installation."
            } finally {
                if (!silent) _checking.value = false
            }
        }
    }

    /** One silent poll loop for a job already running when this app started (local jobs poll in [runAgyJob]). */
    private fun watchAgyJob(host: String) {
        if (jobWatch?.isActive == true) return
        jobWatch = scope.launch {
            while (true) {
                delay(2_000)
                if (host != base() || updating.get()) return@launch
                val snapshot = runCatching {
                    client.pinned(AuthPreferences.currentBridgeHttpUrl).cli()
                }.getOrNull() ?: continue
                if (host != base() || updating.get()) return@launch
                val job = applyAgySnapshot(snapshot)
                _job.value = job
                if (job?.running != true) return@launch
            }
        }
    }

    fun installAgy(onFinished: (Boolean) -> Unit = {}) = runAgyJob("install", onFinished)

    fun updateAgy(context: Context, onFinished: ((Boolean) -> Unit)? = null) =
        runAgyJob("update") { onFinished?.invoke(it) }

    private fun runAgyJob(action: String, onFinished: (Boolean) -> Unit): kotlinx.coroutines.Job {
        val host = base()
        return scope.launch {
            if (!updating.compareAndSet(false, true)) {
                onFinished(false)
                return@launch
            }
            var success = false
            try {
                val client = client.pinned(AuthPreferences.currentBridgeHttpUrl)
                check(host == base())
                // Legacy bridges expose the same install route but modify the old executable.
                val snapshot = client.cli()
                check("verified" in snapshot && host == base())
                val beforeVersion = parseCli(snapshot).version
                if (!parseCli(snapshot).installSupported) {
                    // Never start a job the bridge will only refuse (Windows,
                    // externally pinned, or an operator-configured binary).
                    if (host == base()) _agyError.value = INSTALL_MANUALLY
                    return@launch
                }
                jobWatch?.cancel()
                jobWatch = null
                val started = requireNotNull(parseJob(client.cliAction(action)))
                check(started.id.isNotBlank() && started.kind == action)
                _job.value = started
                _agyError.value = null
                kotlinx.coroutines.withTimeout(630_000L) {
                    while (true) {
                        delay(1500)
                        check(host == base())
                        val snapshot = client.cli()
                        check(host == base())
                        val job = requireNotNull(parseJob(snapshot))
                        check(job.id == started.id)
                        if (!job.running) {
                            val cli = parseCli(snapshot)
                            _agyCli.value = cli
                            check(job.exitCode == 0 && cli.installed)
                            val noVersionChange = beforeVersion.isNotBlank() && cli.version == beforeVersion
                            _job.value = if (job.message.isBlank() && noVersionChange) job.copy(message = "up_to_date") else job
                            success = true
                            _changes.tryEmit(Unit)
                            break
                        }
                        _job.value = job
                    }
                }
            } catch (_: Exception) {
                if (host == base()) {
                    _agyError.value = "AGY $action failed. Refresh to check the verified release."
                    if (_job.value?.running == true) _job.value = null
                }
            } finally {
                updating.set(false)
                onFinished(success)
            }
        }
    }

    fun controlHub(action: String, onDone: (String?) -> Unit = {}) {
        scope.launch {
            val err = runCatching {
                require(action in setOf("start", "stop", "restart"))
                if (action != "start") client.stop().getOrThrow()
                if (action != "stop") client.start().getOrThrow()
            }.exceptionOrNull()?.message
            _changes.tryEmit(Unit)
            withContext(Dispatchers.Main) { onDone(err) }
        }
    }

    // -------------------------------------------------------------------------------- version comparison
    /** `-1` when the bridge is older than the app, `1` when newer, `0` when equal. */
    fun compareBridgeToApp(bridge: String): Int {
        if (bridge == appVersion) return 0
        // bridges built before versioning always reported a fixed "2.0.0": that is an old bridge, not a newer one
        if (bridge == LEGACY_VERSION) return -1
        return compareVersions(bridge, appVersion)
    }

    /** Compares versions like "2.0.4" and "2.0.4-beta.2" number by number; a beta comes before its release. */
    fun compareVersions(a: String, b: String): Int {
        fun numbers(v: String) = v.split('.').map { part -> part.filter(Char::isDigit).toIntOrNull() ?: 0 }
        fun compare(x: List<Int>, y: List<Int>): Int {
            for (i in 0 until maxOf(x.size, y.size)) {
                val p = x.getOrElse(i) { 0 }; val q = y.getOrElse(i) { 0 }
                if (p != q) return if (p < q) -1 else 1
            }
            return 0
        }
        val (aMain, aPre) = a.substringBefore('+').let { it.substringBefore('-') to it.substringAfter('-', "") }
        val (bMain, bPre) = b.substringBefore('+').let { it.substringBefore('-') to it.substringAfter('-', "") }
        compare(numbers(aMain), numbers(bMain)).let { if (it != 0) return it }
        return when {
            aPre == bPre -> 0
            aPre.isEmpty() -> 1 // a is the release, b a beta of it
            bPre.isEmpty() -> -1
            else -> compare(numbers(aPre), numbers(bPre))
        }
    }

    // -------------------------------------------------------------------------------- "Later"

    private const val LEGACY_VERSION = "2.0.0"

    private val _snoozedFor = MutableStateFlow<String?>(null)
    /** The bridge version whose update dialog was answered with "Later". Lives only until the app process ends, so the dialog comes back on the next launch. */
    val snoozedFor: StateFlow<String?> = _snoozedFor.asStateFlow()

    fun snooze(bridgeVersion: String) {
        _snoozedFor.value = bridgeVersion
    }

    // -------------------------------------------------------------------------------- agy minimum version

    /** The oldest agy AntiGem supports well: an older one gets a one-time "Update Antigravity CLI" dialog. */
    const val AGY_MIN_VERSION = "1.5.20"

    /** The installed agy is older than [AGY_MIN_VERSION] (false while its version is unknown). */
    fun isAgyOutdated(cli: AgyCli?): Boolean =
        cli != null && cli.installed && cli.version.isNotBlank() && compareVersions(cli.version, AGY_MIN_VERSION) < 0

    private val _agyUpdateSnoozed = MutableStateFlow(false)
    /** The agy update dialog was answered or closed: hidden until the app process ends. */
    val agyUpdateSnoozed: StateFlow<Boolean> = _agyUpdateSnoozed.asStateFlow()

    fun snoozeAgyUpdate() {
        _agyUpdateSnoozed.value = true
    }

    private const val AGY_PREFS = "agy_cli"
    private const val KEY_UPDATE_DECLINED_FOR = "update_declined_for"

    /** "No, don't ask again" was answered for this [AGY_MIN_VERSION]: a higher minimum asks once more. Reads disk. */
    fun isAgyUpdateDeclined(context: Context): Boolean =
        context.getSharedPreferences(AGY_PREFS, Context.MODE_PRIVATE).getString(KEY_UPDATE_DECLINED_FOR, null) == AGY_MIN_VERSION

    fun declineAgyUpdate(context: Context) {
        _agyUpdateSnoozed.value = true
        context.getSharedPreferences(AGY_PREFS, Context.MODE_PRIVATE).edit().putString(KEY_UPDATE_DECLINED_FOR, AGY_MIN_VERSION).apply()
    }
}
