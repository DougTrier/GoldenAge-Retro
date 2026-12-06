# GoldenAge Retro 1.33.0.0 · build 25

Historical build 25 integration record. These changes remain in [build 29](build29.md), whose notes identify the current published APK and targeted checks. Results below retain their original build and test scope.

## Changes

- Discover WatermelonDS and use its public ROM-launch action with the selected readable URI.
- Discover SeedlessDS and open the selected game through its exported file-opening activity.
- Preserve WatermelonDS's running task so its same-ROM resume and different-ROM confirmation handlers run.
- Keep existing route IDs, emulator preferences and platform defaults unchanged.
- Document each emulator's own first-run game-folder permission, including SeedlessDS's selected-ROM-root requirement.
- Add reviewed standalone interfaces, including missing classic-system editions, Gopher64, MAME4droid,
  free Fast Emulator editions and Pizza Boy Basic. Preserve each edition's URI, path and task behavior.
- Add legacy Snes9x EX separately from EX+, ARMSX3, XenDroid, Super64 Plus and a guided ClassicBoy NES route.
  ClassicBoy still requires native NES/FDS selection; no other core or seamless-switch pass is implied.
- Show reviewed native folder, initialization, confirmation and Exit prerequisites before confirming a launch.
- Add narrow Android package queries and classify these exact packages as emulators.
  See [additional handoff contracts](../EMULATOR-HANDOFFS.md). Final combined candidate qualification is pending.
- Retain current melonDS's activity so its own switch confirmation handles a new selected game.
- Replace stale DuckStation and Play! game activities; include Play!'s tested CHD format.
- Send Eden's selected document through its public `android.nfc.action.TECH_DISCOVERED` interface.
- Enable Flycast's corrected read-granted document/task-replacement adapter after its integrated Thor cold,
  cached warm, controller activation and native return check. Final signed-production qualification is separate.
- Start emulator confirmation at the top after choosing an entry from a scrolled list, so Play is fully visible.
  Keep the review's scroll position when changing its scope or Ask setting.
- Show the emulator-return notice on the game details' controller surface. On dual-screen layouts, dismissing it
  keeps controller input with the selected game instead of leaving a notice on the other screen.
- Register the shared AetherSX2/NetherSX2 public boot interface, retaining the selected document and disabling
  resume-state loading. Native BIOS, game-folder setup and edition-specific initialization remain prerequisites.
- Add EmuBox's separate public SNES and PlayStation activities with a typed integer save-slot parameter. SNES task
  replacement does not apply to its PlayStation activity, which requires native Exit before another game.
- Keep special file actions out of generic VIEW-handler fallback and bind action/read-attachment changes into
  chooser confirmation fingerprints.
- Give Cemu and Cidemu the containing title-directory document for unpacked `code/*.rpx` and `code/*.elf` games.
  Reject a title parent outside the selected source tree and show a specific folder-setup message. Packed-image
  URIs stay unchanged; emulator folder setup and native Exit boundaries still apply.

- Add ScummVM's public configured-target handoff using an explicit bounded `.scummvm`/`.svm` descriptor. Invalid or
  absent IDs are refused before recording or dispatch; game-data names are never guessed as native IDs.
- Add aPS3e's complete unpacked-title `game_dir` handoff. The EBOOT-to-title conversion stays inside the selected source.
  Private imported-library mappings, arbitrary BIN parents and unqualified ISO/PKG dispatch are not used.

- Add Unreal Speccy Portable using a non-exported, exact-document read bridge that preserves the original filename.
  No game copy is made. Write modes, unrelated sources, alias retargeting and ungranted access are refused.
  Its legacy `_data` metadata query receives an empty value so the emulator can use the ordinary URI filename;
  GoldenAge never exposes a raw source path through that column.

- Add Panda3DS’s native UUID handoff with one explicit bulk library import. Match exact storage documents,
  refuse ambiguous or malformed data, and bind mapping changes into launch confirmation and dispatch checks.
  Native library changes require reimport; the recorded secondary-profile engine issue remains separate.

- Add J2ME Loader and JL-Mod original-JAR handoffs, including native Start/import guidance. Shared-folder linking
  is optional advanced setup for the content-matched converted-directory route. Native settings and saves are not
  moved or read; protected app storage remains excluded. The advanced route revalidates original/native bytes and
  index/installation identity before dispatch. The original-JAR integrated UI has Thor launch/return proof;
  the optional converted-folder linking UI and final signed-production checks remain pending.

- Add the reviewed Citra MMJ Antutu package variant behind a current-certificate and exact-component guard.
  Preserve the genuine benchmark’s normal app role; require native Exit Game before another selected game.
- Add the guided 8-Bit Wonders `.8bw` importer. Keep its native Run emulation step and refuse raw ROM inputs
  before dispatch. No private game activity is invoked.
- Retain Nesoid's public local-NES-path interface independently of its recorded secondary-profile engine failure.
  Preserve its own game-replacement confirmation; do not treat the engine failure as a universal launch ban.
- Add the Symbian/N-Gage platform and EKA2L1's public exported-JSON handoff. Keep JSON recognition restricted to an
  explicit system folder, refuse SIS/SISX/BLZ installers, and preserve native profile/setup and Exit prerequisites.
  Native per-game export is required; one descriptor was enrolled through the integrated UI and launched/returned
  on Thor. No automatic bulk enrollment or final signed-production qualification is claimed.

## Local qualification

The missing-route regression failed before the adapters were added. A second regression rejected clearing
WatermelonDS's task after an initial warm second-ROM load failed on Thor; it passed with the task-preserving adapter.

An isolated AUDIT build was tested on AYN Thor, Android 13. WatermelonDS 0.8.0 (44) and SeedlessDS 1.0.3 (114)
were installed from their official releases and configured through Android's folder picker with separate test copies.
The everyday GoldenAge app, original game files, existing emulator installations and platform defaults were preserved.

Both apps appeared by name in Play with. Mario Kart DS cold launches and a different second game, New Super Mario Bros.,
reached the correct rendered title/screens. WatermelonDS accepted the second game in the same process after its own
confirmation; selecting that same game again resumed without another switch prompt. Upper and lower physical panels
were captured. Home/resume restored the Library's Mario search and selected game details. Native quit via injected
touch was not qualified. These are launch/return checks, not long-duration gameplay or physical-controller certification.
See the [versioned emulator record](../EMULATOR-VERSIONS.md).

The initial DS-only local host results contain 3,620 test executions with 32 environmental skips and no failures. Debug assembly,
debug lint, five Android intent-contract tests on Thor, and source, secret, privacy and build-documentation gates passed.
These results describe the earlier DS-only candidate, not acceptance of the combined adapter changes.
No production-signed APK, release publication, release-variant qualification or other-device gameplay pass is claimed.

The current combined local proof passed 99 targeted Android checks with no skips, covering the named-document bridge,
Panda3DS bulk mapping/import, converted Java-library indexing, installed capability and confirmation/dispatch fences,
guided package inputs, Nesoid's retained public path interface, and installed metadata for the reviewed Citra
variant, Nesoid and EKA2L1, the original-JAR Java interfaces and Flycast release eligibility. The app JVM suite completed
1,239 executions with no failures and 11 environmental skips;
the persistence suite completed 832 with no failures and 12 environmental skips. Symbian-folder recognition and
wrong-file refusal passed, along with debug assembly and lint. Backend and metadata cases do not certify gameplay.
Additional UI cases verify actual return-notice window ownership, global controller B/A, single-screen dismissal
without closing GoldenAge, and full chooser-confirmation visibility. A separate six-phase ordinary-UID proof
verified selected bytes, the null-valued legacy metadata
query, denied writes/sibling/original/calls, and revoked access. The strengthened long-chooser regression failed when
only a strip of Play was visible and passed after the confirmation scroll reset.

Integrated Thor checks also cover ScummVM, EKA2L1, Flycast, NetherSX2, Unreal Speccy Portable and the ordinary
original-JAR Java interfaces,
with exact versions and limited cold/cached-warm/return/controller scopes in the [version record](../EMULATOR-VERSIONS.md).
Panda3DS's actual bulk import and exact selected-UUID dispatch passed; its subsequent native engine abort is recorded
separately from GoldenAge's handoff and survival. These checks do not certify physical buttons, final signed
production, every other emulator edition or every handheld. Unreal Speccy's recorded touch and injected-controller
launch/return checks passed, including A without a display specified after native Quit and return-notice dismissal.

## Signed build 25 follow-up

The merged signed build 25 was tested on Thor across 60 changed emulator/platform combinations. Fifty-nine were attempted and 46 paired selected-game or exact native-file delivery with normal return. Build 26 then repaired and retested the iNES feedback, Panda3DS import and Java ME picker/grant cases. [Current qualification](build26.md#qualification) · [Versioned results](../EMULATOR-VERSIONS.md).
