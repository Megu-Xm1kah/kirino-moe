package ai.antigem.ui.drawer

import ai.antigem.theme.DrawerBackdrop
import ai.antigem.theme.rememberMaterialBlurDisabled
import ai.antigem.ui.chat.ChatViewModel
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier

internal val LocalStudioHistory = staticCompositionLocalOf { false }

/** The host supplies the blurred chat. The production sheet owns its frame and material. */
@Composable
internal fun StudioHistoryDrawer(vm: ChatViewModel?) {
    if (vm == null) return
    val panels = panelOptions()
    val blurAllowed = DrawerBackdrop.contentBlurAllowed(rememberMaterialBlurDisabled() || panels.eco)
    val pcEnabled = ai.antigem.data.pc.PcConnect.enabled.collectAsState().value
    Box(Modifier.fillMaxSize().background(panels.leftFocus.scrim(blurAllowed))) {
        CompositionLocalProvider(LocalStudioHistory provides true) {
            AppDrawerContent(
                vm = vm,
                isOpen = true,
                drawerFilters = DrawerFilters(
                    order = vm.drawerFilterOrder.collectAsState().value,
                    wrap = vm.drawerFilterWrap.collectAsState().value,
                    onNewChatWithMember = {},
                    onAddMember = {}
                ),
                onSelectConversation = {},
                onNewChat = {},
                onDeleteConversation = {},
                onForkConversation = {},
                onOpenSettings = {},
                onOpenTeams = {},
                onOpenThemes = {},
                pcButton = if (pcEnabled) ({ ai.antigem.ui.pc.PcDrawerButton(onClick = {}) }) else null
            )
        }
    }
}
