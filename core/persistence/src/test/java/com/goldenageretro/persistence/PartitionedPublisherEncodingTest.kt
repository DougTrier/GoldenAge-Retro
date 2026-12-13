/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class PartitionedPublisherEncodingTest {
    @Test fun keepsTheExactUtf8LimitAndNeverSplitsACodePoint() {
        assertNull(PartitionedBrowseSqlPublisher.boundUtf8Title(null))
        for (letter in listOf("a", "é", "界", "🌍")) {
            val bytes = letter.toByteArray().size
            val full = "x".repeat(4_096 - bytes) + letter
            assertSame(full, PartitionedBrowseSqlPublisher.boundUtf8Title(full))
            assertEquals(full, PartitionedBrowseSqlPublisher.boundUtf8Title(full + "tail"))
            for (left in 1 until bytes) {
                val prefix = "x".repeat(4_096 - left)
                assertEquals(prefix, PartitionedBrowseSqlPublisher.boundUtf8Title(prefix + letter + "tail"))
            }
        }
    }

    @Test fun longNonLatinDisplayNamesHaveTheSameBoundedPrefix() {
        assertEquals("界".repeat(1_365), PartitionedBrowseSqlPublisher.boundUtf8Title("界".repeat(100_000)))
    }

    @Test fun sourceDigestsKeepTwoLowercaseHexCharactersPerByte() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            PartitionedBrowseSqlPublisher.sha256Hex(byteArrayOf()))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            PartitionedBrowseSqlPublisher.sha256Hex("abc".toByteArray()))
    }
}
