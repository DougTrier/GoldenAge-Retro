/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/**
 * A disc's own product number, read from the start of its image (INV-800). Yaba Sanshiro 2 finds the game to play by
 * this number in its own list (its pinned shortcut sends `org.uoyabause.android.gamecode=T-15906H` for one game), so
 * a front-end that sends only the file's link is told "This game is not registered in the game list" (found on the Odin,
 * 2026-11-04). Read only and bounded by [DiscImageReader]; a code that is not plain letters, digits and dashes is none.
 */
object DiscGameCodes {
    /** The bytes to read from the start of the image. */
    const val PREFIX_BYTES: Int = DiscImageReader.REQUIRED_PREFIX_BYTES

    /** A Saturn disc's product number from its first sector ("SEGA SEGASATURN " then the number at 0x20), or null. */
    fun saturn(prefix: ByteArray, totalLength: Long): String? {
        val first = DiscImageReader.firstSectors(prefix, totalLength)?.firstOrNull() ?: return null
        if (first.size < 0x2A || String(first, 0, 16, Charsets.ISO_8859_1) != "SEGA SEGASATURN ") return null
        val code = String(first, 0x20, 10, Charsets.ISO_8859_1).trim { it <= ' ' }
        return code.takeIf { it.matches(CODE) }
    }

    /**
     * The 512 bytes RetroAchievements identifies a Saturn or Sega CD disc by: the start of its first data sector, which
     * must begin "SEGA SEGASATURN " or "SEGADISCSYSTEM " (its game identification page; INV-802). Null otherwise.
     */
    fun bootSector(prefix: ByteArray, totalLength: Long): ByteArray? {
        val first = DiscImageReader.firstSectors(prefix, totalLength)?.firstOrNull() ?: return null
        if (first.size < 512) return null
        val head = String(first, 0, 16, Charsets.ISO_8859_1)
        return if (head == "SEGA SEGASATURN " || head.startsWith("SEGADISCSYSTEM ")) first.copyOf(512) else null
    }

    private val CODE = Regex("[A-Z0-9][A-Z0-9-]{1,9}")
}
