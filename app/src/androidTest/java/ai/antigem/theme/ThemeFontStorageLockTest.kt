package ai.antigem.theme

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ThemeFontStorageLockTest {
    @Test
    fun directFontImportWaitsOnSharedFontStorageLock() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = findSystemFont()
        val extension = if (source.name.endsWith(".otf", ignoreCase = true)) "otf" else "ttf"
        val picked = File(context.cacheDir, "font_import_lock_test_${UUID.randomUUID()}.$extension")
        var createdId: String? = null
        try {
            source.copyTo(picked, overwrite = true)
            val result = whileHoldingFontStorageLock {
                ThemeFontImport.import(context, Uri.fromFile(picked))
            }
            assertTrue("direct font import failed: $result", result is ThemeFontImport.Result.Success)
            createdId = (result as ThemeFontImport.Result.Success).id
        } finally {
            picked.delete()
            createdId?.let { deleteFont(context, it) }
        }
    }

    @Test
    fun bundleFontStoreWaitsOnSharedFontStorageLock() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = findSystemFont()
        val extension = if (source.name.endsWith(".otf", ignoreCase = true)) "otf" else "ttf"
        val staged = File(context.cacheDir, "bundle_font_lock_test_${UUID.randomUUID()}.$extension")
        var createdId: String? = null
        try {
            source.copyTo(staged, overwrite = true)
            val (id, file) = whileHoldingFontStorageLock {
                ThemeBundleAssets.storeFontAsset(context, staged, "locktest", extension, "Font lock test")
            }
            createdId = id
            assertTrue("bundled font file missing: ${file.path}", file.isFile)
        } finally {
            staged.delete()
            createdId?.let { deleteFont(context, it) }
        }
    }

    private suspend fun <T> whileHoldingFontStorageLock(block: suspend () -> T): T = coroutineScope {
        val locked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder = thread(name = "font-storage-lock-holder") {
            synchronized(ThemeFonts.fontStorageLock) {
                locked.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
        }
        assertTrue("timed out acquiring fontStorageLock", locked.await(5, TimeUnit.SECONDS))
        val job = async(Dispatchers.IO) { block() }
        try {
            // Let the operation finish its validation and attempt id allocation; a shared lock makes it wait here.
            withTimeoutOrNull(300) { job.join() }
            assertFalse("font storage operation did not wait for ThemeFonts.fontStorageLock", job.isCompleted)
            release.countDown()
            holder.join(5_000)
            job.await()
        } finally {
            release.countDown()
            holder.join(5_000)
            if (job.isActive) job.cancel()
        }
    }

    private fun findSystemFont(): File {
        val dir = File("/system/fonts")
        val preferred = listOf("Roboto-Regular.ttf", "Roboto-Regular.otf").map { File(dir, it) }
        val candidates = (preferred + dir.listFiles().orEmpty().sortedBy { it.name }).distinct()
        return candidates.firstOrNull { file ->
            file.isFile &&
                (file.name.endsWith(".ttf", ignoreCase = true) || file.name.endsWith(".otf", ignoreCase = true)) &&
                ThemeFonts.isValidFontFile(file) &&
                runCatching { Typeface.createFromFile(file) }.isSuccess
        } ?: throw AssertionError("no usable system font found in ${dir.path}")
    }

    private fun deleteFont(context: Context, id: String) {
        val dir = File(context.filesDir, ThemeFonts.FONT_DIR)
        File(dir, "$id.ttf").delete()
        File(dir, "$id.otf").delete()
    }
}
