# GoldenAge Retro 1.33.7.0 · build 36

This source update delivers a repo-wide architecture, correctness, and CI hygiene upgrade across `app/`, `core/`, and `bbs/`: dedicated `ViewModelProvider`-backed state holders for six additional major screens, decomposition of every production function (composable and non-composable) below 200 lines, complete elimination of all production `!!` assertions and `UNCHECKED_CAST` suppressions, tightened API-rationale `DEPRECATION` annotations, hardened first-party static-analysis and SBOM checks in CI, and 11 new JVM unit test suites across `app`, `core/theme`, and `bbs/android`.

## What changed

- **ViewModel State-Holder Architecture & Configuration-Change Resilience (`ScreenViewModel.kt`):**
  - Extracted six new `ViewModel` state holders exposing immutable `StateFlow` `UiState` snapshots and explicit UI event handlers: `LibraryBrowserViewModel`, `VoiceScreenViewModel`, `GameDetailsViewModel`, `RecoveryViewModel`, `RandomGameViewModel`, and `AppsViewModel` (bringing the app to 10 `ViewModel`-backed state holders).
  - Wired all six through `ViewModelStoreOwner` / `ViewModelProvider` via `rememberScreenViewModel`, preserving screen state across rotation and dual-screen fold/unfold while resetting ephemeral state cleanly on exit, preserving `LibraryBrowser` anchor restoration across Activity recreation (INV-21), guarding `RandomGamePanel` exclusion readiness on reattach, bounding `GameDetailsContent` store slots, adding `try/finally` + `onCleared()` cleanup for `RecoveryViewModel` async reads, and fixing `AppsPage` `FocusReturn.Tile` scroll-index lookup against filtered results.
- **Function Decomposition Below 200 Lines Repo-Wide:**
  - Decomposed all 20 remaining `@Composable` functions ≥ 200 lines across `app/` and `bbs/android` — including `LibraryBrowser` (925 → <200 lines), `VoiceScreen` (844 → <200 lines), `GameDetailsContent` (757 → <200 lines), `RecoveryScreen` (619 → <200 lines), `RandomGamePanel` (494 → <200 lines), `AppsPage` (397 → <200 lines), and `BbsConnectAndFiles.Connect` (220 → <200 lines).
  - Decomposed all 7 remaining non-composable production functions ≥ 200 lines in `core/persistence` (`PartitionedLibraryCommitter.commitAndPublish`, `PartitionClassifier.classify`, `PartitionedLibraryPublisher.runScan`, `PartitionedLibraryPublisher.loadPreScanState`, `LibraryCollectionReader.list`, `LibraryCollectionReader.members`, `PartitionedBrowseSqlPublisher.publishBrowseAndUnified`).
- **Null-Safety, Cast Hygiene & Deprecation Tightening:**
  - Eliminated all **107** production `!!` non-null assertions and all **7** production `UNCHECKED_CAST` suppressions across all 1,311 production Kotlin files (`src/main`).
  - Migrated `FriendUpdate.kt` to API 33+ `PackageInfoFlags` and tightened every remaining `@Suppress("DEPRECATION")` to minimal scope with explicit API-level rationale comments.
- **CI Static-Analysis Guards, SBOM Drift Check & Expanded JVM Tests:**
  - Hardened `scripts/check_style.py --production-guards` with a stateful Kotlin lexer (nested block comments, raw strings, `${...}` templates, multi-line `@Suppress`, single-line/expression-bodied functions, default-lambda parameters) enforcing **0 `!!`**, **0 `UNCHECKED_CAST`**, and **0 functions ≥ 200 lines** across all `src/main` Kotlin files, backed by 19 unit tests in `scripts/test_check_style.py`.
  - Wired `test_check_style.py`, `check_style.py --production-guards`, `:app:sbomInputs` + `scripts/check_sbom.py`, and deduplicated `$GITHUB_STEP_SUMMARY` host test reporting into `.github/workflows/checks.yml`.
  - Added 11 new semantic-named JVM unit test suites covering all six new ViewModels, `core/theme` (`BrandTreatmentTest`, `ThemeColorTest`), and `bbs/android` (`BbsReceivingSlotTest`, `DirectoryRelayInboxFolderTest`, `AndroidBbsRelayEditsTest`).
  - Updated public documentation (`README.md`, `ARCHITECTURE.md`, `CONTRIBUTING.md`, features guide, and release notes) to link directly to live CI status and the committed runtime SBOM.

## Qualification

- **Host verification:** All 9 repository verification gates (`test_check_style` 19/19, `verify_source`, `check_style --production-guards` across 1,311 production `.kt` files, `check_style --base`, `check_secrets`, `check_build_docs`, `check_personal_info`, `check_help_resources`, `check_sbom`), all 8 Gradle module JVM test suites (**3,760 passed, 0 failed, 32 skipped**), Android Lint (`:app:lintDebug` and `:core:persistence:lintDebug` with `warningsAsErrors = true`, 0 errors / 0 warnings), and release surface gates (`assembleRelease`, `lintVitalRelease`, `verifyCheckManifestSurface`, `verifyCheckPackageSurface`, `verifyCheckSbom`, `verifyReleaseSurface`) passed.
- **On-device hardware verification (maintainer-attested private lab receipts, not published CI artifacts; isolated `.proof`, production app untouched):**
  - **Retroid Pocket 5 (Android 13 / SD865):** **18 / 18 classes (102 / 102 tests PASS)** across Library, Game Details, Voice, Apps, Settings, Emulators Hub, Manual, Recovery, Motion Tokens, and Updater suites.
  - **Retroid Pocket Flip 2 (Android 13 / SD865):** **17 / 17 classes (84 / 84 tests PASS)** across Library, Game Details, Voice, Apps, Settings, Emulators Hub, Manual, Recovery, Motion Tokens, and Updater suites.
  - Prior Build 35 5-device verification across Anbernic RG556, AYN Thor (dual-screen), and Samsung Galaxy S25 (portrait) is retained.
