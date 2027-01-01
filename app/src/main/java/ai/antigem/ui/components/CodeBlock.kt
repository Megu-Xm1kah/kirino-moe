package ai.antigem.ui.components

import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import ai.antigem.data.clipboard.SafeClipboard
import ai.antigem.ui.components.feedselect.isInFeedSelection
import ai.antigem.ui.components.feedselect.rememberFeedText
import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import ai.antigem.ui.drawer.FocusDialog as Dialog
import androidx.compose.ui.window.DialogProperties
import ai.antigem.theme.*
import kotlinx.coroutines.delay
import java.util.regex.Pattern
import ai.antigem.i18n.L

/** Theme colors used by code highlighting and diff rows, captured from the window snapshot. */
internal data class CodePalette(
    val keyword: Color,
    val type: Color,
    val string: Color,
    val number: Color,
    val comment: Color,
    val annotation: Color,
    val function: Color,
    val punctuation: Color,
    val codeText: Color,
    val addedText: Color,
    val addedBg: Color,
    val removedText: Color,
    val removedBg: Color,
    val infoText: Color,
    val infoBg: Color
) {
    companion object {
        fun of(c: ThemeColors): CodePalette = CodePalette(
            keyword = c.syntaxKeyword,
            type = c.syntaxType,
            string = c.syntaxString,
            number = c.syntaxNumber,
            comment = c.syntaxComment,
            annotation = c.syntaxAnnotation,
            function = c.syntaxFunction,
            punctuation = c.syntaxPunctuation,
            codeText = c.codeText,
            addedText = c.editorAddedText,
            addedBg = c.editorAddedBg,
            removedText = c.editorRemovedText,
            removedBg = c.editorRemovedBg,
            infoText = c.editorInfoText,
            infoBg = c.editorInfoBg
        )

        fun default(dark: Boolean): CodePalette = of(ThemeManager.colorsOf(BuiltInThemes.default(dark)))
    }
}

/** Base code text style with the theme's code font tuning applied (and the mono family kept as fallback). */
internal fun tunedCodeTextStyle(
    tuning: FontTuning?,
    family: FontFamily?,
    fontSize: TextUnit,
    lineHeight: TextUnit
): TextStyle = TextStyle(
    fontFamily = family,
    fontSize = fontSize,
    lineHeight = lineHeight
).withFontTuning(tuning, family)

/**
 * Checks whether a code block is runnable / previewable as an interactive Web/HTML/SVG Artifact.
 */
fun isPreviewableCode(code: String, language: String): Boolean {
    val lang = language.lowercase().trim()
    val trimmed = code.trim()
    // a whole page or drawing, or markup with its own script or style: always worth a preview
    val whole = trimmed.startsWith("<!DOCTYPE html", ignoreCase = true) ||
            trimmed.startsWith("<html", ignoreCase = true) ||
            trimmed.startsWith("<svg", ignoreCase = true) ||
            (trimmed.contains("<script", ignoreCase = true) && trimmed.contains("</script>", ignoreCase = true)) ||
            (trimmed.contains("<style", ignoreCase = true) && trimmed.contains("</style>", ignoreCase = true))
    if (whole) return true
    // a drawing often starts with its xml header, a comment or a doctype before the <svg> tag
    if (lang == "svg") return trimmed.contains("<svg", ignoreCase = true)
    // a short snippet (a tag or two in an explanation) and plain xml (a config, a layout) stay plain code blocks
    if (lang in listOf("html", "htm", "xhtml", "web", "webapp")) {
        return trimmed.contains("<body", ignoreCase = true) || trimmed.count { it == '\n' } + 1 >= PREVIEW_MIN_LINES
    }
    return false
}

/**
 * Builds standard responsive HTML wrapper for previewing code artifacts.
 */
/**
 * The HTML preview's WebViewClient: the page can't leave the preview by itself. Only http(s) is followed at all (no
 * intent:, app or file links), and when the page (a link or a script) wants to go to another page, [onLink] shows the
 * URL, which opens outside AntiGem only after a tap. Frames inside the page load normally.
 */
private class PreviewWebViewClient(private val onLink: (String) -> Unit) : android.webkit.WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView, request: android.webkit.WebResourceRequest): Boolean {
        val scheme = request.url.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return true
        if (request.isForMainFrame) { onLink(request.url.toString()); return true }
        return false
    }

    // all of the app's WebViews share one renderer: a death left unhandled makes Chromium kill the whole app
    override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
        ChatWebViewCache.onRendererGone(view)
        return true
    }
}

/** Asks before a preview's link opens outside AntiGem, with the full URL shown. */
@Composable
private fun PreviewLinkDialog(url: String?, onDismiss: () -> Unit) {
    if (url == null) return
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(L.components.codeBlock.openLink) },
        text = { Text(url, fontFamily = LocalMonoFontFamily.current, fontSize = 12.sp) },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                runCatching {
                    context.startActivity(
                        android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }) { Text(L.common.open) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.common.cancel) } }
    )
}

fun prepareHtmlForPreview(rawCode: String, isDark: Boolean): String {
    val trimmed = rawCode.trim()
    val isRawSvg = trimmed.startsWith("<svg", ignoreCase = true)

    if (isRawSvg) {
        val bg = if (isDark) "#1E1E2E" else "#F8FAFC"
        return """
            <!DOCTYPE html>
            <html>
            <head>
                <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=3.0, user-scalable=yes">
                <style>
                    * { box-sizing: border-box; }
                    html, body {
                        margin: 0; padding: 12px;
                        background-color: $bg;
                        display: flex; justify-content: center; align-items: center;
                        min-height: 100vh; overflow: auto;
                    }
                    svg { max-width: 100%; height: auto; display: block; }
                </style>
            </head>
            <body>
                $trimmed
            </body>
            </html>
        """.trimIndent()
    }

    // If it's already a full HTML document, ensure responsive viewport
    if (trimmed.contains("<head", ignoreCase = true)) {
        if (!trimmed.contains("viewport", ignoreCase = true)) {
            return trimmed.replace(
                Regex("<head>", RegexOption.IGNORE_CASE),
                "<head><meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0, maximum-scale=3.0, user-scalable=yes\">"
            )
        }
        return trimmed
    }

    // Wrap snippet in standard responsive container
    val bg = if (isDark) "#181825" else "#FFFFFF"
    val fg = if (isDark) "#CDD6F4" else "#1E293B"
    return """
        <!DOCTYPE html>
        <html>
        <head>
            <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=3.0, user-scalable=yes">
            <style>
                * { box-sizing: border-box; }
                body {
                    margin: 0; padding: 12px;
                    background-color: $bg;
                    color: $fg;
                    font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif;
                    overflow-x: hidden;
                }
            </style>
        </head>
        <body>
            $trimmed
        </body>
        </html>
    """.trimIndent()
}

private val plainTags = setOf("text", "txt", "plain", "plaintext", "plain-text", "log", "output")
private val diagramTags = setOf("diagram", "ascii", "ascii-art", "wireframe", "boxdrawing")

internal fun isGridDiagram(code: String, language: String): Boolean {
    val tag = language.trim().lowercase()
    if (tag in diagramTags) return true
    if (tag.isNotEmpty() && tag !in plainTags) return false
    return '\n' in code && (code.any { it in '\u2500'..'\u257f' } ||
        ("+---" in code && '|' in code))
}

internal fun isPlainBlock(code: String, language: String): Boolean =
    language.trim().lowercase() in plainTags || isGridDiagram(code, language)

private fun gridSymbol(c: Char) = c in '\u2190'..'\u21ff' || c in '\u2500'..'\u27bf' || c in "≡⋮…·"

// Android fallback fonts can give a box rule a different advance than a space.
// Measure a single probe paragraph and scale runs without modifying selectable text.
@Composable
private fun gridText(source: AnnotatedString, style: TextStyle, enabled: Boolean): AnnotatedString {
    if (!enabled || source.length > 60_000) return source
    val measurer = rememberTextMeasurer()
    return remember(measurer, source, style) {
        val symbols = source.text.filter(::gridSymbol).toSet()
        if (symbols.isEmpty() || symbols.size > 128) return@remember source
        val probe = "M\n" + symbols.joinToString("\n")
        val layout = measurer.measure(probe, style = style, softWrap = false)
        val cell = layout.getLineRight(0) - layout.getLineLeft(0)
        val scales = symbols.mapIndexed { index, c ->
            val width = layout.getLineRight(index + 1) - layout.getLineLeft(index + 1)
            c to if (width > 0f && cell > 0f) cell / width else 1f
        }.toMap()
        val result = AnnotatedString.Builder(source.text)
        var start = 0
        while (start < source.length) {
            val scale = scales[source[start]]
            var end = start + 1
            while (end < source.length && source[end] == source[start]) end++
            if (scale != null && scale != 1f && source.text.getOrNull(end) != '\uFE0F') {
                result.addStyle(SpanStyle(textGeometricTransform = TextGeometricTransform(scaleX = scale)), start, end)
            }
            start = end
        }
        result.toAnnotatedString()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun CodeBlock(
    code: String,
    language: String = "",
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val windowColors = LocalWindowColors.current
    val hasComponentStyle = LocalWindowTheme.current.appearance?.componentOverride("code") != null
    val codeTuning = LocalWindowTheme.current.appearance?.typography?.get("code")
    val monoFontFamily = LocalMonoFontFamily.current
    val diagram = remember(code, language) { isGridDiagram(code, language) }
    fun blockStyle(height: Int): TextStyle = if (diagram) TextStyle(
        fontFamily = FontFamily.Monospace, fontSize = 12.5.sp, lineHeight = height.sp,
        fontFeatureSettings = "'liga' 0, 'kern' 0", letterSpacing = 0.sp,
        textDirection = TextDirection.Ltr, color = windowColors.codeText
    ) else tunedCodeTextStyle(codeTuning, monoFontFamily, 12.5.sp, height.sp).copy(color = windowColors.codeText)
    val inlineCodeStyle = blockStyle(19)
    val palette = remember(windowColors) { CodePalette.of(windowColors) }
    var isCopied by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableStateOf(0) } // 0 = Code, 1 = Preview
    var reloadKey by remember { mutableStateOf(0) }
    var isFullscreen by remember { mutableStateOf(false) }

    val codeKey = remember(code, language) {
        "${code.hashCode()}_${language}"
    }
    var isExpanded by remember(codeKey) {
        mutableStateOf(CodeBlockExpansionCache.isExpanded(codeKey, default = diagram && code.length <= 16000 && code.count { it == '\n' } < 80))
    }
    val toggleExpand = {
        val next = !isExpanded
        isExpanded = next
        CodeBlockExpansionCache.setExpanded(codeKey, next)
    }

    // a very long block is highlighted off the main thread (shown plain for a moment) so it never stalls scrolling
    var cachedCode by remember(code, language, palette) {
        mutableStateOf(
            CodeBlockCache.getIfPresent(code, language, palette)
                ?: if (code.length <= CodeBlockCache.ASYNC_HIGHLIGHT_CHARS) CodeBlockCache.getOrCompute(code, language, palette)
                else CodeBlockCache.plain(code)
        )
    }
    if (code.length > CodeBlockCache.ASYNC_HIGHLIGHT_CHARS) {
        LaunchedEffect(code, language, palette) {
            if (CodeBlockCache.getIfPresent(code, language, palette) !== cachedCode) {
                cachedCode = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    CodeBlockCache.getOrCompute(code, language, palette)
                }
            }
        }
    }
    val lineCount = cachedCode.lineCount
    val isLongCode = cachedCode.isLongCode

    val isPreviewable = remember(code, language) {
        isPreviewableCode(code, language)
    }
    val isShellCode = remember(language) {
        language.lowercase().trim() in setOf("bash", "sh", "shell", "zsh", "console", "shellsession", "terminal")
    }
    var showRunDialog by remember { mutableStateOf(false) }

    LaunchedEffect(isCopied) {
        if (isCopied) {
            delay(2500)
            isCopied = false
        }
    }



    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .then(
                if (hasComponentStyle) Modifier.componentMaterial("code", RoundedCornerShape(12.dp), windowColors.codeBg)
                else Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(windowColors.codeBg)
                    .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(12.dp))
            )
    ) {
        // Header Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (hasComponentStyle) Modifier else Modifier.background(windowColors.codeBg.copy(alpha = 0.95f)))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Language Badge + Line count
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                // TalkBack: "kotlin code, 12 lines" as a heading (not "K-O-T-L-I-N, bullet, 12 lines")
                modifier = Modifier.clearAndSetSemantics {
                    val lines = L.components.toolOutput.lineCount(lineCount)
                    contentDescription = if (language.isBlank()) "${L.common.code}, $lines" else L.components.a11y.codeBlockLabel(language, lines)
                    heading()
                }
            ) {
                Text(
                    text = language.ifEmpty { "code" }.uppercase(),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = windowColors.primary,
                    letterSpacing = 0.5.sp
                )
                if (lineCount > 1) {
                    Text(
                        text = "•  " + L.components.toolOutput.lineCount(lineCount),
                        fontSize = 10.5.sp,
                        color = palette.codeText.copy(alpha = 0.5f)
                    )
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            // Code / Preview switch, when previewable
            if (isPreviewable) {
                IconButton(
                    onClick = { selectedTab = if (selectedTab == 1) 0 else 1 },
                    modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(28.dp)
                ) {
                    // one button that shows where a tap goes: the eye opens the preview, </> goes back to the code
                    Icon(
                        imageVector = if (selectedTab == 1) Icons.Outlined.Code else Icons.Outlined.Visibility,
                        contentDescription = if (selectedTab == 1) L.components.codeBlock.showCode else L.components.codeBlock.showPreview,
                        tint = if (selectedTab == 1) windowColors.primary else palette.codeText.copy(alpha = 0.7f),
                        modifier = Modifier.size(15.dp)
                    )
                }

                Spacer(modifier = Modifier.width(6.dp))

                // In Preview Mode: Reload button
                if (selectedTab == 1) {
                    IconButton(
                        onClick = { reloadKey++ },
                        modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = L.components.codeBlock.reloadPreview,
                            tint = palette.codeText.copy(alpha = 0.7f),
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }

            // Fullscreen Button (always present for all code blocks and preview modes)
            IconButton(
                onClick = { isFullscreen = true },
                modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(28.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.OpenInFull,
                    contentDescription = L.components.codeBlock.fullscreen,
                    tint = palette.codeText.copy(alpha = 0.7f),
                    modifier = Modifier.size(14.dp)
                )
            }

            // Expand / Collapse toggle for long code
            if (isLongCode && selectedTab == 0) {
                IconButton(
                    onClick = { toggleExpand() },
                    modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(28.dp)
                ) {
                    Icon(
                        imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (isExpanded) L.components.codeBlock.collapseCodeBlock else L.components.codeBlock.expandFullHeight,
                        tint = if (isExpanded) windowColors.primary else palette.codeText.copy(alpha = 0.7f),
                        modifier = Modifier.size(17.dp)
                    )
                }
            }

            // Copy Button
            IconButton(
                onClick = {
                    if (SafeClipboard.copy(context, "Copied Code", code)) {
                        isCopied = true
                        Toast.makeText(context, L.components.codeBlock.codeCopiedToClipboard, Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(28.dp)
            ) {
                if (isCopied) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = L.common.copied,
                        tint = windowColors.success,
                        modifier = Modifier.size(16.dp)
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = L.components.codeBlock.copyCode,
                        tint = palette.codeText.copy(alpha = 0.7f),
                        modifier = Modifier.size(15.dp)
                    )
                }
            }

            // Run Button (shell code only): edit the command, then run it in a terminal over the chat
            if (isShellCode) {
                IconButton(
                    onClick = { showRunDialog = true },
                    modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(28.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = L.components.codeBlock.runInTerminal,
                        tint = windowColors.primary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        HorizontalDivider(thickness = 0.7.dp, color = Color.White.copy(alpha = 0.08f))

        // Body Content
        if (selectedTab == 1 && isPreviewable) {
            // Live Interactive Preview Runner
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 220.dp, max = 450.dp)
                    .background(Color.White)
            ) {
                key(reloadKey) {
                    val previewHtml = remember(code) {
                        prepareHtmlForPreview(code, isDark = false)
                    }
                    var previewLink by remember { mutableStateOf<String?>(null) }
                    AndroidView(
                        factory = { ctx ->
                            WebView(ctx).apply {
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.loadWithOverviewMode = true
                                settings.useWideViewPort = true
                                settings.builtInZoomControls = true
                                settings.displayZoomControls = false
                                webViewClient = PreviewWebViewClient { previewLink = it }
                                loadDataWithBaseURL("https://localhost", previewHtml, "text/html", "UTF-8", null)
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                    PreviewLinkDialog(previewLink) { previewLink = null }
                }
            }
        } else {
            val displayText = gridText(if (isExpanded || !isLongCode) cachedCode.fullText else cachedCode.previewText, inlineCodeStyle, diagram)
            val horizontalScroll = rememberScrollState()
            // a ```diff block paints each line's colour across the whole row, behind the one selectable Text
            val isDiffBlock = remember(language) { language.lowercase().trim() in setOf("diff", "patch", "udiff") }
            val diffBackgrounds = remember(displayText.text, isDiffBlock, palette) {
                if (isDiffBlock) diffLineBackgrounds(displayText.text, palette) else emptyList()
            }
            var diffLayout by remember(displayText.text, isDiffBlock) { mutableStateOf<TextLayoutResult?>(null) }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (isDiffBlock) Modifier.drawBehind {
                            val layout = diffLayout ?: return@drawBehind
                            // the Text's vertical padding, so the rows line up with its lines
                            val top = 12.dp.toPx()
                            diffBackgrounds.forEachIndexed { index, background ->
                                if (background == null || index >= layout.lineCount) return@forEachIndexed
                                val lineTop = layout.getLineTop(index)
                                // the next line's top (not this line's bottom) keeps the rows contiguous
                                val lineBottom = if (index + 1 < layout.lineCount) layout.getLineTop(index + 1) else layout.getLineBottom(index)
                                drawRect(
                                    color = background,
                                    topLeft = Offset(0f, top + lineTop),
                                    size = Size(size.width, lineBottom - lineTop)
                                )
                            }
                        } else Modifier
                    )
            ) {
                val inFeed = isInFeedSelection()
                val codeFeed = rememberFeedText(0L)
                val codeText: @Composable () -> Unit = {
                    Text(
                        text = displayText,
                        style = inlineCodeStyle,
                        softWrap = false,
                        onTextLayout = {
                            if (isDiffBlock) diffLayout = it
                            codeFeed?.onTextLayout?.invoke(it)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(horizontalScroll)
                            .padding(horizontal = 14.dp, vertical = 12.dp)
                            .then(codeFeed?.modifier ?: Modifier)
                    )
                }
                if (inFeed) {
                    codeText()
                } else {
                    // Rebuilt on expand/collapse so a live selection can't point at swapped-out text
                    key(isExpanded) {
                        androidx.compose.foundation.text.selection.SelectionContainer {
                            codeText()
                        }
                    }
                }
            }

            // Subtle Expand/Collapse footer for long code blocks
            if (isLongCode) {
                HorizontalDivider(thickness = 0.5.dp, color = Color.White.copy(alpha = 0.05f))
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        // TalkBack: "Expanded" / "Collapsed"
                        .semantics { stateDescription = if (isExpanded) L.components.a11y.expanded else L.components.a11y.collapsed }
                        .clickable(role = Role.Button) { toggleExpand() },
                    color = if (hasComponentStyle) Color.Transparent else windowColors.codeBg.copy(alpha = 0.7f)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 7.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val hiddenLines = (lineCount - CODE_PREVIEW_LINES).coerceAtLeast(1)
                        val footerText = (if (isExpanded) L.components.codeBlock.collapseCodeBlock2 else L.components.codeBlock.showAllLinecountLinesHiddenlinesMore(lineCount, hiddenLines))
                            .replace("▲", "").replace("▼", "").trim()
                        Text(
                            text = footerText,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = windowColors.primary,
                            // TalkBack reads it without the ▲ / ▼ ("black down-pointing triangle")
                            modifier = Modifier.clearAndSetSemantics { contentDescription = footerText.replace("▲", "").replace("▼", "").trim() }
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(
                            imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            tint = windowColors.primary,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }
        }
    }

    // Fullscreen Code & Interactive Artifact Modal
    if (showRunDialog) {
        ChatCommandRunDialog(
            command = code.trimEnd().lines().joinToString("\n") { it.removePrefix("$ ") },
            onDismiss = { showRunDialog = false }
        )
    }

    if (isFullscreen) {
        Dialog(
            onDismissRequest = { isFullscreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding(),
                color = MaterialTheme.colorScheme.background
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    TopAppBar(
                        title = {
                            Column {
                                Text(
                                    text = if (selectedTab == 1 && isPreviewable) L.components.codeBlock.previewLanguage(language.uppercase()) else language.ifEmpty { L.common.code }.uppercase(),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (selectedTab == 1 && isPreviewable) L.components.codeBlock.interactiveArtifact else L.components.toolOutput.lineCount(lineCount),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        },
                        navigationIcon = {
                            IconButton(onClick = { isFullscreen = false }) {
                                Icon(Icons.Default.Close, contentDescription = L.common.close)
                            }
                        },
                        actions = {
                            if (isPreviewable) {
                                IconButton(
                                    onClick = { selectedTab = if (selectedTab == 1) 0 else 1 }
                                ) {
                                    // one button that shows where a tap goes: the eye opens the preview, </> goes back to the code
                                    Icon(
                                        imageVector = if (selectedTab == 1) Icons.Outlined.Code else Icons.Outlined.Visibility,
                                        contentDescription = if (selectedTab == 1) L.components.codeBlock.showCode else L.components.codeBlock.showPreview,
                                        tint = if (selectedTab == 1) windowColors.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }

                                if (selectedTab == 1) {
                                    IconButton(onClick = { reloadKey++ }) {
                                        Icon(Icons.Default.Refresh, contentDescription = L.common.reload)
                                    }
                                }
                            }

                            var modalCopied by remember { mutableStateOf(false) }
                            LaunchedEffect(modalCopied) {
                                if (modalCopied) {
                                    delay(2000)
                                    modalCopied = false
                                }
                            }

                            IconButton(
                                onClick = {
                                    if (SafeClipboard.copy(context, "Copied Code", code)) {
                                        modalCopied = true
                                        Toast.makeText(context, L.components.codeBlock.codeCopiedToClipboard, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = if (modalCopied) Icons.Default.Check else Icons.Outlined.ContentCopy,
                                    contentDescription = L.components.codeBlock.copyCode,
                                    tint = if (modalCopied) windowColors.success else MaterialTheme.colorScheme.onSurface
                                )
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surface
                        )
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    if (selectedTab == 1 && isPreviewable) {
                        // Fullscreen WebView preview
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.White)
                        ) {
                            key(reloadKey) {
                                val previewHtml = remember(code) {
                                    prepareHtmlForPreview(code, isDark = false)
                                }
                                var previewLink by remember { mutableStateOf<String?>(null) }
                                AndroidView(
                                    factory = { ctx ->
                                        WebView(ctx).apply {
                                            layoutParams = ViewGroup.LayoutParams(
                                                ViewGroup.LayoutParams.MATCH_PARENT,
                                                ViewGroup.LayoutParams.MATCH_PARENT
                                            )
                                            settings.javaScriptEnabled = true
                                            settings.domStorageEnabled = true
                                            settings.loadWithOverviewMode = true
                                            settings.useWideViewPort = true
                                            settings.builtInZoomControls = true
                                            settings.displayZoomControls = false
                                            webViewClient = PreviewWebViewClient { previewLink = it }
                                            loadDataWithBaseURL("https://localhost", previewHtml, "text/html", "UTF-8", null)
                                        }
                                    },
                                    modifier = Modifier.fillMaxSize()
                                )
                                PreviewLinkDialog(previewLink) { previewLink = null }
                            }
                        }
                    } else {
                        var wrap by remember { mutableStateOf(false) }
                        var zoom by remember { mutableStateOf(100) }
                        val base = blockStyle(20)
                        val fullscreenCodeStyle = base.copy(
                            fontSize = base.fontSize * (zoom / 100f),
                            lineHeight = base.lineHeight * (zoom / 100f)
                        )
                        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            if (!diagram) FilterChip(
                                selected = wrap, onClick = { wrap = !wrap },
                                label = { Text(if (wrap) L.components.rawPayload.wrapOn else L.components.rawPayload.wrapOff) }
                            )
                            Spacer(Modifier.weight(1f))
                            IconButton(onClick = { zoom -= 10 }, enabled = zoom > 60) { Text("A−") }
                            TextButton(onClick = { zoom = 100 }) { Text("$zoom%") }
                            IconButton(onClick = { zoom += 10 }, enabled = zoom < 200) { Text("A+") }
                        }
                        val modalVerticalScroll = rememberScrollState()
                        val modalHorizontalScroll = rememberScrollState()
                        val lineNumbersText = remember(lineCount) {
                            (1..lineCount).joinToString("\n")
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(windowColors.codeBg)
                                .verticalScroll(modalVerticalScroll)
                        ) {
                            // Wrapped visual lines do not correspond to source line numbers.
                            if (!wrap && !diagram) {
                            Text(
                                text = lineNumbersText,
                                style = fullscreenCodeStyle,
                                color = windowColors.editorMuted,
                                textAlign = TextAlign.End,
                                modifier = Modifier
                                    .padding(start = 12.dp, end = 10.dp, top = 14.dp, bottom = 14.dp)
                                    .widthIn(min = 28.dp)
                                    // line numbers: not read as "1 2 3 4 …"
                                    .clearAndSetSemantics { }
                            )

                            // Vertical divider line
                            Box(
                                modifier = Modifier
                                    .width(1.dp)
                                    .fillMaxHeight()
                                    .background(Color.White.copy(alpha = 0.08f))
                            )

                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .then(if (wrap) Modifier else Modifier.horizontalScroll(modalHorizontalScroll))
                                    .padding(horizontal = 14.dp, vertical = 14.dp)
                            ) {
                                androidx.compose.foundation.text.selection.SelectionContainer {
                                    Text(
                                        text = gridText(cachedCode.fullText, fullscreenCodeStyle, diagram),
                                        style = fullscreenCodeStyle,
                                        softWrap = wrap
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

const val CODE_PREVIEW_LINES = 12

/** A tagged html block shorter than this (and without a page's own parts) is a snippet: no Preview tab. */
const val PREVIEW_MIN_LINES = 8

data class CachedCodeBlock(
    val fullText: AnnotatedString,
    val previewText: AnnotatedString,
    val lineCount: Int,
    val isLongCode: Boolean
)

object CodeBlockCache {
    /** Blocks longer than this are highlighted off the main thread (see CodeBlock). */
    const val ASYNC_HIGHLIGHT_CHARS = 40_000

    /** Room for highlighted blocks, in estimated bytes: hundreds of normal blocks, only a few giant ones. */
    private const val MAX_BYTES = 16 * 1024 * 1024

    /** The exact code, language and window palette (not a hash: collisions never share a result). */
    private data class Key(val code: String, val language: String, val palette: CodePalette)

    private val cache = object : android.util.LruCache<Key, CachedCodeBlock>(MAX_BYTES) {
        override fun sizeOf(key: Key, value: CachedCodeBlock): Int = estimateBytes(key, value)
    }

    private fun estimateBytes(key: Key, value: CachedCodeBlock): Int {
        // the key's text, the highlighted text and its preview (2 bytes a char at most), plus each colour span
        val chars = key.code.length.toLong() + value.fullText.length + (if (value.isLongCode) value.previewText.length else 0)
        val spans = value.fullText.spanStyles.size.toLong() + (if (value.isLongCode) value.previewText.spanStyles.size else 0)
        return (chars * 2 + spans * 48 + 64).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private fun keyOf(code: String, language: String, palette: CodePalette) =
        Key(code, language.lowercase().trim(), palette)

    fun prewarm(code: String, language: String) {
        getOrCompute(code, language, CodePalette.default(true))
    }

    /** The highlighted block when it is cached, without computing it. */
    fun getIfPresent(code: String, language: String): CachedCodeBlock? =
        getIfPresent(code, language, CodePalette.default(true))

    internal fun getIfPresent(code: String, language: String, palette: CodePalette): CachedCodeBlock? =
        cache.get(keyOf(code, language, palette))

    /** [code] without colours (instant), shown while a very long block is highlighted in the background. */
    fun plain(code: String): CachedCodeBlock = split(AnnotatedString(code))

    fun getOrCompute(code: String, language: String): CachedCodeBlock =
        getOrCompute(code, language, CodePalette.default(true))

    internal fun getOrCompute(code: String, language: String, palette: CodePalette): CachedCodeBlock {
        val key = keyOf(code, language, palette)
        val hit = cache.get(key)
        if (hit != null) return hit
        val cached = split(highlightSyntax(code, key.language, palette))
        cache.put(key, cached)
        return cached
    }

    /** Drops part of the cache (Android is short of memory): [fraction] of the room is kept. */
    fun trim(fraction: Float) {
        cache.trimToSize((MAX_BYTES * fraction).toInt())
    }

    private fun split(full: AnnotatedString): CachedCodeBlock {
        val raw = full.text
        var lines = 1
        var endOfPreview = raw.length
        var i = 0
        while (i < raw.length) {
            if (raw[i] == '\n') {
                lines++
                if (lines == CODE_PREVIEW_LINES + 1) {
                    endOfPreview = i
                }
            }
            i++
        }
        val isLong = lines > CODE_PREVIEW_LINES + 4
        val preview = if (isLong) full.subSequence(0, endOfPreview) else full
        return CachedCodeBlock(full, preview, lines, isLong)
    }
}

private val COMMENT_PY_SH = Pattern.compile("#.*", Pattern.MULTILINE)
private val COMMENT_SQL = Pattern.compile("(--.*|/\\*[\\s\\S]*?\\*/)", Pattern.MULTILINE)
private val COMMENT_GENERIC = Pattern.compile("(//.*|/\\*[\\s\\S]*?\\*/|#.*)", Pattern.MULTILINE)

private val STRING_PATTERN = Pattern.compile("(\"(\\\\.|[^\"\\\\])*\"|'(\\\\.|[^'\\\\])*'|`(\\\\.|[^`\\\\])*`)")
private val NUMBER_PATTERN = Pattern.compile("\\b(0x[0-9a-fA-F]+|\\d+(\\.\\d+)?([eE][+-]?\\d+)?[fFL]?)\\b")
private val ANNOTATION_PATTERN = Pattern.compile("@[A-Za-z0-9_.]+")

private val KOTLIN_KW_PATTERN = Pattern.compile("\\b(package|import|fun|val|var|class|interface|object|enum|return|if|else|when|for|while|do|try|catch|finally|throw|override|private|public|protected|internal|abstract|data|sealed|open|const|suspend|inline|is|as|in|by|companion|lateinit|typealias|this|super|null|true|false)\\b")
private val PYTHON_KW_PATTERN = Pattern.compile("\\b(def|class|return|if|elif|else|for|while|try|except|finally|raise|import|from|as|with|lambda|async|await|yield|pass|break|continue|global|nonlocal|in|is|not|and|or|None|True|False|self|cls)\\b")
private val JS_KW_PATTERN = Pattern.compile("\\b(function|const|let|var|return|if|else|switch|case|default|for|while|do|try|catch|finally|throw|import|export|from|as|class|extends|interface|type|async|await|yield|new|this|super|null|undefined|true|false|typeof|instanceof|in|of|void)\\b")
private val SQL_KW_PATTERN = Pattern.compile("\\b(SELECT|FROM|WHERE|INSERT|INTO|UPDATE|DELETE|JOIN|LEFT|RIGHT|INNER|OUTER|FULL|ON|GROUP|BY|ORDER|HAVING|LIMIT|OFFSET|CREATE|TABLE|ALTER|DROP|INDEX|VIEW|AS|AND|OR|NOT|IN|IS|NULL|LIKE|BETWEEN|UNION|ALL|DISTINCT|COUNT|SUM|AVG|MIN|MAX|CASE|WHEN|THEN|ELSE|END)\\b", Pattern.CASE_INSENSITIVE)
private val GENERAL_KW_PATTERN = Pattern.compile("\\b(fun|val|var|class|interface|def|function|const|let|return|if|else|for|while|try|catch|finally|throw|import|package|public|private|protected|override|async|await|new|this|super|null|true|false|SELECT|FROM|WHERE)\\b")

private val TYPES_PATTERN = Pattern.compile("\\b(String|Int|Long|Float|Double|Boolean|Char|Byte|Short|List|Map|Set|Array|Any|Unit|Nothing|Throwable|Exception|Result|StateFlow|Flow|MutableStateFlow|Promise|Observable|void|int|float|double|bool|char|number|string|boolean|any|unknown|never|dict|tuple|str)\\b")
private val FUNCTION_PATTERN = Pattern.compile("\\b([a-zA-Z_][a-zA-Z0-9_]*)(?=\\s*\\()")

/**
 * The full-width row colour behind each line of a ```diff block: added, removed and hunk lines get the editor's
 * added / removed / info background (null = a plain line). The text itself keeps its colours from
 * [highlightDiffBlock]; these are drawn across the whole row, not just behind the characters.
 */
private fun diffLineBackgrounds(code: String, palette: CodePalette): List<Color?> = code.split('\n').map { line ->
    when {
        line.startsWith("+++") || line.startsWith("---") -> null
        line.startsWith("+") -> palette.addedBg
        line.startsWith("-") -> palette.removedBg
        line.startsWith("@@") -> palette.infoBg
        else -> null
    }
}

/**
 * A ```diff / ```patch block: added lines (a leading +, but not the +++ file header) on the theme's added
 * background, removed lines (a leading -, but not ---) on the removed one, and @@ hunk headers on the info one.
 * The + / - / @@ markers stay in the text.
 */
private fun highlightDiffBlock(code: String, palette: CodePalette): AnnotatedString = buildAnnotatedString {
    code.split('\n').forEachIndexed { index, line ->
        if (index > 0) append('\n')
        val start = length
        append(line)
        if (start == length) return@forEachIndexed
        val style = when {
            line.startsWith("+++") || line.startsWith("---") ->
                SpanStyle(color = palette.codeText, fontWeight = FontWeight.Bold)
            line.startsWith("+") ->
                SpanStyle(color = palette.addedText, background = palette.addedBg)
            line.startsWith("-") ->
                SpanStyle(color = palette.removedText, background = palette.removedBg)
            line.startsWith("@@") ->
                SpanStyle(color = palette.infoText, background = palette.infoBg)
            else -> SpanStyle(color = palette.codeText)
        }
        addStyle(style, start, length)
    }
}

/**
 * Fast regex-based lexical tokenizer for syntax highlighting with precompiled patterns and zero allocations.
 */
private fun highlightSyntax(code: String, lang: String, palette: CodePalette): AnnotatedString {
    if (isPlainBlock(code, lang)) return AnnotatedString(code)
    // a ```diff block: coloured like a file edit's card (added green, removed red, hunk headers blue)
    if (lang.lowercase().trim() in setOf("diff", "patch", "udiff")) {
        return highlightDiffBlock(code, palette)
    }
    val builder = AnnotatedString.Builder(code)

    data class Span(val start: Int, val end: Int, val style: SpanStyle)
    val spans = mutableListOf<Span>()

    fun addMatches(pat: Pattern, style: SpanStyle) {
        try {
            val matcher = pat.matcher(code)
            while (matcher.find()) {
                spans.add(Span(matcher.start(), matcher.end(), style))
            }
        } catch (_: Exception) {}
    }

    // 1. Comments
    val commentPat = when (lang) {
        "python", "py", "bash", "sh", "shell", "yaml", "yml", "dockerfile" -> COMMENT_PY_SH
        "sql" -> COMMENT_SQL
        else -> COMMENT_GENERIC
    }
    addMatches(commentPat, SpanStyle(color = palette.comment, fontStyle = FontStyle.Italic))

    // 2. Strings
    addMatches(STRING_PATTERN, SpanStyle(color = palette.string))

    // 3. Numbers
    addMatches(NUMBER_PATTERN, SpanStyle(color = palette.number))

    // 4. Annotations
    addMatches(ANNOTATION_PATTERN, SpanStyle(color = palette.annotation, fontWeight = FontWeight.SemiBold))

    // 5. Keywords
    val kwPat = when (lang) {
        "kotlin", "kt" -> KOTLIN_KW_PATTERN
        "python", "py" -> PYTHON_KW_PATTERN
        "javascript", "js", "typescript", "ts", "jsx", "tsx" -> JS_KW_PATTERN
        "sql" -> SQL_KW_PATTERN
        else -> GENERAL_KW_PATTERN
    }
    addMatches(kwPat, SpanStyle(color = palette.keyword, fontWeight = FontWeight.Bold))

    // 6. Types / Classes
    addMatches(TYPES_PATTERN, SpanStyle(color = palette.type, fontWeight = FontWeight.SemiBold))

    // 7. Function invocations
    try {
        val fnMatcher = FUNCTION_PATTERN.matcher(code)
        while (fnMatcher.find()) {
            spans.add(Span(fnMatcher.start(1), fnMatcher.end(1), SpanStyle(color = palette.function)))
        }
    } catch (_: Exception) {}

    // Apply default text color
    builder.addStyle(SpanStyle(color = palette.codeText), 0, code.length)

    // Apply all non-overlapping / prioritized spans
    spans.sortedWith(compareBy<Span> { it.start }.thenByDescending { it.end }).forEach { span ->
        val s = span.start.coerceIn(0, code.length)
        val e = span.end.coerceIn(0, code.length)
        if (s < e) {
            builder.addStyle(span.style, s, e)
        }
    }

    return builder.toAnnotatedString()
}
