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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** Independently authored GSJ1 field offsets/bytes; this does not test a database or network worker. */
class ScrapeRunRecordTest {
    @Test fun literalVersionOneBindsEveryFieldWithoutGrantingExecution() {
        val record = checkNotNull(ScrapeRunCodec.decode(literal()))
        assertEquals(ScrapeRunIdentity(id(1), id(2), id(3), id(4), 5), record.plan.identity)
        assertEquals(3L, record.plan.total)
        assertEquals(ScrapeRunOptions(ScrapeRunProvider.SCREEN_SCRAPER, 130, true, 7), record.plan.options)
        assertEquals(6L, record.revision)
        assertEquals(ScrapeRunState.PAUSED, record.state)
        assertEquals(ScrapeRunCounts(1, 0, 0, 0, 2), record.counts)
        assertEquals(2L, record.claimed)
        assertEquals(listOf(ScrapeRunPending(id(9), id(10), 1)), record.pending)
        assertArrayEquals(literal(), ScrapeRunCodec.encode(record))
    }

    @Test fun everyTruncationExtraByteAndOversizeRecordRefuses() {
        val bytes = literal()
        for (length in bytes.indices) assertNull("prefix length=" + length, ScrapeRunCodec.decode(bytes.copyOf(length)))
        assertNull(ScrapeRunCodec.decode(bytes + byteArrayOf(0)))
        assertNull(ScrapeRunCodec.decode(ByteArray(ScrapeRunCodec.MAX_BYTES + 1)))
        assertArrayEquals(bytes, ScrapeRunCodec.encode(checkNotNull(ScrapeRunCodec.decode(bytes))))
    }

    @Test fun unknownEnvelopeFieldsRefuse() {
        val bad = listOf(
            changed { putInt(0, 0) }, changed { putInt(4, 2) }, changed { put(104, 99.toByte()) },
            changed { putInt(105, 1 shl 20) }, changed { put(109, 2.toByte()) },
            changed { put(110, 5.toByte()) }, changed { put(159, 5.toByte()) },
        )
        for ((index, bytes) in bad.withIndex()) assertNull("invalid envelope=" + index, ScrapeRunCodec.decode(bytes))
    }

    @Test fun invalidCountersReferencesAndFalseCompletionRefuse() {
        for (offset in listOf(72, 80)) assertNull(ScrapeRunCodec.decode(changed { putLong(offset, 0) }))
        for (offset in listOf(88, 96, 111, 119, 127, 135, 143, 151, 192)) {
            assertNull("negative field offset=" + offset, ScrapeRunCodec.decode(changed { putLong(offset, -1) }))
        }
        assertNull(ScrapeRunCodec.decode(changed { putLong(111, Long.MAX_VALUE) }))
        assertNull(ScrapeRunCodec.decode(changed { putLong(151, 3) }))
        assertNull(ScrapeRunCodec.decode(changed { put(110, 3.toByte()) }))
        assertNull(ScrapeRunCodec.decode(changed { putInt(105, 0); put(109, 0.toByte()) }))
        assertNull(ScrapeRunCodec.decode(changed { putLong(96, LibraryCaptureRows.MAX_TARGETS + 1) }))
    }

    @Test fun duplicatedPendingGameAttemptOrOrdinalCannotReplaceAnotherItem() {
        val valid = twoPending()
        assertNotNull(ScrapeRunCodec.decode(valid))
        val fields = listOf(Triple(160, 200, 16), Triple(176, 216, 16), Triple(192, 232, 8))
        for ((source, target, length) in fields) {
            val duplicate = valid.copyOf()
            duplicate.copyInto(duplicate, target, source, source + length)
            assertNull("duplicate pending field=" + source, ScrapeRunCodec.decode(duplicate))
        }
    }

    @Test fun recordOwnsItsPendingListAndCodecOwnsBothByteArrays() {
        val input = literal()
        val decoded = checkNotNull(ScrapeRunCodec.decode(input))
        input.fill(0)
        assertArrayEquals(literal(), ScrapeRunCodec.encode(decoded))
        val source = decoded.pending.toMutableList()
        val record = ScrapeRunRecord(decoded.plan, decoded.revision, decoded.state,
            decoded.counts, decoded.claimed, source)
        source.clear()
        assertEquals(decoded.pending, record.pending)
        assertThrows(UnsupportedOperationException::class.java) {
            (record.pending as MutableList<ScrapeRunPending>).clear()
        }
        val first = ScrapeRunCodec.encode(record)
        val second = ScrapeRunCodec.encode(record)
        assertNotSame(first, second)
        first.fill(0)
        assertArrayEquals(literal(), second)
    }

    @Test fun freeProviderAndTerminalStatesKeepExplicitInertOptions() {
        val original = checkNotNull(ScrapeRunCodec.decode(literal()))
        val free = ScrapeRunOptions(ScrapeRunProvider.FREE_ART, ScrapeRunOptions.FREE_ROLES, false, -1)
        val plan = original.plan.copy(total = 0, options = free)
        for (state in ScrapeRunState.entries) {
            val record = ScrapeRunRecord(plan, 1, state, ScrapeRunCounts(0, 0, 0, 0, 0), 0, emptyList())
            val decoded = checkNotNull(ScrapeRunCodec.decode(ScrapeRunCodec.encode(record)))
            assertEquals(state, decoded.state)
            assertEquals(free, decoded.plan.options)
        }
        assertThrows(IllegalArgumentException::class.java) { free.copy(details = true) }
        assertThrows(IllegalArgumentException::class.java) { free.copy(credentialRevision = 0) }
        assertThrows(IllegalArgumentException::class.java) { free.copy(roles = ScrapeRunRole.MANUAL.bit) }
        assertNotNull(original.plan.options.copy(roles = 0, details = true, credentialRevision = 0))
    }

    @Test fun fourPendingItemsFitTheBoundAndCountsCannotOverflow() {
        val original = checkNotNull(ScrapeRunCodec.decode(literal()))
        val pending = (0L until 4L).map { ScrapeRunPending(id(it + 10), id(it + 20), it) }
        val record = ScrapeRunRecord(original.plan.copy(total = 4), 1, ScrapeRunState.INTERRUPTED,
            ScrapeRunCounts(0, 0, 0, 0, Long.MAX_VALUE), 4, pending)
        val bytes = ScrapeRunCodec.encode(record)
        assertEquals(320, bytes.size)
        val decoded = checkNotNull(ScrapeRunCodec.decode(bytes))
        assertEquals(pending, decoded.pending)
        assertEquals(Long.MAX_VALUE, decoded.counts.requests)
        assertThrows(IllegalArgumentException::class.java) {
            ScrapeRunRecord(record.plan.copy(total = 5), 1, record.state, record.counts, 5,
                pending + ScrapeRunPending(id(40), id(41), 4))
        }
        assertThrows(ArithmeticException::class.java) { ScrapeRunCounts(Long.MAX_VALUE, 1, 0, 0, 0).processed }
    }

    private fun id(low: Long): UUID = UUID(0, low)
    private fun changed(change: ByteBuffer.() -> Unit): ByteArray = literal().also { ByteBuffer.wrap(it).change() }
    private fun twoPending(): ByteArray = literal().copyOf(240).also {
        ByteBuffer.wrap(it).apply {
            put(159, 2.toByte()); putLong(151, 3)
            putLong(208, 11); putLong(224, 12); putLong(232, 2)
        }
    }

    /** Python struct.pack, big-endian, from the reviewed968 layout; never generated by the codec under test. */
    private fun literal(): ByteArray {
        val hex = LITERAL
        return ByteArray(hex.length / 2) { index -> hex.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
    }

    private companion object {
        const val LITERAL = "47534a3100000001000000000000000000000000000000010000000000000000" +
            "0000000000000002000000000000000000000000000000030000000000000000" +
            "0000000000000004000000000000000500000000000000060000000000000007" +
            "0000000000000003020000008201010000000000000001000000000000000000" +
            "0000000000000000000000000000000000000000000002000000000000000201" +
            "000000000000000000000000000000090000000000000000000000000000000a" +
            "0000000000000001"
    }
}
