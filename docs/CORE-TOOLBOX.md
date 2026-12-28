# Core as a personal developer toolbox

Proposal for the [workspace roadmap](./PLAN-WORKSPACE-2026-12-28.md). Open from the right in LTR using the [drawer interaction](./DRAWER-FOCUS.md). The most important paths are opening a known file, reading the right instructions and starting a familiar command.

## First screen

1. Show workspace and target pills using the chat composer's visual language. Always distinguish Phone from the specific Lab machine. Show a compact pending-action count only when relevant.
2. Put universal search above Quick Run, pinned files, agent memory and recent items. Keep Terminal, Files and Scratchpad reachable. Allow section reordering, collapse, hiding and per-project pinning.
3. Keep Overview, Files, Memory, Activity and Run reachable. On narrow screens collect less-used routes under More. Do not require navigation through a dashboard to launch a saved command.
4. Show cached labels immediately. Dragging must not trigger a filesystem walk, command, terminal creation, cloud connection or provider wake. Keep the blank state useful with Pin a file and Create command.

## Lookup and memory

- Search saved commands, pinned paths, filenames, Markdown headings, memory entries, skills and prompts. Rank current project and exact matches first. Group by type, show machine and relative path, and distinguish identical names.
- Offer project instructions, README, INDEX.md, MEMORY.md, plans, state, global rules and provider configurations when present. Resolve actual names and locations from the catalog and project. Missing files should not be created automatically.
- Separate global, project, provider and recent memories. Show source, scope and modification time. Distinguish configured files from instructions a provider reports as loaded. Show generated copies and their authoritative sources.
- Tap to open the existing viewer or editor on the correct machine. Offer copy path, pin, open containing folder and explicit attach-to-chat. Never automatically insert file contents into a conversation.
- Search cached metadata first. Broader workspace or content search is explicit, cancellable, bounded and respects ignored directories. No credential previews. Refresh stale data on demand and isolate cache keys by account, target and workspace.

## One-tap commands

Each row shows icon, label, machine, directory and Play. Tapping the label inspects the saved definition. Pressing Play launches an eligible saved command directly in a terminal. A long press opens editing, pinning, duplication and removal.

| Field | Behavior |
| --- | --- |
| Name, icon, color, folder, tags | Organize and search shortcuts. Allow drag reordering. |
| Command or multiline script | Preserve line breaks, shell choice and visible source. Keep credentials out of saved arguments. |
| Target and directory | Phone, named Lab or Ask. Bind to current project or explicit path. Resolve and show the final target before execution. |
| Execution | Default to a new terminal. Existing idle terminal and background task are explicit alternatives. |
| Parameters | Prompt for required values before launch. Pass literal arguments safely, avoid interpolating untrusted strings into shell source. |
| Confirmation | Allow immediate execution for reviewed personal shortcuts. Respect existing permission gates. Require review for imports, changed definitions, changed targets and sensitive operations. |
| Result | Running state, elapsed time, exit code when available, terminal link, stop and explicit rerun. Preserve unknown status after a disconnect. |

**Example** — Save “Git changes” with `git status --short`, target Phone and the current project. Press Play once. Open the terminal with one invocation in that project. Closing Core leaves the terminal running. On completion, show its status and a link back. Offer sending selected, reviewed output to chat.

### Execution safeguards

Resolve the target again at launch. Fail visibly if the remote is offline, the directory vanished, or the chosen terminal is busy. Never silently run on the phone instead of Lab. Never send text into an interactive password prompt or a running process. Default to a fresh session when terminal readiness is unknown and let the user choose it.

Create an invocation ID on accepted Play, suppress duplicate taps while launching, and keep ownership with the terminal or task service. Rotation, recomposition, reconnect and opening history cannot replay work. Stop targets only the selected invocation. A cancelled request must not start later. Imported shortcuts stay inactive until reviewed. Export definitions without secrets, trust grants or live session IDs.

## Optional additions

Prompt library, explicitly saved clipboard snippets, private scratchpad, workspace bookmarks, recent agent edits, background tasks, usage, provider limits, Git changes, CI results and Phone/Lab drift. Start with manual refresh for expensive data. Keep context and reasoning pills in chat. Use Core for deeper details.

## Delivery and proof

1. Bind existing catalog, pins and machine-specific openers. Test duplicate paths on two targets, missing files, target switches, stale errors and offline first open.
2. Bind saved commands and terminal execution. Test single launch, double tap, multiline scripts, unusual paths, missing parameters, a busy shell, cancellation, disconnect, rotation and untrusted import.
3. Add memory and index navigation, favorites and recent results. Validate privacy mode, keyboard navigation, accessibility labels and user-controlled ordering.
4. Expand Activity only after confirming no closed-panel polling, no remote wake on drag, bounded metadata work and no retained dashboard after dismissal. Count execution cost separately from the rendering cost of Core.
