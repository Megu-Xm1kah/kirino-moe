# Rust Core Roadmap (`rust/kirino-core`)

Date: 2026-12-19

## Summary

Kirino splits cleanly into three layers:

- **Kotlin + Jetpack Compose (`app/`, ~284k lines):** All UI, navigation, gestures, state flows, and Android framework APIs.
- **Go (`agy_ide_bridge/`, ~65k lines):** Local and remote HTTP/WebSocket daemon, PTY/terminal plumbing, and child-process harness orchestration. Already compiled native code and mostly I/O bound.
- **Rust (`rust/kirino-core/`, single `libkirino_core.so`):** Pure-data CPU and allocation hot paths behind the Android UI (parsing, tokenizing, diffing, and search).

## Status

Last updated 2026-12-19. Every phase has a pure-Rust core in `rust/kirino-core`; each JNI bridge falls back to
Kotlin when `libkirino_core.so` is missing (32-bit phones, host tests).

| Phase | Rust | Status |
| --- | --- | --- |
| 1 Markdown blocks | `markdown.rs`, `wire.rs` | Landed; streaming block reuse in progress |
| 2 Inline + highlighter | `inline.rs`, `highlight.rs` | Landed |
| 3 Trajectories | `trajectory.rs` | Landed |
| 4 Terminal bytes + diff | `tmux.rs`, `diff.rs` | Landed |
| 5 Search ranking | `search.rs` | Landed |
| 6 File scanner/prober | `fs_scan.rs` | Landed |
| 7 VT100 grid | `term_grid.rs` | Landed |
| 8 Git reader | `git.rs` | Landed |
| 9 Checkpoint hashing | `checkpoint.rs` | Landed (`blake3` + LZ4) |
| 10 Secret scrubber | `scrub.rs` | Landed |
| 11 Hybrid recall | `recall.rs` | Landed |
| 12 Image downscaler | `image_shrink.rs` | Landed |

## Live wiring

Last updated 2026-12-19. A caller is **live** only when the production Kotlin path calls its `Native*` bridge and
keeps the Kotlin path as the fallback when the library is missing (32-bit phones, host tests) or a payload is invalid.

| Engine | Caller | State |
| --- | --- | --- |
| `NativeMarkdown` blocks | `MarkdownContent.parseMarkdownBlocks` | Live |
| `NativeMarkdown` inline spans | `MarkdownContent.buildRichAnnotatedString` | Live |
| `NativeSearch` | `ChatHistoryDrawer` chat search (`substringRank`) | Live |
| `NativeFsScan` probe | `FileProbe` | Live |
| `NativeFsScan` listing | `ExplorerSource.PhoneSource.list` (entry metadata) | Live |
| `NativeImageShrink` | `ImageShrinker.decodeSampled` | Live |
| `NativeScrub` | `CrashReportScrubber.scrub`, `Policy.isOutward` / `isRisky` | Live |
| `NativeDiff` | `UnifiedDiffViewer`, `DiffHighlight` | Ready: both only parse and paint an already-computed unified diff, so there is no Kotlin line/word diff to replace |
| `NativeGit` | `GitApiClient` | Ready: it is strictly an HTTP client for `agy_ide_bridge`, not a local `.git` reader |
| `NativeTrajectory`, `NativeHighlight`, `NativeTmux`, `NativeTermGrid`, `NativeCheckpoint`, `NativeRecall` | their domain callers | Ready for their callers |

`NativeFsScan.walk` stays ready too: it skips dependency folders (`.git`, `node_modules`, …) and caps depth at 64,
while `ExplorerSource.PhoneSource.search` must still return exactly what `File.walkTopDown` returns today.

## Architectural rules

1. **One `.so`, many modules:** Keep all native engines in `rust/kirino-core` (`crate-type = ["cdylib", "rlib"]`) with `opt-level = "s"`, `lto = true`, `codegen-units = 1`, and `strip = true`. This avoids duplicating the Rust standard library across multiple native libraries and keeps APK growth around 150 to 300 KB.
2. **Coarse binary wire buffers over direct JNI:** Pass one coarse input (such as a full Markdown string or file buffer) across JNI and return a versioned little-endian `ByteArray`. Avoid JNA/UniFFI to keep zero extra Gradle dependencies, zero R8/ProGuard JNA pitfalls, and minimal JNI boundary overhead.
3. **Mandatory Kotlin fallback:** `app/build.gradle.kts` packages `arm64-v8a` and `armeabi-v7a` on arm64 builds so 32-bit phones can still install server mode, and `x86_64` on `-Pabi=x86_64` builds. `libkirino_core.so` targets `arm64-v8a` and `x86_64`; `System.loadLibrary("kirino_core")` runs inside `runCatching` and falls back cleanly to Kotlin on 32-bit devices, host JVM unit tests, or unexpected native errors.
4. **Never panic across FFI:** Wrap every JNI entry point in `std::panic::catch_unwind` and return `null` on failure so native code can never abort the Android process.
5. **CI and local testing:** Run `cargo test --manifest-path rust/kirino-core/Cargo.toml` locally on the phone or in CI. Cross-compile `libkirino_core.so` for Android on GitHub Actions CI (`build.yml`, `release.yml`) using the Android NDK clang linker, never via local APK builds or `adev`.

## Performance checks before phases 1 and 2

These are proposed experiments. No phone timings have been recorded here yet.

1. Replay the same saved sequence of updates for 10 KB, 100 KB and 1 MB replies. Include small bursts, a long open code fence, a table, late footnotes and tool results. Repeat while scrolling and switching chats. For the editor, type near the top, middle and end of a 10,000 line file.
2. On the same phone and build type, warm up once and repeat each case five times. Compare today's full parse with each change separately. Report median and p95 time (95% of updates finish within it) from update to visible text, missed frames, peak memory and time to display the final reply.
3. Count bytes parsed, bytes copied each way and blocks rebuilt per update. Time input conversion, parsing, result decoding and drawing separately. Record counts and timings only. Keep message text out of logs.
4. Compare every intermediate result with a full parse of the same input. Check final output against Kotlin too. Require identical output and a repeatable improvement in visible latency without worse scrolling or sustained memory growth. Keep the existing path available until these checks pass.

## Prioritized phases

### Phase 1: Block Markdown parser (`src/markdown.rs`, `src/wire.rs`) [Landed; streaming reuse in progress]

- **Target:** `parseMarkdownBlocks`, `resolveFootnotes`, `parseDetailsAt`, `groupAppFiles`, and `parseTable` in `app/src/main/java/ai/antigem/ui/components/MarkdownContent.kt` (4,089 lines, 64 `Regex(` definitions).
- **Current cost:** `ChatFeedCache.parseStreaming` reuses the last result when message ID, text and tool calls match. When text grows it parses the whole reply again. Even when Rust scans borrowed text, `src/lib.rs` converts the input to an owned string and copies the encoded result into an Android byte array.

#### Priority 1. Reuse completed blocks

Keep the last safe restart point per active reply. When text only grows, reuse earlier blocks and parse again starting at the earliest block the new text could change. A table separator can change the preceding paragraph. An open code fence can extend across many updates. Measure that case separately because the unfinished block alone can dominate the cost.

Use a full parse for edits to earlier text, changed tools or thought wrappers, and any uncertain boundary. A late footnote definition can affect earlier references. Test updates split inside delimiters, emoji and line endings. On completion, compare the reused result with a full parse in tests.

#### Priority 2. Transfer only changes if copying remains expensive

Keep the first experiment on the existing full input interface to isolate parsing savings. If copying still matters, send appended text with a chat ID, reply ID and expected revision. Return the first block to replace and the replacement blocks in one versioned response. Apply it only to the matching revision. Discard stale responses and reload the full text on a gap or invalid range.

Bound retained memory across chats. Release state on completion, cancellation and eviction. Restart with a full snapshot after eviction or native failure. Test interleaved chats, duplicate updates, cancellation and reopening a reply. Keep the Kotlin fallback independent of Rust state.

### Phase 2: Inline Markdown spans + IDE syntax highlighter (`src/inline.rs`, `src/highlight.rs`)

- **Targets:**
  - `buildRichAnnotatedString` in `app/src/main/java/ai/antigem/ui/components/MarkdownContent.kt` (called per block by `ChatFeedCache.prewarm`).
  - `CodeSyntaxVisualTransformation` in `app/src/main/java/ai/antigem/ui/ide/CodeSyntaxHighlighter.kt` (currently re-runs `java.util.regex.Pattern` over the entire file on every edit).
- **Priority 3. Recolor affected lines.** Save each line's colors and whether it ends inside a comment or string. Start at the first edited line and continue until the unchanged lines line up again and their starting state matches. Reuse the remaining colors with adjusted positions. Recheck the whole file on a language change or uncertain state.
- **Checks:** Insert and remove multiline comment markers, paste lines, undo and switch tabs. Compare all color ranges against full highlighting. Convert Rust byte positions to Android UTF-16 text positions before applying colors. Include emoji and accented text before a highlighted word to catch shifted ranges.

### Phase 3: Transcript and trajectory parsers (`src/trajectory.rs`)

- **Targets:**
  - `app/src/main/java/ai/antigem/domain/chat/TrajectoryParser.kt` (922 lines; currently builds `org.json.JSONObject`/`JSONArray` trees and compiles `Regex` inside loops).
  - `app/src/main/java/ai/antigem/domain/chat/TrajectoryEngine.kt` (2,332 lines).
  - `ClaudeTranscript.kt` (1,439 lines, 22 regexes), `OpenCodeTranscript.kt` (1,329 lines), `DshTranscript.kt` (1,142 lines).
- **Payoff:** Streaming `serde_json` parsing in Rust avoids huge JVM object graphs when opening or updating multi-megabyte agent sessions.

### Phase 4: Terminal byte-stream parser + diff engine (`src/tmux.rs`, `src/diff.rs`)

- **Targets:**
  - `app/src/main/java/ai/antigem/data/local/TmuxControlParser.kt` (325 lines; decodes octal/hex byte streams per terminal output chunk).
  - `app/src/main/java/ai/antigem/ui/ide/UnifiedDiffViewer.kt` (365 lines) and `app/src/main/java/ai/antigem/ui/components/DiffHighlight.kt` (162 lines).
- **Payoff:** Zero-allocation byte decoding for terminal output and fast Patience/Myers line and word diffs via the `similar` crate.

### Phase 5: Chat history and workspace fuzzy search (`src/search.rs`)

- **Targets:** `app/src/main/java/ai/antigem/ui/drawer/ChatHistoryDrawer.kt` and workspace file search.
- **Payoff:** Sub-millisecond fuzzy and full-text search across thousands of chats and project files using `nucleo-matcher` and `grep-searcher`.

### Phase 6: File manager scanner, prober, and indexer (`src/fs_scan.rs`)

- **Targets:** Directory listing, sorting/filtering, binary/text probing, and tree indexing behind `app/src/main/java/ai/antigem/data/files/` (`FileExplorerApi.kt`, `FileProbe.kt`, `ExplorerSource.kt`) and `agy_ide_bridge/pkg/handlers/fs_explorer.go`.
- **Payoff:** Fast parallel directory walks and metadata/MIME probing (`ignore`, `jwalk`, `grep-searcher`, `nucleo-matcher`) without JVM `File` object churn on huge folders (`node_modules`, `/sdcard`). Keep Compose file UI and Android Storage Access Framework (`AntiGemDocumentsProvider`, `content://` URIs) in Kotlin.

### Phase 7: VT100 terminal emulator core and scrollback grid (`src/term_grid.rs`)

- **Targets:** ANSI/VT100 escape-sequence parsing, screen cell grid, and scrollback ring buffer behind `app/src/main/java/ai/antigem/data/local/LocalTerminalManager.kt`.
- **Payoff:** Parsing terminal output with the `vte` crate (used by Alacritty) into a compact Rust cell grid and compressed scrollback buffer keeps scrolling smooth and cuts scrollback RAM when commands dump 100k+ lines. Keep visible-viewport Canvas/Compose drawing, touch selection, and PTY spawning in Kotlin/Go.

### Phase 8: In-process Git reader (`src/git.rs`)

- **Targets:** `app/src/main/java/ai/antigem/data/daemon/GitApiClient.kt` and `agy_ide_bridge/pkg/git/` (823 lines).
- **Payoff:** Using `gix` (`gitoxide`) reads `.git` status, branches, diffs, and logs directly in-process without Android fork/exec overhead from spawning the `git` CLI.

### Phase 9: Checkpoint hashing and compression (`src/checkpoint.rs`)

- **Targets:** `app/src/main/java/ai/antigem/data/checkpoint/` and `agy_ide_bridge/pkg/checkpoint/` (1,976 lines).
- **Payoff:** `blake3` (ARM64 NEON) hashes workspace files at hundreds of MB/s for deduplicated snapshots, and `zstd` compresses checkpoints faster and smaller than gzip.

### Phase 10: Single-pass secret scrubber and safety policy matcher (`src/scrub.rs`)

- **Targets:** `app/src/main/java/ai/antigem/crash/CrashReportScrubber.kt` (12 regexes) and `app/src/main/java/ai/antigem/data/teams/safety/Policy.kt` (14 regexes).
- **Payoff:** Rust's linear-time DFA regex and `aho-corasick` scan large tool outputs and crash reports in a single pass with zero risk of catastrophic regex backtracking.

### Phase 11: Hybrid local memory and chat recall (`src/recall.rs`)

- **Targets:** `app/src/main/java/ai/antigem/data/memory/` and `app/src/main/java/ai/antigem/ui/drawer/ChatHistoryDrawer.kt`.
- **Payoff:** Local BM25 + ARM64 NEON quantized cosine similarity ranks relevant memories and past turns in under a millisecond with zero network calls.

### Phase 12: SIMD image downscaling (`src/image_shrink.rs`)

- **Targets:** `app/src/main/java/ai/antigem/data/files/ImageShrinker.kt`.
- **Payoff:** `fast_image_resize` shrinks screenshots and multi-image attachments natively with lower peak bitmap memory on the JVM.

## Explicit non-goals (do not rewrite to Rust)

- **Compose UI (`app/src/main/java/ai/antigem/ui/`):** Keep all screens, widgets, dialogs, and animations in Kotlin/Compose.
- **Full `agy_ide_bridge` rewrite:** The largest Go packages (`pkg/dsh`, `pkg/claude`, `pkg/handlers`, `pkg/codex`, `pkg/plugins`, `pkg/opencode`) are I/O-bound HTTP, WebSocket, and subprocess managers. Rewriting 65k lines of working Go to Rust has high regression cost and minimal speed gain.
- **Android framework glue:** `LocalEnvironmentManager.kt`, `ChatMcp.kt`, `JarvisController.kt`, and `AntiGemDocumentsProvider.kt` call Android APIs directly and should stay in Kotlin.
