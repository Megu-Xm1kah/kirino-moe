package ai.antigem.data.homescreen

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The command HomeScripts builds for a script: every part of the shebang is shell-quoted. */
class HomeScriptsCommandTest {

    private fun script(text: String): File {
        val file = Files.createTempFile("home-scripts", ".sh").toFile()
        file.writeText(text)
        return file
    }

    private fun commandOf(text: String): String {
        val file = script(text)
        return try {
            HomeScripts.command(file)
        } finally {
            file.delete()
        }
    }

    private fun quoted(path: File) = "'" + path.absolutePath.replace("'", "'\\''") + "'"

    @Test
    fun interpreterArgumentsAreQuoted() {
        val file = script("#!/bin/bash -e\necho hi\n")
        try {
            assertEquals("'bash' '-e' ${quoted(file)}", HomeScripts.command(file))
        } finally {
            file.delete()
        }
    }

    @Test
    fun shellSyntaxInTheShebangStaysOneQuotedArgument() {
        val command = commandOf("#!/usr/bin/env python3; rm -rf /\nprint(1)\n")
        assertTrue(command, command.startsWith("'python3;' 'rm' '/' "))
        assertTrue("no unquoted separator: $command", !command.contains("; "))
    }

    @Test
    fun noShebangRunsWithBash() {
        val file = script("echo hi\n")
        try {
            assertEquals("bash ${quoted(file)}", HomeScripts.command(file))
        } finally {
            file.delete()
        }
    }

    @Test
    fun aProgramRunsAsItself() {
        val file = script("")
        try {
            file.writeBytes(byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()))
            assertEquals(quoted(file), HomeScripts.command(file))
        } finally {
            file.delete()
        }
    }
}
