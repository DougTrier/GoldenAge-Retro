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
import android.app.ActivityManager
import android.app.Application
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.Arrangement
import com.goldenageretro.hardware.ArrangementCodec
import com.goldenageretro.hardware.ArrangementPreview
import com.goldenageretro.hardware.CapabilityObservation
import com.goldenageretro.hardware.ContentRoles
import com.goldenageretro.hardware.DisplaySignature
import com.goldenageretro.hardware.Label
import com.goldenageretro.hardware.PhysicalLayout
import com.goldenageretro.launcher.hardware.AndroidCapabilityObserver
import com.goldenageretro.persistence.DisplayArrangementRecord
import com.goldenageretro.persistence.DisplayArrangementResult
import com.goldenageretro.persistence.DisplayArrangements
import java.io.File
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T69 "restart" by process death (DISPLAY-TEST-MAPPING.md, IMPLEMENTATION-BASELINE-547; INV-69, INV-136, INV-21): the
 * app's process dies while Arrange your screens shows a preview, and a new process finds the arrangement kept before the
 * preview standing exactly, nothing of the preview kept, and the setup ready to run again from the start.
 *
 * Runner contract, as ArrangementRebootTest and EmulatorFaultRestartTest: Root runs one phase per instrumentation on a
 * disposable emulator, with [PHASE_ARGUMENT] set to `one` or `two`. Phase one also needs the runner's own argument
 * `waitForActivitiesToComplete=false`, so the runner leaves the page in its preview when the test ends instead of
 * finishing it in order; Android then ends the instrumented process (an instrumentation that finishes force-stops its
 * package), and Root's `am force-stop` right after makes sure of it. Phase one keeps a previous arrangement through the
 * real store, opens the real page from Settings, chooses Side by side, presses Keep and records the kept record, its
 * process and the moment of the press while the preview counts down on both screens. Phase two, in a new process,
 * proves from Android's own record of how phase one's process ended that it died inside the preview's window, with the
 * page never paused or destroyed in order, then that the store holds exactly the record kept before, that a cold start
 * shows no preview and claims nothing kept, and that the setup runs again from the numbers and keeps on top of that
 * record, which stays the Undo point. A missing argument, a physical device, or phase two without phase one's record or
 * in the same process fails as a prerequisite, never a pass.
 */
@RunWith(AndroidJUnit4::class)
class ArrangementProcessDeathTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val marker get() = File(context.noBackupFilesDir, MARKER)
    private val departures get() = File(context.noBackupFilesDir, DEPARTURES)

    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
    }

    private fun phase(expected: String) {
        assertEquals("prerequisite: Root runs this phase ($PHASE_ARGUMENT=$expected) around a process death",
            expected, InstrumentationRegistry.getArguments().getString(PHASE_ARGUMENT))
        assertTrue("prerequisite: an emulator, never a physical device (hardware ${Build.HARDWARE})",
            Build.HARDWARE in EMULATOR_HARDWARE)
    }

    private fun text(id: Int) = context.getString(id)
    private fun shown(id: Int) = ui.onAllNodesWithText(text(id)).fetchSemanticsNodes().isNotEmpty()
    private fun tap(id: Int) {
        ui.onAllNodesWithText(text(id)).filter(hasClickAction()).onFirst().scrollIfNeeded().performTouchInput { down(center); up() }
        ui.waitForIdle()
    }

    /** The built-in screen and the overlay screen, once Android shows both. */
    private fun twoScreens(): CapabilityObservation {
        val displays = context.getSystemService(DisplayManager::class.java)
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (displays.displays.size != 2) {
            check(SystemClock.elapsedRealtime() < deadline) { "Environment: the overlay screen was not present within 20 s" }
            SystemClock.sleep(100)
        }
        return AndroidCapabilityObserver(context).observe()
    }

    /** The saved-choice key the page reads for these screens: the built-in one as 1, the other as 2. */
    private fun labels(observed: CapabilityObservation): Map<Label, DisplaySignature> = mapOf(
        Label.One to DisplaySignature.of(observed.displays.single { it.isDefault }),
        Label.Two to DisplaySignature.of(observed.displays.single { !it.isDefault }))

    private fun read(digest: String): DisplayArrangementRecord? = runBlocking { DisplayArrangements.open(context).read(digest) }

    /** Visible windows of this app on [displayId]. */
    private fun windowsOn(displayId: Int): Int {
        var count = 0
        instrumentation.runOnMainSync {
            count = android.view.inspector.WindowInspector.getGlobalWindowViews().count {
                it.visibility == android.view.View.VISIBLE && it.display?.displayId == displayId
            }
        }
        return count
    }

    /**
     * Writes each pause, stop or destroy of the Library from now on, so phase two can tell a page taken down in order from
     * a process that died with the page in front.
     */
    private fun watchDepartures() {
        fun note(event: String, activity: Activity) {
            if (activity is MainActivity) departures.appendText("$event ${SystemClock.elapsedRealtime()}\n")
        }
        (context.applicationContext as Application).registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = note("paused", activity)
            override fun onActivityStopped(activity: Activity) = note("stopped", activity)
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = note("destroyed", activity)
        })
    }

    private fun encode(value: String?) = value?.let { Base64.getEncoder().encodeToString(it.toByteArray(Charsets.UTF_8)) } ?: NONE
    private fun decode(value: String) = if (value == NONE) null else String(Base64.getDecoder().decode(value), Charsets.UTF_8)

    // 01
    @Test fun phaseOneThePreviewIsOpenWhenTheProcessDies() {
        phase(ONE)
        assertEquals("prerequisite: Root passes $RUNNER_WAIT=false, so the page is still in its preview when the process ends",
            "false", InstrumentationRegistry.getArguments().getString(RUNNER_WAIT))
        marker.delete()
        departures.delete()
        // Left open on purpose: the process ends with this page in its preview.
        ActivityScenario.launch(MainActivity::class.java)
        var armed = false
        try {
            shell("settings put global overlay_display_devices $SCREEN")
            val labels = labels(twoScreens())
            val second = AndroidCapabilityObserver(context).observe().displays.single { !it.isDefault }.sessionId
            val digest = DisplayArrangements.configurationDigest(Arrangement.configurationKey(labels.values))
            // The arrangement kept before the preview: two on top, games on 2, the Library on 1.
            val previous = Arrangement(labels, PhysicalLayout.Vertical(Label.Two, Label.One),
                ContentRoles(gamesOn = Label.Two, libraryOn = Label.One))
            val result = runBlocking {
                val store = DisplayArrangements.open(context)
                val current = store.read(digest)
                store.confirm(digest, ArrangementCodec.encode(previous), current?.encoded, current?.revision ?: 0L, UUID.randomUUID())
            }
            val kept = (result as? DisplayArrangementResult.Recorded)?.record
                ?: throw AssertionError("prerequisite: an arrangement was kept before the preview: $result")
            ui.waitUntil(20_000) { shown(R.string.settings) }
            tap(R.string.settings)
            selectSettingsCategory(ui, SettingsCategory882.DEVICE)
            tap(R.string.arrange_title)
            ui.waitUntil(10_000) { shown(R.string.arrange_look) }
            ui.waitUntil(10_000) { windowsOn(second) > 0 }
            tap(R.string.arrange_side)
            val pressed = System.currentTimeMillis()
            tap(R.string.arrange_keep)
            ui.waitUntil(5_000) { shown(R.string.arrange_keep_question) }
            assertEquals("the preview keeps nothing while it counts down", kept, read(digest))
            assertTrue("the second screen shows the question too", windowsOn(second) > 0)
            assertTrue("prerequisite: the preview is still inside its window",
                System.currentTimeMillis() < pressed + ArrangementPreview.WINDOW_MS - MARGIN_MS)
            watchDepartures()
            marker.writeText(listOf(Process.myPid().toString(), pressed.toString(), digest, kept.configurationDigest,
                encode(kept.encoded), encode(kept.previousEncoded), kept.revision.toString(), kept.operationId.toString())
                .joinToString("\n"))
            armed = true
        } finally {
            // Armed, the overlay setting stays on: phase two needs the same two screens.
            if (!armed) OverlayScreens.remove()
        }
    }

    // 02
    @Test fun phaseTwoANewProcessFindsTheKeptArrangementAndTheSetupRunsAgain() {
        phase(TWO)
        val lines = marker.takeIf { it.isFile }?.readLines()
            ?: throw AssertionError("prerequisite: phase one opened a preview on this emulator and recorded it")
        try {
            val pid = lines[0].toInt()
            val pressed = lines[1].toLong()
            val digest = lines[2]
            val kept = DisplayArrangementRecord(lines[3], checkNotNull(decode(lines[4])), decode(lines[5]), lines[6].toLong(),
                UUID.fromString(lines[7]))
            assertNotEquals("prerequisite: this is a new process", pid, Process.myPid())
            val exit = context.getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(context.packageName, pid, 0).firstOrNull { it.pid == pid }
                ?: throw AssertionError("prerequisite: Android recorded how phase one's process $pid ended")
            val window = pressed + ArrangementPreview.WINDOW_MS
            assertTrue("phase one's process died inside the preview's window (died at ${exit.timestamp}, the window " +
                "could not end before $window; reason ${exit.reason}, ${exit.description})", exit.timestamp < window)
            assertFalse("prerequisite: the page was never paused or destroyed in order before the death " +
                "(${departures.takeIf { it.isFile }?.readText()})", departures.exists())
            val labels = labels(twoScreens())
            assertEquals("the same screens give the same saved-choice key",
                digest, DisplayArrangements.configurationDigest(Arrangement.configurationKey(labels.values)))
            assertEquals("nothing of the preview was kept: the arrangement kept before it stands exactly", kept, read(digest))
            // On the built-in screen, as phase one ran: the case is Goldenage there with the overlay second. Android may
            // otherwise start the new process on the overlay, where the built-in screen is the second and refuses the
            // setup's window, a separate case (baseline 564, ScreenSetupRefusedScreenTest).
            val scenario = ActivityScenario.launch<MainActivity>(
                android.content.Intent(context, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                android.app.ActivityOptions.makeBasic().setLaunchDisplayId(android.view.Display.DEFAULT_DISPLAY).toBundle())
            try {
                ui.waitUntil(20_000) { shown(R.string.settings) }
                assertFalse("a cold start resumes no preview", shown(R.string.arrange_keep_question))
                assertFalse("a cold start claims nothing kept", shown(R.string.arrange_kept))
                assertFalse("a cold start claims nothing being kept", shown(R.string.arrange_remembering))
                assertEquals("opening the app keeps nothing", kept, read(digest))
                // The setup runs again from the numbers, and its Keep builds on the arrangement that stood.
                tap(R.string.settings)
                selectSettingsCategory(ui, SettingsCategory882.DEVICE)
                tap(R.string.arrange_title)
                ui.waitUntil(10_000) { shown(R.string.arrange_look) }
                assertFalse("the page opens at the numbers, not in a preview", shown(R.string.arrange_keep_question))
                tap(R.string.arrange_one_top)
                tap(R.string.arrange_keep)
                ui.waitUntil(5_000) { shown(R.string.arrange_keep_question) }
                tap(R.string.arrange_keep)
                ui.waitUntil(10_000) { shown(R.string.arrange_kept) }
                val after = read(digest) ?: throw AssertionError("the arrangement kept after the restart is gone")
                assertEquals("the next Keep is the next revision of the record that stood", kept.revision + 1, after.revision)
                assertEquals("the arrangement that stood is the Undo point, never the dead preview",
                    kept.encoded, after.previousEncoded)
                val now = ArrangementCodec.decode(after.encoded) ?: throw AssertionError("the new arrangement does not decode")
                assertEquals(PhysicalLayout.Vertical(Label.One, Label.Two), now.layout)
            } finally {
                scenario.close()
            }
        } finally {
            marker.delete()
            departures.delete()
            OverlayScreens.remove()
        }
    }

    private companion object {
        const val PHASE_ARGUMENT = "goldenageArrangementDeath"
        const val RUNNER_WAIT = "waitForActivitiesToComplete"
        const val ONE = "one"
        const val TWO = "two"
        const val MARKER = "arrangement-death-547.txt"
        const val DEPARTURES = "arrangement-death-547-departures.txt"
        const val NONE = "-"
        const val SCREEN = "1280x720/213"
        // Phase one must hand over with most of the window left, so Root's force-stop lands inside it.
        const val MARGIN_MS = 10_000L
        val EMULATOR_HARDWARE = setOf("ranchu", "goldfish")
    }
}
