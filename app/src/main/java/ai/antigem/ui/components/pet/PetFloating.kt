package ai.antigem.ui.components.pet

import ai.antigem.MainActivity
import ai.antigem.data.voice.VoiceCallLauncher
import ai.antigem.domain.model.AgentKind
import ai.antigem.i18n.L
import ai.antigem.ui.chat.ChatViewModel
import ai.antigem.ui.components.MascotSpeechBubble
import ai.antigem.ui.components.PetMenu
import ai.antigem.ui.components.PetSession
import ai.antigem.ui.components.anchorAboveHead
import android.annotation.SuppressLint
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.input.InputManager
import android.os.Build
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The pet over other apps (Settings → Pets → Outside AntiGem, off by default): once AntiGem leaves the screen the pet
 * floats on over the home screen and other apps ("Display over other apps"). Back in AntiGem the in-app pet
 * (FloatingMascot) takes over at the same place ([PetHandover]), so there are never two.
 *
 * Small windows instead of one full-screen layer (that would block the phone, and Android 12+ also blocks taps that
 * pass through another app's window):
 *  - the pet: just around it, takes its touches by raw screen position (the window moves under the finger) and moves
 *    with it only while it moves; a still pet costs nothing, as in the app
 *  - the stage: hearts, sparkles, the pet's own effects and its speech bubble; never takes touches and is drawn at the
 *    opacity Android still lets taps through, so there is no dead spot around the pet; up only while it shows something
 *  - the menu: the long-press menu; a tap anywhere else closes it
 *
 * "While an agent works": out while any chat of any agent works, gone a few seconds after the last one finished
 * (after its celebration). Hide on its menu: hidden until AntiGem is opened again.
 */
@OptIn(ExperimentalCoroutinesApi::class)
object PetFloating : LifecycleOwner, SavedStateRegistryOwner {
    private const val TAG = "PetFloating"
    /** "While an agent works": how long it stays after the last chat finished (its celebration plays first). */
    private const val LINGER_MS = 5000L
    /** A chat counts as finished once it stayed idle this long (Antigravity's flag blinks off between steps). */
    private const val SETTLE_MS = 1500L
    private const val ID_FX = "pet_fx"
    private const val ID_BUBBLE = "pet_bubble"
    /** The hop before a chat opens: up and down in ~0.2 s, then its landing squash. */
    private const val OPEN_AFTER_HOP_MS = 320L
    /** The long-press glance stays this long, and this long again after each touch in it. */
    private const val GLANCE_S = 12f

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    /** Main, not immediate: a tap in a window must not remove that window while it still handles the tap. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var app: Context? = null
    private var wm: WindowManager? = null
    private var attached = false

    /** The app's chat state (null once that screen is gone for good): tells whether an agent works. */
    private val chat = MutableStateFlow<ChatViewModel?>(null)
    /** Hidden from its menu: out of sight until AntiGem is opened again. */
    private val hiddenOutside = MutableStateFlow(false)

    /** Any chat of any agent works: the sidebar's running dot (as ChatCompletionMonitor reads it), or the chat on screen. */
    private val working: StateFlow<Boolean> = chat
        .flatMapLatest { vm ->
            if (vm == null) flowOf(false)
            else combine(vm.allConversations, vm.systemConnectionState, vm.isCurrentChatActivelyRunning) { convs, conn, current ->
                val hub = conn.isHubOnline
                current || convs.any { c ->
                    (c.isRunning && (hub || c.agent != AgentKind.AGY)) || (c.agent == AgentKind.AGY && hub && c.notFullyIdle)
                }
            }
        }
        .distinctUntilChanged()
        .transformLatest { busy ->
            if (!busy) delay(SETTLE_MS)
            emit(busy)
        }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, false)

    /** "While an agent works": while one works, and a little after. */
    private val agentTime: StateFlow<Boolean> = working
        .transformLatest { w ->
            if (!w) delay(LINGER_MS)
            emit(w)
        }
        .stateIn(scope, SharingStarted.Eagerly, false)

    private class Win(val view: View, val params: WindowManager.LayoutParams)
    private var petWin: Win? = null
    private var stageWin: Win? = null
    private var menuWin: Win? = null

    /** One showing of the pet outside: its simulation, look and window sizes (px). */
    private class Session(val settings: PetSettings, val density: Float, val area: Rect, val screenW: Int) {
        val d = density * settings.size
        val kind = settings.kind
        val look = settings.look()
        val sim = PetSim(d)
        val art = createArtFor(settings, d)
        val labels = menuLabelsFor(settings)
        private val r = 24f * d

        // the pet's window, px around the body center (left, top, right, bottom): ears / antennas and hops above, the
        // ground shadow below; a picture pet's grows only toward where its picture on screen reaches (PetArt.windowFrame)
        val frame = FloatArray(4)
        private val want = FloatArray(4)
        val hit = FloatArray(4)
        val petW get() = (frame[2] - frame[0]).roundToInt()
        val petH get() = (frame[3] - frame[1]).roundToInt()

        /** The frame the pet needs now; true when the window must change size. Quantized: no resize for a pixel or two. */
        fun wantFrame(): Boolean {
            art.windowFrame(sim, want)
            if (art is ai.antigem.ui.components.pet.pack.SpritePetArt) {
                val q = 6f * density
                for (i in 0..3) want[i] = if (i < 2) kotlin.math.floor(want[i] / q) * q else kotlin.math.ceil(want[i] / q) * q
            }
            if (want.contentEquals(frame)) return false
            want.copyInto(frame)
            return true
        }

        /** A touch at ([x], [y]) in the pet window: on the pet's body (picture pets), or anywhere (the drawn pets). */
        fun onBody(x: Float, y: Float): Boolean {
            if (!art.hitFrame(sim, hit)) return true
            val bx = x + frame[0]
            val by = y + frame[1]
            return bx >= hit[0] && bx <= hit[2] && by >= hit[1] && by <= hit[3]
        }

        /** -1 when ([x]) in the pet window is left of the body center, else 1. */
        fun side(x: Float): Int = if (x + frame[0] < 0f) -1 else 1

        // the stage: hearts rise, sparkles fly, the bubble sits above the head (or below it near the top)
        val stageW = min(max(300f * density, 9f * r).roundToInt(), screenW)
        val stageUp = 60f * density + 8f * r
        val stageH = (stageUp + 80f * density + 2.5f * r).roundToInt()
        var stageX = 0
        var stageY = 0

        var menuSize = IntSize.Zero
        var hideJob: Job? = null
        var stageHideJob: Job? = null

        init {
            sim.art = art
            sim.lines = linesFor(settings)
            sim.tuning = settings.tuning()
            sim.boundsW = area.width().toFloat()
            sim.boundsH = area.height().toFloat()
            wantFrame()
        }
    }

    private var session: Session? = null

    /** Starts following the pet's settings and the app (MainActivity calls it every time it is created). Main thread. */
    fun attach(context: Context, vm: ChatViewModel) {
        chat.value = vm
        // that screen is gone for good (the app was closed): no agent state from it any more
        vm.addCloseable(java.lang.AutoCloseable { if (chat.value === vm) chat.value = null })
        if (attached) return
        attached = true
        val a = context.applicationContext
        app = a
        wm = a.getSystemService(WindowManager::class.java)
        savedStateController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        val prefs = vm.authPreferences

        scope.launch {
            val chosen = combine(prefs.isGemmyEnabled, prefs.hasSeenGemmyIntro, prefs.petSettingsJson) { on, intro, json ->
                if (on && intro) PetSettings.fromJson(json).takeIf { it.outside } else null
            }
            combine(chosen, PetSession.hidden, hiddenOutside, VoiceCallLauncher.appVisible, agentTime) { s, hiddenInApp, hidden, appVisible, agent ->
                s?.takeIf {
                    !hiddenInApp && !hidden && !appVisible &&
                        (it.outsideWhen == PetSettings.OUTSIDE_ALWAYS || agent) && Settings.canDrawOverlays(a)
                }
            }.distinctUntilChanged().collect { show(it) }
        }
        // hidden from its menu: back once AntiGem is opened
        scope.launch { VoiceCallLauncher.appVisible.collect { if (it) hiddenOutside.value = false } }
        // turned or resized: start again at the same share of the screen
        a.registerComponentCallbacks(object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) {
                val ses = session ?: return
                scope.launch {
                    if (session !== ses) return@launch
                    val now = screenArea(a) ?: return@launch
                    if (now.first != ses.area || now.second != ses.screenW || a.resources.displayMetrics.density != ses.density) {
                        close()
                        open(ses.settings)
                    }
                }
            }

            @Suppress("OVERRIDE_DEPRECATION")
            override fun onLowMemory() {}
        })
    }

    // ------------------------------------------------------------------------------------------------ windows

    private fun show(s: PetSettings?) {
        if (session?.settings == s) return
        close()
        if (s != null) open(s)
    }

    private fun open(s: PetSettings) {
        val a = app ?: return
        val (area, screenW) = screenArea(a) ?: return
        val ses = Session(s, a.resources.displayMetrics.density, area, screenW)
        val sim = ses.sim
        PetHandover.startOutside(sim)
        if (sim.x < 0f) {
            // never shown before: where the app's pet starts too
            sim.x = sim.boundsW - sim.r * 1.3f - 6f * ses.d
            sim.y = sim.boundsH * 0.62f
        }
        session = ses
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        petWin = addPet(a, ses)
        if (petWin == null) {
            close()
            return
        }
        stageWin = addStage(a, ses)
    }

    private fun close() {
        val ses = session ?: return
        PetHandover.save(ses.sim, overlay = true)
        ses.hideJob?.cancel()
        ses.stageHideJob?.cancel()
        menuWin = remove(menuWin)
        stageWin = remove(stageWin)
        petWin = remove(petWin)
        session = null
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
    }

    /**
     * The part of the screen the pet may use, in screen px (the status / navigation bars and cutouts left out, also
     * while an app hides them, so it never jumps), and the screen's width.
     */
    private fun screenArea(a: Context): Pair<Rect, Int>? {
        val w = wm ?: return null
        return runCatching {
            if (Build.VERSION.SDK_INT >= 30) {
                val m = w.maximumWindowMetrics
                val b = m.bounds
                val ins = m.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                Rect(b.left + ins.left, b.top + ins.top, b.right - ins.right, b.bottom - ins.bottom) to b.width()
            } else {
                @Suppress("DEPRECATION") val display = w.defaultDisplay
                val usable = DisplayMetrics() // without the navigation bar
                @Suppress("DEPRECATION") display.getMetrics(usable)
                val real = DisplayMetrics()
                @Suppress("DEPRECATION") display.getRealMetrics(real)
                @SuppressLint("DiscouragedApi", "InternalInsetResource")
                val id = a.resources.getIdentifier("status_bar_height", "dimen", "android")
                val top = if (id > 0) a.resources.getDimensionPixelSize(id) else (24 * real.density).roundToInt()
                Rect(0, top, usable.widthPixels, usable.heightPixels) to real.widthPixels
            }
        }.onFailure { Log.w(TAG, "screen size: ${it.message}") }.getOrNull()?.takeIf { it.first.width() > 0 && it.first.height() > 0 }
    }

    /** An overlay window placed by screen position (over bars and cutouts alike); it never takes the keyboard. */
    private fun params(width: Int, height: Int, flags: Int): WindowManager.LayoutParams = WindowManager.LayoutParams(
        width, height,
        if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
        flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        if (Build.VERSION.SDK_INT >= 30) {
            fitInsetsTypes = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else if (Build.VERSION.SDK_INT >= 28) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        title = "Kirino pet"
    }

    /** [root] with the owners Compose needs, holding a ComposeView with [content]. */
    private fun host(root: FrameLayout, content: @Composable () -> Unit): FrameLayout {
        root.setViewTreeLifecycleOwner(this)
        root.setViewTreeSavedStateRegistryOwner(this)
        root.addView(
            ComposeView(root.context).apply { setContent(content) },
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        return root
    }

    private fun add(root: View, p: WindowManager.LayoutParams): Win? {
        val w = wm ?: return null
        val added = runCatching { w.addView(root, p) }
        if (added.isFailure) {
            Log.w(TAG, "pet window: ${added.exceptionOrNull()?.message}")
            return null
        }
        return Win(root, p)
    }

    private fun remove(win: Win?): Win? {
        win?.let { runCatching { wm?.removeView(it.view) } }
        return null
    }

    private fun update(win: Win) {
        runCatching { wm?.updateViewLayout(win.view, win.params) }
    }

    /** Every simulated frame: the windows go where the pet is; the stage and the menu come and go with what they show. */
    private fun follow(ses: Session) {
        if (session !== ses) return
        val s = ses.sim
        petWin?.let { w ->
            val resized = ses.wantFrame()
            if (resized) {
                w.params.width = ses.petW
                w.params.height = ses.petH
            }
            if (placePet(ses, w.params) || resized) update(w)
        }
        PetHandover.save(s, overlay = true)

        stageWin?.let { w ->
            if (s.speechVisible || particlesAlive(s)) {
                ses.stageHideJob?.cancel()
                ses.stageHideJob = null
                if (placeStage(ses, w.params)) update(w)
                if (w.view.visibility != View.VISIBLE) w.view.visibility = View.VISIBLE
            } else if (w.view.visibility == View.VISIBLE && ses.stageHideJob == null) {
                // a moment for the bubble to fade out, then out of the way
                ses.stageHideJob = scope.launch {
                    delay(350)
                    ses.stageHideJob = null
                    if (session === ses) w.view.visibility = View.GONE
                }
            }
        }

        if (s.menuOpen) {
            val m = menuWin
            if (m == null) menuWin = app?.let { addMenu(it, ses) }
            else if (placeMenu(ses, m.params)) update(m)
        } else {
            menuWin = remove(menuWin)
        }

        if (s.hideRequested && ses.hideJob == null) {
            // Hide on its menu: it waves goodbye first
            ses.hideJob = scope.launch {
                delay(1100)
                s.hideRequested = false
                hiddenOutside.value = true
                app?.let { Toast.makeText(it, L.pets.settings.hiddenOutside(ses.settings.displayName()), Toast.LENGTH_LONG).show() }
            }
        }
    }

    private fun particlesAlive(s: PetSim): Boolean {
        for (i in 0 until MAX_PARTICLES) if (s.pLife[i] > 0f) return true
        return false
    }

    /**
     * Double-tap (when set to) and the menu's Open chat / Float: the chat that needs the user most (waiting for an
     * approval or an answer the longest, else the one working that started last; else the chat it was on), in the
     * floating chat window ([float]) or in AntiGem. The floating window shows the app's chat, so it needs the app
     * running (as the home screen's Reply links): otherwise the chat opens in AntiGem.
     */
    /** The pet's short hop first ([PetSim.onOpenChat]), then [openChat] once it has landed; one at a time. */
    private var openJob: Job? = null

    /** [target]: the chat to open (id, agent); null: the one that needs the user most. */
    private fun hopThenOpen(sim: PetSim, float: Boolean, target: Pair<String, AgentKind>? = null) {
        if (openJob?.isActive == true) return
        sim.onOpenChat()
        openJob = scope.launch {
            delay(OPEN_AFTER_HOP_MS)
            openChat(target ?: ai.antigem.data.attention.AgentNotifier.bestChatToOpen(), float)
        }
    }

    private fun openChat(best: Pair<String, AgentKind>?, float: Boolean) {
        val a = app ?: return
        val vm = chat.value
        val intent = when {
            vm == null -> best?.let { ai.antigem.data.homescreen.HomeLinks.intent(a, ai.antigem.data.homescreen.HomeLinks.Target.Chat(it.second, it.first)) }
                ?: Intent(a, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            float && MainActivity.currentInstance != null -> {
                best?.let { vm.openChatFromOutside(it.first, it.second) }
                Intent(a, ai.antigem.ui.bubble.FloatingChatActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                )
            }
            else -> {
                best?.let {
                    vm.requestViewMode("CHAT")
                    vm.openChatFromOutside(it.first, it.second)
                }
                Intent(a, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
        }
        runCatching { a.startActivity(intent) }.onFailure { Log.w(TAG, "open chat: ${it.message}") }
    }

    /** Approve / Deny / an answer from the glance; says why when it did not work. */
    private fun answerFromGlance(c: ai.antigem.data.attention.AttentionHub.ChatState, item: ai.antigem.data.attention.AttentionHub.Item, action: String, answer: String?) {
        scope.launch {
            ai.antigem.data.attention.AttentionHub.answer(c.id, item.id, action, answer).onFailure { e ->
                app?.let { Toast.makeText(it, L.attention.notifier.didNotWorkValue(e.message.orEmpty()), Toast.LENGTH_SHORT).show() }
            }
        }
    }

    /** Stop on the glance: the chat's current turn ends (as its stop button in the chat). */
    private fun stopFromGlance(c: ai.antigem.data.attention.AttentionHub.ChatState) {
        if (!ai.antigem.data.jarvis.JarvisController.isAttached) return
        scope.launch { runCatching { ai.antigem.data.jarvis.JarvisDriver.stop(c.id) }.onFailure { Log.w(TAG, "stop: ${it.message}") } }
    }

    /** Opens AntiGem on Settings → Pets (the pet's menu). */
    private fun openSettings() {
        val a = app ?: return
        chat.value?.let {
            it.requestViewMode("CHAT")
            it.requestSettingsSection("PETS")
        }
        runCatching {
            a.startActivity(Intent(a, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }.onFailure { Log.w(TAG, "open app: ${it.message}") }
    }

    // ---- the pet

    private fun addPet(a: Context, ses: Session): Win? {
        val p = params(ses.petW, ses.petH, WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
        // it grows and moves in one go (a picture pet lifted, a thought cloud): no system move animation in between
        if (Build.VERSION.SDK_INT >= 34) p.setCanPlayMoveAnimation(false)
        placePet(ses, p)
        return add(host(PetTouchFrame(a, ses)) { PetBody(ses) }, p)
    }

    /** Puts the pet's window on the pet; false when it is there already. */
    private fun placePet(ses: Session, p: WindowManager.LayoutParams): Boolean {
        val x = (ses.area.left + ses.sim.x + ses.frame[0]).roundToInt()
        val y = (ses.area.top + ses.sim.y + ses.frame[1]).roundToInt()
        if (x == p.x && y == p.y) return false
        p.x = x
        p.y = y
        return true
    }

    @Composable
    private fun PetBody(ses: Session) {
        val s = ses.sim
        val haptic = LocalHapticFeedback.current
        SideEffect {
            s.hapticLight = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
            s.hapticStrong = { haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
        }
        val agentWorking by working.collectAsState()
        LaunchedEffect(agentWorking) { s.setAgentWorking(agentWorking) }
        PetAttentionEffects(s, s.tuning.agentReact)
        LaunchedEffect(s) { runPetLoop(s) }
        // the windows follow the pet (moved only when it moved)
        LaunchedEffect(s) { snapshotFlow { s.frame }.collect { follow(ses) } }
        val opacity = ses.settings.opacity
        Canvas(Modifier.fillMaxSize().then(if (opacity < 0.99f) Modifier.graphicsLayer { alpha = opacity } else Modifier)) {
            s.frame // redraw on every simulated frame
            // drawPet centers the body on the canvas: move that center to where the body sits in this window
            translate(left = -ses.frame[0] - size.width / 2f, top = -ses.frame[1] - size.height / 2f) { drawPet(s, ses.art, particles = false) }
        }
    }

    // ---- the stage (effects and the speech bubble)

    private fun addStage(a: Context, ses: Session): Win? {
        val p = params(ses.stageW, ses.stageH, WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        p.alpha = passThroughAlpha(a)
        placeStage(ses, p)
        val root = host(FrameLayout(a)) { Stage(ses) }
        root.visibility = View.GONE
        return add(root, p)
    }

    /** Android 12+ lets a tap through another app's window only while that window is at most this opaque (0.8). */
    private fun passThroughAlpha(a: Context): Float {
        if (Build.VERSION.SDK_INT < 31) return 1f
        val max = runCatching { a.getSystemService(InputManager::class.java).maximumObscuringOpacityForTouch }.getOrDefault(0.8f)
        return min(0.8f, max)
    }

    private fun placeStage(ses: Session, p: WindowManager.LayoutParams): Boolean {
        val x = (ses.area.left + ses.sim.x - ses.stageW / 2f).roundToInt().coerceIn(0, max(0, ses.screenW - ses.stageW))
        val y = (ses.area.top + ses.sim.y - ses.stageUp).roundToInt()
        ses.stageX = x
        ses.stageY = y
        if (x == p.x && y == p.y) return false
        p.x = x
        p.y = y
        return true
    }

    @Composable
    private fun Stage(ses: Session) {
        val s = ses.sim
        val opacity = ses.settings.opacity
        Layout(
            modifier = Modifier.fillMaxSize(),
            content = {
                Canvas(Modifier.layoutId(ID_FX).then(if (opacity < 0.99f) Modifier.graphicsLayer { alpha = opacity } else Modifier)) {
                    s.frame // redraw on every simulated frame
                    drawParticles(s, ses.art, (ses.stageX - ses.area.left).toFloat(), (ses.stageY - ses.area.top).toFloat())
                }
                AnimatedVisibility(
                    visible = s.speechVisible,
                    modifier = Modifier.layoutId(ID_BUBBLE),
                    enter = fadeIn() + scaleIn(initialScale = 0.6f, transformOrigin = TransformOrigin(0.5f, 1f)),
                    exit = fadeOut() + scaleOut(targetScale = 0.8f, transformOrigin = TransformOrigin(0.5f, 1f))
                ) {
                    MascotSpeechBubble(s.speechText)
                }
            }
        ) { measurables, constraints ->
            val fx = measurables.first { it.layoutId == ID_FX }.measure(Constraints.fixed(constraints.maxWidth, constraints.maxHeight))
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            val bubble = measurables.firstOrNull { it.layoutId == ID_BUBBLE }
                ?.measure(loose.copy(maxWidth = min(loose.maxWidth, 240.dp.roundToPx())))
            val pad = 6.dp.roundToPx()
            layout(constraints.maxWidth, constraints.maxHeight) {
                s.frame // re-place (no re-measure) on every simulated frame
                fx.place(0, 0)
                if (bubble != null) {
                    val at = anchorAboveHead(s, bubble.width, bubble.height, ses.area.width(), pad)
                    bubble.place(ses.area.left + at.x - ses.stageX, ses.area.top + at.y - ses.stageY)
                }
            }
        }
    }

    // ---- the long-press menu

    private fun addMenu(a: Context, ses: Session): Win? {
        val p = params(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        )
        placeMenu(ses, p)
        val root = OutsideFrame(a) {
            ses.sim.menuOpen = false
            ses.sim.poke()
        }
        return add(host(root) { MenuContent(ses) }, p)
    }

    /** Above the pet's head, kept on screen (below it when there is no room above), as in the app. */
    private fun placeMenu(ses: Session, p: WindowManager.LayoutParams): Boolean {
        val density = app?.resources?.displayMetrics?.density ?: return false
        val w = if (ses.menuSize.width > 0) ses.menuSize.width else (250 * density).roundToInt()
        val h = if (ses.menuSize.height > 0) ses.menuSize.height else (126 * density).roundToInt()
        val at = anchorAboveHead(ses.sim, w, h, ses.area.width(), 0)
        val x = ses.area.left + at.x
        // the glance can be taller than the room above or below the pet: kept on screen
        val y = ses.area.top + at.y.coerceIn(0, max(0, ses.area.height() - h))
        if (x == p.x && y == p.y) return false
        p.x = x
        p.y = y
        return true
    }

    @Composable
    private fun MenuContent(ses: Session) {
        val s = ses.sim
        Box(
            Modifier
                .onSizeChanged { size ->
                    if (size != ses.menuSize) {
                        ses.menuSize = size
                        menuWin?.let { w -> if (placeMenu(ses, w.params)) update(w) }
                    }
                }
                .padding(8.dp) // room for the shadow
        ) {
            PetGlancePanel(
                onTouch = { s.keepMenuOpen(GLANCE_S) },
                onAnswer = { c, item, action, answer ->
                    s.keepMenuOpen(GLANCE_S)
                    answerFromGlance(c, item, action, answer)
                },
                onOpen = { c, float -> hopThenOpen(s, float, c.id to c.agent) },
                onStop = { c ->
                    s.keepMenuOpen(GLANCE_S)
                    stopFromGlance(c)
                }
            ) { noChat ->
                PetMenu(
                    labels = ses.labels,
                    onDance = s::dance,
                    onSpecial = s::special,
                    onTreat = s::treat,
                    onNap = s::nap,
                    onSettings = {
                        s.menuOpen = false
                        openSettings()
                    },
                    onHide = s::hide,
                    // with a chat shown above, its own Open chat / Float are there
                    onOpenChat = if (noChat) ({ hopThenOpen(s, float = false) }) else null,
                    onFloat = if (noChat) ({ hopThenOpen(s, float = true) }) else null
                )
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ touch

    /**
     * The pet's touches by raw screen position (its window moves under the finger): press, tap, double-tap,
     * long-press, drag and fling, the same calls the in-app pet's gestures make.
     */
    @SuppressLint("ViewConstructor")
    private class PetTouchFrame(context: Context, private val ses: Session) : FrameLayout(context) {
        private val sim = ses.sim
        private val doubleTap = ses.settings.outsideDoubleTap
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private val doubleTapSlop = ViewConfiguration.get(context).scaledDoubleTapSlop
        private val doubleTapMs = ViewConfiguration.getDoubleTapTimeout().toLong()
        private var downX = 0f
        private var downY = 0f
        private var lastX = 0f
        private var lastY = 0f
        private var upX = 0f
        private var upY = 0f
        private var dragging = false
        private var longFired = false
        /** A tap waits [doubleTapMs] for a second one that makes it a double-tap. */
        private var tapPending = false
        private var secondTap = false
        private var tracker: VelocityTracker? = null
        private val longPress = Runnable {
            longFired = true
            secondTap = false
            sim.onLongPress(GLANCE_S)
        }
        private val singleTap = Runnable {
            tapPending = false
            sim.onTap()
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = true

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // a picture pet's window can be bigger than its body (a thought cloud): a touch there isn't the pet's
                    if (!ses.onBody(e.x, e.y)) return false
                    downX = e.rawX
                    downY = e.rawY
                    lastX = downX
                    lastY = downY
                    dragging = false
                    longFired = false
                    secondTap = tapPending && hypot(downX - upX, downY - upY) < doubleTapSlop
                    if (tapPending) {
                        removeCallbacks(singleTap)
                        tapPending = false
                        if (!secondTap) sim.onTap() // too far from the first one: that was a tap of its own
                    }
                    tracker?.recycle()
                    tracker = VelocityTracker.obtain()
                    track(e)
                    sim.onPress(ses.side(e.x))
                    postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> {
                    track(e)
                    if (!dragging && hypot(e.rawX - downX, e.rawY - downY) > slop) {
                        dragging = true
                        secondTap = false
                        removeCallbacks(longPress)
                        sim.onDragStart()
                    } else if (dragging) {
                        sim.onDrag(e.rawX - lastX, e.rawY - lastY)
                    }
                    if (dragging) {
                        lastX = e.rawX
                        lastY = e.rawY
                    }
                }
                MotionEvent.ACTION_UP -> {
                    removeCallbacks(longPress)
                    track(e)
                    when {
                        dragging -> {
                            val t = tracker
                            t?.computeCurrentVelocity(1000)
                            sim.onDragEnd(t?.xVelocity ?: 0f, t?.yVelocity ?: 0f)
                        }
                        longFired -> Unit
                        secondTap -> {
                            secondTap = false
                            if (doubleTap == PetSettings.TAP_NOTHING) {
                                sim.onDoubleTap() // its spin, as always
                            } else {
                                // one short pulse, unlike a tap's tick, the moment the double-tap is recognized
                                // (Android's touch feedback setting applies, and the pet's Haptics switch)
                                if (sim.tuning.haptics) {
                                    performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)
                                }
                                hopThenOpen(sim, float = doubleTap == PetSettings.TAP_FLOAT)
                            }
                        }
                        else -> {
                            tapPending = true
                            upX = e.rawX
                            upY = e.rawY
                            postDelayed(singleTap, doubleTapMs)
                        }
                    }
                    dragging = false
                    tracker?.recycle()
                    tracker = null
                }
                MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(longPress)
                    if (dragging) sim.onDragEnd(0f, 0f)
                    dragging = false
                    secondTap = false
                    tracker?.recycle()
                    tracker = null
                }
            }
            return true
        }

        /** By raw screen position: the window itself moves while the pet is dragged. */
        private fun track(e: MotionEvent) {
            val t = tracker ?: return
            val copy = MotionEvent.obtain(e)
            copy.setLocation(e.rawX, e.rawY)
            t.addMovement(copy)
            copy.recycle()
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(longPress)
            removeCallbacks(singleTap)
            tracker?.recycle()
            tracker = null
            super.onDetachedFromWindow()
        }
    }

    /** The menu's window: a touch anywhere else closes it. */
    @SuppressLint("ViewConstructor")
    private class OutsideFrame(context: Context, private val onOutside: () -> Unit) : FrameLayout(context) {
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                onOutside()
                return true
            }
            return super.dispatchTouchEvent(ev)
        }
    }
}

/**
 * Where the pet is, as a share of the usable screen, and whether it sleeps: the in-app pet and the one over other apps
 * (two simulations, never both on screen) take over from each other there.
 */
internal object PetHandover {
    private var fx = -1f
    private var fy = -1f
    private var asleep = false
    /** Last written outside the app: the in-app pet takes it over once, on its way back. */
    private var fromOutside = false

    fun save(s: PetSim, overlay: Boolean) {
        if (s.x < 0f || s.boundsW <= 0f || s.boundsH <= 0f) return
        fx = s.x / s.boundsW
        fy = s.y / s.boundsH
        asleep = s.sleeping
        fromOutside = overlay
    }

    /** The pet over other apps starts where the pet last was. */
    fun startOutside(s: PetSim) {
        place(s)
    }

    /** Back in the app: the in-app pet goes to where the one outside was. */
    fun backToApp(s: PetSim) {
        if (!fromOutside) return
        fromOutside = false
        place(s)
    }

    private fun place(s: PetSim) {
        if (fx < 0f || s.boundsW <= 0f || s.boundsH <= 0f) return
        s.x = fx * s.boundsW
        s.y = fy * s.boundsH
        s.vx = 0f
        s.vy = 0f
        s.sleeping = asleep
        s.poke()
    }
}
