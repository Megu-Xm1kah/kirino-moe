package ai.antigem.data.core

import java.io.File
import kotlin.math.abs

/** How a paired catalog entry compares between the phone and kirino-lab. */
enum class DriftState(val isDrift: Boolean) {
    IN_SYNC(false),
    PHONE_NEWER(true),
    LAB_NEWER(true),
    /** Both sides exist with different metadata, but the modified times are equal: no side is newer. */
    DIFFERS(true),
    PHONE_ONLY(true),
    LAB_ONLY(true),
    MISSING_BOTH(false)
}

/** One paired entry's comparison. [phone] / [lab] are stat metadata only; no file contents are read. */
data class DriftItem(
    val id: String,
    val label: String,
    val phonePath: String,
    val labPath: String,
    val phone: CoreStat,
    val lab: CoreStat,
    val state: DriftState
) {
    /** The machine holding the newer copy, when one is clearly newer. */
    val newer: CoreScope?
        get() = when (state) {
            DriftState.PHONE_NEWER, DriftState.PHONE_ONLY -> CoreScope.PHONE
            DriftState.LAB_NEWER, DriftState.LAB_ONLY -> CoreScope.LAB
            else -> null
        }
}

/** The result of one phone vs kirino-lab comparison. */
data class DriftReport(
    val items: List<DriftItem>,
    /** False when kirino-lab could not be reached at all; [items] is then empty, not a wall of false drift. */
    val labReachable: Boolean,
    val checkedAt: Long
) {
    val inSyncCount: Int get() = items.count { it.state == DriftState.IN_SYNC }
    val driftedCount: Int get() = items.count { it.state.isDrift }

    fun ageMs(now: Long = System.currentTimeMillis()): Long = (now - checkedAt).coerceAtLeast(0)
}

/**
 * Compares the catalog's paired entries between this phone and kirino-lab, on demand only. It compares stat
 * metadata (existence, modified time, size) over [CoreStatus]; file contents are never read, so an identical pair
 * with different metadata is reported as drift.
 */
object DriftCheck {
    /** Modified times this close are treated as equal (copies and file systems round differently). */
    const val MTIME_TOLERANCE_MS = 2_000L

    @Volatile private var last: DriftReport? = null

    /** The last report, so the tile can show it with its age until refreshed. */
    fun last(): DriftReport? = last

    fun clearLast() {
        last = null
    }

    suspend fun check(
        home: File,
        entries: List<CoreCatalogEntry> = CoreCatalog.entries(home)
    ): DriftReport {
        val checkedAt = System.currentTimeMillis()
        val labRoot = CoreStatus.stat(CoreCatalog.LAB_HOME, CoreScope.LAB, refresh = true)
        if (!labRoot.exists) {
            return DriftReport(emptyList(), labReachable = false, checkedAt = checkedAt).also { last = it }
        }
        val items = entries.filter { it.paired }.mapNotNull { entry ->
            val phonePath = entry.phonePath ?: return@mapNotNull null
            val labPath = entry.labPath ?: return@mapNotNull null
            val phone = CoreStatus.stat(phonePath, CoreScope.PHONE, refresh = true)
            val lab = CoreStatus.stat(labPath, CoreScope.LAB, refresh = true)
            DriftItem(entry.id, entry.label, phonePath, labPath, phone, lab, stateOf(phone, lab))
        }
        return DriftReport(items, labReachable = true, checkedAt = checkedAt).also { last = it }
    }

    private fun stateOf(phone: CoreStat, lab: CoreStat): DriftState = when {
        !phone.exists && !lab.exists -> DriftState.MISSING_BOTH
        phone.exists && !lab.exists -> DriftState.PHONE_ONLY
        !phone.exists && lab.exists -> DriftState.LAB_ONLY
        phone.sizeBytes != lab.sizeBytes || abs(phone.modifiedMs - lab.modifiedMs) > MTIME_TOLERANCE_MS -> when {
            phone.modifiedMs > lab.modifiedMs -> DriftState.PHONE_NEWER
            lab.modifiedMs > phone.modifiedMs -> DriftState.LAB_NEWER
            else -> DriftState.DIFFERS
        }
        else -> DriftState.IN_SYNC
    }
}
