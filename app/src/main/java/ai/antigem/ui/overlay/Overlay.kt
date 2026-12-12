package ai.antigem.ui.overlay

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager

/**
 * The window boilerplate every overlay feature shares (pet, Jarvis, bubbles): over other apps, never taking the
 * keyboard, placed in screen coordinates. Each feature keeps its own views, gestures and state; only the
 * mechanics live here. Adopt it one feature at a time, with a build in between.
 */

/** The user let this app draw over other apps (Settings → Apps → Special access). */
fun Context.canOverlay(): Boolean = Settings.canDrawOverlays(this)

/** Opens this app's overlay permission page. */
fun Context.openOverlaySettings() {
    runCatching {
        startActivity(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

/**
 * One overlay window's params: the overlay type on new Androids (the old one before), translucent, top-left
 * gravity, and laid out by screen position over the bars and the cutout, like the pet.
 */
fun overlayParams(
    width: Int,
    height: Int,
    flags: Int = 0,
    title: String? = null
): WindowManager.LayoutParams = WindowManager.LayoutParams(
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
    this.title = title ?: "Kirino overlay"
}

/**
 * The part of the screen an overlay may use, in screen px: the status / navigation bars and cutouts left out,
 * also while an app hides them, so nothing jumps.
 */
fun Context.overlayArea(): Rect? {
    val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return null
    return runCatching {
        if (Build.VERSION.SDK_INT >= 30) {
            val m = wm.maximumWindowMetrics
            val b = m.bounds
            val ins = m.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            Rect(b.left + ins.left, b.top + ins.top, b.right - ins.right, b.bottom - ins.bottom)
        } else {
            @Suppress("DEPRECATION") val display = wm.defaultDisplay
            @Suppress("DEPRECATION") val usable = android.util.DisplayMetrics().also { display.getMetrics(it) }
            @Suppress("DiscouragedApi", "InternalInsetResource")
            val id = resources.getIdentifier("status_bar_height", "dimen", "android")
            val top = if (id > 0) resources.getDimensionPixelSize(id) else (24 * usable.density).toInt()
            Rect(0, top, usable.widthPixels, usable.heightPixels)
        }
    }.getOrNull()?.takeIf { it.width() > 0 && it.height() > 0 }
}

/** One added overlay view: [update] moves it, [remove] takes it down. */
class OverlayWindow private constructor(
    private val wm: WindowManager,
    val view: View,
    val params: WindowManager.LayoutParams
) {
    fun update(): Boolean = runCatching { wm.updateViewLayout(view, params) }.isSuccess

    fun remove() {
        runCatching { wm.removeView(view) }
    }

    companion object {
        /** Adds [view]; null when Android refuses (no permission, or it is already attached). */
        fun add(context: Context, view: View, params: WindowManager.LayoutParams): OverlayWindow? {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return null
            return if (runCatching { wm.addView(view, params) }.isSuccess) OverlayWindow(wm, view, params) else null
        }
    }
}
