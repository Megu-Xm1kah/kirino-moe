package ai.antigem.ui.components

import ai.antigem.data.files.FileKind
import ai.antigem.data.files.IncomingItem
import ai.antigem.ui.chat.decodeChatFilePath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FileTapTest {
    @Test fun markdownKeepsTheWholeDestination() {
        val link = """[config](My Folder/a+b (copy)\(2\).jsonc#L2)"""
        val matcher = INLINE_MARKDOWN_PATTERN.matcher("$link [next](src/main.kt)")
        assertTrue(matcher.find())
        assertEquals(link, matcher.group(1))
        assertEquals("My Folder/a+b (copy)(2).jsonc", decodeChatFilePath(matcher.group(3)!!))
        assertTrue(matcher.find())
        assertEquals("src/main.kt", matcher.group(3))
    }

    @Test fun bareUriPreservesEncodedHashAndPlus() {
        val uri = "file:///dir/a+b%20(1)%23%2B.jsonc#L3"
        assertTrue(INLINE_MARKDOWN_PATTERN.matcher(uri).matches())
        assertEquals("/dir/a+b (1)#+.jsonc", decodeChatFilePath(uri))
        assertEquals("a #100%.txt", decodeChatFilePath("""a\ \#100%.txt"""))
    }

    @Test fun genericProviderMimeUsesTheConfigName() {
        fun kind(name: String) = IncomingItem(null, name, "application/octet-stream", 42L).kind
        for (name in listOf("settings.JSONC", "a.json5", "a.toml", "a.yaml", "a.ini")) {
            assertTrue(name, kind(name).isTextual)
        }
        assertEquals(FileKind.BINARY, kind("settings.jsonc.bin"))
    }
}
