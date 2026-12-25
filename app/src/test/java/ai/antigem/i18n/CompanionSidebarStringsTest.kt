package ai.antigem.i18n

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The companion sheet's info sidebar keys must exist in the English source, exactly once, with text
 * that has no placeholders: the sheet shows these labels without arguments, so a `{name}` would
 * reach the user as literal braces. Their order also feeds the generated `L` table, so a duplicate
 * or missing key breaks the key fingerprint contract.
 */
class CompanionSidebarStringsTest {

    private val infoKeys = listOf(
        "infoToggle",
        "infoIdentity",
        "infoWorkspace",
        "infoRuntime",
        "infoMemory",
        "infoScreen",
        "infoProject",
        "infoAgents",
        "infoWorkers",
        "infoApprovals",
        "infoQuestions",
        "infoPreferences",
        "infoRelationships",
        "infoOngoing",
        "infoEpisodes",
        "infoUnknown",
        "infoEmptyRuntime",
        "infoNoMemory",
        "infoHarness",
        "infoModel",
        "infoEffort",
        "infoSession",
        "infoActive",
        "infoInactive",
        "infoNewSession",
    )

    private fun englishJson(): File =
        listOf(File("src/main/assets/i18n/en.json"), File("app/src/main/assets/i18n/en.json"))
            .firstOrNull { it.isFile }
            ?: error("en.json not found from ${File(".").absolutePath}")

    private fun strings(): JsonObject {
        val file = englishJson()
        val root = Json.parseToJsonElement(file.readText()).jsonObject
        assertEquals("antigem-language", root.getValue("format").jsonPrimitive.content)
        assertEquals("1", root.getValue("format_version").jsonPrimitive.content)
        assertEquals("en", root.getValue("code").jsonPrimitive.content)
        return root.getValue("strings").jsonObject
    }

    @Test
    fun everySidebarTextExistsExactlyOnceWithPlainText() {
        val file = englishJson()
        val raw = file.readText()
        val strings = strings()
        for (name in infoKeys) {
            val key = "settings.companionSheet.$name"
            val value = strings[key] ?: error("missing en.json key $key")
            assertTrue("$key must be text", value !is JsonObject)
            val text = value.jsonPrimitive.content
            assertTrue("$key must not be blank", text.isNotBlank())
            assertTrue("$key must not hold a placeholder: $text", !text.contains("{") && !text.contains("}"))
            val lineOccurrences = raw.lineSequence().count { it.trimStart().startsWith("\"$key\"") }
            assertEquals("$key must appear exactly once in en.json", 1, lineOccurrences)
        }
    }

    @Test
    fun sidebarKeysFollowTheGeneratedKeyRules() {
        val strings = strings()
        val segment = Regex("[a-z][A-Za-z0-9]*")
        val keywords = setOf(
            "as", "break", "class", "continue", "do", "else", "false", "for", "fun", "if", "in",
            "interface", "is", "null", "object", "package", "return", "super", "this", "throw",
            "true", "try", "typealias", "typeof", "val", "var", "when", "while"
        )
        for (name in infoKeys) {
            val key = "settings.companionSheet.$name"
            val parts = key.split('.')
            assertTrue("$key needs an area and a name", parts.size >= 2)
            for (part in parts) {
                assertTrue("$key has an invalid segment \"$part\"", segment.matches(part))
                assertTrue("$key uses the reserved word \"$part\"", part !in keywords)
            }
            assertTrue("$key must be defined in en.json", strings.containsKey(key))
        }
    }
}
