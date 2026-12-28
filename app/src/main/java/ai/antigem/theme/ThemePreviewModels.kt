package ai.antigem.theme

import ai.antigem.ui.drawer.PanelFocus

enum class PreviewScene {
    CHAT, SIDEBAR, CORE, SETTINGS, SHEET, DIALOG, TERMINAL;

    fun toSurfaceKind() = when (this) {
        SIDEBAR -> SurfaceKind.SIDEBAR
        TERMINAL -> SurfaceKind.TERMINAL
        else -> SurfaceKind.CHAT
    }

    companion object {
        fun parse(raw: String?): PreviewScene? = when (raw?.lowercase()) {
            "global" -> CHAT
            "history" -> SIDEBAR
            else -> values().firstOrNull { it.name.equals(raw, true) }
        }
    }
}

fun SurfaceKind.toPreviewScene() = when (this) {
    SurfaceKind.CHAT -> PreviewScene.CHAT
    SurfaceKind.SIDEBAR -> PreviewScene.SIDEBAR
    SurfaceKind.TERMINAL -> PreviewScene.TERMINAL
}

enum class ChatPreviewScenario {
    RICH, THINKING, TOOLS, CODE, CONVERSATION;

    companion object {
        fun parse(raw: String?): ChatPreviewScenario? = when (raw?.lowercase()) {
            "default" -> RICH
            "chat" -> CONVERSATION
            else -> values().firstOrNull { it.name.equals(raw, true) }
        }
    }
}

data class PreviewFocusOverride(val radius: Int? = null, val dim: Int? = null, val tint: Int? = null) {
    internal fun applyTo(base: PanelFocus) = base.copy(
        radius = radius?.coerceIn(0, 32) ?: base.radius,
        dim = dim?.coerceIn(0, 80) ?: base.dim,
        tint = tint?.coerceIn(0, 2) ?: base.tint
    )
}

internal fun resolvePreviewFocus(base: PanelFocus, override: PreviewFocusOverride?) =
    override?.applyTo(base) ?: base

data class ChatPreviewDisplay(
    val fontScale: Float = 1f,
    val appFontScale: Float = 1f,
    val groupAgentSteps: Boolean = false,
    val showMessageStats: Boolean = true,
    val showReplyCost: Boolean = false,
    val densePills: Boolean? = null,
    val contextFirst: Boolean? = null,
    val appliedAppFontScale: Float = appFontScale
)

internal fun previewUiFontMultiplier(display: ChatPreviewDisplay): Float =
    display.appFontScale.coerceAtLeast(.1f) / display.appliedAppFontScale.coerceAtLeast(.1f)

internal fun previewChatFontMultiplier(display: ChatPreviewDisplay): Float =
    display.fontScale.coerceAtLeast(.1f) / display.appFontScale.coerceAtLeast(.1f)
