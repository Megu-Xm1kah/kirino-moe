package ai.antigem.domain.model

/** Which coding agent owns a conversation. Fixed when the conversation is created. */
enum class AgentKind {
    AGY,
    CLAUDE,
    OPENCODE,
    CODEX,
    /** DeepSeek Harness (npm @deepseek-ai/dsh), run by the bridge: any provider, custom ones included (data/agent/dsh). */
    DSH,
    /**
     * fx (the fx-ds ACP agent), run over the bridge's authenticated `/api/fx/acp` WebSocket: one agent process per
     * connection, provider `nano` or `sail` (data/agent/fx).
     */
    FX,
    /** On-device models run by the app itself (LiteRT-LM): plain chat, no tools (data/agent/local). Last in every list. */
    LOCAL
}
