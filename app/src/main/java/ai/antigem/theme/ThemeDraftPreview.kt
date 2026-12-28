package ai.antigem.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
 * density and bubble style. When [fullScreen] is true it renders the same interface at real scale, filling the
 * available space behind the appearance editor chrome. It never touches ThemeManager, never writes to the shared
 * wallpaper cache, installs no pointer input and starts no animation clock.
 */
@Composable
fun ThemeDraftPreview(
    theme: AppTheme,
    appearance: ThemeAppearance,
    surface: SurfaceKind,
    modifier: Modifier = Modifier,
    fullScreen: Boolean = false
) {
    val draftTheme = theme.copy(appearance = appearance)
    val scheme = ThemeManager.schemeOf(draftTheme)
    val tokens = runCatching { ThemeManager.resolvedColors(draftTheme) }.getOrDefault(emptyMap())
    @Suppress("UNUSED_VARIABLE") val languageVersion = LocalLanguageVersion.current
    val draftAppearance = draftTheme.appearance
    val uiTuning = draftAppearance?.typography?.get("ui")
    val chatTuning = draftAppearance?.typography?.get("chat")
    val codeTuning = draftAppearance?.typography?.get("code")
    val uiFontFamily = ThemeFonts.rememberThemeFont(draftAppearance?.uiFont, uiTuning?.weight, uiTuning?.italic)
    val chatFontFamily = ThemeFonts.rememberThemeFont(
        draftAppearance?.chatFont ?: draftAppearance?.uiFont,
        chatTuning?.weight,
        chatTuning?.italic
    )
    val monoFontFamily = ThemeFonts.rememberThemeFont(
        draftAppearance?.monoFont,
        codeTuning?.weight,
        codeTuning?.italic
    ) ?: FontFamily.Monospace
    val previewFonts = PreviewFonts(
        uiFamily = uiFontFamily,
        chatFamily = chatFontFamily,
        codeFamily = monoFontFamily,
        uiTuning = uiTuning,
        chatTuning = chatTuning,
        codeTuning = codeTuning
    )
    val baseTypography = remember(draftTheme.id) { ThemeExtras.typographyFor(draftTheme.id) }
    val typography = remember(baseTypography, uiFontFamily) {
        ThemeFonts.withFontFamily(baseTypography, uiFontFamily)
    }
    // Separate layers: recording one wallpaper draw must never overwrite another.
    val wallpaperLayer = rememberGraphicsLayer()
    val chatWallpaperLayer = rememberGraphicsLayer()
    MaterialTheme(colorScheme = scheme, typography = typography) {
        CompositionLocalProvider(LocalMonoFontFamily provides monoFontFamily) {
            val wallpaper = resolveDraftWallpaper(draftTheme, surface, scheme)
            val chatWallpaper = if (surface == SurfaceKind.TERMINAL || (fullScreen && surface == SurfaceKind.SIDEBAR)) {
                resolveDraftWallpaper(draftTheme, SurfaceKind.CHAT, scheme)
            } else null
            val style = SurfaceWallpaper.styleOf(draftTheme, surface)
            val material = SurfaceMaterial.materialOf(draftTheme, surface)
            val topBar = resolvePreviewComponent(draftAppearance, ComponentStyles.TOP_BAR)
            val composer = resolvePreviewComponent(draftAppearance, ComponentStyles.COMPOSER)
            val bubbles = resolvePreviewComponent(draftAppearance, ComponentStyles.BUBBLES)
            val code = resolvePreviewComponent(draftAppearance, ComponentStyles.CODE)
            val sidebarHeader = resolvePreviewComponent(draftAppearance, ComponentStyles.SIDEBAR_HEADER, rawOnly = true)
            val sidebarRow = resolvePreviewComponent(draftAppearance, ComponentStyles.SIDEBAR_ROW, rawOnly = true)
            val sidebarFooter = resolvePreviewComponent(draftAppearance, ComponentStyles.SIDEBAR_FOOTER, rawOnly = true)
            val terminal = resolvePreviewComponent(draftAppearance, ComponentStyles.TERMINAL)
            val bubbleMaterial = previewBubbleMaterial(draftTheme, bubbles.style)
            val ambient = AmbientEffects.paramsOf(draftTheme, surface)
            val chatBackdropAmbient = if (fullScreen && surface == SurfaceKind.SIDEBAR) {
                AmbientEffects.paramsOf(draftTheme, SurfaceKind.CHAT)
            } else null
            val background = token(tokens, "background", scheme.background)
            val terminalBg = token(tokens, "terminal_bg", scheme.background)
            val terminalFg = token(tokens, "terminal_fg", scheme.onBackground)
            val card = token(tokens, "card", scheme.surface)
            val border = token(tokens, "border", scheme.outline)
            val shape = RoundedCornerShape(12.dp)
            val sidebarShape: Shape = DrawerBackdrop.sheetShape(DrawerBackdrop.cornerRadius(material))
            val sidebarStyle = if (surface == SurfaceKind.SIDEBAR) style else draftAppearance?.sidebar
            val sidebarTint = DrawerBackdrop.tintColorOf(sidebarStyle)
            val sidebarOverlay = if (!fullScreen && surface == SurfaceKind.SIDEBAR) {
                Modifier
                    .appearanceTintBehind(sidebarTint, sidebarShape)
                    .appearanceBorder(
                        style = sidebarStyle,
                        edge = AppearanceEdge.DRAWER,
                        shape = sidebarShape,
                        fallbackColor = scheme.outline.copy(alpha = 0.7f),
                        fallbackWidth = 0.dp
                    )
            } else Modifier
            val frameModifier = if (fullScreen) {
                modifier.fillMaxSize()
            } else {
                modifier
                    .fillMaxWidth()
                    .height(160.dp)
                    .clip(shape)
                    .border(1.dp, scheme.outline.copy(alpha = 0.25f), shape)
            }
            Box(
                modifier = frameModifier
                    .drawBehind {
                        val hasWallpaper = wallpaper.image != null || wallpaper.art != null
                        when {
                            surface == SurfaceKind.TERMINAL -> {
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
                            }
                            fullScreen && surface == SurfaceKind.SIDEBAR -> {
                                drawRect(background)
                                if (chatWallpaper != null && (chatWallpaper.image != null || chatWallpaper.art != null)) {
                                    drawPreviewSurface(
                                        image = chatWallpaper.image,
                                        art = chatWallpaper.art,
                                        base = scheme.background,
                                        fade = chatWallpaper.fade,
                                        framing = chatWallpaper.framing,
                                        effects = chatWallpaper.effects,
                                        blurLayer = chatWallpaperLayer
                                    )
                                }
                                if (chatBackdropAmbient != null) {
                                    drawAmbientStatic(
                                        params = chatBackdropAmbient,
                                        base = scheme.background,
                                        primary = scheme.primary,
                                        secondary = scheme.secondary,
                                        tertiary = scheme.tertiary
                                    )
                                }
                            }
                            else -> {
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
                        }
                        if (ambient != null && !fullScreen) {
                            drawAmbientStatic(
                                params = ambient,
                                base = if (surface == SurfaceKind.TERMINAL) terminalBg else scheme.background,
                                primary = scheme.primary,
                                secondary = scheme.secondary,
                                tertiary = scheme.tertiary
                            )
                        }
                    }
                    .then(sidebarOverlay)
                    .then(
                        if (fullScreen && ambient != null && surface != SurfaceKind.SIDEBAR) {
                            Modifier.ambientPreview(ambient, if (surface == SurfaceKind.TERMINAL) terminalBg else scheme.background,
                                scheme.primary, scheme.secondary, scheme.tertiary)
                        } else Modifier
                    )
            ) {
                when (surface) {
                    SurfaceKind.CHAT -> if (fullScreen) {
                        FullScreenChatSample(
                            scheme = scheme,
                            topBar = topBar,
                            composer = composer,
                            bubbles = bubbles,
                            code = code,
                            bubbleMaterial = bubbleMaterial,
                            hasWallpaper = wallpaper.image != null || wallpaper.art != null,
                            card = card,
                            border = border,
                            fonts = previewFonts
                        )
                    } else {
                        ChatSample(
                            scheme = scheme,
                            topBar = topBar,
                            composer = composer,
                            bubbles = bubbles,
                            bubbleMaterial = bubbleMaterial,
                            hasWallpaper = wallpaper.image != null || wallpaper.art != null,
                            card = card,
                            border = border,
                            fonts = previewFonts
                        )
                    }
                    SurfaceKind.SIDEBAR -> if (fullScreen) {
                        val drawerModifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(0.86f)
                            .clip(sidebarShape)
                            .drawBehind {
                                val hasSidebarWallpaper = wallpaper.image != null || wallpaper.art != null
                                if (hasSidebarWallpaper) {
                                    drawPreviewSurface(
                                        image = wallpaper.image,
                                        art = wallpaper.art,
                                        base = background,
                                        fade = wallpaper.fade,
                                        framing = wallpaper.framing,
                                        effects = wallpaper.effects,
                                        blurLayer = wallpaperLayer
                                    )
                                }
                                drawSidebarMaterial(sidebarShape, material, scheme, hasSidebarWallpaper)
                            }
                            .then(
                                if (ambient != null) Modifier.ambientPreview(
                                    ambient, background, scheme.primary, scheme.secondary, scheme.tertiary
                                ) else Modifier
                            )
                            .appearanceTintBehind(sidebarTint, sidebarShape)
                            .appearanceBorder(
                                style = sidebarStyle,
                                edge = AppearanceEdge.DRAWER,
                                shape = sidebarShape,
                                fallbackColor = scheme.outline.copy(alpha = 0.7f),
                                fallbackWidth = 0.dp
                            )
                        FullScreenSidebarSample(
                            modifier = drawerModifier,
                            scheme = scheme,
                            card = card,
                            border = border,
                            material = material,
                            bubbleMaterial = bubbleMaterial,
                            sidebarHeader = sidebarHeader,
                            sidebarRow = sidebarRow,
                            sidebarFooter = sidebarFooter,
                            fonts = previewFonts
                        )
                    } else {
                        SidebarSample(
                            scheme = scheme,
                            card = card,
                            border = border,
                            material = material,
                            bubbleMaterial = bubbleMaterial,
                            sidebarHeader = sidebarHeader,
                            sidebarRow = sidebarRow,
                            sidebarFooter = sidebarFooter,
                            fonts = previewFonts
                        )
                    }
                    SurfaceKind.TERMINAL -> if (fullScreen) {
                        FullScreenTerminalSample(
                            scheme = scheme,
                            foreground = terminalFg,
                            background = terminalBg,
                            terminal = terminal,
                            bubbleMaterial = bubbleMaterial,
                            fonts = previewFonts
                        )
                    } else {
                        TerminalSample(
                            scheme = scheme,
                            foreground = terminalFg,
                            background = terminalBg,
                            terminal = terminal,
                            bubbleMaterial = bubbleMaterial,
                            fonts = previewFonts
                        )
                    }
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
    if (fill.alpha > 0f) {
        drawSurfaceMaterial(
            shape = shape,
            fill = fill,
            borderWidth = 0.dp,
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
    topBar: PreviewComponent,
    composer: PreviewComponent,
    bubbles: PreviewComponent,
    bubbleMaterial: ChatBubbleMaterial,
    hasWallpaper: Boolean,
    card: Color,
    border: Color,
    fonts: PreviewFonts
) {
    val topMaterial = topBar.material
    val composerMaterial = composer.material
    val topShape: Shape = topMaterial.cornerDp?.let { DrawerBackdrop.headerShape(it) } ?: RectangleShape
    val composerShape = composerMaterial.cornerDp?.let { RoundedCornerShape(it) } ?: RoundedCornerShape(24.dp)
    val topBlurFallback = (topMaterial.blurDp ?: 0.dp) > 0.dp
    val topFill = SurfaceMaterial.withOpacity(
        scheme.background,
        topMaterial.opacity ?: when {
            topBlurFallback -> 0.80f
            hasWallpaper -> 0f
            else -> 1f
        }
    )
    val composerBlurFallback = (composerMaterial.blurDp ?: 0.dp) > 0.dp
    val composerFill = SurfaceMaterial.withOpacity(
        card,
        composerMaterial.opacity ?: if (composerBlurFallback) 0.80f else 1f
    )
    val borderColor = scheme.outline.copy(alpha = 0.7f)
    val bubbleShape = SurfaceMaterial.bubbleShape(bubbleMaterial)
    val bubbleBorderFallback = when (bubbleMaterial.style) {
        BubbleStyle.OUTLINED -> scheme.outline.copy(alpha = 0.7f)
        BubbleStyle.GLASS -> scheme.onSurface.copy(alpha = 0.18f)
        else -> scheme.onSurface.copy(alpha = 0.22f)
    }
    val uiLabelMedium = fonts.ui(MaterialTheme.typography.labelMedium)
    val uiLabelSmall = fonts.ui(MaterialTheme.typography.labelSmall)
    val chatLabelSmall = fonts.chat(MaterialTheme.typography.labelSmall)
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
                        borderWidth = 0.dp,
                        borderColor = Color.Transparent
                    )
                }
                .appearanceTintBehind(topBar.tint, topShape)
                .appearanceBorder(
                    style = topBar.style,
                    edge = AppearanceEdge.HEADER,
                    shape = topShape,
                    fallbackColor = borderColor,
                    fallbackWidth = 0.dp
                )
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(scheme.primary))
            Text(
                text = L.common.chat,
                modifier = Modifier.weight(1f),
                style = uiLabelMedium,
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
                        .appearanceTintBehind(bubbles.tint, bubbleShape)
                        .appearanceBorder(
                            style = bubbles.style,
                            edge = AppearanceEdge.COMPONENT,
                            shape = bubbleShape,
                            fallbackColor = bubbleBorderFallback,
                            fallbackWidth = if (bubbleMaterial.style == BubbleStyle.OUTLINED) 1.dp else 0.dp
                        )
                        .padding(horizontal = bubblePadH, vertical = bubblePadV),
                    style = chatLabelSmall,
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
                        .appearanceTintBehind(bubbles.tint, bubbleShape)
                        .appearanceBorder(
                            style = bubbles.style,
                            edge = AppearanceEdge.COMPONENT,
                            shape = bubbleShape,
                            fallbackColor = bubbleBorderFallback,
                            fallbackWidth = if (bubbleMaterial.style == BubbleStyle.OUTLINED) 1.dp else 0.dp
                        )
                        .padding(horizontal = bubblePadH, vertical = bubblePadV),
                    style = chatLabelSmall,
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
                        borderWidth = 0.dp,
                        borderColor = Color.Transparent
                    )
                }
                .appearanceTintBehind(composer.tint, composerShape)
                .appearanceBorder(
                    style = composer.style,
                    edge = AppearanceEdge.COMPONENT,
                    shape = composerShape,
                    fallbackColor = border.copy(alpha = 0.75f),
                    fallbackWidth = 1.dp
                )
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = L.chat.screen.askAQuestionBrainstormIdeasOr,
                modifier = Modifier.weight(1f),
                style = uiLabelSmall,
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
    bubbleMaterial: ChatBubbleMaterial,
    sidebarHeader: PreviewComponent,
    sidebarRow: PreviewComponent,
    sidebarFooter: PreviewComponent,
    fonts: PreviewFonts
) {
    val searchShape = RoundedCornerShape(8.5.dp)
    val searchFill = SurfaceMaterial.withOpacity(card, material.opacity ?: 0.55f)
    val borderColor = border.copy(alpha = 0.7f)
    val rowShape = RoundedCornerShape(5.dp)
    val headerShape = RoundedCornerShape(4.dp)
    val uiStyle = fonts.ui(MaterialTheme.typography.labelSmall)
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
                        borderWidth = 0.dp,
                        borderColor = Color.Transparent
                    )
                }
                .previewAppearanceComponent(
                    component = sidebarHeader,
                    shape = searchShape,
                    fallbackFill = scheme.surface,
                    borderFallbackColor = borderColor
                )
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
                style = uiStyle,
                fontSize = 8.sp,
                color = scheme.onSurfaceVariant.copy(alpha = 0.7f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.height(rowGap))
        SidebarHeader(
            text = L.drawer.chatHistoryDrawer.pinned,
            accent = scheme.primary,
            pin = true,
            component = sidebarHeader,
            shape = headerShape,
            borderColor = borderColor,
            fonts = fonts
        )
        SidebarRow(
            title = L.chat.screen.newChat,
            time = L.common.justNow,
            selected = true,
            dot = scheme.primary,
            scheme = scheme,
            component = sidebarRow,
            shape = rowShape,
            borderColor = borderColor,
            fonts = fonts
        )
        SidebarRow(
            title = L.common.theme,
            time = L.common.justNow,
            selected = false,
            dot = scheme.tertiary,
            scheme = scheme,
            component = sidebarRow,
            shape = rowShape,
            borderColor = borderColor,
            fonts = fonts
        )
        Spacer(Modifier.height(rowGap))
        SidebarHeader(
            text = L.drawer.chatHistoryDrawer.today,
            accent = scheme.secondary,
            pin = false,
            component = sidebarHeader,
            shape = headerShape,
            borderColor = borderColor,
            fonts = fonts
        )
        SidebarRow(
            title = L.common.settings,
            time = "",
            selected = false,
            dot = scheme.secondary,
            scheme = scheme,
            component = sidebarRow,
            shape = rowShape,
            borderColor = borderColor,
            fonts = fonts
        )
        Spacer(Modifier.height(rowGap))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(15.dp)
                .previewAppearanceComponent(
                    component = sidebarFooter,
                    shape = RoundedCornerShape(6.dp),
                    fallbackFill = scheme.surface,
                    borderFallbackColor = borderColor
                )
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = L.common.settings,
                style = uiStyle,
                fontSize = 7.5.sp,
                color = scheme.onSurface.copy(alpha = 0.65f),
                maxLines = 1
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = L.common.more,
                style = uiStyle,
                fontSize = 7.5.sp,
                color = scheme.onSurface.copy(alpha = 0.55f),
                maxLines = 1
            )
        }
    }
}

@Composable
private fun SidebarHeader(
    text: String,
    accent: Color,
    pin: Boolean,
    component: PreviewComponent,
    shape: Shape,
    borderColor: Color,
    fonts: PreviewFonts
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .previewAppearanceComponent(
                component = component,
                shape = shape,
                fallbackFill = MaterialTheme.colorScheme.surface,
                borderFallbackColor = borderColor
            )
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
            style = fonts.ui(MaterialTheme.typography.labelSmall),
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
    scheme: androidx.compose.material3.ColorScheme,
    component: PreviewComponent,
    shape: Shape,
    borderColor: Color,
    fonts: PreviewFonts
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .previewAppearanceComponent(
                component = component,
                shape = shape,
                fallbackFill = scheme.surface,
                borderFallbackColor = borderColor
            )
            .background(if (selected) scheme.secondaryContainer.copy(alpha = 0.45f) else Color.Transparent)
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(dot.copy(alpha = 0.85f)))
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            style = fonts.ui(MaterialTheme.typography.labelSmall),
            fontSize = 8.5.sp,
            color = scheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (time.isNotBlank()) {
            Text(
                text = time,
                style = fonts.ui(MaterialTheme.typography.labelSmall),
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
    background: Color,
    terminal: PreviewComponent,
    bubbleMaterial: ChatBubbleMaterial,
    fonts: PreviewFonts
) {
    val mono = LocalMonoFontFamily.current
    val codeStyle = fonts.code(MaterialTheme.typography.bodySmall)
    val lineHeight = when (bubbleMaterial.density) {
        ChatDensity.COMPACT -> 9.sp
        ChatDensity.NORMAL -> 10.sp
        ChatDensity.COZY -> 11.sp
    }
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
            .padding(4.dp)
            .previewAppearanceComponent(
                component = terminal,
                shape = RoundedCornerShape(6.dp),
                fallbackFill = background,
                borderFallbackColor = scheme.outline.copy(alpha = 0.6f),
                fallbackBorderWidth = 0.dp
            )
            .padding(horizontal = 5.dp, vertical = 3.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(Modifier.size(5.dp).clip(CircleShape).background(scheme.primary))
            Text(
                text = L.common.terminal,
                fontFamily = mono,
                style = codeStyle,
                fontSize = 8.sp,
                color = foreground,
                maxLines = 1
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = L.common.preview,
                fontFamily = mono,
                style = codeStyle,
                fontSize = 7.sp,
                color = foreground.copy(alpha = 0.5f),
                maxLines = 1
            )
        }
        lines.forEach { (line, color) ->
            Text(
                text = line,
                fontFamily = mono,
                style = codeStyle,
                fontSize = 8.sp,
                lineHeight = lineHeight,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Full-scale live chat preview used by the full-screen appearance editor: real top bar, message bubbles, a compact
 * code block and the bottom composer over the live wallpaper, ambient effect and material fills.
 */
@Composable
private fun FullScreenChatSample(
    scheme: androidx.compose.material3.ColorScheme,
    topBar: PreviewComponent,
    composer: PreviewComponent,
    bubbles: PreviewComponent,
    code: PreviewComponent,
    bubbleMaterial: ChatBubbleMaterial,
    hasWallpaper: Boolean,
    card: Color,
    border: Color,
    fonts: PreviewFonts
) {
    val topMaterial = topBar.material
    val composerMaterial = composer.material
    val topShape: Shape = topMaterial.cornerDp?.let { DrawerBackdrop.headerShape(it) } ?: RectangleShape
    val composerShape = composerMaterial.cornerDp?.let { RoundedCornerShape(it) } ?: RoundedCornerShape(24.dp)
    val topBlurFallback = (topMaterial.blurDp ?: 0.dp) > 0.dp
    val topFill = SurfaceMaterial.withOpacity(
        scheme.background,
        topMaterial.opacity ?: when {
            topBlurFallback -> 0.80f
            hasWallpaper -> 0f
            else -> 1f
        }
    )
    val composerBlurFallback = (composerMaterial.blurDp ?: 0.dp) > 0.dp
    val composerFill = SurfaceMaterial.withOpacity(
        card,
        composerMaterial.opacity ?: if (composerBlurFallback) 0.80f else 1f
    )
    val borderColor = scheme.outline.copy(alpha = 0.7f)
    val bubbleShape = SurfaceMaterial.bubbleShape(bubbleMaterial)
    val bubbleBorderFallback = when (bubbleMaterial.style) {
        BubbleStyle.OUTLINED -> scheme.outline.copy(alpha = 0.7f)
        BubbleStyle.GLASS -> scheme.onSurface.copy(alpha = 0.18f)
        else -> scheme.onSurface.copy(alpha = 0.22f)
    }
    val bubbleBorderWidth = SurfaceMaterial.borderWidth(bubbleMaterial)
    val bubbleFallbackWidth = if (bubbleBorderWidth > 0.dp || bubbleMaterial.style == BubbleStyle.OUTLINED) bubbleBorderWidth.takeIf { it > 0.dp } ?: 1.dp else 0.dp
    val gap = when (bubbleMaterial.density) {
        ChatDensity.COMPACT -> 6.dp
        ChatDensity.NORMAL -> 10.dp
        ChatDensity.COZY -> 14.dp
    }
    val density = bubbleMaterial.density
    val bubblePadH = when (density) {
        ChatDensity.COMPACT -> 10.dp
        ChatDensity.NORMAL -> 14.dp
        ChatDensity.COZY -> 16.dp
    }
    val bubblePadV = when (density) {
        ChatDensity.COMPACT -> 6.dp
        ChatDensity.NORMAL -> 9.dp
        ChatDensity.COZY -> 12.dp
    }
    val chatSmall = fonts.chat(MaterialTheme.typography.bodySmall)
    val codeStyle = fonts.code(MaterialTheme.typography.bodySmall)
    val codeShape = RoundedCornerShape(12.dp)
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .drawBehind {
                    drawSurfaceMaterial(
                        shape = topShape,
                        fill = topFill,
                        borderWidth = 0.dp,
                        borderColor = Color.Transparent
                    )
                }
                .appearanceTintBehind(topBar.tint, topShape)
                .appearanceBorder(
                    style = topBar.style,
                    edge = AppearanceEdge.HEADER,
                    shape = topShape,
                    fallbackColor = borderColor,
                    fallbackWidth = 0.dp
                )
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(Modifier.size(24.dp).clip(CircleShape).background(scheme.primary))
            Text(
                text = L.common.chat,
                modifier = Modifier.weight(1f),
                style = fonts.ui(MaterialTheme.typography.titleMedium),
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "•••",
                fontSize = 16.sp,
                color = scheme.onSurfaceVariant.copy(alpha = 0.75f),
                maxLines = 1
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(gap)
        ) {
            Text(
                text = L.drawer.chatHistoryDrawer.today,
                style = fonts.ui(MaterialTheme.typography.labelSmall),
                fontSize = 11.sp,
                color = scheme.onSurfaceVariant.copy(alpha = 0.65f),
                modifier = Modifier.fillMaxWidth(),
                maxLines = 1
            )
            Box(Modifier.fillMaxWidth()) {
                Text(
                    text = "Here's a live preview of how your chat looks with this appearance.",
                    modifier = Modifier
                        .chatBubbleBackground(bubbleMaterial)
                        .appearanceTintBehind(bubbles.tint, bubbleShape)
                        .appearanceBorder(
                            style = bubbles.style,
                            edge = AppearanceEdge.COMPONENT,
                            shape = bubbleShape,
                            fallbackColor = bubbleBorderFallback,
                            fallbackWidth = bubbleFallbackWidth
                        )
                        .padding(horizontal = bubblePadH, vertical = bubblePadV),
                    style = chatSmall,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = scheme.onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Text(
                    text = "Can I see the code block and composer too?",
                    modifier = Modifier
                        .fillMaxWidth(0.72f)
                        .chatBubbleBackground(bubbleMaterial)
                        .appearanceTintBehind(bubbles.tint, bubbleShape)
                        .appearanceBorder(
                            style = bubbles.style,
                            edge = AppearanceEdge.COMPONENT,
                            shape = bubbleShape,
                            fallbackColor = bubbleBorderFallback,
                            fallbackWidth = bubbleFallbackWidth
                        )
                        .padding(horizontal = bubblePadH, vertical = bubblePadV),
                    style = chatSmall,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = scheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(codeShape)
                    .background(scheme.surfaceVariant.copy(alpha = 0.78f), codeShape)
                    .previewAppearanceComponent(
                        component = code,
                        shape = codeShape,
                        fallbackFill = scheme.surfaceVariant,
                        borderFallbackColor = border.copy(alpha = 0.6f)
                    )
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "fun main() {",
                    style = codeStyle,
                    fontFamily = LocalMonoFontFamily.current,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                    color = scheme.onSurface
                )
                Text(
                    text = "    println(\"Hello, theme!\")",
                    style = codeStyle,
                    fontFamily = LocalMonoFontFamily.current,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                    color = scheme.primary
                )
                Text(
                    text = "}",
                    style = codeStyle,
                    fontFamily = LocalMonoFontFamily.current,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                    color = scheme.onSurface
                )
            }
            Box(Modifier.fillMaxWidth()) {
                Text(
                    text = "Looks great — the blur and corner radius update live.",
                    modifier = Modifier
                        .fillMaxWidth(0.82f)
                        .chatBubbleBackground(bubbleMaterial)
                        .appearanceTintBehind(bubbles.tint, bubbleShape)
                        .appearanceBorder(
                            style = bubbles.style,
                            edge = AppearanceEdge.COMPONENT,
                            shape = bubbleShape,
                            fallbackColor = bubbleBorderFallback,
                            fallbackWidth = bubbleFallbackWidth
                        )
                        .padding(horizontal = bubblePadH, vertical = bubblePadV),
                    style = chatSmall,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = scheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .height(52.dp)
                .drawBehind {
                    drawSurfaceMaterial(
                        shape = composerShape,
                        fill = composerFill,
                        borderWidth = 0.dp,
                        borderColor = Color.Transparent
                    )
                }
                .appearanceTintBehind(composer.tint, composerShape)
                .appearanceBorder(
                    style = composer.style,
                    edge = AppearanceEdge.COMPONENT,
                    shape = composerShape,
                    fallbackColor = border.copy(alpha = 0.75f),
                    fallbackWidth = 1.dp
                )
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = L.chat.screen.askAQuestionBrainstormIdeasOr,
                modifier = Modifier.weight(1f),
                style = fonts.ui(MaterialTheme.typography.bodyMedium),
                fontSize = 14.sp,
                color = scheme.onSurfaceVariant.copy(alpha = 0.7f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Box(Modifier.size(30.dp).clip(CircleShape).background(scheme.primary.copy(alpha = 0.9f)))
        }
    }
}

/**
 * Full-scale left drawer preview over the live chat backdrop: search bar, pinned/recent rows and footer with the
 * sidebar's own wallpaper, material, corner radius, opacity, tint and border.
 */
@Composable
private fun FullScreenSidebarSample(
    modifier: Modifier,
    scheme: androidx.compose.material3.ColorScheme,
    card: Color,
    border: Color,
    material: SurfaceMaterialSpec,
    bubbleMaterial: ChatBubbleMaterial,
    sidebarHeader: PreviewComponent,
    sidebarRow: PreviewComponent,
    sidebarFooter: PreviewComponent,
    fonts: PreviewFonts
) {
    val searchShape = RoundedCornerShape(14.dp)
    val searchFill = SurfaceMaterial.withOpacity(card, material.opacity ?: 0.55f)
    val borderColor = border.copy(alpha = 0.7f)
    val rowShape = RoundedCornerShape(10.dp)
    val headerShape = RoundedCornerShape(8.dp)
    val uiBody = fonts.ui(MaterialTheme.typography.bodyMedium)
    val uiLabel = fonts.ui(MaterialTheme.typography.labelSmall)
    val rowGap = when (bubbleMaterial.density) {
        ChatDensity.COMPACT -> 2.dp
        ChatDensity.NORMAL -> 4.dp
        ChatDensity.COZY -> 7.dp
    }
    val chatRows = listOf(
        Triple(L.chat.screen.newChat, L.common.justNow, true),
        Triple("Theme notes", "2m", false),
        Triple("Terminal setup", "14m", false),
        Triple("Weekly plan", "1h", false),
        Triple("Code review", "Yesterday", false)
    )
    Column(
        modifier = modifier
            .fillMaxHeight()
            .padding(horizontal = 14.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(rowGap)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(Modifier.size(22.dp).clip(CircleShape).background(scheme.primary))
            Text(
                text = "Chats",
                style = fonts.ui(MaterialTheme.typography.titleMedium),
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurface,
                maxLines = 1
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "×",
                fontSize = 20.sp,
                color = scheme.onSurfaceVariant.copy(alpha = 0.7f),
                maxLines = 1
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .drawBehind {
                    drawSurfaceMaterial(
                        shape = searchShape,
                        fill = searchFill,
                        borderWidth = 0.dp,
                        borderColor = Color.Transparent
                    )
                }
                .previewAppearanceComponent(
                    component = sidebarHeader,
                    shape = searchShape,
                    fallbackFill = scheme.surface,
                    borderFallbackColor = borderColor
                )
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.Search,
                contentDescription = null,
                tint = scheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = L.drawer.chatHistoryDrawer.searchChats,
                style = uiBody,
                fontSize = 14.sp,
                color = scheme.onSurfaceVariant.copy(alpha = 0.7f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(rowGap)
        ) {
            Spacer(Modifier.height(4.dp))
            SidebarHeader(
                text = L.drawer.chatHistoryDrawer.pinned,
                accent = scheme.primary,
                pin = true,
                component = sidebarHeader,
                shape = headerShape,
                borderColor = borderColor,
                fonts = fonts
            )
            chatRows.forEach { (title, time, selected) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(rowShape)
                        .previewAppearanceComponent(
                            component = sidebarRow,
                            shape = rowShape,
                            fallbackFill = scheme.surface,
                            borderFallbackColor = borderColor
                        )
                        .background(if (selected) scheme.secondaryContainer.copy(alpha = 0.45f) else Color.Transparent)
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(if (selected) scheme.primary else scheme.tertiary.copy(alpha = 0.85f)))
                    Text(
                        text = title,
                        modifier = Modifier.weight(1f),
                        style = uiBody,
                        fontSize = 14.sp,
                        color = scheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = time,
                        style = uiLabel,
                        fontSize = 11.sp,
                        color = scheme.onSurfaceVariant.copy(alpha = 0.6f),
                        maxLines = 1
                    )
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .previewAppearanceComponent(
                    component = sidebarFooter,
                    shape = RoundedCornerShape(12.dp),
                    fallbackFill = scheme.surface,
                    borderFallbackColor = borderColor
                )
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(Modifier.size(20.dp).clip(CircleShape).background(scheme.secondary.copy(alpha = 0.85f)))
            Text(
                text = L.common.settings,
                style = uiBody,
                fontSize = 13.sp,
                color = scheme.onSurface.copy(alpha = 0.75f),
                maxLines = 1
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = L.common.more,
                style = uiLabel,
                fontSize = 11.sp,
                color = scheme.onSurface.copy(alpha = 0.55f),
                maxLines = 1
            )
        }
    }
}

/**
 * Full-scale terminal preview: terminal material panel, realistic prompt/output lines, floating session pill and the
 * extra-keys bar over the live terminal wallpaper/material.
 */
@Composable
private fun FullScreenTerminalSample(
    scheme: androidx.compose.material3.ColorScheme,
    foreground: Color,
    background: Color,
    terminal: PreviewComponent,
    bubbleMaterial: ChatBubbleMaterial,
    fonts: PreviewFonts
) {
    val mono = LocalMonoFontFamily.current
    val codeStyle = fonts.code(MaterialTheme.typography.bodySmall)
    val lineHeight = when (bubbleMaterial.density) {
        ChatDensity.COMPACT -> 17.sp
        ChatDensity.NORMAL -> 20.sp
        ChatDensity.COZY -> 23.sp
    }
    val termShape = terminal.material.cornerDp?.let { RoundedCornerShape(it) } ?: RoundedCornerShape(12.dp)
    val lines = listOf(
        "$ theme --preview" to scheme.primary,
        "  palette     ready" to foreground.copy(alpha = 0.85f),
        "  blur        live" to foreground.copy(alpha = 0.85f),
        "  ambient     on" to foreground.copy(alpha = 0.85f),
        "$ echo hello" to scheme.primary,
        "hello" to foreground.copy(alpha = 0.82f),
        "$ ls" to scheme.primary,
        "chat  sidebar  terminal  settings" to foreground.copy(alpha = 0.78f),
        "$ _" to foreground.copy(alpha = 0.55f)
    )
    val keys = listOf("ESC", "CTRL", "ALT", "TAB", "/", "-", "↑", "↓", "←", "→")
    Box(Modifier.fillMaxSize().padding(12.dp)) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = 68.dp)
                .clip(termShape)
                .background(background.copy(alpha = 0.78f), termShape)
                .previewAppearanceComponent(
                    component = terminal,
                    shape = termShape,
                    fallbackFill = background,
                    borderFallbackColor = scheme.outline.copy(alpha = 0.6f),
                    fallbackBorderWidth = 0.dp
                )
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().height(30.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(scheme.primary))
                Text(
                    text = L.common.terminal,
                    fontFamily = mono,
                    style = codeStyle,
                    fontSize = 13.sp,
                    color = foreground,
                    maxLines = 1
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = L.common.preview,
                    fontFamily = mono,
                    style = codeStyle,
                    fontSize = 11.sp,
                    color = foreground.copy(alpha = 0.5f),
                    maxLines = 1
                )
            }
            Spacer(Modifier.height(4.dp))
            lines.forEach { (line, color) ->
                Text(
                    text = line,
                    fontFamily = mono,
                    style = codeStyle,
                    fontSize = 13.sp,
                    lineHeight = lineHeight,
                    color = color,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 6.dp, end = 6.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(scheme.surface.copy(alpha = 0.86f))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(scheme.primary))
            Text(
                text = "session 1 · bash",
                fontFamily = mono,
                style = codeStyle,
                fontSize = 11.sp,
                color = scheme.onSurface,
                maxLines = 1
            )
        }
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            keys.forEach { key ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(scheme.surfaceVariant.copy(alpha = 0.82f))
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = key,
                        fontFamily = mono,
                        style = codeStyle,
                        fontSize = 11.sp,
                        color = scheme.onSurface.copy(alpha = 0.85f),
                        maxLines = 1
                    )
                }
            }
        }
    }
}
