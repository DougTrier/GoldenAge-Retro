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

/** Bounded, structural recognition of emulator-owned state mixed into a picked game folder. */
internal object EmulatorDataFiles {
    // Ancestors are nearest first. Keep title content outside the save archive reviewable.
    private val SD_SAVE = Regex(
        """^(?:[0-9a-f]{8}/)?data/[0-9a-f]{8}/[0-9a-f]{8}/title/""" +
            """[0-9a-f]{32}/[0-9a-f]{32}/nintendo 3ds(?:/[^/]+)?$""",
    )
    private val NAND_SAVE = Regex(
        """^(?:[^/]+/){1,4}(?:sysdata|extdata)/[0-9a-f]{32}/data/nand(?:/[^/]+){0,3}$""",
    )
    private val TITLE_CACHE = Regex("""^[0-9a-f]{16}\.bin$""")
    private val SHADER_FOLDERS = listOf(
        listOf("transferable", "opengl", "shaders"),
        listOf("conventional", "precompiled", "opengl", "shaders"),
    )
    private val SYSTEM_STATE = setOf("mcu.dat", "play_time.bin")
    private val SWITCH_CNMT_NCA = Regex("""^[0-9a-f]{32}\.cnmt\.nca$""")
    private val SWITCH_HEX_NCA = Regex("""^[0-9a-f]{32}\.nca$""")
    private val FIRMWARE_WORD = Regex("""(?:^|[\s._-])firmware(?:$|[\s._-])""")
    private val SWITCH_NAND_REGISTERED = listOf("registered", "contents")

    /**
     * Never hides a whole generic data/cache folder. Unrecognised or unsafe ancestor names leave the file
     * reviewable, including an unrelated outer ancestor: uncertain paths must not hide a possible game.
     */
    fun group(fileName: String, ancestorFolders: List<String>): NonGameGroup? {
        val folders = ancestorFolders.take(PlatformRecognition.MAX_ANCESTOR_DEPTH)
        if (folders.any { PlatformRecognition.normaliseFolder(it) == null || '/' in it || '\\' in it }) return null
        val folded = folders.map { it.lowercase(Locale.ROOT) }
        val path = folded.joinToString("/")
        if (SD_SAVE.matches(path) || NAND_SAVE.matches(path)) return NonGameGroup.Save
        val name = fileName.lowercase(Locale.ROOT)
        if (SWITCH_CNMT_NCA.matches(name)) return NonGameGroup.Bios
        if (SWITCH_HEX_NCA.matches(name) &&
            (folded.any { FIRMWARE_WORD.containsMatchIn(it) } ||
                folded.take(SWITCH_NAND_REGISTERED.size) == SWITCH_NAND_REGISTERED)) {
            return NonGameGroup.Bios
        }
        if (TITLE_CACHE.matches(name) && SHADER_FOLDERS.any { folded.take(it.size) == it }) {
            return NonGameGroup.Shader
        }
        return NonGameGroup.Configuration.takeIf {
            name in SYSTEM_STATE && folded.firstOrNull() == "sysdata" &&
                folders.getOrNull(1)?.let(PlatformRecognition::folderPlatform) == "nintendo-3ds"
        }
    }
}
