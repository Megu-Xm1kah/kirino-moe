# Right sidebar: the Core panel

Status: DRAFT for design review. Date: 2026-12-18. No implementation yet.

## Summary

Add a right-edge sidebar to Kirino that opens over the chat. It is a working hub for the user's core agent setup: labeled config files, pinned files, memory, harness status, connections, and maintenance shortcuts. Files are the first view and stay the default. Other views live behind a small view switcher inside the same panel.

The panel is a launcher and overview. It reuses the existing editor, Markdown viewer, Files screen, Agent memory screen, and Settings pages for all reading, editing, and managing. It does not create a second file manager, editor, or settings app.

## Problem

Core setup files are spread across many hidden folders (`~/.agents`, `~/.config/opencode`, `~/.antigem`, `~/.codex`, `~/.local/share/dsh`, `~/.gemini`, `~/.antigem_bridge`, helper scripts). Finding the right file means remembering paths or digging through Files. The information a user needs while working with agents is also split across Settings pages, memory, harness configs, and sync scripts. There is no single glance-and-jump surface next to the chat.

## Goals

- One-tap access from chat to a labeled list of core setup files.
- Clear grouping, search, live availability, and badges for generated files and files that can contain keys.
- User can add files or folders with a custom label and manage them.
- Room for other core views in the same panel: memory, stack status, MCP/connections, maintenance.
- Reuse existing screens and file plumbing wherever possible.
- Work on phone first, with a clean path to a Kirino-lab scope later.

## Non-goals

- Rebuilding the IDE editor, Files screen, or Settings pages inside the sidebar.
- Editing memory or configs with new APIs when existing screens already do it.
- Running shell commands silently or adding automation actions in the first version.
- Full Kirino-lab remote editing before phone behavior is solid.
- Searching or indexing secret file contents.

## Product shape

### Entry point

- A small icon button in the chat header, next to the project pill, opens the panel. Keep it always visible on the chat screen, including floating chat if the layout allows.
- The icon is the single entry point in v1. A settings toggle to hide it or an entry in the configurable Chat Header Icons list can come later.
- Opening the sidebar closes any open chat header menu and does not fight the left chat drawer. If the left drawer opens, the right sidebar closes, and the reverse.

### Panel behavior

- Right-edge overlay with a scrim over the chat, not a permanent split pane on phones.
- Width: `min(380.dp, 88% of screen)` in portrait. In landscape or on wide windows it can stay capped at about 380 to 420dp. Docking as a true split pane is later.
- Slides in from the right; tap scrim, close button, or Back closes it. Back handling in the sidebar has priority over chat-level Back handlers.
- Covers status and navigation bars safely with proper insets. Uses the app's current Material theme colors and shapes; no new palette.
- Header: small tinted icon, title for the active view (or "Core"), and close button. The Files view adds a `+` add action. A horizontal view switcher sits under the header and can scroll if needed.
- State: remember the active view while the chat lives. On a fresh open, default to Files. Search text resets when the panel closes. Whether the last selected view persists across app restart is an open question.
- Loading: render the frame and list immediately; statuses and counts settle in. Every view needs loading, empty, offline, and error states.

### Views and switcher

Proposed view IDs and order:

1. **Files** (default, v1)
2. **Memory** (v1)
3. **Stack** (next)
4. **MCP** (later, read-only directory first)
5. **Actions** (later, shortcuts first)

The shell owns the view switcher, header, animation, scrim, Back handling, and view selection. Each view is its own composable with its own scroll state and data loader. Adding a view should require registering one entry, not editing the shell. Later tests may rename or merge views after review.

## Views

### 1. Files (v1, default)

The original request. A curated catalog of core config files plus user-pinned files and folders.

#### Built-in catalog

Paths are relative to the real home directory at runtime and displayed with `~`. Generated files are labeled as generated so it is clear `sync-all` overwrites direct edits.

| Group | Label | Path | Notes |
| --- | --- | --- | --- |
| Rules | Core agent rules | `~/.agents/AGENTS.core.md` | Source of shared rules |
| Rules | Harness rule deltas | `~/.agents/harness/` | Folder |
| Rules | OpenCode rules (generated) | `~/.config/opencode/AGENTS.md` | Generated |
| Rules | Codex rules (generated) | `~/.codex/AGENTS.md` | Generated |
| Rules | DSH rules (generated) | `~/.dsh/AGENTS.md` | Generated |
| Rules | AGY rules (generated) | `~/.gemini/AGENTS.md` | Generated |
| Harnesses | OpenCode config | `~/.config/opencode/opencode.jsonc` | Keys badge |
| Harnesses | OpenCode bridge config | `~/.antigem_bridge/opencode/opencode.json` | Generated, keys badge |
| Harnesses | DSH config | `~/.local/share/dsh/config.json` | Keys badge |
| Harnesses | Codex config | `~/.codex/config.toml` | Keys badge |
| Harnesses | AGY MCP config | `~/.gemini/antigravity/mcp_config.json` | Keys badge; twin at `~/.gemini/config/mcp_config.json` |
| Harnesses | Claude settings | `~/.claude/settings.json` | Optional, hidden when absent |
| Skills and commands | Skills hub | `~/.agents/skills/` | Folder |
| Skills and commands | Custom slash commands | `~/.antigem/commands/` | Folder |
| Skills and commands | OpenCode slash commands | `~/.config/opencode/commands/` | Folder |
| Memory | Memory index | `~/.antigem/memory/INDEX.md` | Opens Markdown viewer |
| Memory | Global memories | `~/.antigem/memory/global/` | Folder |
| Memory | Project memories | `~/.antigem/memory/projects/` | Folder |
| Sync and tooling | Sync all | `~/.local/bin/sync-all` | Script |
| Sync and tooling | Sync agent rules | `~/.agents/sync-agents` | Script |
| Sync and tooling | Kirino-lab bundle script | `~/helpers/sync-kirino-lab-bundle.sh` | Script |

Catalog rules:

- Every row has a label, optional one-line description, path, group, scope (`PHONE` or `KIRINO_LAB`), kind (file or folder), and badges.
- Optional built-ins stay hidden when the path does not exist. Required built-ins remain visible with a muted "missing" state so a broken setup is noticeable.
- Always exclude pure credential stores from the default list: `.codex/auth.json`, `~/.antigem_bridge/csrf_token.txt`, `.dsh/.credentials.yaml`, and similar. Configs that contain provider keys stay in the list with a "Keys" badge.
- Start with phone paths. Kirino-lab paths use the same entry shape and copy with a scope chip when remote read/write is verified.

#### Rows and actions

- Row: icon by kind, bold label, muted path on a second line (middle truncation), right side shows status pill or chevron.
- A file row opens the existing file opener. Text/code goes to the existing editor, Markdown can go to the existing viewer with an Edit in IDE action. Close the sidebar before navigating so Back from the editor returns to chat.
- A folder row opens the existing Files screen at that folder. If the Files screen needs a small "open at folder" route, add one instead of duplicating the explorer.
- Row overflow: Copy path, Open containing folder (when supported), and for custom rows Rename and Remove. Built-in hide/show can come later.
- Status line: "Modified Dec 18", size for files, item count for folders when cheap, "Missing" when absent. No file contents are loaded to build the list.
- Search filters label, description, and path locally. Search is case-insensitive and does not read file contents.

#### Adding files and folders

- In the Files view, `+` opens a small choice for file or folder, then the existing picker dialog.
- After selection, show a label field prefilled with the file or folder name, and save to an "Added by you" group.
- Custom entries persist as label, path, scope, kind, order, and added time in SharedPreferences JSON. No database.
- Duplicate paths select or highlight the existing entry instead of adding a second copy.
- A pinned path that no longer exists stays visible with a "Missing" badge and a Remove action.
- Later: pin from the Files screen or file viewer overflow menu, reorder custom rows, hide built-ins, and allow non-file pins (Settings page shortcut, URL) if the model stays clean.

### 2. Memory (v1)

A quick overview and lookup for agent memory, using the same `MemoryBridgeClient` the Agent memory settings screen already calls.

- Summary row: total memories, count of "always" memories, number of project folders.
- Group by "Always" then project groups, matching the existing Agent memory screen. Each row shows description, project or "all projects", passive/always chip, and updated date.
- A search field can call `MemoryBridgeClient.search` and show matching memories. Chat-history matches can be omitted in the sidebar; history search still lives in Settings -> Agents -> Agent memory.
- Tapping a memory can open its text in a read-only Markdown preview or its file in the existing viewer. Editing, adding, deleting, and changing settings stay in the existing Agent memory screen.
- Header or footer links: "Manage memories" (opens the existing Agent memory settings page), "Open INDEX.md", and "Open memory folder".
- Loading and offline states are required: if the bridge is unreachable, show an error with Retry and the file/settings shortcuts instead of stale or fake counts.
- Refresh when the panel opens, when the agent memory changes counter bumps, and on manual pull or retry if cheap.

### 3. Stack (next)

A read-only environment overview with links. Good for answering "what is running, which model/harness is where, and where is its config?"

- **Harness cards** for OpenCode, Codex, AGY, DSH, and Claude Code. Show installed or not installed, and current default model/agent only where an existing preference or manager already exposes it cheaply. Do not guess missing values.
- Each card actions: open its main config, open its rules file, open its Settings page. A missing harness shows "Set up" linking to the existing setup screen.
- **Connection card**: current target (this phone or Kirino-lab), local bridge/server status, and a link to the Servers settings page. Read-only in the sidebar; start/stop and switching stay in Settings.
- **Memory status** can appear as a small chip or row (On/Off and list limit) with a link to Memory or Settings. Keep it read-only so there is one owner for each switch.
- Data comes from existing preferences, bridge state, and manager APIs. If a value cannot be fetched cheaply, omit it instead of adding a new polling loop.

### 4. MCP (later, read-only directory first)

A concise place to see MCP and connection setup without hunting across harness files.

- First version: labeled shortcuts to the MCP config files per harness, the Kirino MCP server/grants entry, and the existing Settings -> MCP page. Connection status for phone bridge and Kirino-lab if already available.
- Later, if the existing MCP settings data can be normalized cheaply, show configured servers with per-harness scope and a jump to the owning settings page. Editing MCP remains in the existing Settings pages.
- Avoid parsing arbitrary config dialects in the sidebar unless the data is already normalized elsewhere.

### 5. Actions (later, shortcuts first)

A maintenance view for sync and core scripts.

- v1 of this view lists the sync/tooling scripts with labels, short descriptions, paths, and last modified dates. Tapping opens the script in the editor or runs nothing.
- Later, guarded actions such as running `sync-all` can be added only with: exact command shown before running, explicit confirmation, visible live output, and a clear note of which generated files can change. No silent actions. Whether command execution belongs here at all is open for review.

### Optional: Overview or Pinned home

If the view list grows, add an Overview view with pinned files, recent opened items, status chips, and shortcuts into each view. Do not add it in v1: opening straight to Files matches the original request and keeps the list immediate.

## Data and architecture

All names below are proposals; adjust to fit the codebase style during implementation.

### New code areas

- `data/core/CoreCatalog.kt`: built-in entries, groups, path resolution from the real home directory, scope, kind, badges, generated and optional flags.
- `data/core/CorePinnedStore.kt`: custom entries persisted as JSON in SharedPreferences, exposed through `StateFlow`.
- `data/core/CoreStatus.kt`: status lookup (exists, modified, size, folder count) over `ExplorerSource` for phone paths; cloud lookup only when a Kirino-lab scope exists.
- `ui/core/CoreSidebar.kt`: shell, header, view switcher, scrim, animation, Back handling.
- `ui/core/CoreFilesView.kt`, `CoreMemoryView.kt`, plus later `CoreStackView.kt`, `CoreMcpView.kt`, `CoreActionsView.kt`.
- Small string block in `app/src/main/assets/i18n/en.json` for labels, descriptions, and states.

### Existing code to reuse and touch

- `ui/chat/ChatScreen.kt`: add header button, panel state, Back priority, close on navigation, and avoid overlap with the left `ModalNavigationDrawer`.
- `data/files/ExplorerSource.kt`, `FileExplorerApi.kt`, `ExplorerDialogs.kt`: status checks, picker dialog, file/folder opening. Existing phone, bridge, and cloud sources already cover the needed machines.
- `ui/files/FileLinkOpener.kt`, `data/files/IdeFileLauncher.kt`, `ui/components/FileLinkHandler.kt`: file open path, Markdown viewer, IDE editor integration.
- `data/memory/MemoryBridgeClient.kt`, `AgentMemory.changes`: Memory view data.
- Existing agent preferences, harness install state, and `AgyBridgeService` status flows for Stack.
- Existing settings section routing for "Open settings" links.

### State and refresh rules

- One small state holder per view (StateFlow or Compose state backed by a repository), owned by the sidebar host. Do not grow `ChatViewModel`.
- File statuses refresh when the sidebar opens and on explicit refresh. Avoid polling while closed. Apply a short in-memory cache for stats and clear on refresh.
- Memory loads on first open of its view and when `AgentMemory.changes` changes.
- Status failures never block the row list. Each row resolves independently.
- Custom pin changes update immediately and persist synchronously enough to survive process death.
- No work happens while the sidebar is closed except cheap preference loads.

## Safety and privacy

- No file contents are read to list, search, or badge entries. Only paths and stat metadata.
- Configs that often hold keys get a "Keys" badge. Pure credential stores are left out of defaults. There is no special friction for opening configs the user explicitly taps, since they already have full access to Files.
- Opening uses existing file open paths so private-path external-open protections stay in effect.
- Picker-added entries show the badge by path/name heuristic and can be renamed or removed.
- No automatic writes or shell commands in v1. Any later action must be explicit, confirmed, and show its output.
- Scope is explicit on every entry. A phone path is never accidentally sent to a remote host.
- TalkBack labels for rows include label, file/folder, and status. Buttons have content descriptions. Touch targets meet the app's existing accessibility helper rules.

## Phased delivery

1. **Foundation and Files list:** catalog, path resolution, status lookup, pinned store, shell, view switcher, chat header entry, Files rows and open actions, search, badges. Commit.
2. **Add and manage pins:** picker flow, label prompt, duplicates, custom group rows, rename/remove/copy path, missing state. Commit.
3. **Memory view:** summary, grouped list, search, preview, links to Agent memory and index files, offline states. Commit.
4. **Stack view:** harness cards, connection card, deep links to files and Settings. Commit.
5. **Later:** Kirino-lab scope after a live read/write check to `/data/home`, MCP view, Actions view, pin from Files, reorder/hide, adaptive docked layout.

Each phase stays within its listed files, gets independent review, and commits locally. Pushing and building the APK happen only on explicit user approval through the normal CI flow.

## Verification checklist

- From a chat, open and close the sidebar from the header, scrim, close button, and Back.
- Opening the left drawer closes the right sidebar; opening the right sidebar closes the left drawer.
- Portrait, landscape, narrow width, dark and light theme, and floating chat if supported.
- File row opens correctly in the existing viewer/editor and Back returns to chat; folder row opens Files at the path.
- Add file and add folder flows work from phone paths; duplicate and permission errors are handled; pins persist after app restart and rename/remove works.
- Search filters labels and paths; no matches state is clear.
- Missing required built-in, hidden optional built-in, generated badge, and keys badge render correctly.
- Memory counts and search match Settings -> Agents -> Agent memory; bridge offline shows Retry and shortcuts.
- Stack cards open the correct config, rules, and settings pages; absent harness links to setup.
- TalkBack reads rows sensibly; no clipped labels or overlap with status/navigation bars.
- Build verification runs on GitHub CI after an approved push, then APK install and live check.

## Open questions for reviewers

1. Should the sidebar live only on the chat screen in v1, or be hoisted to an app-level overlay usable from every page?
2. Is a fixed header icon next to the project pill acceptable, or should this be an optional item in Chat Header Icons?
3. Is the split of v1 (Files + Memory) right, or should Stack ship in v1 and Memory move to phase 3?
4. Should generated rule copies and bridge-generated configs appear in the default catalog, or only the source-of-truth files?
5. Is a "Keys" badge enough for configs with secrets, or should those rows require a tap-to-reveal confirmation even though Files does not?
6. Tap-to-open full screen in the existing editor is recommended. Is there value in an inline read-only preview for Markdown/JSON inside the panel?
7. What is the right label for the panel: "Core", "Core configs", "Workspace", or something else?
8. Should custom pins allow arbitrary labels and order, folders only, or eventually non-file shortcuts (URLs, settings pages)?
9. For Kirino-lab entries, is read-only viewing acceptable first, or must editing remote configs work in the same release?
10. Which view, if any, should be the return state when reopening the panel: always Files, or last used view?
