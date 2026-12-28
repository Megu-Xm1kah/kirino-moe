package ai.antigem.ui.chat

import ai.antigem.data.agent.agy.AgyWebAccess
import ai.antigem.data.agent.agy.AgyWebLink
import ai.antigem.data.clipboard.SafeClipboard
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import ai.antigem.ui.browser.BrowserSessionManager
import ai.antigem.ui.components.AgyAccent
import ai.antigem.ui.components.AppToastHelper
import ai.antigem.ui.components.ChatToastType
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.OpenInBrowser
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/**
 * Browser access (the Browser chip of an Antigravity chat): agy's own web UI, the same chats, opened on chat
 * [cascadeId] (null: its home page) through the bridge's one-time login link. Off → offers to turn it on.
 */
@Composable
fun AgyBrowserDialog(cascadeId: String?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val windowColors = LocalWindowColors.current
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(true) }
    var link by remember { mutableStateOf<AgyWebLink?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    suspend fun load() {
        loading = true
        error = null
        AgyWebAccess.link(cascadeId)
            .onSuccess {
                link = it
                if (!it.success && it.webEnabled) error = if (!it.hubOnline) L.chat.agyBrowser.theAntigravityHubIsNotRunning else it.error
            }
            .onFailure { error = it.message }
        loading = false
    }
    LaunchedEffect(Unit) { load() }
    // the link points at 127.0.0.1 of the machine the server runs on
    val otherMachine = AuthPreferences.currentRemoteMode || AuthPreferences.pcOverride != null
    val l = link
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Language, null, tint = AgyAccent) },
        title = { Text(L.chat.agyBrowser.openInABrowser, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    // (the button below shows the progress: one spinner only)
                    loading -> Text(L.chat.agyBrowser.gettingTheLink, fontSize = 13.sp, lineHeight = 18.sp)
                    l != null && !l.webEnabled -> Text(L.chat.agyBrowser.browserAccessIsOffTurnIt, fontSize = 13.sp, lineHeight = 18.sp)
                    l != null && l.success -> {
                        Text(
                            if (cascadeId != null) L.chat.agyBrowser.antigravitysWebPageOpensOnThis else L.chat.agyBrowser.antigravitysWebPageOpensOnIts,
                            fontSize = 13.sp, lineHeight = 18.sp
                        )
                        if (otherMachine) Text(L.chat.agyBrowser.theServerRunsOnAnotherMachine, fontSize = 12.sp, color = windowColors.warning)
                    }
                }
                error?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            val progress = when {
                busy -> L.chat.agyBrowser.turningOn
                loading -> L.chat.agyBrowser.opening
                else -> null
            }
            when {
                progress != null -> Button(onClick = {}, enabled = false) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                    Spacer(Modifier.width(8.dp))
                    Text(progress)
                }
                l != null && !l.webEnabled -> Button(
                    onClick = {
                        busy = true
                        scope.launch {
                            AgyWebAccess.setEnabled(true)
                                .onSuccess { busy = false; load() }
                                .onFailure { busy = false; error = it.message }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AgyAccent, contentColor = Color.White)
                ) { Text(L.chat.agyBrowser.turnOn) }
                l != null && l.success && l.url.isNotBlank() -> Column(horizontalAlignment = Alignment.End) {
                    Button(
                        onClick = {
                            BrowserSessionManager.instance.openUrl(l.url, newTab = true)
                            ChatViewModelHolder.peek()?.requestViewMode("BROWSER")
                            onDismiss()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = AgyAccent, contentColor = Color.White)
                    ) {
                        Icon(Icons.Outlined.OpenInBrowser, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(L.chat.agyBrowser.inTheAppsBrowser)
                    }
                    TextButton(onClick = {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(l.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        onDismiss()
                    }) { Text(L.chat.agyBrowser.inYourBrowser) }
                    TextButton(onClick = {
                        // a sign-in link for 2 minutes: kept out of keyboards' clipboard history
                        if (SafeClipboard.copy(context, "Antigravity", l.url, sensitive = true)) {
                            AppToastHelper.showToast(L.chat.agyBrowser.linkCopied, ChatToastType.SUCCESS)
                        }
                        onDismiss()
                    }) {
                        Icon(Icons.Outlined.ContentCopy, null, Modifier.size(15.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(L.chat.agyBrowser.copyTheLink)
                    }
                }
                else -> TextButton(onClick = { scope.launch { load() } }) { Text(L.chat.agyBrowser.tryAgain) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.chat.agyBrowser.close) } }
    )
}
