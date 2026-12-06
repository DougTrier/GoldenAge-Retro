# GoldenAge Retro 1.33.0.0 · build 27

Historical build 27 record. The current release is [build 29](build29.md); observations below retain their original build scope.

This update adds the official GBA DS Android emulator to GoldenAge's Game Boy Advance choices. Install the signed APK over your existing production copy to keep your library, settings and themes. RetroArch remains optional.

## What changed

- **Choose GBA DS in Play with.** The selected GBA game is sent through the emulator's public launcher and native `rom` path interface.
- **Keep the emulator's own task handling.** A running GBA DS can accept another selected game; GoldenAge does not clear its task. Saves and adjacent patches keep their native ROM location.
- **Keep coverage clear.** The consolidated list now records 80 qualified standalone editions. The complete connector catalog contains 100 distinct Android app packages; a registered connector alone is not a runtime qualification.

Open GBA DS once, allow its normal Android All files access and finish its language selection. Then choose **Play with… → GBA DS**, select the game or platform scope and confirm. Use **Close GBA DS** in its native menu to return. GBA DS uses two displays for supported GBA content; it is not a Nintendo DS emulator. The [official frontend contract](https://github.com/kyannon/gba-ds/wiki/Launching-from-Android-frontends) documents its interface.

## Qualification

The production-signed APK was built from commit `8664da601ebcc2567efc7a99c90fabfe7697bfb3`. Its production certificate, package, build number, alignment and embedded Git revision were checked. Thor's installed APK matched the signed download byte for byte, and About showed Version 1.33.0.0 · build 27.

On Thor, Android 13, official GBA DS 1.8 (944) appeared in Play with. A copied Super Mario Advance cold-launched, and a warm request replaced it with the selected Mario Kart Super Circuit copy. Native Close GBA DS returned to the same Library query and card. Injected controller A and D-pad input worked after return. Both physical displays showed the emulator's game and companion content.

The host suite recorded 3,645 test executions, zero failures/errors and 32 skips. Android lint and release manifest/package/SBOM checks passed. All 23 affected Android launch-route checks passed in the isolated AUDIT app. The missing-route regression failed before the connector was added. Independent review found no blockers in the change.

The earlier AUDIT check additionally verified same-game warm-task reuse and availability refresh by disabling and restoring the emulator without restarting GoldenAge. That is not an actual installation-while-running test. Controller observations used injected events. Qualification covers GoldenAge's changed handoff and return; emulator performance, rendering and compatibility remain the emulator's responsibility. Inherited qualified editions were not all retested on this APK.

Only copied games were used. The temporary test root was removed from GoldenAge afterward, the original roots and Library counts were restored, and the emulator was closed. Original game files, saves and platform defaults were retained.
