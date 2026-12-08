# Gotchas

## Settings navigation and release builds

- A debug build can open while the minified release crashes at first draw. On Android 15, release 2.0.8 (161) threw `VerifyError` in `e32.invoke` because the generated call encoded zero argument registers for a method that required 256. The last working build, `991163c2`, used 255 in the corresponding call.
- The first bad change, `512c1ad5`, passed `SettingsWindow` into the large Settings block in `ChatScreen`. Reverting only the workspace picker or only the activity and switcher left the crash in place. R8's `-dontoptimize` also left it in place.
- Fix `00fb8a48` shares the Settings window through Compose and groups three initial Settings page values. The generated call uses 253 registers. The signed, optimized build from run `48183459661` opened on the phone. Keep new Settings navigation state out of the large chat composable where possible.
- The old Settings overlay disposed its navigation when closed, so returning from Chat reopened the root menu. Its exit animation also briefly drew Settings over Chat when switching back from another page. Check both paths on a signed build: Settings → Themes → Chat → Settings, and Settings → Themes → Files → Chat. Also check the unsaved server edits prompt when leaving Settings.
