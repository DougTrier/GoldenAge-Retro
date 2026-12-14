/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.hardware.NavigationKind

/**
 * The closed set of places local navigation can name (IMP-28.08, baseline 128; baseline 284; baselines 521 and 524):
 * the five pages and the ten searchable Goldenage Settings tiles, each with its stable [kind] and [key], its shipped
 * [label] and its shipped [aliases]. Data only: naming a destination opens, changes or checks nothing. Artwork names the
 * Goldenage Settings tile, never the scraper page; Android Home names its tile, never Android's Home settings (Doug,
 * 2026-10-11); Game cover style names its Settings tile, never a style value; manual topics and anything unshipped are
 * not here. Which tile each setting finds is [SettingsTileKey.destination].
 */
internal enum class LocalNavigationDestination(
    /** Page or setting. */
    val kind: NavigationKind,
    /** The stable key under [kind]'s prefix. */
    val key: String,
    /** The shipped label's string resource. */
    val label: Int,
    /** The shipped aliases' string-array resource. */
    val aliases: Int,
    /** Shown only while the library is available. */
    val needsLibrary: Boolean = false,
    /** Shown only while review is available too. */
    val needsReview: Boolean = false,
) {
    BBS_PAGE(NavigationKind.PAGE, "page.bbs", R.string.bbs_tab, R.array.navigation_aliases_bbs),
    LIBRARY_PAGE(NavigationKind.PAGE, "page.library", R.string.library, R.array.navigation_aliases_library),
    APPS_PAGE(NavigationKind.PAGE, "page.apps", R.string.apps, R.array.navigation_aliases_apps),
    SETTINGS_PAGE(NavigationKind.PAGE, "page.settings", R.string.settings, R.array.navigation_aliases_settings),
    MANUAL_PAGE(NavigationKind.PAGE, "page.manual", R.string.manual, R.array.navigation_aliases_manual),
    FOLDERS_TILE(NavigationKind.SETTING, "setting.folders", R.string.folders_tile, R.array.navigation_aliases_folders,
        needsLibrary = true),
    ARRANGE_TILE(NavigationKind.SETTING, "setting.arrange", R.string.arrange_title, R.array.navigation_aliases_arrange),
    VOICE_TILE(NavigationKind.SETTING, "setting.voice", R.string.voice_title, R.array.navigation_aliases_voice,
        needsLibrary = true),
    REVIEW_TILE(NavigationKind.SETTING, "setting.review", R.string.review_title, R.array.navigation_aliases_review,
        needsLibrary = true, needsReview = true),
    IGNORED_TILE(NavigationKind.SETTING, "setting.ignored", R.string.ignored_open, R.array.navigation_aliases_ignored,
        needsLibrary = true, needsReview = true),
    ARTWORK_TILE(NavigationKind.SETTING, "setting.artwork", R.string.scraper_title, R.array.navigation_aliases_artwork),
    ADVANCED_TILE(NavigationKind.SETTING, "setting.advanced", R.string.advanced, R.array.navigation_aliases_advanced),
    // Appended (baseline 284): always exposed like the shipped tile, whose page offers Retry when its store is away.
    COVER_STYLE_TILE(NavigationKind.SETTING, "setting.cover-style", R.string.cover_style_tile_title_283,
        R.array.navigation_aliases_cover_style_284),
    // Appended (baseline 521, INV-435): Play history's tile (baseline 497), so it can be found like the others.
    HISTORY_TILE(NavigationKind.SETTING, "setting.history", R.string.history497_tile_title,
        R.array.navigation_aliases_history_521),
    // Appended (baseline 524; Doug, 2026-10-11: "Yes, highlight Android Home like Artwork"): its tile is only highlighted.
    HOME_TILE(NavigationKind.SETTING, "setting.home", R.string.tile_home, R.array.navigation_aliases_home_524),
    // Appended (IMP-04, decision 17e): the Graphics page.
    GRAPHICS_TILE(NavigationKind.SETTING, "setting.graphics", R.string.graphics550_tile, R.array.navigation_aliases_graphics_550),
    // Appended (IMP-26.07): the optional Library panels.
    PANELS_TILE(NavigationKind.SETTING, "setting.panels", R.string.panels_title, R.array.navigation_aliases_panels_2607),
    // Appended (IMP-26.06): RetroAchievements; its page checks the account as it opens, so it is only highlighted.
    RETRO_ACHIEVEMENTS_TILE(NavigationKind.SETTING, "setting.retroachievements", R.string.ra_title,
        R.array.navigation_aliases_ra_2606),
    // Appended (IMP-26.05): PC and Steam.
    STEAM_TILE(NavigationKind.SETTING, "setting.steam", R.string.steam_title, R.array.navigation_aliases_steam_2605),
    // Appended (IMP-14.01): Storage.
    STORAGE_TILE(NavigationKind.SETTING, "setting.storage", R.string.storage_title, R.array.navigation_aliases_storage_1401),
    // Appended (IMP-09.04): the custom art source.
    CUSTOM_SOURCE_TILE(NavigationKind.SETTING, "setting.custom-source", R.string.custom_title,
        R.array.navigation_aliases_custom_0904),
    // Appended (IMP-08.02 to IMP-08.05): Appearance.
    APPEARANCE_TILE(NavigationKind.SETTING, "setting.appearance", R.string.look_title, R.array.navigation_aliases_look_0802),
    // Appended (IMP-11.01 to IMP-11.04): Backup.
    BACKUP_TILE(NavigationKind.SETTING, "setting.backup", R.string.backup_title, R.array.navigation_aliases_backup_1101),
    // Appended (IMP-24.04): Recordings.
    RECORDINGS_TILE(NavigationKind.SETTING, "setting.recordings", R.string.capture_title, R.array.navigation_aliases_capture_2401),
    // Appended (IMP-16): File Transfer.
    TRANSFER_TILE(NavigationKind.SETTING, "setting.transfer", R.string.transfer_title, R.array.navigation_aliases_transfer_1601),
    // Appended (baseline 1051): BIOS files.
    BIOS_TILE(NavigationKind.SETTING, "setting.bios", R.string.bios1051_title, R.array.navigation_aliases_bios_1051),
    // Appended (baseline 1062): Share Goldenage.
    SHARE_TILE(NavigationKind.SETTING, "setting.share", R.string.share1062_title, R.array.navigation_aliases_share_1062),
    // Appended: Guided device setup wizard (INV-912 to INV-919).
    DEVICE_SETUP_TILE(
        NavigationKind.SETTING, "setting.device-setup",
        R.string.device_setup_title, R.array.navigation_aliases_device_setup,
    ),
    // Appended: Mechanical Typewriter Keyboard settings under Device & Controls.
    KEYBOARD_TILE(
        NavigationKind.SETTING, "setting.keyboard",
        R.string.keyboard_tile_title, R.array.navigation_aliases_keyboard,
    ),
    ;

    /** True when [availability] shows this destination. */
    fun exposedBy(availability: LocalNavigationAvailability): Boolean =
        (!needsLibrary || availability.libraryAvailable) && (!needsReview || availability.reviewAvailable)
}
