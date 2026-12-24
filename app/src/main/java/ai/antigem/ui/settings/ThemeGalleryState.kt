package ai.antigem.ui.settings

import android.content.Context
import android.content.SharedPreferences
import ai.antigem.theme.AppTheme
import ai.antigem.theme.ChatWallpaper
import ai.antigem.theme.ThemeAppearance
import ai.antigem.theme.ThemeManager
import ai.antigem.theme.ThemeTokens
import ai.antigem.theme.themeHasArt
import java.util.UUID

/** Persisted favorite theme ids (stable ids; built-in and custom ids are never derived from names). */
internal object ThemeGalleryFavorites {
    const val PREFS_NAME = "theme_gallery_favorites"
    const val KEY_IDS = "ids"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_IDS, emptySet())
            ?.filter { it.isNotBlank() }
            ?.toSet()
            ?: emptySet()

    fun save(context: Context, ids: Set<String>) {
        prefs(context).edit().putStringSet(KEY_IDS, ids.filter { it.isNotBlank() }.toSet()).apply()
    }
}

/** Adds or removes [id] from the favorite ids; blank ids are ignored. */
internal fun toggleFavorite(ids: Set<String>, id: String): Set<String> {
    if (id.isBlank()) return ids
    val out = LinkedHashSet(ids)
    if (!out.remove(id)) out.add(id)
    return out
}

/** Favorites first within one light/dark grid, preserving the original order inside each group. */
internal fun favoritesFirst(themes: List<AppTheme>, favoriteIds: Set<String>): List<AppTheme> {
    if (favoriteIds.isEmpty()) return themes
    return themes.filter { it.id in favoriteIds } + themes.filter { it.id !in favoriteIds }
}

/** The base slug used for custom theme ids (same shape as [ThemeManager.newId]). */
internal fun customThemeIdBase(name: String): String {
    val slug = name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(24).ifBlank { "theme" }
    return "custom_$slug"
}

/**
 * Allocates a custom theme id that is not in [existingIds]. The first free id is the base slug, then `_2`, `_3`…
 * so [ThemeManager.saveCustom] can never overwrite an existing theme by accident.
 */
internal fun allocateUniqueThemeId(name: String, existingIds: Set<String>): String {
    val base = customThemeIdBase(name)
    if (base !in existingIds) return base
    var suffix = 2
    while ("${base}_$suffix" in existingIds) suffix++
    return "${base}_$suffix"
}

/** Ids currently reserved by an in-flight duplicate operation (held across the suspended image copy). */
private val reservedDuplicateThemeIds = mutableSetOf<String>()

/**
 * Reserves a fresh per-operation id before any suspending work. The random suffix makes two same-name duplicates
 * collision-resistant even across the suspended image copy; the in-memory reservation also guards against a
 * random collision in this process. Callers must release it with [releaseReservedThemeId].
 */
internal fun reserveUniqueThemeId(name: String, existingIds: Set<String>): String {
    synchronized(reservedDuplicateThemeIds) {
        val base = customThemeIdBase(name.ifBlank { "theme" })
        var candidate = "${base}_${UUID.randomUUID().toString().replace("-", "").take(8)}"
        while (candidate in existingIds || candidate in reservedDuplicateThemeIds) {
            candidate = "${base}_${UUID.randomUUID().toString().replace("-", "").take(8)}"
        }
        reservedDuplicateThemeIds += candidate
        return candidate
    }
}

/** Releases an id reserved by [reserveUniqueThemeId]. */
internal fun releaseReservedThemeId(id: String) {
    synchronized(reservedDuplicateThemeIds) {
        reservedDuplicateThemeIds.remove(id)
    }
}

/** Whether [id] is currently reserved by an in-flight duplicate operation. */
internal fun isThemeIdReserved(id: String): Boolean =
    synchronized(reservedDuplicateThemeIds) { id in reservedDuplicateThemeIds }

/**
 * Renames a custom theme while keeping its id and every reference (light/dark selection, base links, overrides).
 * Returns null for built-in themes or a blank name; names are trimmed and capped at the same 40 chars as storage.
 */
internal fun renameCustomTheme(theme: AppTheme, rawName: String): AppTheme? {
    if (theme.builtIn) return null
    val name = rawName.trim().take(40)
    if (name.isEmpty()) return null
    return theme.copy(name = name)
}

/**
 * Builds a new custom theme from [source] with a different id and name, retaining its appearance/fonts, colors,
 * built-in art or private wallpaper reference. A private image file is copied separately by [duplicateThemeApp]
 * through [ChatWallpaper.copyThemeImage] before this theme is saved.
 */
internal fun duplicateThemeModel(
    source: AppTheme,
    newId: String,
    newName: String,
    resolvedColors: Map<String, Long>,
    appearance: ThemeAppearance? = source.appearance
): AppTheme {
    val wallpaper = when {
        source.wallpaper == AppTheme.WALLPAPER_IMAGE -> AppTheme.WALLPAPER_IMAGE
        source.wallpaper != null -> source.wallpaper
        source.builtIn && themeHasArt(source.id) -> AppTheme.WALLPAPER_ART + source.id
        else -> null
    }
    val effectiveAppearance = (appearance ?: source.appearance)
        ?.bounded()
        ?.takeUnless { it.isEmpty() }
    return AppTheme(
        id = newId,
        name = newName.trim().take(40).ifBlank { source.name.take(40) },
        dark = source.dark,
        about = source.about,
        builtIn = false,
        base = source.id,
        colors = resolvedColors,
        wallpaper = wallpaper,
        wallpaperFade = source.wallpaperFade,
        appearance = effectiveAppearance
    )
}

/** Readability warnings of a theme, using the app's existing theme contrast calculations. */
internal fun themeContrastWarnings(theme: AppTheme): List<String> =
    runCatching { ThemeTokens.check(ThemeManager.resolvedColors(theme)) }.getOrDefault(emptyList())

/**
 * Duplicates [source] into a fresh custom theme without selecting it. The id is allocated against every current
 * theme id, so an existing theme is never overwritten. A theme with its own private picture is copied through
 * [ChatWallpaper.copyThemeImage] first; any failure leaves the gallery and files untouched.
 */
internal suspend fun duplicateThemeApp(
    source: AppTheme,
    newName: String,
    appearance: ThemeAppearance? = source.appearance
): Result<AppTheme> {
    val newId = reserveUniqueThemeId(newName.ifBlank { source.name }, ThemeManager.all().map { it.id }.toSet())
    var imageCopied = false
    try {
        if (ThemeManager.all().any { it.id == newId }) {
            return Result.failure(IllegalStateException("theme id already exists"))
        }
        val hasPrivateImage = source.wallpaper == AppTheme.WALLPAPER_IMAGE
        if (hasPrivateImage) {
            val copied = runCatching { ChatWallpaper.copyThemeImage(source.id, newId) }.getOrDefault(false)
            if (!copied) return Result.failure(IllegalStateException("could not copy theme image"))
            imageCopied = true
        }
        val resolvedColors = runCatching {
            ThemeManager.resolvedColors(source).filterKeys { it in ThemeTokens.keys }
        }
        if (resolvedColors.isFailure) {
            return Result.failure(resolvedColors.exceptionOrNull() ?: IllegalStateException("could not resolve colors"))
        }
        // Recheck right before saving so a concurrent/external change can never be overwritten.
        if (ThemeManager.all().any { it.id == newId }) {
            return Result.failure(IllegalStateException("theme id already exists"))
        }
        val model = duplicateThemeModel(
            source = source,
            newId = newId,
            newName = newName,
            resolvedColors = resolvedColors.getOrThrow(),
            appearance = appearance
        )
        val saved = runCatching { ThemeManager.saveCustom(model) }
        if (saved.isFailure) {
            return Result.failure(saved.exceptionOrNull() ?: IllegalStateException("could not save theme"))
        }
        imageCopied = false
        return Result.success(saved.getOrThrow())
    } finally {
        if (imageCopied && ThemeManager.all().none { it.id == newId }) {
            runCatching { ChatWallpaper.deleteThemeImage(newId) }
        }
        releaseReservedThemeId(newId)
    }
}
