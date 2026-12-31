package ai.antigem.ui.ide

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import ai.antigem.data.nativecore.NativeHighlight
import java.util.regex.Pattern

/** The IDE's syntax colors for one window color snapshot. */
class CodeSyntaxColors(colors: ai.antigem.theme.ThemeColors) {
    val Keyword: Color = colors.syntaxKeyword
    val ControlKeyword: Color = colors.syntaxControl
    val Type: Color = colors.syntaxType
    val Function: Color = colors.syntaxFunction
    val String: Color = colors.syntaxString
    val Number: Color = colors.syntaxNumber
    val Comment: Color = androidx.compose.ui.graphics.lerp(colors.syntaxComment, colors.editorText, 0.10f)
    val Tag: Color = colors.syntaxTag
    val Attribute: Color = colors.syntaxAttribute
    val Property: Color = colors.syntaxAttribute
    val NumberLiteral: Color = colors.syntaxNumber
    val Default: Color = colors.editorText
}

class CodeSyntaxVisualTransformation(
    private val fileName: String,
    private val colors: CodeSyntaxColors
) : VisualTransformation {

    constructor(fileName: String, colors: ai.antigem.theme.ThemeColors) : this(fileName, CodeSyntaxColors(colors))

    private var lastRawText: String? = null
    private var lastTransformed: AnnotatedString? = null
    private var lastColors: CodeSyntaxColors? = null

    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        val cached = lastTransformed
        val highlighted = if (lastRawText == raw && lastColors === colors && cached != null) {
            cached
        } else {
            val ext = fileName.substringAfterLast('.', "").lowercase()
            // the Rust core keeps this file's line states between edits; the Kotlin highlighter is the fallback
            val result = highlightCodeNative(fileName, raw, ext, colors) ?: highlightCode(raw, ext, colors)
            lastRawText = raw
            lastColors = colors
            lastTransformed = result
            result
        }
        return TransformedText(highlighted, OffsetMapping.Identity)
    }

    companion object {

        private val KEYWORDS = setOf(
            // Go, Python, JS, TS, Kotlin, Java, C, C++, Rust, Shell
            "package", "import", "func", "def", "class", "struct", "interface", "type",
            "val", "var", "const", "let", "function", "fn", "pub", "mut", "impl", "trait",
            "enum", "union", "typedef", "namespace", "using", "template", "typename",
            "public", "private", "protected", "override", "abstract", "sealed", "virtual",
            "static", "final", "volatile", "transient", "synchronized", "native", "extern",
            "inline", "constexpr", "explicit", "friend", "operator", "alias", "as"
        )

        private val CONTROL_KEYWORDS = setOf(
            "if", "else", "for", "while", "do", "switch", "case", "default", "break",
            "continue", "return", "goto", "yield", "await", "async", "defer", "go",
            "try", "catch", "finally", "throw", "throws", "raise", "except", "with",
            "select", "range", "in", "is", "not", "and", "or"
        )

        private val TYPES = setOf(
            "int", "int8", "int16", "int32", "int64",
            "uint", "uint8", "uint16", "uint32", "uint64", "uintptr",
            "float", "float32", "float64", "double", "real",
            "bool", "boolean", "string", "rune", "byte", "char", "short", "long", "void",
            "any", "object", "nil", "null", "none", "true", "false", "self", "this", "super",
            "True", "False", "None"
        )

        // Precompiled Regex Patterns
        private val SINGLE_LINE_COMMENT = Pattern.compile("(//.*|#.*)")
        private val MULTI_LINE_COMMENT = Pattern.compile("/\\*[\\s\\S]*?\\*/")
        private val DOUBLE_QUOTE_STRING = Pattern.compile("\"([^\"\\\\]|\\\\.)*\"")
        private val SINGLE_QUOTE_STRING = Pattern.compile("'([^'\\\\]|\\\\.)*'")
        private val BACKTICK_STRING = Pattern.compile("`([^`\\\\]|\\\\.)*`")
        private val NUMBER_PATTERN = Pattern.compile("\\b(0x[0-9a-fA-F]+|\\d+(\\.\\d+)?)\\b")
        private val WORD_PATTERN = Pattern.compile("\\b[a-zA-Z_][a-zA-Z0-9_]*\\b")
        private val FUNC_CALL_PATTERN = Pattern.compile("\\b([a-zA-Z_][a-zA-Z0-9_]*)\\s*(?=\\()")
        private val HTML_TAG_PATTERN = Pattern.compile("</?[a-zA-Z0-9:-]+(\\s+[^>]*)?/?>")
        private val JSON_KEY_PATTERN = Pattern.compile("\"([^\"\\\\]|\\\\.)*\"(?=\\s*:)")

        fun highlightCode(code: String, ext: String, colors: CodeSyntaxColors): AnnotatedString {
            return buildAnnotatedString {
                append(code)

                // 1. Strings
                highlightMatches(DOUBLE_QUOTE_STRING.matcher(code), SpanStyle(color = colors.String))
                highlightMatches(SINGLE_QUOTE_STRING.matcher(code), SpanStyle(color = colors.String))
                highlightMatches(BACKTICK_STRING.matcher(code), SpanStyle(color = colors.String))

                // Special handling for HTML / XML / SVG
                if (ext in listOf("html", "xml", "svg", "jsx", "tsx")) {
                    highlightMatches(HTML_TAG_PATTERN.matcher(code), SpanStyle(color = colors.Tag))
                }

                // Special handling for JSON
                if (ext == "json") {
                    highlightMatches(JSON_KEY_PATTERN.matcher(code), SpanStyle(color = colors.Property))
                }

                // 2. Numbers
                highlightMatches(NUMBER_PATTERN.matcher(code), SpanStyle(color = colors.Number))

                // 3. Identifiers & Keywords
                val wordMatcher = WORD_PATTERN.matcher(code)
                while (wordMatcher.find()) {
                    val word = wordMatcher.group()
                    val start = wordMatcher.start()
                    val end = wordMatcher.end()

                    when {
                        CONTROL_KEYWORDS.contains(word) -> {
                            addStyle(SpanStyle(color = colors.ControlKeyword, fontWeight = FontWeight.Bold), start, end)
                        }
                        KEYWORDS.contains(word) -> {
                            addStyle(SpanStyle(color = colors.Keyword, fontWeight = FontWeight.Bold), start, end)
                        }
                        TYPES.contains(word) -> {
                            addStyle(SpanStyle(color = colors.Type), start, end)
                        }
                    }
                }

                // 4. Function Calls
                val funcMatcher = FUNC_CALL_PATTERN.matcher(code)
                while (funcMatcher.find()) {
                    val name = funcMatcher.group(1) ?: continue
                    val start = funcMatcher.start(1)
                    val end = funcMatcher.end(1)
                    if (!KEYWORDS.contains(name) && !CONTROL_KEYWORDS.contains(name)) {
                        addStyle(SpanStyle(color = colors.Function), start, end)
                    }
                }

                // 5. Comments (Applied LAST so comments override strings/keywords inside them)
                highlightMatches(SINGLE_LINE_COMMENT.matcher(code), SpanStyle(color = colors.Comment))
                highlightMatches(MULTI_LINE_COMMENT.matcher(code), SpanStyle(color = colors.Comment))
            }
        }

        /**
         * The Rust core's spans as Compose styles, in the same order as [highlightCode], or null when the native
         * library is missing (32-bit phones, host tests) or returns an invalid payload. Spans are UTF-16 ranges,
         * exactly like Kotlin string indices.
         */
        private fun highlightCodeNative(fileKey: String, code: String, ext: String, colors: CodeSyntaxColors): AnnotatedString? {
            val spans = NativeHighlight.spans(fileKey, code, ext) ?: return null
            return buildAnnotatedString {
                append(code)
                for (span in spans) {
                    if (span.start < 0 || span.end > code.length || span.start >= span.end) continue
                    val style = when (span.kind) {
                        NativeHighlight.STRING -> SpanStyle(color = colors.String)
                        NativeHighlight.TAG -> SpanStyle(color = colors.Tag)
                        NativeHighlight.PROPERTY -> SpanStyle(color = colors.Property)
                        NativeHighlight.NUMBER -> SpanStyle(color = colors.Number)
                        NativeHighlight.CONTROL_KEYWORD -> SpanStyle(color = colors.ControlKeyword, fontWeight = FontWeight.Bold)
                        NativeHighlight.KEYWORD -> SpanStyle(color = colors.Keyword, fontWeight = FontWeight.Bold)
                        NativeHighlight.TYPE -> SpanStyle(color = colors.Type)
                        NativeHighlight.FUNCTION -> SpanStyle(color = colors.Function)
                        NativeHighlight.COMMENT -> SpanStyle(color = colors.Comment)
                        else -> continue
                    }
                    addStyle(style, span.start, span.end)
                }
            }
        }

        private fun AnnotatedString.Builder.highlightMatches(matcher: java.util.regex.Matcher, style: SpanStyle) {
            while (matcher.find()) {
                addStyle(style, matcher.start(), matcher.end())
            }
        }
    }
}
