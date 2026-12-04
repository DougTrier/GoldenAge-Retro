# Emulator editions and versioned results

Published build 26 observations were recorded December 4, 2026, on Thor, Android 13. Earlier build-specific results remain below. [Setup and catalog](EMULATORS.md) · [Build 26 qualification](releases/build26.md#qualification).

GoldenAge is responsible for discovering a usable public launch interface, handing off the selected game, preserving the player's choice and restoring the Library afterward. The emulator handles its own setup, BIOS/firmware, saves, rendering and gameplay. A native emulator crash after a correct handoff is recorded as an emulator-side result.

## Signed qualification scope

Build 25 physically attempted 59 of 60 changed emulator/platform combinations on Thor. Forty-six paired a selected-game screen or exact emulator-side file identity with native return to the same GoldenAge card. Forty-four had game-specific visual confirmation and two additional cases had exact native-file identity. Cemu debug was absent. Setup boundaries, unclear return paths and missing source-game recognition left the remaining combinations unverified.

Build 26 retested the repaired iNES, Panda3DS and Java ME paths. It also repeated the original-JAR and linked-converted routes at their stated profile scope. The full build 25 matrix was not rerun on build 26. Each emulator retains responsibility for its own runtime.

## Selected-game launches observed on build 24

The files used for these checks were separate test copies. All saved choices used **Just this game**. Existing platform defaults and original games were preserved. “Return” below concerns GoldenAge's query/game context; it does not certify every emulator's quit controls.

| Full name / edition | Android package | Exact reported version | Observed result |
| --- | --- | --- | --- |
| Joey64 | `com.joeysretro.joey64` | `0.2.12` | Odin Lite M2 | Fresh-install launch reached Mario Kart 64; a different second game, Super Mario 64, opened with Joey's process warm. Native quit returned to the same query/card. |
| M64Plus FZ | `org.mupen64plusae.v3.fzurita` | `3.0.335` (335) | Odin Lite M2 | Correct Mario Kart 64 title/demo. GoldenAge context restored after Home/resume; native Exit did not respond to the injected controls. |
| PPSSPP | `org.ppsspp.ppsspp` | `v1.20.4` (120040000) | Odin Lite M2 | Street Fighter Alpha 3 MAX title; native Exit to menu and return to GoldenAge. |
| Dolphin Emulator, official | `org.dolphinemu.dolphinemu` | `2609b` (43134) | Odin Lite M2 | Selected Bust-A-Move 3000 boot sequence and native menu identity; Exit Emulation returned to GoldenAge. This check was GameCube, not a separate Wii gameplay test. |
| DraStic DS Emulator | `com.dsemu.drastic` | `r2.6.0.4a` (109) | Odin Lite M2 | Mario Kart DS title and both logical DS screens on one panel; native Quit returned to GoldenAge. |
| ARMSX2, current package | `com.armsx2` | `2.7.1` (1647) | Odin Lite M2 | Correct Super Bust-A-Move boot and game serial; native Close returned to GoldenAge. |
| redream | `io.recompiled.redream` | `1.2.12` (212) | Odin Lite M2 | Namco Museum title. GoldenAge context restored after Home/resume; native quit was not qualified. |
| Yaba Sanshiro Z Pro | `org.devmiyax.yabasanshioro2.pro` | `3.1.3-PRO` (3008) | Odin Lite M2 | Shanghai: Triple-Threat boot and native menu title; native Exit returned to GoldenAge. |
| Citra MMJ | `org.citra.emu` | `8feb64222` (3917) | Retroid Pocket Duo | Culdcept Revolt title on the physical upper panel and second-screen content below. GoldenAge context restored after ending the test session. |
| melonDS | `me.magnum.melonds` | `2.0.1` (40) | Retroid Pocket Duo | Mario Kart DS race above and map/touch below on the two physical panels; native Exit returned to GoldenAge. |

Only Joey64's table entry explicitly qualifies both a fresh process and a different warm second-game launch. Do not infer a forced cold/warm matrix from the other rows. Touch and injected controller-event checks do not establish that a person pressed each physical button.

## Earlier build 25 DS qualification

The combined local build 25 source also includes [additional standalone contracts](EMULATOR-HANDOFFS.md).
The earlier DS results below retain their recorded scope. The later signed results are summarized above and in the build 26 qualification.

This development candidate is separate from the published build 24. Tests used an isolated AUDIT app on Thor
(Android 13) and copied game files; existing platform defaults and original saves were not used or changed.

| Full name / edition | Android package | Exact reported version | Observed result |
| --- | --- | --- | --- |
| WatermelonDS, official stable | `me.magnum.melondualds` | `0.8.0` (44) | Native and GoldenAge cold Mario Kart DS launch; New Super Mario Bros. accepted in the same process after the emulator's switch confirmation. Same-ROM resume did not ask to reload. Both physical DS panels captured; Home/resume restored the query/details. |
| SeedlessDS, official stable | `com.seedlessds.app` | `1.0.3` (114) | Native and GoldenAge cold Mario Kart DS launch; a different warm second game reached New Super Mario Bros. Both physical panels captured; Home/resume restored the query/details. Its ROM folder was granted inside SeedlessDS first. |

Native quit through injected touch was not qualified. No long-duration stability, all-game, other-Android-version or
physical-button pass is inferred from these checks. These free official APKs were not substituted for existing emulator
packages. [Local candidate notes](releases/build25.md).


## Additional adapter editions and signed follow-up

The table identifies the recorded APK editions and their latest signed follow-up. All checks used Thor, Android 13. Each row applies only to its edition, platform and stated build. Earlier protocol evidence remains in the history below.

| Edition | Package | Recorded version | Evidence scope |
| --- | --- | --- | --- |
| C64.emu | `com.explusalpha.C64Emu` | `1.5.85` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for c64. |
| Lynx.emu | `com.explusalpha.LynxEmu` | `1.5.85` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for atari-lynx. |
| Swan.emu | `com.explusalpha.SwanEmu` | `1.5.85` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for wonderswan, wonderswan-color. |
| PCE.emu | `com.PceEmu` | `1.5.85` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for pc-engine, supergrafx. Still unverified in that signed run: pc-engine-cd. |
| ColEm free Android | `com.fms.colem` | `5.6.14 (5614)` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for colecovision. |
| fMSX free Android | `com.fms.fmsx` | `6.0.15 (6015)` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for msx. |
| Speccy free Android | `com.fms.speccy` | `5.9.13 (5913)` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for zx-spectrum. |
| iNES author free APK | `com.fms.ines` | `6.1.4 (6104)` | Signed build 26: first-use Android permission interruption, copied selected NES game and native return to the same query/card passed on Thor. |
| Nesoid, F-Droid archive | `com.androidemu.nes` | `2.5 (61)` | Signed build 25 Owner handoff/return remained unverified for nes. Earlier protocol observations do not establish a signed pass. |
| VGB free author release | `com.fms.vgb` | `5.8.2 (5802)` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for gameboy, gameboy-color. |
| Gopher64 — supported custom platform import | `io.github.gopher64.gopher64` | `1.2.4` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for nintendo-64. |
| MAME4droid Current — normal custom-app setup | `com.seleuco.mame4d2024` | `1.41.2 / MAME0.289` | Signed build 25 Owner handoff/return remained unverified for arcade. Earlier protocol observations do not establish a signed pass. |
| MAME4droid 0.139u1 — compatible simple-game follow-up | `com.seleuco.mame4droid` | `1.16.8-arm64 (60)` | Signed build 25 Owner handoff/return remained unverified for arcade. Earlier protocol observations do not establish a signed pass. |
| D.Smile | `com.dsmile.emulator` | `0.4.4 (45)` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for v-smile. |
| hakuX original | `com.rfandango.haku_x` | `0.3.1 (5)` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for xbox. |
| VVb | `com.simongellis.vvb` | `1.18.2 (49)` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for virtual-boy. |
| SkyEmu | `com.sky.SkyEmu` | `v3.2 (32)` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for gameboy-advance. |
| DroidArcadia | `com.amigan.droidarcadia` | `4.78 (1)` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for arcadia-2001. |
| +AzaharPlus+ coexist edition, official release 2126.2-A | `io.github.azaharplus.android` | `75ed75d23-vanilla (33992729)` | Signed build 25 Owner handoff/return remained unverified for nintendo-3ds. Earlier protocol observations do not establish a signed pass. |
| TIC-80 official free Android | `com.nesbox.tic` | `1.4.1 (10401)` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for tic-80. |
| My Boy! Free | `com.fastemulator.gbafree` | `1.8.0.1 (140051)` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for gameboy-advance. |
| My OldBoy! Free | `com.fastemulator.gbcfree` | `1.5.2 (140021)` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for gameboy, gameboy-color. |
| Pizza Boy A Basic | `it.dbtecno.pizzaboygba` | `2.3.28 (261)` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for gameboy-advance. |
| Pizza Boy C Basic | `it.dbtecno.pizzaboy` | `4.1.18 (214)` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for gameboy, gameboy-color. |
| NooDS official Android rolling release | `com.hydra.noods` | `0.1(1)` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for nintendo-ds. |
| Hataroid official 1.866 beta | `com.RetroSoft.Hataroid` | `1.866 (1866) beta` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for atari-st. |
| Yaba Sanshiro 2 free archived edition | `org.devmiyax.yabasanshioro2` | `1.13.0 (86)` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for saturn. |
| Snes9x EX legacy | `com.explusalpha.Snes9x` | `1.5.85` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for super-nintendo. |
| ARMSX3 | `com.armsx3` | `0.9.8 (65)` | Signed build 25 Owner handoff/return remained unverified for playstation-3. Earlier protocol observations do not establish a signed pass. |
| XenDroid | `xendroid.compose` | `0b11201 (1)` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for xbox-360. |
| Super64 Plus, Google Play | `org.mupen64plusae.super64bit.free` | `3.4.1 (341)` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for nintendo-64. |
| ClassicBoy free / Lite | `com.portableandroid.classicboyLite` | `7.0.4 (142)` | Signed build 25 Owner handoff/return remained unverified for nes. Earlier protocol observations do not establish a signed pass. |
| ScummVM | `org.scummvm.scummvm` | `2026.4.1 (26041002)` | Signed build 25 Owner handoff/return remained unverified for scummvm. Earlier protocol observations do not establish a signed pass. |
| aPS3e | `aenu.aps3e` | `2.43 (43)` | Signed build 25 Owner handoff/return remained unverified for playstation-3. Earlier protocol observations do not establish a signed pass. |
| Unreal Speccy Portable | `app.usp` | `0.0.86.29 (84)` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for zx-spectrum. |
| NetherSX2, regular 4248 edition | `xyz.aethersx2.android` | `v2.1-4248 (15245)` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for playstation-2. |
| EmuBox / EmulatorBox | `com.emulator.box.aio` | `3.6.0 (46)` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for super-nintendo, playstation. |
| Citra MMJ Storage Access Antutu, release 20251112 | `com.antutu.ABenchMark` | `3eb22034a (900903932)` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for nintendo-3ds. |
| 8-Bit Wonders, F-Droid | `de.rainerhock.eightbitwonders` | `0.8.11 (100100)` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for zx-spectrum. |
| Panda3DS, official v0.9 Android asset | `com.panda3ds.pandroid` | `1.0 (1)` | Signed build 26 in Thor's primary profile: direct native and imported-UUID launch reached the copied 3DS title; native Exit/Back restored the same query/card. A secondary-profile native path failure remains recorded. |
| J2ME Loader | `ru.playsoftware.j2meloader` | `1.8.2-open` | Signed build 26: original-JAR import/Start passed in an isolated Thor profile. In the primary profile, a copied shared converted program linked, launched and returned to the same card. Repeated Play and injected D-pad restoration passed. |
| JL-Mod | `ru.woesss.j2meloader` | `0.87.1 (48)` | Signed build 26: original-JAR and linked converted-game launches and normal return passed in an isolated Thor profile. The selected edition survived GoldenAge recreation during Android folder selection. |
| EKA2L1, official continuous Android release | `com.github.eka2l1` | `0.1.0 (12)` | Signed build 25 on Thor paired selected-game or exact native-file handoff with normal return for symbian. |

The table separates package presence, private protocol observations and combined-backend checks from final
built-in UI qualification. A native setup or Exit prerequisite remains part of the tested procedure; it is not an
automatic repair performed by GoldenAge.

The table identifies the signed checks that passed and those still unverified. Injected controller events do not establish physical-button certification.
Save and native Exit prerequisites remain part of the procedure; emulator rendering and internal crash results
are attributed separately. [Adapter details](EMULATOR-HANDOFFS.md).

## Combined proof-app Wii U results, December 4, 2026

The containing-title-directory adapter was exercised through GoldenAge's built-in Play with choices on Thor,
Android 13, with Mighty Switch Force! Hyper Drive. These are local proof-app results, not the final signed release.

| Edition | Package | Reported version | Observed result |
| --- | --- | --- | --- |
| Cemu Android | `info.cemu.cemu` | `0.5` (1) | Signed build 25 Owner handoff/return remained unverified for wii-u. Earlier protocol observations do not establish a signed pass. |
| Cidemu | `dev.cidix.cidemu` | `0.7` (7) | Signed build 25 Owner handoff/return remained unverified for wii-u. Earlier protocol observations do not establish a signed pass. |

GoldenAge's selected test-game choices used Just this game. Existing platform defaults were preserved. These checks
qualify delivery and return for one title; they do not establish another game's compatibility or seamless switching.

## Installed editions with separate limitations

| Edition / version | Package | Result and attribution |
| --- | --- | --- |
| Citra `bed6a4f12` (16882357) | `org.citra.citra_emu` | The installed manifest's game activity is private and has no public game handler. GoldenAge reports the installation/version without offering a false direct-launch success. |
| Citra Enhanced, no reported version name (19785031) | `org.gamerytb.citra_emu` | The inspected edition's game activity is private. Opening its public library does not launch the chosen game. No per-ROM shortcut workaround is required or advertised. |
| Azahar `2125.1.2-googleplay` (32715938), using the former Lime3DS package | `io.github.lime3ds.android` | Initial native setup was incomplete. After normal setup, both a native launch and GoldenAge's cold handoff loaded Culdcept Revolt program `00040000001BEC00`; both had a black game view. Correct selected-program handoff was observed; a rendered gameplay pass is not claimed. |
| DuckStation `0.1-8974-g1efe969f7` (8447) | `com.github.stenzek.duckstation` | The selected American Pool identity reached the native menu. A black view also occurred from DuckStation's own file picker, and an earlier native session stopped responding. A gameplay pass is not claimed. |
| NetherSX2 `v2.1-4248` (15245) | `xyz.aethersx2.android` | A cold external launch on Thor crashed in native initialization with a null Android context. A launch after opening its library accepted the selected PS2 identity. That build 24 result is retained as history. After native BIOS/folder setup, a later private cold handoff passed; the local build 25 boot adapter and its limits are described above. This does not establish that every shared-package edition initializes correctly. |
| Older AetherSX2 editions | `xyz.aethersx2.android` | They share Nether's package name. Their observed versions are listed below; package presence alone does not identify a compatible edition. |

A newer release can remove a frontend interface. For example, Citra MMJ `3deaa4458` is present in the inventory below but is not a game-launch pass; [the upstream external-launch report](https://github.com/weihuoya/citra/issues/1039) documents the removed interface. Do not replace a non-exported game activity with an unrelated library activity and call it compatible.

## Other installed versions: presence only

The following is a read-only package/version inventory from the test handhelds. **Presence is not launch qualification.** An installed label can change while its package stays the same. Where a package is reused, identify the edition and version together. These rows do not expand the shipping catalog; a separate exact-contract qualification is required. Flycast's corrected route passed the local build 25 integrated Thor check described in the [handoff record](EMULATOR-HANDOFFS.md#existing-routes-corrected-in-this-candidate), independently of this inventory.

| App / package family | Android package | Reported versions and devices |
| --- | --- | --- |
| AetherSX2 / NetherSX2, shared package | `xyz.aethersx2.android` | `v1.4-2953` — RG556; `v1.4-3064` — Odin Lite M2; `v1.5-4248` — Pocket 5, Pocket Duo; `v2.1-4248` — Thor |
| ARMSX2 | `com.armsx2` | `2.6.9` — Thor; `2.7.1` — Odin Lite M2 |
| Azahar, standalone package | `org.azahar_emu.azahar` | `2126.1.1-vanilla` — Thor |
| Cemu Android | `info.cemu.cemu` | `0.5` — Thor |
| Citra Enhanced | `org.gamerytb.citra_emu` | version name not reported — Pocket 5 |
| Citra MMJ | `org.citra.emu` | `3deaa4458` — Pocket 5; `8608c5b14` — RG556; `8feb64222` — Pocket Duo |
| Citra, shared historical package | `org.citra.citra_emu` | `bed6a4f12` — Odin Lite M2, Pocket 5 |
| Dolphin Emulator, official | `org.dolphinemu.dolphinemu` | `2606a` — Thor; `2609-81` — Pocket Duo; `2609b` — Odin Lite M2; `5.0-20699` — RG556; `5.0-21383` — Pocket 5 |
| Dolphin for Handheld | `org.dolphinemu.handheld` | `1.2.1` — Pocket 5, Pocket Duo |
| Dolphin MMJR | `org.dolphinemu.mmjr` | `2.0-16805` — RG556 |
| DraStic DS Emulator | `com.dsemu.drastic` | `r2.5.2.2a` — RG556; `r2.6.0.4a` — Odin Lite M2, Pocket Duo |
| DuckStation | `com.github.stenzek.duckstation` | `0.1-5494` — RG556; `0.1-6289` — Pocket 5, Pocket Duo; `0.1-8974-g1efe969f7` — Odin Lite M2, Thor |
| Eden | `dev.eden.eden_emulator` | `1f6734c` — Thor |
| Flycast | `com.flycast.emulator` | `V2.1` — RG556; `v2.2` — Pocket 5; `v2.5-33-g0243f81c2` — Pocket Duo; `v2.7-1-g44e4c7b50` — Thor |
| GBA.emu | `com.explusalpha.GbaEmu` | `1.5.58` — RG556 |
| GBC.emu | `com.explusalpha.GbcEmu` | `1.5.58` — RG556 |
| Lime3DS / Azahar, shared package | `io.github.lime3ds.android` | `2125.1.2-googleplay` — Pocket Duo; `a758d2f` — RG556 |
| M64Plus FZ | `org.mupen64plusae.v3.fzurita` | `3.0.328` — Pocket 5, Pocket Duo; `3.0.335` — Odin Lite M2, Thor |
| M64Plus FZ Pro | `org.mupen64plusae.v3.fzurita.pro` | `3.0.294` — RG556 |
| MD.emu | `com.explusalpha.MdEmu` | `1.5.58` — RG556 |
| melonDS | `me.magnum.melonds` | `2.0.1` — Pocket Duo, Thor |
| MSX.emu | `com.explusalpha.MsxEmu` | `1.5.58` — RG556 |
| NEO.emu | `com.explusalpha.NeoEmu` | `1.5.58` — RG556 |
| NES.emu | `com.explusalpha.NesEmu` | `1.5.58` — RG556 |
| NGP.emu | `com.explusalpha.NgpEmu` | `1.5.58` — RG556 |
| PPSSPP | `org.ppsspp.ppsspp` | `1.17` — Pocket 5, Pocket Duo; `v1.20.4` — Odin Lite M2, RG556, Thor |
| redream | `io.recompiled.redream` | `1.2.07` — Pocket 5, RG556; `1.2.12` — Odin Lite M2, Thor |
| RetroArch 32-bit (optional) | `com.retroarch.ra32` | `1.22.2_GIT` — Pocket 5, Thor |
| RetroArch AArch64 (optional) | `com.retroarch.aarch64` | `1.20.0_GIT` — RG556; `1.21.0_GIT` — Pocket Duo; `1.22.2_GIT` — Odin Lite M2, Pocket 5, Thor |
| Snes9x EX+ | `com.explusalpha.Snes9xPlus` | `1.5.58` — RG556 |
| Vita3K | `org.vita3k.emulator` | `0.2.1` — Thor |
| X1 Box | `com.izzy2lost.x1box` | `1.2.7` — Thor |
| Yaba Sanshiro 2 Pro / Z Pro (shared package) | `org.devmiyax.yabasanshioro2.pro` | `1.9.4-PRO` — RG556; `3.1.3-PRO` — Odin Lite M2 |
| yuzu | `org.yuzu.yuzu_emu` | `d590cfb9d` — Odin Lite M2, Pocket 5 |

Joey64 `0.2.12` was added separately for qualification and appears in the selected-game table above. Entries in the [source catalog](EMULATORS.md#built-in-standalone-contracts) that have no recorded installed version remain **catalog only / version not yet qualified**. Cemu/Wii U, other forks, additional classic-system apps and untested versions are not converted into hardware passes by this inventory.

## Reproduce a frontend check

1. Record the full app name, Android package, version name/code, GoldenAge About build, platform and file extension.
2. Finish the emulator's own setup and confirm the same game opens there, including any required folder/BIOS access.
3. Use a separate test copy and select **Play with → Just this game** to preserve existing platform defaults.
4. Check the selected game from a closed emulator, then a different game after a normal exit. Record cold and warm results separately.
5. Exit or resume GoldenAge and check the same query/card and controller focus. On dual-screen hardware, identify both physical panels.
6. Attribute an emulator's native startup/rendering failure separately from discovery, wrong-game delivery, lost choices or broken GoldenAge navigation.

Publish technical versions/results only. Private recordings, device identifiers, game files, BIOS files and user reports do not belong in this record.

### Panda3DS adapter history

Build 26 primary-profile qualification passed import, selected-game UUID dispatch, native Exit and same-card return. The following paragraphs retain the earlier development-stage scope.

Panda3DS v0.9’s public `app.game.GameLauncher` accepts `pandroid-game://<native UUID>`; an ordinary ROM VIEW
is not this contract. The local adapter imports `app.GameUtils.json` once through Android’s picker, retaining only
exact external-storage document identities and native UUIDs. Individual and native-folder library entries are
supported. Duplicate mappings refuse the import; a changed emulator installation requires reimport.

The earlier ordinary-caller selected-ID proof and native secondary-profile runtime diagnostic remain separate
from the combined GoldenAge adapter. The native engine used a user-0 path in the recorded Lab-profile run.
The Panda-stage combined proof passed 69 targeted Android backend checks, including 512-game exact-document mapping,
ambiguity and malformed-input refusal, actual provider import, installation/mapping fences and exact UUID dispatch.
Current app JVM tests passed with 1,229 executions and 11 environmental skips; debug lint passed. The actual native
emulator UI and final production-signed handoff were subsequently qualified on build 26 in the primary profile, as recorded above.

### Java ME adapter history

Build 26 passed both original-JAR routes and both shared converted-folder routes at the scopes recorded in the table. The following paragraphs describe earlier development-stage checks.

The earlier ordinary-caller proofs used J2ME Loader **1.8.2-open** and JL-Mod **0.87.1 (48)** on Thor, Android 13.
Their public `ru.playsoftware.j2meloader.config.ConfigActivity` accepts a bare converted-game directory and a String
`midletName`. Task replacement provided the recorded clean return boundary. Those native proofs remain distinct
from the new GoldenAge adapter.

The local adapter links one explicitly selected shared `converted` root per edition. It matches complete original
JAR and native `res.jar` bytes and rechecks them before dispatch. It does not read native settings or saves, move
working folders, guess directory names, or access protected Android/data. Its title extra is a bounded display title;
it is not used as game identity. The native APK and index are both bound into the chooser’s confirmation proof.

The combined proof passed **81 targeted Android backend checks**, including 512-entry linking, actual owned-provider
hashing, oversized-file rejection, changed native bytes, index/installation binding and final dispatch withdrawal.
The app JVM suite passed with 1,229 executions and 11 environmental skips; current debug lint passed. Actual native
UI/return and signed-production qualification subsequently passed on build 26 at the profile scope above.

An additional ordinary-caller test verified the public main-activity original-JAR route with read attachment and
task replacement in both recorded editions. JL-Mod 0.87.1 started the selected unchanged imported game on cold and
warm dispatch. J2ME Loader 1.8.2-open showed that game's **Start** option, which launched it without reinstalling.
Native **Exit**, its confirmation and **Back** from the native library returned to the caller. This was one existing
game per edition; first-time import and different-game switching were not established by that test.

The local adapter now uses this ordinary original-JAR interface when no current readable converted-library link is
present. Linking a shared native library remains optional advanced setup. The stable choice ID remains unchanged,
but a changed public activity/protocol invalidates old confirmation fingerprints. Subsequent integrated GoldenAge
original-JAR checks passed with the versioned scope in the table above. Shared converted-folder linking and final
signed-production qualification subsequently passed on build 26, as recorded above.
