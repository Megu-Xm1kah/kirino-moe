package ai.antigem.data.preferences

import android.content.Context
import android.content.Intent

/**
 * Settings → Files in other apps → Attachment pickers: the app the chat's + menu opens for a photo or a file,
 * by package name. Blank: Android's own picker (the system document picker). The chat falls back to the system
 * picker when the saved package is gone or refuses the intent.
 */
object AttachmentPickerPrefs {
    private const val PREFS = "attachment_picker_prefs"
    private const val KEY_PHOTO = "photo_package"
    private const val KEY_FILE = "file_package"

    fun photoPackage(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PHOTO, "").orEmpty().trim()

    fun filePackage(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_FILE, "").orEmpty().trim()

    fun setPhotoPackage(context: Context, pkg: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_PHOTO, pkg.trim()).apply()
    }

    fun setFilePackage(context: Context, pkg: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_FILE, pkg.trim()).apply()
    }

    /** Whether [pkg] is installed and answers a picker intent for [mime]. */
    fun canPick(context: Context, pkg: String, mime: String): Boolean = intent(context, pkg, mime, false) != null

    /**
     * An explicit picker for [pkg], or null when it is blank, not installed or does not answer [mime]
     * (the chat then opens Android's own picker).
     */
    fun intent(context: Context, pkg: String, mime: String, multiple: Boolean): Intent? {
        if (pkg.isBlank()) return null
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = mime
            addCategory(Intent.CATEGORY_OPENABLE)
            if (multiple) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            setPackage(pkg)
        }
        val resolved = runCatching { context.packageManager.resolveActivity(intent, 0) }.getOrNull()
        return if (resolved == null) null else intent
    }

    /** The URIs an explicit picker answered with, for one pick or several. */
    fun urisFrom(data: Intent?): List<android.net.Uri> {
        if (data == null) return emptyList()
        val out = mutableListOf<android.net.Uri>()
        data.clipData?.let { clip -> for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let(out::add) }
        data.data?.let { if (it !in out) out.add(it) }
        return out
    }
}
