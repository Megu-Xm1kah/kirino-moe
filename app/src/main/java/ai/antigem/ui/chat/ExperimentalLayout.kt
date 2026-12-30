package ai.antigem.ui.chat

import ai.antigem.data.preferences.ExperimentalLayoutSetting
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

@Composable
fun experimentalLayoutEnabled(): Boolean =
    ExperimentalLayoutSetting.read(LocalContext.current)
