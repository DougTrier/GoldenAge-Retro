# GoldenAge Retro 1.33.5.0 · build 34

This source update delivers the **Build 34 Overhaul**: an **Android 13 cryptographic APK Signing Block verifier** (v3.1 / v3 / v2) fixing false signing-key mismatches in the in-app updater on devices such as the Anbernic RG556, a dedicated **Emulators Hub** with `Installed` / `By System` tabs and inline RetroArch core access, **full-bleed 3-step first-run onboarding** with preserved search, **portrait phone & single-handheld UX polish** verified on Samsung Galaxy S25 and Retroid Pocket 5, **reactive BBS lifecycle gating** (zero idle disk polling), and a **major architecture refactor** decomposing `LibraryBrowser.kt`, `MainActivity.kt`, and `Appearance.kt` into focused state holders and sub-modules.

## What changed

- **In-App Updater Android 13 Signing-Key Fix (`ApkSigningBlockVerifier.kt`, `ApkInspector.kt`):**
  - Added a direct cryptographic APK Signing Block verifier supporting APK Signature Scheme **v3.1, v3, and v2** as a last-resort fallback when Android 13 (`TP1A`, e.g. Anbernic RG556) returns empty signers from `PackageManager.getPackageArchiveInfo()`.
  - Enforces bounded EOCD/block caps, duplicate-ID rejection, V3.1 fail-closed on matching SDK failure, V3 SDK-range validation, V2→V3 downgrade stripping protection (`0xbeeff00d`), strict V2 zero-compatibility padding (`0` or `4` zero bytes), JCA signature verification, and constant-time 1 MiB chunked SHA-256/SHA-512 Merkle digest checks.
- **Emulators Hub & Controller Polish (`EmulatorsHubPage.kt`, `EmulatorsHubViewModel.kt`):**
  - Built a dedicated **Emulators Hub** (`Installed` + `By System` tabs switched via `L1`/`R1` from both gamepad and touch entry via identity-guarded `MainActivity.unhandledBumper`) with durable per-system default pickers, duplicate emulator label disambiguation (`Citra (citra_emu)` / `Citra (emu)` with full-package fallback), `CustomRoutes` scan parity, and inline / **Y**-button RetroArch **Grant core access** CTA.
  - Serialized overlapping default writes and refreshes via `opMutex`, `mutationSeq`, and `pendingSaves` with exception-safe `finally` cleanup.
- **First-Run Onboarding, Portrait & Midnight Glass Polish (`LibraryEmptyOnboarding.kt`, `SettingsTiles.kt`, `AppsPage.kt`, `ManualGlassSurface.kt`):**
  - Redesigned the empty-library experience into a full-bleed centered **3-step First-Run Setup** card with live detected-emulator badge while preserving the top `SearchBox` (`INV-461`) and pinned `GamepadHintBar`.
  - Fixed Galaxy S25 portrait single-row header tabs, 2-line centered `GamepadHintBar` wrapping, wrapped `FlowRow` Apps category filter pills, pinned Settings hint bar, uniform tile icon badges (`⊘` for Ignored files), Title Case Apps hints, and removed double-nested `Panel` padding inside Manual settings cards.
- **Reactive BBS Lifecycle & Battery Hygiene (`BbsService.kt`, `BbsPage.kt`, `BbsConnectAndFiles.kt`):**
  - Replaced idle disk/state polling with reactive `BbsService.runningFlow` and lifecycle-gated BBS Connect / Incoming Call observers.
- **Major Architecture Decomposition & Live State Holders:**
  - Decomposed `MainActivity.kt` (`1,473` → `559` lines) into `ShellRouterState.kt`, `FoundationShell.kt`, `ManualWorkspace.kt`, and `ShellRecordDot.kt`.
  - Decomposed `LibraryBrowser.kt` (`3,038` → `999` lines) into 11 cohesive modules (`LibraryPlayWithController.kt`, `LibraryBrowserActions.kt`, `LibraryBrowserFocusEffects.kt`, `LibraryBrowserSearchEffects.kt`, `LibraryBrowserMetadataReads.kt`, `LibraryBrowserGrid.kt`, `LibraryBrowserPlatformPanel.kt`, `LibraryBrowserChrome.kt`, `LibraryBrowserViewport.kt`, `LibraryBrowserSelectionSession.kt`, `LibraryBrowserLocalNavigation.kt`) with live Compose `State` and `SideEffect`-updated host bridges.
  - Split `Appearance.kt` (`1,200` → `816` lines) by extracting `AppearancePicturesAndPackages.kt`, and updated `config/source-policy.json` with a strict 1-to-1 relocation of the existing BBS header tab entry.

## Qualification

- **Host verification:** All 6 repository verification gates (`verify_source`, `check_style`, `check_secrets`, `check_build_docs`, `check_personal_info`, `check_help_resources`), JVM unit test suites (including `ApkSigningBlockVerifierTest`, `EmulatorsHubViewModelTest`, `BbsServiceRunningFlowTest`, `ShellRouterStateTest`, and `LibraryBrowserStatusTest`), Android Lint (`lintDebug` with `warningsAsErrors = true`, 0 errors / 0 warnings), and release surface gates (`assembleRelease`, `lintVitalRelease`, `verifyCheckManifestSurface`, `verifyCheckPackageSurface`, `verifyCheckSbom`, `verifyReleaseSurface`) passed.
- **On-device hardware verification:**
  - **Retroid Pocket 5 (single-screen · Android 13):** Passed 54+ instrumentation tests including `LibraryBrowserActionsRegressionTest` (3/3: Play With, Hide + persistence, Select Mode + card toggle + Select all capture), `GameDetailsLaunchNoticeTest` (5/5), `ProviderPlayWithUi847Test` (4/4), `MixedLibrary855Test` (5/5), `EmulatorsHubControllerTest` (1/1), `SettingsLanding882Test` (7/7), `ManualHelpLinks801Test` (12/12), `ManualWideSettingsTest` (3/3), `LibraryEmptySearchTest` (2/2), `ApkInspectorTest` (6/6), and `UpdateNoticeHeaderTest` (6/6).
  - **Samsung Galaxy S25 (portrait phone · `1080×2340`):** Passed 9/9 instrumentation tests (`EmulatorsHubControllerTest`, `LibraryEmptySearchTest`, `ApkInspectorTest`) plus visual verification of Onboarding, Emulators Hub, Settings, and Apps portrait layouts.
  - **Anbernic RG556 (Android 13):** Passed 12/12 updater signature & notice instrumentation tests (`ApkInspectorTest` 6/6, `UpdateNoticeHeaderTest` 6/6) confirming real-hardware APK Signing Block fallback verification.
- **Independent pre-release audit:** Passed Round 6 zero-bias architecture, security, concurrency, and regression sign-off (`9.48 / 10` Grade A, Security `9.7 / 10` PASS, 0 P0/P1/P2/P3 findings).
