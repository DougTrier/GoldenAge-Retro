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
 * A bounded reader for the iNES / NES 2.0 cartridge header.
 *
 * **Pinned reference.** NESdev Wiki, "INES" (https://www.nesdev.org/wiki/INES), revision last edited
 * 2025-10-27 02:04 UTC. [REFERENCE] names it so a later check reads the same text this version follows.
 *
 * **What makes this evidence rather than a guess.** The four signature bytes alone are a prefix, which
 * DOC-18.03 says is not enough. The header also declares the exact layout of everything after it:
 * 16 header bytes, an optional 512-byte trainer, PRG ROM in 16 KiB units and CHR ROM in 8 KiB units.
 * The candidate's real length must equal that sum, so a renamed file, a transplanted header or a
 * truncated dump does not pass. There is no header checksum in this format; the length arithmetic
 * is the structural check.
 *
 * **Variants this version refuses rather than guesses at:** the Vs. System and PlayChoice-10 flags
 * (arcade hardware, and PlayChoice adds data after CHR), NES 2.0 size extensions in byte 9, and a
 * zero PRG size (archaic headers use it to mean 256 units). Mapper numbers are not read at all: they
 * describe the board, not the platform, and archaic "DiskDude!" garbage in bytes 7–15 corrupts them.
 *
 * It reads 16 bytes. A valid header identifies structure, not integrity, game identity, emulator
 * compatibility or launchability.
 */
internal object NesHeaderReader {

    const val READER_ID: String = "nes.ines-header"

    /** Pinned. A change to any offset, variant set or arithmetic below requires a new version. */
    const val READER_VERSION: String = "1"

    const val REFERENCE: String = "nesdev.org/wiki/INES@2025-10-27T02:04Z"

    const val REQUIRED_PREFIX_BYTES: Int = 16

    private val SIGNATURE = intArrayOf(0x4E, 0x45, 0x53, 0x1A)
    private const val PRG_UNIT = 16L * 1024L
    private const val CHR_UNIT = 8L * 1024L
    private const val TRAINER_BYTES = 512L
    private const val HEADER_BYTES = 16L

    private const val FLAG6_TRAINER = 0x04
    private const val FLAG7_VS = 0x01
    private const val FLAG7_PLAYCHOICE = 0x02
    private const val FLAG7_FORMAT_MASK = 0x0C
    private const val FLAG7_NES2 = 0x08

    private fun ByteArray.at(index: Int) = this[index].toInt() and 0xFF

    fun read(prefix: ByteArray, totalLength: Long): AutomaticClassification.ValidatedEvidence {
        fun evidence(status: AutomaticClassification.ValidatedEvidence.Status, platforms: List<String> = emptyList()) =
            AutomaticClassification.ValidatedEvidence(READER_ID, READER_VERSION, platforms, status)

        if (prefix.size < REQUIRED_PREFIX_BYTES) return evidence(AutomaticClassification.ValidatedEvidence.Status.InvalidStructure)
        if (SIGNATURE.indices.any { prefix.at(it) != SIGNATURE[it] }) {
            return evidence(AutomaticClassification.ValidatedEvidence.Status.InvalidStructure)
        }

        val flags6 = prefix.at(6)
        val flags7 = prefix.at(7)
        if ((flags7 and (FLAG7_VS or FLAG7_PLAYCHOICE)) != 0) {
            return evidence(AutomaticClassification.ValidatedEvidence.Status.UnsupportedVersion)
        }
        // NES 2.0 may extend both sizes through byte 9; this version reads only unextended sizes.
        if ((flags7 and FLAG7_FORMAT_MASK) == FLAG7_NES2 && prefix.at(9) != 0) {
            return evidence(AutomaticClassification.ValidatedEvidence.Status.UnsupportedVersion)
        }
        val prgUnits = prefix.at(4)
        if (prgUnits == 0) return evidence(AutomaticClassification.ValidatedEvidence.Status.UnsupportedVersion)

        // Length arithmetic, stated rather than implied.
        val expected = HEADER_BYTES + (if ((flags6 and FLAG6_TRAINER) != 0) TRAINER_BYTES else 0L) +
            prgUnits * PRG_UNIT + prefix.at(5) * CHR_UNIT
        if (totalLength != expected) return evidence(AutomaticClassification.ValidatedEvidence.Status.InvalidStructure)

        return evidence(AutomaticClassification.ValidatedEvidence.Status.Validated, listOf("nes"))
    }
}
