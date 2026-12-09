# 01 · Concepts: what the user sees, what a member is

## The words (the only ones the user ever sees)

| Word | Meaning |
|---|---|
| **Company** | Everything in Teams. The user is its owner. One per phone. |
| **Team** | A group of members with a purpose ("Backend", "Research"), a **lead**, a team chat, a task board and team notes. |
| **Member** | An AI person. A name, a face, a role, a personality, an agent + model + thinking level, a memory, notes about colleagues. Runs on Claude Code, Codex, OpenCode, Antigravity or DeepSeek Harness. |
| **Chat** | Any conversation: you and one member (**DM**), you and several members (**group**), a **team chat**, or members talking to each other (**side chat**, which you can read). |
| **Task** | A piece of work given to a member or a team: who asked, what, "done when", status, result. |
| **Needs you** | Everything waiting on the user: approvals, questions, members that can't work, failed work. One list. |

Words we never show: job, envelope, thread, session, mailbox, letter, router, department, Chief, root, wake. They exist
only in code and these docs.

## A member is a person, not a chat

A member is a folder of identity plus a life log. Chats are only places where the member talks. The same member
answers in a DM, in a group, in its team chat and while doing a task, and in each place it knows what it did elsewhere.

### Identity layers

| Layer | File | What | Who writes | Size cap | In every turn? |
|---|---|---|---|---|---|
| **Soul** | `SOUL.md` | Who they are: role, personality, how they talk, what they care about. | **The user** (or a template). The member never edits it. | 8 KB | yes (fixed part) |
| **Self** | `SELF.md` | How they have grown: habits, lessons, style shifts, preferences learned from work. | The member, with `team_note about="lesson"`, usually after feedback (05-growth.md). | 40 lines / 3 KB | yes (fixed part) |
| **People** | `PEOPLE.md` | One short note per colleague and one about the user ("Tess: strict reviewer, wants tests first; we argued about naming on 3 Dec, she was right"). | The member, with the `note` tool. | 12 lines per person, 6 KB total | yes, only for people in the current chat or team (fixed part) |
| **Memory** | `MEMORY.md` + `notes/<topic>.md` | Facts: projects, decisions, where things are. | The member, any time (`note` tool). | core 120 lines / 8 KB; topics on demand | core yes; topics by search |
| **Life log** | `teams.db` table `life` | One line for every thing the member did, anywhere: "replied in #product: proposed 3 endpoints", "finished task #12 (2 files changed)", "asked Raj about the API shape". | Automatic, after every turn. Never written by the model. | kept 30 days | the part since its last turn **in this chat** |

Soul is the anchor: Self may refine *how* the member works, never *who* it is. If Self contradicts Soul,
Soul wins (rule in the fixed prompt).

### The user is a person too
- `YOU.md` (company-wide): what every member knows about the user: name, how they like answers, language, working
  hours, projects. Members add lines with `note(about: "you")`; every added line shows who added it and can be removed.
- Members may have their own note about the user in `PEOPLE.md` ("prefers short answers in DMs; gets annoyed by long
  plans").

## Member profile (`member.json`)

| Field | Meaning |
|---|---|
| `id`, `name` | Name is one word, unique in the company, @-mentionable ("Raj"). |
| `role` | Short job title ("Backend developer"). |
| `about` | One line shown in lists and given to colleagues ("Builds APIs, careful with data"). |
| `look` | Face: the harness mark of the member's agent, or a picture the user picked. The office strip still draws a pet. See 07-pets.md. |
| `teams` | Team ids. The first is the **home team** (reporting line). |
| `reportsTo` | Member id of their lead (default: home team's lead; the user when the member is a lead). |
| `talk` | Agent, model, thinking level for chats (DMs, groups, side chats). |
| `work` | Agent, model, thinking level for tasks. Default: same as `talk`. Must be the same **agent** as `talk` (one agent per member, see below). |
| `backupModels` | Optional list of models on the same agent, used only when the main one cannot start (02-runtime.md § Health). |
| `access` | Talk / Read / Edit / Auto / Full and a ceiling (09-safety.md). Default Edit. |
| `folder` | Default working folder for tasks (else the team's, else the company's). |
| `tools` | Which of the user's MCP servers the member may use (default: none extra), browser on/off. |
| `growth` | Learns from feedback on/off (default on), "ask me before changing Self" (default off). |
| `notify` | All / Needs you only / Off (06-notifications.md). Default: "Needs you + replies to me". |
| `paused` | Paused members do nothing; letters wait. |
| `createdAt`, `updatedAt` | |

**One agent per member.** Changing a member's agent is allowed (profile → Agent), but it is a big step: every chat
of that member starts a new session on the new agent, carried over by a summary. The UI says so before it happens.
Changing only the model or the thinking level keeps the sessions.

**Talk fast, work deep.** The talk model answers in chats (fast and cheap: Sonnet low, GPT mini, Flash). The work
model does tasks (strong: Opus high, GPT high, Pro). Templates set both; most users never touch it.

## Teams

| Field | Meaning |
|---|---|
| `id`, `name`, `purpose` | "Backend: APIs, database, auth." |
| `lead` | A member. Gets work sent to the team, answers the team chat by default, splits work, reviews. |
| `members` | Member ids (a member can be in several teams). |
| `folder` | Project folder the team works in. |
| `notes` | `TEAM.md`: rules of the team, decisions, conventions. Members read it every turn (fixed part). Lead proposes changes, the user approves (05-growth.md). |
| `reach` | Who in this team may talk to other teams directly: `leads` (default) or `everyone`. |

### Org rules (they really route work)
1. **Work sent to a team goes to its lead.** `@Backend add rate limiting` in any chat becomes a task for the Backend
   lead, who does it or splits it.
2. **Escalation follows `reportsTo`.** A stuck member asks its lead first; the lead asks the user. Questions only reach
   the user directly when the asker is a lead, the user asked for the work themselves, or it is an approval.
3. **Across teams: lead to lead** (default). With `reach: everyone`, any member may ask another team's member.
4. **Chief of staff** (optional, one per company): a member above the leads. Gets `@everyone`, can hire members and
   create teams (`manage` tool, with Undo), and looks at failures. Without a Chief, the user is the top of the chart.

## What "real company" means in behaviour

- **One thing at a time.** A member works on one turn at a time across the whole company. Busy members show
  "busy in #product" and answer when free.
- **Asking colleagues instead of guessing.** The fixed prompt tells members who knows what (roster with roles and their
  People notes) and to ask through `message` when another member owns the topic.
- **Status like colleagues.** Each member always shows one state (02-runtime.md § Member states).
- **Reviews.** Work can be checked by a colleague before it counts as done (04-tasks.md § Review).
- **Memory of each other.** People notes grow from real events (05-growth.md).
- **Team habits.** Team notes hold "how we do things here"; new members read them on their first turn.
