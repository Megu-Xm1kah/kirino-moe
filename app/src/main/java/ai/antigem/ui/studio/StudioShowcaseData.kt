package ai.antigem.ui.studio

import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.AiModel
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.Conversation
import ai.antigem.domain.model.MessageRole
import ai.antigem.domain.model.ModelFamily
import ai.antigem.domain.model.TokenUsage
import ai.antigem.domain.model.ToolCall
import ai.antigem.domain.model.ToolType
import ai.antigem.theme.ChatPreviewScenario
import ai.antigem.ui.chat.ChatViewModelHolder

/** Whether the Studio live canvas renders the curated all-elements showcase or a read-only snapshot of the user's live chat. */
internal enum class StudioDataSource {
    SHOWCASE,
    LIVE_CHAT
}

/**
 * Rich, deterministic Kirino chat and history fixtures rendered through the real production composables
 * (`ChatFeedCache`, `StepGroups`, `UserMessageBubble`, `MarkdownBlockView`, `StepGroupPill`, `AssistantMessageFooter`,
 * `ChatInputBar`). Covers thinking blocks, tool cards (read, edit diff, bash, MCP), step-group timeline rails,
 * markdown tables/code/quotes/lists, model switches, telemetry stats, and error callouts.
 */
internal object StudioShowcaseData {
    private const val CONV_ID = "studio_showcase_conv"
    private const val BASE_TIME = 1_798_520_000_000L

    val previewModel = AiModel(
        id = "gemini-neon-high",
        displayName = "Gemini Neon (High)",
        family = ModelFamily.GEMINI,
        supportsThinking = true,
        supportsImages = true,
        isDefault = true,
        baseName = "Gemini Neon",
        tier = "High"
    )

    fun liveMessagesOrNull(): List<ChatMessage>? =
        ChatViewModelHolder.peek()?.messages?.value?.takeIf { it.isNotEmpty() }

    fun liveTitleOrDefault(source: StudioDataSource): String = when (source) {
        StudioDataSource.LIVE_CHAT ->
            ChatViewModelHolder.peek()?.currentConversation?.value?.title?.takeIf { it.isNotBlank() }
                ?: "Kirino theme studio"
        StudioDataSource.SHOWCASE -> "Kirino theme studio"
    }

    fun liveAgentOrDefault(source: StudioDataSource): AgentKind = when (source) {
        StudioDataSource.LIVE_CHAT ->
            ChatViewModelHolder.peek()?.currentConversation?.value?.agent ?: AgentKind.AGY
        StudioDataSource.SHOWCASE -> AgentKind.AGY
    }

    fun liveConversationsOrShowcase(source: StudioDataSource): List<Conversation> {
        if (source == StudioDataSource.LIVE_CHAT) {
            val live = ChatViewModelHolder.peek()?.conversations?.value
            if (!live.isNullOrEmpty()) return live.take(12)
        }
        return showcaseConversations
    }

    val showcaseConversations: List<Conversation> = listOf(
        Conversation(
            id = "studio_hist_1",
            title = "Theme Studio & Settings Redesign",
            modelId = "gemini-neon-high",
            updatedAt = BASE_TIME + 3_600_000L,
            isRunning = false,
            agent = AgentKind.AGY
        ),
        Conversation(
            id = "studio_hist_2",
            title = "Fix model picker profile cards",
            modelId = "gemini-web/gemini-helium",
            updatedAt = BASE_TIME + 2_400_000L,
            isRunning = true,
            agent = AgentKind.OPENCODE
        ),
        Conversation(
            id = "studio_hist_3",
            title = "Audit OpenCode agent lookup",
            modelId = "claude-opus-5-5",
            updatedAt = BASE_TIME + 1_200_000L,
            agent = AgentKind.CLAUDE
        ),
        Conversation(
            id = "studio_hist_4",
            title = "Verify native image follow-ups",
            modelId = "gpt-6.3-astra",
            updatedAt = BASE_TIME - 86_400_000L,
            agent = AgentKind.CODEX
        ),
        Conversation(
            id = "studio_hist_5",
            title = "Refactor DeepSeek harness providers",
            modelId = "deepseek-v4.1-flash",
            updatedAt = BASE_TIME - 172_800_000L,
            agent = AgentKind.DSH
        )
    )

    fun messagesFor(source: StudioDataSource, scenario: ChatPreviewScenario): Pair<List<ChatMessage>, Boolean> {
        if (source == StudioDataSource.LIVE_CHAT) {
            val live = liveMessagesOrNull()
            if (live != null) return live to true
        }
        return showcaseMessages(scenario) to false
    }

    fun showcaseMessages(scenario: ChatPreviewScenario): List<ChatMessage> {
        val readTool = ToolCall(
            id = "studio_read_1",
            name = "read_file",
            toolType = ToolType.VIEW_FILE,
            command = "ModelDefaults.kt",
            filePath = "app/src/main/java/ai/antigem/ui/models/ModelDefaults.kt",
            firstLine = 1,
            status = "SUCCESS",
            durationMs = 180L,
            output = "@Composable\ninternal fun ModelDefaultsRow(\n    state: ModelProfileState,\n    modes: List<String>,\n    efforts: List<String>,\n    accent: Color\n)"
        )
        val editTool = ToolCall(
            id = "studio_edit_1",
            name = "edit_file",
            toolType = ToolType.EDIT_FILE,
            command = "PanelOptions.kt",
            filePath = "app/src/main/java/ai/antigem/ui/drawer/PanelOptions.kt",
            status = "SUCCESS",
            durationMs = 310L,
            output = "@@ -42,4 +42,7 @@\n-val blurRadius = 0.dp\n+val blurRadius = 18.dp\n+val detachedCorner = 22.dp\n+val swipeFromAnywhere = true"
        )
        val bashTool = ToolCall(
            id = "studio_bash_1",
            name = "run_command",
            toolType = ToolType.BASH,
            command = "./gradlew testDebugUnitTest --tests '*OpenCodeTranscriptTest'",
            status = "SUCCESS",
            exitCode = 0,
            durationMs = 1_840L,
            output = "> Task :app:testDebugUnitTest\nOpenCodeTranscriptTest > localSendFailureEndsTurnAndClearsWaitingState PASSED\nBUILD SUCCESSFUL in 1s"
        )
        val mcpTool = ToolCall(
            id = "studio_mcp_1",
            name = "kirino__theme_render",
            toolType = ToolType.MCP,
            command = "kirino / theme_render · 4 views",
            status = "SUCCESS",
            durationMs = 420L,
            output = "{\"views\":[\"chat\",\"sidebar\",\"settings\",\"sheet\"],\"status\":\"ok\"}"
        )

        val richMarkdown = buildString {
            appendLine("<!-- tool_call:studio_read_1 -->")
            appendLine("<!-- tool_call:studio_edit_1 -->")
            appendLine("<!-- tool_call:studio_bash_1 -->")
            appendLine("<!-- tool_call:studio_mcp_1 -->")
            appendLine("### Live Renderer Studio")
            appendLine()
            appendLine("Every element below is rendered by Kirino's real chat pipeline (`ChatFeedCache`, `MarkdownBlockView`, `StepGroupPill`, and `ChatInputBar`).")
            appendLine()
            appendLine("- **Real typography**: respects `uiFont`, `chatFont`, and `monoFont` live")
            appendLine("- **Real surfaces**: reflects bubble style, border radius, blur, and ambient particles")
            appendLine("- **Interactive timeline**: tap the step group above to expand tool cards and connectors")
            appendLine()
            appendLine("```kotlin")
            appendLine("// Studio renders live production widgets under the draft theme")
            appendLine("@Composable")
            appendLine("fun greet(guests: Int = 1): String {")
            appendLine("    return if (guests > 0) \"Welcome, \$guests\" else \"Empty room\"")
            appendLine("}")
            appendLine("```")
            appendLine()
            appendLine("| Surface | Blur | Accent |")
            appendLine("| --- | --- | --- |")
            appendLine("| Chat | Inherited | Primary |")
            appendLine("| Sidebar | 18 dp | Secondary |")
            appendLine("| Sheet | 14 dp | Tertiary |")
            appendLine()
            appendLine("> Swipe right from anywhere to switch scenes or themes; swipe left from anywhere to tweak colors, blur, fonts, and layout.")
        }

        val user1 = ChatMessage(
            id = "studio_u1",
            conversationId = CONV_ID,
            role = MessageRole.USER,
            content = "Can you update the picker cards, run the unit tests, and show a live Kotlin sample?",
            createdAt = BASE_TIME
        )

        val assistantRich = ChatMessage(
            id = "studio_a1",
            conversationId = CONV_ID,
            role = MessageRole.ASSISTANT,
            content = richMarkdown,
            thoughtText = "Inspecting ModelDefaults.kt and PanelOptions.kt first. Then run OpenCodeTranscriptTest and verify the real theme tokens across chat, sidebar, and sheet surfaces.",
            thoughtDurationMs = 3_400L,
            toolCalls = listOf(readTool, editTool, bashTool, mcpTool),
            tokenUsage = TokenUsage(
                promptTokens = 14_280,
                outputTokens = 1_120,
                cachedTokens = 11_900,
                totalTokens = 15_400,
                durationMs = 4_200L,
                model = "Gemini Neon (High)"
            ),
            modelId = "gemini-neon-high",
            createdAt = BASE_TIME + 4_500L
        )

        val user2 = ChatMessage(
            id = "studio_u2",
            conversationId = CONV_ID,
            role = MessageRole.USER,
            content = "Nice, how does a model switch divider and compact reply look?",
            createdAt = BASE_TIME + 65_000L
        )

        val assistant2 = ChatMessage(
            id = "studio_a2",
            conversationId = CONV_ID,
            role = MessageRole.ASSISTANT,
            content = "Model switches insert a `WaveDivider` cleanly above the prompt, and follow-up turns inherit your exact bubble density, link color, and footer telemetry pills.",
            tokenUsage = TokenUsage(
                promptTokens = 15_800,
                outputTokens = 186,
                cachedTokens = 14_100,
                totalTokens = 15_986,
                durationMs = 1_400L,
                model = "Claude Opus 5.5"
            ),
            modelId = "claude-opus-5-5",
            createdAt = BASE_TIME + 68_000L
        )

        return when (scenario) {
            ChatPreviewScenario.RICH -> listOf(user1, assistantRich, user2, assistant2)
            ChatPreviewScenario.THINKING -> listOf(
                user1,
                ChatMessage(
                    id = "studio_a_think",
                    conversationId = CONV_ID,
                    role = MessageRole.ASSISTANT,
                    content = "Here is how the thinking accordion renders with your active `thinking` component material, border, and chat typography.",
                    thoughtText = "1. Check surface contrast against wallpaper.\n2. Confirm muted secondary labels stay legible at 4.5:1.\n3. Verify expand/collapse motion and corner radius.",
                    thoughtDurationMs = 6_800L,
                    tokenUsage = assistantRich.tokenUsage,
                    modelId = "gemini-neon-high",
                    createdAt = BASE_TIME + 5_000L
                )
            )
            ChatPreviewScenario.TOOLS -> listOf(
                user1,
                ChatMessage(
                    id = "studio_a_tools",
                    conversationId = CONV_ID,
                    role = MessageRole.ASSISTANT,
                    content = "<!-- tool_call:studio_read_1 -->\n<!-- tool_call:studio_edit_1 -->\n<!-- tool_call:studio_bash_1 -->\n<!-- tool_call:studio_mcp_1 -->\nAll 4 tool cards finished cleanly. Tap the step group pill above to inspect each card along the timeline rail.",
                    toolCalls = listOf(readTool, editTool, bashTool, mcpTool),
                    tokenUsage = assistantRich.tokenUsage,
                    modelId = "gemini-neon-high",
                    createdAt = BASE_TIME + 5_000L
                )
            )
            ChatPreviewScenario.CODE -> listOf(
                user1,
                ChatMessage(
                    id = "studio_a_code",
                    conversationId = CONV_ID,
                    role = MessageRole.ASSISTANT,
                    content = "```kotlin\n@Stable\nclass StudioDraftState(\n    val theme: AppTheme,\n    val appearance: ThemeAppearance\n) {\n    fun resolvedAccent(): Color = theme.accentColor()\n}\n```\n\nInline tokens like `LocalWindowColors.current.primary` use `monoFont` and `code` tuning.",
                    tokenUsage = assistant2.tokenUsage,
                    modelId = "gemini-neon-high",
                    createdAt = BASE_TIME + 5_000L
                )
            )
            ChatPreviewScenario.CONVERSATION -> listOf(
                user1.copy(content = "How do normal chat bubbles look with this wallpaper and bubble style?"),
                assistant2.copy(
                    id = "studio_a_plain",
                    modelId = "gemini-neon-high",
                    content = "Plain conversation turns highlight bubble opacity, corner radius, border stroke, and reading comfort over your chosen wallpaper and ambient effect."
                ),
                user2,
                assistant2
            )
        }
    }
}
