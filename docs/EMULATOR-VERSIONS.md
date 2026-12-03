# Emulator editions and versioned results

Recorded December 2, 2026 for GoldenAge Retro **1.33.0.0, build 24**. This is a versioned evidence record, not a guarantee for every game or every emulator release. [Setup and catalog](EMULATORS.md) · [Build qualification](releases/build24.md#qualification).

GoldenAge is responsible for discovering a usable public launch interface, handing off the selected game, preserving the player's choice and restoring the Library afterward. The emulator handles its own setup, BIOS/firmware, saves, rendering and gameplay. A native emulator crash after a correct handoff is recorded as an emulator-side result.

## Selected-game launches observed on build 24

The files used for these checks were separate test copies. All saved choices used **Just this game**. Existing platform defaults and original games were preserved. “Return” below concerns GoldenAge's query/game context; it does not certify every emulator's quit controls.

| Full name / edition | Android package | Exact reported version | Handheld | Observed result |
| --- | --- | --- | --- | --- |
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

## Installed editions with separate limitations

| Edition / version | Package | Result and attribution |
| --- | --- | --- |
| Citra `bed6a4f12` (16882357) | `org.citra.citra_emu` | The installed manifest's game activity is private and has no public game handler. GoldenAge reports the installation/version without offering a false direct-launch success. |
| Citra Enhanced, no reported version name (19785031) | `org.gamerytb.citra_emu` | The inspected edition's game activity is private. Opening its public library does not launch the chosen game. No per-ROM shortcut workaround is required or advertised. |
| Azahar `2125.1.2-googleplay` (32715938), using the former Lime3DS package | `io.github.lime3ds.android` | Initial native setup was incomplete. After normal setup, both a native launch and GoldenAge's cold handoff loaded Culdcept Revolt program `00040000001BEC00`; both had a black game view. Correct selected-program handoff was observed; a rendered gameplay pass is not claimed. |
| DuckStation `0.1-8974-g1efe969f7` (8447) | `com.github.stenzek.duckstation` | The selected American Pool identity reached the native menu. A black view also occurred from DuckStation's own file picker, and an earlier native session stopped responding. A gameplay pass is not claimed. |
| NetherSX2 `v2.1-4248` (15245) | `xyz.aethersx2.android` | A cold external launch on Thor crashed in native initialization with a null Android context. A launch after opening its library accepted the selected PS2 identity. An automatic route remains excluded because a dependable cold handoff is not qualified. |
| Older AetherSX2 editions | `xyz.aethersx2.android` | They share Nether's package name. Their observed versions are listed below; package presence alone does not identify a compatible edition. |

A newer release can remove a frontend interface. For example, Citra MMJ `3deaa4458` is present in the inventory below but is not a game-launch pass; [the upstream external-launch report](https://github.com/weihuoya/citra/issues/1039) documents the removed interface. Do not replace a non-exported game activity with an unrelated library activity and call it compatible.

## Other installed versions: presence only

The following is a read-only package/version inventory from the test handhelds. **Presence is not launch qualification.** An installed label can change while its package stays the same. Where a package is reused, identify the edition and version together. These rows also do not expand the shipping catalog: Flycast, for example, retains its documented automatic-route restriction.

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
