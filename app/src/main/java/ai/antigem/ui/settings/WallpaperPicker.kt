package ai.antigem.ui.settings

import ai.antigem.i18n.L
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext

/** The image MIME type used by the Files picker and the legacy gallery intent. */
internal const val WALLPAPER_IMAGE_MIME_TYPE = "image/*"

/** Which picker the Gallery source uses on this device. */
internal enum class WallpaperGalleryPicker {
    SYSTEM_PHOTO_PICKER,
    LEGACY_ACTION_PICK,
}

/**
 * Prefers Android's system photo picker when it is available. When the photo picker would fall back to SAF, use the
 * MediaStore gallery picker instead.
 */
internal fun wallpaperGalleryPickerFor(photoPickerAvailable: Boolean): WallpaperGalleryPicker =
    if (photoPickerAvailable) WallpaperGalleryPicker.SYSTEM_PHOTO_PICKER else WallpaperGalleryPicker.LEGACY_ACTION_PICK

/** The gallery intent for devices without the system photo picker: ACTION_PICK over MediaStore images. */
internal fun legacyGalleryIntent(): Intent =
    Intent(Intent.ACTION_PICK).setDataAndType(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, WALLPAPER_IMAGE_MIME_TYPE)

/**
 * Returns a callback that opens an explicit Gallery / Files source chooser, then launches the chosen picker.
 * Cancellation from either picker does nothing. When Gallery has no picker available, it falls back to Files.
 */
@Composable
internal fun rememberWallpaperPicker(onPicked: (Uri) -> Unit): () -> Unit {
    val context = LocalContext.current
    val currentOnPicked by rememberUpdatedState(onPicked)
    var choosingSource by remember { mutableStateOf(false) }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) currentOnPicked(uri)
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) currentOnPicked(uri)
    }
    val legacyGallery = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.data?.let { currentOnPicked(it) }
        }
    }

    fun launchFiles() {
        files.launch(arrayOf(WALLPAPER_IMAGE_MIME_TYPE))
    }

    fun launchLegacyGallery() {
        try {
            legacyGallery.launch(legacyGalleryIntent())
        } catch (_: ActivityNotFoundException) {
            launchFiles()
        }
    }

    fun launchGallery() {
        when (wallpaperGalleryPickerFor(ActivityResultContracts.PickVisualMedia.isPhotoPickerAvailable(context))) {
            WallpaperGalleryPicker.SYSTEM_PHOTO_PICKER -> try {
                photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            } catch (_: ActivityNotFoundException) {
                launchLegacyGallery()
            }
            WallpaperGalleryPicker.LEGACY_ACTION_PICK -> launchLegacyGallery()
        }
    }

    if (choosingSource) {
        AlertDialog(
            onDismissRequest = { choosingSource = false },
            title = { Text(L.settings.chatWallpaper.chooseSource) },
            text = {
                Column(Modifier.fillMaxWidth()) {
                    TextButton(
                        onClick = {
                            choosingSource = false
                            launchGallery()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(L.settings.chatWallpaper.gallery)
                    }
                    TextButton(
                        onClick = {
                            choosingSource = false
                            launchFiles()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(L.settings.chatWallpaper.files)
                    }
                }
            },
            confirmButton = {},
            dismissButton = {},
        )
    }

    return { choosingSource = true }
}
