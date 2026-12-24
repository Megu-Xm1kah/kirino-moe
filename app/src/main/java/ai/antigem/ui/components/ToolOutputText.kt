package ai.antigem.ui.components

import ai.antigem.domain.model.ToolCall
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The result text of an opened tool card: an edit's diff (line numbers, added lines green, removed lines red, long
 * unchanged stretches folded), a read's line numbers as a gutter, a long result folded to its start (a failed command
 * to its end, where the error is) until "Show all", and the way to the whole output.
 *
 * A long output shows only its start here (laying out all of it would stall the chat); the whole of it opens in a
 * viewer that only draws the lines on screen ([onOpenFullOutput]). Its own composable, drawn into the card's column:
 * opening or folding the lines redraws only this, not the whole card.
 */
@Composable
internal fun ToolOutputText(
    toolCall: ToolCall,
    shownText: String,
    isEditFile: Boolean,
    isViewFile: Boolean,
    isFailed: Boolean,
    onOpenFullOutput: () -> Unit
) {
    val windowColors = LocalWindowColors.current
    val diffColors = DiffColors(
        addedText = windowColors.editorAddedText,
        addedBg = windowColors.editorAddedBg,
        removedText = windowColors.editorRemovedText,
        removedBg = windowColors.editorRemovedBg,
        hunk = windowColors.primary
    )
    val diff = remember(shownText, isEditFile) {
        if (isEditFile && looksLikeUnifiedDiff(shownText)) {
            diffView(shownText) { n -> L.components.agentToolCallCard.unchangedLines(n) }
        } else null
    }
    val preview = remember(shownText, diff) { toolOutputPreview(diff?.text ?: shownText) }
    // a long result shows its start (a failed command its end, where the error is) until "Show all"
    val foldAt = if (diff != null) CARD_FOLD_DIFF_LINES else CARD_FOLD_LINES
    val canFold = preview.shownLines > foldAt + 3
    val fromEnd = isFailed && diff == null
    val linesOpen = ToolCallExpansionCache.isPartOpen(toolCall, "lines")
    val folded = canFold && !linesOpen
    val visible = remember(preview, folded, fromEnd, foldAt, shownText) {
        when {
            !folded -> preview.text
            // the real end of the output (the preview keeps only its start): read from its last characters only, with
            // long lines shortened as in the preview
            fromEnd && preview.shortened -> toolOutputPreview(tailLines(shownText.takeLast(FAILED_TAIL_CHARS), foldAt)).text
            fromEnd -> tailLines(preview.text, foldAt)
            else -> headLines(preview.text, foldAt)
        }
    }
    // a file read: its line numbers as a gutter
    val firstNumber = toolCall.firstLine?.takeIf { isViewFile && diff == null }
        ?.let { it + if (folded && fromEnd) preview.totalLines - foldAt else 0 }
    val shownOutput = remember(visible, diff, firstNumber, diffColors.addedText, diffColors.addedBg, diffColors.removedText, diffColors.removedBg, diffColors.hunk) {
        when {
            diff != null -> highlightDiffView(visible, diff, diffColors)
            firstNumber != null -> {
                val (text, gutter) = numberLines(visible, firstNumber)
                buildAnnotatedString {
                    append(text)
                    var at = 0
                    while (at < text.length) {
                        addStyle(SpanStyle(color = Color.Gray), at, minOf(at + gutter, text.length))
                        val next = text.indexOf('\n', at)
                        if (next < 0) break
                        at = next + 1
                    }
                }
            }
            else -> AnnotatedString(visible)
        }
    }
    // the chat's text selection: the output is the card's second text; its line numbers (a read's gutter, a diff's old
    // and new numbers) are left out when copied
    val gutter = when {
        diff != null -> diff.gutterLength
        firstNumber != null -> (firstNumber + lineCount(visible) - 1).toString().length + 3
        else -> 0
    }
    val outputFeed = ai.antigem.ui.components.feedselect.rememberFeedText(1L, gutter = gutter)
    Text(
        text = shownOutput,
        fontFamily = FontFamily.Monospace,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        color = windowColors.onTerminal(windowColors.editorText),
        onTextLayout = { outputFeed?.onTextLayout?.invoke(it) },
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .then(outputFeed?.modifier ?: Modifier)
    )
    if (canFold) {
        Text(
            text = when {
                linesOpen -> L.components.agentToolCallCard.showLess
                // the lines before the shown end: all of the output's
                fromEnd -> L.components.agentToolCallCard.showAllLinesEarlier(preview.totalLines, preview.totalLines - foldAt)
                else -> L.components.agentToolCallCard.showAllLines(preview.shownLines, preview.shownLines - foldAt)
            },
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            color = windowColors.primary,
            modifier = Modifier
                .padding(top = 6.dp)
                .clip(RoundedCornerShape(6.dp))
                .clickable(role = Role.Button) { ToolCallExpansionCache.togglePart(toolCall, "lines") }
                .padding(vertical = 4.dp)
        )
    }
    if (preview.shortened) {
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .clickable(role = Role.Button) { onOpenFullOutput() }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (preview.shownLines < preview.totalLines) {
                    L.components.agentToolCallCard.showingLinesOfTotal(preview.shownLines, preview.totalLines)
                } else {
                    L.components.agentToolCallCard.longLinesShortened
                },
                fontSize = 10.5.sp,
                color = Color.Gray,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = L.components.agentToolCallCard.openFullOutput,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = windowColors.primary
            )
        }
    }
}
