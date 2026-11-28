/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.Arrangement
import com.goldenageretro.hardware.ArrangementCodec
import com.goldenageretro.hardware.CapabilityObservation
import com.goldenageretro.hardware.ContentRoles
import com.goldenageretro.hardware.DisplaySignature
import com.goldenageretro.hardware.Label
import com.goldenageretro.hardware.Observed
import com.goldenageretro.hardware.PhysicalLayout
import com.goldenageretro.hardware.UsableSurfaces
import com.goldenageretro.launcher.hardware.AndroidCapabilityObserver
import com.goldenageretro.persistence.DisplayArrangementRecord
import com.goldenageretro.persistence.DisplayArrangementResult
import com.goldenageretro.persistence.DisplayArrangements
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.ThemeResolver
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Arrange your screens remembers a kept layout only on the store's exact receipt (baseline 164; INV-19/21/22/23/24/40/
 * 48/49/51/52/65/66/69/89/90/91/92/96/127/129/130/288/321/329/330): the real page with a real overlay second screen and
 * the app's own store. Until the receipt the previous layout stays in use and the page says Remembering; a competing
 * write, a reused operation, a lost reply, an unreadable or malformed saved layout and storage that is not ready are
 * each said truthfully and never shown as remembered; nothing is sent twice; a screen that leaves ends its owner, and
 * nothing that finishes for it later changes the page; Check again only reads.
 *
 * Runs only in Sol's disposable qualification clone, with the shared overlay helper restoring the screens after every
 * method. Each method gives the two screens fresh names ("164|" plus a random fixture UUID), so its saved layouts are
 * its own (at most three records), and deletes nothing. The store is never replaced: openStore and beforeConfirm only
 * count, hold, fail an open, or write through the real public store first. Expected layouts, revisions and texts are
 * written here. Not covered: a press on the second screen's own Keep (no tool here reaches that window), real
 * coroutine cancellation by the system, process death, controllers, pixels and physical devices.
 */
@RunWith(AndroidJUnit4::class)
class ScreenSetupAcknowledgementTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val now = AtomicLong(1_000_000)
    private val confirms = AtomicInteger()
    private val opens = AtomicInteger()
    private val sent = AtomicReference<ArrangementRequest?>(null)
    private val tag = UUID.randomUUID().toString()

    @After fun removeOverlay() { OverlayScreens.remove() }

    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
    }

    private fun displays() = AndroidCapabilityObserver(context).observe().displays.size

    private fun overlayOn() {
        shell("settings put global overlay_display_devices 1280x720/213")
        ui.waitUntil(10_000) { displays() >= 2 }
    }

    /** The real observation with this method's own names, so its configuration is fresh and its records its own. */
    private fun observed(): CapabilityObservation {
        val real = AndroidCapabilityObserver(context).observe()
        return real.copy(displays = real.displays.map {
            it.copy(name = Observed.Known("164|$tag|" + if (it.isDefault) "main" else "second"))
        })
    }

    private val labels: Map<Label, DisplaySignature> get() {
        val usable = UsableSurfaces.usable(observed())
        val first = usable.first { it.isDefault }
        val second = usable.first { it != first }
        return mapOf(Label.One to DisplaySignature.of(first), Label.Two to DisplaySignature.of(second))
    }

    /** This method's configuration, from its two named screens: an input identity, not an expectation. */
    private fun digest() = DisplayArrangements.configurationDigest(Arrangement.configurationKey(labels.values))

    private fun arrangement(layout: PhysicalLayout, games: Label, library: Label) =
        Arrangement(labels, layout, ContentRoles(games, library))

    /** What "2 is on top" with the default roles keeps: Two above One, games on Two, library on One. */
    private val twoOnTop get() = arrangement(PhysicalLayout.Vertical(Label.Two, Label.One), Label.Two, Label.One)
    private val oneOnTop get() = arrangement(PhysicalLayout.Vertical(Label.One, Label.Two), Label.One, Label.Two)
    private val sideBySide get() = arrangement(PhysicalLayout.SideBySide(Label.One, Label.Two), Label.One, Label.Two)

    private val realOpen: suspend (Context) -> DisplayArrangements =
        { opens.incrementAndGet(); DisplayArrangements.open(it) }

    private fun show(openStore: suspend (Context) -> DisplayArrangements = realOpen,
        fixture: suspend (ArrangementRequest) -> Unit = {}, narrow: Boolean = false) {
        val counted: suspend (ArrangementRequest) -> Unit = { request ->
            confirms.incrementAndGet()
            sent.set(request)
            fixture(request)
        }
        ui.activityRule.scenario.onActivity {
            it.setContent {
                Column((if (narrow) Modifier.width(NARROW_DP.dp) else Modifier).verticalScroll(rememberScrollState())) {
                    ScreenSetupPanel(theme, clock = { now.get() }, observe = ::observed, openStore = openStore,
                        beforeConfirm = counted)
                }
            }
        }
    }

    private fun text(id: Int) = context.getString(id)
    private fun present(id: Int) = ui.onAllNodesWithText(text(id)).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(id: Int) = ui.waitUntil(10_000) { present(id) }
    private fun press(id: Int) { ui.onNodeWithText(text(id)).performScrollTo().performClick() }

    /** Every answer the page can give after a Keep; Remembering is the only one that is not final. */
    private val answers = listOf(R.string.arrange_remembering, R.string.arrange_kept, R.string.arrange_not_remembered,
        R.string.arrange_unconfirmed, R.string.arrange_storage_not_ready, R.string.arrange_saved_unreadable,
        R.string.arrange_cannot_remember, R.string.arrange_restored)

    /** Waits for the page to give an answer, then asserts it is [expected]: a wrong one fails by name. */
    private fun shows(expected: Int) {
        val among = if (expected == R.string.arrange_remembering) answers else answers - R.string.arrange_remembering
        ui.waitUntil(10_000) { among.any(::present) }
        assertTrue("the page shows \"${text(expected)}\", not ${among.filter(::present).map(::text)}",
            present(expected))
    }

    private fun store() = runBlocking { DisplayArrangements.open(context) }
    /** The store's record for [d] (this method's configuration unless given while the second screen is away). */
    private fun saved(d: String = digest()): DisplayArrangementRecord? =
        runBlocking { DisplayArrangements.open(context).read(d) }

    private fun seed(encoded: String, previous: String?, revision: Long): DisplayArrangementRecord {
        val result = runBlocking { store().confirm(digest(), encoded, previous, revision, UUID.randomUUID()) }
        assertTrue("fixture: the seed is recorded: $result", result is DisplayArrangementResult.Recorded)
        return (result as DisplayArrangementResult.Recorded).record
    }

    /** "2 is on top", Keep (to preview), five seconds, then the timely Keep on the main screen. */
    private fun keepTwoOnTop() {
        waitFor(R.string.arrange_look)
        press(R.string.arrange_two_top)
        press(R.string.arrange_keep)
        waitFor(R.string.arrange_keep_question)
        now.addAndGet(5_000)
        press(R.string.arrange_keep)
    }

    private fun assertRecord(what: String, record: DisplayArrangementRecord?, kept: Arrangement, previous: String?,
        revision: Long) {
        assertTrue("$what exists", record != null)
        assertEquals("$what arrangement", kept, ArrangementCodec.decode(record!!.encoded))
        assertEquals("$what previous", previous, record.previousEncoded)
        assertEquals("$what revision", revision, record.revision)
    }

    private fun assertNotRemembered(why: String) =
        assertFalse("$why: never shown as remembered", present(R.string.arrange_kept))

    /** A write the fixture holds until released, so the page can be seen while it is Pending. */
    private fun held(): CompletableDeferred<Unit> = CompletableDeferred()

    /** The fixture commits the app's own exact request through the public store, then loses the reply. */
    private val commitThenLose: suspend (ArrangementRequest) -> Unit = { request ->
        val committed = DisplayArrangements.open(context).confirm(request.context.configurationDigest, request.encoded,
            request.previousEncoded, request.expectedRevision, request.operationId)
        assertTrue("fixture: the exact request is committed: $committed",
            committed is DisplayArrangementResult.Recorded)
        throw CancellationException("fixture: the reply is lost")
    }

    // ---- 01–02: remembered on the receipt ---------------------------------------------------------------------

    // 01
    @Test fun aTimelyKeepIsRememberedOnTheRealReceipt() {
        overlayOn()
        assertNull("precondition: nothing saved for these screens", saved())
        show()
        keepTwoOnTop()
        shows(R.string.arrange_kept)
        assertRecord("the saved layout", saved(), twoOnTop, null, 1)
        assertEquals("one confirm", 1, confirms.get())
    }

    // 02
    @Test fun theSavedLayoutAndUndoAreLoadedAndTheNextKeepFollowsThem() {
        overlayOn()
        val a = seed(ArrangementCodec.encode(oneOnTop), null, 0)
        val b = seed(ArrangementCodec.encode(twoOnTop), a.encoded, 1)
        show()
        waitFor(R.string.arrange_look)
        press(R.string.arrange_side)
        press(R.string.arrange_keep)
        waitFor(R.string.arrange_keep_question)
        now.addAndGet(5_000)
        press(R.string.arrange_keep)
        shows(R.string.arrange_kept)
        assertRecord("the saved layout", saved(), sideBySide, b.encoded, 3)
        assertEquals("one confirm", 1, confirms.get())
    }

    // ---- 03–05: Pending -----------------------------------------------------------------------------------------

    // 03
    @Test fun whileTheStoreAnswersThePageSaysRememberingAndTheOldRowStays() {
        overlayOn()
        val a = seed(ArrangementCodec.encode(oneOnTop), null, 0)
        val gate = held()
        try {
            show(fixture = { gate.await() })
            keepTwoOnTop()
            shows(R.string.arrange_remembering)
            assertTrue("the previous layout stays in use", present(R.string.arrange_remembering_body))
            assertNotRemembered("while pending")
            assertRecord("the old row", saved(), oneOnTop, null, 1)
            gate.complete(Unit)
            shows(R.string.arrange_kept)
            assertRecord("the saved layout", saved(), twoOnTop, a.encoded, 2)
        } finally { gate.complete(Unit) }
    }

    // 04
    @Test fun noSecondKeepIsOfferedOrSentWhileRemembering() {
        overlayOn()
        val gate = held()
        try {
            show(fixture = { gate.await() })
            keepTwoOnTop()
            ui.waitUntil(10_000) { confirms.get() == 1 }
            ui.waitForIdle()
            assertFalse("no Keep while remembering", present(R.string.arrange_keep))
            assertTrue("it says remembering", present(R.string.arrange_remembering))
            gate.complete(Unit)
            shows(R.string.arrange_kept)
            assertEquals("exactly one confirm", 1, confirms.get())
            assertRecord("the saved layout", saved(), twoOnTop, null, 1)
        } finally { gate.complete(Unit) }
    }

    // 05 (substitute for the second screen's own Keep, which no tool here can press: see the RETURN)
    @Test fun noUndoOrTryAgainIsOfferedWhileRemembering() {
        overlayOn()
        seed(ArrangementCodec.encode(oneOnTop), null, 0)
        val gate = held()
        try {
            show(fixture = { gate.await() })
            keepTwoOnTop()
            shows(R.string.arrange_remembering)
            assertFalse("no Undo while remembering", present(R.string.arrange_undo))
            assertFalse("no Try again while remembering", present(R.string.arrange_try_again))
            assertFalse("no Check again while remembering", present(R.string.arrange_check_again))
            assertRecord("the old row", saved(), oneOnTop, null, 1)
        } finally { gate.complete(Unit) }
    }

    // ---- 06–08: the store's other answers -----------------------------------------------------------------------

    // 06
    @Test fun aCompetingWriteIsNotRemembered() {
        overlayOn()
        show(fixture = { request ->
            val other = DisplayArrangements.open(context).confirm(request.context.configurationDigest,
                ArrangementCodec.encode(sideBySide), request.previousEncoded, request.expectedRevision,
                UUID.randomUUID())
            assertTrue("fixture: the competing write is recorded", other is DisplayArrangementResult.Recorded)
        })
        keepTwoOnTop()
        shows(R.string.arrange_not_remembered)
        assertTrue("the previous layout is still in use", present(R.string.arrange_not_remembered_body))
        assertTrue("Try again is offered", present(R.string.arrange_try_again))
        assertNotRemembered("after a conflict")
        assertRecord("the competing layout", saved(), sideBySide, null, 1)
    }

    // 07
    @Test fun aReusedOperationIsNotRemembered() {
        overlayOn()
        show(fixture = { request ->
            val other = DisplayArrangements.open(context).confirm(request.context.configurationDigest,
                ArrangementCodec.encode(sideBySide), request.previousEncoded, request.expectedRevision,
                request.operationId)
            assertTrue("fixture: the write under the same operation is recorded",
                other is DisplayArrangementResult.Recorded)
        })
        keepTwoOnTop()
        shows(R.string.arrange_not_remembered)
        assertNotRemembered("after an operation mismatch")
        val record = saved()
        assertRecord("the other layout", record, sideBySide, null, 1)
        assertEquals("under the app's own operation", sent.get()?.operationId, record?.operationId)
    }

    // 08
    @Test fun anExactEarlierRecordingIsAlreadyRecordedAndRemembered() {
        overlayOn()
        show(fixture = { request ->
            val first = DisplayArrangements.open(context).confirm(request.context.configurationDigest, request.encoded,
                request.previousEncoded, request.expectedRevision, request.operationId)
            assertTrue("fixture: the exact request is recorded first", first is DisplayArrangementResult.Recorded)
        })
        keepTwoOnTop()
        shows(R.string.arrange_kept)
        assertRecord("the saved layout, written once", saved(), twoOnTop, null, 1)
        assertEquals("one confirm from the app", 1, confirms.get())
    }

    // ---- 09–11: a lost reply and Check again --------------------------------------------------------------------

    // 09
    @Test fun aLostReplyIsUnconfirmedEvenThoughTheRowExists() {
        overlayOn()
        show(fixture = commitThenLose)
        keepTwoOnTop()
        shows(R.string.arrange_unconfirmed)
        assertTrue("the previous layout stays in use", present(R.string.arrange_unconfirmed_body))
        assertTrue("Check again is offered", present(R.string.arrange_check_again))
        assertNotRemembered("after a lost reply")
        assertRecord("the committed row", saved(), twoOnTop, null, 1)
    }

    // 10 (substitute for a late receipt, which the page has no route for: Check again is that route)
    @Test fun checkAgainWhenNothingWasWrittenIsNotRemembered() {
        overlayOn()
        show(fixture = { throw CancellationException("fixture: the reply is lost before any write") })
        keepTwoOnTop()
        shows(R.string.arrange_unconfirmed)
        press(R.string.arrange_check_again)
        ui.waitUntil(10_000) { !present(R.string.arrange_unconfirmed) }
        shows(R.string.arrange_not_remembered)
        assertNotRemembered("nothing was written")
        assertNull("still nothing saved", saved())
        assertEquals("one confirm attempt, no retry", 1, confirms.get())
        assertEquals("two reads: the first and Check again", 2, opens.get())
    }

    // 11 (substitute for a wrong-epoch completion, which only owner replacement produces: 12–15)
    @Test fun checkAgainThatCannotReadStaysUnconfirmed() {
        overlayOn()
        show(openStore = {
            if (opens.incrementAndGet() >= 2) error("fixture: the store cannot be read now")
            DisplayArrangements.open(it)
        }, fixture = commitThenLose)
        keepTwoOnTop()
        shows(R.string.arrange_unconfirmed)
        press(R.string.arrange_check_again)
        ui.waitUntil(10_000) { opens.get() >= 2 }
        ui.waitForIdle()
        assertTrue("still unconfirmed", present(R.string.arrange_unconfirmed))
        assertNotRemembered("a failed read")
        assertEquals("no retry", 1, confirms.get())
    }

    // ---- 12–15: screens that leave and come back ----------------------------------------------------------------

    // 12
    @Test fun aScreenThatLeavesEndsTheWriteInFlightsOwner() {
        overlayOn()
        val gate = held()
        try {
            show(fixture = { gate.await() })
            keepTwoOnTop()
            shows(R.string.arrange_remembering)
            val d = digest()
            OverlayScreens.remove()
            waitFor(R.string.arrange_unavailable)
            gate.complete(Unit)
            ui.waitUntil(10_000) { saved(d) != null }
            ui.waitForIdle()
            assertTrue("still unavailable", present(R.string.arrange_unavailable))
            assertNotRemembered("the old owner's write finished")
        } finally { gate.complete(Unit) }
    }

    // 13
    @Test fun returningScreensIgnoreTheOldOwnersLateWrite() {
        overlayOn()
        val gate = held()
        try {
            show(fixture = { if (confirms.get() == 1) gate.await() })
            keepTwoOnTop()
            shows(R.string.arrange_remembering)
            OverlayScreens.remove()
            waitFor(R.string.arrange_unavailable)
            overlayOn()
            press(R.string.arrange_try_again)
            waitFor(R.string.arrange_look)
            assertNull("the new owner read nothing saved", saved())
            gate.complete(Unit)
            ui.waitUntil(10_000) { saved() != null }
            ui.waitForIdle()
            assertNotRemembered("the old owner's late write")
            // The new owner's choice continues from what it read, so the store refuses it: no stale success.
            keepTwoOnTop()
            shows(R.string.arrange_not_remembered)
            assertRecord("only the old owner's row", saved(), twoOnTop, null, 1)
        } finally { gate.complete(Unit) }
    }

    // 14
    @Test fun returningScreensKeepFromTheirOwnFreshRead() {
        overlayOn()
        val d = digest()
        val gate = held()
        try {
            show(fixture = { if (confirms.get() == 1) gate.await() })
            keepTwoOnTop()
            shows(R.string.arrange_remembering)
            OverlayScreens.remove()
            waitFor(R.string.arrange_unavailable)
            gate.complete(Unit)
            ui.waitUntil(10_000) { saved(d) != null }
            overlayOn()
            val landed = saved(d)
            assertRecord("the old owner's row", landed, twoOnTop, null, 1)
            press(R.string.arrange_try_again)
            waitFor(R.string.arrange_look)
            press(R.string.arrange_side)
            press(R.string.arrange_keep)
            waitFor(R.string.arrange_keep_question)
            now.addAndGet(5_000)
            press(R.string.arrange_keep)
            shows(R.string.arrange_kept)
            assertRecord("kept from the fresh read", saved(d), sideBySide, landed?.encoded, 2)
        } finally { gate.complete(Unit) }
    }

    // 15
    @Test fun aDelayedFirstReadDoesNotDisturbTheNewOwner() {
        overlayOn()
        val gate = held()
        try {
            show(openStore = {
                if (opens.incrementAndGet() == 1) gate.await()
                DisplayArrangements.open(it)
            })
            waitFor(R.string.arrange_look)
            OverlayScreens.remove()
            waitFor(R.string.arrange_unavailable)
            overlayOn()
            press(R.string.arrange_try_again)
            ui.waitUntil(10_000) { opens.get() >= 3 }
            gate.complete(Unit)
            keepTwoOnTop()
            shows(R.string.arrange_kept)
            assertRecord("the saved layout", saved(), twoOnTop, null, 1)
            assertEquals("one confirm", 1, confirms.get())
        } finally { gate.complete(Unit) }
    }

    // ---- 16–19: nothing can be remembered ---------------------------------------------------------------------------

    private fun assertKeepRefusedWith(note: Int, before: DisplayArrangementRecord?) {
        keepTwoOnTop()
        ui.waitForIdle()
        assertTrue("the page says \"${text(note)}\"", present(note))
        assertTrue("the Keep question stays", present(R.string.arrange_keep_question))
        assertNotRemembered("nothing could be remembered")
        assertEquals("nothing was written", before, saved())
        assertEquals("no confirm", 0, confirms.get())
    }

    // 16
    @Test fun aStoreThatCannotOpenIsNotAnEmptyOne() {
        overlayOn()
        val a = seed(ArrangementCodec.encode(oneOnTop), null, 0)
        show(openStore = { error("fixture: the store cannot be opened") })
        assertKeepRefusedWith(R.string.arrange_saved_unreadable, a)
    }

    // 17
    @Test fun aMalformedSavedLayoutBlocksRemembering() {
        overlayOn()
        val bad = seed(MALFORMED, null, 0)
        show()
        assertKeepRefusedWith(R.string.arrange_saved_unreadable, bad)
    }

    // 18
    @Test fun aMalformedSavedUndoBlocksRemembering() {
        overlayOn()
        seed(ArrangementCodec.encode(oneOnTop), null, 0)
        val bad = seed(ArrangementCodec.encode(twoOnTop), MALFORMED, 1)
        show()
        assertKeepRefusedWith(R.string.arrange_saved_unreadable, bad)
    }

    // 19
    @Test fun storageThatIsNotReadyKeepsThePreview() {
        overlayOn()
        val gate = held()
        try {
            show(openStore = { gate.await(); DisplayArrangements.open(it) })
            assertKeepRefusedWith(R.string.arrange_storage_not_ready, null)
        } finally { gate.complete(Unit) }
    }

    // ---- 20–22: the preview's own end ----------------------------------------------------------------------------

    private fun previewThenEnd(end: () -> Unit) {
        overlayOn()
        show()
        waitFor(R.string.arrange_look)
        press(R.string.arrange_two_top)
        press(R.string.arrange_keep)
        waitFor(R.string.arrange_keep_question)
        end()
        shows(R.string.arrange_restored)
        assertNotRemembered("the preview ended")
        assertNull("nothing was written", saved())
        assertEquals("no confirm", 0, confirms.get())
    }

    /**
     * Keep pressed exactly [late] ms after the preview began: the page's own countdown is held still (the test clock is
     * not advanced) so the Keep itself, not the countdown, meets the deadline.
     */
    private fun keepAfter(late: Long) {
        ui.onNodeWithText(text(R.string.arrange_keep)).performScrollTo()
        ui.mainClock.autoAdvance = false
        now.addAndGet(late)
        ui.onNodeWithText(text(R.string.arrange_keep)).performClick()
        ui.mainClock.autoAdvance = true
    }

    // 20
    @Test fun aKeepAtTheDeadlineRestoresAndWritesNothing() {
        previewThenEnd { keepAfter(15_000) }
    }

    // 21
    @Test fun aLateKeepRestoresAndWritesNothing() {
        previewThenEnd { keepAfter(15_001) }
    }

    // 22
    @Test fun undoRestoresAndWritesNothing() {
        previewThenEnd { press(R.string.arrange_undo) }
    }

    // ---- 23–24: Check again, and a narrow page -------------------------------------------------------------------

    // 23
    @Test fun checkAgainReadsTheCommittedRowOnceAndSendsNothing() {
        overlayOn()
        show(fixture = commitThenLose)
        keepTwoOnTop()
        shows(R.string.arrange_unconfirmed)
        press(R.string.arrange_check_again)
        ui.waitUntil(10_000) { !present(R.string.arrange_unconfirmed) }
        shows(R.string.arrange_kept)
        assertEquals("no confirm or replay from the page", 1, confirms.get())
        assertEquals("two reads: the first and Check again", 2, opens.get())
        assertRecord("the committed row, unchanged", saved(), twoOnTop, null, 1)
    }

    private fun colourOf(value: String): Color {
        val node = ui.onNode(hasText(value), useUnmergedTree = true).fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        assertTrue("$value is laid out", layouts.isNotEmpty())
        return layouts.first().layoutInput.style.color
    }

    // 24
    @Test fun aNarrowPageShowsTheWholeStatusAndItsRecovery() {
        overlayOn()
        show(fixture = commitThenLose, narrow = true)
        keepTwoOnTop()
        shows(R.string.arrange_unconfirmed)
        for (id in listOf(R.string.arrange_unconfirmed, R.string.arrange_unconfirmed_body)) {
            ui.onNodeWithText(text(id)).performScrollTo().assertIsDisplayed()
            val width = ui.onNodeWithText(text(id)).fetchSemanticsNode().size.width
            val limit = with(ui.density) { NARROW_DP.dp.roundToPx() }
            assertTrue("${text(id)} fits the $NARROW_DP dp page: $width px", width <= limit)
        }
        assertEquals("the headline is the accent", Color(theme.color(ColorRole.ACCENT)),
            colourOf(text(R.string.arrange_unconfirmed)))
        assertEquals("the explanation is text", Color(theme.color(ColorRole.TEXT)),
            colourOf(text(R.string.arrange_unconfirmed_body)))
        ui.onNode(hasText(text(R.string.arrange_check_again)) and hasClickAction()).performScrollTo()
            .assertIsDisplayed()
        assertNotRemembered("a narrow unconfirmed page")
    }

    // ---- 25: a refused choice, Try again, a fresh read and an explicit new Keep (baseline 164 C1) ---------------

    // 25
    @Test fun afterAConflictTryAgainReadsAfreshAndAnExplicitKeepIsRemembered() {
        overlayOn()
        val competing = ArrangementCodec.encode(oneOnTop)
        show(fixture = { request ->
            if (confirms.get() == 1) {
                val other = DisplayArrangements.open(context).confirm(request.context.configurationDigest, competing,
                    request.previousEncoded, request.expectedRevision, UUID.randomUUID())
                assertTrue("fixture: the competing write is recorded", other is DisplayArrangementResult.Recorded)
            }
        })
        keepTwoOnTop()
        shows(R.string.arrange_not_remembered)
        assertRecord("the competing layout", saved(), oneOnTop, null, 1)
        press(R.string.arrange_try_again)
        waitFor(R.string.arrange_look)
        val reread = try {
            ui.waitUntil(10_000) { opens.get() >= 2 }
            true
        } catch (_: ComposeTimeoutException) {
            false
        }
        assertTrue("Try again reads the store afresh", reread)
        assertEquals("no retry of the refused choice", 1, confirms.get())
        press(R.string.arrange_side)
        press(R.string.arrange_keep)
        waitFor(R.string.arrange_keep_question)
        now.addAndGet(5_000)
        press(R.string.arrange_keep)
        shows(R.string.arrange_kept)
        assertRecord("the new choice, from the fresh read", saved(), sideBySide, competing, 2)
        assertEquals("one explicit new confirm", 2, confirms.get())
    }

    private companion object {
        const val NARROW_DP = 360
        /** Text the codec can never have produced: the store accepts it, the page must not read it as nothing saved. */
        const val MALFORMED = "164-not-an-arrangement"
    }
}
