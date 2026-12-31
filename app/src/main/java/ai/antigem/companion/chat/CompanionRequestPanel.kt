package ai.antigem.companion.chat

import kotlinx.coroutines.launch

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import ai.antigem.data.agent.a
import ai.antigem.data.agent.bool
import ai.antigem.data.agent.codex.CodexPending
import ai.antigem.data.agent.o
import ai.antigem.data.agent.obj
import ai.antigem.data.agent.str
import ai.antigem.data.agent.codex.CodexTranscript
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import ai.antigem.ui.components.a11yMinTouchTarget
import ai.antigem.ui.components.rememberTalkBackOn
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

data class CompanionRequestField(val label: String, val value: String)

data class CompanionApprovalSpec(
    val title: String,
    val target: String? = null,
    val preview: String? = null,
    val fields: List<CompanionRequestField> = emptyList(),
    val reason: String? = null,
    /** False for an unknown action or when the parsed details are too thin for informed consent. */
    val allowAllowed: Boolean = true,
    /** True only for a permission request, whose grant is always scoped to the current turn. */
    val approveForTurn: Boolean = false
)

data class CompanionQuestionOption(val label: String, val description: String?)

data class CompanionQuestionSpec(
    val id: String,
    val prompt: String,
    val header: String?,
    val options: List<CompanionQuestionOption>,
    val multiSelect: Boolean,
    val isSecret: Boolean,
    val required: Boolean
)

/**
 * Marks approval/question handling as available to [CompanionRequests] only while this sheet is composed and its
 * lifecycle is resumed. Pausing, stopping, or leaving composition resets it to false.
 */
@Composable
internal fun rememberCompanionRequestHandlerAvailable(requests: CompanionRequests?): Boolean {
    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycle = lifecycleOwner.lifecycle
    var available by remember(requests, lifecycleOwner) {
        mutableStateOf(requests != null && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(requests, lifecycleOwner) {
        var lastPublished: Boolean? = null
        fun publish(value: Boolean) {
            if (lastPublished == value) return
            lastPublished = value
            available = value
            val target = requests ?: return
            try {
                target.setApprovalHandlerAvailable(value)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // A failing readiness callback must never break the sheet.
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> publish(true)
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> publish(false)
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) publish(true)
        onDispose {
            lifecycle.removeObserver(observer)
            val target = requests ?: return@onDispose
            try {
                target.setApprovalHandlerAvailable(false)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // A failing readiness callback must never break the sheet.
            }
        }
    }
    return available && requests != null
}

/** Parses only the actionable fields of an approval request; raw params/JSON are never rendered. */
internal fun companionApprovalSpec(request: CodexPending): CompanionApprovalSpec {
    val p = request.params
    val reason = p.str("reason")?.trim()?.takeIf { it.isNotEmpty() }
    val cwd = p.str("cwd")?.trim()?.takeIf { it.isNotEmpty() }
    val cwdField = cwd?.let { CompanionRequestField(L.settings.companionSheet.workingDirectory, it) }
    return when (request.method) {
        "item/commandExecution/requestApproval", "execCommandApproval" -> {
            val network = p.o("networkApprovalContext")
            val command = commandOf(p)
            if (network != null) {
                val protocol = network.str("protocol")?.trim().orEmpty()
                val host = network.str("host")?.trim().orEmpty()
                val address = when {
                    host.isEmpty() -> null
                    protocol.isEmpty() -> host
                    else -> "$protocol://$host"
                }
                CompanionApprovalSpec(
                    title = L.settings.companionSheet.networkAccess,
                    target = address,
                    fields = listOfNotNull(
                        cwdField,
                        command?.let { CompanionRequestField(L.settings.companionSheet.command, it) }
                    ),
                    reason = reason,
                    allowAllowed = address != null
                )
            } else {
                CompanionApprovalSpec(
                    title = L.settings.companionSheet.runCommand,
                    preview = command?.let { "$ $it" },
                    fields = listOfNotNull(cwdField),
                    reason = reason,
                    allowAllowed = command != null
                )
            }
        }
        "item/fileChange/requestApproval", "applyPatchApproval" -> {
            val files = filePathsOf(p)
            val grantRoot = p.str("grantRoot")?.trim()?.takeIf { it.isNotEmpty() }
            CompanionApprovalSpec(
                title = L.settings.companionSheet.changeFiles,
                target = grantRoot,
                fields = if (files.isEmpty()) {
                    emptyList()
                } else {
                    listOf(
                        CompanionRequestField(
                            L.settings.companionSheet.files,
                            files.take(MAX_SHOWN_FILES).joinToString("\n") +
                                if (files.size > MAX_SHOWN_FILES) "\n…" else ""
                        )
                    )
                },
                reason = reason,
                allowAllowed = files.isNotEmpty() || grantRoot != null
            )
        }
        "item/permissions/requestApproval" -> {
            val permissionFields = p.o("permissions")?.let(::permissionTargetFields).orEmpty()
            CompanionApprovalSpec(
                title = L.settings.companionSheet.grantAccess,
                fields = listOfNotNull(cwdField) + permissionFields,
                reason = reason,
                allowAllowed = permissionFields.isNotEmpty(),
                approveForTurn = true
            )
        }
        "mcpServer/elicitation/request" -> {
            val titleFromRequest = p.str("title")?.trim()?.takeIf { it.isNotEmpty() }
            val title = titleFromRequest ?: L.settings.companionSheet.connectToTool
            val server = p.str("serverName")?.trim()?.takeIf { it.isNotEmpty() }
            val url = p.str("url")?.trim()?.takeIf { it.isNotEmpty() }
            val message = p.str("message")?.trim()?.takeIf { it.isNotEmpty() }
                ?: p.str("description")?.trim()?.takeIf { it.isNotEmpty() }
            CompanionApprovalSpec(
                title = title,
                target = url,
                fields = listOfNotNull(
                    server?.let { CompanionRequestField(L.settings.companionSheet.server, it) }
                ),
                reason = message ?: reason,
                allowAllowed = titleFromRequest != null || server != null || url != null || message != null
            )
        }
        else -> CompanionApprovalSpec(
            title = L.settings.companionSheet.allowAction,
            fields = listOfNotNull(
                cwdField,
                request.method.trim().takeIf { it.isNotEmpty() }
                    ?.let { CompanionRequestField(L.settings.companionSheet.request, it) }
            ),
            reason = reason,
            allowAllowed = false
        )
    }
}

/** Parses the native Codex question shape into displayable prompts, options and free-text flags. */
internal fun companionQuestionSpecs(request: CodexPending): List<CompanionQuestionSpec> {
    val questions = request.params.a("questions") ?: return emptyList()
    return questions.mapIndexedNotNull { index, element ->
        val q = element.obj() ?: return@mapIndexedNotNull null
        val id = q.str("id")?.trim()?.takeIf { it.isNotEmpty() } ?: "question_${index + 1}"
        val header = q.str("header")?.trim()?.takeIf { it.isNotEmpty() }
        val prompt = q.str("question")?.trim()?.takeIf { it.isNotEmpty() } ?: header ?: id
        val options = q.a("options").orEmpty().mapNotNull(::questionOptionOf)
        val multiSelect = q.bool("isMultiSelect") == true ||
            q.bool("multiSelect") == true ||
            q.bool("is_multi_select") == true
        val isSecret = q.bool("isSecret") == true || q.bool("secret") == true
        val required = q.bool("required") != false
        CompanionQuestionSpec(
            id = id,
            prompt = prompt,
            header = header?.takeIf { it != prompt },
            options = options,
            multiSelect = multiSelect,
            isSecret = isSecret,
            required = required
        )
    }
}

private const val MAX_SHOWN_FILES = 5

private fun commandOf(p: JsonObject): String? {
    p.str("command")?.trim()?.takeIf { it.isNotEmpty() }?.let { return CodexTranscript.unwrapShell(it) }
    val array = p.a("command") ?: return null
    return array.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        .joinToString(" ")
        .trim()
        .takeIf { it.isNotEmpty() }
}

private fun filePathsOf(p: JsonObject): List<String> {
    val changes = p.o("fileChanges") ?: p.o("changes")
    if (changes != null) return changes.keys.toList()
    return listOfNotNull(p.str("path")?.trim()?.takeIf { it.isNotEmpty() })
}

/**
 * Flattens the requested permission scope into readable target lines (network setting, file paths, and any other
 * nested permission values) without dumping the raw JSON object. Each leaf target gets its own row.
 */
private fun permissionTargetFields(permissions: JsonObject): List<CompanionRequestField> = buildList {
    fun addTarget(path: List<String>, raw: String) {
        val value = raw.trim()
        if (value.isEmpty()) return
        add(CompanionRequestField(permissionLabel(path), value))
    }

    fun walk(path: List<String>, element: JsonElement) {
        when (element) {
            is JsonObject -> element.forEach { (key, value) -> walk(path + key, value) }
            is JsonArray -> element.forEach { item -> walk(path, item) }
            is JsonPrimitive -> element.contentOrNull?.let { addTarget(path, it) }
        }
    }

    permissions.forEach { (key, value) -> walk(listOf(key), value) }
}

private fun permissionLabel(path: List<String>): String {
    val root = path.firstOrNull().orEmpty()
    val base = when (root) {
        "network" -> L.settings.companionSheet.networkAccess
        "fileSystem", "filesystem", "file_system", "files" -> L.settings.companionSheet.files
        else -> root
    }
    val rest = path.drop(1)
    return if (rest.isEmpty()) base else "$base · ${rest.joinToString(".")}"
}

private fun questionOptionOf(element: kotlinx.serialization.json.JsonElement): CompanionQuestionOption? {
    return when (element) {
        is JsonPrimitive -> element.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { CompanionQuestionOption(it, null) }
        is JsonObject -> {
            val label = element.str("label") ?: element.str("title") ?: element.str("value")
            val clean = label?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            CompanionQuestionOption(clean, element.str("description")?.trim()?.takeIf { it.isNotEmpty() })
        }
        else -> null
    }
}

/**
 * Pending approval and question cards. Approvals offer only an explicit once/deny decision; questions offer the
 * native options, optional free text, and an explicit skip. Raw params are never shown, and dispatch failures keep
 * the card available for a retry.
 */
@Composable
internal fun CompanionRequestPanel(
    requests: CompanionRequests,
    approvals: List<CompanionPendingRequest>,
    questions: List<CompanionPendingRequest>,
    enabled: Boolean
) {
    if (approvals.isEmpty() && questions.isEmpty()) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 300.dp)
            .verticalScroll(rememberScrollState())
            .padding(top = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        approvals.forEach { request ->
            key("approval", requests, request) {
                CompanionApprovalCard(requests, request, enabled)
            }
        }
        questions.forEach { request ->
            key("question", requests, request) {
                CompanionQuestionCard(requests, request, enabled)
            }
        }
    }
}

@Composable
private fun CompanionApprovalCard(
    requests: CompanionRequests,
    request: CompanionPendingRequest,
    enabled: Boolean
) {
    val windowColors = LocalWindowColors.current
    val talkBackOn = rememberTalkBackOn()
    val spec = remember(requests, request) {
        request.approvalSpec ?: CompanionApprovalSpec(
            title = L.settings.companionSheet.allowAction,
            allowAllowed = false
        )
    }
    // Keyed by the full request and owner: reusing a request key in another thread/turn/params or backend resets.
    var submitting by remember(requests, request) { mutableStateOf(false) }
    var failed by remember(requests, request) { mutableStateOf(false) }
    val canAct = enabled && !submitting

    val decisionScope = androidx.compose.runtime.rememberCoroutineScope()
    fun dispatch(allow: Boolean) {
        if (!canAct || (allow && !spec.allowAllowed)) return
        submitting = true
        failed = false
        decisionScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            val accepted = try {
                requests.awaitDecision(request, allow)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                false
            }
            if (!accepted) {
                submitting = false
                failed = true
            }
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = windowColors.card,
        border = BorderStroke(1.dp, windowColors.warning.copy(alpha = 0.35f))
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Text(
                text = L.settings.companionSheet.approvalNeeded,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = windowColors.warning,
                modifier = Modifier.semantics { heading() }
            )
            Spacer(Modifier.height(5.dp))
            Text(
                text = spec.title,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = windowColors.onBackground
            )
            spec.target?.takeIf { it.isNotBlank() }?.let { target ->
                Spacer(Modifier.height(4.dp))
                Text(
                    text = target,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = windowColors.onBackground.copy(alpha = 0.8f)
                )
            }
            spec.preview?.takeIf { it.isNotBlank() }?.let { preview ->
                Spacer(Modifier.height(6.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = windowColors.onBackground.copy(alpha = 0.05f),
                    border = BorderStroke(1.dp, windowColors.onBackground.copy(alpha = 0.08f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    SelectionContainer {
                        Text(
                            text = preview,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            color = windowColors.onBackground,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp)
                        )
                    }
                }
            }
            spec.fields.forEach { field ->
                Spacer(Modifier.height(6.dp))
                Text(
                    text = field.label,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = windowColors.textSecondary
                )
                Text(
                    text = field.value,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = windowColors.onBackground,
                    modifier = Modifier.padding(top = 1.dp)
                )
            }
            spec.reason?.takeIf { it.isNotBlank() }?.let { reason ->
                Spacer(Modifier.height(6.dp))
                Text(
                    text = reason,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = windowColors.textSecondary
                )
            }
            if (!spec.allowAllowed) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = L.settings.companionSheet.detailsUnavailable,
                    fontSize = 11.5.sp,
                    color = windowColors.warning
                )
            }
            if (failed) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = L.settings.companionSheet.approvalFailed,
                    fontSize = 11.5.sp,
                    color = windowColors.danger
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                OutlinedButton(
                    onClick = { dispatch(false) },
                    enabled = canAct,
                    modifier = Modifier.a11yMinTouchTarget(talkBackOn),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = windowColors.danger),
                    border = BorderStroke(1.dp, windowColors.danger.copy(alpha = 0.5f))
                ) {
                    Text(L.settings.companionSheet.deny, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { dispatch(true) },
                    enabled = canAct && spec.allowAllowed,
                    modifier = Modifier.a11yMinTouchTarget(talkBackOn),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = windowColors.primary)
                ) {
                    Text(
                        text = if (spec.approveForTurn) {
                            L.settings.companionSheet.approveTurn
                        } else {
                            L.settings.companionSheet.approveOnce
                        },
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompanionQuestionCard(
    requests: CompanionRequests,
    request: CompanionPendingRequest,
    enabled: Boolean
) {
    val windowColors = LocalWindowColors.current
    val talkBackOn = rememberTalkBackOn()
    val specs = remember(requests, request) { request.questionSpecs }
    // Keyed by the full request and owner: a new question set, thread/turn or backend never inherits stale state.
    var selections by remember(requests, request) { mutableStateOf<Map<String, Set<String>>>(emptyMap()) }
    var drafts by remember(requests, request) { mutableStateOf<Map<String, String>>(emptyMap()) }
    var submitting by remember(requests, request) { mutableStateOf(false) }
    var failed by remember(requests, request) { mutableStateOf(false) }
    val canAct = enabled && !submitting

    fun isAnswered(spec: CompanionQuestionSpec): Boolean =
        selections[spec.id].orEmpty().isNotEmpty() || drafts[spec.id].orEmpty().isNotBlank()

    val canSubmitAnswers = specs.isNotEmpty() && specs.all { !it.required || isAnswered(it) }

    fun buildAnswers(): Map<String, List<String>> = buildMap {
        for (spec in specs) {
            val picked = selections[spec.id].orEmpty()
            val ordered = spec.options.map { it.label }.filter { it in picked }
            val free = drafts[spec.id].orEmpty().trim()
            val values = ordered + listOfNotNull(free.takeIf { it.isNotEmpty() })
            if (values.isNotEmpty()) put(spec.id, values)
        }
    }

    fun dispatch(answer: Map<String, List<String>>?) {
        if (!canAct) return
        submitting = true
        failed = false
        val accepted = try {
            requests.answer(request, answer)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            false
        }
        if (!accepted) {
            submitting = false
            failed = true
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = windowColors.card,
        border = BorderStroke(1.dp, windowColors.primary.copy(alpha = 0.35f))
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Text(
                text = L.settings.companionSheet.questionNeeded,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = windowColors.primary,
                modifier = Modifier.semantics { heading() }
            )
            if (specs.isEmpty()) {
                Spacer(Modifier.height(5.dp))
                Text(
                    text = L.settings.companionSheet.detailsUnavailable,
                    fontSize = 12.sp,
                    color = windowColors.textSecondary
                )
            }
            specs.forEachIndexed { index, spec ->
                if (index > 0) Spacer(Modifier.height(10.dp)) else Spacer(Modifier.height(5.dp))
                spec.header?.let { header ->
                    Text(
                        text = header,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = windowColors.primary
                    )
                }
                Text(
                    text = spec.prompt,
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = windowColors.onBackground
                )
                if (spec.options.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        spec.options.forEach { option ->
                            val selected = option.label in selections[spec.id].orEmpty()
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    if (!canAct) return@FilterChip
                                    val current = selections[spec.id].orEmpty()
                                    val next = when {
                                        spec.multiSelect -> if (selected) current - option.label else current + option.label
                                        selected -> emptySet()
                                        else -> setOf(option.label)
                                    }
                                    selections = selections + (spec.id to next)
                                },
                                enabled = canAct,
                                label = {
                                    Column {
                                        Text(option.label, fontSize = 12.5.sp)
                                        option.description?.let { description ->
                                            Text(
                                                text = description,
                                                fontSize = 10.5.sp,
                                                color = windowColors.textSecondary
                                            )
                                        }
                                    }
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = windowColors.primary.copy(alpha = 0.18f),
                                    selectedLabelColor = windowColors.primary
                                )
                            )
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = drafts[spec.id].orEmpty(),
                    onValueChange = { value ->
                        if (canAct) drafts = drafts + (spec.id to value)
                    },
                    enabled = canAct,
                    placeholder = {
                        Text(
                            text = L.settings.companionSheet.answerPlaceholder,
                            fontSize = 12.5.sp
                        )
                    },
                    visualTransformation = if (spec.isSecret) {
                        PasswordVisualTransformation()
                    } else {
                        VisualTransformation.None
                    },
                    maxLines = 4,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = windowColors.primary,
                        cursorColor = windowColors.primary
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics {
                            contentDescription =
                                "${L.settings.companionSheet.answerField}: ${spec.prompt}"
                        }
                )
            }
            if (failed) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = L.settings.companionSheet.answerFailed,
                    fontSize = 11.5.sp,
                    color = windowColors.danger
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                OutlinedButton(
                    onClick = { dispatch(null) },
                    enabled = canAct,
                    modifier = Modifier.a11yMinTouchTarget(talkBackOn),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(L.settings.companionSheet.skip, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { if (canSubmitAnswers) dispatch(buildAnswers()) },
                    enabled = canAct && canSubmitAnswers,
                    modifier = Modifier.a11yMinTouchTarget(talkBackOn),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = windowColors.primary)
                ) {
                    Text(L.settings.companionSheet.sendAnswer, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
