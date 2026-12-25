package ai.antigem.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import ai.antigem.companion.mascot.parseCompanionTintColor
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import ai.antigem.companion.chat.LocalOpenCompanion
import ai.antigem.companion.mascot.CompanionAwarenessLevel
import ai.antigem.companion.mascot.CompanionCardStyle
import ai.antigem.companion.mascot.MascotPreferences
import ai.antigem.companion.mascot.MascotSettings
import ai.antigem.companion.overlay.CompanionSystemOverlay
import ai.antigem.i18n.L
import ai.antigem.ui.overlay.canOverlay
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
    val lifecycleOwner = LocalLifecycleOwner.current
    val settings = MascotPreferences.current()
    val update: (MascotSettings) -> Unit = { MascotPreferences.update(context, it) }
    val openCompanion = LocalOpenCompanion.current
    var hasOverlayPermission by remember { mutableStateOf(context.canOverlay()) }
    var showOverlayPermissionHint by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val granted = context.canOverlay()
                hasOverlayPermission = granted
                if (granted) showOverlayPermissionHint = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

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
                L.settings.mascot.systemOverlayLabel,
                hint = L.settings.mascot.systemOverlaySubtitle,
                keywords = "float overlay other apps system window permission"
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                L.settings.mascot.systemOverlayLabel,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                L.settings.mascot.systemOverlaySubtitle,
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                            )
                        }
                        Switch(
                            checked = settings.systemOverlayEnabled && hasOverlayPermission,
                            onCheckedChange = { enabled ->
                                if (enabled) {
                                    if (context.canOverlay()) {
                                        hasOverlayPermission = true
                                        showOverlayPermissionHint = false
                                        update(settings.copy(systemOverlayEnabled = true))
                                    } else {
                                        hasOverlayPermission = false
                                        showOverlayPermissionHint = true
                                        CompanionSystemOverlay.openOverlayPermissionSettings(context)
                                    }
                                } else {
                                    showOverlayPermissionHint = false
                                    update(settings.copy(systemOverlayEnabled = false))
                                    CompanionSystemOverlay.hide(savePlace = true)
                                }
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = MaterialTheme.colorScheme.primary
                            )
                        )
                    }
                    if (showOverlayPermissionHint && !hasOverlayPermission) {
                        Text(
                            L.settings.mascot.systemOverlayPermissionNeeded,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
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

            Text(
                L.settings.mascot.appearanceTitle,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 6.dp)
            )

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
                L.settings.mascot.cardOpacity,
                hint = L.settings.mascot.cardOpacityHint,
                keywords = "companion card opacity transparency glass readability"
            ) {
                Column {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            L.settings.mascot.cardOpacity,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            L.settings.mascot.opacityValue((settings.cardOpacity * 100).roundToInt()),
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                    }
                    Slider(
                        value = settings.cardOpacity.coerceIn(0.45f, 1f),
                        onValueChange = { raw ->
                            val bounded = ((raw * 100).roundToInt() / 100f).coerceIn(0.45f, 1f)
                            if (bounded != settings.cardOpacity) update(settings.copy(cardOpacity = bounded))
                        },
                        valueRange = 0.45f..1f,
                        steps = 10,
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
                L.settings.mascot.cardBlur,
                hint = L.settings.mascot.cardBlurHint,
                keywords = "companion card backdrop blur frosted scrim"
            ) {
                Column {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            L.settings.mascot.cardBlur,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            L.settings.mascot.sizeValue(settings.cardBlurDp.roundToInt()),
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                    }
                    Slider(
                        value = settings.cardBlurDp.coerceIn(0f, 28f),
                        onValueChange = { raw ->
                            val bounded = raw.roundToInt().toFloat().coerceIn(0f, 28f)
                            if (bounded != settings.cardBlurDp) update(settings.copy(cardBlurDp = bounded))
                        },
                        valueRange = 0f..28f,
                        steps = 27,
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
                L.settings.mascot.cardTint,
                hint = L.settings.mascot.cardTintHint,
                keywords = "companion card accent tint color swatch theme"
            ) {
                Column {
                    Text(
                        L.settings.mascot.cardTint,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val presets = listOf(
                            "" to L.settings.mascot.cardTintTheme,
                            "#7C5CFF" to L.settings.mascot.cardTintAmethyst,
                            "#E06C9F" to L.settings.mascot.cardTintSakura,
                            "#5B8DEF" to L.settings.mascot.cardTintStarlight,
                            "#181626" to L.settings.mascot.cardTintMidnight,
                            "#34B37E" to L.settings.mascot.cardTintEmerald
                        )
                        presets.forEach { (hex, label) ->
                            val selected = settings.cardTintHex.equals(hex, ignoreCase = true)
                            val swatch = parseCompanionTintColor(hex)
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(swatch ?: MaterialTheme.colorScheme.surfaceVariant)
                                    .border(
                                        width = if (selected) 2.dp else 1.dp,
                                        color = if (selected) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f),
                                        shape = CircleShape
                                    )
                                    .semantics {
                                        contentDescription = label
                                        this.selected = selected
                                        role = Role.RadioButton
                                    }
                                    .clickable { if (!selected) update(settings.copy(cardTintHex = hex)) },
                                contentAlignment = Alignment.Center
                            ) {
                                if (swatch == null) {
                                    Text("A", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface)
                                }
                            }
                        }
                    }
                }
            }

            SearchableSetting(
                SettingsSection.THEMES,
                L.settings.mascot.bubbleOpacity,
                hint = L.settings.mascot.bubbleOpacityHint,
                keywords = "speech cloud bubble opacity transparency"
            ) {
                Column {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            L.settings.mascot.bubbleOpacity,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            L.settings.mascot.opacityValue((settings.bubbleOpacity * 100).roundToInt()),
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                    }
                    Slider(
                        value = settings.bubbleOpacity.coerceIn(0.5f, 1f),
                        onValueChange = { raw ->
                            val bounded = ((raw * 100).roundToInt() / 100f).coerceIn(0.5f, 1f)
                            if (bounded != settings.bubbleOpacity) update(settings.copy(bubbleOpacity = bounded))
                        },
                        valueRange = 0.5f..1f,
                        steps = 9,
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
                L.settings.mascot.awarenessLevel,
                hint = L.settings.mascot.awarenessLevelHint,
                keywords = "companion awareness silent aware expressive quips speech"
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        L.settings.mascot.awarenessLevel,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        L.settings.mascot.awarenessLevelHint,
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CompanionAwarenessLevel.entries.forEach { level ->
                            val selected = settings.awarenessLevel == level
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
                                    .clickable { if (!selected) update(settings.copy(awarenessLevel = level)) }
                            ) {
                                Text(
                                    when (level) {
                                        CompanionAwarenessLevel.SILENT -> L.settings.mascot.awarenessSilent
                                        CompanionAwarenessLevel.AWARE -> L.settings.mascot.awarenessAware
                                        CompanionAwarenessLevel.EXPRESSIVE -> L.settings.mascot.awarenessExpressive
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
                L.settings.mascot.quietHours,
                hint = L.settings.mascot.quietHoursHint,
                keywords = "companion quiet hours schedule sleep mute night"
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                L.settings.mascot.quietHours,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                L.settings.mascot.quietHoursHint,
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                            )
                        }
                        Switch(
                            checked = settings.quietHoursEnabled,
                            onCheckedChange = { update(settings.copy(quietHoursEnabled = it)) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = MaterialTheme.colorScheme.primary
                            )
                        )
                    }
                    if (settings.quietHoursEnabled) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            HourStepper(
                                label = L.settings.mascot.quietStartHour,
                                hour = settings.quietStartHour,
                                onHourChange = { update(settings.copy(quietStartHour = it)) },
                                modifier = Modifier.weight(1f)
                            )
                            HourStepper(
                                label = L.settings.mascot.quietEndHour,
                                hour = settings.quietEndHour,
                                onHourChange = { update(settings.copy(quietEndHour = it)) },
                                modifier = Modifier.weight(1f)
                            )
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

@Composable
private fun HourStepper(
    label: String,
    hour: Int,
    onHourChange: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val cleanHour = hour.coerceIn(0, 23)
    val formatted = "${cleanHour.toString().padStart(2, '0')}:00"
    val borderColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color.Transparent,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                label,
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    "-",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onHourChange((cleanHour + 23) % 24) }
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                )
                Text(
                    formatted,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    "+",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onHourChange((cleanHour + 1) % 24) }
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
        }
    }
}

private const val SIZE_MIN = 56
private const val SIZE_MAX = 128
private const val OPACITY_MIN = 0.3f
private const val OPACITY_MAX = 1f
