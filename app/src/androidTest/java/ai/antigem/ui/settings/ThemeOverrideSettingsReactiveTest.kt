package ai.antigem.ui.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ai.antigem.i18n.L
import ai.antigem.theme.LocalThemeScope
import ai.antigem.theme.ThemeManager
import ai.antigem.theme.ThemeOverrides
import ai.antigem.theme.ThemeScope
import java.util.UUID
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ThemeOverrideSettingsReactiveTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun externalChatAndProjectOverridesRecomposeSettingsRows() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ThemeManager.init(context)
        ThemeOverrides.init(context)
        val chat = "theme_override_ui_test_chat_${UUID.randomUUID()}"
        val project = "theme_override_ui_test_project_${UUID.randomUUID()}"
        val lavender = ThemeManager.all().first { it.id == "lavender" }
        val sakura = ThemeManager.all().first { it.id == "sakura" }
        val mint = ThemeManager.all().first { it.id == "mint" }
        val globalLight = ThemeManager.themeFor(false).name
        ThemeOverrides.setChat(chat, false, "lavender")
        ThemeOverrides.setProject(project, false, "mint")
        try {
            compose.setContent {
                MaterialTheme {
                    CompositionLocalProvider(
                        LocalThemeScope provides ThemeScope(chatId = chat, projectKey = project)
                    ) {
                        ThemeOverrideSettings(cardBg = Color.Transparent)
                    }
                }
            }
            waitForText(L.settings.themeOverrides.scopedTheme(lavender.name))
            waitForText(L.settings.themeOverrides.scopedTheme(mint.name))
            compose.onNodeWithText(L.settings.themeOverrides.scopedTheme(lavender.name)).assertExists()

            compose.runOnIdle { ThemeOverrides.setChat(chat, false, "sakura") }
            waitForText(L.settings.themeOverrides.scopedTheme(sakura.name))
            compose.onNodeWithText(L.settings.themeOverrides.scopedTheme(lavender.name)).assertDoesNotExist()

            compose.runOnIdle { ThemeOverrides.forgetChat(chat) }
            waitForText(L.settings.themeOverrides.globalTheme(globalLight))
            compose.onNodeWithText(L.settings.themeOverrides.scopedTheme(sakura.name)).assertDoesNotExist()

            compose.runOnIdle { ThemeOverrides.setProject(project, false, "sakura") }
            waitForText(L.settings.themeOverrides.scopedTheme(sakura.name))
            compose.onNodeWithText(L.settings.themeOverrides.globalTheme(globalLight)).assertExists()
            compose.onNodeWithText(L.settings.themeOverrides.scopedTheme(mint.name)).assertDoesNotExist()

            compose.runOnIdle { ThemeOverrides.forgetProject(project) }
            waitForText(L.settings.themeOverrides.globalTheme(globalLight))
            compose.onNodeWithText(L.settings.themeOverrides.scopedTheme(sakura.name)).assertDoesNotExist()
        } finally {
            ThemeOverrides.forgetChat(chat)
            ThemeOverrides.forgetProject(project)
        }
    }

    private fun waitForText(text: String) {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
