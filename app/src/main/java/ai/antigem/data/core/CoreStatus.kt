package ai.antigem.data.core

import ai.antigem.data.files.ExplorerSide
import ai.antigem.data.files.ExplorerSource

/** Metadata for one Core path. No file contents are ever read to build it. */
data class CoreStat(
    val path: String,
    val exists: Boolean,
    val isDir: Boolean = false,
    val modifiedMs: Long = 0L,
    val sizeBytes: Long = 0L,
    /** Folders: files plus folders inside, only when the source could count the whole tree cheaply. */
    val itemCount: Int? = null,
    val error: String? = null
)

/**
 * Stat lookups for the Core catalog, over the existing [ExplorerSource]: the phone reads directly, kirino-lab goes
 * through the cloud source. Results are cached in memory for one panel open; [clearCache] (or [refresh]) starts over.
 */
object CoreStatus {
    private val lock = Any()
    private val cache = mutableMapOf<String, CoreStat>()

    fun source(scope: CoreScope): ExplorerSource = when (scope) {
        CoreScope.PHONE -> ExplorerSource.of(ExplorerSide.PHONE)
        CoreScope.LAB -> ExplorerSource.of(ExplorerSide.CLOUD)
    }

    fun cached(path: String, scope: CoreScope): CoreStat? = synchronized(lock) { cache[key(scope, path)] }

    /** Drops every cached stat; the panel calls this on open, close and pull to refresh. */
    fun clearCache() = synchronized(lock) { cache.clear() }

    suspend fun stat(path: String, scope: CoreScope, refresh: Boolean = false): CoreStat {
        if (path.isBlank()) return CoreStat(path = path, exists = false)
        if (!refresh) cached(path, scope)?.let { return it }
        val stat = source(scope).stat(path).fold(
            onSuccess = { s ->
                CoreStat(
                    path = path,
                    exists = true,
                    isDir = s.isDir,
                    modifiedMs = s.modTime,
                    sizeBytes = s.size,
                    itemCount = if (s.isDir && !s.partial) s.files + s.dirs else null
                )
            },
            onFailure = { e -> CoreStat(path = path, exists = false, error = e.message) }
        )
        synchronized(lock) { cache[key(scope, path)] = stat }
        return stat
    }

    suspend fun stats(paths: Collection<String>, scope: CoreScope, refresh: Boolean = false): Map<String, CoreStat> =
        paths.distinct().associateWith { stat(it, scope, refresh) }

    /** Re-stats [paths] on [scope], bypassing (and replacing) the cache. */
    suspend fun refresh(paths: Collection<String>, scope: CoreScope): Map<String, CoreStat> =
        stats(paths, scope, refresh = true)

    private fun key(scope: CoreScope, path: String) = "${scope.name}:$path"
}
