# GoldenAge Retro

![GoldenAge Retro on a purple AYN Thor, with the game library on the top display and the selected game on the lower display](docs/images/goldenage-retro-hero.jpg)

A free, controller-first Android launcher for the games and emulators you already own. Pick a folder, browse your collection by box art, and press **Play**. Your library works offline on one screen or two. You can set it up entirely on the handheld.

**[Install the app](#install)** · [Screenshots](#screenshots) · [Launcher features](#inside-the-launcher) · [Tested devices](#devices) · [Release notes](docs/releases/v1.33.0.0.md) · [Get help](SUPPORT.md)

## Install

**Published download: Version 1.33.0.0 · build 17** · Android 11 or later (API 30+) · Signed APK, 18.1 MB

**Current source: Version 1.33.0.0 · build 17.** The [build notes](docs/releases/build17.md) describe the simpler BBS transfer screen and the fixes since build 14.

1. Download the [signed APK][apk] on your handheld, or copy it across from a computer. The [release page][release] includes the [SHA-256 checksum][checksum].
2. Open the APK from **Downloads**. If Android prompts you, allow your browser or file manager to install unknown apps for this install.
3. Open GoldenAge Retro and choose your game folders. Select a game in the Library and press **Play**. GoldenAge uses the one compatible emulator installed for that system, or asks you to pick a default when it finds several.

You supply the games, BIOS files and emulators. To make GoldenAge Retro your handheld’s home screen, open **Settings › Android Home**. You can switch back there at any time.

<details>
<summary><strong>Verify the download or update an existing installation</strong></summary>

Run the command for your system and compare the result with the [release checksum][checksum]. For version 1.33.0.0 (build 17), the signed APK has this SHA-256.

```text
0e78f05ab0100bcb51a77507ae2916ea8fb9895eb0288dcf3ae7fcba3c655801
```

| System | Command |
| --- | --- |
| Windows PowerShell | `Get-FileHash -Algorithm SHA256 .\GoldenAge-Retro-1.33.0.0-build17.apk` |
| macOS | `shasum -a 256 GoldenAge-Retro-1.33.0.0-build17.apk` |
| Linux | `sha256sum GoldenAge-Retro-1.33.0.0-build17.apk` |

Install the signed update over your existing copy to keep your library, settings and themes. Android checks the signing identity. On builds with an update feed, **Settings › Updates** checks for a release when you ask and requests confirmation before installing it.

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
| Use a second display | Choose where to show the Library, game details and supported apps. The available routes depend on Android and the app you launch. |
| Make the library yours | Change colors, fonts, backgrounds and icons on the handheld or pair a desktop browser with Theme studio. Changes save as you work, and Undo lets you try another look. |
| Add artwork and game details | Use local art offline, fetch box art from libretro, or connect ScreenScraper, SteamGridDB, TheGamesDB or IGDB with the credentials each service requires. Storage settings show downloaded box art, other images and game details separately. |
| Bring a collection across | Pair a computer’s browser with the code on your handheld for encrypted file transfers over your own Wi-Fi. Export settings, collections and themes to a backup you keep. |

The **Manual** includes offline instructions and a searchable **Help & Resources** catalogue. It remembers your place when you return from a guide. Optional features include a private, end-to-end encrypted BBS for approved friends, gameplay recording, streaming with your own keys, and shortcuts for Moonlight, GameNative, Steam Link and Xbox. You can also connect your Steam library or RetroAchievements, or search by voice.

## Devices

The signed build 17 APK was installed in place on AYN Thor and Retroid Pocket Flip 2. The installed APK checksum and About build number were verified on both, and their existing Library counts were preserved. BBS checks covered a 52 MB upload, a separate 52 MB download, visible progress and verified-save confirmations, and a concise refusal when the receiving test area stopped accepting uploads. These checks concern the launcher and BBS; they are not a new emulator gameplay qualification.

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

- **Game lookup.** ROM search matches both the displayed title, including edited or downloaded titles, and the original filename. A–Z ordering still uses original filenames. Imported Android games are also available in Library, search and Favorites. The scanner skips PS3 games stored as folder dumps.
- **Updates and backups.** The first start after an update prepares your library. This took about two minutes for 4,773 games on Odin and three minutes for 27,343 on Thor. The app retains the previous library through three successful starts. Restoring a backup merges settings and entries, keeps your existing favorites, hidden games and collections, and saves the pre-restore state in `Download/Goldenage/Backups`.
- **Long operations.** Android can interrupt a long scan or transfer in the background. The launcher reports the interruption and keeps eligible completed work. Reopen the app to continue.
- **File Transfer and Android sharing.** Browser File Transfer requires the same local network. Five incorrect pairing attempts generate a new code. Ten lock pairing until you restart receiving. Sharing a file *from another Android app* opens the file picker again on Android 11–14. Android 15+ accepts the share directly.
- **BBS and paired PCs.** BBS voice messages are recorded mail. If a direct connection fails, file transfers can use public Syncthing community relays subject to operator limits. To fully unpair a Sunshine PC, forget it in GoldenAge Retro and remove the client named `goldenage` in Sunshine’s web interface.
- **Android TV storage.** On TVs that cannot browse internal storage, put your games on a USB drive and select its folder in **Settings › Game folders**. The tested Sansui Google TV required this setup.

## Developers and support

For a debug build, follow the toolchain setup in the [build guide](docs/BUILDING.md), then run `./gradlew assembleDebug` (in Windows PowerShell, `.\gradlew.bat assembleDebug`).

- **Develop** · [Architecture](ARCHITECTURE.md) · [Design rules](docs/DESIGN-RULES.md) · [Contributing](CONTRIBUTING.md)
- **Get help** · [Player support and bug reports](SUPPORT.md) · [Report a security issue privately](SECURITY.md)

## License and credits

Copyright © 2026 Doug Trier. The launcher uses the [Apache License 2.0](LICENSE). The Private BBS modules in `bbs/` use the [Mozilla Public License 2.0](LICENSES/MPL-2.0.txt). Bundled fonts use the SIL Open Font License. See the [third-party notices](NOTICE) for attribution.

[apk]: https://github.com/DougTrier/GoldenAge-Retro/releases/download/v1.33.0.0%2B17/GoldenAge-Retro-1.33.0.0-build17.apk
[checksum]: https://github.com/DougTrier/GoldenAge-Retro/releases/download/v1.33.0.0%2B17/GoldenAge-Retro-1.33.0.0-build17.apk.sha256
[release]: https://github.com/DougTrier/GoldenAge-Retro/releases/tag/v1.33.0.0%2B17
