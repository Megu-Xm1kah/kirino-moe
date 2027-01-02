package ai.antigem.ui.agents

import ai.antigem.data.remote.core.hubws.HubTransport
import ai.antigem.i18n.L
import ai.antigem.ui.settings.SettingsSection
import ai.antigem.ui.settings.search.searchableSetting
import ai.antigem.theme.LocalWindowColors
import ai.antigem.ui.components.mergedIntoRow
import ai.antigem.ui.components.toggleRowSemantics
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cable
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Settings → Antigravity → Account & CLI: the WebSocket connection to the hub (off by default = gRPC). Nothing switches
 * by itself: if a future agy drops gRPC, the user turns this on. A change is saved only when the app restarts for it
 * (like the Network Inspector switch), so every connection starts on the chosen one.
 */
@Composable
fun AgyHubConnectionCard(modifier: Modifier = Modifier) {
    val windowColors = LocalWindowColors.current
    val context = LocalContext.current
    val mode by HubTransport.mode.collectAsState()
    val on = mode == HubTransport.Mode.WEBSOCKET
    /** The switch's new position waiting for the restart dialog, or null. */
    var pending by remember { mutableStateOf<Boolean?>(null) }

    pending?.let { target ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = {
                Text(
                    if (target) L.agents.agyHubConnectionCard.useTheWebsocketConnection else L.settings.dialog.restartRequired,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    if (target) L.agents.agyHubConnectionCard.thisConnectionIsStillNewAnd
                    else L.agents.agyHubConnectionCard.antigemRestartsToGoBackTo,
                    fontSize = 13.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pending = null
                        HubTransport.setMode(if (target) HubTransport.Mode.WEBSOCKET else HubTransport.Mode.HTTP2)
                        // the whole app starts again on the chosen connection (the local server keeps running)
                        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
                        if (launch != null) {
                            context.startActivity(android.content.Intent.makeRestartActivityTask(launch.component))
                            Runtime.getRuntime().exit(0)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = windowColors.info),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(L.settings.dialog.restartApp, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text(L.common.cancel) } },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(14.dp)
        )
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.searchableSetting(
                    SettingsSection.AGY_CLI, L.agents.agyHubConnectionCard.websocketConnection, hint = L.agents.agyHubConnectionCard.antigemTalksToTheAntigravityHub,
                    keywords = "grpc hub transport protocol"
                ).toggleRowSemantics(on, { pending = it })
            ) {
                Icon(Icons.Outlined.Cable, null, tint = windowColors.info, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text(L.agents.agyHubConnectionCard.websocketConnection, fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.weight(1f))
                Switch(checked = on, onCheckedChange = { pending = it }, modifier = Modifier.mergedIntoRow())
            }
            Spacer(Modifier.height(6.dp))
            Text(L.agents.agyHubConnectionCard.antigemTalksToTheAntigravityHub, fontSize = 12.5.sp, color = subtle())
            Spacer(Modifier.height(6.dp))
            Text(L.agents.agyHubConnectionCard.ifAntigravityStopsConnectingAfterAn, fontSize = 12.5.sp, color = subtle())
        }
    }
}

@Composable
private fun subtle() = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
