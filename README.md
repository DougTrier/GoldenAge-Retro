<div align="center">

<h1><img src="docs/images/goldenage-retro-wordmark.png" alt="GoldenAge Retro" width="460"></h1>

**A free, open-source, controller-first Android launcher for single- and dual-screen retro handhelds.**

[![Latest Release](https://img.shields.io/github/v/release/DougTrier/GoldenAge-Retro)](https://github.com/DougTrier/GoldenAge-Retro/releases/latest)
[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)

[Install](#install) · [Features](#features) · [Screenshots](#screenshots) · [Emulators & Devices](#emulators--devices) · [Release Notes](docs/releases/v1.34.1.10.md) · [Website](https://dougtrier.github.io/GoldenAge-Retro-Website/) · [Get Help](SUPPORT.md)

</div>

![GoldenAge Retro on a purple AYN Thor, showing the collapsed-rail 3-card game library on the top display and the Command Deck on the lower display](docs/images/goldenage-retro-hero.jpg)

Pick a game folder, browse your collection by box art, and press **Play**. GoldenAge Retro runs completely offline on one screen or two, sets up directly on your handheld without a PC, and launches games through the emulators you already use.

---

## Install

[![Download Signed APK](https://img.shields.io/badge/Download_Signed_APK-F5C56C?style=for-the-badge)][apk]
[![Add to Obtainium](https://img.shields.io/badge/Add_to_Obtainium-59469B?style=for-the-badge)][obtainium]

**Using Obtainium?** Tap **Add to Obtainium** on your handheld, choose **Continue**, then refresh to check for updates. If the link doesn’t open the app, [download the JSON file](https://dougtrier.github.io/GoldenAge-Retro-Website/GoldenAge-Retro-Obtainium.json) and import it in Obtainium.

**Published download: Version 1.34.1.10 · build 54** · Android 11 or later (API 30+) · Signed APK (`38.7 MiB`)

**Current source: Version 1.34.1.10 · build 54.** See the [build 54 source notes](docs/releases/build54.md) for the two-section Recommended vs. Other alternatives emulator list (putting the consensus #1 emulator per scanned system right at the top for instant Install → Install setup), direct cert-pinned official APK feeds for RetroArch, Dolphin, and PPSSPP, and platform-selectable Free Box Art (`INV-ONB-01..20`).

1. Download the **[signed APK][apk]** directly on your handheld, or copy it over from a computer (also listed on the [GitHub release page][release] with its [SHA-256 checksum][checksum]).
2. Open the APK from **Downloads** and allow your browser or file manager to install unknown apps if Android asks.
3. Open **Library**, choose a storage drive (or **Scan both drives**), and approve your game folder to start scanning automatically. For manual setup, use **Settings › Library and files › Game folders**.
4. Select any game and press **Play**. GoldenAge launches automatically when one compatible emulator is installed, or lets you pick your default when several are available.

> **Bring your own games and emulators.** GoldenAge Retro is a launcher only — it does not include ROMs, BIOS files, or emulators. **RetroArch is optional**: install any standalone emulator, confirm it runs a game once, then choose **Play with…** on any card (or **Add installed emulator…** › **Refresh emulators**). See the [emulator setup guide](docs/EMULATORS.md).
>
> To use GoldenAge Retro as your handheld’s Android home screen, open **Settings › Android Home** (reversible anytime).

<details>
<summary><strong>Verify the download SHA-256 or update an existing installation</strong></summary>

Compare the signed APK against the published [SHA-256 checksum][checksum] for **1.34.1.10 (build 54)**:

```text
52fe10dc76cc327f6f8838ac5a1c31ebd11678c9e206265ae82fed370e8bfb1b
```

| Platform | Verification command |
| --- | --- |
| Windows PowerShell | `Get-FileHash -Algorithm SHA256 .\GoldenAge-Retro-1.34.1.10-build54.apk` |
| macOS | `shasum -a 256 GoldenAge-Retro-1.34.1.10-build54.apk` |
| Linux | `sha256sum GoldenAge-Retro-1.34.1.10-build54.apk` |

**Updating:** Install the signed APK directly over your existing version to preserve your library, settings, collections, and themes. With update notices enabled, GoldenAge checks for new signed releases on launch and hourly while active — downloads and installs always require your confirmation (**Settings › Updates**).

</details>

---

## Features

| Experience | What you get |
| --- | --- |
| **Fast library browsing** | Browse by Full Cards, Grid, or Carousel with a collapsible side panel (giving three full cards across on widescreen displays). Search by game title or filename, use the optional mechanical typewriter keyboard, jump A–Z with shoulder buttons, or search by voice. |
| **Retro Time Machine & Pocket Watch** | Tap the brass pocket watch on any game card or details screen to open a multi-page historical newspaper from that game’s release era — complete with halftone newsprint box art, 70 engraved console illustrations, real headlines, period retail circulars, and direct `▶ Play` handoff to The Hop for matching songs in your library. |
| **The Hop (Vinyl, CD & Cassette)** | Play local music or authenticated SMB 3.1.1 network libraries on interactive vintage Vinyl, CD, and Cassette decks powered by the native C++17 AAudio engine (`:core:vinyl`) — with scratching, pitch strobe, stereo VU meters, 3D Showcase inspection, and verified offline downloads. |
| **Floating player & Music Edition** | Keep listening while you browse. Drag the record to move it or tap for controls. Use the Pocket Watch in The Hop to read about the artist and games from the year of the album. Launching a game stops the music. |
| **Dual-screen Command Center** | Purpose-built for dual-screen handhelds like the AYN Thor and Anbernic RG DS. Control Library, Discover, BBS Modem, Apps, Manual, and Settings from touchable lower-screen Command Center decks while keeping artwork and gameplay views up top. ([Dual-screen guide](docs/SCREENS.md)) |
| **Nostalgia Jackpot & collections** | Organize Favorites, hide entries, build custom Collections, or pull the lever on the Nostalgia Jackpot slot machine to let luck pick tonight’s game across your active systems. |
| **98 qualified emulators** | Automatic launch routing across [98 qualified Android emulator editions](docs/QUALIFIED-EMULATORS.md) ([122 cataloged packages](docs/EMULATOR-CONNECTORS.md)), with per-system defaults, per-game overrides, and RetroArch/standalone controller profile helpers. |
| **Full theming & desktop studio** | Switch between Polished Neon-Gold arcade art and Classic minimal controls, tune independent UI haptics and arcade rumble, or customize colors, fonts, backgrounds, and icons right on the handheld — or live from your computer’s browser with **Theme Studio**. |
| **Artwork, metadata & Wi-Fi transfer** | Keep local art offline or fetch covers and metadata from Libretro, ScreenScraper, SteamGridDB, TheGamesDB, or IGDB. Pair a desktop browser over local Wi-Fi for encrypted file transfers and portable library/theme backups. |
| **Optional extras** | Includes an offline searchable **Manual**, a private end-to-end encrypted **BBS** with authentic dial-up modem audio ([BBS guide](docs/BBS.md)), gameplay recording, RetroAchievements, Steam library import, and shortcuts for Moonlight, GameNative, Steam Link, and Xbox. |

---

## Screenshots

### Dual-Screen Experience (AYN Thor)

| Library & Collapsed Side Panel (3 Cards Across) | Nostalgia Jackpot Slot Machine |
| :---: | :---: |
| [![Dual-screen library with collapsed side panel and lower Command Deck](docs/images/library-dualscreen.webp)](docs/images/library-dualscreen.webp) | [![Dual-screen Nostalgia Jackpot slot machine random game picker](docs/images/slot-machine-dualscreen.webp)](docs/images/slot-machine-dualscreen.webp) |

| Mechanical Typewriter Search | Private BBS & Hayes Smartmodem |
| :---: | :---: |
| [![Dual-screen search with lower-screen mechanical typewriter keyboard](docs/images/typewriter-dualscreen.webp)](docs/images/typewriter-dualscreen.webp) | [![Dual-screen Private BBS and lower-screen Hayes Smartmodem deck](docs/images/bbs-smartmodem-dualscreen.webp)](docs/images/bbs-smartmodem-dualscreen.webp) |

### Retro Time Machine Newspaper

<p align="center">
  <a href="https://dougtrier.github.io/GoldenAge-Retro-Website/videos/discover-newspaper-flip.mp4">
    <img src="docs/images/timemachine-pageflip.webp" alt="Animated preview of flipping through the GoldenAge Retro Time Machine vintage newspaper broadsheet" width="640">
  </a>
  <br>
  <em>Flip through vintage parchment pages and launch games right off the paper — <a href="https://dougtrier.github.io/GoldenAge-Retro-Website/videos/discover-newspaper-flip.mp4"><strong>▶ Watch full 1080p video with sound</strong></a></em>
</p>

| Pocket Watch Front-Page Spotlight | Period Retail Circular & Engraved Consoles |
| :---: | :---: |
| [![Retro Time Machine Gaming Gazette front page with Pocket Watch spotlight and engraved console art](docs/images/timemachine-frontpage.webp)](docs/images/timemachine-frontpage.webp) | [![Retro Time Machine period shopping circular with console MSRP and everyday prices](docs/images/timemachine-circular.webp)](docs/images/timemachine-circular.webp) |

### Theming & Desktop Theme Studio

| Classic Minimal Style | Desktop Theme Studio (Live Wi-Fi Editor) |
| :---: | :---: |
| [![GoldenAge Retro Classic minimal text theme without arcade buttons](docs/images/classic-minimal.webp)](docs/images/classic-minimal.webp) | [![GoldenAge Retro Desktop Theme Studio showing live font preview, picker, and Undo last change](docs/images/theme-studio.webp)](docs/images/theme-studio.webp) |

---

## Emulators & Devices

GoldenAge Retro supports **Android 11 and later** across single-screen and dual-screen handhelds (phone support is best effort; gameplay performance depends on each emulator and device).

- **Build 45 device checks** covered the floating player in Games and Music Edition, including rotation on the AYN Odin Lite and a main display resize on the AYN Thor.
- **Browse compatibility:** [98 Qualified Emulators](docs/QUALIFIED-EMULATORS.md) · [Emulator Setup Guide](docs/EMULATORS.md) · [Device Gallery](https://dougtrier.github.io/GoldenAge-Retro-Website/#devices) · [Build 45 Qualification Summary](docs/releases/v1.34.1.1.md#qualification)

---

## Privacy

Your library, play history, and settings stay strictly on your device. GoldenAge Retro has **no accounts, no ads, and no telemetry**. Optional integrations (artwork scrapers, streaming, RetroAchievements, Steam, and Private BBS) connect only when you enable them and only to the services you configure. See the [Privacy Guide](docs/PRIVACY.md) for the exact breakdown.

---

## Known Limitations

- **A–Z ordering & PS3 folders:** Alphabetical sorting follows original filenames. Unpacked PS3 folder dumps are indexed through `.ps3folder` stub files (automatically resolving `EBOOT.BIN` for ARMSX3 and title folders for aPS3e) while keeping internal asset trees out of the library.
- **Background tasks:** Android may pause long scans or file transfers if backgrounded. GoldenAge reports interruptions, preserves completed work, and resumes when you return.
- **Sharing from other apps:** Android 11–14 asks you to re-confirm shared files so GoldenAge can verify access; Android 15+ supports direct sharing after access validation.
- **Android TV storage:** TVs that restrict internal storage browsing require storing games on a USB drive configured under **Settings › Library and files › Game folders**.

---

## Developers & Support

To build a debug APK from source, follow the toolchain steps in the [Build Guide](docs/BUILDING.md) and run `./gradlew assembleDebug` (`.\gradlew.bat assembleDebug` in Windows PowerShell).

GoldenAge Retro is designed and maintained by Doug Trier with agentic AI-assisted coding. Product direction, engineering standards, release signing, and physical-device qualification are owner-directed and backed by inline invariants, automated CI, and deterministic release gates.

| Area | Resources |
| --- | --- |
| **Architecture & quality** | [Architecture](ARCHITECTURE.md) · [Code Metrics](docs/CODE-METRICS.md) · [Public Invariant Index](docs/INVARIANTS.md) · [Audit Severity Standard (GASS v1.0)](docs/AUDIT-SEVERITY-STANDARD.md) · [Design Rules](docs/DESIGN-RULES.md) · [Runtime SBOM](config/sbom-release-runtime.json) |
| **Contributing & support** | [Contributing](CONTRIBUTING.md) · [Player Support & Bug Reports](SUPPORT.md) · [Private Security Disclosure](SECURITY.md) |

---

## License

Copyright © 2026 Doug Trier.

- **Launcher:** [Apache License 2.0](LICENSE)
- **Private BBS modules (`bbs/`):** [Mozilla Public License 2.0](LICENSES/MPL-2.0.txt)
- **Bundled fonts & attributions:** SIL Open Font License and third-party attributions listed in [NOTICE](NOTICE)

[obtainium]: https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22com.goldenageretro.launcher%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2FDougTrier%2FGoldenAge-Retro%22%2C%22author%22%3A%22DougTrier%22%2C%22name%22%3A%22GoldenAge%20Retro%22%2C%22additionalSettings%22%3A%22%7B%5C%22includePrereleases%5C%22%3Afalse%2C%5C%22versionExtractionRegEx%5C%22%3A%5C%22%5C%5C%5C%5C%2B%28%5B0-9%5D%2B%29%24%5C%22%2C%5C%22matchGroupToUse%5C%22%3A%5C%221%5C%22%2C%5C%22useVersionCodeAsOSVersion%5C%22%3Atrue%7D%22%7D
[apk]: https://github.com/DougTrier/GoldenAge-Retro/releases/download/v1.34.1.10%2B54/GoldenAge-Retro-1.34.1.10-build54.apk
[checksum]: https://github.com/DougTrier/GoldenAge-Retro/releases/download/v1.34.1.10%2B54/GoldenAge-Retro-1.34.1.10-build54.apk.sha256
[release]: https://github.com/DougTrier/GoldenAge-Retro/releases/tag/v1.34.1.10%2B54
