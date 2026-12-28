package ai.antigem.ui.dsh

import ai.antigem.data.agent.dsh.DshPluginsAnswer
import ai.antigem.data.agent.a
import ai.antigem.data.agent.bool
import ai.antigem.data.agent.long
import ai.antigem.data.agent.o
import ai.antigem.data.agent.obj
import ai.antigem.data.agent.str
import ai.antigem.i18n.L
import ai.antigem.i18n.LanguageManager
import ai.antigem.ui.settings.SettingsSection
import ai.antigem.ui.settings.search.searchableSetting
import ai.antigem.ui.settings.search.SearchableSetting
import ai.antigem.theme.LocalWindowColors
import ai.antigem.ui.claude.ClaudeCard
import ai.antigem.ui.components.AppToastHelper
import ai.antigem.ui.components.ChatToastType
import ai.antigem.ui.components.DshAccent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Refresh
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import ai.antigem.ui.components.mergedIntoRow

// Settings → DeepSeek Harness → Plugins. dsh's own plugin manager (pnpm installs into AntiGem's dsh profile, bundle and
// plugin switches) through the bridge's /api/dsh/plugins routes. There is no hot reload: a change applies when dsh
// restarts, which the bridge does on dsh's next idle use (or at once with "Restart now"). Result shapes: dsh's
// @deepseek-ai/dsh-plugin-manager types (BundleInfo, PluginInfo, ChangeResult, PluginSpecInspection, PluginVersionList,
// PluginUpdateResult, PluginInstallCancellation, install-state / install-log / update-state progress).

private fun dpToast(msg: String, ok: Boolean = true) =
    AppToastHelper.showToast(msg, if (ok) ChatToastType.SUCCESS else ChatToastType.ERROR)

/** The most log lines kept for a running install or update (older ones drop off). */
private const val DP_MAX_LOG_LINES = 200
private const val DP_MAX_LINE_CHARS = 400
private const val DP_INSTALL = "install"
private const val DP_UPDATE = "update"

/** The chat-link plugin the bridge writes itself (managed like the bridge's bundles, never the user's). */
private const val DP_WEB_LINK_PACKAGE = "antigem-dsh-web"

/** `owner/repo` (optionally `#ref`): GitHub's shorthand, which dsh only takes as `github:owner/repo`. */
private val DP_GITHUB_SHORT = Regex("^[A-Za-z0-9][A-Za-z0-9_.-]*/[A-Za-z0-9_.-]+(#\\S+)?$")
private val DP_ANSI = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]")

/** One row a bundle's patch adds; [entryId] links it to its live plugin entry while the bundle is loaded. */
private data class DpRow(val rowId: String, val title: String, val description: String, val entryId: String?)

/** A live plugin entry (`plugins[]`): its switch. */
private data class DpEntry(val enabled: Boolean, val readOnlyReason: String?, val fiberPhase: String?)

private data class DpBundle(
    val name: String,
    val title: String,
    val description: String,
    val version: String?,
    val official: Boolean,
    /** installation (shipped with dsh) | profile (installed into the profile) | missing (offered, not downloaded). */
    val availability: String,
    val enabled: Boolean,
    val installed: Boolean,
    val optional: Boolean,
    val removable: Boolean,
    /** How dsh updates it: registry | git; null when it can't. */
    val update: String?,
    val readOnlyReason: String?,
    val errorCode: String?,
    val errorDiagnostic: String?,
    val listedByDefault: Boolean,
    /** For an offered bundle: the spec that installs it. */
    val installSpec: String?,
    /** For an installed plugin: where it came from (npm spec, git URL…). */
    val source: String?,
    val rows: List<DpRow>
) {
    val missing: Boolean get() = availability == "missing"

    /** Anything on can be switched off; shipped optional bundles and installed plugins can be switched on. */
    val switchable: Boolean get() = readOnlyReason == null && (enabled || (!missing && (optional || installed)))

    /** dsh's own app hides it unless it is on or installed. */
    val unlisted: Boolean get() = !listedByDefault && !enabled && !installed
}

private data class DpList(val bundles: List<DpBundle>, val plugins: Map<String, DpEntry>)

/** What "Check" found for [spec]. */
private data class DpInspect(val spec: String, val ok: Boolean, val title: String, val lines: List<String>)

private data class DpVersion(
    val version: String,
    val tags: List<String>,
    val prerelease: Boolean,
    val deprecated: String?,
    val bundle: Boolean,
    val incompatible: Boolean,
    val published: String?
) {
    val usable: Boolean get() = bundle && !incompatible
}

/** The newer versions of [bundle], or why there are none ([refused]). */
private data class DpVersionPick(val bundle: DpBundle, val installed: String?, val versions: List<DpVersion>, val omitted: Int, val refused: String?)

/** An install or update with its live log (`settings.pluginEvents` items under [requestId]). */
private data class DpJob(
    val requestId: String,
    val kind: String,
    /** What is installed / updated, as shown. */
    val target: String,
    /** The spec (install) or package name (update). */
    val spec: String,
    val status: String = "",
    val running: Boolean = true,
    val cancelling: Boolean = false,
    val lines: List<String> = emptyList(),
    /** pnpm runs already seen (their command line is logged once). */
    val runs: Set<String> = emptySet(),
    /** After it ended: false for a failure (a cancel is not one). */
    val ok: Boolean = false,
    val result: String? = null,
    val note: String? = null,
    /** A failed install: packages whose install scripts wait for approval. */
    val pendingBuilds: List<String> = emptyList()
)

/** A plugin manager change's outcome (dsh's ChangeResult). */
private class DpOutcome(
    val application: String?,
    val message: String?,
    val pendingBuilds: List<String>,
    val bundle: String?,
    val outputTail: String?
) {
    val ok: Boolean get() = application != "failed" && application != "cancelled"
    val cancelled: Boolean get() = application == "cancelled"
    val overridden: Boolean get() = application == "overridden"
    val restart: Boolean get() = application == "restart-required"
}

// ---- parsing (the list is ~600 KB: parsed off the main thread)

private fun JsonArray?.dpStrings(): List<String> =
    orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }

/** dsh's display metadata: a plain string or {en, de, …}; in [lang], else English, else any. */
private fun JsonElement?.dpLocalized(lang: String): String? {
    val text = when (this) {
        is JsonObject -> this.str(lang) ?: this.str("en") ?: values.firstNotNullOfOrNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
        is JsonPrimitive -> if (isString) content else null
        else -> null
    }
    return text?.trim()?.takeIf { it.isNotEmpty() }
}

private fun dpUiLanguage(): String =
    LanguageManager.currentId.removePrefix(LanguageManager.REPO_PREFIX).substringBefore('-').substringBefore('_').lowercase()

private fun dpParseList(answer: DshPluginsAnswer, lang: String): DpList {
    // AntiGem's own bundles (managed) and dsh's other app surfaces (unsupported) are not the user's to switch
    val hidden = (answer.raw.a("managed").dpStrings() + answer.raw.a("unsupported").dpStrings()).toSet()
    val res = answer.result.obj()
    val plugins = res.a("plugins").orEmpty().mapNotNull { e ->
        val p = e.obj() ?: return@mapNotNull null
        val id = p.str("entryId") ?: return@mapNotNull null
        id to DpEntry(p.bool("enabled") == true, p.str("readOnlyReason"), p.str("fiberPhase"))
    }.toMap()
    val bundles = res.a("bundles").orEmpty().mapNotNull { e ->
        val b = e.obj() ?: return@mapNotNull null
        val name = b.str("name") ?: return@mapNotNull null
        if (name in hidden || name.startsWith(DP_WEB_LINK_PACKAGE)) return@mapNotNull null
        val meta = b.o("meta")
        val target = b.o("installTarget")
        val error = b.o("error")
        DpBundle(
            name = name,
            title = meta?.get("title").dpLocalized(lang) ?: name,
            description = meta?.get("description").dpLocalized(lang) ?: b.str("description").orEmpty(),
            version = b.str("version") ?: target.str("version"),
            official = b.bool("official") == true,
            availability = b.str("availability") ?: "installation",
            enabled = b.bool("enabled") == true,
            installed = b.bool("installed") == true,
            optional = b.bool("optional") == true,
            removable = b.bool("removable") == true,
            update = b.str("update"),
            readOnlyReason = b.str("readOnlyReason"),
            errorCode = error.str("code"),
            errorDiagnostic = error.str("diagnostic")?.trim()?.take(300)?.takeIf { it.isNotEmpty() },
            listedByDefault = b.bool("listedByDefault") != false,
            installSpec = target.str("spec"),
            source = b.str("source"),
            rows = b.a("rows").orEmpty().mapNotNull { r ->
                val ro = r.obj() ?: return@mapNotNull null
                val rowId = ro.str("rowId") ?: return@mapNotNull null
                val rm = ro.o("meta")
                DpRow(
                    rowId = rowId,
                    title = rm?.get("title").dpLocalized(lang) ?: ro.str("moduleName") ?: rowId,
                    description = rm?.get("description").dpLocalized(lang).orEmpty(),
                    entryId = ro.str("entryId")
                )
            }.distinctBy { it.rowId }
        )
    }.distinctBy { it.name } // list keys are bundle names: a repeat would crash the list
    return DpList(bundles, plugins)
}

/** A dsh package named without a version ("@deepseek-ai/dsh-subagent-codex"). */
private val DP_OFFICIAL_BARE = Regex("^@deepseek-ai/[a-z0-9._-]+$")

/**
 * What the user typed, as dsh's spec parser takes it (`owner/repo` → `github:owner/repo`). dsh's own packages are
 * released together: one named without a version gets the installed dsh's ([dshVersion]), since npm's newest is
 * often made for a newer dsh (its install then fails "made for another version").
 */
private fun dpNormalizeSpec(raw: String, dshVersion: String = ""): String {
    val s = raw.trim()
    return when {
        DP_GITHUB_SHORT.matches(s) -> "github:$s"
        s.startsWith("github.com/", ignoreCase = true) -> "https://$s"
        dshVersion.isNotBlank() && DP_OFFICIAL_BARE.matches(s) -> "$s@$dshVersion"
        else -> s
    }
}

private fun dpLines(text: String): List<String> =
    text.replace(DP_ANSI, "").split('\n', '\r').mapNotNull { line -> line.trimEnd().takeIf { it.isNotBlank() }?.take(DP_MAX_LINE_CHARS) }

private fun dpOutcome(result: JsonElement?): DpOutcome {
    val o = result.obj()
    val err = o.o("error")
    val pkg = o.o("packageResult")
    val why = listOfNotNull(
        err.str("code")?.let { dpErrorText(it) },
        dpPackageFailure(pkg.str("kind")),
        err.str("diagnostic")?.trim()?.take(300)?.takeIf { it.isNotEmpty() }
    ).distinct().joinToString(". ").ifEmpty { null }
    return DpOutcome(o.str("application"), why, o.a("pendingBuilds").dpStrings(), o.str("bundle"), pkg.str("output"))
}

/** dsh's ManagementError codes and read-only reasons. */
private fun dpErrorText(code: String): String = when (code) {
    "management-required" -> L.dsh.plugins.neededByDeepseekHarnessItself
    "unaddressable" -> L.dsh.plugins.cantBeSwitchedOnItsOwn
    "unknown-plugin" -> L.dsh.plugins.deepseekHarnessDoesntKnowThisPlugin
    "invalid-spec" -> L.dsh.plugins.notAPackageNameRepositoryOr
    "already-installed" -> L.dsh.plugins.alreadyInstalled
    "ambiguous-install" -> L.dsh.plugins.thePackageDoesntSayClearlyWhich
    "not-bundle" -> L.dsh.plugins.notADeepseekHarnessPluginBundle
    "not-removable" -> L.dsh.plugins.itCantBeRemoved
    "stop-profile" -> L.dsh.plugins.itIsLoadedDeepseekHarnessHas
    "bundle-in-use" -> L.dsh.plugins.anotherBundleUsesIt
    "stale-approval" -> L.dsh.plugins.theApprovalIsOutOfDate
    "incompatible-version" -> L.dsh.plugins.madeForAnotherDeepseekHarnessVersion
    "unsupported-platform" -> L.dsh.plugins.notAvailableOnThisDevice
    "unexpected-package" -> L.dsh.plugins.theDownloadInstalledAnotherPackageThan
    "operation-error" -> L.dsh.plugins.thePluginManagerFailed
    else -> code
}

/** How a pnpm run failed (dsh's PluginInstallFailureKind). */
private fun dpPackageFailure(kind: String?): String? = when (kind) {
    "pnpm-missing" -> "pnpm is not installed on the server"
    "timeout" -> L.dsh.plugins.theDownloadStoppedMakingProgress
    "not-found" -> L.dsh.plugins.packageNotFound
    "no-matching-version" -> L.dsh.plugins.noMatchingVersion
    "network" -> L.dsh.plugins.networkError
    "disk-full" -> L.dsh.plugins.notEnoughFreeSpace
    "permission" -> L.dsh.plugins.permissionDenied
    "build-blocked" -> L.dsh.plugins.itsInstallScriptsNeedYourApproval
    "integrity" -> L.dsh.plugins.theDownloadIsDamaged
    else -> null
}

private fun dpProblemText(problem: String?): String = when (problem) {
    "invalid-spec" -> L.dsh.plugins.notAPackageNameRepositoryOr
    "already-installed" -> L.dsh.plugins.alreadyInstalled
    "not-found" -> L.dsh.plugins.notFound
    "not-a-package" -> L.dsh.plugins.notAPackage
    "not-a-bundle" -> L.dsh.plugins.notADeepseekHarnessPluginBundle
    "network" -> L.dsh.plugins.theRegistryCouldNotBeReached
    else -> L.dsh.plugins.cantBeInstalled
}

private fun dpKindText(kind: String?): String? = when (kind) {
    "registry" -> "npm package"
    "git" -> L.dsh.plugins.gitRepository
    "tarball" -> L.dsh.plugins.packageArchive
    "path" -> L.dsh.plugins.folderOnTheServer
    else -> null
}

private fun dpAvailabilityText(b: DpBundle): String? = when {
    b.installed && b.missing -> L.dsh.plugins.itsFilesAreMissing
    b.availability == "installation" -> L.common.builtIn
    b.availability == "profile" -> L.common.installed
    b.missing -> L.common.notInstalled
    else -> null
}

private fun dpInstallFailed(why: String?): String = if (why.isNullOrBlank()) L.dsh.plugins.installFailed else L.dsh.plugins.installFailedWhy(why)

private fun dpUpdateFailed(why: String?): String = if (why.isNullOrBlank()) L.dsh.plugins.updateFailed else L.dsh.plugins.updateFailedWhy(why)

private fun dpInspectView(spec: String, result: JsonElement): DpInspect {
    val o = result.obj()
    if (o.str("status") == "refused") {
        return DpInspect(spec, false, dpProblemText(o.str("problem")), listOfNotNull(o.str("reason")?.take(400)))
    }
    val name = o.str("name")
    val version = o.str("version")
    val title = if (name != null && version != null) "$name $version" else name ?: spec
    val bundle = o.bool("bundle")
    val lines = listOfNotNull(
        o.str("description")?.takeIf { it.isNotBlank() },
        dpKindText(o.str("kind")),
        when (bundle) {
            true -> L.dsh.plugins.aDeepseekHarnessPluginBundle
            false -> L.dsh.plugins.notAPluginBundleDeepseekHarness
            null -> L.dsh.plugins.whetherItIsAPluginBundle
        },
        o.str("host")?.let { host -> L.dsh.plugins.downloadedFromHost(host) }
    )
    return DpInspect(spec, bundle != false, title, lines)
}

private fun dpVersionPick(b: DpBundle, result: JsonElement): DpVersionPick {
    val o = result.obj()
    if (o.str("status") != "listed") {
        val why = when (o.str("problem")) {
            "not-updatable" -> L.dsh.plugins.thisPluginCantBeUpdatedFrom
            "not-found" -> L.dsh.plugins.notFoundOnTheRegistry
            "network" -> L.dsh.plugins.theRegistryCouldNotBeReached
            else -> L.dsh.plugins.couldNotListTheVersions
        }
        val reason = o.str("reason")?.trim()
        return DpVersionPick(b, null, emptyList(), 0, if (reason.isNullOrEmpty()) why else "$why: $reason")
    }
    val versions = o.a("versions").orEmpty().mapNotNull { e ->
        val v = e.obj() ?: return@mapNotNull null
        val version = v.str("version") ?: return@mapNotNull null
        DpVersion(
            version = version,
            tags = v.a("tags").dpStrings(),
            prerelease = v.bool("prerelease") == true,
            deprecated = v.str("deprecated")?.takeIf { it.isNotBlank() },
            bundle = v.bool("bundle") != false,
            incompatible = v["incompatible"] is JsonObject,
            published = v.str("publishedAt")?.take(10)
        )
    }.distinctBy { it.version }
    return DpVersionPick(b, o.str("installed"), versions, o.long("omitted")?.toInt() ?: 0, null)
}

private fun dpInstallPhase(ev: JsonObject): String? = when (ev.str("phase")) {
    "installing" -> {
        val attempt = ev.o("attempt")
        val registry = attempt.str("registry")
        val index = attempt.long("index") ?: 0L
        val total = attempt.long("total") ?: 0L
        when {
            registry == null -> L.common.installing
            total > 1 -> L.dsh.plugins.installingFromRegistryTryIndexOf(registry, index, total)
            else -> L.dsh.plugins.installingFromRegistry(registry)
        }
    }
    "cancelling" -> L.dsh.plugins.cancelling
    "applying" -> L.dsh.plugins.applying
    else -> null
}

private fun dpUpdateStep(step: String?): String? = when (step) {
    "checking" -> L.dsh.plugins.checkingTheNewVersion
    "removing" -> L.dsh.plugins.removingTheInstalledVersion
    "installing" -> L.dsh.plugins.installingTheNewVersion
    "restoring" -> L.dsh.plugins.puttingTheInstalledVersionBack
    else -> null
}

/** One live progress item (`{type:"plugin", event, requestId, phase?, step?, jobId?, argv?, output?, exitCode?}`). */
private fun DpJob.withEvent(ev: JsonObject): DpJob {
    val add = ArrayList<String>()
    var newStatus = status
    var newRuns = runs
    when (ev.str("event")) {
        "install-state" -> dpInstallPhase(ev)?.let { text ->
            newStatus = text
            add += "• $text"
        }
        "update-state" -> dpUpdateStep(ev.str("step"))?.let { text ->
            newStatus = text
            add += "• $text"
        }
        "install-log" -> {
            val run = ev.str("jobId")
            if (run != null && run !in newRuns) {
                newRuns = newRuns + run
                val command = ev.a("argv").dpStrings().joinToString(" ")
                if (command.isNotEmpty()) add += "\$ $command"
            }
            ev.str("output")?.let { add += dpLines(it) }
            ev.long("exitCode")?.let { code -> add += L.dsh.plugins.exitCodeCode(code) }
        }
    }
    if (add.isEmpty() && newStatus == status) return this
    val all = (lines + add).let { if (it.size > DP_MAX_LOG_LINES) it.takeLast(DP_MAX_LOG_LINES) else it }
    return copy(status = newStatus, lines = all, runs = newRuns)
}

private fun DpJob.finished(ok: Boolean, result: String, pendingBuilds: List<String> = emptyList(), outputTail: String? = null, note: String? = null): DpJob {
    // no live lines (the event stream missed them): pnpm's own output tail from the answer
    val extra = if (lines.isEmpty() && outputTail != null) dpLines(outputTail).takeLast(40) else emptyList()
    return copy(running = false, cancelling = false, ok = ok, result = result, note = note, pendingBuilds = pendingBuilds, lines = lines + extra)
}

/**
 * Settings → DeepSeek Harness → Plugins: dsh's bundles (shipped ones to switch on, installed plugins, official ones to
 * download) with their plugin rows, install by npm name / GitHub repo / URL with the live pnpm log, update, remove.
 * Changes apply when dsh restarts (by itself once no reply runs, or now with "Restart now").
 */
@Composable
fun DshPluginsPage(backend: ai.antigem.data.agent.dsh.DshChatBackend) {
    val windowColors = LocalWindowColors.current
    val client = backend.client
    val settings = backend.settings
    // dsh's own packages are installed in the version of the dsh that runs them
    val dshVersion = backend.status.collectAsState().value?.version.orEmpty()
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)

    var data by remember { mutableStateOf<DpList?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    // the list call starts (or restarts) dsh when needed: ~15 s
    var slow by remember { mutableStateOf(false) }
    // the bridge answered with the list it read last (dsh is starting): the live list replaces it once dsh runs
    var cachedShown by remember { mutableStateOf(false) }
    val loadGen = remember { AtomicInteger() }
    val ops = remember { mutableStateMapOf<String, String>() } // bundle name / "p:" + entry id → running action
    var expanded by remember { mutableStateOf(emptySet<String>()) }
    var showUnlisted by remember { mutableStateOf(false) }

    val settingsPending by settings.restartPending.collectAsState()
    var pending by remember { mutableStateOf(false) }
    var confirmRestart by remember { mutableStateOf(false) }
    var restarting by remember { mutableStateOf(false) }

    var spec by remember { mutableStateOf("") }
    var inspecting by remember { mutableStateOf(false) }
    var inspect by remember { mutableStateOf<DpInspect?>(null) }
    var job by remember { mutableStateOf<DpJob?>(null) }
    // the list only re-runs when a job card comes or goes, not on every log line
    val hasJob by remember { derivedStateOf { job != null } }
    val jobRunning by remember { derivedStateOf { job?.running == true } }

    var toRemove by remember { mutableStateOf<DpBundle?>(null) }
    var versionPick by remember { mutableStateOf<DpVersionPick?>(null) }

    LaunchedEffect(settingsPending) { if (settingsPending) pending = true }

    suspend fun reload() {
        val gen = loadGen.incrementAndGet()
        loading = true
        val lang = dpUiLanguage()
        val timer = scope.launch {
            delay(2_500)
            if (loadGen.get() == gen) slow = true
        }
        val r = withContext(Dispatchers.Default) {
            client.plugins().mapCatching { ans -> Triple(ans.restartPending, dpParseList(ans, lang), ans.cached) }
        }
        timer.cancel()
        if (loadGen.get() != gen) return
        r.onSuccess { (restart, list, cached) ->
            data = list
            cachedShown = cached
            // the bridge's answer is what dsh runs right now (an idle dsh was just restarted with the changes)
            pending = restart
            error = null
        }.onFailure { error = it.message ?: L.dsh.plugins.couldNotListThePlugins }
        loading = false
        slow = false
    }

    /** One plugin manager change for [key]; [done] (on success) is the toast. Then the list is read again. */
    fun change(key: String, action: String, call: suspend () -> Result<DshPluginsAnswer>, done: (DpOutcome) -> String) {
        if (ops.containsKey(key)) return
        ops[key] = action
        scope.launch {
            withContext(Dispatchers.Default) { call() }
                .onSuccess { ans ->
                    val out = dpOutcome(ans.result)
                    if (ans.restartPending || out.restart) pending = true
                    if (out.ok) dpToast(done(out)) else dpToast(out.message ?: L.common.failed, ok = false)
                }
                .onFailure { dpToast(it.message ?: L.common.failed, ok = false) }
            ops.remove(key)
            reload()
        }
    }

    fun toggleBundle(b: DpBundle, on: Boolean) = change(b.name, "toggle", { client.setBundleEnabled(b.name, on) }) { out ->
        data = data?.let { d -> d.copy(bundles = d.bundles.map { if (it.name == b.name) it.copy(enabled = on) else it }) }
        when {
            out.overridden -> L.dsh.plugins.savedButAnotherSettingOverridesIt
            on -> L.dsh.plugins.titleIsOn(b.title)
            else -> L.dsh.plugins.titleIsOff(b.title)
        }
    }

    fun togglePlugin(row: DpRow, entryId: String, on: Boolean) = change("p:$entryId", "toggle", { client.setPluginEnabled(entryId, on) }) { out ->
        data = data?.let { d ->
            val entry = d.plugins[entryId]?.copy(enabled = on) ?: DpEntry(on, null, null)
            d.copy(plugins = d.plugins + (entryId to entry))
        }
        when {
            out.overridden -> L.dsh.plugins.savedButAnotherSettingOverridesIt
            on -> L.dsh.plugins.titleIsOn(row.title)
            else -> L.dsh.plugins.titleIsOff(row.title)
        }
    }

    fun removeBundle(b: DpBundle) = change(b.name, "remove", { client.removePlugin(b.name) }) { L.dsh.plugins.removedTitle(b.title) }

    fun install(installSpec: String, label: String, approved: List<String> = emptyList()) {
        if (job?.running == true || installSpec.isBlank()) return
        val id = "agm-${UUID.randomUUID()}"
        job = DpJob(id, DP_INSTALL, label, installSpec, status = L.common.installing)
        scope.launch { listState.animateScrollToItem(0) }
        scope.launch {
            val r = withContext(Dispatchers.Default) { client.installPlugin(installSpec, id, approved) }
            val cur = job?.takeIf { it.requestId == id }
            r.onSuccess { ans ->
                val out = dpOutcome(ans.result)
                if (ans.restartPending || out.restart) pending = true
                val name = if (label != installSpec) label else out.bundle ?: label
                val text = when {
                    out.cancelled -> L.dsh.plugins.installCancelled
                    out.ok -> L.dsh.plugins.installedName(name)
                    else -> dpInstallFailed(out.message)
                }
                if (cur != null) job = cur.finished(out.ok || out.cancelled, text, if (out.ok) emptyList() else out.pendingBuilds, out.outputTail)
                if (out.ok) {
                    dpToast(text)
                    if (dpNormalizeSpec(spec, dshVersion) == installSpec) {
                        spec = ""
                        inspect = null
                    }
                } else if (!out.cancelled) dpToast(text, ok = false)
            }.onFailure { e ->
                val text = dpInstallFailed(e.message)
                if (cur != null) job = cur.finished(false, text)
                dpToast(text, ok = false)
            }
            reload()
        }
    }

    fun updateBundle(b: DpBundle, version: String) {
        if (job?.running == true) return
        val id = "agm-${UUID.randomUUID()}"
        job = DpJob(id, DP_UPDATE, b.title, b.name, status = L.common.updating)
        ops[b.name] = "update"
        scope.launch { listState.animateScrollToItem(0) }
        scope.launch {
            val r = withContext(Dispatchers.Default) { client.updatePlugin(b.name, version, id) }
            val cur = job?.takeIf { it.requestId == id }
            r.onSuccess { ans ->
                // {from, to, step, result: ChangeResult, restore?: ChangeResult}
                val o = ans.result.obj()
                val out = dpOutcome(o?.get("result") ?: ans.result)
                val restore = o?.get("restore")?.let { dpOutcome(it) }
                if (ans.restartPending || out.restart) pending = true
                val to = o.str("to") ?: version
                val text = when {
                    out.cancelled -> L.dsh.plugins.updateCancelled
                    out.ok -> L.dsh.plugins.updatedTitleToTo(b.title, to)
                    else -> dpUpdateFailed(out.message)
                }
                val note = when {
                    restore == null -> null
                    restore.ok -> L.dsh.plugins.theInstalledVersionWasPutBack
                    else -> L.dsh.plugins.puttingTheInstalledVersionBackFailed
                }
                if (cur != null) job = cur.finished(out.ok || out.cancelled, text, outputTail = out.outputTail, note = note)
                if (!out.cancelled) dpToast(text, ok = out.ok)
            }.onFailure { e ->
                val text = dpUpdateFailed(e.message)
                if (cur != null) job = cur.finished(false, text)
                dpToast(text, ok = false)
            }
            ops.remove(b.name)
            reload()
        }
    }

    fun cancelJob() {
        val j = job ?: return
        if (!j.running || j.cancelling) return
        job = j.copy(cancelling = true)
        scope.launch {
            withContext(Dispatchers.Default) { client.cancelPluginInstall(j.requestId) }
                .onSuccess { ans ->
                    // cancelled: the install call itself answers "cancelled" once its files are restored
                    when (ans.result.obj().str("status")) {
                        "too-late" -> dpToast(L.dsh.plugins.tooLateToCancelItIs, ok = false)
                        "not-running" -> dpToast(L.dsh.plugins.nothingToCancelRightNow, ok = false)
                        else -> {}
                    }
                }
                .onFailure { dpToast(it.message ?: L.common.failed, ok = false) }
            job?.takeIf { it.requestId == j.requestId && it.running }?.let { job = it.copy(cancelling = false) }
        }
    }

    fun inspectSpec() {
        val s = dpNormalizeSpec(spec, dshVersion)
        if (s.isEmpty() || inspecting) return
        inspecting = true
        inspect = null
        scope.launch {
            val r = withContext(Dispatchers.Default) { client.inspectPlugin(s) }
            inspect = r.fold({ dpInspectView(s, it.result) }, { DpInspect(s, false, L.common.failed, listOfNotNull(it.message)) })
            inspecting = false
        }
    }

    fun openVersions(b: DpBundle) {
        if (ops.containsKey(b.name)) return
        ops[b.name] = "versions"
        scope.launch {
            withContext(Dispatchers.Default) { client.pluginVersions(b.name) }
                .onSuccess { ans ->
                    val pick = dpVersionPick(b, ans.result)
                    val refused = pick.refused
                    when {
                        refused != null -> dpToast(refused, ok = false)
                        pick.versions.isEmpty() -> dpToast(L.dsh.plugins.titleIsUpToDate(b.title))
                        else -> versionPick = pick
                    }
                }
                .onFailure { dpToast(it.message ?: L.common.failed, ok = false) }
            ops.remove(b.name)
        }
    }

    LaunchedEffect(Unit) { reload() }
    // the saved list is on screen while dsh starts: read the live one once it runs
    val dshRunning = backend.status.collectAsState().value?.running == true
    LaunchedEffect(dshRunning, cachedShown) { if (dshRunning && cachedShown) reload() }
    LaunchedEffect(cachedShown) {
        while (cachedShown) {
            delay(4_000)
            backend.refreshStatus()
        }
    }

    // live install / update progress (never replayed: collected for as long as the page is open)
    LaunchedEffect(Unit) {
        settings.pluginEvents.collect { ev ->
            val j = job ?: return@collect
            val id = ev.str("requestId") ?: ev.str("request_id")
            if (j.running && id == j.requestId) job = j.withEvent(ev)
        }
    }

    val d = data
    LazyColumn(
        Modifier.fillMaxSize(), state = listState,
        contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(key = "head") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    L.dsh.plugins.pluginsAddToolsServicesAndPanels,
                    fontSize = 12.sp, color = muted, modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { scope.launch { reload() } }, enabled = !loading) {
                    Icon(Icons.Outlined.Refresh, L.common.refresh)
                }
            }
        }
        if (loading || cachedShown) item(key = "loading") { DpLoading(hasData = d != null, slow = slow || cachedShown) }
        error?.let { e ->
            item(key = "error") {
                Column {
                    Text(e, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.error)
                    if (d == null && !loading) {
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(onClick = { scope.launch { reload() } }) { Text(L.common.tryAgain) }
                    }
                }
            }
        }
        if (pending) item(key = "restart") { DpRestartBanner(restarting) { confirmRestart = true } }
        if (hasJob) item(key = "job") {
            job?.let { j ->
                DpJobCard(
                    j,
                    onCancel = { cancelJob() },
                    onClose = { job = null },
                    onApprove = { install(j.spec, j.target, j.pendingBuilds) }
                )
            }
        }
        item(key = "install") {
            val normalized = dpNormalizeSpec(spec, dshVersion)
            DpInstallCard(
                spec = spec,
                normalized = normalized,
                onSpec = { typed ->
                    spec = typed
                    if (inspect?.spec != dpNormalizeSpec(typed, dshVersion)) inspect = null
                },
                inspecting = inspecting,
                inspect = inspect?.takeIf { it.spec == normalized },
                busy = jobRunning,
                onCheck = { inspectSpec() },
                onInstall = { install(normalized, normalized) }
            )
        }
        if (d != null) {
            val unlisted = d.bundles.count { it.unlisted }
            val shown = if (showUnlisted) d.bundles else d.bundles.filter { !it.unlisted }
            val order = compareBy<DpBundle>({ !it.enabled }, { it.title.lowercase() })
            val mine = shown.filter { it.installed }.sortedWith(order)
            val offered = shown.filter { !it.installed && it.missing }.sortedWith(order)
            val shipped = shown.filter { !it.installed && !it.missing }.sortedWith(order)

            fun bundleItems(list: List<DpBundle>) = items(list.size, key = { i -> "b_${list[i].name}" }) { i ->
                val b = list[i]
                DpBundleCard(
                    b = b,
                    plugins = d.plugins,
                    ops = ops,
                    open = b.name in expanded,
                    busy = jobRunning,
                    onOpen = { expanded = if (b.name in expanded) expanded - b.name else expanded + b.name },
                    onToggle = { on -> toggleBundle(b, on) },
                    onTogglePlugin = { row, entryId, on -> togglePlugin(row, entryId, on) },
                    onUpdate = { openVersions(b) },
                    onRemove = { toRemove = b },
                    onInstall = { b.installSpec?.let { s -> install(s, b.title) } }
                )
            }

            item(key = "h_mine") { DpSection(L.dsh.plugins.yourPlugins) }
            if (mine.isEmpty()) item(key = "none_mine") { DpHint(L.dsh.plugins.noneYetInstallOneAboveOr) }
            bundleItems(mine)
            if (shipped.isNotEmpty()) {
                item(key = "h_shipped") {
                    SearchableSetting(
                        SettingsSection.DSH_PAGE, L.dsh.plugins.shippedWithDeepseekHarness, hint = L.dsh.plugins.switchedOnABundleLoadsWhen,
                        keywords = "bundled builtin plugins", page = "PLUGINS"
                    ) {
                        DpSection(L.dsh.plugins.shippedWithDeepseekHarness, L.dsh.plugins.switchedOnABundleLoadsWhen)
                    }
                }
                bundleItems(shipped)
            }
            if (offered.isNotEmpty()) {
                item(key = "h_offered") {
                    SearchableSetting(SettingsSection.DSH_PAGE, L.dsh.plugins.officialPluginsToDownload, keywords = "download install", page = "PLUGINS") {
                        DpSection(L.dsh.plugins.officialPluginsToDownload)
                    }
                }
                bundleItems(offered)
            }
            if (unlisted > 0) item(key = "unlisted") {
                TextButton(onClick = { showUnlisted = !showUnlisted }) {
                    Text(if (showUnlisted) L.dsh.plugins.showFewer else L.dsh.plugins.showUnlistedMore(unlisted), color = DshAccent)
                }
            }
            item(key = "foot") {
                DpHint(
                    L.dsh.plugins.pluginsAreNpmPackagesInstalledWith
                )
            }
        }
    }

    if (confirmRestart) AlertDialog(
        onDismissRequest = { if (!restarting) confirmRestart = false },
        title = { Text(L.dsh.plugins.restartDeepseekHarnessNow, fontWeight = FontWeight.Bold) },
        text = { Text(L.dsh.plugins.runningRepliesStopPluginChangesApply, fontSize = 13.5.sp) },
        confirmButton = {
            TextButton(enabled = !restarting, onClick = {
                restarting = true
                backend.restartServer { err ->
                    restarting = false
                    confirmRestart = false
                    if (err != null) dpToast(L.dsh.plugins.restartFailedErr(err), ok = false)
                    else {
                        dpToast(L.dsh.plugins.deepseekHarnessRestarted)
                        pending = false
                        scope.launch { reload() }
                    }
                }
            }) { Text(if (restarting) L.common.restarting else L.dsh.plugins.restartNow, color = DshAccent) }
        },
        dismissButton = { TextButton(onClick = { confirmRestart = false }, enabled = !restarting) { Text(L.common.cancel) } }
    )

    toRemove?.let { b ->
        AlertDialog(
            onDismissRequest = { toRemove = null },
            title = { Text("Remove ${b.title}?", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    L.dsh.plugins.itIsUninstalledFromDeepseekHarness,
                    fontSize = 13.5.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    toRemove = null
                    removeBundle(b)
                }) { Text(L.common.remove, color = windowColors.danger) }
            },
            dismissButton = { TextButton(onClick = { toRemove = null }) { Text(L.common.cancel) } }
        )
    }

    versionPick?.let { p ->
        DpVersionDialog(p, onDismiss = { versionPick = null }) { version ->
            versionPick = null
            updateBundle(p.bundle, version)
        }
    }
}

@Composable
private fun DpHint(text: String, maxLines: Int = Int.MAX_VALUE) {
    Text(
        text, fontSize = 11.5.sp, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
    )
}

@Composable
private fun DpSection(title: String, hint: String? = null) {
    Column(Modifier.padding(top = 6.dp)) {
        Text(title, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        hint?.let { DpHint(it) }
    }
}

@Composable
private fun DpBadge(text: String) {
    Text(
        text, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = DshAccent,
        modifier = Modifier.padding(start = 6.dp).clip(RoundedCornerShape(6.dp))
            .background(DshAccent.copy(alpha = 0.12f)).padding(horizontal = 6.dp, vertical = 1.dp)
    )
}

@Composable
private fun DpProgress(action: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = DshAccent)
        Spacer(Modifier.width(6.dp))
        Text(
            when (action) {
                "remove" -> L.common.removing
                "update" -> L.common.updating
                "versions" -> L.common.checking
                else -> L.common.working
            },
            fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = DshAccent
        )
    }
}

@Composable
private fun DpLoading(hasData: Boolean, slow: Boolean) {
    Column(Modifier.fillMaxWidth()) {
        if (hasData) LinearProgressIndicator(Modifier.fillMaxWidth(), color = DshAccent)
        if (!hasData || slow) Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!hasData) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = DshAccent)
                Spacer(Modifier.width(8.dp))
            }
            Column {
                Text(
                    if (slow) L.dsh.plugins.startingDeepseekHarness else L.common.loading,
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                )
                if (slow) DpHint(L.dsh.plugins.thisCanTakeAbout15Seconds)
            }
        }
    }
}

@Composable
private fun DpRestartBanner(restarting: Boolean, onRestart: () -> Unit) {
    val windowColors = LocalWindowColors.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(windowColors.warning.copy(alpha = 0.14f)).padding(14.dp)
    ) {
        Text(L.dsh.plugins.appliesWhenDeepseekHarnessRestartsIt, fontSize = 12.5.sp, lineHeight = 17.sp)
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onRestart, enabled = !restarting) {
            Text(if (restarting) L.common.restarting else L.dsh.plugins.restartNow, fontSize = 12.sp, color = DshAccent)
        }
    }
}

@Composable
private fun DpLogBox(lines: List<String>, follow: Boolean) {
    val text = remember(lines) { lines.joinToString("\n") }
    val scroll = rememberScrollState()
    LaunchedEffect(scroll, follow) {
        // keep the newest line in view while it runs (a finished log opens at its end)
        snapshotFlow { scroll.maxValue }.collect { max ->
            if (max < Int.MAX_VALUE && (follow || scroll.value == 0)) runCatching { scroll.scrollTo(max) }
        }
    }
    Box(
        Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(max = 220.dp).clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f)).verticalScroll(scroll).padding(8.dp)
    ) {
        Text(
            text, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace, lineHeight = 14.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f)
        )
    }
}

@Composable
private fun DpJobCard(j: DpJob, onCancel: () -> Unit, onClose: () -> Unit, onApprove: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
    ClaudeCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (j.running) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = DshAccent)
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(j.target, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    if (j.running) j.status.ifBlank { L.common.working } else j.result.orEmpty(),
                    fontSize = 12.sp,
                    color = if (!j.running && !j.ok) MaterialTheme.colorScheme.error else muted
                )
                j.note?.let { DpHint(it) }
            }
            if (j.running) TextButton(onClick = onCancel, enabled = !j.cancelling) { Text(L.common.cancel) }
            else TextButton(onClick = onClose) { Text(L.common.close) }
        }
        if (j.lines.isNotEmpty()) DpLogBox(j.lines, follow = j.running)
        else if (j.running) DpHint(L.dsh.plugins.waitingForTheFirstOutput)
        if (!j.running && j.kind == DP_INSTALL && j.pendingBuilds.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text(L.dsh.plugins.itWantsToRunTheInstall, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
            Text(
                j.pendingBuilds.joinToString("\n"), fontSize = 11.sp, fontFamily = FontFamily.Monospace,
                modifier = Modifier.padding(vertical = 4.dp)
            )
            DpHint(L.dsh.plugins.installScriptsRunOnTheServer)
            Button(
                onClick = onApprove, modifier = Modifier.padding(top = 6.dp),
                colors = ButtonDefaults.buttonColors(containerColor = DshAccent)
            ) { Text(L.dsh.plugins.allowAndInstall, fontSize = 12.sp) }
        }
    }
}

@Composable
private fun DpInstallCard(
    spec: String,
    normalized: String,
    onSpec: (String) -> Unit,
    inspecting: Boolean,
    inspect: DpInspect?,
    busy: Boolean,
    onCheck: () -> Unit,
    onInstall: () -> Unit
) {
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
    ClaudeCard(Modifier.searchableSetting(
        SettingsSection.DSH_PAGE, L.dsh.plugins.installAPlugin, hint = L.dsh.plugins.anNpmPackageNameAGithub,
        keywords = "npm github package add", page = "PLUGINS"
    )) {
        Text(L.dsh.plugins.installAPlugin, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        DpHint(L.dsh.plugins.anNpmPackageNameAGithub)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = spec, onValueChange = onSpec, singleLine = true, enabled = !busy,
            placeholder = { Text("@scope/name, owner/repo or URL") },
            modifier = Modifier.fillMaxWidth()
        )
        if (normalized.isNotEmpty() && normalized != spec.trim()) DpHint(L.dsh.plugins.installsNormalized(normalized))
        Row(
            Modifier.padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(onClick = onCheck, enabled = normalized.isNotEmpty() && !inspecting) {
                if (inspecting) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = DshAccent)
                else Text(L.common.check, fontSize = 12.sp)
            }
            Button(
                onClick = onInstall, enabled = normalized.isNotEmpty() && !busy,
                colors = ButtonDefaults.buttonColors(containerColor = DshAccent)
            ) { Text(L.common.install, fontSize = 12.sp) }
        }
        inspect?.let { v ->
            val tint = if (v.ok) DshAccent else MaterialTheme.colorScheme.error
            Column(
                Modifier.padding(top = 10.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .background(tint.copy(alpha = 0.08f)).padding(10.dp)
            ) {
                Text(
                    v.title, fontWeight = FontWeight.SemiBold, fontSize = 13.sp,
                    color = if (v.ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error
                )
                v.lines.forEach { line -> Text(line, fontSize = 11.5.sp, color = muted) }
            }
        }
    }
}

@Composable
private fun DpBundleCard(
    b: DpBundle,
    plugins: Map<String, DpEntry>,
    ops: Map<String, String>,
    open: Boolean,
    busy: Boolean,
    onOpen: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onTogglePlugin: (DpRow, String, Boolean) -> Unit,
    onUpdate: () -> Unit,
    onRemove: () -> Unit,
    onInstall: () -> Unit
) {
    val windowColors = LocalWindowColors.current
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
    val op = ops[b.name]
    ClaudeCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable(enabled = b.rows.isNotEmpty(), onClick = onOpen)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        b.title, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, maxLines = 2,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false)
                    )
                    if (b.official) DpBadge(L.dsh.plugins.official)
                }
                val facts = listOfNotNull(b.version?.let { v -> "v$v" }, dpAvailabilityText(b), b.name.takeIf { it != b.title })
                if (facts.isNotEmpty()) DpHint(facts.joinToString(" · "), maxLines = 2)
            }
            if (b.rows.isNotEmpty()) IconButton(onClick = onOpen) {
                Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, if (open) L.common.collapse else L.common.expand)
            }
            when {
                op != null -> DpProgress(op)
                b.switchable -> Switch(
                    checked = b.enabled, onCheckedChange = onToggle,
                    // with a load error (e.g. not for this device) it can only be switched off
                    enabled = b.enabled || b.errorCode == null,
                    colors = SwitchDefaults.colors(checkedTrackColor = DshAccent),
                    // TalkBack: which one this turns on or off
                    modifier = Modifier.semantics { contentDescription = b.title }
                )
                b.readOnlyReason != null -> Switch(checked = b.enabled, onCheckedChange = null, enabled = false)
                else -> {}
            }
        }
        if (b.description.isNotBlank()) Text(
            b.description, fontSize = 11.5.sp, maxLines = if (open) 8 else 3, overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f), modifier = Modifier.padding(top = 2.dp)
        )
        b.readOnlyReason?.let { reason -> DpHint(dpErrorText(reason)) }
        b.errorCode?.let { code ->
            Text(
                listOfNotNull(dpErrorText(code), b.errorDiagnostic).joinToString(": "),
                fontSize = 11.5.sp, color = MaterialTheme.colorScheme.error, maxLines = 4, overflow = TextOverflow.Ellipsis
            )
        }
        b.source?.let { s -> DpHint(L.dsh.plugins.fromS(s), maxLines = 1) }

        val canInstall = b.missing && !b.installed && b.installSpec != null
        val canUpdate = b.update == "registry"
        if (op == null && (canInstall || canUpdate || b.removable)) Row(
            Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (canInstall) Button(
                onClick = onInstall, enabled = !busy,
                colors = ButtonDefaults.buttonColors(containerColor = DshAccent)
            ) { Text(L.common.install, fontSize = 12.sp) }
            if (canUpdate) OutlinedButton(onClick = onUpdate, enabled = !busy) { Text(L.common.update, fontSize = 12.sp) }
            if (b.removable) OutlinedButton(onClick = onRemove, enabled = !busy) { Text(L.common.remove, fontSize = 12.sp, color = windowColors.danger) }
        }

        if (open && b.rows.isNotEmpty()) Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // rows have a live entry (and so a switch) only while the bundle is loaded
            val live = b.rows.any { r -> r.entryId?.let { plugins.containsKey(it) } == true }
            if (!live) DpHint(
                if (b.enabled) L.dsh.plugins.itsPartsCanBeSwitchedOnce
                else L.dsh.plugins.switchItOnToSetIts
            )
            b.rows.forEach { r ->
                val id = r.entryId
                val entry = id?.let { plugins[it] }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(r.title, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                        if (r.description.isNotBlank()) Text(
                            r.description, fontSize = 11.sp, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis
                        )
                        entry?.readOnlyReason?.let { reason -> DpHint(dpErrorText(reason)) }
                    }
                    if (id != null && entry != null) {
                        if (ops["p:$id"] != null) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = DshAccent)
                        else Switch(
                            checked = entry.enabled,
                            onCheckedChange = { on -> onTogglePlugin(r, id, on) },
                            enabled = entry.readOnlyReason == null,
                            colors = SwitchDefaults.colors(checkedTrackColor = DshAccent),
                            // TalkBack: which one this turns on or off
                            modifier = Modifier.semantics { contentDescription = r.title }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DpVersionDialog(pick: DpVersionPick, onDismiss: () -> Unit, onUpdate: (String) -> Unit) {
    var chosen by remember(pick) {
        mutableStateOf(
            (pick.versions.firstOrNull { it.usable && !it.prerelease && it.deprecated == null }
                ?: pick.versions.firstOrNull { it.usable })?.version
        )
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(L.dsh.plugins.updateTitle(pick.bundle.title), fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                pick.installed?.let { installed -> DpHint(L.dsh.plugins.installedInstalled(installed)) }
                pick.versions.forEach { v ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = chosen == v.version, enabled = v.usable, role = Role.RadioButton) { chosen = v.version }.padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = chosen == v.version, onClick = { chosen = v.version }, enabled = v.usable,
                            colors = RadioButtonDefaults.colors(selectedColor = DshAccent),
                            modifier = Modifier.mergedIntoRow()
                        )
                        Column(Modifier.weight(1f)) {
                            Text(v.version, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            val facts = listOfNotNull(
                                v.tags.takeIf { it.isNotEmpty() }?.joinToString(", "),
                                v.published,
                                if (v.prerelease) L.dsh.plugins.preRelease else null,
                                v.deprecated?.let { why -> L.dsh.plugins.deprecatedWhy(why) },
                                if (!v.bundle) L.dsh.plugins.notAPluginBundle else null,
                                if (v.incompatible) L.dsh.plugins.madeForAnotherDeepseekHarnessVersion else null
                            )
                            if (facts.isNotEmpty()) DpHint(facts.joinToString(" · "))
                        }
                    }
                }
                if (pick.omitted > 0) DpHint(L.dsh.plugins.omittedMoreVersionsNotShown(pick.omitted))
            }
        },
        confirmButton = {
            TextButton(enabled = chosen != null, onClick = { chosen?.let(onUpdate) }) { Text(L.common.update, color = DshAccent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.common.cancel) } }
    )
}
