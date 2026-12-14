# GoldenAge Retro 1.33.9.1 · build 39

This release introduces the Polished Neon-Gold arcade presentation (with an instant Classic minimal toggle), a full tactile UI Haptics and Arcade Rumble system, unified five-tab dual-screen Command Center decks, a Classic CRT BBS cabinet overhaul, redesigned Help & Resources cards, unified sidebar reordering, PS3 `.ps3folder` direct emulator handoffs, and comprehensive pre-release hardening across architecture, security, stability, accessibility, and localization.

## What changed

- **Polished Neon-Gold Presentation, Classic Toggle & Optional Local Button Sprites (`TileFrame.kt`, `PlatformButtonSprites.kt`, `PlatformButtonPalette.kt`, `MainShellPanels.kt`, `LibraryBrowserCards.kt`, `AppearancePage.kt`):**
  - Added metallic Neon-Gold beveled buttons, platform-colored sidebar accents, gold-framed game cards and pop-up windows, and an expanded single-row Title Bar with full-width tab spacing and the live REC jewel.
  - Added an instant **Buttons: Polished Neon-Gold / Classic minimal text** toggle under **Settings › Theming and panels › Theming**, while automatically yielding individual elements to custom on-device or Computer Theme Editor overrides.
  - Bundled all **109 Polished Neon-Gold arcade button sprites** (Title Bar tabs, REC jewel, sidebar platforms & utilities, card actions, and all five dual-screen Command Center decks) directly inside the APK as optimized RGBA WebP assets with byte-bounded 24 MiB LRU caching, optional local overrides in `<externalFilesDir>/platform-buttons/`, pre-decode pixel limits, symlink/containment guards, and `onTrimMemory` eviction.
  - Enabled edge-to-edge full-screen immersion (hiding Android status and navigation bars with swipe-to-reveal) on controller-equipped handhelds.
- **Tactile UI Haptics, Arcade Rumble & 120 ms Button Motion (`HapticFeedbackEngine.kt`, `AppearancePage.kt`, `MainActivity.kt`, `CompanionActivity.kt`, `RandomGame.kt`):**
  - Implemented 10 distinct tactile cues across D-pad navigation, button selection, platform switching, game launch, favorites, Back/Cancel, errors, and Slot Machine spinning/stopping/jackpot.
  - Independent settings for **UI Haptics** (`Off` / `Light` / `Medium` / `Strong`) and **Arcade Rumble** (`On` / `Off`), hardware capability probing cached off the main thread, graceful silent fallback on TVs and motorless devices, zero added Android permissions, non-blocking execution, and automatic pending-cue cancellation on emulator dispatch so emulator-controlled rumble is never disturbed.
  - Added smooth 120 ms GPU-accelerated tactile button press/focus motion honoring `LocalReducedMotion`.
- **Unified Five-Tab Dual-Screen Command Center & Movable Sidebar (`ThorDualDeck.kt`, `ThorDualDeckTools.kt`, `PlatformArrangement.kt`, `LibraryBrowserPlatformPanel.kt`):**
  - Unified Neon-Gold bezels and responsive scrollable layouts across all five lower-screen Command Center decks (Library, BBS Modem, Apps, Manual, Settings) plus Random, Collections, Discover, and Broadcast modal decks.
  - Enabled reordering all scrolling non-platform sidebar buttons (All platforms, Hidden, Random game, Collections, Discover, Android, Native Ports, PC & Steam) up, down, or to the top alongside console platforms, preserving relative positions of temporarily absent or hidden entries (`PlatformArrangement.mergeOrder`).
  - Synchronized the Lower Command Center's Quick System Jump strip with the user's `PlatformArrangement` order and hidden-platform choices, removing the prior 24-platform cap via `LazyRow`.
- **Classic CRT BBS Cabinet Redesign (`BbsPage.kt`, `BbsHomeSections.kt`):**
  - Redesigned the Private BBS interface with a clean double-line CRT bezel, uniform left navigation rail, aligned `[1]–[7]` terminal action grid with responsive portrait/4:3 column thresholds, unified Modem power bar, and telemetry footer.
  - Routed Lower Modem Deck section buttons through the shared `BbsNavigation` guard so incoming-call approval locks (`INV-286`) and active guest-call tab routing remain enforced across both screens.
- **Help & Resources Overhaul (`HelpResourcesPane.kt`, `HelpResourceView.kt`, `ManualWorkspace.kt`, `ManualGlassSurface.kt`):**
  - Rebuilt Help & Resources into self-contained brushed-gold cards with clear `READING RESOURCE` vs `OPEN THIS RESOURCE` separation, centered dual-screen header search, compact single-line header strip, responsive portrait/4:3 stacking, and clean `Retro / Android Handhelds` + `Phone & TV guides` grouping.
  - Fixed a dual-screen Help & Resources `SideEffect` recomposition loop (`HelpResourceHeaderSearch`), prevented Back/B during search typing from ejecting out of Manual, fixed Split Settings root Back handling, and enforced 48 dp minimum touch targets + `selected` semantics on `ManualGlassChip`.
- **PS3 `.ps3folder` Direct Handoff (`EmulatorRoutes.kt`, `GameLauncher.kt`, `Ps3TitleDirectoryTest.kt`):**
  - Added `.ps3folder` stub resolution for **ARMSX3** (`armsx3.eboot` → sibling `PS3_GAME/USRDIR/EBOOT.BIN` or `USRDIR/EBOOT.BIN`, case-insensitive, running off the main thread inside `GameLauncher`'s bounded I/O budget with SAF `DocumentsContract` fallback and symlink/containment guards) and **aPS3e** (`aps3e.directory` → sibling unpacked title directory).
  - Updated `RouteFormats.EXTENSION` to `[a-z0-9]{1,9}` and hardened `ps3DirectoryId` against dot-segment stub names (`..ps3folder`, `...ps3folder`).
- **Pre-Release Security, Accessibility & Stability Hardening:**
  - Hardened `EmulatorRoutes.path()` `Android/data` and `Android/obb` exclusions to case-insensitive comparisons, added pixel-dimension decompression-bomb caps in `CustomProviders.picture()`, ensured `TransferServer` and `NearbyServer` only reset idle auto-close timers on authenticated activity, and added `Intent.CATEGORY_BROWSABLE` + `https://` guards to remaining external URL launchers.
  - Added `RegisterLocalCompanionInput()` + `LibraryDialogInput()` to `PlatformMenu`, `SidebarArrangeDialog`, and `BatchProgressPanel`, and fixed initial controller focus in `SidebarArrangeDialog`.
  - Restored canonical TalkBack `contentDescription` on `HeaderTab` (`INV-636`), fixed RTL count-overlay positioning on `PlatformSpriteRow`, added `heading()` semantics to BBS headings, and fixed two KDoc mojibake characters in `FileInbox.kt`.

## Qualification

- **Host verification:** All Python source, style, production-guard, doc, secret, personal-info, and help-resources checks, Gradle JVM unit test suites (`:bbs:android:testDebugUnitTest`, `:app:testDebugUnitTest`), Android Lint (`:app:lintDebug`, 0 errors / 0 warnings), `:app:verifyReleaseSurface`, and `:app:assembleRelease` passed.
- **On-device & emulator certification:** Signed `1.33.9.1` (build 39) APK deployed and audited across connected physical handhelds and smartphone (**AYN Thor**, **Retroid Pocket Flip 2**, **Retroid Pocket Duo**, **Anbernic RG556**, **Samsung Galaxy S25**, **Anbernic RG DS** 4:3 dual-screen) plus Android 4:3 emulator validation.
