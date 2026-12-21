package ai.antigem.data.agents

import android.content.Context
import android.content.SharedPreferences
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.remote.BridgeInfo
import ai.antigem.data.remote.core.LocalDirectProxySelector
import ai.antigem.domain.model.AgentKind
import ai.antigem.i18n.L
import ai.antigem.ui.chat.ChatViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Checks the five harnesses' CLIs for updates and runs their updates, for the agents status menu.
 *
 * Installed versions come from where each harness already tracks them (the bridge for agy, the Claude account
 * manager, and each harness backend's status). The latest version comes from the same service each harness's own
 * installer asks: Claude's release endpoint, OpenCode's update API and Codex's GitHub release. agy has no public
 * version manifest the app can read, so it is offered as "update with agy's own updater"; DeepSeek Harness runs
 * on the remote dsh-bridge (external to this phone): its version is read from that bridge's status, but an
 * update is never run from here — it is updated on the host that runs it.
 */
object HarnessUpdateManager {

    /** The harnesses this menu updates, in display order. */
    val HARNESSES: List<AgentKind> = listOf(AgentKind.AGY, AgentKind.CLAUDE, AgentKind.OPENCODE, AgentKind.CODEX, AgentKind.DSH)

    enum class Status {
        IDLE,
        CHECKING,
        UP_TO_DATE,
        UPDATE_AVAILABLE,
        /** The harness can update, but no remote version could be read: show the installed one and an Update button. */
        CHECK_ONLY,
        UPDATING,
        UPDATED,
        NOT_INSTALLED,
        ERROR
    }

    data class HarnessUpdateItem(
        val installedVersion: String? = null,
        val latestVersion: String? = null,
        val status: Status = Status.IDLE,
        val message: String? = null,
        /** False when this machine may not run the update (agy on a connected PC; DSH, which is remote). */
        val canUpdate: Boolean = true
    )

    private const val PREFS = "harness_update_prefs"
    private const val KEY_SELECTED = "selected"
    private const val TIMEOUT_MS = 8_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .proxySelector(LocalDirectProxySelector)
            .connectTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }

    @Volatile
    private var prefs: SharedPreferences? = null

    private val _selectedHarnesses = MutableStateFlow(HARNESSES.toSet())
    /** The harnesses included in checks; persisted across restarts. */
    val selectedHarnesses: StateFlow<Set<AgentKind>> = _selectedHarnesses.asStateFlow()

    private val _items = MutableStateFlow<Map<AgentKind, HarnessUpdateItem>>(emptyMap())
    val items: StateFlow<Map<AgentKind, HarnessUpdateItem>> = _items.asStateFlow()

    private val checkLock = Any()
    private var checkJob: Job? = null

    /** Which check last claimed a harness row: an older, cancelled check may not publish over it. */
    private var checkSeq = 0L
    private val activeUpdates = mutableSetOf<AgentKind>()

    private fun isUpdating(kind: AgentKind): Boolean = synchronized(activeUpdates) { kind in activeUpdates }

    /**
     * Cancels the running check and invalidates its ownership, clearing the rows it left on "Checking".
     * Called with [checkLock] held.
     */
    private fun cancelCheckLocked() {
        checkJob?.cancel()
        checkJob = null
        checkSeq++
        _items.update { map ->
            map.mapValues { (_, item) -> if (item.status == Status.CHECKING) item.copy(status = Status.IDLE) else item }
        }
    }

    fun init(context: Context) {
        if (prefs != null) return
        synchronized(this) {
            if (prefs != null) return
            val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            prefs = p
            val saved = p.getStringSet(KEY_SELECTED, null)
            _selectedHarnesses.value = saved
                ?.mapNotNull { name -> runCatching { AgentKind.valueOf(name) }.getOrNull() }
                ?.filter { it in HARNESSES }
                ?.toSet()
                ?: HARNESSES.toSet()
        }
    }

    /** Includes [kind] in checks, or leaves it out; saved immediately. */
    fun toggleHarness(context: Context, kind: AgentKind) {
        init(context)
        _selectedHarnesses.update { current -> if (kind in current) current - kind else current + kind }
        prefs?.edit()?.putStringSet(KEY_SELECTED, _selectedHarnesses.value.map { it.name }.toSet())?.apply()
    }

    /** Checks every selected harness in parallel; an earlier check is cancelled. */
    fun checkForUpdates(context: Context, viewModel: ChatViewModel) {
        val app = context.applicationContext
        init(app)
        synchronized(checkLock) {
            cancelCheckLocked()
            val id = checkSeq
            checkJob = scope.launch { runCheck(id, viewModel) }
        }
    }

    private suspend fun runCheck(id: Long, viewModel: ChatViewModel) {
        val kinds = _selectedHarnesses.value
        // Claim the selected rows (never one that is updating) and clear rows an older check left behind.
        synchronized(checkLock) {
            if (checkSeq != id) return
            _items.update { map ->
                // rows an older check left behind
                var next = map.mapValues { (kind, item) ->
                    if (kind !in kinds && item.status == Status.CHECKING) item.copy(status = Status.IDLE) else item
                }
                // every selected harness appears at once, including the ones with no row yet
                kinds.forEach { kind ->
                    val item = next[kind]
                    if (item?.status != Status.UPDATING && !isUpdating(kind)) {
                        next = next + (kind to (item ?: HarnessUpdateItem()).copy(
                            status = Status.CHECKING,
                            latestVersion = null,
                            message = null
                        ))
                    }
                }
                next
            }
        }
        try {
            refreshInstalled(viewModel)
            coroutineScope {
                kinds
                    .filter { !isUpdating(it) }
                    .map { kind -> async(Dispatchers.IO) { checkOne(id, viewModel, kind) } }
                    .forEach { it.await() }
            }
        } catch (e: Throwable) {
            // An unexpected failure used to disappear: the finally pass reset every row to idle, so the
            // menu looked like the tap did nothing. Show the error on the rows it left hanging instead.
            if (e is kotlinx.coroutines.CancellationException) throw e
            synchronized(checkLock) {
                if (checkSeq == id) {
                    _items.update { map ->
                        map.mapValues { (kind, item) ->
                            if (kind in kinds && item.status == Status.CHECKING) {
                                item.copy(status = Status.ERROR, message = shortError(e))
                            } else item
                        }
                    }
                }
            }
        } finally {
            // Cancelled without a newer check: nothing may stay on "Checking".
            synchronized(checkLock) {
                if (checkSeq == id) {
                    _items.update { map ->
                        map.mapValues { (kind, item) ->
                            if (kind in kinds && item.status == Status.CHECKING) item.copy(status = Status.IDLE) else item
                        }
                    }
                }
            }
        }
    }

    /** Updates one harness (no-op while its update already runs). */
    fun updateHarness(context: Context, viewModel: ChatViewModel, kind: AgentKind) {
        val app = context.applicationContext
        init(app)
        synchronized(checkLock) { cancelCheckLocked() }
        scope.launch { runUpdate(app, viewModel, kind) }
    }

    /** Updates every harness that has a newer version, one after another. */
    fun updateAllAvailable(context: Context, viewModel: ChatViewModel) {
        val app = context.applicationContext
        init(app)
        synchronized(checkLock) { cancelCheckLocked() }
        scope.launch {
            val selected = _selectedHarnesses.value
            _items.value
                .filter { (kind, item) -> kind in selected && item.status == Status.UPDATE_AVAILABLE && item.canUpdate }
                .keys
                .toList()
                .forEach { kind -> runUpdate(app, viewModel, kind) }
        }
    }

    // --------------------------------------------------------------------------------------------- checking

    private suspend fun refreshInstalled(viewModel: ChatViewModel) {
        if (BridgeInfo.agyCli.value == null) BridgeInfo.refreshAgyCli()
        if (viewModel.claudeAccount.status.value == null) viewModel.claudeAccount.refreshStatus()
        coroutineScope {
            launch { runCatching { viewModel.openCodeBackend.refreshStatus() } }
            launch { runCatching { viewModel.codexBackend.refreshStatus() } }
            launch { runCatching { viewModel.dshBackend.refreshStatus() } }
        }
        withTimeoutOrNull(4_000) {
            while (BridgeInfo.agyCli.value == null || viewModel.claudeAccount.status.value == null) delay(200)
        }
    }

    private suspend fun checkOne(id: Long, viewModel: ChatViewModel, kind: AgentKind) {
        // an update that started meanwhile owns this harness's state
        if (isUpdating(kind)) return
        val installed = installedVersion(kind, viewModel)
        val present = isInstalled(kind, viewModel)
        val latestResult = runCatching { latestVersion(kind, viewModel) }
        val latest = latestResult.getOrNull()
        // DSH is remote/external: shown for its version, never updated from this phone (no local Termux update).
        val canUpdate = !(kind == AgentKind.AGY && AuthPreferences.pcOverride != null) && kind != AgentKind.DSH
        val comparison = if (latest != null && installed != null) compareSemver(latest, installed) else null
        val item = when {
            present == false -> HarnessUpdateItem(status = Status.NOT_INSTALLED)
            installed == null -> HarnessUpdateItem(
                status = Status.ERROR,
                message = L.agents.agentStatusUi.couldNotReadTheInstalledVersion
            )
            comparison != null && comparison > 0 -> HarnessUpdateItem(
                installedVersion = installed,
                latestVersion = latest,
                status = Status.UPDATE_AVAILABLE,
                message = remoteNote(kind),
                canUpdate = canUpdate
            )
            comparison != null -> HarnessUpdateItem(installedVersion = installed, latestVersion = latest, status = Status.UP_TO_DATE)
            latest != null -> HarnessUpdateItem(
                installedVersion = installed,
                latestVersion = latest,
                status = Status.CHECK_ONLY,
                message = remoteNote(kind) ?: L.common.failed,
                canUpdate = canUpdate
            )
            else -> HarnessUpdateItem(
                installedVersion = installed,
                status = Status.CHECK_ONLY,
                message = latestResult.exceptionOrNull()?.let { shortError(it) },
                canUpdate = canUpdate
            )
        }
        // publish only if this check still owns the row and no update took it over meanwhile
        synchronized(checkLock) {
            if (checkSeq != id) return
            _items.update { map ->
                if (map[kind]?.status == Status.UPDATING || isUpdating(kind)) map else map + (kind to item)
            }
        }
    }

    private fun installedVersion(kind: AgentKind, vm: ChatViewModel): String? = when (kind) {
        AgentKind.AGY -> BridgeInfo.agyCli.value?.takeIf { it.installed }?.version?.takeIf { it.isNotBlank() }
        AgentKind.CLAUDE -> vm.claudeAccount.status.value?.takeIf { it.installed }?.version?.takeIf { it.isNotBlank() }
        AgentKind.OPENCODE -> vm.openCodeBackend.status.value?.takeIf { it.installed }?.version?.takeIf { it.isNotBlank() }
        AgentKind.CODEX -> vm.codexBackend.status.value?.takeIf { it.installed }?.version?.takeIf { it.isNotBlank() }
        AgentKind.DSH -> vm.dshBackend.status.value?.takeIf { it.installed }?.version?.takeIf { it.isNotBlank() }
        AgentKind.FX, AgentKind.LOCAL -> null
    }

    /** True / false when known, null when the harness's status could not be read. */
    private fun isInstalled(kind: AgentKind, vm: ChatViewModel): Boolean? = when (kind) {
        AgentKind.AGY -> BridgeInfo.agyCli.value?.installed
        AgentKind.CLAUDE -> vm.claudeAccount.status.value?.installed
        AgentKind.OPENCODE -> vm.openCodeBackend.status.value?.installed
        AgentKind.CODEX -> vm.codexBackend.status.value?.installed
        AgentKind.DSH -> vm.dshBackend.status.value?.installed
        AgentKind.FX, AgentKind.LOCAL -> null
    }

    /** The newest version from the same source each harness's own installer asks; null when there is none to read. */
    private suspend fun latestVersion(kind: AgentKind, vm: ChatViewModel): String? = when (kind) {
        // agy's release manifest is platform specific and agy updates itself: no clean public "latest" to read.
        AgentKind.AGY -> null
        AgentKind.CLAUDE -> getText("https://downloads.claude.ai/claude-code-releases/latest")
        AgentKind.OPENCODE -> getJson("https://opencode.ai/update/api/latest/cli/npm")?.optString("version")?.takeIf { it.isNotBlank() }
        AgentKind.CODEX -> getJson("https://api.github.com/repos/openai/codex/releases/latest")
            ?.optString("tag_name")
            ?.removePrefix("rust-v")
            ?.removePrefix("v")
            ?.takeIf { it.isNotBlank() }
        // the bridge pins the dsh version it supports, and its status carries that pin.
        AgentKind.DSH -> vm.dshBackend.status.value?.pinned_version?.takeIf { it.isNotBlank() }
        AgentKind.FX, AgentKind.LOCAL -> null
    }

    private fun getText(url: String): String? = http.newCall(
        Request.Builder().url(url).header("User-Agent", "Kirino").get().build()
    ).execute().use { r -> if (!r.isSuccessful) error("HTTP ${r.code}") else r.body?.string()?.trim()?.takeIf { it.isNotEmpty() } }

    private fun getJson(url: String): JSONObject? {
        val text = http.newCall(
            Request.Builder()
                .url(url)
                .header("User-Agent", "Kirino")
                .header("Accept", "application/json")
                .get()
                .build()
        ).execute().use { r -> if (!r.isSuccessful) error("HTTP ${r.code}") else r.body?.string() }
        return text?.let { JSONObject(it) }
    }

    // --------------------------------------------------------------------------------------------- updating

    /** True while the harness's backend already runs an install/update (the jobs carry no stable id). */
    private fun jobRunning(kind: AgentKind, vm: ChatViewModel): Boolean = when (kind) {
        AgentKind.AGY -> BridgeInfo.job.value?.running == true
        AgentKind.CLAUDE -> vm.claudeConfig.cliJob.value?.running == true
        AgentKind.OPENCODE -> vm.openCodeBackend.cliJob.value?.running == true
        AgentKind.CODEX -> vm.codexBackend.cliJob.value?.running == true
        AgentKind.DSH -> vm.dshBackend.cliJob.value?.running == true
        AgentKind.FX, AgentKind.LOCAL -> false
    }

    private suspend fun runUpdate(context: Context, vm: ChatViewModel, kind: AgentKind) {
        synchronized(activeUpdates) {
            if (!activeUpdates.add(kind)) return
        }
        // completed by the backend for this exact run, not guessed from a polled job
        val finished = CompletableDeferred<Boolean>()
        var backendJob: Job? = null
        try {
            if (kind == AgentKind.AGY && AuthPreferences.pcOverride != null) {
                setItem(kind) { it.copy(status = Status.CHECK_ONLY, message = L.agents.agentStatusUi.agyUpdatesAreDisabledOnThisPc) }
                return
            }
            if (kind == AgentKind.DSH) {
                // remote/external: never run a (local Termux) update for DSH from this phone
                setItem(kind) { it.copy(status = Status.CHECK_ONLY, canUpdate = false, message = remoteNote(kind)) }
                return
            }
            if (isInstalled(kind, vm) == false) {
                setItem(kind) { it.copy(status = Status.NOT_INSTALLED, message = null) }
                return
            }
            if (jobRunning(kind, vm)) {
                // the cached job may be stale: a job that already finished remotely must not block a retry
                refreshJobStatus(kind, vm)
            }
            if (jobRunning(kind, vm)) {
                // a second update could only alias the running job
                setItem(kind) { it.copy(status = Status.ERROR, message = L.common.failed) }
                return
            }
            val previousInstalled = installedVersion(kind, vm)
            setItem(kind) { it.copy(status = Status.UPDATING, message = null) }
            val started = runCatching { startUpdate(context, vm, kind) { ok -> finished.complete(ok) } }
            backendJob = started.getOrNull()
            if (started.isFailure) {
                setItem(kind) {
                    it.copy(status = Status.ERROR, message = L.agents.agentStatusUi.couldNotStartTheUpdate(shortError(started.exceptionOrNull()!!)))
                }
                return
            }
            val ok = withTimeoutOrNull(600_000L) { finished.await() }
            if (ok == null) {
                setItem(kind) { it.copy(status = Status.ERROR, message = L.agents.agentStatusUi.updateTimedOut) }
                return
            }
            if (!ok) {
                setItem(kind) { it.copy(status = Status.ERROR, message = L.common.failed) }
                return
            }
            refreshOne(kind, vm)
            val installed = installedVersion(kind, vm)
            val latest = _items.value[kind]?.latestVersion
            // null means "not comparable" (an unparseable version), never "equal"
            val toLatest = if (latest != null && installed != null) compareSemver(installed, latest) else null
            val advanced = if (previousInstalled != null && installed != null) compareSemver(installed, previousInstalled) else null
            setItem(kind) {
                when {
                    installed == null -> it.copy(status = Status.ERROR, message = L.agents.agentStatusUi.couldNotReadTheInstalledVersion)
                    // a known latest must be compared, and the answer trusted, only when both parse
                    latest != null && toLatest == null -> it.copy(status = Status.ERROR, message = L.common.failed)
                    toLatest != null && toLatest >= 0 -> it.copy(
                        installedVersion = installed,
                        latestVersion = installed,
                        // the version did not move: it was already the latest before the update
                        status = if (advanced != null && advanced <= 0) Status.UP_TO_DATE else Status.UPDATED,
                        message = null
                    )
                    toLatest != null -> it.copy(
                        installedVersion = installed,
                        status = Status.ERROR,
                        message = L.common.failed
                    )
                    // no latest to compare with (agy): Updated only when the version really advanced
                    advanced == null -> it.copy(status = Status.ERROR, message = L.common.failed)
                    advanced > 0 -> it.copy(
                        installedVersion = installed,
                        latestVersion = installed,
                        status = Status.UPDATED,
                        message = null
                    )
                    else -> it.copy(installedVersion = installed, status = Status.UP_TO_DATE, message = null)
                }
            }
        } finally {
            // the callback can complete before the backend's own finally: always join it before the guard is released
            withContext(NonCancellable) {
                if (!finished.isCompleted) backendJob?.cancel()
                backendJob?.join()
            }
            synchronized(activeUpdates) { activeUpdates.remove(kind) }
        }
    }

    /** Re-reads the backend's CLI job so a stale cached "running" cannot block a retry. */
    private suspend fun refreshJobStatus(kind: AgentKind, vm: ChatViewModel) {
        when (kind) {
            AgentKind.AGY -> {
                BridgeInfo.refreshAgyCli(replaceRunningJob = true)
                delay(250)
                withTimeoutOrNull(5_000) { while (BridgeInfo.checking.value) delay(100) }
            }
            AgentKind.CLAUDE -> {
                vm.claudeConfig.refreshCliJob()
                withTimeoutOrNull(3_000) { while (jobRunning(kind, vm)) delay(150) }
            }
            AgentKind.OPENCODE -> {
                vm.openCodeBackend.refreshCliJob()
                withTimeoutOrNull(3_000) { while (jobRunning(kind, vm)) delay(150) }
            }
            AgentKind.CODEX -> {
                vm.codexBackend.refreshCliJob()
                withTimeoutOrNull(3_000) { while (jobRunning(kind, vm)) delay(150) }
            }
            AgentKind.DSH -> {
                vm.dshBackend.refreshCliJob()
                withTimeoutOrNull(3_000) { while (jobRunning(kind, vm)) delay(150) }
            }
            AgentKind.FX, AgentKind.LOCAL -> Unit
        }
    }

    private fun startUpdate(context: Context, vm: ChatViewModel, kind: AgentKind, onFinished: (Boolean) -> Unit): Job? = when (kind) {
        AgentKind.AGY -> BridgeInfo.updateAgy(context, onFinished)
        AgentKind.CLAUDE -> vm.claudeConfig.startCliJob("update", onFinished)
        AgentKind.OPENCODE -> vm.openCodeBackend.startCliJob("update", onFinished)
        AgentKind.CODEX -> vm.codexBackend.startCliJob("update", onFinished)
        // DSH runs on the remote bridge: no update is ever started for it from this phone (see runUpdate's guard).
        AgentKind.DSH -> {
            onFinished(false)
            null
        }
        AgentKind.FX, AgentKind.LOCAL -> {
            onFinished(false)
            null
        }
    }

    private suspend fun refreshOne(kind: AgentKind, vm: ChatViewModel) {
        when (kind) {
            // the agy update job already wrote the new agy version; ask again only if it is unknown
            AgentKind.AGY -> if (BridgeInfo.agyCli.value == null) {
                BridgeInfo.refreshAgyCli()
                withTimeoutOrNull(5_000) { while (BridgeInfo.agyCli.value == null) delay(200) }
            }
            AgentKind.CLAUDE -> {
                val old = vm.claudeAccount.status.value?.version
                vm.claudeAccount.refreshStatus()
                withTimeoutOrNull(5_000) { while (vm.claudeAccount.status.value?.version == old) delay(200) }
            }
            AgentKind.OPENCODE -> runCatching { vm.openCodeBackend.refreshStatus() }
            AgentKind.CODEX -> runCatching { vm.codexBackend.refreshStatus() }
            AgentKind.DSH -> runCatching { vm.dshBackend.refreshStatus() }
            AgentKind.FX, AgentKind.LOCAL -> Unit
        }
    }

    /** Why DSH shows no Update button: it runs on the remote bridge and is updated there. Null for local harnesses. */
    private fun remoteNote(kind: AgentKind): String? =
        if (kind == AgentKind.DSH) "Runs on the remote server: update DeepSeek Harness there, not from this phone." else null

    private fun setItem(kind: AgentKind, transform: (HarnessUpdateItem) -> HarnessUpdateItem) {
        _items.update { map -> map + (kind to transform(map[kind] ?: HarnessUpdateItem())) }
    }

    private fun shortError(t: Throwable): String =
        (t.message ?: t.javaClass.simpleName).lineSequence().firstOrNull()?.take(120) ?: t.javaClass.simpleName

    // --------------------------------------------------------------------------------------------- versions

    /** Core and pre-release identifiers are kept as text: a number may be bigger than an Int. */
    private data class Semver(val core: List<String>, val pre: List<String>)

    // SemVer is ASCII only: Char.isDigit() / isLetterOrDigit() would also accept Unicode digits and letters.
    private fun isNumericIdentifier(id: String) = id.isNotEmpty() && id.all { it in '0'..'9' }

    private fun validIdentifier(id: String) =
        id.isNotEmpty() && id.all { it in '0'..'9' || it in 'A'..'Z' || it in 'a'..'z' || it == '-' }

    /** SemVer 2.0: exactly `MAJOR.MINOR.PATCH[-prerelease][+build]`; null when the text is not a version. */
    private fun parseSemver(raw: String): Semver? {
        var text = raw.trim()
        if (text.startsWith("v") || text.startsWith("V")) text = text.substring(1)
        if (text.isEmpty()) return null
        val plus = text.indexOf('+')
        val main = if (plus >= 0) text.substring(0, plus) else text
        if (plus >= 0) {
            val build = text.substring(plus + 1)
            if (build.isEmpty()) return null
            if (!build.split('.').all { validIdentifier(it) }) return null
        }
        val dash = main.indexOf('-')
        val coreText = if (dash >= 0) main.substring(0, dash) else main
        val preText = if (dash >= 0) main.substring(dash + 1) else null
        val coreParts = coreText.split('.')
        if (coreParts.size != 3) return null
        val core = coreParts.map { part ->
            if (part.isEmpty() || !isNumericIdentifier(part)) return null
            if (part.length > 1 && part[0] == '0') return null // no leading zeros in SemVer
            part
        }
        val pre = if (preText == null) emptyList() else {
            if (preText.isEmpty()) return null
            preText.split('.').map { id ->
                if (!validIdentifier(id)) return null
                // numeric identifiers have no leading zeros in SemVer
                if (isNumericIdentifier(id) && id.length > 1 && id[0] == '0') return null
                id
            }
        }
        return Semver(core, pre)
    }

    /** Compares two non-negative decimal strings without converting them to an Int (no overflow). */
    private fun compareNumeric(x: String, y: String): Int =
        if (x.length != y.length) x.length.compareTo(y.length) else x.compareTo(y)

    /**
     * Compares two versions with SemVer 2.0 rules: [compareSemver]("1.10.0", "1.9.0") > 0, `rc.1` is below `rc.2`,
     * `alpha.1` below `rc.1`, and a pre-release below its release. Null when either text is not a version.
     */
    fun compareSemver(a: String, b: String): Int? {
        val x = parseSemver(a) ?: return null
        val y = parseSemver(b) ?: return null
        for (i in 0 until 3) {
            val cmp = compareNumeric(x.core[i], y.core[i])
            if (cmp != 0) return cmp
        }
        // release > pre-release
        if (x.pre.isEmpty() && y.pre.isEmpty()) return 0
        if (x.pre.isEmpty()) return 1
        if (y.pre.isEmpty()) return -1
        for (i in 0 until maxOf(x.pre.size, y.pre.size)) {
            // a shorter set of identifiers is lower when all shared ones are equal
            if (i >= x.pre.size) return -1
            if (i >= y.pre.size) return 1
            val p = x.pre[i]
            val q = y.pre[i]
            val pn = isNumericIdentifier(p)
            val qn = isNumericIdentifier(q)
            val cmp = when {
                pn && qn -> compareNumeric(p, q)
                pn -> -1 // numeric identifiers are below alphanumeric ones
                qn -> 1
                else -> p.compareTo(q)
            }
            if (cmp != 0) return cmp
        }
        return 0
    }
}
