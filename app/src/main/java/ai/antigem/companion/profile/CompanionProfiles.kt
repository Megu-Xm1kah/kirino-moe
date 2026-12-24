package ai.antigem.companion.profile

import ai.antigem.data.local.LocalEnvironmentManager
import android.content.Context
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * Process-wide access to the shared companion profile store. Holds only the application-derived
 * store, never an Activity or other caller context.
 */
object CompanionProfiles {
    const val DEFAULT_ID = "gemini-chan"

    private val stores = ConcurrentHashMap<String, CompanionStore>()

    fun store(context: Context): CompanionStore {
        val appContext = context.applicationContext
        val home = LocalEnvironmentManager.getHomeDir(appContext)
        val key = home.absoluteFile.normalize().path
        return stores.computeIfAbsent(key) { CompanionStore(home) }
    }

    /** Reads the current persisted companion context revision without creating storage. */
    suspend fun readRevision(context: Context, id: String = DEFAULT_ID): Long =
        store(context).readCompanionRevision(id)

    /**
     * Observable companion context revision for active session teardown. Collectors can compare
     * each emitted value to the revision their session was built from and tear down when it moves.
     */
    suspend fun observeRevision(
        context: Context,
        id: String = DEFAULT_ID
    ): StateFlow<Long> = store(context).observeCompanionRevision(id)
}
