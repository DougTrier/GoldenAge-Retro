/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** Read-cost reductions (IMPLEMENTATION-BASELINE-48) must check exactly what they replaced. */
class ReadCostTest {
    private fun parsed(value: String): Boolean =
        try { LibraryProjectionQueries.uuid(value); true } catch (_: LibraryProjectionRejected) { false }

    @Test
    fun `the fast identifier check accepts exactly what parsing accepted`() {
        val random = java.util.Random(48)
        val samples = mutableListOf("", "-", "00000000-0000-0000-0000-000000000000", "ffffffff-ffff-ffff-ffff-ffffffffffff",
            "FFFFFFFF-FFFF-FFFF-FFFF-FFFFFFFFFFFF", "0-0-0-0-0", "00000000-0000-0000-0000-00000000000", "00000000-0000-0000-0000-0000000000000",
            "00000000_0000-0000-0000-000000000000", "0000000g-0000-0000-0000-000000000000", " 00000000-0000-0000-0000-000000000000",
            "000000000-000-0000-0000-000000000000", "{00000000-0000-0000-0000-000000000000}")
        repeat(2_000) {
            val id = UUID(random.nextLong(), random.nextLong()).toString()
            samples += id
            samples += id.uppercase()
            val chars = id.toCharArray()
            chars[random.nextInt(36)] = "0123456789abcdefg-xX _".random(kotlin.random.Random(random.nextLong()))
            samples += String(chars)
        }
        for (value in samples) assertEquals(value, parsed(value), LibraryProjectionQueries.canonicalUuid(value))
    }

    @Test
    fun `a cached checked query is the same text as one built fresh`() {
        val columns = listOf(ObservedOutcomeRows.text("gameId", 36), ObservedOutcomeRows.number("unavailable"),
            ObservedOutcomeRows.text("reason", 64, nullable = true))
        val first = ObservedOutcomeRows.sql("library_projection_entry", columns, "buildId=? AND gameId=?", "gameId", 1)
        val again = ObservedOutcomeRows.sql("library_projection_entry", columns, "buildId=? AND gameId=?", "gameId", 1)
        assertSame("the second call is served from the cache", first, again)
        assertEquals("SELECT CASE WHEN typeof(gameId)='text' AND length(CAST(gameId AS BLOB))<=144 THEN gameId ELSE NULL END,typeof(gameId)," +
            "CASE WHEN typeof(unavailable)='integer' THEN unavailable ELSE NULL END,typeof(unavailable)," +
            "CASE WHEN typeof(reason)='text' AND length(CAST(reason AS BLOB))<=256 THEN reason ELSE NULL END,typeof(reason) " +
            "FROM library_projection_entry WHERE buildId=? AND gameId=? ORDER BY gameId LIMIT 2", first)
        // Any difference in shape is a different query.
        assertNotEquals(first, ObservedOutcomeRows.sql("library_projection_entry", columns, "buildId=? AND gameId=?", "gameId", 2))
        assertNotEquals(first, ObservedOutcomeRows.sql("library_projection_entry", columns.dropLast(1), "buildId=? AND gameId=?", "gameId", 1))
        assertNotEquals(first, ObservedOutcomeRows.sql("library_projection_entry", columns, "buildId=?", "gameId", 1))
    }
}
