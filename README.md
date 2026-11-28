# Goldenage Retro

**A free, controller-first game launcher for Android retro handhelds.** No account, no PC, no developer setup.

**[Download Goldenage Retro 1.33.0.0 (APK)](https://github.com/DougTrier/GoldenAge-Retro/releases/latest/download/GoldenAge-Retro-1.33.0.0.apk)** · Android 11 or later · free · [release notes](https://github.com/DougTrier/GoldenAge-Retro/releases/latest) · [website](https://dougtrier.github.io/GoldenAge-Retro-Website/)

Goldenage Retro turns an Android 11+ handheld into a console-style library: it finds the games in the folders you
choose, shows them with box art by system, and starts each one in the emulator you pick. It works on one screen or
two. The core library works offline; scanning and launching preserve your game files and saves, and never silently
rewrite emulator settings.

*All this for a launcher? Yes.*

## What it does

The built-in offline Manual explains the available features and their setup. Optional network services and
external-app integrations depend on the accounts, installed apps and public interfaces you choose to use.

- **Your library.** Finds games in the folders you choose, groups them by system and shows box art. Browse, search,
  sort, favourite, hide and collect them with a controller or by touch.
- **Play.** Starts each game in the emulator you choose, remembers that choice per game and per system, and brings
  you back to the launcher when you leave the game.
- **Two screens.** On dual-screen devices you arrange the screens once and choose what each shows; game details,
  supported apps and Android settings can open on the chosen screen through Android's available display routes.
- **Look and feel.** A complete built-in theme you can change element by element, with your own pictures and icon
  packs. Every change saves itself and can be undone.
- **Art and details.** Free box art from the libretro project, or richer art and details from ScreenScraper,
  SteamGridDB, TheGamesDB or IGDB with your own accounts. Local art works offline.
- **Help built in.** The Manual includes offline Instructions and a searchable Help & Resources catalogue. Open
  guides in a compatible browser or viewer, use a supported companion screen, or hand compatible videos to YouTube
  for casting. Goldenage preserves your reading place when you return.
- **Backup.** Save and restore your choices, collections and looks to a file you keep.
- **File Transfer.** Send a large library from a computer's browser over your own Wi-Fi, encrypted, paired with a
  code shown on the handheld.
- **Private BBS.** Run a small bulletin board for friends you approve: chat, message boards, file areas and voice
  mail, encrypted end to end.
- **Recording and streaming.** Record your play, or stream it with your own stream keys.
- **More games.** Shortcuts for Moonlight, GameNative, Steam Link and the Xbox app; your Steam library with your
  own Steam Web API key; RetroAchievements progress with your own key; voice search; a random-game spinner.

## Devices

Android 11 (API 30) or later. Goldenage adapts to what it detects about the device rather than to a model list.

Tested for this release on the **AYN Thor** (Android 13, two screens), **Odin Lite M2** (Android 11),
**Retroid Pocket Flip 2**, **Retroid Pocket 5** (Android 13), **Retroid Pocket Duo** (Android 16, two screens) and
**ANBERNIC RG556** (Android 13), plus a **Samsung Galaxy S25** phone. The earlier signed build was also tested on a
**Sansui Google TV** with its game library on a USB drive (see Known limitations). Other Android 11+ handhelds are supported by detection. Phones work but carry no support promise, and a
working Library does not mean every game runs well on every device: that depends on the emulator and the hardware.

## Release 1.33.0.0

Version 1.33.0.0 (version code 8) is the first public release.

| | |
|---|---|
| Download | [GoldenAge-Retro-1.33.0.0.apk](https://github.com/DougTrier/GoldenAge-Retro/releases/latest/download/GoldenAge-Retro-1.33.0.0.apk) (about 18 MB) |
| SHA-256 | [GoldenAge-Retro-1.33.0.0.apk.sha256](https://github.com/DougTrier/GoldenAge-Retro/releases/latest/download/GoldenAge-Retro-1.33.0.0.apk.sha256), published with the APK |
| Release page | [Release notes and date](https://github.com/DougTrier/GoldenAge-Retro/releases/latest) |

## Install

1. Download the APK on your handheld, or on a computer and copy it across.
2. Open it from your Downloads. If Android asks, allow your browser or file manager to install unknown apps, just for
   this install.
3. Open Goldenage Retro and follow the first-run setup: choose your game folders and the emulators you already use.
4. Optional: to have it open whenever you turn on the handheld, go to **Settings › Android Home** in Goldenage and pick
   Goldenage Retro. Switch back the same way at any time.

**Check the download.** The SHA-256 in the `.sha256` file published with the APK confirms the file is the one
published here. On Windows, run
`Get-FileHash GoldenAge-Retro-1.33.0.0.apk` in PowerShell; on macOS or Linux, run
`shasum -a 256 GoldenAge-Retro-1.33.0.0.apk`. The result must match exactly.

Every release keeps the same signing identity; Android and Goldenage's update checks reject an incompatible signer,
and updates install over the previous version keeping your library, settings and looks. Goldenage does not silently
update itself. Builds with a configured update feed expose **Settings › Updates** for an explicit check; a build
without that feed does not offer the update feature.

You bring your own emulators and games. Goldenage does not supply games, BIOS files or emulators.

## Privacy

Nothing leaves the device unless you use a feature that needs it, such as an art source, streaming or the BBS, and
each of those uses your own account or key. There is no account, no analytics and no advertising. See
[docs/PRIVACY.md](docs/PRIVACY.md) for exactly what goes where.

## Known limitations

- **Background-service limits** can stop long scans or transfers. Goldenage reports the interruption and preserves
  eligible completed work; continue from the app when the operating system permits it.
- **ROM search and A–Z order use original filenames.** Hand-edited and scraped display titles do not replace that
  matching rule. Imported Android games also participate in the canonical Library, typed search, selection and
  Favorites; they do not require a ROM filename.
- **Backup restore adds and sets; it never removes.** Restoring keeps the favourites, hidden games and collections
  you have now. The state before each restore is saved as its own backup in `Download/Goldenage/Backups`.
- **File Transfer** works only on your local network. After five wrong pairing codes the code is replaced, and the
  tenth wrong code locks pairing until you stop and start receiving.
- **BBS voice** is voice mail, not live calls. When friends cannot connect directly, files pass through Syncthing's
  public community relays, whose operators may limit such traffic.
- **The first start after an update** prepares the library once and says so on screen (measured: about 2 minutes
  for 4,773 games on the Odin, 3 minutes for 27,343 on the Thor). The previous library is kept until three good starts.
- **PS3 games copied as folders** are not listed as games.
- **Android TVs: keep your games on a USB drive.** Some Android TVs have no way to browse their own storage, so
  Goldenage cannot be pointed at games kept on the TV itself. A USB drive works: plug it in and choose its game folder
  in Settings › Game folders. On the tested Sansui Google TV that is the only way it works; other TVs may be the same.
- **Sharing files to Goldenage on Android 11–14** asks you to choose them again in Android's file picker. Those
  Android versions cannot tell Goldenage whether the sharing app may read a file, and the picker stops another app
  from using Goldenage to copy files it could not read itself. Android 15 and later accept the share directly.
- **Forgetting a PC** removes it from Goldenage only. Sunshine keeps trusting the handheld until you remove the client
  named "goldenage" in Sunshine's web page on that PC; Sunshine offers no way to do that from the handheld.

## Build it yourself

See [docs/BUILDING.md](docs/BUILDING.md). In short, with Android Studio's JDK 17 and the Android SDK:

```
./gradlew assembleDebug
```

## Contributing, support and security

- How the code is organised: [ARCHITECTURE.md](ARCHITECTURE.md)
- The guarantees every change must keep: [docs/DESIGN-RULES.md](docs/DESIGN-RULES.md)
- How to contribute: [CONTRIBUTING.md](CONTRIBUTING.md)
- Getting help: [SUPPORT.md](SUPPORT.md)
- Reporting a security problem privately: [SECURITY.md](SECURITY.md)

## Licence

Copyright © 2026 Doug Trier. The launcher is licensed under the [Apache License 2.0](LICENSE). The Private BBS
modules (`bbs/`) are under the [Mozilla Public License 2.0](LICENSES/MPL-2.0.txt), and the bundled fonts under the
SIL Open Font License; third-party notices are in [NOTICE](NOTICE).
