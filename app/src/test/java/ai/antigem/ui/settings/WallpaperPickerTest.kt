package ai.antigem.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class WallpaperPickerTest {
    @Test
    fun galleryUsesSystemPhotoPickerWhenAvailable() {
        assertEquals(
            WallpaperGalleryPicker.SYSTEM_PHOTO_PICKER,
            wallpaperGalleryPickerFor(photoPickerAvailable = true),
        )
    }

    @Test
    fun galleryUsesLegacyMediaStorePickInsteadOfSafFallback() {
        assertEquals(
            WallpaperGalleryPicker.LEGACY_ACTION_PICK,
            wallpaperGalleryPickerFor(photoPickerAvailable = false),
        )
    }

    @Test
    fun filesAndLegacyGalleryOnlyAcceptImages() {
        assertEquals("image/*", WALLPAPER_IMAGE_MIME_TYPE)
    }
}
