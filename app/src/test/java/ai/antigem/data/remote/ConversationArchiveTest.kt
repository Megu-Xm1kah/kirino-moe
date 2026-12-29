package ai.antigem.data.remote

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class ConversationArchiveTest {
    @Test fun cancelledReadDoesNotWriteItsChunk() {
        val output = ByteArrayOutputStream()
        var checks = 0
        try {
            ConversationArchive.copyLimited(byteArrayOf(1).inputStream(), 10L, output) {
                if (++checks == 2) throw kotlinx.coroutines.CancellationException("superseded")
            }
            org.junit.Assert.fail("Copy continued after cancellation")
        } catch (_: kotlinx.coroutines.CancellationException) {
            org.junit.Assert.assertEquals(0, output.size())
        }
    }

    @Test fun exactLimitIsAccepted() {
        val data = ByteArray(9)
        assertArrayEquals(data, ConversationArchive.read(data.inputStream(), 9))
    }

    @Test(expected = IOException::class)
    fun extraByteIsRejected() {
        ConversationArchive.read(ByteArray(10).inputStream(), 9)
    }

    @Test(expected = IOException::class)
    fun compressedManifestIsLimitedAfterInflation() {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use {
            it.putNextEntry(ZipEntry("manifest.json"))
            it.write(ByteArray(1024 * 1024 + 1))
        }
            ConversationArchive.title(bytes.toByteArray().inputStream())
    }
}
