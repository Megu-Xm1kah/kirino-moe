package ai.antigem.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.background
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.async
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * TEST: themes that change more than colors. A few built-in themes (by id) have a wallpaper drawn in code (original
 * art: no pictures shipped) behind the whole chat screen and the sidebar ([themeWallpaper]), one of them a font too.
 * The user's own picture ([ChatWallpaper]) takes the theme's place when chosen. Every other theme has neither.
 *
 * Readability first: the art sits at the edges and stays faint where replies are; a picture always gets a layer of the
 * theme's background strong enough for its text ([ChatWallpaper.minFade]).
 */
object ThemeExtras {
    /** The font of the theme [themeId] for the whole app (code keeps its own monospace font); null: the normal one. */
    @Suppress("UNUSED_PARAMETER")
    private fun fontOf(themeId: String): FontFamily? = null

    /** The app's typography in the theme's font (every style: Material's own parts and plain text alike). */
    fun typographyFor(themeId: String): androidx.compose.material3.Typography {
        val base = ai.antigem.theme.Typography
        val f = fontOf(themeId) ?: return base
        return base.copy(
            displayLarge = base.displayLarge.copy(fontFamily = f),
            displayMedium = base.displayMedium.copy(fontFamily = f),
            displaySmall = base.displaySmall.copy(fontFamily = f),
            headlineLarge = base.headlineLarge.copy(fontFamily = f),
            headlineMedium = base.headlineMedium.copy(fontFamily = f),
            headlineSmall = base.headlineSmall.copy(fontFamily = f),
            titleLarge = base.titleLarge.copy(fontFamily = f),
            titleMedium = base.titleMedium.copy(fontFamily = f),
            titleSmall = base.titleSmall.copy(fontFamily = f),
            bodyLarge = base.bodyLarge.copy(fontFamily = f),
            bodyMedium = base.bodyMedium.copy(fontFamily = f),
            bodySmall = base.bodySmall.copy(fontFamily = f),
            labelLarge = base.labelLarge.copy(fontFamily = f),
            labelMedium = base.labelMedium.copy(fontFamily = f),
            labelSmall = base.labelSmall.copy(fontFamily = f)
        )
    }
}

/** The drawn wallpaper of the theme [id], or null when it has none. */
internal fun artOf(id: String): (DrawScope.() -> Unit)? = when (id) {
    // dark worlds
    "starry_night" -> DrawScope::starryNight
    "nebula" -> DrawScope::nebula
    "moonlit_lake" -> DrawScope::moonlitLake
    "ocean_dusk" -> DrawScope::oceanDusk
    "firefly_forest" -> DrawScope::fireflyForest
    "dune_night" -> DrawScope::duneNight
    "neon_skyline" -> DrawScope::neonSkyline
    "deep_sea" -> DrawScope::deepSea
    "ember_peaks" -> DrawScope::emberPeaks
    "winter_night" -> DrawScope::winterNight
    "twilight_peaks" -> DrawScope::twilightPeaks
    // light ones
    "mountain_mist" -> DrawScope::mountainMist
    "sunny_sky" -> DrawScope::sunnySky
    "green_meadow" -> DrawScope::greenMeadow
    "seaside" -> DrawScope::seaside
    "desert_dawn" -> DrawScope::desertDawn
    "lavender_fields" -> DrawScope::lavenderFields
    "autumn_leaves" -> DrawScope::autumnLeaves
    else -> null
}

/** Whether the built-in theme [id] has a drawn wallpaper. */
fun themeHasArt(id: String): Boolean = artOf(id) != null

/** The drawn wallpaper of [t]: the one it names ("art:<id>", a custom theme) or its own (a built-in theme). */
internal fun artFor(t: AppTheme): (DrawScope.() -> Unit)? =
    t.wallpaper?.takeIf { it.startsWith(AppTheme.WALLPAPER_ART) }?.let { artOf(it.removePrefix(AppTheme.WALLPAPER_ART)) }
        ?: if (t.builtIn) artOf(t.id) else null

/** Whether [t] has a wallpaper of its own: a drawn one or (a custom theme) its own picture. The Themes page marks it. */
fun themeHasWallpaper(t: AppTheme): Boolean = artFor(t) != null || t.wallpaper == AppTheme.WALLPAPER_IMAGE

/**
 * Whether something is drawn behind [surface] now (its own appearance's wallpaper, else the theme's wallpaper or
 * the user's picture): its parts then let it show through.
 */
@Composable
fun hasSurfaceWallpaper(surface: SurfaceKind): Boolean {
    if (ChatWallpaper.mode == ChatWallpaper.Mode.NONE) return false
    val theme = ThemeManager.current
    val framing = SurfaceWallpaper.framingOf(SurfaceWallpaper.styleOf(theme, surface))
    val override = framing.wallpaper?.trim()?.takeIf { it.isNotEmpty() }
    if (override == null) {
        return when (ChatWallpaper.mode) {
            ChatWallpaper.Mode.NONE -> false
            ChatWallpaper.Mode.PICTURE -> ChatWallpaper.pictureReady || themeHasWallpaper(theme)
            ChatWallpaper.Mode.THEME -> themeHasWallpaper(theme)
        }
    }
    return when {
        override.equals("none", ignoreCase = true) -> false
        override == AppTheme.WALLPAPER_IMAGE ->
            ChatWallpaper.themeImageOf(theme, AppTheme.WALLPAPER_IMAGE) != null || theme.wallpaper == AppTheme.WALLPAPER_IMAGE
        override.startsWith(AppTheme.WALLPAPER_ART) -> artOf(override.removePrefix(AppTheme.WALLPAPER_ART)) != null
        else -> themeHasWallpaper(theme)
    }
}

/** Whether something is drawn behind the chat now (the theme's wallpaper or the user's picture): its parts then let it show through. */
@Composable
fun hasThemeWallpaper(): Boolean = hasSurfaceWallpaper(SurfaceKind.CHAT)

/**
 * The background of a part of the chat screen (the screen itself, its top bar, the input area): see-through when a
 * wallpaper is drawn behind the whole screen ([themeWallpaper]), else the theme's background.
 */
@Composable
fun chatPartBackground(): Color = if (hasThemeWallpaper()) Color.Transparent else MaterialTheme.colorScheme.background

/**
 * The wallpaper behind the whole chat screen: the user's picture under its fade, or the theme's drawn art on its
 * background; nothing when there is neither. Use it on the element that fills the app's window (it publishes the
 * window's size for the shared picture).
 *
 * The chat shows the one picture the whole app shares ([PageWallpaperCache]: the sidebar, terminal and other pages use
 * it too) once it is ready; until then (the first moment after start or a theme change, while it is drawn off the main
 * thread) it draws its own, the same picture, so the wallpaper is there from the first frame. Its own is let go as soon
 * as the shared one shows: the switch can't be seen (same picture, same size).
 */
@Composable
fun Modifier.themeWallpaper(): Modifier {
    // the app window's size: every user of the shared picture asks for this size, so they all share one
    val window = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
    androidx.compose.runtime.SideEffect {
        val old = PageWallpaperCache.areaSize.value
        // only a new width (the phone turned, split screen, unfolded) or a taller window changes it: a window the
        // keyboard made shorter (Android 7–10 may resize it) keeps the full-size picture, its bottom under the keyboard,
        // instead of drawing it again on every keyboard open and close
        if (window.width > 0 && window.height > 0 && (window.width != old.width || window.height > old.height)) {
            PageWallpaperCache.areaSize.value = window
        }
    }
    val hasWallpaper = hasThemeWallpaper()
    val key = if (hasWallpaper) sharedWallpaperKey(SurfaceKind.CHAT) else null
    val ambient = surfaceAmbient(SurfaceKind.CHAT)
    if (key != null && PageWallpaperCache.imageFor(key) != null) {
        return drawSharedWallpaper(MaterialTheme.colorScheme.background, 1f, key).then(ambient)
    }
    return when {
        hasWallpaper -> themeWallpaperPreview().then(ambient)
        AmbientEffects.hasAmbient(SurfaceKind.CHAT) ->
            this.background(MaterialTheme.colorScheme.background).then(ambient)
        else -> themeWallpaperPreview()
    }
}

/**
 * The wallpaper drawn for this element alone, at its own size (the whole scene fitted to it): small previews (Settings →
 * Chat wallpaper), and the chat until the shared picture is ready. Recorded once per size into a layer and replayed, so
 * redrawing what is in front of it never draws it again.
 */
@Composable
fun Modifier.themeWallpaperPreview(): Modifier =
    wallpaper(MaterialTheme.colorScheme.background, MaterialTheme.colorScheme.onBackground, artFade = 0f, pictureBoost = 0f, contrast = 7f, screenSized = false)
        ?.let { this.then(it) } ?: this

/**
 * The terminal's background: the same wallpaper as the chat but more faded (small, dense text in programs' own colors
 * needs a calmer background: the art at about half strength, a picture faded more and to a higher contrast), on the
 * terminal's own background color. Plain [base] when Settings → Terminal turns it off or there is no wallpaper
 * (with the terminal's own ambient effect, if its appearance asks for one, drawn over it).
 * Drawn at the screen's size from the top: the keyboard opening (the terminal gets shorter) covers its bottom instead of
 * squeezing it, the same as in the chat. Use it after a clip to the element's bounds.
 */
@Composable
fun Modifier.terminalWallpaper(base: Color): Modifier {
    val ambient = surfaceAmbient(SurfaceKind.TERMINAL, base)
    if (!ChatWallpaper.inTerminal) return this.background(base).then(ambient)
    val theme = ThemeManager.current
    val framing = SurfaceWallpaper.framingOf(SurfaceWallpaper.styleOf(theme, SurfaceKind.TERMINAL))
    if (!framing.customized) {
        // the pages' shared picture, faded 45 % toward the terminal's color (no picture of its own: ~10 MB less)
        val wallpaper = if (hasThemeWallpaper()) sharedWallpaper(base, 0.55f, SurfaceKind.CHAT) else this.background(base)
        return wallpaper.then(ambient)
    }
    if (!hasSurfaceWallpaper(SurfaceKind.TERMINAL)) return this.background(base).then(ambient)
    // no fade set keeps the terminal's old 55 % layer; an explicit fade is drawn into the surface picture
    return sharedWallpaper(base, if (framing.fade == null) 0.55f else 1f, SurfaceKind.TERMINAL).then(ambient)
}

/**
 * A surface's own appearance resolved for drawing: its framing, the picture (or drawn art) to show and whether the
 * picture is the user's (which decides the fade default). Null appearance values fall back to the theme's existing
 * wallpaper choice, and "image", "art:<id>" or "none" in [SurfaceStyle.wallpaper] overrides it per surface.
 */
private class SurfaceSource(
    val framing: SurfaceFraming,
    val picture: WallpaperImage?,
    val image: ImageBitmap?,
    val art: (DrawScope.() -> Unit)?,
    val fromUser: Boolean
)

private fun resolveSurface(theme: AppTheme, surface: SurfaceKind, user: WallpaperImage?): SurfaceSource {
    val framing = SurfaceWallpaper.framingOf(SurfaceWallpaper.styleOf(theme, surface))
    val override = framing.wallpaper?.trim()?.takeIf { it.isNotEmpty() }
    val isNone = override != null && override.equals("none", ignoreCase = true)
    val isImage = override == AppTheme.WALLPAPER_IMAGE
    val artId = override?.takeIf { it.startsWith(AppTheme.WALLPAPER_ART) }?.removePrefix(AppTheme.WALLPAPER_ART)
    val own = if (isNone || artId != null) null else {
        ChatWallpaper.themeImageOf(theme, if (isImage) AppTheme.WALLPAPER_IMAGE else theme.wallpaper)
    }
    val defaultPicture = if (ChatWallpaper.mode == ChatWallpaper.Mode.PICTURE && user != null) user else own
    val picture: WallpaperImage? = when {
        isNone || artId != null -> null
        // "image" means the theme's own picture, not the user's picture
        isImage -> own
        else -> defaultPicture
    }
    val art: (DrawScope.() -> Unit)? = when {
        isNone || isImage -> null
        artId != null -> artOf(artId)
        else -> if (picture == null) artFor(theme) else null
    }
    val image = picture?.let { if (ChatWallpaper.soften || it.sharp == null) it.soft else it.sharp }
    return SurfaceSource(framing, picture, image, art, picture != null && picture === user)
}

/**
 * The wallpaper on [base] (null: nothing to draw): the user's picture (Mode.PICTURE), else the theme's own picture (a
 * custom theme's) or drawn art; a picture is faded for [text] at [contrast], the art covered by [artFade] of [base].
 * [screenSized]: drawn at the screen's size from the element's top left (it never resizes with the element: the
 * keyboard covers it like a window instead of squeezing it), else at the element's own size.
 *
 * Kept as one finished picture on the GPU (an offscreen layer): each frame in front of it (a scrolling, streaming chat,
 * a busy terminal) costs a single image copy, however many stars or waves the art has. Drawn again only when its size,
 * the theme or the picture changes.
 */
@Composable
private fun wallpaper(base: Color, text: Color, artFade: Float, pictureBoost: Float, contrast: Float, screenSized: Boolean): Modifier? {
    val theme = ThemeManager.current
    val mode = ChatWallpaper.mode
    if (mode == ChatWallpaper.Mode.NONE) return null
    val source = resolveSurface(theme, SurfaceKind.CHAT, ChatWallpaper.userImage)
    val picture = source.picture
    val image = source.image
    val framing = source.framing
    val chosenFade = if (picture != null && source.fromUser) ChatWallpaper.fade else (theme.wallpaperFade ?: 0.5f)
    val fade = if (picture != null) {
        SurfaceWallpaper.effectiveFade(framing.fade, chosenFade + pictureBoost, ChatWallpaper.minFade(picture, base, text, contrast))
    } else (framing.fade ?: artFade)
    val art = source.art
    if (image == null && art == null) return null
    // the screen's size: the same with the keyboard open or closed
    val config = androidx.compose.ui.platform.LocalConfiguration.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    val screen = if (!screenSized) null else with(density) {
        IntSize(config.screenWidthDp.dp.roundToPx(), config.screenHeightDp.dp.roundToPx())
    }
    return remember(theme.id, theme.wallpaper, mode, image, fade, base, screen, framing) {
        Modifier.drawWithCache {
            val layer = obtainGraphicsLayer()
            // rendered once into its own buffer and reused while nothing here changes
            layer.compositingStrategy = androidx.compose.ui.graphics.layer.CompositingStrategy.Offscreen
            // screen sized: at least as big as the element (never a gap), else the element's own size
            val recordSize = screen?.let { IntSize(maxOf(it.width, size.width.toInt()), maxOf(it.height, size.height.toInt())) }
                ?: IntSize(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1))
            layer.record(size = recordSize) {
                drawRect(base)
                if (image != null) {
                    drawSurfacePicture(image, base, fade, framing)
                } else if (art != null) {
                    drawSurfaceArt(art, base, fade, framing)
                }
            }
            onDrawBehind { drawLayer(layer) }
        }
    }
}

/**
 * A small preview of [t]'s drawn wallpaper on its own background (the wallpaper themes intro): the art at the screen's
 * size, scaled down to cover this element (clip it to its shape). Nothing for a theme without art.
 */
@Composable
fun Modifier.themeArtPreview(t: AppTheme): Modifier {
    val art = artFor(t) ?: return this
    val base = remember(t) { ThemeManager.schemeOf(t).background }
    val config = androidx.compose.ui.platform.LocalConfiguration.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    val screen = with(density) { IntSize(config.screenWidthDp.dp.roundToPx().coerceAtLeast(1), config.screenHeightDp.dp.roundToPx().coerceAtLeast(1)) }
    return this.then(remember(t.id, screen, base) {
        Modifier.drawWithCache {
            val layer = obtainGraphicsLayer()
            layer.compositingStrategy = androidx.compose.ui.graphics.layer.CompositingStrategy.Offscreen
            layer.record(size = screen) {
                drawRect(base)
                art()
            }
            val s = max(size.width / screen.width, size.height / screen.height)
            val dx = (size.width - screen.width * s) / 2f
            onDrawBehind {
                translate(left = dx, top = 0f) {
                    scale(s, s, pivot = Offset.Zero) { drawLayer(layer) }
                }
            }
        }
    })
}

/** Theme cards' finished wallpapers ("theme|source|colors|size" → picture): drawn once, then only copied. Up to 12 MB. */
private val cardWallpapers = object : android.util.LruCache<String, ImageBitmap>(12 * 1024 * 1024) {
    override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
}

/** The last known file time of each custom theme's picture: a card shown again finds its picture at once. */
private val cardPictureStamps = java.util.concurrent.ConcurrentHashMap<String, Long>()

/** Lets the theme cards' pictures go (the app is low on memory); they are drawn again when shown. */
fun trimThemeCardWallpapers() = cardWallpapers.evictAll()

/**
 * [t]'s wallpaper on its card in the theme pickers (Settings → Themes, the sidebar's theme panel): its drawn art laid
 * out across a phone screen's width at the card's proportions (the whole scene, scaled down), or a small copy of a
 * custom theme's own picture under its fade. Shown even while Chat wallpaper is None: the card shows what the theme
 * has. Nothing for a theme without a wallpaper.
 *
 * Never on the main thread and never twice: each card's finished picture is drawn once on a background thread and
 * kept (up to 12 MB, all cards together), so showing, scrolling and opening the pickers again only copy it. Until it is
 * ready (the first time only) the card shows the theme's plain background.
 */
@Composable
fun Modifier.themeCardWallpaper(t: AppTheme): Modifier {
    val art = artFor(t)
    if (art == null && t.wallpaper != AppTheme.WALLPAPER_IMAGE) return this
    val base = remember(t) { runCatching { ThemeManager.schemeOf(t).background }.getOrDefault(Color.Black) }
    val fade = t.wallpaperFade ?: 0.5f
    val density = androidx.compose.ui.platform.LocalDensity.current
    val screenWidth = with(density) { androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp.toPx() }.coerceAtLeast(1f)
    // a custom picture's file time is part of the key: a new picture is drawn again (art never changes: 0)
    // Every step below is guarded: a card that can't get its wallpaper (any error, out of memory) stays a plain card,
    // it never takes the app down. Only coroutine cancellation (the card left the screen) is passed on, as it must be.
    val stamp = androidx.compose.runtime.produceState(if (art != null) 0L else cardPictureStamps[t.id] ?: -1L, t.id, t.wallpaper) {
        if (art == null) {
            try {
                value = ChatWallpaper.themeImageStamp(t.id).also { cardPictureStamps[t.id] = it }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Throwable) {
            }
        }
    }.value
    var cardSize by remember { androidx.compose.runtime.mutableStateOf(IntSize.Zero) }
    // bumped when this card's picture is ready: the card draws again (reads it in its draw)
    val ready = remember { androidx.compose.runtime.mutableIntStateOf(0) }
    fun keyOf(size: IntSize) = "${t.id}|${t.wallpaper}|$stamp|${base.value}|$fade|${size.width}x${size.height}|${screenWidth.toInt()}|${density.density}"
    androidx.compose.runtime.LaunchedEffect(keyOf(cardSize)) {
        try {
            if (cardSize.width <= 0 || cardSize.height <= 0 || stamp < 0) return@LaunchedEffect
            val key = keyOf(cardSize)
            if (cardWallpapers.get(key) != null) return@LaunchedEffect
            val picture = if (art == null) ChatWallpaper.themeThumbnail(t) ?: return@LaunchedEffect else null
            val size = cardSize
            val image = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                renderCardWallpaper(size, density, base, art, picture, fade, screenWidth)
            }
            cardWallpapers.put(key, image)
            ready.intValue++
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Throwable) {
            // OutOfMemoryError included: a plain card beats a crash
        }
    }
    return this
        .onSizeChanged { cardSize = it }
        .drawBehind {
            ready.intValue
            try {
                cardWallpapers.get(keyOf(IntSize(size.width.toInt(), size.height.toInt())))?.let { drawImage(it) }
            } catch (_: Throwable) {
                // nothing drawn: the theme's plain background shows
            }
        }
}

/**
 * The full-window wallpaper pictures the app shares (the chat, the sidebar, the terminal, Settings, Notes,
 * Private Space, the Network inspector, Files): drawn once on a background thread for the current theme / picture /
 * window size, then everything only copies it. Default surfaces share one picture; a surface with its own look
 * keeps its own entry instead of evicting the others. Kept bounded (a few window-sized pictures at most).
 */
private object PageWallpaperCache {
    private const val MAX_ENTRIES = 3
    private const val MAX_BYTES = 48L * 1024L * 1024L
    /** At most one full-window picture is drawn at a time: bounded peak memory. */
    private const val MAX_CONCURRENT_RENDERS = 1
    private class Entry(val image: ImageBitmap, val bytes: Long)

    /** key → picture, least recently used first. */
    private val images = LinkedHashMap<String, Entry>(0, 0.75f, true)
    private var totalBytes = 0L
    /** key → its drawing in progress (one drawing per key, shared by every surface asking for it). */
    private val pending = HashMap<String, kotlinx.coroutines.Deferred<ImageBitmap?>>()
    /** Keys whose picture cannot fit in the cache: not drawn again until [trim] (a small bounded set). */
    private val rejected = LinkedHashSet<String>()
    /** Bumped by [trim]: queued or drawing work from before a trim never runs or lands in the cache afterwards. */
    private var generation = 0
    private val renderSlots = kotlinx.coroutines.sync.Semaphore(MAX_CONCURRENT_RENDERS)
    /** Bumped whenever a picture is added or trimmed, as Compose state: what shows one draws again. */
    val version = androidx.compose.runtime.mutableIntStateOf(0)
    /** The app window's size, set by the chat ([themeWallpaper]): the size every user asks for. Zero until known. */
    val areaSize = androidx.compose.runtime.mutableStateOf(IntSize.Zero)
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)

    /** The finished picture for [key], if it is still kept. */
    @Synchronized
    fun imageFor(key: String): ImageBitmap? = images[key]?.image

    /**
     * The picture for [key], drawn by [render] once however many pages ask at the same time; null when it failed or
     * cannot fit. [size] is checked before drawing so an oversized picture is never allocated or retried in a loop.
     */
    @Synchronized
    fun request(key: String, size: IntSize, render: () -> ImageBitmap): kotlinx.coroutines.Deferred<ImageBitmap?> {
        images[key]?.let { return kotlinx.coroutines.CompletableDeferred(it.image) }
        pending[key]?.let { return it }
        if (key in rejected) return kotlinx.coroutines.CompletableDeferred(null)
        val estimated = size.width.toLong() * size.height.toLong() * 4L
        if (estimated > MAX_BYTES) {
            rejectLocked(key)
            return kotlinx.coroutines.CompletableDeferred(null)
        }
        val gen = generation
        val job = scope.async {
            var acquired = false
            try {
                renderSlots.acquire()
                acquired = true
                // a trim while this drawing waited in the queue: drop it without touching the renderer
                if (synchronized(this@PageWallpaperCache) { generation != gen }) return@async null
                val picture = render()
                // kept only while this request was not trimmed while it was drawing
                val kept = synchronized(this@PageWallpaperCache) {
                    if (generation != gen) false else {
                        val stored = putLocked(key, picture)
                        if (!stored) rejectLocked(key)
                        stored
                    }
                }
                if (kept) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                        synchronized(this@PageWallpaperCache) {
                            if (generation == gen) version.intValue++
                        }
                    }
                }
                picture.takeIf { kept }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Throwable) {
                // OutOfMemoryError included: the pages keep their plain background; the next page shown tries again
                null
            } finally {
                if (acquired) renderSlots.release()
            }
        }
        pending[key] = job
        job.invokeOnCompletion {
            synchronized(this@PageWallpaperCache) {
                if (pending[key] === job) pending.remove(key)
            }
        }
        return job
    }

    private fun rejectLocked(key: String) {
        rejected += key
        while (rejected.size > 16) rejected.remove(rejected.first())
    }

    /** Adds [picture] if it fits; false (nothing kept) when it alone exceeds the retained cap. */
    private fun putLocked(key: String, picture: ImageBitmap): Boolean {
        val bytes = picture.width.toLong() * picture.height.toLong() * 4L
        if (bytes > MAX_BYTES) return false
        images.remove(key)?.let { totalBytes -= it.bytes }
        images[key] = Entry(picture, bytes)
        totalBytes += bytes
        val iterator = images.entries.iterator()
        while (iterator.hasNext() && (images.size > MAX_ENTRIES || totalBytes > MAX_BYTES)) {
            val oldest = iterator.next()
            totalBytes -= oldest.value.bytes
            iterator.remove()
        }
        return true
    }

    fun trim() {
        val jobs: List<kotlinx.coroutines.Deferred<ImageBitmap?>>
        synchronized(this) {
            generation++
            jobs = pending.values.toList()
            pending.clear()
            images.clear()
            rejected.clear()
            totalBytes = 0L
        }
        // drop queued/drawing work from before the trim; any completion that still happens is ignored by generation
        jobs.forEach { it.cancel() }
        // the pages go back to their plain background until the picture is drawn again (off the main thread)
        version.intValue++
    }
}

/** Lets the pages' shared wallpaper picture go (the app is low on memory); it is drawn again when a page shows. */
fun trimPageWallpaper() = PageWallpaperCache.trim()

/** The finished shared wallpaper picture for [key], or null while it is drawing, failed or trimmed. */
internal fun sharedWallpaperImage(key: String): ImageBitmap? = PageWallpaperCache.imageFor(key)

/** Changes whenever a shared picture is ready or the cache is trimmed; read it in draw to redraw. */
internal fun sharedWallpaperVersion(): Int = PageWallpaperCache.version.intValue

/** The window size the chat wallpaper was drawn for, or [fallback] before the chat has published it. */
internal fun sharedWallpaperArea(fallback: IntSize): IntSize {
    val area = PageWallpaperCache.areaSize.value
    return if (area.width > 0 && area.height > 0) area else fallback
}

/**
 * The chat's wallpaper behind a whole page other than the chat (Notes, Private Space, the Network inspector, Files) and
 * behind the sidebar, following Settings → Chat wallpaper (None: nothing). The page's own background and top bar then
 * use [chatPartBackground] (see-through). [dense]: a page of small dense text (the Network inspector): the wallpaper is
 * faded 45 % more toward the background, like the terminal's. One picture for all of them ([sharedWallpaper]).
 */
@Composable
fun Modifier.pageWallpaper(dense: Boolean = false): Modifier =
    if (!hasThemeWallpaper()) this else sharedWallpaper(MaterialTheme.colorScheme.background, if (dense) 0.55f else 1f, SurfaceKind.CHAT)

/**
 * The sidebar's wallpaper: follows [SurfaceKind.SIDEBAR]'s appearance (and falls back to the chat's shared wallpaper
 * when unset). Reusable by the drawer once its call site is wired.
 */
@Composable
fun Modifier.sidebarWallpaper(): Modifier =
    if (!hasSurfaceWallpaper(SurfaceKind.SIDEBAR)) this
    else sharedWallpaper(MaterialTheme.colorScheme.background, 1f, SurfaceKind.SIDEBAR)

/**
 * The wallpaper for any surface ([SurfaceKind]), drawn at [alpha] over [base]. A reusable entry point for the sidebar
 * and terminal (and any future surface) so each can use its own appearance.
 */
@Composable
fun Modifier.surfaceWallpaper(
    surface: SurfaceKind,
    base: Color = MaterialTheme.colorScheme.background,
    alpha: Float = 1f
): Modifier =
    if (!hasSurfaceWallpaper(surface)) this.background(base)
    else sharedWallpaper(base, alpha, surface)

/** The shared wallpaper picture ([PageWallpaperCache]) on [paint], at [alpha] (below 1: faded toward [paint]). */
@Composable
private fun Modifier.sharedWallpaper(paint: Color, alpha: Float, surface: SurfaceKind): Modifier =
    drawSharedWallpaper(paint, alpha, sharedWallpaperKey(surface))

/**
 * What the shared picture is drawn for now (theme, surface, picture, fade, window size), or null when there is nothing
 * to draw (yet); has it drawn off the main thread when it isn't ready. The same choice as the chat's own wallpaper: the
 * user's picture, else the theme's own picture, else its drawn art, with [surface]'s [SurfaceStyle] applied on top.
 */
@Composable
internal fun sharedWallpaperKey(surface: SurfaceKind): String? {
    val theme = ThemeManager.current
    val mode = ChatWallpaper.mode
    if (mode == ChatWallpaper.Mode.NONE) return null
    val base = MaterialTheme.colorScheme.background
    val text = MaterialTheme.colorScheme.onBackground
    val source = resolveSurface(theme, surface, ChatWallpaper.userImage)
    val picture = source.picture
    val image = source.image
    val framing = source.framing
    val chosenFade = if (picture != null && source.fromUser) ChatWallpaper.fade else (theme.wallpaperFade ?: 0.5f)
    val fade = if (picture != null) {
        runCatching {
            SurfaceWallpaper.effectiveFade(framing.fade, chosenFade, ChatWallpaper.minFade(picture, base, text, 7f))
        }.getOrDefault(framing.fade ?: chosenFade)
    } else (framing.fade ?: 0f)
    val art = source.art
    val density = androidx.compose.ui.platform.LocalDensity.current
    // the app window's size (from the chat); a window without the chat (the Network inspector on its own) its own
    val published = PageWallpaperCache.areaSize.value
    val window = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
    val area = if (published.width > 0 && published.height > 0) published else window
    val key = if ((image == null && art == null) || area.width <= 0 || area.height <= 0) null
    else "${theme.id}|${theme.wallpaper}|$mode|${System.identityHashCode(image)}|$fade|${base.value}|${area.width}x${area.height}|${density.density}${framing.keyPart()}"
    androidx.compose.runtime.LaunchedEffect(key) {
        if (key == null || PageWallpaperCache.imageFor(key) != null) return@LaunchedEffect
        try {
            PageWallpaperCache.request(key, area) { renderPageWallpaper(area, density, base, art, image, fade, framing) }.await()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Throwable) {
        }
    }
    return key
}

/**
 * [paint], then the shared picture drawn for [key] at [alpha] once it is ready (drawn again when it becomes ready). Always
 * paints [paint] first, so a see-through page never shows what is under it. Any failure leaves the plain [paint]: it
 * never takes the app down.
 */
private fun Modifier.drawSharedWallpaper(paint: Color, alpha: Float, key: String?): Modifier = drawBehind {
    // reading the version subscribes this draw to new pictures and trims
    PageWallpaperCache.version.intValue
    drawRect(paint)
    if (key == null) return@drawBehind
    try {
        val img = PageWallpaperCache.imageFor(key) ?: return@drawBehind
        // drawn at the window's size from the top left; only something bigger than the window scales it up
        val s = max(1f, max(size.width / img.width, size.height / img.height))
        drawImage(
            img,
            dstSize = IntSize((img.width * s).toInt(), (img.height * s).toInt()),
            alpha = alpha,
            filterQuality = FilterQuality.Low
        )
    } catch (_: Throwable) {
        // nothing more drawn: the plain background shows
    }
}

/** The pages' shared wallpaper as a finished picture of [size], drawn on the calling (background) thread. */
private fun renderPageWallpaper(
    size: IntSize,
    density: androidx.compose.ui.unit.Density,
    base: Color,
    art: (DrawScope.() -> Unit)?,
    picture: ImageBitmap?,
    fade: Float,
    framing: SurfaceFraming
): ImageBitmap = renderSurfaceWallpaper(size, density, base, picture, art, fade, framing)

/** One card's wallpaper as a finished picture, drawn on the calling (background) thread. */
private fun renderCardWallpaper(
    size: IntSize,
    density: androidx.compose.ui.unit.Density,
    base: Color,
    art: (DrawScope.() -> Unit)?,
    picture: ImageBitmap?,
    fade: Float,
    screenWidth: Float
): ImageBitmap {
    val image = ImageBitmap(size.width, size.height)
    androidx.compose.ui.graphics.drawscope.CanvasDrawScope().draw(
        density,
        androidx.compose.ui.unit.LayoutDirection.Ltr,
        androidx.compose.ui.graphics.Canvas(image),
        Size(size.width.toFloat(), size.height.toFloat())
    ) {
        drawRect(base)
        if (picture != null) {
            pictureWallpaper(picture, base, fade)
        } else if (art != null) {
            // the art drawn for a screen-wide area of the card's shape, then scaled down to the card
            val s = this.size.width / screenWidth
            val own = drawContext.size
            scale(s, s, pivot = Offset.Zero) {
                drawContext.size = Size(screenWidth, own.height / s)
                art()
                drawContext.size = own
            }
        }
    }
    return image
}

/** The picture filling the area (cropped to it, centered), then the theme's background over it at [fade]. */
private fun DrawScope.pictureWallpaper(image: ImageBitmap, base: Color, fade: Float) {
    drawSurfacePicture(image, base, fade, SurfaceFraming())
}

/** Starry Night: a faint Milky Way across a navy sky, stars of every size, a few bright ones and a crescent moon. */
private fun DrawScope.starryNight() {
    // a deeper sky at the top
    drawRect(Brush.verticalGradient(listOf(Color(0x40050816), Color.Transparent), endY = size.height * 0.5f))
    // the Milky Way: a soft band from bottom left to top right
    val band = size.minDimension * 0.32f
    rotate(-32f, center) {
        drawRect(
            Brush.verticalGradient(
                0f to Color.Transparent, 0.5f to Color(0x1C9FB4FF), 1f to Color.Transparent,
                startY = center.y - band, endY = center.y + band
            ),
            topLeft = Offset(-size.width, center.y - band),
            size = Size(size.width * 3f, band * 2f)
        )
    }
    val rnd = java.util.Random(11)
    val area = size.width * size.height
    val count = (area / (34.dp.toPx() * 34.dp.toPx())).toInt().coerceIn(90, 320)
    val tints = listOf(Color.White, Color(0xFFDCE4FF), Color(0xFFFFF1D6))
    repeat(count) {
        val p = Offset(rnd.nextFloat() * size.width, rnd.nextFloat() * size.height)
        val r = (0.5f + rnd.nextFloat() * rnd.nextFloat() * 1.3f).dp.toPx()
        drawCircle(tints[rnd.nextInt(tints.size)].copy(alpha = 0.18f + rnd.nextFloat() * 0.45f), r, p)
    }
    // a few bright stars with a glow
    repeat(7) {
        val p = Offset(rnd.nextFloat() * size.width, rnd.nextFloat() * size.height)
        drawCircle(Brush.radialGradient(listOf(Color(0x40DCE4FF), Color.Transparent), p, 9.dp.toPx()), 9.dp.toPx(), p)
        drawCircle(Color.White.copy(alpha = 0.75f), 1.5.dp.toPx(), p)
    }
    // the crescent moon, below the top bar on the right, with a warm glow
    val mc = Offset(size.width * 0.80f, size.height * 0.17f)
    val mr = 22.dp.toPx()
    drawCircle(Brush.radialGradient(listOf(Color(0x2EFFE3A3), Color.Transparent), mc, mr * 3.2f), mr * 3.2f, mc)
    val moon = Path().apply {
        op(
            Path().apply { addOval(androidx.compose.ui.geometry.Rect(mc, mr)) },
            Path().apply { addOval(androidx.compose.ui.geometry.Rect(mc + Offset(mr * 0.48f, -mr * 0.22f), mr * 0.92f)) },
            PathOperation.Difference
        )
    }
    drawPath(moon, Color(0xFFFFE3A3).copy(alpha = 0.55f))
}

/** Ocean Dusk: a warm sunset glow at the top and layered waves at the bottom (the middle stays calm). */
private fun DrawScope.oceanDusk() {
    drawRect(
        Brush.radialGradient(
            listOf(Color(0x33FF8A65), Color(0x14F472B6), Color.Transparent),
            center = Offset(size.width * 0.5f, -size.height * 0.02f),
            radius = size.maxDimension * 0.6f
        )
    )
    // three waves, back to front: lighter and higher behind, deeper in front
    val waves = listOf(
        Triple(0.68f, Color(0x1A38BDF8), 0.0f),
        Triple(0.74f, Color(0x2214B8A6), 1.3f),
        Triple(0.80f, Color(0x2E0EA5E9), 2.4f)
    )
    for ((top, color, phase) in waves) {
        val y0 = size.height * top
        val amp = 9.dp.toPx()
        val len = size.width / 1.6f
        val path = Path().apply {
            moveTo(0f, size.height)
            lineTo(0f, y0)
            var x = 0f
            while (x <= size.width) {
                lineTo(x, y0 + amp * sin((x / len) * 2f * PI.toFloat() + phase))
                x += 6f
            }
            lineTo(size.width, size.height)
            close()
        }
        drawPath(path, color)
    }
    // a few sparkles on the water
    val rnd = java.util.Random(5)
    repeat(26) {
        val p = Offset(rnd.nextFloat() * size.width, size.height * (0.70f + rnd.nextFloat() * 0.16f))
        drawCircle(Color(0xFFFFE0C2).copy(alpha = 0.10f + rnd.nextFloat() * 0.18f), (0.6f + rnd.nextFloat()).dp.toPx(), p)
    }
}

/** Mountain Mist: a pale sun and three misty mountain ridges at the bottom, fading into the sky. */
private fun DrawScope.mountainMist() {
    val sun = Offset(size.width * 0.76f, size.height * 0.22f)
    drawCircle(Brush.radialGradient(listOf(Color(0x40FFD89A), Color.Transparent), sun, 90.dp.toPx()), 90.dp.toPx(), sun)
    drawCircle(Color(0xFFFFE2B0).copy(alpha = 0.45f), 26.dp.toPx(), sun)
    val ridges = listOf(
        Triple(0.64f, Color(0xFF9FB3C8).copy(alpha = 0.22f), 21L),
        Triple(0.72f, Color(0xFF7F97B0).copy(alpha = 0.26f), 22L),
        Triple(0.80f, Color(0xFF5E7A96).copy(alpha = 0.30f), 23L)
    )
    for ((top, color, seed) in ridges) {
        val rnd = java.util.Random(seed)
        val base = size.height * top
        val path = Path().apply {
            moveTo(0f, size.height)
            var x = 0f
            lineTo(0f, base)
            while (x < size.width) {
                val w = (50f + rnd.nextFloat() * 70f).dp.toPx()
                val peak = base - (18f + rnd.nextFloat() * 46f).dp.toPx()
                lineTo(x + w * 0.5f, peak)
                lineTo(x + w, base - rnd.nextFloat() * 10.dp.toPx())
                x += w
            }
            lineTo(size.width, size.height)
            close()
        }
        drawPath(path, color)
        // mist rising off the ridge
        drawRect(
            Brush.verticalGradient(listOf(Color.Transparent, Color(0x33F4F7FA), Color.Transparent), startY = base - 40.dp.toPx(), endY = base + 30.dp.toPx()),
            topLeft = Offset(0f, base - 40.dp.toPx()),
            size = Size(size.width, 70.dp.toPx())
        )
    }
}
