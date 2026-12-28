package ai.antigem.companion.mascot

import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ai.antigem.i18n.L

/**
 * Root entry point for the Gemini Chan mascot.
 *
 * - Reads [MascotSettings] through [MascotPreferences.current]. When the mascot is disabled nothing
 *   is loaded and nothing is drawn (the bundled assets are not touched).
 * - When enabled, loads the bundled `gemini-chan` pack off the main thread through
 *   [BundledMascot.load] (assets -> validated bounded private cache -> decoded sprite set) and
 *   renders [MascotOverlay]. While loading nothing is shown and no touch target exists; if loading
 *   fails, a non-interactive localized unavailable label is shown instead of an invisible hitbox.
 * - The normalized settled position is read from and written to [MascotPreferences] separately
 *   from the settings, so IME clamping never drifts the persisted position.
 * - Tap calls [onOpen] when provided; otherwise (or on long press) a local controls panel opens with
 *   hide, reset position, quiet mode and close. Double tap pets the mascot (brief heart burst).
 * - `quiet` mode and the system reduced-motion setting disable animation, fling/landing and pet
 *   motion; the overlay also pauses while the host lifecycle is not RESUMED.
 * - [activity] carries optional external activity (ongoing `thinking`/`working`/`waiting`/
 *   `approval`, one-shot `success`/`error`). Its default is idle, preserving callers that only
 *   pass [composerInset] / [onOpen]. Drag/landing take precedence and the latest ongoing state
 *   resumes afterwards; one-shot events are keyed by a monotonically increasing id and are
 *   skipped (consumed) when motion is not allowed.
 * - [bubbleText] shows a speech bubble at the mascot's settled position (tap -> [onBubbleTap]
 *   or [onOpen]); [hidden] hides the overlay and local controls without changing stored position.
 * - [onMetaInteraction] (optional, default null) forwards [MascotMetaEvent] milestones (pet, edge
 *   peek, composer perch, fling) from [MascotOverlay].
 */
@Composable
fun MascotHost(
    composerInset: Dp = 0.dp,
    onOpen: (() -> Unit)? = null,
    activity: MascotActivity = MascotActivity(),
    bubbleText: String? = null,
    onBubbleTap: (() -> Unit)? = null,
    onBubbleDismiss: (() -> Unit)? = null,
    hidden: Boolean = false,
    onMetaInteraction: ((MascotMetaEvent) -> Unit)? = null,
    onOverview: (() -> Unit)? = null,
    onAvailability: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current.applicationContext
    val settings = MascotPreferences.current()
    val position = MascotPreferences.currentPosition()
    val systemReducedMotion = rememberSystemReducedMotion()
    var controlsVisible by remember { mutableStateOf(false) }
    var mascot by remember { mutableStateOf<MascotSpriteSet?>(null) }
    var loadFailed by remember { mutableStateOf(false) }

    LaunchedEffect(settings.enabled) {
        if (!settings.enabled) {
            mascot = null
            loadFailed = false
            controlsVisible = false
            return@LaunchedEffect
        }
        loadFailed = false
        when (val result = BundledMascot.load(context)) {
            is BundledMascotResult.Ready -> {
                mascot = result.mascot
                loadFailed = false
            }
            is BundledMascotResult.Unavailable -> {
                mascot = null
                loadFailed = true
            }
        }
    }

    LaunchedEffect(settings.enabled, mascot) { onAvailability(settings.enabled && mascot != null) }
    if (!settings.enabled) return

    val loaded = mascot
    if (loaded == null) {
        if (loadFailed) {
            // Visible, non-interactive notice only: no overlay, no hitbox, no fake state.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .padding(12.dp),
                contentAlignment = Alignment.TopEnd,
            ) {
                Text(
                    text = L.settings.mascot.unavailable,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }

    val reducedMotion = systemReducedMotion || settings.quiet

    Box(Modifier.fillMaxSize()) {
        MascotOverlay(
            sprite = loaded,
            contentDescription = L.settings.mascot.title,
            size = settings.sizeDp.dp,
            opacity = settings.opacity,
            reducedMotion = reducedMotion,
            initialPositionNormalized = position,
            composerInset = composerInset,
            onSettled = { settled -> MascotPreferences.updatePosition(context, settled) },
            onOpen = {
                if (onOpen != null) onOpen() else controlsVisible = true
            },
            onPet = {
                // Heart feedback is drawn by MascotOverlay; kept as a hook for future reactions.
            },
            onMenu = { controlsVisible = true },
            petActionLabel = L.settings.mascot.pet,
            activity = activity,
            bubbleText = bubbleText,
            onBubbleTap = onBubbleTap ?: onOpen,
            onBubbleDismiss = onBubbleDismiss,
            hidden = hidden,
            onMetaInteraction = onMetaInteraction,
        )

        if (controlsVisible && !hidden) {
            MascotLocalControls(
                settings = settings,
                onOverview = onOverview,
                onHide = {
                    MascotPreferences.update(context, settings.copy(enabled = false))
                    controlsVisible = false
                },
                onResetPosition = { MascotPreferences.resetPosition(context) },
                onToggleQuiet = {
                    MascotPreferences.update(context, settings.copy(quiet = !settings.quiet))
                },
                onClose = { controlsVisible = false },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(12.dp),
            )
        }
    }
}

@Composable
private fun MascotLocalControls(
    onOverview: (() -> Unit)?,
    settings: MascotSettings,
    onHide: () -> Unit,
    onResetPosition: () -> Unit,
    onToggleQuiet: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = L.settings.mascot.title,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
            if (onOverview != null) TextButton(onClick = { onClose(); onOverview() }) {
                Text(L.workspacePanel.overview)
            }
            TextButton(onClick = onHide) {
                Text(L.settings.mascot.hide)
            }
            TextButton(onClick = onResetPosition) {
                Text(L.settings.mascot.resetPosition)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = settings.quiet, onCheckedChange = { onToggleQuiet() })
                TextButton(onClick = onToggleQuiet) {
                    Text(L.settings.mascot.quiet)
                }
            }
            TextButton(onClick = onClose) {
                Text(L.settings.mascot.close)
            }
        }
    }
}

/**
 * System "remove animations" / reduced motion: Android's animator or transition duration scale at 0.
 * Observed while composed so changing the system setting takes effect immediately.
 */
@Composable
private fun rememberSystemReducedMotion(): Boolean {
    val context = LocalContext.current.applicationContext
    fun read(): Boolean {
        val resolver = context.contentResolver
        return try {
            val animatorScale = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
            val transitionScale = Settings.Global.getFloat(resolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 1f)
            animatorScale == 0f || transitionScale == 0f
        } catch (_: Throwable) {
            false
        }
    }
    var reduced by remember { mutableStateOf(read()) }
    DisposableEffect(context) {
        val resolver = context.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                reduced = read()
            }
        }
        try {
            resolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
                false,
                observer,
            )
            resolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.TRANSITION_ANIMATION_SCALE),
                false,
                observer,
            )
        } catch (_: Throwable) {
            // Settings provider unavailable: keep the value read at composition time.
        }
        onDispose {
            try {
                resolver.unregisterContentObserver(observer)
            } catch (_: Throwable) {
                // Ignore.
            }
        }
    }
    return reduced
}
