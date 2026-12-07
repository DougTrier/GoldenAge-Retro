# Emulator connector and compatibility status

Reviewed December 7, 2026 against GoldenAge Retro **1.33.2.0 · build 31** source. This review accounts for **136 Android package entries** in the test inventory. Gaming platforms, RetroArch cores and multiple versions of the same package are separate from this count.

The full release catalog includes connectors for **122 distinct Android app packages**, including RetroArch variants and GameNative. **103** of those packages are in the 136-entry review inventory; **33 inventory entries** have no built-in selected-game connector. The additional **19 included packages** outside this inventory are listed below.

A connector is the included code that hands the selected game to an emulator. Android must still expose the required public activity, and the emulator may require native folder, firmware, game or permission setup. A connector’s presence alone is not a successful launch test.

## Coverage summary

| Recorded scope | Packages |
| --- | --- |
| Successful Android handoff/return tests with matching connectors in the release catalog | 98 |
| RetroArch variants, handled separately from the standalone count | 2 |
| Connectors present with unresolved exact-edition setup, availability or startup conditions | 3 |
| No built-in selected-game connector in this release | 33 |
| **Total reviewed inventory** | **136** |

The [98 qualified standalone editions](QUALIFIED-EMULATORS.md) are grouped by platform with versions and setup notes. Their tests used GoldenAge or an ordinary Android test caller; the matching connectors are included in build 31 source. The [build 31 notes](releases/build31.md) and [build 31 release qualification](releases/build31.md#qualification) distinguish source lab checks from published-APK verification.

## Other included connectors

### RetroArch

| Edition | Included route | Scope |
| --- | --- | --- |
| RetroArch AArch64 | Yes | Previously working configured setup retained; the required core must be installed. |
| RetroArch 32-bit | Yes | Previously working configured setup retained; the required core must be installed. |

### Exact-edition conditions

| Edition | Recorded version | Condition |
| --- | --- | --- |
| Nesoid | 2.5 (61) | Connector present. Legacy Android permission/setup and native startup failures prevented complete launch confirmation. |
| Borked3DS | bff691f | Connector, file delivery and return observed; native game startup was not confirmed. |
| Citra, older official edition | bed6a4f12 (16882357) | Connector present. This exact installed edition exposes no usable public game activity, so availability checks refuse it. |

Emulator startup and rendering failures remain emulator-owned. These rows preserve the observed conditions without labeling them as GoldenAge runtime defects.

## No built-in selected-game connector

These 33 entries are not offered as automatic built-in selected-game handoffs in this release. The native-library and shortcut workflows below are kept distinct from direct game selection.

### Working native-library workflows

| App | Recorded version | Workflow |
| --- | --- | --- |
| OpenBOR | Native 4.0 build 7533; APK 1.0.0 (1) | Native game launch worked. Open the emulator’s library and select the game there. |
| touchHLE | v0.3.0 (1) | Native app launch worked. Import/copy the compatible app and select it in touchHLE. |

### Per-game native shortcut workflows

| App | Recorded version | Boundary |
| --- | --- | --- |
| aGBA | 0.1.0 (100) | Published per-game shortcuts worked in the lab; scalable GoldenAge-to-native game linking was not established. |
| Lemuroid | 1.17.0 (252) | Native game-ID shortcuts worked in the lab; automatic mapping of an existing GoldenAge library was not established. |

### Reviewed editions without a working public selected-game interface

| Edition | Recorded version | Observed boundary |
| --- | --- | --- |
| GENPLUSDroid | 1.12.1 (24) | Public request opened the menu rather than the selected game. |
| GameBoid | 1.3.2 (6) | The tested request did not load the selected ROM. |
| WonderDroid X | 3.1 (51) | Public request opened the gallery; the game activity was private. |
| John GBAC | v2.18 (2180) | Public interface imported the file without starting the selected game. |
| John NESS | v2.18 (2180) | Public interface imported the file without starting the selected game. |
| Nostalgia.GBA Lite | 2.5.16 (1026) | Public requests opened the library; game activity was private. |
| Nostalgia.GBC Lite | 2.5.16 (1026) | Public requests opened the library; game activity was private. |
| Nostalgia.GG Lite | 2.5.16 (1026) | Public requests opened the library; game activity was private. |
| Nostalgia.NES Lite | 2.5.16 (1026) | Public requests opened the library; game activity was private. |
| Nostalgia.SMS Lite | 2.5.16 (1026) | Public requests opened the library; game activity was private. |
| nds4droid | 47 (47) | Tested public request opened the collection without selecting the game. |
| SuperNDS | 7.3.0 (730) | Tested request did not select the requested game or replace the active one. |
| Colleen | 4.3 (430); official asset named 4.3.1 | Native game worked; the external request did not select it. |
| RPCSX | 20250425 (1) | No ordinary public selected-game interface established in this edition. |
| EasyRPG Player | 0.8.1.1 (9777) | Native test game worked; external request opened the browser. Game activity was private. |
| Citra Enhanced | No version name; code 19785031 | Reviewed game activity was private; opening the public library did not select a game. |
| PSX2 (`com.izzy2lost.psx2`) | 1.3.2 | Declares only `MAIN`/`LAUNCHER` with no external launch intent reading; shown as an installed-edition diagnostic only. |
| SUPER3 (`com.izzy2lost.super3`) | 1.2.2 (23) | Accepted SAF URI and started `Super3Activity`, then aborted in native `libsuper3.so` on a hardcoded `/storage/emulated/0/super3/Games.xml` path in a secondary Android profile. |

### Blocked pending prerequisite firmware, titles or compiled test packages

| Edition | Recorded version | Blocker in lab |
| --- | --- | --- |
| Peanuts Native (`dev.nxnative.android.peanuts`) | 0.1.11 (101100) | Explicit-folder `.nup`/`.nutshell` Switch scanner recognition added; runtime launch blocked without a compiled `.nup`/`.nutshell` Switch build. |
| Vita3K+ (`org.vita3kplus.emulator`) | 1.4 (140) | Blocked without PS Vita firmware and an installed title ID in the isolated profile. |
| EmuCoreV (`com.sbro.emucorev`) | 0.3.1 (109) | Blocked without PS Vita firmware and an installed title ID in the isolated profile. |
| EmuCoreV (`com.sbro.emucorev.v031`) | 0.3.1 (109) | Parallel package; blocked without PS Vita firmware and an installed title ID in the isolated profile. |
| EmuCoreC (`com.sbro.emucorec`) | 0.0.6 (17) | PS3 emulator; blocked without PS3 firmware (`PS3UPDAT.PUP`) setup in the isolated profile. |
| EmuCoreC (`com.sbro.emucorec.v006`) | 0.0.6 (17) | Parallel PS3 package; blocked without PS3 firmware (`PS3UPDAT.PUP`) setup in the isolated profile. |
| Xenra (`Mohammed.Xanite.android`) | 0.5.0 (52) | Original Xbox emulator; blocked without completing its 3-file MCPX/BIOS/HDD first-run wizard. |

### Additional game engines and ports

| App | Recorded scope |
| --- | --- |
| OMW / OpenMW | Game engine outside this qualification scope; no included selected-game connector. |
| Serious Sam TFE port | Game port outside this qualification scope; no included selected-game connector. |
| PojavLauncher / Minecraft Java | Game launcher outside this qualification scope; no included selected-game connector. |
| VCMI | Native game-data qualification incomplete; no included selected-game connector. |

## Additional included connectors

These 19 package interfaces are included in build 31 source (including 4 manifest-verified GitHub fallback connectors added in build 31) but are outside the completed 136-entry review inventory. Their presence is recorded explicitly; this section does not claim a successful runtime qualification for them. The installed edition must still pass Android activity and format availability checks.

| Edition | Platform | Connector in release |
| --- | --- | --- |
| Amiberry | Amiga / CD32 | Yes |
| Swiff | Adobe Flash | Yes |
| EKA2L1-DualStick | Symbian / N-Gage | Yes |
| VSmileEmu-Android | V.Smile | Yes |
| Dolphin Ishiiruka Dark | GameCube / Wii | Yes |
| Dolphin MMJ | GameCube / Wii | Yes |
| Dolphin MMJR2, org.mm.jr edition | GameCube / Wii | Yes |
| Dolphin MMJR3 | GameCube / Wii | Yes |
| Citra Canary | Nintendo 3DS | Yes |
| Mandarine | Nintendo 3DS | Yes |
| M64Plus FZ, Amazon edition | Nintendo 64 | Yes |
| Mupen64Plus AE Alpha | Nintendo 64 | Yes |
| melonDS, dual-screen development edition | Nintendo DS | Yes |
| melonDS, nightly edition | Nintendo DS | Yes |
| PPSSPP Gold | PSP | Yes |
| ARMSX2, legacy package | PlayStation 2 | Yes |
| ARMSX2, nightly package | PlayStation 2 | Yes |
| Cemu Android, debug edition | Wii U | Yes |
| GameNative, Windows-game launcher | Windows games | Yes |

## Setup and reporting

Use the [emulator setup guide](EMULATORS.md) for Play with, defaults and missing choices. The [handoff contracts](EMULATOR-HANDOFFS.md) describe special formats, native-library links and Exit requirements. Report the emulator’s exact name/version and game-file extension when a choice is missing or the wrong game is delivered. Keep games, BIOS files and personal diagnostic data out of public issues.
