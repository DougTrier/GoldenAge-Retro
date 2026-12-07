# GoldenAge Retro 1.33.3.0 · build 32

This source update introduces dedicated touchable Lower Decks for dual-screen handhelds, enables global Hold-**Y** voice search across screens and dialogs, eliminates post-reboot cold search and Slot Machine stalls with a persistent SQLite display-title cache and single-snapshot read-only WAL queries, adds offline Slot Machine genre detection with a universal championship trophy Sports symbol, and hardens APK update verification on Android 13 builds that omit modern `signingInfo`.

## What changed

- **Dual-screen Lower Decks (`ThorDualDeck.kt` & `CompanionScreens.kt`):**
  - Added context-aware touchable Lower Decks on dual-screen handhelds (AYN Thor & Retroid Pocket Duo) across **Library (`Command Deck`)**, **Random Game (`Jackpot Console`)**, **BBS (`Modem Deck`)**, **Apps**, **Collections**, **Discover**, **Manual**, and **Settings**.
  - Added `RegisterLocalCompanionInput()` so local modal dialogs (Slot Machine, Collections, Discover) keep the Lower Deck admitted while focused, and kept `CompanionActivity` focusable with clean key forwarding to avoid `InputDispatcher` ANRs on Display 4.
  - Updated `CollectionsPanel` and `DiscoverPanel` with responsive card grids, D-pad focus highlights, and full controller input registration.
- **Global Hold-`Y` voice search across screens & overlays:**
  - Routed interactive `CompanionActivity` key events once through `MainActivity.dispatchControllerInput`, preserving learned `X`/`Y` layouts (`INV-179`), `ControllerPress` cancellation/unplug handling (`INV-321`), and Baseline 260 protection over `Play with…` modals without double-swapping `X` and `Y` on Odin or Nintendo-layout controllers.
  - Enabled Hold-**Y** voice search from **GameView**, **Slot Machine**, **Collections**, **Discover**, **BBS**, **Manual**, and **Settings**, automatically dismissing transient overlays and returning non-settings voice queries directly to Library search.
- **Fast cold post-reboot Search & non-blocking scraping:**
  - Added a rebuildable, pinned-SQLite display-title cache (`SearchTitleCache.kt`, `cache/search-titles-v1.sqlite`) using `BundledSQLiteDriver`, `SQLITE_OPEN_NOFOLLOW`, `DELETE` journal mode (reboot-safe under `SQLITE_OPEN_READONLY`), lazy canonical path resolution, serialized invalidation, and automatic symlink/oversize/corrupt eviction bound to the current browse head and edit stamp.
  - Enabled `LibraryIndexedSearch` (`library-search-index-v1.sqlite` + single-snapshot WAL `searchSeed`) for provider-backed unified libraries (`Android`, `Steam`, `Moonlight`, `Shortcuts`) with a retained provider-target witness, projected platform/provider/favorites/unavailable/unresolved searches directly from the verified visible index, skipped live ROM SHA-256 hashing on dedicated Voice title searches, and fixed `UnifiedProviderTitles` single-use catalog reuse.
  - Replaced per-game write-locked source lookups and 148-page `assetTransaction` loops with single-snapshot read-only WAL queries (`GameLaunches.searchSources()`, `GameLaunches.currentBrowseId()`, and `LibraryBrowseReader.allVisible()`), dropping cold Library/Voice search and Slot Machine opening from ~60–90 seconds to ~0.5–1.5 seconds on 7,000+ game libraries.
  - Deferred background genre-observer invalidations during active `LibraryQuery.Loading` (`GenreRefreshPolicy.shouldDeferObserverInvalidation`) so live scraping never stalls an in-flight search.
- **Slot Machine genre detection & instant spin:**
  - Extended `FrontEndMedia` to parse `<genre>` tags from local `gamelist.xml` files with a lightweight `findGenre()` path that never walks media subfolders.
  - Added `SlotGenreInference` (offline `gamelist.xml` mapper + ordered spin-off/franchise/keyword classifier returning canonical `GenreLabels` IDs, strictly isolated from authoritative Library genre tables) and capped per-spin genre I/O to 150 ms so the wheels start rolling immediately on the very first pull.
  - Replaced the soccer-ball `sym_genre_sports.webp` reel symbol with a universal golden championship trophy icon matching all sports sub-genres (Boxing, Wrestling, Golf, Hockey, Football, Baseball, Basketball, Tennis, Skating, Sports).
- **In-app updater Android 13 legacy-signature fallback (`ApkInspector.kt`):**
  - Added a safe fallback to `GET_SIGNATURES` when `PackageInfo.signingInfo` returns empty on Android 13 (`TP1A`) devices while preserving manifest SHA-256 verification and Android's installer signature enforcement.

## Qualification

- **Host verification & adversarial pre-release audit:** All module JVM test suites (`:bbs:test`, `:bbs:android:testDebugUnitTest`, `:core:theme:test`, `:core:hardware:test`, `:core:peer:test`, `:core:security:testDebugUnitTest`, `:core:persistence:testDebugUnitTest`, `:app:testDebugUnitTest` — 1,250 tests), Android Lint (`lintDebug` with `warningsAsErrors = true`), release build & surface checks (`assembleRelease`, `lintVitalRelease`, `verifyReleaseSurface`), all repository verification gates (`verify_source`, `check_secrets`, `check_build_docs`, `check_personal_info`, `check_manifest_surface`, `check_package_surface`, `check_style`, `check_sbom`, `check_help_resources`), and an independent adversarial pre-release audit (all blockers and moderate findings fixed and re-verified) passed.
- **Hardware verification:**
  - **AYN Thor (dual-screen · Android 13, 7,092-game library):** Verified touchable Lower Decks (`Command Deck`, `Jackpot Console`, `Modem Deck`), cold `SearchTitleCache` hydration (519 ms cold pool; 856 ms `"Mario"` search), sub-1.5 s Slot Machine opening, immediate first-pull reel spinning (450 ms mid-spin capture), and live Slot Machine genre detection across multiple spins.
  - **Retroid Pocket 5 (single-screen · Android 13, 27,899-game library):** Verified single-screen smoke test & schema upgrade, plus on-device instrumented tests `LibraryBrowseReaderTest#allVisibleMatchesPagedVisibleAndEnforcesLimit` and `ApkInspectorTest`.
- **Earlier retained qualification:** Inherited Project Warp Speed, Warp Search, and previously qualified emulator editions remain in scope; not every previously qualified emulator was re-run on this build.
