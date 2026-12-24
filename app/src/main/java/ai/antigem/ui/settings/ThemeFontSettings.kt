package ai.antigem.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import ai.antigem.theme.ThemeAppearance
import ai.antigem.ui.settings.search.SearchableSetting
import ai.antigem.ui.settings.search.searchableSetting

/**
 * Settings → Themes: a compact launcher for the full-screen font and typography editor. The editor edits a local
 * draft, so closing it leaves the shared appearance/font draft untouched; Save preserves every unrelated draft field.
 */
@Composable
fun ThemeFontSettings(
    cardBg: Color,
    appearance: ThemeAppearance,
    dirty: Boolean,
    onSave: (ThemeAppearance) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    SearchableSetting(
        SettingsSection.THEMES,
        L.settings.themeFonts.title,
        hint = L.settings.themeFonts.hint,
        keywords = "typography fonts ui chat code weight italic"
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = cardBg,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        L.settings.themeFonts.title,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        L.settings.themeFonts.hint,
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                    if (dirty) {
                        Text(
                            L.settings.themeFonts.unsavedChanges,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = LocalWindowColors.current.primary
                        )
                    }
                }
                Button(
                    onClick = { open = true },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.searchableSetting(
                        SettingsSection.THEMES,
                        L.settings.themeFonts.openEditor,
                        hint = L.settings.themeFonts.openEditorHint,
                        keywords = "customize fonts typography editor"
                    )
                ) {
                    Text(L.settings.themeFonts.openEditor, fontSize = 12.5.sp)
                }
            }
        }
    }
    if (open) {
        FontEditorDialog(
            initialAppearance = appearance,
            galleryDirty = dirty,
            onDismiss = { open = false },
            onSave = { updated ->
                open = false
                onSave(updated)
            }
        )
    }
}
