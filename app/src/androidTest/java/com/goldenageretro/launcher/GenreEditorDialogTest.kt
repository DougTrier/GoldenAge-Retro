/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.graphics.Bitmap
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.inspector.WindowInspector
import androidx.activity.compose.setContent
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Twenty-five installed Compose/status/input/restoration cases over the actual receipt-owned store. */
@RunWith(AndroidJUnit4::class)
class GenreEditorDialogTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var fixture: GenreEditorFixture
    private lateinit var workspace: GenreWorkspace
    private val visible = mutableStateOf(true)
    private var priorTouchMode = true
    private var activityOwner = false

    @Before fun createOwnedStore() {
        captureOrientation()
        fixture = GenreEditorFixture()
        workspace = fixture.workspace()
        ui.waitUntil(5_000) { ui.activity.hasWindowFocus() }
        priorTouchMode = ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode }
        instrumentation.setInTouchMode(false)
        instrumentation.waitForIdleSync()
        ui.waitForIdle()
        // An actual key enters keyboard mode in Compose too; direct callback injection alone cannot do this.
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        instrumentation.waitForIdleSync()
        ui.waitForIdle()
    }

    /** Capture-only activity configuration; global device settings and the owner application remain untouched. */
    private fun captureOrientation() {
        val orientation = when (InstrumentationRegistry.getArguments().getString("captureOrientation")) {
            "portrait" -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            "landscape" -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            else -> null
        }
        if (orientation != null) {
            ui.runOnUiThread { ui.activity.requestedOrientation = orientation }
            val configuration = if (orientation == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT) {
                Configuration.ORIENTATION_PORTRAIT
            } else Configuration.ORIENTATION_LANDSCAPE
            ui.waitUntil(10_000) {
                ui.runOnUiThread { ui.activity.resources.configuration.orientation } == configuration
            }
        }
    }
    @After fun closeOwnedStore() {
        if (::fixture.isInitialized) {
            ui.runOnIdle { visible.value = false }
            ui.waitForIdle()
            if (activityOwner) ui.runOnUiThread { ui.activity.viewModelStore.clear() }
            fixture.close()
        }
        instrumentation.setInTouchMode(priorTouchMode)
        instrumentation.waitForIdleSync()
    }

    private fun text(id: Int) = fixture.context.getString(id)
    private fun show(scale: Float? = null) {
        ui.activity.setContent {
            val density = LocalDensity.current
            val argument = InstrumentationRegistry.getArguments().getString("fontScale")?.toFloatOrNull()
            CompositionLocalProvider(LocalContext provides fixture.context,
                LocalDensity provides Density(density.density, argument ?: scale ?: density.fontScale)) {
                if (visible.value) GenreEditorDialog(theme, fixture.games[0], workspace) { visible.value = false }
            }
        }
        ui.waitUntil(20_000) {
            ui.onAllNodesWithText(text(R.string.genre_auto_save)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun press(id: Int) { ui.onNodeWithText(text(id)).performClick(); ui.waitForIdle() }
    private fun row(id: String) = ui.onNodeWithTag("genre-$id")
    private fun scrollTo(id: String) {
        ui.onNodeWithTag("genre-list").performScrollToIndex(GenreLabels.rows.indexOfFirst { it.id == id })
        ui.waitForIdle()
    }
    private fun saved() {
        ui.waitUntil(20_000) { ui.onAllNodesWithText(text(R.string.genre_saved)).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun recovery(ids: List<String>?, foreign: Boolean = false) {
        val identity = fixture.identity().let { if (foreign) it.copy(generation = UUID.randomUUID()) else it }
        val draft = checkNotNull(GenreDraft.create(identity, 0, ids))
        val records = GenreRecovery.encode(listOf(draft))
        workspace = fixture.workspace(SavedStateHandle(mapOf(GenreWorkspace.RECOVERY_KEY to records)))
    }

    @Test fun longFictionalTitleAndAutomaticSaveExplanationRemainVisible() {
        show(1.3f)
        ui.onNodeWithText(fixture.games[0].title.orEmpty()).assertIsEnabled()
        ui.onNodeWithText(text(R.string.genre_auto_save)).assertIsEnabled()
        ui.onNodeWithTag("genre-close").assertIsEnabled()
        capture("large-initial")
    }

    @Test fun closeIsABoundPermanentlyComposedInitialFocusTarget() {
        show()
        ui.onNodeWithTag("genre-close").assertIsFocused()
        scrollTo("compilation")
        ui.onNodeWithTag("genre-close").assertIsEnabled()
        assertEquals(0, fixture.receiptCount())
    }

    @Test fun aTouchCheckboxWritesItsCanonicalGenreWithoutASaveStep() {
        show()
        row("action").assertIsOff().performClick()
        saved()
        row("action").assertIsOn()
        assertEquals(listOf("action"), fixture.editor().let { try { it.state.value.durable } finally { it.close() } })
    }

    @Test fun untickingTheLastCheckedRowWritesAnExplicitEmptySet() {
        show()
        row("action").performClick(); saved()
        row("action").performClick(); saved()
        row("action").assertIsOff()
        val editor = fixture.editor()
        try {
            assertEquals(emptyList<String>(), editor.state.value.durable)
            assertTrue(editor.state.value.durableKnown)
        }
        finally { editor.close() }
    }

    @Test fun noGenreAndMetadataActionsHaveDifferentDurableMeanings() {
        show()
        press(R.string.genre_none); saved()
        val empty = fixture.editor()
        try { assertEquals(emptyList<String>(), empty.state.value.durable) } finally { empty.close() }
        press(R.string.genre_metadata); saved()
        ui.onNodeWithText(text(R.string.genre_metadata_hint)).assertIsEnabled()
        val reset = fixture.editor()
        try {
            assertEquals(null, reset.state.value.durable)
            assertTrue(reset.state.value.durableKnown)
        } finally { reset.close() }
    }

    @Test fun undoStaysDisabledBeforeAnyActualAcknowledgment() {
        show()
        ui.onNodeWithText(text(R.string.genre_undo)).assertIsNotEnabled()
        assertEquals(0, fixture.receiptCount())
    }

    @Test fun acknowledgedUndoReturnsToThePreviousSemanticChoiceThroughTheRealWriter() {
        show()
        row("action").performClick(); saved()
        ui.onNodeWithText(text(R.string.genre_undo)).assertIsEnabled()
        press(R.string.genre_undo); saved()
        row("action").assertIsOff()
        ui.onNodeWithText(text(R.string.genre_undo)).assertIsNotEnabled()
        assertEquals(2, fixture.receiptCount())
        capture("undo-complete")
    }

    @Test fun aHeldRealWriterShowsSavingAndNeverSavedOrUndo() {
        show()
        if (InstrumentationRegistry.getArguments().getString("captureGenreEditorFrames") == "true") {
            fixture.withWriterAdmission { assertPendingChoice() }
        } else {
            fixture.database().use { db ->
                db.execSQL("BEGIN IMMEDIATE")
                try { assertPendingChoice() } finally { db.execSQL("ROLLBACK") }
            }
        }
        saved()
    }

    private fun assertPendingChoice() {
        row("action").performClick()
        ui.onNodeWithText(text(R.string.genre_saving)).assertIsEnabled()
        ui.onNodeWithText(text(R.string.genre_saved)).assertDoesNotExist()
        ui.onNodeWithText(text(R.string.genre_undo)).assertIsNotEnabled()
        row("action").assertIsOn()
        capture("pending")
    }

    @Test fun aRealFailureKeepsCheckedIntentAndExplicitRetryActuallyCommits() {
        show()
        fixture.failWrites(true)
        row("action").performClick()
        ui.waitUntil(20_000) {
            ui.onAllNodesWithText(text(R.string.genre_not_saved)).fetchSemanticsNodes().isNotEmpty()
        }
        row("action").assertIsOn()
        ui.onNodeWithText(text(R.string.genre_retry)).assertIsEnabled()
        ui.onNodeWithText(text(R.string.genre_undo)).assertIsNotEnabled()
        capture("failed")
        fixture.failWrites(false)
        press(R.string.genre_retry); saved()
        assertEquals(1, fixture.receiptCount())
    }

    @Test fun checkSavedChoiceRevealsTheActualBaseWithoutErasingAFailedSelection() {
        show()
        fixture.failWrites(true)
        row("action").performClick()
        ui.waitUntil(20_000) {
            ui.onAllNodesWithText(text(R.string.genre_not_saved)).fetchSemanticsNodes().isNotEmpty()
        }
        press(R.string.genre_check_saved)
        val actual = fixture.context.getString(R.string.genre_actual_saved, text(R.string.genre_metadata))
        ui.waitUntil(10_000) { ui.onAllNodesWithText(actual).fetchSemanticsNodes().isNotEmpty() }
        row("action").assertIsOn()
        ui.onNodeWithText(text(R.string.genre_not_saved)).assertIsEnabled()
        assertEquals(0, fixture.receiptCount())
    }

    @Test fun recoveredChoiceIsVisiblyUnsavedAndNeverImplicitlyReplayed() {
        recovery(listOf("racing")); show()
        scrollTo("racing"); row("racing").assertIsOn()
        ui.onNodeWithText(text(R.string.genre_recovered)).assertIsEnabled()
        ui.onNodeWithText(text(R.string.genre_saved)).assertDoesNotExist()
        assertEquals(0, fixture.receiptCount())
        capture("recovered")
    }

    @Test fun explicitRecoveredRetryClearsRecoveryOnlyAfterTheActualCommit() {
        recovery(listOf("action")); show()
        press(R.string.genre_retry); saved()
        row("action").assertIsOn()
        ui.onNodeWithText(text(R.string.genre_recovered)).assertDoesNotExist()
        assertEquals(1, fixture.receiptCount())
    }

    @Test fun foreignRecoveryDisablesRowsAndOrdinaryChoicesButKeepsItsSelection() {
        recovery(listOf("racing"), foreign = true); show(1.3f)
        scrollTo("racing"); row("racing").assertIsOn().assertIsNotEnabled()
        ui.onNodeWithText(text(R.string.genre_none)).assertIsNotEnabled()
        ui.onNodeWithText(text(R.string.genre_metadata)).assertIsNotEnabled()
        ui.onNodeWithText(text(R.string.genre_discard_reload)).assertIsEnabled()
        assertEquals(0, fixture.receiptCount())
        capture("conflict")
    }

    @Test fun explicitDiscardReloadReturnsToActualSavedStateWithoutWriting() {
        recovery(listOf("action"), foreign = true); show()
        press(R.string.genre_discard_reload)
        ui.waitUntil(10_000) { ui.onAllNodesWithText(text(R.string.genre_initial)).fetchSemanticsNodes().isNotEmpty() }
        row("action").assertIsOff().assertIsEnabled()
        assertEquals(0, fixture.receiptCount())
    }

    @Test fun damagedRecoveryOffersExplicitDiscardRatherThanAnEditableEmptyChoice() {
        workspace = fixture.workspace(SavedStateHandle(mapOf(GenreWorkspace.RECOVERY_KEY to arrayListOf("bad"))))
        ui.activity.setContent {
            if (visible.value) GenreEditorDialog(theme, fixture.games[0], workspace) { visible.value = false }
        }
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText(text(R.string.genre_damaged_recovery)).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithTag("genre-list").assertDoesNotExist()
        press(R.string.genre_discard_recovery)
        ui.waitUntil(10_000) { ui.onAllNodesWithText(text(R.string.genre_initial)).fetchSemanticsNodes().isNotEmpty() }
        row("action").assertIsOff()
        assertEquals(0, fixture.receiptCount())
    }

    @Test fun capacityRefusalIsVisibleAndHasAWorkingCloseRoute() {
        val drafts = (1..8).map { checkNotNull(GenreDraft.create(fixture.identity(it), 0, listOf("action"))) }
        val records = GenreRecovery.encode(drafts)
        workspace = fixture.workspace(SavedStateHandle(mapOf(GenreWorkspace.RECOVERY_KEY to records)))
        ui.activity.setContent {
            if (visible.value) GenreEditorDialog(theme, fixture.games[0], workspace) { visible.value = false }
        }
        ui.waitUntil(10_000) { ui.onAllNodesWithText(text(R.string.genre_capacity)).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithTag("genre-close").assertIsFocused().performClick()
        ui.onNodeWithText(text(R.string.genre_capacity)).assertDoesNotExist()
        assertEquals(0, fixture.receiptCount())
    }

    @Test fun doneOnlyClosesTheEditorAndDoesNotCreateAnotherWrite() {
        show()
        row("action").performClick(); saved()
        press(R.string.genre_done)
        ui.onNodeWithTag("genre-list").assertDoesNotExist()
        assertEquals(1, fixture.receiptCount())
    }

    @Test fun backDismissesOnlyTheEditorWithoutSavingOrLaunching() {
        show()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        ui.waitUntil(10_000) { !visible.value }
        ui.onNodeWithTag("genre-close").assertDoesNotExist()
        assertEquals(0, fixture.receiptCount())
    }

    @Test fun aValidEnterReleaseActivatesOneCheckboxExactlyOnce() {
        show()
        focus("action")
        send(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)
        assertEquals(0, fixture.receiptCount())
        send(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)
        saved(); row("action").assertIsOn()
        assertEquals(1, fixture.receiptCount())
    }

    @Test fun aCancelledEnterReleaseNeverActivatesTheFocusedDialogCheckbox() {
        show(); focus("action")
        send(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)
        send(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, flags = KeyEvent.FLAG_CANCELED)
        row("action").assertIsOff()
        ui.onNodeWithText(text(R.string.genre_saved)).assertDoesNotExist()
        assertEquals(0, fixture.receiptCount())
    }

    @Test fun heldAndRepeatedACannotActivateBeforeItsOneValidRelease() {
        show(); focus("action")
        send(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A)
        send(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, repeat = 1)
        row("action").assertIsOff()
        assertEquals(0, fixture.receiptCount())
        send(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A)
        saved(); row("action").assertIsOn()
        assertEquals(1, fixture.receiptCount())
    }

    @Test fun canonicalRowKeysKeepFocusAndChoiceOnTheSameGenreAcrossReordering() {
        val session = fixture.session(workspace)
        val rows = mutableStateOf(GenreLabels.rows.filter { it.id in setOf("action", "adventure", "racing") })
        ui.activity.setContent { GenreChoices(theme, session, rememberLazyListState(), Modifier, rows.value) }
        row("action").performClick()
        fixture.settled(session)
        row("action").performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        ui.runOnIdle { rows.value = rows.value.reversed() }
        row("action").assertIsOn().assertIsFocused()
        row("racing").assertIsOff()
        assertEquals(1, fixture.receiptCount())
    }

    @Test fun activityRecreationKeepsTheRealOwnerAndBoundCloseFallback() {
        workspace = ui.runOnUiThread {
            ViewModelProvider(ui.activity, GenreWorkspace.factory(fixture.context))[GenreWorkspace::class.java]
        }
        activityOwner = true
        show()
        row("action").performClick(); saved()
        ui.activityRule.scenario.recreate()
        val restored = ui.runOnUiThread {
            ViewModelProvider(ui.activity, GenreWorkspace.factory(fixture.context))[GenreWorkspace::class.java]
        }
        assertSame("Configuration recreation retains the actual activity ViewModel", workspace, restored)
        show()
        ui.onNodeWithTag("genre-close").assertIsFocused()
        row("action").assertIsOn()
        assertEquals(1, fixture.receiptCount())
    }

    @Test fun recoveredVisibleCanonicalRowRegainsFocusWithoutReplayingItsUnsavedSelection() {
        val draft = checkNotNull(GenreDraft.create(fixture.identity(), 0, listOf("action"),
            focusId = "compilation", firstId = "compilation"))
        val saved = SavedStateHandle(mapOf(GenreWorkspace.RECOVERY_KEY to GenreRecovery.encode(listOf(draft))))
        workspace = fixture.workspace(saved)
        show()
        row("compilation").assertIsFocused().assertIsOff()
        ui.onNodeWithText(text(R.string.genre_recovered)).assertIsEnabled()
        assertEquals(listOf("action"), fixture.session(workspace).state.value.desired)
        assertEquals("Focus restoration never submits an unsaved selection", 0, fixture.receiptCount())
        ui.onNodeWithTag("genre-close").performSemanticsAction(SemanticsActions.RequestFocus) { assertTrue(it()) }
        scrollTo("action")
        scrollTo("compilation")
        ui.onNodeWithTag("genre-close").assertIsFocused()
        assertEquals("Close focus replaces the old row in the recovery snapshot", GenreDraft.CLOSE,
            fixture.session(workspace).snapshot()?.focusId)
    }

    @Test fun theLastCanonicalGenreRemainsReachableAndSelectedAfterScrollingAwayAndBack() {
        show(1.3f)
        scrollTo("compilation"); row("compilation").performClick(); saved()
        scrollTo("action"); row("action").assertIsOff()
        scrollTo("compilation"); row("compilation").assertIsOn()
        capture("large-last-row")
    }

    private fun focus(id: String) {
        row(id).performSemanticsAction(SemanticsActions.RequestFocus) { assertTrue("Keyboard focus accepted", it()) }
        ui.waitForIdle()
        row(id).assertIsFocused()
    }

    /** Injects into this actual dialog Window callback, including flags that shell `input keyevent` cannot retain. */
    private fun send(action: Int, code: Int, repeat: Int = 0, flags: Int = 0) {
        val now = SystemClock.uptimeMillis()
        ui.runOnIdle {
            val window = WindowInspector.getGlobalWindowViews().mapNotNull { dialogWindow(it) }.single()
            window.callback.dispatchKeyEvent(KeyEvent(now - 80, now, action, code, repeat, 0, -1, 0,
                flags, InputDevice.SOURCE_KEYBOARD))
        }
        ui.waitForIdle()
    }

    private fun dialogWindow(view: View): Window? {
        if (view is DialogWindowProvider) return view.window
        return (view as? ViewGroup)?.let { group ->
            (0 until group.childCount).firstNotNullOfOrNull { dialogWindow(group.getChildAt(it)) }
        }
    }

    /** Opt-in original physical screenshots from the actual installed composition, never design renders. */
    private fun capture(label: String) {
        if (InstrumentationRegistry.getArguments().getString("captureGenreEditorFrames") != "true") return
        val frame = instrumentation.uiAutomation.takeScreenshot()
        assertNotNull("An actual window screenshot was captured", frame)
        val image = checkNotNull(frame)
        val directory = File(instrumentation.targetContext.cacheDir, "genre-editor-frames").also { it.mkdirs() }
        try {
            File(directory, "$label.png").outputStream().use {
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        }
        finally { image.recycle() }
    }
}
