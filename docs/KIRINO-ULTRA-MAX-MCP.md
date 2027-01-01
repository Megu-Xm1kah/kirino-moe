# Kirino Ultra Max MCP

Status: DRAFT. Implemented: Phase 0, the headless half of Phase 1 (the command registry is left), `chat_mcp` with
one live transcript per chat in the OpenCode backend, and live UI 2A, 2B and 2C (snapshot with refs, tap, swipe,
key, type, click, wait, find, by-ref click and set text, plus `app_toast` and `app_command`). Planned: the lock,
then shapes 2 and 3.
Owner surface: the aggregated `kirino` endpoint of `AndroidLocalBridgeServer`, shown in the app as **Kirino Ultra Max**.

## 1. What it is

One MCP endpoint that gives an agent the whole app: every granular MCP Kirino already ships (Jarvis, Teams, Android automation, Browser, Terminal, Theme, Notes, Language, Pets, Mini app developer, Network, Google Flow, Plugin developer) plus new groups that expose parts of the app no MCP reaches yet (the UI itself, files and git, models and providers, memory and context, media and voice, privacy and private space, automation, system and environment).

The idea: the same way `theme_mcp` lets an agent re-theme the app, `kirino_ultra_max` lets it operate the app.

## 2. Naming and compatibility

- Wire and config id stays `kirino`. Existing OpenCode/Codex config entries, tokens and grants keep working.
- Display name: **Kirino Ultra Max**. MCP `serverInfo.name`: `kirino_ultra_max`.
- The granular servers keep their own names and can still be added separately.

## 3. Architecture

- Served in-process by `AndroidLocalBridgeServer` at `/kirino/opencode` and `/kirino/codex` (one grant profile each).
- The endpoint is an aggregator: `kirinoMcpCatalog()` asks every group for its tool list; `tools/list` returns only granted tools; `tools/call` routes a tool to the group that owns it.
- Grants are per tool id (`server/tool`), stored in `SharedPreferences` by `KirinoMcpAccess`.
- New tools are added to their source group, never duplicated in the aggregator, so both the standalone server and Ultra Max get them.
- Tool names must be globally unique across groups: the aggregate lists a tool once even when two groups define the same name.

## 4. Tiers

Every tool is classified and the picker shows the tier.

| Tier | Meaning | Examples |
|---|---|---|
| R | Read only, no side effects | list chats, read a file, screenshot |
| W | Changes app state | switch model, edit a note, apply a theme |
| C | Controls the phone or runs code | tap the screen, terminal input, adb shell |
| S | Secrets or private data | clipboard, private space, provider keys |

Rules: S and C tools are never granted by default; destructive tools (delete, uninstall, wipe) need a confirm step beyond the checkbox; secrets are usable but never readable.

## 5. Groups

The picker shows one expandable section per group with a checkbox per tool.

| Group | Covers | Today | Ultra additions |
|---|---|---|---|
| Jarvis | Orchestrator, voice, tasks, timers, chats, models, settings, IDE, GitHub | ~67 tools | Keep as the orchestrator; remove overlaps once canonical groups exist |
| Teams | AI colleagues, teams, tasks, routines, growth | 5 member tools (`team_info`, `team_message`, `team_task`, `team_later`, `team_note`) as an opt-in group; `team_admin_*` stays debug-only on `/team/admin` | Toggleable per harness; never for mini apps (see 8) |
| Android automation | Whole phone through accessibility | 20 tools | Notifications, clipboard, share, brightness, volume, media keys |
| Browser | In-app WebView tabs, refs, trusted input | 18 tools | Extensions, resource blocker, identity, downloads |
| Terminal | Real terminal sessions | list, send, read, create | Kill, resize, tmux, open window, extra keys |
| Theme | Themes, wallpapers, tokens | 12 tools | Font scale, chat wallpaper, home widgets, bubble style |
| Notes | Notes and todo lists | 8 tools | Search, attach as context, export |
| Language | Translation catalogs | 14 tools | Pull from the language repo |
| Pets | Mascots and packs | 16 tools | Animate, store search |
| Mini apps | Build, run, sign, install | 19 tools | Store install, scheduler, background worker, kv/idb, notifications |
| Network | Traffic interception, API client, scripts | `net_*` | Rules edit, pause/resume, per-app picker, consent |
| Google Flow | Flow integration | server exists | Document and test the tool list |
| Plugin developer | WebView extensions and plugins | server exists | Keep out of mini app reach |
| **App control** (new) | The Kirino UI itself, headless and live | none | See 5.1 |
| **Chats** (new) | The chats themselves, without the page | none | See 5.9 |
| **Files and git** (new) | Explorer, editor, projects, checkpoints, git | IDE tools in Jarvis | See 5.2 |
| **Models and agents** (new) | Models, providers, agent accounts and approvals | partly in Jarvis | See 5.3 |
| **Memory and context** (new) | Long-term memory, global context | read/write in Jarvis | See 5.4 |
| **Media and voice** (new) | Media playback, TTS, STT, voice calls, STEM rendering | speak/ask only | See 5.5 |
| **Privacy** (new) | Private space, hidden chats, safe clipboard, confirmations | none | See 5.6 |
| **Automation** (new) | Scheduled prompts, routines, attention | timers only | See 5.7 |
| **X11 desktop** (new) | XFCE/LXQt on Termux:X11, desktop apps, Chromium CDP, display preferences, AI lock | `x11_mcp` (10 tools) | Screenshots, window management, input injection |
| **MCP Manager** (new) | MCP servers of agy, opencode, codex and dsh; Ultra Max grants per harness | `mcp_mcp` (7 tools) | Marketplace installs, server logs, per-tool toggles on the harness itself |
| **System** (new) | Chroot, backups, updates, SSH, PC, X11, virtual screen, REA, EGM, plugins, skills, commands, MCP config, settings, logs | partly in Jarvis | See 5.8 |

### 5.1 App control (`app_mcp`, proposed)

Headless tools act on app objects; live tools act on the visible UI.

| Tool | Tier | Description |
|---|---|---|
| `app_screen` | R | The page shown, the Settings page, the window in front, the page overview, what is pending |
| `app_state` | R | Page, theme, streaming, agents, chat, Settings page, overview, foreground |
| `app_navigate` | W | Open a page, wait for it, report `shown` |
| `app_back` | W | Pop one screen or dismiss a dialog |
| `app_open_settings` | W | Open a Settings page or section, report the page it landed on |
| `app_wait` | R | Wait until a page or a Settings page is the one shown |
| `app_command` | W | `new_chat`, `new_chat_agent`, each reporting whether it applied. A chat's model is `chat_model` |
| `app_toast` | W | Show a short message or attention banner to the user |
| `app_ask` | W | Ask the user with choice cards and return the answer |
| `app_ui_snapshot` | R | Screenshot plus element refs (role, text, bounds, enabled) |
| `app_ui_find` | R | One element by description |
| `app_ui_click` | W | Click a ref |
| `app_ui_type` | W | Set text in a ref |
| `app_ui_scroll` | W | Scroll a ref or the screen |
| `app_ui_key` | W | Back, home, enter, tab |
| `app_ui_wait_for` | R | Wait until text or a ref appears |
| `app_ui_lock` | W | Keep the user's touches out while the agent drives |

Headless first (state-level, works in background), live second (needs the activity in front). Refs follow the browser MCP model: valid until the screen changes.

Implemented (`app_mcp`, `/app`): `app_screen`, `app_state`, `app_navigate`, `app_open_settings`, `app_back`, `app_wait`,
`app_home`. The page-moving tools wait for the UI to apply the change and report `shown` / `opened` instead of
claiming it. `chat_mcp` starts and prompts chats in the background, so the app can be worked without moving the
page. The open Settings page is published from the dialog (`AppUiState.settingsSection`), so `app_screen`,
`app_state`, `app_open_settings` and `app_wait` name it, and `app_back` counts a section going back to its parent.
`app_back` takes the same step as the Back button, including the Settings dialog's own back stack
(through `SettingsBackGuard`), so it does not skip a section's parent or the unsaved-servers prompt. The rest is
Phase 2.

### 5.2 Files and git (`files_mcp`)

Implemented (`files_mcp`, `/files`): only the Kirino-specific tools. Reading and writing files, the project tree,
run configurations, pinning a workspace and git (status, diff, log, branch, stage, commit) are what a coding
harness already does natively, so they are not duplicated here; what only Kirino has is its project checkpoints,
kept by the bridge.

| Tool | Tier | Description |
|---|---|---|
| `checkpoint_list` | R | The tracked projects (also `all=true` or `project="all"`), or one project's checkpoints (agent, chat, title) |
| `checkpoint_restore` | W | Compare a checkpoint first; with `confirm=true` put the files back, then report the files, errors and undo checkpoint |
| `file_diff_show` | R | One changed file's unified diff, optionally opened as a diff tab in the IDE |

`checkpoint_restore` is destructive, so it only previews unless `confirm` is true; the chat itself is not rewound.

### 5.3 Models and agents (`agents_mcp`)

Implemented (`agents_mcp`, `/agents`): `agent_list`, `model_quota`, `model_reasoning` and `agent_approvals`.
`model_list` is not repeated here: `chat_models` (5.9) already lists each harness's models, and `model_set` is
`chat_model`.

| Tool | Tier | Description |
|---|---|---|
| `agent_list` | R | Harnesses (agy, claude, opencode, codex, dsh): enabled, account/login, health, running chats; workspaces with name, path, active and the `project` value `chat_new` takes |
| `model_quota` | R | Remaining usage per harness/account where Kirino tracks it: AGY quota groups and credits, Claude 5h/7d limits, Codex rate limits |
| `model_reasoning` | W | Get or set a chat's (or harness's) reasoning effort; Claude's and OpenCode's thinking switch too |
| `agent_approvals` | R/W | List every pending approval across harnesses; approve or reject one chat's through `chat_approve` / `chat_reject` |

Still planned for this group: `provider_list`, `provider_config`, `local_model_load`, `agent_mcp_config`,
`agent_skills`, `agent_plugins`.

### 5.4 Memory and context (`memory_mcp`, proposed)

| Tool | Tier | Description |
|---|---|---|
| `memory_search` | R | Search remembered facts |
| `memory_read` | R | Read one memory file |
| `memory_write` | W | Save a memory |
| `memory_import` | W | Import an export from another assistant |
| `memory_export` | R | Export all memories |
| `memory_sync` | W | Push or pull from the memory bridge |
| `context_global` | R/W | Read or edit the global context |

### 5.5 Media and voice (`media_mcp`, proposed)

| Tool | Tier | Description |
|---|---|---|
| `voice_list` | R | TTS voices |
| `voice_set` | W | Choose a voice |
| `voice_speak` | W | Speak text (same as `jarvis_speak`) |
| `voice_transcribe` | R | Transcribe a file or live audio |
| `voice_call` | C | Start or stop a voice call |
| `media_open` | R | Show an image or video in the chat |
| `media_control` | C | Play, pause, stop, next |
| `render_stem` | R | Render a chemistry, geometry or chart block |

### 5.6 Privacy (`privacy_mcp`, proposed)

| Tool | Tier | Description |
|---|---|---|
| `space_status` | R | Private space state |
| `space_enter` | S | Request entry (the user authenticates) |
| `space_lock` | S | Lock it now |
| `space_items` | S | List items inside |
| `hidden_chats` | S | List or toggle hidden chats |
| `clipboard_read` | S | Read the clipboard (safe clipboard rules) |
| `clipboard_write` | S | Write the clipboard |
| `confirm_request` | W | Ask the user to confirm an action |

Never exposed: provider keys, passwords, private space keys.

### 5.7 Automation (`automation_mcp`)

Implemented (`automation_mcp`, `/automation`): `schedule_create`, `schedule_list`, `schedule_cancel`,
`routine_trigger` and `attention_post`.

| Tool | Tier | Description |
|---|---|---|
| `schedule_create` | W | Schedule a prompt (into a chat, or a new background chat) or a shell command with `at` (once), `every` (an interval) or `cron` (5 fields) |
| `schedule_list` | R | Pending jobs, soonest first, with the current time and each next run |
| `schedule_cancel` | W | Remove a job by id |
| `routine_trigger` | W | Run a Teams routine now (by id or title), like its Run now button |
| `attention_post` | W | Post an in-app banner, and with `notify` a notification; an optional `chat_id` makes a tap open that chat |

Jobs run while Kirino runs, like Teams routines: exact alarms when Android allows them, otherwise inexact,
and a job that came due while Kirino was closed runs once when it next starts (further missed occurrences are
skipped, never replayed one by one). Each run is taken under a lock: a one-shot is consumed before it runs and a
recurring job gets a lease, so an alarm can never run the same job twice. `schedule_create` adds no runner of its
own: a prompt rides `JarvisDriver` (the chat backend) and a command the app's Linux environment
(`LocalEnvironmentManager`). Mini apps never reach the group (`callMcpInProcess` skips it and it is in
`MiniAppMcpAccess.BLOCKED`).

### 5.8 System (`system_mcp`, proposed)

| Tool | Tier | Description |
|---|---|---|
| `system_chroot` | R/W | Ubuntu chroot status, mounts, packages |
| `system_backup` | W | Create or restore a backup |
| `system_update` | R/W | Check or install an app update |
| `system_storage` | R | Space used by chats, files, models |
| `system_ssh` | C | List, start, stop SSH sessions |
| `system_pc` | C | Pair or connect to a PC server |
| `system_x11` | C | Start or stop the X11 desktop |
| `system_vscreen` | C | Start or stop the virtual screen |
| `system_rea` | R | REA status |
| `system_egm` | R | EGM status |
| `system_androiddev` | R | Android dev manager status |
| `system_skills` | R/W | List, install, remove skills |
| `system_plugins` | R/W | List, install, remove plugins |
| `system_slash_commands` | R/W | List or edit custom commands |
| `system_mcp_servers` | R/W | List, add, remove MCP servers |
| `system_settings` | R/W | Read or change settings |
| `system_logs` | R | Recent logs |
| `system_perf` | R | Performance meter snapshot |

### 5.9 Chats (`chat_mcp`)

The full list is [KIRINO-TOOLS.md](KIRINO-TOOLS.md), with the arguments and recipes.
Every tool works without the page: a chat that is not on screen gets a backend of its own (the way a task's chat
does), so nothing here moves what the user is looking at.

| Tool | Tier | Description |
|---|---|---|
| `chat_list` | R | Chats newest first: id, title, agent, running, `read_only`, model, `project` (folder) and `workspace` (full path), parent, child count, `pinned`, `updated_at_ms`, open approvals, `waiting_question`, `unstarted`, and `depth` when recursive. Filters: `agent`, `running`, `pinned`, `parent` (with `recursive`, every descendant by BFS), `roots_only`, `project` (folder, full path or suffix), `waiting`, `read_only`, `query` (title or id), `model`, `archived` (`active`/`archived`/`all`, overriding `include_archived`), `updated_after` / `updated_before` / `updated_within_minutes`, `limit` / `offset`. `sort`: `recent` (default), `oldest`, `pinned`, `running`, `title` |
| `chat_status` | R | One chat: busy, `read_only`, `pinned`, waiting approvals and questions, on screen, older messages, context used and limit when the backend has them |
| `chat_messages` | R | A chat's messages, newest first, with tool calls and waiting questions on request |
| `chat_models` | R | The harnesses and the models each offers now, the selected one marked |
| `chat_kv` | W | A tree-scoped blackboard: get, set, list or delete one entry for handoffs across a chat tree |
| `chat_prompt` | W | Send a prompt into a chat, on screen or not; it carries `[from <agent> chat <id>]` and can ask for a `reply_to` callback. `images` (absolute paths of local image files, at most 8, checked and shrunk first) go with the prompt, and the input box's own attachments are never read or cleared. `read_only` marks or clears viewer mode (omitted: unchanged), and never blocks the prompt |
| `chat_stop` | W | Stop a chat's turn, on screen or not |
| `chat_new` | W | Start a chat in the background under `parent`, prompt it at once, page stays; `title` names it at once (auto-titling keeps it), `effort` starts it at a reasoning level, `mode` in a chat mode, `read_only` starts it in viewer mode, `reply_to` calls back when it settles. With no prompt it is local until its first turn, so it is not in the list yet |
| `chat_reparent` | W | Move one chat under another in the sidebar tree, or detach it to a root; refuses self-parent and loops |
| `chat_stop_tree` | W | Stop a chat and every running chat under it |
| `chat_compact` | W | Compact one chat's context through its live backend |
| `chat_pending` | R | Every approval and waiting question in a chat's subtree |
| `chat_results` | R | The latest assistant message and state of several chats |
| `chat_wait` | R | Wait until any of several chats goes idle or starts waiting (at most 20 s) |
| `chat_model` | W | Switch one chat's model by id, then say whether its turn survived |
| `chat_mode` | W | Read a chat's or harness's modes and the current one (OpenCode agent, Codex/DSH plan, Claude plan / manual), or switch a chat's mode; approval policies are never modes |
| `chat_open` | W | Show one chat by id (it moves the page) |
| `chat_fork` | W | Copy one chat by id and show the copy (it moves the page) |
| `chat_delete` | W | Delete one chat by id (the id is required) |
| `chat_rename` | W | Rename one chat by id |
| `chat_archive` | W | Archive or unarchive one chat by id |
| `chat_pin` | W | Pin a chat to the top of the sidebar or unpin it by id (only top-level chats pin) |
| `chat_approve` | W | Approve the tool calls a chat waits on, all or one by name |
| `chat_reject` | W | Reject the tool calls a chat waits on, all or one by name |
| `chat_search` | R | Find chats by a word in their title or agent |

For phone AGY, `chat_prompt` and `chat_new` with text and `reply_to` require bridge turn receipts.
An immediate dispatch can notify the receiver once per new group of pending permission keys.
Manual approval leaves the watch active. A successful `end_turn` sends one completion with the same
`prompt_seq`, its `done_seq` and any reply from that interval. A queued dispatch
(`queue_if_busy=true`, `queued=true`) reports only completion and includes `queue_id`.

Watches run in memory for up to two hours. Cancellation, scope changes or an unverifiable receipt
can prevent delivery. The app retries transient reads and waits for a busy receiver.
It never repeats a send after an uncertain acknowledgement. Use `chat_status` and `chat_messages`
to check a missing result.

### 5.10 Teams (`team_mcp`)

The five member tools are one opt-in Ultra Max group (`team_info`, `team_message`, `team_task`, `team_later`,
`team_note`), and they stay on `/team` and `/team/s/<token>` for member sessions. `team_admin_*` is debug-only on
`/team/admin` and never aggregated.

| Harness | How a member's session gets the tools | Where the entry shows |
|---|---|---|
| Claude Code | per-process `--mcp-config` (`mcpServers.team`, `/team/s/<token>`) | not on the MCP page |
| Codex | per-thread `config.mcp_servers.team` (`/team/s/<token>`) | not on the MCP page |
| OpenCode | shared `antigem_team` server (`/team`), allowed only to the hidden crew agent | MCP page, gated by the Teams grant |
| Antigravity | one global `antigem_team` entry (`/team`) plus the `me` token | MCP page, gated by the Teams grant |
| DeepSeek Harness | one global `antigem_team` entry (`/team`) plus the `me` token | MCP page, gated by the Teams grant |

The grant is on by default for the three per-session harnesses and off until the user allows it for the two global
ones; the Team room banner enables a missing one in one tap. Normal chats on the per-session harnesses get no team
tools (`antigem_team_*` is denied outside the hidden agent), and on the global two the entry exists only while the
grant is on.

### 5.11 X11 desktop (`x11_mcp`)

Implemented (`x11_mcp`, `/x11`): the XFCE/LXQt desktop on Termux:X11 (display :0), the Chromium DevTools port, Termux:X11 display preferences, and the AI lock overlay. It is an opt-in Ultra Max group (not in the Orchestrator bundle), classified sensitive, and never reachable from a mini app.

| Tool | Tier | Description |
|---|---|---|
| `x11_status` | R | Running, runtime (`chroot`/`termux`), desktop, installed desktops and browsers, Termux:X11 installed, CDP on :9222 ready, display, AI lock and overlay state, last message, log tail |
| `x11_start` | C | Start the desktop (optional `desktop`, `open_display`, `timeout_seconds`) and wait until the start settles |
| `x11_stop` | C | Stop the desktop, release the AI lock, wait until it stopped |
| `x11_restart` | C | Stop, then start again |
| `x11_open_display` | W | Bring Termux:X11 to the foreground |
| `x11_launch_chrome` | C | Launch Chromium (optional CDP port, fullscreen/maximized) or Firefox on :0; report `cdp_ready` |
| `x11_launch_app` | C | Run any program on :0, detached, in the active runtime |
| `x11_prefs` | W | Apply Termux:X11 preferences (`fullscreen`, `hideCutout`, `displayResolutionMode`, `displayScale`, `touchMode`, …) |
| `x11_lock` | C | Show the glowing AI border and the "AI controlling X11 · Take control" pill; optionally block touches outside the pill |
| `x11_unlock` | W | Release the AI lock overlay |

The overlay is a plain Android window over Termux:X11: without the "draw over other apps" permission the lock is still tracked (the agent can work), but `x11_lock` reports `overlay_visible: false, needs_overlay_permission: true`. Tapping **Take control** unlocks at once, so the user always keeps the screen.

### 5.12 MCP Manager (`mcp_mcp`)

Implemented (`mcp_mcp`, `/mcp`): the MCP servers of Kirino's harnesses (`agy`, `opencode`, `codex`, `dsh`) and the Kirino Ultra Max grants. It is an opt-in Ultra Max group (not in the Orchestrator bundle), classified sensitive, and never reachable from a mini app. It writes each harness through the same APIs its settings page uses, and prints header/environment values redacted (`Authorization`, `X-Api-Key`, `*token*`, `*secret*`, `*key*`, …).

| Tool | Tier | Description |
|---|---|---|
| `mcp_list` | R | Servers of one harness or all: name, transport (`stdio`/`http`/`sse`), enabled, status, command/args or URL, tool count where known, redacted headers/env |
| `mcp_upsert` | S | Create or replace a server: `command` (+`args`, `env`) or `url` (+`headers`); transport inferred, `enabled` optional |
| `mcp_toggle` | S | Turn a server on or off. Refuses `kirino`/`mcp_mcp` without `force_self=true` |
| `mcp_delete` | S | Delete a server. Refuses `kirino`/`mcp_mcp` without `force_self=true` |
| `mcp_refresh` | S | Reload a harness (AGY daemon, Codex MCP reload) and report the current servers; OpenCode and dsh re-read their config |
| `mcp_kirino_groups` | R | Groups of the Kirino profile with enabled/total counts, whether all are on, and the presets (`orchestrator`, `read_only`, `app_control`, `all`, `none`) |
| `mcp_kirino_set` | S | Apply a preset, add/remove groups, add/remove tools. Dropping `mcp_mcp` needs `force_self=true` |

The `orchestrator` preset is the same bundle as the picker's: `chat_mcp`, `agents_mcp`, `automation_mcp`, `files_mcp`. `read_only` and `app_control` skip strictly opt-in groups (`mcp_mcp`), and `app_control` skips every sensitive tool, so `mcp_mcp` stays strictly opt-in. Claude is not a Kirino Ultra Max profile: it manages its own MCP settings.

## 6. Picker UX

Kirino Ultra Max shows first on every agent as one hero card (`KirinoUltraMaxHero`): its glyph, a `Recommended`
chip, and the tools it has on. The free tool picker is now offered on OpenCode, Codex, DSH and AGY, each with its
own grant profile (`/kirino/opencode`, `/kirino/codex`, `/kirino/dsh`, `/kirino/agy`). AGY still lists its servers
with one shared `McpServerRow` (name, transport, status, switch, Edit, Remove, Refresh, and a details expand;
AGY's URL, headers, cwd, error and tools accordion live in that slot). Saving grants reconnects a running OpenCode server so it lists them, unless a turn is active or the server is off (then they apply when it is turned on).
The picker marks each tool R, W, C or S,
counts tiers per group, and the Read only and App control presets show their counts.


One dialog, title **Kirino Ultra Max**:

- Search filters tools by name and description; matching sections expand automatically.
- Presets: **Read only**, **App control** (everything not C/S), **Everything**.
- One expandable section per group: name, enabled count, select/clear section, read-only shortcut.
- Each tool row: checkbox, name, one-line description, tier badge.
- Unavailable groups are shown with their error instead of disappearing.
- Grants save per profile with rollback if the connection fails (already implemented).

## 7. Graceful fallback contract

One broken group never breaks the whole thing:

- Catalog: each group is read in its own `runCatching`; failures are reported as unavailable and the rest are returned.
- `tools/list`: each granted group is read in its own `runCatching`; a failed group contributes zero tools.
- `tools/call`: a disabled or unknown tool returns a JSON-RPC error; the connection stays open.
- Picker: a partially loaded catalog still lists every healthy group; the retry button only appears when the catalog itself could not be read.
- Save: grants are only kept if the endpoint connects; otherwise the previous grants are restored.

## 8. Security

- Localhost bind only, token header `X-Kirino-Mcp-Key`, per-profile grants.
- Sensitive groups (terminal, Android, browser, app control live, privacy) require explicit grants.
- Hardware-backed secrets stay out of reach: the agent can request, the user authenticates.
- Destructive actions need a confirmation round trip.
- Mini apps never reach Jarvis, app control, developer servers, Teams, or the agent accounts: `team_mcp` and
  `agents_mcp` are skipped by `callMcpInProcess` and listed in `MiniAppMcpAccess.BLOCKED` (Teams also under the
  member-session names `team` and `antigem_team`).
- Teams tools still check the caller on every call: the path token, `me`, or OpenCode's `_meta` session id must name a
  member, and only while that member's turn runs. A grant in Ultra Max is not an identity.

## 9. Parallel use

The app has one page state and one attached chat per agent backend today: an agent that moves the page moves the
user's screen, and a second chat takes the attached slot. Three shapes, built one at a time, remove that.

| Shape | What it gives | Work |
|---|---|---|
| 1. Workspace | Chat tools (`chat_list`, `chat_new`, `chat_prompt`, `chat_status`, `chat_messages`, `chat_stop`) and per-chat backend state: the agent works chats, never the page, and a chat keeps streaming while the user reads another. | The tools, then the backend state keyed by chat id. |
| 2. Window | The agent's own chat window (the floating chat hosts it), visible but separate from the main window. | A second chat wired for real on shared backends. Plan: [15-agent-window.md](chat_fixes/15-agent-window.md). |
| 3. Display | A virtual display (vscreen or X11) running the app, so the live UI tools drive a screen the user is not on. | The display plus input routing. |

Shape 1 is `chat_mcp`: it ships with the chat tools, and a chat that is not on screen gets its own backend
(`JarvisDriver.create` and `JarvisDriver.send`), so the page never moves. What is left of shape 1 is one streaming
turn per chat inside a single backend, which today has one attached chat.

Shape 1 comes first, because every app_mcp tool is state-level already. A chat is not a screen: `ChatViewModel`
lives in the process (`ChatViewModelHolder`), each backend streams in `backendScope` (`viewModelScope`), and
`ChatScreen` only reads those flows. A turn already keeps running when the page is left, and `JarvisDriver.send`
prompts a chat without selecting it. What is still missing is two live streams inside one backend: it holds one
`transcript` and one `attachedId`, so the screen's backend keeps one chat at a time.

## 10. Phases

1. **Phase 0 (this change):** rename to Kirino Ultra Max, picker search/presets/tiers, per-group fallback, this spec.
2. **Phase 1 (partly done):** app control headless. Done: screen, state, navigate, settings, home, back, wait,
   truthful results and `app_command` (new chat, new-chat agent). Remaining: more commands, if any are needed.
3. **Phase 2:** app control live. 2A, 2B and 2C done (snapshot with element refs, tap, swipe, key, type, click,
   wait, find, click and set text by ref); next the lock. Plan: [live-ui-mcp.md](live-ui-mcp.md).
4. **Phase 3:** files and git, memory and context.
5. **Phase 4:** media and voice, automation, privacy, system.
6. **Phase 5:** dedupe Jarvis overlaps, presets tuned by usage, grant import/export.
7. **Parallel use:** shape 1 (chat tools done; per-chat state inside one backend left), then shape 2 (agent window),
   then shape 3 (virtual display).
