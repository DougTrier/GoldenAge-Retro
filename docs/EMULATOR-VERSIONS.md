# Emulator editions and versioned results

Current release **1.33.0.0 · build 26**, verified December 4, 2026. GoldenAge discovers the installed public launch interface, hands off the selected game and restores the Library on return. Emulators handle their own setup, saves and gameplay. [Qualified Android emulators](QUALIFIED-EMULATORS.md) · [Connector status review](EMULATOR-CONNECTORS.md) · [Setup and catalog](EMULATORS.md) · [Release qualification](releases/build26.md#qualification)

## Current signed-build checks

Tests used copied games on AYN Thor, Android 13.

| Edition | Reported version | Build 26 result |
| --- | --- | --- |
| iNES, author edition | 6.1.4 (6104) | First-use Android permission prompt, selected NES game and native return to the same card/query passed. |
| Panda3DS v0.9 Android asset | 1.0 (1) | Primary-profile native launch and imported-UUID handoff reached the selected 3DS title. Native Exit/Back restored the same card/query. A native secondary-profile path error remains emulator-owned. |
| J2ME Loader | 1.8.2-open (101) | Original-JAR import/Start passed in an isolated profile. In the primary profile, shared converted-folder linking, selected game, repeated Play, native return and injected D-pad focus passed. |
| JL-Mod | 0.87.1 (48) | Original-JAR and shared converted-folder launches and native return passed in an isolated profile. The selected edition survived GoldenAge recreation during Android folder selection. |

## Reviewed emulator editions

The table records the exact editions used to review public launch interfaces. Current signed-build hardware results are listed above. A newer release can change its interface; complete native folder/BIOS setup and check your own game in the emulator first.

| Edition | Package | Recorded version | Evidence scope |
| --- | --- | --- | --- |
| GBA DS, official Android | `io.github.kyannon.gbads` | `1.8 (944)` | Local build 27 AUDIT: detection, copied-game cold/warm handoff, game switching, native exit/return, query/card restoration and injected controller focus passed; both displays observed. See the build 27 notes for scope. Not in the published build 26 catalog. |
| C64.emu | `com.explusalpha.C64Emu` | `1.5.85` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| Lynx.emu | `com.explusalpha.LynxEmu` | `1.5.85` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| Swan.emu | `com.explusalpha.SwanEmu` | `1.5.85` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| PCE.emu | `com.PceEmu` | `1.5.85` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| ColEm free Android | `com.fms.colem` | `5.6.14 (5614)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| fMSX free Android | `com.fms.fmsx` | `6.0.15 (6015)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| Speccy free Android | `com.fms.speccy` | `5.9.13 (5913)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| iNES author free APK | `com.fms.ines` | `6.1.4 (6104)` | Build 26: Android permission prompt, selected game and native return passed on Thor. |
| Nesoid, F-Droid archive | `com.androidemu.nes` | `2.5 (61)` | Public interface reviewed; end-to-end selected-game handoff remains unverified. |
| VGB free author release | `com.fms.vgb` | `5.8.2 (5802)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| Gopher64 — supported custom platform import | `io.github.gopher64.gopher64` | `1.2.4` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| MAME4droid Current — normal custom-app setup | `com.seleuco.mame4d2024` | `1.41.2 / MAME0.289` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| MAME4droid 0.139u1 — compatible simple-game follow-up | `com.seleuco.mame4droid` | `1.16.8-arm64 (60)` | Android lab handoff and return passed; the matching connector is included in build 26. See the qualified list for setup conditions. |
| D.Smile | `com.dsmile.emulator` | `0.4.4 (45)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| hakuX original | `com.rfandango.haku_x` | `0.3.1 (5)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| VVb | `com.simongellis.vvb` | `1.18.2 (49)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| SkyEmu | `com.sky.SkyEmu` | `v3.2 (32)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| DroidArcadia | `com.amigan.droidarcadia` | `4.78 (1)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| +AzaharPlus+ coexist edition, official release 2126.2-A | `io.github.azaharplus.android` | `75ed75d23-vanilla (33992729)` | Android lab handoff and return passed; the matching connector is included in build 26. See the qualified list for setup conditions. |
| TIC-80 official free Android | `com.nesbox.tic` | `1.4.1 (10401)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| My Boy! Free | `com.fastemulator.gbafree` | `1.8.0.1 (140051)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| My OldBoy! Free | `com.fastemulator.gbcfree` | `1.5.2 (140021)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| Pizza Boy A Basic | `it.dbtecno.pizzaboygba` | `2.3.28 (261)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| Pizza Boy C Basic | `it.dbtecno.pizzaboy` | `4.1.18 (214)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| NooDS official Android rolling release | `com.hydra.noods` | `0.1(1)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| Hataroid official 1.866 beta | `com.RetroSoft.Hataroid` | `1.866 (1866) beta` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| Yaba Sanshiro 2 free archived edition | `org.devmiyax.yabasanshioro2` | `1.13.0 (86)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| Snes9x EX legacy | `com.explusalpha.Snes9x` | `1.5.85` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| ARMSX3 | `com.armsx3` | `0.9.8 (65)` | Android lab handoff and return passed; the matching connector is included in build 26. See the qualified list for setup conditions. |
| XenDroid | `xendroid.compose` | `0b11201 (1)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| Super64 Plus, Google Play | `org.mupen64plusae.super64bit.free` | `3.4.1 (341)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| ClassicBoy free / Lite | `com.portableandroid.classicboyLite` | `7.0.4 (142)` | Android lab handoff and return passed; the matching connector is included in build 26. See the qualified list for setup conditions. |
| ScummVM | `org.scummvm.scummvm` | `2026.4.1 (26041002)` | Android lab handoff and return passed; the matching connector is included in build 26. See the qualified list for setup conditions. |
| aPS3e | `aenu.aps3e` | `2.43 (43)` | Android lab handoff and return passed; the matching connector is included in build 26. See the qualified list for setup conditions. |
| Unreal Speccy Portable | `app.usp` | `0.0.86.29 (84)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| NetherSX2, regular 4248 edition | `xyz.aethersx2.android` | `v2.1-4248 (15245)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| EmuBox / EmulatorBox | `com.emulator.box.aio` | `3.6.0 (46)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| Citra MMJ Storage Access Antutu, release 20251112 | `com.antutu.ABenchMark` | `3eb22034a (900903932)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| 8-Bit Wonders, F-Droid | `de.rainerhock.eightbitwonders` | `0.8.11 (100100)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| Panda3DS, official v0.9 Android asset | `com.panda3ds.pandroid` | `1.0 (1)` | Build 26: native-library import, selected game and native return passed in Thor's primary profile. |
| J2ME Loader | `ru.playsoftware.j2meloader` | `1.8.2-open` | Build 26: original JAR and linked converted game passed at the profile scopes above. |
| JL-Mod | `ru.woesss.j2meloader` | `0.87.1 (48)` | Build 26: original JAR, linked converted game and picker restoration passed in Thor's isolated profile. |
| EKA2L1, official continuous Android release | `com.github.eka2l1` | `0.1.0 (12)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |

## Verify your installed edition

1. Read the emulator's full name and version from Android App info.
2. Open it directly and complete its folder, firmware and game setup.
3. In GoldenAge, choose the original game and open **Play with…**.
4. Select that edition and use **Just this game** for a trial.
5. Save and exit through the emulator, then check that GoldenAge restores the same card and controller navigation.

Panda3DS needs one explicit import of its **app.GameUtils.json** from the Nintendo 3DS platform menu. Reimport after changing the native library or installation. Java ME can use original JARs or an explicitly linked shared converted folder. Protected Android/data cannot be linked. [Handoff contracts and setup](EMULATOR-HANDOFFS.md)

Emulator rendering, performance and internal runtime failures belong to the emulator. Report discovery, wrong-game delivery or GoldenAge return failures with both app versions and the game-file extension.
