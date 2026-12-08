package ai.antigem.data.vscreen

import android.content.Context
import android.content.Intent
import android.hardware.display.VirtualDisplay
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.Surface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * The virtual screen helper: runs as the shell user or root, in a process of its own, started by Shizuku (a user
 * service, like [ai.antigem.data.adb.DeviceShellService]) or by `app_process` through ADB / su ([VScreenMain]).
 * It owns the virtual display and does what only shell or root may: launch apps on it, inject touches and keys there,
 * move tasks between screens. Frames go straight to the app's ImageReader surface; they never pass through here.
 *
 * Nothing of the app exists in this process (no Application, no app singletons), so this stays self-contained. A plain
 * Binder with fixed transactions, no shell commands from the app: only the AntiGem uid that called [TRANSACTION_INIT]
 * first may use it. When AntiGem's process dies, the display is released and this process exits.
 */
class VScreenService() : Binder() {

    /** Shizuku (API 13+) may construct user services with the app's context. */
    @Suppress("UNUSED_PARAMETER")
    constructor(context: Context) : this()

    @Volatile private var ownerUid = -1
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var display: VirtualDisplay? = null
    private var surface: Surface? = null
    private var displayId = -1
    private var wakeLock: android.os.PowerManager.WakeLock? = null
    /** Set once AntiGem called [TRANSACTION_INIT]. */
    @Volatile internal var initialized = false
        private set

    /** ADB / root mode ([VScreenMain]): only this uid (AntiGem's, given on the command line) may call. */
    internal fun expectOwner(uid: Int) {
        ownerUid = uid
    }

    init {
        attachInterface(null, DESCRIPTOR)
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == TRANSACTION_DESTROY_SHIZUKU) {
            runCatching { onMain { release() } }
            exitProcess(0)
        }
        if (code < FIRST_CALL_TRANSACTION || code > TRANSACTION_EXIT) return super.onTransact(code, data, reply, flags)
        data.enforceInterface(DESCRIPTOR)
        val caller = getCallingUid()
        if (code == TRANSACTION_INIT) {
            synchronized(lock) { if (ownerUid == -1) ownerUid = caller }
        }
        if (caller != ownerUid) {
            reply?.writeException(SecurityException("not Kirino's caller"))
            return true
        }
        try {
            when (code) {
                TRANSACTION_INIT -> {
                    val token = data.readStrongBinder()
                    // AntiGem gone: no orphan screen keeps apps running
                    runCatching { token?.linkToDeath({ Log.i(TAG, "Kirino died: closing"); runCatching { onMain { release() } }; exitProcess(0) }, 0) }
                    initialized = true
                    reply?.writeNoException()
                    reply?.writeInt(android.os.Process.myUid())
                    reply?.writeInt(Build.VERSION.SDK_INT)
                }
                TRANSACTION_CREATE -> {
                    val w = data.readInt(); val h = data.readInt(); val dpi = data.readInt()
                    val s = Surface.CREATOR.createFromParcel(data)
                    val created = onMain { create(w, h, dpi, s) }
                    reply?.writeNoException()
                    reply?.writeInt(created.first)
                    reply?.writeInt(created.second)
                    reply?.writeInt(if (created.second and VScreenHidden.FLAG_TRUSTED != 0) 1 else 0)
                    reply?.writeInt(if (created.third) 1 else 0)
                }
                TRANSACTION_SET_SURFACE -> {
                    val w = data.readInt(); val h = data.readInt(); val dpi = data.readInt()
                    val s = Surface.CREATOR.createFromParcel(data)
                    onMain {
                        synchronized(lock) {
                            val d = display ?: throw IllegalStateException("no virtual screen")
                            d.surface = s
                            d.resize(w, h, dpi)
                            surface?.release()
                            surface = s
                        }
                    }
                    reply?.writeNoException()
                }
                TRANSACTION_RELEASE -> {
                    onMain { release() }
                    reply?.writeNoException()
                }
                TRANSACTION_LAUNCH -> {
                    val intent = if (data.readInt() != 0) Intent.CREATOR.createFromParcel(data) else throw IllegalArgumentException("no intent")
                    val result = VScreenHidden.startActivity(intent, currentDisplay())
                    reply?.writeNoException()
                    reply?.writeInt(result)
                }
                TRANSACTION_MOTION -> {
                    val action = data.readInt(); val x = data.readFloat(); val y = data.readFloat(); val downTime = data.readLong()
                    val ok = VScreenHidden.motion(currentDisplay(), action, x, y, downTime)
                    reply?.writeNoException()
                    reply?.writeInt(if (ok) 1 else 0)
                }
                TRANSACTION_SWIPE -> {
                    val x1 = data.readFloat(); val y1 = data.readFloat(); val x2 = data.readFloat(); val y2 = data.readFloat()
                    val ms = data.readLong()
                    val ok = swipe(currentDisplay(), x1, y1, x2, y2, ms)
                    reply?.writeNoException()
                    reply?.writeInt(if (ok) 1 else 0)
                }
                TRANSACTION_KEY -> {
                    val keyCode = data.readInt(); val long = data.readInt() != 0
                    val ok = VScreenHidden.key(currentDisplay(), keyCode, long)
                    reply?.writeNoException()
                    reply?.writeInt(if (ok) 1 else 0)
                }
                TRANSACTION_TASKS -> {
                    val tasks = VScreenHidden.tasks()
                    reply?.writeNoException()
                    reply?.writeInt(tasks.size)
                    tasks.forEach {
                        reply?.writeInt(it.taskId); reply?.writeInt(it.displayId)
                        reply?.writeString(it.pkg); reply?.writeString(it.activity); reply?.writeInt(if (it.visible) 1 else 0)
                    }
                }
                TRANSACTION_MOVE -> {
                    val taskId = data.readInt(); val target = data.readInt()
                    val ok = VScreenHidden.moveTask(taskId, target)
                    reply?.writeNoException()
                    reply?.writeInt(if (ok) 1 else 0)
                }
                TRANSACTION_EXIT -> {
                    runCatching { onMain { release() } }
                    reply?.writeNoException()
                    // after the reply is sent
                    Thread { Thread.sleep(200); exitProcess(0) }.start()
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "transaction $code failed", e)
            // only a few exception types cross binder: report it as an IllegalStateException
            reply?.writeException(IllegalStateException(e.message ?: e.javaClass.simpleName))
        }
        return true
    }

    /**
     * Runs [block] on the process's main thread: Android's display and context objects need a Looper thread
     * (Shizuku's starter and [VScreenMain] both loop the main one).
     */
    private fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val latch = CountDownLatch(1)
        var result: Result<T>? = null
        main.post { result = runCatching(block); latch.countDown() }
        if (!latch.await(15, TimeUnit.SECONDS)) throw IllegalStateException("the helper's main thread didn't answer")
        return result!!.getOrThrow()
    }

    private fun currentDisplay(): Int = synchronized(lock) { displayId.takeIf { display != null } } ?: throw IllegalStateException("no virtual screen")

    /** Creates the display (once; a second call returns the running one): id, flags, keyboard hidden. */
    private fun create(w: Int, h: Int, dpi: Int, s: Surface): Triple<Int, Int, Boolean> = synchronized(lock) {
        display?.let { s.release(); return Triple(displayId, -1, false) }
        VScreenHidden.warmUp()
        // Android 11–12 may not let the shell add a trusted display: then without (apps still open there, but
        // some input / focus features are limited)
        val d = try {
            VScreenHidden.createDisplay(NAME, w, h, dpi, s, VScreenHidden.displayFlags(trusted = true))
        } catch (e: SecurityException) {
            if (Build.VERSION.SDK_INT >= 33) throw e
            Log.w(TAG, "trusted display refused, trying without: ${e.message}")
            VScreenHidden.createDisplay(NAME, w, h, dpi, s, VScreenHidden.displayFlags(trusted = false))
        }
        display = d
        surface = s
        displayId = d.display.displayId
        val trusted = runCatching { d.display.javaClass.getMethod("isTrusted").invoke(d.display) as Boolean }
            .getOrElse { d.display.flags and FLAG_DISPLAY_TRUSTED != 0 }
        val imeHidden = VScreenHidden.hideIme(displayId)
        wakeLock = VScreenHidden.displayWakeLock(displayId)
        Log.i(TAG, "display $displayId ${w}x$h/$dpi trusted=$trusted ime_hidden=$imeHidden awake=${wakeLock != null}")
        Triple(displayId, if (trusted) VScreenHidden.FLAG_TRUSTED else 0, imeHidden)
    }

    private fun release() = synchronized(lock) {
        runCatching { wakeLock?.release() }
        wakeLock = null
        runCatching { display?.release() }
        runCatching { surface?.release() }
        display = null
        surface = null
        displayId = -1
    }

    private fun swipe(displayId: Int, x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
        val down = SystemClock.uptimeMillis()
        var ok = VScreenHidden.motion(displayId, MotionEvent.ACTION_DOWN, x1, y1, down, down)
        val duration = durationMs.coerceIn(1, 60_000)
        if (x1 == x2 && y1 == y2) {
            // a tap or a long press
            Thread.sleep(duration)
        } else {
            val steps = (duration / 10).coerceIn(2, 600)
            for (i in 1..steps) {
                Thread.sleep(duration / steps)
                val f = i.toFloat() / steps
                ok = VScreenHidden.motion(displayId, MotionEvent.ACTION_MOVE, x1 + (x2 - x1) * f, y1 + (y2 - y1) * f, down) && ok
            }
        }
        return VScreenHidden.motion(displayId, MotionEvent.ACTION_UP, x2, y2, down) && ok
    }

    companion object {
        private const val TAG = "VScreenHelper"
        const val NAME = "Kirino virtual screen"
        const val DESCRIPTOR = "ai.antigem.data.vscreen.VScreenService"
        /** Display.FLAG_TRUSTED (hidden), as the display reports it. */
        private const val FLAG_DISPLAY_TRUSTED = 1 shl 7
        /** Shizuku's own code for a user service's destroy() (FIRST_CALL_TRANSACTION + 16777114). */
        const val TRANSACTION_DESTROY_SHIZUKU = 16777115
        const val TRANSACTION_INIT = FIRST_CALL_TRANSACTION
        const val TRANSACTION_CREATE = FIRST_CALL_TRANSACTION + 1
        const val TRANSACTION_SET_SURFACE = FIRST_CALL_TRANSACTION + 2
        const val TRANSACTION_RELEASE = FIRST_CALL_TRANSACTION + 3
        const val TRANSACTION_LAUNCH = FIRST_CALL_TRANSACTION + 4
        const val TRANSACTION_MOTION = FIRST_CALL_TRANSACTION + 5
        const val TRANSACTION_SWIPE = FIRST_CALL_TRANSACTION + 6
        const val TRANSACTION_KEY = FIRST_CALL_TRANSACTION + 7
        const val TRANSACTION_TASKS = FIRST_CALL_TRANSACTION + 8
        const val TRANSACTION_MOVE = FIRST_CALL_TRANSACTION + 9
        const val TRANSACTION_EXIT = FIRST_CALL_TRANSACTION + 10
    }
}
