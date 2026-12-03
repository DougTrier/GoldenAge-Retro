# Emulator setup and compatibility

**RetroArch is optional.** GoldenAge Retro launches games in separately installed emulators. It does not include an
emulator, game, BIOS or firmware, and it does not change another app's settings.

## Set up a standalone emulator

1. Install your preferred emulator from its official project or store listing.
2. Open it directly. Complete its initial setup, choose your game folder and configure any required BIOS or firmware.
3. Check that a game opens directly in that emulator.
4. In GoldenAge's Library, open the game and select **Play with…**. Select the emulator, confirm the default for that
   platform and press **Play**. Choose **Just this game** instead if you want an exception for this title.

One compatible installed emulator can be used automatically. Several choices require a platform default. Existing
choices remain yours. On dual-screen devices, Play with stays on the display showing game details; the chooser scrolls
and its Close action remains accessible.

## An installed emulator is missing

GoldenAge asks Android about the emulator's package and exact public game-launch activity. Its private settings are
not inspected. An empty ROM list inside the emulator does not make its Android installation disappear, although
incomplete emulator setup can prevent a game or its saves from working after handoff.

In build 24, **Play** opens the selection/recovery list when no usable emulator is found. **Refresh emulators** rereads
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

The table describes the build 24 source catalog. An entry appears in Play with only when its exact installed activity
passes availability checks and the game's format is eligible. A catalog entry is not a claim that every historical or
future version, game or device has been physically tested. Emulator gameplay and performance remain the emulator's
responsibility. The [versioned emulator record](EMULATOR-VERSIONS.md) and release notes identify the actual hardware qualification.

| Platform | Cataloged standalone apps and editions |
| --- | --- |
| Nintendo 64 / 64DD | Joey64 (including standalone 64DD); M64Plus FZ standard, Pro, Amazon and AE Alpha for N64 |
| GameCube / Wii | Dolphin official and Handheld; MMJR, MMJR3, MMJR2 (`org.mm.jr`), MMJ and Ishiiruka Dark |
| Nintendo DS | DraStic; melonDS stable, nightly and dual-screen development edition |
| Nintendo 3DS | Azahar; Citra MMJ, Nightly and Canary; Lime3DS; Borked3DS; Mandarine |
| Wii U | Cemu Android, Cemu debug edition and Cidemu |
| PlayStation 2 | ARMSX2 current, legacy and nightly; Play! |
| PlayStation | DuckStation |
| PSP | PPSSPP standard, Gold and Legacy |
| Dreamcast | Redream; Flycast remains excluded from shipping automatic routes until its warm handoff is qualified |
| Saturn | Yaba Sanshiro 2 Pro / Z Pro; Saturn.emu |
| NES / Famicom Disk System | NES.emu |
| Super Nintendo | Snes9x EX+ |
| Game Boy / Game Boy Color | GBC.emu |
| Game Boy Advance | GBA.emu |
| Mega Drive / Master System / Game Gear / Sega CD | MD.emu |
| Atari 2600 | 2600.emu |
| MSX | MSX.emu |
| Neo Geo Pocket / Color | NGP.emu |
| Neo Geo arcade | NEO.emu |
| PlayStation Vita | Vita3K, using an installed game's title ID |
| Nintendo Switch | Eden and the existing yuzu route |
| Xbox | X1 Box |
| PC | GameNative store exports; streaming and Android shortcuts use their separate documented paths |

AetherSX2/NetherSX2 are not silently marked compatible: the existing cold-start failure must be independently
requalified before an automatic route is enabled. Renamed packages that impersonate unrelated apps are not inferred
from their displayed names. Installing RetroArch is not a workaround requirement for either limitation.

## Emulator-specific setup

- **Joey64:** GoldenAge supplies a read-only Android content URI, not a bare file path. Joey64's own BIOS setup is
  required for 64DD. Cartridge-plus-disk combinations should be started through Joey64's own library.
- **melonDS:** add the ROM folder and check its save-folder setting inside melonDS. Its documented frontend launch and
  save behavior depends on the app's own setup. Development builds can use a separate package/action.
- **Dolphin:** configure its folder access first. A raw device path may require the emulator's own storage grant.
  ZIP/7Z archives are not accepted as playable GameCube/Wii images; extract them to a supported format first.
- **3DS:** BIOS/keys, decryption and firmware requirements belong to the selected emulator. Azahar refuses encrypted
  games; GoldenAge does not bypass that requirement.
- **Citra editions:** Citra Enhanced editions with a non-exported game activity cannot accept direct game launches
  from another app. Some Citra MMJ releases have also removed external launching. Changing a private activity to its
  public library screen does not make the selected game launch. Use an edition with a public frontend interface.
- **Vita3K / Yaba Sanshiro 2 Pro / Z Pro:** complete installation/import inside the emulator first. Their launch protocols refer
  to the installed title or disc code rather than accepting an arbitrary file as a game.
- **RetroArch users only:** install the appropriate core inside RetroArch. If offered, **Verify cores** grants read
  access to inspect the core folder. It does not install a core, choose a default or launch a game. The BIOS page's
  RetroArch system-folder section is optional for standalone users.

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
- [Cemu Android's exported activity](https://github.com/SSimco/Cemu/blob/8759323e5b72594665b55e02f99db3c1e1e7de8a/src/android/app/src/main/AndroidManifest.xml)
  and [URI handling](https://github.com/SSimco/Cemu/blob/8759323e5b72594665b55e02f99db3c1e1e7de8a/src/android/app/src/main/java/info/cemu/cemu/emulation/EmulationActivity.kt).
- [Cidemu's own frontend instructions](https://github.com/thisisAcidic/Cidemu).
- [Play!'s Android entry points](https://github.com/jpd002/Play-/blob/1f27232772e484bfb79364b751b84f41f4c87481/build_android/src/main/AndroidManifest.xml).
- [Emu EX Plus Alpha upstream](https://github.com/Rakashazi/emu-ex-plus-alpha).
- [ES-DE's Android emulator edition and setup notes](https://gitlab.com/es-de/emulationstation-de/-/blob/master/ANDROID.md).
- [Daijishō's Citra Enhanced integration report](https://github.com/TapiocaFox/Daijishou/issues/542) and
  [Citra MMJ's external-launch regression report](https://github.com/weihuoya/citra/issues/1039).
- [Argosy's ARMSX2 activity-rename report](https://github.com/rommapp/argosy-launcher/issues/338).
