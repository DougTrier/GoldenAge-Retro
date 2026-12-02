# GoldenAge Retro 1.33.0.0 · build 22

Historical local candidate; this build was not published separately. The [current release](v1.33.0.0.md) identifies today’s download. References below to build 17 describe the published version at the time of this candidate’s review.
Local release candidate. The [published release](v1.33.0.0.md) remains build 17 until this candidate passes qualification and is promoted.

## Changes

- Retain the larger BBS frame, responsive side navigation or compact Menu, task-specific file and management screens, complete white/green terminal text, and the slot machine's retro unknown-genre question mark from [build 21](build21.md).
- Let the idle dial form and saved contacts scroll together so complete contact actions remain reachable in short windows. Active calls keep their existing controls.
- Choose BBS receiving folders inside GoldenAge, offering directory-backed app storage and explicitly authorized shared storage that support both direct and relay files. Android tree grants remain supported by the existing direct-transfer backend, but are no longer offered as new universal receiving targets. Transfer admission, receiving ownership and permissions are not relaxed.
- Retain the small red Update available control beneath Settings. Check metadata on launch and hourly while GoldenAge is active; overdue checks wait until the app returns to the foreground. Dismiss a build or turn automatic notices off; manual checks and explicit download/install consent remain.
- Show build 22 in About using the generated application version fields.
- Document agentic AI-assisted development and the project's engineering and testing process in the README and repository About description.

## Qualification

The full host build, debug/release lint, APK assembly and release-surface checks passed. The full test run passed 3,571 unique host cases with 32 environmental skips; a separate explicit TLS run passed nine of those skipped cases, leaving 23 environmental skips.

On an isolated Android emulator, 28 selected native UI checks passed at a wider window size and 26 passed at a compact size. These cover complete saved-contact actions with touch and controller keys, receiving-folder selection with an available Android picker, managed-device storage with independently verified file contents, storage cancellation and permissions, BBS navigation, green terminal text, pending edits and foreground update-notice behavior. Injected keys do not qualify physical controller buttons.

The production signature, signed payloads and in-place installation were verified on all six handhelds. The documentation review then found an outdated Android folder-picker instruction in the bundled offline Manual. Build 22 was not promoted; [build 23](build23.md) corrects that instruction before final qualification. Build 21's five-caller result and build 20's idle/reconnect result remain scoped to those binaries.
