package ai.antigem.theme

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ThemeBundleExportTest {
    @Test
    fun exportTo_writesPortableArchiveWithoutChangingGlobalTheme() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ThemeManager.init(context)
        val before = Triple(ThemeManager.lightId, ThemeManager.darkId, ThemeManager.isDark)
        val theme = ThemeManager.all().first { candidate ->
            val appearance = candidate.appearance
            appearance?.uiFont?.startsWith(ThemeFonts.FONT_PREFIX) != true &&
                appearance?.monoFont?.startsWith(ThemeFonts.FONT_PREFIX) != true
        }
        val out = File(context.cacheDir, "theme_bundle_export_test_${UUID.randomUUID()}.kirinotheme")
        try {
            val result = runBlocking { ThemeBundle.exportTo(context, theme, Uri.fromFile(out)) }
            assertTrue("export failed: ${result.exceptionOrNull()}", result.isSuccess)
            assertTrue("archive was not written", out.isFile && out.length() > 0L)

            val entries = LinkedHashSet<String>()
            ZipInputStream(out.inputStream()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    entries += entry.name
                    zip.closeEntry()
                }
            }
            assertTrue(entries.contains(ThemeBundleAssets.ENTRY_MANIFEST))
            assertTrue(entries.contains(ThemeBundleAssets.ENTRY_THEME))
            assertTrue(entries.contains(ThemeBundleAssets.ENTRY_RESOLVED))
            assertEquals(before, Triple(ThemeManager.lightId, ThemeManager.darkId, ThemeManager.isDark))
        } finally {
            out.delete()
        }
    }
}
