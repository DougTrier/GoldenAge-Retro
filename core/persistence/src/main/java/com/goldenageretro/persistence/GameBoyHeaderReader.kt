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
 * A bounded reader for the Game Boy cartridge header, and the first evidence source that can
 * actually resolve a platform.
 *
 * Until this existed the classifier's `ValidatedReader` path was reachable only for descriptors,
 * so every cartridge correctly but uselessly reached *Needs platform*. DOC-18.03 permits a reader
 * to narrow to one platform; it forbids doing so "by guessed magic bytes", and requires each
 * implemented rule to pin its offsets, its length arithmetic and its supported variants, with
 * valid, truncated, misleading-header and unsupported-version fixtures. All four exist in
 * `GameBoyHeaderReaderTest`.
 *
 * **What makes this evidence rather than a guess** is the header checksum at `0x14D`, which is
 * computed from the header's own bytes at `0x134..0x14C`. A file that happens to start with
 * plausible bytes passes it roughly one time in 256; a file that also carries a known cartridge
 * type, a known ROM-size code, and a total length matching that code is not a coincidence. No
 * external constant is consulted and none is embedded here — every check is arithmetic over the
 * candidate's own bytes, which is also why this file contains no copied table.
 *
 * **It reads 336 bytes.** The ordinary-binary-evidence budget in DOC-18.03 is 256 KiB and 16 range
 * reads per candidate; this is one read of `0x150` bytes and never sees the rest of the file.
 *
 * **Pinned reference.** Offsets, codes and arithmetic follow Pan Docs, "The Cartridge Header",
 * gbdev/pandocs commit `4b31c4ba0bccc94080b80216287d14519d18e160` (2025-10-04). [REFERENCE]
 * names that revision so a later check reads the same text this version was written against.
 *
 * A valid header identifies structure. It is not a statement about whole-file integrity,
 * authenticity, game identity, emulator compatibility or launchability.
 */
internal object GameBoyHeaderReader {

    const val READER_ID: String = "gameboy.cartridge-header"

    /** Pinned. A change to any offset, variant set or arithmetic below requires a new version. */
    const val READER_VERSION: String = "2"

    /** The format reference this version is pinned to, as DOC-18.03 requires. */
    const val REFERENCE: String = "gbdev/pandocs@4b31c4ba0bccc94080b80216287d14519d18e160:src/The_Cartridge_Header.md"

    /** The smallest prefix that contains the whole header. Nothing beyond this is read. */
    const val REQUIRED_PREFIX_BYTES: Int = 0x150

    private const val CHECKSUM_FIRST = 0x134
    private const val CHECKSUM_LAST = 0x14C
    private const val CHECKSUM_AT = 0x14D
    private const val COLOUR_FLAG_AT = 0x143
    private const val CARTRIDGE_TYPE_AT = 0x147
    private const val ROM_SIZE_AT = 0x148
    private const val RAM_SIZE_AT = 0x149

    private const val COLOUR_ENHANCED = 0x80
    private const val COLOUR_ONLY = 0xC0

    /** Largest ROM-size code this version understands: 32 KiB shifted left by the code. */
    private const val HIGHEST_ROM_SIZE_CODE = 0x08
    private const val SMALLEST_ROM_BYTES = 32L * 1024L

    /**
     * Cartridge-type codes this version accepts, as ranges rather than a copied table.
     *
     * The codes are not contiguous, and the gaps are real: values outside these ranges were never
     * assigned. An unassigned value is reported as an unsupported variant rather than guessed at,
     * because a reader that accepts anything is not evidence.
     */
    private val CARTRIDGE_TYPES = listOf(
        0x00..0x03, 0x05..0x06, 0x08..0x09, 0x0B..0x0D, 0x0F..0x13, 0x19..0x1E, 0x20..0x20, 0x22..0x22, 0xFC..0xFF)

    /** RAM-size codes this version understands. */
    private val RAM_SIZES = 0x00..0x05

    private fun ByteArray.at(index: Int) = this[index].toInt() and 0xFF

    /**
     * The documented header checksum: start at zero and, for each header byte, subtract the byte
     * and one more, keeping eight bits. It exists to catch a corrupted or fabricated header, which
     * is exactly what it is used for here.
     */
    internal fun headerChecksum(prefix: ByteArray): Int {
        var value = 0
        for (index in CHECKSUM_FIRST..CHECKSUM_LAST) value = value - prefix.at(index) - 1
        return value and 0xFF
    }

    /**
     * Reads [prefix] and returns evidence the classifier can consume.
     *
     * [totalLength] is the candidate's full size, which a scanner already knows without reading
     * it. Checking it against the declared ROM-size code catches a header transplanted onto a file
     * of the wrong size — the misleading-header case DOC-18.03 requires a fixture for.
     */
    fun read(prefix: ByteArray, totalLength: Long): AutomaticClassification.ValidatedEvidence {
        fun evidence(
            status: AutomaticClassification.ValidatedEvidence.Status,
            platforms: List<String> = emptyList(),
        ) = AutomaticClassification.ValidatedEvidence(READER_ID, READER_VERSION, platforms, status)

        // Truncated: the header is not all there, so nothing about it can be checked. This is a
        // statement about structure, not a claim that the file is not a Game Boy ROM.
        if (prefix.size < REQUIRED_PREFIX_BYTES) {
            return evidence(AutomaticClassification.ValidatedEvidence.Status.InvalidStructure)
        }

        if (headerChecksum(prefix) != prefix.at(CHECKSUM_AT)) {
            return evidence(AutomaticClassification.ValidatedEvidence.Status.InvalidStructure)
        }

        val cartridgeType = prefix.at(CARTRIDGE_TYPE_AT)
        if (CARTRIDGE_TYPES.none { cartridgeType in it }) {
            return evidence(AutomaticClassification.ValidatedEvidence.Status.UnsupportedVersion)
        }

        val romSizeCode = prefix.at(ROM_SIZE_AT)
        if (romSizeCode > HIGHEST_ROM_SIZE_CODE) {
            return evidence(AutomaticClassification.ValidatedEvidence.Status.UnsupportedVersion)
        }
        if (prefix.at(RAM_SIZE_AT) !in RAM_SIZES) {
            return evidence(AutomaticClassification.ValidatedEvidence.Status.UnsupportedVersion)
        }

        // Length arithmetic, stated rather than implied: 32 KiB shifted left by the code.
        if (totalLength != SMALLEST_ROM_BYTES shl romSizeCode) {
            return evidence(AutomaticClassification.ValidatedEvidence.Status.InvalidStructure)
        }

        // The one place this reader narrows. A colour-only cartridge runs on one platform; a
        // colour-enhanced one genuinely runs on both, so it reports both and the classifier
        // correctly leaves it at Needs platform rather than picking the newer machine.
        val colourFlag = prefix.at(COLOUR_FLAG_AT)
        return when {
            colourFlag == COLOUR_ONLY -> evidence(
                AutomaticClassification.ValidatedEvidence.Status.Validated,
                listOf("gameboy-color"))
            colourFlag == COLOUR_ENHANCED -> evidence(
                AutomaticClassification.ValidatedEvidence.Status.Validated,
                listOf("gameboy", "gameboy-color"))
            // Bit 7 set with any other value is neither documented flag and cannot be a title
            // character either, since titles are ASCII. The colour machine keys on bit 7 alone,
            // so naming the original machine here would be a guess; report it instead.
            (colourFlag and COLOUR_ENHANCED) != 0 -> evidence(
                AutomaticClassification.ValidatedEvidence.Status.UnsupportedVersion)
            // Any other value at this offset is the last character of the title, which means the
            // cartridge predates the colour flag and targets the original machine only.
            else -> evidence(
                AutomaticClassification.ValidatedEvidence.Status.Validated,
                listOf("gameboy"))
        }
    }
}
