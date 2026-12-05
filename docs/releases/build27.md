# GoldenAge Retro 1.33.0.0 · build 27

Local candidate; the published download remains build 26.

## What changed

- Add the standalone GBA DS Android emulator for Game Boy Advance games through its public launcher and `rom` device-path extra.
- Preserve the emulator’s own warm-task handling and adjacent ROM save/patch location.

GBA DS needs its normal Android storage permission. It uses two displays for GBA content; it is not a Nintendo DS emulator. The [project’s frontend contract](https://github.com/kyannon/gba-ds/wiki/Launching-from-Android-frontends) documents the interface.

## Qualification

The missing-route regression failed before the connector was added. The local host suite and Android lint passed, as did 23 on-device launch-route checks.

The isolated AUDIT candidate detected official GBA DS 1.8 (944), cold-launched two copied Game Boy Advance games, switched to a different selected game while the emulator was running, and reopened the same game in its existing process. Native Close GBA DS returned to GoldenAge with the same query and selected card. Injected controller events operated the return notice and moved focus afterward. Both physical displays showed the emulator's game and companion content.

Temporarily disabling the emulator produced the unavailable-choice message; restoring its original enabled state made it appear again with its saved choice, without restarting GoldenAge. This checks availability refresh, not an actual installation while GoldenAge is running. First-use language selection needed manual input before the native menu test continued.

These are debug AUDIT handoff results, not a signed production-build qualification, a physical-controller certification or an emulator-performance claim. No production APK or publication is claimed.
