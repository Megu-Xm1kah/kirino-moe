package ai.antigem.ui.drawer

import ai.antigem.AppViewMode
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.staticCompositionLocalOf

// Material sets the closed anchor to minus the measured width, including in RTL.
internal fun drawerHasVisiblePixels(widthPx: Int, offsetPx: Float): Boolean =
    widthPx > 0 && offsetPx.isFinite() && offsetPx > -widthPx.toFloat()

/**
 * Window-local visibility of the history drawer. Each AppDrawerContent instance registers under its own owner token
 * while composed, and removes the token on disposal, so an offscreen/left page cannot leave a stale open flag.
 * There is no global state: every window that wants to observe its drawers provides its own instance(s).
 */
@Stable
class DrawerVisibilityState {
    private val openOwners = mutableStateMapOf<Any, Unit>()

    /** True while at least one registered AppDrawerContent in this scope reports isOpen. */
    val isOpen: Boolean
        get() = openOwners.isNotEmpty()

    /** Registers/updates [owner]'s open state; false removes it. */
    fun setOpen(owner: Any, open: Boolean) {
        if (open) openOwners[owner] = Unit else openOwners.remove(owner)
    }

    /** Removes [owner]'s registration (called when its composition leaves). */
    fun clear(owner: Any) {
        openOwners.remove(owner)
    }
}

/**
 * The drawer visibility state for the current window/page. No provider (for example the floating chat window, which
 * has no floating switcher) means null and AppDrawerContent simply does nothing.
 */
internal val LocalDrawerVisibility = staticCompositionLocalOf<DrawerVisibilityState?> { null }

/**
 * Whether the floating switcher and the overview pill must be hidden on [page]. Only the drawer of the page that is
 * actually visible counts: an open drawer on a kept-but-offscreen page never hides the switcher on another page.
 */
internal fun isDrawerOverlayHidden(
    page: AppViewMode,
    chatDrawer: DrawerVisibilityState,
    teamsDrawer: DrawerVisibilityState
): Boolean = when (page) {
    AppViewMode.CHAT -> chatDrawer.isOpen
    AppViewMode.TEAMS -> teamsDrawer.isOpen
    else -> false
}
