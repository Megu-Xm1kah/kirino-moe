package ai.antigem.companion.profile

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
}
