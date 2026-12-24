package ai.antigem.companion.profile

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CompanionSessionBindingTest {
    private lateinit var home: File
    private lateinit var store: CompanionStore

    @Before fun setUp() {
        home = Files.createTempDirectory("companion-binding-test").toFile()
        store = CompanionStore(home)
    }

    @After fun tearDown() {
        home.deleteRecursively()
    }

    private fun path(relative: String): File = File(home, relative)

    private fun bindingFile(id: String): File =
        path(".antigem/companions/$id/$COMPANION_SESSIONS_DIR/$COMPANION_SESSION_BINDING_FILE")

    private suspend fun expectFailure(block: suspend () -> Unit): Throwable {
        try {
            block()
        } catch (e: Throwable) {
            return e
        }
        throw AssertionError("Expected a failure")
    }

    private suspend fun createProfile(
        id: String,
        harness: String = "opencode",
        model: String = "savant",
        pack: String = "pack-a"
    ) {
        assertTrue(
            store.saveProfileSettings(
                null,
                CompanionProfile(
                    id = id,
                    persona = "Persona for $id",
                    config = CompanionConfig(
                        harness = harness,
                        model = model,
                        pack = pack,
                        disabledMemoryCategories = setOf(CompanionMemoryCategory.PREFERENCES)
                    )
                )
            )
        )
    }

    @Test fun identityIsolationBetweenCompanionProfiles() = runBlocking {
        createProfile("companion-a", pack = "pack-a")
        createProfile("companion-b", pack = "pack-b")
        val bindingA = CompanionSessionBinding("opencode", "savant", "host-a", "conv-a")
        val bindingB = CompanionSessionBinding("opencode", "savant", "host-b", "conv-b")

        assertTrue(store.compareAndSetSessionBinding("companion-a", null, bindingA))
        assertTrue(store.compareAndSetSessionBinding("companion-b", null, bindingB))
        assertEquals(bindingA, store.readSessionBinding("companion-a"))
        assertEquals(bindingB, store.readSessionBinding("companion-b"))
        assertTrue(bindingFile("companion-a").isFile)
        assertTrue(bindingFile("companion-b").isFile)

        assertTrue(store.compareAndSetSessionBinding("companion-a", bindingA, null))
        assertNull(store.readSessionBinding("companion-a"))
        assertEquals(bindingB, store.readSessionBinding("companion-b"))
        assertFalse(bindingFile("companion-a").exists())
        assertTrue(bindingFile("companion-b").exists())
    }

    @Test fun compareAndSetRequiresExactFieldsIncludingHost() = runBlocking {
        createProfile("gemini-chan")
        val binding = CompanionSessionBinding("opencode", "savant", "host-1", "conv-1")
        assertTrue(store.compareAndSetSessionBinding("gemini-chan", null, binding))

        val wrongHost = binding.copy(hostKey = "host-2")
        val wrongConversation = binding.copy(conversationId = "conv-2")
        val wrongHarness = binding.copy(harness = "codex")
        assertFalse(store.compareAndSetSessionBinding("gemini-chan", wrongHost, wrongConversation))
        assertEquals(binding, store.readSessionBinding("gemini-chan"))
        assertFalse(store.compareAndSetSessionBinding("gemini-chan", wrongConversation, wrongHarness))
        assertFalse(store.compareAndSetSessionBinding("gemini-chan", wrongHarness, wrongHost))
        assertEquals(binding, store.readSessionBinding("gemini-chan"))

        val replacement = CompanionSessionBinding("opencode", "savant", "host-2", "conv-2")
        assertTrue(store.compareAndSetSessionBinding("gemini-chan", binding, replacement))
        assertEquals(replacement, store.readSessionBinding("gemini-chan"))
        assertFalse(store.compareAndSetSessionBinding("gemini-chan", binding, binding))
        assertEquals(replacement, store.readSessionBinding("gemini-chan"))
    }

    @Test fun modelSwitchNeverAutoReusesStaleBindingAndRequiresExplicitRemap() = runBlocking {
        createProfile("gemini-chan", harness = "opencode", model = "savant", pack = "pack-a")
        val oldBinding = CompanionSessionBinding("opencode", "savant", "host-1", "conv-old")
        assertTrue(store.compareAndSetSessionBinding("gemini-chan", null, oldBinding))

        val switched = store.updateBrain("gemini-chan", "codex", "gpt-next")
        assertEquals("pack-a", switched.pack)
        assertEquals(
            setOf(CompanionMemoryCategory.PREFERENCES),
            switched.disabledMemoryCategories
        )

        // Stale metadata is not returned and is not deleted by a read.
        assertNull(store.readSessionBinding("gemini-chan"))
        val file = bindingFile("gemini-chan")
        assertTrue(file.isFile)
        assertTrue(file.readText().contains("conv-old"))
        val beforeStaleAttempt = file.readText()

        val newBinding = CompanionSessionBinding("codex", "gpt-next", "host-1", "conv-new")
        val mismatch = expectFailure {
            store.compareAndSetSessionBinding("gemini-chan", null, oldBinding)
        }
        assertTrue(mismatch is IllegalStateException)
        assertEquals(beforeStaleAttempt, file.readText())

        assertFalse(
            store.compareAndSetSessionBinding("gemini-chan", oldBinding, newBinding)
        )
        assertEquals(beforeStaleAttempt, file.readText())

        assertTrue(
            store.compareAndSetSessionBinding("gemini-chan", null, newBinding)
        )
        assertEquals(newBinding, store.readSessionBinding("gemini-chan"))
        assertFalse(file.readText().contains("conv-old"))
    }

    @Test fun nullDesiredClearsOnlyTheBindingMetadata() = runBlocking {
        createProfile("gemini-chan")
        val binding = CompanionSessionBinding("opencode", "savant", "host-1", "conv-1")
        assertTrue(store.compareAndSetSessionBinding("gemini-chan", null, binding))
        val sessionsDir = path(".antigem/companions/gemini-chan/$COMPANION_SESSIONS_DIR")
        val sibling = File(sessionsDir, "other.json").apply { writeText("keep-me") }
        val personaBefore = path(".antigem/companions/gemini-chan/persona.md").readText()
        val configBefore = path(".antigem/companions/gemini-chan/config.json").readText()

        assertTrue(store.compareAndSetSessionBinding("gemini-chan", binding, null))
        assertFalse(bindingFile("gemini-chan").exists())
        assertTrue(sibling.isFile)
        assertEquals("keep-me", sibling.readText())
        assertEquals(
            personaBefore,
            path(".antigem/companions/gemini-chan/persona.md").readText()
        )
        assertEquals(
            configBefore,
            path(".antigem/companions/gemini-chan/config.json").readText()
        )
        assertNull(store.readSessionBinding("gemini-chan"))
        assertTrue(store.compareAndSetSessionBinding("gemini-chan", null, null))
    }

    @Test fun missingProfileIsNotCreated() = runBlocking {
        assertNull(store.readSessionBinding("missing"))
        assertFalse(path(".antigem/companions/missing").exists())
        val failure = expectFailure {
            store.compareAndSetSessionBinding(
                "missing",
                null,
                CompanionSessionBinding("opencode", "savant", "host", "conv")
            )
        }
        assertTrue(failure is CompanionStorageException)
        assertFalse(path(".antigem/companions/missing").exists())
    }

    @Test fun invalidDesiredBindingIsRejectedBeforeWriting() = runBlocking {
        createProfile("gemini-chan")
        val invalid = listOf(
            CompanionSessionBinding("", "savant", "host", "conv"),
            CompanionSessionBinding("opencode", " ", "host", "conv"),
            CompanionSessionBinding("opencode", "savant", " host", "conv"),
            CompanionSessionBinding("opencode", "savant", "host", "conv\n"),
            CompanionSessionBinding("opencode", "savant", "host\u0000x", "conv"),
            CompanionSessionBinding(
                "h".repeat(MAX_SESSION_BINDING_FIELD_LENGTH + 1),
                "savant",
                "host",
                "conv"
            )
        )
        for (candidate in invalid) {
            val failure = expectFailure {
                store.compareAndSetSessionBinding("gemini-chan", null, candidate)
            }
            assertTrue(failure is IllegalArgumentException)
        }
        assertNull(store.readSessionBinding("gemini-chan"))
        assertFalse(bindingFile("gemini-chan").exists())
    }

    @Test fun malformedMetadataFailsClosedWithoutOverwrite() = runBlocking {
        createProfile("gemini-chan")
        val file = bindingFile("gemini-chan").apply { parentFile.mkdirs() }
        val desired = CompanionSessionBinding("opencode", "savant", "host", "conv")

        file.writeText("{not json")
        val beforeInvalidJson = file.readText()
        assertTrue(expectFailure { store.readSessionBinding("gemini-chan") } is CompanionStorageException)
        assertTrue(
            expectFailure {
                store.compareAndSetSessionBinding("gemini-chan", null, desired)
            } is CompanionStorageException
        )
        assertEquals(beforeInvalidJson, file.readText())

        file.writeBytes(byteArrayOf(0xC3.toByte(), 0x28))
        val beforeInvalidUtf8 = file.readBytes().toList()
        assertTrue(expectFailure { store.readSessionBinding("gemini-chan") } is CompanionStorageException)
        assertTrue(
            expectFailure {
                store.compareAndSetSessionBinding("gemini-chan", null, desired)
            } is CompanionStorageException
        )
        assertEquals(beforeInvalidUtf8, file.readBytes().toList())

        file.writeBytes(ByteArray(MAX_SESSION_BINDING_BYTES + 1) { 'a'.code.toByte() })
        val beforeOversized = file.length()
        val oversized = expectFailure { store.readSessionBinding("gemini-chan") }
        assertTrue(oversized is CompanionLimitException)
        assertTrue(
            expectFailure {
                store.compareAndSetSessionBinding("gemini-chan", null, desired)
            } is CompanionLimitException
        )
        assertEquals(beforeOversized, file.length())

        file.writeText(
            "{\"harness\":\"\",\"model\":\"savant\",\"hostKey\":\"host\",\"conversationId\":\"conv\"}\n"
        )
        val beforeBlank = file.readText()
        assertTrue(expectFailure { store.readSessionBinding("gemini-chan") } is CompanionStorageException)
        assertTrue(
            expectFailure {
                store.compareAndSetSessionBinding("gemini-chan", null, desired)
            } is CompanionStorageException
        )
        assertEquals(beforeBlank, file.readText())

        file.writeText(
            "{\"harness\":\"opencode\",\"model\":\"savant\",\"hostKey\":\"host\"," +
                "\"conversationId\":\"conv\",\"transcript\":\"must not be accepted\"}\n"
        )
        val beforeExtraField = file.readText()
        assertTrue(expectFailure { store.readSessionBinding("gemini-chan") } is CompanionStorageException)
        assertTrue(
            expectFailure {
                store.compareAndSetSessionBinding("gemini-chan", null, desired)
            } is CompanionStorageException
        )
        assertEquals(beforeExtraField, file.readText())
    }

    @Test fun symlinkedBindingFileIsRefusedAndTargetUntouched() = runBlocking {
        createProfile("gemini-chan")
        val outside = File(home, "outside-binding.json").apply {
            writeText("{\"harness\":\"opencode\",\"model\":\"savant\",\"hostKey\":\"h\",\"conversationId\":\"c\"}")
        }
        bindingFile("gemini-chan").apply { parentFile.mkdirs() }
        Files.createSymbolicLink(bindingFile("gemini-chan").toPath(), outside.toPath())
        val before = outside.readText()

        assertTrue(expectFailure { store.readSessionBinding("gemini-chan") } is CompanionStorageException)
        val desired = CompanionSessionBinding("opencode", "savant", "host", "conv")
        assertTrue(
            expectFailure {
                store.compareAndSetSessionBinding("gemini-chan", null, desired)
            } is CompanionStorageException
        )
        assertEquals(before, outside.readText())
    }
}
