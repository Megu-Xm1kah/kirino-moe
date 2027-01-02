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
        assertEquals("grep \"a|b\"", shellCardLabel("grep -E \"a|b\" file"))
        assertEquals("echo", shellCardLabel("echo a\\|b 2>&1"))
        assertEquals("git status, git diff", shellCardLabel("git status && git diff"))
        assertEquals("cat file", shellCardLabel("cat file | head"))
        assertEquals("pwd, ls", shellCardLabel("pwd\nls"))
    }

    @Test
    fun smartShellCardLabelHandlesChainsFlagsPipesAndHeredocs() {
        assertEquals("git status", shellCardLabel("cd /repo && git status"))
        assertEquals("git status", shellCardLabel("git status -sb"))
        assertEquals("git log", shellCardLabel("git -C ~/projects/kirino log -n 5"))
        assertEquals("rg \"ChatViewStash\"", shellCardLabel("cd ~/projects/kirino && rg -n \"ChatViewStash\" app/"))
        assertEquals("rg \"foo\"", shellCardLabel("rg -n \"foo\" app/ | head -n 40"))
        assertEquals("ls workflows/", shellCardLabel("ls -la .github/workflows/ 2>/dev/null || true"))
        assertEquals(
            "git diff, git add +1",
            shellCardLabel("cd ~/projects/kirino && git diff --check && git add -A && git commit -m \"msg\"")
        )
        assertEquals(
            "gh run list, gh run watch",
            shellCardLabel("gh run list --limit 5 && gh run watch 52790125392")
        )
        assertEquals("python3", shellCardLabel("python3 - <<'PY'\nprint(\"a;b\")\nPY"))
    }

    @Test
    fun smartShellCardLabelCoversFileOpsSearchRunnersBuildAndNetwork() {
        // 1. File & inspection commands
        assertEquals("cat Foo.kt", shellCardLabel("cat app/src/Foo.kt"))
        assertEquals("sed ChatScreen.kt", shellCardLabel("sed -n '1,40p' app/src/ChatScreen.kt"))
        assertEquals("tail build.log", shellCardLabel("tail -n 40 logs/build.log"))
        assertEquals("chmod build.sh", shellCardLabel("chmod +x scripts/build.sh"))
        assertEquals("mkdir dist/", shellCardLabel("mkdir -p out/dist/"))
        assertEquals("rm build/", shellCardLabel("rm -rf app/build/"))
        assertEquals("tar release.tar.gz", shellCardLabel("tar -xzf dist/release.tar.gz -C /tmp"))
        assertEquals("unzip apk.zip", shellCardLabel("unzip -P secret -o build/apk.zip -d out/"))
        assertEquals("du kirino/", shellCardLabel("du -sh ~/projects/kirino/"))

        // 2. Search commands & long-regex fallback
        assertEquals("find \"*.kt\"", shellCardLabel("find app/src -name \"*.kt\""))
        assertEquals("find app/", shellCardLabel("find app/ -maxdepth 2 -type f"))
        assertEquals("rg src/", shellCardLabel("rg -n '(foo|bar|baz|qux|quux|corge)' app/src/"))
        assertEquals("rg", shellCardLabel("rg -n '(foo|bar|baz|qux|quux|corge)'"))

        // 3. Script, module & wrapper runners
        assertEquals("pytest test_auth.py", shellCardLabel("python3 -m pytest -q tests/test_auth.py::test_login"))
        assertEquals("python3 -m http.server", shellCardLabel("python3 -m http.server 8000"))
        assertEquals("python3 script.py", shellCardLabel("python3 path/to/script.py --flag"))
        assertEquals("node sync.mjs", shellCardLabel("node path/to/sync.mjs"))
        assertEquals("bash build_all_apks.sh", shellCardLabel("bash scripts/build_all_apks.sh"))
        assertEquals("rish id, dumpsys", shellCardLabel("rish -c 'id && dumpsys battery'"))
        assertEquals("adb shell pm", shellCardLabel("adb shell 'pm list packages'"))
        assertEquals("adb shell getprop", shellCardLabel("adb -s emulator-5554 shell getprop ro.build.version"))
        assertEquals("su whoami", shellCardLabel("su -c 'whoami'"))

        // 4. Build tools, package managers & language CLIs
        assertEquals("gradlew testDebugUnitTest", shellCardLabel("./gradlew :app:testDebugUnitTest --no-daemon"))
        assertEquals("gradlew assembleRelease", shellCardLabel("gradlew assembleRelease"))
        assertEquals("pnpm build", shellCardLabel("pnpm run build"))
        assertEquals("npm dev", shellCardLabel("npm run dev"))
        assertEquals("npx tsc", shellCardLabel("npx tsc --noEmit"))
        assertEquals("pnpm vitest", shellCardLabel("pnpm exec vitest run"))
        assertEquals("uv pytest", shellCardLabel("uv run pytest -q"))
        assertEquals("go mod tidy", shellCardLabel("go mod tidy"))
        assertEquals("make build", shellCardLabel("make -j4 build"))
        assertEquals("cmake --build", shellCardLabel("cmake --build build/"))
        assertEquals("pkg install android-tools", shellCardLabel("pkg install -y android-tools"))
        assertEquals("apt update", shellCardLabel("apt update"))

        // 5. Infra, Git 2-level, Docker, Kubectl, SSH & sanitized curl/wget
        assertEquals("git worktree list", shellCardLabel("git -C /repo worktree list"))
        assertEquals("git submodule update", shellCardLabel("git submodule update --init"))
        assertEquals("git stash pop", shellCardLabel("git stash pop"))
        assertEquals("git remote", shellCardLabel("git remote -v"))
        assertEquals("docker compose up", shellCardLabel("docker compose up -d"))
        assertEquals("kubectl get pods", shellCardLabel("kubectl -n prod get pods -o wide"))
        assertEquals("systemctl restart nginx", shellCardLabel("systemctl restart nginx.service"))
        assertEquals("ssh prod-box", shellCardLabel("ssh -i ~/.ssh/id_ed25519 -p 2222 root@prod-box 'uptime'"))
        assertEquals(
            "curl api.github.com",
            shellCardLabel("curl -sH 'Authorization: Bearer ghp_secret123' -u user:pass 'https://api.github.com/repos/a/b?token=leaked'")
        )
        assertEquals(
            "wget releases.ubuntu.com",
            shellCardLabel("wget --header='X-Api-Key: secret' -q https://user:pw@releases.ubuntu.com/24.04/ubuntu.iso?sig=abc")
        )
        assertEquals(
            "curl api.example.com",
            shellCardLabel("curl --pass mySecret123 https://api.example.com/v1?token=leaked")
        )
        assertEquals(
            "curl api.example.com",
            shellCardLabel("curl --form-string 'secret=value' --proxy-header 'X-Token: secret' https://api.example.com")
        )
        assertEquals(
            "curl api.example.com",
            shellCardLabel("curl -sS --compressed --location https://api.example.com/path")
        )
        assertEquals(
            "wget files.example.com",
            shellCardLabel("wget --ftp-password mySecret123 --proxy-password otherSecret https://files.example.com/a.iso")
        )
        assertEquals(
            "wget files.example.com",
            shellCardLabel("wget --http-password='secret' --post-data 'token=secret' -q https://files.example.com/a.iso")
        )
        assertFalse(shellCardLabel("curl --pass mySecret123 https://api.example.com").contains("mySecret123"))
        assertFalse(shellCardLabel("wget --ftp-password mySecret123 https://files.example.com").contains("mySecret123"))
    }

    @Test
    fun smartShellCardLabelEdgeCases() {
        // Boilerplate-only falls back cleanly, never blank
        assertEquals("cd", shellCardLabel("cd ~/projects"))
        assertEquals("echo", shellCardLabel("echo hi"))
        assertEquals("…", shellCardLabel("   "))

        // Divider/status echoes and boilerplate are skipped when real commands exist
        assertEquals("cargo test", shellCardLabel("set -euo pipefail && echo '=== Test ===' && cargo test && echo OK"))

        // Adjacent duplicate labels deduplicate
        assertEquals("git diff", shellCardLabel("git diff --stat && git diff --check"))

        // Substantive pipe stays as a second command, tail formatting pipe is ignored
        assertEquals("git diff, rg \"TODO\"", shellCardLabel("git diff | rg \"TODO\" | head -n 20"))

        // Wrapper prefixes
        assertEquals("git status", shellCardLabel("FOO=1 timeout 30 /usr/bin/git --no-pager -C /tmp status"))

        // Subshell does not split top-level label
        assertEquals("echo", shellCardLabel("echo $(git rev-parse HEAD; date)"))

        // Long combined label caps cleanly at <= 52 chars while preserving +N
        val longLabel = shellCardLabel(
            "rg -n \"abcdefghijklmnopqrst\" app/ && rg -n \"uvwxyz0123456789abcd\" app/ && git status"
        )
        assertTrue("Expected <= 52 chars, got ${longLabel.length}: $longLabel", longLabel.length <= 52)
        assertTrue("Expected +1 suffix, got: $longLabel", longLabel.endsWith(" +1"))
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

    @Test
    fun mcpAndExecuteLabelsSummarizeWithoutRawBoilerplate() {
        assertEquals(
            "git status",
            shellCardLabel("""cd ~/projects/kirino && echo "HEAD=$(git rev-parse --short HEAD)"; git status --short""")
        )
        assertEquals(
            "kirino · chat_messages",
            mcpCardLabel(ToolCall(name = "execute", toolType = ToolType.MCP, command = """const r = await tools.kirino.chat_messages({ id: "abc" });"""))
        )
        assertEquals(
            "chat_new, chat_prompt +1",
            mcpCardLabel(
                ToolCall(
                    name = "execute",
                    toolType = ToolType.MCP,
                    command = """const id = "1"; await tools.kirino.chat_new({}); await tools.kirino.chat_prompt({}); await tools.kirino.chat_status({});"""
                )
            )
        )
        assertEquals(
            "fetch_content · antigravity.google",
            mcpCardLabel(
                ToolCall(
                    name = "fetch_content",
                    toolType = ToolType.MCP,
                    command = """fetch_content\n{"url":"https://antigravity.google/terms"}"""
                )
            )
        )
    }
}
