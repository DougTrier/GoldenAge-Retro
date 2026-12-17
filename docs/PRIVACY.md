# Privacy

GoldenAge Retro requires no launcher account and has no analytics or advertising. You can scan local games,
browse your library, change settings and read the built-in manual offline.

**Automatic update checks are on by default in builds with a release feed.** When the app opens, it checks
GitHub for a newer release. It can check again once an hour while in the foreground. To stop automatic checks,
choose **Settings → Updates → Disable update notices**. You can still check manually.

Online features use the services listed below. Some need your account or key. The free Libretro artwork
lookup works without an account. Once you configure a network folder or an online panel, opening it can
contact that service again without asking you to sign in each time.

## What stays on your device

- **Your library**: the folders you chose, games, favorites, hidden games, collections and play history in the
  app's own storage. Database-backed state and file-backed settings/edit owners retain their separate durability.
- **Your keys and passwords** for optional services, in an encrypted vault protected by Android's keystore. They are
  never written to backups, logs or exports.
- **Art and details** in app-managed storage. Download caches can be managed separately from your durable edits
  and retained local copies.
- **Diagnostics**: kept on the device; nothing is uploaded.

GoldenAge reads selected game folders through Android's folder picker, explicitly enabled direct access or supported
network routes. Scanning and art lookup preserve originals; art requests do not upload ROM bytes. Explicit File
Transfer and BBS file-sharing actions transfer the content you choose through their own receiving/sharing controls.
GoldenAge never silently rewrites emulator settings; optional controller profiles are applied only after an explicit
folder grant and user confirmation, with a backup kept for rollback.

## Network features and automatic checks

| Feature | Talks to | What it sends |
| --- | --- | --- |
| Free box art and game names | `thumbnails.libretro.com`, `raw.githubusercontent.com`, `api.github.com` (Libretro thumbnails and indexes); `shared.steamstatic.com` (Steam store art) | The system or index requested and, for individual image requests, the game name or Steam App ID being looked up |
| ScreenScraper art and details | `api.screenscraper.fr` | Your ScreenScraper login, and the game file's name, system and checksums (CRC, MD5, SHA-1), never the file itself |
| SteamGridDB, TheGamesDB, IGDB art | `www.steamgriddb.com`, `api.thegamesdb.net`, `api.igdb.com` / `id.twitch.tv` / `images.igdb.com` | Your own key for that service, and the game being looked up |
| Custom art sources (optional) | Only the HTTPS host you configure | Your configured optional header key and the game name being looked up (non-public/private network hosts are refused) |
| Steam library | `api.steampowered.com`, `shared.steamstatic.com` | Your Steam Web API key and Steam ID |
| RetroAchievements | `retroachievements.org` | Your RetroAchievements username and key. When signed in, displaying the optional Achievements panel can refresh your recent games. |
| Discover (Classic & Time Machine catalogs) | `www.wikidata.org` (on demand); bundled offline read-only SQLite archive (`assets/time-machine/historical_archive.db`) built from openly licensed Wikidata, Game Preservation Society (GACN), Japan Media Arts Database (MADB v1.2.22), GameDB, and MusicBrainz CC0 core metadata | Offline queries never contact the network or share your library inventory, ROM filenames, or paths. Live Wikidata platform catalog fetches occur only on explicit user press. |
| Discover Time Machine — Year in Review Historical Newspaper (on by default) | `en.wikipedia.org` | The historical year, decade, month, or day you travel to (requests Wikipedia annual gaming summaries on any trip plus monthly events, Billboard/Box Office charts, and video-game release lists on month or day trips, cached locally in SQLite and serialized one request at a time). No library data, game paths, or account details are sent. Turn off anytime under **Discover → Settings → Online History Wire: Offline Only**. |
| Year in Review external reference & provenance links (optional) | Curated HTTPS reference & source provenance hosts (`en.wikipedia.org`, `www.wikidata.org`, `gacn.jp`, `mediaarts-db.artmuseums.go.jp`, `jasonsperske.github.io`, `musicbrainz.org`, `commons.wikimedia.org`, `archive.gamehistory.org`, `www.loc.gov`, `id.ndl.go.jp`, `www.mobygames.com`, `www.imdb.com`, `www.youtube.com`, `archive.org`, `www.google.com`) | Opened in your external browser only when you explicitly tap a link inside a newspaper clipping or source-provenance inspector |
| Voice search | Android's selected speech-recognition service | Microphone input for recognition. On-device recognition depends on availability; a network recognizer follows that service's policy. |
| Computer theme editor | The browser you explicitly pair on your local network | Permitted launcher previews, which may show your library, and theme values; selected pictures and edit commands travel back to the device. Protected contexts withdraw their preview. |
| Paired computer tools | Your paired browser during an explicitly opened receiving session | Supported Library labels/settings and authorized commands, including credentials you choose to enter for storage on the handheld. Stored secrets are not returned as ordinary readable settings. |
| PC host connection | Your configured Sunshine/GameStream host and installed streaming apps | Host discovery, pairing and advertised application requests; an external app you launch follows its own privacy policy. |
| Share the app | The Android share target or local recipient you choose | The installed APK, not your library database, vault, games or saves. The chosen destination controls any onward sharing. |
| Streaming | The service you choose (YouTube, Twitch, Facebook, Kick, or your own RTMPS address) | Your video and audio, with your own stream key |
| Private BBS | Public Nostr relays (`relay.nostr.net`, `relay.snort.social`, `nos.lol`, `relay.primal.net`) to find each other; Syncthing's public relays (`relays.syncthing.net`) for files when a direct connection fails; Google's and Cloudflare's public STUN servers (`stun.l.google.com`, `stun.cloudflare.com`) to learn this device's public address for a direct connection | Encrypted traffic between you and the friends you approved. Relays can see that your BBS's public key is reaching another, and when; not what is said or sent. A STUN server sees your public IP address and when a BBS connection is tried, nothing else. If you opt in to **Keep my BBS on**, the BBS service restarts automatically after device boot or an app update. |
| File Transfer | Your own local network only | Nothing leaves it; a computer on your Wi-Fi sends files to the handheld after pairing with a code |
| The Hop album artwork (on by default; turn off under **Settings → Motion and sound → The Hop**) | `musicbrainz.org`, `coverartarchive.org`, `archive.org`, `*.archive.org` (HTTPS port 443 only) | Album title, eligible artist, and optional year (falling back to folder or filename-derived labels when audio tags are missing) to retrieve cover artwork into a bounded on-device cache; track counts stay local for matching, one-time **Scrape Art** / **Find Art** requests preserve an opted-out preference without re-enabling automatic lookups, and audio bytes, full local file paths, and credentials are never uploaded |
| The Hop Pocket Watch (one-time online check) | `musicbrainz.org` over HTTPS | The watch resolves dates locally first. Only a requested lookup sends the displayed artist and album title or a public release ID. Track counts, CD timings, reconstructed disc IDs, audio and paths stay out of the request. The check does not change the artwork preference. |
| The Hop Network Music Libraries (optional, user-configured) | Your configured local-network NAS, Windows, or Samba server over encrypted SMB 3.1.1 only | Read-only directory listings and audio stream reads on your home network; public/non-local addresses are refused, and credentials remain inside the encrypted local keystore vault (never uploaded or returned to browser scripts) |
| Update availability (when the build has a configured feed) | `api.github.com` | A request for the latest release that includes the launcher version. GitHub can see the connection's IP address. The check sends no library, game names or account credentials. Overdue checks wait until the app regains focus. Downloading the APK requires your choice and installing it requires Android confirmation. |
| Emulator & native-port companion updates & installs (when the user checks or installs) | Official HTTPS GitHub Releases (`api.github.com`, `github.com`, `release-assets.githubusercontent.com`, `objects.githubusercontent.com`) | ETag-cached release metadata only on explicit user checks (disable pre-launch prompts per emulator anytime). Direct downloads require explicit user choice, enforce HTTPS-only pinned release hosts and pinned official release signing certificates (failing closed to official websites or Google Play for unpinned or store-signed builds), and every installation requires Android's own user confirmation. |
| Emulator download links | The emulator's own website or Google Play Store, opened in your browser or Play Store | Only when you choose to open it (such as Play-signed or store-only emulators) |

Each of these services has its own privacy policy, which applies to what you send it.

## Permissions

Permissions you are asked for are asked for only when you use the feature that needs them: the microphone while you
hold the voice-search button, while you record a BBS voice message or greeting (one press, at most 30 seconds), and
for a screen recording with sound (Android asks for the microphone permission to capture a game's sound; the microphone
itself is not recorded), notifications for scans and the BBS, nearby Wi-Fi for sharing the app over a hotspot
(never for location), and all-files access only if you turn on direct folder browsing. Screen recording asks Android's
own consent each time you start one.

Others are granted at install because Android needs them declared, and each is used for one thing: internet and
network state (the features above), foreground services (scans, the BBS, recording), installing an update you
confirmed, uninstalling an app you chose through Android's own confirmation, and bringing GoldenAge's own Library
back to the front when you press Play. The full reviewed list, with the reason for each, is in
`config/manifest-surface.json`.

## Questions

Ask through this repository's issues (see [SUPPORT.md](../SUPPORT.md)). Security problems go to the private route in
[SECURITY.md](../SECURITY.md).
