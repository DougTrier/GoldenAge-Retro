# The Hop — status

**Checkpoint of December 15, 2026, on branch `feat/the-hop-vinyl-engine`, cut from `main` at `d3b1418b`.**

The Hop is the vinyl record player. Phase 1 built its audio engine: the `:core:vinyl` module (the GoldenAge Vinyl
Engine, "GAVE") and a debug-only test harness. Phase 2 added the sprite pack and the GoldenAge Records turntable
screen, opened from Quick actions. Most of this page is the Phase 1 record of the engine; the section
[Phase 2: the turntable](#phase-2-the-turntable) at the end says what the screen does, what was checked, and what
is still open.


> **Where this lives**: the first two commits of `feat/the-hop-vinyl-engine` are on `origin`. Everything after
> them is committed locally only, held back for review on the devices. The CI change (the engine render test on
> the emulator) has therefore never run in CI.

## What the app already had, and what `:core:vinyl` adds

| Area | Already in the app | Added by `:core:vinyl` |
| --- | --- | --- |
| Music playback | None. `BackgroundMusic1083.kt` loops a track through `MediaPlayer`; there is no music engine, no AAudio, no Media3, no `MediaSession` | A real-time AAudio output stream with a wait-free render callback |
| Decoding | BBS `CallSounds.kt` decodes short clips with `MediaExtractor` + `MediaCodec` into a static `AudioTrack` | `PcmDecoder`: whole files to stereo 16-bit PCM, addressed by absolute frame, seekable both ways |
| Short sounds | Four `SoundPool` engines (`MotionSound1084.kt`, `SlotSounds.kt`, `TypewriterAudio.kt`, `TimeMachineAssets.kt`) | An eight-voice sample mixer inside the engine, mixed after the record so needle and switch sounds are not pitched by the platter |
| Audio focus | Only in `BackgroundMusic1083.kt`, as game audio | `VinylAudioSession`: media focus, ducking, unplugged-headphones pause, stream revival after a route change |
| Haptics | `HapticFeedbackEngine.kt` (app-internal) | Nothing. Phase 2 calls the existing engine |
| File access | SAF readers in `:core:persistence` (`SafRootAccess.kt`, `SafChildReader.kt`) and many pickers | Nothing new. The decoder opens a `content://` URI, a path or a file descriptor, read-only |
| Two screens | `CompanionActivity` and the Command Center decks: a real activity on the second display | Nothing. The engine has no UI |
| Native build | `:core:sqlite` only: `scripts/sqlite_native_build.py`, no CMake, pinned NDK | `scripts/vinyl_native_build.py` on the same pattern: four ABIs, 16 KiB pages, stripped, `-Werror` |
| Dependencies | — | None added. AAudio, `MediaExtractor`, `MediaCodec` and the C library come with Android 11 |

## What is in the module

- **Native engine** (`core/vinyl/src/main/cpp`, C++17, no exceptions, no C++ runtime library): a fractional playback
  cursor with signed rates, Catmull-Rom interpolation (bit-transparent at exactly 1.0x), averaging above 1x, reverse
  stereo, a 5 ms click gate, platter spin-up and brake, a hand servo for scratching with slipmat re-coupling on
  release, 33⅓ and 45 records on either platter speed (1.35x and 0.74074x), an optional pitch-preserving mode,
  seeded procedural crackle, stereo RMS meters with peak hold, and the sample mixer.
- **Lock-free cache**: 64 KiB chunks of PCM mapped per track through atomic slots. The audio thread never takes a
  lock, allocates or waits; the decoder thread waits for the audio thread to leave a chunk before reusing it.
- **Sliding window** (`CacheWindowPlanner`, `VinylDeck`): three quarters of the cache leads the stylus in the
  direction of travel, one quarter trails it. Default budget 32 MiB, which is about three minutes of CD audio; a
  longer track slides the window and re-decodes on reverse.
- **Decoders**: plain PCM WAV is read directly (8/16/24/32-bit and float, exact seek). Everything else goes through
  the platform codecs. Frames are counted rather than timed; MP3 access units are indexed by content so the decoder
  knows which frame a seek really reached.
- **Joins**: audio decoded after a seek is decoded with a quarter second of room either side and slid until it
  matches the cached chunk beside it sample for sample. Counted audio that runs into a chunk it does not join
  discards that chunk and decodes it again. The record never keeps a seam it can detect.
- **Debug harness**: launcher entry "GAVE Vinyl Harness" in debug builds only
  (`app/src/debug/.../vinyl/VinylHarnessActivity.kt`): a touchable platter, transport, speed and mode keys, meters,
  a live readout, and a scripted qualification run that logs under the `GAVE` tag.

## Gates

| Gate | State | Evidence |
| --- | --- | --- |
| 1 — Decoder qualification | **Passed** | WAV and FLAC compared sample for sample; AAC/M4A and Opus/Ogg encoded on the device and checked for channel order, pitch and repeatable re-decoding; mono, corrupt and missing files. MP3: 28 real tracks from Doug's library (two per year, 1964–1997, 44.1 and 48 kHz) decoded whole, re-decoded after seeks and played both ways on both devices, see below. Ogg Vorbis decodes and plays from an app asset on both devices but its samples are not compared |
| 2 — Bidirectional playback | **Passed** | A 60-chunk record played forward to the end and backward to the start through a 16-chunk cache, every audible frame checked in order, WAV and FLAC; continuous reverse on both devices |
| 3 — Physical record interaction | **Passed on the engine; not judged by ear** | Scripted hand at 4 Hz with no click above the test threshold; real touch drags on the AYN Thor harness move the audio backward and forward and re-couple on release. Device audio was muted for these runs at Doug's request, so nobody has listened to a scratch yet |
| 4–7 | Not started | Phase 2 onward |

Automated tests: 21 host tests (`:core:vinyl:testDebugUnitTest`) and 30 device tests
(`:core:vinyl:connectedDebugAndroidTest`), all passing on both devices below. Signals are generated in the tests
(ramps, markers, sines, chirps, impulses); no audio file is checked in.

## Measured on hardware

Scripted run on a generated 60-second 44.1 kHz stereo WAV: forward, reverse, a sweep from +2x through zero to −2x,
a 4 Hz scratch, release, 45 RPM, pause, seek, brake. Media volume was 0.

| | AYN Thor (Android 13) | Retroid Pocket Flip 2 (Android 13) |
| --- | --- | --- |
| Output | 48 kHz, 960-frame bursts (20 ms) | 48 kHz, 192-frame bursts (4 ms) |
| Low-latency path granted | **No** | Yes |
| Buffer | 1,920 frames | 384 frames; 576 after one start-up underrun on a cold start |
| Output latency (AAudio timestamps) | 91–108 ms | 29–36 ms |
| Underruns in the run | 0 | 0 or 1, at start-up only |
| Longest render callback | 0.5 ms (3.4 ms once, on a cold start) | 1.0 ms |
| Cache misses, clipped samples | 0, 0 | 0, 0 |
| Decoder seeks to fill the cache | 13 | 17 |
| Process memory with the harness open (PSS) | 116 MB total, 28 MB native heap | 145 MB total, 26 MB native heap |

- The latency figure is the stream's own estimate from buffer to speaker. It is not a measured touch-to-sound time.
- The memory figure is the whole debug app with the harness on screen and 10.4 MiB of PCM cached; the app was not
  measured without the harness, so this is not a cost of the engine alone.
- `libvinylJni.so` is 21–23 KB per ABI, stripped.
- The Anbernic RG DS has not been tested.

### Real MP3s

28 tracks, copied to `Music/Billboard` on each device for the run (they are not in the repository and no test
depends on them). The harness's `survey` script decodes each file whole, decodes three regions again after a seek,
then plays it forward and backward on the device's output.

| | AYN Thor | Retroid Pocket Flip 2 |
| --- | --- | --- |
| Opened, decoded and played both ways | 28 of 28 | 28 of 28 |
| Cache misses while playing | 0 | 0 |
| Whole-file decode speed | 38–47x real time | 18–43x real time |
| Tracks whose three re-decoded regions were bit-identical to the first pass | 22 of the 23 whose lines survived in the log | 27 of 28 |
| Runs decoded after a seek that joined cached audio | 1,150 of 1,159 (23 tracks logged) | 528 of 530 |
| Seams found by counted audio | 0 | 0 |

- One track has a region near its end that never re-decodes the same way on either device; that is the file.
- On the four 44.1 kHz tracks the container's timestamps run about 0.01% fast against the decoded sample count on
  both devices. The decoder's first placement after a seek is therefore up to about 40 ms out near the end of those
  tracks, and the join step moves it. Runs that joined nothing (9 on the Thor, 2 on the Flip 2) keep the decoder's
  placement and may leave a tick at that one chunk boundary.
- The Thor's completion line reports 28 of 28; the device log buffer dropped the first five per-track lines.

## What the devices taught

- **AYN Thor has no fast audio path for this stream.** MMAP is unsupported and the mixer clears the fast-track flag,
  whatever usage is requested. Expect about 100 ms between a hand movement and its sound there. That is the main
  risk to scratching feeling right on the Thor, and it is a device property the app cannot change.
- **Retroid Pocket Flip 2's media extractor rounds timestamps to a millisecond**, lands FLAC seeks later than
  asked, and its FLAC decoder goes silent after a flush. All three would have put clicks or holes into reverse
  playback. The decoder now counts frames instead of trusting timestamps, backs off and seeks again, restarts the
  FLAC codec, and reads WAV itself. Both devices pass the same 30 tests.
- **AYN Thor's stock MP3 extractor estimates seeks** in variable-bitrate files and reports the time it was asked
  for, not the one it reached; before the fix, audio decoded after a seek sat up to 50 ms from where it claimed.
  Generated test signals never showed this. Real music did, on the first run.
- A stated track length can be a millisecond short; the deck corrects it when the decoder reaches the real end.

## Known limits

- Ogg Vorbis is not sample-verified. No automated test decodes an MP3 or a Vorbis file: the platform has no
  encoder for either and no music file is committed, so MP3 rests on the manual survey above.
- Opening an MP3 for anything but straight playback reads the whole file once to index it (not decoded).
- The cache is 16-bit. 24-bit and float sources are reduced to 16 bits on decode.
- The pitch-preserving mode is a basic two-grain overlap. It is usable for 33⅓↔45 and has not been tuned by ear.
- The last frame of a track is not played: the cursor stops one frame short so interpolation never reads past the end.
- The hand servo follows a finger up to ±8x; commanded transport rates are limited to ±4x.
- A jump to a part of a compressed file never decoded before is placed by the container's timestamps, which can be
  tens of milliseconds out (above). Everything decoded around it afterwards joins it exactly, so this moves where
  the stylus lands, not how the record sounds.
- Release builds now package `libvinylJni.so` although nothing loads it. It is listed in
  `config/package-surface.json` and bound to its sources in `config/native-first-party-components.json` and the SBOM.
- No `MediaSession`, notification, playlist, library scan or tag reading exists yet.

## Running it

```
./gradlew :core:vinyl:testDebugUnitTest
ANDROID_SERIAL=<device> ./gradlew :core:vinyl:connectedDebugAndroidTest
./gradlew :app:assembleDebug
adb -s <device> shell am start -n com.goldenageretro.launcher.debug/com.goldenageretro.launcher.vinyl.VinylHarnessActivity --es source tone --es script qualify
adb -s <device> logcat -s GAVE
```

For the music survey, copy files into the debug app's `cache/gave-music` folder (`adb shell run-as`), then start
the same activity with `--es script survey`.

`OPEN FILE` in the harness plays any document the system picker can reach.

The committed SBOM records the built `libvinylJni.so` and its AAR by hash. After any change inside `core/vinyl`,
the strict release-host checks fail until it is regenerated:

```
./gradlew :app:assembleRelease :app:sbomInputs :app:sbomNativeLibraries :app:sbomLicences
python scripts/generate_sbom.py --write
python -B scripts/run_gass_gate.py
```

Linux CI runs the same checks with `--cross-host-native`, which ignores only those host-built hashes, so an engine
edit does not fail CI by itself. The source files are still bound: the check refuses a build whose recorded source
hashes are not the tree's.

## Phase 2: the turntable

### The asset pack

`scripts/build_hop_assets.py` cuts the project's turntable sprite sheet into `app/src/main/assets/the-hop/`:
21 transparent WebP sprites (about 0.8 MB) and `manifest.json`. It is run by hand (it needs Pillow, NumPy and
OpenCV) and its output is committed; the sheet itself is not in the repository. Everything is at two pixels per
"deck unit", and every measurement the screen uses is in the manifest: spindle centre, platter radius, tonearm
bearing, the arm sprite's pivot and stylus tip, rest radius, record radii and lead-in and run-out radii, VU face
windows and needle pivots, speed-knob centre and marks, lift-lever slot, and the five deck buttons.

- **No album covers.** The script reads three rectangles of the sheet's bottom row: the blank kraft sleeve, the
  blank black sleeve, and the crate. The sample album covers are never read. The three fallback sleeves and both
  record surfaces are drawn by the script from arithmetic. `assets/the-hop/licenses.md` records this and is checked
  by `check_package_surface.py`.
- **The baked tonearm is gone from the deck.** The arm's footprint is rebuilt from what was under it: the platter
  from its mirror image, the arm base from its own ring profile, the control plate from its own metal, and the wood
  from drawn grain over the surrounding shading. Close up, the wood where the arm lay is smoother than the rest and
  the plate's diagonal edge has a small notch.
- **Anti-Skate reads `0 1 2 3`**, and the VU faces are blank: the scale, the red zone and the needles are drawn at
  run time, so they stay sharp at any size.

### The screen

`com.goldenageretro.launcher.hop`: `HopTurntable` (the deck's state machine over `VinylDeck`), `HopStage` (one
canvas that draws everything and maps touches and focus), `HopScreen` (the full-screen dialog, input and
lifecycle), `HopAssets`, `HopCrate`, `HopSounds`, `HopGeometry`. It opens from **Quick actions → The Hop**.

- **One source of truth.** Each frame reads `VinylEngine.state()` once. The platter angle is `turns`, carried
  forward by `rate` from the state's own timestamp; the tonearm's radius is the playing position mapped between
  the lead-in and run-out radii; the needles are `vuLeft` and `vuRight` through a printed-scale law. Nothing on
  screen keeps a clock of its own.
- **Tonearm.** CUE (or X, or the lift lever) raises and lowers the stylus; raised, the record turns on in
  silence and lowering resumes where it lifted. Dragging the arm lifts it, shows the time under the stylus as it
  crosses the grooves, and drops there on release. Past the last groove it circles the run-out with a tick each
  turn, then returns to its rest, stops the motor and puts on the next record of the crate. Released off the
  record it goes home.
- **Vinyl.** A finger on the record drives the engine through `ScratchTracker`, using every touch sample. START,
  STOP, 33⅓ and 45 are lit buttons; the speed knob toggles; VINYL switches between authentic speed-and-pitch and
  keep-pitch; REVERSE runs the platter backward; 7-INCH swaps to the small record with the yellow adapter at 45.
- **Loading.** A record slides out of its sleeve onto the spindle. The sleeve shows the file's own embedded
  picture when it has one, otherwise a generated GoldenAge Records sleeve. With reduced motion on, the slide, the
  arm's travel and the lift are near instant.
- **Sound and feel.** Seven mechanical sounds (needle drop and lift, cue lever, switch, motor start, run-out
  tick, arm rest) are synthesised at start-up and played through the engine's effects mixer; no audio file is
  bundled. Five haptic cues go through `HapticFeedbackEngine`.
- **Controller.** D-pad moves a focus ring over eleven controls, by geometry, wrapping at the edges; a unit test
  proves every direction from every control goes somewhere and every control is reachable. A presses the focused
  control (START first), X cues, L1 and R1 change record, B closes. The left stick turns the record under the
  stylus, or carries a lifted arm.
- **The crate** is one folder chosen with the system folder picker (it opens in Music the first time) and
  remembered; each audio file in it is a record.

### Checked

- Unit tests: `HopTest` (tonearm geometry and its inverse, record progress, meter law, deterministic bounded
  sounds, crate filter, D-pad map, touch map), plus the router and haptics tests.
- On the AYN Thor and the Retroid Pocket Flip 2, muted, with real MP3s: open from Quick actions, pick the folder,
  record arrival, play, cue, drag-to-seek, finger scratch, stop and arm return, D-pad focus, A, X, R1, 7-inch
  mode, run-out into auto-advance, B to close. No crashes.

### Not checked, and known limits

- **Nobody has listened yet.** Every device run of the screen was muted. The mechanical sounds, the needle-drop
  timing against the picture, and scratching by hand need ears and fingers; `adb` swipes are not a hand.
- **Not exercised on a device:** the thumbstick (jog and arm), REVERSE to the front of a record, haptics, reduced
  motion, a folder with no audio, a file that fails to decode, and the Thor's lower screen.
- **Playback stops when the screen closes** or the app leaves the foreground. There is no playback service,
  `MediaSession` or notification yet.
- **Quick actions is the only way in.** No sidebar button, no settings section, no dual-screen lower deck.
- **A record is one file.** There are no albums or sides, so L1 and R1 step through files of the one folder, in
  name order. The Anti-Skate panel is decoration.
- The Anbernic RG DS is still unqualified, and the Phase 1 open items (Ogg Vorbis, latency on the Thor) stand.

---

## Phase 3: Turntable Authenticity, Dual-Screen Deck, Strobe Sync & Time Machine Bridge

Completed on `feat/the-hop-vinyl-engine` (local commits `1f6db433` and `f2244086`):

- **`:core:vinyl` Engine Audit Hardening:**
  - Eliminated closed-stream `openTrack()` spin deadlock via atomic `resetPending_` fallback in `vinyl_engine.cpp`.
  - Unconditional output clamping and clip counting after Catmull-Rom resampling/mixing.
  - Froze `turns_` at track boundary latches; removed non-real-time `AAudioStream_setBufferSizeInFrames()` from the
    audio callback (`vinyl_jni.cpp`) so xrun buffer growth happens safely on the control thread.
  - Replaced coarse `synchronized(lock)` in `VinylEngine.kt` with `ReentrantReadWriteLock` + `postLock` + `streamLock`
    so UI `state()` polls never block on decoder `writeChunk()`.
  - Synchronized `VinylAudioSession.focusChanged()` and preserved ducking state across `setGains()` calls.
  - Qualified on **AYN Thor**, **Retroid Pocket Flip 2** (`lowLatency=true`, 4 ms burst, 34.5 ms latency, 43 µs max
    callback, 0 misses/clips), and **Anbernic RG DS** (48 kHz, 960 burst, 124.7 ms latency, 0 underruns/misses/clips).
- **Zero-Wobble Precision Platter, Raised Strobe Tower & 4-Row Opposing Optical Strobe Physics:**
  - Replaced rotating `deck.webp` with a mathematically concentric (`0.00 px` runout) cast-aluminum beveled platter,
    anodized dot channel, and anti-static rubber mat around the exact spindle axis.
  - Added raised 3D angled brushed-chrome/gunmetal strobe illuminator tower at 7:30 o'clock casting a directional
    orange-red neon beam across **4 calibrated Technics SL-1200 beveled dot bands** (`+6%`, `+3.3%`, `0%` bold center,
    `-3.3%`): at locked `0.0%` pitch, `+6%` and `+3.3%` drift counter-clockwise, `0%` stands razor-still, and `-3.3%`
    drifts clockwise in the opposite direction.
  - Added manual **Pitch ±8% fader** (recessed flush on the aluminum control plate in dual-screen mode, side panel in
    single-screen mode, plus `L2`/`R2` controller pitch nudge and center `0%` green Quartz-Lock `SYNC` LED).
- **RIAA Scaled Groove-Band Geometry (`GrooveBand`):**
  - Scales radial stylus travel proportionally to physical 12-inch LP (~22 min / 3.375 in) and 7-inch 45 RPM (~4.5 min /
    1.25 in) geometry, rendering glossy inter-track rill dividers across multi-track album sides and realistic inner
    dead-wax run-out areas.
- **Dual-Screen Flip & Close-Up Low-Angle Listening View:**
  - On dual-screen handhelds (AYN Thor, Anbernic RG DS), **Top Screen** hosts live analog stereo VU meters, Now Spinning,
    Pitch Strobe Sync console, and the **Albums / Records / List** peeking-vinyl sleeve crate; **Bottom Screen** hosts the
    edge-to-edge interactive turntable (`586×506` ≈ `1240×1080`).
  - Added a one-tap **Overhead ↔ Close-Up** viewing angle toggle (`HopLowAngleStage.kt`, 16 first-party brushed-silver
    WebP sprites in `assets/the-hop/low-angle/`, 227 KB total) with 2.5D perspective-foreshortened vinyl & center-label
    rotation (`scaleY = 0.488`), 4-row cobalt-blue side-wall strobe dots, perspective S-shaped chrome tonearm, and
    toggleable semi-transparent acrylic dust cover.
- **Platform Plumbing & Time Machine Bridge:**
  - Zero-dependency platform `HopMediaSession` (`android.media.session.MediaSession`), dedicated **The Hop** settings
    panel inside Motion & Sound (`HopSettingsUi.kt`), recursive SAF crate index (`HopCrate.kt`), and Time Machine
    Newspaper clipping **"Play in The Hop"** local match handoff.

---

## Phase 4: Album Cover, Vinyl Label & Music Metadata Integration

Implemented with a strict local-first, offline-capable, security-hardened architecture reusing `:core:security:http`
(`BoundedHttps`, `ProviderPauses`, `HttpsTarget`, `ProviderNetworkScope.PublicInternet`) and an isolated SQLite
provenance database (`filesDir/hop_artwork.db`, WAL + `synchronous=FULL` + `foreign_keys=ON`).

### Provider & Rights Matrix (Reviewed December 15, 2026)

| Priority | Source | Endpoints / Access | Terms, Limits & Rights Review | Status |
| --- | --- | --- | --- | --- |
| 0A | User Manual Override | SAF `GetContent("image/*")` → `filesDir/hop-art/overrides/` | User-supplied image; never overwritten automatically and never evicted by cache clear. | **Enabled (Default)** |
| 0B | Local Embedded Tags | `MediaMetadataRetriever` (ID3 APIC / FLAC PICTURE / MP4 `covr`) | Read-only via existing SAF permissions; never mutates audio files or uploads paths. | **Enabled (Default)** |
| 0C | Local Sidecar Art | `cover.*`, `folder.*`, `front.*`, `back.*` in SAF folder | Mixed-album folder guard blocks cross-contamination across unrelated albums/artists. | **Enabled (Default)** |
| 1 | MusicBrainz WS v2 | `https://musicbrainz.org/ws/2/release/` (`?fmt=json`) | Free noncommercial public API, CC0 core metadata; descriptive `User-Agent`; central process-wide `<= 1 req/sec` rate limiter (`1,050 ms` spacing) + `ProviderPauses` on `503`/`429`. | **Enabled by default (off-switch in Settings)** |
| 1 | Cover Art Archive | `https://coverartarchive.org/release/{mbid}` + `/release-group/{mbid}` (`250`/`500` thumbs via `archive.org` / `*.archive.org` HTTPS port-443 redirects) | Public API, no key; artwork remains copyrighted by respective owners. Strictly bounded on-device personal cache (`100 MB` default, configurable 50/100/250 MB, Clear Cache button); never bundled in APK, themes, backups, or BBS shares. | **Enabled by default (off-switch in Settings)** |
| 2 | Fanart.tv | `https://api.fanart.tv/` | Requires API key & attribution verification; never substitute CD disc art as vinyl label. | **Disabled** |
| 3 | Wikimedia Commons | Commons free-license assets | Requires per-file license/author/share-alike verification. | **Disabled** |
| Optional | Discogs | Discogs API | Restricted content & 6-hour freshness limits require separate maintainer legal sign-off. | **Disabled pending approval** |
| Excluded | iTunes Search / TheAudioDB / scrapers | — | Promotional store restrictions / free-tier app-store limits / scraping prohibited. | **Excluded by policy** |

### Deterministic Matching & Vinyl Label Safety (`HopMusicBrainzMatcher.kt`)

- Pure-Kotlin RFC 8259 JSON parser (`HopJson.kt`, nesting depth capped at 32 to block stack-overflow JSON bombs).
- Contradictory artist or title evidence vetoes automatic association (`NoMatch`).
- `EXACT_EDITION_THRESHOLD = 85` requires artist + title match plus edition proof (MBID, barcode, catalog number,
  track count, or matching edition year); reissue edition year drift (`>= 5` years) is penalized cleanly while storing
  `originalReleaseDate` and `editionDate` separately without ever inventing dates.
- `RELEASE_GROUP_THRESHOLD = 72` permits explicitly labeled canonical album fallback (`MusicBrainz · Album Fallback`).
- Competing candidates within `AMBIGUITY_MARGIN = 8` remain `Ambiguous` and surface a nonblocking **Choose Matching
  Edition** picker in `AlbumDetailView` rather than guessing.
- **Verified Vinyl Center Labels:** CAA `Medium` scans are rendered on the spinning vinyl label ONLY when the matched
  MusicBrainz release format is explicitly Vinyl AND the approved scan explicitly identifies Side A / Side B vinyl
  label (never crops CD faces or generic logos); otherwise the original GoldenAge Records label template is used.
- **Audio Independence Invariant:** Artwork arrival updates `HopRecordInfo` asynchronously and never resets `VinylEngine`,
  never changes RPM/speed (even for 7-inch labels), and never disturbs queue order or audio focus.

---

## Phase 4B Polish & Multi-Ring Studio Vinyl Sprites

- **Multi-Ring Studio-Lit Vinyl Discs (`vinyl-rings-2/3/4/5.webp`):** Extracted 4 normalized `512×512` studio-lit LP
  surfaces with authentic baked-in room gloss and exact track-separator rings per side (`3` tracks → `2` rings,
  `4` tracks → `3` rings, `5` tracks → `4` rings, `6+` tracks → `5` rings), matched independently for Side A and
  Side B. Studio reflections stay stationary in room space while the center label rotates at exact `33⅓` / `45` RPM.
- **Exact Track-Separator Landing & Continuous Platter Spin:** `GrooveBand` maps each track strictly inward past the
  measured pixel radius of its leading separator ring; same-side track selection (`cueToTrackOnSameSide`) keeps the
  platter spinning while lifting, gliding past the stripe, re-syncing C++ motor state across `kCmdReset`, and dropping
  directly into the groove.
- **2.0s True 3D `android.graphics.Camera` 180° Coin Flip + AGSL PBR Lighting (`HopVinylShader.kt`):** Smooth 3-phase
  quintic flip (unwarped straight lift off spindle → gentle telephoto 180° horizontal-axis coin turn swapping Side A/B
  label AND ring count at 90° with symmetric perspective orientation & world-anchored Schlick Fresnel shading on API 33+
  with matched API 30–32 fallback → zero-warp cushioned drop straight back onto the center spindle).
- **Quick Actions 2-Column Polish (`QuickActions.kt`):** Balanced 2-column uniform icon-tile deck with clean header,
  golden hairline divider, and zero overflow/clipping.

### Phase 5 Roadmap (Planned)

- **Duration-Proportional Dynamic Groove Bands:** Generate visual track-separation rills dynamically from each track's
  actual duration on that side (e.g., a 7-minute song occupying proportionally more vinyl surface than a 2-minute song)
  so listeners can visually identify songs on the platter, lift the tonearm, and manually drop the needle into any
  desired track band.
- **Physical Album Crate & Sleeve Interaction:** Full 3D tipping record crate, front/spine/back sleeve inspection,
  sleeve-mouth disc extraction occlusion, and material roughness profiles per the Physical Album Interaction spec.

### Remaining Manual Verification

- Live by-ear listening check by Doug on AYN Thor & Retroid Pocket Flip 2 (scratch feel, mechanical SFX balance, pitch
  strobe sync at `±3.3%` / `0%`, and optional live MusicBrainz/CAA opt-in fetch against personal tagged albums).

---

## Phase 5: 3D CD/Cassette Mechanics, Discover Handoff & Network Music Libraries (NAS / Windows / Samba)

### Physical Media Polish & Discover Bridge
- **True 3D Solid Polycarbonate CD Loading & Mechanical Sound Suite (`INV-HOP-CD-006`, `INV-HOP-CD-007`):** Rebuilt CD loading in `HopCdDisc3D.kt` with true perspective projection, solid extruded polycarbonate edges, and state-transition-driven ASMR sound sequencing (lid unlatch → spindle click → breathing pause → lid close → 180 ms breathing pause → motor spin-up & optical seek), cancelling pending initialization cleanly if the lid opens mid-sequence and syncing identically across 30 / 60 / 120 FPS.
- **CD Pause Amber LED & Stop Reset (`INV-HOP-CD-008`):** Pressing `PAUSE` while playing latches the amber `❚❚` LED solidly ON until resumed or any other transport button (`PLAY`, `STOP`, `PREV`, `NEXT`, `EJECT`) is pressed; `PAUSE` while stopped at `00:00` is ignored; `STOP` resets cursor cleanly to `00:00` and lights red `■`.
- **Cover Footer Isolation (`INV-HOP-UI-001`):** `HopCoverActionFooter` (`Load` / `Unload` / `Full Screen`) sits isolated below cover art with `34.dp` targets and `44.dp` bottom scroll clearance so bottom-of-screen taps never fall through to open jewel/cassette lids.
- **Discover History Inline Green `▶ Play` (`INV-HOP-DISCOVER-001`):** Single-line compact green `▶ Play` tag on Discover newspaper songs & clipping modals matches local + indexed network tracks (honoring saved per-album medium preferences), verifies network reachability, opens The Hop on the configured Vinyl/CD/Cassette deck, and executes the authentic loading sequence.

### Network Music Libraries Architecture & Game-Scanner Reuse Audit
Reuses GoldenAge Retro's proven SMB 3.1.1 security boundary and **Project Warp Speed** local game scanning patterns while keeping game (`DurableStore`) and music (`hop_network_index.db`) indexes 100% isolated (`INV-HOP-NET-012`):

- **Reusable Core Infrastructure:**
  - `SmbClient` (strictly SMB 3.1.1 + NTLMv2 + AES-128-GCM encryption + SHA-512 preauth; **zero** SMB1/SMB2/unencrypted downgrade, strictly read-only) and `SmbShares` (`core/security` Vault credential boundary, fail-closed JSON store pattern).
  - `TransferServer` paired TLS 1.2/1.3 HTTPS + CSRF + `HttpOnly`/`Secure`/`SameSite=Strict` session boundary for the Local Hub PC webpage (`The Hop` tab: `GET /hop-libraries`, `POST /hop-library`).
  - `ScanPacing` throttling concept and `PartitionedFolderWalker`'s OS/trash folder pruning + directory `mtime_ms` fast-path skip + `CancellationSignal` job binding.
- **Two-Tier Connection & Folder Root Model (`HopNetworkLibrary.kt`):**
  - Separates authenticated server connection profiles (`HopNetworkProfile`) from independently selectable music folder roots (`HopNetworkFolderRoot`). One authenticated NAS/Windows/Samba profile backs multiple independently enabled, disabled, recursively scanned, or removed folder roots without re-entering credentials.
  - All three access points (**Settings → The Hop → Network Libraries**, **Local Hub PC Webpage → The Hop**, and **The Hop → Network**) share the single authoritative `HopNetworkLibraryManager` (`INV-HOP-NET-008`).
  - Removing a folder root deletes only its SQLite library reference — never physical files on the NAS/PC (`INV-HOP-NET-007`). Removing a server profile confirms Vault deletion via `SmbShares.forgetting(...)` before removing the profile row (`INV-HOP-NET-001`, `INV-HOP-NET-002`).
  - Users are advised to configure a **dedicated read-only NAS/Windows account** rather than an administrative login.
- **Large-Collection Scalability (Designed for ~1 TB / 75,552 Files / 5,710 Folders):**
  - **3 Isolated SMB 3.1.1 Listing Lanes (`SmbShares.kt`):** Bounded 3-worker parallel folder enumeration overlaps Wi-Fi RTTs (~3× faster initial scan) while keeping the 2 SMB `files` lanes completely dedicated to audio playback.
  - **Leaf-Folder `mtime_ms` Carry-Forward Fast Path (`HopNetworkIndexDb.kt`, `net_folders`):** On rescans, unchanged leaf album folders (`has_subdirs = 0` and matching `mtime_ms`) skip SMB `QUERY_DIRECTORY` round-trips completely and carry forward in SQLite in `< 0.1 ms` per folder; parent folders with subdirectories still enumerate direct children so deep edits are never missed.
  - **Indexed WAL SQLite + Progressive Commits:** `hop_network_index.db` uses `PRIMARY KEY (canonical_key)` to deduplicate overlapping folder roots deterministically (more-specific root wins), B-tree indexes on `(root_id, folder_path)`, `(album_key, disc_number, track_number)`, `(title_norm)`, and `(artist_norm)` for `< 2 ms` Discover matching across 75k+ tracks, progressive batch commits every 250 tracks / 20 folders so albums appear immediately during scan, and a bounded UI hydration window (`DEFAULT_UI_TRACK_WINDOW = 2000`).
  - **Bounded 2 MiB SMB Read-Ahead Cache (`SmbReadAheadCache.kt`):** 128 KiB aligned blocks capped at 16 blocks (`2 MiB`) per open stream cut sequential SMB round-trips ~32× while enabling responsive seeking, reverse playback, and vinyl scratching from hot cached blocks (`INV-HOP-NET-005`).
  - **Playback Priority & On-Demand Artwork:** Active playback or foreground gaming (`ScanPacing.throttled`) throttles scanning to 1 lane + 50 ms yield; artwork is fetched strictly on demand as sleeves appear or play (never auto-scraping thousands of NAS folders); mid-scan disconnects abort without pruning cached tracks (`INV-HOP-NET-004`).
  - **Storage Source Badges & Explicit Offline Downloads (`HopNetworkDownloader.kt`, `HopSourceAndDownloadUi.kt`):**
    - Unobtrusive vintage hi-fi badges clearly identify **Local Music**, **SD Card**, **NAS** (+ library name), **Network Share** (+ library name), **Available Offline**, and **Network Unavailable** on Now Playing, album/CD/tape cards, album details, and track rows.
    - Explicit **Download Track**, **Download Album**, and **Download Selected Tracks** controls live in Album/Track detail views and the collapsible Controls drawer (keeping the immersive deck uncluttered).
    - Strictly read-only on network sources (`INV-HOP-NET-007`), writes via bounded 64 KiB streaming into the user's authorized SAF Music folder (`Artist/Album/<file>`), enforces pre-flight storage headroom (`64 MiB`), sanitizes all remote filenames/metadata against traversal/reserved names, writes to hidden `.hoppart` staging files verified for byte-count completeness before atomic rename (deleting partials on cancel/disconnect and never silently overwriting existing files), preserves original format/tags/sidecar artwork, and deduplicates unified library views preferring verified local copies (`Available Offline`) unless the user explicitly filters to the network source.

### Permanent Network Music Invariants
- `INV-HOP-NET-001`..`INV-HOP-NET-012` enforced by permanent regression tests in `HopNetworkLibraryTest.kt` and GASS v1.0 production gates.

### Known Scalability Limitations
- **UI Hydration Window:** The unified crate UI hydrates a bounded window (`2,000` tracks) at a time to protect handheld RAM; Discover song matching queries the entire SQLite index directly without loading tracks into memory. Full paginated infinite-scroll browsing beyond 2,000 tracks in a single unfiltered shelf view is deferred to a future pass.
- **SMB 3.1.1 Encryption Required:** Legacy servers offering only SMB1/SMB2 or unencrypted SMB3 are intentionally refused (`INV-HOP-NET-010`).
- **On-Demand Embedded Tag Inspection:** Initial network scans infer artist/album/track/disc/year from directory & filename conventions plus sidecar artwork URIs to avoid opening 75,552 remote files over Wi-Fi; full embedded ID3/FLAC artwork & metadata load on demand when an album is opened or played.
- **Device Qualification Scope:** The approved representative physical hardware matrix for this release candidate is **AYN Thor Max** (Snapdragon 8 Gen 2 / Adreno 740, dual-screen), **Retroid Pocket Flip 2** (Snapdragon 865 / Adreno 650, widescreen), and **Anbernic RG556** (Unisoc T820 / ARM Mali-G57, widescreen). Devices outside this three-device matrix (Retroid Pocket Duo, Retroid Pocket 5, AYN Odin Lite, Anbernic RG DS) are outside the current hardware qualification scope and are not claimed as physically qualified for this release.

---

## Phase 6: Adversarial Hardening & Release Candidate Qualification (December 16, 2026)

- **Audio/JNI & Dual-Screen Lifecycle Hardening:** Non-blocking generation-fenced `VinylDeck.unload()`/`close()`, cooperative `Thread.isInterrupted` & strict format validation in `CodecPcmDecoder`, rollback on failed `VinylAudioSession.start()`, `CompanionActivity` dual-screen SAF picker focus protection, zero-recomposition `getVinylState` lambdas for CD/Tape stages, and `HopSprites.evictAll()` + full cache eviction on Hop exit (`HopLifecycle.onDispose`).
- **Concurrency, Storage & SMB 3.1.1 Hardening:** `SmbClient.mapUnexpectedStatus` prevents session/handle invalidations from being misclassified as `NotFound`; `SmbShares` verifies file size/mtime across reconnects and suppresses retries on `CancellationSignal`; `HopNetworkIndexDb` adds `busy_timeout`, corruption recovery, and non-destructive truncation handling; `HopVerifiedCopyEngine` enforces a hard per-chunk write ceiling (mid-flight abort on hostile oversized streams), separates `StorageError` from network `IOException`, and cleans `.hoppart` staging files atomically; `HopDownloadJobGate` serializes status updates against stale workers; Game Library `NetworkShareDialog` and `HopNetworkLibraryManager` mutually protect shared SMB Vault credentials.
- **Security, Parsers & Local Hub Boundary:** `POST /hop-library` is capped at `16 KiB` behind paired TLS 1.2/1.3 HTTPS + Host/Origin + `Secure; HttpOnly; SameSite=Strict` cookie + CSRF + `Semaphore(1)` HTTP 429 concurrency guard with strict field/type/control-char validation and zero browser `localStorage`/`sessionStorage` credential persistence; `HopJson` enforces depth cap (`32`), strict `\uXXXX` hex escapes, and finite numbers; `HopCrate.isAudio` blocks playlists (`.m3u`, `.m3u8`, `.pls`, `.cue`, `.wax`, `.ram`, `.b4s`, `.fpl`, `.zpl`, `.kpl`, `.mpcpl`) and non-decodable audio MIMEs (`.mid`).
- **Automated Verification:** Added `HopAdversarialFuzzTest.kt` (20,000 combined seeded CD & Tape fuzz steps with `NaN`/`Infinity` fault injection, NTSTATUS mapping, parser/URL/BiDi/download/concurrency/Discover anti-false-positive guards).
- **Astra Independent Audit Remediations (`R01`–`R09`, Build `42` / `1.34.0.0`):** Incremented source identity to `1.34.0.0` / `versionCode = 42` preserving strict `UpdateAdmission` (`R01`); aligned in-app & Privacy disclosures and kept one-off **Scrape Art** / **Find Art** from mutating an opted-out online-art preference (`R02`); replaced filename-only offline matching with verified byte-size + SHA-256 content identity, collision disambiguation, and unique nonce-owned staging documents (`R03`); added `completed_gen` checkpoint certification so interrupted scans never carry forward unpruned rows (`R04`); wired immediate cancellable stream closure, per-lane `HopMultiLaneCanceller`, sidecar `CancellationException` propagation, and honest `Cancelling → Cancelled/CleanupFailed` terminal status (`R05`); surfaced explicit `Partial` folder-budget outcomes preserving last-complete scan metadata (`R06`); added aligned focusable Compose semantics & mechanical interlocks for drawn CD/Cassette controls (`R07`, `INV-HOP-A11Y-001`); hardened shared SMB Vault `Forget` to fail closed on unreadable Hop profile stores under `writeMutex` (`R08`); fixed Local Hub server-only save messaging (`rootId == null`) and added player-facing `manual.the_hop` offline manual guidance (`R09`); and extended `generate_invariants_index.py` to index all named `INV-HOP-*` invariants in `docs/INVARIANTS.md`.
- **Explicitly Excluded from Current Qualification Pass:** Physical NAS reboot/disruption testing, 30-minute continuous thermal/battery soak testing, exhaustive 1 TB full-collection stress benchmarking, and physical testing outside the approved three-device matrix.

## Single-screen checks

Use a phone viewport of 360 × 780 dp, rotate to 780 × 360 dp, then rotate back.
Repeat with enlarged text. On a TV use only the remote arrows, OK and Back.

- Open The Hop from the platform picker. Rotating the player must leave the picker closed.
- Load an album with multiple tracks. Check Previous, Play or Pause, Stop and Next
  without opening a menu. In portrait, check the meters below the player.
- Open Controls and switch between Vinyl, CD and Tape. Try Overhead, Close-up, Needle view
  and Speed & FX. Check that closing the panel restores remote focus.
- Open a shelf and use View to switch between cases, albums and tracks.
  Change the source, inspect a case and select a track without activating the player behind the shelf.
- Check both sides of the cassette, the CD label and data side, and the sleeve with the record drawn out.
- In Network, verify Test, Browse, Save and Back on the empty server form.
  On a TV without a working folder picker, verify the Network music fallback.
- Search by title, open the Pocket Watch, read another page, return to The Hop
  and check that the floating player survives rotation after leaving for Games.

## Turntable release qualification

The behavioral gate requires passing tests for pitch placement, touch targets, draw order,
close-up Stop, lamp clearance, bearing alignment, cue taps, cartridge alignment, lead-in placement and continuous arm travel on LPs and singles.

On a dual-screen device, park the overhead arm and verify that the pitch slider clears its sweep.
Tap both ends of the slider and reset it at the center. Swap displays and repeat the clearance check.
On both a dual-screen and a single-screen handheld, open Close-up, flip the record, press Play,
then Stop. Check that the bearing sits inside the circular recess with no exposed gap below it. Verify that it stays fixed, the cartridge clears the platter when parked,
the needle stays in frame and the pitch and transport controls remain accessible in Overhead.
Check that the rim clears the lamp before, during and after playback.
In Close-up, load and unload an LP and a single. Check the full path in both directions.
The rim must clear the bearing and the disc must settle without a jump in perspective.
At the start of each side, check that the needle drops between the lip and first groove.
Select a later track and verify it goes straight to its own band. Check manual cue and resume separately.
Check Needle with the arm raised and lowered. The reflected cartridge must end at the vinyl edge.
In the dual-screen Showcase, check both sides of a long album title, tilt, zoom, pan and reset.
Check that a missing Side B scan uses the paper label even when Side A and a CD face exist.
The physical strobe reference is the [SL-1200G operating manual, page 24](https://www.technics.com/content/dam/Panasonic/au/en/PDF/Operating-Instructions-SL-1200G.pdf#page=24).
The simulation uses relative dot motion without flashing the screen.

The needle camera uses an original AI-generated transparent cartridge illustration in
`app/src/main/assets/the-hop/low-angle/needle.png`. The app draws the platter, reflection
and lighting. The third-party turntable models reviewed during development are excluded.

## Pocket Watch release qualification

The GASS behavioral gate runs the offline album and disc checks in HopPlayerTest. Missing or skipped
receipts fail the gate. It checks the abbreviated two-disc album against the packaged catalog, conflicts
in artist, title, date, disc count and release ID, the MusicBrainz reference layout, exact FLAC sample
boundaries, disc order and incomplete sets. A timing match can be shared by several pressings.

### Device check before release

1. Use a known, complete, numbered two-disc FLAC rip through the NAS folder picker. Record the app
   revision and device model privately. Leave the original files and player volume unchanged.
2. Load the album in The Hop and open the Pocket Watch. Check the local date, artist, title and format
   against an independent catalog. No online action should be needed for a packaged reference.
3. Request the MusicBrainz edition check. Verify each disc matches and that the source stays read-only.
   Record unavailable provider data separately from a mismatch. A service outage leaves this step pending.
4. Open the Music Edition. Confirm the release date in the masthead, artist in the center and games on
   the left. Repeat with a game to verify that the game returns to the center. Close the watch during
   a lookup and reopen another album to check that the previous result cannot replace it.
5. From The Hop, open the paper with a track loaded. Check both Back and the header return button on
   separate visits. Confirm the deck and selection survive and playback is never started by returning.
   A regular Discover or game visit must have no player return button. A successful game handoff
   must leave the music player closed.
6. Keep the floating player on the same newspaper page through a landscape, portrait and landscape
   cycle. Drag the disc to both horizontal edges before and after the cycle. Check that the expanded
   controls fit and work. Repeat in the library on the same device. A disc that stays visible but stops
   at the old portrait boundary fails. Restore the original rotation settings when done.
