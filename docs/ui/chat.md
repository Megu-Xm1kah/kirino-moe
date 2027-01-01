# Chat visual concepts

These drawings explore possible layouts. They do not document a shipped interface. Names, counts and timings are illustrative.

## Source map

Observed in source at `aec0c93e`. Paths start at `app/src/main/java/ai/antigem/`.

| Sections | Source | What to inspect |
| --- | --- | --- |
| 01, 09 | `ui/chat/ChatScreen.kt`, `ui/components/ChatInputBar.kt` | Conversation and composer |
| 02, 06, 08 | `ui/chat/WorkerActivity.kt`, `ui/chat/ChatMcpWorkers.kt` | Worker status labels, activity rows and worker requests |
| 03, 04 | `ui/components/CallbackDetails.kt`, `ui/components/QueuedMessagesCard.kt` | Callback matching and queue previews |
| 05 | `ui/components/AgentToolCallCard.kt`, `ui/components/ToolCallExpansionCache.kt` | Tool cards and expansion state |
| 07 | `ui/core/CoreSidebar.kt`, `data/preferences/SummonedChatLinks.kt` | Sidebar and parent–worker links |

**Observed.** `ChatInputBar` calls `PendingCallbackQueue` and `QueuedMessagesCard` separately. The queued message preview can also identify callbacks.

**Proposed.** Section 04 brings both counts into one control with separate expanded lists. Treat the grouping, actions, navigation and placement throughout as design proposals.

## 01. Complete chat anatomy

```diagram
╭────────────────────────────────────────╮
│ ◯ ◇ ▣ ▱ ⚙ ◎ ≡                          │
├────────────────────────────────────────┤
│ ☰ AGY migration and improvements ⊞     │
│ Antigravity · Phone · kirino           │
├────────────────────────────────────────┤
│                                        │
│ Fri, 1 Jan, 23:29                      │
│                                        │
│ ╭───────────────────────╮              │
│ │ Investigate AGY and   │              │
│ │ fix the callbacks.    │              │
│ ╰───────────────────────╯              │
│                                        │
│ [EXECUTE] I'll dispatch three workers. │
│                                        │
│ ◉──╭─────────────────────────────────╮ │
│ │  │ 8 tools 3 thoughts 42s          │ │
│ │  │ Ran chat_new                    │ │
│ │  ╰─────────────────────────────────╯ │
│ │                                      │
│ ├──╭─────────────────────────────────╮ │
│ │  │ ⑂ SUMMON 3 workers              │ │
│ │  │                                 │ │
│ │  │ AGY Bridge fixes ✓              │ │
│ │  │ Codex Integration ●             │ │
│ │  │ OC Code review ✓                │ │
│ │  ╰─────────────────────────────────╯ │
│ │                                      │
│ ╰──╭─────────────────────────────────╮ │
│    │ ↙ CALLBACK 2 arrived            │ │
│    │                                 │ │
│    │ AGY Fixed parsing ✓             │ │
│    │ OC Review passed ✓              │ │
│    ╰─────────────────────────────────╯ │
│                                        │
│ ↓ 38.3k ↑ 4.4k ϟ 152.8k 1m 24s         │
│                                        │
│ ▣ ▦ ↻ {}                               │
│                                        │
│ ✳ Working...                           │
│                                        │
├────────────────────────────────────────┤
│ Context Permissions Thinking Prompts   │
│                                        │
│ ╭────────────────────────────────────╮ │
│ │ ▤ 2 messages ↙ 1 callback ⌃        │ │
│ ╰────────────────────────────────────╯ │
│ ╭────────────────────────────────────╮ │
│ │ Reply to Gemini...                 │ │
│ │                                    │ │
│ │ ⊕ ◈ Neon Low 92% ⌄ ♧ ■             │ │
│ ╰────────────────────────────────────╯ │
╰────────────────────────────────────────╯
```

## 02. Summon cards

**Single worker**

```diagram
◇──╭────────────────────────────────────╮
│  │ ⑂ SUMMON 1m 24s                    │
│  │                                    │
│  │ ✾ Fix callback delivery ↗          │
│  │ Codex · Astra 6.3 · Medium         │
│  │                                    │
│  │ 12 tools 4 thoughts                │
│  │ 3 files +142 −38                   │
│  │                                    │
│  │ ● Running Details ›                │
│  ╰────────────────────────────────────╯
```

**Multiple workers, collapsed**

```diagram
◇──╭────────────────────────────────────╮
│  │ ⑂ SUMMON 3 workers ⌄               │
│  │                                    │
│  │ ∧ ✾ ▣ 2 completed 1 running        │
│  ╰────────────────────────────────────╯
```

**Multiple workers, expanded**

```diagram
◇──╭────────────────────────────────────╮
│  │ ⑂ SUMMON 3 workers ⌃               │
│  │                                    │
│  │ ████████████████░░░░░░░░ 2/3       │
│  │                                    │
│  │ ∧ AGY bridge implementation        │
│  │ Neon Low ✓ 48s ↗                   │
│  │ ────────────────────────────────── │
│  │ ✾ Kotlin integration               │
│  │ Astra Medium ● 72s ↗               │
│  │ Editing AgyChatBackend.kt          │
│  │ ────────────────────────────────── │
│  │ ▣ Independent review               │
│  │ DS V4.1 Flash ✓ 39s ↗              │
│  │                                    │
│  │ 34 tools · 8 files · +381 −67      │
│  ╰────────────────────────────────────╯
```

## 03. Callback cards

**Successful completion**

```diagram
↵──╭────────────────────────────────────╮
│  │ ↙ CALLBACK 1m 42s                  │
│  │                                    │
│  │ ✾ Fix callback delivery ↗          │
│  │ Codex · Astra 6.3 · Medium         │
│  │                                    │
│  │ Fixed the tool event parser and    │
│  │ added regression coverage.         │
│  │                                    │
│  │ ✓ Completed Details ›              │
│  ╰────────────────────────────────────╯
```

**Waiting for permission**

```diagram
↵──╭────────────────────────────────────╮
│  │ ↙ CALLBACK 32s                     │
│  │                                    │
│  │ ∧ Review AGY permissions ↗         │
│  │ Gemini Neon · Medium               │
│  │                                    │
│  │ ! Needs your approval              │
│  │                                    │
│  │ $ git log --stat                   │
│  │                                    │
│  │ [Deny] [Open] [Allow]              │
│  ╰────────────────────────────────────╯
```

**Grouped callbacks**

```diagram
↵──╭────────────────────────────────────╮
│  │ ↙ CALLBACK 3 returned ⌃            │
│  │                                    │
│  │ ∧ Helium worker 6.4s               │
│  │ Generated AGY output. ✓            │
│  │ ────────────────────────────────── │
│  │ ✾ Codex worker 9.0s                │
│  │ Generated Codex output. ✓          │
│  │ ────────────────────────────────── │
│  │ ▣ OpenCode worker 4.0s             │
│  │ Generated OC output. ✓             │
│  │                                    │
│  │ ✓ All workers completed            │
│  ╰────────────────────────────────────╯
```

## 04. Unified queue

**Collapsed**

```diagram
╭────────────────────────────────────────╮
│ ▤ 2 messages │ ↙ 3 callbacks ⌃         │
╰────────────────────────────────────────╯
╭────────────────────────────────────────╮
│ Reply to Gemini...                     │
│                                        │
│ ⊕ ◈ Neon Low 92% ⌄ ♧ ■                 │
╰────────────────────────────────────────╯
```

**Callbacks expanded**

```diagram
╭────────────────────────────────────────╮
│ ▤ Messages 2 ↙ Callbacks 3 ⌄           │
│ ━━━━━━━━━━━━━                          │
│                                        │
│ ✾ Fix AGY callback delivery 12s        │
│ Astra Medium · Completed ›             │
│ ────────────────────────────────────   │
│ ∧ Review AGY permissions 8s            │
│ Neon Low · Completed ›                 │
│ ────────────────────────────────────   │
│ ▣ Investigate startup lag 3s           │
│ Sail · Needs approval ›                │
│                                        │
│ ◷ Delivering when this turn ends       │
╰────────────────────────────────────────╯
╭────────────────────────────────────────╮
│ Reply to Gemini...                     │
│                                        │
│ ⊕ ◈ Neon Low 92% ⌄ ♧ ■                 │
╰────────────────────────────────────────╯
```

**Regular messages expanded**

```diagram
╭────────────────────────────────────────╮
│ ▤ Messages 2 ↙ Callbacks 3 ⌄           │
│ ━━━━━━━━━━━━━                          │
│                                        │
│ 1 Also check cold startup ↑ ×          │
│ ────────────────────────────────────   │
│ 2 Don't push until reviewed ↑ ×        │
│                                        │
│ ◷ Sends when the agent is done         │
╰────────────────────────────────────────╯
╭────────────────────────────────────────╮
│ Reply to Gemini...                     │
│                                        │
│ ⊕ ◈ Neon Low 92% ⌄ ♧ ■                 │
╰────────────────────────────────────────╯
```

## 05. Tool activity states

**Collapsed, running**

```diagram
◉──╭────────────────────────────────────╮
│  │ ⚒ 12 tools ◇ 4 thoughts 24s ⌄      │
│  │ Reading AgyChatBackend.kt          │
│  ╰────────────────────────────────────╯
│
✳ Thinking...
```

**Collapsed, completed**

```diagram
✓──╭────────────────────────────────────╮
   │ ⚒ 12 tools ◇ 4 thoughts 32s ⌄      │
   │ 4 files changed +142 −38           │
   ╰────────────────────────────────────╯
```

**Expanded, thoughts collapsed**

```diagram
◉──╭────────────────────────────────────╮
│  │ ⚒ 12 tools ◇ 4 thoughts 24s ⌃      │
│  ├────────────────────────────────────┤
│  │ › ◇ Thinking process · Checking... │
│  │ ────────────────────────────────── │
│  │ ▤ AgyWorkers.kt ›                  │
│  │ ────────────────────────────────── │
│  │ ▣ git status ›                     │
│  │ ────────────────────────────────── │
│  │ › ◇ Thinking process · Found...    │
│  │ ────────────────────────────────── │
│  │ ▤ ChatMcp.kt ›                     │
│  ╰────────────────────────────────────╯
```

**Expanded, individual thought expanded**

```diagram
◉──╭────────────────────────────────────╮
│  │ ⚒ 12 tools ◇ 4 thoughts 24s ⌃      │
│  ├────────────────────────────────────┤
│  │ ⌄ ◇ Thinking process               │
│  │                                    │
│  │ Checking the callback's turn       │
│  │ identity and delivery status.      │
│  │                                    │
│  │ ────────────────────────────────── │
│  │ ▤ AgyWorkers.kt ›                  │
│  │ ────────────────────────────────── │
│  │ › ◇ Thinking process · Found...    │
│  ╰────────────────────────────────────╯
```

**Expanded file changes**

```diagram
✓──╭────────────────────────────────────╮
   │ ▤ Files changed 3 ⌃                │
   │                                    │
   │ M AgyWorkers.kt +42 −12            │
   │ M ChatMcp.kt +84 −26               │
   │ A CallbackTest.kt +16 −0           │
   │ ────────────────────────────────── │
   │                                    │
   │ Total +142 −38                     │
   │                                    │
   │ [View diff] [Review]               │
   ╰────────────────────────────────────╯
```

## 06. Worker-side chat

```diagram
╭────────────────────────────────────────╮
│ ☰ Fix AGY callback delivery ⊞          │
│ ✾ Codex · Phone · kirino               │
├────────────────────────────────────────┤
│                                        │
│ ╭────────────────────────────────────╮ │
│ │ ⑂ Summoned by AGY Neon Low ↗       │ │
│ │ AGY migration and improvements     │ │
│ ╰────────────────────────────────────╯ │
│                                        │
│ ╭────────────────────────╮             │
│ │ ⑂ SUMMON · From AGY    │             │
│ │                        │             │
│ │ Fix callback delivery  │             │
│ │ for tool-using turns.  │             │
│ │                        │             │
│ │ Show full brief ⌄      │             │
│ ╰────────────────────────╯             │
│                                        │
│ [EXECUTE] I'll trace the callback.     │
│                                        │
│ ✓──╭─────────────────────────────────╮ │
│    │ 12 tools 4 thoughts 42s         │ │
│    │ 3 files changed +142 −38        │ │
│    ╰─────────────────────────────────╯ │
│                                        │
│ [DONE] Fixed callback parsing.         │
│                                        │
│ ↓ 2.1k ↑ 348 ϟ 561k 24s Astra          │
│                                        │
│ ↙ Callback delivered to AGY ✓          │
│                                        │
╰────────────────────────────────────────╯
```

## 07. Sidebar hierarchy

```diagram
╭────────────────────────────────────────╮
│ Kirino ⌕ + ⋮                           │
│                                        │
│ [All] ∧ AGY ▣ OC ✾ Codex ◉ DSH         │
│                                        │
│ ▰ projects 185 ──────────────────── ⌄  │
│                                        │
│ ∧ Configure agent memory now ⋮         │
│ ● Running                              │
│                                        │
│ ▣ AGY migration and fixes ⋮            │
│ │ ⑂ 7 workers ● 2 active 5/7 ⌃         │
│ │                                      │
│ ├─ ∧ Build Python CLI 3m ⋮             │
│ │ ✓ Completed                          │
│ │                                      │
│ ├─ ∧ Cross-harness test now ⋮          │
│ │ │ ⑂ 3 workers ● 1 active ⌃           │
│ │ │                                    │
│ │ ├─ ✾ Codex worker ✓ 9s               │
│ │ ├─ ▣ OpenCode worker ✓ 4s            │
│ │ ╰─ ∧ Helium worker ● 8s              │
│ │                                      │
│ ├─ ▣ Permission review now ⋮           │
│ │ ◷ Needs approval                     │
│ │                                      │
│ ╰─ ▣ Push & CI delivery 2m ⋮           │
│ ✓ Completed                            │
│                                        │
│ ⌄ Show 3 more workers                  │
│                                        │
│ ∧ Review agent memory 20m ⋮            │
│ ▣ Greeting 3h ⋮                        │
│                                        │
├────────────────────────────────────────┤
│ ⚙ ⋮ ∧ ▣ ✾ ◉ Accounts                   │
╰────────────────────────────────────────╯
```

## 08. Live worker manager

```diagram
╭────────────────────────────────────────╮
│ ━━━━━                                  │
│ ⑂ Workers ×                            │
│                                        │
│ [All 3] [Running 1] [Completed 2]      │
│                                        │
│ ✾ Kotlin integration 1m24s             │
│ ● Running · 14 tools                   │
│ Editing AgyChatBackend.kt              │
│                                        │
│ [Open ↗] [Follow-up] [Stop ■]          │
│                                        │
│ ────────────────────────────────────── │
│                                        │
│ ∧ Bridge implementation 48s            │
│ ✓ Completed · +142 −38                 │
│ [Open ↗] [View result]                 │
│                                        │
│ ────────────────────────────────────── │
│                                        │
│ ▣ Independent review 39s               │
│ ✓ Completed · 2 findings               │
│ [Open ↗] [View result]                 │
│                                        │
╰────────────────────────────────────────╯
```

## 09. Worst-case composer congestion

This is the combination I'd particularly want us to test.

```diagram
╭────────────────────────────────────────╮
│ Last assistant response...             │
│                                        │
│ ✳ Working...                           │
│                                        │
│ ╭────────────────────────────────────╮ │
│ │ ⑂ 3 workers ● 1 active ✓ 2         │ │
│ ╰────────────────────────────────────╯ │
│                                        │
│ ╭────────────────────────────────────╮ │
│ │ ! Run a command? 1 of 3            │ │
│ │                                    │ │
│ │ $ git log --oneline                │ │
│ │                                    │ │
│ │ Deny Always Allow                  │ │
│ ╰────────────────────────────────────╯ │
│                                        │
│ Context Permissions Thinking Prompts   │
│                                        │
│ ╭────────────────────────────────────╮ │
│ │ ▤ 2 messages ↙ 3 callbacks ⌃       │ │
│ ╰────────────────────────────────────╯ │
│ ╭────────────────────────────────────╮ │
│ │ [IMG] [IMG] [PDF] [+2]             │ │
│ │                                    │ │
│ │ Also investigate the following...  │ │
│ │                                    │ │
│ │ ⊕ ◈ Neon Low 92% ⌄ ♧ ↑             │ │
│ ╰────────────────────────────────────╯ │
│                                        │
│ ┌────────────────────────────────────┐ │
│ │                                    │ │
│ │ Android keyboard                   │ │
│ │                                    │ │
│ └────────────────────────────────────┘ │
╰────────────────────────────────────────╯
```

## Verification checklist

Leave each item open until exercised in a running UI. Check the diagrams separately in the renderer for border alignment around symbols and nested cards.

- [ ] **01–03** Start one worker, then three. Collapse and expand while one finishes and another requests approval. Match each callback to its worker and check the group totals.
- [ ] **04** Try an empty queue, messages alone, callbacks alone and both together. Switch lists, remove a message and finish the turn. Check each remaining item arrives once.
- [ ] **05** Expand a running tool group, toggle one thought and inspect file changes. Check the counts, diff totals and expansion state after completion.
- [ ] **06–08** Open a nested worker from the sidebar, expand its brief and return to the correct parent. Filter the manager, stop a running worker and open a completed result. Compare statuses across views.
- [ ] **09** On a narrow screen with large text, open the keyboard with a draft, attachments, both queues, active workers and a permission prompt. Check that approval controls and send remain reachable and the draft survives keyboard dismissal.
