# GoldenAge Retro 1.33.8.0 · build 37

This source update fixes all three dual-screen full-screen game media issues reported on the AYN Thor, adds an automated API 34 Android Emulator instrumentation job to GitHub Actions CI, automates freshness enforcement for `docs/CODE-METRICS.md` and the new public `docs/INVARIANTS.md` index, and lands four rounds of cross-discipline hardening across security, persistence, Compose architecture, and maintainability.

## What changed

- **Dual-Screen Full-Screen Game Media & Cinema Fixes (AYN Thor / Two-Display Handhelds):**
  - **Non-clipped full-screen artwork (`ThorUpperCinemaOverlay.kt`):** Separated the upper cinema media stage (`Modifier.weight(1f)`) from the bottom asset switcher strip inside a vertical `Column`, preventing tall box covers and screenshots from being clipped by the bottom control bar. Verified with `DualScreenCinemaOverlayTest` using a `600×1200` tall PNG geometry overlap check.
  - **Consistent top-screen video playback (`GameDetailsSections.kt`, `ThorUpperCinemaOverlay.kt`):** Kept every `MediaKind` — including `MediaKind.VIDEO` with its Sound toggle — on the upper cinema display instead of moving video playback to the lower screen.
  - **Responsive bottom-screen cinema card (`ThorDeckBus.kt`, `ThorDualDeck.kt`, `CompanionScreens.kt`, `FoundationShell.kt`, `MainActivity.kt`):** Wired cross-display `OwnedPress` dispatch so every bottom-screen cinema button (asset tabs, **Prev**, **Next**, **Sound**, and **Close**) updates the top cinema stage live, added immediate focus acquisition on open for controller shortcuts (`L1`/`R1`, `Y`, `START`/`MENU`, `B`), guarded `unhandledMenu` so `QuickActionsPanel` cannot open over active cinema, and auto-registered local `CompanionDialog` input focus.
- **Automated Android Emulator Instrumentation in CI (`.github/workflows/checks.yml`):**
  - Added an API 34 KVM Android Emulator job running 16 instrumentation suites across `:core:sqlite`, `:core:security`, `:core:persistence`, `:bbs:android`, and `:app` (including `DualScreenCinemaOverlayTest` and `SettingsLanding882Test`), plus corrected `git fetch` ordering so base/head diff checks always target the exact commit under test.
- **Public Invariant Index & Automated Freshness (`docs/INVARIANTS.md`, `docs/CODE-METRICS.md`):**
  - Added `scripts/generate_invariants_index.py` (generating `docs/INVARIANTS.md` with 661 unique public `INV-` IDs and clickable repo-relative links) and `scripts/generate_code_metrics.py`, both enforced by `scripts/check_build_docs.py` and `scripts/test_build_docs.py` on every CI run.
- **Security, Persistence, Compose Architecture & Code Hygiene Hardening:**
  - Hardened `NearbyServer.reports` bounded eviction, SMB/NTLM/Noise/WebSocket/GameStream pairing boundaries, and strict + cross-host SBOM/package-surface verification (`scripts/check_sbom.py`, `scripts/test_check_sbom.py`).
  - Hardened `GoodStarts` directory fsync via `FileChannel.force(true)`, wrapped `ScanDirectoryAdapter` cleanup in `withContext(NonCancellable)`, and prevented task-originated `CancellationException` from terminating `WriterScheduler`'s worker loop.
  - Added Compose compiler stability rules (`app/compose-stability.txt`), added fake-repository JVM tests (`GameDetailsViewModelTest`, `DualScreenCinemaMediaTest`), banned `mutableStateOf<Pair|Triple>`, `suspend runBlocking`, and numeric-suffix production files on new/renamed files (`scripts/check_style.py`), and semantically renamed 21 legacy `transfer/*1200.kt` production files.

## Qualification

- **Host verification:** All 10 Python verification gates + 36/36 Python unit tests (`test_check_style`, `test_check_sbom`, `test_build_docs`), all Gradle module JVM test suites, Android Lint (`:app:lintDebug` with `warningsAsErrors = true`, 0 errors / 0 warnings), `:app:lintVitalRelease`, `:app:assembleRelease`, and all 5 SBOM/manifest/package surface checks passed.
- **On-device hardware & dual-screen emulator verification:**
  - **Retroid Pocket 5 (Android 13 / SD865):** 20 / 20 suites (**182 / 182 tests PASS**, isolated `.proof`, production app untouched) covering all 16 CI instrumentation suites plus 4 persistence concurrency suites (`ScanDirectoryAdapterTest`, `WriterSchedulerTest`, `UserGenreQueueTest`, `NavigationQueueTest`).
  - **Dual-screen AYN Thor Android 13 emulator (`1920×1080` top + `1240×1080` @ `369 dpi` bottom):** Verified live dual-screen cinema layout, tall `600×1200` non-clipped box art, top-screen video playback, and working bottom-screen cinema controls.
