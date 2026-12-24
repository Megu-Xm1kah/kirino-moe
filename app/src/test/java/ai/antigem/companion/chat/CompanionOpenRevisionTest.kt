package ai.antigem.companion.chat

import ai.antigem.companion.profile.CompanionConfig
import ai.antigem.companion.profile.CompanionProfile
import ai.antigem.companion.profile.CompanionSessionBinding
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Deterministic fake-store tests for revision-consistent companion opening and binding commits. */
class CompanionOpenRevisionTest {

    private class FakeSource(
        var revision: Long = 1L,
        var profile: CompanionProfile? = CompanionProfile(
            id = "gemini-chan",
            persona = "You are Gemini Chan.",
            config = CompanionConfig(harness = CODEX_COMPANION_HARNESS, model = "gpt-test")
        ),
        var context: String? = "## Persona\nYou are Gemini Chan.",
        var binding: CompanionSessionBinding? = null
    ) : CompanionSessionSource {
        val calls = mutableListOf<String>()
        val casRevisions = mutableListOf<Long>()
        val revisionFlow = MutableStateFlow(revision)
        var failCasWithException = false

        fun changeRevision(next: Long) {
            revision = next
            revisionFlow.value = next
        }

        override suspend fun readRevision(id: String): Long {
            calls += "revision"
            return revision
        }

        override suspend fun readProfile(id: String): CompanionProfile? {
            calls += "profile"
            return profile
        }

        override suspend fun readContext(id: String, maxEpisodes: Int, maxBytes: Int): String? {
            calls += "context"
            return context
        }

        override suspend fun readSessionBinding(id: String): CompanionSessionBinding? {
            calls += "binding"
            return binding
        }

        override suspend fun compareAndSetSessionBinding(
            id: String,
            expectedRevision: Long,
            expected: CompanionSessionBinding?,
            desired: CompanionSessionBinding?
        ): Boolean {
            calls += "cas"
            casRevisions += expectedRevision
            if (failCasWithException) throw IllegalStateException("storage failure")
            if (revision != expectedRevision) return false
            if (binding != expected) return false
            binding = desired
            return true
        }

        override suspend fun observeRevision(id: String): StateFlow<Long> {
            calls += "observe"
            return revisionFlow
        }
    }

    private val id = "gemini-chan"
    private val host = "host-1"
    private val oldBinding = CompanionSessionBinding(CODEX_COMPANION_HARNESS, "gpt-test", host, "conv-old")
    private val newBinding = CompanionSessionBinding(CODEX_COMPANION_HARNESS, "gpt-test", host, "conv-new")

    @Test
    fun revisionIsCapturedBeforeProfileContextAndBindingReads() = runTest {
        val source = FakeSource(binding = oldBinding)
        val result = readCompanionOpen(source, id, requestedModel = null, host = host)
        assertTrue(result is CompanionOpenResult.Ready)
        val snapshot = (result as CompanionOpenResult.Ready).snapshot
        assertEquals(1L, snapshot.expectedRevision)
        assertEquals(oldBinding, snapshot.existingBinding)
        assertEquals(listOf("revision", "profile", "context", "binding"), source.calls)
    }

    @Test
    fun staleOpenNeverResumesOldBinding() = runTest {
        val source = FakeSource(binding = oldBinding)
        val snapshot = (readCompanionOpen(source, id, null, host) as CompanionOpenResult.Ready).snapshot
        source.changeRevision(2L)

        val result = commitCompanionBinding(
            source = source,
            id = id,
            expectedRevision = snapshot.expectedRevision,
            expected = oldBinding,
            desired = oldBinding
        )
        assertEquals(CompanionUnavailableReason.PROFILE_CHANGED, result)
        assertEquals(listOf(1L), source.casRevisions)
        assertEquals(oldBinding, source.binding)
    }

    @Test
    fun staleOpenNeverInstallsNewBinding() = runTest {
        val source = FakeSource(binding = null)
        val snapshot = (readCompanionOpen(source, id, null, host) as CompanionOpenResult.Ready).snapshot
        source.changeRevision(2L)

        val result = commitCompanionBinding(
            source = source,
            id = id,
            expectedRevision = snapshot.expectedRevision,
            expected = null,
            desired = newBinding
        )
        assertEquals(CompanionUnavailableReason.PROFILE_CHANGED, result)
        assertEquals(listOf(1L), source.casRevisions)
        assertNull(source.binding)
    }

    @Test
    fun currentRevisionCommitsWithExpectedRevision() = runTest {
        val source = FakeSource(binding = null)
        val snapshot = (readCompanionOpen(source, id, null, host) as CompanionOpenResult.Ready).snapshot
        val result = commitCompanionBinding(
            source = source,
            id = id,
            expectedRevision = snapshot.expectedRevision,
            expected = null,
            desired = newBinding
        )
        assertNull(result)
        assertEquals(listOf(1L), source.casRevisions)
        assertEquals(newBinding, source.binding)
    }

    @Test
    fun mismatchedBindingAtSameRevisionIsConflict() = runTest {
        val source = FakeSource(binding = oldBinding)
        val result = commitCompanionBinding(
            source = source,
            id = id,
            expectedRevision = 1L,
            expected = newBinding,
            desired = newBinding
        )
        assertEquals(CompanionUnavailableReason.BINDING_CONFLICT, result)
        assertEquals(oldBinding, source.binding)
    }

    @Test
    fun staleSnapshotRejectedWhenRevisionChangesDuringReads() = runTest {
        val source = FakeSource(binding = null)
        val snapshot = (readCompanionOpen(source, id, null, host) as CompanionOpenResult.Ready).snapshot
        source.changeRevision(snapshot.expectedRevision + 1)

        val result = commitCompanionBinding(
            source = source,
            id = id,
            expectedRevision = snapshot.expectedRevision,
            expected = null,
            desired = newBinding
        )
        assertEquals(CompanionUnavailableReason.PROFILE_CHANGED, result)
        assertNull(source.binding)
    }

    @Test
    fun unsupportedModelIsRejectedBeforeContextOrBindingRead() = runTest {
        val source = FakeSource(
            profile = CompanionProfile(
                id = id,
                persona = "You are Gemini Chan.",
                config = CompanionConfig(harness = CODEX_COMPANION_HARNESS, model = "@provider/model")
            )
        )
        val result = readCompanionOpen(source, id, null, host)
        assertEquals(
            CompanionOpenResult.Unavailable(CompanionUnavailableReason.UNSUPPORTED_MODEL),
            result
        )
        assertEquals(listOf("revision", "profile"), source.calls)
    }

    @Test
    fun casExceptionFailsClosedWithTypedReason() = runTest {
        val source = FakeSource(binding = null).apply { failCasWithException = true }
        val result = commitCompanionBinding(
            source = source,
            id = id,
            expectedRevision = 1L,
            expected = null,
            desired = newBinding
        )
        assertEquals(CompanionUnavailableReason.BINDING_UNREADABLE, result)
        assertNull(source.binding)
    }

    @Test
    fun guardFailsClosedSynchronouslyAndInvalidatesOnce() {
        val revision = MutableStateFlow(1L)
        val guard = CompanionProfileGuard(expectedRevision = 1L, revision = revision)
        var invalidations = 0
        guard.addInvalidationListener { invalidations++ }
        assertTrue(guard.isCurrent())
        assertEquals(0, invalidations)

        revision.value = 2L
        assertFalse(guard.isCurrent())
        assertTrue(guard.requiresReopen.value)
        assertEquals(1, invalidations)

        assertFalse(guard.isCurrent())
        assertEquals(1, invalidations)
        guard.addInvalidationListener { invalidations++ }
        assertEquals(2, invalidations)
    }
}
