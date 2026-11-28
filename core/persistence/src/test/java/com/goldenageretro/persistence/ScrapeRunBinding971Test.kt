/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.nio.ByteBuffer
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Independent v2 bytes; legacy968 tests remain unchanged. No database/network authority is inferred. */
class ScrapeRunBinding971Test {
    @Test fun independentVersionTwoLiteralKeepsEveryLegacyOffset971() {
        val input = literal()
        val record = checkNotNull(ScrapeRunCodec.decode(input))
        assertEquals(BINDING, record.plan.options.credentialBinding)
        assertTrue(record.plan.options.matchesCredential(7, BINDING))
        assertFalse(record.plan.options.matchesCredential(8, BINDING))
        assertFalse(record.plan.options.matchesCredential(7, "0".repeat(64)))
        assertArrayEquals(input, ScrapeRunCodec.encode(record))
        val legacy = input.copyOf(input.size - ScrapeRunCodec.BINDING_BYTES)
        ByteBuffer.wrap(legacy).putInt(4, 1)
        val unbound = checkNotNull(ScrapeRunCodec.decode(legacy))
        assertNull(unbound.plan.options.credentialBinding)
        assertFalse(unbound.plan.options.matchesCredential(7, BINDING))
        assertArrayEquals(legacy, ScrapeRunCodec.encode(unbound))
    }

    @Test fun everyTornOrExtraBindingAndUnknownVersionRefuses971() {
        val bytes = literal()
        for (size in bytes.indices) assertNull("v2 prefix=$size", ScrapeRunCodec.decode(bytes.copyOf(size)))
        assertNull(ScrapeRunCodec.decode(bytes + byteArrayOf(0)))
        assertNull(ScrapeRunCodec.decode(ByteArray(ScrapeRunCodec.MAX_BYTES + 1)))
        val unknown = bytes.copyOf().also { ByteBuffer.wrap(it).putInt(4, 3) }
        assertNull(ScrapeRunCodec.decode(unknown))
        val free = bytes.copyOf().also { ByteBuffer.wrap(it).apply {
            putLong(88, -1); put(104, 1); putInt(105, ScrapeRunOptions.FREE_ROLES); put(109, 0)
        } }
        assertNull("free art cannot retain a credential binding", ScrapeRunCodec.decode(free))
    }

    @Test fun malformedBindingCannotBecomeDefaultOrMatchAnAccount971() {
        val record = checkNotNull(ScrapeRunCodec.decode(literal()))
        for (binding in listOf("", "a".repeat(63), "a".repeat(65), "A".repeat(64), "g".repeat(64))) {
            assertThrows(IllegalArgumentException::class.java) { record.plan.options.copy(credentialBinding = binding) }
        }
        val unbound = record.plan.options.copy(credentialBinding = null)
        assertFalse(unbound.matchesCredential(7, BINDING))
        assertThrows(IllegalArgumentException::class.java) {
            ScrapeRunOptions(ScrapeRunProvider.FREE_ART, ScrapeRunOptions.FREE_ROLES, false, -1, BINDING)
        }
    }

    @Test fun fourPendingBoundItemsFitAndOwnTheTrailer971() {
        val original = checkNotNull(ScrapeRunCodec.decode(literal()))
        val pending = (0L until 4L).map { ScrapeRunPending(UUID(0, it + 10), UUID(0, it + 20), it) }
        val record = ScrapeRunRecord(original.plan.copy(total = 4), 1, ScrapeRunState.INTERRUPTED,
            ScrapeRunCounts(0, 0, 0, 0, 0), 4, pending)
        val bytes = ScrapeRunCodec.encode(record)
        assertEquals(352, bytes.size)
        val decoded = checkNotNull(ScrapeRunCodec.decode(bytes))
        bytes.fill(0)
        assertEquals(BINDING, decoded.plan.options.credentialBinding)
        assertEquals(pending, decoded.pending)
        assertArrayEquals(ScrapeRunCodec.encode(record), ScrapeRunCodec.encode(decoded))
    }

    private fun literal(): ByteArray = ByteArray(LITERAL.length / 2) {
        LITERAL.substring(it * 2, it * 2 + 2).toInt(16).toByte()
    }

    private companion object {
        const val BINDING = "f883944813fe8d6fcfed8132901b33a068d75007aefbc397767e3100cb1cc118"
        // Python struct.pack per971 reviewed layout; not produced by the tested Kotlin encoder.
        const val LITERAL =
            "47534a3100000002000000000000000000000000000000010000000000000000000000000000000200000000000000000000" +
            "0000000000030000000000000000000000000000000400000000000000050000000000000006000000000000000700000000" +
            "0000000302000000820101000000000000000100000000000000000000000000000000000000000000000000000000000000" +
            "02000000000000000201000000000000000000000000000000090000000000000000000000000000000a0000000000000001" +
            BINDING
    }
}
