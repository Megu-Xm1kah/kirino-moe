package ai.antigem.ui.settings

import ai.antigem.ui.components.bouncyVerticalScroll
import ai.antigem.ui.components.mergedIntoRow
import ai.antigem.ui.components.toggleRowSemantics
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.theme.*
import kotlinx.coroutines.launch
import ai.antigem.i18n.L
import ai.antigem.ui.settings.search.searchableSetting

// ==========================================
// SUB-SCREEN 4: TERMINAL & SHELL SETTINGS
// ==========================================
@Composable
internal fun TerminalSubScreen(
    useSshTerminal: Boolean,
    sshHost: String,
    sshPort: Int,
    sshUser: String,
    sshPass: String,
    isLocalToolsEnabled: Boolean,
    isLocalToolsInstalled: Boolean,
    terminalFontSize: Int,
    terminalCursorStyle: String,
    terminalBufferSize: Int,
    terminalTheme: String,
    cardBg: Color,
    cardBorder: BorderStroke,
    onToggleUseSshTerminal: (Boolean) -> Unit,
    onSaveSshSettings: (String, Int, String, String) -> Unit,
    onToggleLocalTools: (Boolean) -> Unit,
    onInstallLocalTools: () -> Unit,
    onResetLocalTools: () -> Unit,
    onSaveTerminalPreferences: (Int, String, Int, String) -> Unit,
    onOpenLocalTerminal: () -> Unit,
    /** Where agents run (the phone's runtime: install, switch, delete). */
    onOpenRuntime: () -> Unit = {}
) {
    val windowColors = ai.antigem.theme.LocalWindowColors.current
    val context = LocalContext.current
    val remoteMode = ai.antigem.data.preferences.AuthPreferences.currentRemoteMode
    val coroutineScope = rememberCoroutineScope()
    var hostState by remember { mutableStateOf(sshHost) }
    var portState by remember { mutableStateOf(sshPort.toString()) }
    var userState by remember { mutableStateOf(sshUser) }
    var passState by remember { mutableStateOf(sshPass) }
    var isTestingSsh by remember { mutableStateOf(false) }
    var sshTestStatus by remember { mutableStateOf<String?>(null) }
    var sshSaveFeedback by remember { mutableStateOf<String?>(null) }

    var fontSizeState by remember { mutableIntStateOf(terminalFontSize) }
    var cursorStyleState by remember { mutableStateOf(terminalCursorStyle) }
    var bufferSizeState by remember { mutableIntStateOf(terminalBufferSize) }
    var themeState by remember { mutableStateOf(terminalTheme) }
    val terminalPrefs = remember(context) { ai.antigem.data.preferences.AuthPreferences(context) }
    val sessionPillEnabled by terminalPrefs.terminalSessionPillEnabled
        .collectAsState(initial = terminalPrefs.getTerminalSessionPillEnabledSync())
    val drawerSwipeArea by terminalPrefs.terminalDrawerSwipeArea
        .collectAsState(initial = terminalPrefs.getTerminalDrawerSwipeAreaSync())
    val charBasedInput by terminalPrefs.terminalCharBasedInput
        .collectAsState(initial = terminalPrefs.getTerminalCharBasedInputSync())


    Column(
        modifier = Modifier
            .fillMaxSize()
            .bouncyVerticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Mode Selector Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = cardBg),
            border = cardBorder
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.searchableSetting(SettingsSection.TERMINAL, L.settings.dialog.useTerminalViaSsh, keywords = "remote shell termux sshd")
                        .fillMaxWidth().then(if (!remoteMode) Modifier.toggleRowSemantics(useSshTerminal, { onToggleUseSshTerminal(it) }) else Modifier),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Terminal,
                        contentDescription = null,
                        tint = if (useSshTerminal) windowColors.success else windowColors.primary,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = if (remoteMode) L.settings.dialog.terminalOnTheRemoteServer else L.settings.dialog.useTerminalViaSsh, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
                        Text(
                            text = if (remoteMode) L.settings.dialog.runsOnYourRemoteServerOver else if (useSshTerminal) L.settings.dialog.directSshToTermuxSshdWithout else L.settings.dialog.builtInChrootRootfsEnvironment,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                    }
                    if (!remoteMode) Switch(
                        checked = useSshTerminal,
                        modifier = Modifier.mergedIntoRow(),
                        onCheckedChange = { onToggleUseSshTerminal(it) },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = windowColors.success
                        )
                    )
                }

                if (remoteMode) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = L.settings.dialog.remoteServerModeIsOnThe((if (sshHost.isNotBlank()) " ($sshUser@$sshHost:$sshPort)" else "")),
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                    )
                }

                if (useSshTerminal && !remoteMode) {
                    Spacer(modifier = Modifier.height(14.dp))
                    HorizontalDivider(thickness = 0.6.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f))
                    Spacer(modifier = Modifier.height(14.dp))

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = hostState,
                            onValueChange = {
                                hostState = it
                                sshTestStatus = null
                                sshSaveFeedback = null
                            },
                            label = { Text(L.settings.dialog.sshHost) },
                            modifier = Modifier.weight(2f),
                            singleLine = true,
                            shape = RoundedCornerShape(8.dp)
                        )
                        OutlinedTextField(
                            value = portState,
                            onValueChange = {
                                portState = it
                                sshTestStatus = null
                                sshSaveFeedback = null
                            },
                            label = { Text(L.common.port) },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            shape = RoundedCornerShape(8.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = userState,
                            onValueChange = {
                                userState = it
                                sshTestStatus = null
                                sshSaveFeedback = null
                            },
                            label = { Text(L.common.user) },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            shape = RoundedCornerShape(8.dp)
                        )
                        OutlinedTextField(
                            value = passState,
                            onValueChange = {
                                passState = it
                                sshTestStatus = null
                                sshSaveFeedback = null
                            },
                            label = { Text(L.settings.dialog.password) },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            shape = RoundedCornerShape(8.dp)
                        )
                    }

                    if (sshTestStatus != null) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = sshTestStatus ?: "",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (sshTestStatus?.startsWith("✓") == true) windowColors.success else Color.Red
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedButton(
                        onClick = {
                            isTestingSsh = true
                            sshTestStatus = L.settings.dialog.testingSshConnectionToHoststate(hostState)
                            coroutineScope.launch {
                                val res = ai.antigem.data.ssh.SshSessionManager.testConnection(
                                    host = hostState.trim(),
                                    port = portState.toIntOrNull() ?: sshPort,
                                    user = userState.trim(),
                                    pass = passState
                                )
                                isTestingSsh = false
                                sshTestStatus = if (res.isSuccess) L.settings.dialog.sshConnectionSuccessful else "✗ Failed: ${res.exceptionOrNull()?.localizedMessage ?: "Connection refused"}"
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp),
                        enabled = !isTestingSsh
                    ) {
                        if (isTestingSsh) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Text(L.settings.dialog.testSshConnection, fontSize = 12.sp)
                    }

                    if (sshSaveFeedback != null) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp),
                            color = windowColors.success.copy(alpha = 0.12f)
                        ) {
                            Text(
                                text = sshSaveFeedback ?: "",
                                fontSize = 12.sp,
                                color = windowColors.success,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Button(
                        onClick = {
                            val p = portState.toIntOrNull() ?: sshPort
                            onSaveSshSettings(hostState.trim(), p, userState.trim(), passState)
                            sshSaveFeedback = L.settings.dialog.sshSettingsSavedSuccessfully
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = windowColors.primary)
                    ) {
                        Icon(imageVector = Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(L.settings.dialog.saveSshSettings, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                } else if (!remoteMode) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = L.settings.dialog.terminalTabsOpenAShellWhere,
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                    )
                    TextButton(onClick = onOpenRuntime) { Text(L.settings.dialog.whereAgentsRun, color = windowColors.primary) }
                }
            }
        }

        // Terminal Appearance Customization Card
        Text(
            text = L.settings.dialog.terminalCustomization,
            modifier = Modifier.searchableSetting(SettingsSection.TERMINAL, L.settings.dialog.terminalCustomization, keywords = "appearance look style"),
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = cardBg),
            border = cardBorder
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                // Font Size
                Row(
                    modifier = Modifier.searchableSetting(SettingsSection.TERMINAL, L.settings.dialog.fontSize, keywords = "text zoom bigger smaller").fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(L.settings.dialog.fontSize, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                    Text("${fontSizeState}pt", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = windowColors.primary)
                }
                Slider(
                    value = fontSizeState.toFloat(),
                    onValueChange = {
                        fontSizeState = it.toInt()
                        onSaveTerminalPreferences(fontSizeState, cursorStyleState, bufferSizeState, themeState)
                    },
                    valueRange = 10f..24f,
                    steps = 14,
                    colors = SliderDefaults.colors(thumbColor = windowColors.primary, activeTrackColor = windowColors.primary)
                )

                // Cursor Style
                Text(L.settings.dialog.cursorStyle, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                Row(
                    modifier = Modifier.searchableSetting(SettingsSection.TERMINAL, L.settings.dialog.cursorStyle, keywords = "caret block underline bar").fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val cursorOptions = listOf("BLOCK" to "Block █", "UNDERLINE" to L.settings.dialog.underline, "BAR" to "Bar |")
                    cursorOptions.forEach { (style, label) ->
                        val isSel = cursorStyleState == style
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    cursorStyleState = style
                                    onSaveTerminalPreferences(fontSizeState, style, bufferSizeState, themeState)
                                },
                            shape = RoundedCornerShape(8.dp),
                            color = if (isSel) windowColors.primary else MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, if (isSel) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f))
                        ) {
                            Box(modifier = Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                                Text(text = label, fontSize = 11.5.sp, fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium, color = if (isSel) Color.White else MaterialTheme.colorScheme.onSurface)
                            }
                        }
                    }
                }

                // Buffer Size
                Text(L.settings.dialog.scrollbackBuffer, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                Row(
                    modifier = Modifier
                        .searchableSetting(SettingsSection.TERMINAL, L.settings.dialog.scrollbackBuffer, keywords = "history lines rows")
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val buffers = listOf(
                        1000 to "1k",
                        5000 to "5k",
                        10000 to "10k",
                        20000 to "20k",
                        50000 to "50k",
                        100000 to L.settings.dialog.unlimited
                    )
                    buffers.forEach { (buf, label) ->
                        val isSel = bufferSizeState == buf || (buf == 100000 && bufferSizeState >= 100000)
                        Surface(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    bufferSizeState = buf
                                    onSaveTerminalPreferences(fontSizeState, cursorStyleState, buf, themeState)
                                },
                            shape = RoundedCornerShape(8.dp),
                            color = if (isSel) windowColors.primary else MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, if (isSel) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f))
                        ) {
                            Box(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                                Text(text = label, fontSize = 11.5.sp, fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium, color = if (isSel) Color.White else MaterialTheme.colorScheme.onSurface)
                            }
                        }
                    }
                }

                // Floating session pill on/off
                Row(
                    modifier = Modifier.searchableSetting(
                        SettingsSection.TERMINAL, L.settings.dialog.floatingSessionPill, hint = L.settings.dialog.theSessionNameAtTheTop, keywords = "tab name label"
                    ).fillMaxWidth().toggleRowSemantics(sessionPillEnabled, { enabled -> coroutineScope.launch { terminalPrefs.saveTerminalSessionPillEnabled(enabled) } }),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(L.settings.dialog.floatingSessionPill, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = L.settings.dialog.theSessionNameAtTheTop,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                    }
                    Switch(
                        checked = sessionPillEnabled,
                        modifier = Modifier.mergedIntoRow(),
                        onCheckedChange = { enabled -> coroutineScope.launch { terminalPrefs.saveTerminalSessionPillEnabled(enabled) } },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = windowColors.primary
                        )
                    )
                }

                // The theme's wallpaper (or the user's picture) behind the terminal's text
                Row(
                    modifier = Modifier.searchableSetting(
                        SettingsSection.TERMINAL, L.settings.dialog.wallpaperInTheTerminal, hint = L.settings.dialog.theThemesWallpaperOrYourPicture,
                        keywords = "background picture image"
                    ).fillMaxWidth().toggleRowSemantics(ai.antigem.theme.ChatWallpaper.inTerminal, { ai.antigem.theme.ChatWallpaper.changeInTerminal(it) }),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(L.settings.dialog.wallpaperInTheTerminal, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = L.settings.dialog.theThemesWallpaperOrYourPicture,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                    }
                    Switch(
                        checked = ai.antigem.theme.ChatWallpaper.inTerminal,
                        modifier = Modifier.mergedIntoRow(),
                        onCheckedChange = { ai.antigem.theme.ChatWallpaper.changeInTerminal(it) },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = windowColors.primary
                        )
                    )
                }

                // Where on the left edge the drawer swipe beats gesture navigation's Back
                Column(
                    modifier = Modifier.searchableSetting(
                        SettingsSection.TERMINAL, L.settings.dialog.drawerSwipeArea, hint = L.settings.dialog.withGestureNavigationASwipeFrom,
                        keywords = "gesture edge sessions back"
                    )
                ) {
                    Text(L.settings.dialog.drawerSwipeArea, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = L.settings.dialog.withGestureNavigationASwipeFrom,
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf("TOP" to L.settings.dialog.top, "MIDDLE" to L.settings.dialog.middle, "BOTTOM" to L.settings.dialog.bottom).forEach { (area, label) ->
                            val isSel = drawerSwipeArea.equals(area, ignoreCase = true)
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { coroutineScope.launch { terminalPrefs.saveTerminalDrawerSwipeArea(area) } },
                                shape = RoundedCornerShape(8.dp),
                                color = if (isSel) windowColors.primary else MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, if (isSel) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f))
                            ) {
                                Box(modifier = Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                                    Text(text = label, fontSize = 11.5.sp, fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium, color = if (isSel) Color.White else MaterialTheme.colorScheme.onSurface)
                                }
                            }
                        }
                    }
                }

                // The keys above the keyboard and the CTRL session shortcuts, like Termux's extra-keys / shortcut.*
                var showExtraKeysEditor by remember { mutableStateOf(false) }
                Row(
                    modifier = Modifier
                        .searchableSetting(
                            SettingsSection.TERMINAL, L.settings.extraKeys.extraKeysAndShortcuts, hint = L.settings.extraKeys.theKeysAboveTheKeyboardAnd,
                            keywords = "keyboard ctrl esc toolbar"
                        )
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { showExtraKeysEditor = true }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(L.settings.extraKeys.extraKeysAndShortcuts, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = L.settings.extraKeys.theKeysAboveTheKeyboardAnd,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                }
                if (showExtraKeysEditor) ExtraKeysEditorDialog(onDismiss = { showExtraKeysEditor = false })

                // Keyboard input mode: text mode (keyboard toolbar + clipboard) or key presses only (TYPE_NULL)
                Row(
                    modifier = Modifier.searchableSetting(
                        SettingsSection.TERMINAL, L.settings.dialog.characterBasedInput, hint = L.settings.dialog.forKeyboardsThatMisbehaveInThe,
                        keywords = "keyboard ime typing"
                    ).fillMaxWidth().toggleRowSemantics(charBasedInput, { enabled -> coroutineScope.launch { terminalPrefs.saveTerminalCharBasedInput(enabled) } }),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(L.settings.dialog.characterBasedInput, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = L.settings.dialog.forKeyboardsThatMisbehaveInThe,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                    }
                    Switch(
                        checked = charBasedInput,
                        modifier = Modifier.mergedIntoRow(),
                        onCheckedChange = { enabled -> coroutineScope.launch { terminalPrefs.saveTerminalCharBasedInput(enabled) } },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = windowColors.primary
                        )
                    )
                }
            }
        }

        // Action Button: Open Terminal
        Button(
            onClick = onOpenLocalTerminal,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            colors = ButtonDefaults.buttonColors(containerColor = windowColors.primary)
        ) {
            Icon(imageVector = Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text(L.settings.dialog.launchTerminalNow, fontWeight = FontWeight.Bold)
        }
    }
}
