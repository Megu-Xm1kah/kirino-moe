package ai.antigem.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import ai.antigem.theme.ThemePerformance
import ai.antigem.theme.rememberAmbientAnimationsPaused
import ai.antigem.theme.rememberMaterialBlurDisabled
import ai.antigem.ui.components.mergedIntoRow
import ai.antigem.ui.components.toggleRowSemantics
import ai.antigem.ui.settings.search.SearchableSetting

/**
 * User-local switches for expensive appearance effects. Off by default; changes apply
 * immediately and are stored separately from theme files.
 */
@Composable
internal fun ThemePerformanceSettings() {
    val context = LocalContext.current
    val windowColors = LocalWindowColors.current
    val ambientPaused = rememberAmbientAnimationsPaused()
    val materialBlurDisabled = rememberMaterialBlurDisabled()

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = windowColors.card,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column {
                Text(
                    L.settings.themeAppearance.performanceTitle,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    L.settings.themeAppearance.performanceHint,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                )
            }

            SearchableSetting(
                SettingsSection.THEMES,
                L.settings.themeAppearance.pauseAmbientAnimations,
                hint = L.settings.themeAppearance.pauseAmbientAnimationsHint,
                keywords = "performance pause ambient animations motion"
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleRowSemantics(
                            checked = ambientPaused,
                            onCheckedChange = {
                                ThemePerformance.setAmbientAnimationsPaused(context, it)
                            }
                        ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            L.settings.themeAppearance.pauseAmbientAnimations,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            L.settings.themeAppearance.pauseAmbientAnimationsHint,
                            fontSize = 11.5.sp,
                            lineHeight = 15.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                    }
                    Switch(
                        checked = ambientPaused,
                        onCheckedChange = {
                            ThemePerformance.setAmbientAnimationsPaused(context, it)
                        },
                        modifier = Modifier.mergedIntoRow(),
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = MaterialTheme.colorScheme.primary
                        )
                    )
                }
            }

            SearchableSetting(
                SettingsSection.THEMES,
                L.settings.themeAppearance.disableMaterialBlur,
                hint = L.settings.themeAppearance.disableMaterialBlurHint,
                keywords = "performance disable material blur backdrop glass"
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleRowSemantics(
                            checked = materialBlurDisabled,
                            onCheckedChange = {
                                ThemePerformance.setMaterialBlurDisabled(context, it)
                            }
                        ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            L.settings.themeAppearance.disableMaterialBlur,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            L.settings.themeAppearance.disableMaterialBlurHint,
                            fontSize = 11.5.sp,
                            lineHeight = 15.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                    }
                    Switch(
                        checked = materialBlurDisabled,
                        onCheckedChange = {
                            ThemePerformance.setMaterialBlurDisabled(context, it)
                        },
                        modifier = Modifier.mergedIntoRow(),
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = MaterialTheme.colorScheme.primary
                        )
                    )
                }
            }
        }
    }
}
