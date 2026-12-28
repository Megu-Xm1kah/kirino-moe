package ai.antigem.ui.browser

import android.content.Context
import java.net.URLDecoder
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class BrowserBookmark(val id: String, val title: String, val url: String, val createdAt: Long = System.currentTimeMillis())

@Serializable
data class PersistedBrowserTab(val id: String, val url: String, val title: String, val desktopMode: Boolean)

@Serializable
data class PersistedTabState(val tabs: List<PersistedBrowserTab>, val activeTabId: String?)

internal fun normalizeBookmarkUrl(url: String): String =
    url.trim().replace(Regex("""^([a-zA-Z][\w+.-]*://[^/?#]+)/$"""), "$1")

internal fun upsertBookmark(list: List<BrowserBookmark>, title: String, url: String, now: Long = System.currentTimeMillis()): List<BrowserBookmark> {
    val key = normalizeBookmarkUrl(url)
    val existing = list.find { normalizeBookmarkUrl(it.url) == key }
    val item = BrowserBookmark(existing?.id ?: UUID.randomUUID().toString(), title, key, now)
    return (listOf(item) + list.filterNot { normalizeBookmarkUrl(it.url) == key }).take(200)
}

private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

internal fun serializeBookmarks(list: List<BrowserBookmark>) = json.encodeToString(list.take(200))
internal fun parseBookmarks(raw: String?): List<BrowserBookmark> =
    runCatching { json.decodeFromString<List<BrowserBookmark>>(raw.orEmpty()).take(200) }.getOrDefault(emptyList())

private fun PersistedTabState.filtered(): PersistedTabState {
    val pages = tabs.filter { it.url.isNotBlank() && !it.url.trim().equals("about:blank", true) }.distinctBy { it.id }
    val active = pages.find { it.id == activeTabId }
    val kept = if (active != null && active !in pages.take(20)) pages.take(19) + active else pages.take(20)
    return PersistedTabState(kept, active?.id ?: kept.firstOrNull()?.id)
}

internal fun serializeTabState(state: PersistedTabState) = json.encodeToString(state.filtered())
internal fun parseTabState(raw: String?): PersistedTabState =
    runCatching { json.decodeFromString<PersistedTabState>(raw.orEmpty()).filtered() }
        .getOrDefault(PersistedTabState(emptyList(), null))

private fun decodeName(value: String) =
    runCatching { URLDecoder.decode(value.replace("+", "%2B"), "UTF-8") }.getOrDefault(value)

internal fun inferDownloadFileName(url: String, contentDisposition: String?, mimeType: String?): String {
    val header = contentDisposition.orEmpty()
    val encoded = Regex("""(?i)(?:^|;)\s*filename\*\s*=\s*UTF-8''([^;]+)""").find(header)
    val plain = Regex("""(?i)(?:^|;)\s*filename\s*=\s*("[^"]*"|[^;]+)""").find(header)
    val path = if (url.startsWith("http", true)) url.substringBefore('?').substringBefore('#')
        .substringAfter("://", "").substringAfter('/', "").substringAfterLast('/') else ""
    val name = encoded?.let { decodeName(it.groupValues[1].trim()) }
        ?: plain?.groupValues?.get(1)?.trim()?.removeSurrounding("\"") ?: decodeName(path)
    val safe = name.replace(Regex("""[\\/:*?"<>|\p{Cc}\p{Cf}]|\.\.+"""), "_")
        .trim(' ', '.').take(80)
    if (safe.isNotBlank()) return safe
    val extension = when (mimeType?.substringBefore(';')?.trim()?.lowercase()) {
        "application/pdf" -> ".pdf"
        "application/zip" -> ".zip"
        "application/json" -> ".json"
        "text/plain" -> ".txt"
        "text/csv" -> ".csv"
        "text/html" -> ".html"
        "image/jpeg" -> ".jpg"
        "image/png" -> ".png"
        "image/gif" -> ".gif"
        "image/webp" -> ".webp"
        "video/mp4" -> ".mp4"
        "audio/mpeg" -> ".mp3"
        else -> ""
    }
    return "download$extension"
}

internal class BrowserBookmarksStore(context: Context) {
    private val prefs = context.getSharedPreferences("antigem_browser_prefs", Context.MODE_PRIVATE)
    var bookmarks: List<BrowserBookmark>
        get() = parseBookmarks(prefs.getString("bookmarks", null))
        set(value) = prefs.edit().putString("bookmarks", serializeBookmarks(value)).apply()
    var state: PersistedTabState
        get() = parseTabState(prefs.getString("tabs", null))
        set(value) = prefs.edit().putString("tabs", serializeTabState(value)).apply()
    var blockTrackers: Boolean
        get() = prefs.getBoolean("blockTrackers", false)
        set(value) = prefs.edit().putBoolean("blockTrackers", value).apply()
    var darkWebPages: Boolean
        get() = prefs.getBoolean("darkWebPages", false)
        set(value) = prefs.edit().putBoolean("darkWebPages", value).apply()
}
