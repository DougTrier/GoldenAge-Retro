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
import androidx.room.execSQL
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Play history on the real store (baseline 497; T32–T35, INV-89–INV-91): sessions start, mark and close once each, a
 * reopened store (as after process death) never credits time twice, unobservable time stays uncertain, recording off
 * stops new sessions without touching launching or what is already recorded, and clearing removes history only. Disposable uniquely named stores;
 * readings are fixed values, never the device's clocks.
 */
@RunWith(AndroidJUnit4::class)
class PlayHistoryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val wall = 1_800_000_000_000L

    private fun at(elapsed: Long, on: Boolean = true, boot: Long = 3, process: String = "process-a", slept: Long = 0) =
        PlayPoint(boot, elapsed, elapsed - slept, wall + elapsed, process, on)

    private fun start(game: String, at: PlayPoint, title: String? = "Star Racer", session: String = UUID.randomUUID().toString()) =
        PlayStart(session, game, "psp", title, "org.ppsspp.ppsspp", at)

    private fun withStore(test: suspend (DurableStore, String) -> Unit) = runBlocking {
        val name = "persistence-test-history-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try { test(store, name) } finally { store.close(); deleteTestDatabase(context, name) }
    }

    private val all = PlayWindow(null, null, null)

    @Test fun t32ASessionStartsOnceAndClosesOnceWithOneCredit() = withStore { store, _ ->
        val history = PlayHistory(store)
        val game = UUID.randomUUID().toString()
        val begun = start(game, at(0))
        assertTrue(history.start(begun))
        assertFalse("the same acknowledged launch never opens a second session", history.start(begun))
        assertEquals("an open session credits nothing", MostPlayed(emptyList(), 0, 0, 0), history.mostPlayed(all))
        assertTrue(history.end(begun.sessionId, at(600_000)))
        assertFalse("closed once", history.end(begun.sessionId, at(900_000)))
        assertEquals(0, history.settle(at(1_200_000)))
        val session = requireNotNull(history.session(begun.sessionId))
        assertEquals(PlayCredit(600_000, 0, PlayQuality.Measured), session.credit)
        assertEquals(PlayEnding.Returned, session.ending)
        assertEquals(MostPlayed(listOf(PlayedGame(game, "psp", "Star Racer", 600_000, 1, 0)), 1, 0, 600_000),
            history.mostPlayed(all))
    }

    @Test fun t32ReopeningAfterEveryCheckpointNeverCreditsTwice() = runBlocking {
        val name = "persistence-test-history-${UUID.randomUUID()}.db"
        var store = DurableStore.open(context, name)
        suspend fun reopened(): PlayHistory { store.close(); store = DurableStore.open(context, name); return PlayHistory(store) }
        try {
            val game = UUID.randomUUID().toString()
            val begun = start(game, at(0))
            assertTrue(PlayHistory(store).start(begun))
            assertEquals(1, reopened().mark(PlayMark.ScreenOff, at(1_000_000, on = false)))
            assertEquals(1, reopened().mark(PlayMark.ScreenOn, at(4_000_000)))
            assertTrue(reopened().end(begun.sessionId, at(5_000_000)))
            val history = reopened()
            assertFalse(history.end(begun.sessionId, at(9_000_000)))
            assertFalse(history.start(begun))
            assertEquals("off time excluded, on time counted once", MostPlayed(listOf(PlayedGame(game, "psp", "Star Racer",
                2_000_000, 1, 0)), 1, 0, 2_000_000), history.mostPlayed(all))
            assertEquals(2, requireNotNull(history.session(begun.sessionId)).marks)
        } finally { store.close(); deleteTestDatabase(context, name) }
    }

    @Test fun t34AReturnTakenByANewProcessKeepsWhatWasMeasuredAndCountsNothingElse() = withStore { store, _ ->
        val history = PlayHistory(store)
        val game = UUID.randomUUID().toString()
        val begun = start(game, at(0))
        history.start(begun)
        history.mark(PlayMark.ScreenOff, at(1_000_000, on = false))
        assertTrue(history.end(begun.sessionId, at(4_000_000, process = "process-b")))
        assertEquals(PlayCredit(1_000_000, 3_000_000, PlayQuality.Incomplete), history.session(begun.sessionId)?.credit)
        assertEquals(MostPlayed(listOf(PlayedGame(game, "psp", "Star Racer", 1_000_000, 1, 1)), 1, 1, 1_000_000),
            history.mostPlayed(all))
    }

    @Test fun t34ARebootLeavesTheLengthUnknownAndNothingIsInvented() = withStore { store, _ ->
        val history = PlayHistory(store)
        val begun = start(UUID.randomUUID().toString(), at(0))
        history.start(begun)
        assertTrue(history.end(begun.sessionId, at(30_000, boot = 4, process = "process-b")))
        assertEquals(PlayCredit(0, null, PlayQuality.Incomplete), history.session(begun.sessionId)?.credit)
        assertEquals("no measured time, no ranking", emptyList<PlayedGame>(), history.mostPlayed(all).games)
        assertEquals(1, history.mostPlayed(all).incompleteSessions)
    }

    @Test fun t34ANewGameOrAReturnWithNothingToClaimClosesOpenSessionsWithoutAnEnd() = withStore { store, _ ->
        val history = PlayHistory(store)
        val first = start(UUID.randomUUID().toString(), at(0))
        val second = start(UUID.randomUUID().toString(), at(2_000_000))
        history.start(first)
        history.mark(PlayMark.ScreenOff, at(500_000, on = false))
        assertTrue(history.start(second))
        val superseded = requireNotNull(history.session(first.sessionId))
        assertEquals(PlayEnding.Unobserved, superseded.ending)
        assertEquals("time after its last mark is uncertain", PlayCredit(500_000, 1_500_000, PlayQuality.Incomplete),
            superseded.credit)
        assertEquals(1, history.settle(at(3_000_000)))
        assertEquals(PlayCredit(0, 1_000_000, PlayQuality.Incomplete), history.session(second.sessionId)?.credit)
        assertFalse(history.end(second.sessionId, at(3_100_000)))
    }

    @Test fun t34MarksBeyondTheCapOrLostMarksAreNeverCountedAfterwards() = withStore { store, _ ->
        val history = PlayHistory(store)
        val capped = start(UUID.randomUUID().toString(), at(0))
        history.start(capped)
        store.assetTransaction {
            for (ordinal in 0 until PlayHistory.MAX_MARKS) execSQL("INSERT INTO history_mark VALUES('${capped.sessionId}'," +
                "$ordinal,'screen_on',3,${ordinal * 10},${ordinal * 10},0,'process-a',1)")
        }
        assertEquals("a full session takes no more marks", 0, history.mark(PlayMark.ScreenOff, at(100_000, on = false)))
        assertTrue(requireNotNull(history.session(capped.sessionId)).marksLost)
        history.end(capped.sessionId, at(200_000))
        assertEquals(PlayQuality.Incomplete, history.session(capped.sessionId)?.credit?.quality)

        val lost = start(UUID.randomUUID().toString(), at(300_000))
        history.start(lost)
        assertEquals(1, history.marksLost())
        history.end(lost.sessionId, at(900_000))
        assertEquals(PlayCredit(0, 600_000, PlayQuality.Incomplete), history.session(lost.sessionId)?.credit)
    }

    /**
     * INV-34 (baseline 525): a screen-off and its screen-on were dropped from the full write lane, and the next write
     * flagged the session. A later mark would close the interval holding the unseen off time, and an on-to-off interval
     * counts, so a flagged session takes no more marks and nothing after the loss is counted.
     */
    @Test fun t34ASessionFlaggedForALostMarkTakesNoMoreMarks() = withStore { store, _ ->
        val history = PlayHistory(store)
        val begun = start(UUID.randomUUID().toString(), at(0))
        assertTrue(history.start(begun))
        assertEquals(1, history.marksLost())
        assertEquals("a flagged session takes no more marks", 0, history.mark(PlayMark.ScreenOff, at(3_000_000, on = false)))
        assertEquals(0, history.mark(PlayMark.ScreenOn, at(4_000_000)))
        assertTrue(history.end(begun.sessionId, at(5_000_000)))
        val session = requireNotNull(history.session(begun.sessionId))
        assertEquals(0, session.marks)
        assertTrue(session.marksLost)
        assertEquals("nothing after the lost marks is counted", PlayCredit(0, 5_000_000, PlayQuality.Incomplete),
            session.credit)
    }

    @Test fun t35RecordingOffStartsNothingAndTheChoiceIsKeptAcrossReopen() = runBlocking {
        val name = "persistence-test-history-${UUID.randomUUID()}.db"
        var store = DurableStore.open(context, name)
        try {
            val history = PlayHistory(store)
            assertEquals("never chosen records", PlayRecording(on = true, chosen = false, revision = 0), history.recording())
            val off = history.record(false, 0)
            assertEquals(PlayRecordingWrite.Durable(PlayRecording(false, true, 1)), off)
            assertEquals("a stale choice never overwrites a newer one", PlayRecordingWrite.Conflict(PlayRecording(false, true, 1)),
                history.record(true, 0))
            val begun = start(UUID.randomUUID().toString(), at(0))
            assertFalse(history.start(begun))
            assertNull(history.session(begun.sessionId))
            // Launching never depends on history: the journal prepares, dispatches and returns as before.
            val launches = GameLaunches.forTesting(store)
            val sent = launches.prepare(LaunchRequest(UUID.randomUUID().toString(), "psp", "org.ppsspp.ppsspp", "1.18.1",
                "view-content", "library", null), 1_000)
            assertTrue(launches.dispatched(sent.launchId))
            assertEquals(sent.launchId, launches.takeReturn(2_000)?.launchId)
            store.close(); store = DurableStore.open(context, name)
            assertEquals(PlayRecording(false, true, 1), PlayHistory(store).recording())
            assertEquals(PlayRecordingWrite.Durable(PlayRecording(true, true, 2)), PlayHistory(store).record(true, 1))
            assertTrue(PlayHistory(store).start(start(UUID.randomUUID().toString(), at(0))))
        } finally { store.close(); deleteTestDatabase(context, name) }
    }

    /**
     * IMP-10.04, INV-35 (baseline 525): turning recording off stops new sessions only. Every session already recorded
     * stays exactly as it was and still counts in My most played, across a reopen and turning recording back on; a game
     * already out when recording went off is still closed at its return with its own credit.
     */
    @Test fun t35TurningRecordingOffKeepsEverySessionAlreadyRecorded() = runBlocking {
        val name = "persistence-test-history-${UUID.randomUUID()}.db"
        var store = DurableStore.open(context, name)
        try {
            val history = PlayHistory(store)
            val game = UUID.randomUUID().toString()
            val played = start(game, at(0))
            assertTrue(history.start(played))
            assertTrue(history.end(played.sessionId, at(600_000)))
            val out = start(game, at(700_000))
            assertTrue(history.start(out))
            val recorded = requireNotNull(history.session(played.sessionId))
            assertEquals(PlayRecordingWrite.Durable(PlayRecording(false, true, 1)), history.record(false, 0))
            assertEquals("a session recorded before is untouched", recorded, history.session(played.sessionId))
            assertTrue("the game already out still closes at its return", history.end(out.sessionId, at(1_000_000)))
            assertEquals(PlayCredit(300_000, 0, PlayQuality.Measured), history.session(out.sessionId)?.credit)
            assertFalse("nothing new starts", history.start(start(game, at(1_100_000))))
            val kept = MostPlayed(listOf(PlayedGame(game, "psp", "Star Racer", 900_000, 2, 0)), 2, 0, 900_000)
            assertEquals(kept, history.mostPlayed(all))
            store.close(); store = DurableStore.open(context, name)
            val reopened = PlayHistory(store)
            assertEquals(recorded, reopened.session(played.sessionId))
            assertEquals(kept, reopened.mostPlayed(all))
            assertEquals(PlayRecordingWrite.Durable(PlayRecording(true, true, 2)), reopened.record(true, 1))
            assertEquals("turning it back on changes nothing recorded", kept, reopened.mostPlayed(all))
        } finally { store.close(); deleteTestDatabase(context, name) }
    }

    @Test fun t33HistoryKeepsItsGameSnapshotWithoutAnyLibraryEntry() = withStore { store, _ ->
        val history = PlayHistory(store)
        val game = UUID.randomUUID().toString()
        val older = start(game, at(0), title = "Old Title")
        history.start(older); history.end(older.sessionId, at(100_000))
        val newer = start(game, at(200_000), title = null)
        history.start(newer); history.end(newer.sessionId, at(500_000))
        val count = store.assetTransaction {
            usePrepared("SELECT count(*) FROM game_identity WHERE gameId=?") { it.bindText(1, game); it.step(); it.getLong(0) }
        }
        assertEquals("the game is in no library", 0L, count)
        assertEquals(listOf(PlayedGame(game, "psp", "Old Title", 400_000, 2, 0)), history.mostPlayed(all).games)
    }

    @Test fun mostPlayedRanksMeasuredTimeWithAStableTieBreakWithinItsWindow() = withStore { store, _ ->
        val history = PlayHistory(store)
        val ids = listOf("00000000-0000-4000-8000-00000000000b", "00000000-0000-4000-8000-00000000000a",
            "00000000-0000-4000-8000-00000000000c")
        var clock = 0L
        suspend fun play(game: String, millis: Long) {
            val begun = start(game, at(clock), title = game.takeLast(1)); history.start(begun)
            clock += millis; history.end(begun.sessionId, at(clock)); clock += 1_000
        }
        play(ids[0], 300_000); play(ids[1], 300_000); play(ids[2], 900_000)
        val ranked = history.mostPlayed(all).games.map { it.gameId }
        assertEquals("most first, equal time by game ID", listOf(ids[2], ids[1], ids[0]), ranked)
        assertEquals(listOf(ids[2]), history.mostPlayed(all, limit = 1).games.map { it.gameId })
        val later = PlayWindow(wall + 300_000, null, null)
        assertEquals("a session counts in the window it started in", listOf(ids[2], ids[1]),
            history.mostPlayed(later).games.map { it.gameId })
        assertEquals(emptyList<PlayedGame>(), history.mostPlayed(PlayWindow(null, wall, null)).games)
    }

    @Test fun clearingRemovesOnlyHistoryAndOneGameOnlyItsOwn() = withStore { store, _ ->
        val history = PlayHistory(store)
        val launches = GameLaunches.forTesting(store)
        val kept = UUID.randomUUID().toString()
        val cleared = UUID.randomUUID().toString()
        launches.choose(cleared, "ppsspp.view")
        val sent = launches.prepare(LaunchRequest(cleared, "psp", "org.ppsspp.ppsspp", "1.18.1", "view-content",
            "library", null), 1_000)
        launches.dispatched(sent.launchId)
        history.record(false, 0); history.record(true, 1)
        for (game in listOf(kept, cleared)) {
            val begun = start(game, at(0)); history.start(begun); history.end(begun.sessionId, at(60_000))
        }
        val outside = outsideHistory(store)
        assertEquals(1, history.clear(cleared))
        assertEquals(listOf(kept), history.mostPlayed(all).games.map { it.gameId })
        assertEquals("launches, choices and settings are untouched", outside, outsideHistory(store))
        assertEquals(1, history.clearAll())
        assertEquals(MostPlayed(emptyList(), 0, 0, 0), history.mostPlayed(all))
        assertEquals(outside, outsideHistory(store))
        assertEquals("ppsspp.view", launches.choice(cleared))
        assertEquals(PlayRecording(true, true, 2), history.recording())
        assertEquals(0L, store.assetTransaction { usePrepared("SELECT count(*) FROM history_mark") { it.step(); it.getLong(0) } })
    }

    /** Every row of every table except the two history tables, in a fixed order. */
    private suspend fun outsideHistory(store: DurableStore): Map<String, List<List<String?>>> = store.assetTransaction {
        val tables = usePrepared("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' " +
            "AND name NOT IN ('history_session','history_mark') ORDER BY name") {
            buildList { while (it.step()) add(it.getText(0)) }
        }
        tables.associateWith { table ->
            usePrepared("SELECT * FROM $table ORDER BY 1") { row ->
                buildList {
                    while (row.step()) add((0 until row.getColumnCount()).map { if (row.isNull(it)) null else row.getText(it) })
                }
            }
        }
    }
}
