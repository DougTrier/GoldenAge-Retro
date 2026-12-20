# GoldenAge Retro 1.34.1.6 · build 50

## The Hop mechanical interlocks & deck controls

- Switching between Vinyl, CD, and Cassette while audio is playing now reconciles the target deck cleanly: CD lids and cassette doors latch shut automatically so audio never plays behind an open lid or frozen disc, and leaving a deck retires any pending load or autoplay cleanly (`INV-HOP-CD-009`, `INV-HOP-TAPE-011`).
- Digital Play and Pause-Resume on CD and Cassette now engage immediately without waiting for vinyl tonearm travel, eliminating brief Stop-LED flashes and early Eject races. Ejecting a paused CD resets the cursor cleanly to `00:00`, and skipping tracks across an album midpoint in CD mode no longer triggers a vinyl sleeve reload.
- Reverse playback now reports active playing state consistently across transport bars, album cards, and fullscreen showcase (`INV-HOP-VINYL-012`).
- Dual-screen Command Deck buttons and Controls Drawer pills now observe live CD and Cassette mechanical state changes even while stopped, and Cassette rewind/fast-forward seek positions commit from every Play trigger (chassis, Command Deck, Fullscreen Showcase, Single-Screen Console, Mini-Player, and Gamepad).
- Vinyl Flip actions preserve cover art, vinyl label scans, track position, and proportional groove durations, ignore empty platters and single-sided albums, and keep Needle View and D-pad focus strictly aligned with visible controls.
- CD `HOLD` lock is now strictly obeyed by Shelf/Showcase `Unload`, `Load Disc`, Gamepad `L2`, and Single-Screen transport controls; double-tapping an open empty CD lid closes it cleanly; and Single-Screen 3D Crate `Tracks` opens the selected album tracklist.

## Discovery & Time Machine external links

- Opening a validated external reference link from the Retro Time Machine Newspaper now routes to the **companion (bottom) screen** on dual-screen handhelds so the newspaper and music stay uninterrupted on top (`INV-HOP-DISCOVER-002`, `INV-613`).
- On single-screen devices, external reference browsing keeps The Hop music playing in the background and returns straight back to the newspaper when you press Back/B (while launching a game still stops music immediately).

[Install GoldenAge Retro](../../README.md#install)
