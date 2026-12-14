/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.annotation.StringRes

/** Small presentation groups only; every original tile keeps its availability, model and action. */
internal enum class SettingsCategory882(@StringRes val label: Int) {
    LIBRARY(R.string.settings882_library),
    DEVICE(R.string.settings882_device),
    LOOK(R.string.settings882_look),
    ONLINE(R.string.settings882_online),
    TOOLS(R.string.settings882_tools),
    // Its own group: a fifth Tools tile overflowed the ordinary 785x300 landing, and every other group is full or
    // would split a title word at four across (baseline 1062).
    SHARE(R.string.share1062_category),
    SETUP(R.string.device_setup_category),
    MAINTENANCE(R.string.settings882_maintenance),
}

/** Exhaustive membership makes a new Settings key require an explicit landing decision. */
internal fun SettingsTileKey.category882(): SettingsCategory882 = when (this) {
    SettingsTileKey.FOLDERS, SettingsTileKey.REVIEW, SettingsTileKey.IGNORED,
    SettingsTileKey.BIOS -> SettingsCategory882.LIBRARY
    SettingsTileKey.ARRANGE, SettingsTileKey.VOICE, SettingsTileKey.KEYBOARD,
    SettingsTileKey.HOME, SettingsTileKey.GRAPHICS -> SettingsCategory882.DEVICE
    SettingsTileKey.COVER_STYLE, SettingsTileKey.PANELS, SettingsTileKey.APPEARANCE -> SettingsCategory882.LOOK
    SettingsTileKey.SCRAPER, SettingsTileKey.RETRO_ACHIEVEMENTS,
    SettingsTileKey.CUSTOM_SOURCE -> SettingsCategory882.ONLINE
    SettingsTileKey.STEAM, SettingsTileKey.TRANSFER, SettingsTileKey.RECORDINGS,
    SettingsTileKey.BACKUP -> SettingsCategory882.TOOLS
    SettingsTileKey.SHARE -> SettingsCategory882.SHARE
    SettingsTileKey.DEVICE_SETUP -> SettingsCategory882.SETUP
    // Play history moved here for BIOS files (Doug, 2026-10-28: "Library and files; move Play history"; baseline 1051).
    SettingsTileKey.STORAGE, SettingsTileKey.ADVANCED, SettingsTileKey.UPDATES,
    SettingsTileKey.HISTORY -> SettingsCategory882.MAINTENANCE
}
