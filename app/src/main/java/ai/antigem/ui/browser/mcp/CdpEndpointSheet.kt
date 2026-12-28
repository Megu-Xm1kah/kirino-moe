package ai.antigem.ui.browser.mcp

import ai.antigem.theme.LocalWindowColors
import ai.antigem.data.clipboard.SafeClipboard
import ai.antigem.i18n.L
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import ai.antigem.ui.drawer.FocusSheet as ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Browser ⋮ menu → Automation endpoint: switches [CdpEndpoint] on or off and shows what Playwright and Puppeteer
 * connect to (with the token), what works, and the risk of sharing the URL.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CdpEndpointSheet(onDismiss: () -> Unit) {
    val windowColors = LocalWindowColors.current
    val context = LocalContext.current
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { CdpEndpoint.load(context) } }
    val endpoint by CdpEndpoint.state.collectAsState()
    val bridge by CdpBridge.state.collectAsState()
    val warning = windowColors.warning
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.background,
        tonalElevation = 0.dp,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 10.dp, bottom = 6.dp)
                    .size(width = 36.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f))
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(L.browser.cdp.title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Text(L.browser.cdp.subtitle, fontSize = 13.sp, lineHeight = 18.sp, color = muted)

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(role = Role.Switch) { CdpEndpoint.setEnabled(context, !endpoint.enabled) }
                    .padding(vertical = 6.dp)
            ) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(L.browser.cdp.switchTitle, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                    Text(L.browser.cdp.switchText, fontSize = 12.sp, lineHeight = 16.sp, color = muted)
                }
                Switch(checked = endpoint.enabled, onCheckedChange = { CdpEndpoint.setEnabled(context, it) })
            }

            if (endpoint.enabled) {
                when {
                    bridge.running && bridge.cdpOn -> Text(
                        L.browser.cdp.listeningPort(bridge.port) +
                            (if (bridge.cdpClients > 0) " · " + L.browser.cdp.connectedCount(bridge.cdpClients) else "") +
                            (bridge.lastActivity?.let { " · $it" } ?: ""),
                        fontSize = 12.5.sp, color = MaterialTheme.colorScheme.primary
                    )
                    bridge.error != null -> Text(bridge.error.orEmpty(), fontSize = 12.5.sp, color = MaterialTheme.colorScheme.error)
                }
            }

            Surface(shape = RoundedCornerShape(12.dp), color = warning.copy(alpha = 0.12f)) {
                Text(L.browser.cdp.warning, fontSize = 12.sp, lineHeight = 17.sp, color = warning, modifier = Modifier.padding(12.dp))
            }

            if (endpoint.enabled && endpoint.token.isNotEmpty()) {
                val port = bridge.port
                val http = CdpEndpoint.httpUrl(port, endpoint.token)
                val ws = CdpEndpoint.wsUrl(port, endpoint.token)
                Section(L.browser.cdp.playwright)
                CopyRow(http)
                CopyRow("const browser = await chromium.connectOverCDP('$http');")
                Section(L.browser.cdp.puppeteer)
                CopyRow(ws)
                CopyRow("const browser = await puppeteer.connect({ browserWSEndpoint: '$ws' });")
                Text(L.browser.cdp.fromComputer, fontSize = 12.5.sp, lineHeight = 17.sp, color = muted)
                CopyRow("adb forward tcp:$port tcp:$port", secret = false)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { CdpEndpoint.newToken(context) }) { Text(L.browser.cdp.newToken) }
                    Text(L.browser.cdp.newTokenText, fontSize = 12.sp, color = muted)
                }
            }

            Spacer(Modifier.height(2.dp))
            Text(L.browser.cdp.limits, fontSize = 12.sp, lineHeight = 17.sp, color = muted)
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(title, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun CopyRow(text: String, secret: Boolean = true) {
    val windowColors = LocalWindowColors.current
    val context = LocalContext.current
    Surface(shape = RoundedCornerShape(10.dp), color = windowColors.fill, modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp)) {
            Text(
                text, fontSize = 12.sp, lineHeight = 16.sp, fontFamily = FontFamily.Monospace,
                modifier = Modifier.weight(1f).padding(vertical = 8.dp)
            )
            IconButton(onClick = { SafeClipboard.copy(context, "Text", text, sensitive = secret) }) {
                Icon(Icons.Outlined.ContentCopy, L.common.copy, Modifier.size(18.dp))
            }
        }
    }
}
