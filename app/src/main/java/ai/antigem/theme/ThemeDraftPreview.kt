package ai.antigem.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DrawerDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.unit.dp

/**
 * A bounded inline preview of one surface using an unsaved [theme] draft and [appearance].
 *
 * Draws the same wallpaper/picture selection, framing, fade, vignette, static ambient and surface material a
 * draft would have, in a small box with abstract sample shapes. It never touches ThemeManager, never writes to
 * the shared wallpaper cache and starts no animation clock.
 */
@Composable
fun ThemeDraftPreview(
    theme: AppTheme,
    appearance: ThemeAppearance,
    surface: SurfaceKind,
    modifier: Modifier = Modifier
) {
    val draftTheme = theme.copy(appearance = appearance)
    val scheme = ThemeManager.schemeOf(draftTheme)
    val tokens = runCatching { ThemeManager.resolvedColors(draftTheme) }.getOrDefault(emptyMap())
    val wallpaperLayer = rememberGraphicsLayer()
    MaterialTheme(colorScheme = scheme) {
        val wallpaper = resolveDraftWallpaper(draftTheme, surface, scheme)
        val chatWallpaper = if (surface == SurfaceKind.TERMINAL) {
            resolveDraftWallpaper(draftTheme, SurfaceKind.CHAT, scheme)
        } else null
        val style = SurfaceWallpaper.styleOf(draftTheme, surface)
        val material = SurfaceMaterial.materialOf(draftTheme, surface)
        val bubbleMaterial = SurfaceMaterial.chatOf(draftTheme)
        val ambient = AmbientEffects.normalize(style?.ambient)
        val background = token(tokens, "background", scheme.background)
        val terminalBg = token(tokens, "terminal_bg", scheme.background)
        val terminalFg = token(tokens, "terminal_fg", scheme.onBackground)
        val card = token(tokens, "card", scheme.surface)
        val border = token(tokens, "border", scheme.outline)
        val shape = RoundedCornerShape(12.dp)
        val sidebarShape: Shape = material.cornerDp?.let { RoundedCornerShape(it) } ?: DrawerDefaults.shape
        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(160.dp)
                .clip(shape)
                .border(1.dp, scheme.outline.copy(alpha = 0.25f), shape)
                .drawBehind {
                    val hasWallpaper = wallpaper.image != null || wallpaper.art != null
                    if (surface == SurfaceKind.TERMINAL) {
                        drawRect(terminalBg)
                        // matches terminalWallpaper(): the shared chat framing when the terminal style is uncustomized,
                        // else the terminal override; the old 55 % layer stays unless a terminal fade is set
                        if (ChatWallpaper.inTerminal) {
                            if (!wallpaper.framing.customized && !wallpaper.effects.customized) {
                                if (chatWallpaper != null && (chatWallpaper.image != null || chatWallpaper.art != null)) {
                                    drawPreviewWallpaperLayer(
                                        base = scheme.background,
                                        alpha = 0.55f,
                                        image = chatWallpaper.image,
                                        art = chatWallpaper.art,
                                        fade = chatWallpaper.fade,
                                        framing = chatWallpaper.framing,
                                        effects = chatWallpaper.effects,
                                        blurLayer = wallpaperLayer
                                    )
                                }
                            } else if (hasWallpaper) {
                                drawPreviewWallpaperLayer(
                                    base = scheme.background,
                                    alpha = if (wallpaper.framing.fade == null) 0.55f else 1f,
                                    image = wallpaper.image,
                                    art = wallpaper.art,
                                    fade = wallpaper.fade,
                                    framing = wallpaper.framing,
                                    effects = wallpaper.effects,
                                    blurLayer = wallpaperLayer
                                )
                            }
                        }
                    } else {
                        drawRect(background)
                        if (hasWallpaper) {
                            drawPreviewSurface(
                                image = wallpaper.image,
                                art = wallpaper.art,
                                base = scheme.background,
                                fade = wallpaper.fade,
                                framing = wallpaper.framing,
                                effects = wallpaper.effects,
                                blurLayer = wallpaperLayer
                            )
                        }
                        if (surface == SurfaceKind.SIDEBAR) {
                            drawSidebarMaterial(sidebarShape, material, scheme, hasWallpaper)
                        }
                    }
                    if (ambient != null) {
                        drawAmbientStatic(
                            effect = ambient,
                            base = if (surface == SurfaceKind.TERMINAL) terminalBg else scheme.background,
                            primary = scheme.primary,
                            secondary = scheme.secondary,
                            tertiary = scheme.tertiary
                        )
                    }
                }
        ) {
            when (surface) {
                SurfaceKind.CHAT -> ChatSample(
                    scheme = scheme,
                    material = material,
                    bubbleMaterial = bubbleMaterial,
                    hasWallpaper = wallpaper.image != null || wallpaper.art != null,
                    card = card,
                    border = border
                )
                SurfaceKind.SIDEBAR -> SidebarSample(scheme = scheme)
                SurfaceKind.TERMINAL -> TerminalSample(scheme = scheme, foreground = terminalFg)
            }
        }
    }
}

private class DraftWallpaper(
    val image: ImageBitmap?,
    val art: (DrawScope.() -> Unit)?,
    val fade: Float,
    val framing: SurfaceFraming,
    val effects: WallpaperEffects
)

private fun resolveDraftWallpaper(theme: AppTheme, surface: SurfaceKind, scheme: androidx.compose.material3.ColorScheme): DraftWallpaper {
    val style = SurfaceWallpaper.styleOf(theme, surface)
    val framing = SurfaceWallpaper.framingOf(style)
    val effects = WallpaperEffects.from(style, ChatWallpaper.soften)
    if (ChatWallpaper.mode == ChatWallpaper.Mode.NONE) return DraftWallpaper(null, null, 0f, framing, effects)
    val override = framing.wallpaper?.trim()?.takeIf { it.isNotEmpty() }
    val isNone = override != null && override.equals(SurfaceStyle.WALLPAPER_NONE, ignoreCase = true)
    val isImage = override == AppTheme.WALLPAPER_IMAGE
    val artId = override?.takeIf { it.startsWith(AppTheme.WALLPAPER_ART) }?.removePrefix(AppTheme.WALLPAPER_ART)
    val own = if (isNone || artId != null) null else {
        ChatWallpaper.themeImageOf(theme, if (isImage) AppTheme.WALLPAPER_IMAGE else theme.wallpaper)
    }
    val user = ChatWallpaper.userImage
    val defaultPicture = if (ChatWallpaper.mode == ChatWallpaper.Mode.PICTURE && user != null) user else own
    val picture = when {
        isNone || artId != null -> null
        // "image" is the theme's own picture, even while the user's picture is set
        isImage -> own
        else -> defaultPicture
    }
    val art = when {
        isNone || isImage -> null
        artId != null -> artOf(artId)
        else -> if (picture == null) artFor(theme) else null
    }
    val image = picture?.let { effects.imageOf(it) }
    val chosenFade = if (picture != null && picture === user) ChatWallpaper.fade else (theme.wallpaperFade ?: 0.5f)
    val fade = if (picture != null) {
        runCatching {
            SurfaceWallpaper.effectiveFade(framing.fade, chosenFade, ChatWallpaper.minFade(picture, scheme.background, scheme.onBackground, 7f))
        }.getOrDefault(framing.fade ?: chosenFade)
    } else (framing.fade ?: 0f)
    return DraftWallpaper(image, art, fade, framing, effects)
}

private fun DrawScope.drawSidebarMaterial(
    shape: Shape,
    material: SurfaceMaterialSpec,
    scheme: androidx.compose.material3.ColorScheme,
    hasWallpaper: Boolean
) {
    val fill: Color = when {
        material.opacity != null -> SurfaceMaterial.withOpacity(scheme.surface, material.opacity)
        material.blurDp != null && material.blurDp > 0.dp -> scheme.surface.copy(alpha = 0.88f)
        hasWallpaper -> Color.Transparent
        else -> scheme.surface
    }
    val borderWidth = material.borderDp ?: 0.dp
    if (fill.alpha > 0f || borderWidth > 0.dp) {
        drawSurfaceMaterial(
            shape = shape,
            fill = fill,
            borderWidth = borderWidth,
            borderColor = scheme.outline.copy(alpha = 0.7f)
        )
    }
}

/**
 * Draws one wallpaper picture ([base] plus the framed picture/art) at [alpha] over the already painted surface.
 * Below 1 the whole picture is composited through a bounded saveLayer, matching drawSharedWallpaper's alpha.
 */
private fun DrawScope.drawPreviewWallpaperLayer(
    base: Color,
    alpha: Float,
    image: ImageBitmap?,
    art: (DrawScope.() -> Unit)?,
    fade: Float,
    framing: SurfaceFraming,
    effects: WallpaperEffects,
    blurLayer: androidx.compose.ui.graphics.layer.GraphicsLayer?
) {
    if (image == null && art == null) return
    val a = alpha.coerceIn(0f, 1f)
    if (a >= 1f) {
        drawRect(base)
        drawPreviewSurface(image, art, base, fade, framing, effects, blurLayer)
        return
    }
    if (a <= 0f) return
    drawIntoCanvas { canvas ->
        val paint = Paint().apply { this.alpha = a }
        canvas.saveLayer(Rect(0f, 0f, size.width, size.height), paint)
        drawRect(base)
        drawPreviewSurface(image, art, base, fade, framing, effects, blurLayer)
        canvas.restore()
    }
}

private fun DrawScope.drawPreviewSurface(
    image: ImageBitmap?,
    art: (DrawScope.() -> Unit)?,
    base: Color,
    fade: Float,
    framing: SurfaceFraming,
    effects: WallpaperEffects,
    blurLayer: androidx.compose.ui.graphics.layer.GraphicsLayer?
) {
    when {
        image != null -> drawWallpaperPicture(image, base, fade, framing, effects, blurLayer)
        art != null -> drawSurfaceArt(art, base, fade, framing)
    }
}

private fun token(tokens: Map<String, Long>, key: String, fallback: Color): Color =
    tokens[key]?.let { runCatching { Color(it.toInt()) }.getOrNull() } ?: fallback

@Composable
private fun ChatSample(
    scheme: androidx.compose.material3.ColorScheme,
    material: SurfaceMaterialSpec,
    bubbleMaterial: ChatBubbleMaterial,
    hasWallpaper: Boolean,
    card: Color,
    border: Color
) {
    val topShape: Shape = material.cornerDp?.let { RoundedCornerShape(it) } ?: RectangleShape
    val composerShape = material.cornerDp?.let { RoundedCornerShape(it) } ?: RoundedCornerShape(24.dp)
    val blurFallback = material.blurDp != null && material.blurDp > 0.dp
    val topFill = SurfaceMaterial.withOpacity(
        scheme.background,
        material.opacity ?: when {
            blurFallback -> 0.80f
            hasWallpaper -> 0f
            else -> 1f
        }
    )
    val composerFill = SurfaceMaterial.withOpacity(
        card,
        material.opacity ?: if (blurFallback) 0.80f else 1f
    )
    val borderColor = scheme.outline.copy(alpha = 0.7f)
    Column(Modifier.fillMaxSize()) {
        // top bar sample
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(30.dp)
                .drawBehind {
                    drawSurfaceMaterial(
                        shape = topShape,
                        fill = topFill,
                        borderWidth = material.borderDp ?: 0.dp,
                        borderColor = borderColor
                    )
                }
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            SampleBar(width = 62.dp, height = 5.dp, color = scheme.onSurface.copy(alpha = 0.85f))
        }
        // bubble sample
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.CenterEnd
        ) {
            Column(
                modifier = Modifier
                    .chatBubbleBackground(bubbleMaterial)
                    .padding(
                        horizontal = bubbleMaterial.density.contentHorizontal,
                        vertical = bubbleMaterial.density.contentVertical
                    ),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                SampleBar(width = 70.dp, height = 4.dp, color = scheme.onSurface.copy(alpha = 0.8f))
                SampleBar(width = 46.dp, height = 4.dp, color = scheme.onSurface.copy(alpha = 0.6f))
            }
        }
        // composer sample
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp)
                .height(34.dp)
                .drawBehind {
                    drawSurfaceMaterial(
                        shape = composerShape,
                        fill = composerFill,
                        borderWidth = material.borderDp ?: 1.dp,
                        borderColor = border.copy(alpha = if (material.borderDp == null) 0.75f else 0.7f)
                    )
                }
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            SampleBar(width = 88.dp, height = 4.dp, color = scheme.onSurface.copy(alpha = 0.6f))
        }
    }
}

@Composable
private fun SidebarSample(scheme: androidx.compose.material3.ColorScheme) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        repeat(4) { index ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(if (index == 0) 14.dp else 10.dp)
                        .clip(CircleShape)
                        .background(scheme.onSurface.copy(alpha = if (index == 0) 0.8f else 0.5f))
                )
                Spacer(Modifier.width(8.dp))
                SampleBar(
                    width = if (index % 2 == 0) 96.dp else 72.dp,
                    height = 4.dp,
                    color = scheme.onSurface.copy(alpha = if (index == 0) 0.8f else 0.55f)
                )
            }
        }
    }
}

@Composable
private fun TerminalSample(scheme: androidx.compose.material3.ColorScheme, foreground: Color) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        repeat(4) { index ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                SampleBar(width = 12.dp, height = 4.dp, color = scheme.primary.copy(alpha = 0.9f))
                Spacer(Modifier.width(6.dp))
                SampleBar(
                    width = if (index % 2 == 0) 118.dp else 84.dp,
                    height = 4.dp,
                    color = foreground.copy(alpha = if (index == 3) 0.45f else 0.85f)
                )
            }
        }
    }
}

@Composable
private fun SampleBar(width: androidx.compose.ui.unit.Dp, height: androidx.compose.ui.unit.Dp, color: Color) {
    Box(
        Modifier
            .width(width)
            .height(height)
            .clip(RoundedCornerShape(2.dp))
            .background(color)
    )
}
