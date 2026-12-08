package ai.antigem.data.vscreen

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlin.system.exitProcess

/**
 * Entry point of the virtual screen helper in ADB and root mode, started by the app through `adb shell` or `su` as
 * `CLASSPATH=<this APK> app_process /system/bin ai.antigem.data.vscreen.VScreenMain <authority> <token> <userId> <appUid>`.
 * It creates a [VScreenService] and hands its binder to the app's [VScreenBinderProvider] (the way Shizuku hands its
 * binder to apps), then serves it until AntiGem dies or stops it.
 */
object VScreenMain {
    private const val TAG = "VScreenHelper"

    @JvmStatic
    fun main(args: Array<String>) {
        if (args.size < 4) {
            System.err.println("usage: VScreenMain <authority> <token> <userId> <appUid>")
            exitProcess(2)
        }
        val (authority, token) = args[0] to args[1]
        val userId = args[2].toIntOrNull() ?: 0
        val appUid = args[3].toIntOrNull() ?: -1
        @Suppress("DEPRECATION")
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper()
        // Android's context objects are made on this (Looper) thread, before any binder call comes in
        runCatching { VScreenHidden.warmUp() }.onFailure { Log.w(TAG, "warm-up failed", it) }
        val service = VScreenService().apply { if (appUid > 0) expectOwner(appUid) }
        try {
            val reply = VScreenHidden.callProvider(authority, userId, VScreenBinderProvider.METHOD_BINDER, token,
                Bundle().apply { putBinder(VScreenBinderProvider.EXTRA_BINDER, service) })
            if (reply?.getBoolean(VScreenBinderProvider.EXTRA_OK) != true) {
                Log.e(TAG, "Kirino didn't accept the helper (stale token?)")
                exitProcess(1)
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Can't reach Kirino's provider $authority", e)
            exitProcess(1)
        }
        // AntiGem never called in: don't linger
        Handler(Looper.getMainLooper()).postDelayed({ if (!service.initialized) exitProcess(0) }, 30_000)
        Looper.loop()
    }
}
