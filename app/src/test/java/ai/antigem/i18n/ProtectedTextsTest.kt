package ai.antigem.i18n

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A screen where the user allows or refuses something must say the same thing in every language: LanguageManager
 * ignores a language's text for every key in [ProtectedTexts.KEYS]. This checks that every literal L.* text passed
 * to UserConfirm.ask is in that set (a downloaded language could otherwise relabel the question while the button
 * stays English).
 */
class ProtectedTextsTest {
    @Test
    fun everyLiteralTextOfAUserConfirmIsProtected() {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).firstOrNull { it.isDirectory }
            ?: error("source tree not found from ${File(".").absolutePath}")
        val call = Regex("""UserConfirm\.ask\s*\(""")
        val reference = Regex("""\bL\.[A-Za-z0-9_.]+""")
        val used = sortedSetOf<String>()
        var calls = 0
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val code = file.readText()
            for (m in call.findAll(code)) {
                calls++
                val args = code.substring(m.range.last + 1, closingParen(code, m.range.last))
                for (ref in reference.findAll(args)) {
                    // L.x.y(...) is a formatted text, not a key of its own
                    if (args.substring(ref.range.last + 1).trimStart().startsWith("(")) continue
                    used += ref.value.removePrefix("L.")
                }
            }
        }
        assertTrue("no UserConfirm.ask call found", calls > 0)
        val unprotected = used.filterNot { it in ProtectedTexts.KEYS }
        assertTrue("these UserConfirm.ask texts are not in ProtectedTexts.KEYS: $unprotected", unprotected.isEmpty())
    }

    /** The index of the ")" that closes the "(" at [open], skipping quoted strings. */
    private fun closingParen(text: String, open: Int): Int {
        var depth = 0
        var quote: Char? = null
        var i = open
        while (i < text.length) {
            val c = text[i]
            if (quote != null) {
                if (c == '\\') i++ else if (c == quote) quote = null
            } else when (c) {
                '"', '\'' -> quote = c
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
            i++
        }
        return text.length
    }
}
