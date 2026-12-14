/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

/**
 * Each Settings tile, by the section key it opens, and the local navigation [destination] that finds it (baseline 521,
 * INV-435). The Settings page names its tiles only by these, so a tile added later must say here how it is found, or why
 * it is not, and `SettingsTileKeyTest` holds every tile to that. [highlightOnly]: a tile whose press leaves the app or
 * reaches the network; finding it only highlights it, and nothing is pressed for the user.
 */
internal enum class SettingsTileKey(
    val key: String,
    val destination: LocalNavigationDestination?,
    val highlightOnly: Boolean = false,
) {
    FOLDERS("folders", LocalNavigationDestination.FOLDERS_TILE),
    ARRANGE("arrange", LocalNavigationDestination.ARRANGE_TILE),
    VOICE("voice", LocalNavigationDestination.VOICE_TILE),
    REVIEW("review", LocalNavigationDestination.REVIEW_TILE),
    IGNORED("ignored", LocalNavigationDestination.IGNORED_TILE),
    // Its press opens Android's Home settings, outside the app; finding it only highlights it (Doug, 2026-10-11: "Yes,
    // highlight Android Home like Artwork"; baseline 524).
    HOME("home", LocalNavigationDestination.HOME_TILE, highlightOnly = true),
    // Its page checks the account over the network as it opens (baseline 248 C1).
    SCRAPER("scraper", LocalNavigationDestination.ARTWORK_TILE, highlightOnly = true),
    COVER_STYLE("cover-style", LocalNavigationDestination.COVER_STYLE_TILE),
    // Not found by search yet: the tile is shown only in a build made with a release source (baseline 495), and the
    // closed catalog has no availability for a build-dependent tile; no such build exists yet (IMP-17.04).
    UPDATES("updates", null),
    HISTORY("history", LocalNavigationDestination.HISTORY_TILE),
    GRAPHICS("graphics", LocalNavigationDestination.GRAPHICS_TILE),
    PANELS("panels", LocalNavigationDestination.PANELS_TILE),
    // Its page checks the account over the network as it opens, like Artwork.
    RETRO_ACHIEVEMENTS("retroachievements", LocalNavigationDestination.RETRO_ACHIEVEMENTS_TILE, highlightOnly = true),
    // Opening it reads only the kept list; Steam is asked on Refresh games.
    STEAM("steam", LocalNavigationDestination.STEAM_TILE),
    STORAGE("storage", LocalNavigationDestination.STORAGE_TILE),
    CUSTOM_SOURCE("custom-source", LocalNavigationDestination.CUSTOM_SOURCE_TILE),
    APPEARANCE("appearance", LocalNavigationDestination.APPEARANCE_TILE),
    BACKUP("backup", LocalNavigationDestination.BACKUP_TILE),
    RECORDINGS("recordings", LocalNavigationDestination.RECORDINGS_TILE),
    TRANSFER("transfer", LocalNavigationDestination.TRANSFER_TILE),
    ADVANCED("advanced", LocalNavigationDestination.ADVANCED_TILE),
    // BIOS files (baseline 1051): which BIOS files the device has for the Library's systems.
    BIOS("bios", LocalNavigationDestination.BIOS_TILE),
    // Share Goldenage (IMP-32.17, baseline 1062): put Goldenage on another Android device without the internet.
    SHARE("share", LocalNavigationDestination.SHARE_TILE),
    // Guided device setup wizard (INV-912 to INV-919): emulators, controller mappings, ROMs, BIOS & scan.
    DEVICE_SETUP("device-setup", LocalNavigationDestination.DEVICE_SETUP_TILE),
    // Mechanical Typewriter Keyboard & Android IME fallback under Device & Controls.
    KEYBOARD("keyboard", LocalNavigationDestination.KEYBOARD_TILE),
    ;

    /** The Settings section a navigation landing opens: this tile's own, or none when the tile is only highlighted. */
    val landingSection: String get() = if (highlightOnly) "" else key

    /** The tile a navigation landing highlights, or null when its section opens instead. */
    val landingHighlight: String? get() = if (highlightOnly) key else null

    /** The tiles and how each is found. */
    companion object {
        /** The tile [destination] finds, or null for a page. */
        fun of(destination: LocalNavigationDestination): SettingsTileKey? = entries.firstOrNull { it.destination == destination }
    }
}
