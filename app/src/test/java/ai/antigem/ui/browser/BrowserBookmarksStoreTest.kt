package ai.antigem.ui.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserBookmarksStoreTest {
    @Test fun deduplicatesOriginsAndMovesUpdatedBookmarkFirst() {
        val first = upsertBookmark(emptyList(), "old", " https://example.org/ ", 1)
        val second = upsertBookmark(first, "path", "https://example.org/path/", 2)
        val updated = upsertBookmark(second, "new", "https://example.org", 3)
        assertEquals(listOf("new", "path"), updated.map { it.title })
        assertEquals(first.single().id, updated.first().id)
        assertEquals(3L, updated.first().createdAt)
        assertEquals("https://example.org/path/", updated.last().url)
        assertEquals("https://example.org/?q=/", normalizeBookmarkUrl(" https://example.org/?q=/ "))
    }

    @Test fun capsBookmarksAndRoundTripsJson() {
        val old = (200 downTo 1).map { BrowserBookmark("$it", "Title", "https://example.org/$it", it.toLong()) }
        val result = upsertBookmark(old, "☀ \"new\"", "https://example.org/new", 201)
        assertEquals(200, result.size)
        assertEquals("2", result.last().id)
        assertEquals(result, parseBookmarks(serializeBookmarks(result)))
        assertTrue(parseBookmarks(null).isEmpty())
        assertTrue(parseBookmarks("{").isEmpty())
    }

    @Test fun retainsActiveTabEvenBeyondLimitAndSkipsBlankPages() {
        val blank = PersistedBrowserTab("blank", "  ", "", false)
        val pages = (1..22).map { PersistedBrowserTab("$it", "https://example.org/$it", "Page $it", it % 2 == 0) }
        val raw = serializeTabState(PersistedTabState(
            listOf(blank, blank.copy(id = "home", url = "about:blank")) + pages, "22"
        ))
        assertFalse(raw.contains("about:blank"))
        val restored = parseTabState(raw)
        assertEquals(pages.take(19) + pages.last(), restored.tabs)
        assertEquals("22", restored.activeTabId)
        assertEquals(PersistedTabState(emptyList(), null), parseTabState("broken"))
        assertEquals(PersistedTabState(emptyList(), null), parseTabState(serializeTabState(PersistedTabState(listOf(blank), "blank"))))
    }

    @Test fun prefersEncodedThenQuotedNamesAndFallsBackToUrlOrMime() {
        val url = "https://example.org/a/b%20c.pdf?file=ignored"
        assertEquals("café +.pdf", inferDownloadFileName(url,
            "attachment; filename=\"fallback.pdf\"; filename*=UTF-8''caf%C3%A9%20+.pdf", null))
        assertEquals("a b.pdf", inferDownloadFileName(url, "attachment; filename=\"a b.pdf\"", null))
        assertEquals("b c.pdf", inferDownloadFileName(url, null, null))
        assertEquals("download.pdf", inferDownloadFileName("https://example.org/", null, "application/pdf"))
        assertEquals("download", inferDownloadFileName("blob:opaque", null, "unknown/type"))
    }

    @Test fun stripsTraversalFromHeaderAndUrl() {
        val names = listOf(
            inferDownloadFileName("", "attachment; filename=\"../../dir\\file.txt\"", null),
            inferDownloadFileName("https://example.org/%2E%2E%2Ffile.txt", null, null)
        )
        for (name in names) {
            assertTrue(name.endsWith("file.txt"))
            assertFalse(name.contains("..") || name.contains('/') || name.contains('\\'))
        }
    }
}
