/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.SearchLibrary
import kotlin.math.abs

/**
 * Curated console & sidebar role accent colors (ARGB) so each platform button in the Library sidebar
 * carries a recognizable, harmonious hardware-inspired tint while keeping high text contrast.
 */
internal object PlatformButtonPalette {
    private val BY_KEY: Map<String, Long> = mapOf(
        // Sidebar utility & special shelves
        "favorites" to 0xFFF5C451L,
        "all" to 0xFF5CE1E6L,
        "the-hop" to 0xFFE3C16FL,
        "hidden" to 0xFF94A3B8L,
        "random" to 0xFFE879F9L,
        "android" to 0xFF3DDC84L,
        "provider:android" to 0xFF3DDC84L,
        "native-ports" to 0xFFFB923CL,
        "pc-steam" to 0xFF66C0F4L,
        "provider:steam" to 0xFF66C0F4L,
        "collections" to 0xFF2DD4BFL,
        "discover" to 0xFFA78BFAL,
        "jump-az" to 0xFFF5C451L,
        "device-setup" to 0xFFFBBF24L,
        "unclassified" to 0xFF94A3B8L,

        // Nintendo
        "nes" to 0xFFE63946L,
        "famicom" to 0xFFE63946L,
        "famicom-disk" to 0xFFF59E0BL,
        "super-nintendo" to 0xFF8B5CF6L,
        "satellaview" to 0xFFA78BFAL,
        "nintendo-64" to 0xFF3B82F6L,
        "nintendo-64dd" to 0xFF2563EBL,
        "gamecube" to 0xFF6366F1L,
        "wii" to 0xFF38BDF8L,
        "wii-u" to 0xFF0EA5E9L,
        "switch" to 0xFFEF4444L,
        "gameboy" to 0xFF84CC16L,
        "gameboy-color" to 0xFFA855F7L,
        "gameboy-advance" to 0xFF818CF8L,
        "nintendo-ds" to 0xFF60A5FAL,
        "nintendo-3ds" to 0xFFF43F5EL,
        "virtual-boy" to 0xFFDC2626L,
        "pokemon-mini" to 0xFFFACC15L,

        // Sony PlayStation
        "playstation" to 0xFF94A3B8L,
        "playstation-2" to 0xFF3B82F6L,
        "playstation-3" to 0xFF60A5FAL,
        "psp" to 0xFF38BDF8L,
        "ps-vita" to 0xFF06B6D4L,

        // Sega
        "sg-1000" to 0xFF38BDF8L,
        "master-system" to 0xFF0EA5E9L,
        "game-gear" to 0xFF22D3EEL,
        "mega-drive" to 0xFF2563EBL,
        "genesis" to 0xFF2563EBL,
        "sega-cd" to 0xFF6366F1L,
        "sega-32x" to 0xFFF59E0BL,
        "saturn" to 0xFF818CF8L,
        "dreamcast" to 0xFFF97316L,

        // Microsoft Xbox & PC
        "xbox" to 0xFF22C55EL,
        "xbox-360" to 0xFF4ADE80L,
        "windows" to 0xFF66C0F4L,
        "dos" to 0xFFF59E0BL,
        "scummvm" to 0xFF34D399L,
        "pico-8" to 0xFFF472B6L,

        // Arcade, SNK, NEC, Atari, Classic Computers
        "arcade" to 0xFFEAB308L,
        "mame" to 0xFFEAB308L,
        "fbneo" to 0xFFF59E0BL,
        "neo-geo" to 0xFFFBBF24L,
        "neo-geo-cd" to 0xFFF59E0BL,
        "neo-geo-pocket" to 0xFF38BDF8L,
        "neo-geo-pocket-color" to 0xFFEC4899L,
        "pc-engine" to 0xFFFB923CL,
        "pc-engine-cd" to 0xFFF97316L,
        "supergrafx" to 0xFFEA580CL,
        "atari-2600" to 0xFFEA580CL,
        "atari-5200" to 0xFFF97316L,
        "atari-7800" to 0xFFEF4444L,
        "atari-lynx" to 0xFFF59E0BL,
        "atari-jaguar" to 0xFFDC2626L,
        "atari-st" to 0xFF38BDF8L,
        "wonderswan" to 0xFF2DD4BFL,
        "wonderswan-color" to 0xFF06B6D4L,
        "3do" to 0xFFFACC15L,
        "colecovision" to 0xFFFB923CL,
        "intellivision" to 0xFFD97706L,
        "vectrex" to 0xFF38BDF8L,
        "amiga" to 0xFF14B8A6L,
        "amstrad-cpc" to 0xFF10B981L,
        "atari-8bit" to 0xFFF97316L,
        "commodore-64" to 0xFF818CF8L,
        "c64" to 0xFF818CF8L,
        "msx" to 0xFF38BDF8L,
        "msx2" to 0xFF60A5FAL,
        "zx-spectrum" to 0xFFF43F5EL,
        "odyssey-2" to 0xFFF59E0BL,
        "channel-f" to 0xFFEF4444L,
        "turbografx-16" to 0xFFFB923CL,
        "philips-cdi" to 0xFF8B5CF6L,
        "jaguar" to 0xFFDC2626L,
        "lynx" to 0xFFF59E0BL,
        "n-gage" to 0xFF84CC16L,
        "playdate" to 0xFFFACC15L,
        "j2me" to 0xFF34D399L,
    )

    private val FALLBACKS = longArrayOf(
        0xFF5CE1E6L,
        0xFF60A5FAL,
        0xFFA78BFAL,
        0xFF34D399L,
        0xFFF5C451L,
        0xFFFB923CL,
        0xFFF472B6L,
        0xFF2DD4BFL,
    )

    /** Returns a curated ARGB accent for [key], falling back deterministically for any custom platform ID. */
    fun accentArgb(key: String?): Long? {
        val raw = key?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        BY_KEY[raw]?.let { return it }
        val canonical = SearchLibrary.canonicalSystem(raw)
        BY_KEY[canonical]?.let { return it }
        if (raw.contains("android")) return BY_KEY["android"]
        if (raw.contains("steam") || raw.contains("windows")) return BY_KEY["pc-steam"]
        if (raw.contains("playstation") || raw.contains("psx") || raw.contains("ps2") || raw.contains("ps3")) {
            return BY_KEY["playstation-2"]
        }
        if (raw.contains("xbox")) return BY_KEY["xbox"]
        if (raw.contains("nintendo") || raw.contains("famicom")) return BY_KEY["nes"]
        if (raw.contains("sega") || raw.contains("genesis") || raw.contains("mega-drive")) return BY_KEY["mega-drive"]
        if (raw.contains("atari")) return BY_KEY["atari-2600"]
        if (raw.contains("arcade") || raw.contains("mame") || raw.contains("neo")) return BY_KEY["arcade"]
        return FALLBACKS[abs(canonical.hashCode()) % FALLBACKS.size]
    }
}
