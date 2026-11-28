/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.Process
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.EmulatorFaultHarness.Companion.FIXTURE
import com.goldenageretro.launcher.EmulatorFaultHarness.Companion.LABEL
import com.goldenageretro.launcher.EmulatorFaultHarness.Companion.PLACE
import com.goldenageretro.launcher.EmulatorFaultHarness.Companion.SYSTEM
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.LaunchTarget
import com.goldenageretro.persistence.LaunchState
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The launcher killed while an emulator holds its game (IMP-03.07; INV-177's "each with the launcher killed in
 * between"; IMPLEMENTATION-BASELINE-529), against the real Faulty Emulator (tools/faulty-emulator).
 *
 * Runner contract, as ManualSearchRestartTest and GenreRestartPhaseTest: each phase runs alone, selected by the
 * instrumentation argument [PHASE_ARGUMENT]; an aggregate class run skips both by assumption and proves nothing.
 * Phase one hands a game to every fault, each into a disposable journal of its own with a fixed name: the emulator
 * missing, refused by Android at the send, exiting at once, crashing, hanging and waiting in front. It records its
 * process and leaves the hung and the waiting emulator running. The host then force-stops the launcher's package and
 * confirms its process is gone while the fixture's is not. Phase two, in a new process, first force-stops the emulator
 * (ended while the launcher was down), then opens the launcher cold and proves for every journal that nothing was sent
 * or delivered again, a missing or refused launch is never returned to, and each sent launch survived as sent and is
 * claimed exactly once by the cold start's resume, with the place it left from. The launcher answers, admits the next
 * press, and the library is the one phase one saw. Phase two without phase one's record, or in the same process, is a
 * failed prerequisite, never a pass.
 */
@RunWith(AndroidJUnit4::class)
class EmulatorFaultRestartTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val record get() = File(context.filesDir, RECORD)

    /** One INV-177 case, each in its own journal so every record is the newest of its own. */
    private enum class Case(val fault: Fault?) {
        Missing(null), Refuses(Fault.Refuses), ExitsAtOnce(Fault.ExitsAtOnce), Crashes(Fault.Crashes),
        Hangs(Fault.Hangs), Waits(Fault.Waits);

        val route get() = fault?.route ?: EmulatorFaultHarness.ABSENT
        val journal get() = "launcher-test-fault529-${name.lowercase()}.db"
    }

    // 01
    @Test fun launcherKilledPhaseOneHandsAGameToEveryFault() {
        selected(PHASE_ONE)
        // Left open on purpose: the launcher's process is ended by the host with this activity and its journals open.
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        val faults = EmulatorFaultHarness { scenario }
        faults.requireFixture()
        record.delete()
        val lines = mutableListOf("pid=${Process.myPid()}", "library=${faults.libraryDigest()}")
        for (case in Case.entries) {
            runBlocking { CapabilityJournal280(context, case.journal).delete() }
            val journal = CapabilityJournal280(context, case.journal)
            faults.comeBack(BY_ITSELF_MS, "before ${case.name}")
            val game = faults.newGame()
            val starts = AtomicInteger()
            val refusal = RefusalAtSend(faults)
            val launcher = faults.launcher(journal, case.route, game, starts) {
                if (case == Case.Refuses) refusal.takeEntryPointAway()
            }
            val outcome = runBlocking { launcher.launch(game.target, RETURN_LIBRARY, PLACE) }
            val latest = runBlocking { journal.launches.latest() }
            when (case) {
                Case.Missing -> {
                    assertEquals(LaunchOutcome.Refused(LaunchOutcome.Reason.NoEmulator), outcome)
                    assertNull("nothing is prepared for a missing emulator", latest)
                    assertEquals("nothing is sent", 0, starts.get())
                }
                Case.Refuses -> {
                    faults.enableRefusal()
                    refusal.assertSetUp(outcome)
                    assertEquals(LaunchOutcome.Refused(LaunchOutcome.Reason.EmulatorRefused, LABEL), outcome)
                    assertEquals(LaunchState.Refused, latest?.state)
                }
                else -> {
                    assertEquals(LaunchOutcome.Sent(LABEL, returnRecorded = true), outcome)
                    assertEquals("recorded as sent before the launcher is killed",
                        LaunchState.Dispatched, latest?.state)
                    faults.awaitReceipt(game.token)
                    leave(faults, checkNotNull(case.fault))
                }
            }
            lines += "case.${case.name}=${game.target.gameId}|${game.token}|${latest?.launchId ?: NONE}|" +
                faults.receipts(game.token).size
        }
        assertTrue("the hung emulator is still running", faults.pidOf(Fault.Hangs.process).isNotEmpty())
        assertTrue("the waiting emulator is in front", faults.fixtureInFront())
        record.writeText(lines.joinToString("\n"))
        // Optional isolated-proof live cut, using the bounded host hold qualified in baseline739.
        awaitGenreRestartHostCut()
    }

    // 02
    @Test fun launcherKilledPhaseTwoFindsEveryRecordHonestAndReturnsOnce() {
        selected(PHASE_TWO)
        assertTrue("prerequisite: phase one ran first and recorded its process", record.exists())
        val kept = record.readLines().associate { it.substringBefore('=') to it.substringAfter('=') }
        assertNotEquals("prerequisite: this is a new process", kept.getValue("pid").toInt(), Process.myPid())
        val outside = EmulatorFaultHarness { error("no launcher activity is open yet") }
        assertTrue("prerequisite: the emulator was still running when the launcher was killed",
            outside.pidOf(FIXTURE).isNotEmpty())
        // The emulator is ended while the launcher is down: the force-stopped case with the launcher killed in between.
        outside.forceStopFixture()
        assertTrue("the emulator's processes are gone", outside.within(DEATH_MS) {
            outside.pidOf(FIXTURE).isEmpty() && outside.pidOf(Fault.Hangs.process).isEmpty()
        })
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        val faults = EmulatorFaultHarness { scenario }
        try {
            for (case in Case.entries) verifyAfterRestart(faults, scenario, case, kept.getValue("case.${case.name}"))
            val scratch = CapabilityJournal280(context)
            try {
                assertTrue("the launcher answers", faults.mainAnswers())
                assertEquals("the next press is admitted", LaunchOutcome.Refused(LaunchOutcome.Reason.NoEmulator),
                    faults.nextPress(scratch))
            } finally {
                runBlocking { scratch.delete() }
            }
            assertEquals("the library is the one phase one saw", kept.getValue("library"), faults.libraryDigest())
            record.delete()
        } finally {
            scenario.close()
        }
    }

    /** One case's journal after the restart: what survived, and the one claim the cold start's resume made. */
    private fun verifyAfterRestart(faults: EmulatorFaultHarness, scenario: ActivityScenario<MainActivity>, case: Case,
        kept: String) {
        val (gameId, token, launchId, delivered) = kept.split('|')
        val game = FaultGame(LaunchTarget(gameId, SYSTEM), token)
        val journal = CapabilityJournal280(context, case.journal)
        val starts = AtomicInteger()
        val launcher = faults.launcher(journal, case.route, game, starts)
        val survived = runBlocking { journal.launches.latest() }
        val claims = ResumeClaims(launcher).attach(scenario, faults)
        try {
            val coldStart = claims.all().first()
            when (case) {
                Case.Missing -> {
                    assertNull("${case.name}: nothing was ever recorded", survived)
                    assertNull("${case.name}: nothing to return to", coldStart.record)
                }
                Case.Refuses -> {
                    assertEquals("${case.name}: the same record", launchId, survived?.launchId)
                    assertEquals(LaunchState.Refused, survived?.state)
                    assertEquals("EmulatorRefused", survived?.failure)
                    assertNull("${case.name}: a refused launch is never returned to", coldStart.record)
                }
                else -> {
                    assertEquals("${case.name}: the same record", launchId, survived?.launchId)
                    assertEquals("${case.name}: it survived the kill as sent, never abandoned or replayed",
                        LaunchState.Dispatched, survived?.state)
                    assertEquals(FIXTURE, survived?.emulatorPackage)
                    assertEquals(case.route.id, survived?.route)
                    assertEquals("${case.name}: claimed by the cold start's resume", survived, coldStart.record)
                    assertEquals("${case.name}: the game it left", gameId, coldStart.record?.gameId)
                    assertEquals("${case.name}: the surface it left", RETURN_LIBRARY, coldStart.record?.returnSurface)
                    assertEquals("${case.name}: the place it left", PLACE, coldStart.record?.returnQuery)
                    assertEquals(LaunchState.Returned, runBlocking { journal.launches.latest() }?.state)
                }
            }
            assertTrue("${case.name}: no other claim: ${claims.all()}", claims.all().drop(1).all { it.record == null })
            assertNull("${case.name}: nothing is left to claim", runBlocking { launcher.returned() })
            assertEquals("${case.name}: the launcher sent nothing after the restart", 0, starts.get())
            assertEquals("${case.name}: nothing was delivered again across the kill", delivered.toInt(),
                faults.receipts(token).size)
        } finally {
            claims.detach(scenario)
        }
        runBlocking { journal.delete() }
    }

    /** What [fault] does after phase one's hand-off, and how the player is back in the launcher for the next press. */
    private fun leave(faults: EmulatorFaultHarness, fault: Fault) {
        when (fault) {
            Fault.ExitsAtOnce -> faults.comeBack(BY_ITSELF_MS, "exits at once")
            Fault.Crashes -> {
                // Where Android shows its crash dialog, the crashed process ends once the dialog is answered (INV-506).
                assertTrue("the emulator's process really crashed",
                    faults.within(DEATH_MS) { faults.dismissFixtureDialog(); faults.pidOf(fault.process).isEmpty() })
                faults.dismissFixtureDialog()
                faults.comeBack(BY_ITSELF_MS, "crashes")
            }
            Fault.Hangs -> {
                assertTrue("the hung emulator is in front", faults.within(FRONT_MS) { faults.fixtureInFront() })
                Thread.sleep(SETTLE_MS)
                assertTrue("the launcher answers while the emulator hangs", faults.mainAnswers())
                faults.comeBack(0, "hangs")
                faults.dismissFixtureDialog()
            }
            Fault.Waits -> assertTrue("the waiting emulator is in front",
                faults.within(FRONT_MS) { faults.fixtureInFront() })
            Fault.Refuses -> error("a refused hand-off has nothing to leave")
        }
    }

    private fun selected(phase: String) = assumeTrue("Root selects $PHASE_ARGUMENT=$phase for its joined run",
        InstrumentationRegistry.getArguments().getString(PHASE_ARGUMENT) == phase)

    private companion object {
        const val PHASE_ARGUMENT = "fault529Phase"
        const val PHASE_ONE = "one"
        const val PHASE_TWO = "two"
        const val RECORD = "fault529-restart.txt"
        const val NONE = "-"
        const val BY_ITSELF_MS = 10_000L
        const val DEATH_MS = 15_000L
        const val FRONT_MS = 15_000L
        const val SETTLE_MS = 2_000L
    }
}
