# Kirino tools: catalog and recipes

Every tool the `kirino` endpoint serves, in two groups. Each tool carries tags instead of one tier: Access
(`Reads` or `Writes`), Surface (`App`, `Chats`, `Screen`) and `Private` for sensitive data. An argument in bold is
required.

## app_mcp: the app itself (20)

| Tool | Access | Arguments | Does |
|---|---|---|---|
| `app_screen` | Reads | surface | Page, Settings page, foreground, overview, pending request |
| `app_state` | Reads | surface | Page, theme, streaming, agents, chat, Settings, overview, foreground |
| `app_navigate` | Writes | **page**, wait_ms | Switch page, wait for it, report `shown` |
| `app_open_settings` | Writes | **section**, wait_ms | Open a Settings page, report the page it landed on |
| `app_back` | Writes | wait_ms | One level back, the Back button's steps |
| `app_wait` | Reads | page, section, timeout_ms | Wait for a page or a Settings page |
| `app_home` | Writes | wait_ms | Back to the chat page, pending requests dropped |
| `app_toast` | Writes | **text** | One short line inside the app |
| `app_command` | Writes | **name**, value | `new_chat`, `new_chat_agent` |
| `app_ui_snapshot` | Reads | max_width | Picture of the screen plus its size, page, PNG size and `nodes` |
| `app_ui_tap` | Controls | **x**, **y** | Tap a pixel of the last snapshot |
| `app_ui_swipe` | Controls | **x1**, **y1**, **x2**, **y2**, ms | Swipe across the screen |
| `app_ui_key` | Controls | **key** | `back`, `enter` or `home` |
| `app_ui_find` | Reads | **query**, limit | Elements by text, with a ref each |
| `app_ui_click_ref` | Controls | **ref** | The element's own click, or a tap in its middle |
| `app_ui_set_text_ref` | Controls | **ref**, **text** | Put text into the field by `ACTION_SET_TEXT`; empty clears it |
| `app_ui_type` | Controls | **text** | Paste into the field the user is in |
| `app_ui_click` | Controls | **x**, **y** | Tap, then report whether the page changed |
| `app_ui_wait` | Reads | for, timeout_ms | Wait for a page change or a picture change |
| `app_ui_scroll` | Controls | **ref**, direction | Scroll the element by its own scroll action, then refs are dropped. Snapshot nodes say `scrollable` |

Every tool also carries its Surface in the picker: `App`, `Chats` or `Screen`, and `Private` when it reads
sensitive data.

Live tools (`app_ui_*`) need the app in front and a window to copy. The element refs need the accessibility
service (Settings, Android automation) as well, and the tools say which one is missing. Refs last until the next
snapshot or find.

## chat_mcp: the chats (25)

| Tool | Access | Arguments | Does |
|---|---|---|---|
| `chat_list` | Reads | agent, running, parent, include_archived, limit, offset | Chats with id, title, agent, running, model, project, `parent`, `child_count`, approvals, `waiting_question` |
| `chat_search` | Reads | **query**, limit, offset | Find chats by title or agent; rows carry `parent` and `child_count` |
| `chat_status` | Reads | id | Busy, waiting approvals and questions (prompt, options), screen, older messages, streaming, `context_used` / `context_limit` when the live backend has them |
| `chat_messages` | Reads | id, limit, offset, from_end, role, include_tools, include_thoughts, max_chars | A chat's messages, cut and marked; a waiting question's prompt and options with `include_tools` |
| `chat_new` | Writes | agent, **parent**, text, project, model, reply_to | Start a chat in the background under `parent`, page stays; refuses a tree deeper than 4 or over 30 chats |
| `chat_reparent` | Writes | **id**, parent | Move a chat under another in the sidebar tree, or detach it to a root; refuses self-parent and loops |
| `chat_stop_tree` | Writes | **id** | Stop a chat and every running chat under it |
| `chat_compact` | Writes | **id** | Compact a chat's context through its live backend |
| `chat_pending` | Reads | id | Every approval and waiting question in a chat's subtree, in one call |
| `chat_results` | Reads | **ids**, max_chars | The latest assistant message plus busy/waiting state, for several chats |
| `chat_wait` | Reads | **ids**, timeout | Wait until any chat goes idle or starts waiting (at most 20 s) |
| `chat_models` | Reads | agent, limit | The harnesses and the models each offers now, the selected one marked |
| `chat_kv` | Writes | **op**, key, value, root | A blackboard shared by a chat tree: get, set, list or delete one entry |
| `chat_prompt` | Writes | **text**, **from**, id, reply_to | Send into a chat, on screen or not; the prompt carries `[from <agent> chat <id>]` |
| `chat_stop` | Writes | id | Stop a turn, on screen or not |
| `chat_model` | Writes | **id**, **model** | Switch a chat's model, report `turn_kept` |
| `chat_open` | Writes | **id** | Show a chat; moves the page |
| `chat_open_window` | Writes | **id** | Open the floating window on that chat; both windows show it until W4 |
| `chat_fork` | Writes | **id** | Copy a chat and show the copy; moves the page |
| `chat_rename` | Writes | **id**, **title** | Rename a chat |
| `chat_archive` | Writes | **id**, archived | Archive or unarchive |
| `chat_delete` | Writes | **id** | Delete a chat for good |
| `chat_approve` | Writes | **id**, tool | Approve waiting tool calls, all or one |
| `chat_answer` | Writes | **answers**, id, tool | Answer the question a chat waits on, one string per question |
| `chat_reject` | Writes | **id**, tool, reason | Reject waiting tool calls |

Where a chat is deleted, renamed or switched, its id is required: nothing defaults to the chat on screen.

`from` (chat_prompt) and `parent` (chat_new) are the sender's own chat id, from the hidden line in its messages,
and a delivered prompt starts with `[from <agent> chat <id>]`. `reply_to` on either tool watches the chat and,
when it settles (idle, or waiting on an approval or a question), delivers one compact callback prompt into
`reply_to`: status, latest reply and what it waits on. The watch is in memory, one per target/reply_to pair,
and a callback is never answered by a callback back into the chat that just prompted it.

## team_mcp: the Teams member tools (5)

The tools a member of the user's AI company has: who is who, messages, tasks, routines and memory. They are served
on `/team` (shared entry), `/team/s/<token>` (a member's own server) and as the opt-in **Teams** group in Kirino
Ultra Max. `team_admin_*` exists only on `/team/admin` in debug builds and is never aggregated.

| Tool | Access | Arguments | Does |
|---|---|---|---|
| `team_info` | Reads | about | Roster (role, state, your notes), teams, your open tasks; or details of one member or team |
| `team_message` | Writes | **to**, **text** | Write to a colleague, a team, or a chat you are in |
| `team_task` | Writes | **action**, to, title, brief, done_when, needs, reviewer, task, summary, question, answer, reason, note | Create, finish, ask about, answer, block, reassign, cancel or list tasks |
| `team_later` | Writes | **when**, **instructions**, title, post_to, notify_me | Suggest a routine; nothing runs unless the user accepts |
| `team_note` | Writes | **text**, action, about | Save, forget or search memory, lessons, people notes and team rules |

Every call must come from a member: Claude and Codex pass the member token in the path, Antigravity and DeepSeek
Harness pass `me` (the token in their instructions), OpenCode names its session in `_meta`. Calls from other chats,
from a session with no running turn, and from mini apps are refused.

A harness only gets the Teams MCP while its grant is on: Claude, Codex and OpenCode per session; Antigravity and
DeepSeek Harness through one global entry. Opening a Team room shows a one-tap **Enable** banner for a member whose
harness is missing it.

## Recipes

**Open Settings, MCP servers, kirino.** `app_open_settings({section: "mcp"})`, `app_ui_snapshot({max_width: 800})`, then
`app_ui_tap` on the row from the picture, and `app_ui_wait({for: "screen"})` to confirm.

**Work two chats at once.** `chat_new({agent: "opencode", parent: me, model: "savant/subq-savant-1.4", text: "..."})`, then
`chat_prompt({id, from: me, text: "..."})` while another chat is open, `chat_status({id})`, `chat_messages({id})`.
`me` is your own chat id from the hidden line in your messages.

**Get called back when a chat settles.** `chat_prompt({id, from: me, text: "...", reply_to: me})`: the callback
arrives in your chat with the child's status, latest reply and waiting info, so you do not have to poll.

**Hand a note down the tree.** `chat_kv({op: "set", key: "plan", value: "{\"step\": 2}"})` in the parent, then
`chat_kv({op: "get", key: "plan"})` from any chat in the same tree (its root scopes the store); a JSON value comes
back as `value` text and as `json`.

**Switch a chat's model without the page.** `chat_status({id})` first, then `chat_model({id, model})` and read
`turn_kept` when it was busy.

**Recover a page left on nothing.** `app_command({name: "new_chat", value: "opencode"})`, then `app_screen`.

**Clean up test chats.** `chat_search({query})`, then `chat_delete({id})` for each.

## Cautions

- `chat_delete` is final, and `chat_open`, `chat_fork`, `app_navigate`, `app_open_settings`, `app_back`, `app_home` and
  `app_command(new_chat)` move the page the user is looking at.
- `app_ui_*` taps and swipes are real touches, and the user sees them.
- A chat from `chat_new` with no text has no session until its first turn, so the lifecycle tools report that instead of
  guessing.
