package ai.antigem.companion.profile

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

const val MAX_PERSONA_BYTES = 64 * 1024
const val MAX_CONFIG_BYTES = 64 * 1024
const val MAX_MEMORY_BYTES = 128 * 1024
const val MAX_EPISODE_BYTES = 128 * 1024
const val MAX_EPISODE_FILES = 4096
const val DEFAULT_EPISODE_PAGE_SIZE = 30
const val MAX_EPISODE_PAGE_SIZE = 200
const val MAX_BRAIN_FIELD_LENGTH = 256

internal const val PROFILE_TRANSACTION_DIR = ".profile-txn"
internal const val PROFILE_TRANSACTION_JOURNAL = "journal"
internal const val PROFILE_TRANSACTION_PERSONA_BACKUP = "persona.old"
internal const val PROFILE_TRANSACTION_CONFIG_BACKUP = "config.old"
internal const val PROFILE_TRANSACTION_PERSONA_STAGE = "persona.new"
internal const val PROFILE_TRANSACTION_CONFIG_STAGE = "config.new"

private const val PROFILE_CREATE_STAGING_PREFIX = ".staging-"
private const val PROFILE_LOCK_STRIPES = 64
private const val READ_BUFFER_BYTES = 8 * 1024
private val COMPANION_ID_REGEX = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")
private val EPISODE_DATE_REGEX = Regex("\\d{4}-\\d{2}-\\d{2}")
private val EPISODE_FILE_REGEX = Regex("(\\d{4}-\\d{2}-\\d{2})\\.md")

/**
 * Disk-backed companion profile and personal memory under `<home>/.antigem/companions/<id>/`.
 *
 * Storage layout:
 * ```text
 * persona.md
 * config.json
 * memory/preferences.md
 * memory/relationships.md
 * memory/ongoing.md
 * memory/episodes/YYYY-MM-DD.md
 * ```
 *
 * Reads never create directories or files. All paths are kept inside the companion directory,
 * symlinks on the managed path are refused, reads are byte-bounded and strictly UTF-8 decoded,
 * writes are replaced atomically, and all operations for one companion are serialized by a
 * process-wide bounded striped lock keyed by normalized home and companion ID.
 */
class CompanionStore internal constructor(
    home: File,
    private val beforeProfileFileReplace: ((File) -> Unit)?
) {
    constructor(home: File) : this(home, null)

    private val homeRoot: File = home.absoluteFile.normalize()
    private val companionsRoot: File = File(File(homeRoot, COMPANION_STORAGE_DIR), COMPANIONS_DIR)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val sessionJson = Json { encodeDefaults = true; prettyPrint = true }

    // ---- Profile ----

    /**
     * Reads the companion profile, or returns null when the companion directory does not exist.
     * A missing `persona.md` or `config.json` yields an empty persona or default config, without
     * creating either file.
     */
    suspend fun readProfile(id: String): CompanionProfile? = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        withProfileLock(id) { ctx ->
            val dir = companionDirectory(id)
            guardPath(dir)
            val dirPath = dir.toPath()
            if (!Files.exists(dirPath, LinkOption.NOFOLLOW_LINKS)) {
                null
            } else {
                if (!Files.isDirectory(dirPath, LinkOption.NOFOLLOW_LINKS)) {
                    throw CompanionStorageException("Companion path is not a directory: ${dir.path}")
                }
                CompanionProfile(
                    id = id,
                    persona = readTextLocked(ctx, personaFile(id), MAX_PERSONA_BYTES) ?: "",
                    config = readConfigLocked(ctx, id) ?: CompanionConfig()
                )
            }
        }
    }

    /** Reads `persona.md`, or null when it is missing. Does not create anything. */
    suspend fun readPersona(id: String): String? = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        withProfileLock(id) { ctx -> readTextLocked(ctx, personaFile(id), MAX_PERSONA_BYTES) }
    }

    /** Writes `persona.md` atomically. */
    suspend fun writePersona(id: String, persona: String) = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        withProfileLock(id) { ctx ->
            writeTextLocked(ctx, personaFile(id), persona, MAX_PERSONA_BYTES)
        }
    }

    /** Reads `config.json`, or null when it is missing. Does not create anything. */
    suspend fun readConfig(id: String): CompanionConfig? = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        withProfileLock(id) { ctx -> readConfigLocked(ctx, id) }
    }

    /**
     * Writes `config.json` atomically without touching the persona or memory. Changing the
     * profile's `harness` or `model` invalidates the `sessions/active.json` metadata binding
     * (never backend conversations); pack/privacy-only edits preserve it.
     */
    suspend fun writeConfig(id: String, config: CompanionConfig) = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        withProfileLock(id) { ctx ->
            val oldConfig = readConfigLocked(ctx, id)
            writeConfigWithBindingInvalidationLocked(ctx, id, oldConfig, config)
        }
    }

    /**
     * Swaps only the harness and model of an existing profile. The current pack, schema version
     * and every privacy field (including disabled memory categories) are preserved. Runs under
     * the same per-profile lock as context reads and other config writes. A harness/model change
     * invalidates the `sessions/active.json` metadata binding (never backend conversations);
     * rewriting the same harness/model preserves it.
     *
     * Rejects an absent profile with [CompanionStorageException] and blank, control-character,
     * overlong or edge-whitespace [harness]/[model] values with [IllegalArgumentException].
     */
    suspend fun updateBrain(id: String, harness: String, model: String): CompanionConfig =
        withContext(Dispatchers.IO) {
            validateCompanionId(id)
            validateBrainField("harness", harness)
            validateBrainField("model", model)
            withProfileLock(id) { ctx ->
                val dir = companionDirectory(id)
                guardPath(dir)
                val dirPath = dir.toPath()
                if (!Files.exists(dirPath, LinkOption.NOFOLLOW_LINKS)) {
                    throw CompanionStorageException("Companion profile does not exist: $id")
                }
                if (!Files.isDirectory(dirPath, LinkOption.NOFOLLOW_LINKS)) {
                    throw CompanionStorageException("Companion path is not a directory: ${dir.path}")
                }
                val current = readConfigLocked(ctx, id) ?: CompanionConfig()
                val updated = current.copy(harness = harness, model = model)
                writeConfigWithBindingInvalidationLocked(ctx, id, current, updated)
                updated
            }
        }

    /**
     * Explicitly provisions a companion profile only when nothing exists for its ID yet.
     *
     * The ID, persona size and config are validated before any directory or file is touched.
     * An existing profile directory is never overwritten, even if it only contains some of the
     * expected files. Returns true only when this call created the profile; false when a profile
     * already existed (including a partial one). On failure or cancellation, only files created
     * by this call are rolled back.
     */
    suspend fun createIfAbsent(profile: CompanionProfile): Boolean = withContext(Dispatchers.IO) {
        validateCompanionId(profile.id)
        val personaFile = personaFile(profile.id)
        val configFile = configFile(profile.id)
        val configText = encodeConfig(configFile, profile.config)
        validateTextSizeForWrite(personaFile, profile.persona, MAX_PERSONA_BYTES)
        validateTextSizeForWrite(configFile, configText, MAX_CONFIG_BYTES)

        withProfileLock(profile.id) { ctx ->
            val dir = companionDirectory(profile.id)
            guardPath(dir)
            val dirPath = dir.toPath()
            if (Files.exists(dirPath, LinkOption.NOFOLLOW_LINKS)) {
                return@withProfileLock false
            }
            val parent = dir.parentFile
                ?: throw CompanionStorageException("Companion directory has no parent: ${dir.path}")
            guardPath(parent)
            if (!parent.exists()) {
                if (!parent.mkdirs() && !parent.isDirectory) {
                    throw CompanionStorageException("Unable to create directory: ${parent.path}")
                }
            } else if (!parent.isDirectory) {
                throw CompanionStorageException("Expected a directory: ${parent.path}")
            }
            guardPath(dir)
            try {
                Files.createDirectory(dirPath)
            } catch (e: FileAlreadyExistsException) {
                return@withProfileLock false
            } catch (e: IOException) {
                throw CompanionStorageException("Unable to create companion directory: ${dir.path}", e)
            }

            var createdPersona = false
            var createdConfig = false
            try {
                ctx.ensureActive()
                writeTextLocked(ctx, personaFile, profile.persona, MAX_PERSONA_BYTES)
                createdPersona = true
                ctx.ensureActive()
                writeTextLocked(ctx, configFile, configText, MAX_CONFIG_BYTES)
                createdConfig = true
                true
            } catch (e: Throwable) {
                val rollbackErrors = mutableListOf<Throwable>()
                if (createdPersona) rollbackCreatedFile(personaFile)?.let { rollbackErrors += it }
                if (createdConfig) rollbackCreatedFile(configFile)?.let { rollbackErrors += it }
                try {
                    Files.deleteIfExists(dirPath)
                } catch (e2: DirectoryNotEmptyException) {
                    // Another actor added files; leave the directory alone.
                } catch (e2: IOException) {
                    rollbackErrors += e2
                }
                rollbackErrors.forEach { e.addSuppressed(it) }
                throw e
            }
        }
    }

    /**
     * Compare-and-save of a complete profile (`persona.md` + `config.json`) under one per-profile
     * lock.
     *
     * With `expected == null` this is create-only: returns false if any profile directory exists,
     * including a partial one. Otherwise the current complete profile must equal [expected], or the
     * method returns false without writing. The desired persona and config are validated and staged
     * first; the two production files are then replaced as one journaled transaction. Replacing an
     * existing profile keeps both files consistent on failure or cancellation: the previous data is
     * restored, or an unfinished transaction is recovered/fails closed on the next locked access.
     * Changing `harness` or `model` also invalidates the session-binding metadata (never backend
     * conversations); unrelated persona, pack and privacy changes preserve it.
     */
    suspend fun saveProfileSettings(
        expected: CompanionProfile?,
        desired: CompanionProfile
    ): Boolean = withContext(Dispatchers.IO) {
        validateCompanionId(desired.id)
        if (expected != null && expected.id != desired.id) {
            throw IllegalArgumentException("expected.id must match desired.id")
        }
        val configFile = configFile(desired.id)
        val personaFile = personaFile(desired.id)
        val configText = encodeConfig(configFile, desired.config)
        validateTextSizeForWrite(personaFile, desired.persona, MAX_PERSONA_BYTES)
        validateTextSizeForWrite(configFile, configText, MAX_CONFIG_BYTES)

        withProfileLock(desired.id) { ctx ->
            if (expected == null) {
                createProfileAtomicallyLocked(ctx, desired, configText)
            } else {
                saveExistingProfileLocked(ctx, expected, desired, configText)
            }
        }
    }

    /**
     * Enables or disables one memory category in `config.json` (read-modify-write, serialized with
     * context reads, forgets and other writes for the same companion). The category's files stay
     * untouched.
     */
    suspend fun setMemoryCategoryDisabled(
        id: String,
        category: CompanionMemoryCategory,
        disabled: Boolean
    ): CompanionConfig = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        withProfileLock(id) { ctx ->
            val file = configFile(id)
            guardPath(file)
            val current = readConfigLocked(ctx, id) ?: CompanionConfig()
            val next = current.copy(
                disabledMemoryCategories = if (disabled) {
                    current.disabledMemoryCategories + category
                } else {
                    current.disabledMemoryCategories - category
                }
            )
            writeTextLocked(ctx, file, encodeConfig(file, next), MAX_CONFIG_BYTES)
            next
        }
    }

    // ---- Session binding ----

    /**
     * Reads the persisted session binding for [id], or null when no binding exists or the stored
     * binding is stale for the profile's current harness/model.
     *
     * A stale binding (stored harness/model no longer matching `config.json`) is never returned
     * and is never auto-reused after a profile harness/model switch. It is left untouched on disk;
     * [compareAndSetSessionBinding] with `expected == null` may replace or clear it explicitly.
     * Missing profiles/bindings return null without creating storage. Malformed metadata fails
     * closed with [CompanionStorageException].
     */
    suspend fun readSessionBinding(id: String): CompanionSessionBinding? =
        withContext(Dispatchers.IO) {
            validateCompanionId(id)
            withProfileLock(id) { ctx ->
                val stored = readStoredSessionBindingLocked(ctx, id) ?: return@withProfileLock null
                val config = readCurrentProfileConfigLocked(ctx, id) ?: return@withProfileLock null
                if (isCurrentSessionBinding(stored, config)) stored else null
            }
        }

    /**
     * Compare-and-sets the metadata-only `sessions/active.json` binding for an existing profile
     * under the shared per-profile lock.
     *
     * - `expected` is compared exactly against the current effective binding, including
     *   [CompanionSessionBinding.hostKey]. A stale stored binding is treated as `null` (no active
     *   binding) so it can be explicitly replaced or cleared with `expected == null`.
     * - A mismatched expected value returns false without writing.
     * - `desired == null` clears only this metadata file; it never deletes backend sessions or
     *   any other file.
     * - A non-null `desired` must match the current profile's `harness` and `model`; otherwise
     *   [IllegalStateException] is thrown. An absent profile is rejected with
     *   [CompanionStorageException]. Invalid/blank/overlong/control-character fields throw
     *   [IllegalArgumentException].
     * - Writes are atomic, bounded and strictly UTF-8 encoded; malformed existing metadata fails
     *   closed and is never overwritten.
     */
    suspend fun compareAndSetSessionBinding(
        id: String,
        expected: CompanionSessionBinding?,
        desired: CompanionSessionBinding?
    ): Boolean = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        if (desired != null) validateSessionBindingFields(desired)
        withProfileLock(id) { ctx ->
            val stored = readStoredSessionBindingLocked(ctx, id)
            val config = readCurrentProfileConfigLocked(ctx, id)
            val effectiveCurrent = if (
                stored != null && config != null && isCurrentSessionBinding(stored, config)
            ) {
                stored
            } else {
                null
            }
            if (effectiveCurrent != expected) return@withProfileLock false
            val file = sessionBindingFile(id)
            if (desired == null) {
                if (stored != null) deleteFileLocked(ctx, file)
                true
            } else {
                if (config == null) {
                    throw CompanionStorageException("Companion profile does not exist: $id")
                }
                if (desired.harness != config.harness || desired.model != config.model) {
                    throw IllegalStateException(
                        "Companion session binding harness/model does not match the current profile: $id"
                    )
                }
                val text = try {
                    sessionJson.encodeToString(CompanionSessionBinding.serializer(), desired)
                } catch (e: SerializationException) {
                    throw CompanionStorageException("Unable to encode companion session binding: ${file.path}", e)
                }
                writeTextLocked(ctx, file, text + "\n", MAX_SESSION_BINDING_BYTES)
                true
            }
        }
    }

    // ---- Memory ----

    /** Reads every memory file into an immutable snapshot. Missing files are empty; nothing is created. */
    suspend fun readMemory(id: String): CompanionMemory = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        withProfileLock(id) { ctx -> readMemoryLocked(ctx, id) }
    }

    /** Reads one markdown memory file, or null when it is missing. */
    suspend fun readMemoryCategory(id: String, category: CompanionMemoryCategory): String? =
        withContext(Dispatchers.IO) {
            validateCompanionId(id)
            requireMarkdownCategory(category)
            withProfileLock(id) { ctx ->
                readTextLocked(ctx, memoryFile(id, category), MAX_MEMORY_BYTES)
            }
        }

    /** Replaces one markdown memory file atomically. */
    suspend fun writeMemory(
        id: String,
        category: CompanionMemoryCategory,
        content: String
    ) = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        requireMarkdownCategory(category)
        withProfileLock(id) { ctx ->
            writeTextLocked(ctx, memoryFile(id, category), content, MAX_MEMORY_BYTES)
        }
    }

    /** Appends to one markdown memory file atomically, serialized with other operations on that companion. */
    suspend fun appendMemory(
        id: String,
        category: CompanionMemoryCategory,
        text: String
    ) = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        requireMarkdownCategory(category)
        withProfileLock(id) { ctx ->
            mutateTextLocked(ctx, memoryFile(id, category), MAX_MEMORY_BYTES) { existing ->
                appendText(existing ?: "", text)
            }
        }
    }

    /**
     * Explicitly forgets one category. Markdown categories delete their file; [CompanionMemoryCategory.EPISODES]
     * deletes all dated episode files (non-episode files are left alone). Returns true when anything was deleted.
     * Serialized with context reads and privacy config edits for the same companion.
     */
    suspend fun forgetMemory(id: String, category: CompanionMemoryCategory): Boolean =
        withContext(Dispatchers.IO) {
            validateCompanionId(id)
            withProfileLock(id) { ctx ->
                if (category == CompanionMemoryCategory.EPISODES) {
                    forgetAllEpisodes(ctx, id)
                } else {
                    deleteFileLocked(ctx, memoryFile(id, category))
                }
            }
        }

    /** Reads all dated episodes sorted oldest to newest. Missing directory yields an empty list. */
    suspend fun readEpisodes(id: String): List<CompanionEpisode> = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        withProfileLock(id) { ctx -> readEpisodesLocked(ctx, id) }
    }

    /**
     * Lists dated episode files newest first without reading any episode content, writing or
     * creating directories. Only pages strictly before [beforeExclusive] (when provided), up to
     * [limit] clamped to [MAX_EPISODE_PAGE_SIZE]. Symlinks and non-regular dated entries are
     * skipped. Missing profiles or episode directories yield an empty list.
     */
    suspend fun listEpisodeDates(
        id: String,
        beforeExclusive: LocalDate? = null,
        limit: Int = DEFAULT_EPISODE_PAGE_SIZE
    ): List<LocalDate> = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        if (beforeExclusive != null) validateEpisodeDate(beforeExclusive)
        require(limit >= 0) { "limit must not be negative" }
        withProfileLock(id) { ctx ->
            ctx.ensureActive()
            val dated = listEpisodeFilesLocked(ctx, id)
            val pageSize = limit.coerceAtMost(MAX_EPISODE_PAGE_SIZE)
            if (pageSize == 0) {
                emptyList()
            } else {
                dated.asReversed()
                    .asSequence()
                    .filter { (date, _) -> beforeExclusive?.let { date.isBefore(it) } ?: true }
                    .filter { (_, file) -> isSafeEpisodeEntry(file) }
                    .map { it.first }
                    .take(pageSize)
                    .toList()
            }
        }
    }

    /** Reads one dated episode, or null when it is missing. */
    suspend fun readEpisode(id: String, date: LocalDate): String? = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        validateEpisodeDate(date)
        withProfileLock(id) { ctx ->
            readTextLocked(ctx, episodeFile(id, date), MAX_EPISODE_BYTES)
        }
    }

    /** Writes one dated episode atomically, replacing the same date. */
    suspend fun writeEpisode(id: String, date: LocalDate, content: String) = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        validateEpisodeDate(date)
        withProfileLock(id) { ctx ->
            writeTextLocked(ctx, episodeFile(id, date), content, MAX_EPISODE_BYTES)
        }
    }

    /** Appends to one dated episode atomically, creating it when absent. */
    suspend fun appendEpisode(id: String, date: LocalDate, text: String) = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        validateEpisodeDate(date)
        withProfileLock(id) { ctx ->
            mutateTextLocked(ctx, episodeFile(id, date), MAX_EPISODE_BYTES) { existing ->
                appendText(existing ?: "", text)
            }
        }
    }

    /** Forgets one dated episode. Returns true when the file existed and was deleted. */
    suspend fun forgetEpisode(id: String, date: LocalDate): Boolean = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        validateEpisodeDate(date)
        withProfileLock(id) { ctx ->
            deleteFileLocked(ctx, episodeFile(id, date))
        }
    }

    // ---- Context ----

    /**
     * Renders persona and active memory into bounded context. Disabled categories are filtered
     * before any disk read, and the episode directory is not touched when episodes are disabled or
     * [maxEpisodes] is zero. Newest dated episode files are chosen before their contents are read.
     * Returns null when the companion profile directory does not exist.
     */
    suspend fun readContext(
        id: String,
        maxEpisodes: Int = DEFAULT_MAX_CONTEXT_EPISODES,
        maxBytes: Int = DEFAULT_MAX_CONTEXT_BYTES
    ): String? = withContext(Dispatchers.IO) {
        require(maxEpisodes >= 0) { "maxEpisodes must not be negative" }
        require(maxBytes >= 0) { "maxBytes must not be negative" }
        validateCompanionId(id)
        withProfileLock(id) { ctx ->
            val dir = companionDirectory(id)
            guardPath(dir)
            val dirPath = dir.toPath()
            if (!Files.exists(dirPath, LinkOption.NOFOLLOW_LINKS)) {
                null
            } else {
                if (!Files.isDirectory(dirPath, LinkOption.NOFOLLOW_LINKS)) {
                    throw CompanionStorageException("Companion path is not a directory: ${dir.path}")
                }
                val byteBudget = maxBytes.coerceAtMost(MAX_CONTEXT_BYTES)
                if (byteBudget == 0) {
                    ""
                } else {
                    val episodeLimit = maxEpisodes.coerceAtMost(MAX_CONTEXT_EPISODES)
                    val config = readConfigLocked(ctx, id) ?: CompanionConfig()
                    val disabled = config.disabledMemoryCategories
                    val persona = readUtf8PrefixLocked(ctx, personaFile(id), byteBudget) ?: ""
                    val preferences = if (CompanionMemoryCategory.PREFERENCES in disabled) {
                        ""
                    } else {
                        readUtf8PrefixLocked(
                            ctx,
                            memoryFile(id, CompanionMemoryCategory.PREFERENCES),
                            byteBudget
                        ) ?: ""
                    }
                    val relationships = if (CompanionMemoryCategory.RELATIONSHIPS in disabled) {
                        ""
                    } else {
                        readUtf8PrefixLocked(
                            ctx,
                            memoryFile(id, CompanionMemoryCategory.RELATIONSHIPS),
                            byteBudget
                        ) ?: ""
                    }
                    val ongoing = if (CompanionMemoryCategory.ONGOING in disabled) {
                        ""
                    } else {
                        readUtf8PrefixLocked(
                            ctx,
                            memoryFile(id, CompanionMemoryCategory.ONGOING),
                            byteBudget
                        ) ?: ""
                    }
                    val episodes = if (
                        CompanionMemoryCategory.EPISODES in disabled || episodeLimit == 0
                    ) {
                        emptyList()
                    } else {
                        readNewestEpisodesPrefixLocked(ctx, id, episodeLimit, byteBudget)
                    }
                    renderCompanionContext(
                        persona = persona,
                        memory = CompanionMemory(
                            preferences = preferences,
                            relationships = relationships,
                            ongoing = ongoing,
                            episodes = episodes
                        ),
                        disabledCategories = disabled,
                        maxEpisodes = episodeLimit,
                        maxBytes = byteBudget
                    )
                }
            }
        }
    }

    // ---- Locked memory helpers ----

    private fun readMemoryLocked(ctx: CoroutineContext, id: String): CompanionMemory {
        ctx.ensureActive()
        val dir = memoryDirectory(id)
        guardPath(dir)
        val dirPath = dir.toPath()
        if (!Files.exists(dirPath, LinkOption.NOFOLLOW_LINKS)) return CompanionMemory()
        if (!Files.isDirectory(dirPath, LinkOption.NOFOLLOW_LINKS)) {
            throw CompanionStorageException("Companion memory path is not a directory: ${dir.path}")
        }
        return CompanionMemory(
            preferences = readTextLocked(ctx, memoryFile(id, CompanionMemoryCategory.PREFERENCES), MAX_MEMORY_BYTES) ?: "",
            relationships = readTextLocked(ctx, memoryFile(id, CompanionMemoryCategory.RELATIONSHIPS), MAX_MEMORY_BYTES) ?: "",
            ongoing = readTextLocked(ctx, memoryFile(id, CompanionMemoryCategory.ONGOING), MAX_MEMORY_BYTES) ?: "",
            episodes = readEpisodesLocked(ctx, id)
        )
    }

    private fun readEpisodesLocked(ctx: CoroutineContext, id: String): List<CompanionEpisode> {
        val dated = listEpisodeFilesLocked(ctx, id)
        return dated.map { (date, file) ->
            ctx.ensureActive()
            CompanionEpisode(
                date = date.toString(),
                content = readTextLocked(ctx, file, MAX_EPISODE_BYTES) ?: ""
            )
        }
    }

    /** Lists valid dated episode files oldest-to-newest without reading their contents. */
    private fun listEpisodeFilesLocked(
        ctx: CoroutineContext,
        id: String
    ): List<Pair<LocalDate, File>> {
        ctx.ensureActive()
        val dir = episodesDirectory(id)
        guardPath(dir)
        val dirPath = dir.toPath()
        if (!Files.exists(dirPath, LinkOption.NOFOLLOW_LINKS)) return emptyList()
        if (!Files.isDirectory(dirPath, LinkOption.NOFOLLOW_LINKS)) {
            throw CompanionStorageException("Companion episodes path is not a directory: ${dir.path}")
        }
        val files = dir.listFiles()
            ?: throw CompanionStorageException("Unable to list companion episodes: ${dir.path}")
        val dated = files.mapNotNull { file ->
            val match = EPISODE_FILE_REGEX.matchEntire(file.name) ?: return@mapNotNull null
            val date = parseEpisodeDateOrNull(match.groupValues[1]) ?: return@mapNotNull null
            date to file
        }.sortedBy { it.first }
        if (dated.size > MAX_EPISODE_FILES) {
            throw CompanionStorageException("Too many episode files (${dated.size}) in ${dir.path}")
        }
        return dated
    }

    /** Chooses the newest [maxEpisodes] dated files before reading any of their contents. */
    private fun readNewestEpisodesPrefixLocked(
        ctx: CoroutineContext,
        id: String,
        maxEpisodes: Int,
        maxBytes: Int
    ): List<CompanionEpisode> {
        val dated = listEpisodeFilesLocked(ctx, id)
        return dated.takeLast(maxEpisodes).map { (date, file) ->
            ctx.ensureActive()
            CompanionEpisode(
                date = date.toString(),
                content = readUtf8PrefixLocked(ctx, file, maxBytes) ?: ""
            )
        }
    }

    private fun forgetAllEpisodes(ctx: CoroutineContext, id: String): Boolean {
        val dated = listEpisodeFilesLocked(ctx, id)
        var deleted = false
        for ((_, file) in dated) {
            if (deleteFileLocked(ctx, file)) deleted = true
        }
        return deleted
    }

    // ---- Config encoding ----

    private fun readConfigLocked(ctx: CoroutineContext, id: String): CompanionConfig? {
        val file = configFile(id)
        val text = readTextLocked(ctx, file, MAX_CONFIG_BYTES) ?: return null
        return decodeConfig(file, text)
    }

    private fun decodeConfig(file: File, text: String): CompanionConfig {
        val config = try {
            json.decodeFromString(CompanionConfig.serializer(), text)
        } catch (e: SerializationException) {
            throw CompanionStorageException("Invalid companion config: ${file.path}", e)
        }
        if (config.schemaVersion != COMPANION_CONFIG_SCHEMA_VERSION) {
            throw CompanionStorageException(
                "Unsupported companion config schema version ${config.schemaVersion}: ${file.path}"
            )
        }
        return config
    }

    private fun encodeConfig(file: File, config: CompanionConfig): String {
        if (config.schemaVersion != COMPANION_CONFIG_SCHEMA_VERSION) {
            throw CompanionStorageException(
                "Unsupported companion config schema version ${config.schemaVersion}: ${file.path}"
            )
        }
        return json.encodeToString(CompanionConfig.serializer(), config) + "\n"
    }

    // ---- Compare-and-save transactions ----

    /** Stages a complete new profile in a sibling directory and publishes it with one rename. */
    private fun createProfileAtomicallyLocked(
        ctx: CoroutineContext,
        desired: CompanionProfile,
        configText: String
    ): Boolean {
        val id = desired.id
        val dir = companionDirectory(id)
        guardPath(dir)
        val dirPath = dir.toPath()
        if (Files.exists(dirPath, LinkOption.NOFOLLOW_LINKS)) return false
        val parent = dir.parentFile
            ?: throw CompanionStorageException("Companion directory has no parent: ${dir.path}")
        guardPath(parent)
        if (!parent.exists()) {
            if (!parent.mkdirs() && !parent.isDirectory) {
                throw CompanionStorageException("Unable to create directory: ${parent.path}")
            }
        } else if (!parent.isDirectory) {
            throw CompanionStorageException("Expected a directory: ${parent.path}")
        }
        guardPath(dir)
        val staging = File(parent, "$PROFILE_CREATE_STAGING_PREFIX$id-${UUID.randomUUID()}")
        guardPath(staging)
        var moved = false
        try {
            try {
                Files.createDirectory(staging.toPath())
            } catch (e: IOException) {
                throw CompanionStorageException("Unable to create staging directory: ${staging.path}", e)
            }
            ctx.ensureActive()
            writeTextLocked(
                ctx,
                File(staging, COMPANION_PERSONA_FILE),
                desired.persona,
                MAX_PERSONA_BYTES
            )
            ctx.ensureActive()
            writeTextLocked(
                ctx,
                File(staging, COMPANION_CONFIG_FILE),
                configText,
                MAX_CONFIG_BYTES
            )
            ctx.ensureActive()
            try {
                try {
                    Files.move(staging.toPath(), dirPath, StandardCopyOption.ATOMIC_MOVE)
                } catch (e: AtomicMoveNotSupportedException) {
                    Files.move(staging.toPath(), dirPath)
                }
                moved = true
            } catch (e: FileAlreadyExistsException) {
                // Another actor created the profile first; leave it untouched.
            } catch (e: IOException) {
                throw CompanionStorageException("Unable to create companion profile: ${dir.path}", e)
            }
            return moved
        } catch (e: Throwable) {
            try {
                if (!moved) cleanupOwnedDirectory(EmptyCoroutineContext, staging)
            } catch (cleanupError: Throwable) {
                e.addSuppressed(cleanupError)
            }
            throw e
        } finally {
            if (!moved) {
                try {
                    cleanupOwnedDirectory(EmptyCoroutineContext, staging)
                } catch (_: Throwable) {
                    // Best effort: a no-journal staging directory is ignored by profile reads.
                }
            }
        }
    }

    /**
     * Writes a config while invalidating the metadata session binding only when harness/model
     * actually changes. Binding invalidation is committed before the config replacement; if the
     * config write fails, the binding metadata is restored best-effort.
     */
    private fun writeConfigWithBindingInvalidationLocked(
        ctx: CoroutineContext,
        id: String,
        oldConfig: CompanionConfig?,
        newConfig: CompanionConfig
    ) {
        val file = configFile(id)
        val text = encodeConfig(file, newConfig)
        val brainChanged = oldConfig == null ||
            oldConfig.harness != newConfig.harness ||
            oldConfig.model != newConfig.model
        if (!brainChanged) {
            writeTextLocked(ctx, file, text, MAX_CONFIG_BYTES)
            return
        }
        val bindingFile = sessionBindingFile(id)
        val bindingBackup = readTextLocked(ctx, bindingFile, MAX_SESSION_BINDING_BYTES)
        if (bindingBackup != null) {
            deleteFileLocked(ctx, bindingFile)
        }
        try {
            writeTextLocked(ctx, file, text, MAX_CONFIG_BYTES)
        } catch (e: Throwable) {
            if (bindingBackup != null) {
                try {
                    writeTextLocked(
                        EmptyCoroutineContext,
                        bindingFile,
                        bindingBackup,
                        MAX_SESSION_BINDING_BYTES
                    )
                } catch (restoreError: Throwable) {
                    e.addSuppressed(restoreError)
                }
            }
            throw e
        }
    }

    /** Updates an existing complete profile if and only if it still matches [expected]. */
    private fun saveExistingProfileLocked(
        ctx: CoroutineContext,
        expected: CompanionProfile,
        desired: CompanionProfile,
        configText: String
    ): Boolean {
        val id = desired.id
        val dir = companionDirectory(id)
        guardPath(dir)
        val dirPath = dir.toPath()
        if (!Files.exists(dirPath, LinkOption.NOFOLLOW_LINKS)) return false
        if (!Files.isDirectory(dirPath, LinkOption.NOFOLLOW_LINKS)) {
            throw CompanionStorageException("Companion path is not a directory: ${dir.path}")
        }
        val personaTarget = personaFile(id)
        val configTarget = configFile(id)
        val currentPersona = readTextLocked(ctx, personaTarget, MAX_PERSONA_BYTES) ?: return false
        val currentConfigText = readTextLocked(ctx, configTarget, MAX_CONFIG_BYTES) ?: return false
        val currentConfig = decodeConfig(configTarget, currentConfigText)
        val current = CompanionProfile(id, currentPersona, currentConfig)
        if (current != expected) return false
        if (current == desired) return true

        val txnDir = File(dir, PROFILE_TRANSACTION_DIR)
        guardPath(txnDir)
        val txnPath = txnDir.toPath()
        if (Files.exists(txnPath, LinkOption.NOFOLLOW_LINKS)) {
            throw CompanionStorageException("Unfinished companion profile transaction: ${txnDir.path}")
        }
        try {
            Files.createDirectory(txnPath)
        } catch (e: IOException) {
            throw CompanionStorageException("Unable to create transaction directory: ${txnDir.path}", e)
        }
        val stagePersona = File(txnDir, PROFILE_TRANSACTION_PERSONA_STAGE)
        val stageConfig = File(txnDir, PROFILE_TRANSACTION_CONFIG_STAGE)
        val backupPersona = File(txnDir, PROFILE_TRANSACTION_PERSONA_BACKUP)
        val backupConfig = File(txnDir, PROFILE_TRANSACTION_CONFIG_BACKUP)
        val journal = File(txnDir, PROFILE_TRANSACTION_JOURNAL)
        val brainChanged = currentConfig.harness != desired.config.harness ||
            currentConfig.model != desired.config.model
        var bindingBackup: String? = null
        var bindingInvalidated = false
        try {
            ctx.ensureActive()
            writeTextLocked(ctx, stagePersona, desired.persona, MAX_PERSONA_BYTES)
            writeTextLocked(ctx, stageConfig, configText, MAX_CONFIG_BYTES)
            writeTextLocked(ctx, backupPersona, currentPersona, MAX_PERSONA_BYTES)
            writeTextLocked(ctx, backupConfig, currentConfigText, MAX_CONFIG_BYTES)
            if (brainChanged) {
                val bindingFile = sessionBindingFile(id)
                val existingBinding = readTextLocked(ctx, bindingFile, MAX_SESSION_BINDING_BYTES)
                if (existingBinding != null) {
                    bindingBackup = existingBinding
                    bindingInvalidated = true
                    deleteFileLocked(ctx, bindingFile)
                }
            }
            ctx.ensureActive()
            writeTextLocked(ctx, journal, "prepared\n", 64)
            ctx.ensureActive()
            replaceProfileFileLocked(ctx, stagePersona, personaTarget)
            ctx.ensureActive()
            replaceProfileFileLocked(ctx, stageConfig, configTarget)
            try {
                Files.deleteIfExists(journal.toPath())
            } catch (e: IOException) {
                throw CompanionStorageException(
                    "Unable to commit companion profile transaction: ${journal.path}",
                    e
                )
            }
            try {
                cleanupOwnedDirectory(EmptyCoroutineContext, txnDir)
            } catch (_: Throwable) {
                // No journal means the new profile is committed; leftover staging is cleaned on next access.
            }
            return true
        } catch (e: Throwable) {
            var profileRecovered = false
            try {
                recoverProfileTransactionLocked(EmptyCoroutineContext, id)
                profileRecovered = true
            } catch (recoveryError: Throwable) {
                e.addSuppressed(recoveryError)
            }
            val backup = bindingBackup
            if (profileRecovered && bindingInvalidated && backup != null) {
                try {
                    writeTextLocked(
                        EmptyCoroutineContext,
                        sessionBindingFile(id),
                        backup,
                        MAX_SESSION_BINDING_BYTES
                    )
                } catch (restoreError: Throwable) {
                    e.addSuppressed(restoreError)
                }
            }
            throw e
        }
    }

    private fun replaceProfileFileLocked(
        ctx: CoroutineContext,
        stage: File,
        target: File
    ) {
        ctx.ensureActive()
        guardPath(target)
        if (Files.isSymbolicLink(target.toPath())) {
            throw CompanionStorageException("Refusing symbolic link in companion storage: ${target.path}")
        }
        beforeProfileFileReplace?.invoke(target)
        ctx.ensureActive()
        try {
            try {
                Files.move(
                    stage.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(
                    stage.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
        } catch (e: IOException) {
            throw CompanionStorageException("Failed to replace ${target.path}", e)
        }
    }

    /**
     * Recovers an unfinished journaled profile update by restoring both backups, or fails closed
     * with [CompanionStorageException] when the transaction is incomplete or unsafe. A transaction
     * directory without a journal is only staging debris and is removed without touching the profile.
     */
    private fun recoverProfileTransactionLocked(ctx: CoroutineContext, id: String) {
        ctx.ensureActive()
        val dir = companionDirectory(id)
        if (!Files.exists(dir.toPath(), LinkOption.NOFOLLOW_LINKS)) return
        val txnDir = File(dir, PROFILE_TRANSACTION_DIR)
        guardPath(txnDir)
        val txnPath = txnDir.toPath()
        if (!Files.exists(txnPath, LinkOption.NOFOLLOW_LINKS)) return
        if (Files.isSymbolicLink(txnPath) || !Files.isDirectory(txnPath, LinkOption.NOFOLLOW_LINKS)) {
            throw CompanionStorageException("Invalid companion transaction path: ${txnDir.path}")
        }
        val journal = File(txnDir, PROFILE_TRANSACTION_JOURNAL)
        val journalPath = journal.toPath()
        if (Files.exists(journalPath, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSymbolicLink(journalPath) ||
                !Files.isRegularFile(journalPath, LinkOption.NOFOLLOW_LINKS)
            ) {
                throw CompanionStorageException("Invalid companion transaction journal: ${journal.path}")
            }
            val backupPersona = File(txnDir, PROFILE_TRANSACTION_PERSONA_BACKUP)
            val backupConfig = File(txnDir, PROFILE_TRANSACTION_CONFIG_BACKUP)
            val oldPersona = readTextLocked(ctx, backupPersona, MAX_PERSONA_BYTES)
                ?: throw CompanionStorageException("Incomplete companion profile transaction: ${txnDir.path}")
            val oldConfig = readTextLocked(ctx, backupConfig, MAX_CONFIG_BYTES)
                ?: throw CompanionStorageException("Incomplete companion profile transaction: ${txnDir.path}")
            writeTextLocked(ctx, personaFile(id), oldPersona, MAX_PERSONA_BYTES)
            writeTextLocked(ctx, configFile(id), oldConfig, MAX_CONFIG_BYTES)
            try {
                Files.deleteIfExists(journalPath)
            } catch (e: IOException) {
                throw CompanionStorageException(
                    "Unable to finish companion transaction recovery: ${txnDir.path}",
                    e
                )
            }
        }
        cleanupOwnedDirectory(ctx, txnDir)
    }

    private fun cleanupOwnedDirectory(ctx: CoroutineContext, dir: File) {
        val path = dir.toPath()
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
        if (Files.isSymbolicLink(path) || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            throw CompanionStorageException("Invalid companion staging path: ${dir.path}")
        }
        val entries = dir.listFiles()
            ?: throw CompanionStorageException("Unable to list companion staging directory: ${dir.path}")
        for (entry in entries) {
            ctx.ensureActive()
            val entryPath = entry.toPath()
            if (Files.isSymbolicLink(entryPath) ||
                Files.isDirectory(entryPath, LinkOption.NOFOLLOW_LINKS)
            ) {
                throw CompanionStorageException(
                    "Unexpected entry in companion staging directory: ${entry.path}"
                )
            }
            try {
                Files.deleteIfExists(entryPath)
            } catch (e: IOException) {
                throw CompanionStorageException(
                    "Unable to delete companion staging file: ${entry.path}",
                    e
                )
            }
        }
        try {
            Files.deleteIfExists(path)
        } catch (e: IOException) {
            throw CompanionStorageException(
                "Unable to delete companion staging directory: ${dir.path}",
                e
            )
        }
    }

    // ---- Safe file IO ----

    /**
     * Resolves [target] inside the companion root, refusing symlinks in every managed path
     * component and any canonical path outside `.antigem/companions`. Never creates anything.
     */
    private fun guardPath(target: File): File {
        val normalized = target.absoluteFile.normalize()
        val companionsPath = companionsRoot.absoluteFile.normalize().path
        if (normalized.path != companionsPath && !normalized.path.startsWith("$companionsPath${File.separator}")) {
            throw CompanionStorageException("Path is outside companion storage: ${normalized.path}")
        }
        val relative = try {
            normalized.relativeTo(homeRoot).path
        } catch (e: IllegalArgumentException) {
            throw CompanionStorageException("Path is outside companion storage: ${normalized.path}")
        }
        if (relative.isEmpty() || relative == ".") {
            throw CompanionStorageException("Path is outside companion storage: ${normalized.path}")
        }
        var current = homeRoot
        for (part in relative.split(File.separatorChar)) {
            if (part.isEmpty() || part == "." || part == "..") {
                throw CompanionStorageException("Unsafe companion storage path: ${normalized.path}")
            }
            current = File(current, part)
            if (Files.isSymbolicLink(current.toPath())) {
                throw CompanionStorageException("Refusing symbolic link in companion storage: ${current.path}")
            }
        }
        val rootCanonical = companionsRoot.canonicalFile
        val targetCanonical = normalized.canonicalFile
        val prefix = rootCanonical.path + File.separator
        if (targetCanonical != rootCanonical && !targetCanonical.path.startsWith(prefix)) {
            throw CompanionStorageException("Path escapes companion storage: ${normalized.path}")
        }
        return normalized
    }

    /** Reads at most [maxBytes] bytes of strict UTF-8; returns null when the file does not exist. */
    private fun readTextLocked(ctx: CoroutineContext, file: File, maxBytes: Int): String? {
        ctx.ensureActive()
        val guarded = guardPath(file)
        val path = guarded.toPath()
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null
        if (Files.isSymbolicLink(path)) {
            throw CompanionStorageException("Refusing symbolic link in companion storage: ${guarded.path}")
        }
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            throw CompanionStorageException("Expected a file, found a directory: ${guarded.path}")
        }
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw CompanionStorageException("Expected a regular file: ${guarded.path}")
        }
        val bytes = ByteArrayOutputStream()
        try {
            guarded.inputStream().use { input ->
                val buffer = ByteArray(READ_BUFFER_BYTES)
                while (true) {
                    ctx.ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (bytes.size() + read > maxBytes) {
                        throw CompanionLimitException(guarded, maxBytes)
                    }
                    bytes.write(buffer, 0, read)
                }
            }
        } catch (e: CompanionStorageException) {
            throw e
        } catch (e: IOException) {
            throw CompanionStorageException("Failed to read ${guarded.path}", e)
        }
        return decodeUtf8(guarded, bytes.toByteArray())
    }

    /**
     * Reads at most [maxBytes] bytes of strict UTF-8 from [file] without splitting a code point.
     * The whole file is never loaded into memory and bytes beyond the prefix are not decoded.
     */
    private fun readUtf8PrefixLocked(ctx: CoroutineContext, file: File, maxBytes: Int): String? {
        ctx.ensureActive()
        val guarded = guardPath(file)
        val path = guarded.toPath()
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null
        if (Files.isSymbolicLink(path)) {
            throw CompanionStorageException("Refusing symbolic link in companion storage: ${guarded.path}")
        }
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            throw CompanionStorageException("Expected a file, found a directory: ${guarded.path}")
        }
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw CompanionStorageException("Expected a regular file: ${guarded.path}")
        }
        if (maxBytes <= 0) return ""
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val out = StringBuilder()
        var used = 0
        try {
            InputStreamReader(guarded.inputStream(), decoder).use { reader ->
                while (true) {
                    ctx.ensureActive()
                    val first = reader.read()
                    if (first < 0) break
                    val c = first.toChar()
                    if (Character.isHighSurrogate(c)) {
                        val second = reader.read()
                        if (second < 0 || !Character.isLowSurrogate(second.toChar())) {
                            throw CompanionStorageException("Invalid UTF-16 in ${guarded.path}")
                        }
                        if (used + 4 > maxBytes) break
                        out.append(c).append(second.toChar())
                        used += 4
                    } else {
                        val needed = when {
                            c.code <= 0x7F -> 1
                            c.code <= 0x7FF -> 2
                            else -> 3
                        }
                        if (used + needed > maxBytes) break
                        out.append(c)
                        used += needed
                    }
                }
            }
        } catch (e: CompanionStorageException) {
            throw e
        } catch (e: CharacterCodingException) {
            throw CompanionStorageException("Invalid UTF-8 in ${guarded.path}", e)
        } catch (e: IOException) {
            throw CompanionStorageException("Failed to read ${guarded.path}", e)
        }
        return out.toString()
    }

    private fun decodeUtf8(file: File, bytes: ByteArray): String {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            throw CompanionStorageException("Invalid UTF-8 in ${file.path}", e)
        }
    }

    /** Writes through a same-directory temp file, fsyncs it and atomically replaces the target. */
    private fun writeTextLocked(ctx: CoroutineContext, file: File, text: String, maxBytes: Int) {
        ctx.ensureActive()
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size > maxBytes) throw CompanionLimitException(file, maxBytes)
        val guarded = guardPath(file)
        val path = guarded.toPath()
        if (Files.isSymbolicLink(path)) {
            throw CompanionStorageException("Refusing symbolic link in companion storage: ${guarded.path}")
        }
        val parent = guarded.parentFile
            ?: throw CompanionStorageException("Companion file has no parent directory: ${guarded.path}")
        guardPath(parent)
        if (!parent.exists()) {
            if (!parent.mkdirs() && !parent.isDirectory) {
                throw CompanionStorageException("Unable to create directory: ${parent.path}")
            }
        } else if (!parent.isDirectory) {
            throw CompanionStorageException("Expected a directory: ${parent.path}")
        }
        guardPath(guarded)
        val temp = File(parent, ".${guarded.name}.${UUID.randomUUID()}.tmp")
        try {
            ctx.ensureActive()
            try {
                FileOutputStream(temp).use { output ->
                    output.write(bytes)
                    output.flush()
                    output.fd.sync()
                }
                ctx.ensureActive()
                try {
                    Files.move(
                        temp.toPath(),
                        guarded.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING
                    )
                } catch (e: AtomicMoveNotSupportedException) {
                    Files.move(temp.toPath(), guarded.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            } catch (e: CompanionStorageException) {
                throw e
            } catch (e: IOException) {
                throw CompanionStorageException("Failed to write ${guarded.path}", e)
            }
        } finally {
            if (Files.exists(temp.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                runCatching { Files.deleteIfExists(temp.toPath()) }
            }
        }
    }

    /** Serialized read-modify-write of one text file; cancellation before the move leaves it unchanged. */
    private fun mutateTextLocked(
        ctx: CoroutineContext,
        file: File,
        maxBytes: Int,
        transform: (String?) -> String
    ) {
        ctx.ensureActive()
        val existing = readTextLocked(ctx, file, maxBytes)
        val next = transform(existing)
        writeTextLocked(ctx, file, next, maxBytes)
    }

    private fun deleteFileLocked(ctx: CoroutineContext, file: File): Boolean {
        ctx.ensureActive()
        val guarded = guardPath(file)
        val path = guarded.toPath()
        if (Files.isSymbolicLink(path)) {
            throw CompanionStorageException("Refusing symbolic link in companion storage: ${guarded.path}")
        }
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return false
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw CompanionStorageException("Expected a regular file: ${guarded.path}")
        }
        return try {
            Files.deleteIfExists(path)
        } catch (e: IOException) {
            throw CompanionStorageException("Failed to delete ${guarded.path}", e)
        }
    }

    // ---- Paths ----

    private fun companionDirectory(id: String): File = File(companionsRoot, id)
    private fun personaFile(id: String): File = File(companionDirectory(id), COMPANION_PERSONA_FILE)
    private fun configFile(id: String): File = File(companionDirectory(id), COMPANION_CONFIG_FILE)
    private fun memoryDirectory(id: String): File = File(companionDirectory(id), COMPANION_MEMORY_DIR)
    private fun memoryFile(id: String, category: CompanionMemoryCategory): File =
        File(memoryDirectory(id), category.fileName)
    private fun episodesDirectory(id: String): File = File(memoryDirectory(id), COMPANION_EPISODES_DIR)
    private fun episodeFile(id: String, date: LocalDate): File =
        File(episodesDirectory(id), "${date}.md")
    private fun sessionsDirectory(id: String): File =
        File(companionDirectory(id), COMPANION_SESSIONS_DIR)
    private fun sessionBindingFile(id: String): File =
        File(sessionsDirectory(id), COMPANION_SESSION_BINDING_FILE)

    // ---- Validation and locking helpers ----

    private suspend fun <T> withProfileLock(id: String, block: (CoroutineContext) -> T): T {
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        val lock = lockForProfile(id)
        return synchronized(lock) {
            ctx.ensureActive()
            recoverProfileTransactionLocked(ctx, id)
            block(ctx)
        }
    }

    private fun lockForProfile(id: String): Any {
        val key = "${homeRoot.path}\u0000$id"
        return PROFILE_LOCKS[Math.floorMod(key.hashCode(), PROFILE_LOCKS.size)]
    }

    private companion object {
        private val PROFILE_LOCKS = Array(PROFILE_LOCK_STRIPES) { Any() }
    }

    private fun validateCompanionId(id: String) {
        if (id.isEmpty() || id.length > MAX_COMPANION_ID_LENGTH || !COMPANION_ID_REGEX.matches(id)) {
            throw InvalidCompanionIdException(id)
        }
    }

    private fun requireMarkdownCategory(category: CompanionMemoryCategory) {
        require(category.isMarkdownFile) {
            "Episodes are stored individually; use the episode methods for ${category.fileName}"
        }
    }

    private fun readStoredSessionBindingLocked(
        ctx: CoroutineContext,
        id: String
    ): CompanionSessionBinding? {
        val file = sessionBindingFile(id)
        val text = readTextLocked(ctx, file, MAX_SESSION_BINDING_BYTES) ?: return null
        val binding = try {
            sessionJson.decodeFromString(CompanionSessionBinding.serializer(), text)
        } catch (e: SerializationException) {
            throw CompanionStorageException("Invalid companion session binding: ${file.path}", e)
        } catch (e: IllegalArgumentException) {
            throw CompanionStorageException("Invalid companion session binding: ${file.path}", e)
        }
        try {
            validateSessionBindingFields(binding)
        } catch (e: IllegalArgumentException) {
            throw CompanionStorageException("Invalid companion session binding: ${file.path}", e)
        }
        return binding
    }

    private fun readCurrentProfileConfigLocked(
        ctx: CoroutineContext,
        id: String
    ): CompanionConfig? {
        val dir = companionDirectory(id)
        guardPath(dir)
        val dirPath = dir.toPath()
        if (!Files.exists(dirPath, LinkOption.NOFOLLOW_LINKS)) return null
        if (!Files.isDirectory(dirPath, LinkOption.NOFOLLOW_LINKS)) {
            throw CompanionStorageException("Companion path is not a directory: ${dir.path}")
        }
        return readConfigLocked(ctx, id) ?: CompanionConfig()
    }

    private fun isCurrentSessionBinding(
        binding: CompanionSessionBinding,
        config: CompanionConfig
    ): Boolean = binding.harness == config.harness && binding.model == config.model

    private fun validateSessionBindingFields(binding: CompanionSessionBinding) {
        validateSessionBindingField("harness", binding.harness)
        validateSessionBindingField("model", binding.model)
        validateSessionBindingField("hostKey", binding.hostKey)
        validateSessionBindingField("conversationId", binding.conversationId)
    }

    private fun validateSessionBindingField(name: String, value: String) {
        require(value.isNotBlank()) { "$name must not be blank" }
        require(value.length <= MAX_SESSION_BINDING_FIELD_LENGTH) {
            "$name must be at most $MAX_SESSION_BINDING_FIELD_LENGTH characters"
        }
        require(value == value.trim()) { "$name must not have leading or trailing whitespace" }
        require(value.none { it.isISOControl() }) { "$name must not contain control characters" }
    }

    private fun validateTextSizeForWrite(file: File, text: String, maxBytes: Int) {
        if (text.toByteArray(Charsets.UTF_8).size > maxBytes) {
            throw CompanionLimitException(file, maxBytes)
        }
    }

    private fun validateBrainField(name: String, value: String) {
        require(value.isNotBlank()) { "$name must not be blank" }
        require(value.length <= MAX_BRAIN_FIELD_LENGTH) {
            "$name must be at most $MAX_BRAIN_FIELD_LENGTH characters"
        }
        require(value == value.trim()) { "$name must not have leading or trailing whitespace" }
        require(value.none { it.isISOControl() }) { "$name must not contain control characters" }
    }

    private fun isSafeEpisodeEntry(file: File): Boolean {
        val path = file.toPath()
        if (Files.isSymbolicLink(path)) return false
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return false
        return try {
            guardPath(file)
            true
        } catch (e: CompanionStorageException) {
            false
        }
    }

    private fun rollbackCreatedFile(file: File): Throwable? {
        return try {
            val path = file.toPath()
            if (!Files.isSymbolicLink(path) && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                Files.deleteIfExists(path)
            }
            null
        } catch (e: IOException) {
            e
        }
    }

    private fun validateEpisodeDate(date: LocalDate) {
        if (date.year !in 1..9999) {
            throw IllegalArgumentException("Episode date must be between years 1 and 9999: $date")
        }
    }

    private fun parseEpisodeDateOrNull(value: String): LocalDate? {
        if (!EPISODE_DATE_REGEX.matches(value)) return null
        return try {
            val date = LocalDate.parse(value)
            if (date.year in 1..9999) date else null
        } catch (e: DateTimeParseException) {
            null
        }
    }

    private fun appendText(existing: String, addition: String): String = when {
        existing.isEmpty() -> addition
        existing.endsWith("\n") -> existing + addition
        else -> existing + "\n" + addition
    }
}
