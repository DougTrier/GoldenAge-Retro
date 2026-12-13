/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.ActivityOptions
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.view.Display
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.ComposeView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.goldenageretro.hardware.Arrangement
import com.goldenageretro.hardware.ArrangementCodec
import com.goldenageretro.hardware.ContentRoles
import com.goldenageretro.hardware.DisplaySignature
import com.goldenageretro.hardware.Label
import com.goldenageretro.hardware.PhysicalLayout
import com.goldenageretro.hardware.UsableSurfaces
import com.goldenageretro.launcher.hardware.AndroidCapabilityObserver
import com.goldenageretro.persistence.DisplayArrangements
import com.goldenageretro.persistence.DisplayArrangementResult
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**406: real Main task placement, without replacing its composition or injecting a routing result. */
@RunWith(AndroidJUnit4::class)
class InitialMainScreenTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val manager get() = context.getSystemService(DisplayManager::class.java)
    private var scenario: ActivityScenario<MainActivity>? = null

    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
    }

    private fun until(description: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (!condition()) {
            assertTrue(description, SystemClock.elapsedRealtime() < deadline)
            SystemClock.sleep(50)
        }
    }

    private fun overlay(size: String): Int {
        OverlayScreens.remove()
        shell("settings put global overlay_display_devices $size")
        until("native second display missing") { manager.displays.size == 2 }
        // Inventory precedes Android's secondary Home/input startup. Complete this owned-fixture transition
        // before cold launch or explicit return; otherwise a late Home can cover an already qualified Main.
        // The API 37 image starts a secondary Home on the overlay screen and the API 30 image none: the transition is
        // waited for once a Home exists, it still fails if one starts and never takes focus, and a screen that gets
        // none within the same 20 s has none to wait for (INV-510; baseline 574).
        var started = false
        var completed = false
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (!completed && SystemClock.elapsedRealtime() < deadline) {
            val windows = shell("dumpsys window displays")
            started = started || windows.contains("SecondaryDisplayLauncher")
            completed = started && windows.lineSequence().any {
                it.contains("mCurrentFocus=") && it.contains("SecondaryDisplayLauncher")
            } && instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == "com.google.android.apps.nexuslauncher"
            if (!completed) SystemClock.sleep(50)
        }
        assertTrue("secondary Home did not complete the owned overlay transition", completed || !started)
        return manager.displays.single { it.displayId != android.view.Display.DEFAULT_DISPLAY }.displayId
    }

    private fun digest(): String = DisplayArrangements.configurationDigest(Arrangement.configurationKey(
        UsableSurfaces.usable(AndroidCapabilityObserver(context).observe()).map(DisplaySignature::of)))

    private fun launch(): Int {
        val intent = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
        scenario = ActivityScenario.launch(intent, ActivityOptions.makeBasic()
            .setLaunchDisplayId(android.view.Display.DEFAULT_DISPLAY).toBundle())
        var task = -1
        scenario!!.onActivity { task = it.taskId }
        return task
    }

    private fun focusedMain(display: Int, task: Int): Boolean {
        var matches = false
        instrumentation.runOnMainSync {
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            val live = (monitor.getActivitiesInStage(Stage.RESUMED) + monitor.getActivitiesInStage(Stage.STARTED) +
                monitor.getActivitiesInStage(Stage.PAUSED) + monitor.getActivitiesInStage(Stage.STOPPED))
                .filterIsInstance<MainActivity>().distinct()
            matches = live.size == 1 && live.single().let {
                it.taskId == task && it.display?.displayId == display && it.window.decorView.hasWindowFocus()
            }
        }
        return matches
    }

    // The normal native accessibility tree, not an injected startup state or alternate shell.
    private fun libraryReady(): Boolean {
        fun contains(node: android.view.accessibility.AccessibilityNodeInfo): Boolean =
            node.text?.toString() == context.getString(R.string.library) ||
                (0 until node.childCount).any { index -> node.getChild(index)?.let(::contains) == true }
        return instrumentation.uiAutomation.rootInActiveWindow?.let(::contains) == true
    }

    @After fun releaseOwnedWindows() {
        scenario?.close()
        OverlayScreens.remove()
    }

    @Test fun coldLauncherUsesLargerScreenAndKeepsOneTask() {
        val larger = overlay("2400x1800/369")
        val default = manager.getDisplay(android.view.Display.DEFAULT_DISPLAY).mode
        assertTrue(2400L * 1800 > default.physicalWidth.toLong() * default.physicalHeight)
        val key = digest()
        assertNull("fixture must have no saved arrangement", runBlocking { DisplayArrangements.open(context).read(key) })
        val task = launch()
        until("cold Main never reached the larger display with focus and one task") { focusedMain(larger, task) }
        assertNull("initial default must not write an arrangement", runBlocking { DisplayArrangements.open(context).read(key) })
    }

    @Test fun savedSingleScreenChoicePreventsTheLargerDefaultAndIsUnchanged() {
        overlay("2460x1840/369")
        val usable = UsableSurfaces.usable(AndroidCapabilityObserver(context).observe())
        val default = usable.single { it.isDefault }
        val other = usable.single { !it.isDefault }
        val arrangement = Arrangement(mapOf(Label.One to DisplaySignature.of(default), Label.Two to DisplaySignature.of(other)),
            PhysicalLayout.Single(Label.One), ContentRoles(Label.One, Label.One))
        val key = digest()
        val store = runBlocking { DisplayArrangements.open(context) }
        val prior = runBlocking { store.read(key) }
        if (prior == null) {
            assertTrue(runBlocking { store.confirm(key, ArrangementCodec.encode(arrangement), null, 0, UUID.randomUUID()) }
                is DisplayArrangementResult.Recorded)
        } else {
            // Repeat only this exact owned fixture; never replace another stored choice to make the test run.
            assertEquals("fixture may not overwrite a different prior choice", ArrangementCodec.encode(arrangement), prior.encoded)
        }
        val saved = runBlocking { store.read(key) }
        val task = launch()
        until("remembered single-screen Main lost its working surface") { focusedMain(default.sessionId, task) }
        until("normal Library did not finish startup") { libraryReady() }
        assertTrue(focusedMain(default.sessionId, task))
        assertEquals(saved, runBlocking { store.read(key) })
    }

    @Test fun singleScreenStartupKeepsOneUsableMain() {
        OverlayScreens.remove()
        val task = launch()
        until("single-screen Main lost focus") { focusedMain(android.view.Display.DEFAULT_DISPLAY, task) }
        until("normal single-screen Library did not finish startup") { libraryReady() }
        assertEquals(1, manager.displays.size)
    }

    @Test fun returningLibraryPanelWaitsForTheLauncherIconBeforeRestoringBothRoles() {
        assumeTrue("Single-panel emulator fixture only", manager.displays.size == 1)
        val geometry = "832x624/208"
        assertTrue(OverlayScreens.isOverlay(manager.getDisplay(overlay(geometry))))
        val initial = UsableSurfaces.usable(AndroidCapabilityObserver(context).observe())
        val primary = initial.single { it.isDefault }.sessionId
        val labels = mapOf(
            Label.One to DisplaySignature.of(initial.single { it.isDefault }),
            Label.Two to DisplaySignature.of(initial.single { !it.isDefault }),
        )
        val saved = Arrangement(labels, PhysicalLayout.Vertical(Label.Two, Label.One),
            ContentRoles(gamesOn = Label.Two, libraryOn = Label.Two))
        val key = digest()
        val store = runBlocking { DisplayArrangements.open(context) }
        val receipt = runBlocking {
            val encoded = ArrangementCodec.encode(saved)
            val prior = store.read(key)
            if (prior == null) {
                assertTrue(store.confirm(key, encoded, null, 0, UUID.randomUUID()) is DisplayArrangementResult.Recorded)
            }
            checkNotNull(store.read(key)).also { assertEquals("Never replace another choice", encoded, it.encoded) }
        }

        OverlayScreens.remove()
        val task = launch()
        until("Library did not start on the only available display") { focusedMain(primary, task) && libraryReady() }
        val returned = overlay(geometry)
        assertEquals(key, digest())
        val screens = AndroidCapabilityObserver(context).observe()
        assertEquals(returned, setupLibraryDisplay(screens, primary, saved))
        assertTrue(manager.getDisplay(returned).flags and Display.FLAG_PRESENTATION != 0)
        // Secondary Home may take focus. A component-only return does not authorize launcher placement.
        shell("am start -W --display $primary -n ${context.packageName}/${MainActivity::class.java.name}")
        until("Library did not retain its fallback task") { focusedMain(primary, task) && libraryReady() }
        assertLocalAfterResolution(returned)
        assertTrue(focusedMain(primary, task))
        assertEquals(receipt, runBlocking { store.read(key) })

        val icon = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(icon, ActivityOptions.makeBasic().setLaunchDisplayId(primary).toBundle())
        until("Icon did not restore the saved Library and opposite deck with one Main task") {
            focusedMain(returned, task) && CompanionLaunches.screen(context, icon) == primary
        }
        assertEquals(receipt, runBlocking { store.read(key) })
    }

    /** Observe a fresh production read after both panels are live, without replacing Main's real composition. */
    private fun assertLocalAfterResolution(returned: Int) {
        val resolved = AtomicReference<CompanionSurface?>()
        lateinit var probe: ComposeView
        checkNotNull(scenario).onActivity { main ->
            probe = ComposeView(main).apply {
                setContent {
                    val surface = rememberCompanionSurface()
                    SideEffect { if (surface.resolved) resolved.set(surface) }
                }
            }
            main.addContentView(probe, ViewGroup.LayoutParams(1, 1))
        }
        try {
            until("The live pair never resolved") { resolved.get() != null }
            assertNull("Saved Library is unavailable to the deck", checkNotNull(resolved.get()).display)
            assertNull(CompanionLaunches.screen(context, Intent(context, MainActivity::class.java)))
            var occupied = false
            instrumentation.runOnMainSync {
                occupied = WindowInspector.getGlobalWindowViews().any {
                    it.display?.displayId == returned && it.isAttachedToWindow && it.isShown
                }
            }
            assertFalse("The deck occupied the saved Library", occupied)
        } finally {
            instrumentation.runOnMainSync {
                (probe.parent as? ViewGroup)?.removeView(probe)
                probe.disposeComposition()
            }
        }
    }

    @Test fun largerColdMainKeepsRestingSmallerDefaultWithoutInput() {
        val larger = overlay("2440x1820/369")
        assertNull(runBlocking { DisplayArrangements.open(context).read(digest()) })
        val task = launch()
        until("Main did not reach larger screen") { focusedMain(larger, task) }
        until("smaller default screen has no noninteractive resting window") {
            var resting = false
            instrumentation.runOnMainSync {
                resting = WindowInspector.getGlobalWindowViews().any { view ->
                    val flags = (view.layoutParams as? WindowManager.LayoutParams)?.flags ?: 0
                    view.display?.displayId == android.view.Display.DEFAULT_DISPLAY && view.visibility == View.VISIBLE &&
                        view.width > 0 && view.height > 0 &&
                        flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE == 0 &&
                        flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0
                }
            }
            resting
        }
        until("resting window must return input to Main after native attachment") { focusedMain(larger, task) }
    }

    @Test fun laterBackgroundDisplayArrivalCannotMoveOrForegroundMain() {
        OverlayScreens.remove()
        val task = launch()
        until("Main did not start on its sole screen") { focusedMain(android.view.Display.DEFAULT_DISPLAY, task) }
        until("normal Library did not finish startup") { libraryReady() }
        scenario!!.onActivity { it.startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)) }
        until("external Settings did not take input") {
            shell("dumpsys window displays").lineSequence().any {
                it.contains("mCurrentFocus=") && it.contains("com.android.settings/")
            } &&
                !focusedMain(android.view.Display.DEFAULT_DISPLAY, task)
        }
        overlay("2480x1860/369")
        var stillOnDefault = false
        var state = "no Main"
        instrumentation.runOnMainSync {
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            val mains = (monitor.getActivitiesInStage(Stage.RESUMED) + monitor.getActivitiesInStage(Stage.STARTED) +
                monitor.getActivitiesInStage(Stage.PAUSED) + monitor.getActivitiesInStage(Stage.STOPPED))
                .filterIsInstance<MainActivity>().distinct()
            state = mains.joinToString { "task=${it.taskId}, display=${it.display?.displayId}, focus=${it.hasWindowFocus()}" }
            stillOnDefault = mains.singleOrNull()?.let {
                    it.taskId == task && it.display?.displayId == android.view.Display.DEFAULT_DISPLAY && !it.hasWindowFocus()
                } == true
        }
        assertTrue("background topology stole Main or moved its task: $state", stillOnDefault)
        shell("am start --display 0 -n ${context.packageName}/${MainActivity::class.java.name}")
        until("explicit return did not retain the original Main surface") { focusedMain(android.view.Display.DEFAULT_DISPLAY, task) }
    }
}
