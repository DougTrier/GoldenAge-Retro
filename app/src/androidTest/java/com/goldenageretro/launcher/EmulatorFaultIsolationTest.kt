/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.EmulatorFaultHarness.Companion.FIXTURE
import com.goldenageretro.launcher.EmulatorFaultHarness.Companion.LABEL
import com.goldenageretro.launcher.EmulatorFaultHarness.Companion.PLACE
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.PlatformLaunchProblem
import com.goldenageretro.persistence.LaunchState
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Fault isolation against a real separate application (IMP-03.07, INV-177; IMPLEMENTATION-BASELINE-529): the launcher
 * hands a game to the Faulty Emulator (tools/faulty-emulator), installed beside it, through the product's real route,
 * record and Android start, and the emulator then exits at once, crashes, hangs, is force-stopped or is refused by
 * Android at the send. For each, the launcher's main thread keeps answering and the next press is admitted, the
 * outcome is what happened (sent, never "playing"; a refusal names the emulator), the hand-off is delivered exactly
 * once, the return is claimed once by the first resume that brings the player back, with the place they left from, and
 * the library the player sees is unchanged. The launcher killed in between is EmulatorFaultRestartTest.
 *
 * Runner contract: the fixture is installed with `pm install -r -t --force-queryable` before the run and removed
 * after it; without it every test fails as PRECONDITION_NOT_MET, never passes. The launcher's own journal is never
 * used: each test has a disposable journal of its own (CapabilityJournal280).
 */
@RunWith(AndroidJUnit4::class)
class EmulatorFaultIsolationTest {
    @get:Rule val rule = ActivityScenarioRule(MainActivity::class.java)
    private val faults = EmulatorFaultHarness { rule.scenario }
    private val journal = CapabilityJournal280(faults.context)
    private val starts = AtomicInteger()

    @Before fun fixtureInstalled() = faults.requireFixture()

    /** The fixture never outlives a test: a hung or waiting emulator is ended, and its entry points are restored. */
    @After fun endTheFixture() {
        faults.forceStopFixture()
        faults.dismissFixtureDialog()
        faults.enableRefusal()
        runBlocking { journal.delete() }
    }

    /** INV-177: an emulator that closes as soon as it opens leaves the launcher where it was: a quick return. */
    @Test fun anEmulatorThatExitsAtOnceLeavesThePlayerWhereTheyWere() = handOff(Fault.ExitsAtOnce) {
        faults.comeBack(BY_ITSELF_MS, "exits at once")
    }

    /** INV-177: an emulator that crashes on the game dies in its own process; the launcher comes back untouched. */
    @Test fun anEmulatorThatCrashesNeverTakesTheLauncherWithIt() = handOff(Fault.Crashes) {
        // Where Android shows its crash dialog, the crashed process ends once the dialog is answered (INV-506).
        assertTrue("the emulator's process really crashed",
            faults.within(DEATH_MS) { faults.dismissFixtureDialog(); faults.pidOf(Fault.Crashes.process).isEmpty() })
        faults.dismissFixtureDialog()
        faults.comeBack(BY_ITSELF_MS, "crashes")
    }

    /**
     * INV-177: an emulator hung in front of the player never holds the launcher. While it hangs, the launcher's main
     * thread answers and a new press is admitted; the player comes back with the Goldenage icon.
     */
    @Test fun anEmulatorThatHangsNeverHoldsTheLauncher() = handOff(Fault.Hangs) {
        assertTrue("the hung emulator is in front", faults.within(FRONT_MS) { faults.fixtureInFront() })
        Thread.sleep(SETTLE_MS)
        assertTrue("it is hung, not gone", faults.pidOf(Fault.Hangs.process).isNotEmpty())
        assertTrue("the launcher answers while the emulator hangs", faults.mainAnswers())
        assertEquals("a press is admitted while the emulator hangs",
            LaunchOutcome.Refused(LaunchOutcome.Reason.NoEmulator, platformProblem = PlatformLaunchProblem.NoEmulator),
            faults.nextPress(journal))
        faults.comeBack(0, "hangs")
        faults.dismissFixtureDialog()
    }

    /** INV-177: an emulator force-stopped while it runs takes nothing of the launcher's with it. */
    @Test fun anEmulatorForceStoppedWhileItRunsLeavesTheReturnToBeClaimedOnce() = handOff(Fault.Waits) {
        assertTrue("the emulator is in front", faults.within(FRONT_MS) { faults.fixtureInFront() })
        faults.forceStopFixture()
        assertTrue("its process is gone", faults.within(DEATH_MS) { faults.pidOf(FIXTURE).isEmpty() })
        faults.comeBack(BY_ITSELF_MS, "force-stopped")
    }

    /**
     * INV-177, INV-418: Android refusing the start (the entry point gone after the launcher's last check) is the
     * emulator's refusal, named as such; nothing was delivered, the record is closed as refused, never returned to or
     * replayed, and the player never left the launcher.
     */
    @Test fun anEmulatorAndroidRefusesAtTheSendIsNamedAndNeverRecordedAsSent() {
        val library = faults.libraryDigest()
        val game = faults.newGame()
        val refusal = RefusalAtSend(faults)
        val launcher = faults.launcher(journal, Fault.Refuses.route, game, starts) { refusal.takeEntryPointAway() }
        val claims = ResumeClaims(launcher).attach(rule.scenario, faults)
        try {
            val outcome = runBlocking { launcher.launch(game.target, RETURN_LIBRARY, PLACE) }
            refusal.assertSetUp(outcome)
            assertEquals("Android's refusal is the emulator's, and it is named",
                LaunchOutcome.Refused(LaunchOutcome.Reason.EmulatorRefused, LABEL), outcome)
            assertEquals(faults.context.getString(R.string.launch_refused, LABEL),
                launchMessage(faults.context.resources, outcome, "PSP"))
            assertEquals("one start was tried", 1, starts.get())
            val record = runBlocking { journal.launches.latest() }
            assertEquals("closed as the emulator's refusal", LaunchState.Refused, record?.state)
            assertEquals("EmulatorRefused", record?.failure)
            Thread.sleep(SETTLE_MS)
            assertTrue("nothing reached the emulator", faults.receipts(game.token).isEmpty())
            assertTrue("the player never left the launcher", faults.resumed())
            assertTrue("no resume claimed a refused launch", claims.all().all { it.record == null })
            assertNull("a refused launch is never returned to", runBlocking { launcher.returned() })
            assertTrue("the launcher answers", faults.mainAnswers())
            assertEquals("the next press is admitted",
                LaunchOutcome.Refused(
                    LaunchOutcome.Reason.NoEmulator,
                    platformProblem = PlatformLaunchProblem.NoEmulator,
                ),
                faults.nextPress(journal))
            assertEquals("the library is unchanged", library, faults.libraryDigest())
        } finally {
            claims.detach(rule.scenario)
        }
    }

    /**
     * One hand-off of a game to [fault]'s entry point, then [leave]: what the fault does and how the player comes back.
     * Before [leave] the outcome, the record and the delivery are checked; after it, the return, the launcher's state
     * and the library.
     */
    private fun handOff(fault: Fault, leave: () -> Unit) {
        val library = faults.libraryDigest()
        val game = faults.newGame()
        val launcher = faults.launcher(journal, fault.route, game, starts)
        val claims = ResumeClaims(launcher).attach(rule.scenario, faults)
        try {
            val outcome = runBlocking { launcher.launch(game.target, RETURN_LIBRARY, PLACE) }
            assertEquals("sent, which is never \"playing\" (INV-18)",
                LaunchOutcome.Sent(LABEL, returnRecorded = true), outcome)
            assertNull("nothing is said about a game no one can know ran",
                launchMessage(faults.context.resources, outcome, "PSP"))
            val sent = checkNotNull(runBlocking { journal.launches.latest() }) { "nothing was recorded" }
            assertTrue("recorded as sent: ${sent.state}",
                sent.state == LaunchState.Dispatched || sent.state == LaunchState.Returned)
            val receipt = faults.awaitReceipt(game.token)
            assertTrue("the entry point the route names received it: $receipt", "fault=${fault.receipt} " in receipt)
            assertTrue("as a \"view this file\" request: $receipt", "action=android.intent.action.VIEW " in receipt)
            assertTrue("with the read grant for its one file: $receipt", "granted=true " in receipt)
            leave()
            val back = claims.firstAfterLeaving(faults)
            assertEquals("the first resume that brought the player back claimed this launch, with the place they " +
                "left from", sent.copy(state = LaunchState.Dispatched, returnedMillis = null), back.record)
            assertTrue("no other resume claimed anything: ${claims.all()}",
                claims.all().count { it.record != null } == 1)
            assertNull("claimed once, never again", runBlocking { launcher.returned() })
            val returned = runBlocking { journal.launches.latest() }
            assertEquals(sent.launchId, returned?.launchId)
            assertEquals(LaunchState.Returned, returned?.state)
            val delivered = faults.receipts(game.token).size
            Thread.sleep(SETTLE_MS)
            assertEquals("the launcher sent it once", 1, starts.get())
            assertEquals("nothing was delivered again after the return", delivered, faults.receipts(game.token).size)
            if (fault == Fault.ExitsAtOnce || fault == Fault.Crashes) {
                assertTrue("a quick return: the next choice offers another emulator, never blames Goldenage",
                    runBlocking { launcher.lastWasQuick(game.target.gameId) })
            }
            assertTrue("the launcher is in front", faults.resumed())
            assertTrue("the launcher answers", faults.mainAnswers())
            assertEquals("the next press is admitted",
                LaunchOutcome.Refused(
                    LaunchOutcome.Reason.NoEmulator,
                    platformProblem = PlatformLaunchProblem.NoEmulator,
                ),
                faults.nextPress(journal))
            assertEquals("the library is unchanged", library, faults.libraryDigest())
        } finally {
            claims.detach(rule.scenario)
        }
    }

    private companion object {
        /** How long Android may take to put Goldenage back in front by itself before the icon is used. */
        const val BY_ITSELF_MS = 10_000L
        const val DEATH_MS = 15_000L
        const val FRONT_MS = 15_000L
        const val SETTLE_MS = 2_000L
    }
}
