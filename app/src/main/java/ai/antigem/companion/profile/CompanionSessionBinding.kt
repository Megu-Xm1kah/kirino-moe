package ai.antigem.companion.profile

import kotlinx.serialization.Serializable

const val COMPANION_SESSIONS_DIR = "sessions"
const val COMPANION_SESSION_BINDING_FILE = "active.json"
const val MAX_SESSION_BINDING_BYTES = 16 * 1024
const val MAX_SESSION_BINDING_FIELD_LENGTH = 512

/**
 * Metadata-only pointer from one companion profile to an explicitly created companion session.
 * Only opaque identifiers belong here: never transcripts, status, persona, secrets or user content.
 * Store-mediated harness/model changes invalidate this metadata (never backend conversations).
 */
@Serializable
data class CompanionSessionBinding(
    val harness: String,
    val model: String,
    val hostKey: String,
    val conversationId: String
)
