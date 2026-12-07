# Qualified Android emulators

Reviewed December 7, 2026. This is the consolidated list of **98 standalone emulator editions** with successful Android selected-game handoff tests and corresponding connectors included in GoldenAge Retro build 31 source. RetroArch and the native-library workflows are listed separately below.

Tests used GoldenAge’s own UI or a private ordinary Android test caller to exercise the emulator’s public handoff and return interface. The matching connectors are included in the release catalog. Qualification covers the named editions, platforms and stated workflows; it does not imply that every edition was retested through the final signed APK. Save and exit through the emulator before switching games when required. Rendering, performance, game compatibility and internal emulator failures belong to the emulator.

[Set up an emulator](EMULATORS.md) · [All reviewed connector statuses](EMULATOR-CONNECTORS.md) · [Edition and version details](EMULATOR-VERSIONS.md) · [Build 31 source notes](releases/build31.md)

## Nintendo

| Tested platform | Emulator edition | Recorded version | Setup / return note |
| --- | --- | --- | --- |
| Game Boy Advance | GBA DS, official Android | 1.8 (944) | All files access; complete native first-use setup. Game and companion display; native Close GBA DS returns. |
| Game Boy Advance | GBA.emu | 1.5.85 | — |
| Game Boy Advance | My Boy! Free | 1.8.0.1 | — |
| Game Boy Advance | Pizza Boy A Basic | 2.3.28 | — |
| Game Boy Advance | SkyEmu | v3.2 | — |
| Game Boy, Game Boy Color | GBC.emu | 1.5.85 | — |
| Game Boy, Game Boy Color | My OldBoy! Free | 1.5.2 | — |
| Game Boy, Game Boy Color | Pizza Boy C Basic | 4.1.18 | — |
| Game Boy, Game Boy Color | VGB | 5.8.2 | — |
| GameCube | Dolphin Emulator, official | 2609b (43134) | Recorded game handoff was GameCube. |
| GameCube | Dolphin for Handheld | 1.2.1 (4) | Recorded game handoff was GameCube. |
| GameCube | Dolphin MMJR2 (org.dolphinemu.mmjr edition) | 2.0-16805 (17163) | Recorded game handoff was GameCube. |
| NES / Famicom | ClassicBoy free / Lite | 7.0.4 (142) | Choose NES/FDS in the native prompt; exit the game before switching. |
| NES / Famicom | iNES, author edition | 6.1.4 (6104) | — |
| NES / Famicom | NES.emu | 1.5.85 | — |
| NES / Famicom | Zaxnes | 0.6.1 (601) | Single-instance activity (cold launch verified; active warm switching not hardware-tested); supports `.nes`, `.zip` and `.7z`. |
| Nintendo 3DS | +AzaharPlus+, coexist edition | 75ed75d23-vanilla (33992729) | Complete native setup, then use Play with. |
| Nintendo 3DS | Azahar (former Lime3DS package) | 2127.1-googleplay (34437200) | One selected title and normal return verified; rendering remains emulator-owned. |
| Nintendo 3DS | Azahar, official package | 2126.1.1-vanilla (33755511) | Complete native setup; save and exit before changing games. |
| Nintendo 3DS | Citra MMJ | 3eb22034a (3932) | — |
| Nintendo 3DS | Citra MMJ Storage Access Antutu | 3eb22034a | — |
| Nintendo 3DS | Panda3DS, official v0.9 Android asset | 1.0 (1) | Import the native library once from the platform menu. |
| Nintendo 64 | Gopher64 | 1.2.4 | Choose the supported custom handler in Play with. |
| Nintendo 64 | Joey64 | 0.2.12 | — |
| Nintendo 64 | M64Plus FZ | 3.0.335 (335) | Return verified through Home and resuming GoldenAge. |
| Nintendo 64 | M64Plus FZ Pro | 3.0.294 (beta)-pro (294) | Complete the emulator’s storage setup. |
| Nintendo 64 | Super64 Plus | 3.4.1 | — |
| Nintendo DS | DraStic DS Emulator | r2.6.0.4a (109) | — |
| Nintendo DS | melonDS | 2.0.1 | — |
| Nintendo DS | NooDS | 0.1 | — |
| Nintendo DS | SeedlessDS | 1.0.3 | — |
| Nintendo DS | WatermelonDS | 0.8.0 | — |
| Nintendo Switch | Eden | 1f6734c | — |
| Nintendo Switch | Eden Duo | 1.4.1 (34419784) | Dual-screen Switch fork; `.nsp` titles require imported keys, unencrypted `.nro` runs directly. |
| Nintendo Switch | yuzu | d590cfb9d (25082497) | One-game cold handoff and return passed; exit before changing games. Active switching was not established. |
| Super Nintendo | Snes9x EX | 1.5.85 | — |
| Super Nintendo | Snes9x EX+ | 1.5.85 | — |
| Virtual Boy | VVb (Virtual Virtual Boy) | 1.18.2 | — |
| Wii U | Cemu Android | 0.5 (1) | Complete unpacked title folder required; exit before switching games. |
| Wii U | Cidemu | 0.7 (7) | Complete unpacked title folder required; exit before switching games. |

## Sega

| Tested platform | Emulator edition | Recorded version | Setup / return note |
| --- | --- | --- | --- |
| Dreamcast | Flycast | v2.7-1-g44e4c7b50 | — |
| Dreamcast | redream | 1.2.12 (212) | Return verified through Home and resuming GoldenAge. |
| Mega Drive / Genesis | MD.emu | 1.5.85 | — |
| Mega Drive / Genesis, Master System, Game Gear | Pizza Boy SC Basic | 1.2.19 (48) | Verified on Retroid Pocket Flip 2 (2026-12-07): read-only SAF `rom_uri` handoff booted a selected Genesis ROM directly and returned cleanly. |
| Saturn | Saturn.emu | 1.5.85 | — |
| Saturn | Yaba Sanshiro 2 | 1.13.0 | — |
| Saturn | Yaba Sanshiro Z Pro | 3.1.3-PRO (3008) | — |
| Sega Model 2, Sega Model 3 | Keisho | 0.9.63 (2) | Allow Android All files access; uses `.zip`/`.7z` ROM sets. |

## Sony

| Tested platform | Emulator edition | Recorded version | Setup / return note |
| --- | --- | --- | --- |
| PlayStation | DuckStation | 0.1-8974-g1efe969f7 | — |
| PlayStation | ARMSX1 | 0.3.6 (92183350) | Complete native PS1 BIOS setup first. |
| PlayStation | EmuCoreR | 0.2.2 (63) | Complete native PS1 BIOS and folder setup first. |
| PlayStation | EmuCoreR (parallel022) | 0.2.2 (63) | Separate parallel package; complete native PS1 BIOS and folder setup first. |
| PlayStation 2 | ARMSX2, current package | 2.7.1 (1647) | — |
| PlayStation 2 | EmuCoreX | 0.6.4 (261) | Complete native PS2 BIOS and folder setup first; archives unsupported. |
| PlayStation 2 | EmuCoreX (v064) | 0.6.4 (261) | Separate parallel package; complete native PS2 BIOS and folder setup first. |
| PlayStation 2 | NetherSX2, regular 4248 edition | v2.1-4248 | Initialize the emulator first; confirm its BIOS and game setup. |
| PlayStation 2 | Play! | 0.72 | — |
| PlayStation 3 | aPS3e | 2.43 (43) | Keep the complete unpacked title directory; GoldenAge derives it from the selected EBOOT. |
| PlayStation 3 | ARMSX3 | 0.9.8 (65) | Use the selected game’s local EBOOT.BIN path. |
| PS Vita | Vita3K | 0.2.1 (21); in-app build 4187 | Install the game in Vita3K first; the GoldenAge entry must identify its title ID. |
| PSP | PPSSPP | v1.20.4 (120040000) | — |
| PSP | PPSSPP Legacy | v1.20.4-5530-HEAD | — |
| PSP | EmuCoreA | 0.2.3 (62) | Supports `.iso`, `.cso`, `.chd`, `.pbp`, `.elf` and `.prx`. |
| PSP | EmuCoreA (parallel023) | 0.2.3 (62) | Separate parallel package using the same PSP interface. |

## Other consoles and handhelds

| Tested platform | Emulator edition | Recorded version | Setup / return note |
| --- | --- | --- | --- |
| Arcadia 2001 | DroidArcadia | 4.78 | — |
| Atari 2600 | 2600.emu | 1.5.85 | — |
| Atari Lynx | Lynx.emu | 1.5.85 | — |
| ColecoVision | ColEm | 5.6.14 | — |
| Neo Geo | NEO.emu | 1.5.85 | — |
| Neo Geo Pocket, Neo Geo Pocket Color | NGP.emu | 1.5.85 | — |
| V.Smile | D.Smile | 0.4.4 | — |
| WonderSwan, WonderSwan Color | Swan.emu | 1.5.85 | — |
| Xbox | hakuX | 0.3.1 | Selected-file identity and return verified; gameplay is emulator-owned. |
| Xbox | X1 BOX | 1.2.7 (28) | Complete native firmware and disk setup first. |
| Xbox 360 | X360 Mobile | 0.6.6+1c45825e5.11658 (60611658) | Uses `FrontendLaunchActivity`; supports `.xex`, `.iso` and `.zar`. |
| Xbox 360 | XenDroid | 0b11201 | — |
| Xbox 360 | XenDroid+ | 0.4.0 (183) | Allow Android All files access; supports `.xex`, `.iso` and `.zar`. |

## Arcade, computers and multi-system apps

| Tested platform | Emulator edition | Recorded version | Setup / return note |
| --- | --- | --- | --- |
| 8-bit systems (selected-file handler) | 8-Bit Wonders | 0.8.11 | Reviewed exported selected-file handler; no claim for every bundled system. |
| Adobe Flash | Ruffle Android | 0.261123 (2611232) | Plays `.swf` files directly. |
| Adobe Flash | SWF Player Free | 1.90 free (507) | Verified on Retroid Pocket Flip 2 (2026-12-07): read-only SAF `ACTION_VIEW` handoff rendered a selected `.swf` directly in Ruffle and returned cleanly. |
| Amiga | Uae4arm | 1.0.11.0 (10479) | Allow Android All files access; requires a `.uae` configuration file. |
| Arcade | MAME4droid (Current) | 1.41.2 / MAME0.289 | Add the installed file handler; use a matching ROM set and exit before switching. |
| Arcade | MAME4droid 0.139u1 | 1.16.8-arm64 (60) | Use a matching ROM set and native Exit before launching another game. |
| Atari ST | Hataroid | 1.866 | — |
| Commodore 64 | C64.emu | 1.5.85 | — |
| Java ME | J2ME Loader | 1.8.2-open | Original JAR or linked shared converted folder; native Start on first use. |
| Java ME | JL-Mod | 0.87.1 | Original JAR or linked shared converted folder; native Start on first use. |
| MSX | fMSX | 6.0.15 | Selected-file identity and return verified; complete native setup first. |
| MSX | MSX.emu | 1.5.85 | — |
| NES, SNES, N64, PlayStation | Omnidroid | 3.5.5 (3550) | NES rendered and SNES/N64/PS1 entered `GameActivity` in Thor Lab; complete any per-system BIOS setup. |
| NES, SNES, N64, GBA, Mega Drive, PlayStation, PSP | Phobos | 2.4.0 (215711) | NES and Mega Drive rendered and remaining listed systems entered core in Thor Lab; complete any per-system BIOS setup. |
| PC Engine / TurboGrafx-16, SuperGrafx | PCE.emu | 1.5.85 | PC Engine and SuperGrafx recorded; CD route is not included. |
| ScummVM adventure games | ScummVM | 2026.4.1 (26041002) | Register the game in ScummVM first; use a .scummvm/.svm target descriptor. |
| Super Nintendo, PlayStation | EmuBox / EmulatorBox | 3.6.0 | — |
| Symbian / N-Gage | EKA2L1 | 0.1.0 | Install the game in the emulator first. |
| TIC-80 | TIC-80 | 1.4.1 | — |
| ZX Spectrum | Speccy | 5.9.13 | — |
| ZX Spectrum | Unreal Speccy Portable | 0.0.86.29 | — |

## RetroArch

RetroArch remains a previously working, user-confirmed setup. Available systems depend on its installed cores. Individual cores and APK variants are not added to the standalone-edition count. RetroArch is optional.

## Native-library workflows

The following apps ran their test games through their own libraries. These results are kept separate because automatic selection of GoldenAge’s chosen game was not established.

| App | Recorded version | Tested workflow |
| --- | --- | --- |
| OpenBOR | Native 4.0 build 7533; APK 1.0.0 (1) | Open the native library and select the game there. |
| touchHLE | v0.3.0 (1) | Copy/import the compatible app and select it in touchHLE. |

The [full catalog](EMULATORS.md#built-in-standalone-contracts) also includes interfaces still awaiting an end-to-end result. Installation or a successful separate launch probe alone does not add an edition to this qualified list.
