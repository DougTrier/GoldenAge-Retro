/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.Locale

/** Why a file is not a game. Ignored files stay in the published build and are listed, never removed (INV-155). */
internal enum class NonGameGroup {
    SystemFile, Image, Document, Save, Shader, Configuration, DiscSubchannel, Music, Video, Installer, Playlist, Shortcut,
    /** A system's or emulator's firmware (list 2): never a game, whatever folder it is in (Doug, 2026-09-27). */
    Bios,
    /**
     * A console game's own data inside its folder (list 4): a PS3 or PSP game copied as a folder (`PS3_GAME`, `USRDIR`)
     * and the PS3 marker files beside it. The folder is one game; its thousands of files are none (Thor, 2026-10-25).
     */
    GameData,
    /**
     * A CloneCD file beside its own disc's sheet (list 5, INV-807): a `.ccd` whose folder holds a `.cue` of the same
     * name, or an `.img` whose folder holds a `.ccd` of the same name and no such `.cue`. One disc is one game.
     */
    DiscCompanion,
}

/**
 * Shipped non-game file list, version 1 (IMPLEMENTATION-BASELINE-19). A file here is ignored rather than reviewed,
 * unless the nearest recognised system folder's system natively uses its extension (PICO-8 `.png`, tape `.wav`).
 * No single-system game extension, disc descriptor, track or archive is ever listed; a unit test enforces that.
 */
internal object NonGameFiles {
    /** 3: Android media markers (baseline407). 4: console game data folders and PS3 markers (INV-611). Each version
     *  invalidates previous list-derived classification on rescan. */
    /** 5: CloneCD companions (INV-807). 6: reserved pending names are not published games (INV-101, baseline1201). */
    /** 7: emulator save metadata, structured 3DS state and title shader caches are non-game files. */
    /** 8: Switch .cnmt.nca metadata, firmware .nca packs and prod/title key files are non-game files. */
    const val LIST_VERSION: Int = 8

    /** Android's own pending leaf syntax; unrelated dotted or similarly named files are unchanged. */
    private val PENDING_NAME = Regex("(?i)^\\.pending-[0-9]+-[^/]+$")

    /** This is a reserved platform filename, not evidence that its complete bytes were published. */
    fun unpublished(fileName: String): Boolean = PENDING_NAME.matches(fileName)

    /** The same-folder names that could make [fileName] a CloneCD companion (INV-807); empty for any other file. */
    fun companionSiblings(fileName: String): List<String> {
        val dot = fileName.lastIndexOf('.')
        if (dot <= 0) return emptyList()
        val stem = fileName.substring(0, dot)
        return when (fileName.substring(dot + 1).lowercase(java.util.Locale.ROOT)) {
            "ccd" -> listOf("$stem.cue")
            "img" -> listOf("$stem.ccd", "$stem.cue")
            else -> emptyList()
        }
    }

    /**
     * Whether [fileName] is a CloneCD companion of a disc in the same folder (INV-807), given which of its
     * [companionSiblings] that folder holds ([present], compared without case). Found on the Thor: Doug's PC Engine CD
     * sets (`.cue`, `.ccd`, `.img`, `.sub`) showed each game twice, its `.cue` and its `.ccd`.
     */
    fun discCompanion(fileName: String, present: Set<String>): Boolean {
        val held = present.map { it.lowercase(java.util.Locale.ROOT) }.toSet()
        val dot = fileName.lastIndexOf('.')
        if (dot <= 0) return false
        val stem = fileName.substring(0, dot).lowercase(java.util.Locale.ROOT)
        return when (fileName.substring(dot + 1).lowercase(java.util.Locale.ROOT)) {
            "ccd" -> "$stem.cue" in held
            "img" -> "$stem.ccd" in held && "$stem.cue" !in held
            else -> false
        }
    }

    /** Exact names operating systems leave behind, compared in lower case. */
    val SYSTEM_NAMES: Set<String> = setOf(".ds_store", "thumbs.db", "desktop.ini", ".localized", ".nomedia")

    /**
     * Firmware by the names dump sets and emulators give it: the "[BIOS]" tag No-Intro and Redump put first, and the
     * well-known BIOS file names emulators ask for. A folder named `bios` holds firmware too ([PlatformRecognition.nonGame]).
     */
    const val BIOS_TAG: String = "[bios]"
    val BIOS_NAMES: Set<String> = setOf(
        "scph1001.bin", "scph5500.bin", "scph5501.bin", "scph5502.bin", "scph7001.bin", "scph7502.bin", "scph101.bin",
        "scph39001.bin", "scph77001.bin", "psxonpsp660.bin", "ps1_rom.bin", "gba_bios.bin", "gb_bios.bin", "gbc_bios.bin",
        "sgb_bios.bin", "bios7.bin", "bios9.bin", "firmware.bin", "dc_boot.bin", "dc_flash.bin", "syscard1.pce",
        "syscard2.pce", "syscard3.pce", "disksys.rom", "5200.rom", "7800 bios (u).rom", "lynxboot.img", "bios_cd_u.bin",
        "bios_cd_e.bin", "bios_cd_j.bin", "saturn_bios.bin", "sega_101.bin", "mpr-17933.bin", "neogeo.zip", "kick34005.a500",
        "kick40068.a1200", "panafz10.bin", "bios.min", "sl_bios.bin", "scpu_bios.bin",
        "prod.keys", "title.keys",
    )

    /** macOS writes `._name` companions beside every copied file on FAT/exFAT cards; `._Game.sfc` is not a game. */
    const val APPLE_DOUBLE_PREFIX: String = "._"

    val EXTENSIONS: Map<String, NonGameGroup> = buildMap {
        fun group(g: NonGameGroup, list: String) = list.split(' ').forEach { check(put(it, g) == null) { "Listed twice: $it" } }
        group(NonGameGroup.Image, ".png .jpg .jpeg .gif .bmp .webp .tif .tiff .ico .heic")
        group(NonGameGroup.Document, ".txt .nfo .diz .md .pdf .doc .docx .rtf .odt .htm .html")
        group(NonGameGroup.Save, ".sav .srm .sra .fla .eep .mpk .dsv .mcr .mcd .bess .sta .p2s .state " +
            (1..9).joinToString(" ") { ".state$it" } + " " + (0..9).joinToString(" ") { ".st$it" } + " " +
            (1..9).joinToString(" ") { ".ds$it" })
        group(NonGameGroup.Shader, ".cg .cgp .glsl .glslp .hlsl .slang .slangp")
        group(NonGameGroup.Configuration, ".cfg .ini .opt .rmp .dll .so .xml .hsi .lay .nv .json .log")
        group(NonGameGroup.DiscSubchannel, ".sub .sbi")
        group(NonGameGroup.Music, ".sid .psf .minipsf .psf2 .minipsf2 .nsf .nsfe .spc .gsf .minigsf .usf .miniusf .2sf " +
            ".mini2sf .vgm .vgz .mp3 .ogg .flac .m4a .opus .wav")
        group(NonGameGroup.Video, ".mp4 .mkv .avi .webm .mov .ogv")
        group(NonGameGroup.Installer, ".apk .xapk .ipa .obb")
        group(NonGameGroup.Playlist, ".m3u8 .pls")
        group(NonGameGroup.Shortcut, ".lnk .url")
        // Console game metadata, emulator save sidecars, icon animation, sound, disc markers, updates and trophies.
        group(NonGameGroup.GameData, ".sfo .sfb .pam .at3 .pup .trp .metadata")
    }

    /**
     * Folder names a PS3 or PSP game keeps its data in, compared in lower case. RPCS3 boots a game folder from
     * `EBOOT.BIN`, `USRDIR/EBOOT.BIN` or `PS3_GAME/USRDIR/EBOOT.BIN`; everything under them belongs to that one game.
     */
    val GAME_DATA_FOLDERS: Set<String> = setOf("ps3_game", "psp_game", "usrdir", "ps3_update", "tropdir")

    /** The PS3 boot logo each game folder carries; `.dat` alone is too common to list. */
    val GAME_DATA_NAMES: Set<String> = setOf("ps3logo.dat")

    /** The group of a plain file name, before any system-folder override; null when the name may be a game. */
    fun group(fileName: String): NonGameGroup? {
        val lower = fileName.lowercase(Locale.ROOT)
        if (unpublished(fileName) || lower in SYSTEM_NAMES ||
            lower.startsWith(APPLE_DOUBLE_PREFIX)) return NonGameGroup.SystemFile
        if (lower.startsWith(BIOS_TAG) || lower in BIOS_NAMES) return NonGameGroup.Bios
        if (lower in GAME_DATA_NAMES) return NonGameGroup.GameData
        return PlatformRecognition.extensionOf(fileName)?.let(EXTENSIONS::get)
    }
}
