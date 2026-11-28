/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

/**
 * Whether a 3DS game file is encrypted, read from its header the way Azahar reads it (INV-742; Azahar's public
 * `ncch_container.cpp`: an NCCH whose no-crypto flag is clear is refused as encrypted). A `.3ds` or `.cci` holds its
 * main NCCH at partition 0's offset in 0x200-byte units; a `.cxi` or `.app` is an NCCH itself. Only the two headers are
 * read, and the partition offset is bounded, so a hostile file cannot make the launcher read far. Null when the file is
 * neither or cannot be read: the game is then sent as before, never refused on a guess.
 */
internal object ThreeDsCrypto {
    /** The extensions Azahar opens as NCCH or NCSD containers, where its encryption check applies. */
    val CONTAINERS = setOf("3ds", "cci", "cxi", "app")

    private const val HEADER = 0x200
    private const val MAGIC = 0x100
    private const val PARTITION_0 = 0x120
    private const val FLAGS = 0x18F
    private const val NO_CRYPTO = 0x04
    private const val MEDIA_UNIT = 0x200L

    /** The furthest a main partition may start: real dumps put it at 0x4000; anything past this is not read. */
    const val MAX_PARTITION_OFFSET = 1L shl 20

    /** [read] returns up to `length` bytes at `offset`, or null when the file cannot be read there. */
    fun encrypted(read: (offset: Long, length: Int) -> ByteArray?): Boolean? {
        val first = read(0, HEADER)?.takeIf { it.size >= HEADER } ?: return null
        val ncch = when (magic(first)) {
            "NCCH" -> first
            "NCSD" -> {
                val offset = u32(first, PARTITION_0) * MEDIA_UNIT
                if (offset < HEADER || offset > MAX_PARTITION_OFFSET) return null
                read(offset, HEADER)?.takeIf { it.size >= HEADER && magic(it) == "NCCH" } ?: return null
            }
            else -> return null
        }
        return ncch[FLAGS].toInt() and NO_CRYPTO == 0
    }

    private fun magic(header: ByteArray) = String(header, MAGIC, 4, Charsets.US_ASCII)

    private fun u32(bytes: ByteArray, at: Int): Long =
        (0 until 4).fold(0L) { value, i -> value or ((bytes[at + i].toLong() and 0xFF) shl (8 * i)) }
}
