/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.role.RoleManager
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import android.view.ViewTreeObserver
import androidx.activity.compose.setContent
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.lifecycle.LifecycleEventObserver
import com.goldenageretro.launcher.launch.startWithPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test

/**413: native global input, rather than two independently focused windows, owns the next controller action. */
class HomeCompanionReturnTest {
    private val fixture = CompanionGameDetailsTest()
    @get:Rule val ui = fixture.ui
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private var nativeFixture: GenreEditorFixture? = null
    private val diagnostics = java.util.ArrayDeque<String>()
    private var tracedMain: MainActivity? = null
    private var tracedEntry: CompanionEntry? = null
    private var lifecycleTrace: LifecycleEventObserver? = null
    private var focusTrace: ViewTreeObserver.OnWindowFocusChangeListener? = null
    private var diagnosticCase = "return"
    private var sourcePauseSeen = false
    private var sourceResumeAfterPause = false
    private val physicalOptIn: Boolean get() = InstrumentationRegistry.getArguments()
        .getString("goldenagePhysicalCompanion413") == "true"

    @After fun releaseOwnedWindows() {
        try { writeDiagnostics() } finally {
            if (!physicalOptIn) fixture.releaseOwnedWindows() else {
                // Native physical panels are never an emulator overlay owned by this test.
                ui.runOnUiThread { ui.activity.setContent { } }
                ui.waitForIdle()
                nativeFixture?.close()
            }
        }
    }

    private fun writeDiagnostics() {
        val main = tracedMain
        if (main != null) {
            ui.runOnUiThread {
                trace("terminal observation")
                lifecycleTrace?.let { main.lifecycle.removeObserver(it) }
                focusTrace?.let { if (main.window.decorView.viewTreeObserver.isAlive)
                    main.window.decorView.viewTreeObserver.removeOnWindowFocusChangeListener(it) }
            }
            val name = InstrumentationRegistry.getArguments().getString("goldenage413DiagnosticName")
                ?: "home-companion413-${java.util.UUID.randomUUID()}.txt"
            check(Regex("home-companion413-[a-z0-9-]+\\.txt").matches(name))
            val nativeInput = shell("dumpsys input").lineSequence()
                .filter { "FocusedDisplayId:" in it || "FocusedWindow" in it }.take(32).joinToString("\n")
            // Instrumentation runs as the target UID; a test APK Context does not grant its other UID's files.
            val directory = java.io.File(instrumentation.targetContext.cacheDir, "native-qualification413")
            check(directory.isDirectory || directory.mkdirs())
            val file = java.io.File(directory, name.removeSuffix(".txt") + "-$diagnosticCase.txt")
            check(file.createNewFile()) { "Never overwrite a prior native diagnostic" }
            file.writeText(diagnostics.joinToString("\n") + "\n" + nativeInput + "\n")
        }
    }

    private fun shell(command: String): String = instrumentation.uiAutomation.executeShellCommand(command).use {
        ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
    }

    private fun focusedDisplay(): Int? = Regex("FocusedDisplayId: ([0-9]+)")
        .find(shell("dumpsys input"))?.groupValues?.get(1)?.toIntOrNull()

    /** Read-only, bounded native phase observations; never used as a success oracle or focus grant. */
    private fun trace(label: String) {
        val main = tracedMain
        val entry = tracedEntry
        if (diagnostics.size == 72) diagnostics.removeFirst()
        diagnostics.addLast("${SystemClock.uptimeMillis()} $label main=${main?.lifecycle?.currentState}," +
            "focus=${main?.hasWindowFocus()},pending=${entry?.sourceLaunchPending}," +
            "departed=${entry?.sourceLaunchDeparted},eligible=${entry?.canReturnInput()},refused=${entry?.refused}")
    }

    private fun traceSource(original: MainActivity) {
        tracedMain = original
        ui.runOnUiThread {
            lifecycleTrace = LifecycleEventObserver { _, event ->
                if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) sourcePauseSeen = true
                if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME && sourcePauseSeen) sourceResumeAfterPause = true
                trace("source $event")
            }.also { original.lifecycle.addObserver(it) }
            focusTrace = ViewTreeObserver.OnWindowFocusChangeListener { trace("source focus=$it") }.also {
                original.window.decorView.viewTreeObserver.addOnWindowFocusChangeListener(it)
            }
        }
    }

    private fun traceControls(label: String) {
        val play = hasText(ui.activity.getString(R.string.view_play)) and hasAnyAncestor(isDialog())
        val playFocused = ui.onAllNodes(play and isFocused()).fetchSemanticsNodes().size
        val selected = ui.onAllNodes(isFocused()).fetchSemanticsNodes().take(6)
            .joinToString { it.config.toString().take(160) }
        ui.runOnUiThread { trace("$label Play focused=$playFocused; focused controls=$selected") }
    }

    /** A genuine native same-Main intent cycle is launch preparation, not an external app's return. */
    @Test fun sourceFocusPreparationDoesNotAuthorizeACompanionReturn() {
        diagnosticCase = "preparation"
        val original = ui.activity
        traceSource(original)
        fixture.otherDisplay("1240x1080/369")
        fixture.show()
        ui.runOnUiThread {
            val native = listOf(Stage.RESUMED, Stage.STARTED)
                .flatMap { ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(it) }
                .filterIsInstance<CompanionActivity>().distinct().single()
            tracedEntry = CompanionEntries.find(native.intent.getStringExtra("goldenage.companion.rendering-lease"))
            assertTrue("native preparation starts from the actual resumed Main", original.lifecycle.currentState
                .isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
            sourcePauseSeen = false
            sourceResumeAfterPause = false
            assertSame("the explicit preparation binds this exact selected game's live lease", tracedEntry,
                CompanionEntries.prepareSourceLaunch(original))
        }
        ui.waitUntil(15_000) {
            var ready = false
            instrumentation.runOnMainSync {
                ready = original.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
                    (original.hasWindowFocus() || tracedEntry?.sourceLaunchPending == false)
            }
            ready
        }
        ui.runOnIdle {
            trace("native preparation settled; no external app dispatched")
            assertNotNull("preparation must bind a real selected-game lease", tracedEntry)
            assertTrue("preparation must remain pending until an actual external departure", tracedEntry!!.sourceLaunchPending)
            assertFalse("same-Main preparation must not grant return authority", tracedEntry!!.sourceLaunchDeparted)
            assertEquals("preparation must focus the original launch screen", original.display!!.displayId, focusedDisplay())
        }
    }

    @Test fun nativeHomeReturnsDefaultGamepadToTheSameCompanionGame() {
        val original = ui.activity
        traceSource(original)
        val task = original.taskId
        assertTrue("This fixture never changes a Home role", original.getSystemService(RoleManager::class.java)
            .isRoleHeld(RoleManager.ROLE_HOME))
        val primary = original.display!!.displayId
        val other = if (physicalOptIn) {
            // Explicit Root opt-in only, after serial/identity/access checks outside instrumentation.
            val displays = original.getSystemService(DisplayManager::class.java).displays.filter { it.isValid }
            assertEquals("physical qualification requires exactly two native displays", 2, displays.size)
            assertEquals("an unknown overlay is never physical test scratch", "null",
                shell("settings get global overlay_display_devices").trim())
            displays.single { it.displayId != primary }.displayId
        } else fixture.otherDisplay("1240x1080/369")
        val owned = GenreEditorFixture()
        if (physicalOptIn) nativeFixture = owned
        var launches = 0
        fixture.show(owned) {
            launches++
            trace("Play before dispatch")
            startWithPath(original, Intent(Settings.ACTION_SETTINGS))
            trace("Play after dispatch")
        }
        var originalCompanion: CompanionActivity? = null
        instrumentation.runOnMainSync {
            originalCompanion = listOf(Stage.RESUMED, Stage.STARTED)
                .flatMap { ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(it) }
                .filterIsInstance<CompanionActivity>().distinct().single { it.display?.displayId == other }
            tracedEntry = CompanionEntries.find(originalCompanion.intent.getStringExtra("goldenage.companion.rendering-lease"))
            trace("details ready")
        }
        fun settingsInFront() =
            ActivityDump.resumed(ActivityDump.section(shell("dumpsys activity activities"), primary), "com\\.android\\.settings/") &&
            focusedDisplay() == primary &&
            instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == "com.android.settings"
        traceControls("before first Play")
        ui.waitUntil(15_000) { ui.onAllNodes(hasText(original.getString(R.string.view_play)) and
            hasAnyAncestor(isDialog()) and isFocused()).fetchSemanticsNodes().size == 1 }
        ui.onNode(hasText(original.getString(R.string.view_play)) and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(15_000) { settingsInFront() }
        ui.runOnUiThread { trace("Settings native top-resumed observed") }
        assertEquals(1, launches)
        shell("input keyevent KEYCODE_HOME")
        ui.runOnUiThread { trace("Home request sent") }
        var live: List<MainActivity> = emptyList()
        try {
            ui.waitUntil(15_000) {
                instrumentation.runOnMainSync {
                    live = listOf(Stage.RESUMED, Stage.STARTED, Stage.PAUSED, Stage.STOPPED)
                        .flatMap { ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(it) }
                        .filterIsInstance<MainActivity>().distinct()
                }
                live.size == 1 && live.single() === original && focusedDisplay() == other
            }
        } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            println("413 return Main=" + live.map { "task=${it.taskId},state=${it.lifecycle.currentState},focus=${it.hasWindowFocus()}" })
            instrumentation.runOnMainSync {
                listOf(Stage.RESUMED, Stage.STARTED, Stage.PAUSED, Stage.STOPPED)
                    .flatMap { ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(it) }
                    .filterIsInstance<CompanionActivity>().distinct().forEach { native ->
                        val entry = CompanionEntries.find(native.intent.getStringExtra("goldenage.companion.rendering-lease"))
                        println("413 companion task=${native.taskId},state=${native.lifecycle.currentState}," +
                            "pending=${entry?.sourceLaunchPending},departed=${entry?.sourceLaunchDeparted}," +
                            "returnEligible=${entry?.canReturnInput()},refused=${entry?.refused}")
                    }
            }
            println(shell("dumpsys input"))
            println(shell("dumpsys activity activities"))
            throw failure
        }
        assertSame(original, live.single())
        assertEquals(task, live.single().taskId)
        assertEquals("native global input must return to the current details", other, focusedDisplay())
        instrumentation.runOnMainSync {
            val companions = listOf(Stage.RESUMED, Stage.STARTED, Stage.PAUSED, Stage.STOPPED)
                .flatMap { ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(it) }
                .filterIsInstance<CompanionActivity>().distinct()
            assertEquals("return must not introduce another companion Activity", 1, companions.size)
            assertSame("reuse the exact selected-game rendering owner", originalCompanion, companions.single())
        }
        ui.onNode(hasText(owned.games[0].title!!) and hasAnyAncestor(isDialog())).assertExists()
        traceControls("before returned controller A")
        // No display override: this is the normal unassociated controller route observed on Thor.
        shell("input gamepad keyevent KEYCODE_BUTTON_A")
        try { ui.waitUntil(15_000) { settingsInFront() } } finally { traceControls("after returned controller A") }
        ui.runOnIdle { assertEquals("one current A press must activate the same Play exactly once", 2, launches) }
    }
}
