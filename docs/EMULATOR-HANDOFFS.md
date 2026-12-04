# Standalone emulator handoff contracts

These adapters ship in build 26. Catalog registration is distinct
from qualification of the final signed APK. No all-game, all-device or physical-controller pass is implied by this
table. See [versioned results](EMULATOR-VERSIONS.md) and [release notes](releases/build26.md).

GoldenAge checks the installed public activity for the current Android profile and hands off the selected game
through that edition’s interface: a readable document, local path or explicit native game identifier. Existing route IDs and saved preferences retain their meaning. Games, BIOS files, saves
and emulator configuration are not bundled or rewritten.

| Edition | Package | Selected-game interface | Prerequisite or boundary |
| --- | --- | --- | --- |
| C64.emu | `com.explusalpha.C64Emu` | Read-granted document | Native setup/system files. |
| Lynx.emu | `com.explusalpha.LynxEmu` | Read-granted document | Native setup. |
| Swan.emu | `com.explusalpha.SwanEmu` | Read-granted document | Native setup. |
| PCE.emu | `com.PceEmu` | Read-granted document | Native setup and any required CD system files. |
| ColEm | `com.fms.colem` | Read-granted document | Native firmware/setup. |
| fMSX | `com.fms.fmsx` | Read-granted document | Native setup. |
| Speccy | `com.fms.speccy` | Read-granted document | Native tape loading can take time. |
| iNES, author edition | `com.fms.ines` | Read-granted document | Distinct from `com.fms.ines.free`. |
| Nesoid, legacy | `com.androidemu.nes` | Raw local NES ROM path to public `EmulatorActivity` | Native storage access and any replacement confirmation. Recorded secondary-profile engine failure does not remove the public route; no gameplay pass is claimed. |
| VGB, author edition | `com.fms.vgb` | Read-granted document | Native setup. |
| Gopher64 | `io.github.gopher64.gopher64` | Read-granted document to `SlintActivity` | Tested APK requires Android 13+; native Exit before another game. |
| MAME4droid Current | `com.seleuco.mame4d2024` | Read-granted ROM ZIP | Matching native ROM set/system files; native Quit before another game. |
| MAME4droid 0.139u1 | `com.seleuco.mame4droid` | Read-granted ROM ZIP | Matching native ROM set; native Quit before another game. |
| D.Smile | `com.dsmile.emulator` | Read-granted ROM to `ui.EmuActivity` | One-game homebrew handoff observed; different-game switching unqualified. |
| hakuX | `com.rfandango.haku_x` | Read-granted image to `LauncherActivity` | Native firmware/storage setup; recorded version is 0.3.1. |
| VVb | `com.simongellis.vvb` | Read-granted document; task replacement | Native setup. |
| SkyEmu | `com.sky.SkyEmu` | Read-granted document; task replacement | GBA route; asset tag and APK version differ. |
| DroidArcadia | `com.amigan.droidarcadia` | Read-granted document; task replacement | Arcadia 2001 route. |
| +AzaharPlus+ | `io.github.azaharplus.android` | Read-granted document; task replacement | Native setup; game rendering remains emulator-owned. |
| TIC-80 | `com.nesbox.tic` | Read-granted cartridge | Native Quit before another cartridge. |
| My Boy! Free | `com.fastemulator.gbafree` | Raw local ROM path | Native storage permission; cloud-only documents cannot use a path route. |
| My OldBoy! Free | `com.fastemulator.gbcfree` | Raw local ROM path | Native storage permission; separate package from the paid edition. |
| Pizza Boy A Basic | `it.dbtecno.pizzaboygba` | `rom_uri` extra and one-file read grant; task replacement | Native setup. |
| Pizza Boy C Basic | `it.dbtecno.pizzaboy` | `rom_uri` extra and one-file read grant; task replacement | Native setup. |
| NooDS | `com.hydra.noods` | Local `LaunchPath` extra to `FileBrowser` | Native storage access; exit the current game first. Native active switching also failed. |
| Hataroid | `com.RetroSoft.Hataroid` | Local `_argFloppyA` extra | Native firmware setup; quit before another disk. |
| Yaba Sanshiro 2, free | `org.devmiyax.yabasanshioro2` | `org.uoyabause.android.FileNameUri` extra and read grant; task replacement | Native firmware/game setup; separate from Pro. |
| AetherSX2 / NetherSX2 shared boot interface | `xyz.aethersx2.android` | Selected `bootPath`, read attachment and `resumeState=false` to `EmulationActivity`; task replacement | NetherSX2 v2.1-4248 passed a private cold launch after native BIOS/folder setup. Some editions require native initialization first. Other versions and final integration remain unqualified. |
| EmuBox, SNES | `com.emulator.box.aio` | Local `GAMEPATH`, integer `SAVESLOT=0`, public `com.emubox.s.sens.StartSnes`; task replacement | Native ROM-folder setup; SNES-only lifecycle result. |
| EmuBox, PlayStation | `com.emulator.box.aio` | Local `GAMEPATH`, integer `SAVESLOT=0`, public `com.emubox.p.ADGKraOz` | Native BIOS/folder setup; native Exit before another game. Other EmuBox cores do not inherit either result. |
| Snes9x EX, legacy | `com.explusalpha.Snes9x` | Read-granted document to `com.imagine.BaseActivity` | Separate package from EX+; existing custom-route evidence does not qualify the final built-in route. |
| ARMSX3 | `com.armsx3` | Raw local EBOOT path to `com.armsx2.MainActivity` | Native firmware and storage access required. An unpacked PS3 boot file may need explicit classification in Library → Ignored files; other files in the game directory remain hidden. |
| XenDroid | `xendroid.compose` | Read-granted XEX to `EmulatorHostActivity`; task replacement | Native game-data access required; native library naming limits do not change the selected XEX path. |
| Super64 Plus | `org.mupen64plusae.super64bit.free` | Raw local ROM path to `SplashActivity`; task replacement | Recorded 3.4.1 Google Play install worked in the signed-in primary Android profile. A separate profile's startup failure is not a launch pass. |
| ClassicBoy free / Lite, NES | `com.portableandroid.classicboyLite` | Raw local ROM path to `EntryActivity`; native NES/FDS selection | Guided handoff. Choose NES/FDS inside ClassicBoy, and exit the current native game before another selection. Other cores are unqualified. |
| ScummVM | `org.scummvm.scummvm` | `ACTION_MAIN`, `scummvm:<configured-target-id>` to `SplashActivity` | Add the game in ScummVM first. Select a `.scummvm` or `.svm` text descriptor containing that exact target ID. GoldenAge does not guess IDs from game-data filenames or import arbitrary configuration. |
| aPS3e, unpacked title | `aenu.aps3e` | `aenu.intent.action.APS3E`, local containing-title `game_dir`; task replacement | Native firmware and game-folder access first. Select `PS3_GAME/USRDIR/EBOOT.BIN` or `USRDIR/EBOOT.BIN` inside the granted complete title. No private imported-library mapping is needed for this interface. ISO/PKG dispatch is not qualified by this route. |
| Citra MMJ Storage Access Antutu | `com.antutu.ABenchMark` | Local `GamePath` String to public `org.citra.emu.ui.EmulationActivity` | Reviewed current signer and exact component required. Native folder setup and Exit Game before switching. The genuine benchmark is excluded; other editions are not automatically qualified. |
| 8-Bit Wonders | `de.rainerhock.eightbitwonders` | Read-granted exported `.8bw` package to public `ImportFileActivity` | Native Run emulation confirmation. Raw ROMs are refused before dispatch; private EmulationActivity is never called. Different-game switching and final UI qualification are pending. |
| J2ME Loader | `ru.playsoftware.j2meloader` | Original read-granted JAR to public `MainActivity`; an explicitly linked converted library selects `config.ConfigActivity` with content matching and `midletName` instead. Both replace the native task. | Native import/run first. Choose Start for an already installed JAR; no reinstall or shared-folder link is required for this ordinary path. Integrated Thor original-JAR launch and native Exit/Back return passed. Shared converted-folder linking UI and signed qualification remain separate. |
| JL-Mod | `ru.woesss.j2meloader` | Same two reviewed Java interfaces in its own package; original Java activity namespace retained | The reviewed edition starts an unchanged imported JAR directly. Converted-library linking is optional; native Exit and Back return to the caller. Save and exit before switching. |
| EKA2L1 | `com.github.eka2l1` | Read-granted exported JSON launch file to public `emu.EmulatorActivity`, `application/json`, exact read attachment | Install firmware and the game in EKA2L1, save its native game profile and export its launch file first. SIS/SISX/BLZ installers are refused. Integrated Thor one-game enrollment, launch and native return passed; final signed qualification remains separate. |
| Panda3DS | `com.panda3ds.pandroid` | Native `pandroid-game://UUID` to public `app.game.GameLauncher` | Actual file-picker import linked two games, and GoldenAge sent the selected game's exact UUID to the public native entry. The native engine then aborted in the secondary profile; GoldenAge survived with its query/selection and installed-emulator entry intact. This is handoff/crash-containment evidence, not a gameplay pass. Signed qualification remains separate. |
| Unreal Speccy Portable | `app.usp` | Read-granted named document to `app.usp.Main`; task replacement | The tested 0.0.86.29 build requires an ordinary final filename. GoldenAge forwards the selected local Android document through its non-exported read-only bridge. Native tape setup remains emulator-owned. |

Task replacement is used only for reviewed interfaces that require it. It does not force-stop the emulator process
or change its settings. Save and exit through the emulator before switching when its current session cannot accept
a new selection. An internal native crash is recorded separately from GoldenAge's discovery and dispatch behavior.

Panda3DS native UUID import/dispatch and the ordinary original-JAR Java interfaces have integrated Thor checks.
Optional Java ME converted-folder linking still needs its separate real UI qualification.
ScummVM uses an explicit configured-target descriptor; it does not automatically discover or create native targets. Opening a native
library or accepting an Android intent is not successful selected-game delivery. Private test
recordings, ROMs, BIOS files and diagnostic data are retained outside this repository.

## Existing routes corrected in this candidate

| Edition | Recorded version | Correction | Qualification boundary |
| --- | --- | --- | --- |
| melonDS | `2.0.1 GH` (40) | Retain the activity; send `me.magnum.melonds.LAUNCH_ROM` and the selected `uri`. | Native confirmation controls switching. Do not apply this result to other editions automatically. |
| DuckStation | `0.1-8974-g1efe969f7` (8447) | Replace the game activity; keep the selected `bootPath`, read attachment and `resumeState=false`. | Save before replacing an active session. Signed build 25 selected-game delivery and native return passed on Thor. |
| Play! | `0.72` (148) | Accept the tested CHD format and replace the stale game activity. | Signed build 25 selected-game delivery and native return passed on Thor. |
| Eden | `1f6734c` (32873047) | Use its public file action, `android.nfc.action.TECH_DISCOVERED`, with the selected readable document. | Homebrew delivery observed; unrelated native rendering errors are not launcher failures. |
| Flycast | `v2.7-1-g44e4c7b50` | Read-granted document and task replacement replace the earlier bare-path recipe. | Integrated Thor cold, cached same-game warm, directed gamepad activation and native Close Game/Back return passed. Signed build 25 selected-game delivery and native return also passed on Thor. |
| Cemu / Cidemu | Cemu `0.5`; Cidemu `0.7` | An unpacked `code/*.rpx` or `code/*.elf` selection sends its own containing title-directory URI. Packed images retain their original URI. | The title must stay inside GoldenAge's selected folder. Grant the same game directory inside the emulator. Correct selected title and normal return observed in the combined proof app on Thor. Cidemu also relaunched after native Exit with its UI process cached. Native Exit remains required; this is not an active-game switching pass. |

For unpacked Wii U games, choose a source folder containing the complete title directory with its `code`, `content`
and `meta` folders. Selecting only `code` is too narrow. GoldenAge refuses to name a parent outside its selected
source tree and explains which folder is needed. It sends a read-only title-directory document; it does not grant
write access or a new prefix grant over the source tree. The emulator's own readable-folder setup remains required.

## How to read coverage

- **Platform catalog:** systems GoldenAge can recognize or explicitly assign. This does not mean every system has an installed emulator.
- **Emulator catalog:** exact registered package/activity interfaces. An installed edition must still pass Android availability and format checks.
- **Direct selected-game handoff:** the selected game or its explicit native target is delivered through a public interface.
- **Guided handoff:** the selected game is delivered, but the emulator requires a native confirmation, such as ClassicBoy's NES/FDS choice.
- **Installed only / unavailable:** installation was observed, but no usable selected-game interface was established for that edition. Opening its library is not a direct-launch pass.
- **Qualification:** a recorded app build, emulator version, device and test procedure. Cold, active-warm, cached-after-Exit, normal return, injected navigation and physical-button checks are separate results.

A package shared by several editions is not proof that all those versions behave alike. Neither an accepted Android
intent nor a catalog entry proves rendered gameplay. New emulator releases can change their public interface.

## Named-document read boundary

Unreal Speccy Portable's tested build uses a URI's final segment as a cache filename. A normal storage document ID
can include separators and fail there. GoldenAge's named-document bridge supplies the original leaf filename and
forwards a read-only file descriptor to the exact selected document. It creates no game copy or mutable file mapping.

The bridge accepts only canonical, in-tree documents from Android external storage or this app's own game-folder
provider. At open time it rechecks that GoldenAge still has access to the source root. It does not expose private
settings, accept arbitrary provider URIs, list folders or implement writes. The launch grants only the selected
read URI, without prefix, write or persistable permission. A URI naming another document cannot substitute for the
selected game. The bridge is not exported and its command interface is owner-only.

The reviewed Unreal Speccy edition also queries the deprecated MediaStore `_data` column before falling back to
the URI's filename. The bridge accepts that bounded projection and returns `null`, never a raw device path.
Display-name and size queries, exact recipient authorization and read-only opening retain their existing bounds.
Unknown or duplicate columns and unsupported selection/sort arguments remain refused. The regression reproduces
the original query failure; the ordinary-caller grant/revocation check also verifies this null-valued query.

[Android provider permissions](https://developer.android.com/guide/topics/manifest/provider-element) define the
per-URI delegation. [Binder identity restoration](https://developer.android.com/reference/android/os/Binder#clearCallingIdentity())
is paired around the authorized backing-document read. Runtime ordinary-caller and final release checks are required
in addition to the URI parser and request-builder tests.

## Panda3DS native library

Panda3DS’s public game entry uses a native UUID rather than a ROM filename. After adding games in Panda3DS,
open GoldenAge’s Nintendo 3DS platform menu and choose **Import Panda3DS library**. In Android’s file picker,
choose Panda3DS’s `app.GameUtils.json`. This imports the whole mapping, including native folder-library entries;
it does not require one shortcut per game. Native settings, titles and other unrelated metadata are not retained.
**Forget imported library** removes only GoldenAge’s mapping.

The local adapter accepts up to 4,096 games in a strict JSON file of at most 2 MiB. It matches the external-storage
provider’s exact document ID, retaining volume and case. Different tree-grant prefixes can name the same document;
a shared basename cannot. Cloud-only paths, malformed IDs, traversal, duplicate mappings and ambiguous native IDs
are refused as a whole. Failed validation does not replace an existing mapping. A changed mapping or emulator
installation invalidates previously rendered confirmations; preparation and final dispatch recheck the mapping.
Reimport after changing the native library. GoldenAge cannot observe unpublished changes inside Panda3DS’s database.

This is the reviewed native protocol, not a claim that Panda3DS’s engine works on every Android profile or game.
The recorded v0.9 secondary-profile runtime failure remains an emulator diagnostic. The current combined proof
passed 69 targeted Android backend checks, including bulk and ambiguous input, actual owned-provider import,
installation binding, changed-confirmation refusal, exact native-ID dispatch and a final IO-to-Main mapping-withdrawal
race. Signed build 26 subsequently passed the native import, selected-game launch and return on Thor in the primary profile. The size-boundary regression also passed on an isolated Android emulator.

## Java ME converted libraries

J2ME Loader and JL-Mod convert a JAR before playing it. The ordinary handoff sends the selected original JAR to the
edition's public main activity with one-file read permission and task replacement. Finish native import/setup first.
For an already installed game, J2ME Loader 1.8.2-open offers **Start**; choose it instead of **Install**. JL-Mod 0.87.1
starts an unchanged imported JAR directly. After native **Exit** and its confirmation, press **Back** from the native
library to return to GoldenAge. No protected native directory or shared-folder migration is needed for this path.

The converted-directory interface is optional advanced setup. In GoldenAge's Java ME platform menu, open
**Java ME native libraries**, then **Link J2ME Loader folder** or **Link JL-Mod folder**.
Choose that edition’s shared `converted` folder through Android’s folder picker. This indexes all converted games
at once, using complete SHA-256 content matches between the original JAR and the native `res.jar`.
An installation-bound readable link selects the converted interface; without one, the reviewed public original-JAR
interface is used if available. The stable choice ID is retained, and a changed activity/protocol changes its
confirmation fingerprint. There remains one choice per emulator edition, rather than duplicate chooser entries.

If the emulator keeps its working folder under protected `Android/data`, use its own backup and working-folder
controls to establish a shared working folder first. GoldenAge cannot choose protected storage or move native
settings, games or saves. Keep the editions’ working folders separate. Give the emulator its own normal storage
access too; GoldenAge’s read grant does not grant another app access to raw device paths.

The adapter indexes at most 4,096 immediate native directories and 2 GiB of resource bytes per scan, with a 64 MiB
limit per JAR, a 2 MiB stored-index bound and a two-minute cooperative scan deadline. It does not traverse sibling folders or read native
configuration contents. A converted game needs `res.jar`, `converted.dex.conf`, and `converted.dex` or `converted.zip`.
Incomplete conversion folders are ignored. Duplicate hashes or paths, escaping document IDs and unreadable or
over-limit data refuse the scan without replacing the previous valid index.

Play matches full original bytes, verifies the selected native resources, and rechecks both before dispatch.
A filename, displayed title, file size or first directory match never selects the native game. A changed index or
emulator installation invalidates rendered confirmations. Link again after importing or reconverting native games.
**Forget** removes only GoldenAge’s index; it does not revoke a shared folder permission used elsewhere in the app.
Save and exit the current native game before switching. Signed build 26 passed the original-JAR and linked converted-folder routes on Thor at the scopes recorded in the versioned results. The earlier ordinary-caller proofs remain separate.

## Conditional and guided editions

EKA2L1's exported JSON launch file identifies a native installed application and device. Finish firmware/game setup
and save the native game profile, then use EKA2L1's game context menu to export its launch file. Keep these files in
a dedicated `symbian`, `ngage`, `Nokia N-Gage` or `eka2l1` game folder and add that folder to GoldenAge. A regular
JSON file outside an explicit system folder is not automatically treated as a game. SIS/SISX/BLZ files are native
installers, not this public launch format.
If the folder was scanned before this platform was added, scan it again, or classify the exported file through
**Settings → Library and files → Ignored files → This is a game → Symbian / N-Gage**.

GoldenAge hands over only the selected readable JSON and a one-file read attachment. It does not read EKA2L1's
private registry, invent native UIDs, modify profiles or clear an active game task. Native export/setup remains
per installed game; no automatic bulk-export or 200-game enrollment claim is made. Save and exit the native game
before another title. The existing one-game ordinary-caller proof is separate from final GoldenAge UI qualification.

Nesoid's public activity reads the selected local path and keeps its own warm-game replacement confirmation.
The catalog retains that interface despite the recorded legacy engine's native-library failure in a secondary
Android profile. Native and external startup reached the same engine failure; this does not establish a failure
on every Android version or in the primary profile. No emulator binary or private path is modified.
The reviewed [public activity source](https://github.com/proninyaroslav/nesoid/blob/b2ff53fefa56a668aad4a579af85adc672d7a791/app/src/main/java/com/androidemu/nes/EmulatorActivity.java)
and [manifest](https://github.com/proninyaroslav/nesoid/blob/b2ff53fefa56a668aad4a579af85adc672d7a791/app/src/main/AndroidManifest.xml)
describe the path-based VIEW entry. This addition registers NES ROMs; it is not a signed-release qualification.

The Citra MMJ Storage Access Antutu build uses a package name also used by an unrelated benchmark. GoldenAge
requires the reviewed current signing certificate and exact public game component before offering this route.
Availability still checks the current Android user, enabled/exported state, suspension and required permission.
Package text and display name alone never identify this edition. The package is excluded from static emulator
classification, and its runtime role is recomputed when lists are read; a cached positive does not hide the genuine
benchmark after an app change. New certificates or component namespaces need review rather than a guessed match.
This is a classification and contract guard, not a blanket software-trust or game-compatibility claim.

The reviewed transport uses a local file path. Give Citra its own game-folder access, save and choose its native
**Exit Game** before launching another title. Active switching and task clearing failed in the recorded native
edition; no engine patch is applied. Metadata acceptance is separate from actual combined UI qualification.

8-Bit Wonders uses a native `.8bw` package, not an arbitrary raw ROM. Export the game package in that emulator,
then use that file in GoldenAge. An unrecognized package file may need **Settings → Library and files → Ignored
files → This is a game → ZX Spectrum**. GoldenAge hands the readable package to the public importer; the player
chooses **Run emulation** there. The package’s native machine/controller setup remains emulator-owned. A different
suffix is refused before dispatch, with an export instruction. No private activity or automatic-core claim is used.
