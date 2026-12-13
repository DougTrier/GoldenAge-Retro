# Emulator setup and compatibility

Build 29 source includes [reviewed standalone interfaces](EMULATOR-HANDOFFS.md). The [qualified Android emulator list](QUALIFIED-EMULATORS.md) groups 96 recorded handoff and return results by platform and edition. See the [build 29 source notes](releases/build29.md) and [version record](EMULATOR-VERSIONS.md) for exact editions. The [connector status review](EMULATOR-CONNECTORS.md) accounts for all 134 inventory entries, including native-library workflows, blocked setups and exact-edition limits.

**RetroArch is optional.** GoldenAge Retro launches games in separately installed emulators. It does not include an
emulator, game, BIOS or firmware, and it does not change another app's settings.

## Set up a standalone emulator

1. Install your preferred emulator from its official project or store listing.
2. Open it directly. Complete its initial setup, choose your game folder and configure any required BIOS or firmware.
3. Check that a game opens directly in that emulator.
4. In GoldenAge's Library, open the game and select **Play with…**, then select the emulator.
5. Choose **All games** for that platform to set its default, or **Just this game** for a title-specific choice.
6. Press **Play with** followed by the emulator name to save the choice and launch. Later, the normal **Play** button
   uses that saved choice.

One compatible installed emulator can be used automatically. Several choices require a platform default. Existing
choices remain yours. On dual-screen devices, Play with stays on the display showing game details; the chooser scrolls
and its Close action remains accessible.

## GBA DS setup

GBA DS is a Game Boy Advance emulator that can use a second display for supported games. It is separate from Nintendo DS emulators.

Install the official Android edition, open it once, allow its Android All files access and complete its language selection. In GoldenAge, open a Game Boy Advance game, choose **Play with… → GBA DS**, then confirm the game or platform scope. Its native-path interface keeps saves and patches beside the selected ROM. Use the emulator’s **Close GBA DS** command to return. GBA DS controls its own second-screen content and layout.

## An installed emulator is missing

GoldenAge asks Android about the emulator's package and exact public game-launch activity. Its private settings are
not inspected. An empty ROM list inside the emulator does not make its Android installation disappear, although
incomplete emulator setup can prevent a game or its saves from working after handoff.

**Play** opens the selection/recovery list when no usable emulator is found. **Refresh emulators** rereads
current installations without launching a game. **Add installed emulator…** can register an additional app that
declares Android file-opening support. It requires your explicit selection and does not save a default or launch a
game. Refresh afterwards and select it in the normal chooser. Known special protocols are not replaced with this
generic file-opening method. Apps that do not expose a public game-launch interface must be used directly.

For a built-in content-URI route whose recorded activity has been renamed, GoldenAge also checks that same package's
declared public file-opening handlers. It uses an alternative only when exactly one handler passes the normal
availability checks. This does not convert a special extra or device-path protocol into a generic file launch.

An installed edition without a usable entry is shown with its reported name and version. A newer emulator is not
automatically more compatible with frontends: editions can change or remove external launching. Use a
frontend-compatible edition and choose it once as the platform default; per-game Android shortcuts are not required.

“No usable launch option” can mean an unrecognized edition, a disabled/non-exported entry point, an unsupported file
type or incomplete setup. It is not proof that no emulator app is installed. If an edition is still absent, report its
exact name/version, GoldenAge's About build number, platform and game-file extension. Do not send your games or BIOS.

## Built-in standalone contracts

The table describes the build 29 source catalog. An entry appears in Play with only when its exact installed activity
passes availability checks and the game's format is eligible. A catalog entry is not a claim that every historical or
future version, game or device has been physically tested. Emulator gameplay and performance remain the emulator's
responsibility. The [versioned emulator record](EMULATOR-VERSIONS.md) and release notes identify the actual hardware qualification.

| Platform | Cataloged standalone apps and editions |
| --- | --- |
| Nintendo 64 / 64DD | Joey64 (including standalone 64DD); M64Plus FZ standard, Pro, Amazon and AE Alpha; Gopher64; Super64 Plus, Phobos and Omnidroid for N64 |
| GameCube / Wii | Dolphin official and Handheld; MMJR, MMJR3, MMJR2 (`org.mm.jr`), MMJ and Ishiiruka Dark |
| Nintendo DS | DraStic; melonDS stable, nightly and dual-screen development edition; WatermelonDS; SeedlessDS; NooDS |
| Nintendo 3DS | Azahar; +AzaharPlus+; Citra MMJ, its reviewed Storage Access Antutu variant, Nightly and Canary; Lime3DS; Borked3DS; Mandarine; Panda3DS with one native-library import |
| Wii U | Cemu Android, Cemu debug edition and Cidemu |
| PlayStation 2 | ARMSX2 current, legacy and nightly; Play!; EmuCoreX (`com.sbro.emucorex` and `v064`); the shared AetherSX2/NetherSX2 boot interface with the version and initialization limits below |
| PlayStation | DuckStation; ARMSX1; EmuCoreR (`com.sbro.emucorer` and `parallel022`); EmuBox PlayStation activity; Phobos; Omnidroid |
| PlayStation 3 | ARMSX3 with a local EBOOT path (resolves `.ps3folder` stubs to sibling `PS3_GAME/USRDIR/EBOOT.BIN` or `USRDIR/EBOOT.BIN`); aPS3e with its complete unpacked title directory or `.ps3folder` stub |
| PSP | PPSSPP standard, Gold and Legacy; EmuCoreA (`com.sbro.emucorea` and `parallel023`); Phobos |
| Dreamcast | Redream; Flycast with the reviewed read-granted document and task-replacement handoff |
| Saturn | Yaba Sanshiro 2 Pro / Z Pro; Yaba Sanshiro 2 free; Saturn.emu |
| Sega Model 2 / Model 3 | Keisho (requires Android All files access and `.zip`/`.7z` ROM sets) |
| NES / Famicom Disk System | NES.emu; iNES author edition, Nesoid, Zaxnes, Phobos and Omnidroid for NES; ClassicBoy free for NES with native core confirmation |
| Super Nintendo | Snes9x EX+; Snes9x EX legacy; EmuBox SNES activity; Phobos; Omnidroid |
| Game Boy / Game Boy Color | GBC.emu; VGB author edition; My OldBoy! Free; Pizza Boy C Basic |
| Game Boy Advance | GBA DS; GBA.emu; My Boy! Free; Pizza Boy A Basic; SkyEmu; Phobos |
| Mega Drive / Master System / Game Gear / Sega CD | MD.emu; Phobos for Mega Drive |
| Atari 2600 | 2600.emu |
| MSX | MSX.emu; fMSX |
| Neo Geo Pocket / Color | NGP.emu |
| Neo Geo arcade | NEO.emu |
| PlayStation Vita | Vita3K, using an installed game's title ID |
| Nintendo Switch | Eden, Eden Duo and the existing yuzu route |
| Xbox | X1 Box; hakuX |
| Xbox 360 | X360 Mobile (`FrontendLaunchActivity`); XenDroid; XenDroid+ |
| Amiga | Uae4arm (requires `.uae` configuration file and Android All files access) |
| Adobe Flash | Ruffle Android (`.swf`) |
| C64 | C64.emu |
| Atari Lynx | Lynx.emu |
| WonderSwan / Color | Swan.emu |
| PC Engine / CD / SuperGrafx | PCE.emu, subject to native CD setup |
| ColecoVision | ColEm |
| ZX Spectrum | Speccy; Unreal Speccy Portable; 8-Bit Wonders through its exported .8bw package and native confirmation |
| Arcade | MAME4droid Current and 0.139u1, with their matching native ROM sets |
| V.Smile | D.Smile |
| Virtual Boy | VVb |
| Arcadia 2001 | DroidArcadia |
| Atari ST | Hataroid |
| TIC-80 | TIC-80 |
| Java ME phones | J2ME Loader; JL-Mod, using original JARs or an optional explicitly linked converted library |
| Symbian / N-Gage | EKA2L1, using its exported game-launch JSON after native firmware, game and profile setup |
| ScummVM games | ScummVM, explicit configured-target descriptor |
| PC | GameNative store exports; streaming and Android shortcuts use their separate documented paths |

Build 26 registers the shared AetherSX2/NetherSX2 public boot interface. NetherSX2 v2.1-4248
passed integrated cold and cached same-game launches and native Exit return on Thor after BIOS and game-folder setup.
Other shared-package versions do not inherit that result. Some editions require opening the native emulator first
to initialize it. Renamed packages that impersonate unrelated apps are not inferred from their displayed names.
Installing RetroArch is not a workaround requirement for an unavailable standalone interface.

## Emulator-specific setup

- **Joey64:** GoldenAge supplies a read-only Android content URI, not a bare file path. Joey64's own BIOS setup is
  required for 64DD. Cartridge-plus-disk combinations should be started through Joey64's own library.
- **melonDS:** add the ROM folder and check its save-folder setting inside melonDS. Its documented frontend launch and
  save behavior depends on the app's own setup. Development builds can use a separate package/action.
- **WatermelonDS / SeedlessDS:** open the emulator once and grant access to the same game folder used in GoldenAge.
  SeedlessDS requires the selected game to belong to one of its own readable ROM roots; a one-file grant does not
  replace that setup. These are separate apps with their own saves and settings. WatermelonDS asks before changing
  an already running game; save your progress first, then confirm its switch prompt.
- **Dolphin:** configure its folder access first. A raw device path may require the emulator's own storage grant.
  ZIP/7Z archives are not accepted as playable GameCube/Wii images; extract them to a supported format first.
- **3DS:** BIOS/keys, decryption and firmware requirements belong to the selected emulator. Azahar refuses encrypted
  games; GoldenAge does not bypass that requirement.
- **Cemu / Cidemu, unpacked Wii U games:** choose a folder containing the whole title, including `code`, `content`
  and `meta`, in GoldenAge and inside the emulator. Do not select only the `code` subfolder. Build 26
  adapter sends the title-directory document for a selected RPX/ELF code file; it refuses a parent outside the
  selected source.
  Save and exit the native game before choosing another; an active-game switch is not qualified.
- **Citra editions:** Citra Enhanced editions with a non-exported game activity cannot accept direct game launches
  from another app. Some Citra MMJ releases have also removed external launching. Changing a private activity to its
  public library screen does not make the selected game launch. Use an edition with a public frontend interface.
- **Vita3K / Yaba Sanshiro 2 Pro / Z Pro:** complete installation/import inside the emulator first. Their launch protocols refer
  to the installed title or disc code rather than accepting an arbitrary file as a game.
- **RetroArch users only:** install the appropriate core inside RetroArch. If offered, **Verify cores** grants read
  access to inspect the core folder. It does not install a core, choose a default or launch a game. The BIOS page's
  RetroArch system-folder section is optional for standalone users.

## Descriptors, unpacked games and guided choices

- **ScummVM:** add the game in ScummVM first. A `.scummvm` or `.svm` file must contain only its exact configured target
  ID, for example `sky`, optionally followed by one line ending. Use the target from your own ScummVM setup; a title,
  data-file path, URI or configuration section is not a substitute. GoldenAge reads a bounded descriptor and sends the
  target to ScummVM. It does not inspect private ScummVM settings, create native targets or guess from `sky.dsk`.
- **aPS3e / ARMSX3, unpacked PS3 games:** complete native firmware and storage setup first. Keep the complete title
  directory intact. Place a `.ps3folder` stub file beside the unpacked title directory (for example, `Game (USA).ps3folder`
  beside `Game (USA)/`), or in **Settings → Library and files → Ignored files** explicitly mark `EBOOT.BIN` with **This is a game**
  and assign PlayStation 3. Raw inner asset files remain hidden. ARMSX3 resolves the stub to `PS3_GAME/USRDIR/EBOOT.BIN` or
  `USRDIR/EBOOT.BIN` inside the sibling folder. aPS3e receives the containing title directory when the complete title stays
  inside the selected source tree. No original file is renamed, extracted or modified. The aPS3e route does not establish ISO or PKG support.
- **ClassicBoy free / Lite:** the NES route hands over the local ROM and then ClassicBoy asks for **NES/FDS**. Choose
  that core there. Save and exit the native game before another selection. Other ClassicBoy cores are not qualified.

A native application ID, UUID, converted directory or pinned shortcut is different from a ROM URI. Some installed
editions require mappings or public interfaces that are not integrated. The versioned record names those boundaries;
a native library screen, import dialog or Android's successful start response is not a selected-game launch pass.

## Reviewed integration sources

These are interface references, not bundled code or emulator download mirrors. Package names, activities, actions,
extra keys and URI conventions are recorded explicitly in the catalog; no executable configuration is fetched at runtime.

- [Joey64's own frontend instructions](https://github.com/JoeysRetroHandhelds/Joey64#starting-games-from-a-frontend).
- [Daijishō's maintained player list](https://github.com/TapiocaFox/Daijishou/wiki/Players-and-File-Extensions) and
  [published Android launch arguments](https://github.com/TapiocaFox/Daijishou/wiki/Start-Arguments).
- [Mupen64Plus AE's Android build flavors](https://github.com/fzurita/mupen64plus-ae/blob/fz-master/app/build.gradle).
- [PPSSPP's Android entry points](https://github.com/hrydgard/ppsspp/blob/master/android/AndroidManifest.xml).
- [Dolphin's Android entry points](https://github.com/dolphin-emu/dolphin/blob/master/Source/Android/app/src/main/AndroidManifest.xml).
- [melonDS frontend and save instructions](https://github.com/rafaelvcaetano/melonDS-android).
- [WatermelonDS 0.8.0 frontend arguments](https://github.com/SapphireRhodonite/WatermelonDS/blob/0.8.0/app/src/main/java/me/magnum/melonds/ui/emulator/model/LaunchArgs.kt).
- [SeedlessDS 1.0.3 frontend validation](https://github.com/SapphireRhodonite/SeedlessDS/blob/1.0.3/app/src/main/java/com/seedlessds/app/emu/FrontendLaunch.kt).
- [Cemu Android's exported activity](https://github.com/SSimco/Cemu/blob/8759323e5b72594665b55e02f99db3c1e1e7de8a/src/android/app/src/main/AndroidManifest.xml)
  and [URI handling](https://github.com/SSimco/Cemu/blob/8759323e5b72594665b55e02f99db3c1e1e7de8a/src/android/app/src/main/java/info/cemu/cemu/emulation/EmulationActivity.kt).
- [Cidemu's own frontend instructions](https://github.com/thisisAcidic/Cidemu).
- [Play!'s Android entry points](https://github.com/jpd002/Play-/blob/1f27232772e484bfb79364b751b84f41f4c87481/build_android/src/main/AndroidManifest.xml).
- [Emu EX Plus Alpha upstream](https://github.com/Rakashazi/emu-ex-plus-alpha).
- [ES-DE's Android emulator edition and setup notes](https://gitlab.com/es-de/emulationstation-de/-/blob/master/ANDROID.md).
- [Daijishō's Citra Enhanced integration report](https://github.com/TapiocaFox/Daijishou/issues/542) and
  [Citra MMJ's external-launch regression report](https://github.com/weihuoya/citra/issues/1039).
- [Argosy's ARMSX2 activity-rename report](https://github.com/rommapp/argosy-launcher/issues/338).

For **Panda3DS**, add the games in its own library first. Open the Nintendo 3DS platform menu in GoldenAge and choose
**Import Panda3DS library**, then select Panda3DS’s `app.GameUtils.json` through Android’s file picker. This links the
whole library by exact storage document rather than requiring individual shortcuts. Reimport after changing the native
library or updating/reinstalling Panda3DS. Unsupported providers and duplicate mappings are refused; the previous valid
mapping is retained when validation fails. **Forget imported library** removes only GoldenAge’s mapping, not native games
or settings. See [the import limits and launch contract](EMULATOR-HANDOFFS.md#panda3ds-native-library).

For **J2ME Loader / JL-Mod**, import and run the original JARs in the emulator first, then select the original JAR in
GoldenAge. If J2ME Loader offers **Start** for an installed game, choose **Start**, not **Install**. The reviewed JL-Mod
edition starts an unchanged imported JAR directly. Native **Exit**, its confirmation and **Back** from its library
return to GoldenAge. No shared-folder link is required for this ordinary path.

Optional advanced setup: Java ME platform menu → **Java ME native libraries** links an edition's shared `converted`
folder by complete JAR bytes. A readable current link selects that direct interface instead. Protected Android/data
cannot be linked, and GoldenAge does not move native settings or saves. Relink after native library or installation
changes. [The exact bounds and launch requirements](EMULATOR-HANDOFFS.md#java-me-converted-libraries) separate native
setup from GoldenAge's handoff. Build 26 passed original-JAR and linked converted-folder launch/return checks on Thor. See the versioned results for the edition and Android profile used.

**Citra’s Antutu package variant** is conditional: GoldenAge checks the reviewed current certificate and exact
public emulator component. Installing the ordinary benchmark does not make it an emulator. The reviewed local-path
route requires native folder setup and **Exit Game** before another title.

**8-Bit Wonders** uses an exported `.8bw` game package. Open that package through GoldenAge and choose **Run emulation**
in the emulator. A raw tape/snapshot cannot use this importer route; export it as a native package first. If the package
is ignored during scanning, use **Settings → Library and files → Ignored files → This is a game → ZX Spectrum**.
Neither its private game activity nor automatic native core selection is used.
