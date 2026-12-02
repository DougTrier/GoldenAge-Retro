# GoldenAge Retro 1.33.0.0 · build 23

This release includes BBS connection recovery, a larger responsive terminal, compatible receiving folders and unobtrusive update notices. Build 23 is the documentation follow-up to the build 22 implementation. [Current download and checksum](v1.33.0.0.md) · [Previous published build 17](build17.md).

## Changes since the published build 17

- **BBS connection recovery.** Update public discovery routes, publish announcements when another relay joins, and back off a relay’s rate-limited writes. Keep authenticated-receive deadlines, approvals, encryption and file permissions intact. Third-party relay availability still varies.
- **More room for BBS.** Use a larger terminal frame with a side rail, or Menu in compact windows. Files, area settings, management and connection tasks have separate views. White and green terminal themes cover the terminal text consistently.
- **Reach every saved contact.** The dial form and contacts scroll together in a short window so the complete actions stay reachable.
- **Choose a compatible receiving folder.** BBS uses its own chooser for app-owned and explicitly authorized shared folders that support direct and relay receiving. App-owned files are removed on uninstall; shared storage files remain. Existing Android tree grants still support their existing direct-transfer route.
- **Notice available updates.** A small red Update available control sits below Settings. Enabled checks run on launch and hourly while GoldenAge is active; an overdue check waits until the launcher returns to the foreground. Dismiss a build or disable notices. Manual checks remain, and downloading/installing requires your choice.
- **A cleaner random-game reel.** Unknown genre uses a retro-colored question mark instead of the word Unknown.
- **Current help and development disclosure.** Correct the BBS-specific offline receiving-folder instructions and document agentic AI-assisted development, 900+ documented engineering invariants, release gates and physical-device testing. [Screen controls](../SCREENS.md) explain arrangement and controller focus.

## Qualification

The exact production-signed build 23 was installed in place on AYN Thor, Odin Lite M2, Retroid Pocket Flip 2, Pocket 5, Pocket Duo and ANBERNIC RG556. Every installed APK matched the signed release hash; About showed build 23 on all six. Original installation dates and the existing Library counts were preserved. No app data was cleared and no proof app was installed on these handhelds.

The full local host run passed 3,571 unique cases with 32 environmental skips and no failures. A separate explicit TLS-provider suite restored nine passing tests from matching cached inputs, leaving 23 environmental skips (3,580 distinct passes combined). This is not a fresh public-network probe. Debug/release lint, APK assembly, release-surface, source, secret, privacy and documentation gates passed.

Earlier evidence remains attributed to its binary: build 20 passed a 45-minute awake foreground idle, fresh chat, each caller redial and host off/on reconnection on Thor, Flip 2 and Odin. Build 21 completed five simultaneous downloads of the same 52,428,958-byte ZIP from Thor; all five showed verified completion and fresh messages reached all six devices afterward. Three saved files were independently hashed; two protected internal files were confirmed by the app’s verification pipeline. Mixed routes were used, so this is not a maximum-LAN-throughput result.

Build 22 passed 28 selected native UI checks at a wider viewport and 26 at a compact viewport on an isolated emulator. The compact-contact regression failed on the original implementation and passed after repair. Checks included receiving-folder selection, managed-file contents, cancellation, permissions, navigation, terminal colors and foreground update notices. Injected controller keys are not evidence of physical button presses.

At the owner’s request, the full transfer/idle test was not repeated for the build 23 documentation follow-up. No new build 23 transfer, idle, gameplay or physical-controller qualification is claimed. TV and Galaxy S25 were excluded from the six-handheld update. Earlier build 14 DS/3DS and build 12 nine-device observations remain historical.

## Manual wording note

The BBS-specific topic describes the new receiving chooser. The general Folder access topic retains older wording; [the BBS guide](../BBS.md#build-23-manual-clarification) gives the current steps. That general paragraph and expanded screen-focus help are queued for the next planned app build.
