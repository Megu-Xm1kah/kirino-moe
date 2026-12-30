package ai.antigem.ui.agents

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.ui.text.style.TextOverflow
import ai.antigem.data.agent.codex.CodexTranscript
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.remote.dto.AskQuestionOptionDto
import ai.antigem.data.remote.dto.AskQuestionResponseItemDto
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.ChoiceQuestion
import ai.antigem.domain.model.ToolCall
import ai.antigem.domain.model.ToolType
import ai.antigem.domain.model.ChatMessage
import ai.antigem.ui.components.a11yMinTouchTarget
import ai.antigem.ui.components.accent
import ai.antigem.ui.components.formatSelectionsSummary
import ai.antigem.ui.components.label
import ai.antigem.ui.components.rememberTalkBackOn
import ai.antigem.ui.teams.readableAccentOn
import ai.antigem.i18n.L
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected as semanticSelected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState

/** A question an agent is waiting on (Claude's AskUserQuestion, Antigravity's ask-choice step). */
class PendingQuestion(val agent: AgentKind, val toolCall: ToolCall, val messageId: String)

/** The newest unanswered question in [messages], if any. */
fun findPendingQuestion(agent: AgentKind, messages: List<ChatMessage>): PendingQuestion? {
    for (msg in messages.asReversed()) {
        val call = msg.toolCalls.lastOrNull { it.toolType == ToolType.ASK_CHOICE && it.status == "AWAITING_CHOICE" && it.questionnaire?.questions?.isNotEmpty() == true }
        if (call != null) return PendingQuestion(agent, call, msg.id)
    }
    return null
}

/**
 * Question panel docked above the input: one question per page with option cards (single or multi select),
 * an "Other" answer, and skip / back / next / submit. Answers use the same format as the in-chat card.
 */
@Composable
fun AgentQuestionPanel(
    question: PendingQuestion,
    onSubmit: (responses: List<AskQuestionResponseItemDto>, summary: String) -> Unit,
    onSkip: (responses: List<AskQuestionResponseItemDto>) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    key(question.agent, question.messageId, question.toolCall.id) {
        QuestionBody(question, onSubmit, onSkip, onCancel, modifier)
    }
}

@Composable
private fun QuestionBody(
    question: PendingQuestion,
    onSubmit: (List<AskQuestionResponseItemDto>, String) -> Unit,
    onSkip: (List<AskQuestionResponseItemDto>) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier
) {
    var minimized by remember { mutableStateOf(false) }
    val asyncReply = question.agent == AgentKind.CODEX && CodexTranscript.isAsyncQuestionToolId(question.toolCall.id)
    val questionnaire = question.toolCall.questionnaire ?: return
    val questions = questionnaire.questions
    if (questions.isEmpty()) return
    val accent = question.agent.accent()
    val talkBackOn = rememberTalkBackOn()

    // state survives recomposition but resets for the next question set
    val selected = remember(question.toolCall.id) { mutableStateMapOf<String, Set<String>>() }
    val otherOn = remember(question.toolCall.id) { mutableStateMapOf<String, Boolean>() }
    val otherText = remember(question.toolCall.id) { mutableStateMapOf<String, String>() }
    var page by remember(question.toolCall.id) { mutableIntStateOf(0) }
    val current = questions[page.coerceIn(0, questions.lastIndex)]

    fun answered(q: ChoiceQuestion) = selected[q.id].orEmpty().isNotEmpty() || (otherOn[q.id] == true && otherText[q.id].orEmpty().isNotBlank())

    fun responses(skipAll: Boolean) = questions.map { q ->
        val options = q.options.map { AskQuestionOptionDto(id = it.id, text = it.label) }
        val picked = selected[q.id].orEmpty()
        val write = otherText[q.id]?.trim().orEmpty().takeIf { otherOn[q.id] == true && it.isNotBlank() }
        if (skipAll || (picked.isEmpty() && write == null)) {
            AskQuestionResponseItemDto(question = q.prompt, options = options, isMultiSelect = if (q.isMultiSelect) true else null, skipped = true)
        } else {
            AskQuestionResponseItemDto(
                question = q.prompt,
                options = options,
                isMultiSelect = if (q.isMultiSelect) true else null,
                selectedOptionIds = picked.toList().ifEmpty { null },
                writeInResponse = write
            )
        }
    }

    val colors = MaterialTheme.colorScheme
    val panelBg = colors.onSurface.copy(alpha = 0.045f).compositeOver(colors.background)
    val readableAccent = accent.readableAccentOn(panelBg)

    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        shape = RoundedCornerShape(16.dp),
        color = panelBg,
        border = BorderStroke(0.75.dp, accent.copy(alpha = 0.24f))
    ) {
        Column(Modifier.animateContentSize().padding(12.dp)) {
            // header
            Row(
                Modifier.fillMaxWidth().heightIn(min = 34.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    Modifier
                        .weight(1f)
                        .clickable(
                            role = Role.Button,
                            onClickLabel = if (minimized) L.common.expand else L.common.collapse
                        ) { minimized = !minimized }
                        .a11yMinTouchTarget(talkBackOn)
                        .heightIn(min = 34.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)).background(accent.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) { Icon(Icons.AutoMirrored.Outlined.HelpOutline, null, tint = readableAccent, modifier = Modifier.size(16.dp)) }
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (minimized) current.prompt else L.agents.agentQuestion.labelHasValue(
                                question.agent.label(),
                                if (questions.size > 1) L.agents.agentQuestion.questionsCount(questions.size) else L.agents.agentQuestion.aQuestion
                            ),
                            maxLines = if (minimized) 1 else Int.MAX_VALUE,
                            overflow = TextOverflow.Ellipsis,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.semantics { heading() }
                        )
                        if (!minimized && questions.size > 1) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 3.dp)) {
                                questions.forEachIndexed { i, q ->
                                    Box(
                                        Modifier
                                            .padding(end = 4.dp)
                                            .size(width = if (i == page) 16.dp else 6.dp, height = 6.dp)
                                            .clip(CircleShape)
                                            .background(
                                                when {
                                                    i == page -> readableAccent
                                                    answered(q) -> readableAccent.copy(alpha = 0.45f)
                                                    else -> colors.onSurface.copy(alpha = 0.15f)
                                                }
                                            )
                                    )
                                }
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    L.agents.agentQuestion.pageProgress(page + 1, questions.size),
                                    fontSize = 11.sp,
                                    color = colors.onSurface.copy(alpha = 0.55f),
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                )
                            }
                        }
                    }
                    Icon(if (minimized) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                        null, tint = readableAccent, modifier = Modifier.size(20.dp))
                }
                Spacer(Modifier.width(4.dp))
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .a11yMinTouchTarget(talkBackOn)
                        .size(28.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onCancel)
                ) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = L.agents.agentQuestion.dismissQuestion,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            if (minimized) return@Column
            Spacer(Modifier.height(6.dp))
            if (asyncReply) Text(L.agents.agentQuestion.asyncReply, style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant, modifier = Modifier.padding(bottom = 6.dp))
            AnimatedContent(
                targetState = page,
                transitionSpec = {
                    val forward = targetState > initialState
                    (slideInHorizontally { if (forward) it / 3 else -it / 3 } + fadeIn()) togetherWith
                        (slideOutHorizontally { if (forward) -it / 3 else it / 3 } + fadeOut())
                },
                label = "question_page"
            ) { index ->
                val q = questions[index.coerceIn(0, questions.lastIndex)]
                Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                    q.description?.takeIf { it.isNotBlank() }?.let { d ->
                        if (d.length <= 28) {
                            Text(
                                d.uppercase(),
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.8.sp,
                                color = accent,
                                // read in its own case: TalkBack spells some all-caps words letter by letter
                                modifier = Modifier.padding(bottom = 4.dp).semantics { contentDescription = d }
                            )
                        }
                    }
                    Text(
                        q.prompt,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 20.sp,
                        modifier = Modifier.semantics { heading() }
                    )
                    q.description?.takeIf { it.length > 28 }?.let {
                        Text(it, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f), modifier = Modifier.padding(top = 2.dp))
                    }
                    Text(
                        if (q.isMultiSelect) L.agents.agentQuestion.chooseAny else L.agents.agentQuestion.chooseOne,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
                        modifier = Modifier.padding(top = 4.dp, bottom = 8.dp)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        q.options.forEach { opt ->
                            val isOn = opt.id in selected[q.id].orEmpty()
                            OptionCard(opt.label, opt.description, isOn, q.isMultiSelect, accent) {
                                val cur = selected[q.id].orEmpty()
                                if (q.isMultiSelect) {
                                    selected[q.id] = if (isOn) cur - opt.id else cur + opt.id
                                } else {
                                    selected[q.id] = if (isOn) emptySet() else setOf(opt.id)
                                    otherOn[q.id] = false
                                }
                            }
                        }
                        if (q.allowCustomAnswer) {
                            val isOn = otherOn[q.id] == true
                            OptionCard(L.agents.agentQuestion.other, null, isOn, q.isMultiSelect, accent) {
                                otherOn[q.id] = !isOn
                                if (!q.isMultiSelect && !isOn) selected[q.id] = emptySet()
                            }
                            AnimatedVisibility(isOn, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                                OutlinedTextField(
                                    value = otherText[q.id].orEmpty(),
                                    onValueChange = { otherText[q.id] = it },
                                    placeholder = { Text(L.agents.agentQuestion.yourAnswer, fontSize = 13.sp) },
                                    shape = RoundedCornerShape(12.dp),
                                    textStyle = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.fillMaxWidth(),
                                    maxLines = 4
                                )
                            }
                        }
                    }
                }
            }

            // footer
            Spacer(Modifier.height(8.dp))
            val isLast = page >= questions.lastIndex
            val canSubmit = questions.any { answered(it) }
            val submitEnabled = !isLast || canSubmit
            val submitBg = accent.copy(alpha = 0.2f).compositeOver(panelBg)
            val submitContent = accent.readableAccentOn(submitBg)
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = { onSkip(responses(skipAll = true)) },
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    modifier = Modifier.a11yMinTouchTarget(talkBackOn)
                ) {
                    Text(
                        if (questions.size > 1) L.agents.agentQuestion.skipAll else L.common.skip,
                        fontSize = 13.sp,
                        color = colors.onSurface.copy(alpha = 0.6f)
                    )
                }
                Spacer(Modifier.weight(1f))
                if (page > 0) {
                    TextButton(onClick = { page-- }, modifier = Modifier.a11yMinTouchTarget(talkBackOn)) {
                        Text(L.common.back, fontSize = 13.sp)
                    }
                    Spacer(Modifier.width(4.dp))
                }
                Button(
                    onClick = {
                        if (!isLast) {
                            page++
                        } else {
                            onSubmit(responses(skipAll = false), formatSelectionsSummary(questionnaire, selected, otherOn, otherText))
                        }
                    },
                    enabled = submitEnabled,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(
                        0.75.dp,
                        if (submitEnabled) submitContent.copy(alpha = 0.45f) else colors.outlineVariant.copy(alpha = 0.35f)
                    ),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = submitBg,
                        contentColor = submitContent,
                        disabledContainerColor = colors.onSurface.copy(alpha = 0.08f),
                        disabledContentColor = colors.onSurface.copy(alpha = 0.42f)
                    ),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                    modifier = Modifier.a11yMinTouchTarget(talkBackOn).heightIn(min = 36.dp)
                ) {
                    Text(
                        when {
                            !isLast -> if (answered(current)) L.agents.agentQuestion.next else L.agents.agentQuestion.skipQuestion
                            asyncReply -> L.agents.agentQuestion.sendReply
                            else -> L.agents.agentQuestion.submit
                        },
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun OptionCard(label: String, description: String?, selected: Boolean, multi: Boolean, accent: Color, onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Surface(
        onClick = onClick,
        shape = shape,
        color = if (selected) accent.copy(alpha = 0.13f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.04f),
        border = if (selected) BorderStroke(0.9.dp, accent.copy(alpha = 0.6f)) else null,
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                role = if (multi) Role.Checkbox else Role.RadioButton
                if (multi) toggleableState = ToggleableState(selected)
                else semanticSelected = selected
            }
    ) {
        Row(Modifier.heightIn(min = 42.dp).padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            // radio / checkbox
            val indicatorShape = if (multi) RoundedCornerShape(5.dp) else CircleShape
            Box(
                Modifier
                    .size(17.dp)
                    .clip(indicatorShape)
                    .background(if (selected) accent else Color.Transparent)
                    .border(1.4.dp, if (selected) accent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f), indicatorShape),
                contentAlignment = Alignment.Center
            ) {
                if (selected) {
                    if (multi) Icon(Icons.Filled.Check, null, tint = Color.White, modifier = Modifier.size(12.dp))
                    else Box(Modifier.size(6.dp).clip(CircleShape).background(Color.White))
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(label, fontSize = 13.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium)
                description?.takeIf { it.isNotBlank() }?.let {
                    Text(it, fontSize = 11.5.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                }
            }
        }
    }
}
