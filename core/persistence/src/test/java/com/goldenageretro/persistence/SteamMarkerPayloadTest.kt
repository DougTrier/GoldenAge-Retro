/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import com.goldenageretro.persistence.providers.SteamGameNativeExports
import com.goldenageretro.persistence.providers.SteamMarker
import java.io.IOException
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bounded marker reads over owned finite scripted streams, then the actual existing parser. */
class SteamMarkerPayloadTest {
    @Test fun shortPositiveReadsAccumulateIntoTheExactPayload() {
        val stream = ScriptStream(bytes("12"), bytes("3"), bytes("45"))
        val payload = SteamMarkerPayload.read(stream, buffer()) {}
        assertArrayEquals("short reads accumulate exactly", bytes("12345"), payload)
        assertEquals("each read asks only for the remaining space", listOf(17, 15, 14, 12), stream.requested)
        assertEquals(SteamMarker(12345, "Half-Life"), SteamGameNativeExports.parse("Half-Life.steam", payload))
    }

    @Test fun seventeenthByteRefusesWithoutReadingFurther() {
        val stream = ScriptStream(bytes("1234567890123456"), bytes("7"), bytes("8"))
        val refusal = refusalOf { SteamMarkerPayload.read(stream, buffer()) {} }
        assertEquals("payload above sixteen bytes refuses", SteamExportRefusal.OversizeMarker, refusal)
        assertEquals("no read after the seventeenth byte", 2, stream.requested.size)
    }

    @Test fun sixteenBytesIsReadExactlyAndLeftToTheParser() {
        val payload = SteamMarkerPayload.read(ScriptStream(bytes("1234567890123456")), buffer()) {}
        assertEquals(16, payload.size)
        assertNull("sixteen digits above Int are the parser's rejection", parse("Big.steam", payload))
    }

    @Test fun emptyStreamRefusesAsMalformed() {
        assertEquals("empty payload refuses", SteamExportRefusal.MalformedMarker,
            refusalOf { SteamMarkerPayload.read(ScriptStream(), buffer()) {} })
    }

    @Test fun zeroProgressAndImpossibleCountsRefuse() {
        assertEquals("zero-progress read refuses", SteamExportRefusal.StalledRead,
            refusalOf { SteamMarkerPayload.read(ScriptStream(bytes("4"), 0), buffer()) {} })
        assertEquals("negative count below EOF refuses", SteamExportRefusal.StalledRead,
            refusalOf { SteamMarkerPayload.read(ScriptStream(-2), buffer()) {} })
        assertEquals("count above the requested space refuses", SteamExportRefusal.ProviderFailure,
            refusalOf { SteamMarkerPayload.read(ScriptStream(18), buffer()) {} })
    }

    @Test fun readFailureKeepsItsIdentityForTheOwnerToMap() {
        val failure = IOException("fixture read failure")
        val caught = runCatching { SteamMarkerPayload.read(ScriptStream(bytes("7"), failure), buffer()) {} }
        assertTrue("read failure identity is preserved", caught.exceptionOrNull() === failure)
    }

    @Test fun checkpointRunsBeforeEveryReadAndAfterEof() {
        var checks = 0
        val stream = ScriptStream(bytes("4"), bytes("2"))
        SteamMarkerPayload.read(stream, buffer()) { checks++ }
        assertEquals("checkpoint before three reads and after EOF", 4, checks)
        val stopped = ScriptStream(bytes("4"))
        val stop = IllegalStateException("fixture stop")
        val caught = runCatching { SteamMarkerPayload.read(stopped, buffer()) { throw stop } }
        assertTrue("a throwing checkpoint stops before the first read", caught.exceptionOrNull() === stop)
        assertTrue(stopped.requested.isEmpty())
    }

    @Test fun reusedBufferNeverLeaksAnEarlierPayload() {
        val shared = buffer()
        SteamMarkerPayload.read(ScriptStream(bytes("123456")), shared) {}
        assertArrayEquals("second payload is exactly its own bytes", bytes("7"),
            SteamMarkerPayload.read(ScriptStream(bytes("7")), shared) {})
    }

    @Test fun trailingDataAndLeadingZeroAreParserRejections() {
        for (text in listOf("730\n", "730 ", "0730", "73a")) {
            val payload = SteamMarkerPayload.read(ScriptStream(bytes(text)), buffer()) {}
            assertNull("trailing or malformed payload is rejected: $text", parse("Game.steam", payload))
        }
    }

    @Test fun relevantNamesAreExactlyTheParserSuffix() {
        assertTrue(SteamMarkerPayload.relevant("Portal.steam"))
        for (name in listOf(null, "Portal.STEAM", "Portal.steam.bak", "Portal.steam~", "Portal", "steam")) {
            assertFalse("foreign name is not relevant: $name", SteamMarkerPayload.relevant(name))
        }
    }

    @Test fun boundedNamesMatchTheParserRulesBeforeAnyOpen() {
        assertTrue(SteamMarkerPayload.boundedName("x".repeat(506) + ".steam"))
        for (name in listOf("x".repeat(507) + ".steam", ".steam", "  .steam", "a/b.steam", "a\\b.steam",
            "a\u0001b.steam", "a\nb.steam")) {
            assertFalse("hostile name is refused before open", SteamMarkerPayload.boundedName(name))
            assertNull(parse(name, bytes("10")))
        }
    }

    private fun parse(name: String, payload: ByteArray): SteamMarker? = SteamGameNativeExports.parse(name, payload)

    private fun buffer(): ByteArray = ByteArray(SteamMarkerPayload.BUFFER_BYTES)

    private fun bytes(text: String): ByteArray = text.toByteArray(Charsets.US_ASCII)

    private fun refusalOf(block: () -> Unit): SteamExportRefusal? = try {
        block()
        null
    } catch (refused: SteamExportRefused) {
        refused.reason
    }

    /** Each step is a ByteArray to deliver, an Int count to return verbatim, or an IOException to throw. */
    private class ScriptStream(vararg steps: Any) : InputStream() {
        private val pending = ArrayDeque(steps.toList())
        val requested = mutableListOf<Int>()

        override fun read(): Int = throw AssertionError("single-byte reads are never used")

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            requested.add(len)
            return when (val step = pending.removeFirstOrNull()) {
                null -> -1
                is ByteArray -> step.copyInto(b, off).let { step.size }
                is Int -> step
                is IOException -> throw step
                else -> throw AssertionError("unknown script step")
            }
        }

        override fun available(): Int = throw AssertionError("available() is never trusted")
    }
}
