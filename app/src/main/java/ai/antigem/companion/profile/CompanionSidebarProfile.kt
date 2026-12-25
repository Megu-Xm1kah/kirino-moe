package ai.antigem.companion.profile

/**
 * The persisted identity and memory shape the companion sheet info sidebar shows: harness, model
 * and effort from `config.json`, plus entry counts from the companion's memory files.
 *
 * Reading never creates storage: a missing profile yields blank harness/model/effort and empty
 * counts, exactly like a freshly provisioned companion.
 */
data class CompanionSidebarProfile(
    val harness: String = "",
    val model: String = "",
    val effort: String = "",
    val memoryCounts: CompanionMemoryCounts = CompanionMemoryCounts()
)

/**
 * Reads [CompanionSidebarProfile] for [id] under the store's per-profile lock. A malformed
 * `config.json` still fails closed with [CompanionStorageException] from [CompanionStore.readConfig],
 * exactly like any other config read.
 */
suspend fun CompanionStore.readSidebarProfile(
    id: String = CompanionProfiles.DEFAULT_ID
): CompanionSidebarProfile {
    val config = readConfig(id) ?: CompanionConfig()
    return CompanionSidebarProfile(
        harness = config.harness,
        model = config.model,
        effort = config.effort,
        memoryCounts = CompanionMemoryCounts.from(readMemory(id))
    )
}
