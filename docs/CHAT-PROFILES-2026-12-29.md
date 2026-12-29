# Chat profiles and workspace audit, 29 December 2026

Baseline custom 73ffac54. These are source findings and acceptance checks. Device timings and screenshots for the new work are still pending.

## Model selection

OpenCode profiles use the full provider/model ID. Gemini Web and chatgpt-web/gpt-6.2-instant suggest notools. Other OpenCode model picks suggest build. Keep preserves the chat mode, Auto removes the saved override. Selecting a model can therefore leave Plan. Choose Keep or Plan for models that must stay in planning mode. The permission preference stays separate. Phone and Lab currently share profiles for identical model IDs. Custom agents must exist on the target.

Changing a default edits the next pick. Tap the model to apply. New chat on a NoTools entry opens a separate conversation. An existing session still contains its previous messages and tool results. NoTools does not remove upstream system prompts.

Codex offers plan and default. DSH changes plan through a live slash command. AGY uses family variants. An explicit ChatMCP mode or effort wins over its model profile. Use chat_mode to verify a worker after creation, especially after a remote reconnect. DSH requires chat_mode after creation. AGY has no generic plan/build API.

## Prompt accounting

A local Gemini Helium assistant record had agent notools and 4,328 input tokens. The preceding user text was 10,091 characters, including three expansion bodies of 7,765, 2,005 and 164 characters. Seven characters were outside the wrappers. This is evidence of app overhead. The remaining provider input cannot be attributed from the stored user message alone.

Full Prompt measures the app message. The offline Gemini inspector accepts an OpenAI chat request on stdin through python -m gemini_openai.prompt_audit in the adapter repository. It reports raw role lengths, packed prompt length, schema overhead and an estimate. Use synthetic fixtures. Role sizes before truncation cannot be added to the packed total.

## Acceptance matrix

- Compare identical first turns on fresh NoTools and Build chats. Check standing instructions, user language, attachments, schema overhead and the first turn after changing back to Build.
- Start a Build worker with NoTools selected elsewhere. Open it during streaming, after completion and after restart. Compare the pill, chat_mode and the stored assistant agent. Repeat with Plan and a custom agent.
- Interrupt model switching with a network failure, navigate to another session and test an unavailable agent. Confirm rollback, current session ownership and unchanged approval preferences.
- Change thinking twice before sending. Expect a single expandable transition with the final variant. Keep warnings and failures visible. Expand a step group with large fonts and RTL. Confirm connector alignment, TalkBack labels and uninterrupted streaming.
- Compare local and cloud AGY pickers independently. Cloud families have their own profile keys. DSH command completion must be checked against the actual server.

## Workspace roadmap review

- Core already keys list state by folder, machine, tab and root. Directory reads use IO and deep search is explicitly triggered. Test target changes during a scan, cancellation and duplicate script taps before adding a polling dashboard.
- Theme Studio already has a draggable sheet and undo history. Compare saved vs previewed chat, Core and History under linked and independent focus. Exercise large fonts and narrow landscape.
- Companion glass records the workspace and may record a second layer when inside blur exceeds outside blur. Blur effects and the clipping path are created in draw code. Measure frame times and allocation rate during movement before caching effects or paths. Verify the fallback below Android 12.
- Compare idle, scrolling and streaming with ambient effects off and on. Record frame percentiles, thermal state and memory on the same device. Keep text reveal timing unchanged.
