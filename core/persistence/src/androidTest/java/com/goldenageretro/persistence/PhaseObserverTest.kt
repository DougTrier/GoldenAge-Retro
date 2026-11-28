/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Bounded diagnostic progress before cleanup can block (baseline 199, B198-1). Research: kotlinx.coroutines#3875 (an
 * open report: cooperative cancellation is not a hard timeout), the NonCancellable API documentation (finalizer
 * masking) and Instrumentation.sendStatus (a mechanism, not a delivery guarantee); generic guidance, not this app's
 * cause. Every hold uses a finite gate released in the test's own finally and asserts its evidence before release.
 */
@RunWith(AndroidJUnit4::class)
class PhaseObserverTest {
    private class Named(message: String) : RuntimeException(message)
    private class Resource

    /** Every line the observer sent, in order. */
    private class Lines {
        val all: MutableList<String> = Collections.synchronizedList(mutableListOf())
        fun sink(line: String) { all += line }
        fun count(state: String) = synchronized(all) { all.count { "state=$state " in it } }
        fun single(state: String) = synchronized(all) { all.single { "state=$state " in it } }
        fun index(state: String) = synchronized(all) { all.indexOfFirst { "state=$state " in it } }
    }

    private fun refusal(block: () -> Unit): String? = try {
        block()
        null
    } catch (refused: IllegalArgumentException) {
        refused.message
    }

    /** B01: records keep their order and the count cap; drops are counted; non-emitting phases stay quiet. */
    @Test fun b01RecordsAreOrderedAndBoundedByCountWithDropsCounted() {
        val lines = Lines()
        val tick = AtomicLong()
        val observer = PhaseObserver("ordered", lines::sink) { tick.getAndIncrement() }
        observer.begin(DiagnosticPhase.SCAN)
        observer.end(DiagnosticPhase.SCAN, 3)
        repeat(PhaseObserver.MAX_RECORDS + 5) { observer.end(DiagnosticPhase.CAPTURE, it.toLong()) }
        val records = observer.records()
        assertEquals("records keep their order", listOf("1:scan.begin@1", "2:scan.end=3@2"), records.take(2))
        assertEquals("the count cap holds", PhaseObserver.MAX_RECORDS, records.size)
        assertEquals("every drop is counted", PhaseObserver.MAX_RECORDS + 7 - records.size, observer.dropped)
        val sequence = records.map { it.substringBefore(':').toInt() }
        assertEquals("sequence numbers rise without gaps", (1..records.size).toList(), sequence)
        assertEquals("only emitting phases send lines", 2, lines.all.size)
        assertTrue("the first line names the started phase", "lastStarted=scan lastCompleted=null" in lines.all[0])
    }

    /** B02: record bytes stay capped, partial lines stop at their cap, and failure and terminal lines still leave. */
    @Test fun b02BytesAndPartialLinesAreCappedButFinalStatesStillLeave() {
        val lines = Lines()
        val observer = PhaseObserver("bytes", lines::sink)
        val marks = 60
        repeat(marks) { observer.end(DiagnosticPhase.REGISTER_MILESTONE, Long.MAX_VALUE) }
        val records = observer.records()
        assertTrue("record bytes stay within the cap", records.sumOf { it.length } <= PhaseObserver.MAX_BYTES)
        assertTrue("prerequisite: the byte cap, not the count cap, was reached",
            records.size < PhaseObserver.MAX_RECORDS)
        assertEquals("every record is kept or counted dropped", marks, records.size + observer.dropped)
        assertEquals("partial lines stop at their cap", PhaseObserver.MAX_PARTIALS, lines.count("partial"))
        observer.failed(Named("late"))
        observer.terminal(Named("late"), CleanupState.CONFIRMED)
        assertEquals("the failure line still leaves", 1, lines.count("failed_before_cleanup"))
        assertEquals("the terminal line still leaves", 1, lines.count("terminal"))
    }

    /** B03: only fixed labels and a cause category leave; a message holding a path or secret never does. */
    @Test fun b03OnlyFixedLabelsAndCauseCategoriesLeave() = runBlocking {
        val lines = Lines()
        val observer = PhaseObserver("redaction", lines::sink)
        val secret = Named("content://com.android.externalstorage/tree/primary%3ARoms/secret-token-123")
        observer.failed(secret)
        observer.terminal(secret, CleanupState.CONFIRMED)
        assertTrue("no throwable message is ever recorded",
            lines.all.none { "secret-token" in it || "content://" in it || "Roms" in it })
        assertEquals("only its category", 2, lines.all.count { "cause=other " in it })
        val timeout = runCatching { withTimeout(1) { awaitCancellation() } }.exceptionOrNull()
        assertEquals("prerequisite: a real timeout", CauseKind.TIMEOUT, timeout?.let { CauseKind.of(it) })
        assertEquals(CauseKind.CANCELLATION, CauseKind.of(CancellationException("x")))
        assertEquals(CauseKind.ASSERTION, CauseKind.of(AssertionError("x")))
        assertEquals(CauseKind.SQL, CauseKind.of(android.database.SQLException("x")))
        assertEquals("a free-text route is refused", "A route is a fixed label",
            refusal { PhaseObserver("Has/Path", lines::sink) })
    }

    /** B04: a completed body is progress, never a terminal or PASS; the terminal follows the release. */
    @Test fun b04ACompletedBodyIsProgressAndTheTerminalFollowsRelease() = runBlocking {
        val lines = Lines()
        val observer = PhaseObserver("success", lines::sink)
        assertEquals(5, observedOwnedResource(observer, ::Resource, { }, { }) { 5 })
        val completed = lines.single("body_completed")
        assertTrue("a completed body is not a terminal outcome", "outcome=" !in completed && "PASS" !in completed)
        assertEquals("exactly one terminal", 1, lines.count("terminal"))
        assertTrue("the terminal follows the body", lines.index("body_completed") < lines.index("terminal"))
        assertTrue("and the release", lines.all.indexOfFirst { "lastStarted=delete" in it } < lines.index("terminal"))
        assertTrue("it reports the confirmed release",
            "outcome=returned cleanup=confirmed" in lines.single("terminal"))
        assertEquals("the terminal is last", lines.index("terminal"), lines.all.size - 1)
    }

    /** B05: a body failure is observable while the close is held, then the same failure ends the run. */
    @Test fun b05ABodyFailureIsObservableBeforeAHeldClose() = runBlocking {
        val lines = Lines()
        val observer = PhaseObserver("held_close", lines::sink)
        val closing = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val failure = Named("body")
        var thrown: Throwable? = null
        val job = launch {
            thrown = runCatching {
                observedOwnedResource(observer, ::Resource, { closing.complete(Unit); gate.await() }, { }) {
                    throw failure
                }
            }.exceptionOrNull()
        }
        try {
            closing.await()
            assertEquals("the failure is observable before the held close is released", 1,
                lines.count("failed_before_cleanup"))
            assertTrue("cleanup is reported pending while held", "lastStarted=close" in lines.all.last() &&
                "cleanup=pending" in lines.all.last())
            assertEquals("no terminal while the close is held", 0, lines.count("terminal"))
        } finally { gate.complete(Unit) }
        job.join()
        assertSame("the body's own failure is rethrown", failure, thrown)
        assertTrue("the terminal reports the failure and the confirmed release",
            "outcome=failed cause=other cleanup=confirmed" in lines.single("terminal"))
    }

    /** B06: a cancellation is observable while the close is held; the job then ends cancelled. */
    @Test fun b06ACancellationIsObservableBeforeAHeldClose() = runBlocking {
        val lines = Lines()
        val observer = PhaseObserver("held_cancel", lines::sink)
        val entered = CompletableDeferred<Unit>()
        val closing = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val job = launch {
            observedOwnedResource(observer, ::Resource, { closing.complete(Unit); gate.await() }, { }) {
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        try {
            entered.await()
            job.cancel()
            closing.await()
            assertTrue("the cancellation is observable before the held close is released",
                "cause=cancellation" in lines.single("failed_before_cleanup"))
            assertEquals("no terminal while the close is held", 0, lines.count("terminal"))
        } finally { gate.complete(Unit) }
        job.join()
        assertTrue("the job ends cancelled, never a success", job.isCancelled)
        assertTrue("the terminal reports the cancellation",
            "outcome=failed cause=cancellation cleanup=confirmed" in lines.single("terminal"))
    }

    /** B07: a sink that always fails cannot mask the body's failure or turn a success into a failure. */
    @Test fun b07AFailingSinkNeverMasksThePrimaryOrASuccess() = runBlocking {
        val failing: (String) -> Unit = { throw Named("sink") }
        val observer = PhaseObserver("failing_sink", failing)
        val failure = Named("body")
        val thrown = runCatching { observedOwnedResource(observer, ::Resource, { }, { }) { throw failure } }
            .exceptionOrNull()
        assertSame("the body's own failure is rethrown despite the failing sink", failure, thrown)
        assertEquals("the sink failure is not suppressed into it", 0, failure.suppressed.size)
        assertTrue("sink failures are counted", observer.sinkFailures > 0)
        assertEquals("nothing was delivered", 0, observer.emitted)
        val quiet = PhaseObserver("failing_sink", failing)
        assertEquals("a success stays a success", 3, observedOwnedResource(quiet, ::Resource, { }, { }) { 3 })
    }

    /** B08: confirmed, unconfirmed, delete-failed and never-acquired releases are each reported as reached. */
    @Test fun b08EachCleanupStateIsReportedAsReached() = runBlocking {
        suspend fun terminal(close: suspend (Resource) -> Unit, delete: suspend () -> Unit,
            acquire: () -> Resource = ::Resource): String {
            val lines = Lines()
            runCatching { observedOwnedResource(PhaseObserver("cleanup", lines::sink), acquire, close, delete) { 1 } }
            return lines.single("terminal")
        }
        assertTrue("a confirmed release is reported confirmed", "cleanup=confirmed" in terminal({ }, { }))
        val unconfirmed = terminal({ throw Named("close") }, { })
        assertTrue("an unconfirmed close is reported unconfirmed", "cleanup=unconfirmed" in unconfirmed)
        assertFalse("never as a returned outcome", "outcome=returned" in unconfirmed)
        assertTrue("a failed delete is reported", "cleanup=delete_failed" in terminal({ }, { throw Named("delete") }))
        assertTrue("a failed acquisition owns nothing",
            "cleanup=not_acquired" in terminal({ }, { }) { throw Named("acquire") })
    }
}
