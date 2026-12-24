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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.DrawerDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.i18n.L
import ai.antigem.i18n.LocalLanguageVersion

/**
 * A bounded inline preview of one surface using an unsaved [theme] draft and [appearance].
 *
 * Draws the same wallpaper/picture selection, framing, fade, vignette, static ambient and surface material a
 * draft would have, plus a read-only miniature of the Chat, Sidebar or Terminal using the draft palette, fonts,
 * density and bubble style. It never touches ThemeManager, never writes to the shared wallpaper cache, installs no
 * pointer input and starts no animation clock.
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
    @Suppress("UNUSED_VARIABLE") val languageVersion = LocalLanguageVersion.current
    val baseTypography = remember(draftTheme.id) { ThemeExtras.typographyFor(draftTheme.id) }
    val uiFontFamily = ThemeFonts.rememberThemeFont(draftTheme.appearance?.uiFont)
    val typography = remember(baseTypography, uiFontFamily) {
        ThemeFonts.withFontFamily(baseTypography, uiFontFamily)
    }
    val monoFontFamily = ThemeFonts.rememberThemeFont(draftTheme.appearance?.monoFont) ?: FontFamily.Monospace
    // Separate layers: recording one wallpaper draw must never overwrite another.
    val wallpaperLayer = rememberGraphicsLayer()
    val chatWallpaperLayer = rememberGraphicsLayer()
    MaterialTheme(colorScheme = scheme, typography = typography) {
        CompositionLocalProvider(LocalMonoFontFamily provides monoFontFamily) {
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
                                        blurLayer = chatWallpaperLayer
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
                SurfaceKind.SIDEBAR -> SidebarSample(
                    scheme = scheme,
                    card = card,
                    border = border,
                    material = material,
                    bubbleMaterial = bubbleMaterial
                )
                SurfaceKind.TERMINAL -> TerminalSample(
                    scheme = scheme,
                    foreground = terminalFg,
                    material = material,
                    bubbleMaterial = bubbleMaterial
                )
            }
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
    val bubbleGap = when (bubbleMaterial.density) {
        ChatDensity.COMPACT -> 2.dp
        ChatDensity.NORMAL -> 4.dp
        ChatDensity.COZY -> 6.dp
    }
    val bubblePadH = when (bubbleMaterial.density) {
        ChatDensity.COMPACT -> 5.dp
        ChatDensity.NORMAL -> 7.dp
        ChatDensity.COZY -> 9.dp
    }
    val bubblePadV = when (bubbleMaterial.density) {
        ChatDensity.COMPACT -> 2.dp
        ChatDensity.NORMAL -> 3.dp
        ChatDensity.COZY -> 4.dp
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(26.dp)
                .drawBehind {
                    drawSurfaceMaterial(
                        shape = topShape,
                        fill = topFill,
                        borderWidth = material.borderDp ?: 0.dp,
                        borderColor = borderColor
                    )
                }
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(scheme.primary))
            Text(
                text = L.common.chat,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.labelMedium,
                color = scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = L.common.preview,
                fontSize = 8.sp,
                color = scheme.onSurfaceVariant.copy(alpha = 0.65f),
                maxLines = 1
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 8.dp, vertical = 3.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = L.drawer.chatHistoryDrawer.today,
                fontSize = 8.sp,
                color = scheme.onSurfaceVariant.copy(alpha = 0.65f),
                maxLines = 1
            )
            Spacer(Modifier.height(bubbleGap))
            Box(Modifier.fillMaxWidth()) {
                Text(
                    text = L.chat.screen.howCanIHelpYouToday,
                    modifier = Modifier
                        .chatBubbleBackground(bubbleMaterial)
                        .padding(horizontal = bubblePadH, vertical = bubblePadV),
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 8.5.sp,
                    lineHeight = 10.sp,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.height(bubbleGap))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Text(
                    text = L.common.send,
                    modifier = Modifier
                        .chatBubbleBackground(bubbleMaterial)
                        .padding(horizontal = bubblePadH, vertical = bubblePadV),
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 8.5.sp,
                    lineHeight = 10.sp,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 5.dp)
                .height(26.dp)
                .drawBehind {
                    drawSurfaceMaterial(
                        shape = composerShape,
                        fill = composerFill,
                        borderWidth = material.borderDp ?: 1.dp,
                        borderColor = border.copy(alpha = if (material.borderDp == null) 0.75f else 0.7f)
                    )
                }
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = L.chat.screen.askAQuestionBrainstormIdeasOr,
                modifier = Modifier.weight(1f),
                fontSize = 8.sp,
                color = scheme.onSurfaceVariant.copy(alpha = 0.65f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Box(Modifier.size(12.dp).clip(CircleShape).background(scheme.primary.copy(alpha = 0.9f)))
        }
    }
}

@Composable
private fun SidebarSample(
    scheme: androidx.compose.material3.ColorScheme,
    card: Color,
    border: Color,
    material: SurfaceMaterialSpec,
    bubbleMaterial: ChatBubbleMaterial
) {
    val searchShape = RoundedCornerShape(8.dp)
    val searchFill = SurfaceMaterial.withOpacity(card, material.opacity ?: 0.55f)
    val rowGap = when (bubbleMaterial.density) {
        ChatDensity.COMPACT -> 1.dp
        ChatDensity.NORMAL -> 2.dp
        ChatDensity.COZY -> 3.dp
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(22.dp)
                .drawBehind {
                    drawSurfaceMaterial(
                        shape = searchShape,
                        fill = searchFill,
                        borderWidth = material.borderDp ?: 0.dp,
                        borderColor = border.copy(alpha = 0.5f)
                    )
                }
                .padding(horizontal = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.Search,
                contentDescription = null,
                tint = scheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.size(9.dp)
            )
            Text(
                text = L.drawer.chatHistoryDrawer.searchChats,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 8.sp,
                color = scheme.onSurfaceVariant.copy(alpha = 0.7f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.height(rowGap))
        SidebarHeader(text = L.drawer.chatHistoryDrawer.pinned, accent = scheme.primary, pin = true)
        SidebarRow(title = L.chat.screen.newChat, time = L.common.justNow, selected = true, dot = scheme.primary, scheme = scheme)
        SidebarRow(title = L.common.theme, time = L.common.justNow, selected = false, dot = scheme.tertiary, scheme = scheme)
        Spacer(Modifier.height(rowGap))
        SidebarHeader(text = L.drawer.chatHistoryDrawer.today, accent = scheme.secondary, pin = false)
        SidebarRow(title = L.common.settings, time = "", selected = false, dot = scheme.secondary, scheme = scheme)
        SidebarRow(title = L.common.terminal, time = "", selected = false, dot = scheme.outline, scheme = scheme)
    }
}

@Composable
private fun SidebarHeader(text: String, accent: Color, pin: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp, vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        if (pin) {
            Icon(
                imageVector = Icons.Outlined.PushPin,
                contentDescription = null,
                tint = accent.copy(alpha = 0.7f),
                modifier = Modifier.size(9.dp)
            )
        }
        Text(
            text = text,
            fontSize = 7.5.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.2.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            maxLines = 1
        )
    }
}

@Composable
private fun SidebarRow(
    title: String,
    time: String,
    selected: Boolean,
    dot: Color,
    scheme: androidx.compose.material3.ColorScheme
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(5.dp))
            .background(if (selected) scheme.secondaryContainer.copy(alpha = 0.45f) else Color.Transparent)
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(dot.copy(alpha = 0.85f)))
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            fontSize = 8.5.sp,
            color = scheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (time.isNotBlank()) {
            Text(
                text = time,
                fontSize = 7.sp,
                color = scheme.onSurfaceVariant.copy(alpha = 0.6f),
                maxLines = 1
            )
        }
    }
}

@Composable
private fun TerminalSample(
    scheme: androidx.compose.material3.ColorScheme,
    foreground: Color,
    material: SurfaceMaterialSpec,
    bubbleMaterial: ChatBubbleMaterial
) {
    val mono = LocalMonoFontFamily.current
    val lineHeight = when (bubbleMaterial.density) {
        ChatDensity.COMPACT -> 9.sp
        ChatDensity.NORMAL -> 10.sp
        ChatDensity.COZY -> 11.sp
    }
    val headerShape = material.cornerDp?.let { RoundedCornerShape(it) } ?: RoundedCornerShape(4.dp)
    val headerFill = SurfaceMaterial.withOpacity(scheme.surface, material.opacity ?: 0f)
    val headerBorder = material.borderDp ?: 0.dp
    val lines = listOf(
        "$ theme --preview" to scheme.primary,
        "  palette   ready" to foreground.copy(alpha = 0.85f),
        "$ echo hello" to scheme.primary,
        "hello" to foreground.copy(alpha = 0.82f),
        "$ _" to foreground.copy(alpha = 0.55f)
    )
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 9.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(14.dp)
                .drawBehind {
                    if (headerFill.alpha > 0f || headerBorder > 0.dp) {
                        drawSurfaceMaterial(
                            shape = headerShape,
                            fill = headerFill,
                            borderWidth = headerBorder,
                            borderColor = scheme.outline.copy(alpha = 0.6f)
                        )
                    }
                }
                .padding(horizontal = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(Modifier.size(5.dp).clip(CircleShape).background(scheme.primary))
            Text(
                text = L.common.terminal,
                fontFamily = mono,
                fontSize = 8.sp,
                fontWeight = FontWeight.SemiBold,
                color = foreground,
                maxLines = 1
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = L.common.preview,
                fontFamily = mono,
                fontSize = 7.sp,
                color = foreground.copy(alpha = 0.5f),
                maxLines = 1
            )
        }
        lines.forEach { (line, color) ->
            Text(
                text = line,
                fontFamily = mono,
                fontSize = 8.sp,
                lineHeight = lineHeight,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
