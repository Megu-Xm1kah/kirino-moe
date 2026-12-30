package ai.antigem.ui.core

import ai.antigem.i18n.L
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Rule
import org.junit.Test

class CoreToolboxPreviewTest {
    @get:Rule val compose = createComposeRule()

    @Test fun previewKeepsTabsButDisablesExternalActions() {
        compose.setContent {
            MaterialTheme {
                Column {
                    CoreToolbox(
                        project = null,
                        agents = { error("Opened agents") },
                        logs = { error("Opened logs") },
                        open = { _, _, _ -> error("Opened file") },
                        previewOnly = true
                    ) { error("Composed live commands") }
                }
            }
        }
        compose.onNodeWithContentDescription(L.workspacePanel.agents).assertIsNotEnabled()
        compose.onNodeWithContentDescription(L.workspacePanel.logs).assertIsNotEnabled()
        compose.onNodeWithText(L.workspacePanel.lab).performClick().assertIsSelected()
        compose.onNodeWithText(L.workspacePanel.run).performScrollTo().performClick()
        compose.onNodeWithText(L.workspacePanel.newCommand).assertIsNotEnabled()
        compose.onNode(hasText(L.workspacePanel.workspace) and hasClickAction()).performScrollTo().performClick()
        compose.onNodeWithText(L.workspacePanel.repo).assertIsNotEnabled()
        compose.onNodeWithText(L.workspacePanel.ci).assertIsNotEnabled()
    }
}
