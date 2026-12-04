# GoldenAge Retro 1.33.0.0 · build 26

This update expands standalone-emulator handoffs and improves permission prompts and native-library setup. Install the signed APK over your existing production copy to keep your GoldenAge library, settings and themes. RetroArch is optional.

## Changes since build 24

- **More emulator choices.** Adds WatermelonDS, SeedlessDS and the reviewed classic-system, arcade and console interfaces listed in the [emulator catalog](../EMULATORS.md). Each edition uses its own public launch interface and setup requirements.
- **Keep the selected game correct.** Updates reviewed DuckStation, Play!, melonDS, Eden and Flycast handoffs, plus unpacked Wii U title-directory handling and the shared AetherSX2/NetherSX2 boot interface.
- **Link native libraries once.** Panda3DS uses an explicit native-library import. Java ME supports original JARs and an optional content-matched shared converted folder.
- **Keep launch feedback accurate.** When an emulator's Android permission dialog takes focus after accepting Play, GoldenAge finishes acknowledging the accepted handoff.
- **Preserve usable imports.** Panda3DS checks the complete saved mapping before replacing the previous library. Java ME remembers the selected edition across activity recreation and retains a new read grant only for a successfully committed link.
- **Improve chooser and return controls.** Confirmation starts with Play visible after choosing from a long emulator list. Dual-screen return notices follow the game-details controller surface.

A changed handoff protocol can require one confirmation of an existing emulator choice after upgrading. Open **Play with…**, verify the edition and scope, then confirm. Finish each emulator's own folder/BIOS setup first. Save and use its native Exit before switching games where its documented contract requires that.

The [adapter history](build25.md) records the work introduced in build 25. The [versioned emulator results](../EMULATOR-VERSIONS.md) distinguish catalog availability, tested editions and outstanding hardware checks.

## Qualification

The production-signed APK was built from commit `94fa7fa748b50885a454be90f75e0d620cb8300d`. Its signature, package, version code, alignment and embedded Git revision were checked. About showed Version 1.33.0.0 · build 26 on Thor, Android 13.

- **iNES 6.1.4 (6104).** A copied NES game reached its title after Android's first-use permission prompt. Native exit returned to the same Library query and card without the earlier unsent message.
- **Panda3DS v0.9 Android asset, APK version 1.0 (1).** In the primary profile, direct native launch and GoldenAge's imported-UUID handoff reached the selected copied 3DS title. Native Exit and Back restored the same card and query. The recorded secondary-profile engine failure uses a user-0 path and remains emulator-owned.
- **J2ME Loader 1.8.2-open (101).** An explicitly linked shared copy of the converted program matched the original JAR by hash. The selected game ran after its initial native configuration/Start. Repeated Play opened it directly. Native Exit/Back restored the same card, and injected D-pad input restored visible focus. Its original-JAR import/Start path also passed in the isolated profile.
- **JL-Mod 0.87.1 (48).** Original-JAR and linked converted-game launches reached the selected test game and returned through native Exit/Back in the isolated profile. The selected edition survived GoldenAge being recreated while the Android folder picker was open.

The host gates recorded 3,644 test executions with zero failures and 32 environmental skips. All 64 affected Android instrumentation tests passed, including the held post-dispatch report, size-boundary import and failed/cancelled grant cleanup regressions. Debug/release assembly, lint, release-surface, source, secret, privacy and documentation checks passed.

These build 26 hardware checks were on Thor. They do not repeat the full earlier adapter matrix, BBS load tests, other handheld tests or every game's compatibility. Controller checks used injected events. The prior signed build 25 checked 59 of 60 changed emulator/platform combinations and verified 46 selected-game/native-file deliveries paired with normal return. See the [versioned results](../EMULATOR-VERSIONS.md).

Test files were separate copies. Temporary native entries and GoldenAge library links were removed after qualification. Original game folders, platform defaults and the tested emulator's existing game entries and working-directory setting were retained.
