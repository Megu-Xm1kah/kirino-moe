package ai.antigem.ui.browser

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import org.json.JSONArray
import java.io.ByteArrayInputStream

/**
 * What an agent asked a tab not to load (browser_open_url block=[…]): images, media, fonts and trackers, to save data,
 * memory and time on pages it only reads. Every tab starts with nothing blocked, and the page itself (the main frame)
 * always loads.
 *
 * Images use WebView's own switch (WebSettings.blockNetworkImage). The rest is answered in shouldInterceptRequest with an
 * empty response; while a tab blocks nothing that check is one field read ([BrowserTabSession.blockMask]).
 */
object ResourceBlocker {
    const val IMAGES = 1
    const val MEDIA = 2
    const val FONTS = 4
    const val TRACKERS = 8

    /** Names agents use, in the order they are listed. */
    val NAMES: Map<String, Int> = linkedMapOf("images" to IMAGES, "media" to MEDIA, "fonts" to FONTS, "trackers" to TRACKERS)

    /** The mask for a list of names (a JSON array, or one comma-separated string); throws on an unknown name. */
    fun parse(value: Any?): Int {
        val names = when (value) {
            null -> emptyList()
            is JSONArray -> (0 until value.length()).map { value.optString(it) }
            else -> value.toString().split(',')
        }.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        var mask = 0
        for (name in names) {
            mask = mask or (NAMES[name] ?: if (name == "none") 0 else throw IllegalArgumentException(
                "Unknown block type \"$name\": use ${NAMES.keys.joinToString(", ")} (or [] to load everything)"
            ))
        }
        return mask
    }

    fun describe(mask: Int): String = NAMES.filter { mask and it.value != 0 }.keys.joinToString(", ")

    private val MEDIA_EXTENSIONS = setOf(
        "mp4", "m4v", "webm", "mov", "mkv", "avi", "m3u8", "mpd", "m4s", "mp3", "m4a", "aac", "oga", "ogg", "ogv", "opus",
        "wav", "flac"
    )
    private val FONT_EXTENSIONS = setOf("woff", "woff2", "ttf", "otf", "eot")

    /**
     * Well-known ad, analytics and session-recording hosts (and their subdomains). Kept short on purpose: what
     * slows pages and spends data the most, never a site's own scripts or error reporting.
     */
    private val TRACKER_HOSTS = setOf(
        // Google ads and analytics
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "google-analytics.com", "googletagmanager.com",
        "googletagservices.com", "adservice.google.com", "app-measurement.com", "analytics.google.com",
        // social pixels
        "connect.facebook.net", "analytics.tiktok.com", "ads-twitter.com", "analytics.twitter.com", "ads.linkedin.com",
        "snap.licdn.com", "ct.pinterest.com", "sc-static.net", "tr.snapchat.com", "bat.bing.com", "clarity.ms",
        // product analytics and session recording
        "hotjar.com", "hotjar.io", "mixpanel.com", "segment.com", "segment.io", "amplitude.com", "heapanalytics.com",
        "heap.io", "fullstory.com", "mouseflow.com", "crazyegg.com", "luckyorange.com", "inspectlet.com", "kissmetrics.io",
        "statcounter.com", "histats.com", "mc.yandex.ru", "nr-data.net", "js-agent.newrelic.com", "quantserve.com",
        "quantcount.com", "scorecardresearch.com", "chartbeat.com", "chartbeat.net",
        // ad networks
        "criteo.com", "criteo.net", "taboola.com", "outbrain.com", "adnxs.com", "adsrvr.org", "rubiconproject.com",
        "pubmatic.com", "openx.net", "casalemedia.com", "amazon-adsystem.com", "moatads.com", "adroll.com",
        "smartadserver.com", "teads.tv", "zemanta.com", "media.net", "33across.com", "sharethrough.com", "bidswitch.net",
        "lijit.com", "yieldmo.com", "indexww.com", "adform.net", "serving-sys.com", "popads.net", "propellerads.com"
    )

    private fun isTracker(host: String?): Boolean {
        var h = host?.lowercase()?.trimEnd('.') ?: return false
        while (true) {
            if (h in TRACKER_HOSTS) return true
            val dot = h.indexOf('.')
            if (dot < 0 || h.indexOf('.', dot + 1) < 0) return false
            h = h.substring(dot + 1)
        }
    }

    private fun header(request: WebResourceRequest, name: String): String =
        request.requestHeaders?.entries?.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value.orEmpty()

    /** Null to load [request], or an empty answer that blocks it. Runs on WebView's network thread. */
    fun check(mask: Int, request: WebResourceRequest): WebResourceResponse? {
        if (request.isForMainFrame) return null
        val url = request.url ?: return null
        val scheme = url.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        if (mask and TRACKERS != 0 && isTracker(url.host)) return blocked()
        if (mask and (MEDIA or FONTS or IMAGES) == 0) return null
        val ext = url.lastPathSegment?.substringAfterLast('.', "")?.lowercase().orEmpty()
        val accept = header(request, "Accept").lowercase()
        if (mask and MEDIA != 0 && (ext in MEDIA_EXTENSIONS || accept.startsWith("video/") || accept.startsWith("audio/"))) return blocked()
        if (mask and FONTS != 0 && (ext in FONT_EXTENSIONS || accept.startsWith("font/") || accept.contains("application/font"))) return blocked()
        // blockNetworkImage covers <img> and CSS images; this also stops image fetches made by scripts
        if (mask and IMAGES != 0 && accept.startsWith("image/")) return blocked()
        return null
    }

    private fun blocked() = WebResourceResponse(
        "text/plain", "utf-8", 204, "Blocked by Kirino", mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(ByteArray(0))
    )
}
