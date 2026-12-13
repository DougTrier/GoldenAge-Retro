/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.filter
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.Arrangement
import com.goldenageretro.hardware.DisplaySignature
import com.goldenageretro.hardware.Recognizer
import com.goldenageretro.hardware.TalkEffect
import com.goldenageretro.launcher.hardware.AndroidCapabilityObserver
import com.goldenageretro.persistence.DisplayArrangements
import com.goldenageretro.persistence.LibraryClear
import com.goldenageretro.persistence.LibraryFolder
import com.goldenageretro.persistence.LibraryFolderState
import com.goldenageretro.persistence.LibrarySubfolder
import com.goldenageretro.theme.ThemeResolver
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Lifecycle attack harness (IMPLEMENTATION-BASELINE-41; ATTACK-VECTOR-TESTS.md AV-03): each multi-step action is
 * interrupted at its open step by leaving the app, recreation (rotation) or a second screen leaving. Nothing may be
 * half-applied, completed on the user's behalf, or resumed on its own.
 */
@RunWith(AndroidJUnit4::class)
class LifecycleAttackTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    private fun text(id: Int) = context.getString(id)
    private fun shown(id: Int) = ui.onAllNodesWithText(text(id)).fetchSemanticsNodes().isNotEmpty()
    /**
     * The Settings tab, then [category]: since baseline 882 Settings opens on one category's tiles, so a tile of another
     * was never on screen and every tap on it waited out its 15 s (QA-01.08, 2026-11-06).
     */
    private fun openSettings(category: SettingsCategory882) {
        tap(text(R.string.settings))
        selectSettingsCategory(ui, category)
    }

    private fun tap(label: String) {
        // The shell draws first and fills its page when startup is ready (INV-23), so a control may come a moment later.
        ui.waitUntil(15_000) { ui.onAllNodesWithText(label).filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodesWithText(label).filter(hasClickAction()).onFirst().scrollIfNeeded().performTouchInput { down(center); up() }
        ui.waitForIdle()
    }

    /** A full page, as the shell gives Voice search; the voice screen scrolls inside its own panels. */
    private fun screen(content: @androidx.compose.runtime.Composable () -> Unit) {
        ui.activityRule.scenario.onActivity {
            it.setContent { androidx.activity.compose.BackHandler(true) {}; androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) { content() } }
        }
        ui.waitForIdle()
    }

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        ui.activityRule.scenario.onActivity { it.setContent { Column(Modifier.verticalScroll(rememberScrollState())) { content() } } }
        ui.waitForIdle()
    }

    /** Leaving the app by Home, Recents or screen off: stopped, then back. */
    private fun leaveAndReturn(whileAway: () -> Unit = {}) {
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        whileAway()
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        ui.waitForIdle()
    }

    /** Rotation: the activity is recreated with its saved state. */
    private fun recreate() {
        ui.activityRule.scenario.recreate()
        ui.waitForIdle()
    }

    private fun sendKey(action: Int, keyCode: Int) {
        val time = android.os.SystemClock.uptimeMillis()
        val source = if (android.view.KeyEvent.isGamepadButton(keyCode)) android.view.InputDevice.SOURCE_GAMEPAD else android.view.InputDevice.SOURCE_KEYBOARD
        val event = android.view.KeyEvent(time, time, action, keyCode, 0, 0, android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, source)
        check(instrumentation.uiAutomation.injectInputEvent(event, true)) { "key $keyCode was not injected" }
    }

    /** Tab walks every focusable control; a controller user reaches the control before pressing it. */
    private fun SemanticsNodeInteraction.focusLikeAController() {
        fun focused() = fetchSemanticsNode().config.getOrElse(SemanticsProperties.Focused) { false }
        repeat(80) {
            if (focused()) return
            sendKey(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_TAB)
            sendKey(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_TAB)
            ui.waitForIdle()
        }
        check(focused()) { "focus never reached the control" }
    }

    // --- Hold to clear --------------------------------------------------------------------------------------------

    @Test fun av03_aHoldInterruptedByLeavingTheAppNeverCompletes() {
        val now = AtomicLong(1_000_000); val confirmed = AtomicInteger()
        show { HoldToConfirm("Hold to clear", theme, clock = { now.get() }) { confirmed.incrementAndGet() } }
        ui.onNodeWithText("Hold to clear").focusLikeAController()
        // Sanity: the same key hold, uninterrupted, confirms. The interrupted one below must not.
        sendKey(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BUTTON_A)
        ui.mainClock.advanceTimeBy(96); now.addAndGet(2_000); ui.mainClock.advanceTimeBy(96)
        sendKey(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BUTTON_A)
        ui.mainClock.advanceTimeBy(96)
        assertEquals("an uninterrupted key hold confirms", 1, confirmed.get())
        confirmed.set(0)
        // The button is held when the app is left; the release happens elsewhere, so the app never sees it.
        sendKey(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BUTTON_A)
        ui.mainClock.advanceTimeBy(96); now.addAndGet(1_000)
        leaveAndReturn { now.addAndGet(5_000); ui.mainClock.advanceTimeBy(500) }
        ui.mainClock.advanceTimeBy(500)
        assertEquals("a hold interrupted by leaving never completes", 0, confirmed.get())
        sendKey(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BUTTON_A)
        ui.mainClock.advanceTimeBy(96)
        assertEquals("nor does the stale release", 0, confirmed.get())
        // A full new hold still works.
        val hold = ui.onNodeWithText("Hold to clear")
        hold.performTouchInput { down(center) }
        ui.mainClock.advanceTimeBy(96); now.addAndGet(2_000); ui.mainClock.advanceTimeBy(96)
        hold.performTouchInput { up() }
        assertEquals("a new hold after returning confirms once", 1, confirmed.get())
    }

    @Test fun av03_aHoldInterruptedByRotationNeverCompletes() {
        val now = AtomicLong(1_000_000); val confirmed = AtomicInteger()
        show { HoldToConfirm("Hold to clear", theme, clock = { now.get() }) { confirmed.incrementAndGet() } }
        ui.onNodeWithText("Hold to clear").performTouchInput { down(center) }
        ui.mainClock.advanceTimeBy(96); now.addAndGet(1_000)
        recreate()
        now.addAndGet(5_000); ui.mainClock.advanceTimeBy(500)
        assertEquals("a hold interrupted by rotation never completes", 0, confirmed.get())
    }

    // --- Clear, then Undo (real store, real shell) -----------------------------------------------------------------

    @Test fun av03_undoAfterAClearSurvivesRotationAndRunsOnce() {
        openSettings(SettingsCategory882.MAINTENANCE)
        tap(text(R.string.advanced))
        val hold = ui.onNodeWithText(text(R.string.clear_hold)).performScrollTo()
        hold.performTouchInput { down(center) }
        repeat(30) { ui.mainClock.advanceTimeBy(96) }
        Thread.sleep(2_200); ui.mainClock.advanceTimeBy(96)
        hold.performTouchInput { up() }
        ui.waitUntil(10_000) { shown(R.string.clear_undo) }
        recreate()
        ui.waitUntil(10_000) { shown(R.string.clear_undo) }
        assertTrue("Undo is still offered after rotation", shown(R.string.clear_undo))
        tap(text(R.string.clear_undo))
        ui.waitUntil(10_000) { !shown(R.string.clear_undo) }
        assertFalse("Undo ran once and is used up", runBlocking { LibraryClear.open(context).choices().undoAvailable() })
    }

    // --- Remove folder --------------------------------------------------------------------------------------------

    private class Folders : FolderChoices {
        val removed = AtomicInteger()
        override suspend fun folders() = if (removed.get() > 0) emptyList() else
            listOf(LibraryFolder("roms", "Roms", LibraryFolderState.Active, 0))
        override suspend fun subfolders(folderId: String) = listOf(LibrarySubfolder("n64", "N64", "Nintendo 64", true))
        override suspend fun setTicked(folderId: String, subfolderId: String, ticked: Boolean) = true
        override suspend fun selectAll(folderId: String) = true
        override suspend fun remove(folderId: String): Boolean { removed.incrementAndGet(); return true }
    }

    @Test fun av03_anOpenRemoveConfirmationIsNeverActedOnByLeavingOrRotation() {
        val folders = Folders()
        show { androidx.compose.foundation.layout.Column { LibraryFoldersPanel(theme, folders, false) {} } }
        val menu = hasContentDescription(context.getString(R.string.folder_more_description, "Roms"))
        ui.waitUntil(5_000) { ui.onAllNodes(menu).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(menu).scrollIfNeeded().performTouchInput { down(center); up() }
        ui.waitForIdle()
        assertTrue(shown(R.string.remove_folder_confirm))
        leaveAndReturn()
        assertEquals("leaving removed nothing", 0, folders.removed.get())
        assertTrue("the confirmation still waits for an answer", shown(R.string.remove_folder_confirm))
        recreate()
        assertEquals("rotation removed nothing", 0, folders.removed.get())
    }

    // --- Arrange your screens ---------------------------------------------------------------------------------------

    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
    }

    @After fun removeOverlay() {
        runCatching { ui.activityRule.scenario.onActivity { it.setContent {} }; ui.waitForIdle() }
        OverlayScreens.remove()
    }

    private fun twoScreens(): String {
        shell("settings put global overlay_display_devices 1280x720/213")
        val observer = AndroidCapabilityObserver(context)
        var observed = observer.observe()
        repeat(50) { if (observed.displays.size < 2) { Thread.sleep(100); observed = observer.observe() } }
        return DisplayArrangements.configurationDigest(Arrangement.configurationKey(observed.displays.map { DisplaySignature.of(it) }))
    }

    private fun storedRevision(screens: String): Long = runBlocking { DisplayArrangements.open(context).read(screens)?.revision ?: 0L }

    private fun openPreview(): Pair<String, Long> {
        openSettings(SettingsCategory882.DEVICE)
        tap(text(R.string.arrange_title))
        // Attach after leaving Settings. Android's overlay can take focus from the selector while its
        // secondary launcher starts. The setup page explicitly recounts displays on Try again.
        val screens = twoScreens()
        val before = storedRevision(screens)
        if (!shown(R.string.arrange_look)) tap(text(R.string.arrange_try_again))
        ui.waitUntil(10_000) { shown(R.string.arrange_look) }
        tap(text(R.string.arrange_two_top))
        tap(text(R.string.arrange_keep))
        ui.waitUntil(5_000) { shown(R.string.arrange_keep_question) }
        return screens to before
    }

    @Test fun av03_aPreviewInterruptedByLeavingOrRotationIsNeverKept() {
        val (screens, before) = openPreview()
        leaveAndReturn()
        assertEquals("leaving kept nothing", before, storedRevision(screens))
        // Still previewing with its own countdown, or restarted: never a layout silently kept.
        assertTrue("after leaving: the preview or a restarted question", shown(R.string.arrange_keep_question) || shown(R.string.arrange_look) ||
            shown(R.string.arrange_restored))
        recreate()
        assertEquals("rotation kept nothing", before, storedRevision(screens))
        assertFalse("no preview claims to be kept after rotation", shown(R.string.arrange_kept))
    }

    @Test fun av03_aPreviewWhoseSecondScreenLeavesIsNeverKept() {
        val (screens, before) = openPreview()
        shell("settings delete global overlay_display_devices")
        val observer = AndroidCapabilityObserver(context)
        repeat(50) { if (observer.observe().displays.size > 1) Thread.sleep(100) }
        ui.waitForIdle()
        assertEquals("nothing stored when the second screen left", before, storedRevision(screens))
        ui.waitUntil(5_000) { shown(R.string.arrange_unavailable) }
        assertFalse("Keep is no longer offered for a layout whose screen is gone", shown(R.string.arrange_keep_question))
        assertTrue("the page says the second screen is gone", shown(R.string.arrange_unavailable))
    }

    /** Visible windows of this app on [displayId]; one left on a screen that has gone is a leak. */
    private fun windowsOn(displayId: Int): Int = ui.runOnUiThread {
        android.view.inspector.WindowInspector.getGlobalWindowViews().count {
            it.visibility == android.view.View.VISIBLE && it.display?.displayId == displayId
        }
    }

    private fun secondScreen(): Int = context.getSystemService(android.hardware.display.DisplayManager::class.java).displays
        .single { it.displayId != android.view.Display.DEFAULT_DISPLAY }.displayId

    /**
     * AV-03 and T22 (DISPLAY-TEST-MAPPING.md, IMPLEMENTATION-BASELINE-543): a second screen attached and detached three
     * times while it shows its number. Others have shipped a crash on the third detach of an external screen; here each
     * loss takes the number's window with it and the page says the screen is gone, each return is counted again only on
     * Try again, the page stays usable on the main screen throughout, and nothing is stored.
     */
    @Test fun av03_aSecondScreenComingAndGoingThreeTimesLeavesTheSetupUsableAndStoresNothing() {
        val screens = twoScreens()
        val before = storedRevision(screens)
        show { ScreenSetupPanel(theme) }
        ui.waitUntil(10_000) { shown(R.string.arrange_look) }
        var second = secondScreen()
        val first = second
        ui.waitUntil(10_000) { windowsOn(first) > 0 }
        repeat(3) { index ->
            val cycle = "cycle ${index + 1}"
            val gone = second
            OverlayScreens.remove()
            ui.waitUntil(10_000) { shown(R.string.arrange_unavailable) }
            assertFalse("$cycle: no number is offered for a screen that has gone", shown(R.string.arrange_look))
            ui.waitUntil(10_000) { windowsOn(gone) == 0 }
            twoScreens()
            second = secondScreen()
            val back = second
            tap(text(R.string.arrange_try_again))
            ui.waitUntil(10_000) { shown(R.string.arrange_look) }
            ui.waitUntil(10_000) { windowsOn(back) > 0 }
        }
        val last = second
        OverlayScreens.remove()
        ui.waitUntil(10_000) { shown(R.string.arrange_unavailable) }
        ui.waitUntil(10_000) { windowsOn(last) == 0 }
        assertEquals("screens coming and going store nothing", before, storedRevision(screens))
        ui.runOnIdle { assertFalse("the page is still running", ui.activity.isFinishing || ui.activity.isDestroyed) }
    }

    // --- Voice search ---------------------------------------------------------------------------------------------

    @Test fun av03_rotationWhileListeningClosesTheMicrophone() {
        val now = AtomicLong(1_000)
        val effects = Collections.synchronizedList(mutableListOf<TalkEffect>())
        screen { VoiceScreen(theme, clock = { now.get() }, permittedCheck = { true }, recognizerCheck = { Recognizer.OnDevice }, inputCheck = { com.goldenageretro.hardware.VoiceInput.Available },
            effects = { effects += it }) }
        ui.onNodeWithText(text(R.string.voice_hold)).performTouchInput { down(center) }
        ui.waitUntil(5_000) { shown(R.string.voice_listening) }
        recreate()
        assertEquals("the open talk is cancelled by rotation", listOf(TalkEffect.Start(1, true), TalkEffect.Cancel(1)), effects.toList())
    }

    // --- Foundation shell -----------------------------------------------------------------------------------------

    @Test fun av03_rotationKeepsThePageAndIsNotADeparture() {
        val exits = AtomicInteger()
        openSettings(SettingsCategory882.DEVICE)
        assertTrue(shown(R.string.tile_arrange_line))
        recreate()
        assertTrue("Settings is still shown after rotation", shown(R.string.tile_arrange_line))
        // The recreated shell fences only a real departure: counted in a fresh shell, rotation adds none.
        ui.activityRule.scenario.onActivity { it.setContent { FoundationShell(theme, onLibraryExit = { exits.incrementAndGet() }) { false } } }
        ui.waitForIdle()
        recreate()
        assertEquals("rotation on the Library is not a departure", 0, exits.get())
    }
}
