# GoldenAge Retro 1.33.1.0 · build 30

This source update introduces **Project Warp Speed**: dynamic per-platform partitioned SQLite WAL scanning over standard Android SAF, automatic discovery and retirement of platform folder partitions, a dedicated **Rescan this platform** action at the top of the Library sidebar long-press menu, and non-blocking post-scan cartridge header verification.

## What changed

- **Dynamic per-platform partitioned scanner (Schema v74):** Replaces the single-pass multi-stage scanner with independent per-platform partitions (`scan_platform_partition`, `scan_partition_game`, `scan_partition_descriptor_edge`) backed by an idempotent Room migration (`SchemaSeventyThreeToSeventyFour`). Existing Favorites, Collections, Custom Genres, Manual Mappings, Launch History, Artwork, and Aliases stay bound via stable `gameId`s in `local_library_source_identity`.
- **Parallel multi-root & nested subtree walker with smart pruning:** Walks all registered roots and nested platform subdirectories across a shared 12-worker SAF permit pool while automatically pruning unpacked PS3/PSP game data folders (`PS3_GAME`, `PSP_GAME`, `USRDIR`, `TROPDIR`, `LICDIR`, `PS3_UPDATE`), unpacked Wii U Loadiine `content/` and `meta/` asset trees (keeping `code/*.rpx` launchable), and scraped `images/`/`videos/` media folders (preserving PICO-8 and user manual mappings).
- **Automatic platform discovery and unchanged-partition skipping:** Adding a new platform folder later registers a new partition automatically on the next scan without re-scanning unchanged platforms; unchanged libraries short-circuit cleanly to **Up to date**.
- **Single-platform rescan menu:** Long-pressing any platform in the Library sidebar now lists **Rescan this platform** (or **Rescan all platforms** on **All platforms**) as the first option, followed by everyday artwork, view, arrangement, hiding, emulator/core, overlay, intro video, and art cleanup actions. Status banners transition cleanly on completion and auto-clear after 3 seconds.
- **Atomic WAL bulk publication with durability barrier:** Publishes live `library_projection_*`, `library_browse_*`, and `unified_library_*` heads in one atomic SQLite WAL transaction with pure-SQL sort-key reuse for unchanged games and a post-commit `PRAGMA synchronous = FULL` + `wal_checkpoint(PASSIVE)` durability barrier, while keeping 100% Google Play SAF compliance.
- **Non-blocking background maintenance:** Unambiguous cartridge extensions publish immediately for instant browsing, while deferred header verification and old-scan retirement run asynchronously in the background without blocking the UI.

## Upgrading from Build 29

- **One-time safe recovery copy on first launch:** When upgrading an existing library from Build 29 (`1.33.0.0`), GoldenAge Retro automatically creates a safety recovery copy of your library database before applying the Schema v74 upgrade (`Checking your library…` → `Making a recovery copy…`). On large libraries with cached artwork this one-time step can take **1–2 minutes** — please keep the app open until your Library appears. Your games, artwork, Favorites, Collections, and play history are preserved untouched.

## Qualification

- **Host verification:** All module JVM test suites, Android Lint (`lintDebug` with `warningsAsErrors = true`), and all repository audit scripts (`verify_source`, `check_secrets`, `check_build_docs`, `check_personal_info`, `check_manifest_surface`, `check_package_surface`, and `check_style`) passed.
- **Hardware persistence & migration checks (AYN Thor · Android 13):** All 31 instrumented regression checks passed (`PartitionedScanMigrationTest`, `ScrapeRunItemMigration970Test`, `WarpSpeedPartitionedScanTest`, `LibraryScanControllerTest`, `LibraryClearTest`, `ScanUserStateSurvivalTest`, and `RomScanKeepsAppGamesTest`).
- **Measured hardware performance (100% SAF):**
  - **5,000-game 20-platform benchmark suite:** First full scan **1.56 s** (AYN Thor), **2.96 s** (Retroid Pocket Flip 2), **4.12 s** (Retroid Pocket Duo); unchanged rescan **0.30–0.61 s**; single-platform rescan **0.66–1.45 s** (`1` SAF child query); dynamic 21st platform discovery **0.87–1.61 s**.
  - **Real 7,086-game / 52-platform microSD library (AYN Thor, isolated lab profile):** Cold full scan **2.51 s** (**3.93 s** while recording 1080p 16 Mbps video simultaneously); unchanged hot rescan **0.78–0.83 s**; **Needs review** and **Ignored files** summary counts verified (`3` and `25`).
