/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.Manifest
import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.inspector.WindowInspector
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.app.ActivityOptionsCompat
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyChild
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot

import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.filter
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.platform.testTag
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.Arrangement
import com.goldenageretro.hardware.ArrangementCodec
import com.goldenageretro.hardware.DisplaySignature
import com.goldenageretro.hardware.Label
import com.goldenageretro.hardware.PhysicalLayout
import com.goldenageretro.hardware.Recognizer
import com.goldenageretro.hardware.TalkEffect
import com.goldenageretro.hardware.TalkSession
import com.goldenageretro.launcher.hardware.AndroidCapabilityObserver
import com.goldenageretro.persistence.DisplayArrangements
import com.goldenageretro.persistence.LibraryClearResult
import com.goldenageretro.persistence.LibraryFolder
import com.goldenageretro.persistence.LibraryFolderState
import com.goldenageretro.persistence.LibrarySubfolder
import com.goldenageretro.theme.ThemeResolver
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val SETUP_RETIRE_TIMEOUT_MS = 5_000L
private const val SETUP_IDLE_QUIET_MS = 100L
private const val TRANSITION_TRACKS_API = 37
private const val TRANSITION_TRACK_ENTRY_LINES = 2

/**
 * Attack harnesses (IMPLEMENTATION-BASELINE-40; ATTACK-VECTOR-TESTS.md). Doug: "if it is possible to do in the app then
 * it should be tested upto and including holding physical buttons down while clicking screen buttons".
 */
@OptIn(ExperimentalTestApi::class)
// T-case coverage (baseline 649): IA-03.
@RunWith(AndroidJUnit4::class)
class AttackInputTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    init {
        // Before the rule launches the activity, so FrontWindow knows its whole focus history (baseline 555).
        FrontWindow.watch()
    }

    /** AV-01: the three orderings of a physical key held across a tap. */
    private enum class Chord { KeyAroundTap, TouchAroundKey, KeyReleasedFirst }
    // Space is what a standard controller key map makes of Y (Generic.kcm); the emulator's virtual map makes Y Back instead.
    private val keys = listOf(Key.ButtonA, Key.ButtonB, Key.ButtonX, Key.ButtonY, Key.ButtonL1, Key.DirectionCenter, Key.Back, Key.Enter, Key.Spacebar)

    /**
     * The keys Android turns into Back on this device (its key map's fallback: B, and on some maps Y), measured on an empty
     * screen before a test builds its own. Back is an intended action of its own, so a Back-like key held across a tap may
     * yield the tap's action or nothing, never a third thing; other keys must leave exactly the tap's action.
     */
    private val backLike: Set<Key> by lazy {
        ui.activityRule.scenario.onActivity { it.setContent {} }
        ui.waitForIdle()
        keys.filter { key ->
            var backs = 0
            val callback = object : androidx.activity.OnBackPressedCallback(true) { override fun handleOnBackPressed() { backs++ } }
            ui.runOnUiThread { ui.activity.onBackPressedDispatcher.addCallback(callback) }
            sendKey(android.view.KeyEvent.ACTION_DOWN, key.nativeKeyCode); sendKey(android.view.KeyEvent.ACTION_UP, key.nativeKeyCode)
            ui.waitForIdle()
            ui.runOnUiThread { callback.remove() }
            backs > 0
        }.toSet()
    }

    private fun Key.backLike() = this in backLike

    /**
     * AV-01 chord. Keys and touches enter through Android's input pipeline, as hardware does: a button press leaves touch
     * mode and goes to whatever holds focus at that moment, a touch returns to touch mode, even when the pressed control
     * has just been replaced by another.
     */
    private fun SemanticsNodeInteraction.chord(key: Key, chord: Chord) {
        focusLikeAController()
        // Real hands leave the screen time to redraw between events: 100 ms of frames after each one.
        fun gap() { ui.waitForIdle(); ui.mainClock.advanceTimeBy(100) }
        val (x, y) = onScreen()
        fun keyDown() = sendKey(android.view.KeyEvent.ACTION_DOWN, key.nativeKeyCode)
        fun keyUp() = sendKey(android.view.KeyEvent.ACTION_UP, key.nativeKeyCode)
        fun touchDown() = sendTouch(android.view.MotionEvent.ACTION_DOWN, x, y)
        fun touchUp() = sendTouch(android.view.MotionEvent.ACTION_UP, x, y)
        when (chord) {
            Chord.KeyAroundTap -> { keyDown(); gap(); touchDown(); gap(); touchUp(); gap(); keyUp() }
            Chord.TouchAroundKey -> { touchDown(); gap(); keyDown(); gap(); touchUp(); gap(); keyUp() }
            Chord.KeyReleasedFirst -> { keyDown(); gap(); touchDown(); gap(); keyUp(); gap(); touchUp() }
        }
        gap()
    }

    private val automation = InstrumentationRegistry.getInstrumentation().uiAutomation

    /** The header tab marked selected now, by its text; empty when none is. */
    private fun selectedTab(): String = ui.onAllNodes(androidx.compose.ui.test.isSelected()).fetchSemanticsNodes()
        .joinToString { node -> node.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() }
            .joinToString(" ") }

    /** A controller user moves focus onto this control before pressing, which also leaves touch mode. */
    private fun SemanticsNodeInteraction.focusLikeAController() {
        fun focused() = fetchSemanticsNode().config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Focused) { false }
        // A user first touches or presses on the screen they are using, which makes it the focused display. Adding the
        // emulator's second screen can hand display focus to it (API 37), and then no key reaches this window. Only then
        // does the harness do what the user would: one touch on the page's left edge, then the key again.
        fun claimScreen() {
            val origin = IntArray(2); var height = 0; var width = 0
            ui.runOnUiThread { ui.activity.window.decorView.let { it.getLocationOnScreen(origin); height = it.height; width = it.width } }
            // A spot on the page's edge that no control covers (October 14, API 37: the left edge at half height was
            // "Use one screen" on Arrange your screens, and this touch chose one screen in the middle of the test).
            // The right edge first, from half height down then up: the emulator draws its overlay screen as a window
            // over the main screen's top left, and a touch there would hand display focus to the other screen.
            val controls = ui.onAllNodes(hasClickAction() or hasSetTextAction()).fetchSemanticsNodes().map {
                android.graphics.RectF(it.positionOnScreen.x, it.positionOnScreen.y,
                    it.positionOnScreen.x + it.size.width, it.positionOnScreen.y + it.size.height)
            }
            val heights = (10..19).map { height * it / 20f } + (9 downTo 1).map { height * it / 20f }
            val spot = listOf(width - 3f, 2f).flatMap { x -> heights.map { y -> x to y } }
                .map { (x, y) -> origin[0] + x to origin[1] + y }
                .firstOrNull { (x, y) -> controls.none { it.contains(x, y) } }
                ?: throw AssertionError("no spot on the page's edges is free of controls to take display focus back")
            // Unguarded by FrontWindow: this touch is how the user takes display focus back from the other screen.
            injectTouch(android.view.MotionEvent.ACTION_DOWN, spot.first, spot.second)
            injectTouch(android.view.MotionEvent.ACTION_UP, spot.first, spot.second)
            ui.waitForIdle()
        }
        fun deliver(action: Int, code: Int) {
            val time = android.os.SystemClock.uptimeMillis()
            val event = android.view.KeyEvent(time, time, action, code, 0, 0, android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0,
                android.view.InputDevice.SOURCE_KEYBOARD)
            if (automation.injectInputEvent(event, true)) return
            claimScreen()
            sendKey(action, code)
        }
        fun press(code: Int) { deliver(android.view.KeyEvent.ACTION_DOWN, code); deliver(android.view.KeyEvent.ACTION_UP, code); ui.waitForIdle() }
        if (focused()) return
        // Tab walks every focusable control in order, including ones side by side in a row.
        repeat(80) {
            press(android.view.KeyEvent.KEYCODE_TAB)
            if (focused()) return
        }
        val windows = shell("dumpsys window").lines().filter { "mTopFocusedDisplayId" in it || "mCurrentFocus" in it || "mFocusedApp" in it }
        throw AssertionError("focus never reached the control; ${windows.joinToString(" | ") { it.trim() }}")
    }

    /** The node's center in screen pixels, where a finger would land. */
    private fun SemanticsNodeInteraction.onScreen(): Pair<Float, Float> {
        val center = fetchSemanticsNode().boundsInWindow.center
        val origin = IntArray(2)
        ui.runOnUiThread { ui.activity.window.decorView.getLocationOnScreen(origin) }
        return (origin[0] + center.x) to (origin[1] + center.y)
    }

    /**
     * A physical button event, injected as the controller or keyboard driver would deliver it. A new press first proves
     * the activity in front (baseline 555); a repeat or a release never waits, so nothing held is left down.
     */
    private fun sendKey(action: Int, keyCode: Int, repeats: Int = 0) {
        if (action == android.view.KeyEvent.ACTION_DOWN && repeats == 0) FrontWindow.require(ui.activity, "key $keyCode")
        val time = android.os.SystemClock.uptimeMillis()
        val source = if (android.view.KeyEvent.isGamepadButton(keyCode)) android.view.InputDevice.SOURCE_GAMEPAD else android.view.InputDevice.SOURCE_KEYBOARD
        val event = android.view.KeyEvent(time, time, action, keyCode, repeats, 0, android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, source)
        check(automation.injectInputEvent(event, true)) { "key $keyCode was not injected" }
    }

    private var touchDownTime = 0L

    /**
     * A finger on the touchscreen at screen pixels ([x], [y]). A finger going down first proves the activity in front
     * (baseline 555); a gesture under way is always finished.
     */
    private fun sendTouch(action: Int, x: Float, y: Float) {
        if (action == android.view.MotionEvent.ACTION_DOWN) FrontWindow.require(ui.activity, "a touch at $x,$y")
        injectTouch(action, x, y)
    }

    private fun injectTouch(action: Int, x: Float, y: Float) {
        val now = android.os.SystemClock.uptimeMillis()
        if (action == android.view.MotionEvent.ACTION_DOWN) touchDownTime = now
        val event = android.view.MotionEvent.obtain(touchDownTime, now, action, x, y, 0).apply { source = android.view.InputDevice.SOURCE_TOUCHSCREEN }
        check(automation.injectInputEvent(event, true)) { "touch was not injected" }
        event.recycle()
    }

    /**
     * A physical button kept down: Android repeats its key-down with a rising repeat count and sends no key-up until the
     * button is let go. [between] runs before each repeat, for moving an injected clock.
     */
    private fun heldWithRepeats(keyCode: Int, repeats: Int, between: () -> Unit) {
        fun send(action: Int, count: Int) = sendKey(action, keyCode, count)
        send(android.view.KeyEvent.ACTION_DOWN, 0)
        repeat(repeats) { index -> ui.mainClock.advanceTimeBy(96); between(); send(android.view.KeyEvent.ACTION_DOWN, index + 1) }
        ui.mainClock.advanceTimeBy(96)
        send(android.view.KeyEvent.ACTION_UP, 0)
        ui.mainClock.advanceTimeBy(96)
    }

    /** AV-02: a replayable burst; gaps are drawn from [seed] so a failure repeats exactly. */
    private fun mash(seed: Int, count: Int, press: (Int) -> Unit) {
        val random = Random(seed)
        repeat(count) { index -> press(index); ui.mainClock.advanceTimeBy(8L + random.nextLong(113)) }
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
        ui.activityRule.scenario.onActivity {
            it.setContent {
                // In the app every panel sits in the shell, whose Back returns to the Library; here Back stays on the panel.
                androidx.activity.compose.BackHandler(true) {}
                // These tests inject screen coordinates. Match the shell so system bars cannot take a chord's tap.
                Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState())) {
                    content()
                }
            }
        }
        ui.waitForIdle()
    }

    // --- Hold to clear --------------------------------------------------------------------------------------------

    @Test fun av01AndAv02_heldKeysAndMashingNeverConfirmHoldToClear_butARealHoldDoesOnce() {
        val now = AtomicLong(1_000_000); val confirmed = AtomicInteger()
        show { HoldToConfirm("Hold to clear", theme, clock = { now.get() }) { confirmed.incrementAndGet() } }
        val button = ui.onNodeWithText("Hold to clear")
        button.performSemanticsAction(SemanticsActions.RequestFocus)
        for (key in keys) for (chord in Chord.entries) { button.chord(key, chord); now.addAndGet(40) }
        assertEquals("a held key never turns a tap into a confirmation", 0, confirmed.get())
        mash(seed = 40, count = 20) { button.performTouchInput { down(center); up() }; now.addAndGet(90) }
        assertEquals("twenty fast taps never add up to a hold", 0, confirmed.get())
        button.performTouchInput { down(center) }
        ui.mainClock.advanceTimeBy(96); now.addAndGet(2_000); ui.mainClock.advanceTimeBy(96)
        button.performTouchInput { up() }
        assertEquals("a genuine hold still works after the attack", 1, confirmed.get())
        // A physical button kept down auto-repeats its key-down; one hold confirms once until the button is let go.
        button.performSemanticsAction(SemanticsActions.RequestFocus)
        heldWithRepeats(android.view.KeyEvent.KEYCODE_BUTTON_A, 12) { now.addAndGet(500) }
        assertEquals("a held, repeating button confirms once per hold", 2, confirmed.get())
    }

    // --- The shared action control -------------------------------------------------------------------------------

    /**
     * Every screen button is this control, and a toggle such as Swap cannot tell one activation from three, so the
     * counts are observed directly: a key alone activates at most once, and a key held across a tap adds nothing to it.
     */
    @Test fun av01_theActionControlActsAtMostOncePerKeyAndOncePerChord() {
        assertTrue("Back itself is Back", Key.Back in backLike)
        val count = AtomicInteger()
        show { Action("Count", theme) { count.incrementAndGet() } }
        val action = ui.onNodeWithText("Count")
        for (key in keys) {
            action.focusLikeAController()
            val before = count.get()
            sendKey(android.view.KeyEvent.ACTION_DOWN, key.nativeKeyCode); ui.waitForIdle()
            sendKey(android.view.KeyEvent.ACTION_UP, key.nativeKeyCode); ui.waitForIdle()
            assertTrue("$key alone activated ${count.get() - before} times", count.get() - before in 0..1)
        }
        for (key in keys) for (chord in Chord.entries) {
            val before = count.get()
            action.chord(key, chord)
            ui.waitForIdle()
            assertEquals("$key $chord: one tap, one activation", 1, count.get() - before)
        }
    }

    /** The checklist row is its own control (a toggle, not an action): the same counts hold for it. */
    @Test fun av01_theChecklistRowTogglesAtMostOncePerKeyAndOncePerChord() {
        val count = AtomicInteger()
        val ticked = androidx.compose.runtime.mutableStateOf(false)
        show { Check("Row", null, ticked.value, theme) { ticked.value = it; count.incrementAndGet() } }
        val row = ui.onNodeWithText("Row")
        for (key in keys) {
            row.focusLikeAController()
            val before = count.get()
            sendKey(android.view.KeyEvent.ACTION_DOWN, key.nativeKeyCode); ui.waitForIdle()
            sendKey(android.view.KeyEvent.ACTION_UP, key.nativeKeyCode); ui.waitForIdle()
            assertTrue("$key alone toggled ${count.get() - before} times", count.get() - before in 0..1)
        }
        for (key in keys) for (chord in Chord.entries) {
            val before = count.get()
            row.chord(key, chord)
            ui.waitForIdle()
            assertEquals("$key $chord: one tap, one toggle", 1, count.get() - before)
        }
    }

    // --- Scanning -------------------------------------------------------------------------------------------------

    /**
     * Scan, Continue, Start fresh and Try again are the shared action control (one activation per chord, above); what
     * stops a burst of them starting several scans is the session's own guard. Mashed from one thread, as button
     * callbacks arrive, twenty starts run one scan. This emulator's app has no granted folder, so the scan ends quickly
     * with its real "no folders" result.
     */
    @Test fun av02_mashingScanStartsOneScan() {
        ui.waitUntil(10_000) { !ScanSession.running.value }
        val before = ScanSession.finished.value?.sequence ?: 0L
        val acceptedBefore = ScanSession.accepted.get()
        ui.runOnUiThread { repeat(20) { ScanSession.start(context, fresh = it % 2 == 1) } }
        ui.waitUntil(30_000) { !ScanSession.running.value && (ScanSession.finished.value?.sequence ?: 0L) > before }
        Thread.sleep(500)
        // A start while a scan runs is ignored. On this empty library a scan can finish between two starts, and the next
        // start is then a new request, as a tap after a finished scan is: every accepted start finishes exactly once.
        val accepted = ScanSession.accepted.get() - acceptedBefore
        assertTrue("at least one start began a scan", accepted >= 1)
        assertEquals("each accepted start is one scan, and ignored starts are none", before + accepted, ScanSession.finished.value?.sequence)
        assertEquals("never two scans at once", 1, ScanSession.peak.get())
    }

    // --- Folder panel ---------------------------------------------------------------------------------------------

    private class Folders : FolderChoices {
        val ticks = mutableMapOf("n64" to true, "psx" to true)
        val removed = AtomicInteger()
        override suspend fun folders() = if (removed.get() > 0) emptyList() else
            listOf(LibraryFolder("roms", "Roms", LibraryFolderState.Active, if (ticks.values.all { it }) 0 else ticks.values.count { it }))
        override suspend fun subfolders(folderId: String) = listOf(
            LibrarySubfolder("n64", "N64", "Nintendo 64", ticks.getValue("n64")),
            LibrarySubfolder("psx", "PS1", "PlayStation", ticks.getValue("psx")))
        override suspend fun setTicked(folderId: String, subfolderId: String, ticked: Boolean): Boolean {
            if (!ticked && ticks.count { it.value } == 1 && ticks.getValue(subfolderId)) return false
            ticks[subfolderId] = ticked; return true
        }
        override suspend fun selectAll(folderId: String): Boolean { ticks.replaceAll { _, _ -> true }; return true }
        override suspend fun remove(folderId: String): Boolean { removed.incrementAndGet(); return true }
    }

    @Test fun av02_aMashedCheckboxEndsWhereTheTapCountSaysAndTheStoreAgrees() {
        val folders = Folders()
        show { androidx.compose.foundation.layout.Column { LibraryFoldersPanel(theme, folders, false) {} } }
        ui.onNodeWithText(context.getString(R.string.choose_dropdown)).performScrollTo().performTouchInput { down(center); up() }
        ui.waitUntil(5_000) { ui.onAllNodes(hasText("PS1")).fetchSemanticsNodes().isNotEmpty() }
        mash(seed = 7, count = 13) { ui.onNodeWithText("PS1").performTouchInput { down(center); up() } }
        ui.waitUntil(5_000) { !folders.ticks.getValue("psx") }
        assertEquals("13 taps leave it unticked, in the store too", false, folders.ticks.getValue("psx"))
        assertEquals("the other folder was never touched", true, folders.ticks.getValue("n64"))
    }

    @Test fun av01AndAv02_removeNeedsItsConfirmationAndMashingRemovesExactlyOnce() {
        val folders = Folders()
        show { androidx.compose.foundation.layout.Column { LibraryFoldersPanel(theme, folders, false) {} } }
        for (chord in Chord.entries) for (key in listOf(Key.ButtonA, Key.ButtonB, Key.Enter)) {
            // Each chord starts from a closed confirmation; Keep closes it again.
            if (ui.onAllNodes(hasText(context.getString(R.string.keep_folder))).fetchSemanticsNodes().isNotEmpty())
                ui.onNodeWithText(context.getString(R.string.keep_folder)).performTouchInput { down(center); up() }
            val menu = hasContentDescription(context.getString(R.string.folder_more_description, "Roms"))
            ui.waitUntil(5_000) { ui.onAllNodes(menu).fetchSemanticsNodes().isNotEmpty() }
            // Concept R001: Remove lives behind the folder's ⋯ menu, which holds the confirmation.
            val remove = ui.onNode(menu)
            remove.chord(key, chord)
            ui.waitForIdle()
            assertEquals("a held $key over Remove only ever reaches its confirmation ($chord)", 0, folders.removed.get())
        }
        ui.waitUntil(5_000) { ui.onAllNodes(hasText(context.getString(R.string.remove_folder_confirm))).fetchSemanticsNodes().isNotEmpty() }
        mash(seed = 3, count = 20) { index ->
            val confirm = ui.onAllNodes(hasText(context.getString(R.string.remove_folder_confirm))).fetchSemanticsNodes()
            if (confirm.isNotEmpty()) ui.onNodeWithText(context.getString(R.string.remove_folder_confirm)).performTouchInput { down(center); up() }
            else if (index % 2 == 0) { /* the confirmation is gone: pressing where it was must do nothing */ }
        }
        ui.waitUntil(5_000) { folders.removed.get() > 0 }
        ui.waitForIdle()
        assertEquals("twenty confirm taps remove the folder once", 1, folders.removed.get())
    }

    // --- Clear panel ----------------------------------------------------------------------------------------------

    private class Clears : ClearChoices {
        val clears = AtomicInteger(); val undos = AtomicInteger()
        override suspend fun clear(forgetChoices: Boolean): LibraryClearResult { clears.incrementAndGet(); return LibraryClearResult.Cleared }
        override suspend fun undoAvailable() = clears.get() > undos.get()
        override suspend fun undo(): Boolean { undos.incrementAndGet(); return true }
    }

    @Test fun av02_mashingUndoAfterAClearUndoesOnce() {
        val clears = Clears()
        // This panel owns its scrolling viewports; an outer scroller gives them infinite height.
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                androidx.activity.compose.BackHandler(true) {}
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) { ClearDatabasePanel(theme, clears) {} }
            }
        }
        ui.waitForIdle()
        val hold = ui.onNodeWithText(context.getString(R.string.clear_hold))
        hold.performTouchInput { down(center) }
        repeat(30) { ui.mainClock.advanceTimeBy(96) } // 2.9 s of frames on the real clock the panel uses
        Thread.sleep(2_200); ui.mainClock.advanceTimeBy(96)
        hold.performTouchInput { up() }
        ui.waitUntil(5_000) { clears.clears.get() == 1 }
        ui.waitUntil(5_000) { ui.onAllNodes(hasText(context.getString(R.string.clear_undo))).fetchSemanticsNodes().isNotEmpty() }
        mash(seed = 11, count = 15) {
            if (ui.onAllNodes(hasText(context.getString(R.string.clear_undo))).fetchSemanticsNodes().isNotEmpty())
                ui.onNodeWithText(context.getString(R.string.clear_undo)).performTouchInput { down(center); up() }
        }
        ui.waitUntil(5_000) { clears.undos.get() >= 1 }
        ui.waitForIdle()
        assertEquals("one clear", 1, clears.clears.get())
        assertEquals("fifteen Undo taps undo once", 1, clears.undos.get())
    }

    // --- Foundation shell -----------------------------------------------------------------------------------------

    @Test fun av02_mashingTheShellsPagesLeavesOnePageAndCountsEachDepartureOnce() {
        val exits = AtomicInteger()
        // The shell scrolls itself; it is hosted directly.
        ui.activityRule.scenario.onActivity { it.setContent { FoundationShell(theme, onLibraryExit = { exits.incrementAndGet() }) { false } } }
        ui.waitForIdle()
        val labels = listOf("Library", "Manual", "Settings")
        var page = "Library"; var expected = 0
        mash(seed = 21, count = 30) { index ->
            // Concept R001: the header leaves out the page being shown, so each press picks among the other two.
            val options = labels.filter { it != page }
            val target = options[Random(21 + index).nextInt(options.size)]
            ui.onAllNodesWithText(target).filter(hasClickAction()).onFirst().performTouchInput { down(center); up() }
            if (page == "Library" && target != "Library") expected++
            page = target
        }
        assertEquals("each real departure from the Library fences once", expected, exits.get())
    }

    private fun pressPage(target: String, key: Key, chord: Chord, activeKey: AtomicReference<Key?>) {
        activeKey.set(key)
        try {
            ui.onAllNodesWithText(target).filter(hasClickAction()).onFirst().chord(key, chord)
            ui.waitForIdle()
        } finally {
            activeKey.set(null)
        }
    }

    @Test fun av01_heldKeysAcrossThePageButtonsOpenExactlyTheTouchedPage() {
        assertTrue("Back itself is Back", Key.Back in backLike)
        val exits = AtomicInteger()
        val activeKey = AtomicReference<Key?>()
        // The empty probe sees Android's Back fallback for Y. The live shell owns Y for voice.
        // Return the permission denial to that owner without putting the OS dialog over this navigation sweep.
        val permissions = object : ActivityResultRegistry(), ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry get() = this
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
                options: ActivityOptionsCompat?) {
                assertTrue("only the microphone permission contract belongs to this sweep",
                    contract is ActivityResultContracts.RequestPermission)
                assertEquals("only microphone permission belongs to this sweep", Manifest.permission.RECORD_AUDIO, input)
                assertEquals("ordinary navigation never requests the microphone", Key.ButtonY, activeKey.get())
                Handler(Looper.getMainLooper()).post { dispatchResult(requestCode, Activity.RESULT_CANCELED, null) }
            }
        }
        ui.activityRule.scenario.onActivity {
            it.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides permissions) {
                    FoundationShell(theme, onLibraryExit = { exits.incrementAndGet() }) { false }
                }
            }
        }
        ui.waitForIdle()
        // The page shown is the header's selected tab (October 14): the Manual's opening paragraph is no longer a whole
        // node once its place is restored, so reading the page's body named an open Manual "Library".
        fun page() = selectedTab()
        val labels = listOf("Settings", "Library", "Manual")
        var expected = 0
        // Back-like keys are their own intended action (return to the Library): attacked below.
        for (key in keys.filterNot { it.backLike() }) for (chord in Chord.entries) for (target in labels) {
            val from = page()
            // Concept R001: the page being shown has no button of its own in the header.
            if (target == from) continue
            runCatching { pressPage(target, key, chord, activeKey) }
                .onFailure { throw AssertionError("$key $chord on $target from $from: ${it.message}", it) }
            assertEquals("$key $chord on $target from $from", target, page())
            if (from == "Library" && target != "Library") expected++
            assertEquals("$key $chord on $target: each departure from the Library fences once", expected, exits.get())
        }
        // Back held across a tap: whichever order, the result is one of the two intended pages and every departure counts.
        for (back in keys.filter { it.backLike() }) for (chord in Chord.entries) {
            // From the Manual (concept R001 hides a page's own button, and Back on the Library leaves the app): Back
            // held across a tap on Settings lands on Settings or returns to the Library.
            if (page() != "Manual") {
                ui.onAllNodesWithText("Manual").filter(hasClickAction()).onFirst().performTouchInput { down(center); up() }
                ui.waitForIdle()
            }
            val before = exits.get()
            pressPage("Settings", back, chord, activeKey)
            val landed = page()
            assertTrue("$back $chord landed on $landed", landed == "Settings" || landed == "Library")
            assertTrue("$back $chord: departures counted ${exits.get() - before}", exits.get() - before in 0..1)
            if (landed == "Library") assertEquals("$back $chord: no departure is counted for a return", before, exits.get())
        }
    }

    // --- Voice search ---------------------------------------------------------------------------------------------

    /** The recognizer is replaced by a recorder of the talk state machine's own effects, as in VoiceSearchTest. */
    private fun voice(now: AtomicLong): MutableList<TalkEffect> {
        val effects = Collections.synchronizedList(mutableListOf<TalkEffect>())
        screen { VoiceScreen(theme, clock = { now.get() }, permittedCheck = { true }, recognizerCheck = { Recognizer.OnDevice }, inputCheck = { com.goldenageretro.hardware.VoiceInput.Available },
            effects = { effects += it }) }
        return effects
    }

    /** Every microphone opening has closed, and no two were ever open at once (INV-161). */
    private fun assertMicrophoneClosed(effects: List<TalkEffect>, context: String) {
        var open: Long? = null
        for (effect in effects.toList()) when (effect) {
            is TalkEffect.Start -> { assertEquals("$context: a second talk opened while one was open", null, open); open = effect.session }
            is TalkEffect.Stop -> if (effect.session == open) open = null
            is TalkEffect.Cancel -> if (effect.session == open) open = null
        }
        assertEquals("$context: the microphone was left open after every input was let go", null, open)
    }

    @Test fun av01_heldKeysAcrossTheTalkButtonNeverLeaveTheMicrophoneOpen() {
        val now = AtomicLong(1_000); val effects = voice(now)
        val talk = ui.onNode(androidx.compose.ui.test.hasContentDescription(context.getString(R.string.voice_hold)))
        ui.onNode(androidx.compose.ui.test.hasContentDescription(context.getString(R.string.voice_hold))).performSemanticsAction(SemanticsActions.RequestFocus)
        for (key in keys + Key.ButtonY) for (chord in Chord.entries) {
            talk.chord(key, chord)
            assertMicrophoneClosed(effects, "$key $chord")
            // Let the stopped talk give up waiting for words, so the next gesture starts from a closed microphone.
            now.addAndGet(TalkSession.FINISH_MS + 1); ui.mainClock.advanceTimeBy(300)
        }
        val before = effects.count { it is TalkEffect.Start }
        talk.performTouchInput { down(center) }; ui.mainClock.advanceTimeBy(300); talk.performTouchInput { up() }
        ui.mainClock.advanceTimeBy(300)
        assertEquals("a plain hold still talks after the attack", before + 1, effects.count { it is TalkEffect.Start })
        assertMicrophoneClosed(effects, "plain hold")
    }

    @Test fun av02_holdingYPastEveryLimitOpensTheMicrophoneOnce() {
        val now = AtomicLong(1_000); val effects = voice(now)
        ui.onNode(androidx.compose.ui.test.hasContentDescription(context.getString(R.string.voice_hold))).performSemanticsAction(SemanticsActions.RequestFocus)
        // A short press of Y alone: letting go closes the microphone at once, well before any limit.
        heldWithRepeats(android.view.KeyEvent.KEYCODE_BUTTON_Y, 0) {}
        assertMicrophoneClosed(effects, "short Y")
        now.addAndGet(TalkSession.FINISH_MS + 1); ui.mainClock.advanceTimeBy(300)
        effects.clear()
        // 20 repeats, a second apart: past the 10 s listening limit and the 5 s wait for words.
        heldWithRepeats(android.view.KeyEvent.KEYCODE_BUTTON_Y, 20) { now.addAndGet(1_000); ui.mainClock.advanceTimeBy(300) }
        assertEquals("one hold, one talk", 1, effects.count { it is TalkEffect.Start })
        assertMicrophoneClosed(effects, "held Y")
    }

    /** Found on the Odin: with nothing focused yet, Y reached no control and nothing happened. A real Y now talks, once. */
    @Test fun av02_holdingYWithNothingFocusedTalks() {
        val now = AtomicLong(1_000); val effects = voice(now)
        heldWithRepeats(android.view.KeyEvent.KEYCODE_BUTTON_Y, 3) { now.addAndGet(100); ui.mainClock.advanceTimeBy(100) }
        ui.waitForIdle()
        assertEquals("Y talked with nothing focused", 1, effects.count { it is TalkEffect.Start })
        assertMicrophoneClosed(effects, "unfocused Y")
    }

    @Test fun av02_mashingTheTalkButtonNeverLeavesTheMicrophoneOpen() {
        val now = AtomicLong(1_000); val effects = voice(now)
        val talk = ui.onNode(androidx.compose.ui.test.hasContentDescription(context.getString(R.string.voice_hold)))
        mash(seed = 29, count = 25) { talk.performTouchInput { down(center); up() }; now.addAndGet(60) }
        ui.mainClock.advanceTimeBy(300)
        assertMicrophoneClosed(effects, "mash")
    }

    @Test fun av01_heldKeysOnTheNetworkQuestionAnswerItOnceAndNeverOpenTheMicrophone() {
        val now = AtomicLong(1_000)
        val effects = Collections.synchronizedList(mutableListOf<TalkEffect>())
        // The answer lasts the app session; this test starts from a session that has not been asked.
        ui.runOnUiThread { sessionChoice = com.goldenageretro.hardware.NetworkChoice.Unasked }
        screen { VoiceScreen(theme, clock = { now.get() }, permittedCheck = { true }, recognizerCheck = { Recognizer.NetworkOnly }, inputCheck = { com.goldenageretro.hardware.VoiceInput.Available },
            effects = { effects += it }) }
        val talk = ui.onNode(androidx.compose.ui.test.hasContentDescription(context.getString(R.string.voice_hold)))
        fun ask() { talk.performTouchInput { down(center); up() }; ui.waitForIdle() }
        fun shown(id: Int) = ui.onAllNodesWithText(context.getString(id)).fetchSemanticsNodes().isNotEmpty()
        for (key in keys) for (chord in Chord.entries) {
            ask()
            // Asked the first time; after a decline the question leads with that answer instead of its heading (INV-175).
            assertTrue("$key $chord: the question is asked", shown(R.string.voice_network_title) || shown(R.string.voice_network_declined))
            ui.onNodeWithText(context.getString(R.string.voice_not_now)).performScrollTo().chord(key, chord)
            ui.waitForIdle()
            assertTrue("$key $chord: Not now answers the question", !shown(R.string.voice_network_title))
            // Declined this session: a press says so and asks again, still without listening.
            ask()
            assertTrue("$key $chord: declined is shown", shown(R.string.voice_network_declined))
            ui.onNodeWithText(context.getString(R.string.voice_not_now)).performScrollTo().chord(key, chord)
            ui.waitForIdle()
            assertEquals("$key $chord: answering never opens the microphone", 0, effects.size)
        }
        ask()
        ui.onNodeWithText(context.getString(R.string.voice_network_use)).performScrollTo().chord(Key.ButtonA, Chord.KeyReleasedFirst)
        ui.waitForIdle()
        assertEquals("Use it answers without listening", 0, effects.size)
        talk.performTouchInput { down(center) }; ui.mainClock.advanceTimeBy(300); talk.performTouchInput { up() }; ui.mainClock.advanceTimeBy(300)
        assertEquals("after Use it, one hold is one network talk", 1, effects.count { it is TalkEffect.Start && !it.onDevice })
        assertMicrophoneClosed(effects, "network talk")
    }

    /** INV-175: on the Odin's size, the network question's answers are in view without scrolling (found on the Odin). */
    @Test fun av01_theNetworkQuestionsAnswersAreInViewAtTheOdinsSize() {
        val now = AtomicLong(1_000)
        ui.runOnUiThread { sessionChoice = com.goldenageretro.hardware.NetworkChoice.Unasked }
        screen { androidx.compose.foundation.layout.Box(Modifier.requiredSize(784.dp, 322.dp).testTag("voice")) {
            VoiceScreen(theme, clock = { now.get() }, permittedCheck = { true }, recognizerCheck = { Recognizer.NetworkOnly }, inputCheck = { com.goldenageretro.hardware.VoiceInput.Available }, effects = {}) } }
        ui.onNode(androidx.compose.ui.test.hasContentDescription(context.getString(R.string.voice_hold))).performTouchInput { down(center); up() }
        ui.waitForIdle()
        fun inView(vararg ids: Int) {
            val area = ui.onNodeWithTag("voice").fetchSemanticsNode()
            for (id in ids) {
                val node = ui.onNodeWithText(context.getString(id)).fetchSemanticsNode()
                val bottom = node.positionInRoot.y + node.size.height
                assertTrue("${context.getString(id)} bottom $bottom inside ${area.positionInRoot.y + area.size.height}",
                    bottom <= area.positionInRoot.y + area.size.height)
            }
        }
        inView(R.string.voice_network_use, R.string.voice_not_now)
        // Declined, then asked again: the longest form of the question, with its extra line.
        ui.onNodeWithText(context.getString(R.string.voice_not_now)).performTouchInput { down(center); up() }; ui.waitForIdle()
        ui.onNode(androidx.compose.ui.test.hasContentDescription(context.getString(R.string.voice_hold))).performTouchInput { down(center); up() }
        ui.waitForIdle()
        assertTrue(ui.onAllNodesWithText(context.getString(R.string.voice_network_declined)).fetchSemanticsNodes().isNotEmpty())
        inView(R.string.voice_network_use, R.string.voice_not_now)
        // The microphone question's answers are checked at the same size in VoiceSearchTest, past Android's own dialog.
    }

    /** The network answer lasts the app session: leaving Voice search and coming back does not ask again (found on the Odin). */
    @Test fun av01_theNetworkAnswerIsNotAskedAgainAfterLeavingVoiceSearch() {
        val now = AtomicLong(1_000)
        val effects = Collections.synchronizedList(mutableListOf<TalkEffect>())
        ui.runOnUiThread { sessionChoice = com.goldenageretro.hardware.NetworkChoice.Unasked }
        val content = @androidx.compose.runtime.Composable { VoiceScreen(theme, clock = { now.get() }, permittedCheck = { true },
            recognizerCheck = { Recognizer.NetworkOnly }, inputCheck = { com.goldenageretro.hardware.VoiceInput.Available }, effects = { effects += it }) }
        screen(content)
        val talk = androidx.compose.ui.test.hasContentDescription(context.getString(R.string.voice_hold))
        ui.onNode(talk).performTouchInput { down(center); up() }; ui.waitForIdle()
        ui.onNodeWithText(context.getString(R.string.voice_network_use)).performScrollTo().chord(Key.ButtonA, Chord.KeyReleasedFirst); ui.waitForIdle()
        // Leave the screen and open it again: a new screen, the same app session.
        screen { androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) }
        screen(content)
        ui.onNode(talk).performTouchInput { down(center) }; ui.mainClock.advanceTimeBy(300); ui.onNode(talk).performTouchInput { up() }
        ui.mainClock.advanceTimeBy(300)
        assertTrue("not asked again", ui.onAllNodesWithText(context.getString(R.string.voice_network_title)).fetchSemanticsNodes().isEmpty())
        assertEquals("the hold talked", 1, effects.count { it is TalkEffect.Start })
        assertMicrophoneClosed(effects, "second visit")
    }

    // --- Arrange your screens -------------------------------------------------------------------------------------

    private fun shell(command: String) = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
    }

    /**
     * The network-speech receipt (417) is the device's own. An earlier case's "Use it" left one, and every later question
     * was skipped because the voice controller restores it (the nightly of October 13: "Use it" never shown). It is set
     * aside before each case and put back exactly after, so a real device's own approval is never lost.
     */
    private val receipts = listOf("", ".bak").map {
        java.io.File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir, NetworkSpeechConsent.FILE + it)
    }
    private val keptReceipts = mutableMapOf<java.io.File, ByteArray>()

    @org.junit.Before fun setTheReceiptAside() {
        receipts.forEach { file -> if (file.isFile) keptReceipts[file] = file.readBytes(); file.delete() }
    }

    @After fun putTheReceiptBack() {
        receipts.forEach { file -> keptReceipts[file]?.let { file.writeBytes(it) } ?: file.delete() }
    }

    @After fun removeOverlay() {
        // Close the panel, and with it its window on the second screen, before that screen goes away.
        runCatching { ui.activityRule.scenario.onActivity { it.setContent {} }; ui.waitForIdle() }
        OverlayScreens.remove()
    }

    /**
     * One key of each role for sweeps that hold the overlay second screen: that screen is drawn in software by the system
     * and long sweeps starved the emulator's system_server into watchdog kills. Every key is swept on the shared control.
     */
    private val roleKeys = listOf(Key.ButtonA, Key.Enter, Key.Spacebar, Key.ButtonB, Key.ButtonL1)

    /**
     * Two screens: the device's own where it has them (the Thor, QA-09.18), otherwise an overlay display added once per
     * test as ScreenSetupTest uses. Returns their arrangement key.
     */
    private fun twoScreens(): String {
        val observer = AndroidCapabilityObserver(context)
        var observed = observer.observe()
        if (observed.displays.size < 2) shell("settings put global overlay_display_devices 1280x720/213")
        repeat(50) { if (observed.displays.size < 2) { Thread.sleep(100); observed = observer.observe() } }
        return DisplayArrangements.configurationDigest(Arrangement.configurationKey(observed.displays.map { DisplaySignature.of(it) }))
    }

    private fun storedRevision(screens: String): Long = runBlocking { DisplayArrangements.open(context).read(screens)?.revision ?: 0L }

    @Test fun av01AndAv02_chordsAndMashingOnKeepStoreTheArrangementExactlyOnce() {
        val screens = twoScreens()
        val before = storedRevision(screens)
        val now = AtomicLong(1_000_000)
        show { ScreenSetupPanel(theme, clock = { now.get() }) }
        ui.waitUntil(10_000) { ui.onAllNodesWithText(context.getString(R.string.arrange_look)).fetchSemanticsNodes().isNotEmpty() }
        // A chord on a layout choice moves one step, to that layout's Keep; it never skips to the preview.
        ui.onNodeWithText(context.getString(R.string.arrange_two_top)).performScrollTo().chord(Key.ButtonA, Chord.KeyAroundTap)
        ui.waitUntil(5_000) { ui.onAllNodesWithText(context.getString(R.string.arrange_keep)).fetchSemanticsNodes().isNotEmpty() }
        assertTrue("no preview before Keep", ui.onAllNodesWithText(context.getString(R.string.arrange_keep_question)).fetchSemanticsNodes().isEmpty())
        mash(seed = 27, count = 20) {
            val keep = ui.onAllNodesWithText(context.getString(R.string.arrange_keep)).fetchSemanticsNodes()
            if (keep.isNotEmpty()) ui.onNodeWithText(context.getString(R.string.arrange_keep)).performScrollTo().performTouchInput { down(center); up() }
            // An extra Keep while the kept layout is being saved is ignored; it is never reported as a revert.
            ui.mainClock.advanceTimeBy(16)
            assertTrue("a mashed Keep showed the previous layout restored",
                ui.onAllNodesWithText(context.getString(R.string.arrange_restored)).fetchSemanticsNodes().isEmpty())
        }
        fun shown(id: Int) = ui.onAllNodesWithText(context.getString(id)).fetchSemanticsNodes().isNotEmpty()
        ui.waitUntil(10_000) { shown(R.string.arrange_kept) || shown(R.string.arrange_restored) }
        ui.waitForIdle()
        assertTrue("a mashed Keep must never report the previous layout restored", !shown(R.string.arrange_restored))
        assertTrue("the kept screen stays shown", ui.onAllNodesWithText(context.getString(R.string.arrange_kept)).fetchSemanticsNodes().isNotEmpty())
        assertEquals("twenty Keep taps store one new revision", before + 1, storedRevision(screens))
    }

    @Test fun av01_heldKeysOnSwapIdentifyUndoAndTryAgainActOnce() {
        assertTrue("Back itself is Back", Key.Back in backLike)
        val screens = twoScreens()
        val before = storedRevision(screens)
        val now = AtomicLong(1_000_000)
        show { ScreenSetupPanel(theme, clock = { now.get() }) }
        fun shown(id: Int) = ui.onAllNodesWithText(context.getString(id)).fetchSemanticsNodes().isNotEmpty()
        fun tap(id: Int) { ui.onNodeWithText(context.getString(id)).performScrollTo().performTouchInput { down(center); up() }; ui.waitForIdle() }
        fun chordOn(id: Int, key: Key, chord: Chord) { ui.onNodeWithText(context.getString(id)).performScrollTo().chord(key, chord); ui.waitForIdle() }
        fun roles() = ui.onAllNodes(hasText("Games on screen", substring = true)).fetchSemanticsNodes().single()
            .config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString { it.text }
        ui.waitUntil(10_000) { shown(R.string.arrange_look) }
        tap(R.string.arrange_two_top)
        // The harness's keys really reach the focused control: Enter alone swaps.
        val unswapped = roles()
        ui.onNodeWithText(context.getString(R.string.arrange_swap)).performScrollTo().focusLikeAController()
        sendKey(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ENTER)
        sendKey(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_ENTER)
        ui.waitForIdle()
        assertTrue("Enter on the focused Swap swaps", roles() != unswapped)
        tap(R.string.arrange_swap)
        for (key in roleKeys) for (chord in Chord.entries) {
            val was = roles()
            chordOn(R.string.arrange_swap, key, chord)
            // Two layouts only: moved once shows the other one; moved twice would look unmoved.
            if (!key.backLike()) assertTrue("$key $chord: Swap moved the screens exactly once", roles() != was)
            // Nothing is left held down: a plain tap still swaps.
            val after = roles()
            tap(R.string.arrange_swap)
            assertTrue("$key $chord: a plain Swap still works", roles() != after)
            if (roles() != was) tap(R.string.arrange_swap)
        }
        chordOn(R.string.arrange_identify, Key.Enter, Chord.KeyReleasedFirst)
        assertTrue("Identify goes back one step, to the numbers", shown(R.string.arrange_look) && !shown(R.string.arrange_swap))
        for (key in roleKeys) for (chord in Chord.entries) {
            tap(R.string.arrange_two_top)
            tap(R.string.arrange_keep)
            assertTrue("$key $chord: previewing", shown(R.string.arrange_keep_question))
            // At most one intended action per gesture: the tap's action or nothing, and then a plain tap works.
            chordOn(R.string.arrange_undo, key, chord)
            assertTrue("$key $chord: Undo either restored or left the preview", shown(R.string.arrange_restored) || shown(R.string.arrange_keep_question))
            if (shown(R.string.arrange_keep_question)) tap(R.string.arrange_undo)
            assertTrue("$key $chord: Undo restores", shown(R.string.arrange_restored))
            chordOn(R.string.arrange_try_again, key, chord)
            assertTrue("$key $chord: Try again either asked again or did nothing", shown(R.string.arrange_look) || shown(R.string.arrange_restored))
            if (shown(R.string.arrange_restored)) tap(R.string.arrange_try_again)
            assertTrue("$key $chord: Try again asks again", shown(R.string.arrange_look))
        }
        assertEquals("nothing was kept", before, storedRevision(screens))
    }

    @Test fun av01_heldKeysOnThePreviewsKeepStoreOneRevisionEach() {
        val screens = twoScreens()
        val secondDisplay = AndroidCapabilityObserver(context).observe().displays.single { !it.isDefault }.sessionId
        var expected = storedRevision(screens)
        val now = AtomicLong(1_000_000)
        fun shown(id: Int) = ui.onAllNodesWithText(context.getString(id)).fetchSemanticsNodes().isNotEmpty()
        fun tap(id: Int) { ui.onNodeWithText(context.getString(id)).performScrollTo().performTouchInput { down(center); up() }; ui.waitForIdle() }
        // Each attempt opens the screen afresh (Kept ends the flow) with a new window on the second screen, so this sweep
        // uses the keys that can act on Keep or leave it: confirm keys, B and Back. Others are covered on Swap and Undo.
        val acting = listOf(Key.ButtonA, Key.DirectionCenter, Key.Enter, Key.ButtonB, Key.Back)
        for (key in acting) for (chord in Chord.entries) {
            show { androidx.compose.runtime.key(key, chord) { ScreenSetupPanel(theme, clock = { now.get() }) } }
            // A timeout names the attempt and what the page says (October 14), so a red says which attempt and why.
            runCatching { ui.waitUntil(10_000) { shown(R.string.arrange_look) } }.onFailure {
                val says = ui.onAllNodes(androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(
                    androidx.compose.ui.semantics.SemanticsProperties.Text)).fetchSemanticsNodes()
                    .joinToString(" | ") { node -> node.config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString(" ") }
                throw AssertionError("$key $chord: the numbers were not asked for; the page says: $says", it)
            }
            tap(R.string.arrange_two_top)
            tap(R.string.arrange_keep)
            ui.onNodeWithText(context.getString(R.string.arrange_keep)).performScrollTo().chord(key, chord)
            ui.waitUntil(10_000) { shown(R.string.arrange_kept) }
            expected++
            assertEquals("$key $chord: one Keep, one stored revision", expected, storedRevision(screens))
            // Leave the finished setup before opening the next one. Replacing the composition in one step can
            // request the next window while Android 17 is still retiring the previous window on this display.
            show { }
            ui.waitUntil(SETUP_RETIRE_TIMEOUT_MS) {
                ui.runOnUiThread {
                    WindowInspector.getGlobalWindowViews().none {
                        it.isAttachedToWindow && it.display?.displayId == secondDisplay
                    }
                }
            }
            // A detached client view can still have a WindowManager entry on the emulator's overlay display.
            val displayField = Regex("\\bmDisplayId=(\\d+)\\b")
            // Window dumps also name other packages in focus and transition records. Match the owning field.
            val owner = Regex("""\bmOwnerUid=\d+[^\n]*\bpackage=(\S+)""")
            ui.waitUntil(SETUP_RETIRE_TIMEOUT_MS) {
                val windows = shell("dumpsys window windows")
                windows.contains("WINDOW MANAGER WINDOWS") && windows.split("Window #").none {
                    owner.find(it)?.groupValues?.get(1) == context.packageName &&
                        displayField.find(it)?.groupValues?.get(1) == secondDisplay.toString()
                }
            }
            automation.waitForIdle(SETUP_IDLE_QUIET_MS, SETUP_RETIRE_TIMEOUT_MS)
            if (android.os.Build.VERSION.SDK_INT >= TRANSITION_TRACKS_API &&
                android.os.Build.HARDWARE in setOf("ranchu", "goldfish")) {
                // WMShell may still be animating the closing window after its WindowState has gone.
                ui.waitUntil(SETUP_RETIRE_TIMEOUT_MS) {
                    val shellState = shell("dumpsys activity service SystemUIService WMShell")
                    val tracks = shellState.substringAfter("    Pending Transitions:", "")
                        .substringBefore("    AppResourceProvider")
                    val entries = tracks.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
                    val header = listOf("none", "Ready-during-sync Transitions:", "none", "Tracks:")
                    entries.take(header.size) == header && entries.size > header.size &&
                        entries.drop(header.size).chunked(TRANSITION_TRACK_ENTRY_LINES).all { pair ->
                            pair.size == TRANSITION_TRACK_ENTRY_LINES && pair[0].startsWith("Track #") &&
                                pair[1] == "active=null"
                        }
                }
            }
        }
    }

    /**
     * T66 (DISPLAY-TEST-MAPPING.md, IMPLEMENTATION-BASELINE-543): which screen is on top is chosen, swapped, previewed and
     * kept with a controller alone. Focus moves by key and every action is the controller's A; no touch lands on a control,
     * and what is kept is exactly what the keys chose.
     */
    @Test fun theNumberedSetupIsChosenSwappedAndKeptWithTheControllerAlone() {
        val screens = twoScreens()
        val before = storedRevision(screens)
        val now = AtomicLong(1_000_000)
        show { ScreenSetupPanel(theme, clock = { now.get() }) }
        fun shown(id: Int) = ui.onAllNodesWithText(context.getString(id)).fetchSemanticsNodes().isNotEmpty()
        fun press(id: Int) {
            ui.onNodeWithText(context.getString(id)).performScrollTo().focusLikeAController()
            sendKey(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BUTTON_A)
            sendKey(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BUTTON_A)
            ui.waitForIdle()
        }
        fun roles() = ui.onAllNodes(hasText("Games on screen", substring = true)).fetchSemanticsNodes().single()
            .config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString { it.text }
        ui.waitUntil(10_000) { shown(R.string.arrange_look) }
        press(R.string.arrange_one_top)
        ui.waitUntil(5_000) { shown(R.string.arrange_swap) }
        val oneOnTop = roles()
        press(R.string.arrange_swap)
        assertTrue("A on the focused Swap swaps the screens", roles() != oneOnTop)
        press(R.string.arrange_keep)
        ui.waitUntil(5_000) { shown(R.string.arrange_keep_question) }
        assertEquals("a preview stores nothing", before, storedRevision(screens))
        now.addAndGet(5_000)
        press(R.string.arrange_keep)
        ui.waitUntil(10_000) { shown(R.string.arrange_kept) }
        assertEquals("one Keep, one stored revision", before + 1, storedRevision(screens))
        val kept = requireNotNull(ArrangementCodec.decode(requireNotNull(runBlocking { DisplayArrangements.open(context).read(screens) }).encoded))
        assertEquals("screen 2 on top, as swapped", PhysicalLayout.Vertical(Label.Two, Label.One), kept.layout)
        assertEquals(Label.Two, kept.roles.gamesOn); assertEquals(Label.One, kept.roles.libraryOn)
    }
}
