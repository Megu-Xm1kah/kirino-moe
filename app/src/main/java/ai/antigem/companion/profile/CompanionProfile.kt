package ai.antigem.companion.profile

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException

/** Directory names and file names of the portable companion profile. */
const val COMPANION_STORAGE_DIR = ".antigem"
const val COMPANIONS_DIR = "companions"
const val COMPANION_PERSONA_FILE = "persona.md"
const val COMPANION_CONFIG_FILE = "config.json"
const val COMPANION_MEMORY_DIR = "memory"
const val COMPANION_EPISODES_DIR = "episodes"

const val COMPANION_CONFIG_SCHEMA_VERSION = 1
const val MAX_COMPANION_ID_LENGTH = 64
const val MAX_COMPANION_EFFORT_LENGTH = 32

/**
 * Swappable model/harness selection for a companion. Kept in `config.json` so changing the
 * harness, model or pack never touches the persona or any memory file.
 *
 * [effort] is the optional reasoning effort/variant for the selected model; blank uses the
 * harness/model default.
 *
 * [disabledMemoryCategories] is the per-category privacy switch: a category listed here stays on
 * disk (so it can still be inspected, edited and re-enabled) but is left out of rendered context.
 */
@Serializable
data class CompanionConfig(
    val schemaVersion: Int = COMPANION_CONFIG_SCHEMA_VERSION,
    val harness: String = "",
    val model: String = "",
    val pack: String = "",
    val effort: String = "",
    val disabledMemoryCategories: Set<CompanionMemoryCategory> = emptySet()
)

/** The identity and configuration of one companion, assembled from `persona.md` and `config.json`. */
data class CompanionProfile(
    val id: String,
    val persona: String = "",
    val config: CompanionConfig = CompanionConfig()
)

/**
 * Personal companion memory categories. Each markdown category has one file under `memory/`;
 * [EPISODES] is the `memory/episodes/` directory of dated `YYYY-MM-DD.md` recap files.
 */
@Serializable
enum class CompanionMemoryCategory(val fileName: String, val sectionTitle: String) {
    @SerialName("preferences")
    PREFERENCES("preferences.md", "Preferences"),

    @SerialName("relationships")
    RELATIONSHIPS("relationships.md", "Relationships"),

    @SerialName("ongoing")
    ONGOING("ongoing.md", "Ongoing"),

    @SerialName("episodes")
    EPISODES("episodes", "Episodes");

    val isMarkdownFile: Boolean get() = this != EPISODES

    companion object {
        /** The categories stored as a single file directly under `memory/`. */
        val markdownFiles: List<CompanionMemoryCategory> = listOf(PREFERENCES, RELATIONSHIPS, ONGOING)
    }
}

class InvalidCompanionIdException(val id: String) :
    IllegalArgumentException("Invalid companion id: \"$id\"")

open class CompanionStorageException(message: String, cause: Throwable? = null) :
    IOException(message, cause)

class CompanionLimitException(val file: File, val maxBytes: Int) :
    CompanionStorageException("${file.path} exceeds the $maxBytes-byte limit")
