package ai.antigem.ui.drawer

import ai.antigem.AppViewMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM-safe tests for the window-local history drawer visibility tracking. */
class DrawerVisibilityTest {
    @Test fun measuredPeekTracksReversalsWithoutWaitingForHalfway() {
        assertFalse(drawerHasVisiblePixels(0, 0f))
        assertFalse(drawerHasVisiblePixels(320, Float.NaN))
        assertFalse(drawerHasVisiblePixels(320, -320f))
        assertTrue(drawerHasVisiblePixels(320, -319f))
        assertTrue(drawerHasVisiblePixels(320, -80f))
        assertTrue(drawerHasVisiblePixels(320, -319f))
        assertFalse(drawerHasVisiblePixels(320, -320f))
        assertTrue(drawerHasVisiblePixels(480, -320f))
        assertTrue(drawerHasVisiblePixels(480, 0f))
    }

    @Test
    fun startsClosed() {
        assertFalse(DrawerVisibilityState().isOpen)
    }

    @Test
    fun staysOpenUntilEveryRegisteredOwnerIsClosedOrCleared() {
        val state = DrawerVisibilityState()
        val chat = Any()
        val teams = Any()

        state.setOpen(chat, true)
        assertTrue(state.isOpen)

        state.setOpen(teams, true)
        assertTrue(state.isOpen)

        state.setOpen(chat, false)
        assertTrue("the second owner is still open", state.isOpen)

        state.clear(teams)
        assertFalse(state.isOpen)
    }

    @Test
    fun repeatedUpdatesForTheSameOwnerStayIdempotent() {
        val state = DrawerVisibilityState()
        val owner = Any()

        state.setOpen(owner, true)
        state.setOpen(owner, true)
        assertTrue(state.isOpen)

        state.setOpen(owner, false)
        assertFalse(state.isOpen)
        state.clear(owner)
        assertFalse(state.isOpen)
    }

    @Test
    fun independentWindowStatesDoNotLeakIntoEachOther() {
        val mainWindow = DrawerVisibilityState()
        val otherWindow = DrawerVisibilityState()
        val mainOwner = Any()
        val otherOwner = Any()

        mainWindow.setOpen(mainOwner, true)
        assertTrue(mainWindow.isOpen)
        assertFalse(otherWindow.isOpen)

        otherWindow.setOpen(otherOwner, true)
        assertTrue(mainWindow.isOpen)
        assertTrue(otherWindow.isOpen)

        mainWindow.clear(mainOwner)
        assertFalse(mainWindow.isOpen)
        assertTrue(otherWindow.isOpen)

        otherWindow.clear(otherOwner)
        assertFalse(otherWindow.isOpen)
    }

    @Test
    fun clearingAnUnknownOwnerDoesNotAffectAnOpenOwner() {
        val state = DrawerVisibilityState()
        val owner = Any()
        state.setOpen(owner, true)
        state.clear(Any())
        assertTrue(state.isOpen)
        state.clear(owner)
        assertFalse(state.isOpen)
    }

    @Test
    fun overlaysHideOnlyForTheVisiblePagesOwnOpenDrawer() {
        val chat = DrawerVisibilityState()
        val teams = DrawerVisibilityState()

        chat.setOpen("chat-drawer", true)
        assertTrue(isDrawerOverlayHidden(AppViewMode.CHAT, chat, teams))
        assertFalse("an offscreen Chat drawer must not hide pills on Teams", isDrawerOverlayHidden(AppViewMode.TEAMS, chat, teams))
        assertFalse("an offscreen Chat drawer must not hide pills on other pages", isDrawerOverlayHidden(AppViewMode.IDE, chat, teams))
        assertFalse(isDrawerOverlayHidden(AppViewMode.SETTINGS, chat, teams))

        chat.clear("chat-drawer")
        teams.setOpen("teams-drawer", true)
        assertTrue(isDrawerOverlayHidden(AppViewMode.TEAMS, chat, teams))
        assertFalse("an offscreen Teams drawer must not hide pills on Chat", isDrawerOverlayHidden(AppViewMode.CHAT, chat, teams))
        assertFalse(isDrawerOverlayHidden(AppViewMode.NOTES, chat, teams))

        teams.clear("teams-drawer")
        assertFalse(isDrawerOverlayHidden(AppViewMode.CHAT, chat, teams))
        assertFalse(isDrawerOverlayHidden(AppViewMode.TEAMS, chat, teams))
    }
}
