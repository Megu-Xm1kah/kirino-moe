package ai.antigem.data.teams.store

import ai.antigem.data.teams.TeamCore
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import java.io.FileOutputStream

/**
 * A member's face picture: one small square PNG in the member's folder next to its Markdown
 * (docs/teams/10-storage-and-tools.md § Files). The picker offers the chat's photo app.
 */
object MemberPhotos {
    const val FILE = "photo.png"
    private const val SIZE = 256

    /** Copies the picked picture into [memberId]'s folder, cropped square and scaled for a face; the stored file name. */
    fun save(context: Context, memberId: String, uri: Uri): String? = runCatching {
        val bitmap = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } ?: return null
        val side = minOf(bitmap.width, bitmap.height)
        val square = Bitmap.createBitmap(bitmap, (bitmap.width - side) / 2, (bitmap.height - side) / 2, side, side)
        val face = Bitmap.createScaledBitmap(square, SIZE, SIZE, true)
        val dir = TeamCore.files.memberDir(memberId).also { it.mkdirs() }
        FileOutputStream(File(dir, FILE)).use { face.compress(Bitmap.CompressFormat.PNG, 100, it) }
        FILE
    }.getOrNull()
}
