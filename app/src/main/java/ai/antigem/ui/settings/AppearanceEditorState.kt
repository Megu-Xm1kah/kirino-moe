package ai.antigem.ui.settings

import ai.antigem.theme.SurfaceKind
import ai.antigem.theme.SurfaceStyle
import ai.antigem.theme.ThemeAppearance

/** The scopes the appearance editor can style: the global layer and each individual surface. */
internal enum class AppearanceSurface { GLOBAL, CHAT, SIDEBAR, TERMINAL }

/** The surface kind used to render a live preview for this scope (Global previews the Chat interface). */
internal fun AppearanceSurface.toSurfaceKind(): SurfaceKind = when (this) {
    AppearanceSurface.GLOBAL, AppearanceSurface.CHAT -> SurfaceKind.CHAT
    AppearanceSurface.SIDEBAR -> SurfaceKind.SIDEBAR
    AppearanceSurface.TERMINAL -> SurfaceKind.TERMINAL
}

internal fun ThemeAppearance.surfaceStyle(surface: AppearanceSurface): SurfaceStyle =
    when (surface) {
        AppearanceSurface.GLOBAL -> global
        AppearanceSurface.CHAT -> chat
        AppearanceSurface.SIDEBAR -> sidebar
        AppearanceSurface.TERMINAL -> terminal
    } ?: SurfaceStyle()

internal fun ThemeAppearance.withSurfaceStyle(surface: AppearanceSurface, style: SurfaceStyle?): ThemeAppearance =
    when (surface) {
        AppearanceSurface.GLOBAL -> copy(global = style?.takeUnless { it.isEmpty() })
        AppearanceSurface.CHAT -> copy(chat = style?.takeUnless { it.isEmpty() })
        AppearanceSurface.SIDEBAR -> copy(sidebar = style?.takeUnless { it.isEmpty() })
        AppearanceSurface.TERMINAL -> copy(terminal = style?.takeUnless { it.isEmpty() })
    }

/**
 * Clears appearance overrides (global layer, surfaces, density and bubbles) while preserving the shared font draft
 * (uiFont and monoFont). The appearance editor does not own the font controls, so resetting it must never drop unsaved
 * fonts.
 */
internal fun ThemeAppearance.withoutAppearanceOverrides(): ThemeAppearance =
    ThemeAppearance(uiFont = uiFont, monoFont = monoFont)

internal data class StudioDraftSnapshot(
    val appearance: ThemeAppearance,
    val colors: Map<String, Long> = emptyMap()
)

/**
 * Bounded undo/redo history for the appearance editor. Consecutive edits sharing a non-null [coalesceKey] replace
 * the newest snapshot instead of adding one, so a whole slider drag or crop gesture is a single undo step.
 */
internal class AppearanceUndoHistory(
    initial: ThemeAppearance,
    private val maxUndoSteps: Int = DEFAULT_MAX_UNDO_STEPS,
    initialColors: Map<String, Long> = emptyMap()
) {
    private val entries = arrayListOf(StudioDraftSnapshot(initial, initialColors))
    private var index = 0
    private var coalesceKey: String? = null

    val current: ThemeAppearance get() = entries[index].appearance
    val currentColors: Map<String, Long> get() = entries[index].colors
    val canUndo: Boolean get() = index > 0
    val canRedo: Boolean get() = index < entries.lastIndex
    val undoCount: Int get() = index
    val redoCount: Int get() = entries.lastIndex - index

    /**
     * Records an edit from [previous] to [next]. Returns [next] when it changed anything, else [current].
     */
    fun record(previous: ThemeAppearance, next: ThemeAppearance, coalesceKey: String? = null): ThemeAppearance =
        recordDraft(StudioDraftSnapshot(previous, currentColors), StudioDraftSnapshot(next, currentColors), coalesceKey).appearance

    fun recordDraft(
        previous: StudioDraftSnapshot,
        next: StudioDraftSnapshot,
        coalesceKey: String? = null
    ): StudioDraftSnapshot {
        if (previous == next) return entries[index]
        if (coalesceKey != null && coalesceKey == this.coalesceKey && index == entries.lastIndex) {
            entries[index] = next
            return next
        }
        if (index != entries.lastIndex) {
            entries.subList(index + 1, entries.size).clear()
        }
        // Keep the snapshot the caller is editing from, even if it changed outside this history.
        entries[index] = previous
        entries.add(next)
        index = entries.lastIndex
        while (index > maxUndoSteps) {
            entries.removeAt(0)
            index--
        }
        this.coalesceKey = coalesceKey
        return next
    }

    /** Ends coalescing, so the next edit starts a new undo step (called when a slider drag ends). */
    fun endCoalescing() {
        coalesceKey = null
    }

    fun undo(): ThemeAppearance? = undoDraft()?.appearance

    fun undoDraft(): StudioDraftSnapshot? {
        if (!canUndo) return null
        index--
        coalesceKey = null
        return entries[index]
    }

    fun redo(): ThemeAppearance? = redoDraft()?.appearance

    fun redoDraft(): StudioDraftSnapshot? {
        if (!canRedo) return null
        index++
        coalesceKey = null
        return entries[index]
    }

    companion object {
        const val DEFAULT_MAX_UNDO_STEPS = 50
    }
}
