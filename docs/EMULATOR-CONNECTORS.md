# Emulator connector and compatibility status

Reviewed December 4, 2026 against GoldenAge Retro **1.33.0.0 · build 27**. This review accounts for **109 Android package entries** in the test inventory. Gaming platforms, RetroArch cores and multiple versions of the same package are separate from this count.

The full release catalog includes connectors for **100 distinct Android app packages**, including RetroArch variants and GameNative. **85** of those packages are in the 109-entry review inventory; **24 inventory entries** have no built-in selected-game connector. The additional **15 included packages** outside this inventory are listed below.

A connector is the included code that hands the selected game to an emulator. Android must still expose the required public activity, and the emulator may require native folder, firmware, game or permission setup. A connector’s presence alone is not a successful launch test.

## Coverage summary

| Recorded scope | Packages |
| --- | --- |
| Successful Android handoff/return tests with matching connectors in the release catalog | 80 |
| RetroArch variants, handled separately from the standalone count | 2 |
| Connectors present with unresolved exact-edition setup, availability or startup conditions | 3 |
| No built-in selected-game connector in this release | 24 |
| **Total reviewed inventory** | **109** |

The [80 qualified standalone editions](QUALIFIED-EMULATORS.md) are grouped by platform with versions and setup notes. Their tests used GoldenAge or an ordinary Android test caller; the matching connectors are included in the release. The [current signed-build qualification](releases/build27.md#qualification) identifies the checks repeated on the published APK.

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

These 24 entries are not offered as automatic built-in selected-game handoffs in this release. The native-library and shortcut workflows below are kept distinct from direct game selection.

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

### Additional game engines and ports

| App | Recorded scope |
| --- | --- |
| OMW / OpenMW | Game engine outside this qualification scope; no included selected-game connector. |
| Serious Sam TFE port | Game port outside this qualification scope; no included selected-game connector. |
| PojavLauncher / Minecraft Java | Game launcher outside this qualification scope; no included selected-game connector. |
| VCMI | Native game-data qualification incomplete; no included selected-game connector. |

## Additional included connectors

These 15 package interfaces are included in build 27 but are outside the completed 109-entry review inventory. Their presence is recorded explicitly; this section does not claim a successful runtime qualification for them. The installed edition must still pass Android activity and format availability checks.

| Edition | Platform | Connector in release |
| --- | --- | --- |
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
