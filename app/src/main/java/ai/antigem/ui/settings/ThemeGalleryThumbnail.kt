package ai.antigem.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import ai.antigem.theme.AppTheme
import ai.antigem.theme.ChatWallpaper
import ai.antigem.theme.themeCardWallpaper
import kotlinx.coroutines.CancellationException

/** Bounded side for gallery card thumbnails: cards never decode or hold the full-size wallpaper. */
internal const val THEME_GALLERY_THUMBNAIL_MIN_SIDE = 160

/**
 * Theme card wallpaper: drawn built-in art keeps using the shared art renderer; a theme's private image loads
 * lazily as a small bounded thumbnail through [ChatWallpaper.themeThumbnail], never as the full image.
 */
@Composable
internal fun ThemeCardThumbnail(
    theme: AppTheme,
    baseColor: Color,
    modifier: Modifier = Modifier
) {
    if (theme.wallpaper != AppTheme.WALLPAPER_IMAGE) {
        Box(modifier.then(Modifier.themeCardWallpaper(theme)))
        return
    }
    val thumbnail by produceState<ImageBitmap?>(
        initialValue = null,
        key1 = theme.id,
        key2 = theme.wallpaper
    ) {
        value = try {
            ChatWallpaper.themeThumbnail(theme, minSide = THEME_GALLERY_THUMBNAIL_MIN_SIDE)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // OutOfMemoryError included: a plain card beats a crash
            null
        }
    }
    Box(modifier) {
        val image = thumbnail
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            val fade = (theme.wallpaperFade ?: 0.5f).coerceIn(0f, 1f)
            if (fade > 0f) {
                Box(Modifier.fillMaxSize().background(baseColor.copy(alpha = fade)))
            }
        }
    }
}
