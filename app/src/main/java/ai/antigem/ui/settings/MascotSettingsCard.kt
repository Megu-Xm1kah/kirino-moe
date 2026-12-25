package ai.antigem.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.companion.chat.LocalOpenCompanion
import ai.antigem.companion.mascot.CompanionCardStyle
import ai.antigem.companion.mascot.MascotPreferences
import ai.antigem.companion.mascot.MascotSettings
import ai.antigem.i18n.L
import ai.antigem.ui.settings.search.SearchableSetting
import kotlin.math.roundToInt

/**
 * Settings → Themes: Gemini Chan mascot preferences (enable, size 56..128 dp, opacity 0.3..1, quiet).
 *
 * Uses W3's shared [MascotPreferences] API only; changes are saved immediately and independently of theme saves.
 */
@Composable
fun MascotSettingsCard(cardBg: Color) {
    val context = LocalContext.current
    val settings = MascotPreferences.current()
    val update: (MascotSettings) -> Unit = { MascotPreferences.update(context, it) }
    val openCompanion = LocalOpenCompanion.current

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = cardBg,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column {
                Text(
                    L.settings.mascot.title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    L.settings.mascot.hint,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                )
            }

            if (openCompanion != null) {
                SearchableSetting(
                    SettingsSection.THEMES,
                    L.settings.mascot.openCompanion,
                    keywords = "open gemini chan companion chat"
                ) {
                    OutlinedButton(
                        onClick = { openCompanion() },
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(L.settings.mascot.openCompanion, fontSize = 12.5.sp)
                    }
                }
            }

            SearchableSetting(
                SettingsSection.THEMES,
                L.settings.mascot.enable,
                hint = L.settings.mascot.enableHint,
                keywords = "mascot gemini chan show enable"
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        L.settings.mascot.enable,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = settings.enabled,
                        onCheckedChange = { update(settings.copy(enabled = it)) },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = MaterialTheme.colorScheme.primary
                        )
                    )
                }
            }

            SearchableSetting(
                SettingsSection.THEMES,
                L.settings.mascot.size,
                hint = L.settings.mascot.sizeHint,
                keywords = "mascot size dp dimensions"
            ) {
                Column {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            L.settings.mascot.size,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            L.settings.mascot.sizeValue(settings.sizeDp),
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                    }
                    Slider(
                        value = settings.sizeDp.coerceIn(SIZE_MIN, SIZE_MAX).toFloat(),
                        onValueChange = { raw ->
                            val value = raw.roundToInt().coerceIn(SIZE_MIN, SIZE_MAX)
                            if (value != settings.sizeDp) update(settings.copy(sizeDp = value))
                        },
                        valueRange = SIZE_MIN.toFloat()..SIZE_MAX.toFloat(),
                        steps = SIZE_MAX - SIZE_MIN - 1,
                        colors = SliderDefaults.colors(
                            thumbColor = MaterialTheme.colorScheme.primary,
                            activeTrackColor = MaterialTheme.colorScheme.primary
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            SearchableSetting(
                SettingsSection.THEMES,
                L.settings.mascot.opacity,
                hint = L.settings.mascot.opacityHint,
                keywords = "mascot opacity transparency"
            ) {
                Column {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            L.settings.mascot.opacity,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            L.settings.mascot.opacityValue((settings.opacity.coerceIn(OPACITY_MIN, OPACITY_MAX) * 100).roundToInt()),
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                    }
                    Slider(
                        value = settings.opacity.coerceIn(OPACITY_MIN, OPACITY_MAX),
                        onValueChange = { raw ->
                            val value = (raw * 100).roundToInt() / 100f
                            val bounded = value.coerceIn(OPACITY_MIN, OPACITY_MAX)
                            if (bounded != settings.opacity) update(settings.copy(opacity = bounded))
                        },
                        valueRange = OPACITY_MIN..OPACITY_MAX,
                        steps = 6,
                        colors = SliderDefaults.colors(
                            thumbColor = MaterialTheme.colorScheme.primary,
                            activeTrackColor = MaterialTheme.colorScheme.primary
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            SearchableSetting(
                SettingsSection.THEMES,
                L.settings.mascot.cardStyle,
                hint = L.settings.mascot.cardStyleHint,
                keywords = "companion gemini chan card style glass solid minimal"
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        L.settings.mascot.cardStyle,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CompanionCardStyle.entries.forEach { style ->
                            val selected = settings.cardStyle == style
                            val primary = MaterialTheme.colorScheme.primary
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) primary.copy(alpha = 0.16f) else Color.Transparent,
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) primary.copy(alpha = 0.7f)
                                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { if (!selected) update(settings.copy(cardStyle = style)) }
                            ) {
                                Text(
                                    when (style) {
                                        CompanionCardStyle.GLASS -> L.settings.mascot.cardStyleGlass
                                        CompanionCardStyle.SOLID -> L.settings.mascot.cardStyleSolid
                                        CompanionCardStyle.MINIMAL -> L.settings.mascot.cardStyleMinimal
                                    },
                                    fontSize = 12.5.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) primary else MaterialTheme.colorScheme.onSurface,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 9.dp)
                                )
                            }
                        }
                    }
                }
            }

            SearchableSetting(
                SettingsSection.THEMES,
                L.settings.mascot.quiet,
                hint = L.settings.mascot.quietHint,
                keywords = "mascot quiet calm animations motion"
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            L.settings.mascot.quiet,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            L.settings.mascot.quietHint,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                    }
                    Switch(
                        checked = settings.quiet,
                        onCheckedChange = { update(settings.copy(quiet = it)) },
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

private const val SIZE_MIN = 56
private const val SIZE_MAX = 128
private const val OPACITY_MIN = 0.3f
private const val OPACITY_MAX = 1f
