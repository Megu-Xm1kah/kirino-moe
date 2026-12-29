package ai.antigem.ui.models

import ai.antigem.ui.drawer.FocusSheet as ModalBottomSheet
import ai.antigem.ui.teams.readableAccentOn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.theme.isAppInDarkTheme
import androidx.compose.ui.graphics.Color
import ai.antigem.domain.model.ThinkingLevel
import ai.antigem.domain.model.ThinkingPreference
import ai.antigem.ui.components.AgyAccent
import ai.antigem.i18n.L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThinkingSelectorBottomSheet(
    currentPreference: ThinkingPreference,
    onPreferenceSelected: (ThinkingPreference) -> Unit,
    onDismiss: () -> Unit
) {
    val violet = agyViolet()
    var selectedLevel by remember { mutableStateOf(currentPreference.level) }
    var customTokensText by remember { mutableStateOf(currentPreference.customTokens.toString()) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        // full height while TalkBack is on (half height as before otherwise)
        sheetState = ai.antigem.ui.components.rememberSheetStateFullUnderTalkBack(),
        containerColor = MaterialTheme.colorScheme.background,
        tonalElevation = 0.dp,
        dragHandle = { BottomSheetDefaults.DragHandle() },
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                // scrolls only when it doesn't fit (very large font sizes)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Outlined.Psychology,
                    contentDescription = null,
                    tint = violet,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text(
                        text = L.models.thinkingSelectorBottom.thinkingReasoningLevel,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { heading() }
                    )
                    Text(
                        text = L.models.thinkingSelectorBottom.configureReasoningDepthAndTokenBudget,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Level Options
            ThinkingLevel.values().forEach { level ->
                val isSelected = selectedLevel == level
                val bgColor = if (isSelected) violet.copy(alpha = 0.10f) else Color.Transparent
                HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f))
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        // TalkBack: "Selected" / "Not selected"
                        .semantics { selected = isSelected }
                        .clickable {
                            selectedLevel = level
                            if (level != ThinkingLevel.CUSTOM) {
                                onPreferenceSelected(ThinkingPreference(level = level))
                                onDismiss()
                            }
                        },
                    shape = RoundedCornerShape(10.dp),
                    colors = CardDefaults.cardColors(containerColor = bgColor)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = level.label,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (isSelected) violet else MaterialTheme.colorScheme.onSurface
                            )

                            if (level == ThinkingLevel.MEDIUM) {
                                Spacer(modifier = Modifier.width(8.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(violet.copy(alpha = 0.15f))
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = L.models.thinkingSelectorBottom.default,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = violet
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.weight(1f))

                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Outlined.Check,
                                    // the card already says "Selected"
                                    contentDescription = null,
                                    tint = violet,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(2.dp))

                        Text(
                            text = level.description,
                            fontSize = 12.sp, lineHeight = 16.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                        )

                        // Custom Token Input Field
                        if (level == ThinkingLevel.CUSTOM && isSelected) {
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedTextField(
                                value = customTokensText,
                                onValueChange = { customTokensText = it.filter { char -> char.isDigit() } },
                                label = { Text(L.models.thinkingSelectorBottom.tokenBudget132768) },
                                placeholder = { Text(L.models.thinkingSelectorBottom.eG2048) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                                supportingText = {
                                    val tokens = customTokensText.toIntOrNull() ?: 0
                                    val chars = tokens * 4
                                    Text(L.models.thinkingSelectorBottom.allocatesCharsCharactersOfReasoning(chars))
                                }
                            )

                            Spacer(modifier = Modifier.height(8.dp))

                            Button(
                                onClick = {
                                    val tokens = (customTokensText.toIntOrNull() ?: 2048).coerceIn(1, 32768)
                                    onPreferenceSelected(ThinkingPreference(level = ThinkingLevel.CUSTOM, customTokens = tokens))
                                    onDismiss()
                                },
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.buttonColors(containerColor = violet, contentColor = MaterialTheme.colorScheme.background),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text(L.models.thinkingSelectorBottom.applyCustomBudget, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun agyBlue(): Color = AgyAccent.readableAccentOn(MaterialTheme.colorScheme.background, 5.5f)

@Composable
internal fun agyViolet(): Color =
    (if (isAppInDarkTheme()) Color(0xFFC4ACFF) else Color(0xFF6941B8))
        .readableAccentOn(MaterialTheme.colorScheme.background, 5.5f)
