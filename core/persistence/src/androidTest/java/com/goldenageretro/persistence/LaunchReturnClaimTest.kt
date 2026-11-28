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
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * One acknowledged launch-return claim (baseline 117; INV-11/12/21/90/162/177): only the newest launch, and only while it
 * is dispatched, is moved to returned, once, in one durable journal transaction whose single changed row is checked, and
 * its record comes back only after that commits. Real serialized store, real SQL triggers for faults, uniquely named
 * disposable databases only.
 */
@RunWith(AndroidJUnit4::class)
class LaunchReturnClaimTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val canary = "zq-claim-canary-5d2 ✓ ナ"

    private fun name() = "persistence-test-return-claim-${UUID.randomUUID()}.db"
    private fun withStore(test: suspend (DurableStore, String) -> Unit) = runBlocking {
        val name = name()
        val store = DurableStore.open(context, name)
        try { test(store, name) } finally { store.close(); deleteTestDatabase(context, name) }
    }
    private fun uuid() = UUID.randomUUID().toString()
    private fun request(game: String = uuid(), surface: String = "library", query: String? = "Star Racer") =
        LaunchRequest(game, "psp", "org.ppsspp.ppsspp", "1.18.1", "view-content", surface, query)
    /** Prepared and dispatched through the real journal, as a launch is. */
    private suspend fun sent(launches: GameLaunches, req: LaunchRequest = request(), at: Long = 1_000): LaunchRecord {
        val record = launches.prepare(req, at)
        assertTrue(launches.dispatched(record.launchId))
        return requireNotNull(launches.latest())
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
    /** A row as an earlier launch left it. */
    private suspend fun DurableStore.seed(state: String, sequence: Long, game: String = uuid(), surface: String = "library",
        query: String? = null, created: Long = 1_000 * sequence, failure: String? = null, returned: Long? = null): String {
        val id = uuid()
        assetTransaction {
            LibraryProjectionQueries.execute(this, "INSERT INTO launch_record($COLUMNS) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                listOf(id, game, "snes", "com.retroarch", "1.19.1", "retroarch.snes", state, failure, surface, query, created,
                    sequence, returned))
        }
        return id
    }
    private suspend fun DurableStore.sql(statement: String) = assetTransaction { execSQL(statement) }

    /** Only the named real SQLite fixture abort counts; a setup/reflection/cancellation error is not its evidence. */
    private fun assertSqlAbort(message: String, failure: Throwable?) {
        assertNotNull("the fixture abort propagates", failure)
        assertTrue("the exact fixture SQLite abort, observed ${failure?.javaClass?.name}",
            failure is androidx.sqlite.SQLiteException && failure.message.orEmpty().contains(message))
    }
    private fun claimed(row: List<Any?>, at: Long) = row.toMutableList().also { it[STATE] = "returned"; it[RETURNED] = at }

    @Test fun theNewestDispatchedLaunchIsReturnedOnceWithItsExactIdentity() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        val sent = sent(launches)
        val before = store.rows()
        assertEquals("the record as dispatched, read before the move", sent, launches.takeReturn(5_000))
        assertEquals(listOf(claimed(before.single(), 5_000)), store.rows())
        assertNull("returned once", launches.takeReturn(6_000))
        assertEquals(listOf(claimed(before.single(), 5_000)), store.rows())
    }

    @Test fun nothingOrANonDispatchedNewestLaunchIsNeverReturned() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        assertNull("an empty journal", launches.takeReturn(1_000))
        for ((sequence, state) in listOf("preparing", "refused", "abandoned", "returned").withIndex()) {
            store.seed(state, sequence + 1L, failure = if (state == "refused") "EmulatorRefused" else null,
                returned = if (state == "returned") 900L else null)
            val before = store.rows()
            assertNull(state, launches.takeReturn(9_000))
            assertEquals("$state: no transition", before, store.rows())
        }
    }

    @Test fun aNewerNonDispatchedLaunchNeverFallsBackToAnOlderDispatchedOne() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        for ((sequence, state) in listOf("preparing", "refused", "abandoned", "returned").withIndex()) {
            store.seed("dispatched", 2L * sequence + 1)
            store.seed(state, 2L * sequence + 2, failure = if (state == "refused") "EmulatorRefused" else null,
                returned = if (state == "returned") 900L else null)
            val before = store.rows()
            assertNull("newest is $state", launches.takeReturn(9_000))
            assertEquals("the older dispatched launch stays as it was", before, store.rows())
        }
    }

    @Test fun thirtyTwoConcurrentCallersOnOneStoreGetExactlyOneClaim() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        val sent = sent(launches)
        val results = coroutineScope { (1..32).map { at -> async(Dispatchers.IO) { launches.takeReturn(at * 1_000L) } }.awaitAll() }
        assertEquals("one projection", listOf(sent), results.filterNotNull())
        val winner = (results.indexOfFirst { it != null } + 1) * 1_000L
        assertEquals("one durable transition, at the winner's time", listOf("returned" to winner),
            store.rows().map { it[STATE] to it[RETURNED] })
    }

    @Test fun distinctHandlesSharingOneStoreStillHaveOneWinner() = withStore { store, name ->
        val sent = sent(GameLaunches.forTesting(store))
        val handles = listOf(GameLaunches.forTesting(store), GameLaunches.forTesting(store),
            GameLaunches.forTesting(DurableStore.open(context, name)))
        val results = coroutineScope {
            (0 until 24).map { i -> async(Dispatchers.IO) { handles[i % handles.size].takeReturn(7_000) } }.awaitAll()
        }
        assertEquals(listOf(sent), results.filterNotNull())
        assertEquals(listOf("returned"), store.rows().map { it[STATE] })
    }

    @Test fun anIgnoredStateUpdateIsNotAcknowledgedAndARetryClaimsOnce() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        val sent = sent(launches)
        val before = store.rows()
        store.sql("CREATE TRIGGER ignore_return BEFORE UPDATE OF state ON launch_record WHEN NEW.state='returned' " +
            "BEGIN SELECT RAISE(IGNORE); END")
        assertNull("zero changed rows is never a return", launches.takeReturn(5_000))
        assertEquals("the row is unchanged", before, store.rows())
        store.sql("DROP TRIGGER ignore_return")
        assertEquals(sent, launches.takeReturn(6_000))
        assertNull(launches.takeReturn(7_000))
        assertEquals(listOf(claimed(before.single(), 6_000)), store.rows())
    }

    @Test fun anAbortedStateUpdatePropagatesKeepsRowsAndChoicesAndAllowsARetry() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        val sent = sent(launches)
        launches.choose(sent.gameId, "retroarch.psp")
        val before = store.rows(); val choices = store.choices()
        store.sql("CREATE TRIGGER abort_return BEFORE UPDATE OF state ON launch_record WHEN NEW.state='returned' " +
            "BEGIN SELECT RAISE(ABORT, 'fixture return failure'); END")
        assertSqlAbort("fixture return failure", runCatching { launches.takeReturn(5_000) }.exceptionOrNull())
        assertEquals(before, store.rows()); assertEquals(choices, store.choices())
        store.sql("DROP TRIGGER abort_return")
        assertEquals(sent, launches.takeReturn(6_000))
        assertNull(launches.takeReturn(7_000))
        assertEquals(choices, store.choices())
    }

    @Test fun aLegacyVoiceQueryIsClearedBeforeTheClaimedRecordCanExposeIt() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        store.seed("returned", 1, surface = "voice", query = "$canary old", returned = 1_500)
        store.seed("dispatched", 2, surface = "voice", query = canary)
        val claim = requireNotNull(launches.takeReturn(5_000))
        assertNull("the claimed record carries no words", claim.returnQuery)
        assertEquals("voice", claim.returnSurface)
        assertTrue("no voice row keeps a query", store.rows().all { it[QUERY] == null })
    }

    @Test fun aFailedVoiceCleanupPreventsTheClaimRollsBackAndAllowsARetry() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        store.seed("returned", 1, surface = "voice", query = "$canary old", returned = 1_500)
        val latest = store.seed("dispatched", 2)
        val before = store.rows()
        store.sql("CREATE TRIGGER abort_cleanup BEFORE UPDATE OF returnQuery ON launch_record " +
            "BEGIN SELECT RAISE(ABORT, 'fixture cleanup failure'); END")
        assertSqlAbort("fixture cleanup failure", runCatching { launches.takeReturn(5_000) }.exceptionOrNull())
        assertEquals("nothing claimed or cleared", before, store.rows())
        store.sql("DROP TRIGGER abort_cleanup")
        assertEquals(latest, launches.takeReturn(6_000)?.launchId)
        assertEquals(listOf(before[0].toMutableList().also { it[QUERY] = null }, claimed(before[1], 6_000)), store.rows())
    }

    @Test fun nonVoiceQueriesAreReturnedExactly() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        for (query in listOf("Star Racer ✓ ナ 🎮", "", null, "x".repeat(512))) {
            val sent = sent(launches, request(query = query))
            val claim = requireNotNull(launches.takeReturn(9_000))
            assertEquals("$query", query, claim.returnQuery)
            assertEquals(sent, claim)
            assertEquals(query, store.rows().last()[QUERY])
        }
    }

    @Test fun onlyTheClaimedRowsStateAndTimeChange() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        val game = uuid()
        launches.choose(game, "retroarch.snes"); launches.choose(game, "snes9x.boot"); launches.choose(uuid(), "duckstation.boot")
        store.seed("returned", 1, game = game, returned = 1_400)
        store.seed("refused", 2, failure = "NoEmulator", query = "kept ✓")
        store.seed("abandoned", 3)
        store.seed("dispatched", 4, game = game, created = 4_321)
        val before = store.rows(); val choices = store.choices()
        assertEquals(before.last()[0], launches.takeReturn(8_000)?.launchId)
        assertEquals(before.dropLast(1) + listOf(claimed(before.last(), 8_000)), store.rows())
        assertEquals("emulator choices and revisions are untouched", choices, store.choices())
    }

    @Test fun aConsumedReturnIsNotResurrectedByReopening() = runBlocking {
        val name = name()
        var store = DurableStore.open(context, name)
        try {
            val sent = sent(GameLaunches.forTesting(store))
            assertEquals(sent, GameLaunches.forTesting(store).takeReturn(5_000))
            store.close(); store = DurableStore.open(context, name)
            val reopened = GameLaunches.forTesting(store)
            assertNull("never replayed after reopening", reopened.takeReturn(6_000))
            assertEquals(LaunchState.Returned, reopened.latest()?.state)
            assertEquals(5_000L, reopened.latest()?.returnedMillis)
        } finally { store.close(); deleteTestDatabase(context, name) }
    }

    @Test fun aGenuinelyNewerDispatchedLaunchIsEligibleAfterAnEarlierClaim() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        val first = sent(launches)
        assertEquals(first, launches.takeReturn(5_000))
        val second = sent(launches, at = 6_000)
        assertEquals(second, launches.takeReturn(7_000))
        assertNull(launches.takeReturn(8_000))
        assertEquals(listOf(5_000L, 7_000L), store.rows().map { it[RETURNED] })
    }

    @Test fun latestForKeepsTheQuickReturnBoundaryAfterAClaim() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        val quick = request()
        sent(launches, quick, at = 10_000)
        launches.takeReturn(10_000 + LaunchRecord.QUICK_MILLIS - 1)
        val back = requireNotNull(launches.latestFor(quick.gameId))
        assertTrue(back.quickReturn)
        assertEquals(10_000 + LaunchRecord.QUICK_MILLIS - 1, back.returnedMillis)
        val slow = request()
        sent(launches, slow, at = 10_000)
        launches.takeReturn(10_000 + LaunchRecord.QUICK_MILLIS)
        assertFalse("exactly at the limit is not quick", requireNotNull(launches.latestFor(slow.gameId)).quickReturn)
    }

    @Test fun historyStaysThirtyTwoAndAClaimNeverAddsRemovesOrReordersRows() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        repeat(39) { launches.prepare(request(), it.toLong()) }
        val last = sent(launches, at = 50)
        val before = store.rows()
        assertEquals(32, before.size)
        assertEquals(last, launches.takeReturn(60))
        val after = store.rows()
        assertEquals(before.map { it[0] to it[SEQUENCE] }, after.map { it[0] to it[SEQUENCE] })
        assertEquals(before.dropLast(1) + listOf(claimed(before.last(), 60)), after)
    }

    @Test fun anAlreadyCancelledCallerNeitherHidesCancellationNorClaims() = withStore { store, _ ->
        val launches = GameLaunches.forTesting(store)
        sent(launches)
        val before = store.rows()
        var thrown: Throwable? = null
        var claim: LaunchRecord? = null
        coroutineScope {
            launch {
                cancel()
                try { claim = launches.takeReturn(5_000) } catch (failure: Throwable) { thrown = failure; throw failure }
            }.join()
        }
        assertTrue("cancellation propagates: $thrown", thrown is CancellationException)
        assertNull(claim)
        assertEquals("a cancelled caller makes no transition", before, store.rows())
        assertNotNull("still claimable", launches.takeReturn(6_000))
    }

    private companion object {
        const val COLUMNS = "launchId,gameId,platformId,emulatorPackage,emulatorVersion,route,state,failure,returnSurface," +
            "returnQuery,createdMillis,sequence,returnedMillis"
        const val STATE = 6
        const val QUERY = 9
        const val SEQUENCE = 11
        const val RETURNED = 12
    }
}
