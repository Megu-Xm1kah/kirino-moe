# Kirino performance audit, 2026-12-20

Read-only performance audit of the Kirino repo by 5 parallel Savant 1.4 workers at max effort, disjoint slices, concrete mechanisms only (main-thread blocking, unbounded buffers, per-token work, leaks, uncached recomputation). Companion to [ARCH-AUDIT-2026-12-20.md](ARCH-AUDIT-2026-12-20.md) and [AUDIT-2026-12-19.md](AUDIT-2026-12-19.md). Full reports live in the worker chats (id per section). Nothing was edited.

## Cross-cutting result

Three themes repeat everywhere: **Main-thread work that belongs on IO** (terminal VT parsing, PTY fork/exec, startup init, markdown parsing), **per-frame or per-token work with no debounce or cache** (page snapshots recorded every frame, Mermaid re-rendered per token, full message rebuilds), and **ongoing work never gated on lifecycle or visibility** (tickers, pollers and 290 collectors running in hidden or backgrounded screens).

## 1. Startup, shell, composition, main thread

Worker P1, chat `ses_d6d633e84ffdqErgETcK1DfmFr`.

- `ui/components/PageOverview.kt:232-243` + `MainActivity.kt:353,579-582,...` - **high** - `pageSnapshotSource` wraps every page in `drawWithContent { layer.record {...} }` whenever the overview is "in use", and `pageOverviewMode` defaults to SWITCHER, so from startup every frame records the full display list and draws it again (2× draw for the visible page); hidden animated pages keep re-recording; one full-screen layer per page held forever (~10 MB each). Record only while the overview is open, or capture on page change. **M**
- `ui/chat/ChatScreen.kt:484-5546` - **high** - permanently composed (hidden by `graphicsLayer`) with 143 `collectAsState` in one body: any emission re-executes the whole body including LazyColumn setup and every child call site, tens of times per second while streaming, even on another page. Split into section composables. **L**
- `ui/chat/ChatSettingsSurface.kt:34-101` (called unconditionally at `ChatScreen.kt:4836`) - **high** - 70 collectors run even when Settings is closed, re-executed by new lambda instances each recomposition; with drawer, IDE, browser, notes and the activity, about **290 flow collectors** are alive from startup. Gate on visibility / drawer open. **S**
- `AntiGemApplication.kt:125-194`, `MainActivity.kt:112-196` - **high** - ~50 init/attach calls on the main thread before the first frame (prefs loads, Keystore decrypt, SecureRandom, JSON parses, WebView flag, service start, WorkManager): reasoned 100-300 ms first-frame delay. Keep theme + language, run the rest after the first frame. **M**
- `ui/chat/ChatViewModel.kt:48-133,2961-3053` - **high** - the ViewModel is built on main: 7 backends, 23 `SharingStarted.Eagerly` flows whose combines run on Main per emission, and every enabled agent `start()`ed synchronously. Start after first frame, make cheap-status flows `WhileSubscribed`, lazy remote backends. **M**
- `MainActivity.kt:199-369`, `ChatScreen.kt:534+`, `ChatSettingsSurface.kt:34-101` - **medium** - ~290 collectors use `collectAsState`, not `collectAsStateWithLifecycle`; consumption and invalidation continue while stopped. **S**
- `ui/notes/NotesScreen.kt:86-89` - **medium** - `NotesRepository.init` on Main (synchronized, parses `notes.json` under the lock) while `MainActivity.kt:141` also starts it on IO. **S**
- `MainActivity.kt:367,441-450,199,331-351` - **medium** - synchronous disk/binder reads inside composition (`BetaUpdates.offNoticeDue`, notification permission, `isInstalled`, eight `get…Sync`), re-run per recreation. **S**
- `ui/browser/BrowserScreen.kt:167-170` + `BrowserSessionManager.kt:461-510`, `ui/ide/IdeScreen.kt:167-177` + `RunConfigManager.kt:60-68` - **medium** - never-opened pages still load prefs/JSON/run configs on Main at startup. Do it on first `isVisible`. **S**
- `ui/chat/ChatScreen.kt:2468-2474`, `ui/drawer/ChatHistoryDrawer.kt:326-449,1883-1889` - **medium** - the drawer content is composed even when closed, with O(n) grouping per conversation change and a `rememberInfiniteTransition` badge invalidating forever.
- `ui/bubble/FloatingChatActivity.kt:63` + `ChatViewModelHolder.kt:29-45` - **medium** - the floating window creates a second process-wide ChatViewModel (another 7 backends, 23 eager flows, agents started) never cleared on close.
- `theme/ThemeManager.kt:48-58`, `i18n/LanguageManager.kt:161-172,358-370,484-509` - **medium (non-English)** - startup parses all custom themes, and for non-English reads the whole binary translation cache and allocates a String per key on main.

**Top 3:** pageSnapshotSource on demand (S-M); stop composing/collecting hidden surfaces and use lifecycle-aware collection (S); move the startup chain after the first frame (M).

## 2. Streaming, markdown, rendering, memory

Worker P2, chat `ses_d6d633e82ffefodUmW2WaF043M`.

Every streamed token goes: backend `toChatMessages()` (rebuild all) → `ChatTails.pick` on Main → `ChatFeedCache.parseStreaming` (full-text scans + tail parse) → `StepGroups.apply` over all rows → recompose tail row → full inline rebuild. Each stage is O(message or history), so a reply of n chars costs O(n²) across the five. Emit cadence differs per backend: AGY per gRPC frame with no delay, fx per chunk, Claude 40 ms, DSH 80 ms.

- `ui/components/MarkdownContent.kt:699` - **high** - `remember(content, toolCalls) { parseMarkdownBlocks(...) }`: every token re-parses the entire message through JNI (full-text copy in, every block decoded into new strings) or the Kotlin regex chain; streaming callers include Teams live lines, summaries and expanded details. Reuse completed blocks at blank-line boundaries like `ChatFeedCache.parseStreaming`, and/or debounce to ~80 ms while streaming. **M**
- `ui/components/MarkdownContent.kt:1091-1095` - **high** - an open Mermaid fence is emitted while still streaming (no completion gate), so every token reloads `mermaid.js` in a WebView and re-renders the diagram (tens-hundreds of ms each, queued). Emit only when the fence closed, or debounce 300 ms. **S**
- `data/agent/fx/FxTranscript.kt:258-270` - **high** - `toChatMessages` rebuilds every entry and copies the whole chat text plus every tool/attachment list per chunk with no coalescing: O(n²) for a 100 KB reply. Per-entry cached `ChatMessage` invalidated by a version counter, or coalesce publishes at 40 ms. **M**
- `data/agent/dsh/DshTranscript.kt:406-451` - **high** - two full passes over all events, six HashMaps plus an IdentityHashMap allocated per update, at 12.5 Hz even when one event changed. Memoize the segment list per event seq and restart from the last change. **L**
- `ui/chat/ChatTails.kt:233-248` - **medium-high** - `merged()` maps the whole message list per update once `subst` is set, and `subst` is only cleared on chat change; `pick` runs on Main per token. Clear `subst` after one apply. **S**
- `ui/components/MarkdownContent.kt:2705-2713,2525-2577` - **medium** - inline formatting rebuilt from scratch per change; the 8 MB LRU is keyed by exact text so every intermediate streaming version is a miss that is inserted, evicting final ones. Don't cache growing text; append only the suffix. **M**
- `domain/chat/TrajectoryEngine.kt:948-1045` - **medium** - each frame rebuilds all turns (`toSortedMap` twice, token usage over all steps, filter+sort, full mapping) under `engineLock`, when only the running step changed. Dirty-step set and per-turn rebuild. **M**
- `data/agent/CloudSnapshotCache.kt:91-100` - **medium** - every `put` walks all messages counting chars (incl. base64), deep-compares, and `trim()` rescans per eviction (O(entries²)); called per emit. Running totals and identity compare. **S**
- `data/agent/claude/ClaudeTranscript.kt:897-957` - **medium** - the streaming turn rebuilds whole strings per emit (40 ms): cache joined content by part version.
- `data/agent/opencode/OpenCodeTranscript.kt:1223-1226` (also Codex 686, 919, DSH 906-908) - **medium-low** - `substringAfter(";base64,")` copies the full payload per emit for a streaming image. Store offsets or decode once into InlineMediaStore.
- `ui/components/MarkdownContent.kt:3519-3526` - **medium on fallback devices** - no incremental path in the Kotlin fallback: full line list plus per-line regex per token. Move blank-line prefix reuse into the fallback and gate regexes on cheap prefix checks. **M**
- `ui/components/PageOverview.kt:175-184` - **medium-low** - `capture()` makes a full-screen bitmap on Main with overlapping uncancelled captures; keep one in-flight capture.
- Cross-slice context: `ChatFeedCache.kt:387-397` re-scans the full text per token (`containsAppBlock` per line, footnote regex), and `ChatScreen.kt:1817-1819` re-runs `StepGroups.apply` over all rows on Main per token.

**Top 3:** debounce Mermaid (S); cache Fx entry messages or coalesce publishes (M); incremental parse reuse and no text-cache insertion while streaming (M).

## 3. Terminal, files, local runtime, native bridges

Worker P3, chat `ses_d6d633e7cffe4MI9Qv2EHCocrY`.

- `data/local/LocalTerminalManager.kt:336-359` - **high** - SSH PTY output is parsed by the VT emulator on `Dispatchers.Main` for every 4 KB chunk, plus an uncoalesced `tv.post { invalidate() }` per batch: Main saturated during `cat bigfile`/build logs, input and scrolling jank, ANR risk. Drain on a single-threaded dispatcher, coalesce the invalidate. **M**
- `data/local/LocalTerminalManager.kt:317-324,382-396` - **high** - `pendingOutput` and `earlyOutputBuffer` are unbounded `ByteArrayOutputStream`s; each drain copies via `toByteArray()` then resets. Heap spike/OOM when production outpaces Main. Cap (keep last 1 MB), reuse the array. **S**
- `data/local/LocalTerminalManager.kt:1316,1343,1395,1552-1569` + `LocalServerManager.kt:509-519,587-597` - **high** - `LocalPtySession` is constructed on Main: wrapper/glibc setup, possibly decompressing the whole bridge, then fork/exec. 10 ms-1 s+ Main block per tab or server start. Construct on IO, publish on Main. **S**
- `data/local/LocalTerminalBridge.kt:121-126,191-210,218-251` - **high** - every MCP terminal call on Main materializes the whole transcript (up to 20k lines), regexes it and splits lines (even just to count them for `sendCommand`): 1-2 MB + regex per call. Copy the tail under lock, process on IO, keep a running count. **S**
- `data/local/LocalEnvironmentManager.kt:2867-2876,2940-2949` - **medium** - one Main round trip per stdout line during installs, and the whole log kept in an unbounded StringBuilder. Channel + 100 ms flush + cap. **S**
- `data/local/LocalEnvironmentManager.kt:770-777` (with 934, 1778, 1832, 1835) - **medium** - `calculateDirectorySize` follows symlinks with no cycle guard over `prefix` and `home` (whose `storage/shared` is all of the SD card), called twice back-to-back at install end. NOFOLLOW walk, compute once. **S**
- `data/files/ExplorerSource.kt:100-115` (used at 135) - **medium** - per entry a realpath plus a second full readdir for `childCount`: 500 subfolders = 500 extra readdirs. Take from the native listing; count lazily. **M**
- `data/local/TmuxControlParser.kt:62-79,146-148` + `rust/kirino-core/src/tmux.rs:56-61` - **medium** - byte-by-byte append into a synchronized stream, then two JNI calls with copies per `%output` line. Scan in place and fuse decode+strip into one native call. **M**
- `data/nativecore/NativeMarkdown.kt:74-82` (caller `MarkdownContent.kt:699-707`) - **medium** - whole message re-parsed through JNI per token (cap 4M chars): O(n²) per streamed message. Parse only the trailing unstable block or throttle. **M**
- `data/files/AntiGemDocumentsProvider.kt:367` vs 336,900-913 - **medium** - chroot listing bypasses its own 5 s cache (`cached = false`) and `queryDocument` scans the list linearly: one HTTP round trip per picker refresh. **S**
- Low: hex+command+log string per keystroke (`LocalTerminalManager.kt:782-807`); whole-file JNI copy per edit in highlight (`NativeHighlight.kt:73-91`); two Calendars + SimpleDateFormat per row (`ExplorerComponents.kt:62-75`); JSON-serialized recall corpus (`NativeRecall.kt:41-57`); chrootctl asset re-read per `su` (`ChrootManager.kt:270-288`); full dpkg `.list` repair at every install end (`LocalEnvironmentManager.kt:1969-1982`).

**Top 3:** SSH drain off Main with coalesced invalidate (M); cap the output buffers (S); construct `LocalPtySession` on IO (S).

## 4. Network, transport, bridge, Go daemon

Worker P4, chat `ses_d6d633e84ffednlvrb51JOx8kS`.

- `agy_ide_bridge/pkg/codex/handlers.go:274` and `pkg/dsh/handlers.go:741` - **high** - once the 20k-event / 48 MB buffer is full, every event copies the whole remaining slice (~480 KB) and allocates a new array: ~48 MB/s memcpy plus garbage at 100 events/s, even with no subscriber. Ring buffer or trim at 25% slack. **S-M**
- `agy_ide_bridge/pkg/ws/hub.go:71` - **high** - `Broadcast` writes synchronously per client under its mutex with a 10 s deadline and no per-client queue, so one non-reading client stalls the attention feed for everyone up to 10 s per message. Per-client buffered channel + writer goroutine, drop on overflow. **M**
- `data/agent/dsh/DshBridgeClient.kt:861` (Codex:239, Claude:372) - **high memory risk** - `Channel.UNLIMITED` of fully parsed `JsonObject`s on the event flows, retained until a slower consumer handles them: monotonic heap growth on long turns. Bounded buffer with resync from `since` on overflow. **M**
- `data/remote/core/AgyOkHttpClient.kt:79-102` - **medium-high** - the interceptor does blocking `resolveCsrfToken()` per request; with no token, each call does its own status HTTP round trip and `runBlocking { awaitToken(10 s) }` with no single-flight: N parallel RPCs at launch = N GETs and N parked threads. One shared `Deferred`. **M**
- `data/remote/core/hubws/WebSocketGrpcClient.kt:232` - **medium** - full `HubProtoJson` → `ProtoAdapter` decode on the WebSocket reader thread blocks every other multiplexed call while a 30 MB frame decodes, with 3-4× peak memory; `HubWebSocket.kt:240` scans the payload once more before the call decodes it. Decode on a per-call dispatcher, locate the payload end once. **M**
- `agy_ide_bridge/cmd/dsh-bridge/mcp_relay.go:364` - **medium** - every phone frame unmarshalled twice (one-field probe, then the full struct; the probe still scans a 16 MiB body_b64). Decode once. **S**
- `agy_ide_bridge/pkg/codex/manager.go:757` and `pkg/dsh/manager.go:824` - **medium** - `[]byte(strings.TrimSpace(string(line)))` copies each line twice per JSON-RPC event: `bytes.TrimSpace`. **S**
- `agy_ide_bridge/pkg/hub/webproxy.go:652` - **medium** - `relaySocket` writes without a write deadline: a frozen browser tab or idle hub leaks both goroutines and sockets forever. Set a deadline per write. **S**
- `data/remote/AndroidLocalBridgeServer.kt:959` - **medium** - the tool-list cache stores a JSON string re-parsed and linearly scanned per `tools/list`/`tools/call`; the body is parsed twice (`:448`, `:874`); `readHead` copies headers per newline. Cache a parsed list plus a name index. **S-M**
- `data/remote/AgyBridgeService.kt:291` - **medium** - `activeWebSocket` is one shared field overwritten by every stream and nulled by older flows' `awaitClose`, so `abort()` can miss or hit the wrong socket; streaming uses a 64-slot buffer with unchecked `trySend` (silent delta loss). Per-flow socket, suspend send. **S-M**
- `data/agent/dsh/DshMcpRelayClient.kt:289` - **medium** - `Channel.UNLIMITED` plus a `launch` per frame: unbounded concurrency and retention. Semaphore(4-8) and a bounded channel. **S**
- `data/remote/core/AgyOkHttpClient.kt:17` - **medium** - protocol and ping config read once from the hub URL and kept after a hub switch until process restart.
- Low-medium: hub monitor probes every 1 s even while stopped (`pkg/hub/manager.go:503`); terminal scrollback copies 384 KB per 128 KB once at the 512 KB cap with a timer allocated per frame (`pkg/term/term.go:151,86,99`); `Thread.getAllStackTraces()` every 500 ms in diagnostics (`AntiGemLiveDiagnostics.kt:47`); SSH `exec` busy-polls at 40 ms per chunk (`RemoteServerManager.kt:290`).

**Top 3:** codex/dsh event buffer trim (S-M); WS broadcast fan-out (M); bounded Kotlin event buffers with resync (M).

## 5. Lifecycles, refreshes, timers, background work

Worker P5, chat `ses_d6d633e80ffegU43Mzz8xw1moo`. Whole-app lens.

- `ui/chat/ChatScreen.kt:772-782` - **high** - `FLAG_KEEP_SCREEN_ON` is tied to "any generation or task active", not to visibility: the display never times out for the whole agent turn even in the IDE or terminal. Set it only when the chat page is front (or the user's keep-awake setting says so). **S**
- `ui/components/AgentWorkingSpinner.kt:139-159` - **high** - `while(true) { delay(...) }` with no `repeatOnLifecycle`: 8 glyph writes/s, a 25 writes/s decode burst after every verb change, 2 writes/s of waiting dots, each scheduling a frame, while hidden and backgrounded. Wrap in `repeatOnLifecycle(STARTED)` like `StepGroupPill.kt:201` already does. **S**
- `MainActivity.kt:568-587` + `ui/chat/ChatScreen.kt:678-681` - **high** - alpha 0 does not stop composition, layout or draw: every paced feed emission re-executes the 5,000-line composable including the feed rebuild, even on another page or in the background; 124 `collectAsState` vs 1 lifecycle-aware app-wide means no `WhileSubscribed` upstream ever stops. Compose the chat UI only when shown, use lifecycle-aware collection. **L**
- `data/remote/AgyBridgeService.kt:164-170` - **medium** - local bridge WebSocket pings every 1 s (remote 15 s), monitored for the app's life: 86,400 round trips/day. Use 15-25 s. **S**
- `ui/settings/AdbConnectScreen.kt:107-119` - **medium** - 1.5 s poll without lifecycle gate; every 4th tick runs `adb version`, `adb start-server`, `adb devices` with no in-flight guard. **S**
- `ui/settings/AndroidDevScreen.kt:56-67` - **medium-low** - 2 s loop doing dozens of file stats and JSON reads, no lifecycle gate. **S**
- `ui/claude/ClaudeChatControls.kt:147-154` - **medium-low** - 30 s ticker recomposing the strip for the app's life in the persistent chat. **S**
- `ui/components/MessageBubble.kt:1039-1073` - **low-medium** - waiting phrase (3.5 s) and dots (500 ms) not gated. **S**
- `ui/settings/SettingsDialog.kt:1853-1865` - **low-medium** - 2 s Termux API poll (3 IO checks), keyed on a value never read, no lifecycle gate. **S**
- `ui/local/LocalModelsPage.kt:118-124` - **low-medium** - 1/6 s runtime query loop, restarted by every action. **S**
- `ui/browser/BrowserScreen.kt:227-258` - **low-medium** - resumes every tab's timers unconditionally (`isVisible` unused) and never pauses them on leave: background tabs keep JS timers, video and media. **M**
- `ui/pc/ConnectPcScreen.kt:47-58` - **low** - 10 s TCP probe per paired PC (up to 1.2 s each, sequential), in the background too. **S**
- `ui/settings/X11DesktopScreen.kt:60-67` - **low** - 1.5 s refresh scanning `/proc` and querying the package manager, pauses on app background but not page hidden. **S**
- `ui/privatespace/SpaceItemsUi.kt:613-620` - **low** - TOTP 1 s ticker not gated. **S**
- `ui/components/ChatAudioPlayer.kt:214-226` - **low** - 80 ms progress ticker while audio plays, continues backgrounded. **S**
- `data/remote/core/hubws/HubWebSocket.kt:208-210` - **low** - a dedicated daemon thread for dial scheduling kept for the app's life; scheduled tasks not cancelled on close. **S**
- `data/teams/TeamCore.kt:99-104` - **low** - 60 s forever loop from process start even with no teams. **S**

Checked and correctly gated already: `StepGroupPill.kt:201-208`, `IdeScreen.kt:285-294`, `GitSourceControlView.kt:134-145`, `CloudDesktopViewer.kt:118-136`, `X11DesktopScreen.kt:60-67` (partially).

**Top 3:** scope KEEP_SCREEN_ON to the visible chat (S); gate the spinner/dots tickers on `repeatOnLifecycle(STARTED)` (S); stop composing the heavy chat UI when another page is in front (L).
