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
 * A bounded reader for the Game Boy Advance cartridge header.
 *
 * **Pinned reference.** GBATEK, "GBA Cartridge Header" (https://problemkaputt.de/gbatek-gba-cartridge-header.htm),
 * as published with no$gba v3.06, © 2025 Martin Korth, retrieved 2026-09-24. [REFERENCE] names it.
 *
 * **What makes this evidence rather than a guess.** The fixed value `96h` at `0B2h` and the complement
 * check at `0BDh`, computed from the header's own bytes `0A0h..0BCh`, together pass a random file about
 * one time in 65,536. The reader also requires the main unit code `00h` and an ARM branch instruction
 * as the entry point, as the reference documents.
 *
 * **What it deliberately does not check.** The Nintendo logo at `004h`: verifying it would mean copying
 * those bytes into this source. And the header declares no ROM size, so the only length rule is the
 * documented cartridge address space: at least the header, at most 32 MiB. Many unofficial homebrew
 * images never had their complement fixed; they correctly reach Needs platform, where the user maps them.
 *
 * It reads 192 bytes. A valid header identifies structure, not integrity, game identity, emulator
 * compatibility or launchability.
 */
internal object GbaHeaderReader {

    const val READER_ID: String = "gba.cartridge-header"

    /** Pinned. A change to any offset, variant set or arithmetic below requires a new version. */
    const val READER_VERSION: String = "1"

    const val REFERENCE: String = "problemkaputt.de/gbatek-gba-cartridge-header.htm@no\$gba-v3.06"

    const val REQUIRED_PREFIX_BYTES: Int = 0xC0

    private const val ENTRY_BRANCH_AT = 0x03
    private const val ARM_BRANCH_ALWAYS = 0xEA
    private const val FIXED_AT = 0xB2
    private const val FIXED_VALUE = 0x96
    private const val UNIT_CODE_AT = 0xB3
    private const val CHECK_FIRST = 0xA0
    private const val CHECK_LAST = 0xBC
    private const val CHECK_AT = 0xBD
    private const val MAX_ROM_BYTES = 32L * 1024L * 1024L

    private fun ByteArray.at(index: Int) = this[index].toInt() and 0xFF

    /** The documented complement: subtract each byte of 0A0h..0BCh from zero, subtract 19h, keep eight bits. */
    internal fun complement(prefix: ByteArray): Int {
        var value = 0
        for (index in CHECK_FIRST..CHECK_LAST) value -= prefix.at(index)
        return (value - 0x19) and 0xFF
    }

    fun read(prefix: ByteArray, totalLength: Long): AutomaticClassification.ValidatedEvidence {
        fun evidence(status: AutomaticClassification.ValidatedEvidence.Status, platforms: List<String> = emptyList()) =
            AutomaticClassification.ValidatedEvidence(READER_ID, READER_VERSION, platforms, status)

        if (prefix.size < REQUIRED_PREFIX_BYTES || totalLength < REQUIRED_PREFIX_BYTES) {
            return evidence(AutomaticClassification.ValidatedEvidence.Status.InvalidStructure)
        }
        if (prefix.at(FIXED_AT) != FIXED_VALUE || complement(prefix) != prefix.at(CHECK_AT) ||
            prefix.at(ENTRY_BRANCH_AT) != ARM_BRANCH_ALWAYS) {
            return evidence(AutomaticClassification.ValidatedEvidence.Status.InvalidStructure)
        }
        if (totalLength > MAX_ROM_BYTES) return evidence(AutomaticClassification.ValidatedEvidence.Status.InvalidStructure)
        // A nonzero unit code is a documented field this version does not understand.
        if (prefix.at(UNIT_CODE_AT) != 0) return evidence(AutomaticClassification.ValidatedEvidence.Status.UnsupportedVersion)
        return evidence(AutomaticClassification.ValidatedEvidence.Status.Validated, listOf("gameboy-advance"))
    }
}
