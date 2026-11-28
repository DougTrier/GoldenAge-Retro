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
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Test-resource ownership (baseline 198, B-197-1): one acquisition owned to its release, the body's own failure kept
 * as the same instance with cleanup failures suppressed, close and delete once each, delete only after a confirmed
 * close, and cancellation before, during and after the body never abandoning or deleting beneath a resource.
 * Research: kotlinx.coroutines withTimeout docs and #1191 (a resource returned across cancellation can be lost);
 * generic guidance, not app exposure. Forced failures use deterministic doubles; three cases use a real owned store.
 */
@RunWith(AndroidJUnit4::class)
class OwnedTestResourceTest {
    private class Named(message: String) : RuntimeException(message)
    private class Resource(val id: Int)

    /** The ordered events of one owned run; doubles throw their own named failures when told to. */
    private class Ledger {
        val events: MutableList<String> = Collections.synchronizedList(mutableListOf())
        var closeFailure: Throwable? = null
        var deleteFailure: Throwable? = null
        fun acquire() = Resource(1).also { events += "acquire" }
        suspend fun close(resource: Resource) {
            events += "close:${resource.id}"
            closeFailure?.let { throw it }
        }
        suspend fun delete() {
            events += "delete"
            deleteFailure?.let { throw it }
        }
    }

    /** One run of [body] through the helper; the exact throwable it ended with, or null with its value checked. */
    private suspend fun run(ledger: Ledger, body: suspend (Resource) -> Int): Throwable? = runCatching {
        withOwnedResource(ledger::acquire, ledger::close, ledger::delete) {
            ledger.events += "body"
            body(it)
        }
    }.exceptionOrNull()

    private val all = listOf("acquire", "body", "close:1", "delete")
    private val undeleted = listOf("acquire", "body", "close:1")

    /** O01: a successful body returns its value; acquire, body, close and delete each once, in order. */
    @Test fun o01SuccessClosesThenDeletesOnceInOrder() = runBlocking {
        val ledger = Ledger()
        assertEquals("the body's value is returned", 7,
            withOwnedResource(ledger::acquire, ledger::close, ledger::delete) { ledger.events += "body"; 7 })
        assertEquals("once each, in order", all, ledger.events)
    }

    /** O02: a body failure alone is rethrown as the same instance, nothing suppressed. */
    @Test fun o02ABodyFailureIsRethrownAsTheSameInstance() = runBlocking {
        val ledger = Ledger()
        val failure = Named("body")
        val thrown = run(ledger) { throw failure }
        assertSame("the body's own failure is rethrown", failure, thrown)
        assertEquals("nothing suppressed", 0, failure.suppressed.size)
        assertEquals("closed and deleted once", all, ledger.events)
    }

    /** O03: a close failure alone is thrown, names the retained namespace, and nothing is deleted. */
    @Test fun o03ACloseFailureRetainsTheNamespaceUndeleted() = runBlocking {
        val ledger = Ledger().apply { closeFailure = Named("close") }
        val thrown = run(ledger) { 1 }
        assertSame("the close failure is thrown after a successful body", ledger.closeFailure, thrown)
        assertEquals("a namespace whose release is unconfirmed is never deleted", undeleted, ledger.events)
        assertEquals("the retention is named", listOf(UnconfirmedRelease::class.java),
            thrown?.suppressed.orEmpty().map { it.javaClass })
    }

    /** O04: a delete failure alone is thrown after the confirmed close. */
    @Test fun o04ADeleteFailureIsThrownAfterAConfirmedClose() = runBlocking {
        val ledger = Ledger().apply { deleteFailure = Named("delete") }
        val thrown = run(ledger) { 1 }
        assertSame("the delete failure is thrown", ledger.deleteFailure, thrown)
        assertEquals("nothing suppressed", 0, thrown?.suppressed.orEmpty().size)
        assertEquals("closed once before the delete", all, ledger.events)
    }

    /** O05: a body failure keeps its identity; the close failure and the retention are suppressed in order. */
    @Test fun o05ABodyFailureKeepsTheCloseFailureAndRetentionSuppressed() = runBlocking {
        val ledger = Ledger().apply { closeFailure = Named("close") }
        val failure = Named("body")
        val thrown = run(ledger) { throw failure }
        assertSame("the body's own failure is rethrown", failure, thrown)
        assertSame("the close failure is suppressed first", ledger.closeFailure, failure.suppressed.firstOrNull())
        assertEquals("then the retention", listOf(Named::class.java, UnconfirmedRelease::class.java),
            failure.suppressed.map { it.javaClass })
        assertEquals("nothing is deleted", undeleted, ledger.events)
    }

    /** O06: a body failure keeps its identity with the delete failure suppressed. */
    @Test fun o06ABodyFailureKeepsTheDeleteFailureSuppressed() = runBlocking {
        val ledger = Ledger().apply { deleteFailure = Named("delete") }
        val failure = Named("body")
        val thrown = run(ledger) { throw failure }
        assertSame("the body's own failure is rethrown", failure, thrown)
        assertEquals("exactly the delete failure is suppressed", listOf(ledger.deleteFailure),
            failure.suppressed.toList())
        assertEquals(all, ledger.events)
    }

    /** O07: a close that rethrows the body's own instance is never suppressed into itself. */
    @Test fun o07AFailureIsNeverSuppressedIntoItself() = runBlocking {
        val failure = Named("shared")
        val ledger = Ledger().apply { closeFailure = failure }
        val thrown = run(ledger) { throw failure }
        assertSame("the shared failure is rethrown, not an IllegalArgumentException", failure, thrown)
        assertEquals("only the retention is suppressed", listOf(UnconfirmedRelease::class.java),
            failure.suppressed.map { it.javaClass })
        assertEquals(undeleted, ledger.events)
    }

    /** O08: cancellation during the body reaches the caller as the same instance; a suspending close still runs. */
    @Test fun o08CancellationDuringTheBodyStillReleasesOnce() = runBlocking {
        val ledger = Ledger()
        val entered = CompletableDeferred<Unit>()
        var seen: CancellationException? = null
        var caught: CancellationException? = null
        val job = launch {
            try {
                withOwnedResource(ledger::acquire, { delay(1); ledger.close(it) }, ledger::delete) {
                    ledger.events += "body"
                    entered.complete(Unit)
                    try {
                        awaitCancellation()
                    } catch (cancelled: CancellationException) {
                        seen = cancelled
                        throw cancelled
                    }
                }
            } catch (cancelled: CancellationException) { caught = cancelled; throw cancelled }
        }
        entered.await()
        job.cancelAndJoin()
        assertTrue("the job ends cancelled", job.isCancelled)
        assertSame("the caller sees the body's own cancellation", seen, caught)
        assertEquals("the cleanup completed despite the cancellation", all, ledger.events)
    }

    /** O09: cancellation while a blocking acquisition runs never abandons the resource it returns. */
    @Test fun o09CancellationDuringAcquisitionNeverAbandonsTheResource() = runBlocking {
        val ledger = Ledger()
        val acquiring = CountDownLatch(1)
        val release = CountDownLatch(1)
        val job = launch(Dispatchers.IO) {
            withOwnedResource({
                acquiring.countDown()
                check(release.await(LATCH_SECONDS, TimeUnit.SECONDS)) { "prerequisite: acquisition released" }
                ledger.acquire()
            }, ledger::close, ledger::delete) {
                ledger.events += "body"
                delay(1)
                ledger.events += "after"
            }
        }
        assertTrue("prerequisite: acquisition entered", acquiring.await(LATCH_SECONDS, TimeUnit.SECONDS))
        job.cancel()
        release.countDown()
        job.join()
        assertTrue("the job ends cancelled", job.isCancelled)
        assertEquals("the acquired resource is closed once and deleted once, the body stopped", all, ledger.events)
    }

    /** O10: a coroutine cancelled before acquisition acquires, closes and deletes nothing. */
    @Test fun o10CancelledBeforeAcquisitionAcquiresNothing() = runBlocking {
        val ledger = Ledger()
        var caught: CancellationException? = null
        val job = launch {
            currentCoroutineContext().job.cancel()
            try {
                withOwnedResource(ledger::acquire, ledger::close, ledger::delete) { ledger.events += "body" }
            } catch (cancelled: CancellationException) { caught = cancelled; throw cancelled }
        }
        job.join()
        assertTrue("the cancellation is rethrown, never swallowed", caught != null)
        assertEquals("nothing was acquired, closed or deleted", emptyList<String>(), ledger.events)
    }

    /** O11: cancellation while the close is suspended still completes the close and then the delete. */
    @Test fun o11CancellationDuringCleanupCompletesTheRelease() = runBlocking {
        val ledger = Ledger()
        val closing = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val job = launch {
            withOwnedResource(ledger::acquire, { closing.complete(Unit); gate.await(); ledger.close(it) },
                ledger::delete) { ledger.events += "body" }
        }
        closing.await()
        job.cancel()
        gate.complete(Unit)
        job.join()
        assertTrue("the job ends cancelled", job.isCancelled)
        assertEquals("the suspended close completed, then the delete", all, ledger.events)
    }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun namespace() = "persistence-test-owned-${UUID.randomUUID()}.db"
    private fun exists(name: String) = DatabaseGenerations.directory(context, name).exists()

    private suspend fun durableSetting(store: DurableStore): Long {
        val before = store.snapshot()
        val command = EditCommand(before.generation, before.epoch, UUID.randomUUID(), SettingKey.ReducedMotion.owner,
            listOf(FieldEdit(SettingKey.ReducedMotion, 0, FieldValue.BooleanValue(true))))
        val written = store.edit(command)
        assertTrue("prerequisite: a durable setting ($written)", written is EditResult.Durable)
        return store.snapshot().revision
    }

    /** O12: a real store whose release is not confirmed is retained, still live and never deleted beneath. */
    @Test fun o12ARealStoreWithAnUnconfirmedReleaseIsRetainedLive() = runBlocking {
        val name = namespace()
        var store: DurableStore? = null
        val failure = Named("body")
        val forced = Named("close not confirmed")
        try {
            val thrown = runCatching {
                withOwnedResource({ DurableStore.open(context, name).also { store = it } }, { throw forced },
                    { deleteTestDatabase(context, name) }) { durableSetting(it); throw failure }
            }.exceptionOrNull()
            assertSame("the body's own failure is rethrown", failure, thrown)
            assertSame("the forced close failure is suppressed first", forced, failure.suppressed.firstOrNull())
            assertEquals("then the retention", listOf(Named::class.java, UnconfirmedRelease::class.java),
                failure.suppressed.map { it.javaClass })
            assertTrue("the namespace is retained", exists(name))
            assertTrue("the store is still live and readable", requireNotNull(store).snapshot().revision > 0)
        } finally {
            store?.close()
            deleteTestDatabase(context, name)
        }
    }

    /** O13: a real durable setting survives the store's close and reopen; the helper then releases the namespace. */
    @Test fun o13ARealStoreKeepsItsSettingAcrossCloseAndReopenThenIsReleased() = runBlocking {
        val name = namespace()
        val revision = withOwnedResource({ DurableStore.open(context, name) }, { it.close() },
            { deleteTestDatabase(context, name) }) { store ->
            val written = durableSetting(store)
            val fields = store.snapshot().fields
            store.close()
            val reopened = DurableStore.open(context, name)
            try {
                assertEquals("the setting is preserved across close and reopen", fields, reopened.snapshot().fields)
            } finally { reopened.close() }
            written
        }
        assertTrue("prerequisite: a written revision ($revision)", revision > 0)
        assertFalse("the namespace is deleted after the confirmed close", exists(name))
    }

    /**
     * O14: cancellation while the body owns a real store, after its durable edit and while it waits, still closes the
     * store and deletes its namespace. It does not prove cancellation inside an in-flight SQLite operation (199).
     */
    @Test fun o14CancellationDuringRealStoreUseReleasesTheNamespace() = runBlocking {
        val name = namespace()
        val entered = CompletableDeferred<Unit>()
        val job = launch {
            withOwnedResource({ DurableStore.open(context, name) }, { it.close() },
                { deleteTestDatabase(context, name) }) { store ->
                durableSetting(store)
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        entered.await()
        assertTrue("prerequisite: the namespace exists while in use", exists(name))
        job.cancelAndJoin()
        assertTrue("the job ends cancelled", job.isCancelled)
        assertFalse("the namespace is deleted after the cancelled use's confirmed close", exists(name))
    }

    private companion object {
        const val LATCH_SECONDS = 10L
    }
}

/**
 * The nearest-rank quantile convention of [LargeSamples] (baseline 198, B-197-2): deterministic order statistics and
 * named refusals; no significance, threshold or causation is inferred from any series.
 */
@RunWith(AndroidJUnit4::class)
class LargeSamplesQuantileTest {
    private fun refusal(block: () -> Unit): String? = try {
        block()
        null
    } catch (refused: IllegalArgumentException) {
        refused.message
    }

    /** Q01: one sample is its own p50, p95 and max; the first sample stays apart. */
    @Test fun q01ASingletonIsItsOwnQuantiles() {
        val series = LargeSamples("one", 9, longArrayOf(4))
        assertEquals(listOf(4L, 4L, 4L), listOf(series.p50, series.p95, series.max))
        assertEquals("the first sample stays apart", 9L, series.first)
    }

    /** Q02: five unsorted samples: nearest-rank p50 is the third, p95 the fifth; the caller's array is untouched. */
    @Test fun q02FiveSamplesUseNearestRank() {
        val input = longArrayOf(50, 10, 40, 20, 30)
        val series = LargeSamples("five", 0, input)
        assertEquals("nearest-rank p50 of five is the third", 30L, series.p50)
        assertEquals("nearest-rank p95 of five is the fifth", 50L, series.p95)
        assertEquals(50L, series.max)
        assertEquals("the caller's order is not changed", listOf(50L, 10L, 40L, 20L, 30L), input.toList())
        assertEquals("the actual count is kept", 5, series.rest.size)
    }

    /** Q03: seven samples: nearest-rank p50 is the fourth, p95 the seventh. */
    @Test fun q03SevenSamplesUseNearestRank() {
        val series = LargeSamples("seven", 0, longArrayOf(7, 1, 6, 2, 5, 3, 4))
        assertEquals("nearest-rank p50 of seven is the fourth", 4L, series.p50)
        assertEquals("nearest-rank p95 of seven is the seventh", 7L, series.p95)
        assertEquals("the convention is disclosed", "nearest_rank", LargeSamples.CONVENTION)
    }

    /** Q04: an empty series and a negative duration are refused by name, never reported. */
    @Test fun q04EmptyAndNegativeSeriesAreRefusedByName() {
        assertEquals("an empty series is refused by name", "A series needs at least one subsequent sample",
            refusal { LargeSamples("empty", 0, longArrayOf()) })
        assertEquals("a negative sample is refused by name", "A duration cannot be negative",
            refusal { LargeSamples("negative", 0, longArrayOf(1, -1)) })
        assertEquals("a negative first sample is refused by name", "A duration cannot be negative",
            refusal { LargeSamples("first", -1, longArrayOf(1)) })
    }
}
