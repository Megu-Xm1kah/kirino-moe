package ai.antigem.companion.chat

import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import ai.antigem.companion.profile.CompanionMemoryCounts
import ai.antigem.companion.runtime.COMPANION_RUNTIME_DIGEST_MAX_CHARS
import ai.antigem.companion.runtime.CompanionActivitySnapshot
import ai.antigem.companion.runtime.buildCompanionRuntimeDigestBody

/**
 * Everything the companion sheet's collapsible info sidebar shows, as plain data.
 *
 * Text fields are empty when nothing is known: [screen], [project], [harness], [model], [effort]
 * and [digest] (the live runtime text without the `<runtime_state>` tags). Counts are never
 * negative and are 0 until the matching source reports something:
 * - [runningAgents] and [runningWorkers]: live streaming chats and their worker chats
 *   ([CompanionActivitySnapshot.running] / [CompanionActivitySnapshot.activeWorkers]).
 * - [approvals] and [questions]: chats waiting on the user.
 * - [preferences], [relationships], [ongoing] and [episodes]: companion memory entries per
 *   category ([CompanionMemoryCounts]).
 *
 * It is provided around the production [CompanionSheet] call, never built inside the sheet, so the
 * UI only reads it. [LocalCompanionSidebarState]'s default is an empty state, which makes the
 * sheet (and every preview or test) render without a provider.
 */
data class CompanionSidebarState(
    val screen: String = "",
    val project: String = "",
    val harness: String = "",
    val model: String = "",
    val effort: String = "",
    val digest: String = "",
    val runningAgents: Int = 0,
    val runningWorkers: Int = 0,
    val approvals: Int = 0,
    val questions: Int = 0,
    val preferences: Int = 0,
    val relationships: Int = 0,
    val ongoing: Int = 0,
    val episodes: Int = 0
)

/** The live companion info-sidebar state of the current window; empty when no provider is above. */
val LocalCompanionSidebarState: ProvidableCompositionLocal<CompanionSidebarState> =
    compositionLocalOf { CompanionSidebarState() }

/**
 * Builds the sheet's info-sidebar state from the live sources: the current screen and workspace,
 * the companion profile's harness/model/effort, the live activity snapshot and the memory counts.
 * Blank names become empty strings, counts are clamped to 0, and the runtime text is the same
 * bounded structured digest the model receives, without the `<runtime_state>` wrapper.
 */
fun companionSidebarState(
    screenName: String,
    snapshot: CompanionActivitySnapshot? = null,
    projectName: String? = null,
    harness: String? = null,
    model: String? = null,
    effort: String? = null,
    activeAgentName: String? = null,
    activeModelName: String? = null,
    memoryCounts: CompanionMemoryCounts = CompanionMemoryCounts.EMPTY,
    maxDigestChars: Int = COMPANION_RUNTIME_DIGEST_MAX_CHARS
): CompanionSidebarState = CompanionSidebarState()
    .withWorkspace(screenName = screenName, projectName = projectName)
    .withProfile(harness = harness, model = model, effort = effort)
    .withActivity(snapshot)
    .withMemory(memoryCounts)
    .withRuntimeDigest(
        screenName = screenName,
        snapshot = snapshot,
        projectName = projectName,
        activeAgentName = activeAgentName,
        activeModelName = activeModelName,
        maxChars = maxDigestChars
    )

/** Sets the screen and project labels; blank or null becomes an empty string. */
fun CompanionSidebarState.withWorkspace(
    screenName: String?,
    projectName: String?
): CompanionSidebarState = copy(
    screen = screenName.clean(),
    project = projectName.clean()
)

/** Sets the companion profile's harness, model and effort; blank or null becomes an empty string. */
fun CompanionSidebarState.withProfile(
    harness: String?,
    model: String?,
    effort: String?
): CompanionSidebarState = copy(
    harness = harness.clean(),
    model = model.clean(),
    effort = effort.clean()
)

/** Sets the live chat counts; a null snapshot means zero and negative counts are clamped to 0. */
fun CompanionSidebarState.withActivity(snapshot: CompanionActivitySnapshot?): CompanionSidebarState = copy(
    runningAgents = snapshot?.running?.coerceAtLeast(0) ?: 0,
    runningWorkers = snapshot?.activeWorkers?.coerceAtLeast(0) ?: 0,
    approvals = snapshot?.approvals?.coerceAtLeast(0) ?: 0,
    questions = snapshot?.questions?.coerceAtLeast(0) ?: 0
)

/** Sets the memory entry counts; a null value means zero and negative counts are clamped to 0. */
fun CompanionSidebarState.withMemory(counts: CompanionMemoryCounts?): CompanionSidebarState = copy(
    preferences = counts?.preferences?.coerceAtLeast(0) ?: 0,
    relationships = counts?.relationships?.coerceAtLeast(0) ?: 0,
    ongoing = counts?.ongoing?.coerceAtLeast(0) ?: 0,
    episodes = counts?.episodes?.coerceAtLeast(0) ?: 0
)

/**
 * Sets [CompanionSidebarState.digest] to the live runtime text: the same structured lines the
 * model gets in `<runtime_state>`, without the tags, bounded to [maxChars].
 */
fun CompanionSidebarState.withRuntimeDigest(
    screenName: String,
    snapshot: CompanionActivitySnapshot?,
    projectName: String? = null,
    activeAgentName: String? = null,
    activeModelName: String? = null,
    maxChars: Int = COMPANION_RUNTIME_DIGEST_MAX_CHARS
): CompanionSidebarState = copy(
    digest = if (maxChars <= 0) {
        ""
    } else {
        buildCompanionRuntimeDigestBody(
            screenName = screenName,
            snapshot = snapshot,
            projectName = projectName,
            activeAgentName = activeAgentName,
            activeModelName = activeModelName,
            maxChars = maxChars
        )
    }
)

private fun String?.clean(): String = this?.trim().orEmpty()
