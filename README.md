# GoldenAge Retro

![GoldenAge Retro on a purple AYN Thor, with the game library on the top display and the selected game on the lower display](docs/images/goldenage-retro-hero.jpg)

A free, controller-first Android launcher for the games and emulators you already own. Pick a folder, browse your collection by box art, and press **Play**. Your library works offline on one screen or two. You can set it up entirely on the handheld.

**Development:** GoldenAge Retro is designed and maintained by Doug Trier, with agentic AI-assisted coding as part of the development process. The work follows 900+ documented engineering invariants and includes engineering reviews, automated release gates and live testing on physical devices. Doug directs the product and release decisions.

**[Install the app](#install)** · [Screenshots](#screenshots) · [Launcher features](#inside-the-launcher) · [Qualified emulators](docs/QUALIFIED-EMULATORS.md) · [Tested devices](#devices) · [Release notes](docs/releases/v1.33.2.0.md) · [Get help](SUPPORT.md)

## Install

**Published download: Version 1.33.2.0 · build 31** · Android 11 or later (API 30+) · Signed APK, 17.8 MB

**Current source: Version 1.33.3.0 · build 32.** The [build notes](docs/releases/build32.md) deliver dedicated touchable Lower Decks for dual-screen handhelds (Library, Slot Machine, Apps, BBS, Collections, Discover, Manual, and Settings), global Hold-**Y** voice search across screens and overlays, instant cold post-reboot search via a persistent SQLite display-title cache and single-snapshot read-only WAL queries, sub-second Slot Machine loading with offline `gamelist.xml` `<genre>` + franchise genre detection and a universal championship trophy Sports symbol, and an Android 13 legacy-signature fallback in the in-app updater inspector. Browse the [98 qualified Android emulator editions](docs/QUALIFIED-EMULATORS.md) by platform, or check the [full connector catalog and status](docs/EMULATOR-CONNECTORS.md) (122 cataloged packages across 136 reviewed inventory entries).

1. Download the [signed APK][apk] on your handheld, or copy it across from a computer. The [release page][release] includes the [SHA-256 checksum][checksum].
2. Open the APK from **Downloads**. If Android prompts you, allow your browser or file manager to install unknown apps for this install.
3. Open GoldenAge Retro and choose your game folders. Select a game in the Library and press **Play**. GoldenAge uses the one compatible emulator installed for that system, or asks you to pick a default when it finds several.

**RetroArch is optional.** Install your preferred standalone emulator, finish its setup and confirm a game opens there. In GoldenAge, open a game and choose **Play with…** to select it. If it is missing, use **Add installed emulator…** and **Refresh emulators**. See the [emulator setup and compatibility guide](docs/EMULATORS.md).

You supply the games, BIOS files and emulators. To make GoldenAge Retro your handheld’s home screen, open **Settings › Android Home**. You can switch back there at any time.

<details>
<summary><strong>Verify the download or update an existing installation</strong></summary>

Run the command for your system and compare the result with the [release checksum][checksum]. For version 1.33.2.0 (build 31), the signed APK has this SHA-256.

```text
0a4c65afe000b291a140658b789c96bc30bece92beb872b56bea900c2210cb37
```

| System | Command |
| --- | --- |
| Windows PowerShell | `Get-FileHash -Algorithm SHA256 .\GoldenAge-Retro-1.33.2.0-build31.apk` |
| macOS | `shasum -a 256 GoldenAge-Retro-1.33.2.0-build31.apk` |
| Linux | `sha256sum GoldenAge-Retro-1.33.2.0-build31.apk` |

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
| Use a second display | Choose where to show the Library, game details and supported apps. The available routes depend on Android and the app you launch. [Screen arrangement and controller focus](docs/SCREENS.md). |
| Make the library yours | Change colors, fonts, backgrounds and icons on the handheld or pair a desktop browser with Theme studio. Changes save as you work, and Undo lets you try another look. |
| Add artwork and game details | Use local art offline, fetch box art from libretro, or connect ScreenScraper, SteamGridDB, TheGamesDB or IGDB with the credentials each service requires. Storage settings show downloaded box art, other images and game details separately. |
| Bring a collection across | Pair a computer’s browser with the code on your handheld for encrypted file transfers over your own Wi-Fi. Export settings, collections and themes to a backup you keep. |

The **Manual** includes offline instructions and a searchable **Help & Resources** catalogue. It remembers your place when you return from a guide. Optional features include a private, end-to-end encrypted BBS for approved friends, gameplay recording, streaming with your own keys, and shortcuts for Moonlight, GameNative, Steam Link and Xbox. You can also connect your Steam library or RetroAchievements, or search by voice.

## Devices

The signed build 31 APK passed production signature, 16 KiB alignment, source provenance, and checksum verification, building on the full **Retroid Pocket Flip 2 · Android 13** hardware test pass (`118 / 118` instrumented tests, live read-only SAF launches & clean returns for `Pizza Boy SC Basic 1.2.19` and `SWF Player Free 1.90`, and live concurrent Search + Play during active bulk box art scraping across 2,543 games). See the [exact qualification scope](docs/releases/build31.md#qualification). Earlier Build 30 Project Warp Speed/Search device checks and qualified emulator results are retained; inherited editions were not all retested on this APK.

GoldenAge Retro supports Android 11 and later, with one screen or two. Phone support is best effort. Gameplay compatibility depends on the emulator and hardware. [Device gallery](https://dougtrier.github.io/GoldenAge-Retro-Website/#devices) · [Emulator setup](docs/EMULATORS.md)

## Privacy

Your library, play history and settings stay on your device. The launcher has no account, ads or analytics. Optional features such as artwork lookup, streaming and BBS contact the services you choose. The privacy guide lists the data each feature sends and where it goes. [Privacy guide](docs/PRIVACY.md)

## Known limitations

- **Library ordering and formats.** A–Z ordering uses original filenames. PS3 games stored as folder dumps are not automatically indexed as games.
- **Background work.** Android can interrupt a long scan or transfer in the background. GoldenAge reports the interruption and preserves eligible completed work; reopen the app to continue.
- **Sharing from other Android apps.** Android 11–14 asks you to choose the shared file again so GoldenAge can verify access. Android 15 and later support direct sharing after the sender's access is checked.
- **Android TV storage.** TVs that cannot browse internal storage need a game folder on a USB drive. Select it in **Settings › Game folders**. The tested Sansui Google TV required this setup.

The [BBS guide](docs/BBS.md), offline Manual and [support guide](SUPPORT.md) cover connection setup, storage choices and recovery steps.

## Developers and support

For a debug build, follow the toolchain setup in the [build guide](docs/BUILDING.md), then run `./gradlew assembleDebug` (in Windows PowerShell, `.\gradlew.bat assembleDebug`).

- **Develop** · [Architecture](ARCHITECTURE.md) · [Code metrics](docs/CODE-METRICS.md) · [Design rules](docs/DESIGN-RULES.md) · [Contributing](CONTRIBUTING.md)
- **Get help** · [Player support and bug reports](SUPPORT.md) · [Report a security issue privately](SECURITY.md)

## License and credits

Copyright © 2026 Doug Trier. The launcher uses the [Apache License 2.0](LICENSE). The Private BBS modules in `bbs/` use the [Mozilla Public License 2.0](LICENSES/MPL-2.0.txt). Bundled fonts use the SIL Open Font License. See the [third-party notices](NOTICE) for attribution.

[apk]: https://github.com/DougTrier/GoldenAge-Retro/releases/download/v1.33.2.0%2B31/GoldenAge-Retro-1.33.2.0-build31.apk
[checksum]: https://github.com/DougTrier/GoldenAge-Retro/releases/download/v1.33.2.0%2B31/GoldenAge-Retro-1.33.2.0-build31.apk.sha256
[release]: https://github.com/DougTrier/GoldenAge-Retro/releases/tag/v1.33.2.0%2B31
