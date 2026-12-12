# 03 · Chats: DMs, groups, team chats, side chats

## Kinds

| Kind | Who | Shown as | Who answers by default |
|---|---|---|---|
| **DM** | the user + one member | a normal chat screen with the member's header (tool cards, approvals, files all work like today) | the member, always |
| **Group** | the user + any members (any teams) | the team chat screen (many speakers, the full feed) | the group's **host** (chosen at creation, default: the first member) |
| **Team chat** | the user + a team's members | the team chat screen, one per team, created with the team | the team **lead** |
| **Side chat** | two or more members, without the user | the team chat screen, read-only until the user taps **Join** | — (created by a member's `message`) |

Every chat has an append-only transcript in `teams.db`: `lines` keeps the order and routing (`seq, chatId, speaker
(user | member | core), text, replyTo?, mentions[], digest?, taskRef?, reactions, round?, createdAt`), and `messages`
keeps what each line actually contains, one row per item of the member's turn: author, role, text, reasoning, tool calls
and results, media refs, timestamps. Members' sessions get the lines they haven't seen (02-runtime.md § What a member
gets); the user's feed reads the items.

## The feed and the transcript

- A member's turn runs in a native session of its agent (02-runtime.md § Sessions). While it runs, the app records its
  messages from the session and stores them under the member's line: thinking, text, tool cards, diffs, files and images,
  exactly what that harness returns.
- The team chat screen renders those items with the app's normal chat components, with the member's face and name as the
  author of each group of items. A harness that returns no reasoning simply shows none: the app never invents it.
- Members still read final words and digests of each other's lines, so the routing stays cheap and predictable. The full
  items are for the user (and for a member that is handed the transcript on purpose).
- The app reads native sessions only through the agents' own backends. It never opens another harness's database or
  files.
- Model and thinking level are the user's or the lead's choice in the member's profile. An agent can ask for a change,
  and the request goes to Needs you; it cannot switch itself.

## DMs

- A member can have **many DM topics** (like separate chats with one colleague): "Reset API", "Weekly plan". The member
  page lists them; **New chat** on the member starts one. All topics are the same person (life log).
- A DM is a real native chat of the member's agent with the persona block hidden, so everything the app's chat screen
  does works: tool cards, diffs, approvals, questions, images, files, stop, model chip (the chip changes the member's
  talk model after a confirm, "for all of Raj's chats?").
- **Continue with a member anywhere:** the New chat screen lists **Members** next to the agents. Picking Raj starts a
  DM topic; he already knows his tasks, his colleagues and what he did (life log, memory).
- **Pick a member in an empty chat:** the agent / model chip of an empty new chat has a **Members** section; choosing
  Raj turns that chat into a DM topic with Raj (his agent, models, persona, memory).
- **Hand over from a normal chat** (the chat's ⋮ menu):
  - **Continue with a member…**: a new DM topic that starts with a summary of this chat and the same folder (clean,
    cheapest).
  - **Make this chat Raj's**: the same native chat and full history become Raj's DM from the next message on (Claude:
    process restarts with his persona, history kept; Codex: persona as turn `additionalContext`; OpenCode: the session
    switches to his hidden agent; Antigravity / dsh: hidden block). Only when the chat's agent is Raj's agent; otherwise
    the menu offers "Continue with" instead.
  - **Give as task…** (to a member or a team, 04-tasks.md).
- **Where DMs are listed:** chats the **user** opened with a member (all of the above) stay in the normal chat list with
  the member's face and name, and in Teams. Sessions members make themselves (group and team chat seats, side chats,
  tasks, helpers) are hidden from the list. All team sessions, listed or not, notify only through the Teams rules
  (06-notifications.md), never through the generic chat alerts.

## Groups and team chats

### Who answers a message from the user (first match wins)
1. **Reply** to a member's line → that member.
2. **`@Name`** → those members (a unique start of a name is enough; an ambiguous one is refused with a note).
   **`@Team`** → that team's lead, as a task when it asks for work (04-tasks.md), else as a message.
   **`@all`** → every member present, one after another.
3. **No mention** → the host (group) / the lead (team chat).
4. **Paused, can't-work or held members** are skipped with a small note ("Lin can't work right now, signed out").

No AI router, no dice. The host or lead pulls colleagues in by **mentioning them in its reply** ("@Tess can you check
the edge cases?"), exactly like a person in a meeting. That costs nothing extra and stays predictable.

### Turn-taking
- **One speaker at a time** per chat, so each speaker sees the previous one. Explicit `@Name` mentions queue exactly the
  named members, in mention order, one turn at a time: a handoff waits for the line it answers. `@all` (and a message
  that names nobody) keeps the parallel seats ("members working at once").
- **Only who was named:** an explicit `@mention` wakes those members (and a team's lead for `@Team`), never the whole
  roster.
- **Presence:** every turn's header has one line, `Active right now: @Agy (working)`, for whoever else is mid-turn in the
  room, so a member does not take a teammate that is still working for one that left.
- **Chains:** a member's `@Other` in its reply wakes Other in the same chat. At most **3 hops** per user message; a member
  that already spoke for this message answers again only when named directly; at most **6 member lines** per user
  message, then the chat waits for the user ("The team is waiting for you").
- **`@all`:** members speak in roster order (lead first); each sees the earlier answers and may PASS. Members told "say
  only what is new; PASS if others covered it".
- **Queue:** while a member speaks, the user's new messages wait in a strip above the composer (✕ to drop each) and go
  out together as one message when the speaker finishes.
- **Hold:** "pause @Raj here" (or the members sheet) → Raj is skipped in this chat; lines for him are kept and he gets
  them when released.
- **Stop:** the Stop button stops the current speaker and clears the queue of members waiting to speak for that message.

### What each speaker gets
New lines since its last turn in this chat (final words + digests), read when its turn actually begins so it includes
lines that arrived while it waited, the rolling summary if it was away > 40 lines, its life log since then, and the
reason ("You were mentioned by the user", "Maya asked you", "The user asked everyone").
The full items of a turn are not replayed to other members; they stay in the feed.

## Side chats (members talking to each other)

- Made by `message(to: "Lin", text)` from any member turn (DM, group, task). The core finds or opens the side chat of
  exactly those participants (one side chat per set of members, topics flow in it like a real DM thread).
- Lin's answer runs in Lin's side-chat session. The answer is posted in the side chat **and** comes back to the asker as
  an `answer` letter **in the place it asked from** (e.g. Raj's task session), so Raj continues his task with it.
- The asker's tool call returns at once ("Sent to Lin. Her answer will arrive as your next turn. End your turn now if
  you need it to continue."). Its task shows "waiting on Lin".
- **The user can read every side chat** (Teams → a member → Side chats, or the activity feed). They are muted: no unread
  badges, no notifications (06-notifications.md). **Join** turns it into a group with the user (same transcript).
- **Guards:** at most 6 lines in one side chat per root without a task change or a user message; then both get "Stop
  here; tell your requester what you agreed" (09-safety.md § Loops). Two members cannot run a side chat while both wait on
  each other: the second `message` gets "Lin is waiting on you; answer her first".

## Members writing to the user on their own

- A member may DM the user with `message(to: "you")` when: it is a lead or reports to the user, or it answers something
  the user asked, or it is a timer/recurring task whose instructions say to tell the user.
- Other members go through their lead ("tell Maya; she decides what reaches the user").
- At most 1 unprompted DM per member per hour (more are folded into one line "Raj has 2 more updates").
- Unprompted DMs land in the member's "From Raj" topic and follow the notification rules (06-notifications.md).

## Attachments and results
- Images and files the user sends in a chat go to the members who answer that message.
- Files a member makes are posted as file links (the app's renderers), diffs as "Open changes" (the session's diff).
- Long results (> 1,500 chars) are folded in the team chat with "Show all".

## Reactions (quiet feedback)
- 👍 / 👎 on any member line. Nothing is posted and nobody wakes; the member reads the reaction in its next turn
  ("The user reacted 👎 to your line …") with a nudge to save a lasting lesson (05-growth.md).
- Long-press → **Tell Raj what was wrong**: a short correction, kept as feedback for Raj's next turn (nothing runs
  now; to make Raj fix it now, Reply instead).
