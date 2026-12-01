# GoldenAge Retro 1.33.0.0 · build 14

These are the archived build 14 release notes. The [current release](v1.33.0.0.md) includes later fixes.

GoldenAge Retro is a free, controller-first launcher for Android 11 and later. Choose your game folders, pick a game
and press Play with a controller or by touch. Your library works offline.

## Download

| Item | Details |
|---|---|
| File | [GoldenAge-Retro-1.33.0.0-build14.apk](https://github.com/DougTrier/GoldenAge-Retro/releases/download/v1.33.0.0%2B14/GoldenAge-Retro-1.33.0.0-build14.apk) (18.1 MB; 18,147,807 bytes) |
| Version | 1.33.0.0 (build 14) |
| Requires | Android 11 (API 30) or later |
| SHA-256 | [GoldenAge-Retro-1.33.0.0-build14.apk.sha256](https://github.com/DougTrier/GoldenAge-Retro/releases/download/v1.33.0.0%2B14/GoldenAge-Retro-1.33.0.0-build14.apk.sha256) |
| APK digest | `1fd22ca4359ba8ddf429dc9e523e48311cd47c18d078903836aebed077dad3dd` |
| Source | Tag `v1.33.0.0+14`, commit `8c12b7e49ea06e84eabb890308410d9e6ca33f7d` |

Open the APK on your device. If you already use the signed release, install this update over your existing app to keep your library and settings. For a first install, allow your browser or file manager to install the APK if Android asks, then follow the setup in GoldenAge.

To verify your download, compare its SHA-256 with the digest above. In PowerShell, run `Get-FileHash -Algorithm SHA256 .\GoldenAge-Retro-1.33.0.0-build14.apk`. On macOS or Linux, run `shasum -a 256 GoldenAge-Retro-1.33.0.0-build14.apk`.

## Changes in build 14

- **Search the title you see.** Library search matches edited and downloaded card titles as well as original filenames, including filenames with region tags. Typed and voice searches use the same matching rules.
- **See what downloaded artwork uses.** Storage settings separate box art and 3D covers from other images and downloaded game details. These totals describe GoldenAge's downloaded media, rather than all the user data Android reports.
- **Return to your place.** Library search and grid restoration now have separate, tested responsibilities. Regression checks cover the same query, selected card, scroll position and controller focus after Details, Settings and activity recreation.
- **Keep bulk selections tied to their results.** A selection made from a title search cannot reappear against a different set of displayed titles or an older published library.

These changes include the locally tested build 13 work. The signed APK retains the existing production signing identity for an in-place update.

## Emulator changes in build 12

- **Press Play.** If one compatible emulator is installed for a system, GoldenAge can select it automatically. When several are available, choose a platform default. You can still pick a different emulator for one game.
- **Nintendo 3DS.** GoldenAge now passes the selected game's path to Citra MMJ. On a dual-screen handheld, check the emulator's own screen layout if the game and touch panels appear reversed.
- **Switch games safely.** If you return to GoldenAge with a game still open, use Android Recent apps to return to the emulator, save and exit through its menu. Then select the next game in GoldenAge and press Play. Choose **Leave it running** to resume the current game later.

## What you get

- **Your library.** Games from the folders you choose, grouped by system with box art. Browse, search, sort,
  favourite, hide and build collections with a controller or by touch.
- **Play.** Each game starts in the emulator you choose, remembered per game and per system, and you come back to the
  launcher when you leave it.
- **One screen or two.** On dual-screen handhelds you arrange the screens once and choose what each one shows.
- **Make it yours.** A complete built-in theme you can change element by element, with your own pictures and icon
  packs, or edit live from your computer's browser. Every change saves itself and can be undone.
- **Art and details.** Free box art from libretro, or richer art from ScreenScraper, SteamGridDB, TheGamesDB or IGDB
  with your own accounts. Local art works offline.
- **Built-in help.** An offline Manual and a searchable Help & Resources catalogue.
- **More.** Backup and restore, File Transfer from your computer over your own Wi-Fi, a private BBS for approved
  friends, recording and streaming with your own keys, Moonlight, GameNative, Steam Link and Xbox shortcuts,
  RetroAchievements, voice search and a random-game spinner.

Games, BIOS files and emulators are not included. GoldenAge launches the ones you already have.

## Tested on

The signed build 14 APK was installed in place on AYN Thor and Retroid Pocket Duo. Its installed checksum and **Version 1.33.0.0 · build 14** in About were verified on both devices. DS and 3DS handoff checks used touch and D-pad/buttons, inspected both physical panels, exited through the emulator's own menu and returned to the original Library query and card. Controller runs also checked focus on that card. Existing emulator choices were preserved.

Local validation collected 3,566 JVM tests with no failures or errors and 32 documented platform, environment or private-service skips. All 43 targeted Android regression checks passed, along with debug/release lint, assembly and release-surface checks. Private hardware evidence stays outside the repository.

Earlier build 12 installation, checksum and About checks covered the AYN Thor, Odin Lite M2, Retroid Pocket Flip 2, Retroid Pocket 5, Retroid Pocket Duo, ANBERNIC RG556, Samsung Galaxy S25, Sansui Google TV and Google TV Streamer. Those are historical checks, not a nine-device qualification of build 14.

One existing melonDS session crashed inside its native JIT on Thor; a fresh launch of the same game succeeded. Emulator gameplay compatibility and performance depend on the game, emulator and device. Phone support is best effort.

## Good to know

- **Android TVs: keep your games on a USB drive.** Some Android TVs have no way to browse their own storage, so
  GoldenAge cannot be pointed at games kept on the TV itself. A USB drive works: plug it in and choose its game folder
  in Settings › Game folders. On the tested Sansui Google TV that is the only way it works; other TVs may be the same.
- **Sharing files to GoldenAge on Android 11–14** asks you to choose them again in Android's file picker. Those
  Android versions cannot tell GoldenAge whether the sharing app may read a file; the picker keeps another app from
  using GoldenAge to copy files it could not read itself. Android 15 and later accept the share directly.
- **Search matches card titles and original filenames.** A–Z ordering still uses original filenames.
- **The first start after an update** prepares the library once and says so on screen.
- **File Transfer** works only on your local network and needs the pairing code shown on the handheld.
- **Background-service limits** on some devices can stop long scans or transfers; GoldenAge reports it and keeps
  completed work.
- **Forgetting a PC** removes it from GoldenAge only. To stop the PC trusting your handheld, remove the client named
  "goldenage" in Sunshine's web page on that PC.

The full list is in the [README](https://github.com/DougTrier/GoldenAge-Retro#known-limitations).

## Privacy and licence

Nothing leaves the device unless you use a feature that needs it, and those use your own account or key. See
[PRIVACY](https://github.com/DougTrier/GoldenAge-Retro/blob/main/docs/PRIVACY.md).

Copyright © 2026 Doug Trier. The launcher is licensed under the Apache License 2.0; the Private BBS modules under the
Mozilla Public License 2.0; bundled fonts under the SIL Open Font License. Third-party notices are in NOTICE.
