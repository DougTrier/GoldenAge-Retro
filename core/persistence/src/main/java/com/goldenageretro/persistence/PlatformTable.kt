/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/** One shipped system: what its files are and which folder names mean it. See docs/critical/PLATFORM-TABLE.md. */
internal data class PlatformEntry(
    val platformId: String,
    val displayName: String,
    val era: String,
    /** The system's maker; a folder name may carry it as a prefix ("Sega Genesis"). "Various" never prefixes. */
    val maker: String,
    /** Short conventional names and full readable names, matched exactly after normalisation. */
    val folderNames: List<String>,
    /** Extensions that mean this system and no other. */
    val singleSystemExtensions: List<String>,
    /** Extensions this system uses that other systems or ordinary files also use; only a recognised folder decides them. */
    val sharedExtensions: List<String>,
)

/**
 * Shipped platform table (docs/critical/PLATFORM-TABLE.md): every game system users own, generated from each
 * system's native formats. Curated by what each file format is, not by which emulators accept it. Recognition data
 * only: it never limits what a user may play.
 */
internal object PlatformTable {
    /**
     * 4: the combined "Genesis Mega Drive" folder name (found on Doug's own library, September 25, 2026). 6: a Windows
     * folder's frontend files, Winlator's .desktop shortcuts and GameNative's store ID files (baseline 1082). 7: a
     * GameCube multi-disc playlist (.m3u), launched by Dolphin 2606a on the Thor (INV-792, baseline 1122).
     * 8: EKA2L1 launch JSON belongs to an explicit Symbian folder; ordinary JSON never decides alone.
     * 9: Peanuts Native .nup/.nutshell packages belong to an explicit Switch or Peanuts Native folder.
     */
    const val TABLE_VERSION: Int = 9

    val ENTRIES: List<PlatformEntry> = listOf(
        PlatformEntry("nes", "NES / Famicom", "8-bit", "Nintendo", listOf("nes", "famicom", "nescolor", "Nintendo Entertainment System", "Family Computer"), listOf(".nes", ".nez", ".unf", ".unif"), listOf()),
        PlatformEntry("famicom-disk", "Famicom Disk System", "8-bit", "Nintendo", listOf("fds", "Famicom Disk System", "Family Computer Disk System"), listOf(".fds"), listOf()),
        PlatformEntry("super-nintendo", "Super Nintendo / Super Famicom", "16-bit", "Nintendo", listOf("snes", "sfc", "snesna", "Super Nintendo", "Super Nintendo Entertainment System", "Super Famicom"), listOf(".sfc", ".smc", ".swc", ".fig", ".gd3", ".gd7", ".dx2"), listOf(".bin")),
        PlatformEntry("satellaview", "Satellaview", "16-bit", "Nintendo", listOf("satellaview", "bsx"), listOf(".bs"), listOf()),
        PlatformEntry("sufami-turbo", "SuFami Turbo", "16-bit", "Bandai", listOf("sufami", "SuFami Turbo"), listOf(), listOf(".st")),
        PlatformEntry("nintendo-64", "Nintendo 64", "32/64-bit", "Nintendo", listOf("n64", "n64jp", "Nintendo 64"), listOf(".n64", ".z64", ".v64"), listOf()),
        PlatformEntry("nintendo-64dd", "Nintendo 64DD", "32/64-bit", "Nintendo", listOf("n64dd", "64dd", "Nintendo 64DD"), listOf(".ndd"), listOf(".d64")),
        PlatformEntry("gamecube", "GameCube", "128-bit", "Nintendo", listOf("gc", "gamecube", "ngc"), listOf(), listOf(".gcm", ".iso", ".rvz", ".ciso", ".gcz", ".wia", ".dol", ".elf", ".tgc", ".m3u")),
        PlatformEntry("wii", "Wii", "HD era", "Nintendo", listOf("wii"), listOf(".wbfs"), listOf(".wad", ".iso", ".rvz", ".ciso", ".gcz", ".wia", ".dol", ".elf")),
        PlatformEntry("wii-u", "Wii U", "HD era", "Nintendo", listOf("wiiu"), listOf(".wud", ".wux", ".wua", ".rpx", ".wuhb"), listOf()),
        PlatformEntry("switch", "Nintendo Switch", "HD era", "Nintendo",
            listOf("switch", "Nintendo Switch", "peanutsnative"),
            listOf(".xci", ".nsp", ".nca", ".dnsp", ".dxci", ".nro", ".nso"),
            listOf(".nup", ".nutshell")),
        PlatformEntry("gameboy", "Game Boy", "8-bit", "Nintendo", listOf("gb", "Game Boy", "sgb", "Super Game Boy"), listOf(".gb"), listOf(".dmg", ".bin")),
        PlatformEntry("gameboy-color", "Game Boy Color", "8-bit", "Nintendo", listOf("gbc", "Game Boy Color", "Game Boy Colour"), listOf(".gbc", ".cgb"), listOf()),
        PlatformEntry("gameboy-advance", "Game Boy Advance", "32/64-bit", "Nintendo", listOf("gba", "Game Boy Advance", "Game Boy Advanced"), listOf(".gba", ".agb"), listOf(".srl", ".bin")),
        PlatformEntry("nintendo-ds", "Nintendo DS", "32/64-bit", "Nintendo", listOf("nds", "Nintendo DS"), listOf(".nds", ".dsi", ".ids"), listOf(".srl", ".app")),
        PlatformEntry("nintendo-3ds", "Nintendo 3DS", "HD era", "Nintendo", listOf("n3ds", "3ds", "Nintendo 3DS"), listOf(".3ds", ".3dz", ".cia", ".zcia", ".zcci", ".cxi", ".zcxi", ".3dsx", ".z3dsx"), listOf(".cci", ".app", ".elf")),
        PlatformEntry("virtual-boy", "Virtual Boy", "32/64-bit", "Nintendo", listOf("virtualboy"), listOf(".vboy"), listOf(".vb")),
        PlatformEntry("pokemon-mini", "Pokémon Mini", "8-bit", "Nintendo", listOf("pokemini", "Pokemon Mini"), listOf(".min"), listOf()),
        PlatformEntry("game-and-watch", "Game & Watch", "Handheld LCD", "Nintendo", listOf("gameandwatch", "gw", "Game & Watch", "lcdgames"), listOf(".mgw"), listOf()),
        PlatformEntry("sg-1000", "SG-1000 / SC-3000", "8-bit", "Sega", listOf("sg-1000", "sc3000"), listOf(".sg", ".sc"), listOf()),
        PlatformEntry("master-system", "Master System / Mark III", "8-bit", "Sega", listOf("mastersystem", "markiii", "mark3", "sms"), listOf(".sms"), listOf()),
        PlatformEntry("game-gear", "Game Gear", "8-bit", "Sega", listOf("gamegear"), listOf(".gg"), listOf()),
        PlatformEntry("mega-drive", "Genesis / Mega Drive", "16-bit", "Sega", listOf("genesis", "megadrive", "megadrivejp", "genesismegadrive", "megadrivegenesis"), listOf(".gen", ".smd"), listOf(".md", ".bin")),
        PlatformEntry("sega-pico", "Sega Pico", "16-bit", "Sega", listOf("pico", "segapico"), listOf(), listOf(".bin")),
        PlatformEntry("sega-cd", "Sega CD / Mega-CD", "16-bit", "Sega", listOf("segacd", "megacd", "megacdjp"), listOf(), listOf(".cue", ".chd", ".iso", ".m3u", ".bin")),
        PlatformEntry("sega-32x", "32X", "32/64-bit", "Sega", listOf("sega32x", "sega32xna", "sega32xjp", "32x"), listOf(".32x"), listOf(".bin")),
        PlatformEntry("saturn", "Saturn", "32/64-bit", "Sega", listOf("saturn", "saturnjp"), listOf(), listOf(".cue", ".chd", ".iso", ".m3u", ".ccd", ".mds", ".toc", ".bin")),
        PlatformEntry("dreamcast", "Dreamcast", "128-bit", "Sega", listOf("dreamcast"), listOf(), listOf(".cdi", ".gdi", ".chd", ".cue", ".m3u", ".iso")),
        PlatformEntry("naomi", "NAOMI", "Arcade", "Sega", listOf("naomi", "naomi2", "naomigd", "NAOMI GD-ROM"), listOf(), listOf(".bin", ".dat", ".lst", ".chd", ".gdi")),
        PlatformEntry("atomiswave", "Atomiswave", "Arcade", "Sammy", listOf("atomiswave"), listOf(), listOf(".bin", ".dat", ".lst")),
        PlatformEntry("sega-model-2", "Sega Model 2", "Arcade", "Sega", listOf("model2"), listOf(), listOf()),
        PlatformEntry("sega-model-3", "Sega Model 3", "Arcade", "Sega", listOf("model3"), listOf(), listOf()),
        PlatformEntry("sega-st-v", "Sega Titan Video (ST-V)", "Arcade", "Sega", listOf("stv", "Titan Video"), listOf(), listOf()),
        PlatformEntry("triforce", "Triforce", "Arcade", "Various", listOf("triforce"), listOf(), listOf(".iso", ".gcm", ".ciso", ".rvz")),
        PlatformEntry("playstation", "PlayStation", "32/64-bit", "Sony", listOf("psx", "ps1", "playstation", "psone"), listOf(), listOf(".cue", ".chd", ".pbp", ".m3u", ".iso", ".img", ".ecm", ".mdf", ".mds", ".ccd", ".toc", ".bin")),
        PlatformEntry("playstation-2", "PlayStation 2", "128-bit", "Sony", listOf("ps2", "PlayStation 2"), listOf(), listOf(".iso", ".chd", ".cso", ".zso", ".gz", ".isz", ".nrg", ".mdf", ".img", ".bin", ".cue", ".elf")),
        PlatformEntry("playstation-3", "PlayStation 3", "HD era", "Sony", listOf("ps3", "PlayStation 3"), listOf(".ps3folder"), listOf(".iso", ".pkg")),
        PlatformEntry("psp", "PSP", "128-bit", "Sony", listOf("psp", "PlayStation Portable"), listOf(), listOf(".iso", ".cso", ".zso", ".pbp", ".chd", ".elf")),
        PlatformEntry("ps-vita", "PS Vita", "HD era", "Sony", listOf("psvita", "PlayStation Vita"), listOf(".vpk"), listOf(".pkg")),
        PlatformEntry("xbox", "Xbox", "128-bit", "Microsoft", listOf("xbox"), listOf(".xiso", ".xbe"), listOf(".iso", ".cci")),
        PlatformEntry("xbox-360", "Xbox 360", "HD era", "Microsoft", listOf("xbox360"), listOf(".zar"), listOf(".iso", ".xex")),
        PlatformEntry("msx", "MSX", "Computer", "Microsoft", listOf("msx", "msx1", "msx2", "msxturbor"), listOf(".mx1", ".mx2", ".di1", ".di2", ".fd1", ".fd2", ".xsa", ".ri"), listOf(".dmk", ".rom", ".dsk", ".cas")),
        PlatformEntry("pc-engine", "TurboGrafx-16 / PC Engine", "16-bit", "NEC", listOf("pcengine", "tg16", "TurboGrafx 16"), listOf(".pce"), listOf()),
        PlatformEntry("supergrafx", "SuperGrafx", "16-bit", "NEC", listOf("supergrafx"), listOf(".sgx"), listOf()),
        PlatformEntry("pc-engine-cd", "TurboGrafx-CD / PC Engine CD", "16-bit", "NEC", listOf("pcenginecd", "tg-cd", "TurboGrafx CD"), listOf(), listOf(".cue", ".chd", ".ccd", ".m3u", ".toc", ".img", ".iso")),
        PlatformEntry("pc-fx", "PC-FX", "32/64-bit", "NEC", listOf("pcfx"), listOf(), listOf(".cue", ".chd", ".ccd", ".m3u", ".toc")),
        PlatformEntry("pc-88", "PC-8800 series", "Computer", "NEC", listOf("pc88", "pc8800", "pc8801"), listOf(".t88", ".cmt", ".u88"), listOf(".d88", ".88d")),
        PlatformEntry("pc-98", "PC-9800 series", "Computer", "NEC", listOf("pc98", "pc9800", "pc9801"), listOf(".d98", ".98d", ".hdi", ".nhd", ".thd"), listOf(".fdi", ".hdm", ".fdd", ".tfd", ".hdd", ".d88", ".88d", ".2hd", ".dup", ".xdf")),
        PlatformEntry("neo-geo-cd", "Neo Geo CD", "32/64-bit", "SNK", listOf("neogeocd", "neogeocdjp"), listOf(), listOf(".cue", ".chd", ".iso")),
        PlatformEntry("neo-geo-pocket", "Neo Geo Pocket", "16-bit", "SNK", listOf("ngp", "Neo Geo Pocket"), listOf(".ngp"), listOf()),
        PlatformEntry("neo-geo-pocket-color", "Neo Geo Pocket Color", "16-bit", "SNK", listOf("ngpc", "Neo Geo Pocket Color"), listOf(".ngc", ".ngpc", ".npc"), listOf()),
        PlatformEntry("wonderswan", "WonderSwan", "16-bit", "Bandai", listOf("wonderswan", "wswan"), listOf(".ws"), listOf()),
        PlatformEntry("wonderswan-color", "WonderSwan Color", "16-bit", "Bandai", listOf("wonderswancolor", "wswanc", "SwanCrystal"), listOf(".wsc"), listOf()),
        PlatformEntry("pocket-challenge-v2", "Pocket Challenge V2", "16-bit", "Benesse", listOf("pocketchallengev2", "pcv2"), listOf(".pc2"), listOf()),
        PlatformEntry("atari-2600", "Atari 2600", "8-bit", "Atari", listOf("atari2600", "2600"), listOf(".a26"), listOf(".bin")),
        PlatformEntry("atari-5200", "Atari 5200", "8-bit", "Atari", listOf("atari5200", "5200"), listOf(".a52"), listOf(".bin", ".car")),
        PlatformEntry("atari-7800", "Atari 7800", "8-bit", "Atari", listOf("atari7800", "7800"), listOf(".a78"), listOf(".bin")),
        PlatformEntry("atari-8bit", "Atari 8-bit computers", "Computer", "Atari", listOf("atari800", "atarixe", "atarixl"), listOf(".atr", ".atx", ".xfd"), listOf(".xex", ".car", ".cas", ".com", ".bin", ".rom")),
        PlatformEntry("atari-st", "Atari ST", "Computer", "Atari", listOf("atarist"), listOf(".msa", ".stx"), listOf(".st", ".dim", ".ipf")),
        PlatformEntry("atari-lynx", "Atari Lynx", "16-bit", "Atari", listOf("atarilynx", "lynx"), listOf(".lyx"), listOf(".lnx")),
        PlatformEntry("atari-jaguar", "Atari Jaguar", "32/64-bit", "Atari", listOf("atarijaguar", "jaguar"), listOf(".j64", ".jag", ".cof"), listOf(".abs", ".prg", ".rom", ".bin")),
        PlatformEntry("atari-jaguar-cd", "Atari Jaguar CD", "32/64-bit", "Atari", listOf("atarijaguarcd", "jaguarcd"), listOf(), listOf(".cdi", ".cue", ".chd")),
        PlatformEntry("3do", "3DO", "32/64-bit", "Various", listOf("3do", "3DO Interactive Multiplayer"), listOf(), listOf(".iso", ".chd", ".cue", ".bin")),
        PlatformEntry("cd-i", "Philips CD-i", "32/64-bit", "Philips", listOf("cdimono1", "cdi"), listOf(), listOf(".chd", ".cue", ".iso")),
        PlatformEntry("colecovision", "ColecoVision", "8-bit", "Coleco", listOf("colecovision", "coleco"), listOf(".col", ".cv"), listOf(".bin", ".rom")),
        PlatformEntry("coleco-adam", "Coleco Adam", "Computer", "Coleco", listOf("adam", "Coleco Adam"), listOf(".ddp"), listOf(".dsk", ".wav")),
        PlatformEntry("intellivision", "Intellivision", "8-bit", "Mattel", listOf("intellivision", "intv"), listOf(".int"), listOf(".bin", ".rom")),
        PlatformEntry("odyssey-2", "Odyssey² / Videopac", "8-bit", "Magnavox", listOf("odyssey2", "videopac", "Videopac G7000"), listOf(), listOf(".bin")),
        PlatformEntry("vectrex", "Vectrex", "8-bit", "GCE", listOf("vectrex"), listOf(".vec"), listOf(".gam", ".bin")),
        PlatformEntry("channel-f", "Channel F", "8-bit", "Fairchild", listOf("channelf"), listOf(".chf"), listOf(".bin")),
        PlatformEntry("astrocade", "Bally Astrocade", "8-bit", "Bally", listOf("astrocde", "astrocade"), listOf(), listOf(".bin")),
        PlatformEntry("arcadia-2001", "Arcadia 2001", "8-bit", "Emerson", listOf("arcadia", "Arcadia 2001"), listOf(".tvc"), listOf(".bin")),
        PlatformEntry("creativision", "CreatiVision", "8-bit", "VTech", listOf("crvision", "creativision"), listOf(), listOf(".bin", ".rom")),
        PlatformEntry("v-smile", "V.Smile", "16-bit", "VTech", listOf("vsmile"), listOf(), listOf(".bin")),
        PlatformEntry("super-cassette-vision", "Super Cassette Vision", "8-bit", "Epoch", listOf("scv", "Super Cassette Vision"), listOf(), listOf(".bin")),
        PlatformEntry("casio-pv-1000", "Casio PV-1000", "8-bit", "Casio", listOf("pv1000"), listOf(), listOf(".bin")),
        PlatformEntry("super-acan", "Super A'Can", "16-bit", "Funtech", listOf("supracan", "Super A'Can", "Super ACan"), listOf(), listOf(".bin")),
        PlatformEntry("gamate", "Gamate", "8-bit", "Bit Corporation", listOf("gamate"), listOf(), listOf(".bin")),
        PlatformEntry("game-master", "Game Master", "8-bit", "Hartung", listOf("gmaster", "Game Master"), listOf(), listOf(".bin")),
        PlatformEntry("mega-duck", "Mega Duck", "8-bit", "Creatronic", listOf("megaduck"), listOf(), listOf(".bin")),
        PlatformEntry("supervision", "Watara Supervision", "8-bit", "Watara", listOf("supervision"), listOf(".sv"), listOf(".bin")),
        PlatformEntry("game-com", "Game.com", "8-bit", "Tiger", listOf("gamecom"), listOf(), listOf(".tgc")),
        PlatformEntry("laseractive", "Pioneer LaserActive", "16-bit", "Pioneer", listOf("laseractive"), listOf(".mmi"), listOf()),
        PlatformEntry("laserdisc", "LaserDisc arcade", "Arcade", "Various", listOf("laserdisc", "daphne"), listOf(".dirksimple"), listOf()),
        PlatformEntry("arcade", "Arcade", "Arcade", "Various", listOf("arcade", "mame", "fbneo", "fba", "neogeo", "cps", "cps1", "cps2", "cps3", "FinalBurn Neo", "FinalBurn Alpha"), listOf(".neo"), listOf(".chd")),
        PlatformEntry("pinball", "Pinball tables", "Arcade", "Various", listOf("vpinball", "fpinball", "Visual Pinball", "Future Pinball", "pinball"), listOf(".vpx", ".vpt", ".fpt"), listOf()),
        PlatformEntry("dos", "DOS", "Computer", "Various", listOf("dos", "pc", "MS-DOS"), listOf(".dosz"), listOf(".exe", ".com", ".bat", ".conf", ".iso", ".cue", ".img")),
        PlatformEntry("windows", "Windows PC", "Computer", "Microsoft", listOf("windows", "pcwindows", "win", "windows9x", "windows3x", "Windows 95"), listOf(), listOf(".exe", ".bat", ".desktop", ".steam", ".epic", ".gog", ".amazon", ".pcgame")),
        PlatformEntry("amiga", "Amiga", "Computer", "Commodore", listOf("amiga", "amiga500", "amiga600", "amiga1200"), listOf(".adz", ".dms", ".hdz"), listOf(".adf", ".ipf", ".hdf", ".lha", ".rp9", ".uae", ".fdi")),
        PlatformEntry("amiga-cd32", "Amiga CD32", "32/64-bit", "Commodore", listOf("amigacd32", "cd32"), listOf(), listOf(".cue", ".chd", ".iso", ".ccd", ".mds", ".nrg")),
        PlatformEntry("cdtv", "Commodore CDTV", "Computer", "Commodore", listOf("cdtv"), listOf(), listOf(".cue", ".chd", ".iso", ".ccd", ".nrg")),
        PlatformEntry("c64", "Commodore 64", "Computer", "Commodore", listOf("c64", "Commodore 64"), listOf(".d71", ".d81", ".g64", ".g41", ".x64", ".p64", ".t64", ".p00", ".d2m", ".d4m", ".dhd", ".dnp", ".m2i", ".d6z", ".d7z", ".d8z", ".g4z", ".g6z", ".x6z", ".nbz", ".cvt"), listOf(".d64", ".d80", ".d82", ".prg", ".crt", ".tap", ".nib", ".lnx", ".rp9")),
        PlatformEntry("vic-20", "VIC-20", "Computer", "Commodore", listOf("vic20"), listOf(".a0", ".b0"), listOf(".crt", ".d64", ".prg", ".tap")),
        PlatformEntry("commodore-plus4", "Commodore Plus/4", "Computer", "Commodore", listOf("plus4", "c16"), listOf(), listOf(".d64", ".prg", ".tap", ".crt")),
        PlatformEntry("commodore-pet", "Commodore PET", "Computer", "Commodore", listOf("pet"), listOf(), listOf(".d64", ".d80", ".d82", ".prg", ".tap")),
        PlatformEntry("zx-spectrum", "ZX Spectrum", "Computer", "Sinclair", listOf("zxspectrum", "spectrum", "zxnext"), listOf(".z80", ".szx", ".pzx", ".rzx", ".trd", ".scl", ".udi", ".opd"), listOf(".sna", ".tzx", ".tap", ".dsk", ".mgt", ".hdf")),
        PlatformEntry("zx81", "ZX81", "Computer", "Sinclair", listOf("zx81"), listOf(), listOf(".p", ".tzx")),
        PlatformEntry("amstrad-cpc", "Amstrad CPC", "Computer", "Amstrad", listOf("amstradcpc", "cpc", "gx4000"), listOf(".cdt", ".cdc", ".cpr"), listOf(".sna", ".dsk", ".tzx")),
        PlatformEntry("apple-ii", "Apple II", "Computer", "Apple", listOf("apple2", "appleii"), listOf(".do"), listOf(".po", ".nib", ".woz", ".dsk", ".2mg", ".2img")),
        PlatformEntry("apple-iigs", "Apple IIGS", "Computer", "Apple", listOf("apple2gs", "appleiigs"), listOf(), listOf(".2mg", ".2img", ".po", ".woz")),
        PlatformEntry("macintosh", "Classic Macintosh", "Computer", "Apple", listOf("macintosh", "mac", "Classic Mac"), listOf(), listOf(".dsk", ".img")),
        PlatformEntry("bbc-micro", "BBC Micro", "Computer", "Acorn", listOf("bbcmicro", "bbc"), listOf(), listOf(".ssd", ".dsd", ".uef", ".adl", ".adm", ".ads", ".adf")),
        PlatformEntry("acorn-electron", "Acorn Electron", "Computer", "Acorn", listOf("electron", "Acorn Electron"), listOf(), listOf(".uef", ".ssd", ".dsd", ".csw", ".adl", ".adm", ".ads")),
        PlatformEntry("acorn-archimedes", "Acorn Archimedes", "Computer", "Acorn", listOf("archimedes", "Acorn Archimedes"), listOf(".apd", ".jfd"), listOf(".adf", ".adl", ".adm", ".ads", ".ssd", ".dsd")),
        PlatformEntry("tandy-coco", "TRS-80 Color Computer", "Computer", "Tandy", listOf("coco", "trs80coco", "Color Computer"), listOf(), listOf(".ccc", ".cas", ".dsk", ".rom")),
        PlatformEntry("trs-80", "TRS-80", "Computer", "Tandy", listOf("trs-80"), listOf(), listOf(".cmd", ".cas", ".dsk", ".dmk")),
        PlatformEntry("dragon", "Dragon 32/64", "Computer", "Dragon Data", listOf("dragon32", "dragon64", "dragon", "tanodragon"), listOf(".vdk"), listOf(".cas", ".ccc", ".dsk", ".rom")),
        PlatformEntry("pc-6000", "PC-6000 series", "Computer", "NEC", listOf("pc6001", "pc6000"), listOf(".p6"), listOf(".cas")),
        PlatformEntry("fm-7", "Fujitsu FM-7", "Computer", "Fujitsu", listOf("fm7"), listOf(".t77", ".d77"), listOf(".d88")),
        PlatformEntry("fm-towns", "Fujitsu FM Towns", "Computer", "Fujitsu", listOf("fmtowns"), listOf(), listOf(".cue", ".chd", ".iso", ".cdr")),
        PlatformEntry("sharp-x1", "Sharp X1", "Computer", "Sharp", listOf("x1", "Sharp X1"), listOf(".2d", ".dx1"), listOf(".d88", ".88d", ".tfd", ".2hd", ".hdm", ".xdf", ".dup", ".tap")),
        PlatformEntry("sharp-x68000", "Sharp X68000", "Computer", "Sharp", listOf("x68000", "x68k"), listOf(), listOf(".dim", ".xdf", ".hdf", ".hdm", ".2hd", ".d88", ".88d", ".dup", ".img")),
        PlatformEntry("thomson", "Thomson MO/TO", "Computer", "Thomson", listOf("thomson", "moto", "to8", "mo5"), listOf(".k7", ".m5", ".m7", ".sap"), listOf(".fd", ".rom")),
        PlatformEntry("oric", "Oric", "Computer", "Tangerine", listOf("oric"), listOf(".ort"), listOf(".tap", ".dsk", ".wav")),
        PlatformEntry("sam-coupe", "SAM Coupé", "Computer", "MGT", listOf("samcoupe"), listOf(".sad", ".sbt"), listOf(".mgt", ".dsk")),
        PlatformEntry("spectravideo", "Spectravideo", "Computer", "Spectravideo", listOf("spectravideo", "svi"), listOf(), listOf(".cas", ".dsk", ".rom")),
        PlatformEntry("ti-99", "TI-99/4A", "Computer", "Texas Instruments", listOf("ti99", "ti994a"), listOf(".rpk"), listOf()),
        PlatformEntry("palm-os", "Palm OS", "Handheld PDA", "Palm", listOf("palm", "palmos"), listOf(".prc", ".pqa"), listOf()),
        PlatformEntry("j2me", "Java ME phones", "Handheld PDA", "Various", listOf("j2me", "javame"), listOf(), listOf(".jar")),
        PlatformEntry("symbian", "Symbian / N-Gage", "Handheld PDA", "Various",
            listOf("symbian", "ngage", "Nokia N-Gage", "eka2l1"), listOf(), listOf(".json")),
        PlatformEntry("chip-8", "CHIP-8", "Engine", "Various", listOf("chip8", "schip", "xochip"), listOf(".c8", ".ch8", ".ch10", ".c8b", ".c8h", ".c8e", ".c8x", ".sc8", ".mc8", ".xo8"), listOf()),
        PlatformEntry("pico-8", "PICO-8", "Engine", "Lexaloffle", listOf("pico8"), listOf(".p8"), listOf(".png")),
        PlatformEntry("tic-80", "TIC-80", "Engine", "Various", listOf("tic80"), listOf(".tic"), listOf()),
        PlatformEntry("wasm-4", "WASM-4", "Engine", "Various", listOf("wasm4"), listOf(), listOf(".wasm")),
        PlatformEntry("lowres-nx", "LowRes NX", "Engine", "Various", listOf("lowresnx"), listOf(".nx"), listOf()),
        PlatformEntry("uzebox", "Uzebox", "Engine", "Various", listOf("uzebox"), listOf(".uze"), listOf()),
        PlatformEntry("vircon32", "Vircon32", "Engine", "Various", listOf("vircon32"), listOf(".v32"), listOf()),
        PlatformEntry("arduboy", "Arduboy", "Engine", "Various", listOf("arduboy"), listOf(".arduboy"), listOf(".hex")),
        PlatformEntry("scummvm", "ScummVM games", "Engine", "Various", listOf("scummvm", "scumm"), listOf(".scummvm", ".svm"), listOf()),
        PlatformEntry("doom", "Doom engine", "Engine", "Various", listOf("doom", "prboom"), listOf(".iwad", ".pwad", ".pk4"), listOf(".wad", ".pk3")),
        PlatformEntry("quake", "Quake engine", "Engine", "Various", listOf("quake"), listOf(), listOf(".pak", ".pk3")),
        PlatformEntry("openbor", "OpenBOR", "Engine", "Various", listOf("openbor"), listOf(".openbor"), listOf(".pak")),
        PlatformEntry("easyrpg", "EasyRPG (RPG Maker 2000/2003)", "Engine", "Various", listOf("easyrpg", "rpgmaker"), listOf(".easyrpg"), listOf()),
        PlatformEntry("love", "LÖVE", "Engine", "Various", listOf("love", "love2d"), listOf(), listOf(".love")),
        PlatformEntry("lutro", "Lutro", "Engine", "Various", listOf("lutro"), listOf(".lutro"), listOf(".lua")),
        PlatformEntry("chailove", "ChaiLove", "Engine", "Various", listOf("chailove"), listOf(".chailove"), listOf()),
        PlatformEntry("z-machine", "Z-machine (Infocom)", "Engine", "Various", listOf("zmachine", "infocom"), listOf(".z1", ".z2", ".z3", ".z4", ".z5", ".z6", ".z7", ".z8", ".zblorb", ".zlb"), listOf(".dat")),
        PlatformEntry("flash", "Adobe Flash", "Engine", "Various", listOf("flash"), listOf(".swf"), listOf()),
    )

    val BY_ID: Map<String, PlatformEntry> = ENTRIES.associateBy { it.platformId }
}
