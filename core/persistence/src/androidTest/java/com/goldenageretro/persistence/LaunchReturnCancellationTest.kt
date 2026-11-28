/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.execSQL
import androidx.sqlite.SQLiteException
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A return claim and caller cancellation (baseline 119; INV-11/21/89/90/162/177/212): a caller cancelled before the
 * store's final pre-BEGIN check of its own job claims nothing, wherever it was cancelled — before entering, while
 * queued for the writer, or at the BeforeBegin step — and a transaction that has begun still finishes durably for a
 * cancelled caller, on both the ordinary and the claim path. Gates are the store's own writer hold and TransactionProbe,
 * restored in finally; no sleep decides an order. Uniquely named disposable databases only.
 */
@RunWith(AndroidJUnit4::class)
class LaunchReturnCancellationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val canary = "zq-cancel-canary-7c4 ✓ ナ"

    @After fun restoreProbe() { TransactionProbe.onStep = { _, _ -> } }

    private fun withStore(test: suspend (DurableStore, String) -> Unit) = runBlocking {
        val name = "persistence-test-return-cancel-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try { test(store, name) } finally { store.close(); deleteTestDatabase(context, name) }
    }
    private fun uuid() = UUID.randomUUID().toString()
    private fun request(surface: String = "library", query: String? = "Star Racer") =
        LaunchRequest(uuid(), "psp", "org.ppsspp.ppsspp", "1.18.1", "view-content", surface, query)
    private suspend fun sent(launches: GameLaunches, req: LaunchRequest = request(), at: Long = 1_000): LaunchRecord {
        val record = launches.prepare(req, at)
        assertTrue(launches.dispatched(record.launchId))
        return requireNotNull(launches.latest())
    }

    /** One claim as its own caller job: what it delivered, and what it threw, recorded inside that caller. */
    private class Caller {
        lateinit var job: Job
        @Volatile var finished = false
        @Volatile var delivered: LaunchRecord? = null
        @Volatile var thrown: Throwable? = null
        val cancelled get() = thrown is CancellationException && !finished && delivered == null
    }

    /**
     * Starts [launches]' claim at [at] on the IO dispatcher. UNDISPATCHED runs it on this thread up to its first
     * suspension, and the journal's IO switches are then not dispatches: so it returns only once the caller has passed
     * takeReturn's entry check and is waiting for a held writer. LAZY waits for an explicit start. [cancelFirst]: the
     * caller cancels itself before it asks.
     */
    private fun CoroutineScope.claim(launches: GameLaunches, at: Long, start: CoroutineStart = CoroutineStart.UNDISPATCHED,
        cancelFirst: Boolean = false) =
        Caller().also { caller ->
            caller.job = launch(Dispatchers.IO, start) {
                if (cancelFirst) cancel()
                try { caller.delivered = launches.takeReturn(at); caller.finished = true }
                catch (failure: Throwable) { caller.thrown = failure; throw failure }
            }
        }

    /** Every step the store reaches while [block] runs; the probe is restored before returning. */
    private suspend fun steps(block: suspend () -> Unit): List<TransactionStep> {
        val reached = CopyOnWriteArrayList<TransactionStep>()
        TransactionProbe.onStep = { step, _ -> reached += step }
        try { block() } finally { TransactionProbe.onStep = { _, _ -> } }
        return reached
    }

    /** [launches]' claim cancelled by the BeforeBegin probe itself: after admission and qualification, before BEGIN. */
    private suspend fun cancelledAtBeforeBegin(launches: GameLaunches, at: Long): Caller = coroutineScope {
        val caller = claim(launches, at, CoroutineStart.LAZY)
        val armed = AtomicBoolean(true)
        TransactionProbe.onStep = { step, _ ->
            if (step == TransactionStep.BeforeBegin && armed.compareAndSet(true, false)) caller.job.cancel()
        }
        try { caller.job.start(); caller.job.join() } finally { TransactionProbe.onStep = { _, _ -> } }
        assertFalse("the probe reached the claim", armed.get())
        caller
    }

    /** [launches]' claim cancelled while it waits for the store's held writer, then the writer released. */
    private suspend fun cancelledWhileQueued(store: DurableStore, launches: GameLaunches, at: Long): Caller = coroutineScope {
        store.holdWriterForTesting()
        val caller = try {
            claim(launches, at).also {
                assertFalse("queued behind the held writer", it.job.isCompleted)
                it.job.cancel()
            }
        } finally { store.releaseWriterForTesting() }
        caller.job.join()
        caller
    }

    /** Every column of every row in sequence order, exactly as SQL holds it. */
    private suspend fun DurableStore.rows(): List<List<Any?>> = assetTransaction {
        usePrepared("SELECT $COLUMNS FROM launch_record ORDER BY sequence") { s ->
            buildList {
                while (s.step()) add((0 until 13).map { i ->
                    when { s.isNull(i) -> null; i in setOf(10, 11, 12) -> s.getLong(i); else -> s.getText(i) }
                })
            }
        }
    }
    private suspend fun DurableStore.choices(): List<List<Any?>> = assetTransaction {
        usePrepared("SELECT gameId,routeId,revision FROM game_emulator_choice ORDER BY gameId") { s ->
            buildList { while (s.step()) add(listOf(s.getText(0), s.getText(1), s.getLong(2))) }
        }
    }
    /** A row as an earlier launch, or an earlier version, left it. */
    private suspend fun DurableStore.seed(state: String, sequence: Long, surface: String = "library", query: String? = null,
        created: Long = 1_000 * sequence, failure: String? = null, returned: Long? = null): String {
        val id = uuid()
        assetTransaction {
            LibraryProjectionQueries.execute(this, "INSERT INTO launch_record($COLUMNS) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                listOf(id, uuid(), "snes", "com.retroarch", "1.19.1", "retroarch.snes", state, failure, surface, query, created,
                    sequence, returned))
        }
        return id
    }
    private suspend fun DurableStore.sql(statement: String) = assetTransaction { execSQL(statement) }
    private suspend fun DurableStore.fixture(table: String): List<Long> = assetTransaction {
        usePrepared("SELECT step FROM $table ORDER BY step") { s -> buildList { while (s.step()) add(s.getLong(0)) } }
    }
    private fun claimed(row: List<Any?>, at: Long) = row.toMutableList().also { it[STATE] = "returned"; it[RETURNED] = at }

    @Test fun anAlreadyCancelledCallerStopsAtEntryWithoutWaitingForTheWriter() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        val sent = sent(launches)
        val before = store.rows()
        lateinit var caller: Caller
        val reached = steps { coroutineScope { caller = claim(launches, 5_000, cancelFirst = true); caller.job.join() } }
        assertTrue("cancellation propagates: ${caller.thrown}", caller.cancelled)
        assertTrue("no writer admission or transaction was entered: $reached", reached.isEmpty())
        assertEquals(before, store.rows())
        assertEquals(sent, launches.takeReturn(6_000))
    }

    @Test fun aCallerCancelledWhileQueuedForTheWriterClaimsNothing() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        val sent = sent(launches)
        val before = store.rows()
        lateinit var caller: Caller
        val reached = steps { caller = cancelledWhileQueued(store, launches, 5_000) }
        assertTrue("cancellation propagates: ${caller.thrown}", caller.cancelled)
        assertTrue("admitted, then refused before BEGIN: $reached", reached == listOf(TransactionStep.BeforeBegin))
        assertEquals("a cancelled caller makes no transition", before, store.rows())
        assertFalse(store.writerHeldForTesting)
        assertEquals("still claimable", sent, launches.takeReturn(6_000))
    }

    @Test fun aCallerCancelledAtBeforeBeginClaimsNothing() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        val sent = sent(launches)
        val before = store.rows()
        val caller = cancelledAtBeforeBegin(launches, 5_000)
        assertTrue("cancellation propagates: ${caller.thrown}", caller.cancelled)
        assertEquals(before, store.rows())
        assertFalse(store.writerHeldForTesting)
        assertEquals(sent, launches.takeReturn(6_000))
    }

    @Test fun aCancelledHandleFirstInLineLeavesTheReturnToTheActiveHandle() = withStore { store, _ ->
        val first = GameLaunches.forTesting(store)
        val second = GameLaunches.forTesting(store)
        val sent = sent(first)
        val before = store.rows()
        coroutineScope {
            store.holdWriterForTesting()
            val (gone, live) = try {
                (claim(first, 5_000) to claim(second, 6_000)).also { it.first.job.cancel() }
            } finally { store.releaseWriterForTesting() }
            gone.job.join(); live.job.join()
            assertTrue("the cancelled handle: ${gone.thrown}", gone.cancelled)
            assertEquals("the active handle alone receives it", sent, live.delivered)
        }
        assertEquals(listOf(claimed(before.single(), 6_000)), store.rows())
    }

    @Test fun aMixedBatchOfCancelledAndLiveCallersHasOneLiveWinner() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        val sent = sent(launches)
        val callers = coroutineScope {
            store.holdWriterForTesting()
            val queued = try {
                // Cancelled callers first in line and interleaved: each would win if its cancellation were ignored.
                (0 until 16).map { i -> claim(launches, (i + 1) * 1_000L).also { if (i % 2 == 0) it.job.cancel() } }
            } finally { store.releaseWriterForTesting() }
            queued.forEach { it.job.join() }
            queued
        }
        val (gone, live) = callers.withIndex().partition { it.index % 2 == 0 }
        assertTrue("every cancelled caller", gone.all { it.value.cancelled })
        assertTrue("every live caller finished", live.all { it.value.finished && it.value.thrown == null })
        val winners = live.filter { it.value.delivered != null }
        assertEquals("one live winner", listOf(sent), winners.map { it.value.delivered })
        assertEquals(listOf("returned" to (winners.single().index + 1) * 1_000L), store.rows().map { it[STATE] to it[RETURNED] })
    }

    @Test fun aPreBeginCancellationLeavesLegacyVoiceRowsUntilAnActiveClaimCleansThem() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        store.seed("returned", 1, surface = "voice", query = "$canary old", returned = 1_500)
        val latest = store.seed("dispatched", 2, surface = "voice", query = canary)
        val before = store.rows()
        assertTrue(cancelledWhileQueued(store, launches, 5_000).cancelled)
        assertTrue(cancelledAtBeforeBegin(launches, 5_500).cancelled)
        assertEquals("nothing cleared or claimed by a cancelled caller", before, store.rows())
        val claim = requireNotNull(launches.takeReturn(6_000))
        assertEquals(latest, claim.launchId)
        assertNull("the claimed record carries no words", claim.returnQuery)
        assertEquals(listOf(before[0].toMutableList().also { it[QUERY] = null },
            claimed(before[1], 6_000).also { it[QUERY] = null }), store.rows())
    }

    @Test fun nonVoiceRowsQueriesAndTimesStayExactThroughCancellation() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        store.seed("returned", 1, query = "kept ✓ ナ", created = 1_111, returned = 1_400)
        store.seed("refused", 2, query = "", failure = "NoEmulator", created = 2_222)
        store.seed("abandoned", 3, created = 3_333)
        store.seed("dispatched", 4, query = "x".repeat(512), created = 4_444)
        val before = store.rows()
        assertTrue(cancelledWhileQueued(store, launches, 7_000).cancelled)
        assertTrue(cancelledAtBeforeBegin(launches, 7_500).cancelled)
        assertEquals("every row, query and time exact", before, store.rows())
        assertEquals("x".repeat(512), launches.takeReturn(8_000)?.returnQuery)
        assertEquals(before.dropLast(1) + listOf(claimed(before.last(), 8_000)), store.rows())
    }

    @Test fun anActiveRetryClaimsOnceAfterACancelledAttempt() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        val sent = sent(launches)
        val before = store.rows()
        assertTrue(cancelledAtBeforeBegin(launches, 5_000).cancelled)
        val retry = coroutineScope { claim(launches, 6_000, CoroutineStart.DEFAULT).also { it.job.join() } }
        assertEquals("the retry receives it", sent, retry.delivered)
        assertNull("once", launches.takeReturn(7_000))
        assertEquals(listOf(claimed(before.single(), 6_000)), store.rows())
    }

    @Test fun rowsAndChoicesStayExactUntilTheRetry() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        val sent = sent(launches)
        launches.choose(sent.gameId, "retroarch.psp"); launches.choose(sent.gameId, "ppsspp.boot")
        launches.choose(uuid(), "duckstation.boot")
        val before = store.rows(); val choices = store.choices()
        assertTrue(cancelledWhileQueued(store, launches, 5_000).cancelled)
        assertEquals(before, store.rows()); assertEquals(choices, store.choices())
        assertTrue(cancelledAtBeforeBegin(launches, 5_500).cancelled)
        assertEquals(before, store.rows()); assertEquals(choices, store.choices())
        assertEquals(sent, launches.takeReturn(6_000))
        assertEquals(listOf(claimed(before.single(), 6_000)), store.rows())
        assertEquals("emulator choices and revisions untouched", choices, store.choices())
    }

    @Test fun anOrdinaryAssetTransactionFinishesItsBegunWriteForACancelledCaller() = withStore { store, _ ->
        begunWriteFinishes(store, "cancel_fixture_asset") { block -> store.assetTransaction { block() } }
    }

    @Test fun theClaimTransactionAlsoFinishesItsBegunWriteForACancelledCaller() = withStore { store, _ ->
        begunWriteFinishes(store, "cancel_fixture_claim") { block -> store.callerBoundTransaction { block() } }
    }

    /**
     * A caller cancelled while its begun transaction waits inside its body: the transaction still runs to its end and
     * commits both writes, and the caller receives its cancellation, never the result. The caller runs on Default, a
     * different dispatcher from the store's NonCancellable IO: only a real dispatcher switch back gives withContext's
     * prompt cancellation on return; the same-dispatcher fast path may hand a cancelled caller the value.
     */
    private suspend fun begunWriteFinishes(store: DurableStore, table: String,
        transaction: suspend (suspend androidx.room.PooledConnection.() -> Long) -> Long) {
        store.sql("CREATE TABLE $table(step INTEGER NOT NULL)")
        val inside = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        var delivered: Long? = null
        var thrown: Throwable? = null
        coroutineScope {
            val job = launch(Dispatchers.Default) {
                try {
                    delivered = transaction {
                        execSQL("INSERT INTO $table(step) VALUES (1)")
                        inside.complete(Unit)
                        proceed.await()
                        execSQL("INSERT INTO $table(step) VALUES (2)")
                        2L
                    }
                } catch (failure: Throwable) { thrown = failure; throw failure }
            }
            inside.await()
            job.cancel()
            proceed.complete(Unit)
            job.join()
        }
        assertEquals("the begun transaction committed both writes", listOf(1L, 2L), store.fixture(table))
        assertTrue("the cancelled caller is told so: $thrown", thrown is CancellationException)
        assertNull("and never receives the result", delivered)
        assertFalse(store.writerHeldForTesting)
    }

    @Test fun anAbortedClaimUpdateRollsBackWithItsOwnFailureAndAllowsARetry() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        val sent = sent(launches)
        launches.choose(sent.gameId, "retroarch.psp")
        val before = store.rows(); val choices = store.choices()
        store.sql("CREATE TRIGGER abort_claim BEFORE UPDATE OF state ON launch_record WHEN NEW.state='returned' " +
            "BEGIN SELECT RAISE(ABORT, 'fixture claim abort 119'); END")
        val failure = runCatching { launches.takeReturn(5_000) }.exceptionOrNull()
        assertFalse("an active caller's failure is never reported as cancellation: $failure", failure is CancellationException)
        val chain = generateSequence(failure) { it.cause }.toList()
        // The pinned driver may report the primary or extended constraint result for a trigger abort.
        assertTrue("the trigger's own SQLite failure: $chain", chain.any {
            it is SQLiteException && Regex("^Error code: (19|1811),").containsMatchIn(it.message.orEmpty()) &&
                it.message.orEmpty().contains("fixture claim abort 119")
        })
        assertEquals("rolled back", before, store.rows()); assertEquals(choices, store.choices())
        assertFalse(store.writerHeldForTesting)
        store.sql("DROP TRIGGER abort_claim")
        assertEquals(sent, launches.takeReturn(6_000))
        assertNull(launches.takeReturn(7_000))
        assertEquals(listOf(claimed(before.single(), 6_000)), store.rows())
        assertEquals(choices, store.choices())
    }

    private companion object {
        const val COLUMNS = "launchId,gameId,platformId,emulatorPackage,emulatorVersion,route,state,failure,returnSurface," +
            "returnQuery,createdMillis,sequence,returnedMillis"
        const val STATE = 6
        const val QUERY = 9
        const val RETURNED = 12
    }
}
