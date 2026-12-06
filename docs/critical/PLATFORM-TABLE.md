# Supported game systems

This is Goldenage's own recognition table: which system each file format belongs to, which regional names are the
same system, the era each system shows on the random-game reel, and the folder names the scanner recognises. The app
ships the same table in `core/persistence/.../PlatformTable.kt`, and a test checks the two match row by row.

**What the table is not.** It is not a list of what you may play. A system appears in your Library only when you have
games for it. Emulators are found the way games are: installed apps are matched against a list of known emulators, a
newly installed emulator simply appears as a Play with choice, and you can add any other app yourself. A file the
table does not recognise goes to Needs review, where you can pick its system or add a new one.

**How a file is recognised.**

- Regional names are one system with both names (Genesis and Mega Drive, for example).
- An extension decides the system on its own only when exactly one system uses it and it is not a common computer file
  type (`.bin`, `.exe`, `.dat`, `.md`, `.png` and the like never decide alone).
- Shared extensions such as `.iso`, `.chd`, `.zip` and `.7z` need more evidence. A recognised system folder
  supplies a hint. For supported disc formats, the scanner can also read identifying data from the game.
  Arcade boards are recognised by their folder.
- A system folder is recognised by its short name or its full name; a leading maker's name ("Sega Genesis") counts only
  when that maker made the system.
- Non-game files (images, text, shortcuts, saves) are ignored rather than sent to review.
- The table only ever grows: an addition never changes a choice you made.

Era labels: 8-bit, 16-bit, 32/64-bit, 128-bit, HD era, Arcade, Computer, Handheld LCD, Handheld PDA, Engine.

Recognition revision 8 adds EKA2L1's exported JSON launch files under an explicit Symbian/N-Gage folder.
Ordinary JSON elsewhere remains a non-game file. SIS/SISX installers are not playable launch descriptors.
Recognition revision 9 adds Peanuts Native's `.nup` and `.nutshell` package extensions under an explicit
Switch or `peanutsnative` folder; outside those folders they never guess Switch.
These recognition additions do not install native games, firmware or profiles, or change a saved platform choice.

| Platform ID | Name | Era | Maker | Recognised folder names | Single-system extensions | Shared / container extensions |
| --- | --- | --- | --- | --- | --- | --- |
| `nes` | NES / Famicom | 8-bit | Nintendo | nes, famicom, nescolor, Nintendo Entertainment System, Family Computer | .nes .nez .unf .unif | — |
| `famicom-disk` | Famicom Disk System | 8-bit | Nintendo | fds, Famicom Disk System, Family Computer Disk System | .fds | — |
| `super-nintendo` | Super Nintendo / Super Famicom | 16-bit | Nintendo | snes, sfc, snesna, Super Nintendo, Super Nintendo Entertainment System, Super Famicom | .sfc .smc .swc .fig .gd3 .gd7 .dx2 | .bin |
| `satellaview` | Satellaview | 16-bit | Nintendo | satellaview, bsx | .bs | — |
| `sufami-turbo` | SuFami Turbo | 16-bit | Bandai | sufami, SuFami Turbo | — | .st |
| `nintendo-64` | Nintendo 64 | 32/64-bit | Nintendo | n64, n64jp, Nintendo 64 | .n64 .z64 .v64 | — |
| `nintendo-64dd` | Nintendo 64DD | 32/64-bit | Nintendo | n64dd, 64dd, Nintendo 64DD | .ndd | .d64 |
| `gamecube` | GameCube | 128-bit | Nintendo | gc, gamecube, ngc | — | .gcm .iso .rvz .ciso .gcz .wia .dol .elf .tgc .m3u |
| `wii` | Wii | HD era | Nintendo | wii | .wbfs | .wad .iso .rvz .ciso .gcz .wia .dol .elf |
| `wii-u` | Wii U | HD era | Nintendo | wiiu | .wud .wux .wua .rpx .wuhb | — |
| `switch` | Nintendo Switch | HD era | Nintendo | switch, Nintendo Switch, peanutsnative | .xci .nsp .nca .dnsp .dxci .nro .nso | .nup .nutshell |
| `gameboy` | Game Boy | 8-bit | Nintendo | gb, Game Boy, sgb, Super Game Boy | .gb | .dmg .bin |
| `gameboy-color` | Game Boy Color | 8-bit | Nintendo | gbc, Game Boy Color, Game Boy Colour | .gbc .cgb | — |
| `gameboy-advance` | Game Boy Advance | 32/64-bit | Nintendo | gba, Game Boy Advance, Game Boy Advanced | .gba .agb | .srl .bin |
| `nintendo-ds` | Nintendo DS | 32/64-bit | Nintendo | nds, Nintendo DS | .nds .dsi .ids | .srl .app |
| `nintendo-3ds` | Nintendo 3DS | HD era | Nintendo | n3ds, 3ds, Nintendo 3DS | .3ds .3dz .cia .zcia .zcci .cxi .zcxi .3dsx .z3dsx | .cci .app .elf |
| `virtual-boy` | Virtual Boy | 32/64-bit | Nintendo | virtualboy | .vboy | .vb |
| `pokemon-mini` | Pokémon Mini | 8-bit | Nintendo | pokemini, Pokemon Mini | .min | — |
| `game-and-watch` | Game & Watch | Handheld LCD | Nintendo | gameandwatch, gw, Game & Watch, lcdgames | .mgw | — |
| `sg-1000` | SG-1000 / SC-3000 | 8-bit | Sega | sg-1000, sc3000 | .sg .sc | — |
| `master-system` | Master System / Mark III | 8-bit | Sega | mastersystem, markiii, mark3, sms | .sms | — |
| `game-gear` | Game Gear | 8-bit | Sega | gamegear | .gg | — |
| `mega-drive` | Genesis / Mega Drive | 16-bit | Sega | genesis, megadrive, megadrivejp, genesismegadrive, megadrivegenesis | .gen .smd | .md .bin |
| `sega-pico` | Sega Pico | 16-bit | Sega | pico, segapico | — | .bin |
| `sega-cd` | Sega CD / Mega-CD | 16-bit | Sega | segacd, megacd, megacdjp | — | .cue .chd .iso .m3u .bin |
| `sega-32x` | 32X | 32/64-bit | Sega | sega32x, sega32xna, sega32xjp, 32x | .32x | .bin |
| `saturn` | Saturn | 32/64-bit | Sega | saturn, saturnjp | — | .cue .chd .iso .m3u .ccd .mds .toc .bin |
| `dreamcast` | Dreamcast | 128-bit | Sega | dreamcast | — | .cdi .gdi .chd .cue .m3u .iso |
| `naomi` | NAOMI | Arcade | Sega | naomi, naomi2, naomigd, NAOMI GD-ROM | — | .bin .dat .lst .chd .gdi |
| `atomiswave` | Atomiswave | Arcade | Sammy | atomiswave | — | .bin .dat .lst |
| `sega-model-2` | Sega Model 2 | Arcade | Sega | model2 | — | — |
| `sega-model-3` | Sega Model 3 | Arcade | Sega | model3 | — | — |
| `sega-st-v` | Sega Titan Video (ST-V) | Arcade | Sega | stv, Titan Video | — | — |
| `triforce` | Triforce | Arcade | Various | triforce | — | .iso .gcm .ciso .rvz |
| `playstation` | PlayStation | 32/64-bit | Sony | psx, ps1, playstation, psone | — | .cue .chd .pbp .m3u .iso .img .ecm .mdf .mds .ccd .toc .bin |
| `playstation-2` | PlayStation 2 | 128-bit | Sony | ps2, PlayStation 2 | — | .iso .chd .cso .zso .gz .isz .nrg .mdf .img .bin .cue .elf |
| `playstation-3` | PlayStation 3 | HD era | Sony | ps3, PlayStation 3 | .ps3folder | .iso .pkg |
| `psp` | PSP | 128-bit | Sony | psp, PlayStation Portable | — | .iso .cso .zso .pbp .chd .elf |
| `ps-vita` | PS Vita | HD era | Sony | psvita, PlayStation Vita | .vpk | .pkg |
| `xbox` | Xbox | 128-bit | Microsoft | xbox | .xiso .xbe | .iso .cci |
| `xbox-360` | Xbox 360 | HD era | Microsoft | xbox360 | .zar | .iso .xex |
| `msx` | MSX | Computer | Microsoft | msx, msx1, msx2, msxturbor | .mx1 .mx2 .di1 .di2 .fd1 .fd2 .xsa .ri | .dmk .rom .dsk .cas |
| `pc-engine` | TurboGrafx-16 / PC Engine | 16-bit | NEC | pcengine, tg16, TurboGrafx 16 | .pce | — |
| `supergrafx` | SuperGrafx | 16-bit | NEC | supergrafx | .sgx | — |
| `pc-engine-cd` | TurboGrafx-CD / PC Engine CD | 16-bit | NEC | pcenginecd, tg-cd, TurboGrafx CD | — | .cue .chd .ccd .m3u .toc .img .iso |
| `pc-fx` | PC-FX | 32/64-bit | NEC | pcfx | — | .cue .chd .ccd .m3u .toc |
| `pc-88` | PC-8800 series | Computer | NEC | pc88, pc8800, pc8801 | .t88 .cmt .u88 | .d88 .88d |
| `pc-98` | PC-9800 series | Computer | NEC | pc98, pc9800, pc9801 | .d98 .98d .hdi .nhd .thd | .fdi .hdm .fdd .tfd .hdd .d88 .88d .2hd .dup .xdf |
| `neo-geo-cd` | Neo Geo CD | 32/64-bit | SNK | neogeocd, neogeocdjp | — | .cue .chd .iso |
| `neo-geo-pocket` | Neo Geo Pocket | 16-bit | SNK | ngp, Neo Geo Pocket | .ngp | — |
| `neo-geo-pocket-color` | Neo Geo Pocket Color | 16-bit | SNK | ngpc, Neo Geo Pocket Color | .ngc .ngpc .npc | — |
| `wonderswan` | WonderSwan | 16-bit | Bandai | wonderswan, wswan | .ws | — |
| `wonderswan-color` | WonderSwan Color | 16-bit | Bandai | wonderswancolor, wswanc, SwanCrystal | .wsc | — |
| `pocket-challenge-v2` | Pocket Challenge V2 | 16-bit | Benesse | pocketchallengev2, pcv2 | .pc2 | — |
| `atari-2600` | Atari 2600 | 8-bit | Atari | atari2600, 2600 | .a26 | .bin |
| `atari-5200` | Atari 5200 | 8-bit | Atari | atari5200, 5200 | .a52 | .bin .car |
| `atari-7800` | Atari 7800 | 8-bit | Atari | atari7800, 7800 | .a78 | .bin |
| `atari-8bit` | Atari 8-bit computers | Computer | Atari | atari800, atarixe, atarixl | .atr .atx .xfd | .xex .car .cas .com .bin .rom |
| `atari-st` | Atari ST | Computer | Atari | atarist | .msa .stx | .st .dim .ipf |
| `atari-lynx` | Atari Lynx | 16-bit | Atari | atarilynx, lynx | .lyx | .lnx |
| `atari-jaguar` | Atari Jaguar | 32/64-bit | Atari | atarijaguar, jaguar | .j64 .jag .cof | .abs .prg .rom .bin |
| `atari-jaguar-cd` | Atari Jaguar CD | 32/64-bit | Atari | atarijaguarcd, jaguarcd | — | .cdi .cue .chd |
| `3do` | 3DO | 32/64-bit | Various | 3do, 3DO Interactive Multiplayer | — | .iso .chd .cue .bin |
| `cd-i` | Philips CD-i | 32/64-bit | Philips | cdimono1, cdi | — | .chd .cue .iso |
| `colecovision` | ColecoVision | 8-bit | Coleco | colecovision, coleco | .col .cv | .bin .rom |
| `coleco-adam` | Coleco Adam | Computer | Coleco | adam, Coleco Adam | .ddp | .dsk .wav |
| `intellivision` | Intellivision | 8-bit | Mattel | intellivision, intv | .int | .bin .rom |
| `odyssey-2` | Odyssey² / Videopac | 8-bit | Magnavox | odyssey2, videopac, Videopac G7000 | — | .bin |
| `vectrex` | Vectrex | 8-bit | GCE | vectrex | .vec | .gam .bin |
| `channel-f` | Channel F | 8-bit | Fairchild | channelf | .chf | .bin |
| `astrocade` | Bally Astrocade | 8-bit | Bally | astrocde, astrocade | — | .bin |
| `arcadia-2001` | Arcadia 2001 | 8-bit | Emerson | arcadia, Arcadia 2001 | .tvc | .bin |
| `creativision` | CreatiVision | 8-bit | VTech | crvision, creativision | — | .bin .rom |
| `v-smile` | V.Smile | 16-bit | VTech | vsmile | — | .bin |
| `super-cassette-vision` | Super Cassette Vision | 8-bit | Epoch | scv, Super Cassette Vision | — | .bin |
| `casio-pv-1000` | Casio PV-1000 | 8-bit | Casio | pv1000 | — | .bin |
| `super-acan` | Super A'Can | 16-bit | Funtech | supracan, Super A'Can, Super ACan | — | .bin |
| `gamate` | Gamate | 8-bit | Bit Corporation | gamate | — | .bin |
| `game-master` | Game Master | 8-bit | Hartung | gmaster, Game Master | — | .bin |
| `mega-duck` | Mega Duck | 8-bit | Creatronic | megaduck | — | .bin |
| `supervision` | Watara Supervision | 8-bit | Watara | supervision | .sv | .bin |
| `game-com` | Game.com | 8-bit | Tiger | gamecom | — | .tgc |
| `laseractive` | Pioneer LaserActive | 16-bit | Pioneer | laseractive | .mmi | — |
| `laserdisc` | LaserDisc arcade | Arcade | Various | laserdisc, daphne | .dirksimple | — |
| `arcade` | Arcade | Arcade | Various | arcade, mame, fbneo, fba, neogeo, cps, cps1, cps2, cps3, FinalBurn Neo, FinalBurn Alpha | .neo | .chd |
| `pinball` | Pinball tables | Arcade | Various | vpinball, fpinball, Visual Pinball, Future Pinball, pinball | .vpx .vpt .fpt | — |
| `dos` | DOS | Computer | Various | dos, pc, MS-DOS | .dosz | .exe .com .bat .conf .iso .cue .img |
| `windows` | Windows PC | Computer | Microsoft | windows, pcwindows, win, windows9x, windows3x, Windows 95 | — | .exe .bat .desktop .steam .epic .gog .amazon .pcgame |
| `amiga` | Amiga | Computer | Commodore | amiga, amiga500, amiga600, amiga1200 | .adz .dms .hdz | .adf .ipf .hdf .lha .rp9 .uae .fdi |
| `amiga-cd32` | Amiga CD32 | 32/64-bit | Commodore | amigacd32, cd32 | — | .cue .chd .iso .ccd .mds .nrg |
| `cdtv` | Commodore CDTV | Computer | Commodore | cdtv | — | .cue .chd .iso .ccd .nrg |
| `c64` | Commodore 64 | Computer | Commodore | c64, Commodore 64 | .d71 .d81 .g64 .g41 .x64 .p64 .t64 .p00 .d2m .d4m .dhd .dnp .m2i .d6z .d7z .d8z .g4z .g6z .x6z .nbz .cvt | .d64 .d80 .d82 .prg .crt .tap .nib .lnx .rp9 |
| `vic-20` | VIC-20 | Computer | Commodore | vic20 | .a0 .b0 | .crt .d64 .prg .tap |
| `commodore-plus4` | Commodore Plus/4 | Computer | Commodore | plus4, c16 | — | .d64 .prg .tap .crt |
| `commodore-pet` | Commodore PET | Computer | Commodore | pet | — | .d64 .d80 .d82 .prg .tap |
| `zx-spectrum` | ZX Spectrum | Computer | Sinclair | zxspectrum, spectrum, zxnext | .z80 .szx .pzx .rzx .trd .scl .udi .opd | .sna .tzx .tap .dsk .mgt .hdf |
| `zx81` | ZX81 | Computer | Sinclair | zx81 | — | .p .tzx |
| `amstrad-cpc` | Amstrad CPC | Computer | Amstrad | amstradcpc, cpc, gx4000 | .cdt .cdc .cpr | .sna .dsk .tzx |
| `apple-ii` | Apple II | Computer | Apple | apple2, appleii | .do | .po .nib .woz .dsk .2mg .2img |
| `apple-iigs` | Apple IIGS | Computer | Apple | apple2gs, appleiigs | — | .2mg .2img .po .woz |
| `macintosh` | Classic Macintosh | Computer | Apple | macintosh, mac, Classic Mac | — | .dsk .img |
| `bbc-micro` | BBC Micro | Computer | Acorn | bbcmicro, bbc | — | .ssd .dsd .uef .adl .adm .ads .adf |
| `acorn-electron` | Acorn Electron | Computer | Acorn | electron, Acorn Electron | — | .uef .ssd .dsd .csw .adl .adm .ads |
| `acorn-archimedes` | Acorn Archimedes | Computer | Acorn | archimedes, Acorn Archimedes | .apd .jfd | .adf .adl .adm .ads .ssd .dsd |
| `tandy-coco` | TRS-80 Color Computer | Computer | Tandy | coco, trs80coco, Color Computer | — | .ccc .cas .dsk .rom |
| `trs-80` | TRS-80 | Computer | Tandy | trs-80 | — | .cmd .cas .dsk .dmk |
| `dragon` | Dragon 32/64 | Computer | Dragon Data | dragon32, dragon64, dragon, tanodragon | .vdk | .cas .ccc .dsk .rom |
| `pc-6000` | PC-6000 series | Computer | NEC | pc6001, pc6000 | .p6 | .cas |
| `fm-7` | Fujitsu FM-7 | Computer | Fujitsu | fm7 | .t77 .d77 | .d88 |
| `fm-towns` | Fujitsu FM Towns | Computer | Fujitsu | fmtowns | — | .cue .chd .iso .cdr |
| `sharp-x1` | Sharp X1 | Computer | Sharp | x1, Sharp X1 | .2d .dx1 | .d88 .88d .tfd .2hd .hdm .xdf .dup .tap |
| `sharp-x68000` | Sharp X68000 | Computer | Sharp | x68000, x68k | — | .dim .xdf .hdf .hdm .2hd .d88 .88d .dup .img |
| `thomson` | Thomson MO/TO | Computer | Thomson | thomson, moto, to8, mo5 | .k7 .m5 .m7 .sap | .fd .rom |
| `oric` | Oric | Computer | Tangerine | oric | .ort | .tap .dsk .wav |
| `sam-coupe` | SAM Coupé | Computer | MGT | samcoupe | .sad .sbt | .mgt .dsk |
| `spectravideo` | Spectravideo | Computer | Spectravideo | spectravideo, svi | — | .cas .dsk .rom |
| `ti-99` | TI-99/4A | Computer | Texas Instruments | ti99, ti994a | .rpk | — |
| `palm-os` | Palm OS | Handheld PDA | Palm | palm, palmos | .prc .pqa | — |
| `j2me` | Java ME phones | Handheld PDA | Various | j2me, javame | — | .jar |
| `symbian` | Symbian / N-Gage | Handheld PDA | Various | symbian, ngage, Nokia N-Gage, eka2l1 | — | .json |
| `chip-8` | CHIP-8 | Engine | Various | chip8, schip, xochip | .c8 .ch8 .ch10 .c8b .c8h .c8e .c8x .sc8 .mc8 .xo8 | — |
| `pico-8` | PICO-8 | Engine | Lexaloffle | pico8 | .p8 | .png |
| `tic-80` | TIC-80 | Engine | Various | tic80 | .tic | — |
| `wasm-4` | WASM-4 | Engine | Various | wasm4 | — | .wasm |
| `lowres-nx` | LowRes NX | Engine | Various | lowresnx | .nx | — |
| `uzebox` | Uzebox | Engine | Various | uzebox | .uze | — |
| `vircon32` | Vircon32 | Engine | Various | vircon32 | .v32 | — |
| `arduboy` | Arduboy | Engine | Various | arduboy | .arduboy | .hex |
| `scummvm` | ScummVM games | Engine | Various | scummvm, scumm | .scummvm .svm | — |
| `doom` | Doom engine | Engine | Various | doom, prboom | .iwad .pwad .pk4 | .wad .pk3 |
| `quake` | Quake engine | Engine | Various | quake | — | .pak .pk3 |
| `openbor` | OpenBOR | Engine | Various | openbor | .openbor | .pak |
| `easyrpg` | EasyRPG (RPG Maker 2000/2003) | Engine | Various | easyrpg, rpgmaker | .easyrpg | — |
| `love` | LÖVE | Engine | Various | love, love2d | — | .love |
| `lutro` | Lutro | Engine | Various | lutro | .lutro | .lua |
| `chailove` | ChaiLove | Engine | Various | chailove | .chailove | — |
| `z-machine` | Z-machine (Infocom) | Engine | Various | zmachine, infocom | .z1 .z2 .z3 .z4 .z5 .z6 .z7 .z8 .zblorb .zlb | .dat |
| `flash` | Adobe Flash | Engine | Various | flash | .swf | — |

137 systems. Every single-system extension belongs to exactly one system (checked when generated). Open under DOC-27.05: genre in the scraper contract, and the video/manual source terms review.
