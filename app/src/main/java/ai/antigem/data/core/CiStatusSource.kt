package ai.antigem.data.core

import android.content.Context
import ai.antigem.data.local.LocalCommandResult
import ai.antigem.data.local.LocalEnvironmentManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant

/** The shape of a CI run, for tiles that do not want to match GitHub's status strings. */
enum class CiState { QUEUED, RUNNING, SUCCESS, FAILURE, CANCELLED, OTHER }

/** The latest GitHub Actions run of a repository, or why it could not be read. */
sealed interface CiStatus {
    data object NotConfigured : CiStatus
    data object Offline : CiStatus
    data object NoRuns : CiStatus
    data class Failed(val message: String) : CiStatus

    data class Run(
        val branch: String,
        val workflow: String,
        val status: String,
        val conclusion: String?,
        val durationMs: Long,
        /** True when the finished run has a non-expired artifact, i.e. the built APK can be downloaded. */
        val apkReady: Boolean,
        val createdAtMs: Long,
        val url: String
    ) : CiStatus {
        val state: CiState get() = when {
            status == "queued" || status == "waiting" || status == "pending" -> CiState.QUEUED
            status != "completed" -> CiState.RUNNING
            conclusion == "success" -> CiState.SUCCESS
            conclusion == "failure" || conclusion == "timed_out" || conclusion == "startup_failure" -> CiState.FAILURE
            conclusion == "cancelled" -> CiState.CANCELLED
            else -> CiState.OTHER
        }

        val succeeded: Boolean get() = conclusion == "success"

        fun ageMs(now: Long = System.currentTimeMillis()): Long = (now - createdAtMs).coerceAtLeast(0)
    }
}

/**
 * Reads the latest GitHub Actions run, on demand only (the panel calls it when the CI tile is visible or
 * refreshed; nothing polls in the background). It uses the user's existing `gh` login: the token in
 * `~/.config/gh/hosts.yml` when present, or whatever GH_TOKEN / GITHUB_TOKEN / gh's own keyring already provides.
 * The token is passed through the process environment, never on the command line or into the output.
 */
object CiStatusSource {
    private const val TIMEOUT_SECONDS = 30L
    private const val FIELDS = "databaseId,workflowName,headBranch,status,conclusion,createdAt,updatedAt,url"
    private val REPO = Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")

    @Volatile private var appContext: Context? = null
    @Volatile private var last: CiStatus? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /** The last fetched result, so a reopened tile can show it with its age until refreshed. */
    fun last(): CiStatus? = last

    fun clearLast() {
        last = null
    }

    /** Fetches the newest run of [repo] ("owner/name"), optionally only on [branch]. */
    suspend fun latest(repo: String, branch: String? = null): CiStatus {
        val result = fetch(repo.trim(), branch?.trim()?.takeIf { it.isNotEmpty() })
        last = result
        return result
    }

    private suspend fun fetch(repo: String, branch: String?): CiStatus {
        val context = appContext ?: return CiStatus.NotConfigured
        if (!REPO.matches(repo)) return CiStatus.NotConfigured
        val command = buildString {
            append("gh run list --repo ").append(q(repo)).append(" --limit 1")
            branch?.let { append(" --branch ").append(q(it)) }
            append(" --json ").append(FIELDS).append(" 2>&1")
        }
        val r = LocalEnvironmentManager.executeCommand(
            command = command,
            context = context,
            customEnv = ghEnv(context),
            timeoutSeconds = TIMEOUT_SECONDS
        )
        if (r.exitCode != 0) return classify(r)
        val array = jsonArray(r.output)
            ?: return CiStatus.Failed(r.output.lineSequence().firstOrNull { it.isNotBlank() }?.take(300) ?: "gh returned no JSON")
        val o = array.optJSONObject(0) ?: return CiStatus.NoRuns
        val created = millis(o.optString("createdAt"))
        val updated = millis(o.optString("updatedAt"))
        val status = o.optString("status")
        val conclusion = o.optString("conclusion").takeIf { it.isNotBlank() }
        val now = System.currentTimeMillis()
        val duration = when {
            created <= 0 -> 0L
            status != "completed" -> (now - created).coerceAtLeast(0)
            updated > created -> updated - created
            else -> (now - created).coerceAtLeast(0)
        }
        val id = o.optLong("databaseId")
        return CiStatus.Run(
            branch = o.optString("headBranch"),
            workflow = o.optString("workflowName"),
            status = status,
            conclusion = conclusion,
            durationMs = duration,
            apkReady = conclusion == "success" && id > 0 && hasArtifacts(context, repo, id),
            createdAtMs = created,
            url = o.optString("url")
        )
    }

    /** A finished successful run's artifacts: the APK is ready when at least one is still downloadable. */
    private suspend fun hasArtifacts(context: Context, repo: String, runId: Long): Boolean {
        val r = LocalEnvironmentManager.executeCommand(
            command = "gh api ${q("repos/$repo/actions/runs/$runId/artifacts")} 2>&1",
            context = context,
            customEnv = ghEnv(context),
            timeoutSeconds = TIMEOUT_SECONDS
        )
        if (r.exitCode != 0) return false
        val o = jsonObject(r.output) ?: return false
        val artifacts = o.optJSONArray("artifacts") ?: return false
        return (0 until artifacts.length()).any { i ->
            artifacts.optJSONObject(i)?.let { !it.optBoolean("expired") } == true
        }
    }

    private fun classify(r: LocalCommandResult): CiStatus {
        val out = r.output.lowercase()
        return when {
            out.contains("gh: not found") || out.contains("gh: command not found") ||
                out.contains("command not found") -> CiStatus.NotConfigured
            out.contains("not logged in") || out.contains("gh auth login") ||
                out.contains("authentication failed") || out.contains("bad credentials") -> CiStatus.NotConfigured
            out.contains("could not resolve") || out.contains("connection refused") ||
                out.contains("connection timed out") || out.contains("network is unreachable") ||
                out.contains("timeout") || out.contains("tls handshake") -> CiStatus.Offline
            else -> CiStatus.Failed(
                r.output.lineSequence().firstOrNull { it.isNotBlank() }?.take(300) ?: "gh exited with ${r.exitCode}"
            )
        }
    }

    // ---------------------------------------------------------------- small helpers

    private fun ghEnv(context: Context): Map<String, String> {
        val base = mapOf(
            "GH_NO_UPDATE_NOTIFIER" to "1",
            "GH_SPINNER_DISABLED" to "1",
            "GH_PAGER" to "cat",
            "NO_COLOR" to "1"
        )
        if (!System.getenv("GH_TOKEN").isNullOrBlank() || !System.getenv("GITHUB_TOKEN").isNullOrBlank()) return base
        val token = readGhToken(LocalEnvironmentManager.getHomeDir(context)) ?: return base
        return base + ("GH_TOKEN" to token)
    }

    /** The `oauth_token` of the user's gh login, if any. Never logged. */
    private fun readGhToken(home: File): String? {
        val hosts = File(home, ".config/gh/hosts.yml")
        if (!hosts.isFile) return null
        return runCatching {
            hosts.useLines { lines ->
                lines.map { it.trim() }
                    .firstOrNull { it.startsWith("oauth_token:") }
                    ?.substringAfter(':')
                    ?.trim()
                    ?.takeIf { it.isNotBlank() }
            }
        }.getOrNull()
    }

    private fun millis(iso: String): Long =
        runCatching { Instant.parse(iso).toEpochMilli() }.getOrDefault(0L)

    private fun jsonArray(text: String): JSONArray? {
        val start = text.indexOf('[')
        val end = text.lastIndexOf(']')
        if (start < 0 || end <= start) return null
        return runCatching { JSONArray(text.substring(start, end + 1)) }.getOrNull()
    }

    private fun jsonObject(text: String): JSONObject? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching { JSONObject(text.substring(start, end + 1)) }.getOrNull()
    }

    private fun q(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
