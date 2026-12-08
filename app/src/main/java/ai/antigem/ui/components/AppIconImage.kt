package ai.antigem.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import ai.antigem.R

/**
 * The launcher artwork uses a 108-unit adaptive canvas with the image in the middle 72 units.
 * Scale it 1.5x and clip it to show the same area as the launcher.
 * Clip the caller's modifier to the shape you want (rounded square, circle).
 */
@Composable
fun AppIconImage(contentDescription: String?, modifier: Modifier = Modifier) {
    Box(modifier.clipToBounds()) {
        val layer = Modifier.matchParentSize().graphicsLayer { scaleX = 1.5f; scaleY = 1.5f }
        Image(
            painter = painterResource(id = R.drawable.kirino_launcher_art),
            contentDescription = contentDescription,
            contentScale = ContentScale.FillBounds,
            modifier = layer
        )
    }
}
