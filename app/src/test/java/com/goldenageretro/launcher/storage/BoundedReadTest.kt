/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-857: a copy or read is bounded by the bytes that actually arrive, never by a size reported in advance. A storage
 * provider that says a file is 4 bytes and then sends 10 gets 4 written at most, then the copy stops.
 */
class BoundedReadTest {
    private fun stream(size: Int) = ByteArrayInputStream(ByteArray(size) { it.toByte() })

    @Test fun aStreamLongerThanItsDeclaredSizeStopsBeforeTheExtraIsWritten() {
        val out = ByteArrayOutputStream()
        assertNull(BoundedRead.copy(stream(10), out, max = 4, bufferSize = 2))
        assertTrue("never more than the room made for it: ${out.size()}", out.size() <= 4)
    }

    @Test fun aStreamOfExactlyItsSizeIsCopiedWhole() {
        val out = ByteArrayOutputStream()
        assertEquals(4L, BoundedRead.copy(stream(4), out, max = 4, bufferSize = 3))
        assertEquals(4, out.size())
    }

    @Test fun aShortStreamReportsWhatArrivedSoTheCallerCanRefuseIt() {
        assertEquals(3L, BoundedRead.copy(stream(3), ByteArrayOutputStream(), max = 4))
    }

    @Test fun eachChunkIsSeenInOrderForHashingAndProgress() {
        var seen = 0
        BoundedRead.copy(stream(9), BoundedRead.DISCARD, max = 9, bufferSize = 4) { _, read -> seen += read }
        assertEquals(9, seen)
    }

    @Test fun aSheetLargerThanItsBoundIsRefusedAsTooLarge() {
        val failure = runCatching { BoundedRead.within(stream(5), 4) }.exceptionOrNull()
        assertTrue(failure is BoundedRead.TooLarge)
        assertEquals(4, BoundedRead.within(stream(4), 4).size)
    }
}
