# GoldenAge Retro 1.33.9.0 · build 38

This source update lands nine production hardening fixes uncovered during an end-to-end adversarial, abuse, fault-injection, and boundary torture campaign across physical handhelds, JVM protocol fuzzers, and line-by-line diff auditing.

## What changed

- **Protocol & Network DoS Hardening (`SmbClient.kt`, `NearbyServer.kt`, `PublicBbsFileRoute.kt`):**
  - **SMB2 directory offset upper bound (`INV-821`):** Added `SmbClient.validatedNextEntryOffset` enforcing `next <= remaining.toLong()` before `next.toInt()`, preventing a malicious SMB server from sending a high-bit 32-bit `NextEntryOffset` (such as `0xFFFFFFB8L`) that truncated to a negative signed `Int` and jumped backward in the buffer. Backed by an adversarial unit test in `SmbAttackTest`.
  - **Non-blocking `NearbyServer` lockout responses:** Moved `423 Locked` HTTP socket writes strictly outside `synchronized(lock)` in `NearbyServer.pair()` so a stalled zero-window LAN peer cannot hold the server lock across blocking TCP I/O. Backed by a regression test in `NearbyServerTest`.
  - **BBS public file-route thread-start rollback:** Wrapped `worker`, `controlWorker`, and `writer` `Thread.start()` calls in `PublicBbsFileRoute.kt` with rollback (`routeLease.exitThread()` / `cleanupRetired = true`) so an `OutOfMemoryError` on `Thread.start()` can never permanently leak a `Semaphore(4)` permit or AndroidKeyStore alias. Backed by a lifecycle unit test in `PublicBbsFileRouteLifecycleTest`.
- **Dual-Screen Input, Voice Isolation & Controller Focus (`MainActivity.kt`, `ThorUpperCinemaOverlay.kt`, `OwnedInput.kt`, `CompanionActivity.kt`, `EmulatorsHubPage.kt`):**
  - **Block hidden `KEYCODE_BUTTON_Y` Voice Search over full-screen cinema:** Tracked `MainActivity.cinemaOverlayOpen` from `ThorUpperCinemaOverlay` and gated both `dispatchGlobalVoiceY()` and `onKeyDown`/`onKeyUp` `KEYCODE_BUTTON_Y` so pressing Y from the lower cinema card or in touch mode cannot start hidden Voice Search behind full-screen media.
  - **Single-dispatch `CompanionActivity` local-dialog key forwarding (`INV-179`/`INV-321`):** Introduced `LibraryDialogKeyCallback` so `MainActivity.dispatchActiveLocalDialogKeyEvent()` routes every local dialog through `dispatchControllerInput()` exactly once — eliminating both double-dispatch on dialogs with `LibraryDialogInput()` and controller-policy bypass on dialogs without it.
  - **Restored `SystemDefaultPickerDialog` gamepad focus:** Moved `initialFocus` and `LaunchedEffect` inside `Dialog { ... }` gated on `LocalWindowInfo.current.isWindowFocused`.
- **Persistence Cancellation & Slot-Cleanup Hardening (`NavigationQueue.kt`, `WriterScheduler.kt`, `PartitionedLibraryPublisher.kt`):**
  - Unregistered `CheckpointRegistration` in `NavigationQueue.open()` when `restoration.bind(initial)` returns `false`, preventing permanent slot/permit leaks.
  - Drained and failed all remaining queued `foreground` and `navigation` items in `WriterScheduler` if the worker coroutine is cancelled, preventing permanent `await()` hangs.
  - Deferred `CancellationException` rethrow in `PartitionedLibraryPublisher.stop()` until all active `CancellationSignal` instances have been cancelled.

## Qualification

- **Host verification:** All Python source/style/production-guard/doc/secret/personal-info checks, 36/36 Python unit tests, all Gradle module JVM test suites (including 3 new adversarial regression tests), Android Lint (`:app:lintDebug`, 0 warnings), `:app:lintVitalRelease`, `:app:assembleRelease`, and all 5 strict + cross-host SBOM/manifest/package surface checks passed.
- **Physical hardware adversarial & fault-injection verification (isolated `.proof`, production installs untouched):**
  - **Retroid Pocket Flip 2 (Android 13 / SD865):** 31 / 31 suites (**277 / 277 tests PASS**) covering hostile-disk/corruption/filesystem-failure persistence (73/73), concurrency/cancellation suites (`WriterSchedulerTest`, `NavigationQueueTest`, `UserGenreQueueTest`, `ScanDirectoryAdapterTest` — 71/71), security vault/keystore/journal-death recovery (102/102), native SQLite driver/allocation (12/12), and BBS Android service/cleanup (19/19).
  - **Retroid Pocket 5 (Android 13 / SD865):** Zero-permission hostile attacker probe (`:tools:untrusted-probe` → `UntrustedCallerTest` **17/17 PASS**), `:tools:faulty-emulator` isolation/restart (`EmulatorFaultIsolationTest` **5/5 PASS**, `EmulatorFaultRestartTest` **2/2 PASS**), `DualScreenCinemaOverlayTest` (**3/3 PASS**), live malformed/path-traversal/SQL-injection intent fuzzing (**0 crashes, 0 ANRs**), and live **1,500-event UI Chaos Monkey + `COMPLETE` low-memory trim** (**0 crashes, 0 ANRs, 0 OOMs**).
  - Live 3-handheld over-the-Internet encrypted BBS chat verified across AYN Thor, Retroid Pocket Duo, and Retroid Pocket 5, plus live bidirectional BBS Wi-Fi file transfer with bit-for-bit SHA-256 verification between Retroid Pocket 5 and Retroid Pocket Flip 2.
