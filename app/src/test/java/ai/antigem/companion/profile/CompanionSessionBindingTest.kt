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
import java.time.LocalDate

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

    private fun revisionFile(id: String): File =
        path(".antigem/companions/$id/$COMPANION_SESSIONS_DIR/$COMPANION_SESSION_REVISION_FILE")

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

        // The brain change invalidates the metadata binding so stale metadata is not returned.
        assertNull(store.readSessionBinding("gemini-chan"))
        val file = bindingFile("gemini-chan")
        assertFalse(file.exists())

        val newBinding = CompanionSessionBinding("codex", "gpt-next", "host-1", "conv-new")
        val mismatch = expectFailure {
            store.compareAndSetSessionBinding("gemini-chan", null, oldBinding)
        }
        assertTrue(mismatch is IllegalStateException)
        assertFalse(file.exists())

        assertFalse(
            store.compareAndSetSessionBinding("gemini-chan", oldBinding, newBinding)
        )
        assertFalse(file.exists())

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

    @Test fun switchAtoBtoADoesNotReviveOldBindingAcrossRestart() = runBlocking {
        createProfile("gemini-chan", harness = "harness-A", model = "model-A", pack = "pack-A")
        val oldBinding = CompanionSessionBinding("harness-A", "model-A", "host-A", "conv-A")
        assertTrue(store.compareAndSetSessionBinding("gemini-chan", null, oldBinding))
        val sessionsDir = path(".antigem/companions/gemini-chan/$COMPANION_SESSIONS_DIR")
        val backendFile = File(sessionsDir, "backend-conversation.json").apply {
            writeText("keep-backend-conversation")
        }

        val switchedToB = store.updateBrain("gemini-chan", "harness-B", "model-B")
        assertEquals("pack-A", switchedToB.pack)
        assertEquals(
            setOf(CompanionMemoryCategory.PREFERENCES),
            switchedToB.disabledMemoryCategories
        )
        assertNull(store.readSessionBinding("gemini-chan"))
        assertFalse(bindingFile("gemini-chan").exists())
        assertTrue(backendFile.isFile)
        assertEquals("keep-backend-conversation", backendFile.readText())

        val switchedBackToA = store.updateBrain("gemini-chan", "harness-A", "model-A")
        assertEquals("pack-A", switchedBackToA.pack)
        assertEquals(
            setOf(CompanionMemoryCategory.PREFERENCES),
            switchedBackToA.disabledMemoryCategories
        )
        assertNull(store.readSessionBinding("gemini-chan"))
        assertFalse(bindingFile("gemini-chan").exists())
        assertEquals("keep-backend-conversation", backendFile.readText())

        val restarted = CompanionStore(home)
        assertNull(restarted.readSessionBinding("gemini-chan"))
        assertFalse(bindingFile("gemini-chan").exists())

        val freshBinding = CompanionSessionBinding(
            "harness-A",
            "model-A",
            "host-A",
            "conv-fresh"
        )
        assertTrue(restarted.compareAndSetSessionBinding("gemini-chan", null, freshBinding))
        assertEquals(freshBinding, restarted.readSessionBinding("gemini-chan"))
    }

    @Test fun identicalConfigAndBrainWritesPreserveBinding() = runBlocking {
        createProfile("gemini-chan", harness = "harness-A", model = "model-A", pack = "pack-A")
        val binding = CompanionSessionBinding("harness-A", "model-A", "host-A", "conv-A")
        assertTrue(store.compareAndSetSessionBinding("gemini-chan", 0L, null, binding))
        val revision = store.readCompanionRevision("gemini-chan")

        val currentConfig = store.readConfig("gemini-chan")!!
        store.writeConfig("gemini-chan", currentConfig)
        assertEquals(binding, store.readSessionBinding("gemini-chan"))
        assertEquals(revision, store.readCompanionRevision("gemini-chan"))

        // Same harness/model via updateBrain is not a context change.
        store.updateBrain("gemini-chan", "harness-A", "model-A")
        assertEquals(binding, store.readSessionBinding("gemini-chan"))
        assertEquals(revision, store.readCompanionRevision("gemini-chan"))

        val current = store.readProfile("gemini-chan")!!
        assertTrue(store.saveProfileSettings(current, current))
        assertEquals(binding, store.readSessionBinding("gemini-chan"))
        assertEquals(revision, store.readCompanionRevision("gemini-chan"))

        // Any real config change, including pack-only, invalidates the binding.
        store.writeConfig("gemini-chan", currentConfig.copy(pack = "pack-B"))
        assertNull(store.readSessionBinding("gemini-chan"))
        assertFalse(bindingFile("gemini-chan").exists())
        assertEquals(revision + 1, store.readCompanionRevision("gemini-chan"))
    }

    @Test fun writeConfigAndSaveProfileSettingsInvalidateOnBrainChange() = runBlocking {
        createProfile("gemini-chan", harness = "harness-A", model = "model-A", pack = "pack-A")
        val bindingA = CompanionSessionBinding("harness-A", "model-A", "host-A", "conv-A")
        assertTrue(store.compareAndSetSessionBinding("gemini-chan", null, bindingA))

        val configA = store.readConfig("gemini-chan")!!
        store.writeConfig(
            "gemini-chan",
            configA.copy(harness = "harness-B", model = "model-B")
        )
        assertNull(store.readSessionBinding("gemini-chan"))
        assertFalse(bindingFile("gemini-chan").exists())

        store.writeConfig("gemini-chan", configA)
        assertNull(store.readSessionBinding("gemini-chan"))
        assertFalse(bindingFile("gemini-chan").exists())

        val freshA = CompanionSessionBinding("harness-A", "model-A", "host-A", "conv-fresh-A")
        assertTrue(store.compareAndSetSessionBinding("gemini-chan", null, freshA))
        assertEquals(freshA, store.readSessionBinding("gemini-chan"))

        val current = store.readProfile("gemini-chan")!!
        val desiredB = current.copy(
            persona = "Persona B",
            config = current.config.copy(harness = "harness-B", model = "model-B")
        )
        assertTrue(store.saveProfileSettings(current, desiredB))
        assertNull(store.readSessionBinding("gemini-chan"))
        assertFalse(bindingFile("gemini-chan").exists())

        val currentB = store.readProfile("gemini-chan")!!
        val backToA = currentB.copy(
            config = currentB.config.copy(harness = "harness-A", model = "model-A")
        )
        assertTrue(store.saveProfileSettings(currentB, backToA))
        assertNull(store.readSessionBinding("gemini-chan"))
        assertFalse(bindingFile("gemini-chan").exists())
    }

    @Test fun failedBrainChangeRestoresProfileAndBindingMetadata() = runBlocking {
        createProfile("gemini-chan", harness = "harness-A", model = "model-A", pack = "pack-A")
        val bindingA = CompanionSessionBinding("harness-A", "model-A", "host-A", "conv-A")
        assertTrue(store.compareAndSetSessionBinding("gemini-chan", null, bindingA))
        val current = store.readProfile("gemini-chan")!!

        val failingStore = CompanionStore(home) { target ->
            if (target.name == COMPANION_CONFIG_FILE) {
                throw CompanionStorageException("injected failure after binding invalidation")
            }
        }
        val desiredB = current.copy(
            persona = "Persona B",
            config = current.config.copy(
                harness = "harness-B",
                model = "model-B",
                pack = "pack-B"
            )
        )
        val failure = expectFailure {
            failingStore.saveProfileSettings(current, desiredB)
        }
        assertTrue(failure is CompanionStorageException)

        assertEquals(current, store.readProfile("gemini-chan"))
        assertEquals(bindingA, store.readSessionBinding("gemini-chan"))
        assertTrue(bindingFile("gemini-chan").isFile)
        assertEquals(0L, store.readCompanionRevision("gemini-chan"))
        assertFalse(path(".antigem/companions/gemini-chan/$PROFILE_TRANSACTION_DIR").exists())
    }

    @Test fun personaPrivacyForgetAndMemoryEditsInvalidateBindingAndAdvanceRevision() = runBlocking {
        createProfile("gemini-chan", harness = "harness-A", model = "model-A", pack = "pack-A")
        val binding = CompanionSessionBinding("harness-A", "model-A", "host-A", "conv-A")
        assertTrue(store.compareAndSetSessionBinding("gemini-chan", 0L, null, binding))
        var revision = store.readCompanionRevision("gemini-chan")
        assertEquals(0L, revision)

        suspend fun assertInvalidatedAndRebind(label: String) {
            assertNull(store.readSessionBinding("gemini-chan"))
            assertFalse(bindingFile("gemini-chan").exists())
            val current = store.readCompanionRevision("gemini-chan")
            assertTrue(current > revision)
            val next = CompanionSessionBinding("harness-A", "model-A", "host-A", "conv-$label")
            assertTrue(store.compareAndSetSessionBinding("gemini-chan", current, null, next))
            assertEquals(next, store.readSessionBinding("gemini-chan"))
            revision = current
        }

        store.writePersona("gemini-chan", "Updated persona")
        assertInvalidatedAndRebind("persona")

        store.writeMemory("gemini-chan", CompanionMemoryCategory.PREFERENCES, "Prefs")
        assertInvalidatedAndRebind("memory-write")

        store.appendMemory("gemini-chan", CompanionMemoryCategory.RELATIONSHIPS, "Rel")
        assertInvalidatedAndRebind("memory-append")

        store.writeEpisode("gemini-chan", LocalDate.of(2026, 12, 24), "Episode")
        assertInvalidatedAndRebind("episode-write")

        store.appendEpisode("gemini-chan", LocalDate.of(2026, 12, 24), "More")
        assertInvalidatedAndRebind("episode-append")

        store.setMemoryCategoryDisabled("gemini-chan", CompanionMemoryCategory.ONGOING, true)
        assertInvalidatedAndRebind("privacy")

        store.forgetMemory("gemini-chan", CompanionMemoryCategory.PREFERENCES)
        assertInvalidatedAndRebind("forget-memory")

        store.forgetEpisode("gemini-chan", LocalDate.of(2026, 12, 24))
        assertInvalidatedAndRebind("forget-episode")
    }

    @Test fun staleInFlightBindingWritesAreRejectedByRevision() = runBlocking {
        createProfile("gemini-chan", harness = "harness-A", model = "model-A", pack = "pack-A")
        val rev0 = store.readCompanionRevision("gemini-chan")
        assertEquals(0L, rev0)
        val staleBinding = CompanionSessionBinding("harness-A", "model-A", "host-A", "conv-stale")

        // Context edits whenever the caller had not written a binding yet.
        store.writeMemory("gemini-chan", CompanionMemoryCategory.PREFERENCES, "NEW_PRIVATE")
        val rev1 = store.readCompanionRevision("gemini-chan")
        assertEquals(1L, rev1)
        assertFalse(store.compareAndSetSessionBinding("gemini-chan", rev0, null, staleBinding))
        assertNull(store.readSessionBinding("gemini-chan"))
        assertFalse(bindingFile("gemini-chan").exists())

        val fresh = CompanionSessionBinding("harness-A", "model-A", "host-A", "conv-fresh")
        assertTrue(store.compareAndSetSessionBinding("gemini-chan", rev1, null, fresh))
        assertEquals(fresh, store.readSessionBinding("gemini-chan"))

        // Existing binding: an edit between read and CAS also rejects the stale revision.
        val revBeforePersona = store.readCompanionRevision("gemini-chan")
        val staleReplacement =
            CompanionSessionBinding("harness-A", "model-A", "host-A", "conv-replacement")
        store.writePersona("gemini-chan", "Changed persona")
        val revAfterPersona = store.readCompanionRevision("gemini-chan")
        assertTrue(revAfterPersona > revBeforePersona)
        assertFalse(
            store.compareAndSetSessionBinding(
                "gemini-chan",
                revBeforePersona,
                fresh,
                staleReplacement
            )
        )
        assertFalse(
            store.compareAndSetSessionBinding(
                "gemini-chan",
                revBeforePersona,
                null,
                staleReplacement
            )
        )
        assertNull(store.readSessionBinding("gemini-chan"))
        assertFalse(bindingFile("gemini-chan").exists())
    }

    @Test fun revisionIsObservableAcrossStoreInstancesAndRestart() = runBlocking {
        assertEquals(0L, store.readCompanionRevision("missing"))
        assertFalse(path(".antigem").exists())

        createProfile("gemini-chan", harness = "harness-A", model = "model-A", pack = "pack-A")
        val other = CompanionStore(home)
        val observed = store.observeCompanionRevision("gemini-chan")
        assertEquals(0L, observed.value)

        other.writeMemory("gemini-chan", CompanionMemoryCategory.PREFERENCES, "remembered")
        assertEquals(1L, observed.value)
        assertEquals(1L, store.readCompanionRevision("gemini-chan"))
        assertEquals(1L, CompanionStore(home).readCompanionRevision("gemini-chan"))

        val binding = CompanionSessionBinding("harness-A", "model-A", "host-A", "conv")
        assertTrue(other.compareAndSetSessionBinding("gemini-chan", 1L, null, binding))
        assertEquals(binding, CompanionStore(home).readSessionBinding("gemini-chan"))
        assertEquals("1\n", revisionFile("gemini-chan").readText())
    }

    @Test fun bindingMetadataStoresOnlyRevisionAndRejectsMalformedRevision() = runBlocking {
        createProfile("gemini-chan", harness = "harness-A", model = "model-A", pack = "pack-A")
        store.writePersona("gemini-chan", "PRIVATE_PERSONA_TEXT")
        store.writeMemory("gemini-chan", CompanionMemoryCategory.PREFERENCES, "PRIVATE_MEMORY_TEXT")
        val binding = CompanionSessionBinding("harness-A", "model-A", "host-A", "conv-A")
        assertTrue(store.compareAndSetSessionBinding("gemini-chan", 2L, null, binding))

        val metadata = bindingFile("gemini-chan").readText()
        assertTrue(metadata.contains("\"revision\": 2"))
        assertFalse(metadata.contains("PRIVATE_PERSONA_TEXT"))
        assertFalse(metadata.contains("PRIVATE_MEMORY_TEXT"))
        assertEquals("2\n", revisionFile("gemini-chan").readText())

        val reopened = CompanionStore(home)
        revisionFile("gemini-chan").writeText("not-a-number\n")
        assertTrue(
            expectFailure { reopened.readCompanionRevision("gemini-chan") } is
                CompanionStorageException
        )
        assertTrue(
            expectFailure { reopened.readSessionBinding("gemini-chan") } is
                CompanionStorageException
        )
    }

    @Test fun legacyBindingWithoutRevisionIsAcceptedOnlyAtRevisionZero() = runBlocking {
        createProfile("gemini-chan", harness = "harness-A", model = "model-A")
        val file = bindingFile("gemini-chan").apply { parentFile.mkdirs() }
        file.writeText(
            "{\"harness\":\"harness-A\",\"model\":\"model-A\"," +
                "\"hostKey\":\"host-A\",\"conversationId\":\"conv-legacy\"}\n"
        )
        val legacy = CompanionSessionBinding("harness-A", "model-A", "host-A", "conv-legacy")
        assertEquals(legacy, store.readSessionBinding("gemini-chan"))
        assertTrue(store.compareAndSetSessionBinding("gemini-chan", 0L, legacy, legacy))

        store.writePersona("gemini-chan", "new persona")
        assertNull(store.readSessionBinding("gemini-chan"))
        assertFalse(bindingFile("gemini-chan").exists())
    }
}
