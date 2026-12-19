# Kirino code map

Kirino is an Android app that runs AI agent CLIs in its own Linux environment, with a chat UI, MCP servers, a WebView browser with DevTools automation, a Termux:X11 desktop, and a second virtual screen.

## fx chat

- `agy_ide_bridge/pkg/fx/bridge.go` relays chat messages between the app and fx on the selected machine, lists providers with per-model reasoning levels (`model_efforts`), and validates the optional model/effort launch params per model.
- `agy_ide_bridge/pkg/fx/fx-ds` is the canonical launcher installed as `~/.local/bin/fx-ds` (phone and kirino-lab): it derives each provider's endpoint, model limits, tool/vision support and `reasoning_efforts` from `~/.config/opencode/opencode.jsonc` into `~/.fx/settings.json` on every launch.
- `agy_ide_bridge/pkg/fx/bridge_test.go` tests connection checks, message handling and process cleanup.
- `agy_ide_bridge/cmd/dsh-bridge/fx_route_test.go` checks access to the cloud route.
- `data/agent/fx/FxAcpClient.kt` carries requests and replies over a WebSocket.
- `data/agent/fx/FxChatBackend.kt` manages conversations, approvals, team context and cancellation.
- `data/agent/fx/FxPreferences.kt` selects the phone or cloud address and stores shared provider choices.
- `data/agent/fx/FxTranscript.kt` converts live and replayed events to chat messages.
- `ui/fx/FxChatUi.kt` provides fx chat controls.
- `ui/fx/FxSettingsScreen.kt` shows connection status and provider and permission settings.
- `app/src/test/java/ai/antigem/data/agent/fx/FxAcpClientTest.kt` checks messages, machine selection and team session setup.
- `app/src/test/java/ai/antigem/data/agent/fx/FxTranscriptTest.kt` checks transcript rendering data.

## Provider registry and ACP harnesses

- `agy_ide_bridge/pkg/providers/registry.go` is the unified provider registry behind `/api/providers`: it reads and writes `<home>/.antigem/providers.json` and never returns a key or env value.
- `agy_ide_bridge/pkg/acp/harnesses.go` loads generic ACP CLI harnesses from `<home>/.antigem/harnesses.json` for `/api/acp/harnesses`, resolving commands with `exec.LookPath` and never running a shell.

## Modules and folders

- `:app` in `app/` contains the Android manifest, Kotlin and Compose code, resources, assets, and protobuf definitions.
- `app/src/main/res/drawable-xxxhdpi/kirino_launcher_art.png` is the pink artwork shared by the adaptive launcher and in-app icon.
- `:termux-am` uses `termux-am-build/build.gradle.kts` to package the Android activity manager helper.
- `termux-am/` is the TermuxAm Git submodule and holds the helper source.
- `agy_ide_bridge/` holds the Linux Go daemon for agent bridges, terminals, files, Git, and project tooling. Start at `main.go`.
- `netcap/` holds the Go network capture engine, CLI, and test app. Start at `cmd/netcap/main.go`.
- `proto_generator/` holds scripts and schema dumps for extracting language server protobuf definitions.
- `extensions/` holds bundled browser extension sources, including Google Flow.
- `extension_docs/` documents the browser extension APIs and developer MCP tools.
- `mini_app_docs/` documents mini app packaging, permissions, runtime APIs, and developer MCP tools.
- `user_docs/` contains feature guides for app users.
- `docs/` holds the project map, web docs, and feature and protocol notes.
- `scripts/` holds packaging, backup, restore, and translation scripts.
- `gradle/` holds the wrapper and dependency catalog.
- `.github/` holds CI workflows and repository templates.
- `settings.gradle.kts` declares the modules. `version.json` supplies the app version to `app/build.gradle.kts`.

## Package map

Paths here are relative to `app/src/main/java/ai/antigem/`. Some parent folders group packages without owning Kotlin files.

### App shell and shared code
- `.` · `MainActivity.kt` Mounts Compose and handles Android entry intents.
- `data` · `DataRepository.kt` Provides the shared repository scaffold used by the sample main screen.
- `data/app` · `KirinoAppMcp.kt` Exposes the app itself as MCP tools: where it is, page switching, Settings pages, going back, waiting, app state.
- `data/app` · `AppUiState.kt` Publishes the live UI flags app_mcp reads: the window in front, the page overview.
- `domain` · `chat/TrajectoryEngine.kt` Holds the chat and model packages.
- `domain/chat` · `TrajectoryEngine.kt` Coordinates chat trajectories and turn updates.
- `domain/model` · `AgentKind.kt` Defines agent IDs alongside shared chat and model types.
- `i18n` · `I18n.kt` Resolves localized strings at runtime.
- `theme` · `ThemeManager.kt` Loads and applies app themes.
- `crash` · `CrashHandler.kt` Collects crash reports before CrashActivity displays them.
- `ui` · `main/MainScreen.kt` Groups Compose screens and shared components.
- `ui/main` · `MainScreen.kt` Contains the sample list screen and its state model.
- `ui/settings` · `SettingsDialog.kt` Routes settings pages and owns the main menu.
- `ui/settings` · `KirinoMcpPicker.kt` Shows tool coverage and per-tool access for the unified Kirino connection.
- `ui/settings` · `IndividualKirinoServers.kt` Folds the built-in single-server Kirino presets into one collapsible row.
- `data/remote` · `KirinoMcpAccess.kt` Stores separate connection keys and tool grants for OpenCode and Codex.
- `ui/settings` · `SettingsWindow.kt` Connects Settings to the activity page selection and saves navigation while away.
- `ui/settings/search` · `SettingsSearchIndex.kt` Combines generated row metadata with settings pages.
- `ui/components` · `ChatInputBar.kt` Holds the composer and other reusable chat and app UI.
- `ui/components` · `AgentPromptView.kt` Parses agent-to-agent prompts and callbacks for the chat bubble and queued preview.
- `ui/components/feedselect` · `FeedSelectionLayer.kt` Handles selection across feed items.
- `ui/onboarding` · `OnboardingHost.kt` Drives the first run setup pages.
- `data/debug` · `Troubleshoot.kt` Collects diagnostics and common repair actions.
- `data/preferences` · `AuthPreferences.kt` Stores app and account preferences.
- `data/preferences` · `AttachmentPickerPrefs.kt` Stores the app the chat's + menu opens for photos and files.
- `data/preferences` · `WorkspacePins.kt` Stores Select Workspace pins and hidden folders, and lists the selected root and its direct subfolders.
- `data/updater` · `AppUpdateManager.kt` Owns app version checks and APK downloads.
- `ui/updater` · `AppUpdateDialog.kt` Presents app update details and install actions.
- `data/changelog` · `Changelog.kt` Exposes generated release history.
- `data/clipboard` · `SafeClipboard.kt` Copies content through Android clipboard safeguards.
- `data/security` · `UserConfirm.kt` Coordinates user confirmation for sensitive actions.
- `data/service` · `AntiGemService.kt` Keeps the app's background work in a foreground service.

### Agents, chat, and remote connections
- `data/agent` · `AgentChatBackend.kt` Defines the chat adapter contract.
- `data/agent` · `CloudHttpPool.kt` Shares one OkHttp connection pool and dispatcher across the Cloud clients.
- `data/agent` · `CloudSnapshotCache.kt` Keeps recent Cloud chat messages so an opened chat draws them at once (LRU).
- `data/agent/agy` · `AgyChatBackend.kt` Runs AGY chat and handles local, hub, and cloud state.
- `data/agent/claude` · `ClaudeChatBackend.kt` Runs Claude Code conversations and approval handling.
- `data/agent/codex` · `CodexChatBackend.kt` Runs Codex conversations through its bridge client.
- `data/agent/codex` · `CodexTranscript.kt` Maps Codex events and stored turns to chat messages and tool cards.
- `data/agent/dsh` · `DshChatBackend.kt` Runs DeepSeek Harness conversations through its bridge client.
- `data/agent/opencode` · `OpenCodeChatBackend.kt` Runs OpenCode conversations through its bridge client.
- `data/agent/opencode` · `OpenCodeTranscript.kt` Maps OpenCode messages and tool results to the shared chat cards.
- `data/agent/opencode` · `OpenCodeContext.kt` Holds a chat's context-window reading and what fills it.
- `data/agent/local` · `LocalChatBackend.kt` Handles chats with local models.
- `data/localllm` · `LocalLlmEngine.kt` Manages local model inference.
- `data/remote` · `RemoteServerManager.kt` Tracks remote server configuration and connection lifecycles.
- `data/remote` · `FileSlashCommands.kt` Reads slash commands from `~/.antigem/commands/*.md`, reloaded when the / menu opens.
- `data/remote/core` · `AgyOkHttpClient.kt` Configures HTTP transport for AGY.
- `data/remote/core/hubws` · `HubTransport.kt` Handles AGY hub requests over WebSocket transport.
- `data/remote/dto` · `CortexTrajectoryDto.kt` Defines wire types for AGY chat trajectories.
- `data/remote/inspector` · `NetworkInspectorManager.kt` Collects HTTP logs for the app's own inspector.
- `data/remote/services` · `AgyChatService.kt` Wraps AGY chat requests alongside other service adapters.
- `data/daemon` · `IdeDaemonManager.kt` Starts and manages the Go IDE daemon.
- `data/attention` · `AttentionHub.kt` Tracks requests for user attention across chats.
- `data/context` · `GlobalContext.kt` Stores instructions shared across agents.
- `data/memory` · `AgentMemory.kt` Manages persistent agent memory.
- `data/skills` · `AgentSkillsClient.kt` Reads and manages agent skills through the bridge.
- `data/render` · `RenderBundle.kt` Handles bundles used by chat renderers.
- `data/media` · `InlineMediaStore.kt` Stores inline chat media.
- `data/audio` · `SpeechTranscriber.kt` Defines the speech transcription interface.
- `data/voice` · `AgyVoiceCall.kt` Manages live AGY voice sessions.
- `ui/agents` · `AgentsSetupUi.kt` Presents agent setup and connection controls.
- `ui/chat` · `ChatViewModel.kt`, `ChatSettingsSurface.kt` Routes messages and active chat state; hosts the Settings surface.
- `ui/drawer` · `ChatHistoryDrawer.kt`, `AppDrawerContent.kt` Lists conversations and hosts the sidebar content shared by chat and Teams.
- `ui/models` · `ModelSelectorBottomSheet.kt` Presents model choices.
- `ui/bubble` · `FloatingChatActivity.kt` Hosts floating chat.
- `ui/attention` · `AttentionBanner.kt` Shows pending chat attention.
- `ui/cloud` · `AgyCloudUi.kt` Presents AGY cloud controls and status.
- `ui/cloud` · `CloudDesktopActivity.kt` Hosts the separate Cloud Desktop window, connection settings and restricted viewer.
- `ui/cloud` · `CloudDesktopPrefs.kt` Saves desktop preferences and encrypts the InstaBox key with Android Keystore.
- `ui/cloud` · `CloudDesktopServer.kt` Resolves and resumes an InstaBox machine, serves bundled assets on loopback and relays the desktop stream.
- `app/src/main/assets/cloud/index.html` Handles watch mode, touch gestures, keyboard input and remote display sizing.
- `app/src/main/assets/cloud/core/` and `vendor/` contain noVNC 1.7.0. See `LICENSE-noVNC.txt` and `LICENSE.MPL-2.0` in the same asset bundle.
- `ui/claude` · `ClaudeSettingsScreen.kt` Hosts Claude Code settings pages.
- `ui/codex` · `CodexSettingsScreen.kt` Hosts Codex settings, including the CLI diagnostics report and warnings.
- `ui/dsh` · `DshSettingsScreen.kt` Hosts DeepSeek Harness settings pages.
- `ui/opencode` · `OpenCodeSettingsScreen.kt` Hosts OpenCode settings, including usage, chat transfer, and configuration sources.
- `ui/local` · `LocalModelsPage.kt` Presents installed and available local models.
- `ui/voice` · `AgyVoiceCallUi.kt` Presents the AGY voice call interface.

### Linux, projects, and Android integration
- `data/local` · `LocalEnvironmentManager.kt` Installs and manages the embedded Linux environment.
- `data/local/chroot` · `ChrootManager.kt` Tracks the Ubuntu chroot and its lifecycle.
- `data/receiver` · `TermuxOpenActivity.kt` Receives open requests from Termux tools.
- `data/adb` · `DeviceAccess.kt` Selects device access through ADB, root, or Shizuku.
- `data/admin` · `AntiGemDeviceAdminReceiver.kt` Receives Android device admin callbacks.
- `data/androiddev` · `AndroidDevManager.kt` Manages the Android development tool environment.
- `data/automation` · `AndroidAutomation.kt` Handles Android automation via the accessibility service; `AutomationMcp.kt` serves automation_mcp (scheduled prompts and commands, routine trigger, attention posts); `AutomationScheduler.kt` stores those jobs and fires them with one alarm.
- `data/file` · `FileToolExecutor.kt` Executes file operations requested by tools.
- `data/files` · `AntiGemDocumentsProvider.kt` Exposes app files through Android's Storage Access Framework; `FilesMcp.kt` serves files_mcp (project checkpoints: list, restore, file diff).
- `data/checkpoint` · `ProjectCheckpoints.kt` Creates and restores project checkpoints.
- `data/ide` · `RunConfigManager.kt` Reads and writes project run configuration.
- `data/run` · `RunManager.kt` Starts and tracks configured project commands.
- `data/github` · `GitHubManager.kt` Manages GitHub integration.
- `data/ssh` · `SshSessionManager.kt` Owns SSH session connections.
- `data/pc` · `PcConnect.kt` Manages paired PC connections.
- `data/egm` · `EgmManager.kt` Manages the EGM runtime.
- `data/rea` · `ReaManager.kt` Manages Rea runtime setup and sessions.
- `data/x11` · `X11DesktopManager.kt` Installs and starts the Termux:X11 desktop.
- `data/vscreen` · `VScreen.kt` Coordinates second screen state and service access.
- `ui/ide` · `IdeScreen.kt` Hosts the editor, project tree, and source control.
- `ui/files` · `FileExplorer.kt` Presents workspace and device file browsing.
- `ui/checkpoint` · `ProjectCheckpointsScreen.kt` Lists project checkpoints and restore options.
- `ui/settings/chroot` · `ChrootSetupScreen.kt` Presents Ubuntu chroot setup.
- `ui/pc` · `ConnectPcScreen.kt` Presents PC pairing and connection controls.
- `ui/run` · `RunScreen.kt` Presents project run configurations and output.
- `ui/vscreen` · `VScreenScreen.kt` Presents second screen controls.

### Browser, network, and mini apps
- `data/web` · `WebSearchManager.kt` Runs web search requests.
- `ui/browser` · `BrowserScreen.kt` Hosts WebView tabs and browser menus.
- `ui/browser/mcp` · `BrowserMcp.kt` Exposes browser tools through MCP and uses CDP for page control.
- `data/netcap` · `NetcapManager.kt` Manages the capture engine and Android capture interfaces.
- `ui/netcap` · `NetworkScreen.kt` Hosts network capture, traffic, and API tooling.
- `data/miniapps` · `MiniAppRuntime.kt` Provides runtime capabilities for installed mini apps.
- `ui/miniapps` · `MiniAppHost.kt` Hosts mini apps and connects them to runtime APIs.

### Jarvis, teams, and personal tools
- `data/jarvis` · `JarvisController.kt` Drives Jarvis voice interactions and tool calls.
- `ui/jarvis` · `JarvisSettingsScreen.kt` Presents Jarvis configuration.
- `data/teams` · `TeamCore.kt` Coordinates team state and shared operations.
- `data/teams/attention` · `TeamNotifier.kt` Publishes team notifications.
- `data/teams/chats` · `ChatEngine.kt` Runs team chat turns.
- `data/teams/engine` · `EngineRunner.kt` Executes agent sessions for teams.
- `data/teams/growth` · `Growth.kt` Handles member growth and notes.
- `data/teams/health` · `MemberHealth.kt` Tracks team member health.
- `data/teams/mail` · `Scheduler.kt` Schedules work for team members.
- `data/teams/mcp` · `TeamMcp.kt` Exposes team operations as MCP tools.
- `data/teams/run` · `TurnRunner.kt` Runs a team member turn.
- `data/teams/safety` · `Policy.kt` Defines the gates on team actions.
- `data/teams/share` · `TeamShare.kt` Imports and exports team data.
- `data/teams/store` · `TeamsDb.kt` Stores team data.
- `data/teams/tasks` · `TaskEngine.kt` Drives team task execution.
- `data/teams/timers` · `Routines.kt` Manages recurring team work.
- `ui/teams` · `TeamsScreen.kt`, `MemberColors.kt` Routes team chat, member, task, and routine pages; fixed member colors.
- `ui/teams` · `TeamsMcpBanner.kt` The Team room's one-tap banner for a member harness missing the Teams MCP grant.
- `data/homescreen` · `HomeRouter.kt` Routes app shortcuts and widget actions.
- `ui/homescreen` · `HomeWidgets.kt` Provides home screen widgets.
- `data/notes` · `NotesRepository.kt` Stores notes used by the notes UI and MCP.
- `ui/notes` · `NotesScreen.kt` Presents notes and editing.
- `data/privatespace` · `PrivateSpace.kt` Manages encrypted private space data.
- `ui/privatespace` · `PrivateSpaceScreen.kt` Presents the private space and unlock flow.
- `ui/components/pet` · `PetSim.kt` Drives pet behavior and animation state.
- `ui/components/pet/pack` · `PetPacks.kt` Loads and manages custom pet packs.

## Files to open first

- `MainActivity.kt` mounts the live app UI and routes intents and overlays.
- `ui/settings/SettingsDialog.kt` defines settings sections and dispatches their pages.
- `ui/chat/ChatScreen.kt` assembles the feed, composer, attachments, and agent controls.
- `data/remote/AgyHubClient.kt` is the AGY hub client used by `data/agent/agy/AgyChatBackend.kt`. There is no `AgyBridgeClient.kt` in this tree.
- `data/remote/AgyBridgeService.kt` manages the AGY bridge lifecycle. `data/remote/services/AgyChatService.kt` wraps chat RPCs.
- `data/agent/agy/AgyChatBackend.kt` handles AGY sessions, routing, and trajectory updates.
- `data/agent/opencode/OpenCodeBridgeClient.kt` calls the Go OpenCode bridge in `agy_ide_bridge/pkg/opencode/`.
- `data/agent/opencode/OpenCodeChatBackend.kt` turns OpenCode messages and events into chat state.
- `data/agent/codex/CodexBridgeClient.kt` calls the Go Codex bridge in `agy_ide_bridge/pkg/codex/`.
- `data/agent/codex/CodexChatBackend.kt` maps Codex threads, turns, and events into chat state.
- `data/local/LocalEnvironmentManager.kt` owns bootstrap, upgrades, environment paths, and shell setup.
- `data/files/AntiGemDocumentsProvider.kt` implements document roots and file operations for Android's picker.
- `data/updater/AppUpdateManager.kt` owns app update checks, release URLs, and chroot APK lookup. Its network checks are disabled.

## Files over 1,000 lines

Paths are relative to the repository. Counts cover source, build scripts, and checked-in schema or API definitions. They count newline characters in the working tree.

- `proto_generator/protos/LanguageServerService.proto` (20,547)
- `docs/chrome_extension_api/chrome/index.d.ts` (15,509)
- `app/src/main/proto/LanguageServerService.proto` (12,728)
- `proto_generator/complete_local_grpc_definitions.proto` (11,393)
- `app/src/main/java/ai/antigem/ui/settings/SettingsDialog.kt` (10,194)
- `app/src/main/java/ai/antigem/ui/chat/ChatScreen.kt` (4,926)
- `app/src/main/java/ai/antigem/ui/components/MarkdownContent.kt` (3,953)
- `app/src/main/java/ai/antigem/data/agent/agy/AgyChatBackend.kt` (3,249)
- `app/src/main/java/ai/antigem/data/local/LocalEnvironmentManager.kt` (2,877)
- `app/src/main/java/ai/antigem/ui/drawer/ChatHistoryDrawer.kt` (2,809)
- `app/src/main/java/ai/antigem/data/jarvis/JarvisController.kt` (2,612)
- `app/src/main/java/ai/antigem/ui/browser/BrowserScreen.kt` (2,459)
- `app/src/main/java/ai/antigem/ui/chat/ChatViewModel.kt` (2,396)
- `app/src/main/java/ai/antigem/domain/chat/TrajectoryEngine.kt` (2,332)
- `termux-am/app/src/main/java/com/termux/termuxam/Am.java` (2,810)
- `agy_ide_bridge/pkg/handlers/handlers.go` (2,298)
- `app/src/main/java/ai/antigem/ui/ide/IdeScreen.kt` (2,255)
- `app/src/main/java/ai/antigem/ui/browser/BrowserSessionManager.kt` (2,211)
- `app/src/main/java/ai/antigem/data/agent/codex/CodexChatBackend.kt` (2,028)
- `app/src/main/java/ai/antigem/data/agent/claude/ClaudeChatBackend.kt` (1,941)
- `app/src/main/java/ai/antigem/data/jarvis/JarvisMcp.kt` (1,866)
- `app/src/main/java/ai/antigem/ui/ide/GitSourceControlView.kt` (1,771)
- `app/src/main/java/com/termux/view/TerminalView.java` (1,753)
- `app/src/main/java/ai/antigem/data/local/LocalTerminalManager.kt` (1,752)
- `app/src/main/java/ai/antigem/ui/settings/LanguageScreen.kt` (1,675)
- `agy_ide_bridge/pkg/codex/providers.go` (1,621)
- `app/src/main/java/ai/antigem/data/preferences/AuthPreferences.kt` (1,621)
- `app/src/main/java/ai/antigem/ui/files/FileExplorer.kt` (1,610)
- `app/src/main/java/ai/antigem/data/agent/dsh/DshChatBackend.kt` (1,594)
- `app/src/main/java/ai/antigem/ui/settings/ServersSettingsScreen.kt` (1,588)
- `app/src/main/java/ai/antigem/data/remote/AgyBridgeService.kt` (1,579)
- `app/src/main/java/ai/antigem/ui/components/ChatInputBar.kt` (1,553)
- `app/src/main/java/ai/antigem/ui/components/MessageBubble.kt` (1,539)
- `app/src/main/java/ai/antigem/MainActivity.kt` (1,527)
- `app/src/main/java/ai/antigem/ui/dsh/DshProvidersPage.kt` (1,479)
- `app/src/main/java/ai/antigem/ui/components/LocalTerminalDialog.kt` (1,478)
- `app/src/main/java/ai/antigem/data/agent/opencode/OpenCodeChatBackend.kt` (1,464)
- `agy_ide_bridge/pkg/plugins/agentskills.go` (1,449)
- `app/src/main/java/ai/antigem/data/agent/claude/ClaudeTranscript.kt` (1,439)
- `app/src/main/java/ai/antigem/ui/claude/ClaudeSettingsScreen.kt` (1,404)
- `app/src/main/java/ai/antigem/ui/browser/mcp/BrowserMcp.kt` (1,375)
- `app/src/main/java/ai/antigem/data/agent/opencode/OpenCodeTranscript.kt` (1,329)
- `app/build.gradle.kts` (1,310)
- `extensions/google-flow/page-helpers.js` (1,301)
- `app/src/main/java/ai/antigem/ui/settings/PetsSettingsScreen.kt` (1,286)
- `agy_ide_bridge/pkg/dsh/dsh_test.go` (1,274)
- `app/src/main/java/ai/antigem/ui/jarvis/JarvisSettingsScreen.kt` (1,269)
- `app/src/main/java/ai/antigem/ui/dsh/DshPluginsPage.kt` (1,248)
- `netcap/internal/service/ui_body.go` (1,235)
- `app/src/main/java/ai/antigem/ui/components/pet/PetSim.kt` (1,225)
- `app/src/main/java/ai/antigem/ui/claude/ClaudeProvidersPage.kt` (1,204)
- `app/src/main/assets/browser-mcp/page-agent.js` (1,202)
- `agy_ide_bridge/pkg/handlers/fs_explorer.go` (1,170)
- `docs/chrome_extension_api/chrome/chrome-cast/index.d.ts` (1,158)
- `app/src/main/java/ai/antigem/ui/settings/LocalToolsInstallDialog.kt` (1,154)
- `netcap/internal/privacy/privacy.go` (1,150)
- `app/src/main/java/ai/antigem/data/remote/AndroidLocalBridgeServer.kt` (1,147)
- `app/src/main/java/ai/antigem/data/files/AntiGemDocumentsProvider.kt` (1,138)
- `netcap/internal/apis/store.go` (1,138)
- `app/src/main/java/ai/antigem/data/agent/dsh/DshTranscript.kt` (1,129)
- `agy_ide_bridge/pkg/hub/manager.go` (1,119)
- `app/src/main/java/ai/antigem/ui/settings/SkillsAndPluginsSubScreen.kt` (1,113)
- `docs/style.css` (1,097)
- `app/src/main/java/ai/antigem/ui/components/PageOverview.kt` (1,074)
- `app/src/main/assets/chroot/chrootctl.sh` (1,071)
- `app/src/main/java/ai/antigem/data/rea/ReaManager.kt` (1,066)
- `app/src/main/java/ai/antigem/data/debug/Troubleshoot.kt` (1,065)
- `app/src/main/java/ai/antigem/data/privatespace/PrivateSpace.kt` (1,064)
- `app/src/main/java/ai/antigem/ui/voice/AgyVoiceCallUi.kt` (1,064)
- `scripts/i18n/extract_strings.py` (1,060)
- `app/src/main/java/ai/antigem/data/voice/AgyVoiceCall.kt` (1,058)
- `agy_ide_bridge/pkg/dsh/manager.go` (1,053)
- `app/src/main/java/ai/antigem/data/automation/AndroidAutomation.kt` (1,048)
- `app/src/main/java/ai/antigem/ui/ide/ProjectSidebar.kt` (1,046)
- `app/src/main/java/ai/antigem/ui/onboarding/LinuxSetup.kt` (1,033)
- `netcap/internal/service/modify.go` (1,029)
- `app/src/main/java/ai/antigem/data/remote/RemoteServerManager.kt` (1,009)

## Generated code

- `ai.antigem.i18n.L` comes from `app/src/main/assets/i18n/en.json` via `generateStrings`. Edit the JSON for English text.
- `GeneratedChangelog.kt` comes from the Git history of `version.json` via `generateChangelog`. `data/changelog/Changelog.kt` exposes the result.
- `GeneratedSettingsIndex.kt` comes from `SearchableSetting` and `Modifier.searchableSetting` tags via `generateSettingsIndex`. See `ui/settings/search/SettingsSearchApi.kt` and `AGENTS.md` for tag rules.
- All three tasks live in `app/build.gradle.kts`. Edit their inputs instead of their outputs.

## Rust core (`rust/kirino-core`)

- `rust/kirino-core/Cargo.toml` — `kirino_core` (`cdylib` + `rlib`), pure-Rust dependencies only (no C `*-sys` crates), builds `libkirino_core.so` via `buildKirinoCoreRust` in `app/build.gradle.kts`.
- `rust/kirino-core/src/lib.rs` — panic-safe JNI entry points for every `Native*` bridge, plus the bounded terminal-grid handle registry.
- `rust/kirino-core/src/markdown.rs` / `wire.rs` — block Markdown parser mirroring `MarkdownContent.kt` and its versioned little-endian wire encoder (`0x4B4D4401`).
- `rust/kirino-core/src/inline.rs` / `highlight.rs` — inline Markdown spans (`0x4B4D4901`) and the incremental IDE highlighter (`0x4B4D4801`), UTF-16 spans.
- `rust/kirino-core/src/tmux.rs` / `diff.rs` / `trajectory.rs` / `search.rs` / `scrub.rs` / `recall.rs` — terminal byte helpers, line/word diffs (`similar`), trajectory parsing, fuzzy search (`nucleo-matcher`), secret scrubbing and hybrid BM25 + cosine recall.
- `rust/kirino-core/src/fs_scan.rs` / `term_grid.rs` / `git.rs` / `checkpoint.rs` / `image_shrink.rs` — Wave 3: bounded file walk/probe, VT100 grid on `vte` with capped scrollback, in-process `.git` HEAD/refs/index reader, `blake3` + LZ4 checkpoints and the RGBA downscaler.
- `app/src/main/java/ai/antigem/data/nativecore/KirinoCoreLib.kt` — one `System.loadLibrary("kirino_core")` for every bridge.
- `app/src/main/java/ai/antigem/data/nativecore/NativeMarkdown.kt` / `NativeHighlight.kt` / `NativeTmux.kt` / `NativeDiff.kt` / `NativeTrajectory.kt` / `NativeSearch.kt` / `NativeScrub.kt` / `NativeRecall.kt` — wire decoders with null-on-failure and Kotlin fallbacks.
- `app/src/main/java/ai/antigem/data/nativecore/NativeFsScan.kt` / `NativeTermGrid.kt` / `NativeGit.kt` / `NativeCheckpoint.kt` / `NativeImageShrink.kt` — Wave 3 bridges: bounded decoders, handle-based terminal grid, Kotlin fallback.
- `app/src/main/java/ai/antigem/data/files/FileProbe.kt` — text/binary probe through `NativeFsScan.probeBytes`, with the Kotlin rule kept as fallback.
- `docs/RUST-ROADMAP.md` — 12-phase Rust core roadmap, architecture rules, streaming benchmark checks and current status.

## Flow entry points

- App start: `app/src/main/AndroidManifest.xml` → `AntiGemApplication.kt` → `MainActivity.kt` → `ui/onboarding/OnboardingHost.kt` or `ui/chat/ChatScreen.kt`.
- Chat send: `ui/components/ChatInputBar.kt` → `ui/chat/ChatScreen.kt` → `ui/chat/ChatViewModel.kt` (`sendMessage`, `sendNow`) → selected `data/agent/*/*ChatBackend.kt`.
- Agent CLI install: `ui/agents/AgentsSetupUi.kt` and agent settings pages → agent config or bridge client → Go handlers such as `agy_ide_bridge/pkg/codex/install.go` and `agy_ide_bridge/pkg/opencode/install.go`. For AGY, `ui/agents/BridgeUi.kt` calls `data/remote/BridgeInfo.kt` (`installAgy`).
- Terminal: `TerminalActivity.kt` or `MainActivity.kt` → `ui/components/LocalTerminalDialog.kt` → `data/local/LocalTerminalManager.kt` and `LocalTerminalBridge.kt` → `agy_ide_bridge/pkg/term/`.
- Browser DevTools: `ui/browser/BrowserScreen.kt` → `ui/browser/BrowserSessionManager.kt` → `ui/browser/mcp/WebViewCdp.kt`. MCP enters via `BrowserMcp.kt`; external CDP enters via `CdpEndpoint.kt` and `CdpBrowserMux.kt`.
- X11: `ui/settings/X11DesktopScreen.kt` → `data/x11/X11DesktopManager.kt` → Termux:X11 companion and Linux desktop session.
- Cloud Desktop: `ui/settings/X11DesktopScreen.kt` → `ui/cloud/CloudDesktopActivity.kt` → `CloudDesktopServer.kt` → InstaBox. The local X11 installation is optional.
- Second screen: `ui/vscreen/VScreenActivity.kt` and `VScreenScreen.kt` → `data/vscreen/VScreen.kt` → `VScreenService.kt`.
- Network interception: `ui/netcap/NetworkScreen.kt` → `data/netcap/NetcapManager.kt` with `NetcapVpnService.kt` or `NetcapRootCapture.kt` → `netcap/cmd/netcap/main.go`.

## Rough edges

- Agent transcript conversion and turn handling are split across separate implementations. Compare `data/agent/{claude,codex,dsh,opencode}/*Transcript.kt` and the corresponding `*ChatBackend.kt` files before fixing behavior shared by agents.
- The current rebrand touches 101 files. Search both Kirino and AntiGem when tracing labels or integrations. The install ID is `kirino.moe` and the Kotlin namespace is `ai.antigem`.
- `ui/settings/UpdateSettingsScreen.kt` was deleted. `data/updater/UpdateCheckWorker.kt` still mentions Settings > Updates, and About in `ui/settings/SettingsDialog.kt` still offers a manual check. In release builds the disabled check returns no update.
- `ui/main/MainScreen.kt` and `MainScreenViewModel.kt` appear to be unused sample scaffolding. The launcher routes directly to the app UI from `MainActivity.kt`.
- `i18n/LanguageRepo.kt` points at `Megu-Xm1kah/kirino-moe_languages`, which does not exist yet.
