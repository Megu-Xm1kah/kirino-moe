package ai.antigem.ui.fx

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.agent.fx.FxChatBackend
import ai.antigem.data.agent.fx.FxPreferences
import ai.antigem.data.agent.fx.FxState
import ai.antigem.domain.model.AgentKind
import ai.antigem.i18n.L
import ai.antigem.ui.components.FxAccent
import ai.antigem.ui.components.label
import ai.antigem.ui.settings.SettingsSection
import ai.antigem.ui.settings.search.SearchableSetting

/**
 * Settings → fx: the provider its ACP session asks for (nano or sail) and what fx may do without asking.
 * fx connects to the selected machine's existing bridge, so there is no server of its own to install or start here.
 */
@Composable
fun FxSettingsScreen(fx: FxChatBackend, modifier: Modifier = Modifier) {
    val provider by fx.provider.collectAsState()
    val state by fx.state.collectAsState()
    val permissionMode by fx.prefs.permissionMode.collectAsState()
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            AgentKind.FX.label(),
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            L.fx.settings.subtitle,
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
        )
        Text(
            L.fx.settings.statusValue(state.label()),
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = when (state) {
                FxState.READY -> ai.antigem.theme.AppColors.success
                FxState.CHECKING, FxState.IDLE -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                else -> MaterialTheme.colorScheme.error
            }
        )
        SearchableSetting(
            SettingsSection.FX,
            L.fx.settings.provider,
            hint = L.fx.settings.providerHint,
            keywords = "nano sail model"
        ) {
            OptionGroup(
                title = L.fx.settings.provider,
                options = FxPreferences.PROVIDERS.map { id ->
                    OptionData(
                        label = if (id == FxPreferences.PROVIDER_NANO) L.fx.settings.nano else L.fx.settings.sail,
                        detail = if (id == FxPreferences.PROVIDER_NANO) L.fx.settings.nanoDetail else L.fx.settings.sailDetail,
                        selected = provider == id,
                        onSelect = { fx.setProvider(id) }
                    )
                }
            )
        }
        SearchableSetting(
            SettingsSection.FX,
            L.fx.settings.permissionMode,
            hint = L.fx.settings.permissionModeHint,
            keywords = "ask auto full access approve permission"
        ) {
            OptionGroup(
                title = L.fx.settings.permissionMode,
                options = FxPreferences.MODES.map { id ->
                    OptionData(
                        label = when (id) {
                            FxPreferences.MODE_AUTO -> L.fx.settings.modeAuto
                            FxPreferences.MODE_FULL_ACCESS -> L.fx.settings.modeFullAccess
                            else -> L.fx.settings.modeAsk
                        },
                        detail = when (id) {
                            FxPreferences.MODE_AUTO -> L.fx.settings.modeAutoDetail
                            FxPreferences.MODE_FULL_ACCESS -> L.fx.settings.modeFullAccessDetail
                            else -> L.fx.settings.modeAskDetail
                        },
                        selected = permissionMode == id,
                        onSelect = { fx.prefs.setPermissionMode(id) }
                    )
                }
            )
        }
        Text(
            L.fx.settings.whereItRuns,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            L.fx.settings.whereItRunsDetail,
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
        )
    }
}

private fun FxState.label(): String = when (this) {
    FxState.IDLE -> L.fx.state.idle
    FxState.CHECKING -> L.fx.state.checking
    FxState.READY -> L.fx.state.ready
    FxState.OFFLINE -> L.fx.state.offline
    FxState.DISABLED -> L.fx.state.disabled
    FxState.OUTDATED -> L.fx.state.outdated
    FxState.ERROR -> L.fx.state.error
}

/**
 * The fx chat's compact provider picker, in the chat's control strip area: nano or sail, the current one marked.
 */
@Composable
fun FxControlsStrip(fx: FxChatBackend, modifier: Modifier = Modifier) {
    val provider by fx.provider.collectAsState()
    val efforts by fx.efforts.collectAsState()
    val effort by fx.effort.collectAsState()
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "fx",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = FxAccent
            )
            FxPreferences.PROVIDERS.forEach { id ->
                FilterChip(
                    selected = provider == id,
                    onClick = { fx.setProvider(id) },
                    label = { Text(id, fontSize = 12.sp) }
                )
            }
        }
        if (efforts.isNotEmpty()) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                efforts.forEach { id ->
                    FilterChip(
                        selected = effort == id,
                        onClick = { fx.selectEffort(if (effort == id) "" else id) },
                        label = { Text(id, fontSize = 12.sp) }
                    )
                }
            }
        }
    }
}

private class OptionData(val label: String, val detail: String, val selected: Boolean, val onSelect: () -> Unit)

@Composable
private fun OptionGroup(title: String, options: List<OptionData>) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
            .padding(vertical = 6.dp)
    ) {
        Text(
            title,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
        )
        options.forEach { o -> OptionRow(o) }
    }
}

@Composable
private fun OptionRow(option: OptionData) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = option.onSelect)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = option.selected, onClick = option.onSelect)
        Spacer(Modifier.width(6.dp))
        Column(Modifier.weight(1f)) {
            Text(
                option.label,
                fontSize = 14.sp,
                fontWeight = if (option.selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (option.selected) FxAccent else MaterialTheme.colorScheme.onSurface
            )
            Text(
                option.detail,
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
            )
        }
    }
}
