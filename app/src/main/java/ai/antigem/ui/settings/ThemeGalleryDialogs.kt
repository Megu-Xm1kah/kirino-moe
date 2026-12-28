package ai.antigem.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.i18n.L
import ai.antigem.theme.AppTheme

/** Renames a custom theme in place (same id); blank names are rejected with inline feedback. */
@Composable
internal fun ThemeRenameDialog(
    theme: AppTheme,
    onDismiss: () -> Unit,
    onRename: (String) -> Unit
) {
    var name by remember(theme.id) { mutableStateOf(theme.name) }
    var showError by remember(theme.id) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(L.settings.themeGallery.renameTitle, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it.take(60)
                        if (it.isNotBlank()) showError = false
                    },
                    label = { Text(L.settings.themeGallery.renameLabel) },
                    singleLine = true,
                    isError = showError,
                    modifier = Modifier.fillMaxWidth()
                )
                if (showError) {
                    Text(
                        L.settings.themeGallery.themeNameRequired,
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val trimmed = name.trim()
                if (trimmed.isBlank()) showError = true else {
                    onRename(trimmed)
                    onDismiss()
                }
            }) { Text(L.common.rename) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(L.common.cancel) }
        }
    )
}
