package ai.antigem.data.files

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExplorerCountTest {
    @get:Rule val folder = TemporaryFolder()

    /data/user/0/kirino.moe/files/home/projects/kirino-audit-perf/app/src/test/java/ai/antigemest fun countsHiddenEntriesAndCapsAtOverflowMarker() {
        assertEquals(0, boundedChildCount(folder.root))
        val hidden = folder.newFile(".hidden")
        assertEquals(0, boundedChildCount(hidden))
        repeat(999) { folder.newFile("item$it") }
        assertEquals(1000, boundedChildCount(folder.root))
        folder.newFolder("child")
        folder.newFile("extra")
        assertEquals(1001, boundedChildCount(folder.root))
    }
}
