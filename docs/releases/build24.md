# GoldenAge Retro 1.33.0.0 · build 24

Local release candidate for standalone-emulator discovery and setup recovery. The published download remains build 23
until signing and qualification are complete. This page does not claim that an unfinished candidate has passed.

## Changes

- Expand the standalone catalog with Joey64 and additional N64, PSP, GameCube/Wii, 3DS, DS, Wii U, PS2 and classic-system
  emulator editions. Check actual Android package/activity availability; do not inspect private emulator settings.
- Resolve explicitly reviewed activity variants while retaining existing route IDs and saved choices.
- Recover a renamed public content-URI activity only when the same emulator declares exactly one usable matching
  handler. Keep special launch protocols unchanged. Show installed editions and versions that have no usable entry.
- When Play cannot find a usable emulator, open Play with so the player can select or add an installed file-opening
  emulator, refresh the list or open official installation guidance. Adding an app does not launch a game or choose a default.
- State clearly throughout setup, Play with, BIOS guidance and offline Help that RetroArch is optional. Explain the
  standalone emulator's own initial setup, game-folder access and BIOS requirements separately.
- Replace misleading “no emulator installed” wording with a usable-launch-option message.
- Correct the general offline folder-help paragraph to distinguish Library selection from the BBS receiving chooser.
- Keep screen identity tied to each panel's physical mode when Android reports another resumed window's dimensions.
  Opening the companion screen must preserve a saved single-screen choice and leave its stored record unchanged.

See [emulator setup and compatibility](../EMULATORS.md) for the catalog, source references and edition-specific limits.

## Qualification status

Two regression tests failed against the original catalog, demonstrating missing Joey64 and standalone-edition coverage.
Host, native, signed-package and physical Flip 2 qualification are pending. Results will be recorded before publication.
