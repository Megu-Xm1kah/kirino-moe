# Observed chat baseline

Codex Phone · dark UI · 2 January 2027 · local time · build unknown

These eight reconstructions use observer notes from phone screenshots. They record visible states and do not establish that any [visual concepts](chat.md) shipped. Concept numbers identify related drawings. In particular, a pinned worker strip does not establish the full manager in 08.

Titles, paths, line numbers and content are placeholders. Color names describe the original UI. Spacing is schematic. Read › as collapsed, v as expanded and Σ as the displayed sum.

## Visible evidence

### 1. 01:08:59 — Worker timeline collapsed

Concepts 01, 05 · Teal check marks share a left rail. The separate file summary repeats the first group’s totals.

```diagram
╭────────────────────────────────────────────╮
│ ✓ 4 tools   Σ 8ms                     ›    │
│ │ 2 files changed   +83 -70                │
│ │ 1 read   2 commands                      │
│ │ [Prose]                                  │
│ ✓ 2 tools   Σ 281ms                   ›    │
│   [Plain verification block]               │
│ ────────────────────────────────────────   │
│ Files changed   2 files   +83 -70          │
│ [Telemetry]                                │
│ [Actions]                                  │
╰────────────────────────────────────────────╯
```

### 2. 01:08:47 — Tool group and edit expanded

Concepts 05 · Both paths have open icons above the diff. The right edge of the content extends beyond the visible area.

```diagram
╭────────────────────────────────────────────╮
│ ✓ 4 tools                              v   │
│ │ ├ Command                                │
│ │ ├ Read                                   │
│ │ ├ v Pencil edit                          │
│ │ │   src/FileA   +79 -67   ↗              │
│ │ │   src/FileB    +4  -3   ↗              │
│ │ │   Old  New   Inline diff               │
│ │ │    n    ·    - [red row]          …    │
│ │ │    ·    n    + [green row]        …    │
│ │ └ Command                                │
╰────────────────────────────────────────────╯
```

### 3. 01:08:45 — Tool group expanded, edit collapsed

Concepts 05 · The header shows read and command counts. File totals are absent in this capture.

```diagram
╭────────────────────────────────────────────╮
│ ✓ 4 tools                              v   │
│ │ 1 read   2 commands                      │
│ │ ├ Command                                │
│ │ ├ Read                                   │
│ │ ├ › Pencil edit                          │
│ │ └ Command                                │
╰────────────────────────────────────────────╯
```

### 4. 01:08:14 — Worker navigation and nested diff

Concepts 01, 05, 09 · A back arrow occupies the usual menu position. The floating scroll-down control sits above the chips.

```diagram
╭────────────────────────────────────────────╮
│ ← [Worker title]                           │
│ ────────────────────────────────────────   │
│ │ └ v Edit 4 files   +106 -265   74ms      │
│ │     FileA… FileB… FileC… FileD…          │
│ │     src/FileA     src/FileB              │
│ │     src/FileC     src/FileD              │
│ │     [Merged diff]                        │
│ │     [Diff rows]                          │
│                                   (↓)      │
│ [Chip row]                                 │
╰────────────────────────────────────────────╯
```

### 5. 01:07:34 — Parent tool details and pinned worker

Concepts 02, 05, 08, 09 · The same worker appears in the timeline and above the composer.

```diagram
╭────────────────────────────────────────────╮
│ ✓ 4 tools   31s                        v   │
│ │ 3 commands                               │
│ │ └ v chat_new                             │
│ │     MCP JSON   12/32 lines   [folded]    │
│ │                                          │
│ └ Blue Summon   AGY Neon medium            │
│   9 tools   2 thoughts   Ran bash   0s     │
│ ────────────────────────────────────────   │
│ Pinned   AGY Neon medium                   │
│ 9 tools   2 thoughts   Ran bash   0s       │
│ [Composer]                                 │
╰────────────────────────────────────────────╯
```

### 6. 01:07:25 — Callback followed by another summon

Concepts 02, 03, 05, 08 · The callback shows Details and an open-chat icon. The pinned strip repeats the summon state.

```diagram
╭────────────────────────────────────────────╮
│ Purple Callback   Astra low                │
│ 21 tools   Idle   2m13s   Details   ↗      │
│ │                                          │
│ ✓ 4 tools                              ›   │
│ └ Blue Summon   Neon medium                │
│   8 tools   +5   2 thoughts                │
│   Ran bash   0s                            │
│ ────────────────────────────────────────   │
│ Pinned   Neon medium                       │
│ 8 tools   +5   2 thoughts   Ran bash   0s  │
╰────────────────────────────────────────────╯
```

### 7. 01:07:19 — Callback between timeline entries

Concepts 01, 03, 05, 08 · The callback follows the response actions. The pinned reviewer has a separate tool count.

```diagram
╭────────────────────────────────────────────╮
│ [Prose]                                    │
│ [Telemetry]   [Actions]                    │
│ │                                          │
│ Purple Callback                            │
│ 9 tools   Idle   1m28s                     │
│ │                                          │
│ ✓ 3 tools                                  │
│ [Prose]                                    │
│ [Code block]                               │
│ ────────────────────────────────────────   │
│ Pinned   AGY reviewer                      │
│ 3 tools   1 thought   0s                   │
╰────────────────────────────────────────────╯
```

### 8. 01:07:16 — Collapsed worker group and composer

Concepts 02, 08, 09 · Each C represents a Codex mark. The collapsed row shows an aggregate count. Chip labels wrap here for readability.

```diagram
╭────────────────────────────────────────────╮
│ ✓ 5 tools                                  │
│ └ Blue Summon   4 workers              ›   │
│   C   C   C   C    60 tools                │
│ [Table]                                    │
│ ────────────────────────────────────────   │
│ Pinned   AGY reviewer                      │
│ 3 tools   1 thought   1s                   │
│ [Context] [Plan] [Full access]             │
│ [Reasoning Medium] [Limits] [Review]       │
│ [Composer]                                 │
╰────────────────────────────────────────────╯
```

## Questions to verify

- **Captures 1–3.** When do file totals appear in the group header? Compare the same completed group before and after toggling the edit. The captures alone do not explain the difference.
- **Captures 2 and 4.** Can a reader reach the clipped diff columns and recover full filenames on a narrow screen?
- **Captures 5–8.** What interval does each timer measure? Check the tool sum, group duration, Idle label and pinned worker timer independently. The reviewer shows 1s and later 0s. Those values alone do not establish a reset or a countdown.
- **Captures 5–8.** Do the timeline and pinned strip update together? What does +5 count, and how does the four-worker total change as workers finish?
