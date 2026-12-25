package ai.antigem.companion.profile

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class CompanionStoreTest {
    private lateinit var home: File
    private lateinit var store: CompanionStore

    @Before fun setUp() {
        home = Files.createTempDirectory("companion-store-test").toFile()
        store = CompanionStore(home)
    }

    @After fun tearDown() {
        home.deleteRecursively()
    }

    private fun path(relative: String): File = File(home, relative)

    private suspend fun expectFailure(block: suspend () -> Unit): Throwable {
        try {
            block()
        } catch (e: Throwable) {
            return e
        }
        throw AssertionError("Expected a failure")
    }

    @Test fun missingProfileReadDoesNotCreateStorage() = runBlocking {
        assertNull(store.readProfile("gemini-chan"))
        assertNull(store.readPersona("gemini-chan"))
        assertNull(store.readConfig("gemini-chan"))
        assertEquals(CompanionMemory(), store.readMemory("gemini-chan"))
        assertNull(store.readContext("gemini-chan"))
        assertFalse(path(".antigem").exists())
    }

    @Test fun personaAndConfigAreSeparateAndSwappable() = runBlocking {
        store.writePersona("gemini-chan", "You are Gemini Chan.\n")
        val first = CompanionConfig(harness = "opencode", model = "savant", pack = "gemini-chan-default")
        store.writeConfig("gemini-chan", first)
        store.writeMemory("gemini-chan", CompanionMemoryCategory.PREFERENCES, "Likes stars")

        val loaded = store.readProfile("gemini-chan")
        assertNotNull(loaded)
        assertEquals("You are Gemini Chan.\n", loaded!!.persona)
        assertEquals(first, loaded.config)
        assertEquals(
            "You are Gemini Chan.\n",
            path(".antigem/companions/gemini-chan/persona.md").readText()
        )
        assertTrue(
            path(".antigem/companions/gemini-chan/config.json").readText().contains("\"harness\": \"opencode\"")
        )

        store.writeConfig("gemini-chan", first.copy(harness = "codex", model = "other-model"))
        val swapped = store.readProfile("gemini-chan")!!
        assertEquals("You are Gemini Chan.\n", swapped.persona)
        assertEquals("codex", swapped.config.harness)
        assertEquals("other-model", swapped.config.model)
        assertEquals("Likes stars", store.readMemory("gemini-chan").preferences)
    }

    @Test fun invalidIdsAreRejectedWithoutTouchingDisk() = runBlocking {
        val invalid = listOf(
            "", ".", "..", "../escape", "a/b", "a\\b", "-leading", "has space", "a.b",
            "x".repeat(MAX_COMPANION_ID_LENGTH + 1)
        )
        for (id in invalid) {
            val writeFailure = expectFailure { store.writePersona(id, "x") }
            assertTrue("expected invalid id for \"$id\", got $writeFailure", writeFailure is InvalidCompanionIdException)
            val readFailure = expectFailure { store.readProfile(id) }
            assertTrue(readFailure is InvalidCompanionIdException)
        }
        assertFalse(path(".antigem").exists())
    }

    @Test fun symlinkedCompanionDirectoryIsRefused() = runBlocking {
        val outside = Files.createTempDirectory("companion-outside").toFile()
        try {
            path(".antigem/companions").mkdirs()
            Files.createSymbolicLink(
                path(".antigem/companions/gemini-chan").toPath(),
                outside.toPath()
            )

            val readFailure = expectFailure { store.readProfile("gemini-chan") }
            assertTrue(readFailure is CompanionStorageException)
            val writeFailure = expectFailure { store.writePersona("gemini-chan", "secret") }
            assertTrue(writeFailure is CompanionStorageException)
            assertFalse(File(outside, "persona.md").exists())
        } finally {
            outside.deleteRecursively()
        }
    }

    @Test fun symlinkedMemoryFileIsRefusedAndTargetUntouched() = runBlocking {
        val outside = File(home, "outside.txt").apply { writeText("private") }
        val memoryDir = path(".antigem/companions/gemini-chan/memory").apply { mkdirs() }
        Files.createSymbolicLink(File(memoryDir, "preferences.md").toPath(), outside.toPath())

        val readFailure = expectFailure { store.readMemory("gemini-chan") }
        assertTrue(readFailure is CompanionStorageException)
        val writeFailure = expectFailure {
            store.writeMemory("gemini-chan", CompanionMemoryCategory.PREFERENCES, "overwrite")
        }
        assertTrue(writeFailure is CompanionStorageException)
        assertEquals("private", outside.readText())
    }

    @Test fun oversizedAndMalformedUtf8ReadsAreRejected() = runBlocking {
        val persona = path(".antigem/companions/gemini-chan/persona.md").apply { parentFile.mkdirs() }
        persona.writeBytes(ByteArray(MAX_PERSONA_BYTES + 1) { 'a'.code.toByte() })
        val tooLarge = expectFailure { store.readPersona("gemini-chan") }
        assertTrue(tooLarge is CompanionLimitException)

        persona.writeBytes(byteArrayOf(0xC3.toByte(), 0x28))
        val malformed = expectFailure { store.readPersona("gemini-chan") }
        assertTrue(malformed is CompanionStorageException)
    }


    @Test fun configEffortIsTrimmedBoundedAndBackwardCompatible() = runBlocking {
        val profile = CompanionProfile(
            id = "gemini-chan",
            persona = "Persona",
            config = CompanionConfig(harness = "codex", model = "gpt-test", effort = "  high  ")
        )
        assertTrue(store.createIfAbsent(profile))
        assertEquals("high", store.readConfig("gemini-chan")!!.effort)
        assertEquals("high", store.readProfile("gemini-chan")!!.config.effort)

        val configFile = path(".antigem/companions/gemini-chan/config.json")
        configFile.writeText(
            "{\"schemaVersion\":1,\"harness\":\"codex\",\"model\":\"gpt-test\",\"pack\":\"\",\"disabledMemoryCategories\":[]}\n"
        )
        assertEquals("", store.readConfig("gemini-chan")!!.effort)

        for (bad in listOf("x".repeat(MAX_COMPANION_EFFORT_LENGTH + 1), "high\n", "hi\u0000")) {
            val failure = expectFailure {
                store.writeConfig("gemini-chan", CompanionConfig(harness = "codex", model = "gpt-test", effort = bad))
            }
            assertTrue("expected IllegalArgumentException for effort length ${bad.length}, got $failure", failure is IllegalArgumentException)
        }
        val saved = store.readConfig("gemini-chan")!!.copy(effort = "  medium  ")
        store.writeConfig("gemini-chan", saved)
        assertEquals("medium", store.readConfig("gemini-chan")!!.effort)
    }

    @Test fun malformedAndUnsupportedConfigAreRejected() = runBlocking {
        val config = path(".antigem/companions/gemini-chan/config.json").apply { parentFile.mkdirs() }
        config.writeText("{not json")
        val malformed = expectFailure { store.readConfig("gemini-chan") }
        assertTrue(malformed is CompanionStorageException)

        config.writeText("{\"schemaVersion\":99}")
        val unsupported = expectFailure { store.readConfig("gemini-chan") }
        assertTrue(unsupported is CompanionStorageException)
    }

    @Test fun concurrentAppendsAreSerialized() = runBlocking {
        coroutineScope {
            repeat(25) { index ->
                launch(Dispatchers.IO) {
                    store.appendMemory("gemini-chan", CompanionMemoryCategory.PREFERENCES, "line-$index")
                }
            }
        }
        val lines = store.readMemory("gemini-chan").preferences.lines()
        assertEquals(25, lines.size)
        assertEquals((0 until 25).map { "line-$it" }.toSet(), lines.toSet())
    }

    @Test fun cancelledWriteDoesNotMutateStorage() = runBlocking {
        val job = launch(Dispatchers.IO) {
            cancel()
            store.writePersona("gemini-chan", "should not be written")
        }
        job.join()
        assertFalse(path(".antigem/companions/gemini-chan/persona.md").exists())
    }

    @Test fun createIfAbsentWritesExplicitProfileOnceAndNeverOverwrites() = runBlocking {
        val profile = CompanionProfile(
            id = "gemini-chan",
            persona = "You are Gemini Chan.",
            config = CompanionConfig(harness = "opencode", model = "savant", pack = "pack-a")
        )
        assertTrue(store.createIfAbsent(profile))
        assertEquals("You are Gemini Chan.", store.readPersona("gemini-chan"))
        assertEquals(profile.config, store.readConfig("gemini-chan"))

        val replacement = profile.copy(
            persona = "Replacement persona",
            config = profile.config.copy(harness = "codex", model = "other")
        )
        assertFalse(store.createIfAbsent(replacement))
        assertEquals("You are Gemini Chan.", store.readPersona("gemini-chan"))
        assertEquals(profile.config, store.readConfig("gemini-chan"))
    }

    @Test fun createIfAbsentNeverOverwritesPartialProfiles() = runBlocking {
        val cases = mapOf(
            "empty" to emptyList(),
            "persona-only" to listOf("persona.md"),
            "config-only" to listOf("config.json"),
            "memory-only" to listOf("memory/preferences.md")
        )
        for ((id, files) in cases) {
            val root = path(".antigem/companions/$id").apply { mkdirs() }
            for (relative in files) {
                File(root, relative).apply {
                    parentFile.mkdirs()
                    writeText("existing-$relative")
                }
            }
        }
        for ((id, files) in cases) {
            val root = path(".antigem/companions/$id")
            val before = root.walkTopDown()
                .filter { it.isFile }
                .associate { it.relativeTo(root).path to it.readText() }

            assertFalse(
                "expected existing profile $id to be preserved",
                store.createIfAbsent(
                    CompanionProfile(id, "new persona", CompanionConfig(harness = "new"))
                )
            )

            val after = root.walkTopDown()
                .filter { it.isFile }
                .associate { it.relativeTo(root).path to it.readText() }
            assertEquals(before, after)
            if ("persona.md" !in files) {
                assertFalse(File(root, "persona.md").exists())
            }
            if ("config.json" !in files) {
                assertFalse(File(root, "config.json").exists())
            }
        }
    }

    @Test fun competingCreateIfAbsentOnlyOneWins() = runBlocking {
        val profiles = (0 until 8).map { index ->
            CompanionProfile(
                id = "gemini-chan",
                persona = "persona-$index",
                config = CompanionConfig(model = "model-$index")
            )
        }
        val results = coroutineScope {
            profiles.map { profile ->
                async(Dispatchers.IO) {
                    CompanionStore(home).createIfAbsent(profile)
                }
            }.map { it.await() }
        }
        assertEquals(1, results.count { it })
        val winner = profiles[results.indexOf(true)]
        val loaded = store.readProfile("gemini-chan")!!
        assertEquals(winner.persona, loaded.persona)
        assertEquals(winner.config, loaded.config)
    }

    @Test fun createIfAbsentValidatesBeforeTouchingStorage() = runBlocking {
        val badId = expectFailure {
            store.createIfAbsent(CompanionProfile("../escape", "persona", CompanionConfig()))
        }
        assertTrue(badId is InvalidCompanionIdException)
        assertFalse(path(".antigem").exists())

        val badSchema = expectFailure {
            store.createIfAbsent(
                CompanionProfile("gemini-chan", "persona", CompanionConfig(schemaVersion = 99))
            )
        }
        assertTrue(badSchema is CompanionStorageException)
        assertFalse(path(".antigem").exists())

        val badPersona = expectFailure {
            store.createIfAbsent(
                CompanionProfile(
                    "gemini-chan",
                    "x".repeat(MAX_PERSONA_BYTES + 1),
                    CompanionConfig()
                )
            )
        }
        assertTrue(badPersona is CompanionLimitException)
        assertFalse(path(".antigem").exists())

        val badConfig = expectFailure {
            store.createIfAbsent(
                CompanionProfile(
                    "gemini-chan",
                    "persona",
                    CompanionConfig(harness = "h".repeat(MAX_CONFIG_BYTES + 1))
                )
            )
        }
        assertTrue(badConfig is CompanionLimitException)
        assertFalse(path(".antigem").exists())
    }

    @Test fun createIfAbsentFailureAtDirectoryCreationPreservesExistingPath() = runBlocking {
        val blocker = path(".antigem/companions").apply {
            parentFile.mkdirs()
            writeText("blocker")
        }
        val failure = expectFailure {
            store.createIfAbsent(CompanionProfile("gemini-chan", "persona", CompanionConfig()))
        }
        assertTrue(failure is CompanionStorageException)
        assertEquals("blocker", blocker.readText())
        assertFalse(path(".antigem/companions/gemini-chan").exists())
    }

    @Test fun cancelledCreateIfAbsentLeavesNoProfileFiles() = runBlocking {
        val job = launch(Dispatchers.IO) {
            cancel()
            store.createIfAbsent(CompanionProfile("gemini-chan", "persona", CompanionConfig()))
        }
        job.join()
        assertFalse(path(".antigem/companions/gemini-chan").exists())
    }

    @Test fun updateBrainSwapsHarnessAndModelPreservingPackAndPrivacy() = runBlocking {
        val initial = CompanionProfile(
            id = "gemini-chan",
            persona = "Persona",
            config = CompanionConfig(
                harness = "opencode",
                model = "savant",
                pack = "gemini-pack",
                disabledMemoryCategories = setOf(
                    CompanionMemoryCategory.PREFERENCES,
                    CompanionMemoryCategory.EPISODES
                )
            )
        )
        assertTrue(store.createIfAbsent(initial))
        store.writeMemory("gemini-chan", CompanionMemoryCategory.ONGOING, "ACTIVE")

        val updated = store.updateBrain("gemini-chan", "codex", "gpt-next")
        assertEquals("codex", updated.harness)
        assertEquals("gpt-next", updated.model)
        assertEquals("gemini-pack", updated.pack)
        assertEquals(initial.config.disabledMemoryCategories, updated.disabledMemoryCategories)
        assertEquals(updated, store.readConfig("gemini-chan"))
        assertEquals("Persona", store.readPersona("gemini-chan"))
        assertEquals("ACTIVE", store.readMemory("gemini-chan").ongoing)
    }

    @Test fun updateBrainRejectsAbsentProfileAndInvalidStrings() = runBlocking {
        val absent = expectFailure { store.updateBrain("gemini-chan", "opencode", "savant") }
        assertTrue(absent is CompanionStorageException)
        assertFalse(path(".antigem").exists())

        val profile = CompanionProfile(
            id = "gemini-chan",
            persona = "Persona",
            config = CompanionConfig(harness = "opencode", model = "savant", pack = "pack-a")
        )
        assertTrue(store.createIfAbsent(profile))
        val configFile = path(".antigem/companions/gemini-chan/config.json")
        val before = configFile.readText()

        val invalidPairs = listOf(
            "" to "model",
            "harness" to "",
            "   " to "model",
            "harness" to "   ",
            " harness" to "model",
            "harness " to "model",
            "harness\nname" to "model",
            "harness" to "model\u0000x",
            "h".repeat(MAX_BRAIN_FIELD_LENGTH + 1) to "model",
            "harness" to "m".repeat(MAX_BRAIN_FIELD_LENGTH + 1)
        )
        for ((harness, model) in invalidPairs) {
            val failure = expectFailure { store.updateBrain("gemini-chan", harness, model) }
            assertTrue(
                "expected IllegalArgumentException for ($harness, $model), got $failure",
                failure is IllegalArgumentException
            )
        }
        assertEquals(before, configFile.readText())

        val invalidId = expectFailure { store.updateBrain("../escape", "opencode", "savant") }
        assertTrue(invalidId is InvalidCompanionIdException)
    }

    @Test fun listEpisodeDatesPagesNewestFirstWithoutReadingContent() = runBlocking {
        assertTrue(store.listEpisodeDates("gemini-chan").isEmpty())
        assertFalse(path(".antigem").exists())

        store.writePersona("gemini-chan", "Persona")
        val dates = (20..24).map { LocalDate.of(2026, 12, it) }
        for (date in dates) store.writeEpisode("gemini-chan", date, "content-$date")
        // Corrupt one listed episode: date listing must only stat names, never read contents.
        path(".antigem/companions/gemini-chan/memory/episodes/2026-12-22.md")
            .writeBytes(byteArrayOf(0xC3.toByte(), 0x28))

        val expectedAll = dates.asReversed()
        assertEquals(expectedAll, store.listEpisodeDates("gemini-chan"))
        assertEquals(expectedAll, store.listEpisodeDates("gemini-chan", limit = Int.MAX_VALUE))
        assertEquals(
            listOf(LocalDate.of(2026, 12, 24), LocalDate.of(2026, 12, 23)),
            store.listEpisodeDates("gemini-chan", limit = 2)
        )
        assertEquals(
            listOf(LocalDate.of(2026, 12, 22), LocalDate.of(2026, 12, 21)),
            store.listEpisodeDates(
                "gemini-chan",
                beforeExclusive = LocalDate.of(2026, 12, 23),
                limit = 2
            )
        )
        assertTrue(
            store.listEpisodeDates(
                "gemini-chan",
                beforeExclusive = LocalDate.of(2026, 12, 20)
            ).isEmpty()
        )
        assertTrue(store.listEpisodeDates("gemini-chan", limit = 0).isEmpty())
    }

    @Test fun listEpisodeDatesSkipsUnsafeEntriesAndRejectsInvalidInputs() = runBlocking {
        store.writePersona("gemini-chan", "Persona")
        store.writeEpisode("gemini-chan", LocalDate.of(2026, 12, 23), "ok")
        val episodesDir = path(".antigem/companions/gemini-chan/memory/episodes")
        val outside = File(home, "outside.md").apply { writeText("outside") }
        Files.createSymbolicLink(
            File(episodesDir, "2026-12-24.md").toPath(),
            outside.toPath()
        )
        File(episodesDir, "2026-12-25.md").mkdir()
        File(episodesDir, "notes.txt").writeText("ignored")

        assertEquals(
            listOf(LocalDate.of(2026, 12, 23)),
            store.listEpisodeDates("gemini-chan")
        )
        assertEquals("outside", outside.readText())

        val badDate = expectFailure {
            store.listEpisodeDates("gemini-chan", beforeExclusive = LocalDate.of(0, 1, 1))
        }
        assertTrue(badDate is IllegalArgumentException)
        val badLimit = expectFailure { store.listEpisodeDates("gemini-chan", limit = -1) }
        assertTrue(badLimit is IllegalArgumentException)
        val badId = expectFailure { store.listEpisodeDates("../escape") }
        assertTrue(badId is InvalidCompanionIdException)

        val outsideDir = Files.createTempDirectory("companion-episodes-outside").toFile()
        try {
            val memoryDir = path(".antigem/companions/symlink-profile/memory").apply { mkdirs() }
            Files.createSymbolicLink(
                File(memoryDir, "episodes").toPath(),
                outsideDir.toPath()
            )
            val symlinkDirFailure = expectFailure {
                store.listEpisodeDates("symlink-profile")
            }
            assertTrue(symlinkDirFailure is CompanionStorageException)
        } finally {
            outsideDir.deleteRecursively()
        }
    }

    @Test fun disabledCategoriesRemainExplicitlyManageable() = runBlocking {
        val profile = CompanionProfile(
            id = "gemini-chan",
            persona = "Persona",
            config = CompanionConfig(
                harness = "opencode",
                model = "savant",
                pack = "pack-a",
                disabledMemoryCategories = setOf(
                    CompanionMemoryCategory.PREFERENCES,
                    CompanionMemoryCategory.EPISODES
                )
            )
        )
        assertTrue(store.createIfAbsent(profile))
        store.writeMemory("gemini-chan", CompanionMemoryCategory.PREFERENCES, "PRIVATE_PREF")
        store.writeEpisode("gemini-chan", LocalDate.of(2026, 12, 24), "PRIVATE_EPISODE")

        assertEquals(
            "PRIVATE_PREF",
            store.readMemoryCategory("gemini-chan", CompanionMemoryCategory.PREFERENCES)
        )
        assertEquals(
            listOf(LocalDate.of(2026, 12, 24)),
            store.listEpisodeDates("gemini-chan")
        )
        val context = store.readContext("gemini-chan")!!
        assertFalse(context.contains("PRIVATE_PREF"))
        assertFalse(context.contains("PRIVATE_EPISODE"))

        val updated = store.updateBrain("gemini-chan", "codex", "model-x")
        assertEquals(profile.config.disabledMemoryCategories, updated.disabledMemoryCategories)
        assertEquals("pack-a", updated.pack)

        store.writeMemory("gemini-chan", CompanionMemoryCategory.PREFERENCES, "UPDATED_PREF")
        assertEquals(
            "UPDATED_PREF",
            store.readMemoryCategory("gemini-chan", CompanionMemoryCategory.PREFERENCES)
        )
        assertTrue(store.forgetEpisode("gemini-chan", LocalDate.of(2026, 12, 24)))
        assertTrue(store.listEpisodeDates("gemini-chan").isEmpty())
    }

    @Test fun saveProfileSettingsNullExpectedCreatesOnly() = runBlocking {
        val desired = CompanionProfile(
            id = "gemini-chan",
            persona = "Explicit persona",
            config = CompanionConfig(
                harness = "opencode",
                model = "savant",
                pack = "pack-a",
                disabledMemoryCategories = setOf(CompanionMemoryCategory.PREFERENCES)
            )
        )
        assertTrue(store.saveProfileSettings(null, desired))
        val loaded = store.readProfile("gemini-chan")!!
        assertEquals(desired.persona, loaded.persona)
        assertEquals(desired.config, loaded.config)

        assertFalse(
            store.saveProfileSettings(
                null,
                desired.copy(persona = "Must not overwrite")
            )
        )
        assertEquals(desired.persona, store.readProfile("gemini-chan")!!.persona)

        val partialDir = path(".antigem/companions/partial-profile").apply { mkdirs() }
        File(partialDir, "persona.md").writeText("partial")
        assertFalse(
            store.saveProfileSettings(
                null,
                CompanionProfile("partial-profile", "new", CompanionConfig())
            )
        )
        assertEquals("partial", File(partialDir, "persona.md").readText())
        assertFalse(File(partialDir, "config.json").exists())
    }

    @Test fun saveProfileSettingsRejectsStaleEdits() = runBlocking {
        val initial = CompanionProfile(
            id = "gemini-chan",
            persona = "Initial",
            config = CompanionConfig(harness = "opencode", model = "savant", pack = "pack-a")
        )
        assertTrue(store.saveProfileSettings(null, initial))

        val stale = initial.copy(persona = "Stale")
        val desired = initial.copy(persona = "Updated")
        assertFalse(store.saveProfileSettings(stale, desired))
        assertEquals(initial.persona, store.readProfile("gemini-chan")!!.persona)

        assertTrue(store.saveProfileSettings(initial, desired))
        assertEquals(desired.persona, store.readProfile("gemini-chan")!!.persona)

        assertFalse(store.saveProfileSettings(initial, initial.copy(persona = "Too late")))
        assertEquals(desired.persona, store.readProfile("gemini-chan")!!.persona)

        val missingExpected = CompanionProfile(
            "missing-profile",
            "base",
            CompanionConfig()
        )
        assertFalse(
            store.saveProfileSettings(
                missingExpected,
                missingExpected.copy(persona = "new")
            )
        )
        assertFalse(path(".antigem/companions/missing-profile").exists())
    }

    @Test fun saveProfileSettingsPreservesConfigAndDisabledCategories() = runBlocking {
        val initial = CompanionProfile(
            id = "gemini-chan",
            persona = "Persona",
            config = CompanionConfig(
                harness = "opencode",
                model = "savant",
                pack = "pack-a",
                disabledMemoryCategories = setOf(
                    CompanionMemoryCategory.PREFERENCES,
                    CompanionMemoryCategory.ONGOING
                )
            )
        )
        assertTrue(store.saveProfileSettings(null, initial))
        store.writeMemory("gemini-chan", CompanionMemoryCategory.PREFERENCES, "HIDDEN_PREF")
        store.writeMemory("gemini-chan", CompanionMemoryCategory.ONGOING, "HIDDEN_ONGOING")
        store.writeMemory("gemini-chan", CompanionMemoryCategory.RELATIONSHIPS, "VISIBLE_RELATIONSHIP")

        val desired = initial.copy(
            persona = "Updated persona",
            config = initial.config.copy(harness = "codex", model = "model-x")
        )
        assertTrue(store.saveProfileSettings(initial, desired))

        val loaded = store.readProfile("gemini-chan")!!
        assertEquals("Updated persona", loaded.persona)
        assertEquals("codex", loaded.config.harness)
        assertEquals("model-x", loaded.config.model)
        assertEquals("pack-a", loaded.config.pack)
        assertEquals(initial.config.disabledMemoryCategories, loaded.config.disabledMemoryCategories)

        val context = store.readContext("gemini-chan")!!
        assertTrue(context.contains("VISIBLE_RELATIONSHIP"))
        assertFalse(context.contains("HIDDEN_PREF"))
        assertFalse(context.contains("HIDDEN_ONGOING"))
    }

    @Test fun saveProfileSettingsFailureBetweenWritesRestoresPreviousProfile() = runBlocking {
        val initial = CompanionProfile(
            id = "gemini-chan",
            persona = "old persona",
            config = CompanionConfig(
                harness = "old-harness",
                model = "old-model",
                pack = "old-pack",
                disabledMemoryCategories = setOf(CompanionMemoryCategory.PREFERENCES)
            )
        )
        assertTrue(store.saveProfileSettings(null, initial))
        val failingStore = CompanionStore(home) { target ->
            if (target.name == COMPANION_CONFIG_FILE) {
                throw CompanionStorageException("injected failure between writes")
            }
        }
        val desired = initial.copy(
            persona = "new persona",
            config = initial.config.copy(
                harness = "new-harness",
                model = "new-model",
                pack = "new-pack",
                disabledMemoryCategories = setOf(CompanionMemoryCategory.ONGOING)
            )
        )

        val failure = expectFailure { failingStore.saveProfileSettings(initial, desired) }
        assertTrue(failure is CompanionStorageException)

        val restored = store.readProfile("gemini-chan")!!
        assertEquals(initial.persona, restored.persona)
        assertEquals(initial.config, restored.config)
        assertEquals(
            setOf(CompanionMemoryCategory.PREFERENCES),
            restored.config.disabledMemoryCategories
        )
        assertFalse(path(".antigem/companions/gemini-chan/$PROFILE_TRANSACTION_DIR").exists())
    }

    @Test fun saveProfileSettingsCancellationBetweenWritesRestoresPreviousProfile() = runBlocking {
        val initial = CompanionProfile(
            id = "gemini-chan",
            persona = "old persona",
            config = CompanionConfig(harness = "old-harness", model = "old-model", pack = "old-pack")
        )
        assertTrue(store.saveProfileSettings(null, initial))
        val cancellingStore = CompanionStore(home) { target ->
            if (target.name == COMPANION_CONFIG_FILE) {
                throw CancellationException("injected cancellation between writes")
            }
        }
        val desired = initial.copy(
            persona = "new persona",
            config = initial.config.copy(harness = "new-harness", model = "new-model")
        )

        val failure = expectFailure { cancellingStore.saveProfileSettings(initial, desired) }
        assertTrue(failure is CancellationException)

        val restored = store.readProfile("gemini-chan")!!
        assertEquals(initial.persona, restored.persona)
        assertEquals(initial.config, restored.config)
        assertFalse(path(".antigem/companions/gemini-chan/$PROFILE_TRANSACTION_DIR").exists())
    }

    @Test fun cancelledSaveProfileSettingsCreateLeavesNoProfile() = runBlocking {
        val job = launch(Dispatchers.IO) {
            cancel()
            store.saveProfileSettings(
                null,
                CompanionProfile("other-profile", "persona", CompanionConfig())
            )
        }
        job.join()
        assertFalse(path(".antigem/companions/other-profile").exists())
    }

    @Test fun unfinishedProfileTransactionIsRecoveredOrFailsClosed() = runBlocking {
        val initial = CompanionProfile(
            id = "gemini-chan",
            persona = "old persona",
            config = CompanionConfig(
                harness = "old-harness",
                model = "old-model",
                pack = "old-pack",
                disabledMemoryCategories = setOf(CompanionMemoryCategory.PREFERENCES)
            )
        )
        assertTrue(store.saveProfileSettings(null, initial))
        val dir = path(".antigem/companions/gemini-chan")
        val oldConfigText = File(dir, "config.json").readText()
        val oldPersonaText = File(dir, "persona.md").readText()

        File(dir, "persona.md").writeText("partially new persona")
        File(dir, "config.json").writeText(
            "{\"schemaVersion\":1,\"harness\":\"new\",\"model\":\"new\",\"pack\":\"new\",\"disabledMemoryCategories\":[]}\n"
        )
        val txn = File(dir, PROFILE_TRANSACTION_DIR).apply { mkdirs() }
        File(txn, PROFILE_TRANSACTION_PERSONA_BACKUP).writeText(oldPersonaText)
        File(txn, PROFILE_TRANSACTION_CONFIG_BACKUP).writeText(oldConfigText)
        File(txn, PROFILE_TRANSACTION_JOURNAL).writeText("prepared\n")

        val recovered = store.readProfile("gemini-chan")!!
        assertEquals(initial.persona, recovered.persona)
        assertEquals(initial.config, recovered.config)
        assertFalse(txn.exists())

        val broken = File(dir, PROFILE_TRANSACTION_DIR).apply { mkdirs() }
        File(broken, PROFILE_TRANSACTION_JOURNAL).writeText("prepared\n")
        val failure = expectFailure { store.readProfile("gemini-chan") }
        assertTrue(failure is CompanionStorageException)
        assertEquals(initial.persona, File(dir, "persona.md").readText())
    }

    @Test fun competingSavesAcrossStoreInstancesAreSerializedWithoutMixedReads() = runBlocking {
        val initial = CompanionProfile(
            id = "gemini-chan",
            persona = "base persona",
            config = CompanionConfig(
                harness = "base-harness",
                model = "base-model",
                pack = "base-pack",
                disabledMemoryCategories = setOf(CompanionMemoryCategory.PREFERENCES)
            )
        )
        assertTrue(store.saveProfileSettings(null, initial))

        val desiredA = initial.copy(
            persona = "persona A",
            config = initial.config.copy(
                harness = "harness A",
                model = "model A",
                pack = "pack A",
                disabledMemoryCategories = setOf(CompanionMemoryCategory.ONGOING)
            )
        )
        val desiredB = initial.copy(
            persona = "persona B",
            config = initial.config.copy(
                harness = "harness B",
                model = "model B",
                pack = "pack B",
                disabledMemoryCategories = setOf(CompanionMemoryCategory.RELATIONSHIPS)
            )
        )

        val aEnteredTransaction = CountDownLatch(1)
        val bStarted = CountDownLatch(1)
        val bReachedReplacement = CountDownLatch(1)
        val storeA = CompanionStore(home) { target ->
            if (target.name == COMPANION_PERSONA_FILE) {
                aEnteredTransaction.countDown()
                assertTrue(
                    "store A did not observe store B starting",
                    bStarted.await(2, TimeUnit.SECONDS)
                )
                assertFalse(
                    "store B entered a transaction while store A held the profile lock",
                    bReachedReplacement.await(300, TimeUnit.MILLISECONDS)
                )
            }
        }
        val storeB = CompanionStore(home) { target ->
            if (target.name == COMPANION_PERSONA_FILE) {
                bReachedReplacement.countDown()
            }
        }

        val resultA = async(Dispatchers.IO) {
            storeA.saveProfileSettings(initial, desiredA)
        }
        assertTrue(
            "store A did not start its transaction",
            aEnteredTransaction.await(2, TimeUnit.SECONDS)
        )
        val resultB = async(Dispatchers.IO) {
            storeB.saveProfileSettings(initial, desiredB)
        }
        bStarted.countDown()

        val savedA = resultA.await()
        val savedB = resultB.await()
        assertEquals(1, listOf(savedA, savedB).count { it })
        assertTrue(savedA)
        assertFalse(savedB)
        assertEquals(1L, bReachedReplacement.count)

        val loadedByA = storeA.readProfile("gemini-chan")!!
        val loadedByB = storeB.readProfile("gemini-chan")!!
        assertEquals(loadedByA, loadedByB)
        assertEquals(desiredA, loadedByA)
        assertEquals(
            setOf(CompanionMemoryCategory.ONGOING),
            loadedByA.config.disabledMemoryCategories
        )
    }
}
