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
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Exact helper-boundary regressions for baseline 205.
 *
 * - v01–v05 (B204-1) drive [ScanOverlapRecorder] through actual event orders and refuse each non-overlap by name.
 * - w01 (B204-2) uses the real route: real DurableStore owners, real reopen, real namespace deletion.
 * - w02–w06 use [withOwners], the exact wiring withBurstStore uses, with fake owners and fake close callbacks. They are
 *   helper failure-path evidence only, never an actual SQLite close failure.
 * - x01–x07 (baseline 206) use the same [withOwners] and [reopenOwner] that withLargeLibraryOwners and the i07/i08
 *   routes use, with fake owners, acquisitions and close callbacks: helper evidence only, never an actual SQLite
 *   failure.
 */
@RunWith(AndroidJUnit4::class)
class BurstOwnershipTest {
    /** V01: submissions with no scan entry are refused as not entered. */
    @Test fun v01AScanNeverEnteredIsRefused() = runBlocking {
        val recorder = ScanOverlapRecorder()
        recorder.submitting { }
        recorder.scanFinished()
        assertEquals("a scan never entered is refused", OverlapAccount.NOT_ENTERED, recorder.account().verdict)
        assertFalse("no unentered account is proven", recorder.account().proven)
    }

    /** V02: a burst submitted before the scan body's entry is sequential and refused. */
    @Test fun v02ASubmissionBeforeScanEntryIsRefused() = runBlocking {
        val recorder = ScanOverlapRecorder()
        recorder.submitting { }
        assertTrue("the late entry is still the first entry", providerEntry(recorder))
        assertEquals("a submission before scan entry is refused", OverlapAccount.SEQUENTIAL,
            recorder.account().verdict)
        assertFalse("no sequential account is proven", recorder.account().proven)
    }

    /** V03: a scan that finished before the burst's last submission is refused. */
    @Test fun v03AScanFinishedBeforeTheSubmissionsIsRefused() = runBlocking {
        val recorder = ScanOverlapRecorder()
        assertTrue("the scan body entered", providerEntry(recorder))
        recorder.scanFinished()
        recorder.submitting { }
        assertEquals("a scan finished before the submissions is refused", OverlapAccount.COMPLETED,
            recorder.account().verdict)
        assertFalse("no finished-first account is proven", recorder.account().proven)
    }

    /** V04: an entered scan with no recorded submission is refused as missing evidence. */
    @Test fun v04MissingSubmissionEvidenceIsRefused() = runBlocking {
        val recorder = ScanOverlapRecorder()
        assertTrue("the scan body entered", providerEntry(recorder))
        recorder.scanFinished()
        assertEquals("missing submission evidence is refused", OverlapAccount.NO_SUBMISSION,
            recorder.account().verdict)
        assertFalse("no account without submissions is proven", recorder.account().proven)
    }

    /** V05: entry, then every submission, then the finish: overlapped, from the recorder's own order. */
    @Test fun v05EntryThenSubmissionsThenFinishIsOverlapped() = runBlocking {
        val recorder = ScanOverlapRecorder()
        assertTrue("the scan body entered", providerEntry(recorder))
        assertFalse("only the first provider query is the entry", providerEntry(recorder))
        assertTrue("the completed entry is observed", recorder.awaitEntered(BurstStore.PREMISE_MILLIS))
        assertEquals("the block's own result is returned", 2, recorder.submitting { 1 + 1 })
        recorder.scanFinished()
        val account = recorder.account()
        assertEquals("entry, submissions, then finish are overlapped", OverlapAccount.OVERLAPPED, account.verdict)
        val order = listOfNotNull(account.entered, account.firstSubmission, account.lastSubmission, account.finished)
        assertEquals("all four actual events are recorded", 4, order.size)
        assertEquals("the recorded order is strict", order.sorted().distinct(), order)
    }

    /** W01: real route; two reopens; every owner closes once; the namespace is deleted after the last close. */
    @Test fun w01EveryRealOwnerClosesBeforeTheNamespaceIsDeleted() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var seen: BurstStore? = null
        val owners = mutableListOf<DurableStore>()
        withBurstStore { bs ->
            seen = bs
            repeat(3) {
                owners += if (it == 0) bs.store else bs.reopen()
                bs.store.navigationStatus()
            }
            assertTrue("the real namespace exists while owned",
                DatabaseGenerations.directory(context, bs.name).exists())
            assertTrue("each reopen is a fresh owner", owners[0] !== owners[1] && owners[1] !== owners[2])
            assertEquals("only the current owner is open before cleanup", listOf(true, true, false),
                bs.ownersClosed())
        }
        val bs = requireNotNull(seen)
        assertEquals("every real owner's close is confirmed", listOf(true, true, true), bs.ownersClosed())
        assertFalse("the namespace is deleted after every confirmed close",
            DatabaseGenerations.directory(context, bs.name).exists())
    }

    /** W02: the original closed, the reopened owner's close fails: the namespace is retained and reported. */
    @Test fun w02AReopenedOwnersUnconfirmedCloseRetainsTheNamespace() = runBlocking {
        val log = mutableListOf<String>()
        val failure = FakeCloseFailure("reopened")
        val close = closer(log, mapOf("reopened" to failure))
        val outcome = runCatching {
            withOwners({ Owner("original") }, close, { log += "delete" }) { owners -> fakeReopen(owners, "reopened") }
        }
        assertFalse("a reopened owner's unconfirmed close retains the namespace", "delete" in log)
        assertSame("the reopened owner's close failure is reported", failure, outcome.exceptionOrNull())
        assertTrue("its retention is named", failure.suppressed.single() is UnconfirmedRelease)
        assertEquals("each owner is closed once, in order", listOf("close original", "close reopened"), log)
    }

    /** W03: a body failure stays primary; the current owner's close failure and retention are suppressed into it. */
    @Test fun w03TheCurrentOwnersCloseFailureIsSuppressedIntoTheBodyFailure() = runBlocking {
        val log = mutableListOf<String>()
        val body = IllegalStateException("body")
        val failure = FakeCloseFailure("reopened")
        val close = closer(log, mapOf("reopened" to failure))
        val outcome = runCatching {
            withOwners({ Owner("original") }, close, { log += "delete" }) { owners ->
                fakeReopen(owners, "reopened")
                throw body
            }
        }
        val suppressed = body.suppressed.toList()
        assertTrue("the current owner's close failure is suppressed into the body failure",
            suppressed.size == 2 && suppressed[0] === failure && suppressed[1] is UnconfirmedRelease)
        assertSame("the body failure is the same instance", body, outcome.exceptionOrNull())
        assertFalse("nothing is deleted beneath the unconfirmed owner", "delete" in log)
    }

    /** W04: cancellation during the body with two owners: each closes once in order, then one delete. */
    @Test fun w04CancellationClosesEveryOwnerOnceThenDeletesOnce() = runBlocking {
        val log = mutableListOf<String>()
        val entered = CompletableDeferred<Unit>()
        val job = launch {
            withOwners({ Owner("original") }, closer(log, emptyMap()), { log += "delete" }) { owners ->
                fakeReopen(owners, "reopened")
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        entered.await()
        job.cancelAndJoin()
        assertEquals("both owners close once in acquisition order, then one delete",
            listOf("close original", "close reopened", "delete"), log)
        assertTrue("the job ends cancelled", job.isCancelled)
    }

    /** W05: the original's close fails during reopen: the body's failure; never retried; no adoption; no delete. */
    @Test fun w05AFailedCloseIsNeverRetried() = runBlocking {
        val log = mutableListOf<String>()
        val failure = FakeCloseFailure("original")
        var adopted = false
        val close = closer(log, mapOf("original" to failure))
        val outcome = runCatching {
            withOwners({ Owner("original") }, close, { log += "delete" }) { owners ->
                fakeReopen(owners, "reopened")
                adopted = true
            }
        }
        assertEquals("a failed close is never retried", listOf("close original"), log)
        assertSame("the close failure is the body's own", failure, outcome.exceptionOrNull())
        assertFalse("no new owner is adopted after a failed close", adopted)
        assertTrue("the retention is named", failure.suppressed.single() is UnconfirmedRelease)
    }

    /** W06: acquisition throws: the same instance; nothing is closed or deleted. */
    @Test fun w06AFailedAcquisitionClosesAndDeletesNothing() = runBlocking {
        val log = mutableListOf<String>()
        val failure = IllegalStateException("acquire")
        val outcome = runCatching {
            withOwners<Owner, Unit>({ throw failure }, closer(log, emptyMap()), { log += "delete" }) { }
        }
        assertSame("the acquisition failure is the same instance", failure, outcome.exceptionOrNull())
        assertTrue("nothing is closed or deleted", log.isEmpty())
    }

    /** X01: the reopened acquisition fails after the current owner's confirmed close: nothing adopted; one delete. */
    @Test fun x01AFailedReopenedAcquisitionAdoptsNothing() = runBlocking {
        val log = mutableListOf<String>()
        val failure = IllegalStateException("fake acquisition")
        val outcome = runCatching {
            withOwners({ Owner("original") }, closer(log, emptyMap()), { log += "delete" }) { owners ->
                owners.reopenOwner(owners.current, opener(log, "reopened", failure))
            }
        }
        assertEquals("the current owner closes before the next acquisition", listOf("close original", "open reopened"),
            log.take(2))
        assertSame("the acquisition failure is the same instance", failure, outcome.exceptionOrNull())
        assertEquals("every acquired owner was confirmed, so one delete follows", 3, log.size)
        assertEquals("and that delete is last", "delete", log.last())
    }

    /** X02: the original's close fails in reopen and the body finishes: no adoption; the sticky failure retains. */
    @Test fun x02AStickyCloseFailureIsNeverLost() = runBlocking {
        val log = mutableListOf<String>()
        val failure = FakeCloseFailure("original")
        val close = closer(log, mapOf("original" to failure))
        var adopted = -1
        var caught: Throwable? = null
        val outcome = runCatching {
            withOwners({ Owner("original") }, close, { log += "delete" }) { owners ->
                caught = runCatching { owners.reopenOwner(owners.current, opener(log, "reopened")) }.exceptionOrNull()
                adopted = owners.size
            }
        }
        assertEquals("no owner is adopted after a failed close", 1, adopted)
        assertFalse("a sticky close failure is never lost", "delete" in log)
        assertSame("the close failure reaches the body", failure, caught)
        assertSame("cleanup reports the same sticky instance", failure, outcome.exceptionOrNull())
        assertEquals("the failed close is never retried and nothing is acquired", listOf("close original"), log)
        assertTrue("its retention is named", failure.suppressed.single() is UnconfirmedRelease)
    }

    /** X03: a body failure after a sticky close failure: body primary; the close failure then the retention. */
    @Test fun x03ABodyFailureKeepsTheStickyCloseFailureInOrder() = runBlocking {
        val log = mutableListOf<String>()
        val body = IllegalStateException("body")
        val failure = FakeCloseFailure("original")
        val close = closer(log, mapOf("original" to failure))
        val outcome = runCatching {
            withOwners({ Owner("original") }, close, { log += "delete" }) { owners ->
                runCatching { owners.reopenOwner(owners.current, opener(log, "reopened")) }
                throw body
            }
        }
        val suppressed = body.suppressed.toList()
        assertTrue("the sticky close failure then the retention are suppressed into the body failure",
            suppressed.size == 2 && suppressed[0] === failure && suppressed[1] is UnconfirmedRelease)
        assertSame("the body failure is the same instance", body, outcome.exceptionOrNull())
        assertEquals("one close attempt only; no delete", listOf("close original"), log)
    }

    /** X04: cancelled after the reopened acquisition while its close fails: cancelled, retained, reported. */
    @Test fun x04CancellationNeverHidesARetainedNamespace() = runBlocking {
        val log = mutableListOf<String>()
        val failure = FakeCloseFailure("reopened")
        val close = closer(log, mapOf("reopened" to failure))
        val entered = CompletableDeferred<Unit>()
        var primary: Throwable? = null
        val job = launch {
            try {
                withOwners({ Owner("original") }, close, { log += "delete" }) { owners ->
                    owners.reopenOwner(owners.current, opener(log, "reopened"))
                    entered.complete(Unit)
                    awaitCancellation()
                }
            } catch (cancelled: CancellationException) {
                primary = cancelled
                throw cancelled
            }
        }
        entered.await()
        job.cancelAndJoin()
        assertEquals("cleanup closes the reopened owner once and deletes nothing",
            listOf("close original", "open reopened", "close reopened"), log)
        val suppressed = requireNotNull(primary).suppressed.toList()
        assertTrue("the cancellation carries the close failure then the retention",
            suppressed.size == 2 && suppressed[0] === failure && suppressed[1] is UnconfirmedRelease)
        assertTrue("the job ends cancelled", job.isCancelled)
    }

    /** X05: a duplicate of an open owner is refused by name; one entry; closed once at cleanup. */
    @Test fun x05ADuplicateOpenOwnerIsRefused() = runBlocking {
        val log = mutableListOf<String>()
        withOwners({ Owner("original") }, closer(log, emptyMap()), { log += "delete" }) { owners ->
            val refused = runCatching { owners.adopt(owners.current) }.exceptionOrNull()
            assertTrue("a duplicate open owner is refused", refused is DuplicateOwner)
            assertEquals("the refusal names the retained OPEN state", "OPEN", (refused as? DuplicateOwner)?.state)
            assertEquals("the set keeps one open entry", listOf(false), owners.closed())
        }
        assertEquals("the owner is closed once, then deleted", listOf("close original", "delete"), log)
    }

    /** X06: reopen acquires the same, already closed owner: refused by name; never closed again. */
    @Test fun x06ADuplicateClosedOwnerIsRefused() = runBlocking {
        val log = mutableListOf<String>()
        withOwners({ Owner("original") }, closer(log, emptyMap()), { log += "delete" }) { owners ->
            val original = owners.current
            val refused = runCatching { owners.reopenOwner(original) { original } }.exceptionOrNull()
            assertTrue("a duplicate closed owner is refused", refused is DuplicateOwner)
            assertEquals("the refusal names the retained CLOSED state", "CLOSED", (refused as? DuplicateOwner)?.state)
            assertEquals("the set keeps one closed entry", listOf(true), owners.closed())
        }
        assertEquals("closed at most once, then deleted", listOf("close original", "delete"), log)
    }

    /** X07: a duplicate of a failed owner is refused by name; its sticky failure stays; never retried. */
    @Test fun x07ADuplicateFailedOwnerKeepsItsStickyFailure() = runBlocking {
        val log = mutableListOf<String>()
        val failure = FakeCloseFailure("original")
        val close = closer(log, mapOf("original" to failure))
        var refused: Throwable? = null
        val outcome = runCatching {
            withOwners({ Owner("original") }, close, { log += "delete" }) { owners ->
                val original = owners.current
                runCatching { owners.close(original) }
                refused = runCatching { owners.adopt(original) }.exceptionOrNull()
            }
        }
        assertEquals("the refusal names the retained FAILED state", "FAILED", (refused as? DuplicateOwner)?.state)
        assertEquals("one close attempt only; no delete", listOf("close original"), log)
        assertSame("cleanup reports the same sticky instance", failure, outcome.exceptionOrNull())
        assertTrue("its retention is named", failure.suppressed.single() is UnconfirmedRelease)
    }

    /** A fake owner; identity is by reference, exactly as for real owners. */
    private class Owner(val id: String)

    /** A fake close callback failure: helper failure-path evidence, not an actual SQLite close failure. */
    private class FakeCloseFailure(id: String) : IllegalStateException("fake close failure of $id")

    /** The scan body's provider entry, signalled from an IO thread as the real provider hook is. */
    private suspend fun providerEntry(recorder: ScanOverlapRecorder): Boolean =
        withContext(Dispatchers.IO) { recorder.scanEntered() }

    /** Logs each close attempt; the owners named in [failures] fail with their own instance. */
    private fun closer(log: MutableList<String>, failures: Map<String, Throwable>): suspend (Owner) -> Unit =
        { owner ->
            log += "close ${owner.id}"
            failures[owner.id]?.let { throw it }
        }

    /** The large-library reopen step over fake owners (baseline 206: the shared [reopenOwner], not a copy). */
    private suspend fun fakeReopen(owners: OwnerSet<Owner>, id: String): Owner =
        owners.reopenOwner(owners.current) { Owner(id) }

    /** A fake acquisition of [id] that logs before it returns or throws [failure]. */
    private fun opener(log: MutableList<String>, id: String, failure: Throwable? = null): () -> Owner = {
        log += "open $id"
        failure?.let { throw it }
        Owner(id)
    }
}
