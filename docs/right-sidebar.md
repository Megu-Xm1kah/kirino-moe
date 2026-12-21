# Right sidebar: the Core panel

Status: LOCKED 2026-12-18. Decisions recorded below. No implementation yet.

Mockup: `docs/resources/right-sidebar-mockup.html` (open in a browser; tabs switch, `#fl`, `#mm`, `#ac`, `#rn` in the URL open a tab directly). All numbers in the mockup are placeholders.

Path source of truth: the agent memory `global/config-map.md` (also `~/helpers/CONFIG-MAP.md`). When a path in this doc and the config map disagree, the config map wins and this doc gets fixed.

## Summary

A right-edge panel over the chat that works as a dashboard for the user's agent setup. It opens on an Overview of grid tiles: live stats, harness cards, pinned files, live activity, quick runs, and phone vs kirino-lab drift. Four more tabs go deeper: Files, Memory, Activity, Run.

The look follows the agents menu next to the workspace pill (`AgentStatusMenu`): the same harness accents and round agent marks with status dots, the same Phone / kirino-lab switch, and card tiles in place of plain rows.

The panel is still a launcher. Reading and editing go to the existing editor, Markdown viewer, Files screen, Agent memory screen, and Settings pages. It never becomes a second file manager or settings app.

## Problem

Core setup files sit in many hidden folders on two machines (`~/.agents`, `~/.config/opencode`, `~/.antigem`, `~/.codex`, `~/.local/share/dsh`, `~/.gemini`, `~/.antigem_bridge`, `~/helpers`, and the same tree under `/data/home` on kirino-lab). Some are sources, some are generated copies, and some are only copies of a live file on the other machine. The live state the user wants while working (which harness runs, what waits for approval, whether the last CI passed, whether the two machines match) is split across the agents menu, Settings, memory and the terminal. There is no single place next to the chat to see it at a glance and jump to it.

## Goals

- One tap from chat to a dense, good-looking overview of the agent setup.
- Every core file labeled with its role: source, generated, copy, or live, and the machine it lives on.
- Live status where Kirino already has it, at no extra background cost.
- User pins with custom labels.
- Room for new tiles and tabs by registering an entry, without editing the shell.
- Phone first, kirino-lab read access in the same panel through the scope switch.

## Non-goals

- Rebuilding the editor, Files screen, Agent memory screen or Settings inside the panel.
- Background polling, timers or services for any tile.
- Silent shell commands. Every run is shown, confirmed, and streams its output.
- Reading or indexing file contents to build tiles, badges or search.
- Showing app internals (`shared_prefs/*.xml`, `auth_prefs.preferences_pb`).

## Product shape

### Entry point

- The panel opens from a "Core" button in the chat header, next to the project pill and the agents status dot. It is a new item in Settings > Appearance > Chat Header Icons (`ChatHeaderIconsCard` in `SettingsDialog.kt`), turned on by default, so it shows on every chat until the user hides it there. It also shows on floating chat if the layout allows.
- The item joins the existing Chat Header Icons choices. If that card gains a new row, tag it per the Settings search rule in `AGENTS.md`.
- Opening the panel closes any open header menu. The left chat drawer and the right panel never stay open together: opening one closes the other.

### Panel frame

- Right-edge overlay with a scrim. Width `min(400.dp, 92% of screen)` in portrait, capped near 420dp on wide windows. A docked split pane on tablets and landscape comes in a later phase.
- Slides in from the right. Scrim tap, close button or Back closes it. Back inside the panel wins over chat-level Back handlers.
- Handles status bar and navigation bar insets for gesture and 3-button navigation. Uses the app's Material theme, with harness accents from `AgentKind.accent()`.
- Header: gradient app mark, title "Core", a one-line live summary ("4 harnesses live · synced 2m ago"), refresh, close.
- Scope switch under the header: Phone | kirino-lab, styled like `SegmentedSelector` in `AgentSheetUi.kt`. Shown only when a box is configured, the same rule the agents menu uses for its Phone | Cloud tabs.
- Icon tab bar: Overview, Files, Memory, Activity, Run.
- State: the active tab and scope survive while the chat lives. A fresh open shows Overview. Search text resets on close. Nothing persists across app restart.
- Every tab has loading, empty, offline and error states. The frame and tiles render at once; values settle in per tile.

### Tile system

The panel is a grid of tiles in cards. One shared set of tile composables keeps the look consistent and the code small:

| Tile | Shape | Used for |
| --- | --- | --- |
| `StatTile` | 1 cell: label, big number, delta line, optional sparkline or mini bars | Agents running, memories, tokens, CI |
| `HarnessTile` | 1 cell of a 3-column grid: agent mark with status dot, name, model, status chip | Harness cards |
| `FileTile` | 1 cell: tinted icon, label, meta line, role and key badges | Files and pins |
| `HeroTile` | 2 cells wide: larger file or status card with actions | Core rules, drift |
| `ActionTile` | 1 cell of a 4-column grid: icon and short label | Quick runs |
| `ListCard` | Card holding short rows with a chip and optional progress bar | Live now, waiting on you |
| `ChartCard` | Card with a ring, heatmap or stacked bars drawn on `Canvas` | Memory and activity charts |

Grids use plain `Row`/`Column` chunks or `LazyVerticalGrid` inside the tab's scroll. Charts are small `Canvas` drawings. No chart library.

## Tabs

Every tile below carries a cost tier:

- **Cheap**: reads state Kirino already has, or file stat metadata.
- **Plumbing**: needs a new store or a new remote call. Each Plumbing item ships in its own phase and can be dropped without touching the rest.

### 1. Overview (default)

| Section | Content | Data | Tier |
| --- | --- | --- | --- |
| Power | One dense row per harness: status dot, name, version (installed → latest), start / restart / stop; an updates row with Check and Update all available | Shared agent status holder, `HarnessUpdateManager` | Cheap |
| Stats | Agents running (with chats and subagents) | Shared agent status holder, see Architecture | Cheap |
| Stats | Memories, total and added today | `MemoryBridgeClient` | Cheap |
| Stats | Tokens today, split by model | New daily usage store fed by backends | Plumbing |
| Stats | Last CI run: result, branch, duration, APK ready | GitHub API with the user's `gh` token | Plumbing |
| Harnesses | 3-column grid: AGY, OpenCode, Codex, DSH, Claude Code, plus "Add box". Mark, status dot, model, chip (chats, Ready, Reviewing, Cloud, Set up) | Shared agent status holder and existing model prefs | Cheap |
| Pinned | Hero tile for Core agent rules with "Run sync-all" hint when it changed after the last sync, then 2-column file tiles | Catalog, pins, stat metadata | Cheap |
| Live now | Running chats and subagents with elapsed time; CI run with step progress | Chat and subagent state; CI from the CI tile's source | Cheap, CI row Plumbing |
| Quick run | Sync all, Model sync, Lab bundle, Logs | Run tab entries | Cheap |
| Phone vs kirino-lab | In sync count, drifted count, which files differ and which side is newer | Paired stat and hash over the box bridge | Plumbing |

Tapping a harness tile opens the agents menu focused on that harness, or its Settings page when it is not set up. "Agents menu" in the section label opens `AgentStatusMenu`.

### 2. Files

Grouped grids of `FileTile`s with search over label and path. Groups: Rules, Harness configs, Skills and commands, Memory, Sync and tooling, Added by you, and a folded Generated copies group.

- Each tile shows a role badge: **Source**, **Generated**, **Copy**, **Live**, plus **Keys** when the config holds provider keys or MCP headers, and **Missing** when absent.
- The scope switch decides the machine. A tile that only exists on one side shows a small machine chip.
- File tap opens the existing file opener (editor, or Markdown viewer with Edit in IDE). Folder tap opens Files at that folder; add a small "open at folder" route if Files lacks one. The panel closes before navigating so Back returns to chat.
- Long-press menu: Copy path, Open containing folder, Pin or Unpin, and for custom tiles Rename and Remove.
- Meta line: modified date, size for files, item count for folders when cheap. No contents are read.
- `+` in the Added by you label opens the existing picker, then a label field prefilled with the name. Duplicates highlight the existing tile. Pins that go missing stay with a Missing badge and a Remove action.

All tiers Cheap, except kirino-lab metadata, which uses the existing cloud `ExplorerSource` and needs a live check first (phase 5).

### 3. Memory

- Ring chart: Always, global passive, project counts, with the total in the middle.
- Heatmap: memories saved per day over the last 4 weeks, from each memory's `updated` time.
- Always apply list, then Recent, each as a compact card with scope and date.
- Search through `MemoryBridgeClient.search`, memories only. Chat history search stays in Settings > Agents > Agent memory.
- Tap opens a read-only Markdown preview or the file. Editing, adding and deleting stay in the Agent memory screen.
- Footer actions: Manage memories, Open INDEX.md, Open memory folder.
- Bridge offline: error card with Retry and the file shortcuts. No stale or made-up counts.

All Cheap.

### 4. Activity

- Stat row: chats today, tool calls today, local commits today with unpushed count.
- Stacked bar chart: tokens per harness over 7 days (Plumbing, same store as the Overview token tile).
- Waiting on you: pending approvals and agent questions across chats, each with Approve or Answer chips that jump to the chat. Source is the existing pending approval and question state (the same data `chat_pending` and `agent_approvals` read); confirm the exact flow during phase 3.

Stat row and Waiting on you are Cheap. Commit counts read `git` metadata for the current project only, on open.

### 5. Run

Tiles for the maintenance scripts, each with last run time:

| Label | Command | What it changes |
| --- | --- | --- |
| Sync all | `~/.local/bin/sync-all` | Regenerates harness AGENTS.md copies and skill copies from `~/.agents` |
| Sync skills | `~/.local/bin/sync-skills` | Skill copies only |
| Model sync | `python3 ~/helpers/sync-models.py` | Adds OpenCode models to phone DSH, then cloud OpenCode, then cloud DSH. Add-only |
| Lab bundle | `~/helpers/sync-kirino-lab-bundle.sh` | Bundles phone config, pushes it to kirino-lab, extracts it, deletes both bundle copies |
| Sync agent rules | `~/.agents/sync-agents` | Agent rules only |
| Logs | Opens server logs | Nothing |

Run rules: the exact command is shown before running, the user confirms, output streams live into a terminal card, and the card names which generated files can change. A long-press opens the script in the editor. Nothing runs from a single tap.

## Built-in catalog

Built from `global/config-map.md`. Paths resolve from the real home directory at runtime. Never hard-code `/data/user/0/kirino.moe` or the legacy `ai.antigem` id, which some scripts still use. Lab paths sit under `/data/home`.

| Group | Label | Phone path | Lab path | Role and badges |
| --- | --- | --- | --- | --- |
| Rules | Core agent rules | `~/.agents/AGENTS.core.md` | same, synced | Source |
| Rules | Harness rule deltas | `~/.agents/harness/` | same, synced | Source, folder |
| Rules | Config map | `~/helpers/CONFIG-MAP.md` | same, synced | Source |
| Harness configs | OpenCode config | `~/.config/opencode/opencode.jsonc` | `/data/home/.config/opencode/opencode.jsonc` | Source, Keys (inline provider keys). Lab copy also has the box `mcp` block |
| Harness configs | OpenCode bridge config | `~/.antigem_bridge/opencode/opencode.json` | none | Generated, Keys |
| Harness configs | DSH config | `~/.local/share/dsh/config.json` | `/data/home/.local/share/dsh/config.json` | Phone: Copy. Lab: Live. Keys on both |
| Harness configs | Codex config | `~/.codex/config.toml` | `/data/home/.codex/config.toml` | Source, Keys (MCP headers) |
| Harness configs | AGY MCP config | `~/.gemini/config/mcp_config.json` | `/data/home/.gemini/antigravity/mcp_config.json` | Source, Keys. Phone twin `~/.gemini/antigravity/mcp_config.json` is written on the same save and listed under Generated copies |
| Harness configs | Claude settings | `~/.claude/settings.json` | none | Optional, hidden when absent |
| Skills and commands | Skills hub | `~/.agents/skills/` | same, synced | Source, folder |
| Skills and commands | Custom slash commands | `~/.antigem/commands/` | same, synced | Source, folder |
| Skills and commands | OpenCode slash commands | `~/.config/opencode/commands/` | same | Folder |
| Skills and commands | Dependency rules | `~/.config/opencode/DEPS.md` | none | Source |
| Memory | Memory index | `~/.antigem/memory/INDEX.md` | same, synced | Opens Markdown viewer |
| Memory | Global memories | `~/.antigem/memory/global/` | same, synced | Folder |
| Memory | Project memories | `~/.antigem/memory/projects/` | same, synced | Folder |
| Sync and tooling | Sync hub | `~/projects/agent-dotfiles/` | none | Folder |
| Sync and tooling | Helpers | `~/helpers/` | `/data/home/helpers/` | Folder |
| Generated copies (folded) | OpenCode, Codex, DSH, AGY rules | `~/.config/opencode/AGENTS.md`, `~/.codex/AGENTS.md`, `~/.dsh/AGENTS.md`, `~/.gemini/AGENTS.md` | same paths | Generated |
| Generated copies (folded) | Skill copies | `~/.config/opencode/skills/`, `~/.dsh/skills/`, `~/.codex/skills/`, `~/.gemini/skills/` | same paths | Generated, folders. Hub skills are overwritten by `sync-skills`; harness-only skills in the same folder are kept |
| Generated copies (folded) | AGY MCP twin | `~/.gemini/antigravity/mcp_config.json` | none | Generated, Keys |

Catalog rules:

- Entry shape: label, optional description, group, phone path, lab path, kind (file or folder), role, badges, optional flag.
- Optional entries hide when absent. Required entries stay with a muted Missing state so a broken setup shows.
- Generated tiles carry a one-line note: "Edit the source and run Sync all; direct edits are overwritten."

### Never listed

Pure credential stores and app internals stay out of the catalog, the search, and the pin picker's suggestions. Picking one by hand from the picker is allowed, with a Keys badge.

- Phone: `~/.codex/auth.json`, `~/.antigem_bridge/csrf_token.txt`, `~/.dsh/.credentials.yaml`, `~/.local/share/keyrings/`, `~/.gemini/jetski-standalone-oauth-token`, `~/.gemini/antigem-accounts/`, `~/.config/antigravity/credential-user-scope`, `~/.config/gh/hosts.yml`, `~/.config/antigem/device-access`, `~/.config/langsearch/config.json`, `~/.config/opencode/service.json`, `~/.local/share/opencode/opencode.db*`.
- Lab: `/data/home/.config/dsh-bridge/token`, `/data/home/.config/dsh-bridge/private_url`, `/data/home/.codex/auth.json`.
- App: `shared_prefs/*.xml`, `files/datastore/auth_prefs.preferences_pb`.

## Data and architecture

All names are proposals; match the codebase style during implementation.

### New code

- `data/core/CoreCatalog.kt`: built-in entries, roles, groups, phone and lab paths, resolved from the real home.
- `data/core/CorePinnedStore.kt`: pins as JSON in SharedPreferences, exposed as `StateFlow`.
- `data/core/CoreStatus.kt`: stat lookup (exists, modified, size, folder count) over `ExplorerSource`, cached in memory per open.
- `ui/core/CoreSidebar.kt`: shell, header, scope switch, tab bar, scrim, animation, Back handling, tab registry.
- `ui/core/CoreTiles.kt`: the shared tile set from the table above.
- `ui/core/CoreCharts.kt`: sparkline, mini bars, ring, heatmap, stacked bars on `Canvas`.
- `ui/core/tabs/`: `OverviewTab.kt`, `FilesTab.kt`, `MemoryTab.kt`, `ActivityTab.kt`, `RunTab.kt`.
- Plumbing phases only: `data/core/UsageStore.kt` (daily token totals), `data/core/CiStatusSource.kt`, `data/core/DriftCheck.kt`.
- Strings in `app/src/main/assets/i18n/en.json`.

### Shared agent status holder

`AgentStatusMenu` in `ui/agents/AgentStatusUi.kt` collects every local and remote backend state itself (OpenCode, Codex, AGY, DSH, Claude, Cloud box). The harness tiles need the same values. Copying that collection into the panel would duplicate a large, fragile block.

Plan: move the per-harness status building out of the composable into one holder (for example `ui/agents/AgentStatusModel.kt`) that both the menu and the panel read. This is a refactor of the menu and gets its own commit and review before any panel tile uses it.

### Existing code to reuse

- `ui/chat/ChatScreen.kt`: header button, panel host, Back priority, drawer exclusion. Nothing else goes into this file; it is already over 5,800 lines.
- `data/files/ExplorerSource.kt`, `FileExplorerApi.kt`, `ExplorerDialogs.kt`: stat, picker, opening, phone and cloud sources.
- `ui/files/FileLinkOpener.kt`, `data/files/IdeFileLauncher.kt`, `ui/components/FileLinkHandler.kt`: open paths.
- `data/memory/MemoryBridgeClient.kt`, `AgentMemory.changes`: Memory tab.
- `ui/agents/AgentSheetUi.kt` (`SegmentedSelector`, `SheetSectionLabel`), `ui/agents/AgentStatusUi.kt` (`AgentMark`, `AgentStatusDot`), `ui/components/AgentPicker.kt` (`accent()`): visual parts.
- Existing terminal output view for the Run tab.
- Existing Settings section routing for Settings links.

### Refresh rules

- Nothing runs while the panel is closed except cheap preference reads.
- On open: stat lookups for the visible tab, memory summary, shared holder values (already live).
- Pull to refresh and the header refresh clear the stat cache and reload the visible tab.
- Plumbing tiles (tokens, CI, drift) load only when visible and only on open or refresh. CI and drift show their last result with its age until refreshed.
- Each tile resolves on its own. One failure never blocks the grid.
- One state holder per tab, owned by the panel host. `ChatViewModel` does not grow.

## Size budget

- Target: about 4,000 to 6,000 lines of Kotlin for all Cheap phases, about 2% of the current ~270,000.
- No new dependencies. Icons are vectors; charts are `Canvas`.
- No change to cold start: the panel composes only when opened.
- Any Plumbing item that grows past about 600 lines or needs a background job gets cut or redesigned.

## Safety and privacy

- Tiles, badges and search use paths and stat metadata only. No file contents are read, except the memory files the Memory tab already reads through the bridge.
- The Never listed set is enforced in the catalog and in pin suggestions.
- Opening goes through existing open paths, so private-path protections stay.
- Run tab: exact command shown, explicit confirm, live output, no chained or hidden commands.
- Scope is explicit on every tile. A phone path never goes to the box, and the reverse.
- TalkBack: tiles read label, role, machine and status. Buttons have descriptions. Touch targets use the app's accessibility helpers.

## Phases

Each phase stays within its files, gets independent review in the batch review flow, and commits locally. Push and APK build happen only on explicit user approval.

1. **Shell and tiles.** Header button, panel frame, scope switch (phone only active), tab registry, tile and chart composables, catalog, stat lookup, Files tab with search and badges.
2. **Shared agent status holder.** Refactor `AgentStatusMenu` to read from it. No visual change to the menu.
3. **Overview (Cheap tiles), Memory tab, Activity stat row and Waiting on you.** Pins with add, rename, remove.
4. **Run tab.** Confirm, live output, last run times.
5. **kirino-lab scope.** Lab paths through the cloud `ExplorerSource` after a live read check on `/data/home`. Read-only first.
6. **Plumbing, all three approved, each its own phase:** 6a usage store and token tiles; 6b CI tile and Live now CI row; 6c drift check. Each can still be dropped if it breaks the size budget.
7. **Later.** Docked split pane on wide screens, pin from Files screen, reorder and hide tiles.

## Verification checklist

- Open and close from header, scrim, close button and Back. Left drawer and panel exclude each other.
- Portrait, landscape, narrow width, dark and light theme, floating chat, gesture and 3-button navigation.
- Grid tiles do not clip labels at the narrowest width; long paths truncate in the middle.
- Harness tiles match the agents menu states for every harness, on both scopes.
- File tile opens the right viewer and Back returns to chat; folder tile opens Files at that path.
- Role badges match the config map: DSH phone shows Copy, lab shows Live; AGY primary is `~/.gemini/config/mcp_config.json`.
- No Never listed path appears in the catalog, search or pin suggestions.
- Memory counts match Settings > Agents > Agent memory; offline shows Retry.
- Run tab never runs without a confirm and always shows output.
- Closed panel causes no extra wakeups or network calls.
- Build runs on GitHub CI after an approved push, then a live check on device.

## Decisions (2026-12-18)

1. The panel lives on the chat screen only. No app-level overlay.
2. The Core button is a Chat Header Icons item, on by default.
3. All three Plumbing items are approved: tokens, CI, drift. Each stays its own phase.
4. The Run tab ships, with the exact command shown, confirm, and live output.
5. The kirino-lab scope shows the same tiles with lab data.
6. Reopening shows the last used tab while the chat lives, otherwise Overview.
7. Pins are files and folders only.

Checked 2026-12-18: `sync-all` runs `sync-skills`, which copies every hub skill into `~/.config/opencode/skills`, `~/.codex/skills`, `~/.gemini/skills` and `~/.dsh/skills`. Skills that exist only in a target are left untouched, so these folders hold hub copies plus harness-only skills.
