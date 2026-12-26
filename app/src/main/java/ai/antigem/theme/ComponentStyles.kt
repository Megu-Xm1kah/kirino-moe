package ai.antigem.theme

/**
 * Per-component appearance overrides.
 *
 * A component override may only change material and tint fields of [SurfaceStyle]; wallpaper, framing and ambient
 * settings stay on the corresponding surface. Component overrides merge over that surface (sidebar* over sidebar,
 * terminal over terminal, everything else over chat), preserving explicit values such as `0f` and `"none"`.
 */
object ComponentStyles {
    const val TOP_BAR = "topBar"
    const val COMPOSER = "composer"
    const val BUBBLES = "bubbles"
    const val THINKING = "thinking"
    const val TOOLS = "tools"
    const val SIDEBAR_HEADER = "sidebarHeader"
    const val SIDEBAR_ROW = "sidebarRow"
    const val SIDEBAR_FOOTER = "sidebarFooter"
    const val SWITCHER = "switcher"
    const val CODE = "code"
    const val SETTINGS = "settings"
    const val TERMINAL = "terminal"

    /** Every component key allowed in [ThemeAppearance.components], in deterministic order. */
    val KEYS: List<String> = listOf(
        TOP_BAR,
        COMPOSER,
        BUBBLES,
        THINKING,
        TOOLS,
        SIDEBAR_HEADER,
        SIDEBAR_ROW,
        SIDEBAR_FOOTER,
        SWITCHER,
        CODE,
        SETTINGS,
        TERMINAL
    )

    /** The canonical allowlisted key for [rawKey] (case-insensitive), or null when it is not allowed. */
    fun normalizeKey(rawKey: String?): String? {
        val trimmed = rawKey?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return KEYS.firstOrNull { it.equals(trimmed, ignoreCase = true) }
    }

    fun isAllowed(rawKey: String?): Boolean = normalizeKey(rawKey) != null

    /**
     * Keeps only the fields a component may override: opacity, blurDp, blurEnabled, cornerDp, borderDp, borderMode,
     * borderColor, borderEndColor, borderOpacity, tintColor and tintOpacity. Everything else inherits from the surface.
     */
    fun restrict(style: SurfaceStyle): SurfaceStyle = SurfaceStyle(
        opacity = style.opacity,
        blurDp = style.blurDp,
        blurEnabled = style.blurEnabled,
        cornerDp = style.cornerDp,
        borderDp = style.borderDp,
        borderMode = style.borderMode,
        borderColor = style.borderColor,
        borderEndColor = style.borderEndColor,
        borderOpacity = style.borderOpacity,
        tintColor = style.tintColor,
        tintOpacity = style.tintOpacity
    )

    /**
     * Canonicalizes, validates and bounds [overrides]: unknown keys are dropped, only allowlisted material/tint
     * fields remain, values are bounded, and empty overrides are removed.
     */
    fun normalizeOverrides(overrides: Map<String, SurfaceStyle>): Map<String, SurfaceStyle> {
        if (overrides.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, SurfaceStyle>()
        overrides.forEach { (rawKey, rawStyle) ->
            val key = normalizeKey(rawKey) ?: return@forEach
            val style = restrict(rawStyle).bounded().takeUnless { it.isEmpty() } ?: return@forEach
            out[key] = style
        }
        return out
    }

    /**
     * Which surface a component inherits from: sidebar* → sidebar, terminal → terminal, everything else chat.
     * The key is normalized first so calls like "SidebarRow" or "TERMINAL" resolve like their canonical keys.
     */
    fun baseSurfaceKey(key: String): String {
        val canonical = normalizeKey(key) ?: key
        return when {
            canonical.startsWith("sidebar") -> "sidebar"
            canonical == TERMINAL -> "terminal"
            else -> "chat"
        }
    }
}

/** Allowlisted component style keys, in deterministic order. */
val COMPONENT_KEYS: List<String> get() = ComponentStyles.KEYS

/** The raw component override stored under [key], without merging over its surface; null when absent or unknown. */
fun ThemeAppearance.componentOverride(key: String): SurfaceStyle? {
    val canonical = ComponentStyles.normalizeKey(key) ?: return null
    return components[canonical]
        ?: components.entries.firstOrNull { it.key.equals(canonical, ignoreCase = true) }?.value
}

/**
 * The effective style for component [key]: the raw component override's set fields merged over the corresponding
 * surface style (sidebar* over sidebar, terminal over terminal, everything else over chat). Null fields inherit from
 * the surface; explicit zero and explicit `"none"` are kept.
 */
fun ThemeAppearance.componentStyle(key: String): SurfaceStyle {
    val canonical = ComponentStyles.normalizeKey(key) ?: key
    val surface = when (ComponentStyles.baseSurfaceKey(canonical)) {
        "sidebar" -> sidebar
        "terminal" -> terminal
        else -> chat
    }
    val base = global?.mergeWith(surface) ?: surface ?: SurfaceStyle()
    val override = componentOverride(canonical) ?: return base
    val restricted = ComponentStyles.restrict(override)
    return base.copy(
        opacity = restricted.opacity ?: base.opacity,
        blurDp = restricted.blurDp ?: base.blurDp,
        blurEnabled = restricted.blurEnabled ?: base.blurEnabled,
        cornerDp = restricted.cornerDp ?: base.cornerDp,
        borderDp = restricted.borderDp ?: base.borderDp,
        borderMode = restricted.borderMode ?: base.borderMode,
        borderColor = restricted.borderColor ?: base.borderColor,
        borderEndColor = restricted.borderEndColor ?: base.borderEndColor,
        borderOpacity = restricted.borderOpacity ?: base.borderOpacity,
        tintColor = restricted.tintColor ?: base.tintColor,
        tintOpacity = restricted.tintOpacity ?: base.tintOpacity
    )
}
