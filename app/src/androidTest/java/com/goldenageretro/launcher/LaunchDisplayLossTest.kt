/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.Activity
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.LaunchTarget
import com.goldenageretro.launcher.launch.startOnDisplay
import com.goldenageretro.launcher.launch.startWithPath
import com.goldenageretro.persistence.LaunchChoiceSnapshot
import com.goldenageretro.persistence.LaunchPreference
import com.goldenageretro.persistence.LaunchSource
import com.goldenageretro.persistence.LaunchState
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): T71 (INV-71).
/**
 * T68 "Unplug during launch" (DISPLAY-TEST-MAPPING.md, IMPLEMENTATION-BASELINE-547; INV-68, INV-22, INV-177): a screen
 * leaves while a game is being sent. The real GameLauncher, over a disposable journal of this test's own and with every
 * installation fact given (PlaySessionWiringTest's one PPSSPP route), calls the real [startWithPath], which names the
 * screen exactly as it does for a game. Only Android's start itself is the test's: each request is recorded with the
 * screen it names and handed to Android as a harmless Settings start on that same screen, so Android's own answer
 * decides; no emulator is ever started. Two moments: the Library's own screen (a larger second screen, as on a dock)
 * leaving between being named and Android's check, and the other screen leaving while the launch is prepared. Either
 * way the press reports Sent, Android accepted exactly one start and placed it on the screen that remains, the journal
 * holds one Dispatched record, the next press is admitted, and the Library is usable on the main screen. A third case
 * holds the other side: a refusal while the named screen is still there is sent once only and stays the emulator's.
 */
@RunWith(AndroidJUnit4::class)
class LaunchDisplayLossTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    // This test's own journal, never the app's.
    private val journal = CapabilityJournal280(context)
    private val tree = "content://com.android.externalstorage.documents/tree/1234-ABCD%3ARoms"
    private val psp = LaunchTarget(UUID.randomUUID().toString(), "psp")
    private val ready: suspend (String) -> LaunchSource = {
        LaunchSource.Ready(tree, "1234-ABCD:Roms/PSP/Star Racer.iso", "Star Racer", "psp")
    }
    private val displays get() = context.getSystemService(DisplayManager::class.java)

    /** One request at Android's start: whose it was, the screen it named, and Android's answer. */
    private data class Attempt(val packageName: String?, val display: Int?, val accepted: Boolean, val refusal: String?)
    private val attempts = Collections.synchronizedList(mutableListOf<Attempt>())

    @After fun dispose() {
        runBlocking { journal.delete() }
        OverlayScreens.remove()
        shell("am start --display ${Display.DEFAULT_DISPLAY} -n ${context.packageName}/${MainActivity::class.java.name}")
    }

    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
    }

    /** Android's activities on [display], top to bottom, as `dumpsys activity activities` lists them. */
    private fun section(display: Int): String = ActivityDump.section(shell("dumpsys activity activities"), display)

    /** The overlay second screen at [size], once Android's own Home on it has started (as CompanionGameDetailsTest). */
    private fun addScreen(size: String): Int {
        shell("settings put global overlay_display_devices $size")
        ui.waitUntil(15_000) { displays.displays.size == 2 }
        val other = displays.displays.single { it.displayId != Display.DEFAULT_DISPLAY }.displayId
        assertTrue("Android's Home on screen $other started and never resumed", ActivityDump.homeSettled(15_000, other,
            { shell("dumpsys activity activities") }, { ui.waitForIdle() }, { it.contains("type=home") },
            { it.contains("state=RESUMED") }))
        return other
    }

    /** The Library moved to [display], with input. */
    private fun libraryOn(display: Int): Activity {
        shell("am start --display $display -n ${context.packageName}/${MainActivity::class.java.name}")
        ui.waitUntil(15_000) { ui.activity.display?.displayId == display && ui.activity.window.decorView.hasWindowFocus() }
        return ui.activity
    }

    /**
     * Unplugs the overlay screen [gone] and waits until Android itself no longer has it. Never Instrumentation's idle
     * wait: this may run on the main thread, inside the start.
     */
    private fun unplug(gone: Int) {
        shell("settings delete global overlay_display_devices")
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (displays.getDisplay(gone) != null) {
            check(SystemClock.elapsedRealtime() < deadline) { "Environment: screen $gone was still present after 10 s" }
            SystemClock.sleep(50)
        }
    }

    /** Android's own answer for [request] on [display]: a harmless Settings start there, never the game's emulator. */
    private fun hand(from: Activity, request: Intent, display: Int?) {
        val settings = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startOnDisplay(from, settings, display)
            attempts += Attempt(request.component?.packageName, display, accepted = true, refusal = null)
        } catch (refused: RuntimeException) {
            attempts += Attempt(request.component?.packageName, display, accepted = false, refusal = refused.toString())
            throw refused
        }
    }

    /** The real launcher with every installation fact given, so the one PPSSPP route is sent; [onChoiceRead] runs at each read. */
    private fun launcher(start: (Intent) -> Unit, onChoiceRead: suspend () -> Unit = {}): GameLauncher {
        val absent = LaunchPreference(null, null, null, 0)
        val snapshot = LaunchChoiceSnapshot(UUID.randomUUID(), 1, psp.gameId, psp.platformId, UUID.randomUUID(), 1, absent, absent)
        return GameLauncher(context, journal.launches, installedVersion = { "1.18.1" }, start = start,
            routes = { system -> EmulatorRoutes.forSystem(system).filter { it.id == ROUTE } },
            now = { 1_000L }, sourceOf = ready, later = { _, _ -> },
            installationIdentity = { "owned-display547-installation" }, holdsAccess = { true },
            documentExists = { _, _ -> true }, entryPointAvailable = { true },
            readPreferences = { _, _ -> onChoiceRead(); snapshot }, preparationBudgetMs = BUDGET_MS)
    }

    /** One press's results after [gone] left: sent once, placed on the screen that remains, the gate and the Library intact. */
    private fun verifyOneStart(outcome: LaunchOutcome, gone: Int) {
        val seen = attempts.toList()
        assertTrue("the game is sent, never lost to the screen that left: $outcome; at Android's start $seen",
            outcome is LaunchOutcome.Sent)
        assertTrue("its return is recorded: $outcome", (outcome as LaunchOutcome.Sent).returnRecorded)
        assertTrue("every request is the game's own: $seen", seen.isNotEmpty() && seen.all { it.packageName == PPSSPP })
        assertEquals("Android accepted exactly one start: $seen", 1, seen.count { it.accepted })
        assertEquals("the screen has gone", null, displays.getDisplay(gone))
        ui.waitUntil(15_000) {
            ActivityDump.resumed(section(Display.DEFAULT_DISPLAY), "com\\.android\\.settings/")
        }
        val rows = runBlocking { journal.rows() }
        assertEquals("one record for the one press: $rows", 1, rows.size)
        assertEquals("recorded as sent", LaunchState.Dispatched, runBlocking { journal.launches.latest() }?.state)
        // The launch gate is unaffected: the next press is admitted and sent.
        val next = Collections.synchronizedList(mutableListOf<Intent>())
        val again = runBlocking { launcher(start = { next += it }).launch(psp, RETURN_LIBRARY, null) }
        assertTrue("the next press is admitted: $again", again is LaunchOutcome.Sent)
        assertEquals("the next press sends once", 1, next.size)
        // The Library is usable on the main screen.
        libraryOn(Display.DEFAULT_DISPLAY)
        ui.waitUntil(15_000) { ui.onAllNodesWithText(context.getString(R.string.library)).fetchSemanticsNodes().isNotEmpty() }
    }

    /**
     * The Library on the larger second screen, which leaves between [startWithPath] naming it and Android's check. Android
     * refuses a start on a screen that no longer exists; the refused start is not lost and is never reported as the
     * emulator's refusal: the game goes once, to the screen that remains.
     */
    @Test fun theLibrarysOwnScreenLeavingAsTheGameIsSentSendsItOnceToTheScreenThatRemains() {
        val other = addScreen(LARGER)
        val main = libraryOn(other)
        val unplugged = AtomicBoolean(false)
        val launcher = launcher(start = { intent ->
            startWithPath(main, intent, send = { request, display ->
                if (unplugged.compareAndSet(false, true)) unplug(other)
                hand(main, request, display)
            })
        })
        val outcome = runBlocking { launcher.launch(psp, RETURN_LIBRARY, null) }
        assertTrue("prerequisite: the screen left at the start", unplugged.get())
        assertEquals("prerequisite: the start first named the Library's own screen, the one that left: $attempts",
            other, attempts.firstOrNull()?.display)
        verifyOneStart(outcome, other)
    }

    /** The other screen leaves after the launch is prepared and before it is sent: one start, never on that screen. */
    @Test fun theOtherScreenLeavingWhileTheGameIsPreparedSendsItOnceOnTheMainScreen() {
        val other = addScreen(SMALLER)
        val main = libraryOn(Display.DEFAULT_DISPLAY)
        val unplugged = AtomicBoolean(false)
        val launcher = launcher(start = { intent ->
            startWithPath(main, intent, send = { request, display -> hand(main, request, display) })
        }) {
            // Between preparing and sending: the journal holds the prepared, unsent launch.
            if (journal.launches.latest()?.state == LaunchState.Preparing && unplugged.compareAndSet(false, true)) unplug(other)
        }
        val outcome = runBlocking { launcher.launch(psp, RETURN_LIBRARY, null) }
        assertTrue("prerequisite: the screen left while the launch was prepared", unplugged.get())
        verifyOneStart(outcome, other)
        val sent = attempts.single { it.accepted }
        assertTrue("the one start names no screen or the main one, never the one that left: $sent",
            sent.display == null || sent.display == Display.DEFAULT_DISPLAY)
    }

    /**
     * The other side of the rule: a start refused while the screen it named is still there is never sent again, and stays
     * the emulator's refusal (INV-418, INV-177). The refusal is this test's own, standing in for the emulator's, as
     * GameLauncherTest's refusing recorder does; the named screen never leaves.
     */
    @Test fun aRefusalWhileTheNamedScreenIsStillThereIsNeverSentAgain() {
        val other = addScreen(LARGER)
        val main = libraryOn(other)
        val launcher = launcher(start = { intent ->
            startWithPath(main, intent, send = { request, display ->
                attempts += Attempt(request.component?.packageName, display, accepted = false, refusal = "test-owned")
                throw SecurityException("test-owned refusal; the named screen is still there")
            })
        })
        val outcome = runBlocking { launcher.launch(psp, RETURN_LIBRARY, null) }
        assertEquals("prerequisite: the start named the Library's screen, still there: $attempts", other, attempts.firstOrNull()?.display)
        assertTrue("the named screen is still there", displays.getDisplay(other) != null)
        assertEquals("sent once, never again: $attempts", 1, attempts.size)
        assertTrue("the emulator's refusal, named as such: $outcome", outcome is LaunchOutcome.Refused &&
            outcome.reason == LaunchOutcome.Reason.EmulatorRefused && outcome.emulator != null)
        assertEquals("closed as refused", LaunchState.Refused, runBlocking { journal.launches.latest() }?.state)
    }

    private companion object {
        const val ROUTE = "ppsspp.view"
        const val PPSSPP = "org.ppsspp.ppsspp"
        // Larger than the built-in screen, as CompanionGameDetailsTest's dock case; and the usual companion.
        const val LARGER = "2400x1800/369"
        const val SMALLER = "1280x720/213"
        // Unplugging inside a read must never be mistaken for a read that did not answer (INV-419's bound).
        const val BUDGET_MS = 60_000L
    }
}
