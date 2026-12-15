# How Goldenage Retro is built

A map for anyone opening the code for the first time: what each part owns, how the main journeys flow, and where to
start reading. The rules every change must keep are in [docs/DESIGN-RULES.md](docs/DESIGN-RULES.md), the public index of inline `INV-xxx` guarantees is in [docs/INVARIANTS.md](docs/INVARIANTS.md), and deterministic structural counts are in [docs/CODE-METRICS.md](docs/CODE-METRICS.md).

## The stack

Kotlin and Jetpack Compose on Android 11 (API 30) and later. Runtime dependencies include Compose, Activity, Room,
coroutines and AndroidX graphics, with their transitive support libraries. Room uses the one `:core:sqlite` provider
built from pinned upstream source; it is not a second stock native SQLite binary. The peer transport, scraper
clients and security wrappers live in this repository and use the documented platform primitives. Dependencies are
pinned and checksum-verified (`gradle/libs.versions.toml`, `gradle/verification-metadata.xml`);
`config/sbom-release-runtime.json` distinguishes reviewed components from build/test-only inputs.

## The modules

| Module | Owns |
| --- | --- |
| `:app` | The launcher itself: every screen, navigation, controller input, launching games, the two-screen companion, art, themes, backup, File Transfer, recording and streaming, the offline manual |
| `:core:persistence` | The shared Room/SQLite database: database-backed library/game state, folders, collections and choices, with migrations, generations and recovery |
| `:core:security` | The encrypted vault for your keys and passwords, bounded HTTPS, the GameStream (Moonlight) pairing client |
| `:core:hardware` | What the device is: screens, controllers, GPU, and the remembered screen arrangement |
| `:core:theme` | The theme schema and resolver; the default look is a complete theme in that same schema |
| `:core:peer` | The peer transport behind the BBS: Noise handshakes with Keystore identities, direct UDP, and relays |
| `:core:sqlite` | SQLite built from pinned upstream source for Room's bundled driver (native build) |
| `:core:vinyl` | The GoldenAge Vinyl Engine behind The Hop: platform decoding, a sliding PCM cache, and a varispeed, reversible, scratchable renderer on AAudio (first-party native build; the turntable screen is `launcher.hop` in `:app`) |
| `:bbs` | The Private BBS's rules: numbering, the approval desk, chat, boards, voice mail, files (MPL-2.0) |
| `:bbs:android` | The BBS on Android: its foreground service, storage and screens (MPL-2.0) |
| `:tools:untrusted-probe` | A test-only app that tries to reach Goldenage's exported entry points the way a hostile app would |
| `:tools:faulty-emulator` | A test-only "emulator" that misbehaves on purpose, for launch and return tests |

Dependencies point inward: `:app` uses the `core` modules and `:bbs:android`; `core` modules never depend on
`:app`; nothing depends on the test tools.

## Inside `:app`

`app/src/main/java/com/goldenageretro/launcher/` holds the main screens at its top level (`MainActivity`,
`LibraryBrowser`, `GameView`, `SettingsTiles`, the Manual, the companion screen) and these packages:

| Package | What it does |
| --- | --- |
| `launch` | Starting a game in the chosen emulator, checking it can start first, and coming back |
| `scrape`, `art` | Box art and details from the art sources; the local art cache |
| `appearance` | Themes, looks, icon packs and every appearance setting |
| `storage`, `smb` | Folder access, content hashes, network shares |
| `transfer` | File Transfer: the local HTTPS receiver and its browser page |
| `capture` | Recording and streaming |
| `backup`, `recovery` | Backup and restore; safe mode and start-up recovery |
| `update` | Manual update checks and optional foreground-only hourly availability notices against this repository's releases |
| `apps`, `shortcuts` | The Apps page, Moonlight/GameNative/Steam Link/Xbox shortcuts |
| `keys`, `share`, `bios`, `graphics`, `catalog` | Key entry, sharing the app, BIOS detection, graphics guidance, Discover |

## How the main journeys work

**Scanning.** You choose folders through Android's own picker. A scan reads them (never writes), recognises each
file's system from the platform table (`docs/critical/PLATFORM-TABLE.md`, mirrored in `PlatformTable.kt`) and
publishes the result to the database in one step, so the Library never shows half a scan. Background hashing then
records each file's content fingerprint.

**Browsing.** The Library reads indexed, versioned pages of canonical local and imported-provider games. Search
matches card titles and original filenames; typed Android-game search uses the same admitted Library pool. Search
preparation and matching live in `LibrarySearchSession`, while `LibraryGridRestore` handles restoring a saved card
through paged results. The browser retains authority over input, focus, source changes and publishing results. Selection and
bulk Favorites bind the actual displayed scope, counts and source pin. A stale view is refused until a real reread
completes; the writer does not replace that displayed authority with a fetched-latest pin. The versioned internal
capture format preserves old jobs and receipts while carrying the complete unified-view proof for new captures.
An immutable snapshot of displayed titles also identifies searched selection drafts, so a title edit cannot reuse
the previous search's draft under changed membership.

**Launching.** Play checks that the chosen emulator is installed and can take the game, then hands Android an intent
for exactly that emulator. Goldenage records that it sent the game, never that the game is running; returning to the
launcher is noticed when its screen comes back.

**Saving your choices.** Ordinary edits are kept automatically by their owning writer. Library state uses the
shared database; Appearance and hand-edited game details also have file-backed durable owners. Text edits can be
debounced, and writes stay ordered. There is no ordinary Save button: pending, durable and failed outcomes must
remain distinguishable. The persistence contracts and their evidence are maintained in the separate engineering
record; the owning writers and their tests are present in the source snapshot.

**Two screens.** `:core:hardware` reports the screens; you confirm which is which once, and that arrangement is
remembered. The second screen shows the resting logo or game wall, and game details open there as their own window
so the game screen stays clear.

## Concurrency

Two models, each in its own place:

- **Engines that own their threads** — the BBS (`:bbs`) and the peer relay client (`:core:peer`) — are plain blocking
  code on their own named threads. Shared state is guarded by `synchronized` or held in `@Volatile` fields and atomics.
  They use no coroutines, so they run the same on a desktop JVM in tests as on a device.
- **App and suspend APIs use coroutine ownership.** Storage (`:core:persistence`, `:core:security`) and the app expose
  `suspend` functions. Blocking files, database and network work belongs on an IO worker, never on the
  main thread as a normal execution path. Synchronous platform callbacks use their documented bridges; the
  exceptions below remain explicit rather than being described as universally asynchronous.

Inside coroutine code:

- `synchronized` guards only short sections over in-memory state that never suspend, do I/O or call out to other code.
- Work that must stay in order across a suspension uses a coroutine `Mutex` (each settings editor serializes its
  submissions with one).
- `runBlocking` is never called from a coroutine or a `suspend` function: there it blocks a dispatcher thread, so
  call the `suspend` function directly. It is used only as a bridge at a blocking callback that must call `suspend`
  code, and says which callback beside it: File Transfer's server runs each request on its own pool thread, and
  Android's documents provider contract is blocking. The style check refuses an unexplained one.

That is the rule. These places knowingly depart from it, each for a stated reason, and the list changes as they do:

- **The BBS's Android bridge** (`AndroidBbs`) holds `AndroidBbs.lock` while a screen's call waits up to ten seconds for
  the BBS's worker (`view`, the SYSOP's decisions, Settings' writes). Those calls are blocking by contract and run off
  the main thread. The service's own lifecycle never takes that lock to turn off or to refuse a turn-on (INV-885).
- **Turning the BBS on** promotes the foreground service immediately on the main thread and opens the BBS's saved identity and engine on a dedicated off-main-thread starter worker (`goldenage-bbs-starter`) under `AndroidBbs.lock`; `onDestroy` remains lock-free with respect to `AndroidBbs.lock` and cleanly discards any engine that finishes starting after service shutdown (INV-885).

**Legacy network game copies.** This release sets `keptCopiesOffered` to false. The Storage screen calls
`GameCopies.earlier` on an I/O worker and shows the recorded paths read-only. Play uses the network source
when it is available and the selected emulator can open it.

## Where to start reading

1. `MainActivity.kt` and `FoundationShell.kt` — how the app starts, picks its screens and recovers from a bad start.
2. `LibraryBrowser.kt`, `LibraryBrowserViewModel.kt`, and `LibraryBrowserRegions.kt` — the main screen, its immutable `UiState` ViewModel, and focused UI regions; read alongside `LibraryFilterSession.kt`.
3. Screen state holders — major screens (`LibraryBrowserViewModel`, `VoiceScreenViewModel`, `GameDetailsViewModel`, `RecoveryViewModel`, `RandomGameViewModel`, `AppsViewModel`, `EmulatorsHubViewModel`, plus `GenreWorkspace` and `CaptureConsentMemory`) expose immutable state via `StateFlow` / Compose state and take explicit UI events so screen logic can be unit-tested on the JVM without Compose.
4. `launch/GameLauncher.kt` — from Play to the emulator.
5. `core/persistence/.../DurableStore.kt` — how every write becomes durable.

Tests sit beside the code: `src/test` (fast JVM tests) and `src/androidTest` (on a device or emulator). CI runs `scripts/check_style.py --production-guards` across all shipping Kotlin (`src/main`) to enforce zero `!!`, zero `UNCHECKED_CAST`, zero `mutableStateOf<Pair|Triple>`, zero `runBlocking` inside `suspend fun`, and bounded function lengths (`< 200` lines), plus `--base` checks that forbid newly added numeric-suffixed production filenames.

## Known rough edges

Many comments and older test files cite internal records such as "baseline 862" or "INV-406". Those refer to the maintainer's engineering baselines and invariant register, which are not part of the selected public source snapshot. Read the source, its ownership comments and the adjacent tests together. New files and symbols use semantic names (see `CONTRIBUTING.md`). Private device captures, credentials and raw evidence stay outside the public source. Existing quality findings and bounded review exceptions are not erased by successful builds.
