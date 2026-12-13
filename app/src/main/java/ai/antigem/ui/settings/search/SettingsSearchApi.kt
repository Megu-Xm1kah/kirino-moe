package ai.antigem.ui.settings.search

import ai.antigem.theme.ClaudeTerracotta
import ai.antigem.ui.settings.SettingsSection
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.unit.dp
import ai.antigem.ui.components.talkBackFocusMark
import kotlinx.coroutines.delay

/*
 * Settings search, the part the pages use.
 *
 * A row is found by search when it has `Modifier.searchableSetting(…)` or sits in `SearchableSetting(…) { … }`:
 *
 *     SettingSwitchRow(title = L.x.lockThePills, …, modifier = Modifier.searchableSetting(SettingsSection.APPEARANCE, L.x.lockThePills))
 *     SearchableSetting(SettingsSection.AGENTS, L.x.vibrate, hint = L.x.vibrateHint, keywords = "buzz haptic") { VibrateRow(…) }
 *
 * The generateSettingsIndex build task reads these calls from the sources and writes the search index
 * (GeneratedSettingsIndex), so the arguments must be plain: `SettingsSection.X`, `L.a.b.c` texts (no function texts
 * with {placeholders}), string literals. Named arguments: hint, keywords, page (a sub-page: ClaudeSettingsPage /
 * OpenCodeSettingsPage / CodexSettingsPage name), jarvis (the Jarvis setting key whose value search
 * shows, a switch for true/false ones). At run time the call only makes the row the target of a search result:
 * the page scrolls to it and it flashes.
 *
 * Things that aren't in the sources (a theme's name, a pet) use `Modifier.searchTarget(section, title)`: the same
 * scroll and flash, nothing for the index.
 */

/** The row a search result opened: [title] on [section] scrolls into view and flashes once it is shown. */
internal class SearchTarget(val section: SettingsSection, val title: String, val token: Long)

internal object SettingsSearchNav {
    /** Snapshot state: rows read it while composing, and only the matching one reacts. */
    var target by mutableStateOf<SearchTarget?>(null)

    fun consume(token: Long) {
        if (target?.token == token) target = null
    }

    /** Set by Settings when Back on a result's page goes back to the results; the search screen reads it once. */
    var backToResults = false

    fun takeBackToResults(): Boolean = backToResults.also { backToResults = false }

    /** TalkBack names (see talkBackFocusMark): the row a result opened, and a page's title in the top bar. */
    const val TARGET_MARK = "settings-search-target"
    const val PAGE_TITLE_MARK = "settings-page-title"
}

/** This row in the search index (read at build time) and the target of its search result. */
@Suppress("UNUSED_PARAMETER")
fun Modifier.searchableSetting(
    section: SettingsSection,
    title: String,
    hint: String? = null,
    keywords: String? = null,
    page: String? = null,
    jarvis: String? = null,
): Modifier = searchTarget(section, title)

/** [content] (a row that takes no modifier) in the search index, like [searchableSetting]. */
@Suppress("UNUSED_PARAMETER")
@Composable
fun SearchableSetting(
    section: SettingsSection,
    title: String,
    hint: String? = null,
    keywords: String? = null,
    page: String? = null,
    jarvis: String? = null,
    content: @Composable () -> Unit,
) {
    Box(Modifier.searchTarget(section, title)) { content() }
}

/** Scrolls to this row and flashes it when a search result points at [title] on [section] (nothing for the index). */
fun Modifier.searchTarget(section: SettingsSection, title: String): Modifier {
    val t = SettingsSearchNav.target ?: return this
    if (t.section != section || t.title != title) return this
    return this.composed {
        val requester = remember { BringIntoViewRequester() }
        val flash = remember { Animatable(0f) }
        // the row's height, from its last draw (a plain holder: drawing must not change state)
        val height = remember { floatArrayOf(0f) }
        val talkBackOn = ai.antigem.ui.components.rememberTalkBackOn()
        val view = androidx.compose.ui.platform.LocalView.current
        LaunchedEffect(t.token) {
            // after the page's slide-in, so the scroll isn't lost in the transition
            delay(320)
            // the row with some room above and below, close to the middle instead of at an edge
            val h = height[0]
            runCatching { requester.bringIntoView(Rect(0f, -h * 1.5f, 1f, h * 2.5f)) }
            // TalkBack: the flash isn't seen, so TalkBack is put on the row (it reads it out, and the next swipe goes on
            // from there); if that can't be done, the row's name is said as before
            if (talkBackOn) {
                delay(60) // the scrolled page laid out first
                @Suppress("DEPRECATION")
                if (!ai.antigem.ui.components.moveTalkBackFocus(view, SettingsSearchNav.TARGET_MARK)) view.announceForAccessibility(title)
            }
            repeat(2) {
                flash.animateTo(1f, tween(220))
                flash.animateTo(0f, tween(380))
            }
            SettingsSearchNav.consume(t.token)
        }
        this
            .bringIntoViewRequester(requester)
            .then(if (talkBackOn) Modifier.talkBackFocusMark(SettingsSearchNav.TARGET_MARK) else Modifier)
            .drawWithContent {
                height[0] = size.height
                drawContent()
                if (flash.value > 0f) {
                    drawRoundRect(
                        ClaudeTerracotta.copy(alpha = 0.22f * flash.value),
                        cornerRadius = CornerRadius(14.dp.toPx())
                    )
                }
            }
    }
}
