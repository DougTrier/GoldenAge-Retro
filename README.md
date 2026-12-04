# GoldenAge Retro

![GoldenAge Retro on a purple AYN Thor, with the game library on the top display and the selected game on the lower display](docs/images/goldenage-retro-hero.jpg)

A free, controller-first Android launcher for the games and emulators you already own. Pick a folder, browse your collection by box art, and press **Play**. Your library works offline on one screen or two. You can set it up entirely on the handheld.

**Development:** GoldenAge Retro is designed and maintained by Doug Trier, with agentic AI-assisted coding as part of the development process. The work follows 900+ documented engineering invariants and includes engineering reviews, automated release gates and live testing on physical devices. Doug directs the product and release decisions.

**[Install the app](#install)** · [Screenshots](#screenshots) · [Launcher features](#inside-the-launcher) · [Tested devices](#devices) · [Release notes](docs/releases/v1.33.0.0.md) · [Get help](SUPPORT.md)

## Install

**Published download: Version 1.33.0.0 · build 26** · Android 11 or later (API 30+) · Signed APK, 18.3 MB

**Current source: Version 1.33.0.0 · build 26.** The [build notes](docs/releases/build26.md) cover emulator handoff reporting and native library setup. The [versioned emulator record](docs/EMULATOR-VERSIONS.md) separates tested editions from catalog coverage.

1. Download the [signed APK][apk] on your handheld, or copy it across from a computer. The [release page][release] includes the [SHA-256 checksum][checksum].
2. Open the APK from **Downloads**. If Android prompts you, allow your browser or file manager to install unknown apps for this install.
3. Open GoldenAge Retro and choose your game folders. Select a game in the Library and press **Play**. GoldenAge uses the one compatible emulator installed for that system, or asks you to pick a default when it finds several.

**RetroArch is optional.** Install your preferred standalone emulator, finish its setup and confirm a game opens there. In GoldenAge, open a game and choose **Play with…** to select it. If it is missing, use **Add installed emulator…** and **Refresh emulators**. See the [emulator setup and compatibility guide](docs/EMULATORS.md).

You supply the games, BIOS files and emulators. To make GoldenAge Retro your handheld’s home screen, open **Settings › Android Home**. You can switch back there at any time.

<details>
<summary><strong>Verify the download or update an existing installation</strong></summary>

Run the command for your system and compare the result with the [release checksum][checksum]. For version 1.33.0.0 (build 26), the signed APK has this SHA-256.

```text
1bf89037be1292d40ca729e62cb77e6f94e73aae91a1148a2cbb1cdd1e1fa09b
```

| System | Command |
| --- | --- |
| Windows PowerShell | `Get-FileHash -Algorithm SHA256 .\GoldenAge-Retro-1.33.0.0-build26.apk` |
| macOS | `shasum -a 256 GoldenAge-Retro-1.33.0.0-build26.apk` |
| Linux | `sha256sum GoldenAge-Retro-1.33.0.0-build26.apk` |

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

Signed build 26 was verified on AYN Thor (Android 13). iNES launched through its first-use Android permission prompt and returned to the same game and query. Panda3DS and J2ME Loader's converted-folder route launched copied test games in the primary Android profile and returned normally. Repeated Java ME Play and injected D-pad focus checks passed. J2ME Loader and JL-Mod original-JAR handoffs, plus JL-Mod's converted-folder route and picker restoration, were also checked in an isolated Thor profile. [Build 26 qualification](docs/releases/build26.md#qualification).

The preceding signed build 25 recorded selected-game delivery and normal return for 46 of 60 changed emulator/platform combinations on Thor. Those are earlier build-specific observations. [Versioned results](docs/EMULATOR-VERSIONS.md).


The signed build 24 APK was installed in place on Thor, Odin Lite M2, Flip 2 and Pocket Duo. All four installed APKs matched the release checksum, and About showed build 24. Selected-game handoffs covered ten standalone emulator editions across Odin and Duo, including DS and 3DS on both of Duo's physical panels. Touch and injected controller events were checked; emulator-side startup/rendering issues are listed separately. [Exact build 24 qualification](docs/releases/build24.md#qualification) · [Emulator versions and results](docs/EMULATOR-VERSIONS.md).

Earlier, the signed build 23 APK was installed in place on AYN Thor, Odin Lite M2, Retroid Pocket Flip 2, Pocket 5, Pocket Duo and ANBERNIC RG556. Each installed APK matched the release checksum; About showed build 23, original installation dates and Library counts were preserved. Earlier BBS checks covered a 45-minute idle/reconnect test on build 20 and five simultaneous downloads from Thor on build 21. Those tests were not repeated for the build 23 documentation follow-up. [Exact qualification scope](docs/releases/build23.md#qualification).

Earlier, the signed build 17 APK was installed in place on AYN Thor and Retroid Pocket Flip 2. The installed APK checksum and About build number were verified on both, and their existing Library counts were preserved. BBS checks covered a 52 MB upload, a separate 52 MB download, visible progress and verified-save confirmations, and a concise refusal when the receiving test area stopped accepting uploads. These checks concern the launcher and BBS; they are not a new emulator gameplay qualification.

The earlier signed build 14 APK was installed over the existing app on AYN Thor and Retroid Pocket Duo. Both installed files matched the release checksum, and both About screens showed **Version 1.33.0.0 · build 14**. DS and 3DS checks covered touch and D-pad/button launch paths, both physical displays, normal emulator exit and return to the same Library query and card, with controller focus restored.

Earlier build 12 installation, checksum and About checks covered nine devices. The table records earlier build 8 stress tests of Library, Apps, Manual and Settings.

| Production test | AYN Thor · Android 13 | Odin Lite M2 · Android 11 |
| --- | ---: | ---: |
| Cold starts | 8 | 8 |
| Returns from the background | 24 | 24 |
| D-pad inputs | 1,056 | 1,056 |
| Launcher crashes / app-not-responding events | 0 / 0 | 0 / 0 |

On Thor, testing used the primary screen with its companion display active. Build 12 was also verified on the Retroid Pocket Flip 2, Pocket 5, Pocket Duo, ANBERNIC RG556, Samsung Galaxy S25, Sansui Google TV and Google TV Streamer. An earlier Sansui test used a USB game library.

GoldenAge Retro detects the displays and capabilities available on Android 11+ handhelds. Phone support is best effort. Gameplay compatibility and performance depend on your chosen emulator and hardware. [Device gallery](https://dougtrier.github.io/GoldenAge-Retro-Website/#devices) · [Website source](https://github.com/DougTrier/GoldenAge-Retro-Website)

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

- **Develop** · [Architecture](ARCHITECTURE.md) · [Design rules](docs/DESIGN-RULES.md) · [Contributing](CONTRIBUTING.md)
- **Get help** · [Player support and bug reports](SUPPORT.md) · [Report a security issue privately](SECURITY.md)

## License and credits

Copyright © 2026 Doug Trier. The launcher uses the [Apache License 2.0](LICENSE). The Private BBS modules in `bbs/` use the [Mozilla Public License 2.0](LICENSES/MPL-2.0.txt). Bundled fonts use the SIL Open Font License. See the [third-party notices](NOTICE) for attribution.

[apk]: https://github.com/DougTrier/GoldenAge-Retro/releases/download/v1.33.0.0%2B26/GoldenAge-Retro-1.33.0.0-build26.apk
[checksum]: https://github.com/DougTrier/GoldenAge-Retro/releases/download/v1.33.0.0%2B26/GoldenAge-Retro-1.33.0.0-build26.apk.sha256
[release]: https://github.com/DougTrier/GoldenAge-Retro/releases/tag/v1.33.0.0%2B26
