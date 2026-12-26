package ai.antigem.data.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FileOpenerRoutingTest {
    @Test fun emptyQueriesAreInconclusiveUnderPackageVisibilityFiltering() {
        assertEquals(false, mayHaveExternalHandler(false, 35, 28))
        assertEquals(false, mayHaveExternalHandler(false, 29, 30))
        assertEquals(true, mayHaveExternalHandler(false, 30, 30))
        assertEquals(true, mayHaveExternalHandler(true, 35, 28))
    }

    private val self = FileHandler("kirino.moe", "ai.antigem.MainActivity")
    private val alias = self.copy(name = "ai.antigem.DocumentAlias")
    private val reader = FileHandler("reader", "reader.View")

    @Test fun ownActivitiesAndAliasesDoNotCountAsViewersOrShareTargets() {
        assertEquals(emptyList<FileHandler>(), externalHandlers(self.pkg, listOf(self, alias)))
        assertEquals(listOf(reader), externalHandlers(self.pkg, listOf(alias, reader, self)))
    }

    @Test fun onlyMatchingExternalDefaultsCanBypassChooser() {
        val external = listOf(reader)
        assertEquals(reader, preferredHandler(external, reader, false))
        assertNull(preferredHandler(external, reader, true))
        assertNull(preferredHandler(external, self, false))
        assertNull(preferredHandler(external, alias, false))
        assertNull(preferredHandler(external, FileHandler("android", "ResolverActivity"), false))
        assertNull(preferredHandler(external, null, false))
    }
}
