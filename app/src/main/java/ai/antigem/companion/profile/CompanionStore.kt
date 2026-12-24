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
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.CoroutineContext

const val MAX_PERSONA_BYTES = 64 * 1024
const val MAX_CONFIG_BYTES = 64 * 1024
const val MAX_MEMORY_BYTES = 128 * 1024
const val MAX_EPISODE_BYTES = 128 * 1024
const val MAX_EPISODE_FILES = 4096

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
 * and writes are serialized per companion and replaced atomically.
 */
class CompanionStore(home: File) {
    private val homeRoot: File = home.absoluteFile.normalize()
    private val companionsRoot: File = File(File(homeRoot, COMPANION_STORAGE_DIR), COMPANIONS_DIR)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val locks = ConcurrentHashMap<String, Any>()

    // ---- Profile ----

    /**
     * Reads the companion profile, or returns null when the companion directory does not exist.
     * A missing `persona.md` or `config.json` yields an empty persona or default config, without
     * creating either file.
     */
    suspend fun readProfile(id: String): CompanionProfile? = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        val dir = companionDirectory(id)
        guardPath(dir)
        val dirPath = dir.toPath()
        if (!Files.exists(dirPath, LinkOption.NOFOLLOW_LINKS)) return@withContext null
        if (!Files.isDirectory(dirPath, LinkOption.NOFOLLOW_LINKS)) {
            throw CompanionStorageException("Companion path is not a directory: ${dir.path}")
        }
        CompanionProfile(
            id = id,
            persona = readTextLocked(ctx, personaFile(id), MAX_PERSONA_BYTES) ?: "",
            config = readConfigLocked(ctx, id) ?: CompanionConfig()
        )
    }

    /** Reads `persona.md`, or null when it is missing. Does not create anything. */
    suspend fun readPersona(id: String): String? = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        readTextLocked(ctx, personaFile(id), MAX_PERSONA_BYTES)
    }

    /** Writes `persona.md` atomically. */
    suspend fun writePersona(id: String, persona: String) = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        writeText(personaFile(id), persona, MAX_PERSONA_BYTES)
    }

    /** Reads `config.json`, or null when it is missing. Does not create anything. */
    suspend fun readConfig(id: String): CompanionConfig? = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        readConfigLocked(ctx, id)
    }

    /** Writes `config.json` atomically without touching the persona or memory. */
    suspend fun writeConfig(id: String, config: CompanionConfig) = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        val file = configFile(id)
        writeText(file, encodeConfig(file, config), MAX_CONFIG_BYTES)
    }

    /**
     * Enables or disables one memory category in `config.json` (read-modify-write, serialized with
     * other config writes). The category's files stay untouched.
     */
    suspend fun setMemoryCategoryDisabled(
        id: String,
        category: CompanionMemoryCategory,
        disabled: Boolean
    ): CompanionConfig = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        val file = configFile(id)
        guardPath(file)
        val lock = lockFor(file)
        synchronized(lock) {
            ctx.ensureActive()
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

    // ---- Memory ----

    /** Reads every memory file into an immutable snapshot. Missing files are empty; nothing is created. */
    suspend fun readMemory(id: String): CompanionMemory = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        readMemoryLocked(ctx, id)
    }

    /** Reads one markdown memory file, or null when it is missing. */
    suspend fun readMemoryCategory(id: String, category: CompanionMemoryCategory): String? =
        withContext(Dispatchers.IO) {
            validateCompanionId(id)
            requireMarkdownCategory(category)
            val ctx = currentCoroutineContext()
            ctx.ensureActive()
            readTextLocked(ctx, memoryFile(id, category), MAX_MEMORY_BYTES)
        }

    /** Replaces one markdown memory file atomically. */
    suspend fun writeMemory(
        id: String,
        category: CompanionMemoryCategory,
        content: String
    ) = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        requireMarkdownCategory(category)
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        writeText(memoryFile(id, category), content, MAX_MEMORY_BYTES)
    }

    /** Appends to one markdown memory file atomically, serialized with other writes to that file. */
    suspend fun appendMemory(
        id: String,
        category: CompanionMemoryCategory,
        text: String
    ) = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        requireMarkdownCategory(category)
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        mutateText(memoryFile(id, category), MAX_MEMORY_BYTES) { existing ->
            appendText(existing ?: "", text)
        }
    }

    /**
     * Explicitly forgets one category. Markdown categories delete their file; [CompanionMemoryCategory.EPISODES]
     * deletes all dated episode files (non-episode files are left alone). Returns true when anything was deleted.
     */
    suspend fun forgetMemory(id: String, category: CompanionMemoryCategory): Boolean =
        withContext(Dispatchers.IO) {
            validateCompanionId(id)
            val ctx = currentCoroutineContext()
            ctx.ensureActive()
            if (category == CompanionMemoryCategory.EPISODES) {
                forgetAllEpisodes(ctx, id)
            } else {
                deleteFile(ctx, memoryFile(id, category))
            }
        }

    /** Reads all dated episodes sorted oldest to newest. Missing directory yields an empty list. */
    suspend fun readEpisodes(id: String): List<CompanionEpisode> = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        readEpisodesLocked(ctx, id)
    }

    /** Reads one dated episode, or null when it is missing. */
    suspend fun readEpisode(id: String, date: LocalDate): String? = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        validateEpisodeDate(date)
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        readTextLocked(ctx, episodeFile(id, date), MAX_EPISODE_BYTES)
    }

    /** Writes one dated episode atomically, replacing the same date. */
    suspend fun writeEpisode(id: String, date: LocalDate, content: String) = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        validateEpisodeDate(date)
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        writeText(episodeFile(id, date), content, MAX_EPISODE_BYTES)
    }

    /** Appends to one dated episode atomically, creating it when absent. */
    suspend fun appendEpisode(id: String, date: LocalDate, text: String) = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        validateEpisodeDate(date)
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        mutateText(episodeFile(id, date), MAX_EPISODE_BYTES) { existing ->
            appendText(existing ?: "", text)
        }
    }

    /** Forgets one dated episode. Returns true when the file existed and was deleted. */
    suspend fun forgetEpisode(id: String, date: LocalDate): Boolean = withContext(Dispatchers.IO) {
        validateCompanionId(id)
        validateEpisodeDate(date)
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        deleteFile(ctx, episodeFile(id, date))
    }

    // ---- Context ----

    /**
     * Renders persona and active memory into one context string, excluding categories disabled in
     * `config.json`. Returns null when the companion profile directory does not exist.
     */
    suspend fun readContext(
        id: String,
        maxEpisodes: Int = DEFAULT_MAX_CONTEXT_EPISODES
    ): String? = withContext(Dispatchers.IO) {
        require(maxEpisodes >= 0) { "maxEpisodes must not be negative" }
        validateCompanionId(id)
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        val dir = companionDirectory(id)
        guardPath(dir)
        val dirPath = dir.toPath()
        if (!Files.exists(dirPath, LinkOption.NOFOLLOW_LINKS)) return@withContext null
        if (!Files.isDirectory(dirPath, LinkOption.NOFOLLOW_LINKS)) {
            throw CompanionStorageException("Companion path is not a directory: ${dir.path}")
        }
        val persona = readTextLocked(ctx, personaFile(id), MAX_PERSONA_BYTES) ?: ""
        val config = readConfigLocked(ctx, id) ?: CompanionConfig()
        val memory = readMemoryLocked(ctx, id)
        renderCompanionContext(
            persona = persona,
            memory = memory,
            disabledCategories = config.disabledMemoryCategories,
            maxEpisodes = maxEpisodes
        )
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
        return dated.map { (date, file) ->
            ctx.ensureActive()
            CompanionEpisode(
                date = date.toString(),
                content = readTextLocked(ctx, file, MAX_EPISODE_BYTES) ?: ""
            )
        }
    }

    private fun forgetAllEpisodes(ctx: CoroutineContext, id: String): Boolean {
        ctx.ensureActive()
        val dir = episodesDirectory(id)
        guardPath(dir)
        val dirPath = dir.toPath()
        if (!Files.exists(dirPath, LinkOption.NOFOLLOW_LINKS)) return false
        if (!Files.isDirectory(dirPath, LinkOption.NOFOLLOW_LINKS)) {
            throw CompanionStorageException("Companion episodes path is not a directory: ${dir.path}")
        }
        val files = dir.listFiles()
            ?: throw CompanionStorageException("Unable to list companion episodes: ${dir.path}")
        var deleted = false
        for (file in files) {
            val match = EPISODE_FILE_REGEX.matchEntire(file.name) ?: continue
            if (parseEpisodeDateOrNull(match.groupValues[1]) == null) continue
            if (deleteFile(ctx, file)) deleted = true
        }
        return deleted
    }

    // ---- Config encoding ----

    private fun readConfigLocked(ctx: CoroutineContext, id: String): CompanionConfig? {
        val file = configFile(id)
        val text = readTextLocked(ctx, file, MAX_CONFIG_BYTES) ?: return null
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

    private suspend fun writeText(file: File, text: String, maxBytes: Int) {
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        guardPath(file)
        val lock = lockFor(file)
        synchronized(lock) {
            ctx.ensureActive()
            writeTextLocked(ctx, file, text, maxBytes)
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
    private suspend fun mutateText(file: File, maxBytes: Int, transform: (String?) -> String) {
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        guardPath(file)
        val lock = lockFor(file)
        synchronized(lock) {
            ctx.ensureActive()
            val existing = readTextLocked(ctx, file, maxBytes)
            val next = transform(existing)
            writeTextLocked(ctx, file, next, maxBytes)
        }
    }

    private fun deleteFile(ctx: CoroutineContext, file: File): Boolean {
        ctx.ensureActive()
        val guarded = guardPath(file)
        val path = guarded.toPath()
        if (Files.isSymbolicLink(path)) {
            throw CompanionStorageException("Refusing symbolic link in companion storage: ${guarded.path}")
        }
        val lock = lockFor(guarded)
        synchronized(lock) {
            ctx.ensureActive()
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return false
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                throw CompanionStorageException("Expected a regular file: ${guarded.path}")
            }
            try {
                Files.deleteIfExists(path)
            } catch (e: IOException) {
                throw CompanionStorageException("Failed to delete ${guarded.path}", e)
            }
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

    // ---- Validation and small helpers ----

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

    private fun lockFor(file: File): Any =
        locks.computeIfAbsent(file.absoluteFile.normalize().path) { Any() }
}
