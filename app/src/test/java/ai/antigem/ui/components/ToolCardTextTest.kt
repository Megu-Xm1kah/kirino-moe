package ai.antigem.ui.components

import ai.antigem.domain.model.ToolCall
import ai.antigem.domain.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tool cards: filler text under pictures, a read page's text, picture names, pictures named by shell commands. */
class ToolCardTextTest {
    @Test
    fun commandHeadersSummarizeWithoutEchoingArguments() {
        assertEquals("git diff", shellCardLabel("git diff --stat path/to/file"))
        assertEquals("python3", shellCardLabel("/usr/bin/python3 -c 'print(1); print(2)'"))
        assertEquals("grep", shellCardLabel("grep -E \"a|b\" file"))
        assertEquals("echo", shellCardLabel("echo a\\|b 2>&1"))
        assertEquals("git status + …", shellCardLabel("git status && git diff"))
        assertEquals("cat + …", shellCardLabel("cat file | head"))
        assertEquals("pwd + …", shellCardLabel("pwd\nls"))
    }

    @Test
    fun noMatchRequiresCompleteStandaloneGrepWithNoDiagnostics() {
        val call = ToolCall(command = "grep -n 'some text' src/file.kt", status = "FAILED", exitCode = 1)
        assertTrue(isGrepNoMatch(call))
        assertTrue(isGrepNoMatch(call.copy(command = "/usr/bin/grep -E 'a|b' file")))
        assertFalse(isGrepNoMatch(call.copy(output = "Permission denied")))
        assertFalse(isGrepNoMatch(call.copy(exitCode = 2)))
        assertFalse(isGrepNoMatch(call.copy(detailPending = true)))
        assertFalse(isGrepNoMatch(call.copy(toolType = ToolType.MCP)))
        for (status in listOf("TERMINATED", "RUNNING", "PENDING_APPROVAL", "REJECTED")) {
            assertFalse(isGrepNoMatch(call.copy(status = status)))
        }
        for (command in listOf(
            "grep foo file && false", "grep foo file | head", "grep foo file; false",
            "grep foo file\nfalse", "grep foo < missing", "grep foo 2>/dev/null",
            "grep foo $(false)", "git grep foo", "rg foo", "sh -c 'grep foo'"
        )) {
            assertFalse(command, isGrepNoMatch(call.copy(command = command)))
        }
    }

    @Test
    fun fillerUnderPictures() {
        assertTrue(isImageFiller("Showing binary file of type image/jpeg"))
        assertTrue(isImageFiller("Image read successfully"))
        assertTrue(isImageFiller("[image]"))
        assertTrue(isImageFiller(""))
        assertFalse(isImageFiller("Showing binary file of type image/jpeg\nplus a real note"))
    }

    @Test
    fun pageTextLosesItsBlankSpace() {
        assertEquals("Download Python\n\nSkip to content\nPython", tidyPageText("   Download Python\n\n\n\n        Skip to content\n      Python\n\n\n"))
    }

    @Test
    fun picturesAreNamedAfterTheReadFile() {
        assertEquals("shot.jpg", pictureLabel("image_1", "Screenshot/shot.jpg (lines 1-2)", 1))
        assertEquals("shot.jpg", pictureLabel("image", "/sdcard/shot.jpg", 1))
        assertEquals("cat.png", pictureLabel("cat.png", "whatever", 1))
        assertEquals("image_1", pictureLabel("image_1", "notes.py", 1))
        assertEquals("image_1", pictureLabel("image_1", "a.png", 2))
    }

    @Test
    fun imagePathsInAShellCommand() {
        assertEquals(
            listOf("/sdcard/DCIM/Screenshots/a.jpg", "/home/u/p/cat.png"),
            shellImagePaths("~/.local/bin/vision \"/sdcard/DCIM/Screenshots/a.jpg\"", "saved to ~/p/cat.png\nok", "/home/u")
        )
        assertTrue(shellImagePaths("ls *.png", "cat.png\nnotes.py", "/home/u").isEmpty())
        assertTrue(shellImagePaths("curl https://x.org/a.png", "", "/home/u").isEmpty())
        // a listing names files but looks at none of them
        assertTrue(shellImagePaths("ls -t /sdcard/DCIM/Screenshots/*.png 2>/dev/null | head -10", "/sdcard/DCIM/Screenshots/a.png\n/sdcard/DCIM/Screenshots/b.png", "/home/u").isEmpty())
        // after "cd <folder>", bare names are files of that folder
        assertEquals(listOf("/sdcard/DCIM/a.png", "/sdcard/DCIM/b.jpg"), shellImagePaths("cd /sdcard/DCIM && vision a.png b.jpg", "", "/home/u"))
        assertTrue(shellImagePaths("cd /sdcard/DCIM && ls a.png", "", "/home/u").isEmpty())
        // a copy: only where it went
        assertEquals(listOf("/tmp/b.jpg"), shellImagePaths("mkdir -p /tmp && cp /sdcard/a.jpg /tmp/b.jpg", "", "/home/u"))
        assertEquals(listOf("/data/user/0/ai.antigem/files/home/p/cat.png"),
            shellImagePaths("krea-image \"a cat\"", "Saved: /data/user/0/ai.antigem/files/home/p/cat.png", "/home/u"))
    }

    @Test
    fun pathsRelativeToTheProjectOrHome() {
        val home = "/data/user/0/ai.antigem/files/home"
        assertEquals("src/main.kt", shortPath("$home/projects/app/src/main.kt", "$home/projects/app"))
        assertEquals("~/notes/a.md", shortPath("$home/notes/a.md", "$home/projects/app"))
        assertEquals("~/x.png", shortPath("file:///data/user/0/ai.antidev/files/home/x.png", null))
        assertEquals("/sdcard/DCIM/Screenshots/s.jpg", shortPath("/sdcard/DCIM/Screenshots/s.jpg", "$home/projects/app"))
        assertEquals("./", shortPath("$home/projects/app/", "$home/projects/app"))
        assertEquals("~/projects/app/" to "main.kt", splitPath("~/projects/app/main.kt"))
        assertEquals("" to "main.kt", splitPath("main.kt"))
        assertEquals("~/projects/…/main/kotlin/" to "A.kt", splitPath("~/projects/very-long-project-name/src/main/kotlin/A.kt"))
        assertEquals("/sdcard/DCIM/", commonFolder(listOf("/sdcard/DCIM/a.png", "/sdcard/DCIM/b.png"), null))
        assertEquals(null, commonFolder(listOf("/sdcard/a.png", "/sdcard/DCIM/b.png"), null))
    }

    @Test
    fun foldingAndLineNumbers() {
        val text = (1..20).joinToString("\n") { "l$it" }
        assertEquals("l1\nl2\nl3", headLines(text, 3))
        assertEquals("l19\nl20", tailLines(text, 2))
        assertEquals("a\nb", headLines("a\nb", 5))
        assertEquals(20, lineCount(text))
        assertEquals(" 9 │ x\n10 │ y" to 5, numberLines("x\ny", 9))
    }

    @Test
    fun numberedReadsLoseTheirNumbers() {
        val strip = ai.antigem.domain.chat.NumberedLines::strip
        assertEquals(12 to "a\n\nb", strip("    12→a\n    13→\n    14→b"))
        assertEquals(1 to "x: 1\ny", strip("1: x: 1\n2: y\n"))
        assertEquals(null, strip("plain text\n2: y"))
        assertEquals(null, strip("1: a\n3: b"))
        assertEquals(" (lines 12-14)", ai.antigem.domain.chat.NumberedLines.range(12, 3))
    }

    @Test
    fun onlyRealPagesGetAPreview() {
        assertFalse(isPreviewableCode("<div>\n  hi\n</div>", "html"))
        assertFalse(isPreviewableCode("<manifest>\n<application/>\n</manifest>", "xml"))
        assertTrue(isPreviewableCode("<!DOCTYPE html>\n<html></html>", "html"))
        assertTrue(isPreviewableCode("<svg viewBox=\"0 0 1 1\"></svg>", "xml"))
        assertTrue(isPreviewableCode((1..9).joinToString("\n") { "<p>$it</p>" }, "html"))
    }

    @Test
    fun costKeepsTwoDigitsHoweverSmall() {
        assertEquals("$0.22", formatCost(0.2249))
        assertEquals("$0.0055", formatCost(0.0055))
        assertEquals("$0.000032", formatCost(0.000032))
        assertEquals("$0.00000041", formatCost(0.00000041))
        assertEquals("$0.00", formatCost(0.0))
        // the details sheet keeps the digits the footer rounds away
        assertEquals("$0.010135", formatCostFull(0.010135))
        assertEquals("$0.22", formatCostFull(0.22))
        assertEquals("$1.50", formatCostFull(1.5))
        assertEquals("$0.000345", formatCostFull(0.000345))
        assertEquals("$0.00000041", formatCostFull(0.00000041))
    }
}
