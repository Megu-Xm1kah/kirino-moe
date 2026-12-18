package ai.antigem.data.core

import java.io.File
import kotlin.math.abs

/** How a paired catalog entry compares between the phone and kirino-lab. */
enum class DriftState(val isDrift: Boolean) {
    /**
     * Size and modified time agree (within [DriftCheck.MTIME_TOLERANCE_MS]). Contents are never read or hashed,
     * so this is a metadata match: likely in sync, not proof that the two files are equal.
     */
    IN_SYNC(false),
    PHONE_NEWER(true),
    LAB_NEWER(true),
    /**
     * Both sides were readable but their metadata differs while the modified times are equal: no side is newer.
     * Also the stand-in for a pair whose metadata could not be read (see [DriftItem.unreadable]), never "missing".
     */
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
    /**
     * A side whose stat failed for a reason other than absence (permission, host offline, a race) is unreadable,
     * which is not the same as a missing file: [state] never calls such a pair missing.
     */
    val unreadable: Boolean get() = phone.isUnreadable() || lab.isUnreadable()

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
    /** Size and mtime agree: a metadata match (likely in sync), never a hash-verified equality. */
    val inSyncCount: Int get() = items.count { !it.unreadable && it.state == DriftState.IN_SYNC }
    val driftedCount: Int get() = items.count { it.state.isDrift }

    /** Pairs where at least one side's metadata could not be read; neither missing nor in sync. */
    val unreadableCount: Int get() = items.count { it.unreadable }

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
            val item = DriftItem(entry.id, entry.label, phonePath, labPath, phone, lab, stateOf(phone, lab))
            // The tile shows the label with the state: say when a side could not be read instead of letting it
            // look like an ordinary difference.
            if (item.unreadable) item.copy(label = "${entry.label} (unreadable)") else item
        }
        return DriftReport(items, labReachable = true, checkedAt = checkedAt).also { last = it }
    }

    private fun stateOf(phone: CoreStat, lab: CoreStat): DriftState = when {
        // A failed stat that is not a plain absence is not proof the file is gone: never report it as missing.
        phone.isUnreadable() || lab.isUnreadable() -> DriftState.DIFFERS
        !phone.exists && !lab.exists -> DriftState.MISSING_BOTH
        phone.exists && !lab.exists -> DriftState.PHONE_ONLY
        !phone.exists && lab.exists -> DriftState.LAB_ONLY
        phone.sizeBytes != lab.sizeBytes || abs(phone.modifiedMs - lab.modifiedMs) > MTIME_TOLERANCE_MS -> when {
            phone.modifiedMs > lab.modifiedMs -> DriftState.PHONE_NEWER
            lab.modifiedMs > phone.modifiedMs -> DriftState.LAB_NEWER
            else -> DriftState.DIFFERS
        }
        // Size and mtime agree: a metadata match, not a hash comparison (see IN_SYNC).
        else -> DriftState.IN_SYNC
    }
}

/**
 * A stat failure that says only that the path is absent (the phone source and the bridge both word it that way).
 * Any other message (permission, offline, timeout) means the metadata could not be read, not that the file is gone.
 */
private fun CoreStat.isUnreadable(): Boolean {
    val message = error ?: return false
    return !message.contains("does not exist", ignoreCase = true) &&
        !message.contains("no such file", ignoreCase = true) &&
        !message.contains("ENOENT")
}
