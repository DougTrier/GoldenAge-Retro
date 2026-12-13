/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.NumberFormat

class PlatformButtonFormattingTest {

    @Test
    fun ovalCountKeepsExactNumbersUnderTenThousand() {
        val nf = NumberFormat.getIntegerInstance()
        assertEquals("0", formatOvalCount(-5L))
        assertEquals("0", formatOvalCount(0L))
        assertEquals("43", formatOvalCount(43L))
        assertEquals("137", formatOvalCount(137L))
        assertEquals("999", formatOvalCount(999L))
        assertEquals(nf.format(1_000L), formatOvalCount(1_000L))
        assertEquals(nf.format(1_250L), formatOvalCount(1_250L))
        assertEquals(nf.format(9_999L), formatOvalCount(9_999L))
    }

    @Test
    fun ovalCountCompactsTenThousandAndAboveCleanly() {
        assertEquals("10K", formatOvalCount(10_000L))
        assertEquals("12.4K", formatOvalCount(12_400L))
        assertEquals("12.5K", formatOvalCount(12_460L))
        assertEquals("99.9K", formatOvalCount(99_940L))
        assertEquals("100K", formatOvalCount(99_960L))
        assertEquals("125K", formatOvalCount(125_400L))
        assertEquals("1M", formatOvalCount(999_950L))
        assertEquals("1M", formatOvalCount(1_000_000L))
        assertEquals("1.2M", formatOvalCount(1_240_000L))
        assertEquals("12.5M", formatOvalCount(12_500_000L))
    }

    @Test
    fun spriteCandidateKeysRejectPathTraversalAndNormalizeAliases() {
        assertTrue(PlatformButtonSprites.candidateKeys("../etc/passwd").isEmpty())
        assertTrue(PlatformButtonSprites.candidateKeys("foo/bar").isEmpty())
        assertTrue(PlatformButtonSprites.candidateKeys("").isEmpty())
        assertTrue(PlatformButtonSprites.candidateKeys(null).isEmpty())

        val ps2 = PlatformButtonSprites.candidateKeys("PlayStation-2")
        assertTrue("playstation-2" in ps2)
        val switchKeys = PlatformButtonSprites.candidateKeys("switch")
        assertEquals(listOf("switch"), switchKeys)
    }
}
