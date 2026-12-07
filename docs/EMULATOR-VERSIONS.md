# Emulator editions and versioned results

Current release **1.33.0.0 · build 29**, verified December 6, 2026. GoldenAge discovers the installed public launch interface, hands off the selected game and restores the Library on return. Emulators handle their own setup, saves and gameplay. [Qualified Android emulators](QUALIFIED-EMULATORS.md) · [Connector status review](EMULATOR-CONNECTORS.md) · [Setup and catalog](EMULATORS.md) · [Build 29 source notes](releases/build29.md)

## Current signed-build checks

Build 29 signed production APK (`d7a67d547a7041d93d75193f831508c5ddb9d2c7`) was verified on **AYN Thor · Android 13** (Owner profile). Installed APK checksum and About (`1.33.0.0 · build 29`) matched the signed release. A normal **Scan games** removed metadata, structured 3DS save/system and shader-cache cards while all 32,260 game-root file records, 17 captured save/state hashes and 53 hidden-game choices remained intact; injected controller navigation responded afterward. The 16 newly added build 29 standalone connectors were verified in Thor's isolated Lab profile using the same connector code. Inherited editions retain their recorded versions and scopes below; they were not all retested on this APK.

| Scope | Build / version | Recorded signed-APK result |
| --- | --- | --- |
| Signed build 29 installation, scanning and preservation | GoldenAge Retro `1.33.0.0 · build 29` | Production signature, 16 KiB alignment, source commit provenance, installed checksum, About build 29, normal rescan metadata-card removal, file/save/hidden-game preservation and injected controller navigation passed on Thor (Android 13). |
| GBA DS, official Android *(previous signed emulator check)* | `1.8 (944)` on signed build 27 | Detection, cold selected-game delivery, warm game switching, native exit/return, query/card restoration and injected controller navigation passed on Thor; both physical displays observed. |

## Reviewed emulator editions

The table records the exact editions used to review public launch interfaces. Current signed-build hardware results are listed above. A newer release can change its interface; complete native folder/BIOS setup and check your own game in the emulator first.

| Edition | Package | Recorded version | Evidence scope |
| --- | --- | --- | --- |
| GBA DS, official Android | `io.github.kyannon.gbads` | `1.8 (944)` | Signed build 27 handoff and return passed; see the current signed-build checks and build notes for scope. |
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
| MAME4droid 0.139u1 — compatible simple-game follow-up | `com.seleuco.mame4droid` | `1.16.8-arm64 (60)` | Android lab handoff and return passed; the matching connector is included. See the qualified list for setup conditions. |
| D.Smile | `com.dsmile.emulator` | `0.4.4 (45)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| hakuX original | `com.rfandango.haku_x` | `0.3.1 (5)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| VVb | `com.simongellis.vvb` | `1.18.2 (49)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| SkyEmu | `com.sky.SkyEmu` | `v3.2 (32)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| DroidArcadia | `com.amigan.droidarcadia` | `4.78 (1)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| +AzaharPlus+ coexist edition, official release 2126.2-A | `io.github.azaharplus.android` | `75ed75d23-vanilla (33992729)` | Android lab handoff and return passed; the matching connector is included. See the qualified list for setup conditions. |
| TIC-80 official free Android | `com.nesbox.tic` | `1.4.1 (10401)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| My Boy! Free | `com.fastemulator.gbafree` | `1.8.0.1 (140051)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| My OldBoy! Free | `com.fastemulator.gbcfree` | `1.5.2 (140021)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| Pizza Boy A Basic | `it.dbtecno.pizzaboygba` | `2.3.28 (261)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| Pizza Boy C Basic | `it.dbtecno.pizzaboy` | `4.1.18 (214)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| NooDS official Android rolling release | `com.hydra.noods` | `0.1(1)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| Hataroid official 1.866 beta | `com.RetroSoft.Hataroid` | `1.866 (1866) beta` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| Yaba Sanshiro 2 free archived edition | `org.devmiyax.yabasanshioro2` | `1.13.0 (86)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| Snes9x EX legacy | `com.explusalpha.Snes9x` | `1.5.85` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| ARMSX3 | `com.armsx3` | `0.9.8 (65)` | Android lab handoff and return passed; the matching connector is included. See the qualified list for setup conditions. |
| XenDroid | `xendroid.compose` | `0b11201 (1)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| Super64 Plus, Google Play | `org.mupen64plusae.super64bit.free` | `3.4.1 (341)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| ClassicBoy free / Lite | `com.portableandroid.classicboyLite` | `7.0.4 (142)` | Android lab handoff and return passed; the matching connector is included. See the qualified list for setup conditions. |
| ScummVM | `org.scummvm.scummvm` | `2026.4.1 (26041002)` | Android lab handoff and return passed; the matching connector is included. See the qualified list for setup conditions. |
| aPS3e | `aenu.aps3e` | `2.43 (43)` | Android lab handoff and return passed; the matching connector is included. See the qualified list for setup conditions. |
| Unreal Speccy Portable | `app.usp` | `0.0.86.29 (84)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| NetherSX2, regular 4248 edition | `xyz.aethersx2.android` | `v2.1-4248 (15245)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| EmuBox / EmulatorBox | `com.emulator.box.aio` | `3.6.0 (46)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| Citra MMJ Storage Access Antutu, release 20251112 | `com.antutu.ABenchMark` | `3eb22034a (900903932)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| 8-Bit Wonders, F-Droid | `de.rainerhock.eightbitwonders` | `0.8.11 (100100)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| Panda3DS, official v0.9 Android asset | `com.panda3ds.pandroid` | `1.0 (1)` | Build 26: native-library import, selected game and native return passed in Thor's primary profile. |
| J2ME Loader | `ru.playsoftware.j2meloader` | `1.8.2-open` | Build 26: original JAR and linked converted game passed at the [recorded build 26 scopes](releases/build26.md#qualification). |
| JL-Mod | `ru.woesss.j2meloader` | `0.87.1 (48)` | Build 26: original JAR, linked converted game and picker restoration passed in Thor's isolated profile. |
| EKA2L1, official continuous Android release | `com.github.eka2l1` | `0.1.0 (12)` | Selected-game handoff and return recorded; see the qualified list for platform and setup scope. |
| X360 Mobile | `emu.x360mobile.com` | `0.6.6+1c45825e5.11658 (60611658)` | Thor Lab (same connector code in build 29): selected `.xex` handoff to `FrontendLaunchActivity` rendered on Thor (Android 13); signed-APK qualification separate. |
| XenDroid+ | `xendroid.compose.fork` | `0.4.0 (183)` | Thor Lab (same connector code in build 29): selected `.xex` handoff rendered on Thor after Android All files access; signed-APK qualification separate. |
| ARMSX1 | `com.nanodata.armsx` | `0.3.6 (92183350)` | Thor Lab (same connector code in build 29): selected PS1 `.chd` handoff booted after native BIOS setup on Thor; signed-APK qualification separate. |
| Phobos | `com.phobos.emulator` | `2.4.0 (215711)` | Thor Lab (build 29): NES and Mega Drive rendered and SNES/N64/GBA/PS1/PSP entered core via `ACTION_MAIN` + `uri`; expanded 29-system `system` disambiguation extras verified against upstream v2.4.0 source; full expanded runtime qualification pending. |
| Omnidroid | `com.omnidroid` | `3.5.5 (3550)` | Thor Lab (build 29): NES rendered and SNES/N64/PS1 entered `GameActivity`; expanded 44-system `SYSTEM` disambiguation extras verified against upstream v3.5.5 `SystemDetector` source; full expanded runtime qualification pending. |
| Keisho | `io.github.keisho_emu.keisho` | `0.9.63 (2)` | Build 29 lab (release tag v0.9.64): Sega Model 2 and Model 3 `.zip` handoffs rendered on Thor after Android All files access; signed-APK qualification separate. |
| Eden Duo | `dev.igawa6.edenduo` | `1.4.1 (34419784)` | Thor Lab (same connector code in build 29): Switch `.nro` rendered across both Thor displays via `TECH_DISCOVERED`; `.nsp` needs imported keys; signed-APK qualification separate. |
| EmuCoreA | `com.sbro.emucorea` | `0.2.3 (62)` | Thor Lab (same connector code in build 29): PSP selected-game handoff rendered on Thor; signed-APK qualification separate. |
| EmuCoreA (parallel023) | `com.sbro.emucorea.parallel023` | `0.2.3 (62)` | Thor Lab (same connector code in build 29): PSP selected-game handoff rendered on Thor; signed-APK qualification separate. |
| EmuCoreR | `com.sbro.emucorer` | `0.2.2 (63)` | Thor Lab (same connector code in build 29): PlayStation selected-game handoff entered live emulation after native BIOS/folder setup on Thor; signed-APK qualification separate. |
| EmuCoreR (parallel022) | `com.sbro.emucorer.parallel022` | `0.2.2 (63)` | Thor Lab (same connector code in build 29): PlayStation selected-game handoff entered live emulation after native BIOS/folder setup on Thor; signed-APK qualification separate. |
| EmuCoreX | `com.sbro.emucorex` | `0.6.4 (261)` | Thor Lab (same connector code in build 29): PlayStation 2 selected-game handoff entered live emulation via `MainActivityDefault` after native BIOS/folder setup on Thor; signed-APK qualification separate. |
| EmuCoreX (v064) | `com.sbro.emucorex.v064` | `0.6.4 (261)` | Thor Lab (same connector code in build 29): PlayStation 2 selected-game handoff entered live emulation via `MainActivityDefault` after native BIOS/folder setup on Thor; signed-APK qualification separate. |
| Ruffle Android | `rs.ruffle` | `0.261123 (2611232)` | Thor Lab (same connector code in build 29): Flash `.swf` handoff rendered on Thor; signed-APK qualification separate. |
| Uae4arm | `atua.anddev.uae4arm` | `1.0.11.0 (10479)` | Thor Lab (same connector code in build 29): Amiga `.uae` configuration handoff booted Kickstart POST on Thor after Android All files access; signed-APK qualification separate. |
| Zaxnes | `io.github.nixxou.zaxnes` | `0.6.1 (601)` | Thor Lab (same connector code in build 29): NES selected-game handoff rendered on Thor; signed-APK qualification separate. |
| Amiberry | `com.blitterstudio.amiberry` | `8.3.0 (804384433)` | Thor Owner (side branch): `ACTION_VIEW` handoff entered `AmiberryActivity` and started Amiga audio/emulation engine; full Kickstart/gameplay qualification pending. |
| Swiff | `io.navivani.swiff` | `1.5.0F (25)` | Thor Owner (side branch): `ACTION_VIEW` `.swf` (`application/x-shockwave-flash`) handoff opened `MainActivity` cleanly; interactive SWF gameplay qualification pending. |
| EKA2L1 Dual Stick | `com.github.eka2l1.dualstick` | `0.1.6-dualstick (15)` | Public `EmulatorActivity` JSON launch-file interface verified against APK manifest (matches `com.github.eka2l1`); runtime Symbian firmware/profile qualification pending. |
| VSmileEmu-Android | `com.vsmileemu.android` | `1.0.0 (1) / v0.2` | Public `MainActivity` `ACTION_VIEW` `.bin` interface verified against APK manifest; runtime V.Smile ROM/BIOS qualification pending. |
| Pizza Boy SC Basic | `it.dbtecno.pizzaboyscbasic` | `1.2.19 (48)` | Verified on Retroid Pocket Flip 2 (2026-12-07): read-only SAF `rom_uri` handoff booted a selected Genesis/Mega Drive ROM directly and returned cleanly. |
| SWF Player Free | `com.issess.flashplayer` | `1.90 free (507)` | Verified on Retroid Pocket Flip 2 (2026-12-07): read-only SAF `ACTION_VIEW` (`application/x-shockwave-flash`) handoff loaded and rendered a selected `.swf` directly in Ruffle and returned cleanly. |

## Verify your installed edition

1. Read the emulator's full name and version from Android App info.
2. Open it directly and complete its folder, firmware and game setup.
3. In GoldenAge, choose the original game and open **Play with…**.
4. Select that edition and use **Just this game** for a trial.
5. Save and exit through the emulator, then check that GoldenAge restores the same card and controller navigation.

Panda3DS needs one explicit import of its **app.GameUtils.json** from the Nintendo 3DS platform menu. Reimport after changing the native library or installation. Java ME can use original JARs or an explicitly linked shared converted folder. Protected Android/data cannot be linked. [Handoff contracts and setup](EMULATOR-HANDOFFS.md)

Emulator rendering, performance and internal runtime failures belong to the emulator. Report discovery, wrong-game delivery or GoldenAge return failures with both app versions and the game-file extension.
