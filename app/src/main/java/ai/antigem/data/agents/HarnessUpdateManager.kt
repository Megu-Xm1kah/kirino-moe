package ai.antigem.data.agents

import android.content.Context
import android.content.SharedPreferences
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.remote.BridgeInfo
import ai.antigem.data.remote.core.LocalDirectProxySelector
import ai.antigem.domain.model.AgentKind
import ai.antigem.i18n.L
import ai.antigem.ui.chat.ChatViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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
 * version manifest the app can read, so it is offered as "update with agy's own updater"; DeepSeek Harness is pinned
 * by the bridge, so its status already carries the version an update installs.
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
        /** False when this machine may not run the update (agy on a connected PC). */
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

    private var checkJob: Job? = null
    private val activeUpdates = mutableSetOf<AgentKind>()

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
        checkJob?.cancel()
        checkJob = scope.launch {
            val kinds = _selectedHarnesses.value
            kinds.forEach { kind ->
                _items.update { map ->
                    val old = map[kind] ?: HarnessUpdateItem()
                    map + (kind to old.copy(status = Status.CHECKING, latestVersion = null, message = null))
                }
            }
            refreshInstalled(viewModel)
            coroutineScope {
                kinds.map { kind -> async(Dispatchers.IO) { checkOne(viewModel, kind) } }.forEach { it.await() }
            }
        }
    }

    /** Updates one harness (no-op while its update already runs). */
    fun updateHarness(context: Context, viewModel: ChatViewModel, kind: AgentKind) {
        val app = context.applicationContext
        init(app)
        checkJob?.cancel()
        scope.launch { runUpdate(app, viewModel, kind) }
    }

    /** Updates every harness that has a newer version, one after another. */
    fun updateAllAvailable(context: Context, viewModel: ChatViewModel) {
        val app = context.applicationContext
        init(app)
        checkJob?.cancel()
        scope.launch {
            _items.value
                .filter { (_, item) -> item.status == Status.UPDATE_AVAILABLE && item.canUpdate }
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

    private suspend fun checkOne(viewModel: ChatViewModel, kind: AgentKind) {
        // an update that started meanwhile owns this harness's state
        if (synchronized(activeUpdates) { kind in activeUpdates }) return
        val installed = installedVersion(kind, viewModel)
        val present = isInstalled(kind, viewModel)
        val latestResult = runCatching { latestVersion(kind, viewModel) }
        val latest = latestResult.getOrNull()
        val canUpdate = !(kind == AgentKind.AGY && AuthPreferences.pcOverride != null)
        val item = when {
            present == false -> HarnessUpdateItem(status = Status.NOT_INSTALLED)
            installed == null -> HarnessUpdateItem(
                status = Status.ERROR,
                message = L.agents.agentStatusUi.couldNotReadTheInstalledVersion
            )
            latest != null && compareSemver(latest, installed) > 0 -> HarnessUpdateItem(
                installedVersion = installed,
                latestVersion = latest,
                status = Status.UPDATE_AVAILABLE,
                canUpdate = canUpdate
            )
            latest != null -> HarnessUpdateItem(installedVersion = installed, latestVersion = latest, status = Status.UP_TO_DATE)
            else -> HarnessUpdateItem(
                installedVersion = installed,
                status = Status.CHECK_ONLY,
                message = latestResult.exceptionOrNull()?.let { shortError(it) },
                canUpdate = canUpdate
            )
        }
        _items.update { it + (kind to item) }
    }

    private fun installedVersion(kind: AgentKind, vm: ChatViewModel): String? = when (kind) {
        AgentKind.AGY -> BridgeInfo.agyCli.value?.takeIf { it.installed }?.version?.takeIf { it.isNotBlank() }
        AgentKind.CLAUDE -> vm.claudeAccount.status.value?.takeIf { it.installed }?.version?.takeIf { it.isNotBlank() }
        AgentKind.OPENCODE -> vm.openCodeBackend.status.value?.takeIf { it.installed }?.version?.takeIf { it.isNotBlank() }
        AgentKind.CODEX -> vm.codexBackend.status.value?.takeIf { it.installed }?.version?.takeIf { it.isNotBlank() }
        AgentKind.DSH -> vm.dshBackend.status.value?.takeIf { it.installed }?.version?.takeIf { it.isNotBlank() }
        AgentKind.LOCAL -> null
    }

    /** True / false when known, null when the harness's status could not be read. */
    private fun isInstalled(kind: AgentKind, vm: ChatViewModel): Boolean? = when (kind) {
        AgentKind.AGY -> BridgeInfo.agyCli.value?.installed
        AgentKind.CLAUDE -> vm.claudeAccount.status.value?.installed
        AgentKind.OPENCODE -> vm.openCodeBackend.status.value?.installed
        AgentKind.CODEX -> vm.codexBackend.status.value?.installed
        AgentKind.DSH -> vm.dshBackend.status.value?.installed
        AgentKind.LOCAL -> null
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
        AgentKind.LOCAL -> null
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

    private data class JobView(val running: Boolean, val exitCode: Int?, val log: String, val token: Any)

    private suspend fun runUpdate(context: Context, vm: ChatViewModel, kind: AgentKind) {
        synchronized(activeUpdates) {
            if (!activeUpdates.add(kind)) return
        }
        try {
            if (kind == AgentKind.AGY && AuthPreferences.pcOverride != null) {
                setItem(kind) { it.copy(status = Status.CHECK_ONLY, message = L.agents.agentStatusUi.agyUpdatesAreDisabledOnThisPc) }
                return
            }
            if (isInstalled(kind, vm) == false) {
                setItem(kind) { it.copy(status = Status.NOT_INSTALLED, message = null) }
                return
            }
            setItem(kind) { it.copy(status = Status.UPDATING, message = null) }
            val started = runCatching { startUpdate(context, vm, kind) }
            if (started.isFailure) {
                setItem(kind) {
                    it.copy(status = Status.ERROR, message = L.agents.agentStatusUi.couldNotStartTheUpdate(shortError(started.exceptionOrNull()!!)))
                }
                return
            }
            val finished = awaitJob(kind, vm)
            if (finished == null) {
                setItem(kind) { it.copy(status = Status.ERROR, message = L.agents.agentStatusUi.updateTimedOut) }
                return
            }
            if (finished.exitCode != 0) {
                setItem(kind) { it.copy(status = Status.ERROR, message = L.agents.agentStatusUi.updateFailedWithExit(finished.exitCode ?: -1)) }
                return
            }
            refreshOne(kind, vm)
            val installed = installedVersion(kind, vm)
            setItem(kind) {
                it.copy(
                    installedVersion = installed ?: it.installedVersion,
                    latestVersion = installed ?: it.latestVersion,
                    status = Status.UPDATED,
                    message = null
                )
            }
        } finally {
            synchronized(activeUpdates) { activeUpdates.remove(kind) }
        }
    }

    private fun startUpdate(context: Context, vm: ChatViewModel, kind: AgentKind) {
        when (kind) {
            AgentKind.AGY -> BridgeInfo.updateAgy(context)
            AgentKind.CLAUDE -> vm.claudeConfig.startCliJob("update")
            AgentKind.OPENCODE -> vm.openCodeBackend.startCliJob("update")
            AgentKind.CODEX -> vm.codexBackend.startCliJob("update")
            AgentKind.DSH -> vm.dshBackend.startCliJob("update")
            AgentKind.LOCAL -> Unit
        }
    }

    /** Waits for the harness's update job to appear (a minute) and finish (ten); null on timeout. */
    private suspend fun awaitJob(kind: AgentKind, vm: ChatViewModel): JobView? {
        val before = jobOf(kind, vm)?.token
        val appearDeadline = System.currentTimeMillis() + 60_000
        var running: JobView? = null
        while (System.currentTimeMillis() < appearDeadline) {
            delay(1_000)
            val job = jobOf(kind, vm) ?: continue
            if (job.running) {
                running = job
                break
            }
            // a job that started and finished between two polls
            if (job.token !== before) return job
        }
        if (running == null) return null
        val finishDeadline = System.currentTimeMillis() + 10 * 60_000
        while (System.currentTimeMillis() < finishDeadline) {
            delay(1_000)
            val job = jobOf(kind, vm) ?: continue
            if (!job.running) return job
        }
        return null
    }

    private fun jobOf(kind: AgentKind, vm: ChatViewModel): JobView? = when (kind) {
        AgentKind.AGY -> BridgeInfo.job.value?.let { JobView(it.running, it.exitCode, it.log, it) }
        AgentKind.CLAUDE -> vm.claudeConfig.cliJob.value?.let { JobView(it.running, it.exit_code, it.log, it) }
        AgentKind.OPENCODE -> vm.openCodeBackend.cliJob.value?.let { JobView(it.running, it.exit_code, it.log, it) }
        AgentKind.CODEX -> vm.codexBackend.cliJob.value?.let { JobView(it.running, it.exit_code, it.log, it) }
        AgentKind.DSH -> vm.dshBackend.cliJob.value?.let { JobView(it.running, it.exit_code, it.log, it) }
        AgentKind.LOCAL -> null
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
            AgentKind.LOCAL -> Unit
        }
    }

    private fun setItem(kind: AgentKind, transform: (HarnessUpdateItem) -> HarnessUpdateItem) {
        _items.update { map -> map + (kind to transform(map[kind] ?: HarnessUpdateItem())) }
    }

    private fun shortError(t: Throwable): String =
        (t.message ?: t.javaClass.simpleName).lineSequence().firstOrNull()?.take(120) ?: t.javaClass.simpleName

    // --------------------------------------------------------------------------------------------- versions

    /**
     * Compares two versions number by number ([compareSemver]("1.10.0", "1.9.0") > 0). A leading `v`, build metadata
     * after `+` and a pre-release suffix (`-rc.1`) are handled: a pre-release comes before its release.
     */
    fun compareSemver(a: String, b: String): Int {
        fun parse(raw: String): Pair<List<Int>, String> {
            val clean = raw.trim().removePrefix("v").removePrefix("V").substringBefore('+')
            val main = clean.substringBefore('-')
            val pre = clean.substringAfter('-', "")
            return main.split('.').map { part -> part.takeWhile(Char::isDigit).toIntOrNull() ?: 0 } to pre
        }
        fun compareNumbers(x: List<Int>, y: List<Int>): Int {
            for (i in 0 until maxOf(x.size, y.size)) {
                val p = x.getOrElse(i) { 0 }
                val q = y.getOrElse(i) { 0 }
                if (p != q) return if (p < q) -1 else 1
            }
            return 0
        }
        val (aMain, aPre) = parse(a)
        val (bMain, bPre) = parse(b)
        compareNumbers(aMain, bMain).let { if (it != 0) return it }
        return when {
            aPre == bPre -> 0
            aPre.isEmpty() -> 1
            bPre.isEmpty() -> -1
            else -> compareNumbers(
                aPre.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 },
                bPre.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
            )
        }
    }
}
