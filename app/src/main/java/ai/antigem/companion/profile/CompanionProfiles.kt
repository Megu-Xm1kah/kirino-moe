package ai.antigem.companion.profile

import ai.antigem.data.local.LocalEnvironmentManager
import android.content.Context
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
}
