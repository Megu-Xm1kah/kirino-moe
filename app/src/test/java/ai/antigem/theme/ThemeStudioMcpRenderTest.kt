package ai.antigem.theme

import java.io.File
import org.json.JSONObject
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

    private fun targets(json: String) = parseRenderTargets(JSONObject(json)).map { it.id }

    private fun rejects(block: () -> Unit) {
        assertTrue(runCatching(block).exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun selectorsAndAliases() {
        assertEquals(listOf("chat"), targets("{}"))
        assertEquals(listOf("terminal"), targets("""{"surface":"terminal"}"""))
        assertEquals(listOf("sidebar"), targets("""{"scene":"history","surface":"chat"}"""))
        assertEquals(listOf("grid"), targets("""{"scene":"grid"}"""))
        assertEquals(listOf("chat", "core", "sheet", "dialog", "settings", "sidebar"),
            targets("""{"scene":"grid","views":["global","core","sheet","dialog","settings","sidebar"]}"""))
    }

    @Test fun invalidViews() {
        for (views in listOf("[]", "[1]", """["missing"]""", "false",
            """["chat","chat","chat","chat","chat","chat","chat"]""")) {
            rejects { targets("""{"views":$views}""") }
        }
        rejects { targets("""{"scene":"unknown"}""") }
    }

    @Test fun examples() {
        assertEquals(ChatPreviewScenario.RICH, parseChatScenario(JSONObject()))
        ChatPreviewScenario.values().forEach {
            assertEquals(it, parseChatScenario(JSONObject().put("chat_example", it.name.lowercase())))
        }
        rejects { parseChatScenario(JSONObject().put("chat_example", "unknown")) }
    }

    @Test fun focusInheritanceAndBounds() {
        fun focus(json: String) = parseFocusOverride(JSONObject().put("focus_override", JSONObject(json)))
        assertNull(parseFocusOverride(JSONObject()))
        assertEquals(PreviewFocusOverride(32, 80, 2), focus("""{"radius":32,"dim":80,"tint":2}"""))
        assertEquals(PreviewFocusOverride(dim = 0), focus("""{"radius":null,"dim":0}"""))
        for (invalid in listOf("""{"radius":33}""", """{"dim":81}""", """{"tint":3}""",
            """{"radius":-1}""", """{"dim":1.5}""", """{"tint":"1"}""", """{"blur":1}""")) {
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
