# GoldenAge Retro

[![Checks](https://github.com/DougTrier/GoldenAge-Retro/actions/workflows/checks.yml/badge.svg?branch=main)](https://github.com/DougTrier/GoldenAge-Retro/actions/workflows/checks.yml) [![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE) [![Latest Release](https://img.shields.io/github/v/release/DougTrier/GoldenAge-Retro)](https://github.com/DougTrier/GoldenAge-Retro/releases/latest)

![GoldenAge Retro on a purple AYN Thor, with the game library on the top display and the selected game on the lower display](docs/images/goldenage-retro-hero.jpg)

A free, controller-first Android launcher for the games and emulators you already own. Pick a folder, browse your collection by box art, and press **Play**. Your library works offline on one screen or two. You can set it up entirely on the handheld.

**Development:** GoldenAge Retro is designed and maintained by Doug Trier, with agentic AI-assisted coding as part of the development process. Engineering guarantees are cross-referenced inline and mapped in the [public invariant index](docs/INVARIANTS.md) and [design rules](docs/DESIGN-RULES.md), backed by automated CI/release gates and live testing on physical devices. Doug directs the product and release decisions.

**[Install the app](#install)** · [Screenshots](#screenshots) · [Launcher features](#inside-the-launcher) · [Qualified emulators](docs/QUALIFIED-EMULATORS.md) · [Tested devices](#devices) · [Release notes](docs/releases/v1.33.9.0.md) · [Get help](SUPPORT.md)

## Install

**Published download: Version 1.33.9.0 · build 38** · Android 11 or later (API 30+) · Signed APK, 18.2 MB

**Current source: Version 1.33.9.1 · build 39.** The [build notes](docs/releases/build39.md) detail the Polished Neon-Gold arcade presentation (with Classic minimal toggle and optional local button sprites), 10-cue UI Haptics and Arcade Rumble, edge-to-edge full-screen handheld display, unified five-tab dual-screen Command Center decks, Classic CRT BBS cabinet redesign, Help & Resources overhaul, movable non-platform sidebar buttons, PS3 `.ps3folder` direct handoffs for ARMSX3 and aPS3e, and pre-release security/stability/accessibility hardening. Browse the [98 qualified Android emulator editions](docs/QUALIFIED-EMULATORS.md) by platform, or check the [full connector catalog and status](docs/EMULATOR-CONNECTORS.md) (122 cataloged packages across 136 reviewed inventory entries).

1. Download the [signed APK][apk] on your handheld, or copy it across from a computer. The [release page][release] includes the [SHA-256 checksum][checksum].
2. Open the APK from **Downloads**. If Android prompts you, allow your browser or file manager to install unknown apps for this install.
3. In Build 39, choose a drive in **Library** and approve its game folder. For **Scan both drives**, approve a folder on each drive. The last approval starts the scan. For manual setup, open **Settings › Library and files › Game folders**, add a folder and choose **Scan games**.
4. Select a game in **Library** and press **Play**. GoldenAge uses the one compatible emulator installed for that system, or asks you to pick a default when it finds several.

**RetroArch is optional.** Install your preferred standalone emulator, finish its setup and confirm a game opens there. In GoldenAge, open a game and choose **Play with…** to select it. If it is missing, use **Add installed emulator…** and **Refresh emulators**. See the [emulator setup and compatibility guide](docs/EMULATORS.md).

You supply the games, BIOS files and emulators. To make GoldenAge Retro your handheld’s home screen, open **Settings › Android Home**. You can switch back there at any time.

<details>
<summary><strong>Verify the download or update an existing installation</strong></summary>

Run the command for your system and compare the result with the [release checksum][checksum]. For version 1.33.9.0 (build 38), the signed APK has this SHA-256.

```text
015af458ca0c86d5fde9b745338262ed158d6afdfe04a448400bb1f2d9b8c7cb
```

| System | Command |
| --- | --- |
| Windows PowerShell | `Get-FileHash -Algorithm SHA256 .\GoldenAge-Retro-1.33.9.0-build38.apk` |
| macOS | `shasum -a 256 GoldenAge-Retro-1.33.9.0-build38.apk` |
| Linux | `sha256sum GoldenAge-Retro-1.33.9.0-build38.apk` |

Install the signed update over your existing copy to keep your library, settings and themes. Android checks the signing identity. With automatic update notices enabled, GoldenAge checks on launch and hourly while it is active. A small red **Update available** control below Settings lets you update, dismiss that build or turn notices off. **Settings › Updates** still offers a manual check; downloading and installing require your confirmation.

</details>

## Screenshots

**One game, two screens.** On this AYN Thor, selecting *Astral Courier* in the Library brings its artwork, description and **Play** button onto the companion display. Both captures use the same fictional game from the demo collection.

<p>
  <a href="docs/images/library.webp"><img src="docs/images/library.webp" alt="Thor main display with Astral Courier selected beside Cloud Harbor Dash in the Library" width="490"></a>
  <a href="docs/images/companion.webp"><img src="docs/images/companion.webp" alt="Thor companion display showing Astral Courier details, emulator settings and the Play button" width="298"></a>
</p>

**Theme studio on a computer.** Here the browser is paired with an Odin. Changing the body font previews it on a sample button, and **Undo last change** lets you try another. The handheld keeps the theme.

[![GoldenAge Retro Theme studio showing a serif font preview, the font picker and Undo last change](docs/images/theme-studio.webp)](docs/images/theme-studio.webp)

## Inside the launcher

| What you want to do | How GoldenAge Retro helps |
| --- | --- |
| Find tonight’s game | Search by the title on the card or the original filename. Browse by system, filter, or jump through the alphabet with a controller. Mark favorites, hide entries, build collections, or let the random-game spinner choose. |
| Launch with the right emulator | Press Play to use the one compatible emulator installed for a system. When several are available, choose your default. You can override it for an individual game. |
| Use a second display | Command Library, BBS Modem, Apps, Manual and Settings from unified touchable lower-screen Command Center decks, or display game details and supported apps on the second screen. [Screen arrangement and controller focus](docs/SCREENS.md). |
| Make the library yours | Switch between built-in Polished Neon-Gold arcade button sprites (with optional local overrides) and Classic minimal text, tune independent UI Haptics and Arcade Rumble, or customize colors, fonts, backgrounds and icons on the handheld or via desktop Theme studio. Changes save as you work, and Undo lets you try another look. |
| Add artwork and game details | Use local art offline, fetch box art from libretro, or connect ScreenScraper, SteamGridDB, TheGamesDB or IGDB with the credentials each service requires. Storage settings show downloaded box art, other images and game details separately. |
| Bring a collection across | Pair a computer’s browser with the code on your handheld for encrypted file transfers over your own Wi-Fi. Export settings, collections and themes to a backup you keep. |

The **Manual** includes offline instructions and a searchable **Help & Resources** catalogue. It remembers your place when you return from a guide. Optional features include a private, end-to-end encrypted BBS for approved friends, gameplay recording, streaming with your own keys, and shortcuts for Moonlight, GameNative, Steam Link and Xbox. You can also connect your Steam library or RetroAchievements, or search by voice.

## Devices

The signed build 38 APK passed production signature, 16 KiB alignment, source provenance, manifest/package/SBOM release surface, and checksum verification. In addition to the public GitHub Actions host and Android API 34 emulator instrumentation checks, the maintainer verified **Retroid Pocket Flip 2 · Android 13** (31/31 adversarial, corruption, concurrency, security, SQLite, and BBS suites — 277/277 tests PASS, isolated `.proof`), **Retroid Pocket 5 · Android 13** (`UntrustedCallerTest` 17/17 PASS, `EmulatorFaultIsolationTest` 5/5 PASS, `EmulatorFaultRestartTest` 2/2 PASS, `DualScreenCinemaOverlayTest` 3/3 PASS, live malformed/path-traversal/SQLi intent fuzzing with 0 crashes/0 ANRs, and a 1,500-event UI Chaos Monkey + `COMPLETE` memory trim with 0 crashes/0 ANRs/0 OOMs), live 3-handheld over-the-Internet encrypted BBS chat (**AYN Thor**, **Retroid Pocket Duo**, **Retroid Pocket 5**), and live bidirectional Wi-Fi BBS file transfer with bit-for-bit SHA-256 verification (**Retroid Pocket 5** ↔ **Retroid Pocket Flip 2**). Earlier Build 37 dual-screen **AYN Thor Android 13 emulator** verification (`1920×1080` top + `1240×1080` @ `369 dpi` bottom) and Build 35's 5-device verification across **Anbernic RG556 · Android 13**, **AYN Thor · Dual-Screen Android 13**, and **Samsung Galaxy S25 · Android 16 Portrait** are retained. See the [exact qualification scope](docs/releases/build38.md#qualification). Earlier Build 34 in-place Thor/S25/RG556 checks, Build 33 dual-screen Manual checks, Build 31 emulator/concurrent-search checks, and Build 30 Project Warp Speed/Search device checks are retained; inherited editions were not all retested on this APK.

GoldenAge Retro supports Android 11 and later, with one screen or two. Phone support is best effort. Gameplay compatibility depends on the emulator and hardware. [Device gallery](https://dougtrier.github.io/GoldenAge-Retro-Website/#devices) · [Emulator setup](docs/EMULATORS.md)

## Privacy

Your library, play history and settings stay on your device. The launcher has no account, ads or analytics. Optional features such as artwork lookup, streaming and BBS contact the services you choose. The privacy guide lists the data each feature sends and where it goes. [Privacy guide](docs/PRIVACY.md)

## Known limitations

- **Library ordering and formats.** A–Z ordering uses original filenames. Unpacked PS3 folder dumps are indexed via `.ps3folder` stub files (which resolve automatically to `PS3_GAME/USRDIR/EBOOT.BIN` or `USRDIR/EBOOT.BIN` for ARMSX3 and to the sibling title directory for aPS3e) while raw inner asset trees stay pruned out of the Library.
- **Background work.** Android can interrupt a long scan or transfer in the background. GoldenAge reports the interruption and preserves eligible completed work; reopen the app to continue.
- **Sharing from other Android apps.** Android 11–14 asks you to choose the shared file again so GoldenAge can verify access. Android 15 and later support direct sharing after the sender's access is checked.
- **Android TV storage.** TVs that cannot browse internal storage need a game folder on a USB drive. Select it in **Settings › Library and files › Game folders**. The tested Sansui Google TV required this setup.

The [BBS guide](docs/BBS.md), offline Manual and [support guide](SUPPORT.md) cover connection setup, storage choices and recovery steps.

## Developers and support

For a debug build, follow the toolchain setup in the [build guide](docs/BUILDING.md), then run `./gradlew assembleDebug` (in Windows PowerShell, `.\gradlew.bat assembleDebug`).

- **Develop** · [Architecture](ARCHITECTURE.md) · [Code metrics](docs/CODE-METRICS.md) · [Public invariant index](docs/INVARIANTS.md) · [Runtime SBOM](config/sbom-release-runtime.json) · [Design rules](docs/DESIGN-RULES.md) · [Contributing](CONTRIBUTING.md)
- **Get help** · [Player support and bug reports](SUPPORT.md) · [Report a security issue privately](SECURITY.md)

## License and credits

Copyright © 2026 Doug Trier. The launcher uses the [Apache License 2.0](LICENSE). The Private BBS modules in `bbs/` use the [Mozilla Public License 2.0](LICENSES/MPL-2.0.txt). Bundled fonts use the SIL Open Font License. See the [third-party notices](NOTICE) for attribution.

[apk]: https://github.com/DougTrier/GoldenAge-Retro/releases/download/v1.33.9.0%2B38/GoldenAge-Retro-1.33.9.0-build38.apk
[checksum]: https://github.com/DougTrier/GoldenAge-Retro/releases/download/v1.33.9.0%2B38/GoldenAge-Retro-1.33.9.0-build38.apk.sha256
[release]: https://github.com/DougTrier/GoldenAge-Retro/releases/tag/v1.33.9.0%2B38
