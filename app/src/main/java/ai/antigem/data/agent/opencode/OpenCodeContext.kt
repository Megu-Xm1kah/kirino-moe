package ai.antigem.data.agent.opencode

/**
 * What the open chat's context window holds, read from OpenCode's own breakdown
 * (`GET /experimental/session/{id}/context/usage`): the tokens it counts, the window of the model the chat
 * runs on now, where OpenCode compacts, and what fills it.
 */
data class OpenCodeContextUsage(
    /** Tokens the next step would send, as OpenCode estimates them (system prompt, tools and messages). */
    val used: Long,
    /** The context window of the chat's model, in tokens. */
    val limit: Long,
    /** The size at which OpenCode compacts this chat (0 when it did not say). */
    val compactionTrigger: Long,
    /** What fills the window, biggest first. */
    val buckets: List<Bucket>
) {
    /** How full the window is (over 1 once the chat outgrows its model). */
    val fraction: Double get() = if (limit > 0) used.toDouble() / limit else 0.0

    /** One part of the window: OpenCode's bucket id ("shell", "chat", "skills"…), its tokens and item count. */
    data class Bucket(val id: String, val tokens: Long, val count: Int)
}
