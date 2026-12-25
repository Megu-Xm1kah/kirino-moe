package ai.antigem.ui.settings

import ai.antigem.i18n.L
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionSettingsEntryTest {
    @Test
    fun mascotCardTargetsOpenCompanionSettings() {
        assertTrue(isCompanionSettingsSearchTarget(L.settings.mascot.title))
        assertTrue(isCompanionSettingsSearchTarget(L.settings.mascot.openCompanion))
        assertTrue(isCompanionSettingsSearchTarget(L.settings.mascot.enable))
        assertTrue(isCompanionSettingsSearchTarget(L.settings.mascot.size))
        assertTrue(isCompanionSettingsSearchTarget(L.settings.mascot.opacity))
        assertTrue(isCompanionSettingsSearchTarget(L.settings.mascot.quiet))
    }

    @Test
    fun companionProfileAndBrainPickerTargetsOpenCompanionSettings() {
        assertTrue(isCompanionSettingsSearchTarget(L.settings.companionProfile.title))
        assertTrue(isCompanionSettingsSearchTarget(L.settings.companionProfile.open))
        assertTrue(isCompanionSettingsSearchTarget(L.settings.companionProfile.persona))
        assertTrue(isCompanionSettingsSearchTarget(L.settings.companionProfile.brainHarness))
        assertTrue(isCompanionSettingsSearchTarget(L.settings.companionProfile.brainModel))
        assertTrue(isCompanionSettingsSearchTarget(L.settings.companionProfile.memoryPreferences))
        assertTrue(isCompanionSettingsSearchTarget(L.settings.companionProfile.memoryRelationships))
        assertTrue(isCompanionSettingsSearchTarget(L.settings.companionProfile.memoryOngoing))
        assertTrue(isCompanionSettingsSearchTarget(L.settings.companionProfile.memoryEpisodes))
        assertTrue(isCompanionSettingsSearchTarget(L.settings.companionProfile.save))
    }

    @Test
    fun nestedProfileRowsOpenTheProfileEditor() {
        listOf(
            L.settings.companionProfile.persona,
            L.settings.companionProfile.memoryPreferences,
            L.settings.companionProfile.memoryRelationships,
            L.settings.companionProfile.memoryOngoing,
            L.settings.companionProfile.memoryEpisodes,
            L.settings.companionProfile.brainHarness,
            L.settings.companionProfile.brainModel,
            L.settings.companionProfile.save
        ).forEach { title ->
            assertTrue(title, isCompanionProfileEditorSearchTarget(title))
            assertTrue(title, shouldOpenCompanionSettingsForSearch(
                section = SettingsSection.THEMES,
                title = title,
                token = 21L,
                lastHandledToken = null
            ))
        }
    }

    @Test
    fun outerProfileAndMascotRowsDoNotOpenTheNestedProfileEditor() {
        listOf(
            L.settings.mascot.title,
            L.settings.mascot.size,
            L.settings.companionProfile.title,
            L.settings.companionProfile.open,
            L.settings.chatWallpaper.title,
            null,
            ""
        ).forEach { title ->
            assertFalse(title.toString(), isCompanionProfileEditorSearchTarget(title))
        }
    }

    @Test
    fun nestedProfileSearchDoesNotRepeatForTheSameToken() {
        val title = L.settings.companionProfile.persona
        assertTrue(shouldOpenCompanionSettingsForSearch(
            section = SettingsSection.THEMES,
            title = title,
            token = 31L,
            lastHandledToken = null
        ))
        assertFalse(shouldOpenCompanionSettingsForSearch(
            section = SettingsSection.THEMES,
            title = title,
            token = 31L,
            lastHandledToken = 31L
        ))
    }

    @Test
    fun unrelatedAndBlankTitlesDoNotOpenCompanionSettings() {
        assertFalse(isCompanionSettingsSearchTarget(L.settings.chatWallpaper.title))
        assertFalse(isCompanionSettingsSearchTarget(null))
        assertFalse(isCompanionSettingsSearchTarget("   "))
    }

    @Test
    fun searchOpensOnlyRelevantTargetsOncePerToken() {
        val title = L.settings.companionProfile.brainModel
        assertTrue(
            shouldOpenCompanionSettingsForSearch(
                section = SettingsSection.THEMES,
                title = title,
                token = 10L,
                lastHandledToken = null
            )
        )
        assertFalse(
            shouldOpenCompanionSettingsForSearch(
                section = SettingsSection.THEMES,
                title = title,
                token = 10L,
                lastHandledToken = 10L
            )
        )
        assertTrue(
            shouldOpenCompanionSettingsForSearch(
                section = SettingsSection.THEMES,
                title = title,
                token = 11L,
                lastHandledToken = 10L
            )
        )
        assertFalse(
            shouldOpenCompanionSettingsForSearch(
                section = SettingsSection.THEMES,
                title = L.settings.chatWallpaper.title,
                token = 12L,
                lastHandledToken = 11L
            )
        )
        assertFalse(
            shouldOpenCompanionSettingsForSearch(
                section = SettingsSection.APPEARANCE,
                title = title,
                token = 13L,
                lastHandledToken = 11L
            )
        )
    }

    @Test
    fun cardStyleAndThinkingLevelKeysExistInEnJsonAndSources() {
        val strings = sourceFile("app/src/main/assets/i18n/en.json").readText()
        listOf(
            "settings.mascot.cardStyle" to L.settings.mascot.cardStyle,
            "settings.mascot.cardStyleHint" to L.settings.mascot.cardStyleHint,
            "settings.mascot.cardStyleGlass" to L.settings.mascot.cardStyleGlass,
            "settings.mascot.cardStyleSolid" to L.settings.mascot.cardStyleSolid,
            "settings.mascot.cardStyleMinimal" to L.settings.mascot.cardStyleMinimal,
            "settings.companionProfile.brainEffort" to L.settings.companionProfile.brainEffort,
            "settings.companionProfile.brainEffortHint" to L.settings.companionProfile.brainEffortHint,
            "settings.companionProfile.brainEffortDefault" to L.settings.companionProfile.brainEffortDefault
        ).forEach { (key, value) ->
            assertTrue("expected non-blank $key", value.isNotBlank())
            val entry = "\"$key\": \"$value\""
            assertEquals("expected one en.json entry $entry", 1, strings.windowed(entry.length).count { it == entry })
        }

        val mascotCardSource = sourceFile("app/src/main/java/ai/antigem/ui/settings/MascotSettingsCard.kt").readText()
        listOf(
            "L.settings.mascot.cardStyle",
            "L.settings.mascot.cardStyleHint",
            "L.settings.mascot.cardStyleGlass",
            "L.settings.mascot.cardStyleSolid",
            "L.settings.mascot.cardStyleMinimal"
        ).forEach { ref ->
            assertTrue("expected $ref in MascotSettingsCard.kt", mascotCardSource.contains(ref))
        }
        listOf("\"Card style\"", "\"Glass\"", "\"Solid\"", "\"Minimal\"").forEach { hardcoded ->
            assertFalse("unexpected hardcoded $hardcoded in MascotSettingsCard.kt", mascotCardSource.contains(hardcoded))
        }

        val brainPickerSource = sourceFile("app/src/main/java/ai/antigem/ui/settings/CompanionBrainPicker.kt").readText()
        listOf(
            "L.settings.companionProfile.brainEffort",
            "L.settings.companionProfile.brainEffortHint",
            "L.settings.companionProfile.brainEffortDefault"
        ).forEach { ref ->
            assertTrue("expected $ref in CompanionBrainPicker.kt", brainPickerSource.contains(ref))
        }
    }

    private fun sourceFile(path: String): File =
        listOf(File(path), File("..", path), File("../..", path)).firstOrNull { it.isFile }
            ?: error("source file $path not found from ${File(".").absolutePath}")
}
