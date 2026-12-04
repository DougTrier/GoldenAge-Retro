# Qualified Android emulators

Reviewed December 4, 2026. This is the consolidated list of **68 standalone emulator editions** with recorded GoldenAge selected-game handoff and return results. RetroArch and the native-library workflows are listed separately below.

Qualification here means a selected game was identified by its title or exact emulator-side file identity after GoldenAge handed it off, and GoldenAge was restored afterward. Tests cover the named editions and platforms. Save and exit through the emulator before switching games when required. Rendering, performance, game compatibility and internal emulator failures belong to the emulator.

[Set up an emulator](EMULATORS.md) · [Edition and version details](EMULATOR-VERSIONS.md) · [Current release qualification](releases/build26.md#qualification)

## Nintendo

| Tested platform | Emulator edition | Recorded version | Setup / return note |
| --- | --- | --- | --- |
| Game Boy Advance | GBA.emu | 1.5.85 | — |
| Game Boy Advance | My Boy! Free | 1.8.0.1 | — |
| Game Boy Advance | Pizza Boy A Basic | 2.3.28 | — |
| Game Boy Advance | SkyEmu | v3.2 | — |
| Game Boy, Game Boy Color | GBC.emu | 1.5.85 | — |
| Game Boy, Game Boy Color | My OldBoy! Free | 1.5.2 | — |
| Game Boy, Game Boy Color | Pizza Boy C Basic | 4.1.18 | — |
| Game Boy, Game Boy Color | VGB | 5.8.2 | — |
| GameCube | Dolphin Emulator, official | 2609b (43134) | Recorded game handoff was GameCube. |
| GameCube | Dolphin MMJR2 (org.dolphinemu.mmjr edition) | 2.0-16805 (17163) | Recorded game handoff was GameCube. |
| GameCube | Dolphin for Handheld | 1.2.1 (4) | Recorded game handoff was GameCube. |
| NES / Famicom | NES.emu | 1.5.85 | — |
| NES / Famicom | iNES, author edition | 6.1.4 (6104) | — |
| Nintendo 3DS | Azahar (former Lime3DS package) | 2127.1-googleplay (34437200) | One selected title and normal return verified; rendering remains emulator-owned. |
| Nintendo 3DS | Citra MMJ | 3eb22034a (3932) | — |
| Nintendo 3DS | Citra MMJ Storage Access Antutu | 3eb22034a | — |
| Nintendo 3DS | Panda3DS, official v0.9 Android asset | 1.0 (1) | Import the native library once from the platform menu. |
| Nintendo 64 | Gopher64 | 1.2.4 | Choose the supported custom handler in Play with. |
| Nintendo 64 | Joey64 | 0.2.12 | — |
| Nintendo 64 | M64Plus FZ | 3.0.335 (335) | Return verified through Home and resuming GoldenAge. |
| Nintendo 64 | Super64 Plus | 3.4.1 | — |
| Nintendo DS | DraStic DS Emulator | r2.6.0.4a (109) | — |
| Nintendo DS | NooDS | 0.1 | — |
| Nintendo DS | SeedlessDS | 1.0.3 | — |
| Nintendo DS | WatermelonDS | 0.8.0 | — |
| Nintendo DS | melonDS | 2.0.1 | — |
| Nintendo Switch | Eden | 1f6734c | — |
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
| Saturn | Saturn.emu | 1.5.85 | — |
| Saturn | Yaba Sanshiro 2 | 1.13.0 | — |
| Saturn | Yaba Sanshiro Z Pro | 3.1.3-PRO (3008) | — |

## Sony

| Tested platform | Emulator edition | Recorded version | Setup / return note |
| --- | --- | --- | --- |
| PSP | PPSSPP | v1.20.4 (120040000) | — |
| PSP | PPSSPP Legacy | v1.20.4-5530-HEAD | — |
| PlayStation | DuckStation | 0.1-8974-g1efe969f7 | — |
| PlayStation 2 | ARMSX2, current package | 2.7.1 (1647) | — |
| PlayStation 2 | NetherSX2, regular 4248 edition | v2.1-4248 | Initialize the emulator first; confirm its BIOS and game setup. |
| PlayStation 2 | Play! | 0.72 | — |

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
| Xbox 360 | XenDroid | 0b11201 | — |

## Arcade, computers and multi-system apps

| Tested platform | Emulator edition | Recorded version | Setup / return note |
| --- | --- | --- | --- |
| 8-bit systems (selected-file handler) | 8-Bit Wonders | 0.8.11 | Reviewed exported selected-file handler; no claim for every bundled system. |
| Arcade | MAME4droid (Current) | 1.41.2 / MAME0.289 | Add the installed file handler; use a matching ROM set and exit before switching. |
| Atari ST | Hataroid | 1.866 | — |
| Commodore 64 | C64.emu | 1.5.85 | — |
| Java ME | J2ME Loader | 1.8.2-open | Original JAR or linked shared converted folder; native Start on first use. |
| Java ME | JL-Mod | 0.87.1 | Original JAR or linked shared converted folder; native Start on first use. |
| MSX | MSX.emu | 1.5.85 | — |
| MSX | fMSX | 6.0.15 | Selected-file identity and return verified; complete native setup first. |
| PC Engine / TurboGrafx-16, SuperGrafx | PCE.emu | 1.5.85 | PC Engine and SuperGrafx recorded; CD route is not included. |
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
