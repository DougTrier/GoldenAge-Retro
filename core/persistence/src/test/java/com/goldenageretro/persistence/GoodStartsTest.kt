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
import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-612 (Doug, 2026-10-25: "After 3 good starts"): the count that releases an update's rollback copy. */
class GoodStartsTest {
    private val a = UUID.fromString("00000000-0000-4000-8000-00000000000a")
    private val b = UUID.fromString("00000000-0000-4000-8000-00000000000b")

    @Test fun threeVerifiedStartsOfTheSameGenerationAreDueAndAnotherGenerationStartsAgain() {
        var count: GoodStarts.Count? = null
        for (start in 1 until GoodStarts.DUE) {
            count = GoodStarts.next(count, a)
            assertFalse("start $start is not due", GoodStarts.due(count, a))
        }
        count = GoodStarts.next(count, a)
        assertTrue("the third is due", GoodStarts.due(count, a))
        assertEquals("the count stays bounded", GoodStarts.DUE, GoodStarts.next(count, a).starts)
        assertFalse("due only for the generation counted", GoodStarts.due(count, b))
        assertEquals("a new generation starts again at one", GoodStarts.Count(b, 1), GoodStarts.next(count, b))
        assertFalse("nothing counted is never due", GoodStarts.due(null, a))
    }

    @Test fun theRecordRoundTripsAndADamagedOneReadsAsNone() {
        val directory = Files.createTempDirectory("good-starts").toFile()
        try {
            assertNull("missing", GoodStarts.read(directory))
            GoodStarts.write(directory, GoodStarts.Count(a, 2))
            assertEquals(GoodStarts.Count(a, 2), GoodStarts.read(directory))
            assertFalse("no staging file left", File(directory, "known-good-starts.tmp").exists())
            for (damaged in listOf("", "not-a-uuid 3", "$a", "$a 0", "$a 4", "$a 3 extra", "${a.toString().uppercase()} 3")) {
                File(directory, "known-good-starts").writeText(damaged)
                assertNull("'$damaged' reads as none", GoodStarts.read(directory))
            }
        } finally {
            directory.deleteRecursively()
        }
    }
}
