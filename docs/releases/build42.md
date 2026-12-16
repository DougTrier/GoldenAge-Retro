# GoldenAge Retro 1.34.0.0 · build 42

Source release candidate introducing **The Hop** — an interactive vintage hi-fi music player (Vinyl, CD, and Cassette decks powered by the native `:core:vinyl` GoldenAge Vinyl Engine), authenticated SMB 3.1.1 Network Music Libraries, explicit offline downloads, Local Hub PC configuration, and Discover historical song handoff.

> **Release Status:** Build `42` (`1.34.0.0`) is an unpublished local release candidate under qualification. The currently published signed download remains **Version `1.33.9.3` · build `41`** ([v1.33.9.3.md](v1.33.9.3.md), [build41.md](build41.md)). Build `42` strictly increments `versionCode` (`41 → 42`) so in-place upgrades from signed build `41` satisfy `UpdateAdmission` (`INV-114`, `INV-139`) once signed and published.

## What changed

- **The Hop — Physical Vinyl, CD & Cassette Decks (`:core:vinyl`, `app/.../hop/`):**
  - Native C++17 AAudio engine (`libvinylJni.so`, four ABIs, 16 KiB pages, lock-free 64 KiB chunk cache) supporting bidirectional playback, scratching, slipmat re-coupling, 33⅓/45 RPM, pitch strobe sync, and stereo VU metering.
  - Overhead and low-angle close-up turntable views, 3D polycarbonate CD player with mechanical sound sequencing and latched amber Pause LED, portable cassette deck with Side A/B flipping and counter, and a full-screen 3D Showcase inspector.
  - Accessible semantic controls for every drawn CD and Cassette mechanical transport action alongside controller and MediaSession support.
  - Dual-screen deck layout on dual-display handhelds and single-screen layout on clamshell/widescreen handhelds, with immediate sprite cache eviction on exit.
- **Album Artwork & Privacy Controls (`HopArtworkRepository.kt`, `HopSettings.kt`, `HopSettingsUi.kt`):**
  - Local-first artwork pipeline (user overrides, embedded tags, local folder sidecars) plus MusicBrainz/Cover Art Archive lookup (enabled by default with an explicit Settings off-switch; one-off **Scrape Art** never silently flips an opted-out preference back on).
- **Authenticated SMB 3.1.1 Network Music Libraries & Offline Downloads (`HopNetworkLibrary.kt`, `HopNetworkScanner.kt`, `HopNetworkIndexDb.kt`, `HopNetworkDownloader.kt`, `TransferHopLibraries.kt`):**
  - Strictly SMB 3.1.1 + AES-128-GCM encrypted read-only streaming backed by GoldenAge Retro's shared Vault credential boundary, separating server connection profiles from independently selected music folder roots.
  - Configurable from **Settings → The Hop → Network Libraries**, **The Hop → Network**, and the paired HTTPS **Local Hub** PC webpage.
  - Incremental WAL SQLite index with certified-generation carry-forward recovery, honest partial-scan reporting when folder budgets are reached, verified content-identity offline downloads into the user's authorized Music SAF folder (preserving unrelated existing files and restricting staging cleanup to operation-owned documents), and conservative cross-feature credential ownership protection.
- **Discover Historical Song Handoff (`TimeMachineNewspaperPages.kt`):**
  - Compact inline green `▶ Play` actions on Discover newspaper songs matching local or indexed network tracks open The Hop on the saved deck medium and execute the physical loading sequence, preserving short artist/title names (`U2`, `H`, `Go`), prioritizing exact paired SQLite lookups, rejecting album-only false matches, and withholding Play on ambiguous multi-artist ties.
- **Gate-Blind Adversarial Hardening (`INV-GB-01`..`INV-GB-20`, `GASS-ENG-BEHAVIOR`):**
  - Hardened edition-preserving backup restore matching (`BackupGameMatcher`), shared SAF folder grant coordination (`HopFolderGrantCoordinator`), Typewriter overlapping D-pad/confirm release tracking (`TypewriterPressTracker`), idempotent system MediaSession Pause/Stop & timeline publishing (`HopMediaSessionTracker`), monotonic playback-intent invalidation on interruption (`HopPlaybackIntentGate`), typed end-to-end offline copy verification & byte-capped registry persistence (`HopLocalCopyRegistry`), watermarked rescan reconciliation (`HopRecentDownloadLedger`), post-close staging cleanup & complete job-gate ownership retirement, album-preserving paginated network browsing, complete-enumeration scan receipts, truthful shared-credential removal & scan-admission receipts, recoverable multi-store profile/root/Vault transitions, one-time artwork rendering/confirmation while opted out, and non-competing focused deck key gestures.
  - Enforced permanently through the deterministic `GASS-ENG-BEHAVIOR` gate (`scripts/check_gate_blind_behavior.py`), executing in-memory SQLite production query replays (`S-12`, `S-13`, `S4`) plus all 20 compiled JVM behavioral tests (`GateBlindBehavioralRegressionTest`).

## Qualification Scope

- **Approved Representative Physical Hardware Matrix:** **AYN Thor Max** (Snapdragon 8 Gen 2 / Adreno 740, dual-screen), **Retroid Pocket Flip 2** (Snapdragon 865 / Adreno 650, single-screen clamshell), and **Anbernic RG556** (Unisoc T820 / ARM Mali-G57, widescreen). Devices outside this three-device matrix are outside the current hardware qualification pass.
- **Explicitly Excluded from Current Pass:** Physical NAS reboot/disruption testing, 30-minute continuous thermal/battery soak testing, exhaustive terabyte-scale collection benchmarking, and physical testing outside the three-device matrix.
- See [docs/THE-HOP-STATUS.md](../THE-HOP-STATUS.md) for architecture notes, known limitations, and invariant coverage.
