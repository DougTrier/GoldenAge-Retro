/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.LaunchTarget
import com.goldenageretro.launcher.launch.PlayLane
import com.goldenageretro.launcher.launch.PlaySessions
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.LaunchChoiceSnapshot
import com.goldenageretro.persistence.LaunchPreference
import com.goldenageretro.persistence.LaunchSource
import com.goldenageretro.persistence.LaunchState
import com.goldenageretro.persistence.PlayCredit
import com.goldenageretro.persistence.PlayEnding
import com.goldenageretro.persistence.PlayHistory
import com.goldenageretro.persistence.PlayMark
import com.goldenageretro.persistence.PlayPoint
import com.goldenageretro.persistence.PlayQuality
import com.goldenageretro.persistence.PlayRecordingWrite
import java.io.File
import java.nio.file.Files
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Play history's wiring into launching (baseline 497; T34, T35, IMP-10.04): the real GameLauncher over a uniquely named
 * disposable journal opens a session only at an acknowledged dispatch and closes it at the return it claims, while
 * recording off, a failing history store, a full history lane or unreadable clocks never change what a launch or a
 * return reports; a write the full lane drops flags the session it belonged to (baseline 525). The emulator is replaced
 * by a recorder of what would be started; clock readings are fixed values.
 */
@RunWith(AndroidJUnit4::class)
class PlaySessionWiringTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val journal = HistoryJournal(context)
    private val sent = Collections.synchronizedList(mutableListOf<Intent>())
    private val clock = AtomicLong(0)
    private val tree = "content://com.android.externalstorage.documents/tree/1234-ABCD%3ARoms"
    private val psp = LaunchTarget(UUID.randomUUID().toString(), "psp")
    private val ready: suspend (String) -> LaunchSource = {
        LaunchSource.Ready(tree, "1234-ABCD:Roms/PSP/Star Racer.iso", "Star Racer", "psp")
    }

    @After fun removeFixture() = runBlocking {
        // The history lane is process-wide: leave nothing waiting in it and no drop pending for the next case.
        PlayLane.submit(journal.launches.history()) {}
        PlayLane.settled()
        journal.delete()
    }

    /** Each reading is 10 minutes after the last, in one boot and one observed process, with the screen on. */
    private fun reading(): PlayPoint {
        val elapsed = clock.addAndGet(600_000)
        return PlayPoint(5, elapsed, elapsed, 1_800_000_000_000 + elapsed, "wiring-process", true)
    }

    /** A screen mark's reading at [elapsed], in the same boot and process as [reading]. */
    private fun screen(on: Boolean, elapsed: Long) =
        PlayPoint(5, elapsed, elapsed, 1_800_000_000_000 + elapsed, "wiring-process", on)

    /**
     * Runs [held] while the process's one history lane is busy with a write of this fixture's, so later writes wait
     * behind it until [LANE] are waiting and the next is dropped. The lane is always let go afterwards.
     */
    private suspend fun withLaneHeld(held: suspend (PlayHistory) -> Unit) {
        val history = journal.launches.history()
        PlayLane.settled()
        val running = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        assertTrue(PlayLane.submit(history) { running.complete(Unit); release.await() })
        withTimeout(10_000) { running.await() }
        try { held(history) } finally { release.complete(Unit) }
    }

    private fun sessions(point: () -> PlayPoint = ::reading) = PlaySessions(journal.launches.history(), point = point)

    /** The real launcher with every installation fact supplied, so the one PPSSPP route is sent. */
    private fun launcher(sessions: PlaySessions?): GameLauncher {
        val absent = LaunchPreference(null, null, null, 0)
        val snapshot = LaunchChoiceSnapshot(UUID.randomUUID(), 1, psp.gameId, psp.platformId, UUID.randomUUID(), 1, absent, absent)
        return GameLauncher(context, journal.launches, installedVersion = { "1.18.1" }, start = { sent += it },
            routes = { system -> EmulatorRoutes.forSystem(system).filter { it.id == "ppsspp.view" } },
            now = { 1_000L }, sourceOf = ready, later = { _, _ -> },
            installationIdentity = { "owned-history497-installation" }, holdsAccess = { true },
            documentExists = { _, _ -> true }, entryPointAvailable = { true },
            readPreferences = { _, _ -> snapshot }, sessions = sessions)
    }

    @Test fun anAcknowledgedDispatchOpensTheSessionAndTheClaimedReturnClosesIt() = runBlocking {
        val sessions = sessions()
        val launcher = launcher(sessions)
        val outcome = launcher.launch(psp, RETURN_LIBRARY, null)
        assertTrue("$outcome", outcome is LaunchOutcome.Sent && outcome.returnRecorded)
        sessions.settled()
        val launchId = requireNotNull(journal.launches.latest()).launchId
        val open = requireNotNull(journal.launches.history().session(launchId))
        assertNull("open until the return", open.credit)
        assertEquals(psp.gameId, open.gameId); assertEquals("Star Racer", open.title)
        assertEquals(launchId, launcher.returned()?.launchId)
        sessions.settled()
        val closed = requireNotNull(journal.launches.history().session(launchId))
        assertEquals(PlayEnding.Returned, closed.ending)
        assertEquals("ten minutes between the reading at dispatch and the one at return",
            PlayCredit(600_000, 0, PlayQuality.Measured), closed.credit)
        assertEquals(1, sent.size)
    }

    @Test fun recordingOffNeverChangesALaunchOrItsReturn() = runBlocking {
        val history = journal.launches.history()
        assertTrue(history.record(false, 0) is PlayRecordingWrite.Durable)
        val sessions = sessions()
        val launcher = launcher(sessions)
        assertTrue(launcher.launch(psp, RETURN_LIBRARY, null) is LaunchOutcome.Sent)
        sessions.settled()
        val launchId = requireNotNull(journal.launches.latest()).launchId
        assertEquals(LaunchState.Dispatched, journal.launches.latest()?.state)
        assertNull("nothing recorded", history.session(launchId))
        assertEquals(launchId, launcher.returned()?.launchId)
        sessions.settled()
        assertEquals(LaunchState.Returned, journal.launches.latest()?.state)
        assertEquals(1, sent.size)
    }

    @Test fun aFailingHistoryStoreNeverChangesALaunchOrItsReturn() = runBlocking {
        journal.sql("CREATE TRIGGER refuse_history BEFORE INSERT ON history_session " +
            "BEGIN SELECT RAISE(ABORT, 'fixture history failure'); END")
        val sessions = sessions()
        val launcher = launcher(sessions)
        val outcome = launcher.launch(psp, RETURN_LIBRARY, null)
        assertTrue("$outcome", outcome is LaunchOutcome.Sent && outcome.returnRecorded)
        sessions.settled()
        val launchId = requireNotNull(journal.launches.latest()).launchId
        assertNull(journal.launches.history().session(launchId))
        assertEquals(launchId, launcher.returned()?.launchId)
        sessions.settled()
        assertEquals(LaunchState.Returned, journal.launches.latest()?.state)
    }

    /**
     * INV-34: a dispatch the journal did not acknowledge opens no session, because no return could ever close it; the
     * game is still sent and the launch says its return was not recorded. Found when removing the acknowledgement
     * condition passed every other wiring case (root forced red, 2026-10-10).
     */
    @Test fun aDispatchTheJournalDidNotAcknowledgeOpensNoSession() = runBlocking {
        journal.sql("CREATE TRIGGER refuse_dispatch BEFORE UPDATE OF state ON launch_record " +
            "WHEN NEW.state = 'dispatched' BEGIN SELECT RAISE(ABORT, 'fixture journal failure'); END")
        val sessions = sessions()
        val launcher = launcher(sessions)
        val outcome = launcher.launch(psp, RETURN_LIBRARY, null)
        assertTrue("$outcome", outcome is LaunchOutcome.Sent && !outcome.returnRecorded)
        sessions.settled()
        val launchId = requireNotNull(journal.launches.latest()).launchId
        assertNull("no session without an acknowledged dispatch", journal.launches.history().session(launchId))
        assertEquals(1, sent.size)
    }

    @Test fun unreadableClocksOpenNoSessionAndTheGameIsStillSent() = runBlocking {
        val sessions = sessions { throw IllegalStateException("fixture clock failure") }
        val launcher = launcher(sessions)
        assertTrue(launcher.launch(psp, RETURN_LIBRARY, null) is LaunchOutcome.Sent)
        sessions.settled()
        val launchId = requireNotNull(journal.launches.latest()).launchId
        assertNull(journal.launches.history().session(launchId))
        assertEquals(launchId, launcher.returned()?.launchId)
        assertEquals(1, sent.size)
    }

    /**
     * INV-34 (baseline 525): [LANE] writes wait in the lane; a screen mark beyond them is dropped, and the session it
     * belonged to is flagged at its return, so the time after the lost mark is uncertain and never playtime.
     */
    @Test fun aMarkTheFullLaneDropsFlagsItsSessionSoNoTimeAfterItCounts() = runBlocking {
        val sessions = sessions()
        val launcher = launcher(sessions)
        assertTrue(launcher.launch(psp, RETURN_LIBRARY, null) is LaunchOutcome.Sent)
        sessions.settled()
        val launchId = requireNotNull(journal.launches.latest()).launchId
        withLaneHeld { history ->
            repeat(LANE) { assertTrue("write ${it + 1} waits in the lane", PlayLane.submit(history) {}) }
            assertFalse("a write beyond the lane's $LANE is dropped",
                PlayLane.submit(history) { mark(PlayMark.ScreenOff, screen(false, 900_000)) })
        }
        assertEquals(launchId, launcher.returned()?.launchId)
        sessions.settled()
        val closed = requireNotNull(journal.launches.history().session(launchId))
        assertEquals(PlayEnding.Returned, closed.ending)
        assertTrue("flagged for the dropped mark", closed.marksLost)
        assertEquals(0, closed.marks)
        assertEquals("the ten minutes are uncertain, never playtime", PlayCredit(0, 600_000, PlayQuality.Incomplete),
            closed.credit)
    }

    /**
     * INV-34 (baseline 525): the game's start was still waiting in the lane when the screen went off and on and both
     * marks were dropped. The flag rides on the next write queued after the drop, so it lands once the session exists;
     * taken by the waiting start before its session opened, it flagged nothing and the unseen off time was counted.
     */
    @Test fun marksDroppedWhileTheStartWaitedInTheLaneStillFlagItsSession() = runBlocking {
        val sessions = sessions()
        val launcher = launcher(sessions)
        withLaneHeld { history ->
            val outcome = launcher.launch(psp, RETURN_LIBRARY, null)
            assertTrue("the launch never waits for history: $outcome", outcome is LaunchOutcome.Sent && outcome.returnRecorded)
            repeat(LANE - 1) { assertTrue("write ${it + 2} waits in the lane", PlayLane.submit(history) {}) }
            assertFalse(PlayLane.submit(history) { mark(PlayMark.ScreenOff, screen(false, 700_000)) })
            assertFalse(PlayLane.submit(history) { mark(PlayMark.ScreenOn, screen(true, 800_000)) })
        }
        sessions.settled()
        val launchId = requireNotNull(journal.launches.latest()).launchId
        assertEquals(launchId, launcher.returned()?.launchId)
        sessions.settled()
        val closed = requireNotNull(journal.launches.history().session(launchId))
        assertEquals(PlayEnding.Returned, closed.ending)
        assertTrue("the session whose start waited is flagged", closed.marksLost)
        assertEquals("its unseen screen-off time is never playtime", PlayCredit(0, 600_000, PlayQuality.Incomplete),
            closed.credit)
        assertEquals(1, sent.size)
    }

    /**
     * INV-405 (baseline 525): with the lane full, the game is sent and its return claimed exactly as without history;
     * only history's own writes are dropped, so that launch has no session.
     */
    @Test fun aFullHistoryLaneNeverChangesALaunchOrItsReturn() = runBlocking {
        val sessions = sessions()
        val launcher = launcher(sessions)
        withLaneHeld { history ->
            repeat(LANE) { assertTrue("write ${it + 1} waits in the lane", PlayLane.submit(history) {}) }
            val outcome = launcher.launch(psp, RETURN_LIBRARY, null)
            assertTrue("$outcome", outcome is LaunchOutcome.Sent && outcome.returnRecorded)
            val launchId = requireNotNull(journal.launches.latest()).launchId
            assertEquals(LaunchState.Dispatched, journal.launches.latest()?.state)
            assertEquals(launchId, launcher.returned()?.launchId)
            assertEquals(LaunchState.Returned, journal.launches.latest()?.state)
        }
        sessions.settled()
        val launchId = requireNotNull(journal.launches.latest()).launchId
        assertNull("its start was dropped", journal.launches.history().session(launchId))
        assertEquals(1, sent.size)
    }
}

/** Writes the process's history lane holds waiting (PlayLane's capacity, baseline 497). */
private const val LANE = 64

/** A uniquely named disposable journal on the real store, reopened as a new process would open it. */
internal class HistoryJournal(private val context: Context) {
    private val name = "launcher-test-history-${UUID.randomUUID()}.db"
    private val storeClass = Class.forName("com.goldenageretro.persistence.DurableStore")
    private val generations = Class.forName("com.goldenageretro.persistence.DatabaseGenerations").getField("INSTANCE").get(null)!!
    private var store: Any = open()
    var launches: GameLaunches = launchesOn(store)
        private set

    private fun open(): Any {
        val companion = storeClass.getField("Companion").get(null)!!
        return companion.javaClass.getMethod("open", Context::class.java, String::class.java).invoke(companion, context, name)!!
    }
    private fun launchesOn(owner: Any): GameLaunches =
        GameLaunches::class.java.getDeclaredConstructor(storeClass).apply { isAccessible = true }.newInstance(owner)
    private fun file(method: String): File =
        generations.javaClass.getMethod(method, Context::class.java, String::class.java).invoke(generations, context, name) as File

    private suspend fun close() = suspendCoroutineUninterceptedOrReturn<Any?> { continuation ->
        storeClass.getMethod("close", Continuation::class.java).invoke(store, continuation)
    }

    /** [statement] on the closed journal's own file, then reopened. */
    suspend fun sql(statement: String) = onFile { it.execSQL(statement) }

    /** The rows [query] reads from the closed journal's own file, each column as text, then reopened. */
    suspend fun rows(query: String): List<List<String?>> = onFile { db ->
        db.rawQuery(query, null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add((0 until cursor.columnCount).map { if (cursor.isNull(it)) null else cursor.getString(it) })
            }
        }
    }

    private suspend fun <T> onFile(work: (SQLiteDatabase) -> T): T {
        // One read first, so the store has created its active generation file before it is closed.
        launches.latest()
        close()
        try {
            return SQLiteDatabase.openDatabase(file("activeFile").path, null, SQLiteDatabase.OPEN_READWRITE).use(work)
        } finally { store = open(); launches = launchesOn(store) }
    }

    /** Removes only this fixture's own database, generations and assets. */
    suspend fun delete() {
        close()
        context.deleteDatabase(name)
        val databaseRoot = file("directory")
        val assetRoot = File(context.noBackupFilesDir, "assets-${databaseRoot.name.removePrefix("database-")}")
        for (root in listOf(databaseRoot, assetRoot)) {
            check(requireNotNull(root.parentFile).canonicalFile == context.noBackupFilesDir.canonicalFile)
            if (root.exists()) Files.walk(root.toPath()).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) } }
        }
    }
}
