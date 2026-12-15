# The Hop — Phase 1 status

**Checkpoint of December 15, 2026, on branch `feat/the-hop-vinyl-engine`, cut from `main` at `d3b1418b`.**

The Hop is the vinyl record player. Phase 1 is its audio engine only: the `:core:vinyl` module (the GoldenAge Vinyl
Engine, "GAVE") and a debug-only test harness. There is no turntable screen yet, nothing in a release build loads
the engine, and no sprite art has been imported. This page says what exists, what was measured, what is still open,
and what Phase 2 starts with.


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

## Phase 2 starts here

1. **Gate 1 leftovers**: play a real Ogg Vorbis music file through the survey, and decide whether a small MP3
   and Vorbis file with a licence that allows committing them should back an automated test.
2. **Listen.** Unmute and judge forward, reverse, through-zero and finger scratching by ear on the Thor and the
   Flip 2. Decide whether about 100 ms on the Thor is acceptable for scratching or whether the Thor gets a
   reduced "nudge only" interaction.
3. **Qualify the Anbernic RG DS** with the same test and scripted runs.
4. **Sprites**: cut the turntable sheet into transparent WebP with a deterministic pivot manifest; separate the
   baked tonearm; fix the Anti-Skate `0 1 ? 2 3` label; clean the VU dB labels. The six commercial album covers in
   the sheet's bottom row must never enter the repository.
5. **Turntable screen**: platter and tonearm driven from `VinylEngine.state()`, tonearm position mapped to track
   position, needle drop and lift through the sample mixer, haptics through `HapticFeedbackEngine`.
6. **Playback service**: `MediaSession`, notification and lifecycle around `VinylDeck` + `VinylAudioSession`, so
   audio survives leaving the screen.
7. **Navigation and two screens**: a page in `FoundationShell`, a Command Center deck, settings keys.
8. **Gate 4** tuning by ear: inertia times, crackle level, pitch-preserving mode quality.
