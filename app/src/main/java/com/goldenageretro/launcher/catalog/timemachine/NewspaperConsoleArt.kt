/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog.timemachine

import com.goldenageretro.persistence.SearchLibrary

/** Authentic era-defining engraved console pair for Page 1's masthead lead art box. */
internal data class EraHardwareShowcase(
    val leftAsset: String,
    val rightAsset: String,
    val caption: String,
)

/**
 * Deterministic resolver mapping canonical platform IDs, almanac hardware names, and historical years
 * to authentic sepia-engraved newspaper console illustrations under
 * `assets/time-machine/newspaper/consoles/<key>.webp` (never mislabeling a PS3 or Flash game with an NES).
 */
internal object NewspaperConsoleArt {
    private const val DIR = "time-machine/newspaper/consoles"
    private val NES_WORD_RE = Regex("""\bnes\b""")
    private val GBA_WORD_RE = Regex("""\bgba\b""")

    private fun console(key: String): String = "$DIR/$key.webp"

    private val PLATFORM_TO_ASSET: Map<String, String> = mapOf(
        // First & second generation
        "odyssey" to console("odyssey_1972"),
        "odyssey-2" to console("odyssey_2"),
        "channel-f" to console("channel_f"),
        "astrocade" to console("astrocade"),
        "atari-2600" to console("atari_2600"),
        "atari-5200" to console("atari_5200"),
        "atari-7800" to console("atari_7800"),
        "intellivision" to console("intellivision"),
        "colecovision" to console("colecovision"),
        // Nintendo home consoles
        "nes" to console("nes"),
        "famicom" to console("famicom"),
        "famicom-disk" to console("famicom"),
        "super-nintendo" to console("snes"),
        "satellaview" to console("super_famicom"),
        "sufami-turbo" to console("super_famicom"),
        "nintendo-64" to console("n64"),
        "nintendo-64dd" to console("n64dd"),
        "gamecube" to console("gamecube"),
        "wii" to console("wii"),
        "wii-u" to console("wii_u"),
        "switch" to console("switch"),
        "switch-2" to console("switch_2"),
        // Nintendo handhelds
        "game-and-watch" to console("game_and_watch"),
        "gameboy" to console("gameboy"),
        "gameboy-color" to console("gameboy_color"),
        "gameboy-advance" to console("gba"),
        "nintendo-ds" to console("nds"),
        "nintendo-3ds" to console("n3ds"),
        "virtual-boy" to console("virtual_boy"),
        "pokemon-mini" to console("gameboy"),
        // Sega consoles & handhelds
        "sg-1000" to console("sg_1000"),
        "master-system" to console("master_system"),
        "game-gear" to console("game_gear"),
        "mega-drive" to console("genesis"),
        "genesis" to console("genesis"),
        "sega-pico" to console("genesis"),
        "sega-cd" to console("sega_cd"),
        "sega-32x" to console("sega_32x"),
        "saturn" to console("saturn"),
        "dreamcast" to console("dreamcast"),
        // Sony PlayStation family
        "playstation" to console("ps1"),
        "playstation-2" to console("ps2"),
        "playstation-3" to console("ps3"),
        "playstation-4" to console("ps4"),
        "playstation-5" to console("ps5"),
        "psp" to console("psp"),
        "ps-vita" to console("ps_vita"),
        // Microsoft Xbox family
        "xbox" to console("xbox"),
        "xbox-360" to console("xbox_360"),
        "xbox-one" to console("xbox_one"),
        "xbox-series" to console("xbox_series_x"),
        // NEC, SNK, Bandai, Atari handhelds & 32-bit era
        "pc-engine" to console("pc_engine"),
        "pc-engine-cd" to console("turbografx_16"),
        "supergrafx" to console("pc_engine"),
        "turbografx-16" to console("turbografx_16"),
        "pc-fx" to console("pc_fx"),
        "neo-geo" to console("neo_geo"),
        "neo-geo-cd" to console("neo_geo_cd"),
        "neo-geo-pocket" to console("neo_geo_pocket"),
        "neo-geo-pocket-color" to console("neo_geo_pocket"),
        "wonderswan" to console("wonderswan"),
        "wonderswan-color" to console("wonderswan"),
        "pocket-challenge-v2" to console("wonderswan"),
        "atari-lynx" to console("atari_lynx"),
        "atari-jaguar" to console("atari_jaguar"),
        "atari-jaguar-cd" to console("atari_jaguar"),
        "3do" to console("3do"),
        "cd-i" to console("cd_i"),
        // Arcade systems
        "arcade" to console("arcade"),
        "mame" to console("arcade"),
        "fbneo" to console("arcade"),
        "cps1" to console("arcade"),
        "cps2" to console("arcade"),
        "cps3" to console("arcade"),
        "naomi" to console("arcade_modern"),
        "atomiswave" to console("arcade_modern"),
        "model2" to console("arcade_modern"),
        "model3" to console("arcade_modern"),
        "sega-model-2" to console("arcade_modern"),
        "sega-model-3" to console("arcade_modern"),
        "sega-st-v" to console("arcade_modern"),
        "triforce" to console("arcade_modern"),
        "daphne" to console("arcade"),
        "laserdisc" to console("arcade"),
        "pinball" to console("arcade"),
        // Computers, Flash, Fantasy Consoles & Native PC/Handhelds (honest non-NES hardware!)
        "windows" to console("steam_deck"),
        "android" to console("steam_deck"),
        "dos" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "flash" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "adobe-flash" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "scummvm" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "pico-8" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "tic-80" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "amiga" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "amiga-cd32" to console("cd_i"),
        "cdtv" to console("cd_i"),
        "c64" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "vic-20" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "commodore-plus4" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "commodore-pet" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "atari-8bit" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "atari-st" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "msx" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "msx2" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "pc-6000" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "pc-88" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "pc-98" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "x68000" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "sharp-x68000" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "fm-towns" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "zx-spectrum" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "zx81" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "amstrad-cpc" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "apple-ii" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "apple-iigs" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "macintosh" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "trs-80" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "tandy-coco" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "coleco-adam" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "vectrex" to TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
        "gamate" to console("gameboy"),
        "game-master" to console("gameboy"),
        "mega-duck" to console("gameboy"),
    )

    /** Resolves an engraved console sprite from a canonical platformId and/or display name. */
    fun assetPathForPlatform(platformId: String?, platformName: String? = null): String {
        val rawId = platformId?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (rawId != null) {
            val canonical = runCatching { SearchLibrary.canonicalSystem(rawId) }.getOrDefault(rawId).lowercase()
            PLATFORM_TO_ASSET[canonical]?.let { return it }
            PLATFORM_TO_ASSET[rawId]?.let { return it }
        }
        val name = platformName?.trim()?.takeIf { it.isNotEmpty() }
        if (name != null) return assetPathForSystemName(name)
        return TimeMachineAssetKeys.NP_ILLUS_JOYSTICK
    }

    /** Resolves an engraved console sprite for any almanac/display system name (e.g. "PlayStation 3", "PS3 Slim"). */
    fun assetPathForSystemName(displayName: String): String {
        val n = displayName.trim().lowercase()
        return matchPlayStationOrXbox(n)
            ?: matchNintendo(n)
            ?: matchSegaOrAtari(n)
            ?: matchOtherConsolesAndComputers(n)
            ?: TimeMachineAssetKeys.NP_ILLUS_JOYSTICK
    }

    private fun matchPlayStationOrXbox(n: String): String? = when {
        "ps5 pro" in n || "playstation 5 pro" in n -> console("ps5_pro")
        "ps5" in n || "playstation 5" in n -> console("ps5")
        "ps4 pro" in n || "playstation 4 pro" in n -> console("ps4_pro")
        "ps4" in n || "playstation 4" in n -> console("ps4")
        "ps3 slim" in n || "playstation 3 slim" in n -> console("ps3_slim")
        "ps3" in n || "playstation 3" in n -> console("ps3")
        "ps2" in n || "playstation 2" in n -> console("ps2")
        "vita" in n -> console("ps_vita")
        "psp" in n || "playstation portable" in n -> console("psp")
        "playstation" in n || "psone" in n || "ps1" in n || "psx" in n -> console("ps1")
        "xbox series s" in n -> console("xbox_series_s")
        "xbox series" in n -> console("xbox_series_x")
        "xbox one" in n -> console("xbox_one")
        "xbox 360" in n -> console("xbox_360")
        "xbox" in n -> console("xbox")
        else -> null
    }

    private fun matchNintendo(n: String): String? = when {
        "switch 2" in n -> console("switch_2")
        "switch lite" in n -> console("switch_lite")
        "switch" in n -> console("switch")
        "wii u" in n || "wiiu" in n -> console("wii_u")
        "wii" in n -> console("wii")
        "gamecube" in n -> console("gamecube")
        "64dd" in n -> console("n64dd")
        "nintendo 64" in n || "n64" in n -> console("n64")
        "super famicom" in n -> console("super_famicom")
        "super nintendo" in n || "super nes" in n || "snes" in n -> console("snes")
        "famicom" in n -> console("famicom")
        "nintendo entertainment system" in n || NES_WORD_RE.containsMatchIn(n) -> console("nes")
        "virtual boy" in n -> console("virtual_boy")
        "game & watch" in n || "game and watch" in n -> console("game_and_watch")
        "advance sp" in n || "gba sp" in n -> console("gba_sp")
        "game boy advance" in n || GBA_WORD_RE.containsMatchIn(n) -> console("gba")
        "game boy color" in n || "gbc" in n -> console("gameboy_color")
        "game boy" in n || "gameboy" in n -> console("gameboy")
        "2ds" in n -> console("n2ds")
        "3ds" in n -> console("n3ds")
        "ds lite" in n -> console("nds_lite")
        "nintendo ds" in n || "dsi" in n -> console("nds")
        else -> null
    }

    private fun matchSegaOrAtari(n: String): String? = when {
        "dreamcast" in n -> console("dreamcast")
        "saturn" in n -> console("saturn")
        "32x" in n -> console("sega_32x")
        "sega cd" in n || "mega-cd" in n || "mega cd" in n -> console("sega_cd")
        "genesis" in n || "mega drive" in n -> console("genesis")
        "master system" in n -> console("master_system")
        "sg-1000" in n -> console("sg_1000")
        "game gear" in n -> console("game_gear")
        "jaguar" in n -> console("atari_jaguar")
        "lynx" in n -> console("atari_lynx")
        "7800" in n -> console("atari_7800")
        "5200" in n -> console("atari_5200")
        "2600" in n || "atari vcs" in n -> console("atari_2600")
        "pong" in n || "telstar" in n -> console("pong")
        else -> null
    }

    private fun matchOtherConsolesAndComputers(n: String): String? = when {
        "odyssey 2" in n || "odyssey²" in n || "videopac" in n -> console("odyssey_2")
        "odyssey" in n || "brown box" in n || "sanders" in n -> console("odyssey_1972")
        "channel f" in n -> console("channel_f")
        "astrocade" in n -> console("astrocade")
        "intellivision" in n -> console("intellivision")
        "colecovision" in n -> console("colecovision")
        "turboexpress" in n -> console("turboexpress")
        "turbografx" in n -> console("turbografx_16")
        "pc-fx" in n -> console("pc_fx")
        "pc engine" in n -> console("pc_engine")
        "neo geo pocket" in n -> console("neo_geo_pocket")
        "neo geo cd" in n -> console("neo_geo_cd")
        "neo geo" in n -> console("neo_geo")
        "wonderswan" in n -> console("wonderswan")
        "3do" in n -> console("3do")
        "cd-i" in n -> console("cd_i")
        "ayn thor" in n || "flip 2" in n -> console("n3ds")
        "steam deck" in n || "rog ally" in n || "odin" in n || "retroid" in n || "anbernic" in n ->
            console("steam_deck")
        "arcade" in n || "pinball" in n || "space invaders" in n || "tank" in n ||
            "periscope" in n || "syzygy" in n || "electromechanical" in n -> console("arcade")
        "cassette" in n || "8-track" in n -> TimeMachineAssetKeys.NP_ILLUS_CASSETTE
        "radio" in n -> TimeMachineAssetKeys.NP_ILLUS_BOOMBOX
        "flash" in n || "dos" in n || "windows" in n || "pc" in n || "computer" in n || "macintosh" in n ||
            "apple ii" in n || "commodore" in n || "amiga" in n || "atari 400" in n || "atari 520" in n ||
            "trs-80" in n || "tandy" in n || "altair" in n || "pdp-1" in n || "terminal" in n ||
            "intel 4004" in n || "tv" in n || "trinitron" in n || "vectrex" in n ->
            TimeMachineAssetKeys.NP_ILLUS_CRT_TV
        else -> null
    }

    /** Returns an era-accurate pair of engraved hardware illustrations for Page 1's lead masthead box. */
    fun eraShowcaseForYear(year: Int): EraHardwareShowcase = when {
        year <= 1971 -> EraHardwareShowcase(
            TimeMachineAssetKeys.NP_ILLUS_CRT_TV,
            console("arcade"),
            "Early Computing & Arcade ($year)",
        )
        year <= 1976 -> EraHardwareShowcase(
            console("odyssey_1972"),
            console("pong"),
            "First-Gen Home Hardware ($year)",
        )
        year <= 1982 -> EraHardwareShowcase(
            console("arcade"),
            console("atari_2600"),
            "Arcade & Home Hardware ($year)",
        )
        year <= 1984 -> EraHardwareShowcase(
            console("arcade"),
            console("famicom"),
            "Arcade & 8-Bit Dawn ($year)",
        )
        year <= 1988 -> EraHardwareShowcase(
            console("arcade"),
            console("nes"),
            "Arcade & 8-Bit Hardware ($year)",
        )
        year <= 1990 -> EraHardwareShowcase(
            console("gameboy"),
            console("genesis"),
            "Handheld & 16-Bit Dawn ($year)",
        )
        year <= 1994 -> EraHardwareShowcase(
            console("snes"),
            console("genesis"),
            "16-Bit Hardware Wars ($year)",
        )
        year == 1995 -> EraHardwareShowcase(
            console("ps1"),
            console("saturn"),
            "32-Bit Disc Era ($year)",
        )
        year <= 1998 -> EraHardwareShowcase(
            console("ps1"),
            console("n64"),
            "32/64-Bit Hardware ($year)",
        )
        year == 1999 -> EraHardwareShowcase(
            console("dreamcast"),
            console("gameboy_color"),
            "128-Bit & Handhelds ($year)",
        )
        year == 2000 -> EraHardwareShowcase(
            console("ps2"),
            console("dreamcast"),
            "128-Bit Console Era ($year)",
        )
        year <= 2003 -> EraHardwareShowcase(
            console("ps2"),
            console("gamecube"),
            "Sixth-Gen Hardware ($year)",
        )
        year <= 2005 -> EraHardwareShowcase(
            console("nds"),
            console("psp"),
            "Handheld & HD Dawn ($year)",
        )
        year <= 2010 -> EraHardwareShowcase(
            console("ps3"),
            console("wii"),
            "Seventh-Gen Hardware ($year)",
        )
        year == 2011 -> EraHardwareShowcase(
            console("n3ds"),
            console("ps3_slim"),
            "3D Handheld & HD Era ($year)",
        )
        year == 2012 -> EraHardwareShowcase(
            console("ps_vita"),
            console("wii_u"),
            "Eighth-Gen Dawn ($year)",
        )
        year <= 2016 -> EraHardwareShowcase(
            console("ps4"),
            console("xbox_one"),
            "Eighth-Gen Hardware ($year)",
        )
        year <= 2019 -> EraHardwareShowcase(
            console("switch"),
            console("ps4_pro"),
            "Hybrid & 4K Hardware ($year)",
        )
        year <= 2021 -> EraHardwareShowcase(
            console("ps5"),
            console("xbox_series_x"),
            "Ninth-Gen Hardware ($year)",
        )
        year <= 2024 -> EraHardwareShowcase(
            console("ps5"),
            console("steam_deck"),
            "Ninth-Gen & Handheld PC ($year)",
        )
        else -> EraHardwareShowcase(
            console("switch_2"),
            console("ps5_pro"),
            "Modern Hardware Showcase ($year)",
        )
    }
}
