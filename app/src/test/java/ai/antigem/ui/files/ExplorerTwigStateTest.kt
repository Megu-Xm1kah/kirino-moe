package ai.antigem.ui.files

import java.nio.file.attribute.PosixFilePermission
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExplorerTwigStateTest {

    @Test
    fun toggleInlinePropertiesPathOpensSwitchesAndCloses() {
        assertEquals("/a/file.txt", toggleInlinePropertiesPath(null, "/a/file.txt"))
        assertNull(toggleInlinePropertiesPath("/a/file.txt", "/a/file.txt"))
        assertEquals("/b/folder", toggleInlinePropertiesPath("/a/file.txt", "/b/folder"))
        assertNull(toggleInlinePropertiesPath("/a/file.txt", ""))
        assertNull(toggleInlinePropertiesPath(null, "   "))
    }

    @Test
    fun formatExactBytesHandlesSingularZeroGroupingAndNegatives() {
        assertEquals("0 bytes", formatExactBytes(0L))
        assertEquals("0 bytes", formatExactBytes(-42L))
        assertEquals("1 byte", formatExactBytes(1L))
        assertEquals("512 bytes", formatExactBytes(512L))
        assertEquals("1,731 bytes", formatExactBytes(1731L))
        assertEquals("1,048,576 bytes", formatExactBytes(1_048_576L))
    }

    @Test
    fun formatSizeWithExactBytesIncludesHumanAndExactForKilobytesAndUp() {
        assertEquals("0 bytes", formatSizeWithExactBytes(0L))
        assertEquals("512 bytes", formatSizeWithExactBytes(512L))
        val formatted = formatSizeWithExactBytes(1731L)
        assertEquals("${ai.antigem.data.files.FileKinds.formatSize(1731L)} (1,731 bytes)", formatted)
    }

    @Test
    fun formatUnixPermissionsBuildsOwnerModeForFilesAndDirectories() {
        assertEquals("drwx------", formatUnixPermissions(canRead = true, canWrite = true, canExecute = true, isDir = true))
        assertEquals("-rw-------", formatUnixPermissions(canRead = true, canWrite = true, canExecute = false, isDir = false))
        assertEquals("-r-x------", formatUnixPermissions(canRead = true, canWrite = false, canExecute = true, isDir = false))
        assertEquals("----------", formatUnixPermissions(canRead = false, canWrite = false, canExecute = false, isDir = false))
    }

    @Test
    fun formatPosixOctalComputesStandardModes() {
        val mode755 = setOf(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE,
            PosixFilePermission.GROUP_READ,
            PosixFilePermission.GROUP_EXECUTE,
            PosixFilePermission.OTHERS_READ,
            PosixFilePermission.OTHERS_EXECUTE
        )
        assertEquals("0755", formatPosixOctal(mode755))

        val mode644 = setOf(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.GROUP_READ,
            PosixFilePermission.OTHERS_READ
        )
        assertEquals("0644", formatPosixOctal(mode644))
        assertEquals("0000", formatPosixOctal(emptySet()))
    }

    @Test
    fun formatFolderContainsFormatsSingularPluralEmptyAndPartial() {
        assertEquals("Empty", formatFolderContains(0, 0))
        assertEquals("Empty (partial)", formatFolderContains(0, 0, partial = true))
        assertEquals("1 folder", formatFolderContains(1, 0))
        assertEquals("1 file", formatFolderContains(0, 1))
        assertEquals("2 folders, 5 files", formatFolderContains(2, 5))
        assertEquals("1 folder, 1 file (partial)", formatFolderContains(1, 1, partial = true))
    }
}
