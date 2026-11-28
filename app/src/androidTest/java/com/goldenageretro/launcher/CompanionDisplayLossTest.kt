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
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.view.Display
import android.view.View
import android.view.inspector.WindowInspector
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.goldenageretro.launcher.launch.startOnDisplay
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): T71 (INV-71).
/**
 * T68 "Unplug during setup/launch", the companion's side (DISPLAY-TEST-MAPPING.md, IMPLEMENTATION-BASELINE-559; INV-68,
 * INV-22): a screen leaves inside one of the two starts the companion makes with a screen named. The real
 * [CompanionGameDetails], companion window and return run over this test's own arrangement store (GenreEditorFixture's
 * context, so no saved choice of the app's decides anything); only Android's start is the test's, through the
 * null-by-default `send` hook: each start is recorded with the screen it names and handed to Android unchanged. The
 * starts are this app's own windows, never an emulator. The overlay is unplugged inside the start and the test waits
 * until Android itself refuses starts on it (ActivityManager.isActivityStartAllowedOnDisplay, which runs the same
 * "display not found" check as the start), so Android's refusal, not a race, is what the product meets.
 *
 * Opening: the companion's own screen leaving gives the same details on the Library's screen, the one that remains, from
 * one start that is never resent (the companion refuses any other screen, so a screen-less resend would only flash an
 * empty window over the Library). Returning: the Library's own screen (a larger dock) leaving as the details close sends
 * the return once more with no screen, and the Library is in front on the screen that remains. Either refusal while the
 * named screen is still there is sent once only.
 */
@RunWith(AndroidJUnit4::class)
class CompanionDisplayLossTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val displays get() = context.getSystemService(DisplayManager::class.java)
    private var fixture: GenreEditorFixture? = null
    private val showing = mutableStateOf(true)

    /** One start at Android: the window it starts, the screen it named, and Android's answer. */
    private data class Attempt(val activity: String?, val display: Int?, val accepted: Boolean, val refusal: String?)
    private val attempts = Collections.synchronizedList(mutableListOf<Attempt>())
    private val companionsCreated = Collections.synchronizedList(mutableListOf<Int?>())
    private val created = ActivityLifecycleCallback { activity, stage ->
        if (activity is CompanionActivity && stage == Stage.CREATED) companionsCreated += activity.display?.displayId
    }

    @After fun dispose() {
        ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(created)
        ui.runOnUiThread { ui.activity.setContent { } }
        ui.waitForIdle()
        OverlayScreens.remove()
        shell("am start --display ${Display.DEFAULT_DISPLAY} -n ${context.packageName}/${MainActivity::class.java.name}")
        fixture?.close()
    }

    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
    }

    /** Android's activities on [display], top to bottom, as `dumpsys activity activities` lists them. */
    private fun section(display: Int): String = ActivityDump.section(shell("dumpsys activity activities"), display)

    /** The overlay second screen at [size], once Android's own Home on it has started (as LaunchDisplayLossTest). */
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
     * Unplugs the overlay screen [gone] and waits until Android refuses a start on it: first Display Manager drops it,
     * then the activity manager's own placement check says no. Never Instrumentation's idle wait: this runs on the main
     * thread, inside the start.
     */
    private fun unplug(gone: Int) {
        shell("settings delete global overlay_display_devices")
        val probe = Intent(context, MainActivity::class.java)
        val manager = context.getSystemService(ActivityManager::class.java)
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (displays.getDisplay(gone) != null || manager.isActivityStartAllowedOnDisplay(context, gone, probe)) {
            check(SystemClock.elapsedRealtime() < deadline) { "Environment: Android still placed starts on screen $gone after 10 s" }
            SystemClock.sleep(50)
        }
    }

    /** Android's own answer for [request] on [display], started from [from] exactly as the product would. */
    private fun hand(from: Activity, request: Intent, display: Int?) {
        try {
            startOnDisplay(from, request, display)
            attempts += Attempt(request.component?.className, display, accepted = true, refusal = null)
        } catch (refused: RuntimeException) {
            attempts += Attempt(request.component?.className, display, accepted = false, refusal = refused.toString())
            throw refused
        }
    }

    private fun opens() = attempts.filter { it.activity == CompanionActivity::class.java.name }
    private fun returns() = attempts.filter { it.activity == MainActivity::class.java.name }

    private fun dialogDisplays(): Set<Int> = WindowInspector.getGlobalWindowViews()
        .filter { it.visibility == View.VISIBLE && containsDialog(it) }
        .mapNotNull { it.display?.displayId }.toSet()

    private fun containsDialog(view: View): Boolean = view.javaClass.simpleName == "DialogLayout" ||
        view is android.view.ViewGroup && (0 until view.childCount).any { containsDialog(view.getChildAt(it)) }

    /** The real companion details over this test's own store; [send] is the test's stand-in for Android's start. */
    private fun show(send: (Intent, Int?) -> Unit): String {
        val owned = GenreEditorFixture(gameCount = 1).also { fixture = it }
        val title = owned.games[0].title!!
        ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(created)
        ui.runOnUiThread { ui.activity.setContent {
            CompositionLocalProvider(LocalContext provides owned.context) {
                if (showing.value) CompanionGameDetails(send) {
                    CompanionDialog(onDismissRequest = { showing.value = false }) {
                        BasicText(title)
                        BasicText(CLOSE, Modifier.clickable { showing.value = false })
                    }
                }
            }
        } }
        return title
    }

    /** The details on [display] alone, with input. */
    private fun detailsOn(display: Int) {
        ui.waitUntil(30_000) { dialogDisplays() == setOf(display) }
        ui.waitUntil(15_000) { WindowInspector.getGlobalWindowViews().any {
            it.visibility == View.VISIBLE && containsDialog(it) && it.display?.displayId == display && it.hasWindowFocus()
        } }
    }

    /** The companion's own screen leaves inside the start that opens it: the same details on the screen that remains. */
    @Test fun theCompanionsScreenLeavingAsItOpensShowsTheDetailsOnTheScreenThatRemains() {
        val other = addScreen(SMALLER)
        val main = libraryOn(Display.DEFAULT_DISPLAY)
        val unplugged = AtomicBoolean(false)
        val title = show { request, display ->
            if (unplugged.compareAndSet(false, true)) unplug(other)
            hand(main, request, display)
        }
        detailsOn(Display.DEFAULT_DISPLAY)
        val seen = attempts.toList()
        assertTrue("prerequisite: the screen left inside the start", unplugged.get())
        assertEquals("prerequisite: the start named the companion's screen, the one that left: $seen", other, seen.firstOrNull()?.display)
        assertTrue("prerequisite: Android refused the start on the screen that left: $seen",
            seen.first().refusal?.startsWith(SecurityException::class.java.name) == true)
        assertEquals("one start, never resent with no screen named: $seen", 1, seen.size)
        assertNull("the screen has gone", displays.getDisplay(other))
        ui.runOnIdle { assertTrue("no companion window was ever created: $companionsCreated", companionsCreated.isEmpty()) }
        assertEquals("the same game's details, on the screen that remains", 1,
            ui.onAllNodes(hasText(title) and hasAnyAncestor(isDialog())).fetchSemanticsNodes().size)
        assertTrue("the Library stays on the screen that remains, with the details over it",
            ui.activity.display?.displayId == Display.DEFAULT_DISPLAY)
    }

    /** A refusal of the opening start while the companion's screen is still there: sent once, the details stay local. */
    @Test fun aRefusedOpenWhileTheCompanionsScreenIsThereIsNeverSentAgain() {
        val other = addScreen(SMALLER)
        libraryOn(Display.DEFAULT_DISPLAY)
        show { request, display ->
            attempts += Attempt(request.component?.className, display, accepted = false, refusal = "test-owned")
            throw SecurityException("test-owned refusal; the companion's screen is still there")
        }
        detailsOn(Display.DEFAULT_DISPLAY)
        val seen = attempts.toList()
        assertEquals("prerequisite: the start named the companion's screen: $seen", other, seen.firstOrNull()?.display)
        assertNotNull("the companion's screen is still there", displays.getDisplay(other))
        assertEquals("sent once, never again: $seen", 1, seen.size)
        ui.runOnIdle { assertTrue("no companion window was created: $companionsCreated", companionsCreated.isEmpty()) }
    }

    /**
     * The Library on a larger second screen (a dock) and its details on the built-in one; the dock leaves inside the start
     * that returns to the Library as the details close. Android refuses the return there; it goes once more with no
     * screen named and the Library is in front, with input, on the screen that remains.
     */
    @Test fun theLibrarysScreenLeavingAsTheDetailsCloseReturnsToTheLibraryOnTheScreenThatRemains() {
        val dock = addScreen(LARGER)
        val main = libraryOn(dock)
        val unplugged = AtomicBoolean(false)
        show { request, display ->
            if (request.component?.className == MainActivity::class.java.name && unplugged.compareAndSet(false, true)) unplug(dock)
            hand(main, request, display)
        }
        detailsOn(Display.DEFAULT_DISPLAY)
        assertEquals("prerequisite: the details opened on the built-in screen: $attempts",
            listOf(Display.DEFAULT_DISPLAY), opens().filter { it.accepted }.map { it.display })
        ui.onNode(hasText(CLOSE) and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(30_000) { returns().isNotEmpty() }
        // The return and any resend are one call on the main thread; let it finish before reading what was sent.
        instrumentation.runOnMainSync { }
        val back = returns()
        assertTrue("prerequisite: the dock left inside the return", unplugged.get())
        assertEquals("prerequisite: the return first named the Library's screen, the one that left: $back", dock, back.firstOrNull()?.display)
        assertTrue("prerequisite: Android refused the return on the screen that left: $back",
            back.first().refusal?.startsWith(SecurityException::class.java.name) == true)
        assertEquals("sent once more, with no screen named, and only once: $back", listOf(dock, null), back.map { it.display })
        assertEquals("Android accepted exactly one return: $back", 1, back.count { it.accepted })
        assertNull("the dock has gone", displays.getDisplay(dock))
        ui.waitUntil(15_000) {
            ui.activity.display?.displayId == Display.DEFAULT_DISPLAY && ui.activity.window.decorView.hasWindowFocus()
        }
        ui.waitUntil(15_000) {
            ActivityDump.resumed(section(Display.DEFAULT_DISPLAY), "${Regex.escape(context.packageName)}/")
        }
        ui.waitUntil(15_000) { dialogDisplays().isEmpty() }
    }

    /** A refusal of the return while the Library's screen is still there: sent once, never again. */
    @Test fun aRefusedReturnWhileTheLibrarysScreenIsThereIsNeverSentAgain() {
        val dock = addScreen(LARGER)
        val main = libraryOn(dock)
        show { request, display ->
            if (request.component?.className == MainActivity::class.java.name) {
                attempts += Attempt(request.component?.className, display, accepted = false, refusal = "test-owned")
                throw SecurityException("test-owned refusal; the Library's screen is still there")
            }
            hand(main, request, display)
        }
        detailsOn(Display.DEFAULT_DISPLAY)
        ui.onNode(hasText(CLOSE) and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(15_000) { returns().isNotEmpty() }
        instrumentation.runOnMainSync { }
        val back = returns()
        assertEquals("prerequisite: the return named the Library's screen: $back", dock, back.firstOrNull()?.display)
        assertNotNull("the Library's screen is still there", displays.getDisplay(dock))
        assertEquals("sent once, never again: $back", 1, back.size)
    }

    private companion object {
        // Larger than the built-in screen, as LaunchDisplayLossTest's dock case; and the usual companion.
        const val LARGER = "2400x1800/369"
        const val SMALLER = "1280x720/213"
        // Test-owned control text inside the test's own details.
        const val CLOSE = "Close these details"
    }
}
