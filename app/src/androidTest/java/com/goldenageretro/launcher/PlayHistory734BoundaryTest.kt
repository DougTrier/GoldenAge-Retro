/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.PlayObserver
import com.goldenageretro.launcher.launch.PlaySessions
import com.goldenageretro.persistence.GameLaunches
import com.goldenageretro.persistence.PlayEnding
import com.goldenageretro.persistence.PlayPoint
import com.goldenageretro.persistence.PlayQuality
import com.goldenageretro.persistence.PlayStart
import com.goldenageretro.persistence.PlayWindow
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Operator-only734: actual shared proof store/UI and process loss; synthetic ranked rows are never real gameplay. */
@RunWith(AndroidJUnit4::class)
class PlayHistory734BoundaryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val launches by lazy { GameLaunches.open(context) }
    private val history by lazy { launches.history() }
    private val receipt by lazy { File(context.filesDir, "history734-receipt.json") }
    private val panel by lazy { File(context.filesDir, "panels-choice") }
    private val all = PlayWindow(null, null, null)
    private val gameA = "00000734-0000-4000-8000-000000000001"
    private val gameB = "00000734-0000-4000-8000-000000000002"
    private val sessionA = "00000734-0000-4000-8000-000000000011"
    private val sessionGap = "00000734-0000-4000-8000-000000000012"
    private val sessionB = "00000734-0000-4000-8000-000000000013"
    private val sessionOff = "00000734-0000-4000-8000-000000000014"
    private val sessionKill = "00000734-0000-4000-8000-000000000015"

    @Before fun require734OperatorScope() {
        assertTrue("only the isolated proof app", context.packageName.endsWith(".proof"))
        assertEquals("operator setup is required", "operator",
            InstrumentationRegistry.getArguments().getString("history734-mode"))
    }

    private fun history734Receipt(phase: String, point: PlayPoint? = null) {
        val data = JSONObject().put("phase", phase)
        if (point != null) data.put("process", point.process).put("boot", point.boot)
            .put("elapsed", point.elapsedMillis).put("uptime", point.uptimeMillis)
        receipt.writeText(data.toString())
    }

    private suspend fun history734KeepChoices() {
        assertEquals("the unrelated panel setting stays exact", "ClockAndBattery", panel.readText())
        assertEquals("the emulator choice stays", "ppsspp.view", launches.choice(gameA))
    }

    @Test fun seedTheOwnedHistoryForTheNormalPage(): Unit = runBlocking {
        assertFalse("fresh disposable fixture only", receipt.exists())
        assertEquals(0, history.mostPlayed(all).sessions)
        val revision = history.recording().revision
        history.record(true, revision)
        assertTrue(history.recording().on)
        assertEquals(revision + 1, history.recording().revision)
        panel.writeText("ClockAndBattery")
        launches.choose(gameA, "ppsspp.view")
        val wall = System.currentTimeMillis() - 600_000L
        fun fixture734Point(tick: Long, process: String = "history734-fixture") =
            PlayPoint(7, tick, tick, wall + tick, process, true)
        assertTrue(history.start(PlayStart(sessionA, gameA, "psp", "Playtime proof A", "org.ppsspp.ppsspp", fixture734Point(1_000))))
        assertTrue(history.end(sessionA, fixture734Point(121_000)))
        assertTrue(history.start(PlayStart(sessionGap, gameA, "psp", "Playtime proof A", "org.ppsspp.ppsspp", fixture734Point(130_000))))
        assertTrue(history.end(sessionGap, fixture734Point(150_000, "history734-unobserved")))
        assertTrue(history.start(PlayStart(sessionB, gameB, "snes", "Playtime proof B", "org.fixture.emulator", fixture734Point(160_000))))
        assertTrue(history.end(sessionB, fixture734Point(220_000)))
        val ranked = history.mostPlayed(all)
        assertEquals(listOf(gameA, gameB), ranked.games.map { it.gameId })
        assertEquals(3, ranked.sessions)
        assertEquals(1, ranked.incompleteSessions)
        assertEquals(180_000L, ranked.activeMillis)
        history734Receipt("seeded")
    }

    @Test fun verifyTheDisabledChoiceKeepsPastSessionsAfterRestart(): Unit = runBlocking {
        assertFalse(history.recording().on)
        assertEquals(3, history.mostPlayed(all).sessions)
        val at = PlayPoint(7, 300_000, 300_000, System.currentTimeMillis(), "history734-fixture", true)
        assertFalse(history.start(PlayStart(sessionOff, gameB, "snes", "Unrecorded fixture", "org.fixture.emulator", at)))
        assertNull(history.session(sessionOff))
        assertNotNull(history.session(sessionA))
        assertNotNull(history.session(sessionGap))
        assertNotNull(history.session(sessionB))
        history734KeepChoices()
        history734Receipt("recording-off-verified")
    }

    @Test fun verifyOneGameWasClearedAndOtherChoicesStayed(): Unit = runBlocking {
        assertNull("game A must really be cleared", history.session(sessionA))
        assertNull(history.session(sessionGap))
        assertNotNull(history.session(sessionB))
        assertEquals(listOf(gameB), history.mostPlayed(all).games.map { it.gameId })
        assertFalse(history.recording().on)
        history734KeepChoices()
        history734Receipt("one-game-clear-verified")
    }

    @Test fun verifyAllHistoryWasClearedWithoutClearingChoices(): Unit = runBlocking {
        assertNull(history.session(sessionA))
        assertNull(history.session(sessionGap))
        assertNull(history.session(sessionB))
        assertEquals(0, history.mostPlayed(all).sessions)
        assertFalse(history.recording().on)
        history734KeepChoices()
        history734Receipt("all-history-clear-verified")
    }

    @Test fun openARealClockSessionAndWaitForProcessLoss(): Unit = runBlocking {
        assertEquals("all-history-clear-verified", JSONObject(receipt.readText()).getString("phase"))
        val revision = history.recording().revision
        history.record(true, revision)
        assertTrue(history.recording().on)
        assertEquals(revision + 1, history.recording().revision)
        val sessions = PlaySessions.open(context, launches)
        sessions.prepare()
        val point = requireNotNull(sessions.now())
        assertNotNull(point.boot)
        sessions.started(sessionKill, gameA, "psp", "Interrupted history proof", "org.fixture.emulator", point)
        var waits734 = 0
        while (history.session(sessionKill) == null && waits734++ < 100) delay(100)
        assertNull(requireNotNull(history.session(sessionKill)).credit)
        history734Receipt("kill-ready", point)
        repeat(900) { delay(100) }
        throw AssertionError("operator did not stop the owned proof process within90seconds")
    }

    @Test fun verifyTheNewProcessSettlesTheUnknownEndOnlyOnce(): Unit = runBlocking {
        val prior = JSONObject(receipt.readText())
        assertEquals("kill-ready", prior.getString("phase"))
        val sessions = PlaySessions.open(context, launches)
        sessions.prepare()
        val point = PlayObserver.read(context)
        assertFalse("this must be a new real process identity", prior.getString("process") == point.process)
        assertEquals(prior.getLong("boot"), point.boot)
        assertTrue(point.elapsedMillis > prior.getLong("elapsed"))
        assertEquals(1, history.settle(point))
        val closed = requireNotNull(history.session(sessionKill))
        assertEquals(PlayEnding.Unobserved, closed.ending)
        val credit = requireNotNull(closed.credit)
        assertEquals(0L, credit.activeMillis)
        assertEquals(PlayQuality.Incomplete, credit.quality)
        assertTrue(requireNotNull(credit.uncertainMillis) > 0)
        assertEquals(0, history.settle(PlayObserver.read(context)))
        assertEquals(credit, history.session(sessionKill)?.credit)
        assertEquals(0L, history.mostPlayed(all).activeMillis)
        assertEquals(1, history.mostPlayed(all).incompleteSessions)
        history734KeepChoices()
        history734Receipt("kill-verified", point)
    }
}
