package ai.antigem.theme

import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM-safe regression coverage for TTC bundle support and the three font references (ui/chat/mono). */
class ThemeBundleFontCompatibilityTest {
    @Test
    fun fontEntryAndAllowlistAcceptTtfOtfAndTtc() {
        for (extension in listOf("ttf", "otf", "ttc")) {
            val entry = ThemeBundleAssets.fontEntry("family", extension)
            assertEquals("assets/fonts/family.$extension", entry)
            ThemeBundleAssets.checkEntryName(entry)
        }
        assertEquals("assets/fonts/family.ttc", ThemeBundleAssets.fontEntry("family", "TTC"))
        assertThrows(ThemeBundleException::class.java) { ThemeBundleAssets.fontEntry("family", "woff") }
        assertThrows(ThemeBundleException::class.java) { ThemeBundleAssets.checkEntryName("assets/fonts/family.woff") }
        assertThrows(ThemeBundleException::class.java) { ThemeBundleAssets.checkEntryName("assets/fonts/../family.ttc") }
    }

    @Test
    fun limitsCoverThreeDistinctFontReferencesAndStayBounded() {
        assertEquals(3, ThemeBundleAssets.MAX_FONTS)
        // 3 JSON files + optional wallpaper + 3 distinct fonts (uiFont/chatFont/monoFont)
        assertTrue(ThemeBundleAssets.MAX_ENTRIES >= 7)
        val worstCaseBytes = 3L * ThemeFonts.MAX_FONT_BYTES +
            ThemeBundleAssets.MAX_WALLPAPER_BYTES +
            3L * ThemeBundleAssets.MAX_JSON_BYTES
        assertTrue(ThemeBundleAssets.MAX_ARCHIVE_BYTES >= worstCaseBytes)
        assertTrue(ThemeBundleAssets.MAX_TOTAL_BYTES >= worstCaseBytes)
        // bounded explicitly, not expanded without limit
        assertTrue(ThemeBundleAssets.MAX_ARCHIVE_BYTES <= 128L * 1024L * 1024L)
        assertTrue(ThemeBundleAssets.MAX_TOTAL_BYTES <= 128L * 1024L * 1024L)
    }

    @Test
    fun extractStagesTtcAndLegacyTtfWithTheirOriginalExtensions() = runBlocking {
        val root = Files.createTempDirectory("theme-bundle-fonts").toFile()
        try {
            val zipFile = File(root, "bundle.kirinotheme")
            val staging = File(root, "staging").apply { assertTrue(mkdirs()) }
            val ttcf = byteArrayOf(0x74, 0x74, 0x63, 0x66)
            val payloads = linkedMapOf(
                "manifest.json" to "{}".toByteArray(),
                "theme.json" to "{}".toByteArray(),
                "resolved-colors.json" to "{}".toByteArray(),
                "assets/fonts/modern.ttc" to ttcf,
                "assets/fonts/legacy.ttf" to ttcf,
                "assets/fonts/open.otf" to byteArrayOf(0x4F, 0x54, 0x54, 0x4F)
            )
            ZipOutputStream(zipFile.outputStream()).use { zip ->
                payloads.forEach { (name, data) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(data)
                    zip.closeEntry()
                }
            }

            val entries = ThemeBundleAssets.extract(zipFile, staging)
            assertEquals(payloads.keys, entries.keys)
            assertTrue(entries.values.all { it.parentFile == staging })
            for ((name, data) in payloads) {
                val staged = entries.getValue(name)
                assertEquals(data.toList(), staged.readBytes().toList())
                if (name.startsWith(ThemeBundleAssets.ENTRY_FONTS_PREFIX)) {
                    assertEquals(name.substringAfterLast('.'), staged.extension)
                }
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun uniqueFontIdAvoidsCollisionsAcrossTtfOtfAndTtc() {
        val dir = Files.createTempDirectory("theme-bundle-ids").toFile()
        try {
            assertEquals("family", ThemeBundleAssets.uniqueFontId(dir, "family"))

            File(dir, "family.ttc").writeBytes(byteArrayOf(0x74, 0x74, 0x63, 0x66))
            assertEquals("family_2", ThemeBundleAssets.uniqueFontId(dir, "family"))

            // a legacy ttcf collection stored as .ttf must reserve its id too
            File(dir, "family_2.ttf").writeBytes(byteArrayOf(0x74, 0x74, 0x63, 0x66))
            assertEquals("family_3", ThemeBundleAssets.uniqueFontId(dir, "family"))

            File(dir, "family_3.otf").writeBytes(byteArrayOf(0x4F, 0x54, 0x54, 0x4F))
            assertEquals("family_4", ThemeBundleAssets.uniqueFontId(dir, "family"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun themeBundleWiresChatFontAliasesAndPreservesTheRestOfAppearance() {
        val source = sourceFile("app/src/main/java/ai/antigem/theme/ThemeBundle.kt")
        listOf(
            "listOfNotNull(appearance.uiFont, appearance.chatFont, appearance.monoFont)",
            "listOf(\"uiFont\", \"ui_font\", \"chatFont\", \"chat_font\", \"monoFont\", \"mono_font\")",
            "chatFont = remap(appearance.chatFont)",
            "ThemeFontFiles.EXTENSIONS",
            "ThemeBundleAssets.sanitizeWallpaperBytes"
        ).forEach { expected ->
            assertTrue("missing from ThemeBundle.kt: $expected", source.contains(expected))
        }
        val remapBody = source.substringAfter("private fun remapFonts(")
            .substringBefore("private suspend fun allocateThemeId(")
        assertTrue("remap must keep appearance as a copy", remapBody.contains("appearance.copy("))
        assertFalse("remap must not rebuild ThemeAppearance and drop tuning/components", remapBody.contains("ThemeAppearance("))
        val privacyCalls = Regex("sanitizeWallpaperBytes").findAll(source).count()
        assertTrue("export and import must both keep wallpaper sanitization, found $privacyCalls", privacyCalls >= 2)
    }

    @Test
    fun themeBundleAssetsWireAllSupportedExtensions() {
        val source = sourceFile("app/src/main/java/ai/antigem/theme/ThemeBundleAssets.kt")
        listOf(
            ".(ttf|otf|ttc)",
            "name.endsWith(\".ttc\") -> ThemeFontFiles.TTC",
            "ext !in ThemeFontFiles.EXTENSIONS",
            "!ThemeFontFiles.isIdTaken(dir, id)"
        ).forEach { expected ->
            assertTrue("missing from ThemeBundleAssets.kt: $expected", source.contains(expected))
        }
    }

    private fun sourceFile(path: String): String =
        listOf(File(path), File("..", path), File("../..", path))
            .firstOrNull { it.isFile }
            ?.readText()
            ?: error("source file $path not found from ${File(".").absolutePath}")
}
