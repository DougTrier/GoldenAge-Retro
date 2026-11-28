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
 * A bounded reader for the Super Nintendo internal ROM header.
 *
 * **Pinned reference.** SNESdev Wiki, "ROM header" (https://snes.nesdev.org/wiki/ROM_header), last edited
 * 2026-05-11 20:56. [REFERENCE] names it.
 *
 * **What makes this evidence rather than a guess.** A copier header is recognised only by the documented
 * rule (length mod 1024 == 512) and skipped. The internal header is then looked for at exactly the two
 * documented plain locations, LoROM `7FC0h` and HiROM `FFC0h`. At a location, the 16-bit checksum and its
 * complement must sum to `FFFFh` (a random pass about one time in 65,536), the map mode must be the one
 * that location implies, and the declared ROM size (`1 << N` KiB) must be the smallest power of two that
 * holds the actual data. The whole-ROM checksum itself is not recomputed: that needs every byte, far
 * beyond the per-candidate read budget.
 *
 * **Coprocessor carts (version 2, INV-170).** The reference documents map modes S-DD1 (`$2`) and SA-1 (`$3`),
 * each with either speed, and the chipset byte's coprocessor nibble (`$4x` S-DD1, `$3x` SA-1). Those two are
 * accepted at the LoROM location only, and only when the chipset agrees with the map mode. The reference does
 * not name their header location; the LoROM location is where real carts carry a consistent checksum pair
 * (Flip 2 library, 2026-09-26), and that pair plus the agreeing chipset is the evidence.
 *
 * **Refused rather than guessed:** ExHiROM, SPC7110 and other map modes, a coprocessor mode whose chipset
 * disagrees, a coprocessor mode at the HiROM location, and any file whose length is not a whole number of
 * KiB after the copier header.
 *
 * It reads at most `10200h` bytes, one contiguous prefix. A valid header identifies structure, not
 * integrity, game identity, emulator compatibility or launchability.
 */
internal object SnesHeaderReader {

    const val READER_ID: String = "snes.internal-header"

    /** Pinned. A change to any offset, variant set or arithmetic below requires a new version. */
    const val READER_VERSION: String = "2"

    const val REFERENCE: String = "snes.nesdev.org/wiki/ROM_header@2026-05-11T20:56"

    private const val COPIER_BYTES = 512
    private const val LOROM_AT = 0x7FC0
    private const val HIROM_AT = 0xFFC0
    private const val HEADER_BYTES = 0x20

    /** Enough for a copier header plus the HiROM header. */
    const val REQUIRED_PREFIX_BYTES: Int = COPIER_BYTES + HIROM_AT + HEADER_BYTES

    private const val MAP_MODE = 0x15
    private const val CHIPSET = 0x16
    private const val ROM_SIZE = 0x17
    private const val COMPLEMENT = 0x1C
    private const val CHECKSUM = 0x1E

    /** Map modes this version accepts at each plain location: slow and fast variants only. */
    private val LOROM_MODES = setOf(0x20, 0x30)
    private val HIROM_MODES = setOf(0x21, 0x31)

    /** Coprocessor map modes accepted at the LoROM location, each with the chipset high nibble it requires. */
    private val LOROM_COPROCESSOR_MODES = mapOf(0x22 to 0x4, 0x32 to 0x4, 0x23 to 0x3, 0x33 to 0x3)

    private fun ByteArray.at(index: Int) = this[index].toInt() and 0xFF
    private fun ByteArray.word(index: Int) = at(index) or (at(index + 1) shl 8)

    private enum class Found { Valid, Unsupported, None }

    fun read(prefix: ByteArray, totalLength: Long): AutomaticClassification.ValidatedEvidence {
        fun evidence(status: AutomaticClassification.ValidatedEvidence.Status, platforms: List<String> = emptyList()) =
            AutomaticClassification.ValidatedEvidence(READER_ID, READER_VERSION, platforms, status)

        val copier = when (totalLength % 1024L) {
            0L -> 0
            COPIER_BYTES.toLong() -> COPIER_BYTES
            else -> return evidence(AutomaticClassification.ValidatedEvidence.Status.InvalidStructure)
        }
        val romBytes = totalLength - copier
        val results = listOf(LOROM_AT to LOROM_MODES, HIROM_AT to HIROM_MODES).map { (offset, modes) ->
            check(prefix, copier + offset, romBytes, offset, modes)
        }
        return when {
            Found.Valid in results -> evidence(AutomaticClassification.ValidatedEvidence.Status.Validated, listOf("super-nintendo"))
            Found.Unsupported in results -> evidence(AutomaticClassification.ValidatedEvidence.Status.UnsupportedVersion)
            else -> evidence(AutomaticClassification.ValidatedEvidence.Status.InvalidStructure)
        }
    }

    private fun check(prefix: ByteArray, at: Int, romBytes: Long, offset: Int, modes: Set<Int>): Found {
        if (romBytes < offset + HEADER_BYTES || prefix.size < at + HEADER_BYTES) return Found.None
        if ((prefix.word(at + CHECKSUM) + prefix.word(at + COMPLEMENT)) != 0xFFFF) return Found.None
        // The pair is consistent, so this is very probably a header; anything past here is a variant question.
        val mode = prefix.at(at + MAP_MODE)
        val coprocessor = if (offset == LOROM_AT) LOROM_COPROCESSOR_MODES[mode] else null
        if (mode !in modes && (coprocessor == null || prefix.at(at + CHIPSET) shr 4 != coprocessor)) return Found.Unsupported
        val sizeCode = prefix.at(at + ROM_SIZE)
        if (sizeCode !in 7..13) return Found.Unsupported
        val declared = 1024L shl sizeCode
        return if (romBytes <= declared && romBytes > declared / 2) Found.Valid else Found.None
    }
}
