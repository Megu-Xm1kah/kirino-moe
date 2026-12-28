package ai.antigem.theme

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Portable `.kirinotheme` theme bundles (a ZIP archive).
 *
 * Archive v1 layout:
 * - `manifest.json`: `{"format":"kirino-theme-bundle","version":1,"theme":"theme.json",
 *   "resolved_colors":"resolved-colors.json","wallpaper":"assets/wallpaper.jpg"?,
 *   "fonts":{"<safe-id>":"assets/fonts/<safe-id>.ttf|.otf|.ttc"}}`
 * - `theme.json`: the app's existing theme JSON (see [ThemeManager.toJson]) with resolved colors, no base,
 *   and the original wallpaper reference (`"image"` or `"art:<id>"`)
 * - `resolved-colors.json`: every resolved token name → ARGB hex for portability
 * - `assets/wallpaper.jpg`: the theme's own picture, when the theme uses `"image"` (optional)
 * - `assets/fonts/<safe-id>.ttf|.otf|.ttc`: only the local fonts referenced by `appearance.uiFont`, `appearance.chatFont`
 *   / `appearance.monoFont` (optional; never unreferenced fonts). A legacy `.ttf` whose header is `ttcf` stays `.ttf`.
 *
 * Import validates every entry, reference and asset, stages everything in private cache storage off the main thread,
 * remaps the theme id and any local font ids, and saves a new custom theme. It never overwrites an existing theme or
 * font, never auto-selects the imported theme, and rolls back created files if any step fails or is cancelled.
 * Existing JSON export/import in [ThemeMcp] and [ThemeManager] is untouched.
 */
object ThemeBundle {
    const val FORMAT = "kirino-theme-bundle"
    const val VERSION = 1
    private const val BUFFER_BYTES = 16 * 1024
    /** Imports are serialized so ids and private files can never race each other. */
    private val importMutex = Mutex()
    /** Ids ever allocated in this process, including rolled-back ones (an async cleanup must never hit a new import). */
    private val usedThemeIds = HashSet<String>()

    /** Writes a portable `.kirinotheme` archive to the document URI [uri]. Does not change app state. */
    suspend fun exportTo(context: Context, theme: AppTheme, uri: Uri): Result<Unit> {
        val appContext = context.applicationContext ?: context
        var tempZip: File? = null
        try {
            val resolved = withContext(Dispatchers.Main.immediate) { ThemeManager.resolvedColors(theme) }
            withContext(Dispatchers.IO) {
                val resolvedKnown = LinkedHashMap<String, Long>()
                ThemeTokens.all.forEach { token -> resolved[token.key]?.let { resolvedKnown[token.key] = it } }
                if (resolvedKnown.isEmpty()) throw ThemeBundleException("Theme \"${theme.name}\" has no resolved colors")
                val themeJson = exportThemeJson(theme, resolvedKnown)
                val resolvedJson = JSONObject().apply {
                    resolvedKnown.forEach { (key, argb) -> put(key, ThemeTokens.hex(argb)) }
                }

                // Only local fonts actually referenced by this theme, validated through ThemeFonts.
                val fontValues = referencedLocalFonts(theme)
                val fontFiles = LinkedHashMap<String, File>()
                val fontEntries = LinkedHashMap<String, String>()
                for (id in fontValues.keys) {
                    val file = ThemeFonts.fontFile(appContext, id)
                        ?: throw ThemeBundleException("Local font \"$id\" is missing or invalid")
                    val extension = file.extension.lowercase()
                    fontEntries[id] = ThemeBundleAssets.fontEntry(id, extension)
                    fontFiles[id] = file
                }

                val surfaceImageRef = surfaceUsesThemeImage(theme)
                if (surfaceImageRef && theme.wallpaper != AppTheme.WALLPAPER_IMAGE) {
                    throw ThemeBundleException("A surface of \"${theme.name}\" references the theme image, but the theme has no own wallpaper picture")
                }
                val wallpaperBytes = if (theme.wallpaper == AppTheme.WALLPAPER_IMAGE) {
                    val picture = themeWallpaperFile(appContext, theme.id, createParent = false)
                    if (!picture.isFile) throw ThemeBundleException("The theme's own wallpaper picture is missing or unreadable")
                    val bytes = ThemeBundleAssets.readBoundedBytes(picture, ThemeBundleAssets.MAX_WALLPAPER_BYTES, "The theme's wallpaper")
                    ThemeBundleAssets.sanitizeWallpaperBytes(bytes, "The theme's wallpaper")
                } else null

                val manifest = JSONObject().apply {
                    put("format", FORMAT)
                    put("version", VERSION)
                    put("theme", ThemeBundleAssets.ENTRY_THEME)
                    put("resolved_colors", ThemeBundleAssets.ENTRY_RESOLVED)
                    if (wallpaperBytes != null) put("wallpaper", ThemeBundleAssets.ENTRY_WALLPAPER)
                    put("fonts", JSONObject().apply {
                        fontEntries.toSortedMap().forEach { (id, entry) -> put(id, entry) }
                    })
                }

                val zipFile = File(appContext.cacheDir, "theme_bundle_export_${UUID.randomUUID()}.kirinotheme")
                tempZip = zipFile
                ZipOutputStream(FileOutputStream(zipFile)).use { zip ->
                    putBytes(zip, ThemeBundleAssets.ENTRY_MANIFEST, manifest.toString(2).toByteArray(Charsets.UTF_8))
                    putBytes(zip, ThemeBundleAssets.ENTRY_THEME, themeJson.toString(2).toByteArray(Charsets.UTF_8))
                    putBytes(zip, ThemeBundleAssets.ENTRY_RESOLVED, resolvedJson.toString(2).toByteArray(Charsets.UTF_8))
                    if (wallpaperBytes != null) putBytes(zip, ThemeBundleAssets.ENTRY_WALLPAPER, wallpaperBytes)
                    fontFiles.toSortedMap().forEach { (id, file) ->
                        putFile(zip, fontEntries.getValue(id), file)
                    }
                }
            }

            withContext(Dispatchers.IO) {
                val output = appContext.contentResolver.openOutputStream(uri, "wt")
                    ?: throw ThemeBundleException("Couldn't open the destination file")
                output.use { out ->
                    tempZip!!.inputStream().use { input ->
                        val buffer = ByteArray(BUFFER_BYTES)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            if (n == 0) continue
                            out.write(buffer, 0, n)
                        }
                        out.flush()
                    }
                }
            }
            return Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return Result.failure(e)
        } finally {
            tempZip?.let { file ->
                withContext(NonCancellable + Dispatchers.IO) { runCatching { file.delete() } }
            }
        }
    }

    /**
     * Imports a `.kirinotheme` archive from [uri] as a new custom theme copy and returns it. Never auto-selects it;
     * imports are serialized, ids are unique, and every created font/wallpaper/theme file is rolled back synchronously
     * if validation, storage or cancellation interrupts the import.
     */
    suspend fun importFrom(context: Context, uri: Uri): Result<AppTheme> =
        importMutex.withLock { importLocked(context, uri) }

    private suspend fun importLocked(context: Context, uri: Uri): Result<AppTheme> {
        val appContext = context.applicationContext ?: context
        var stagingDir: File? = null
        val createdFonts = ArrayList<File>()
        var createdThemeId: String? = null
        var createdWallpaperFile: File? = null
        try {
            val staging = withContext(Dispatchers.IO) {
                val dir = File(appContext.cacheDir, "theme_bundle_import_${UUID.randomUUID()}")
                if (!dir.mkdirs()) throw ThemeBundleException("Couldn't create a private staging folder")
                dir
            }
            stagingDir = staging
            val parsed = withContext(Dispatchers.IO) {
                val bundleFile = File(staging, "bundle.zip")
                ThemeBundleAssets.copyUriToPrivateFile(appContext, uri, bundleFile, ThemeBundleAssets.MAX_ARCHIVE_BYTES)
                val entries = ThemeBundleAssets.extract(bundleFile, staging)
                parseBundle(entries)
            }

            val fontMap = LinkedHashMap<String, String>()
            withContext(Dispatchers.IO) {
                for ((sourceId, font) in parsed.fonts.toSortedMap()) {
                    currentCoroutineContext().ensureActive()
                    val (newId, file) = ThemeBundleAssets.storeFontAsset(
                        appContext, font.file, sourceId, font.extension, "Font \"$sourceId\""
                    )
                    createdFonts += file
                    fontMap[sourceId] = newId
                }
            }
            val preparedTheme = parsed.theme.copy(appearance = remapFonts(parsed.theme.appearance, fontMap))

            val newId = allocateThemeId(appContext, preparedTheme.name)
            val wallpaperBytes = parsed.wallpaper
            if (wallpaperBytes != null) {
                withContext(Dispatchers.IO) {
                    val target = themeWallpaperFile(appContext, newId, createParent = true)
                    // Exclusive creation: never overwrite an existing (possibly unrelated) picture.
                    if (!target.createNewFile()) {
                        throw ThemeBundleException("Theme wallpaper \"$newId\" already exists")
                    }
                    // Owned from this point; rollback deletes only this file (never an existing file from a race).
                    createdWallpaperFile = target
                    ThemeBundleAssets.writeBytes(target, wallpaperBytes)
                }
            }

            val saved = withContext(Dispatchers.Main.immediate) {
                if (ThemeManager.all().any { it.id == newId }) {
                    throw ThemeBundleException("Theme id \"$newId\" is already in use")
                }
                val toSave = preparedTheme.copy(id = newId, builtIn = false, base = null)
                val result = ThemeManager.saveCustom(toSave)
                createdThemeId = result.id
                result
            }
            return Result.success(saved)
        } catch (e: CancellationException) {
            rollback(createdThemeId, createdWallpaperFile, createdFonts)
            throw e
        } catch (e: Throwable) {
            rollback(createdThemeId, createdWallpaperFile, createdFonts)
            return Result.failure(e)
        } finally {
            stagingDir?.let { dir ->
                withContext(NonCancellable + Dispatchers.IO) { ThemeBundleAssets.deleteTree(dir) }
            }
        }
    }

    /**
     * W2's [ChatWallpaper.bundleWallpaperFile] gives the private theme picture location without IO. This checks that
     * it stays inside the app's private filesDir and optionally creates its parent for a new import.
     */
    private fun themeWallpaperFile(context: Context, themeId: String, createParent: Boolean): File {
        val raw = ChatWallpaper.bundleWallpaperFile(themeId)
            ?: throw ThemeBundleException("Theme wallpaper storage is unavailable")
        val parent = raw.parentFile ?: throw ThemeBundleException("Theme wallpaper storage is unavailable")
        val parentCanonical = if (createParent) {
            if (!parent.exists() && !parent.mkdirs()) throw ThemeBundleException("Couldn't prepare private theme wallpaper storage")
            parent.canonicalFile
        } else {
            parent.canonicalFile
        }
        val basePrefix = context.filesDir.canonicalFile.path + File.separator
        if (!parentCanonical.path.startsWith(basePrefix)) {
            throw ThemeBundleException("Unsafe theme wallpaper storage location")
        }
        val target = File(parentCanonical, raw.name).canonicalFile
        if (target.parentFile != parentCanonical || !target.path.startsWith(basePrefix)) {
            throw ThemeBundleException("Unsafe theme wallpaper storage location")
        }
        return target
    }

    // ------------------------------------------------------------------------------------------------ export helpers

    private fun exportThemeJson(theme: AppTheme, resolved: Map<String, Long>): JSONObject {
        val drawn = when {
            theme.wallpaper == AppTheme.WALLPAPER_IMAGE -> AppTheme.WALLPAPER_IMAGE
            theme.wallpaper?.startsWith(AppTheme.WALLPAPER_ART) == true -> theme.wallpaper
            theme.builtIn && themeHasArt(theme.id) -> AppTheme.WALLPAPER_ART + theme.id
            else -> null
        }
        return ThemeManager.toJson(theme.copy(colors = resolved, base = null, wallpaper = drawn))
    }

    private fun referencedLocalFonts(theme: AppTheme): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val appearance = theme.appearance ?: return out
        listOfNotNull(appearance.uiFont, appearance.chatFont, appearance.monoFont).forEach { value ->
            val v = value.trim()
            if (v.startsWith(ThemeFonts.FONT_PREFIX, ignoreCase = true)) {
                val id = ThemeFonts.localFontId(v)
                    ?: throw ThemeBundleException("Theme \"${theme.name}\" has an invalid local font reference \"$value\"")
                out[id] = ThemeFonts.valueForId(id)
            }
        }
        return out
    }

    private fun surfaceUsesThemeImage(theme: AppTheme): Boolean =
        listOfNotNull(theme.appearance?.chat, theme.appearance?.sidebar, theme.appearance?.terminal)
            .any { it.wallpaper == AppTheme.WALLPAPER_IMAGE }

    private fun putBytes(zip: ZipOutputStream, name: String, bytes: ByteArray) {
        val entry = ZipEntry(name)
        entry.time = 0L
        zip.putNextEntry(entry)
        zip.write(bytes)
        zip.closeEntry()
    }

    private suspend fun putFile(zip: ZipOutputStream, name: String, file: File) {
        val entry = ZipEntry(name)
        entry.time = 0L
        zip.putNextEntry(entry)
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                if (n == 0) continue
                zip.write(buffer, 0, n)
            }
        }
        zip.closeEntry()
    }

    // ------------------------------------------------------------------------------------------------ import helpers

    private data class ParsedFont(val file: File, val extension: String)
    private data class ParsedBundle(val theme: AppTheme, val fonts: Map<String, ParsedFont>, val wallpaper: ByteArray?)

    private fun parseBundle(entries: Map<String, File>): ParsedBundle {
        val manifestFile = entries[ThemeBundleAssets.ENTRY_MANIFEST]
            ?: throw ThemeBundleException("The bundle has no ${ThemeBundleAssets.ENTRY_MANIFEST}")
        val themeFile = entries[ThemeBundleAssets.ENTRY_THEME]
            ?: throw ThemeBundleException("The bundle has no ${ThemeBundleAssets.ENTRY_THEME}")
        val resolvedFile = entries[ThemeBundleAssets.ENTRY_RESOLVED]
            ?: throw ThemeBundleException("The bundle has no ${ThemeBundleAssets.ENTRY_RESOLVED}")

        val manifest = ThemeBundleAssets.readJson(manifestFile, ThemeBundleAssets.ENTRY_MANIFEST)
        val allowedManifestKeys = setOf("format", "version", "theme", "resolved_colors", "wallpaper", "fonts")
        val manifestKeys = manifest.keys()
        while (manifestKeys.hasNext()) {
            val key = manifestKeys.next()
            if (key !in allowedManifestKeys) throw ThemeBundleException("Unknown manifest field \"$key\"")
        }
        if (manifest.optString("format") != FORMAT) throw ThemeBundleException("Unsupported theme bundle format")
        if (manifest.optInt("version", -1) != VERSION) {
            throw ThemeBundleException("Unsupported theme bundle version (expected $VERSION)")
        }
        if (manifest.optString("theme") != ThemeBundleAssets.ENTRY_THEME ||
            manifest.optString("resolved_colors") != ThemeBundleAssets.ENTRY_RESOLVED
        ) {
            throw ThemeBundleException("manifest.json points at unsupported archive entries")
        }
        val wallpaperEntry = if (manifest.has("wallpaper") && !manifest.isNull("wallpaper")) {
            manifest.optString("wallpaper")
        } else null
        if (wallpaperEntry != null && wallpaperEntry != ThemeBundleAssets.ENTRY_WALLPAPER) {
            throw ThemeBundleException("Unsupported wallpaper entry in manifest.json")
        }

        val manifestFonts = LinkedHashMap<String, String>()
        if (manifest.has("fonts") && !manifest.isNull("fonts")) {
            val fontsObj = manifest.optJSONObject("fonts")
                ?: throw ThemeBundleException("manifest.json fonts must be an object")
            val fontKeys = fontsObj.keys()
            while (fontKeys.hasNext()) {
                val id = fontKeys.next()
                if (!ThemeFonts.isSafeId(id)) throw ThemeBundleException("Unsafe font id \"$id\" in manifest.json")
                val entry = fontsObj.optString(id)
                val allowed = ThemeFontFiles.EXTENSIONS.any { extension ->
                    entry == ThemeBundleAssets.fontEntry(id, extension)
                }
                if (!allowed) {
                    throw ThemeBundleException("Invalid font entry for \"$id\" in manifest.json")
                }
                manifestFonts[id] = entry
            }
        }
        if (manifestFonts.size > ThemeBundleAssets.MAX_FONTS) {
            throw ThemeBundleException("Too many fonts in the bundle (max ${ThemeBundleAssets.MAX_FONTS})")
        }

        val expected = LinkedHashSet<String>()
        expected += ThemeBundleAssets.ENTRY_MANIFEST
        expected += ThemeBundleAssets.ENTRY_THEME
        expected += ThemeBundleAssets.ENTRY_RESOLVED
        if (wallpaperEntry != null) expected += wallpaperEntry
        expected += manifestFonts.values
        val actual = entries.keys
        val unknown = actual - expected
        if (unknown.isNotEmpty()) throw ThemeBundleException("Unknown or unreferenced archive entry \"${unknown.first()}\"")
        val missing = expected - actual
        if (missing.isNotEmpty()) throw ThemeBundleException("Missing archive entry \"${missing.first()}\"")

        val themeJson = ThemeBundleAssets.readJson(themeFile, ThemeBundleAssets.ENTRY_THEME)
        val referencedFontIds = validateThemeJson(themeJson)
        if (referencedFontIds != manifestFonts.keys.toSet()) {
            val absent = referencedFontIds - manifestFonts.keys
            val extra = manifestFonts.keys - referencedFontIds
            throw ThemeBundleException(
                if (absent.isNotEmpty()) "theme.json references local font \"${absent.first()}\", but the bundle does not include it"
                else "The bundle includes unreferenced local font \"${extra.first()}\""
            )
        }
        val parsedTheme = ThemeManager.fromJson(themeJson)
            ?: throw ThemeBundleException("theme.json is not a valid theme (it needs a name)")
        themeJson.optJSONObject("colors")?.let { validateColorObject(it, "theme.json colors", requireSeeds = false) }

        val resolvedObj = ThemeBundleAssets.readJson(resolvedFile, ThemeBundleAssets.ENTRY_RESOLVED)
        val resolved = validateColorObject(resolvedObj, ThemeBundleAssets.ENTRY_RESOLVED, requireSeeds = true)

        val surfaceImageRef = listOfNotNull(parsedTheme.appearance?.chat, parsedTheme.appearance?.sidebar, parsedTheme.appearance?.terminal)
            .any { it.wallpaper == AppTheme.WALLPAPER_IMAGE }
        val topImage = parsedTheme.wallpaper == AppTheme.WALLPAPER_IMAGE
        if (surfaceImageRef && !topImage) {
            throw ThemeBundleException("theme.json appearance references the theme image, but the theme has no own wallpaper")
        }
        if (topImage && wallpaperEntry == null) {
            throw ThemeBundleException("theme.json uses its own wallpaper, but the bundle has no ${ThemeBundleAssets.ENTRY_WALLPAPER}")
        }
        if (!topImage && wallpaperEntry != null) {
            throw ThemeBundleException("The bundle includes a wallpaper the theme does not use")
        }
        val wallpaperBytes = wallpaperEntry?.let { entry ->
            val bytes = ThemeBundleAssets.readBoundedBytes(entries.getValue(entry), ThemeBundleAssets.MAX_WALLPAPER_BYTES, "The bundled wallpaper")
            ThemeBundleAssets.sanitizeWallpaperBytes(bytes, "The bundled wallpaper")
        }

        val fonts = LinkedHashMap<String, ParsedFont>()
        for ((id, entry) in manifestFonts) {
            // keep the manifest's extension (a legacy ttcf collection in .ttf stays .ttf; new collections use .ttc)
            val extension = ThemeFontFiles.EXTENSIONS.firstOrNull { entry.endsWith(".$it") }
                ?: throw ThemeBundleException("Invalid font entry for \"$id\" in manifest.json")
            val file = entries.getValue(entry)
            ThemeBundleAssets.validateFont(file, "Font \"$id\"")
            fonts[id] = ParsedFont(file, extension)
        }

        val finalTheme = parsedTheme.copy(
            builtIn = false,
            base = null,
            colors = resolved
        )
        return ParsedBundle(finalTheme, fonts, wallpaperBytes)
    }

    /**
     * Validates raw references in theme.json (top-level wallpaper, appearance font/density/bubble/wallpaper/ambient
     * values) and returns the local font ids referenced by uiFont/chatFont/monoFont (and their aliases).
     */
    private fun validateThemeJson(themeJson: JSONObject): Set<String> {
        if (themeJson.has("wallpaper") && !themeJson.isNull("wallpaper")) {
            val raw = themeJson.optString("wallpaper").trim()
            val valid = raw == AppTheme.WALLPAPER_IMAGE ||
                (raw.startsWith(AppTheme.WALLPAPER_ART) && themeHasArt(raw.removePrefix(AppTheme.WALLPAPER_ART)))
            if (!valid) throw ThemeBundleException("Invalid wallpaper in theme.json")
        }
        val ids = LinkedHashSet<String>()
        val appearance = themeJson.optJSONObject("appearance") ?: return ids
        for (key in listOf("uiFont", "ui_font", "chatFont", "chat_font", "monoFont", "mono_font")) {
            if (!appearance.has(key) || appearance.isNull(key)) continue
            val raw = appearance.optString(key).trim()
            val normalized = ThemeAppearance.normalizeFont(raw)
                ?: throw ThemeBundleException("Invalid font value \"$raw\" in theme.json appearance.$key")
            ThemeFonts.localFontId(normalized)?.let { ids += it }
        }
        if (appearance.has("density") && !appearance.isNull("density")) {
            if (ThemeAppearance.normalizeDensity(appearance.optString("density")) == null) {
                throw ThemeBundleException("Invalid density in theme.json")
            }
        }
        if (appearance.has("bubbleStyle") && !appearance.isNull("bubbleStyle")) {
            if (ThemeAppearance.normalizeBubbleStyle(appearance.optString("bubbleStyle")) == null) {
                throw ThemeBundleException("Invalid bubbleStyle in theme.json")
            }
        }
        for (surfaceKey in listOf(ThemeAppearance.KEY_GLOBAL, ThemeAppearance.KEY_CHAT, ThemeAppearance.KEY_SIDEBAR, ThemeAppearance.KEY_TERMINAL)) {
            if (!appearance.has(surfaceKey) || appearance.isNull(surfaceKey)) continue
            val surface = appearance.optJSONObject(surfaceKey)
                ?: throw ThemeBundleException("Invalid appearance.$surfaceKey in theme.json")
            if (surface.has("wallpaper") && !surface.isNull("wallpaper")) {
                val raw = surface.optString("wallpaper").trim()
                if (SurfaceStyle.normalizeWallpaper(raw) == null) {
                    throw ThemeBundleException("Invalid wallpaper \"$raw\" in theme.json appearance.$surfaceKey")
                }
            }
            if (surface.has("layers") && !surface.isNull("layers")) {
                try { ParticleLayer.parse(surface.getJSONArray("layers")) }
                catch (invalid: Exception) { throw ThemeBundleException("Invalid layers for $surfaceKey: ${invalid.message}") }
            }
            if (surface.has("ambient") && !surface.isNull("ambient")) {
                val raw = surface.optString("ambient").trim()
                if (SurfaceStyle.normalizeAmbient(raw) == null) {
                    throw ThemeBundleException("Invalid ambient \"$raw\" in theme.json appearance.$surfaceKey")
                }
            }
        }
        return ids
    }

    private fun validateColorObject(o: JSONObject, label: String, requireSeeds: Boolean): Map<String, Long> {
        if (o.length() == 0) throw ThemeBundleException("$label is empty")
        val out = LinkedHashMap<String, Long>()
        val keys = o.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key !in ThemeTokens.keys) throw ThemeBundleException("Unknown color token \"$key\" in $label")
            val argb = ThemeTokens.parse(o.optString(key))
                ?: throw ThemeBundleException("Invalid color for \"$key\" in $label")
            out[key] = argb
        }
        if (requireSeeds) {
            val missing = ThemeTokens.seeds.filter { it !in out }
            if (missing.isNotEmpty()) {
                throw ThemeBundleException("$label is missing seed token(s): ${missing.joinToString(", ")}")
            }
        }
        return out
    }

    private fun remapFonts(appearance: ThemeAppearance?, fontMap: Map<String, String>): ThemeAppearance? {
        if (appearance == null) return null
        fun remap(value: String?): String? {
            val id = ThemeFonts.localFontId(value) ?: return value
            val newId = fontMap[id] ?: return value
            return ThemeFonts.valueForId(newId)
        }
        // copy keeps density, bubbleStyle, components and typography tuning untouched
        return appearance.copy(
            uiFont = remap(appearance.uiFont),
            chatFont = remap(appearance.chatFont),
            monoFont = remap(appearance.monoFont)
        )
            .bounded()
            .takeUnless { it.isEmpty() }
    }

    private suspend fun allocateThemeId(context: Context, name: String): String {
        var attempt = 0
        while (attempt < 32) {
            val candidate = withContext(Dispatchers.Main.immediate) {
                ThemeManager.newId(candidateName(name, attempt))
            }
            if (candidate in usedThemeIds) {
                attempt++
                continue
            }
            val free = withContext(Dispatchers.IO) {
                runCatching {
                    !themeWallpaperFile(context, candidate, createParent = false).exists()
                }.getOrDefault(false)
            }
            if (free) {
                usedThemeIds += candidate
                return candidate
            }
            attempt++
        }
        throw ThemeBundleException("Couldn't allocate a unique theme id")
    }

    private fun candidateName(name: String, attempt: Int): String =
        if (attempt == 0) name else "$name ${UUID.randomUUID().toString().take(4)}"

    private suspend fun rollback(savedThemeId: String?, createdWallpaperFile: File?, fontFiles: List<File>) {
        if (savedThemeId != null) {
            // ThemeManager.deleteCustom removes the custom theme, resets light/dark ids only if this id was
            // selected (imports are never selected), persists, and for "image" themes schedules
            // ChatWallpaper.deleteThemeImage. The id is kept in usedThemeIds so that async cleanup can never
            // hit a later import, and our own wallpaper file is deleted synchronously below.
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                runCatching { ThemeManager.deleteCustom(savedThemeId) }
            }
        }
        withContext(NonCancellable + Dispatchers.IO) {
            createdWallpaperFile?.let { runCatching { it.delete() } }
            fontFiles.forEach { runCatching { it.delete() } }
        }
    }
}
