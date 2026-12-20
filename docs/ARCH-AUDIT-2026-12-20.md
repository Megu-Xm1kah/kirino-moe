# Kirino architecture audit, 2026-12-20

Read-only audit of the Kirino repo by 5 parallel Savant 1.4 workers at max effort, each on a disjoint slice, judged on structure (boundaries, layering, cohesion, coupling, state ownership, duplication), not on defects. The defect/risk audit is [AUDIT-2026-12-19.md](AUDIT-2026-12-19.md). This page compiles the reports; the full text of each lives in its worker chat (id per section). Nothing was edited.

## Cross-cutting result

The same disease in every slice: **no single owner for a concept**, so identity, policy and lifecycle are re-derived in 3 to 8 places. God objects absorb whole layers (MainActivity, ChatViewModel, ChatScreen, SettingsDialog, AuthPreferences, JarvisController, AndroidLocalBridgeServer, LocalEnvironmentManager), and `data` imports `ui` while `ui` imports `data`.

| Slice | Worst god object | Most duplicated concept | First refactor |
|---|---|---|---|
| Shell | MainActivity / ChatViewModel / ChatScreen | page mapping ×6, two back stacks | Settings as a normal destination, one `AppPage`/`PageStack`, delete nav3 |
| Backends | AgyChatBackend / ChatMcp | history+queue+publish ×4-5, approval types ×6 | one `ChatRegistry` owning "backend for chat X" |
| Runtime | LocalEnvironmentManager / ChrootManager | 7 partial runtime stores, file verbs ×4, terminal transports ×3 | one runtime coordinator interface |
| Transport | AgyBridgeService / AndroidLocalBridgeServer | MCP policy ×5-8, CDP codecs ×3, Go route tables ×2 | one `KirinoMcpServer` registry |
| Teams/prefs | AuthPreferences / JarvisController / TeamCore | member-turn pipeline ×3, Keystore impls ×4 | one `MemberTurn` primitive |

## 1. Shell, navigation, composition

Worker A1, chat `ses_d6d84fd4effeVO0qrnglBIXCAe`.

`MainActivity` is the real app shell: it owns `AppViewMode` (declared in the activity file), a hand-rolled previous/current page pair, nine persistent page layers hidden with `graphicsLayer`, ~15 overlay hosts, the startup-notice queue and every intent entry point. Settings is not a screen but a 10,224-line dialog hosted inside `ChatScreen` with its own back stack and a callback "window" bridging to the Activity. `ChatViewModel` is a process-wide god object held through a manual `ViewModelStore`.

- `MainActivity.kt:33-47,112-180,198-1283,1321-1429` - **high** - router, page host, overlay stack, focus coordinator, touch interceptor, service locator, intent dispatcher and startup scheduler in one file; 188 fully-qualified `ai.antigem.` references. Extract `AppShell`, `AppNavigator`, `IntentRouter`; move `AppViewMode` out. **L**
- `MainActivity.kt:238,258-317,958-968` + `PageOverview.kt:278-290` + `FloatingSwitcherWidget.kt:212-218,453-471` + `HomeLinks.kt:34-42` + `FloatingChatActivity.kt:184` - **high** - one page concept re-mapped in six tables, two back stacks (`previousViewMode` with 42 assignments plus `switcherBackTarget`), page state not saved across process death while the nested Settings stack is. One `AppPage` type and one saveable `PageStack`; delete the unused nav3 scaffolding (`Navigation.kt:8-14`, `ui/main/MainScreen.kt:16-56`). **M**
- `ui/settings/SettingsDialog.kt:119-204,245-399,403-439,775-1200` - **high** - 10,224 lines holding the 53-entry enum, router, back stack, search state and eight complete screens, with 146 parameters wired one by one from `ChatSettingsSurface.kt:19-272`. Split pages into files, replace the 146 args with a `SettingsDeps` object (the pattern `ClaudeSettingsDeps` already proves), move the stack to a `SettingsNavigator`. **L**
- `ui/chat/ChatViewModel.kt:48-3448` - **high** - 3,464 lines, 180 public vals, 217 functions, eight agent backends plus every manager and hundreds of forwarded flows; an app singleton wearing a ViewModel hat. Per-area facades, nav requests to a singleton, VM for chat state only. **L**
- `ui/chat/ChatScreen.kt:484-5545` - **high** - one composable of ~5,060 lines with 154 `remember`, 143 `collectAsState`, 72 `LaunchedEffect`, embedding the drawer tree, artifacts drawer and Settings surface. Extract regions with narrow state holders. **L**
- `MainActivity.kt:568-932` - **medium** - nine page layers repeating the same modifier chain with inconsistent keep-alive (`hasEverOpened*` for some, always composed for IDE/Browser/Notes). One `PersistentPage` wrapper and one lazy-compose policy. **S/M**
- `ui/bubble/FloatingChatActivity.kt:112-128,166-208,308-398` - **medium** - the floating shell reimplements the main shell (theme resolution, `AppViewMode` mini-stack, back channels), already diverging.
- `MainActivity.kt:239-256,306-317,564` + `SettingsDialog.kt:512,597-600` + `SettingsWindow.kt:42-70` + `ChatScreen.kt:805,4836` - **medium** - one feature's control spread over four layers, with the leave guard wired backwards through `PageChangeState.confirmChange`.
- `data/jarvis/JarvisController.kt:289`, `data/teams/TeamCore.kt:77`, `data/agent/ChatCompletionMonitor.kt:52`, `data/attention/AgentNotifier.kt:213`, `data/memory/MemorySync.kt:52` (attached at `MainActivity.kt:147-152`) - **medium** - data-layer singletons take the UI `ChatViewModel` as dependency. A small port interface would restore the direction.
- `AuthPreferences.kt` (1,750 lines, 155 accessors) + `MainActivity.kt:319-360` + `ChatViewModel.kt:2563-2611` - **medium** - every shell preference plumbed three hops and exposed twice (sync getter + flow).
- `AntiGemApplication.kt:125-194` + `MainActivity.kt:116-180` - **medium** - ~40 ordered `Singleton.init` / `attach` calls split across Application and Activity with implicit ordering.

**First refactor:** make Settings a normal destination with its own navigator and leave guard, backed by one saveable `PageStack`; the nav3 scaffolding goes in the same pass. It is the trunk that removes two activities' worth of duplicated navigation without touching the 10k-line dialog or the chat feed.

## 2. Agent backends and chat domain

Worker A2, chat `ses_d6d84fd51ffe6zjUW59Vkagi2d`.

`data/agent` is the chat-backend layer: a 65-line `AgentChatBackend` contract implemented 8 times (AGY hub + AGY Box, Claude, Codex, OpenCode, DSH, fx, Local), each owning bridge client, transcript converter, models, queue, approvals and history. `domain/chat` holds AGY's 2,332-line `TrajectoryEngine` beside generic helpers. `ChatViewModel` is the composition root: 11 backend instances, per-agent branches, one shared store.

- `data/agent/AgentChatBackend.kt:10-65` - **high** - half a contract: 8 implementations intersect on 30+ members absent from the interface (`availableModels`, `queuedMessages`, `approveTool`, `detach`, `start`, ...). Consumers hold concrete types: `ChatViewModel.kt:53-198` has 37 `routedFlow` pairs, 12 seven-way `byAgent` merges, 117 `.detach()` calls; `ChatMcp.kt` adds 101 `AgentKind` references. Promote the common control surface into the contract. **L**
- `data/agent/codex/CodexChatBackend.kt:268-300` vs `opencode/OpenCodeChatBackend.kt:203-230` - **high** - near-verbatim history-window machinery (4 more `olderNotLoaded` copies, 6 `trimToNewest`), `publishConversations` copied 4 times, queue machinery reimplemented 5 times with different owners. Shared `HistoryWindow`, `ConversationListPublisher`, `ChatQueue`. **L**
- `ui/chat/ChatViewModel.kt:43` - **high** - the UI class `PendingToolApproval` is the approval currency of data-layer AGY, while every other harness invents its own (`CodexPending`, `DshPending`, `FxPermissionOption`, `ClaudeTranscript.PendingPermission`, `OpenCodeTranscript.Permission`); the screen surfaces only AGY's and actions are a seven-way if-chain. One domain `PendingInteraction` on the contract. **M**
- `ui/chat/ChatViewModel.kt:53-198`, `data/jarvis/JarvisDriver.kt:74-149`, `JarvisTasks.kt:142-161`, `data/chat/ChatMcp.kt:2527-2545` - **high** - no component owns "the live backend for chat X": the screen keeps 11 instances, Jarvis keeps its own per-agent maps, ChatMcp stitches with `?:` chains, and chat-id changes are echoed to every store by hand (`deleteConversation:1183` fans out to eight subsystems). One `ChatRegistry` emitting remap/delete events. **L**
- `domain/chat/TrajectoryParser.kt:4`, `domain/model/ChatTurnModels.kt:3`, `data/agent/agy/AgyChatBackend.kt:38`, `codex/CodexChatBackend.kt:1298` - **high** - layering inverted both ways and cyclic: domain imports `data/nativecore` and `data/remote/dto`; data/agent imports `ui/chat` types; Codex → ChatMcp → ChatViewModel → Codex. **M**
- `data/agent/agy/AgyChatBackend.kt:46-82` - **high** - one 3,583-line class owning hub RPC, trajectory engine, speech, auth, models/quotas, MCP/plugins/security managers, cloud preview and sync (6.4k lines with helpers plus 3.3k trajectory). **M-L**
- `data/chat/ChatMcp.kt:62-88,1388-1560,1926-1948` - **high** - 2,960-line god object mixing schema, parsing, policy, spawning, aliasing and callback loops, holding 12+ process-wide maps, depending on ChatViewModel through a global holder, untested. **M**
- `data/agent/opencode/OpenCodeTranscript.kt:27-34` - **medium** - generic JSON helpers imported by Codex, DSH, fx and remote AGY: move to `data/agent/Json.kt`. **S**
- `domain/chat/TrajectoryEngine.kt:47,183-240,1319-1353` - **medium** - an AGY-hub-specific renderer in `domain/chat`, with a preview→full-step path through a global handler. **M**
- `data/agent/CloudSnapshotCache.kt:58-107`, `ui/chat/ChatTails.kt:33` - **medium** - four independent message caches with their own keys, eviction and invalidation. **L**
- `data/agent/AgentChatBackend.kt:15` - **medium** - "is the chat working" has three answers (`isStreaming`, `isCurrentChatActivelyRunning`, `Conversation.isRunning/notFullyIdle`); alerts, dots, drains and trim guards each read a different one. One `ChatActivity` state. **S-M**

**First refactor:** one `ChatRegistry` (chat id → backend + metadata) emitting remap/delete events the stores subscribe to; it removes the 117 detach calls and the manual fan-out, and gives the activity state one home.

## 3. Local runtime, terminal, files, native core

Worker A3, chat `ses_d6d84fd65ffeBQR2YJqegnm8PJ`.

The phone-side Linux runtime: a Termux rootfs in `filesDir/usr` + `home`, a rooted Ubuntu chroot outside the sandbox under `/data/local/antigem`, the PTY/tmux terminal stack, three file-access surfaces and the JNI Rust core. It is the bottom of the graph (29 files call `ChrootManager` directly) yet depends upward on `AuthPreferences`, the Go bridge and Android intents; `data/local` ↔ `data/local/chroot` ↔ `data/files` form a package cycle.

- `AuthPreferences.kt:150,898` + `ChrootManager.kt:37-44,83-111` - **high** - the runtime has no owner, only seven partial state stores (files, `environment_type`, chroot prefs, root-side registry, per-rootfs manifest, local-server prefs, terminal prefs). `LocalEnvironmentManager.isInstalled` and `ChrootManager.isActive` already answer differently; `localToolsVersion` is written but never read. One runtime record and one coordinator. **L**
- `LocalEnvironmentManager.kt:897-1867` - **high** - one ~970-line install/upgrade/restore pipeline for four archive formats, with the storage budget computed twice by different formulas, `usr/` deleted in place before unpacking, and progress hand-threaded through every branch. Staged pipeline with a staging dir and swap on success. **L**
- `ExplorerSource.kt:50-328` + `AntiGemDocumentsProvider.kt:685-1037` + `FileExplorerApi.kt:89-610` - **high** - the same 14 file verbs implemented four times over three transports (bridge and cloud clients are near-identical; the SAF provider re-does local ops and has its own HTTP client). One `FsClient`, extend `ExplorerSource` with open/read/write, provider keeps only SAF ids and thumbnails. **M-L**
- `LocalTerminalManager.kt:75-1213` - **high** - one 1,100-line class carries three terminal transports (local PTY, SSH tmux, chroot `su`) plus the tmux protocol stack and remote window probing. A `TerminalTransport` interface with three implementations. **L**
- `LocalServerManager.kt:472-484` + `LocalTerminalManager.kt:154,221-225` - **medium** - environment mutation as `ensure*` side effects in unrelated components (eight ensures per server start, five per terminal session, more in OpenCode and Settings). One idempotent `EnvironmentMaintenance.reconcile()`. **M**
- `ChrootManager.kt:36-938` - **medium** - 938-line god object spanning registry, root exec, SAF backup and UI task state. Split `ChrootExec`, `ChrootRegistry`, `ChrootBackup`. **M**
- `chrootctl.sh:14` + `ChrootManager.kt:259,597-608` - **medium** - an unversioned ad-hoc text protocol between Kotlin and root shell (`CTL_VERSION` exists but is never checked). **S-M**
- `ChrootScripts.kt:18,90` + `TermuxRelocation.kt:378,471` + `scripts/*.sh` - **medium** - shell logic in three homes, ~200 lines of bash inside Kotlin strings, hardcoded `ai.antigem` paths while the package is `kirino.moe`, duplicated agent tables. **M**
- `rust/kirino-core/src/lib.rs:121,128,663` + `NativeHighlight.kt:32` - **medium** - the Kotlin/Rust contract is hand-mirrored across 14 Kotlin files; `NativeRecall`, `NativeTermGrid`, `NativeGit`, `NativeCheckpoint` have zero production callers (~2.2k Rust lines).
- `app/build.gradle.kts:519-539` + `LocalServerManager.kt:118,147-151` - **low-medium** - the bundled-script list exists twice with two competing refresh mechanisms.

**First refactor:** one runtime coordinator interface (`install/start/stop/backup/restore/status`) that Termux and chroot both implement; `AuthPreferences` keeps only the user's choice and `GlobalContext.RunPlace` becomes a view of it.

## 4. Transport, MCP, browser, mini apps, Go bridge

Worker A4, chat `ses_d6d84fd54ffeutDIZVCQALLwhN`.

The IPC/MCP backbone: one Kotlin loopback HTTP server fronting 14 in-app MCP servers plus 4 per-harness "Kirino Ultra Max" profiles, and the Go daemon on the other side of the same boundary. Browser/CDP is WebView tabs → `WebViewCdp` → `BrowserMcp` plus a token-guarded DevTools endpoint. Mini apps talk to one native dispatcher over an origin-locked bridge. The app and the daemon are mutual HTTP clients; no single component owns connection state or MCP config.

- `data/remote/AndroidLocalBridgeServer.kt:28` - **high** - the MCP taxonomy has no owner: 14-entry enum + 4 profiles, identity re-dispatched by three `if` chains (`:872`, `:994`, `:1076`), a route `when` (`:348`), a duplicated path list (`:394`), and policy re-listed in `KirinoMcpAccess.kt:83,98`, `MiniAppMcpAccess.kt:22,45`, `McpManagerMcp.kt:837` and four UI preset lists. Adding one tool touches 8-10 files; `annotate()` is applied by 5 of 13 servers. One `KirinoMcpServer` interface + registry. **M**
- `data/remote/AgyBridgeService.kt:110` - **high** - 1,581-line object that is OkHttp owner, connection/auth state owner, AGY REST facade and streaming chat client at once; connection state scattered across five places; `core/AgyOkHttpClient.kt:16` reads hub URL/TLS once and goes stale after a PC switch. **L**
- `ui/browser/mcp/CdpBrowserMux.kt:41` - **high** - three hand-written WebSocket codecs and two page-relay paths, each separately intercepting screenshots; `BrowserSessionManager.kt:274` (2,219 lines) owns WebView creation, JS automation and touch injection while `BrowserMcp` drives the same page over CDP. One CDP core. **M-L**
- `data/remote/AndroidLocalBridgeServer.kt:171` - **high** - god class: hand-rolled HTTP parsing, auth, routing, JSON-RPC, inline terminal schemas and implementation, browser REST, terminal REST; imports `ui/browser` and manipulates WebViews. Split transport / protocol / per-server handlers / REST. **M**
- `agy_ide_bridge/main.go:171` - **high** - the Go HTTP API is assembled twice (~110 `mux.Handle` lines in `main()` here, another table in `cmd/dsh-bridge/main.go:1013-1134`) and auth is implemented twice with different policy. One route-table builder and one auth middleware. **M**
- `agy_ide_bridge/cmd/dsh-bridge/mcp_relay.go:416` - **medium-high** - the relay frame schema, path normalization and allowlist are duplicated by hand in Go and Kotlin (`DshMcpRelayClient.kt:57-95`); add shared test vectors. **S-M**
- `agy_ide_bridge/pkg/providers/registry.go:1` - **medium-high** - provider/model config in five systems: the unified registry plus per-harness providers (Codex 1,621, Claude 881, OpenCode 780, DSH 563) and Kotlin clients; ~3,800 Go lines for one concept. **L**
- `data/remote/RemoteServerManager.kt:43` - **medium** - SSH transport, tunnel policy, bridge install, supervision, token files and connectivity in one object (64 external references).
- `ui/miniapps/MiniAppPage.kt:477` - **medium** - ~70-branch `when` native API inside a WebView UI class; a registry in the data layer would leave the page only validating origin.
- `data/remote/core/hubws/HubProtoSchema.kt:1` - **medium** - ~900 lines hand-mirroring the hub's proto3 JSON pinned to `agy 1.5.20` with no contract test.
- `agy_ide_bridge/pkg/handlers/handlers.go:66` - **medium** - residual god package (conversations, projects, fs, upload, MCP config, login, installer in 2,382 lines).
- `agy_ide_bridge/cmd/dsh-bridge/main.go:1013` - **medium** - telescoping constructors and constants copied from `pkg/cloudmcp` with "must stay in sync".

**First refactor:** a per-server registry (name, route, `tools()`, `call()`, policy flags) that the bridge, the picker, mini-app policy and `mcp_mcp` all read; the bridge becomes pure transport and the same cleanup follows on the Go side.

## 5. Teams, Jarvis, preferences, build

Worker A5, chat `ses_d6d84fd5effeC7oYXh3rJVnTqT`.

Teams (~8.8k lines + 2.5k UI) is a headless multi-agent runtime over `teams.db` (17 tables). Jarvis (~5.2k) is the voice/command layer: one 2,776-line controller plus satellites; `ui/jarvis/` is empty. One 1,750-line `AuthPreferences` holds every setting (89 DataStore keys, mirrored to SharedPreferences) plus the Keystore helper. Cloud Desktop owns both InstaBox transport and its screens; the DSH settings UI talks straight to the live backend. The build is one 1,257-line `app/build.gradle.kts` with six task classes and its own JSON parser.

- `data/teams/TeamCore.kt:39`, `engine/EngineRunner.kt:22`, `health/MemberHealth.kt:6`, `data/jarvis/JarvisController.kt:33` - **high** - the data layer imports `ui.chat.ChatViewModel`, which calls back into both. A narrow `ChatHost` interface injected into Teams/Jarvis. **M**
- `data/teams/TeamCore.kt:33` - **high** - a singleton as the app graph: `lateinit app/vm`, one global scope, 15 mutable caches, `attach()` starting every subsystem plus an infinite 60 s loop; 13 objects reach it via `private val c get() = TeamCore`, 212 references in 31 files. A `TeamsRuntime(...)` injected once. **L**
- `TeamTurns.kt:35-115`, `chats/ChatTurns.kt:72-145`, `tasks/TaskTurns.kt:33-170` - **high** - the member-turn pipeline exists three times (health → fresh-chat → session → setup hash → persona → run → afterTurn), and the phase tests cover only pure helpers. One `MemberTurn` with place-specific prompt builders. **M**
- `data/jarvis/JarvisController.kt:67` - **high** - 2,776 lines, 150 functions owning voice capture/wake, TTS, dispatch to six agents, approval aggregation, question loops, task events, timers and logs. Split `VoiceSession`, `Speaker`, `PermissionBroker`, `AgentGateway`. **L**
- `data/preferences/AuthPreferences.kt:39` - **high** - 1,750 lines, 89 keys, 164 uses of the mirror store, constructed in 65 places across 32 files, mixing tokens, terminal, SSH/PC profiles, switcher geometry, theme, toggles and the Keystore helper. Thin `SettingsStore` + feature prefs; move secrets to `data/security`. **L**
- `AuthPreferences.kt:1684`, `ui/cloud/CloudDesktopPrefs.kt:338-390`, `data/privatespace/SpaceHardwareKeys.kt:32`, `data/miniapps/MiniAppSigning.kt:94-97` - **medium** - four independent Keystore/AES-GCM implementations with different aliases, IV formats and policies, one of them in the UI layer. One secret store with explicit policies. **M**
- `data/box/BoxRegistry.kt:5` ↔ `ui/cloud/CloudDesktopPrefs.kt:7` - **medium** - a two-way data↔UI dependency, and "the active box" exists three times (legacy slots, registry, sessions through two layers). **M**
- `ui/cloud/CloudDesktopServer.kt:99` - **medium** - 1,152-line class that is both the InstaBox client and the loopback relay with asset serving and ticket auth. Extract `InstaBoxApi`. **M**
- `ui/dsh/DshProvidersPage.kt:306-1018`, `DshPluginsPage.kt:178-524`, `DshSettingsScreen.kt:201-533` - **medium** - the UI is the data layer: HTTP calls, a job state machine and an OkHttp probe inside composables. Page controllers in `data/agent/dsh`.
- `app/build.gradle.kts` - **medium** - 1,257 lines of build logic: version resolution, six task classes, a JSON parser, Go/Rust/asset wiring. Move tasks and parsers to `build-logic` convention plugins.
- `data/remote/AndroidLocalBridgeServer.kt:967-984,1077-1084` - **medium** - MCP tools registered by if-chain and dispatched by name prefix, each provider hand-rolling schema+dispatch, `TeamMcp` with its own JSON-RPC framing. A `ToolRegistry` of typed descriptors.
- `data/privatespace/PrivateSpace.kt:100` - **medium** - 1,064-line object mixing unlock, auto-lock, item store, key replacement and backup/erase. `SpaceLock` + `SpaceStore` + `SpaceBackup`.
- `data/automation/AutomationScheduler.kt:25` - **medium** - 536-line object that is JSON store, job lease, AlarmManager arming, trigger parsing, cron engine and receiver.

**First refactor:** one `MemberTurn` primitive in `run/` shared by TeamTurns/ChatTurns/TaskTurns, giving the most delicate code (session reuse, fresh chats, life log, usage, locks) one place to be tested and letting `TeamCore` shrink to a facade.
