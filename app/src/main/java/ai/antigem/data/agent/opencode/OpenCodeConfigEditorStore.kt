package ai.antigem.data.agent.opencode

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Providers and models defined directly inside `~/.config/opencode/opencode.jsonc`. */
data class EditableConfigIndex(
    val providerIds: Set<String> = emptySet(),
    val modelKeys: Set<String> = emptySet()
)

/**
 * Reads, edits, backs up, and deletes custom provider/model blocks inside
 * `~/.config/opencode/opencode.jsonc`.
 */
object OpenCodeConfigEditorStore {

    private const val MAX_AUTO_BACKUPS = 10
    private const val AUTO_BACKUP_PREFIX = "opencode.jsonc.auto-"

    private fun configFile(homeDir: File): File =
        File(homeDir, ".config/opencode/opencode.jsonc")

    private fun backupDir(homeDir: File): File =
        File(homeDir, ".config/opencode/backup")

    /**
     * Strips `//` line comments, `/* ... */` block comments, and trailing commas
     * outside quoted JSON strings so `org.json.JSONObject` can parse JSONC safely.
     */
    internal fun stripJsonc(raw: String): String {
        val noComments = StringBuilder(raw.length)
        var i = 0
        var inString = false
        var escaped = false
        while (i < raw.length) {
            val c = raw[i]
            if (inString) {
                noComments.append(c)
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"') {
                    inString = false
                }
                i++
                continue
            }
            if (c == '"') {
                inString = true
                noComments.append(c)
                i++
            } else if (c == '/' && i + 1 < raw.length && raw[i + 1] == '/') {
                i += 2
                while (i < raw.length && raw[i] != '\n' && raw[i] != '\r') i++
            } else if (c == '/' && i + 1 < raw.length && raw[i + 1] == '*') {
                i += 2
                while (i + 1 < raw.length && !(raw[i] == '*' && raw[i + 1] == '/')) i++
                i = (i + 2).coerceAtMost(raw.length)
            } else {
                noComments.append(c)
                i++
            }
        }

        val cleaned = noComments.toString()
        val out = StringBuilder(cleaned.length)
        i = 0
        inString = false
        escaped = false
        while (i < cleaned.length) {
            val c = cleaned[i]
            if (inString) {
                out.append(c)
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"') {
                    inString = false
                }
                i++
                continue
            }
            if (c == '"') {
                inString = true
                out.append(c)
                i++
            } else if (c == ',') {
                var j = i + 1
                while (j < cleaned.length && cleaned[j].isWhitespace()) j++
                if (j < cleaned.length && (cleaned[j] == '}' || cleaned[j] == ']')) {
                    i++
                } else {
                    out.append(c)
                    i++
                }
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    private fun readRoot(homeDir: File): JSONObject {
        val file = configFile(homeDir)
        require(file.isFile) { "opencode.jsonc not found" }
        return JSONObject(stripJsonc(file.readText()))
    }

    private fun atomicWrite(file: File, content: String) {
        val parent = file.parentFile ?: error("Missing parent directory")
        if (!parent.exists()) parent.mkdirs()
        val tmp = File(parent, ".${file.name}.tmp.${System.currentTimeMillis()}")
        tmp.writeText(content)
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }

    private fun createRollingBackup(homeDir: File): String? {
        val src = configFile(homeDir)
        if (!src.isFile) return null
        val dir = backupDir(homeDir)
        if (!dir.exists()) dir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())
        val dest = File(dir, "$AUTO_BACKUP_PREFIX$stamp")
        src.copyTo(dest, overwrite = true)

        val autoBackups = dir.listFiles { f -> f.isFile && f.name.startsWith(AUTO_BACKUP_PREFIX) }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        if (autoBackups.size > MAX_AUTO_BACKUPS) {
            autoBackups.drop(MAX_AUTO_BACKUPS).forEach { it.delete() }
        }
        return dest.name
    }

    fun readEditableIndex(homeDir: File): EditableConfigIndex {
        val file = configFile(homeDir)
        if (!file.isFile) return EditableConfigIndex()
        return runCatching {
            val root = JSONObject(stripJsonc(file.readText()))
            val providers = root.optJSONObject("providers") ?: return@runCatching EditableConfigIndex()
            val providerIds = linkedSetOf<String>()
            val modelKeys = linkedSetOf<String>()
            val pKeys = providers.keys()
            while (pKeys.hasNext()) {
                val pid = pKeys.next()
                val pObj = providers.optJSONObject(pid) ?: continue
                providerIds.add(pid)
                val models = pObj.optJSONObject("models") ?: continue
                val mKeys = models.keys()
                while (mKeys.hasNext()) {
                    val mid = mKeys.next()
                    modelKeys.add("$pid/$mid")
                }
            }
            EditableConfigIndex(providerIds = providerIds, modelKeys = modelKeys)
        }.getOrDefault(EditableConfigIndex())
    }

    suspend fun readProviderBlock(homeDir: File, providerId: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val providers = readRoot(homeDir).optJSONObject("providers")
                    ?: error("No providers object in opencode.jsonc")
                val block = providers.optJSONObject(providerId)
                    ?: error("Provider '$providerId' not found in opencode.jsonc")
                block.toString(2)
            }
        }

    suspend fun readModelBlock(homeDir: File, providerId: String, modelId: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val providers = readRoot(homeDir).optJSONObject("providers")
                    ?: error("No providers object in opencode.jsonc")
                val provider = providers.optJSONObject(providerId)
                    ?: error("Provider '$providerId' not found in opencode.jsonc")
                val models = provider.optJSONObject("models")
                    ?: error("Provider '$providerId' has no models block")
                val block = models.optJSONObject(modelId)
                    ?: error("Model '$modelId' not found under '$providerId'")
                block.toString(2)
            }
        }

    fun formatJsonObject(rawJson: String): Result<String> = runCatching {
        JSONObject(stripJsonc(rawJson)).toString(2)
    }

    suspend fun saveProviderBlock(
        homeDir: File,
        providerId: String,
        rawJson: String
    ): Result<String?> = withContext(Dispatchers.IO) {
        runCatching {
            val parsed = JSONObject(stripJsonc(rawJson))
            val root = readRoot(homeDir)
            val providers = root.optJSONObject("providers")
                ?: error("No providers object in opencode.jsonc")
            require(providers.has(providerId)) { "Provider '$providerId' not found in opencode.jsonc" }
            val backupName = createRollingBackup(homeDir)
            providers.put(providerId, parsed)
            atomicWrite(configFile(homeDir), root.toString(2) + "\n")
            backupName
        }
    }

    suspend fun saveModelBlock(
        homeDir: File,
        providerId: String,
        modelId: String,
        rawJson: String
    ): Result<String?> = withContext(Dispatchers.IO) {
        runCatching {
            val parsed = JSONObject(stripJsonc(rawJson))
            val root = readRoot(homeDir)
            val providers = root.optJSONObject("providers")
                ?: error("No providers object in opencode.jsonc")
            val provider = providers.optJSONObject(providerId)
                ?: error("Provider '$providerId' not found in opencode.jsonc")
            val models = provider.optJSONObject("models")
                ?: error("Provider '$providerId' has no models block")
            require(models.has(modelId)) { "Model '$modelId' not found under '$providerId'" }
            val backupName = createRollingBackup(homeDir)
            models.put(modelId, parsed)
            atomicWrite(configFile(homeDir), root.toString(2) + "\n")
            backupName
        }
    }

    suspend fun deleteProviderBlock(homeDir: File, providerId: String): Result<String?> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (OpenCodePrivacyStore.isAvailable(homeDir)) {
                    val levels = OpenCodePrivacyStore.readLevels(homeDir)
                    if (providerId in levels) {
                        OpenCodePrivacyStore.setLevel(homeDir, providerId, PrivacyLevel.OFF)
                    }
                }
                val root = readRoot(homeDir)
                val providers = root.optJSONObject("providers")
                    ?: error("No providers object in opencode.jsonc")
                require(providers.has(providerId)) { "Provider '$providerId' not found in opencode.jsonc" }
                val backupName = createRollingBackup(homeDir)
                providers.remove(providerId)
                atomicWrite(configFile(homeDir), root.toString(2) + "\n")
                backupName
            }
        }

    suspend fun deleteModelBlock(
        homeDir: File,
        providerId: String,
        modelId: String
    ): Result<String?> = withContext(Dispatchers.IO) {
        runCatching {
            val root = readRoot(homeDir)
            val providers = root.optJSONObject("providers")
                ?: error("No providers object in opencode.jsonc")
            val provider = providers.optJSONObject(providerId)
                ?: error("Provider '$providerId' not found in opencode.jsonc")
            val models = provider.optJSONObject("models")
                ?: error("Provider '$providerId' has no models block")
            require(models.has(modelId)) { "Model '$modelId' not found under '$providerId'" }
            val backupName = createRollingBackup(homeDir)
            models.remove(modelId)
            atomicWrite(configFile(homeDir), root.toString(2) + "\n")
            backupName
        }
    }

    suspend fun restoreBackup(homeDir: File, backupName: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val src = File(backupDir(homeDir), backupName)
                require(src.isFile) { "Backup '$backupName' not found" }
                val content = src.readText()
                // Validate backup parses cleanly before restoring.
                JSONObject(stripJsonc(content))
                atomicWrite(configFile(homeDir), content)
            }
        }
}
