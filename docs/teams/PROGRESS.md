# Teams: progress log

Where the build stands, what changed from the plan, and what to do next. Newest first inside each phase. Read this
first when picking the work up.

| Phase | State |
|---|---|
| 0 · Foundations | **done 2026-12-05** (phone-tested on all 5 agents) |
| 1 · Members & DMs | **done 2026-12-05** (phone-tested; leftovers listed below) |
| 2 · Teams & chats | **done 2026-12-05** (phone-tested; leftovers listed below) |
| 3 · Tasks | **done 2026-12-05** (phone-tested; leftovers listed below) |
| 4 · Needs you, safety, quiet | **done 2026-12-05** (phone-tested; leftovers listed below) |
| 5 · Growth | **done 2026-12-05** (phone design: no nightly reflection; phone-tested; leftovers listed below) |
| 6 · Routines & background | **done 2026-12-05** (user-set only; phone-tested; leftovers listed below) |
| 7 · Templates, sharing, Jarvis | **done 2026-12-05** (phone-tested; leftovers listed below) |

## Phase 0 · Foundations

### Changes to the plan
- 2026-12-05 (user): **Fresh chats after a long idle** with full user control per agent / per model / per member
  (idle time default 60 min, size limits, summary size, extra rules, by hand). Added to 02-runtime.md § Fresh chats,
  08-ui.md, 10 (sessions columns), 11 (Phase 1).
- `EngineRunner` is **new code next to Jarvis**, not moved out of `JarvisTasks`: Jarvis stays untouched (no risk to
  it). Jarvis can switch to it in Phase 7.
- Bridge keeps the VS Code fork's wire names (`crew` in `bridge_config`, `/api/opencode/crew`, agents `crew-<id>`), so
  the VS Code extension can use this bridge later without changes. Plan text says TeamSpawn; the code says CrewSpawn.
- `team_mcp` is routed directly (`/team`, `/team/s/<token>`), not added to `McpEndpoint`, so it is never offered to
  mini apps through `callMcpInProcess`.
- 2026-12-05 (user): **a chat can become a member's**: pick a member in an empty chat's agent chip, or "Make this chat
  Raj's" on an existing chat (keeps history), besides "Continue with a member…". DMs the user opened stay in the chat
  list with the member's face; member-made sessions stay hidden (03-conversations.md § DMs, 06 Step 1). Phase 1.
- `HiddenChats` covers team sessions only; Jarvis' chats keep today's behaviour (the leak is listed in 00-README).

- Tool names all start with `team_` (`team_info`, `team_note`, `team_message`, …) so one allow/deny pattern covers them
  on every agent (10-storage-and-tools.md).
- Debug builds serve `/team/admin` (create members, DM them, read the gate) to test Teams over adb before its screens.

### Done (code written, see "Checks" for what ran)
- App: `data/agent/HiddenChats.kt` + gates in `ChatViewModel.conversations`, `AgentNotifier.eligible`,
  `ChatCompletionMonitor.onFinished`, `PackSignals` (pet).
- App: `data/teams/` — `TeamModels`, `TeamSecret` (HMAC tokens), `store/TeamFiles` (atomic Markdown/JSON),
  `store/TeamsDb` (schema v1, all tables), `run/Persona` (fixed part), `run/FinalText`, `run/TurnRunner`,
  `engine/EngineSessions` + `engine/EngineRunner` (5 agents: Claude CrewSpawn frame, Codex developerInstructions +
  per-thread MCP + resume, OpenCode hidden crew agent, AGY / dsh global entry + hidden persona block),
  `health/MemberHealth`, `mcp/TeamMcp` + `TeamTools` (`team_info`, `team_note`) + `TeamAdminTools` (debug), `TeamCore`
  (members, DM turn with one-turn-per-member lock, life log, gate refresh).
- Backends: `ClaudeProtocol.CrewSpawnFrame` + `ClaudeChatBackend.teamSetup` (sent as `bridge_config` on socket open);
  `CodexChatBackend.teamSetup`; `OpenCodeChatBackend.teamAgent`; `OpenCodeBridgeClient.crew()`.
- Wiring: `AndroidLocalBridgeServer` routes `/team*`; `MainActivity` attaches `TeamCore` after Jarvis.
- Tests: `app/src/test/.../teams/TeamsPhase0Test.kt`.
- Bridge (helper): CrewSpawn port in `pkg/claude`, `/api/opencode/crew` in `pkg/opencode`.

### Checks (2026-12-05)
- Bridge: `go build ./...`, `go vet ./pkg/claude ./pkg/opencode`, `go test ./pkg/claude ./pkg/opencode` pass (new
  `pkg/claude/crew_test.go`, `TestCrewAgentsAndServerGoIntoTheConfig` incl. policies + permissions side by side).
  The bridge helper agent stopped without writing anything (interrupted turn); the port was done by hand.
- App: `:app:compileDebugKotlin` OK; `TeamsPhase0Test` 8/8 pass; `:app:assembleDebug` installed on the phone (ai.antidev).
- Phone (`/team/admin` via `adb forward tcp:18768 tcp:8768`, helper scripts in /tmp/teams_test/): one member per agent
  answered "[Name] …" (persona) and used `team_info` (state lines only the tool knows) — OpenCode 9 s, Codex 12 s,
  Claude (haiku) 8 s, Antigravity 19 s, DeepSeek Harness 27 s. `team_note` wrote Lin's MEMORY.md. A dsh session
  re-attached after an app restart. `listed_in_drawer` false for all 5; a normal Claude chat still listed. No
  `needs:`/`done:` notification and no "Working" line for team chats.
- Health: a wrong Codex model showed "Model … is no longer offered · PICK_MODEL"; right after app start Claude showed
  "Signed out of Claude" for a moment (ClaudeAccountManager's first check) → Phase 1 must treat "first check not done"
  as unknown, not can't-work.
- Not re-tested live: a Jarvis task (Jarvis code untouched; the only shared change is the `conversations` filter) and
  the pet (PackSignals gate is one line).

### Found while testing
- After `adb install -r` the old bridge process keeps running (same version string): kill it / force-stop the app and
  start MainActivity, else the app talks to the old bridge ("unknown opencode endpoint").
- DeepSeek Harness asks approval for MCP tools: `EngineSession.approveTeamTools()` answers team tool calls (dsh).
- The local server cut a ~5 min HTTP call; long admin calls should poll in later tests.
- Test data left on the phone (debug app): members Raj/Lin/Ola/Ava/Dee with 1 DM session each; `antigem_team` global
  MCP entries in the debug app's Antigravity and dsh configs; `crew-s_…` agent in its OpenCode crew.json.

### Next
- Phase 1 (11-phases.md): Teams page, member page, New member, DMs in ChatScreen + member strip, topics, life log +
  "since you were last here", talk/work models, fresh-chat rules, health with Fix, Members in New chat, "Continue
  with a member…", "Make this chat X's", still pet faces, Needs-you sheet, DM notifications.

## Phase 1 · Members & DMs

### Design notes (decided while building)
- **A DM opens in the normal chat screen.** Its first message is run by the Team core headlessly (`TeamCore.dm`,
  proven in Phase 0: creates the native chat with the member's setup, registers the session as `listed`), and the
  screen opens that chat (`vm.openChatFromOutside`) while it streams, like opening a Jarvis task chat. Later messages
  typed on screen go through the screen's own backend: `ChatViewModel.sendNow` asks
  `TeamCore.interceptScreenMessage(chatId, text)` (next to Jarvis' intercept) which adds the hidden turn notes (why,
  "since you were last here", persona for AGY/dsh when changed), marks the turn live for `team_mcp`, and watches it to
  write the life log. No global context / Agent Memory for team chats (members have their own).
- **Screen backends get a member's setup per chat** through `data/agent/AgentTeamLinks` (providers set by TeamCore):
  Claude sends `crew` on socket open (`teamSetup ?: AgentTeamLinks.claude(id)`), Codex re-applies the MCP config on
  resume (`teamSetup ?: AgentTeamLinks.codex(threadId)`); OpenCode sessions already carry their crew agent; AGY/dsh use
  the global entry + hidden persona.
- **Empty chat → pick a member** (agent chip "Members"): the screen's empty chat is replaced by the member's DM (same
  path as New chat with a member). **Make this chat X's**: registers the existing native chat as X's DM session
  (`listed`), sets the agent-side setup (Claude restart with crew key, Codex additionalContext, OpenCode agent switch
  needs a new session → offered only as "Continue with"), and the next message carries the persona notes.

### Built so far (2026-12-05, compiles; unit tests TeamsPhase0Test 8 + TeamsPhase1Test 5 pass)
- Core: `TeamTurns` (DM turns, screen intercept + watcher, fresh starts with a helper summary session, life log,
  Claude first-check wait), `TeamCore` (company flow, version flow for screens, pending links for empty chats, adopt
  chat, member files API), `run/TurnNotes` (since you were last here, `FreshChats` rules/cards/summary text),
  `AgentTeamLinks` (screen backends: Claude crew frame on socket open, Codex resume config), `TeamsDb` v2
  (`life.sessionId`), models `FreshCard`/`FreshRule`, `Member.fresh`, `CompanySettings.fresh`, session fields.
- `HiddenChats.isQuiet` (member-made chats) vs list visibility: DMs the user opened notify like normal chats (alerts,
  approvals, reply from the notification all reuse AgentNotifier); member-made ones never do, even when listed.
- `ChatViewModel.sendNow`: Teams intercept after Jarvis' (no global context / Agent Memory for member chats).
- UI `ui/teams/`: `TeamsScreen` (People · Chats pager, fixed button, settings menu, slide navigation stack),
  `MemberPage` (face, model, state, Pick another model, Chats · Activity · Notes, Message button, Edit / Pause / Delete),
  `MemberEditor` (name, pet face + colours, role chips with soul text, agent, talk/work model + thinking, soul,
  advanced access + folder), `TeamsSettings` (show team chats in list; fresh-chat card per agent + per-model cards,
  every field editable, extra rules), `MemberStrip` (strip on member chats; "or chat with a team member" faces in empty
  chats), `TeamsNav`, `MemberFace` (still pet faces with state ring).
- App wiring: `AppViewMode.TEAMS` page (kept once opened), switcher / page overview / Settings → Appearance item
  "teams" (added once for existing users like notes/files/private), `L.common.teams`.
- i18n: ui/teams texts moved to en.json with `extract_strings.py apply` (it rewrites en.json in its own order: the
  file was rebuilt as HEAD order + only the 139 new keys, diff +140/-1). Leftover English: health reasons
  (MemberHealth, shown in UI and to agents), TeamTurns' toast.
- Not yet: chat ⋮ "Continue with a member…" / "Make this chat X's" UI (core `adoptChat` exists), Needs-you sheet
  (DM approvals use the normal chat panel + notifications), "Start fresh now" by hand, fresh line shown in the chat.

### Phone test (2026-12-05, ai.antidev)
- Empty chat → "or chat with a team member" faces → Raj → strip "New chat with Raj: your first message starts it" →
  first message runs in the core, the chat opens on screen, Raj answers in persona.
- Raj did something in another topic (admin DM "codename BLUE FALCON", saved with `team_note`), then on screen
  "what did you do in your other chat?" → the "since you were last here" note reached him (first version too thin:
  life lines now hold what the user asked + the start of the answer + the chat's title).
- Fresh chats: Claude card set to 1 min / any size → a message in an old topic continued in a new chat with a helper
  summary; first try continued the wrong topic (the newest instead of the one on screen) → fixed (`topicId`); retest:
  Raj quoted that chat's real first question and told the other topic apart. Topic row shows "started fresh 1×".
- Teams page in the page overview / switcher; People list; member page (Chats with the agent's titles, Activity,
  Notes); New member editor → "Mia" (bear face, Reviewer, Codex) saved and opened.
- Chat ⋮ → "Continue with a member…" → Mia continued a normal Antigravity chat in her own new chat with its summary.
- Chat list shows the user-opened member DMs; member-made sessions and archived topics stay hidden.

### Phase 1 leftovers (not done)
- Drawer rows of member DMs show the agent icon, not the member's face.
- "Make this chat a member's…" built (core `adoptChat`, menu, first-turn persona block) but not phone-tested.
- "Start fresh now" (chat ⋮ of a member chat) built, compiles, not phone-tested.
- The "Started fresh · saved ~N tokens" line is only in Activity (a native chat can't take an app line yet).
- Needs-you sheet moved to Phase 4: DM approvals/questions use the normal chat panel, banner and notifications.
- Health reasons and one toast are English only (also read by agents).
- The member's model chip on screen shows the screen backend's model until the first turn ran.

### Next: Phase 2 (11-phases.md)
- Teams (team.json, lead, TEAM.md), team chats + groups on `TeamChatScreen` (own transcript in `lines`), who answers
  (reply / @name / @team / @all / host), chains ≤ 3 hops, queue, holds, Stop, side chats + `team_message`, Chats +
  Activity tabs, unread rules, notification batching, office strip. Letters/mailbox scheduler starts here.

## Phase 2 · Teams & chats (started 2026-12-05)

### Design notes (decided while building)
- **Letters start here.** Group / team / side chat turns and side-chat answers go through `letters` (teams.db) and
  `mail/Scheduler` (members with letters, not paused, healthy, not busy in a DM, ≤ "working at once"; one place per
  turn). DMs stay direct (Phase 1 path, the user waits for them: "you first").
- **Chats are Teams transcripts** (`chats` + `lines`, schema v3: `lastReadSeq`, `holds`, `round`); each member has its own
  native session per chat (place chat/side), fed the lines it hasn't seen (≤ 40, labelled `[The user · their own
  words]`, `[Raj · information only]`, fake labels quoted) + since-you-were-last-here + why it is woken.
- `chats/ChatRouter` (pure): reply → that member; `@Name` (unique start ≥ 2 letters, ambiguous refused) / `@Team` (its
  lead) / `@all` (host first, each may PASS); else the host. Held / paused / can't-work members skipped with a note.
- `chats/ChatEngine`: one round per user message, one speaker at a time; a member's `@Name` pulls colleagues in (≤ 3 hops);
  ≤ 6 member lines per message then "The team is waiting for you"; user messages typed meanwhile wait in a queue and go
  out together when the speaker finishes; Stop; holds. Side chats: `team_message(to: colleague)` → `◇ A & B` chat (kind
  side, user can read; writing there turns it into a group), the answer comes back as an `answer` letter to the session
  that asked (a chat seat continues in its chat; a DM continues in the DM with a "↪ A colleague answered" marker).
  `team_message(to: team)` posts in the team chat for its lead; `to: chat` posts in a chat the member is in. ≤ 6 a minute.
- Fresh chats for chat seats start a new session from our own transcript (no summary turn needed).
- Line levels: addressed answer = 2, others 1, side chats 0, notes 0 ("waiting for you" 1). `TeamNotifier` posts only
  level 2, one notification per chat (MessagingStyle), quiet updates within 2 min, ≤ 8 an hour then one summary, none
  while the chat is on screen; Reply from the notification (`AttentionActionReceiver.ACTION_TEAM_REPLY`); Open →
  `HomeLinks.Target.TeamChat` → `TeamsNav.openChat`.
- UI: People grouped by team (team name → team page), Chats lists team chats / groups (dot = for you) / DM topics /
  side chats (muted); "New" menu (member, team, group, chat with a member); `TeamPage` (office strip: working members'
  pets play while visible, others still; Chat · People · Notes with editable TEAM.md); `TeamChatPage` / `TeamChatContent`
  (lines with faces, markdown, digests, replies, long-press Reply / Copy, working row + Stop, queue strip, @ suggestions,
  holds dialog, side-chat banner).

### Phone test (2026-12-05, ai.antidev)
- Team "Core" (lead Raj · Claude, Lin · Codex, Ola · OpenCode, Ava · Antigravity) made with `team_admin_create_team`:
  team chat created, People tab shows the team section with "Team chat ●".
- `@all` → Raj (lead) first, then Lin, Ola, Ava, each one line, ~8 s per member; levels L2 for Raj, L1 for the rest.
- Chain: "Raj, ask ONE colleague with @Name" → Raj "@Lin what is 6 times 7?" → Lin "42".
- Side chat from a DM: Raj used `team_message` → "◇ Raj & Lin" → Lin answered → Raj's DM continued by itself with
  "Lin says the capital of Nepal is Kathmandu" (~8 s).
- On screen: team page office strip (Ola's pet moved, "working", while she answered), "Ola is answering… Stop" row,
  composer → Ola "4".
- Noise: app in background, "@Raj …" then "@all one word each" (6 member lines) → ONE notification (channel
  teams_messages, "Core: Raj", MessagingStyle with 2 messages, grouped per team, Reply + Open); the second update was
  silent; L1 lines never notified. Fixed during the test: a notification was posted while the app was open (now: app
  open → dots only).
- Activity tab (third tab on the Teams home): side chat lines, fresh starts, joins; lines now name the member.
- Unit tests: TeamsPhase2Test 5 (router: host, mentions/prefix/ambiguous/email, reply, @all order, @Team → lead, not in
  chat, holds/unavailable, chains, PASS) + Phases 0–1 → 18/18 pass.

### Phase 2 leftovers (not done / not phone-tested)
- Queue strip, holds dialog, Stop, Join a side chat, Reply from the Teams notification: built, not phone-tested.
- A member that becomes unavailable after it was picked keeps the round waiting ("answering…") until Stop.
- Rolling summary for members > 40 lines behind (they get the last 40 + "earlier lines left out").
- Pet messenger / glance panel (Phase 4), notification per-chat mute UI, quiet hours (Phase 4).
- Test data on the phone: team Core + its chat, a "◇ Raj & Lin" side chat; Claude fresh-chat test card removed again.
- Build note: the PC has 7 GB RAM; two Gradle daemons made compiles take > 10 min (swap). `./gradlew --stop` then one
  build at a time.

### Next: Phase 3 (11-phases.md)
- Tasks: `team_task` tool, task cards that update in place, Tasks tab + team Board, task page (Open work), reports with
  evidence, review, splitting with `needs`, reassign / cancel / retry, "Give as task…", `@Team` requests as tasks, guards.

## Phase 3 · Tasks (done 2026-12-05)

### Built
- `TeamTask` + `tasks` table (schema v4: requesterSession, cardChat/cardSeq, note, userWords), `TaskStatus`.
- `tasks/TaskEngine`: create with guards (self, depth ≤ 3, no handing back up the chain, ≤ 12 per request, same brief →
  existing task), `needs` (starts when they are done; a failed need fails it), dispatch by letter, ownerFinished →
  review (reviewer ≠ owner) or done, reviewVerdict (PASS / ISSUES, ≤ 2 rework rounds then "issues left"), settle → card,
  dependents, ONE report to the requester when everything it handed out from the same place settled (user: a level-2
  report line in the card's chat + notification; member: a letter back to the place it asked: chat seat, DM or its own
  task), ask / block (user: needs you + level-2 line; member: question letter, answered with `team_task answer`),
  cancel (cascades, stops the turn), retry, reassign, ≤ 40 member turns and ≤ 5 failures in a row per request.
- `tasks/TaskTurns`: owner turn in the task's own session on the member's WORK model, opened by the brief card (who asked,
  the user's words, brief, done when, results of needed tasks), evidence from tool calls (commands + failures, files);
  implicit finish when the turn ends with words and nothing is open; a cut turn retries once; reviewer turn (gets the
  results of the needed tasks too). News that arrives during a turn keeps the task open for one more turn (found live:
  the lead closed #1 with words written before #6 finished).
- `team_task` tool (create / finish / ask / block / update / answer / reassign / cancel / list) with ownership checks;
  `team_info` lists open tasks; persona mentions it.
- `/task @Name|@Team …` in a team chat or group → a user task with its card there.
- Task cards: one core line per top task that updates in place, children folded under it; tap → task page.
- UI: Tasks tab (chips Open · Mine · To do · Doing · Waiting · Needs you · Review · Done, counts, tree), team Board tab,
  `TaskPage` (state, brief, done when, starts after, Answer box when it needs you, report with evidence first and the
  owner's words labelled, handed-out tasks, Open work = the task's session in the chat screen, Retry / Give to someone
  else / Cancel), New task dialog (to a member or team, done when, checked by), chat ⋮ "Give as task…".
- Health: a turn that fails with no credits / quota / signed out / model gone marks the member "can't work: …" for 30
  min (or until a good turn / a model change); found live when Ola's free OpenCode model ran out of credits.

### Phone test (2026-12-05)
- `/task @Raj` "plan password reset: 3 tasks, the third needs the first two, reviewer Lin" → Raj made #2 Lin, #3 Ola,
  #4 Ava (needs #2 #3, reviewer Lin). Lin done; Ola failed ("Purchase pre-paid credits…"); #4 failed with its need; Raj
  got one report and asked the user (needs you, level-2 line). Answered from the admin → Raj made #5 Lin + #6 Ava (needs
  #2 #5) → done → Lin reviewed twice (ISSUES: couldn't see the earlier results → fixed: reviewers get them) → "issues
  left" → #1 done → ONE report line in the Core chat. Card updated in place with all children.
- Tasks tab, tree, task page with report checked on screen. Unit tests: TeamsPhase3Test 3 (guards, titles, status) +
  earlier phases → 21/21 pass.

### Phase 3 leftovers
- "Quick" reviewer (another agent's model as checker), artifacts (diff links), due dates: not built.
- Not phone-tested: Give as task…, Retry / Reassign / Cancel buttons, the race fix above.
- A user task given from the board to a member in no team has no card chat (its report reaches only the task page).

## Phase 4 · Needs you, safety, quiet (done 2026-12-05)

### Built
- `safety/Policy` (pure, TeamsPhase4Test): team tools always allowed; "Always allow" keys (`Bash(git push)`, `Tool(x)`);
  outward actions (git push, gh pr/issue/release create…, publish, docker push, curl POST/PUT/DELETE/--data, ssh/scp/rsync,
  kubectl/terraform apply, mail, MCP send/post/pay/deploy…) ASK at every level; risky ones (rm -r/-f, sudo, --force,
  chmod/chown -R, kill, reset --hard, curl|sh, package installs, writes to system paths) ASK at Edit/Auto, run at Full;
  Talk denies, Read allows reads only.
- `safety/Broker`: watches `AttentionHub` for members' own (quiet) chats — group seats, side chats, tasks — and answers
  within the member's level (raised company-wide by "Fewer questions for a while", never above its ceiling), denies
  below it, turns the rest into Needs-you items; items vanish when the request goes away. DMs the user opened keep the
  chat's own panel. Every decision is logged in Activity.
- `safety/TeamNeeds` (`needs` table): approval / question / setup / budget items; Allow once · Always for <member> ·
  Deny; answers; "Add them / Not now" for the Antigravity / DeepSeek Harness global tools (asked once, when a member on
  them is made or works); "No limit today / Wait until tomorrow" for the budget.
- `Budget`: member turns counted in `usage` (place "user" / "free"); the daily cap (default 300) counts only work members
  started (side chats, member-made tasks, DM answers); user rounds and user-rooted tasks go on. A budget item appears once
  a day.
- Pause everyone (Teams ⋮), Pause team (team ⋮), member pause (as before): running non-DM turns stop and their letters
  wait; DMs the user writes still answer.
- Claude members at Edit+ run with `acceptEdits` + `permissions.ask` outward rules; OpenCode crew agents get
  `shell ask` rules for outward prefixes.
- `TeamNotifier`: notify mode (Smart / Only when work waits on me / Off), per-member Off, per-chat Mute (1 h / 8 h / until
  unmuted), quiet hours (follow Do Not Disturb, own hours, still tell me when blocked) with ONE "While you were away"
  summary when they end; level 3 on channel `teams_needs_you` (HIGH) with Open only (risky / outward are approved in
  the app); while the app is open: no system notifications, the pet gets a DONE / NEEDS_YOU cue and its badge counts
  Teams items (`AgentNotifier.setTeamWaiting / teamPet`). `HomeLinks.Target.TeamNeeds` opens the list.
- UI: Needs-you strip on the Teams home (only when something waits) + list dialog; Settings → Teams: Notifications,
  quiet hours, Daily budget (today's counts), Fewer questions for a while, Always-allowed rules with Remove.

### Phone test (2026-12-05)
- Task "git init / add / commit / push in ~/teams_push_test" to Raj (Claude): the everyday commands ran without asking;
  only `git push` became "Needs you · Raj wants to run … for task #7 "Push test", asked by the user"
  (Allow once / Always for Raj / Deny) → Deny → Raj finished: "the push was declined" (5 commands, 1 failed: commit,
  no git identity on the phone).
- Budget cap 1: Lin's side-chat answer used it; Raj passing her answer on waited and "Needs you · Today's team
  budget …" appeared → "No limit today" → Raj continued ("Lin says 3 + 4 is 7").
- Quiet hours (own hours ending 12:55), app in background: Raj's level-2 "Hello!" posted no notification; at 12:55:47
  one "While you were away — 1 updates" (fixed to "1 update"). Phone settings restored (cap 300, no own hours).
- Unit tests: 24/24 (TeamsPhase4Test 3 new).

### Phase 4 leftovers
- Pet cues / badge for Teams: wired, not checked on screen (the pet glance panel has no Teams section yet).
- Antigravity approvals arrive through the hub summaries: the broker answers what AttentionHub shows; not live-tested.
- Codex members keep the user's Codex approval mode (the broker answers what it asks).
- Notification Approve action intentionally absent (approve in the app).
- A parallel session is changing dsh (`pkg/dsh`, `ui/dsh`, en.json dsh keys): Teams' en.json merges keep its lines.

## Phase 5 · Growth (2026-12-05)

### Changes to the plan
- 2026-12-05 (user + Claude): **no nightly reflection, no coffee breaks, no weekly line on the phone**. Android stops
  background apps at night (Doze, makers' killers), each run is an extra turn per member per day (tokens, battery) the
  user never sees, and feedback is more useful at once. Members now learn **in their next normal turn**: feedback is
  recorded by code and handed over with a nudge; the member saves a lesson with `team_note`. Maybe later on an
  always-on machine (05-growth.md § Not on the phone). Docs 00, 01, 02, 03, 05, 06, 07, 08, 09, 10, 11 updated.
- "Tell Raj what was wrong" no longer sends a DM line (that would run a turn): it is feedback for Raj's next turn.
- Signals kept: 👍 / 👎, correction (Tell … / DM message starting like one / chat reply starting like one), praise,
  review pass / issues, rule and lesson answers. Dropped with reflection: helped, disagreement, slow / blocked.
- The stats line counts task trees from `tasks` (no `worked_together` signal) and reviews from `signals`.
- Member tabs: Chats · Activity · **Growth** (Notes merged into Growth, editable).

### Built
- `growth/GrowthText` (pure: correction check, feedback block, stats line, line edits for notes and Undo),
  `growth/Growth` (signals, feedback for the next turn, journal + Undo, reset, "grew" mark, lessons with "ask me first",
  team rule suggestions, YOU.md lines, Import from Agent Memory, stats), `growth/MemberNotes` (`team_note`: about
  me / lesson / you / team / colleague / topic, action add / forget / search, every write journaled; moved out of
  TeamTools).
- `TeamsDb` v5: `seen` table (feedback handed over, Growth tab seen), indexes on signals / growth; line reactions.
- Feedback block in DM turns (incl. on-screen DMs), chat seats and task owner turns (not reviewer turns).
- Persona + `team_info`: "Facts (by the app): worked together 3× · last 5 Dec · your reviews of them: 2 pass, 1 issues".
- `TeamNeeds.add(quiet = true)`: level-1 items (rules, lessons) never notify; kinds `rule` (Accept / Edit / No) and
  `lesson` (Keep / Edit / Don't keep), also on the team page's Notes tab.
- UI: chat line long-press 👍 Good / 👎 Not good / Remove reaction / Tell X what was wrong (dialog); the reaction shows
  under the line; member ⋮ Praise, Reset growth; Growth tab (Learns from feedback, Ask me before keeping a lesson,
  feedback waiting, Lessons / About people / Memory editable, History with Undo); "new lesson" mark on People rows;
  Settings → Teams → Growth (Import from Agent Memory, what members know about you with Remove).
- Debug admin tools: `team_admin_react`, `_tell_wrong`, `_praise`, `_feedback`, `_growth`, `_undo`, `_reset_growth`,
  `_needs`, `_need_do`, `_import_memory`.
- Unit tests: TeamsPhase5Test (3).
- Unit tests: 27/27 for Teams (Phases 0–5).

### Phone test (2026-12-05, ai.antidev)
- Core chat: 👎 on Raj's "Tuesday.", "Tell Raj what was wrong" on "Blue." ("also say why you picked it"), 👍 on
  "Hello!" → `team_admin_feedback` listed all three → a plain DM to Raj ("what colour would you paint the office?") got
  them: Raj answered with a reason and saved ONE lesson ("When asked for a colour, always add a few words on why I picked
  it."), nothing from the one-off 👎. Feedback used up after the turn.
- Reviews: #8 (Raj reviewing Lin) passed → "review passed" waited for Lin; #9 (done-when Lin couldn't meet) → ISSUES
  twice → Lin's rework turns got each review's issues; the final "issues left" one reached Lin's next DM.
- DM correction: "no, wrong style: … function names are always snake_case." → Lin answered `delete_user` and saved the
  lesson "Use snake_case for function names in this company." (Growth row "in a DM with the user").
- Team rule: Raj (lead) used `team_note about=team` from a DM → quiet Needs-you item (no notification) "Raj suggests a
  team rule · for team Core" with Accept / Edit / No → edited on screen and accepted → the edited line in Core's TEAM.md
  "(suggested by Raj, 2026-12-05)", journaled in Raj's history with Undo; "The user accepted your team rule" waits for
  Raj's next turn.
- Screens: "new lesson" next to Raj (gone after his Growth tab opened; Lin got it after her lesson); Growth tab
  (switches, "1 feedback item waits for the next turn", Lessons / About people / Memory, History with Undo) → Undo on
  the lesson emptied SELF.md and showed "Undone"; long-press menu on Raj's line (👎 Not good, Remove reaction, Tell Raj
  what was wrong, Reply, Copy; "👍 Good" under the line); Tell dialog; Settings → Teams → Growth.
- Import from Agent Memory: the debug app had no memories → 0; with one test memory file → 1 line in YOU.md "(from
  Agent Memory: answer-style)", a second run → 0. Test memory and the line removed again.
- Fixed after the test: editing a rule showed its words twice (above and in the field).

### Found while testing (not Phase 5, not changed)
- Reviewers don't see the user's answers to a task's questions: in #9 the user said "finish without a ticket", Raj's
  review said "that instruction isn't in the user's original words" (TaskEngine.answer only posts a letter; the answer is
  not stored on the task or shown to the reviewer).
- The app's floating page button covers the right edge of the member page (the Lessons "Edit" sat under it).

### Phase 5 leftovers
- Not phone-tested: "Ask me before keeping a lesson" (lesson as a quiet Needs item, Keep / Don't keep), Praise,
  Reset growth + its Undo, `team_note action=forget`, chat-reply corrections, Learns from feedback off.
- The pet's Praise (07-pets.md) waits for the pet's Teams section (Phase 4 leftover).
- Feedback is marked handed over when the turn's notes are built (a turn that then fails loses it).
- Growth rows' "where" texts and file labels are English (data, like the life log).
- Test data on the phone: Raj's accepted Core rule in TEAM.md, Lin's snake_case lesson, tasks #8 #9, reactions on Raj's
  Core lines.

## Phase 6 · Routines & background (2026-12-05)

### Changes to the plan (user, 2026-12-05: "just do what the user has set, nothing else")
- **Nothing runs unless the user set it.** Routines only from the Routines page or an accepted suggestion; `team_later`
  only suggests (quiet Needs-you item, Accept / No); members can't schedule check-backs.
- **No automatic re-run after a restart** (this also changes Phase 2's scheduler, which re-ran leftover letters on start):
  letters from before this process are held; "N things wait from before AntiGem closed" with Continue / Drop.
- Routines run only while AntiGem runs: minute clock + one alarm at the next routine's time (never starts Teams when
  AntiGem was closed); no WorkManager wake-ups. Missed runs are skipped unless "Run a missed routine later" is on.
- Morning summary: opt-in, one quiet notification, only when something happened, within 2 h after its time.
- Docs 00 (decision 12), 02, 04, 06, 10, 11 updated.

### Built
- `timers/RoutineSchedule` (pure: specs daily / weekdays / weekly / every N h / once, next run, members' words like
  "every weekday 9am", "in 2h", "friday 9:00"), `timers/Routines` (create / edit / pause / delete / run now, the clock,
  skip reasons, results to the routine's chat, NOTHING NEW, 3 fails → one line, suggestions), `timers/RoutineAlarm` +
  `RoutineAlarmReceiver` (manifest), `mail/Power` (battery saver / thermal / low battery → 1 at a time, user work only).
- `Scheduler`: held letters, `continueHeld` (each held letter told the turn may have been cut) / `dropHeld`
  (`TaskEngine.dropTreeQuietly`: no reports, nobody woken).
- `TaskEngine`: routine runs (`routineId`, no dedupe, `settle` → `Routines.onRunSettled`); **reviewer fix**: tasks keep
  their questions and answers (`qa`, schema v6) and reviewers read them ("The user answered (their own words): …").
- Routine runs get ROUTINE_RULES (final words = the message, NOTHING NEW when nothing is new); `team_task finish`
  refuses on routine runs (found live: the finish summary was posted instead of the answer).
- UI: Teams ⋮ → Routines page (switch for all, missed-run switch, rows with sentence / next / last, on-off switch,
  Run now / Edit / its chat / Delete, New routine dialog), HeldStrip on the Teams home, "suggests a routine" in Needs
  you, Settings → Teams → Morning summary. Admin tools `team_admin_routine_*`, `_held`, `_held_do`, `_company`.
- Unit tests TeamsPhase6Test (3).

### Phone test (2026-12-05, ai.antidev)
- Background: routine "Clock" (once, 14:06) for Raj; AntiGem swiped from recents (process + service alive), screen
  off → ran at 14:06:05, posted "It is 14:06." once in "⏰ Raj · Routines"; next: none.
- Missed: routine due 14:09, app force-stopped 14:06:47, started 14:09:32 → "missed while AntiGem was closed", no run.
- Killed mid-turn: Lin's task #12 force-stopped while doing → after the restart nothing ran (Lin "ready"), Teams home
  showed "1 thing waits from before AntiGem closed · Lin · task #12 · Continue · Drop" → Continue → Lin finished it.
- Suggestion: "Raj, every weekday at 9:00 … set that up" → Raj: "I've suggested … nothing is scheduled yet" → Needs
  you "Raj suggests a routine" (weekdays 09:00, his instructions incl. NOTHING NEW) → Accept → the routine existed.
- NOTHING NEW: the first try posted Raj's finish summary → fixed (ROUTINE_RULES + finish refused); retest below.
- Retest after the fix: Run now on "Quiet check" (answer NOTHING NEW) → "nothing new", nothing posted.

### Phase 6 leftovers
- Not phone-tested: the Routines page and dialog by hand (made over adb), "Run a missed routine later" on, morning
  summary, low-power rules, Drop, 3 failures in a row.
- AntiGem's service notification line "Teams: 2 working · 1 needs you" (02-runtime.md) not built: `AntiGemService.kt`
  is being changed by another session.
- Test data on the phone: routines "Quiet check" and "Core open questions" (paused), "Clock" and "Missed test" (done).

## Phase 7 · Templates, sharing, Jarvis (2026-12-05)

### Changes to the plan
- Templates pre-fill each member with the user's new-chat agent and **the agent's default model** (what the user
  already uses), not "strongest / fastest" (user, 2026-12-05: who picks models? → the user, nothing silent). Startup
  (Chief of staff + 2 teams) left out.
- Export file: front matter + readable body + one ```` ```json antigem-team ```` block (`TeamPlan`), not YAML data.
- Jarvis gets Teams tools; Jarvis' own "teams" are **kept** (removing a working feature is the user's call).
- Website: one draft page `antigem_website/src/content/docs/05-power-features/17-teams.md` (`draft: true`; Teams is
  not released yet).

### Built
- `share/TeamShare` (`TeamPlan`, export of a team or everyone with optional memory, redaction, parse, create after the
  review: names checked first, access capped at Edit, routines paused, team names de-duplicated), `JarvisTeams`
  (overview with Needs-you ids, send as task / message, answer) + `jarvis_teams`, `jarvis_teams_send`,
  `jarvis_teams_answer` in JarvisMcp (blocked while the phone is locked like other actions).
- UI `PlanUi`: templates (Dev squad, Research desk, Review pair; souls from the editor's role texts), the review page
  (names, include, agent chips, model + thinking, memory switch, routines note, Create), Export dialog (Include memory
  and lessons → system file picker). New → From a template (also with no members), Teams ⋮ → Import a team / Export
  everyone, team ⋮ → Export team. `ModelPicker` made internal for reuse.
- i18n pass: the last hardcoded English in ui/teams (Delete …?, section headings, "· lead", "· host", "asks", "will
  answer when free", budget hint). TalkBack: new switch rows read as one item (`toggleRowSemantics`), routine switches
  named after their routine.
- Admin tools `team_admin_jarvis_teams`, `team_admin_jarvis_send`. Unit tests TeamsPhase7Test (2).

### Found while testing Phase 7
- **Crash (from Phase 2): deleting a team closed its page twice** (the Delete button's back + the page's own "my team
  is gone" back), the second took the Teams home too, the page stack became empty → `NoSuchElementException` in
  `TeamsScreen` (the app restarted into its crash screen). Deleting a member or a chat had the same double back.
  Fixed: every page closes only itself and only while it is on top (`popIf`), and an empty stack falls back to Home.
- The system file picker showed "No items" in a folder that had files (Pictures/JarvisAvatarTest/edge): a picker
  quirk, not ours; the import filter is now `*/*` anyway (shared files often come with odd types).

### Phone test (2026-12-05, ai.antidev)
- Template: New → From a template → chips Dev squad / Research desk / Review pair; members pre-set to the new-chat
  agent (Antigravity) and "Agent's default"; switched Ben and Vera to Claude Code → Create → team "Review pair" (lead
  Ben) with their faces; Ben answered in persona naming Vera.
- Export: team ⋮ → Export team → dialog (Include memory and lessons off) → system picker → `Review-pair.antigem-team.md`
  (front matter, body, data block, no memory).
- Import: Teams ⋮ → Import a team → the file (from Download) → review with taken names as Ben2 / Vera2, agents kept →
  Create → "Review pair 2", access edit. Then deleted again (team, Ben2, Vera2, the files).
- Jarvis code (`team_admin_jarvis_*`, Jarvis itself is off in the debug app): overview listed members, teams, open tasks,
  Needs you; send to "Review pair" → task #14 for Ben with its card and report in the team chat ("isPasswordStrong").
- Routines page and New routine dialog checked on screen; localized "Delete …?" titles shown.
- Crash found and fixed (see above); after the fix deleting Ben2 on screen went back to the Teams home without errors.

### Phase 7 leftovers
- Jarvis by voice not tried (Jarvis is off in the debug app; its tools use the tested code). Jarvis' own teams kept.
- Startup template (Chief of staff + 2 teams), importing VS Code Crew / OpenMausBot packages: not built.
- The website page is a draft (`draft: true`), not checked in the site build; remove the flag when Teams ships.
- Health reasons (MemberHealth) and Growth history labels are still English (also read by agents).
- Test data on the phone: team Review pair (Ben, Vera), task #14.

## After Phase 7 (2026-12-05, user: "add those worth adding")
- **AntiGem's own notification** gets "Teams: 2 working · 1 needs you" while members work or something waits on the
  user (`TeamCore.statusLine`, observed in `AntiGemService.observeTeams`; only the text changes, only when it differs;
  nothing shown when Teams is idle).
- **Member chats in the chat list** show the member's face and "Raj · <title>" (`TeamCore.memberOfListedChat`, an
  in-memory map refreshed with the hidden-chat gate; other chats unchanged). Fixes the Phase 1 leftover "drawer rows
  of member DMs show the agent icon".
- Not done on purpose: Startup template, removing Jarvis' own teams (user's call later).
- Phone-tested: the chat list shows "Raj · Lin's Nepal capital question" / "Mia · Continue WebSockets chat" with their
  faces, other chats unchanged; AntiGem's notification read "Teams: 1 working · 0 sessions" while Raj worked on #15 and
  "0 sessions" after. Faces under 30 dp were cut off (the pet is drawn at a fixed size) → `FaceArt` zooms out below
  30 dp to keep the 30 dp framing (faces of 30 dp and more unchanged).
- Test data: task #15 (Raj).
- **Settings → Teams** (user, 2026-12-05): a Teams row in the app's Settings just above Jarvis, opening the same
  settings as Teams ⋮ → Settings (`TeamsSettingsContent`, shared by both; `SettingsSection.TEAMS` in SettingsDialog).
  Phone-checked: row above Jarvis, page opens with the Settings header.
- Settings → Teams starts with an "Open the Teams page" card (only there, not on the Teams page's own settings):
  Settings closes and the Teams page from the page overview opens (`TeamsNav.open()`). Phone-checked.


## 2026-12-10
- Teams links: `TeamsNav` carries one pending link with its origin (outside replaces the stack, inside pushes), and the Teams page seeds its stack from it. Back at the root closes the page; Needs links open the Needs sheet.
- Drawer Teams tree: subagent-style rows (animated expand, rotating chevron, count pill), expansion survives closing the drawer, members expand to New chat plus their DM topics, long press opens the member page.
- Drawer filter pills can be reordered (up/down arrows, All included) and wrapped to lines from ⋮ → Filter tabs; the order and the wrap flag persist in AuthPreferences.
- Teams drawer tree reworked (2026-12-10): group rows only expand and highlight like an active chat, one "Group chat history" row per group opens the chat (TeamSessions are per member, so they are not listed), member topics load only when expanded, child lines use the 90 degree corner arrow, and the Teams page fades and rises in when opened.
