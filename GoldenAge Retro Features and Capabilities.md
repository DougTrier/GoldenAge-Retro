# GoldenAge Retro Features and Capabilities

**Your games. Your device. No server required.**

GoldenAge Retro is a free, controller-first Android game launcher for the games and emulators you already have.
Scan your folders, browse and search your library, launch games, and customize the interface on one or two
screens. The local library, offline genre search and built-in Instructions work without a GoldenAge account, a
computer or a server. Artwork downloads, external guides and connected services use a network when you choose
them. Compatible emulators handle gameplay.

**Published download: Version 1.34.0.0 · build 42**. The [release notes](docs/releases/v1.34.0.0.md) identify the signed APK, checksum and build-specific device checks.

**Current source: Version 1.34.0.0 · build 42.** See the [build 42 source notes](docs/releases/build42.md) for **The Hop** (physical Vinyl, CD & Cassette playback powered by the native `:core:vinyl` GAVE audio engine, 3D Showcase inspector, online/local artwork integration, Discover song handoff, authenticated SMB 3.1.1 Network Music Libraries, explicit offline downloads, and Local Hub PC configuration), and [build 41 notes](docs/releases/build41.md) for the Pocket Watch Front-Page Game Spotlight, Game Details Option A Time Machine banner, and Collapsible Library Side Panel. The [qualified Android emulator list](docs/QUALIFIED-EMULATORS.md) groups tested editions by platform; [emulator setup and compatibility](docs/EMULATORS.md) explains their prerequisites.

## Explore the features

- [Device setup and everyday navigation](#device-setup-and-everyday-navigation)
- [Game library and scanning](#game-library-and-scanning)
- [Game identification and system review](#game-identification-and-system-review)
- [Browsing, favorites and collections](#browsing-favorites-and-collections)
- [Search and voice control](#search-and-voice-control)
- [Discover game catalogs & Time Machine](#discover-game-catalogs--time-machine)
- [Game details and personal metadata](#game-details-and-personal-metadata)
- [Emulators, launching and returning](#emulators-launching-and-returning)
- [Two-screen experiences](#two-screen-experiences)
- [Graphics and controller guidance](#graphics-and-controller-guidance)
- [Themes and personal customization](#themes-and-personal-customization)
- [Live theme editing from a computer](#live-theme-editing-from-a-computer)
- [Artwork, video previews and manuals](#artwork-video-previews-and-manuals)
- [PC gaming and streaming-app integration](#pc-gaming-and-streaming-app-integration)
- [Network libraries and local game copies](#network-libraries-and-local-game-copies)
- [File Transfer and computer tools](#file-transfer-and-computer-tools)
- [Play history, panels and achievements](#play-history-panels-and-achievements)
- [Recording and live streaming](#recording-and-live-streaming)
- [Private BBS and sharing with friends](#private-bbs-and-sharing-with-friends)
- [Automatic saving, Undo and recovery](#automatic-saving-undo-and-recovery)
- [Backups, portable setups and sharing the app](#backups-portable-setups-and-sharing-the-app)
- [Offline help and accessibility](#offline-help-and-accessibility)
- [Privacy, security and storage care](#privacy-security-and-storage-care)
- [Device and release verification](#device-and-release-verification)
- [Open-source foundations](#open-source-foundations)

## Device setup and everyday navigation

- **Android 11 and later.** Built for Android gaming handhelds, with layouts that adapt to the usable screen space.
- **Hardware-aware setup.** Detects displays and device capabilities and uses them to present relevant choices.
- **Single-screen and dual-screen operation.** Uses one shared library and settings across the launcher screens.
- **Screen identification and arrangement.** Number the screens, choose their roles, preview the arrangement and
  remember it for the device.
- **Optional Android Home app.** Choose GoldenAge Retro as the device's launcher through Android's Home-app chooser,
  or use it as an ordinary app.
- **Controller and touch navigation.** Browse with a controller, use touch, and enter text with Android's keyboard. On controller-equipped handhelds, GoldenAge hides Android's status and navigation bars edge-to-edge (swipe down to reveal them temporarily).
- **Tactile UI Haptics and Arcade Rumble.** Consistent 25-cue tactile feedback across D-pad navigation, button clicks, platform switching, game launches, favorites, Back/Cancel, errors, mechanical Typewriter keys, BBS Smartmodem relays/ringing, Time Machine brass dials/warp/newspaper page turns, and Slot Machine reels. Configure **UI Haptics** (`Off`, `Light`, `Medium`, `Strong`) and **Arcade Rumble** (`On`/`Off`) independently under **Settings › Theming and panels › Theming**; TVs and motorless devices fall back silently, and pending UI pulses cancel before emulator launch so emulator-controlled rumble stays untouched.
- **Contextual button hints.** See the controls that apply to the current page, selection or dialog.
- **Android apps page.** Browse installed launchable apps with their icons, open them, and reach Android's app
  management actions. The list responds to installations and removals.
- **Remembered place.** Return to the game, page or settings area you were using instead of starting over.
- **First scan from Library.** Choose internal storage, removable storage or both. Android opens its folder
  picker with a suggested location. Approve one game folder per drive for read access. GoldenAge starts
  scanning after the last approval and displays the results in Library. Canceling the second picker keeps
  the first folder without starting a scan. Use **Choose another folder** for manual setup in Game folders.
  Games and emulators are supplied separately.

## Game library and scanning

- **Choose your own folders.** Add game locations through Android's folder picker, including internal storage,
  removable storage and supported storage providers.
- **Several library roots.** Keep collections across multiple folders and devices without reorganizing the originals.
- **Folder checklists.** Include or exclude child folders and avoid scanning the same child twice when its parent
  already covers it.
- **Automatic platform grouping.** Organize recognized games by system while keeping regional variants, editions
  and multi-disc relationships identifiable.
- **Partitioned incremental rescans and single-platform rescan.** Reuse unchanged platform partitions automatically on full rescans, discover newly added platform folders dynamically, prune unpacked PS3/PSP/Wii U Loadiine asset trees and scraped media folders, and long-press any platform in the Library sidebar to run **Rescan this platform** without scanning the rest of the library.
- **Visible scan progress.** Show files and folders checked, the current folder and useful completion information.
- **Stop and continue.** Keep completed scan work and resume from the saved queue, or explicitly start a fresh scan.
- **Scan while using the launcher.** Continue browsing or playing while a user-started scan works in the background.
- **Storage-aware status.** Distinguish an unavailable drive, a lost folder permission and content that is actually
  missing. Reconnect or reselect a location while retaining the associated library choices.
- **Android TV and USB libraries.** Connect the drive first, then choose its game folder using the access Android
  offers on that device. The launcher and emulator each need a supported way to open the same game.
- **Consistent library counts.** Counts follow the selected folders, visible scope, filters and hidden-game choices.
- **Safe database reset.** Clear the launcher's games database through an explicit confirmation without deleting
  the source games.

## Game identification and system review

- **More than filename extensions.** Combine recognized system folders, file formats, content evidence and remembered
  choices to identify games.
- **Broad recognition table.** Recognize console, handheld, arcade, computer and engine-based collections, including
  regional system names such as Genesis / Mega Drive and Super Nintendo / Super Famicom.
- **Content-aware disc identification.** Inspect supported CHD, ISO, CUE/BIN and GDI structures and identifiers to
  distinguish systems that share an extension.
- **Offline canonical names.** Use a local name table and supported cartridge fingerprints or game-header IDs to
  improve identification, displayed names and artwork matching.
- **Needs review workflow.** Inspect uncertain games, choose a system and retain the correction.
- **Test before keeping a system choice.** Try a proposed system through the normal launch flow, then confirm the
  result when you return.
- **Custom platforms.** Create a platform using an Android app or a named RetroArch core and share its definition.
- **Non-game filtering.** Keep recognized BIOS, firmware, saves and support files out of the game-card collection.

The [system recognition table](docs/critical/PLATFORM-TABLE.md) lists platform names, folder aliases and formats.
Playable choices use the installed emulator and its supported launch route.

## Browsing, favorites and collections

- **List, grid and carousel views.** Choose a view per platform and keep those choices with the look.
- **Platform and sidebar organization.** Arrange console platforms and scrolling sidebar shortcuts (All platforms, Hidden, Random game, Collections, Discover, Android, Native Ports, PC & Steam) up, down, or to the top in the order you prefer.
- **Favorites.** Mark individual games or add a selected group in one operation.
- **Personal collections.** Organize games into collections without moving or copying the game files.
- **Hide and reveal.** Keep unwanted entries out of ordinary browsing while retaining the games themselves.
- **Sorting and alphabet navigation.** Change the current order and jump through the complete matching collection.
- **Temporary filters.** Narrow a view without turning a browsing filter into a permanent library change.
- **Bulk selection.** Work on selected entries or a captured set of matching results, with progress and recovery for
  unfinished work.
- **Provider-aware cards.** Bring supported local and connected-provider entries into the Library, preserving a
  game's artwork, metadata and personal choices across its available targets.
- **Random Game.** Spin the slot machine to choose from visible library games with an identified system and an
  enabled platform. The middle prize row shows the selected game's details. The upper and lower rows are
  decorative. The reels can spin before an emulator is configured.
- **Play and recovery from the reels.** Play uses the same checks as the Library. If Play confirms no usable
  emulator, core or launch route, the result stays visible and the platform is temporarily excluded from later
  spins. Its switch stays in Systems, where you can re-enable it after setup. A storage problem, unverified core
  access or an individual game failure leaves the platform eligible. You can view the game, spin again or open
  Help & Resources for setup guidance.

## Search and voice control

- **Typed library search.** Find a title or franchise such as NFL, or browse by category such as Football, Golf,
  Racing, RPG or Soccer. A genre search can find a game even when the genre never appears in its title.
  If a single typed category word such as **Kart** finds no games by genre, the Library checks for a strong
  title match on the same shelf. Type **Kart games** to search by genre only.
- **Verified offline genres.** Bundled, release-specific metadata can classify games in an existing library
  without a ROM rescan or a ScreenScraper account. Your own genre edits take precedence. An unresolved identity
  or genre remains Unknown. Football includes both American football and association football. Use **American
  Football** or **Soccer** for a narrower search. Typed search, voice search and Random Game use the same
  effective genre data.
- **Local search index and verified RAM cache.** The Library keeps a reusable index on the device (up to 50,000 games) alongside an Admission-verified in-memory search cache and lightweight title-only display-name loading. Where bundled genre evidence is used to classify a ROM, GoldenAge checks the relevant file before relying on that classification. Bulk actions use the identities behind the previewed result set.
- **Universal navigation search.** Find platforms, settings, pages and help as well as games.
- **Push-to-talk voice search.** Use Android's speech recognizer, including on-device recognition when available.
- **Natural commands.** Use phrases such as "find racing games," "open Settings" or "play" followed by a title.
- **System narrowing.** Add a system name to reduce ambiguous results.
- **Sound-alike matching.** Find useful nearby title matches without requiring exact spelling.
- **Numbered results.** Select by spoken number, button or touch, ask for more results, or cancel.
- **One launch path.** Voice selections use the same emulator choices and launch checks as an ordinary Play action.

## Discover game catalogs & Time Machine

- **Time Machine cockpit & Year in Review newspaper.** Spin brass month and year drums, warp to any gaming era, and browse period-accurate multi-page broadsheet newspapers (Front Page, Shopping, Music & Film, and paginated 12-card Game pages with Play, Library Favorite, Details, and Source Provenance).
- **Offline multi-source historical archive.** Bundles an offline read-only SQLite reference archive built reproducibly from Wikidata, Game Preservation Society (GACN), Japan Media Arts Database (MADB v1.2.22), GameDB, and MusicBrainz Core metadata with explicit date precision (`EXACT_DAY`, `EXACT_MONTH`, `YEAR_ONLY`) and provenance inspection.
- **Antique Brass Pocket Watch.** Launch directly from any Library game card into that title's verified release era and newspaper, honoring explicit ROM region tags without guessing foreign release dates.
- **Optional online Wikipedia enrichment.** Serialized, cached enrichment for annual gaming summaries and monthly history, Billboard, Box Office, and game release lists (toggleable to Offline Only anytime under **Discover › Settings**).
- **Classic Discover & on-demand platform catalogs.** Switch back to Classic Discover anytime under **Discover › Settings** to browse on-demand Wikidata platform lists with library matching, attributed review scores, filters, A–Z jump, catalog favorites, and fetch-date context — with no account required.

## Game details and personal metadata

- **Artwork-led game view.** See the game's title, system, picture and description together with its main actions.
- **Play and Play with.** Start the game or choose a different supported emulator or provider route.
- **Favorites and genres.** Change personal organization directly from the game view.
- **Hand-edited details.** Set a title, description and cover using your own local picture.
- **Personal edits take precedence.** Preserve chosen fields when rescanning or looking up new metadata.
- **Additional media and full-screen asset browsing.** View available logos, fan art, 3D boxes, screenshots, cartridge/disc images, video previews and manuals, and step directly between all available assets in full screen with on-screen `◀` / `▶` arrows, D-pad Left/Right or L1/R1 without leaving full screen.
- **Manual access.** Open an available game manual from the game's information.
- **Portable edits.** Carry hand-edited titles, descriptions and covers with the game-related data in a backup.
- **Launch reports.** Review the file, emulator version, format and BIOS checks, the handoff, and the recorded return
  information for a launch. Keep a report that you want to retain beyond the normal retention window.

## Emulators, launching and returning

- **Installed-emulator detection.** Offer recognized installed apps and the launch routes that apply to a game.
- **Per-game and per-system choices.** Press **Play** to use the one compatible emulator installed for a system.
  When GoldenAge finds several and you have no saved choice, it asks for a platform default. Use **Play with…**
  to choose a different emulator for one game.
- **Ask every time.** Keep the chooser available when you prefer to decide for each session.
- **Missing-app recovery.** Choose another route when a preferred emulator has been removed.
- **RetroArch core selection.** Use an installed core when GoldenAge can verify the route. If Android limits
  access to RetroArch's core information, GoldenAge reports that it cannot verify access. On compatible systems,
  a verified standalone emulator is another route.
- **Pre-launch checks.** Check the selected game, folder access, emulator, format and relevant requirements before
  sending a launch request.
- **Clear failure messages.** Report what the launch checks could establish and give a next action where one is
  available. The launch report distinguishes Android accepting a request from observed gameplay and return.
- **Return continuity.** Return directly to your library and keep your current filters and selection.
- **Switch games.** Press **Play** on another game. If an emulator resumes the previous game instead,
  save and exit through its menu, then press **Play** again. You can also resume a game through Android Recent apps.
- **Independent emulator setup.** Use the emulator's own configuration and save data alongside GoldenAge's launch
  preferences.

You supply the games, emulators, emulator cores and any required BIOS files. The launcher connects them through
the interfaces the installed applications provide.

## Two-screen experiences

Screen placement and controller focus are different. See [Screen arrangement and controller focus](docs/SCREENS.md), including the current shortcut limits and device-owned focus controls.

- **Remembered screen roles.** Keep the physical arrangement separate from the content selected for each screen.
- **Main and companion views.** Browse a shared Library while the companion shows details or supporting information.
  GoldenAge remembers the roles when reopened from either display on compatible devices.
- **Second-screen Command Center decks and game details.** Drive Library, BBS Modem, Apps, Manual, Settings, Random Game, Collections, Discover, and Broadcast controls from unified lower-screen Command Center decks, or put a selected game's information and actions on the companion display.
- **Companion panels.** Show now playing, recently played, clock, battery and game details.
- **Game wall.** Use an artwork-focused companion view.
- **Independent backgrounds.** Give Main and Second their own pictures or inherit a shared background.
- **Secondary-screen destinations.** Open supported launcher destinations and Android activities on the chosen
  secondary screen through the available Android display routes.
- **Help while you configure.** When both displays are usable, open a supported resource on the companion while
  keeping GoldenAge or the relevant setting visible on the main display.
- **Supported live swap actions.** Use an available emulator-native or public integration for the relevant
  game/companion placement, with per-game choices and contextual controls. A preference or overlay alone cannot
  move another app's game view; unsupported routes remain unavailable and never fake a swap by restarting.
- **Connection and arrangement recovery.** Adapt when a screen becomes unavailable while retaining the desired
  arrangement for its return.

## Graphics and controller guidance

- **Graphics inventory.** See the device GPU, relevant emulator information and imported graphics-package metadata.
- **Compatibility guidance.** Present device- and emulator-relevant choices and recovery steps. This release ships no
  pre-recorded compatibility results; guidance comes from what the device and your imported packages report.
- **Driver-package inspection.** Inspect package identity and compatibility information before choosing how to use it.
- **Guided emulator settings.** Open a supported destination or follow the emulator's documented setup steps.
- **Remembered graphics preferences.** Retain the selected global or game-specific choice and associated guidance.
- **Controls for this game.** Read emulator-specific control instructions from the game context.
- **Controller profiles.** With a compatible controller, use **Set up my device** or open **Settings**,
  **Emulators & Cores**, then **Manage**. Supported editions include RetroArch, Dolphin for GameCube,
  Cemu, Flycast and PPSSPP. Close the emulator and grant access to the folder GoldenAge identifies.
  **Apply controls** backs up existing controls before changing them. **Save extra profile** leaves active
  controls alone. To switch later, select **Activate extra profile**, review the change and choose **Back up
  and apply**. Reopen the emulator to test the buttons. Use **Restore original** in Manage if needed.
  In PPSSPP, check **Settings → System → Memory Stick folder** first. The shared folder must match that
  selection. If the emulator uses private storage, set up its controls there. Changing the Memory Stick
  folder also changes which saves are visible.
- **Button-mapping kits.** Export a mapping kit into GoldenAge's own folder for an explicit import into the
  emulator, when one is available for your emulator and device. This release bundles no kits.
- **Controller-aware interface.** Keep the launcher's navigation and button hints aligned with the active controller.
- **Bluetooth and audio access.** Reach Android's own connection and audio settings for headphones, speakers and
  controllers.

## Themes and personal customization

The bundled GoldenAge look is a complete theme using the same theme system as personal and imported looks.
Customize a few details or build a substantially different presentation while keeping the normal navigation.

| Area | What you can personalize |
| --- | --- |
| Overall look | Bundled looks, palette, accent colors, panel treatment, backdrop dimming and scanline styling |
| Text | Supported font families and weights, text sizes, colors and editable interface labels |
| Elements | Supported button, surface, text, border, corner, spacing and sizing properties |
| Screen backgrounds | Shared, Main-screen and Second-screen pictures |
| Library presentation | List, grid and carousel choices, including platform-specific selections |
| Game presentation | Local covers, logos, fan art, screenshots and cartridge/case overlays |
| App icons | Installed app icons, compatible icon packs and supported personal icon choices |
| Button style & haptics | Built-in Polished Neon-Gold metallic arcade button sprites (with optional local overrides in `<externalFilesDir>/platform-buttons/`) or Classic minimal text, plus independent UI Haptics (`Off`/`Light`/`Medium`/`Strong`), Arcade Rumble, and 120 ms tactile button motion. Button labels use scalable text with larger Android fonts, body above 18 sp or captions above 15 sp. |
| Motion and sound | Optional launch animations, cover/disc spin, local platform intro videos, background music and UI sounds |

- **Basic and detailed editing.** Start with straightforward controls and open more detail when you want it.
- **Per-element changes.** Adjust one supported element without replacing the rest of the theme.
- **Match all.** Apply a shared property across the supported elements in one edit.
- **Property inheritance.** Keep a custom property while taking the remaining properties from the selected theme.
- **Readable focus and text.** Apply the theme's readability and focus rules alongside personal choices.
- **Preview and trials.** Try an existing look, compare it with the current one, then Keep or Cancel.
- **Automatic saves and Undo.** Keep ordinary edits as you make them and undo completed changes one at a time.
- **Scoped reset.** Return a selected property or area to its theme default.
- **Optional named looks.** Name a copy for reuse without making a name necessary for ordinary editing.
- **Import and export.** Exchange supported looks or selected components with compatibility information and credits.
- **Original artwork preservation.** Work with managed copies while keeping source pictures and their attribution.

## Live theme editing from a computer

Open **Settings → Theming and panels → Theming → Computer theme editor** on the handheld, choose **Start computer editor**, and connect a browser on the same
network using the address and pairing information shown on the device. The browser workspace uses GoldenAge's
visual style and edits the device's own theme.

- **Large editing workspace.** Use a computer-sized work area with the live device views and the controls together.
- **Basic view.** Start with looks, backgrounds, colors, text and supported library layout choices.
- **Advanced controls.** Reveal the existing detailed element properties, inherited values and screen scopes.
- **Actual launcher previews.** View the available Main, Second or Both launcher surfaces, with an expanded view
  when you want a closer look.
- **Theming navigation.** Switch among supported controls, Library and game-details contexts to inspect the theme
  where it is used.
- **Live device changes.** See accepted changes through the handheld's normal GoldenAge renderer.
- **Automatic device saving.** Completed edits are stored on the handheld, with visible saving and saved status.
- **One-change Undo.** Reverse a completed edit without resetting the whole look.
- **Picture drop boxes.** Drag a compatible picture from the computer into a named target, or choose a file using
  the browser's file picker.
- **Restore previous picture.** Remove a replacement to restore the previous value for that target while retaining
  unrelated edits. Use theme default is a separate choice.
- **Shared and separate backgrounds.** Work on Both, Main or Second as the selected target.
- **Native theme controls.** Use the supported fonts, colors, element properties, labels, library views and icon-pack
  preference exposed by the handheld.
- **Try bundled looks.** Preview a bundled look with Keep and Cancel, or explicitly use a saved look.
- **Optional naming.** Create or update a named copy from the workspace.
- **Remembered PC work.** Keep nonsecret unfinished work in the browser and recover it when reconnecting at the same
  browser address.
- **Portable PC-work copy.** Download a workspace recovery file to carry unfinished work, including its supported
  pending picture, across an address change for the same verified handheld. Recover it as PC work and explicitly
  retry a pending device edit.
- **Conflict recovery.** Refresh the current device state and retain the PC draft when another edit changes the theme.
- **Explicit session control.** Stop the editor from the handheld and end the connected editing session.

The device keeps the active theme, so the saved look remains available when the computer disconnects. The
computer's device navigation is dedicated to inspecting and editing GoldenAge's appearance.

## Artwork, video previews and manuals

- **Local artwork first.** Use your existing pictures and media without an internet connection.
- **Existing frontend collections.** Read supported ES-DE-style artwork and metadata layouts without rewriting the
  original collection.
- **Free box art.** Use Libretro for supported console games and Steam Store for entries with a verified Steam
  identity. Both are account-free, and downloaded covers remain available offline. A bulk retry skips games that
  already have covers.
- **Separate ScreenScraper workflow.** Sign in under **Settings → ScreenScraper** to make its named lookup actions
  available. Free box art remains available when signed out. Other optional sources such as SteamGridDB, TheGamesDB
  and IGDB use the accounts and keys appropriate to the service.
- **Identity-aware matching.** Use supported names, regions, language preferences, fingerprints and game identifiers.
- **Fingerprint reuse.** Compute supported CRC32, MD5, SHA-1 and size information when needed and reuse it for
  unchanged files.
- **Choose between matches.** Review ambiguous results and choose the artwork or details that fit the game.
- **Source choice per game.** Keep the preferred result when several configured providers supply information.
- **Flat, 3D and cartridge/disc styles.** Choose an available cover style from the game's media.
- **Single-game or bulk lookup.** Look up one game, a platform or the broader selected collection.
- **Space planning.** Review an artwork size estimate, set a limit and remove downloaded art through the relevant
  storage controls.
- **Controlled download jobs.** See which provider is in use. Free box art distinguishes no match, covers already
  present, lookups that could not be completed and images that could not be saved. A provider outage or rate limit
  can interrupt a batch and leave work for retry. A filename and content conflict holds the affected lookup for
  review.
- **Provider-limit awareness.** Honor service cooldowns and account request limits and expose useful usage status.
- **Custom art sources.** Configure a supported data-only source and test it against one game before wider use.
- **Optional video and manuals.** Enable their downloads and use locally retained media within the selected budgets.

## PC gaming and streaming-app integration

- **PC and Steam area.** Bring PC-related entries and installed streaming-app shortcuts into the launcher.
- **Personal Steam library.** Read an owned-games list using your Steam ID and personal Steam Web API key.
- **Sunshine host connection.** Pair with a configured Sunshine PC and discover its advertised applications.
- **Moonlight shortcuts.** Keep and launch a shortcut supplied by Moonlight for the configured host or application.
- **GameNative routes.** Use the installed app's supported game-specific route.
- **Winlator and GameHub integration.** Use the installed version's available route and supplied launch information.
- **Steam Link and Xbox access.** Open the installed app through its supported launcher interface.
- **Remembered provider choices.** Choose the available target for a game and retain the preferred choice.

## Network libraries and local game copies

- **Network shares.** Add and browse supported SMB shares from the handheld or the paired computer tools.
- **Encrypted SMB connection.** Use the built-in SMB 3.1.1 route with protected account storage.
- **Android storage providers.** Add network locations exposed through Android's ordinary folder picker.
- **Multiple sources.** Keep games across several folders or shares and retain their source identities.
- **Play from a share.** The share must be reachable and the emulator must accept the file from that location.
  For an emulator that requires a local file, provide the game in a folder on the device.
- **Find an earlier copy.** Open **Settings › App maintenance › Storage › Copies of network games** to see the
  volumes and paths recorded by an earlier build. This release shows this list read-only. A recorded path can still
  appear after a file has moved.

## File Transfer and computer tools

Open **Settings → Tools and transfer → File Transfer → Start receiving** to make the device's receiving page
available on the local network. Connect from a computer browser using the device's displayed address and pairing
information.

- **Encrypted browser transfer.** Send files over a paired HTTPS connection on your local network.
- **App-owned receiving folder.** Receive new files under `Download/Goldenage/Received`, with uploaded subfolders
  beneath that location.
- **Files and folder batches.** Queue a collection from the computer with bounded, streamed transfer handling.
- **Large-file support.** Use 64-bit offsets and streamed writes for files larger than 4 GiB.
- **Progress and controls.** Follow transfer progress, stop a session, retry unfinished work and resume eligible
  partial files.
- **Recovery checks.** Verify retained data and source identity before continuing an interrupted upload.
- **Conflict handling.** Preserve existing destination content and show the result of a conflicting transfer.
- **Storage feedback.** Show destination capacity and useful recovery steps when space is insufficient.
- **Browser library management.** Edit displayed titles, favorites and hidden status within the paired receiving
  session.
- **Account entry from the PC.** Paste supported artwork-service, ScreenScraper, RetroAchievements and streaming
  credentials into the paired page for storage in the handheld's protected vault.
- **Network-share setup.** Enter supported share connection details from the computer.
- **Explicit receiving mode.** Start and stop reception on the handheld; remembered preferences do not reopen a
  receiving session after an app restart.

## Play history, panels and achievements

- **Most played first.** With play history on, opening **All platforms** puts games with the most recorded
  active time first. Ties and unplayed games stay alphabetical. Platform lists and letter jumps keep their A-Z order.
- **Local play history.** Keep a history of observed game sessions and return information.
- **My most played.** Review recorded playtime by the available periods.
- **Conservative time accounting.** Distinguish measured play intervals from interruptions or uncertain endings.
- **Privacy controls.** Turn history off or clear the selected history scope.
- **Continue playing and Recently added.** Surface useful entries in optional launcher panels.
- **Clock and battery.** Keep everyday device information within the themed interface.
- **RetroAchievements.** View read-only progress using your own username and web API key, from game details or the
  available panel.
- **Optional presentation.** Choose which panels are visible and keep their appearance within the active theme.

## Recording and live streaming

- **Local recording.** Start a recording with Android's screen-capture consent and publish the completed clip.
- **Frame-rate choice.** Select a supported capture rate for the device and encoder. That setting is not a promise
  of matching game frame rate, universal 60 fps or zero stutter; scene and device measurements retain their limits.
- **Game-audio capture.** Include eligible application audio through Android's playback-capture permission and policy.
- **Screen scope.** Record the game display through Android's granted capture scope.
- **Recording controls.** Start and stop from the available quick actions, assign a shortcut or use the movable
  lower-screen capture control.
- **Recordings library.** Review finalized clips and share them through Android's standard Share action.
- **Stream-key setup.** Configure YouTube, Twitch, Kick, Facebook or a custom RTMPS destination with your own keys
  and the service's account permissions.
- **Several destinations.** Send one encoded stream to the selected services together, with status for each one.
- **Secure transport.** Publish through RTMPS with TLS.
- **PC key entry.** Paste a stream key through the paired computer page instead of typing it on the handheld.
- **Independent destination status.** See when a destination connects, stops, fails or refuses a stream.

## Private BBS and sharing with friends

- **Your own bulletin board.** Turn on a private BBS on the device and choose its name.
- **Friend connections.** Connect through BBS numbers and approve the friend's verified identity.
- **SYSOP controls.** Manage the board, allowed friends, permissions and published content.
- **Connection limits.** Choose the allowed friend count and disconnect a selected friend when needed.
- **Pause, revoke and block.** Manage trust without changing unrelated friends or board content.
- **Chat and message boards.** Exchange bounded text messages and keep board conversations.
- **File areas.** Publish selected files and choose where approved friends may upload. See the [BBS file guide](docs/BBS.md).
- **Receiving folders.** Choose compatible app-owned or explicitly authorized shared storage inside GoldenAge before a call. The chooser offers receiving locations for both direct and relay transfers. App-owned files are removed on uninstall; shared storage files remain.
- **Classic CRT terminal cabinet.** Double-line CRT bezel, uniform side navigation rail (or compact Menu on narrow displays), unified Modem power bar, aligned `[1]–[7]` quick-action grid, and live dual-screen Modem Command Deck. Management tasks have separate screens, and saved contacts scroll with the dial form.
- **Transfer feedback.** Sending and downloading use progress bars, short confirmed-success notices and concise failures. Detailed connection and resume guidance is in the Manual.
- **Encrypted connections and files.** Protect friend traffic, including encrypted file delivery through the available
  direct or relay route.
- **Voice mail and greeting.** Leave and play voice messages with a personal greeting.
- **Retro presentation.** Use the themed terminal, optional dial-up sounds and BBS call presentation.
- **In-game notices.** Receive restrained friend-arrival or missed-call notifications.
- **Share looks.** Exchange supported theme packages with friends.
- **Share the app.** Send GoldenAge's installed package through the supported BBS sharing flow.
- **Explicit on/off lifecycle.** Show the active service with a notification. A new app start leaves the BBS off unless Keep my BBS on was selected.
- **App Abuse Hotline.** Discover the built-in retro answering-machine experience through the BBS dialing flow.

## Automatic saving, Undo and recovery

- **Save as you work.** Ordinary settings and appearance edits persist automatically.
- **Visible write status.** Distinguish a pending edit, a completed save and a failed write with a useful retry.
- **One-change Undo.** Reverse supported completed edits while preserving unrelated work.
- **Optional reusable names.** Keep named looks and setups alongside the current working state.
- **Preview before commitment.** Keep explicit trials separate from ordinary saved edits.
- **Interrupted-work recovery.** Recover eligible drafts and operations after interruption or process restart.
- **Shared-screen state.** Coordinate changes from both launcher screens through the same durable owners.
- **Conflict protection.** Prevent an old retry or stale edit from silently overwriting newer work.
- **Startup safety net.** Offer a recovery path through reduced startup modes and known-good state, with access to
  Android settings, App info and Home-app selection when needed.

## Backups, portable setups and sharing the app

- **Portable backup file.** Export supported library choices, favorites, collections, looks, settings and edited game
  details into a versioned backup.
- **Restore preview.** Inspect the supported sections, compatibility information and counts before restoration.
- **Automatic before-restore backup.** Keep the pre-restore state as a separate recovery file.
- **Additive restore.** Restore supported values while preserving the existing favorites, hidden games and collections.
- **Folder remapping.** Reconnect a portable setup to the game locations on another device.
- **Device adaptation.** Adapt the setup to the receiving device's available screens and capabilities.
- **Scoped sharing.** Exchange an appearance, selected components or a broader setup according to the chosen scope.
- **Credits and dependencies.** Carry the relevant attribution and identify external theme dependencies.
- **Offline app sharing.** Share the installed GoldenAge APK through Android's Share sheet, including the available
  Quick Share, Bluetooth or Files destinations.
- **Nearby installation page.** Offer the installed APK over local Wi-Fi using a QR code and six-digit code, with a
  hotspot route when ordinary Wi-Fi is unavailable.
- **Android-controlled installation.** Let the receiving Android device confirm and install the shared package.

## Offline help and accessibility

- **Bundled Instructions.** Read setup, library, Random Game, controllers, screen arrangement, theming, transfer,
  backup and troubleshooting help inside the app.
- **Offline help search.** Search topic text and task-oriented phrases without opening a website.
- **Help & Resources.** Search a bundled catalog of selected device guides (`Retro / Android Handhelds` and `Phone & TV guides`), emulator documentation, videos and
  other resources presented as self-contained brushed-gold cards with clear Reading vs Actions separation and centered dual-screen header search. Browse the catalog offline and open external content through the available browser, video
  app or PDF viewer. Internet access may be required for the content.
- **Companion resource viewing.** When the display and viewer support it, open web guides, videos or PDFs on the
  smaller display while using the main screen. If the companion becomes unavailable, use **Open resource** on
  the visible display. Closing the viewer returns to the selected resource and reading position.
- **Open in YouTube to cast.** Open a supported video in YouTube and use its Cast button to choose a compatible TV or
  streamer. YouTube provides receiver discovery, playback, status and disconnect controls. GoldenAge keeps your
  place in Help & Resources for when you return.
- **Manual and Settings workspace.** Read a help topic beside the relevant setting with independent navigation.
- **Go to setting.** Move from a topic to its supported destination and return to the reading position.
- **Follow settings.** Let the manual follow the area being configured or pause that behavior to keep an article open.
- **Reading continuity.** Preserve topic, position and navigation history.
- **Text scaling and readable focus.** Use the app's text and accessibility controls with the current theme.
- **Assistive labels.** Keep meaningful action descriptions alongside personalized visible labels and icons.
- **Reduced motion.** Reduce supported animations, including the random-game presentation.
- **Touch-only and controller operation.** Reach the normal launcher actions with the input method that suits you.
- **English interface and help.** Use the bundled English UI and manual, with locale-aware number formatting and
  supported Unicode text entry.

## Privacy, security and storage care

- **No GoldenAge account.** Use the local launcher without registration, analytics or advertising.
- **Optional services.** Connect artwork providers, achievements, streaming and friends when you choose to use them.
- **Protected credentials.** Store supported service accounts and keys in the device's protected credential vault.
- **Scoped permissions.** Choose the folders and Android permissions appropriate to the task.
- **Authenticated local sessions.** Pair a computer or peer before granting its supported session capabilities.
- **Explicit network controls.** Keep File Transfer, computer editing and BBS operation under visible start/stop control.
- **Signed update verification.** Enabled availability notices check the configured feed on launch and hourly while GoldenAge is active. The small red notice below Settings can be dismissed for one build or disabled; manual checks remain available. Downloads require your choice, and installed updates must pass integrity, package, build and signer checks plus Android confirmation.
- **Storage breakdown.** Open **Settings › App maintenance › Storage** to see downloaded art and game details
  together, plus separate totals for library data, downloaded videos and manuals, game fingerprints and temporary
  files. Separate rows show box art, screenshots/logos/other images, and game details/other downloaded files.
- **Managed cleanup.** Storage offers controls for downloaded videos and manuals, fingerprints and temporary
  files. The network game copies view lists copies recorded by earlier builds.
- **Recovery-aware retention.** Protect assets still referenced by the current look, named copies or recovery state.
- **Personal-content preservation.** Keep source games, BIOS files, saves and emulator configuration separate from
  disposable launcher data.

## Device and release verification

Signed build 38 was verified on physical handheld hardware (Retroid Pocket Flip 2, Retroid Pocket 5, and AYN Thor, Android 13) alongside full host JVM, lint, and strict SBOM/manifest checks. The [current qualification](docs/releases/build38.md#qualification) gives the exact scope. The consolidated emulator list retains earlier verified results without implying every edition was retested on this APK.

## Open-source foundations

- **Free software.** The launcher is licensed under Apache License 2.0; the Private BBS modules use MPL 2.0, with
  bundled-font and third-party notices supplied separately.
- **Documented architecture.** Maintain defined boundaries for library, persistence, themes, launch adapters,
  connectivity and optional services.
- **Portable, data-driven customization.** Use versioned theme and setup formats rather than executable theme plugins.
- **Contributor documentation.** Build instructions, contribution guidance and security-reporting routes are included
  with the source.

For step-by-step use, open the in-app Manual. For how the app is built, see [the architecture](ARCHITECTURE.md),
[the design rules](docs/DESIGN-RULES.md), [building from source](docs/BUILDING.md) and [privacy](docs/PRIVACY.md).
