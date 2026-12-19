package ai.antigem.data.core

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** SavedCommand validation, tags, scopes and the JSON codec, without Android's SharedPreferences. */
class CoreCommandsStoreTest {

    private fun cmd(
        id: String = "id-1",
        label: String = "Deploy",
        command: String = "sail flex",
        scope: CommandScope = CommandScope.PHONE,
        tag: String? = null,
        path: String? = null
    ) = SavedCommand(id, label, command, scope, tag, path)

    // ---------------------------------------------------------------- tags and scopes

    @Test
    fun tagsAreTrimmedLowercasedAndJoined() {
        assertEquals("sail", normalizeCommandTag("  Sail "))
        assertEquals("dev-ops", normalizeCommandTag("Dev Ops"))
        assertEquals("a-b", normalizeCommandTag("A -- B"))
        assertEquals("keep_this", normalizeCommandTag("keep_this"))
        assertEquals(MAX_COMMAND_TAG, normalizeCommandTag("x".repeat(40))!!.length)
        assertNull(normalizeCommandTag(null))
        assertNull(normalizeCommandTag("   "))
        assertNull(normalizeCommandTag("---"))
    }

    @Test
    fun scopesParseLeniently() {
        assertEquals(CommandScope.LAB, parseCommandScope("lab"))
        assertEquals(CommandScope.BOTH, parseCommandScope(" Both "))
        assertEquals(CommandScope.PHONE, parseCommandScope("phone"))
        assertEquals(CommandScope.PHONE, parseCommandScope("nonsense"))
        assertEquals(CommandScope.PHONE, parseCommandScope(null))
    }

    // ---------------------------------------------------------------- validation

    @Test
    fun blankLabelOrCommandIsRejected() {
        assertNull(sanitizeCommand(cmd(label = "  ")))
        assertNull(sanitizeCommand(cmd(command = " \n ")))
        assertNull(sanitizeCommand(cmd(id = "")))
    }

    @Test
    fun fieldsAreTrimmedCappedAndTagsNormalized() {
        val clean = sanitizeCommand(
            cmd(
                label = "  Deploy  ",
                command = "  sail flex  ",
                scope = CommandScope.LAB,
                tag = " Sail ",
                path = "  ~/bin/deploy.sh  "
            )
        )!!
        assertEquals("Deploy", clean.label)
        assertEquals("sail flex", clean.command)
        assertEquals("sail", clean.tag)
        assertEquals("~/bin/deploy.sh", clean.path)
        assertEquals(MAX_COMMAND_LABEL, sanitizeCommand(cmd(label = "l".repeat(200)))!!.label.length)
        assertEquals(MAX_COMMAND_TEXT, sanitizeCommand(cmd(command = "c".repeat(5000)))!!.command.length)
        assertEquals(MAX_COMMAND_PATH, sanitizeCommand(cmd(path = "p".repeat(800)))!!.path!!.length)
        assertNull(sanitizeCommand(cmd(path = "   "))!!.path)
    }

    @Test
    fun saveGeneratesAStableIdOnlyForNewCommands() {
        val generated = sanitizeCommand(cmd(id = ""), newId = true)!!
        assertTrue(generated.id.isNotBlank())
        assertEquals(generated.id, UUID.fromString(generated.id).toString())
        // an existing id is kept
        assertEquals("keep-me", sanitizeCommand(cmd(id = "keep-me"), newId = true)!!.id)
    }

    // ---------------------------------------------------------------- the JSON codec

    @Test
    fun encodeAndDecodeRoundTrip() {
        val list = listOf(
            cmd(id = "a", tag = "sail", scope = CommandScope.BOTH),
            cmd(id = "b", command = "echo 'hi'", scope = CommandScope.LAB, path = "~/scripts/b.sh")
        )
        assertEquals(list, decodeCommands(encodeCommands(list)))
    }

    @Test
    fun corruptEntriesAreSkippedNotTheWholeList() {
        val raw = """
            [
              {"id":"good","label":"Good","command":"echo ok","scope":"lab"},
              {"id":"","label":"No id","command":"echo x"},
              {"id":"blank","label":"  ","command":"echo x"},
              {"id":"nocmd","label":"No command","command":" "},
              "not an object",
              {"id":"badscope","label":"Bad scope","command":"echo y","scope":"moon"},
              {"id":{"nested":1},"label":"Wrong type","command":"echo x"},
              {"id":"good","label":"Duplicate","command":"second"},
              {"id":"unknown","label":"Extra","command":"echo z","tag":" Dev Ops ","scope":"both","extra":true}
            ]
        """.trimIndent()
        val list = decodeCommands(raw)
        assertEquals(listOf("good", "badscope", "unknown"), list.map { it.id })
        // the first of a duplicate id wins, a bad scope falls back to phone
        assertEquals("Good", list[0].label)
        assertEquals(CommandScope.LAB, list[0].scope)
        assertEquals(CommandScope.PHONE, list[1].scope)
        // unknown fields are ignored, the tag is normalized and the scope parsed
        assertEquals("dev-ops", list[2].tag)
        assertEquals(CommandScope.BOTH, list[2].scope)
    }

    @Test
    fun invalidJsonIsAnEmptyList() {
        assertEquals(emptyList<SavedCommand>(), decodeCommands("{"))
        assertEquals(emptyList<SavedCommand>(), decodeCommands("{}"))
        assertEquals(emptyList<SavedCommand>(), decodeCommands(null))
        assertEquals(emptyList<SavedCommand>(), decodeCommands("  "))
    }

    @Test
    fun decodeCapsTheList() {
        val many = (1..MAX_SAVED_COMMANDS + 20).map { cmd(id = "id-$it", label = "c$it") }
        val decoded = decodeCommands(encodeCommands(many))
        assertEquals(MAX_SAVED_COMMANDS, decoded.size)
        assertEquals("id-1", decoded.first().id)
        assertEquals("id-$MAX_SAVED_COMMANDS", decoded.last().id)
    }
}
