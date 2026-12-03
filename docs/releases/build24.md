# GoldenAge Retro 1.33.0.0 · build 24

Standalone-emulator discovery and clearer first-time setup. RetroArch is optional. Choose your standalone emulator
from Play with, refresh installed choices, or follow the official installation guidance.

[Signed download and checksum](v1.33.0.0.md) · [Previous published build 23](build23.md).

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

## Qualification

Two regression tests failed against the original catalog, demonstrating missing Joey64 and standalone-edition coverage.
The physical-screen regression also failed before the screen-identity correction and passed after it.

The exact production-signed build 24 was installed in place on AYN Thor, Odin Lite M2, Retroid Pocket Flip 2 and Retroid Pocket Duo. All four installed APKs matched the release SHA-256 byte for byte, and About showed build 24 on each. GoldenAge data was retained. Test choices were restricted to separate game copies; existing game files and platform defaults were preserved.

On Odin, selected-game launches reached the correct title or boot sequence in Joey64, M64Plus FZ, PPSSPP, Dolphin, DraStic, ARMSX2, redream and Yaba Sanshiro Z Pro. Joey64 also opened a different second game with its process already running. On Duo, Citra MMJ and melonDS showed the selected 3DS and DS games on both physical panels. Return checks covered the same Library query and game details. Native emulator exit was verified where its controls responded; other tests resumed GoldenAge after ending only the test session. See the [versioned emulator record](../EMULATOR-VERSIONS.md) for individual results and limits.

Touch opened Play with on both handhelds. On Duo, injected D-pad and gamepad events selected Play with, opened the chooser on the lower details display and closed it with B. These are on-device injected-event checks, not a person pressing the physical buttons.

The final local host run recorded 3,587 passing test executions, 32 environmental skips and no failures. All 148 selected Android instrumentation checks passed on an isolated Android emulator, including chooser recovery, launch contracts and dual-screen identity/restoration. Debug/release lint, APK assembly, release-surface, source, secret, privacy and documentation gates passed. The production signature, alignment, embedded source revision and signed/unsigned payload equivalence were verified.

Flip 2's existing SD card was unavailable, so its installation/About checks do not constitute a game-launch pass. No fresh build 24 BBS throughput/idle, TV, Galaxy S25 or physical-button qualification is claimed. Earlier build-specific results remain in the [build 23 notes](build23.md). Emulator startup/rendering failures observed after a correct handoff are recorded separately from GoldenAge behavior.
