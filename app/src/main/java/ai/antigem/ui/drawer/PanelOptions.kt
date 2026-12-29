package ai.antigem.ui.drawer

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.*
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal const val DEFAULT_DRAWER_HEIGHT = 0.90f
internal const val DEFAULT_DRAWER_BIAS = 0f
internal const val DEFAULT_DRAWER_WIDTH = 84
internal const val DETACHED_DRAWER_PADDING_DP = 8
internal const val DETACHED_DRAWER_CORNER_DP = 24
internal const val MAX_DRAWER_WIDTH_DP = 420
internal const val DEFAULT_FOCUS_EXIT_MS = 50

@Composable
internal fun Modifier.drawerFrame(
    start: Boolean, mode: PanelMode, width: Int, height: Float, bias: Float
): Modifier {
    val gap = DETACHED_DRAWER_PADDING_DP.dp
    val frame = if (mode == PanelMode.Classic) Modifier else Modifier
        .windowInsetsPadding(WindowInsets.safeDrawing)
        .padding(start = if (start) gap else 0.dp, end = if (start) 0.dp else gap,
            top = gap, bottom = gap)
    // Fix the outer width before the sheet's own widthIn and include the gap in its swipe bounds.
    return layout { measurable, bounds ->
        val w = minOf(MAX_DRAWER_WIDTH_DP.dp.roundToPx(), (bounds.maxWidth * (width / 100f)).roundToInt())
            .coerceIn(bounds.minWidth, bounds.maxWidth)
        val floating = mode == PanelMode.Floating && bounds.maxHeight > 480.dp.roundToPx()
        val h = if (floating) (bounds.maxHeight * height).roundToInt() else bounds.maxHeight
        val child = measurable.measure(Constraints.fixed(w, h))
        val y = BiasAlignment.Vertical(if (floating) bias else 0f).align(h, bounds.maxHeight)
        layout(w, bounds.maxHeight) { child.placeRelative(0, y) }
    }.then(frame)
}

internal enum class PanelMode { Classic, Inset, Floating }
internal enum class SwipeZone { Edge, Wide, Half, Anywhere, Disabled }
internal enum class FocusTarget { Global, History, Core, Sheet, Dialog, Menu }

internal data class PanelFocus(
    val radius: Int, val dim: Int, val tint: Int = 0, val preset: Int = 0, val width: Int = DEFAULT_DRAWER_WIDTH
) {
    fun opacity(allowed: Boolean) = if (!allowed && radius > 0) maxOf(.35f, dim / 100f) else dim / 100f
}

@Composable
internal fun PanelFocus.scrim(allowed: Boolean): androidx.compose.ui.graphics.Color {
    val colors = androidx.compose.material3.MaterialTheme.colorScheme
    return when (tint) {
        1 -> colors.primary
        2 -> colors.surface
        else -> androidx.compose.ui.graphics.Color.Black
    }.copy(alpha = opacity(allowed))
}

internal fun needsLinkedMigration(linked: Boolean, hasPreference: Boolean) = linked && !hasPreference

internal class PanelOptions(context: android.content.Context) {
    private val prefs = context.getSharedPreferences("workspace_panels", 0)
    private fun mode(key: String) = PanelMode.values().firstOrNull { it.name == prefs.getString(key, null) }
        ?: PanelMode.Classic

    var historyHeight by mutableFloatStateOf(prefs.getFloat("historyHeight", DEFAULT_DRAWER_HEIGHT).coerceIn(.72f, .96f))
        private set
    var coreHeight by mutableFloatStateOf(prefs.getFloat("coreHeight", DEFAULT_DRAWER_HEIGHT).coerceIn(.72f, .96f))
        private set
    var historyBias by mutableFloatStateOf(prefs.getFloat("historyBias", DEFAULT_DRAWER_BIAS).coerceIn(-1f, 1f))
        private set
    var coreBias by mutableFloatStateOf(prefs.getFloat("coreBias", DEFAULT_DRAWER_BIAS).coerceIn(-1f, 1f))
        private set

    fun position(historyPanel: Boolean, height: Float, bias: Float) {
        val editor = prefs.edit()
        if (historyPanel || linked) {
            historyHeight = height
            historyBias = bias
            editor.putFloat("historyHeight", height).putFloat("historyBias", bias)
        }
        if (!historyPanel || linked) {
            coreHeight = height
            coreBias = bias
            editor.putFloat("coreHeight", height).putFloat("coreBias", bias)
        }
        editor.apply()
    }

    var history by mutableStateOf(mode("history"))
        private set
    var core by mutableStateOf(mode("core"))
        private set
    private fun read(prefix: String) = PanelFocus(
        prefs.getInt(prefix+"Radius", prefs.getInt("blur", global.radius)).coerceIn(0, 32),
        prefs.getInt(prefix+"Dim", global.dim).coerceIn(0, 80),
        prefs.getInt(prefix+"Tint", global.tint).coerceIn(0, 2),
        prefs.getInt(prefix+"Preset", 0).coerceIn(0, 6),
        prefs.getInt(prefix+"Width", DEFAULT_DRAWER_WIDTH).coerceIn(68, 92)
    )
    private val global get() = PanelFocus(prefs.getInt("globalRadius", 24),
        prefs.getInt("globalDim", 45), prefs.getInt("globalTint", 0))
    private fun key(target: FocusTarget) = target.name.lowercase()
    private val specs = mutableStateMapOf<FocusTarget, PanelFocus>()
    private val masks = mutableStateMapOf<FocusTarget, Int>()
    private val fields = listOf("Radius", "Dim", "Tint")
    init {
        val editor = prefs.edit()
        var dirty = false
        for (target in FocusTarget.values()) {
            val prefix = key(target)
            val drawer = target == FocusTarget.History || target == FocusTarget.Core
            val left = target == FocusTarget.History
            val spec = if (target == FocusTarget.Global) global else read(prefix)
            specs[target] = spec
            val migrated = prefs.contains(prefix + "Migrated")
            val mask = if (drawer) {
                legacyDrawerMask(
                    migrated = migrated,
                    hasRadius = prefs.contains(prefix + "Radius"),
                    radius = spec.radius,
                    hasDim = prefs.contains(prefix + "Dim"),
                    dim = spec.dim,
                    hasTint = prefs.contains(prefix + "Tint"),
                    tint = spec.tint,
                    hasLegacyBlur = prefs.contains("blur"),
                    legacyBlur = prefs.getInt("blur", 0).coerceIn(0, 32),
                    left = left
                )
            } else {
                fields.indices.sumOf { i -> if (prefs.contains(prefix + fields[i])) 1 shl i else 0 }
            }
            masks[target] = mask
            if (drawer && !migrated) {
                dirty = true
                editor.putBoolean(prefix + "Migrated", true)
                fields.forEachIndexed { i, field ->
                    if (mask and (1 shl i) == 0) editor.remove(prefix + field)
                    else if (i == 0 && !prefs.contains(prefix + field)) editor.putInt(prefix + field, spec.radius)
                }
            }
        }
        if (dirty) editor.apply()
    }
    val leftFocus get() = resolved(FocusTarget.History)
    val rightFocus get() = resolved(FocusTarget.Core)
    fun mask(target: FocusTarget) = masks.getValue(target)
    fun resolved(target: FocusTarget): PanelFocus {
        val base = specs.getValue(FocusTarget.Global)
        if (target == FocusTarget.Global) return base
        val local = specs.getValue(target)
        val bits = mask(target)
        return local.copy(radius = if (bits and 1 == 0) base.radius else local.radius,
            dim = if (bits and 2 == 0) base.dim else local.dim,
            tint = if (bits and 4 == 0) base.tint else local.tint)
    }
    var linked by mutableStateOf(prefs.getBoolean("linked", true))
        private set

    init {
        if (linked) {
            if (needsLinkedMigration(linked, prefs.contains("linked"))) {
                link(true)
            } else {
                core = history
                coreHeight = historyHeight
                coreBias = historyBias
                specs[FocusTarget.Core] = specs.getValue(FocusTarget.History)
                masks[FocusTarget.Core] = mask(FocusTarget.History)
            }
        }
    }
    var eco by mutableStateOf(prefs.getBoolean("eco", false))
        private set
    var pause by mutableStateOf(prefs.getBoolean("pause", true))
        private set
    var exitMs by mutableIntStateOf(prefs.getInt("focusExitMs", DEFAULT_FOCUS_EXIT_MS).coerceIn(0, 220))
        private set

    fun performance(ecoMode: Boolean, paused: Boolean) {
        eco = ecoMode
        pause = paused
        prefs.edit().putBoolean("eco", eco).putBoolean("pause", pause).apply()
    }

    fun exitDuration(ms: Int) {
        exitMs = ms.coerceIn(0, 220)
        prefs.edit().putInt("focusExitMs", exitMs).apply()
    }

    fun link(value: Boolean) {
        linked = value
        prefs.edit().putBoolean("linked", value).apply()
        if (value) {
            choose(true, history)
            position(true, historyHeight, historyBias)
            update(FocusTarget.History, leftFocus, mask(FocusTarget.History))
        }
    }
    var companionShortcut by mutableStateOf(prefs.getBoolean("companionShortcut", false))
        private set
    var historyZone by mutableStateOf(zone("historyZone", true))
        private set
    var coreZone by mutableStateOf(zone("coreZone", prefs.getBoolean("swipe", true)))
        private set
    private fun zone(name: String, enabled: Boolean) = SwipeZone.values().firstOrNull {
        it.name == prefs.getString(name, null)
    } ?: if (enabled) SwipeZone.Anywhere else SwipeZone.Disabled

    fun choose(left: Boolean, value: PanelMode) {
        if (left || linked) history = value
        if (!left || linked) core = value
        prefs.edit().putString("history", history.name).putString("core", core.name).apply()
    }

    fun update(target: FocusTarget, value: PanelFocus, bits: Int) {
        val editor = prefs.edit()
        fun save(id: FocusTarget) {
            val prefix = key(id)
            specs[id] = value
            masks[id] = bits
            editor.putBoolean(prefix+"Migrated", true).putInt(prefix+"Preset", value.preset)
                .putInt(prefix+"Width", value.width)
            listOf(value.radius, value.dim, value.tint).forEachIndexed { i, v ->
                if (bits and (1 shl i) != 0) editor.putInt(prefix + fields[i], v)
                else editor.remove(prefix + fields[i])
            }
        }
        save(target)
        if (linked && target == FocusTarget.History) save(FocusTarget.Core)
        if (linked && target == FocusTarget.Core) save(FocusTarget.History)
        editor.apply()
    }

    fun preset(left: Boolean, index: Int) {
        choose(left, when (index) {
            0 -> PanelMode.Classic
            1 -> PanelMode.Inset
            else -> PanelMode.Floating
        })
        position(left, when (index) {
            3 -> .72f
            4 -> .80f
            else -> DEFAULT_DRAWER_HEIGHT
        }, when (index) { 4 -> .9f; else -> DEFAULT_DRAWER_BIAS })
        val target = if (left) FocusTarget.History else FocusTarget.Core
        val (spec, bits) = presetFocusSpec(left, index, specs.getValue(FocusTarget.Global))
        update(target, spec, bits)
    }

    var navigation by mutableIntStateOf(prefs.getInt("navigation", 0).coerceIn(0, 4))
        private set

    var dense by mutableStateOf(prefs.getBoolean("dense", false))
        private set
    var contextFirst by mutableStateOf(prefs.getBoolean("contextFirst", false))
        private set

    fun chips(compact: Boolean, prioritizeContext: Boolean) {
        dense = compact
        contextFirst = prioritizeContext
        prefs.edit().putBoolean("dense", compact).putBoolean("contextFirst", prioritizeContext).apply()
    }

    fun navigate(mode: Int) {
        navigation = mode
        prefs.edit().putInt("navigation", mode).apply()
    }

    fun companion(value: Boolean) {
        companionShortcut = value
        prefs.edit().putBoolean("companionShortcut", value).apply()
    }

    fun gesture(left: Boolean, value: SwipeZone) {
        if (left) historyZone = value else coreZone = value
        prefs.edit().putString(if (left) "historyZone" else "coreZone", value.name).apply()
    }
}

private var sharedOptions: PanelOptions? = null

internal fun legacyDrawerMask(
    migrated: Boolean,
    hasRadius: Boolean,
    radius: Int,
    hasDim: Boolean,
    dim: Int,
    hasTint: Boolean,
    tint: Int,
    hasLegacyBlur: Boolean,
    legacyBlur: Int,
    left: Boolean
): Int {
    if (migrated) {
        return (if (hasRadius) 1 else 0) or (if (hasDim) 2 else 0) or (if (hasTint) 4 else 0)
    }
    val effectiveRadius = if (hasRadius) radius else if (hasLegacyBlur) legacyBlur else 0
    val radiusBit = if ((hasRadius || hasLegacyBlur) && effectiveRadius > 0) 1 else 0
    val defaultDim = if (left) 32 else 50
    val dimBit = if (hasDim && dim != 35 && dim != defaultDim) 2 else 0
    val tintBit = if (hasTint && tint != 0) 4 else 0
    return radiusBit or dimBit or tintBit
}

internal fun presetFocusSpec(
    left: Boolean,
    index: Int,
    global: PanelFocus
): Pair<PanelFocus, Int> {
    val width = if (index == 3) 76 else DEFAULT_DRAWER_WIDTH
    val bits = when (index) {
        5 -> 2
        6 -> if (global.radius > 0) 0 else 1
        else -> 0
    }
    val focus = PanelFocus(
        radius = if (index == 6 && global.radius <= 0) 16 else global.radius,
        dim = if (index == 5) 15 else global.dim,
        tint = global.tint,
        preset = index,
        width = width
    )
    return focus to bits
}

internal fun sharedPanels(context: android.content.Context): PanelOptions =
    sharedOptions ?: PanelOptions(context.applicationContext).also { sharedOptions = it }

@Composable
internal fun panelOptions(): PanelOptions {
    val app = LocalContext.current.applicationContext
    return remember(app) { sharedPanels(app) }
}
