# GoldenAge Retro 1.33.0.0 · build 29

This source update adds 16 verified standalone Android emulator connectors across 13 emulator families, adds explicit-folder Switch recognition for Peanuts Native `.nup` and `.nutshell` packages, and records an installed-edition diagnostic for PSX2. RetroArch remains optional.

## What changed

- **Library:** Keeps emulator-created `.metadata` sidecars, structured 3DS save/system files and title shader caches out of playable game cards. Files remain listed as ignored and are never deleted. After updating, run **Scan games** to refresh existing entries; a database reset is unnecessary. Ordinary ROMs, unknown formats and installed title content remain available for review.

- **Xbox 360:** Adds **X360 Mobile** (`emu.x360mobile.com` via `jp.xenia.emulator.FrontendLaunchActivity` with a read-granted SAF document URI and clipData) and **XenDroid+** (`xendroid.compose.fork` via `EmulatorHostActivity` with task replacement and clipData).
- **PlayStation:** Adds **ARMSX1** (`com.nanodata.armsx` via `com.armsx2.MainActivity`) and **EmuCoreR** (`com.sbro.emucorer` and `com.sbro.emucorer.parallel022` via `MainActivity`), using read-granted SAF document URIs with task replacement and clipData.
- **PlayStation 2:** Adds **EmuCoreX** (`com.sbro.emucorex` and `com.sbro.emucorex.v064` via `MainActivityDefault` with `ACTION_MAIN` and `com.sbro.emucorex.extra.GAME_PATH`). Also records **PSX2** (`com.izzy2lost.psx2`) as an installed-edition presence diagnostic because the reviewed 1.3.2 build exposes no public external launch route.
- **PSP:** Adds **EmuCoreA** (`com.sbro.emucorea` and `com.sbro.emucorea.parallel023` via `MainActivity` with read-granted SAF document URIs).
- **Multi-system:** Adds **Phobos** (`com.phobos.emulator` via `MainActivity` with `ACTION_MAIN` and `uri` extra across NES, SNES, N64, GBA, Mega Drive, PlayStation and PSP) and **Omnidroid** (`com.omnidroid` via `ExternalGameLauncherActivity` across NES, SNES, N64 and PlayStation).
- **Sega Model 2 and Model 3:** Adds **Keisho** (`io.github.keisho_emu.keisho` via `KeishoActivity` with `file://` URI and task replacement for `.zip` and `.7z` sets).
- **Nintendo Switch:** Adds **Eden Duo** (`dev.igawa6.edenduo` via `EmulationActivity` with `TECH_DISCOVERED` and clipData) and recognition revision 9 in `PlatformTable` for `.nup` and `.nutshell` files inside explicit `switch`, `Nintendo Switch` or `peanutsnative` folders.
- **Flash, Amiga and NES:** Adds **Ruffle Android** (`rs.ruffle` via `PlayerActivity` for `.swf`), **Uae4arm** (`atua.anddev.uae4arm` via `MainActivity` with `file://` URI for `.uae` configurations) and **Zaxnes** (`io.github.nixxou.zaxnes` via `ZaxnesActivity` for `.nes`, `.zip` and `.7z`).
- **Keep coverage clear:** The consolidated list records 96 qualified standalone editions across 134 reviewed inventory packages. The full release catalog contains 116 distinct Android app packages; a registered connector alone is not a runtime qualification for every edition or device.

## Reviewed non-wired editions

- **PSX2** (`com.izzy2lost.psx2` 1.3.2): No public external launch interface (`MAIN`/`LAUNCHER` only). Shown as an installed-edition diagnostic without a launch route.
- **SUPER3** (`com.izzy2lost.super3` 1.2.2): Accepted GoldenAge's SAF document URI, cached the game and entered `Super3Activity`, then aborted in native `libsuper3.so` with a hardcoded `/storage/emulated/0/super3/Games.xml` permission error inside a secondary Android user profile. Kept out of the qualified release catalog.
- **Peanuts Native** (`dev.nxnative.android.peanuts` 0.1.11): Scanner recognition for `.nup` and `.nutshell` inside explicit Switch folders is implemented and unit-tested; runtime launch handoff remains blocked pending a compiled `.nup`/`.nutshell` test package.
- **Vita3K+** (`org.vita3kplus.emulator` 1.4), **EmuCoreV** (`com.sbro.emucorev`, `com.sbro.emucorev.v031` 0.3.1), **EmuCoreC** (`com.sbro.emucorec`, `com.sbro.emucorec.v006` 0.0.6, PS3) and **Xenra** (`Mohammed.Xanite.android` 0.5.0, Original Xbox): Blocked in the isolated lab by prerequisite firmware, installed-title or multi-file BIOS/HDD wizard setup. Excluded from the release route catalog until verified end to end.

## Qualification

All 16 newly added connectors were verified on **AYN Thor · Android 13** in an isolated secondary profile using GoldenAge's debug lab build (`com.goldenageretro.launcher.proof`) with ordinary SAF grants, plus red-before / green-after JVM regression tests covering the new routes, formats, manifest package queries, emulator package list and Switch `.nup`/`.nutshell` scanner boundaries.

- **X360 Mobile** `0.6.6+1c45825e5.11658`, **XenDroid+** `0.4.0`, **ARMSX1** `0.3.6`, **Phobos** `2.4.0`, **Omnidroid** `3.5.5`, **Keisho** `0.9.63`, **Eden Duo** `1.4.1` (top gameplay + bottom companion screen observed on Thor), **EmuCoreA** `0.2.3` (both packages), **EmuCoreR** `0.2.2` (both packages), **EmuCoreX** `0.6.4` (both packages), **Ruffle Android** `0.261123`, **Uae4arm** `1.0.11.0` and **Zaxnes** `0.6.1` each received their selected game from GoldenAge's UI.
- **Explicit prerequisites:** ARMSX1, EmuCoreR and EmuCoreX require native first-run BIOS/folder setup; XenDroid+, Keisho and Uae4arm require Android All files access; Eden Duo requires imported keys for encrypted `.nsp` titles (unencrypted `.nro` runs directly).
- **Library regression coverage:** Metadata filtering has failing-before/passing-after JVM and Android publication/rescan evidence. Tests preserve ordinary ROMs, unknown formats, installed-title content, header/manual-mapping precedence and ignored-file accounting. The reviewed fixes also cover 3DS saves without an `sdmc` wrapper and truthful Uae4arm format/storage refusals.
- **Release status:** Final build 29 qualification requires a fresh production signature and Thor Owner install/About, normal **Scan games**, metadata-card removal and game/save-preservation checks. Existing Pocket Duo installation/About evidence is retained; additional Duo live-launch testing was waived by the maintainer. Signed-APK checksums and post-signing observations are recorded during release qualification.
