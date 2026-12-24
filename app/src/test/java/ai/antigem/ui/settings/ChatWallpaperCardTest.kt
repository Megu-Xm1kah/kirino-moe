package ai.antigem.ui.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatWallpaperCardTest {
    @Test
    fun noneShowsSuppressionInsteadOfOverrideNotice() {
        val state = chatWallpaperCardState(
            source = ChatWallpaperSource.NONE,
            hasThemeWallpaper = true,
            chatOverrideWallpaper = "art:starry_night"
        )

        assertTrue(state.showNoneSuppressesThemePictures)
        assertFalse(state.showChatOverrideSupersedesDefaults)
        assertFalse(state.showThemeHasNone)
        assertFalse(state.showPictureDefaults)
    }

    @Test
    fun activeChatOverrideSupersedesGlobalDefaults() {
        val theme = chatWallpaperCardState(
            source = ChatWallpaperSource.THEME,
            hasThemeWallpaper = true,
            chatOverrideWallpaper = "image"
        )
        assertTrue(theme.showChatOverrideSupersedesDefaults)
        assertFalse(theme.showNoneSuppressesThemePictures)

        val picture = chatWallpaperCardState(
            source = ChatWallpaperSource.PICTURE,
            hasThemeWallpaper = false,
            chatOverrideWallpaper = "none"
        )
        assertTrue(picture.showChatOverrideSupersedesDefaults)
        assertTrue(picture.showPictureDefaults)
    }

    @Test
    fun themeWithoutOwnWallpaperShowsHintUnlessOverridden() {
        val noOverride = chatWallpaperCardState(
            source = ChatWallpaperSource.THEME,
            hasThemeWallpaper = false,
            chatOverrideWallpaper = null
        )
        assertTrue(noOverride.showThemeHasNone)

        val overridden = chatWallpaperCardState(
            source = ChatWallpaperSource.THEME,
            hasThemeWallpaper = false,
            chatOverrideWallpaper = "image"
        )
        assertFalse(overridden.showThemeHasNone)
        assertTrue(overridden.showChatOverrideSupersedesDefaults)
    }

    @Test
    fun blankChatOverrideDoesNotSupersede() {
        val state = chatWallpaperCardState(
            source = ChatWallpaperSource.THEME,
            hasThemeWallpaper = true,
            chatOverrideWallpaper = "   "
        )

        assertFalse(state.showChatOverrideSupersedesDefaults)
    }
}
