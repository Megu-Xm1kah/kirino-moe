package ai.antigem.theme

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class ThemeStudioMcpRenderTest {
    @Test fun renderKeepsBuiltInArtAndExplicitRemoval() {
        val theme = AppTheme("starry_night", "Night", dark = true, builtIn = true,
            appearance = ThemeAppearance(chat = SurfaceStyle(wallpaper = "none")))
        val (safe, appearance) = StudioPreview.sanitizeRenderDraft(theme)
        assertEquals("art:starry_night", safe.wallpaper)
        assertEquals("art:starry_night", appearance.global?.wallpaper)
        assertEquals("art:starry_night", appearance.sidebar?.wallpaper)
        assertEquals("none", appearance.chat?.wallpaper)
    }

    @Test fun renderBlocksThemePhotosAndPersonalFallback() {
        for (wallpaper in listOf("image", null)) {
            val theme = AppTheme("custom", "Custom", dark = false, wallpaper = wallpaper)
            val (safe, appearance) = StudioPreview.sanitizeRenderDraft(theme)
            assertNull(safe.wallpaper)
            for (style in listOf(appearance.global, appearance.chat, appearance.sidebar, appearance.terminal)) {
                assertEquals("none", style?.wallpaper)
            }
        }
    }

    @Test fun surfacePhotosCannotFallBackToThemeArt() {
        val theme = AppTheme("custom", "Custom", dark = true, wallpaper = "art:starry_night",
            appearance = ThemeAppearance(global = SurfaceStyle(wallpaper = "image"),
                terminal = SurfaceStyle(wallpaper = "art:starry_night")))
        val (_, appearance) = StudioPreview.sanitizeRenderDraft(theme)
        assertEquals("none", appearance.global?.wallpaper)
        assertEquals("none", appearance.chat?.wallpaper)
        assertEquals("art:starry_night", appearance.terminal?.wallpaper)
    }

    private fun targets(args: Map<String, Any?>) = parseRenderTargets(args).map { it.id }

    private fun rejects(block: () -> Unit) {
        assertTrue(runCatching(block).exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun selectorsAndAliases() {
        assertEquals(listOf("chat"), targets(emptyMap()))
        assertEquals(listOf("terminal"), targets(mapOf("surface" to "terminal")))
        assertEquals(listOf("sidebar"), targets(mapOf("scene" to "history", "surface" to "chat")))
        assertEquals(listOf("grid"), targets(mapOf("scene" to "grid")))
        assertEquals(listOf("chat", "core", "sheet", "dialog", "settings", "sidebar"),
            targets(mapOf("scene" to "grid", "views" to listOf("global", "core", "sheet", "dialog", "settings", "sidebar"))))
    }

    @Test fun invalidViews() {
        val badViews: List<Any?> = listOf(
            emptyList<Any?>(),
            listOf(1),
            listOf("missing"),
            false,
            listOf("chat", "chat", "chat", "chat", "chat", "chat", "chat")
        )
        for (views in badViews) {
            rejects { targets(mapOf("views" to views)) }
        }
        rejects { targets(mapOf("scene" to "unknown")) }
    }

    @Test fun examples() {
        assertEquals(ChatPreviewScenario.RICH, parseChatScenario(emptyMap()))
        ChatPreviewScenario.values().forEach {
            assertEquals(it, parseChatScenario(mapOf("chat_example" to it.name.lowercase())))
        }
        rejects { parseChatScenario(mapOf("chat_example" to "unknown")) }
    }

    @Test fun focusInheritanceAndBounds() {
        fun focus(map: Map<String, Any?>) = parseFocusOverride(mapOf("focus_override" to map))
        assertNull(parseFocusOverride(emptyMap()))
        assertEquals(PreviewFocusOverride(32, 80, 2), focus(mapOf("radius" to 32, "dim" to 80, "tint" to 2)))
        assertEquals(PreviewFocusOverride(dim = 0), focus(mapOf("radius" to null, "dim" to 0)))
        for (invalid in listOf(
            mapOf("radius" to 33),
            mapOf("dim" to 81),
            mapOf("tint" to 3),
            mapOf("radius" to -1),
            mapOf("dim" to 1.5),
            mapOf("tint" to "1"),
            mapOf("blur" to 1)
        )) {
            rejects { focus(invalid) }
        }
    }

    @Test fun renderBranchExcludesDialog() {
        val path = "src/main/java/ai/antigem/theme/StudioPreview.kt"
        val source = listOf(File(path), File("app/$path")).first { it.isFile }.readText()
        assertTrue(source.contains("if (draft.render) Capture(draft) else Interactive(draft)"))
        val interactive = source.indexOf("private fun Interactive(")
        assertTrue(interactive > 0)
        assertFalse(source.take(interactive).contains("FocusDialog("))
        assertTrue(source.drop(interactive).contains("FocusDialog("))
        assertFalse(source.contains("drawLayer("))
    }
}
