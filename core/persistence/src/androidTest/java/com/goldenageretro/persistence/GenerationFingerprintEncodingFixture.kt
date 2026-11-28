/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.io.File
import org.junit.Assert.assertEquals

/*
 * Test-only support for the baseline 138 native encoding cases: one synthetic row in a uniquely named disposable
 * fingerprint-shaped file built from the frozen baseline 136 golden inventories, fingerprinted by the real
 * DatabaseGenerations.fingerprint and by the unchanged baseline 136 reference serializer. Calls the 136 parity
 * helpers without changing them; nothing here decides an expected outcome.
 */

/** Row 1 of [table] at [version], its ORDER BY keys unique and [overrides] applied. */
internal fun encodingRow(version: Int, table: String, overrides: Map<String, Any?>): Map<String, Any?> =
    paritySeedRow(table, parityGolden(version).getValue(table), 1) + overrides

/**
 * The real fingerprint at [version] of a file holding that version's tables and one [table] row with [overrides]. It
 * must equal the original reference, and reading must not change the file's bytes.
 */
internal fun encodingFingerprint(version: Int, table: String, overrides: Map<String, Any?>): String =
    withParityFile { file ->
        parityCreate(file, parityGolden(version))
        parityInsert(file, table, encodingRow(version, table, overrides))
        encodingParity(file, version)
    }

/** [file]'s real fingerprint at [version], checked against the original reference, with its bytes unchanged. */
internal fun encodingParity(file: File, version: Int): String {
    val before = paritySha(file)
    val actual = DatabaseGenerations.fingerprint(file, version)
    assertEquals("version $version", parityReference(file, parityGolden(version)), actual)
    assertEquals("reading changes nothing", before, paritySha(file))
    return actual
}

/**
 * What the real fingerprint and the reference each threw at [version] for [file]; neither may have changed its
 * bytes, failing or not.
 */
internal fun encodingFailures(file: File, version: Int): Pair<Throwable?, Throwable?> {
    val before = paritySha(file)
    val actual = runCatching { DatabaseGenerations.fingerprint(file, version) }.exceptionOrNull()
    val reference = runCatching { parityReference(file, parityGolden(version)) }.exceptionOrNull()
    assertEquals("a failing read changes nothing", before, paritySha(file))
    return actual to reference
}

/** The failures for one [table] row with [overrides] at [version]. */
internal fun encodingRefusal(version: Int, table: String, overrides: Map<String, Any?>): Pair<Throwable?, Throwable?> =
    withParityFile { file ->
        parityCreate(file, parityGolden(version))
        parityInsert(file, table, encodingRow(version, table, overrides))
        encodingFailures(file, version)
    }

/** [codePoint] repeated [count] times. */
internal fun encodingRepeat(codePoint: Int, count: Int): String = String(Character.toChars(codePoint)).repeat(count)
