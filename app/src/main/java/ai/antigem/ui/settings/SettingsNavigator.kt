package ai.antigem.ui.settings

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue

/**
 * Search opened a result. [page]: that result's page while it is open (Back there goes back to the results; null while
 * the results show again). The rest is the page search was opened from, as it was: it comes back when search closes,
 * so Back goes result → results → where the search started (not to the result's page left under the results).
 */
internal data class SearchReturn(
    val page: SettingsSection?,
    val from: SettingsSection,
    val claudePage: ai.antigem.ui.claude.ClaudeSettingsPage,
    val openCodePage: ai.antigem.ui.opencode.OpenCodeSettingsPage,
    val codexPage: ai.antigem.ui.codex.CodexSettingsPage,
    val dshPage: ai.antigem.ui.dsh.DshSettingsPage,
) : java.io.Serializable

/**
 * Settings' own navigation: the page shown, the back stack that reached it, the sub-page each agent
 * page is on, search, and the leave guard for unsaved edits. One object instead of a dozen
 * rememberSaveable values spread through the 10k-line dialog, so the dialog only renders it and the
 * shell can ask it before changing the page.
 *
 * Saveable as it was before: [Saver] keeps every value the dialog used to remember, including search
 * and the page search came from (the search field and its scroll keep their own saveable state).
 */
@Stable
internal class SettingsNavigator(
    initialSection: SettingsSection = SettingsSection.MAIN,
    initialBack: List<SettingsSection> = emptyList(),
    initialChrootManagePath: String? = null,
    initialClaudePage: ai.antigem.ui.claude.ClaudeSettingsPage = ai.antigem.ui.claude.ClaudeSettingsPage.ACCOUNT,
    initialLanguageTextsId: String = ai.antigem.i18n.LanguageManager.currentId,
    initialOpenCodePage: ai.antigem.ui.opencode.OpenCodeSettingsPage = ai.antigem.ui.opencode.OpenCodeSettingsPage.SERVER,
    initialCodexPage: ai.antigem.ui.codex.CodexSettingsPage = ai.antigem.ui.codex.CodexSettingsPage.ACCOUNT,
    initialDshPage: ai.antigem.ui.dsh.DshSettingsPage = ai.antigem.ui.dsh.DshSettingsPage.SERVER,
    initialDevSectionExpanded: Boolean = false,
    initialSearchOpen: Boolean = false,
    initialSearchReturn: SearchReturn? = null,
) {
    var currentSection by mutableStateOf(initialSection)
    /** How this page was reached: Back walks it. A page deep-linked from the chat starts empty, so Back closes Settings. */
    var sectionBack by mutableStateOf(initialBack)
    /** The Ubuntu chroot shown on its page (null: the one in use). */
    var chrootManagePath by mutableStateOf(initialChrootManagePath)
    var claudePage by mutableStateOf(initialClaudePage)
    /** Settings → Language → the texts of this language. */
    var languageTextsId by mutableStateOf(initialLanguageTextsId)
    var openCodePage by mutableStateOf(initialOpenCodePage)
    var codexPage by mutableStateOf(initialCodexPage)
    var dshPage by mutableStateOf(initialDshPage)
    /** Developer & Device keeps its expansion while a device tool page is open. */
    var devSectionExpanded by mutableStateOf(initialDevSectionExpanded)
    /** Search over the pages; a result opens its page, and Back from there comes back to the results. */
    var searchOpen by mutableStateOf(initialSearchOpen)
    /** A result opened from search: its page, and the page search was opened from (see SearchReturn). */
    var searchReturn by mutableStateOf(initialSearchReturn)
    /** Where agents run has edits not saved yet (not saved: it lives while Settings is open, like its `remember` did). */
    var serversUnsaved by mutableStateOf(false)
    /** The way out the user took, waiting for their answer to "Unsaved server settings". */
    var pendingLeave by mutableStateOf<(() -> Unit)?>(null)
    /** The dialog's own Back (a section back to its parent, or out of Settings); app_mcp's app_back calls it. */
    var backStep by mutableStateOf<(() -> Unit)?>(null)

    fun openSection(section: SettingsSection) {
        if (section == currentSection) return
        sectionBack = sectionBack + currentSection
        currentSection = section
    }

    fun resetSection(section: SettingsSection) {
        sectionBack = emptyList()
        currentSection = section
    }

    /** Goes back to [section], dropping the pages that were opened after it. */
    fun returnToSection(section: SettingsSection) {
        val i = sectionBack.indexOfLast { it == section }
        sectionBack = if (i >= 0) sectionBack.take(i) else emptyList()
        currentSection = section
    }

    /** Every way out of the Servers page (Back, the arrow, Done, the switcher) asks first while its edits are unsaved. */
    fun leave(go: () -> Unit) {
        if (serversUnsaved && currentSection == SettingsSection.SERVERS) pendingLeave = go else go()
    }

    /** The answer to the unsaved-changes dialog: keep editing (the leave is dropped). */
    fun keepEditing() {
        pendingLeave = null
    }

    /** The answer to the unsaved-changes dialog: discard the page's edits and go. */
    fun discardAndLeave() {
        val go = pendingLeave
        pendingLeave = null
        serversUnsaved = false
        go?.invoke()
    }

    /** Search closes. After a result, the page search was opened from comes back as it was, not the result's page. */
    fun closeSearch() {
        searchReturn?.let { r ->
            claudePage = r.claudePage
            openCodePage = r.openCodePage
            codexPage = r.codexPage
            dshPage = r.dshPage
            currentSection = r.from
        }
        searchReturn = null
        searchOpen = false
    }

    /**
     * Back: the system's, or the top bar's arrow. [isAvailable]: the pages that can be opened now (a
     * disabled/hidden parent is skipped). [onDismiss]: closes Settings when there is nowhere left to go.
     */
    fun goBack(isAvailable: (SettingsSection) -> Boolean, onDismiss: () -> Unit) {
        val r = searchReturn
        when {
            searchOpen -> closeSearch()
            // a search result's page: back to the results (TalkBack goes back onto that result there)
            r != null && r.page == currentSection -> leave {
                searchReturn = r.copy(page = null)
                ai.antigem.ui.settings.search.SettingsSearchNav.backToResults = true
                searchOpen = true
            }
            // (a page opened from a result's page: Back walks to that page, then to the results; see the effect in the dialog)
            else -> leave {
                val stack = sectionBack
                when {
                    stack.isNotEmpty() -> {
                        sectionBack = stack.dropLast(1)
                        currentSection = stack.last()
                    }
                    // a deep-linked (or restored) page: Back walks up its parent chain instead of trapping the user
                    currentSection != SettingsSection.MAIN -> {
                        var up = currentSection.parent
                        var hops = 0
                        // a disabled/hidden parent is skipped; the chain always ends at MAIN (the enum's else branch)
                        while (up != SettingsSection.MAIN && !isAvailable(up) && hops++ < SettingsSection.entries.size) {
                            up = up.parent
                        }
                        sectionBack = emptyList()
                        currentSection = if (up == SettingsSection.MAIN || isAvailable(up)) up else SettingsSection.MAIN
                    }
                    else -> {
                        searchReturn = null
                        onDismiss()
                    }
                }
            }
        }
    }

    companion object {
        /** The values the dialog used to remember, in one saveable list (same behavior across process death). */
        val Saver: Saver<SettingsNavigator, Any> = listSaver(
            save = { n ->
                listOf(
                    n.currentSection.name,
                    n.sectionBack.joinToString(",") { it.name },
                    n.chrootManagePath.orEmpty(),
                    n.claudePage.name,
                    n.languageTextsId,
                    n.openCodePage.name,
                    n.codexPage.name,
                    n.dshPage.name,
                    n.devSectionExpanded,
                    n.searchOpen,
                    n.searchReturn?.let {
                        listOf(it.page?.name.orEmpty(), it.from.name, it.claudePage.name, it.openCodePage.name, it.codexPage.name, it.dshPage.name)
                            .joinToString(",")
                    }.orEmpty(),
                )
            },
            restore = { saved ->
                fun sectionOrNull(name: String) = SettingsSection.entries.firstOrNull { it.name == name }
                val from = (saved[10] as String).takeIf { it.isNotEmpty() }?.split(",") ?: emptyList()
                SettingsNavigator(
                    initialSection = sectionOrNull(saved[0] as String) ?: SettingsSection.MAIN,
                    initialBack = (saved[1] as String).takeIf { it.isNotEmpty() }?.split(",")?.mapNotNull(::sectionOrNull) ?: emptyList(),
                    initialChrootManagePath = (saved[2] as String).ifEmpty { null },
                    initialClaudePage = ai.antigem.ui.claude.ClaudeSettingsPage.entries.firstOrNull { it.name == saved[3] as String } ?: ai.antigem.ui.claude.ClaudeSettingsPage.entries.first(),
                    initialLanguageTextsId = saved[4] as String,
                    initialOpenCodePage = ai.antigem.ui.opencode.OpenCodeSettingsPage.entries.firstOrNull { it.name == saved[5] as String } ?: ai.antigem.ui.opencode.OpenCodeSettingsPage.entries.first(),
                    initialCodexPage = ai.antigem.ui.codex.CodexSettingsPage.entries.firstOrNull { it.name == saved[6] as String } ?: ai.antigem.ui.codex.CodexSettingsPage.entries.first(),
                    initialDshPage = ai.antigem.ui.dsh.DshSettingsPage.entries.firstOrNull { it.name == saved[7] as String } ?: ai.antigem.ui.dsh.DshSettingsPage.entries.first(),
                    initialDevSectionExpanded = saved[8] as Boolean,
                    initialSearchOpen = saved[9] as Boolean,
                    initialSearchReturn = if (from.size < 6) null else SearchReturn(
                        page = from[0].takeIf { it.isNotEmpty() }?.let(::sectionOrNull),
                        from = sectionOrNull(from[1]) ?: SettingsSection.MAIN,
                        claudePage = ai.antigem.ui.claude.ClaudeSettingsPage.entries.firstOrNull { it.name == from[2] } ?: ai.antigem.ui.claude.ClaudeSettingsPage.entries.first(),
                        openCodePage = ai.antigem.ui.opencode.OpenCodeSettingsPage.entries.firstOrNull { it.name == from[3] } ?: ai.antigem.ui.opencode.OpenCodeSettingsPage.entries.first(),
                        codexPage = ai.antigem.ui.codex.CodexSettingsPage.entries.firstOrNull { it.name == from[4] } ?: ai.antigem.ui.codex.CodexSettingsPage.entries.first(),
                        dshPage = ai.antigem.ui.dsh.DshSettingsPage.entries.firstOrNull { it.name == from[5] } ?: ai.antigem.ui.dsh.DshSettingsPage.entries.first(),
                    ),
                )
            },
        )
    }
}
