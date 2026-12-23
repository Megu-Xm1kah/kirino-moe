package ai.antigem.data.agent.opencode

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/** Privacy gateway restriction level for an OpenCode custom provider. */
enum class PrivacyLevel(val key: String, val label: String, val description: String) {
    OFF("off", "Off", "Direct connection, no filtering"),
    BASIC("basic", "Basic", "Masks API keys, tokens & secrets"),
    BALANCED("balanced", "Balanced", "Also masks paths & personal data"),
    STRICT("strict", "Strict", "Text-only, disables tools & trims history");

    companion object {
        fun fromKey(key: String?): PrivacyLevel =
            entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) } ?: OFF
    }
}

/** Reads and updates `~/.config/opencode/privacy.json` via `~/.local/bin/privacyctl`. */
object OpenCodePrivacyStore {

    private fun privacyFile(homeDir: File): File =
        File(homeDir, ".config/opencode/privacy.json")

    private fun privacyCtl(homeDir: File): File =
        File(homeDir, ".local/bin/privacyctl")

    private fun gatewayBinary(homeDir: File): File =
        File(homeDir, ".local/bin/privacy-gateway")

    fun isAvailable(homeDir: File): Boolean =
        privacyCtl(homeDir).let { it.isFile && it.canExecute() } &&
            gatewayBinary(homeDir).let { it.isFile && it.canExecute() }

    fun readLevels(homeDir: File): Map<String, PrivacyLevel> {
        val file = privacyFile(homeDir)
        if (!file.isFile) return emptyMap()
        return runCatching {
            val obj = JSONObject(file.readText())
            val out = linkedMapOf<String, PrivacyLevel>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val providerId = keys.next()
                val raw = obj.opt(providerId)
                val level = when (raw) {
                    is String -> PrivacyLevel.fromKey(raw)
                    is JSONArray -> {
                        var picked = PrivacyLevel.OFF
                        for (i in 0 until raw.length()) {
                            val item = PrivacyLevel.fromKey(raw.optString(i))
                            if (item == PrivacyLevel.BALANCED) {
                                picked = item
                                break
                            }
                            if (item != PrivacyLevel.OFF) picked = item
                        }
                        picked
                    }
                    else -> PrivacyLevel.OFF
                }
                if (level != PrivacyLevel.OFF) out[providerId] = level
            }
            out
        }.getOrDefault(emptyMap())
    }

    suspend fun setLevel(
        homeDir: File,
        providerId: String,
        level: PrivacyLevel
    ): Result<Map<String, PrivacyLevel>> = withContext(Dispatchers.IO) {
        runCatching {
            val ctl = privacyCtl(homeDir)
            require(ctl.isFile && ctl.canExecute()) { "privacyctl is not installed" }
            val pb = ProcessBuilder(ctl.absolutePath, "set", providerId, level.key)
                .directory(homeDir)
                .redirectErrorStream(true)
            pb.environment()["HOME"] = homeDir.absolutePath
            val proc = pb.start()
            val output = proc.inputStream.bufferedReader().readText().trim()
            val finished = proc.waitFor(12, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                error("privacyctl timed out")
            }
            if (proc.exitValue() != 0) {
                error(output.ifBlank { "privacyctl exited with code ${proc.exitValue()}" })
            }
            readLevels(homeDir)
        }
    }
}
