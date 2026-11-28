/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.SystemClock
import android.graphics.Bitmap
import android.view.InputDevice
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.ProviderReferenceClear
import com.goldenageretro.persistence.SourceGameGenres
import com.goldenageretro.persistence.SourceGenreWrite
import com.goldenageretro.launcher.scrape.ScraperPage
import com.goldenageretro.theme.ThemeResolver
import java.util.UUID
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline440 installed Compose controls over the real accepted source facade and session: actual theme, real
 * D-pad KeyEvents into the activity window, real disposable store. Fault injection (gate, lost reply, failed read)
 * is the accepted probe's, labelled; no network, account or device setting.
 */
@RunWith(AndroidJUnit4::class)
class SourceGenreControlsTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var fixture: SourceGenreControlsFixture
    private val visible = mutableStateOf(true)
    private val refreshKey = mutableStateOf<Any?>(0)
    private var priorTouchMode = true

    @Before fun ownStoreAndKeyboardMode() {
        fixture = SourceGenreControlsFixture()
        ui.waitUntil(5_000) { ui.activity.hasWindowFocus() }
        priorTouchMode = ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode }
        instrumentation.setInTouchMode(false)
        instrumentation.waitForIdleSync()
        // An actual key enters keyboard mode in Compose too, as GenreEditorDialogTest establishes.
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        instrumentation.waitForIdleSync()
        ui.waitForIdle()
    }

    @After fun closeStore() {
        if (::fixture.isInitialized) {
            ui.runOnIdle { visible.value = false }
            ui.waitForIdle()
            fixture.close()
        }
        instrumentation.setInTouchMode(priorTouchMode)
        instrumentation.waitForIdleSync()
    }

    private fun text(id: Int) = fixture.store.context.getString(id)

    private fun show(scale: Float? = null, width: Dp? = null, scope: CoroutineScope? = null,
        access: SourceGenreControlAccess = fixture.probe) {
        ui.activity.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalContext provides fixture.store.context,
                LocalDensity provides Density(density.density, scale ?: density.fontScale)) {
                // The component flows inside its caller's scrolling pane. Keep that real viewport contract
                // for this standalone narrow/large-text case too (Odin API30 reproduced clipping).
                Box(if (width != null) Modifier.width(width).verticalScroll(rememberScrollState()) else Modifier.fillMaxWidth()) {
                    if (visible.value) {
                        if (scope != null) {
                            SourceGenreControls(theme, refreshKey.value, access = access, scope = scope)
                        } else {
                            SourceGenreControls(theme, refreshKey.value, access = access)
                        }
                    }
                }
            }
        }
        ui.waitForIdle()
    }

    private fun shown(id: Int) = ui.onAllNodesWithText(text(id)).fetchSemanticsNodes().isNotEmpty()
    private fun awaitText(id: Int) = ui.waitUntil(20_000) { shown(id) }
    private fun tagShown(tag: String) = ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    /** Places keyboard focus on [tag] through its semantics, as GenreEditorDialogTest does, then checks it. */
    private fun focus(tag: String) {
        ui.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.RequestFocus) {
            assertTrue("Keyboard focus accepted", it())
        }
        ui.waitForIdle()
        ui.onNodeWithTag(tag).assertIsFocused()
    }

    /** A real D-pad KeyEvent from a D-pad source, injected into this activity's actual window callback. */
    private fun send(action: Int, code: Int) {
        val now = SystemClock.uptimeMillis()
        ui.runOnIdle {
            ui.activity.window.callback.dispatchKeyEvent(KeyEvent(now - 80, now, action, code, 0, 0, -1, 0, 0,
                InputDevice.SOURCE_DPAD))
        }
        ui.waitForIdle()
    }

    private fun press(code: Int) {
        send(KeyEvent.ACTION_DOWN, code)
        send(KeyEvent.ACTION_UP, code)
    }

    private fun isFocused(tag: String) = ui.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true))
        .fetchSemanticsNodes().any { node -> node.config.getOrElse(SemanticsProperties.TestTag) { "" } == tag }

    /** Moves focus with real D-pad keys only, right first and then down, until [tag] is focused; bounded. */
    private fun dpadTo(tag: String) {
        repeat(MAX_MOVES) {
            if (isFocused(tag)) return
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            if (isFocused(tag)) return
            press(KeyEvent.KEYCODE_DPAD_DOWN)
        }
        ui.onNodeWithTag(tag).assertIsFocused()
    }

    private fun activate(tag: String) {
        focus(tag)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
    }

    @Test fun openingShowsTheDisabledDefaultAndWritesNoPreferenceOrReceipt() {
        val receipts = fixture.receiptCount()
        show()
        awaitText(R.string.source_genres_current_off)
        assertTrue(tagShown(SOURCE_GENRES_ENABLE))
        assertFalse(tagShown(SOURCE_GENRES_DISABLE))
        assertTrue("no control on opening", fixture.probe.requests.isEmpty())
        assertEquals("no control receipt", receipts, fixture.receiptCount())
        val state = fixture.state()
        assertFalse(state.enabled)
        assertEquals("no source epoch was activated", 0L, state.sourceEpoch)
    }

    @Test fun dpadEnableThenDisableShowsTheFreshDurableState() {
        show()
        awaitText(R.string.source_genres_current_off)
        activate(SOURCE_GENRES_ENABLE)
        ui.waitUntil(20_000) { fixture.probe.replies.size == 1 && shown(R.string.source_genres_current_on) }
        assertTrue(fixture.probe.replies.single() is SourceGenreWrite.Durable)
        assertTrue(fixture.state().authorized)
        assertTrue(shown(R.string.source_genres_status_saved))
        activate(SOURCE_GENRES_DISABLE)
        ui.waitUntil(20_000) { fixture.probe.replies.size == 2 && shown(R.string.source_genres_current_off) }
        assertEquals(listOf(true, false), fixture.probe.requests.map { it.enabled })
        assertFalse(fixture.state().enabled)
    }

    @Test fun aPendingChoiceIsShownApartFromTheVerifiedCurrentSetting() {
        show()
        awaitText(R.string.source_genres_current_off)
        val gate = CompletableDeferred<Unit>()
        fixture.probe.gate = gate
        activate(SOURCE_GENRES_ENABLE)
        ui.waitUntil(20_000) { fixture.probe.entered.value >= 1 && shown(R.string.source_genres_status_pending) }
        assertTrue("current stays the verified read", shown(R.string.source_genres_current_off))
        assertFalse(shown(R.string.source_genres_current_on))
        assertTrue(shown(R.string.source_genres_desired_on))
        assertFalse(shown(R.string.source_genres_status_saved))
        gate.complete(Unit)
        ui.waitUntil(20_000) { fixture.probe.replies.size == 1 && shown(R.string.source_genres_current_on) }
        assertFalse(shown(R.string.source_genres_desired_on))
    }

    @Test fun aLostReplyIsUncertainOffersOnlyTheExactRetryAndIsNeverShownSaved() {
        show()
        awaitText(R.string.source_genres_current_off)
        fixture.probe.loseNextReply = true
        activate(SOURCE_GENRES_ENABLE)
        ui.waitUntil(20_000) { fixture.probe.replies.size == 1 && shown(R.string.source_genres_status_uncertain) }
        assertFalse(shown(R.string.source_genres_status_saved))
        assertTrue(tagShown(SOURCE_GENRES_RETRY))
        activate(SOURCE_GENRES_RETRY)
        ui.waitUntil(20_000) { fixture.probe.replies.size == 2 && shown(R.string.source_genres_status_saved) }
        assertSame("the retry resent the same frozen command", fixture.probe.requests[0], fixture.probe.requests[1])
        assertFalse(tagShown(SOURCE_GENRES_RETRY))
        assertTrue(shown(R.string.source_genres_current_on))
    }

    @Test fun anUnknownCurrentSettingIsNeverShownAsOff() {
        fixture.probe.failReads = true
        show()
        ui.waitUntil(20_000) { fixture.probe.reads.value >= 1 && shown(R.string.source_genres_current_unknown) }
        assertFalse(shown(R.string.source_genres_current_off))
        assertFalse(tagShown(SOURCE_GENRES_ENABLE))
        assertFalse(tagShown(SOURCE_GENRES_DISABLE))
        assertTrue(shown(R.string.source_genres_status_unreadable))
        fixture.probe.failReads = false
        activate(SOURCE_GENRES_REFRESH)
        awaitText(R.string.source_genres_current_off)
        assertTrue(fixture.probe.requests.isEmpty())
    }

    @Test fun aRevokedSignInShowsUnavailableAndIsNeverReenabled() {
        val reference = fixture.store.syntheticReference()
        runBlocking { fixture.store.configure(reference) }
        show()
        awaitText(R.string.source_genres_current_off)
        activate(SOURCE_GENRES_ENABLE)
        ui.waitUntil(20_000) { fixture.probe.replies.size == 1 && shown(R.string.source_genres_current_on) }
        assertEquals(ProviderReferenceClear.Cleared, runBlocking {
            fixture.store.store.clearCredentialReference(SourceGameGenres.PROVIDER, reference)
        })
        ui.runOnIdle { refreshKey.value = 1 }
        awaitText(R.string.source_genres_current_unavailable)
        assertFalse(shown(R.string.source_genres_current_on))
        assertFalse("no automatic re-enable action", tagShown(SOURCE_GENRES_ENABLE))
        assertTrue(tagShown(SOURCE_GENRES_DISABLE))
        assertEquals("a refresh never submits", 1, fixture.probe.requests.size)
        assertFalse(fixture.state().authorized)
    }

    @Test fun aStaleRefusalIsExplainedAndOffersACheckButNoRetry() {
        val reference = fixture.store.syntheticReference()
        runBlocking { fixture.store.configure(reference) }
        show()
        awaitText(R.string.source_genres_current_off)
        val gate = CompletableDeferred<Unit>()
        fixture.probe.gate = gate
        activate(SOURCE_GENRES_ENABLE)
        ui.waitUntil(20_000) { fixture.probe.entered.value >= 1 }
        runBlocking { fixture.store.configure(reference, label = "Synthetic relabel") }
        gate.complete(Unit)
        ui.waitUntil(20_000) { fixture.probe.replies.size == 1 && shown(R.string.source_genres_refused_changed) }
        assertTrue(fixture.probe.replies.single() is SourceGenreWrite.Refused)
        assertFalse("ordinary refusal is not an exact retry", tagShown(SOURCE_GENRES_RETRY))
        assertTrue(tagShown(SOURCE_GENRES_REFRESH))
        assertTrue(shown(R.string.source_genres_current_off))
        assertEquals("no automatic resend", 1, fixture.probe.requests.size)
        assertFalse(fixture.state().enabled)
    }

    @Test fun disposalWithALongerOwnerLetsAdmittedWorkFinishAndChangesNothingLate() {
        show(scope = fixture.owner)
        awaitText(R.string.source_genres_current_off)
        val gate = CompletableDeferred<Unit>()
        fixture.probe.gate = gate
        activate(SOURCE_GENRES_ENABLE)
        ui.waitUntil(20_000) { fixture.probe.entered.value >= 1 }
        ui.runOnIdle { visible.value = false }
        ui.waitForIdle()
        assertFalse(tagShown(SOURCE_GENRES_TAG))
        val reads = fixture.probe.reads.value
        gate.complete(Unit)
        ui.waitUntil(20_000) { fixture.probe.replies.size == 1 && fixture.probe.reads.value > reads }
        ui.waitForIdle()
        assertTrue("admitted work completed", fixture.state().enabled)
        assertFalse("a late reply never re-composes the closed control", tagShown(SOURCE_GENRES_TAG))
        assertEquals(1, fixture.probe.requests.size)
        ui.runOnIdle { visible.value = true }
        awaitText(R.string.source_genres_current_on)
        assertFalse(shown(R.string.source_genres_status_saved))
    }

    @Test fun disposalWithTheCompositionScopeCancelsUnadmittedWorkWithoutWriting() {
        show()
        awaitText(R.string.source_genres_current_off)
        val gate = CompletableDeferred<Unit>()
        fixture.probe.gate = gate
        activate(SOURCE_GENRES_ENABLE)
        ui.waitUntil(20_000) { fixture.probe.entered.value >= 1 }
        ui.runOnIdle { visible.value = false }
        ui.waitForIdle()
        gate.complete(Unit)
        ui.waitForIdle()
        assertEquals("the cancelled caller never reached the real writer", 0, fixture.probe.returned.value)
        assertFalse(fixture.state().enabled)
        assertFalse(tagShown(SOURCE_GENRES_TAG))
    }

    @Test fun aChangedRefreshKeyReadsTheCurrentSettingWithoutSubmitting() {
        show()
        awaitText(R.string.source_genres_current_off)
        assertTrue(runBlocking { fixture.store.preference(true) } is SourceGenreWrite.Durable)
        ui.waitForIdle()
        assertTrue("no read happens without a key change", shown(R.string.source_genres_current_off))
        ui.runOnIdle { refreshKey.value = 1 }
        awaitText(R.string.source_genres_current_on)
        assertTrue(fixture.probe.requests.isEmpty())
    }

    @Test fun everyActionIsReachableByDpadOnANarrowLargeTextLayout() {
        show(scale = 2f, width = NARROW_WIDTH)
        awaitText(R.string.source_genres_current_off)
        fixture.probe.loseNextReply = true
        activate(SOURCE_GENRES_ENABLE)
        ui.waitUntil(20_000) { fixture.probe.replies.size == 1 && shown(R.string.source_genres_status_uncertain) }
        val actions = listOf(SOURCE_GENRES_DISABLE, SOURCE_GENRES_RETRY, SOURCE_GENRES_REFRESH)
        actions.forEach { assertTrue(it, tagShown(it)) }
        focus(actions.first())
        actions.drop(1).forEach { dpadTo(it) }
        val container = ui.onNodeWithTag(SOURCE_GENRES_TAG).fetchSemanticsNode()
        val width = with(Density(ui.activity)) { NARROW_WIDTH.toPx() }
        val boxes = actions.map { tag ->
            val node = ui.onNodeWithTag(tag).fetchSemanticsNode()
            val left = node.positionInRoot.x
            val top = node.positionInRoot.y
            val right = left + node.size.width
            val bottom = top + node.size.height
            assertTrue("$tag starts inside the narrow layout", left >= 0f)
            assertTrue("$tag ends inside the narrow layout: $right > $width", right <= width + 1f)
            assertTrue("$tag is inside the control vertically",
                top >= container.positionInRoot.y && bottom <= container.positionInRoot.y + container.size.height + 1f)
            floatArrayOf(left, top, right, bottom)
        }
        for (a in boxes.indices) for (b in boxes.indices) if (a < b) {
            val (x, y) = boxes[a] to boxes[b]
            val overlap = x[0] < y[2] && y[0] < x[2] && x[1] < y[3] && y[1] < x[3]
            assertFalse("${actions[a]} and ${actions[b]} do not overlap", overlap)
        }
        ui.onNodeWithText(text(R.string.source_genres_retry)).assertExists()
    }

    // Root C1 appended proofs: busy-session refresh key, signed-out Off availability, CAPACITY wording.

    @Test fun aRefreshKeyChangedWhileTheInitialReadIsHeldReadsTheNewStateWithoutAControl() {
        val held = SnapshotHeldAccess(fixture.probe)
        val gate = CompletableDeferred<Unit>()
        held.holdNext = gate
        show(access = held)
        ui.waitUntil(20_000) { held.held.value }
        val old = checkNotNull(held.heldSnapshot)
        assertFalse("the held read is the old state", old.enabled)
        assertTrue(runBlocking { fixture.store.preference(true) } is SourceGenreWrite.Durable)
        ui.runOnIdle { refreshKey.value = 1 }
        ui.waitForIdle()
        gate.complete(Unit)
        ui.waitUntil(20_000) { held.reads.value >= 2 && shown(R.string.source_genres_current_on) }
        assertFalse("the old delivered read is not what stays shown", shown(R.string.source_genres_current_off))
        assertTrue("a refresh never submits a control", fixture.probe.requests.isEmpty())
        assertTrue(fixture.state().enabled)
    }

    @Test fun aRefreshKeyChangedDuringAHeldControlReadsTheRevokedStateAfterIt() {
        val reference = fixture.store.syntheticReference()
        runBlocking { fixture.store.configure(reference) }
        show()
        awaitText(R.string.source_genres_current_off)
        val gate = CompletableDeferred<Unit>()
        fixture.probe.gate = gate
        activate(SOURCE_GENRES_ENABLE)
        ui.waitUntil(20_000) { fixture.probe.entered.value >= 1 }
        assertEquals(ProviderReferenceClear.Cleared, runBlocking {
            fixture.store.store.clearCredentialReference(SourceGameGenres.PROVIDER, reference)
        })
        ui.runOnIdle { refreshKey.value = 1 }
        ui.waitForIdle()
        gate.complete(Unit)
        ui.waitUntil(20_000) {
            fixture.probe.replies.size == 1 && shown(R.string.source_genres_current_off_unavailable)
        }
        assertTrue(fixture.probe.replies.single() is SourceGenreWrite.Refused)
        assertFalse("no usable Turn on after sign-out", tagShown(SOURCE_GENRES_ENABLE))
        assertEquals(1, fixture.probe.requests.size)
        assertFalse(fixture.state().enabled)
    }

    @Test fun aSignedOutOffSourceOffersNoTurnOnUntilRestoredAndRefreshed() {
        val reference = fixture.store.syntheticReference()
        runBlocking { fixture.store.configure(reference) }
        assertEquals(ProviderReferenceClear.Cleared, runBlocking {
            fixture.store.store.clearCredentialReference(SourceGameGenres.PROVIDER, reference)
        })
        show()
        awaitText(R.string.source_genres_current_off_unavailable)
        assertFalse(shown(R.string.source_genres_current_off))
        assertFalse("no misleading Turn on", tagShown(SOURCE_GENRES_ENABLE))
        assertFalse(tagShown(SOURCE_GENRES_DISABLE))
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue("a D-pad press cannot submit anything here", fixture.probe.requests.isEmpty())
        runBlocking { fixture.store.configure(fixture.store.syntheticReference()) }
        ui.runOnIdle { refreshKey.value = 1 }
        awaitText(R.string.source_genres_current_off)
        assertTrue(tagShown(SOURCE_GENRES_ENABLE))
        assertTrue("restoration never enables by itself", fixture.probe.requests.isEmpty())
        assertFalse(fixture.state().enabled)
        activate(SOURCE_GENRES_ENABLE)
        ui.waitUntil(20_000) { fixture.probe.replies.size == 1 && shown(R.string.source_genres_current_on) }
        assertEquals(listOf(true), fixture.probe.requests.map { it.enabled })
    }

    /** PROJECTION TEST (labelled): a pure content view, not store behavior; real-store tests cover writes. */
    @Test fun aCapacityRefusalProjectsTheLimitWordingAndNeverSaved() {
        var calls = 0
        val view = SourceGenreControlView(SourceGenrePreference(enabled = false, authorized = false, canEnable = true,
            everConfigured = false), desired = true, status = SourceGenreControlStatus.Refused(
            UUID.fromString("f4f4f4f4-0000-4000-8000-000000000440"), SourceGenreWrite.Reason.CAPACITY))
        ui.activity.setContent {
            CompositionLocalProvider(LocalContext provides fixture.store.context) {
                SourceGenreControlsContent(theme, view, onEnable = { calls++ }, onDisable = { calls++ },
                    onRetry = { calls++ }, onRefresh = { calls++ })
            }
        }
        ui.waitForIdle()
        assertTrue(shown(R.string.source_genres_refused_limit))
        assertFalse("a refusal is never an acknowledgment", shown(R.string.source_genres_status_saved))
        assertFalse(tagShown(SOURCE_GENRES_RETRY))
        assertTrue(tagShown(SOURCE_GENRES_REFRESH))
        assertTrue(shown(R.string.source_genres_current_off))
        assertTrue(shown(R.string.source_genres_desired_on))
        assertEquals("rendering calls no action", 0, calls)
    }

    /** Root: returning to the old key discards its superseded ticket; using that key again needs a new read. */
    @Test fun aKeyReusedAfterRevertingCannotBorrowAnEarlierFreshRead() {
        val held = SnapshotHeldAccess(fixture.probe)
        val gate = CompletableDeferred<Unit>()
        held.holdNext = gate
        show(access = held)
        ui.waitUntil(20_000) { held.held.value }
        assertTrue(runBlocking { fixture.store.preference(true) } is SourceGenreWrite.Durable)
        ui.runOnIdle { refreshKey.value = 1 }
        ui.waitForIdle()
        ui.runOnIdle { refreshKey.value = 0 }
        ui.waitForIdle()
        gate.complete(Unit)
        ui.waitUntil(20_000) { held.reads.value >= 2 && shown(R.string.source_genres_current_on) }
        assertTrue(runBlocking { fixture.store.preference(false) } is SourceGenreWrite.Durable)
        ui.runOnIdle { refreshKey.value = 1 }
        try {
            ui.waitUntil(20_000) { held.reads.value >= 3 && shown(R.string.source_genres_current_off) }
        } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("Reused key requires a new read and current Off; reads=${held.reads.value}, off=${shown(R.string.source_genres_current_off)}", failure)
        }
        assertFalse(shown(R.string.source_genres_current_on))
        assertTrue("a key change only reads", fixture.probe.requests.isEmpty())
        assertFalse(fixture.state().enabled)
    }

    /** Root projection guard: directly assert unknown/current and uncertain/outcome without a completion waiter. */
    @Test fun unknownAndUncertainProjectionNeverClaimsOffOrSaved() {
        val view = mutableStateOf(SourceGenreControlView(current = null, desired = null,
            status = SourceGenreControlStatus.StorageUnavailable))
        ui.activity.setContent {
            CompositionLocalProvider(LocalContext provides fixture.store.context) {
                SourceGenreControlsContent(theme, view.value, onEnable = {}, onDisable = {}, onRetry = {}, onRefresh = {})
            }
        }
        ui.waitForIdle()
        assertTrue("unknown is rendered explicitly", shown(R.string.source_genres_current_unknown))
        assertFalse("unknown is not Off", shown(R.string.source_genres_current_off))
        ui.runOnIdle { view.value = SourceGenreControlView(SourceGenrePreference(false, false, true, false), true,
            SourceGenreControlStatus.Uncertain(UUID.fromString("f4f4f4f4-0000-4000-8000-000000000441"))) }
        ui.waitForIdle()
        assertTrue("uncertain is rendered explicitly", shown(R.string.source_genres_status_uncertain))
        assertFalse("uncertain is never Saved", shown(R.string.source_genres_status_saved))
        assertTrue(shown(R.string.source_genres_current_off))
        assertTrue(shown(R.string.source_genres_desired_on))
    }

    /** Root integration: the real account pane keeps recovery visible and scrolls to the controller action. */
    @Test fun theAccountPaneKeepsRecoveryVisibleAndDpadCanReachTheSourceControl() {
        accountPane(width = null, scale = 1f, frame = "account-normal")
    }

    @Test fun theNarrowLargeTextAccountPaneKeepsRecoveryAndSourceActionsInsideTheViewport() {
        accountPane(width = NARROW_WIDTH, scale = 1.3f, frame = "account-narrow-large")
    }

    private fun accountPane(width: Dp?, scale: Float, frame: String) {
        val account = ScraperLoginFixture()
        try {
            val access = SourceGenreControlAccess.open(account.context)
            val before = runBlocking { access.state() }
            ui.activity.setContent {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalContext provides account.context,
                    LocalDensity provides Density(density.density, scale)) {
                    Box(if (width == null) Modifier.fillMaxSize() else Modifier.width(width).fillMaxSize()) {
                        ScraperPage(theme, account.login)
                    }
                }
            }
            val signIn = account.context.getString(R.string.scraper_sign_in)
            val signOut = account.context.getString(R.string.scraper_sign_out)
            ui.waitUntil(20_000) { tagShown(SOURCE_GENRES_ENABLE) && ui.onAllNodesWithText(signOut).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(signIn).assertIsDisplayed()
            ui.onNodeWithText(signOut).assertIsDisplayed()
            assertEquals("opening the actual account pane submits no preference", before, runBlocking { access.state() })
            ui.onNodeWithText(signIn).performSemanticsAction(SemanticsActions.RequestFocus) { assertTrue(it()) }
            ui.waitForIdle()
            var moves = 0
            while (!isFocused(SOURCE_GENRES_ENABLE) && moves++ < 10) press(KeyEvent.KEYCODE_DPAD_UP)
            // The source action follows the account fields in content order; also traverse down from the first field.
            moves = 0
            while (!isFocused(SOURCE_GENRES_ENABLE) && moves++ < 10) press(KeyEvent.KEYCODE_DPAD_DOWN)
            assertTrue("real D-pad traversal enters the source controls from the account footer", isFocused(SOURCE_GENRES_ENABLE))
            ui.onNodeWithTag(SOURCE_GENRES_ENABLE).assertIsDisplayed()
            val action = ui.onNodeWithTag(SOURCE_GENRES_ENABLE).fetchSemanticsNode()
            val viewport = ui.onMainRoot().fetchSemanticsNode()
            assertTrue("the full action fits horizontally", action.positionInRoot.x >= 0f &&
                action.positionInRoot.x + action.size.width <= viewport.size.width + 1f)
            assertTrue("the full action fits vertically", action.positionInRoot.y >= 0f &&
                action.positionInRoot.y + action.size.height <= viewport.size.height + 1f)
            ui.onNodeWithText(signIn).assertIsDisplayed()
            ui.onNodeWithText(signOut).assertIsDisplayed()
            // The pane holds a password, so its window is FLAG_SECURE (SecretWindow): Android 11 refuses the capture
            // (null) where later versions return it blanked (October 15, 2026: "Required value was null" on API 30).
            // Or, on a system that refuses the flag (the AYN Thor), the password field says so (INV-570).
            assertTrue("the account pane's window is secure, or its password field says it is not", ui.runOnUiThread {
                (ui.activity.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE) != 0
            } || ui.onAllNodesWithText(ui.activity.getString(R.string.secret_window_refused)).fetchSemanticsNodes().isNotEmpty())
            instrumentation.uiAutomation.takeScreenshot()?.let { image ->
                try {
                    val directory = File(instrumentation.targetContext.cacheDir, "genre440-visuals").apply { check(mkdirs() || isDirectory) }
                    File(directory, "$frame.png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                } finally { image.recycle() }
            }
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            awaitText(R.string.source_genres_current_on)
            assertTrue("only explicit controller activation writes", runBlocking { access.state() }.enabled)
        } finally {
            ui.activity.setContent {}
            ui.waitForIdle()
            runBlocking { account.observe(); account.finish() }
        }
    }

    private companion object {
        const val MAX_MOVES = 6
        val NARROW_WIDTH = 320.dp
    }
}
