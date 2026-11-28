/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.storage

import java.io.IOException
import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** A test-owned Error, so identity (not a generic type) proves it was never converted. */
private class InjectedError : Error("injected error")

/**
 * Rejection, stream failure, ownership and cancellation. Every failure is thrown, never returned as success; partial
 * staging output is left as it was. In-memory test streams only: no file, NAS or durability is involved.
 */
class CacheTransferFailureTest {
    private val fixtures = TransferFixtures
    private val abc = "abc".toByteArray(Charsets.UTF_8)

    private fun abcStreams() = RecordingStreams(mapOf(fixtures.id(1) to abc))

    private fun abcManifest() = fixtures.manifest(fixtures.member(1, 3, TransferFixtures.ABC_SHA))

    private fun failure(
        manifest: CacheTransferManifest,
        streams: RecordingStreams,
        flag: CacheTransferCancellation = TransferFlag(),
    ): Throwable? = runCatching { CacheTransferEngine.transfer(manifest, streams, flag) }.exceptionOrNull()

    private fun rejection(memberNumber: Long, reason: CacheTransferRejection.Reason, thrown: Throwable?): String {
        val rejected = thrown as? CacheTransferRejection
        return "${rejected?.memberId}/${rejected?.reason} expected ${fixtures.id(memberNumber)}/$reason"
    }

    private fun assertRejected(
        message: String,
        memberNumber: Long,
        reason: CacheTransferRejection.Reason,
        thrown: Throwable?,
    ) {
        val rejected = thrown as? CacheTransferRejection
        assertTrue("$message: ${rejection(memberNumber, reason, thrown)}",
            rejected != null && rejected.memberId == fixtures.id(memberNumber) && rejected.reason == reason)
    }

    private fun source(streams: RecordingStreams) = streams.sources.getValue(fixtures.id(1))

    private fun output(streams: RecordingStreams) = streams.outputs.getValue(fixtures.id(1))

    @Test fun aPrematureEndOfStreamIsRejected() {
        val streams = RecordingStreams(mapOf(fixtures.id(1) to fixtures.pattern(9)))
        val thrown = failure(fixtures.manifest(fixtures.member(1, 10, TransferFixtures.PATTERN_10_SHA)), streams)
        assertRejected("a source ending one byte early is rejected", 1,
            CacheTransferRejection.Reason.PrematureEndOfStream, thrown)
        assertEquals("the partial output is left, not flushed", 0, output(streams).flushes)
        assertEquals("both streams still close", listOf(1, 1), listOf(output(streams).closes, source(streams).closes))
    }

    @Test fun trailingDataIsRejectedAndNeverWritten() {
        val streams = RecordingStreams(mapOf(fixtures.id(1) to fixtures.pattern(10) + byteArrayOf(42)))
        val thrown = failure(fixtures.manifest(fixtures.member(1, 10, TransferFixtures.PATTERN_10_SHA)), streams)
        assertRejected("one trailing byte is rejected", 1, CacheTransferRejection.Reason.TrailingData, thrown)
        assertArrayEquals("the trailing byte was never written", fixtures.pattern(10),
            output(streams).written.toByteArray())
    }

    @Test fun aZeroCountReadIsRejectedWithoutSpinning() {
        val streams = abcStreams()
        streams.configureSource = { _, source -> source.scripted[1] = 0 }
        val thrown = failure(abcManifest(), streams)
        assertRejected("a zero-byte read is rejected", 1, CacheTransferRejection.Reason.InvalidReadCount, thrown)
        assertEquals("exactly one read was attempted", listOf(3), source(streams).requests)
        assertEquals("nothing was written", 0, output(streams).written.size())
    }

    @Test fun impossibleReadCountsAreRejected() {
        // (read number, reported count): above the 3-byte request, negative but not EOF, and a zero-count EOF probe.
        listOf(1 to 4, 1 to -2, 2 to 0).forEach { (read, count) ->
            val streams = abcStreams()
            streams.configureSource = { _, source -> source.scripted[read] = count }
            assertRejected("read $read returning $count is rejected", 1, CacheTransferRejection.Reason.InvalidReadCount,
                failure(abcManifest(), streams))
        }
    }

    @Test fun aDigestMismatchIsRejected() {
        val streams = RecordingStreams(mapOf(fixtures.id(1) to "abd".toByteArray(Charsets.UTF_8)))
        assertRejected("different bytes of the right length are rejected", 1,
            CacheTransferRejection.Reason.DigestMismatch, failure(abcManifest(), streams))
        assertEquals("a mismatched member is never flushed", 0, output(streams).flushes)
        val empty = RecordingStreams(mapOf(fixtures.id(1) to ByteArray(0)))
        assertRejected("an empty member with the wrong digest is rejected", 1,
            CacheTransferRejection.Reason.DigestMismatch,
            failure(fixtures.manifest(fixtures.member(1, 0, TransferFixtures.ABC_SHA)), empty))
    }

    @Test fun aSourceOpenFailureKeepsItsIdentityAndOpensNoStaging() {
        val streams = abcStreams()
        val opening = IOException("source open")
        streams.sourceOpenFailure = opening
        assertSame("the source open failure is thrown as itself", opening, failure(abcManifest(), streams))
        assertEquals("no staging output was opened", listOf("open source m1"), streams.events)
    }

    @Test fun aStagingOpenFailureStillClosesTheSource() {
        val streams = abcStreams()
        val opening = IOException("staging open")
        streams.stagingOpenFailure = opening
        assertSame("the staging open failure is thrown as itself", opening, failure(abcManifest(), streams))
        assertEquals("the opened source is closed once", 1, source(streams).closes)
    }

    @Test fun readWriteAndFlushFailuresKeepTheirIdentityAndCloseBothOutputFirst() {
        val read = IOException("read")
        val write = IOException("write")
        val flush = IOException("flush")
        listOf<(RecordingStreams) -> Throwable>(
            { s -> s.configureSource = { _, source -> source.readFailure = read }; read },
            { s -> s.configureOutput = { _, out -> out.writeFailure = write }; write },
            { s -> s.configureOutput = { _, out -> out.flushFailure = flush }; flush },
        ).forEach { inject ->
            val streams = abcStreams()
            val expected = inject(streams)
            assertSame("the stream failure ${expected.message} is thrown as itself", expected,
                failure(abcManifest(), streams))
            assertEquals("${expected.message}: output closes then input",
                listOf("close staging m1", "close source m1"), streams.events.filter { it.startsWith("close") })
        }
    }

    @Test fun aCloseFailureOnAnOtherwiseVerifiedMemberIsTheFailure() {
        val outputClose = IOException("output close")
        val streams = abcStreams()
        streams.configureOutput = { _, out -> out.closeFailure = outputClose }
        assertSame("an output close failure fails the transfer", outputClose, failure(abcManifest(), streams))
        assertEquals("the source still closes", 1, source(streams).closes)
        val inputClose = IOException("input close")
        val second = abcStreams()
        second.configureSource = { _, source -> source.closeFailure = inputClose }
        assertSame("an input close failure fails the transfer", inputClose, failure(abcManifest(), second))
    }

    @Test fun thePrimaryFailureSurvivesBothCloseFailures() {
        val read = IOException("read")
        val outputClose = IOException("output close")
        val inputClose = IOException("input close")
        val streams = abcStreams()
        streams.configureSource = { _, source ->
            source.readFailure = read
            source.closeFailure = inputClose
        }
        streams.configureOutput = { _, out -> out.closeFailure = outputClose }
        val thrown = failure(abcManifest(), streams)
        assertSame("the read failure stays primary", read, thrown)
        assertEquals("both close failures are suppressed, output first", listOf(outputClose, inputClose),
            thrown?.suppressed?.toList())
        assertEquals("both closes were attempted", listOf(1, 1), listOf(output(streams).closes, source(streams).closes))
    }

    @Test fun anErrorIsNeverConverted() {
        val error = InjectedError()
        val streams = abcStreams()
        streams.configureSource = { _, source -> source.readFailure = error }
        assertSame("the injected Error keeps its identity", error, failure(abcManifest(), streams))
        assertEquals("both streams close", listOf(1, 1), listOf(output(streams).closes, source(streams).closes))
    }

    @Test fun aLaterMemberFailureLeavesNoResultAndKeepsEarlierStaging() {
        val manifest = fixtures.manifest(fixtures.member(1, 3, TransferFixtures.ABC_SHA),
            fixtures.member(2, 3, TransferFixtures.ABC_SHA))
        val streams = RecordingStreams(
            mapOf(fixtures.id(1) to abc, fixtures.id(2) to "abd".toByteArray(Charsets.UTF_8)),
        )
        var result: CacheTransferVerifiedStaging? = null
        val thrown = runCatching { result = CacheTransferEngine.transfer(manifest, streams, TransferFlag()) }
            .exceptionOrNull()
        assertRejected("the second member is rejected", 2, CacheTransferRejection.Reason.DigestMismatch, thrown)
        assertEquals("no partial result exists", null, result)
        assertArrayEquals("the first member's staging is left intact", abc,
            streams.outputs.getValue(fixtures.id(1)).written.toByteArray())
    }

    @Test fun cancellationBeforeOpeningOpensNothing() {
        val streams = abcStreams()
        val flag = TransferFlag().apply { cancelled = true }
        assertTrue("cancellation is thrown", failure(abcManifest(), streams, flag) is CancellationException)
        assertEquals("nothing was opened", emptyList<String>(), streams.events)
        assertTrue("the flag is not cleared", flag.cancelled)
    }

    @Test fun cancellationBeforeTheFirstReadReadsNothing() {
        val streams = abcStreams()
        val flag = TransferFlag()
        streams.configureOutput = { _, _ -> flag.cancelled = true }
        assertTrue("cancellation is thrown", failure(abcManifest(), streams, flag) is CancellationException)
        assertEquals("no read happened", emptyList<Int>(), source(streams).requests)
        assertEquals("both streams close", listOf(1, 1), listOf(output(streams).closes, source(streams).closes))
    }

    @Test fun cancellationAfterAReadWritesNothing() {
        val streams = abcStreams()
        val flag = TransferFlag()
        streams.configureSource = { _, source -> source.onRead = { flag.cancelled = true } }
        assertTrue("cancellation is thrown", failure(abcManifest(), streams, flag) is CancellationException)
        assertEquals("the read bytes were not written", 0, output(streams).written.size())
    }

    @Test fun cancellationAfterAWriteStopsBeforeTheNextRead() {
        val streams = RecordingStreams(mapOf(fixtures.id(1) to fixtures.pattern(10)), chunk = 1)
        val flag = TransferFlag()
        streams.configureOutput = { _, out -> out.onWrite = { flag.cancelled = true } }
        val thrown = failure(fixtures.manifest(fixtures.member(1, 10, TransferFixtures.PATTERN_10_SHA)), streams, flag)
        assertTrue("cancellation is thrown", thrown is CancellationException)
        assertEquals("no second read followed the cancelled write", listOf(10), source(streams).requests)
        assertEquals("exactly one byte was staged", 1, output(streams).written.size())
    }

    @Test fun cancellationBeforeTerminalVerificationSkipsTheProbe() {
        val streams = RecordingStreams(mapOf(fixtures.id(1) to ByteArray(0)))
        val flag = TransferFlag()
        streams.configureOutput = { _, _ -> flag.cancelled = true }
        val thrown = failure(fixtures.manifest(fixtures.member(1, 0, TransferFixtures.EMPTY_SHA)), streams, flag)
        assertEquals("the end-of-stream probe was not read", emptyList<Int>(), source(streams).requests)
        assertTrue("cancellation is thrown", thrown is CancellationException)
    }

    @Test fun cancellationAfterTerminalVerificationIsNotFlushed() {
        val streams = abcStreams()
        val flag = TransferFlag()
        streams.configureSource = { _, source -> source.onRead = { count -> if (count == -1) flag.cancelled = true } }
        val thrown = failure(abcManifest(), streams, flag)
        assertEquals("a cancelled verified member is not flushed", 0, output(streams).flushes)
        assertTrue("cancellation is thrown", thrown is CancellationException)
    }

    @Test fun cancellationBetweenMembersOpensNoFurtherMember() {
        val manifest = fixtures.manifest(fixtures.member(1, 3, TransferFixtures.ABC_SHA),
            fixtures.member(2, 3, TransferFixtures.ABC_SHA))
        val streams = RecordingStreams(mapOf(fixtures.id(1) to abc, fixtures.id(2) to abc))
        val flag = TransferFlag()
        streams.configureOutput = { id, out -> if (id == fixtures.id(1)) out.onClose = { flag.cancelled = true } }
        assertTrue("cancellation is thrown", failure(manifest, streams, flag) is CancellationException)
        assertEquals("the second member never opened", listOf(fixtures.id(1)), streams.membersSeen.map { it.memberId })
    }

    @Test fun cancellationAfterTheLastCloseStillReturnsNoResult() {
        val streams = abcStreams()
        val flag = TransferFlag()
        streams.configureOutput = { _, out -> out.onClose = { flag.cancelled = true } }
        var result: CacheTransferVerifiedStaging? = null
        val thrown = runCatching { result = CacheTransferEngine.transfer(abcManifest(), streams, flag) }
            .exceptionOrNull()
        assertTrue("cancellation observed after the last close is thrown", thrown is CancellationException)
        assertEquals("no result is returned", null, result)
    }

    @Test fun aCancellationCallbackExceptionKeepsItsIdentity() {
        val streams = abcStreams()
        val own = IllegalStateException("owner check failed")
        var reads = 0
        streams.configureSource = { _, source -> source.onRead = { reads++ } }
        val flag = CacheTransferCancellation { if (reads > 0) throw own else false }
        assertSame("the callback's own exception propagates", own, failure(abcManifest(), streams, flag))
        assertEquals("both streams close", listOf(1, 1), listOf(output(streams).closes, source(streams).closes))
    }

    @Test fun cancellationStaysPrimaryOverACloseFailure() {
        val streams = abcStreams()
        val flag = TransferFlag()
        val outputClose = IOException("output close")
        streams.configureSource = { _, source -> source.onRead = { flag.cancelled = true } }
        streams.configureOutput = { _, out -> out.closeFailure = outputClose }
        val thrown = failure(abcManifest(), streams, flag)
        assertTrue("cancellation is primary", thrown is CancellationException)
        assertEquals("the close failure is suppressed onto it", listOf(outputClose), thrown?.suppressed?.toList())
    }
}
