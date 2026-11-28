/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.KeyEvent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.ManualReading.Reveal
import com.goldenageretro.launcher.ManualRevealInput.Frame
import com.goldenageretro.launcher.ManualSearchHarness.Companion.title
import com.goldenageretro.launcher.ManualSearchHarness.Companion.workspace
import com.goldenageretro.persistence.ManualAnchor
import com.goldenageretro.persistence.ManualPlace
import com.goldenageretro.persistence.ManualRestored
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Manual search field's own reveals are the app's own page movement, and the reader's movement during one is the
 * reader's from its first consumed delta (baseline 186; INV-20/21/91/96/129/332). Compose brings a focused field's
 * cursor into view when its text changes; after a typed search is Cleared with the field still focused (the path of
 * ManualSearchRaceTest 06), that reveal moves the page programmatically, so it is never counted as the reader's and
 * never replaces the remembered place. Caught in flight with the test clock paused, a real drag, mouse wheel,
 * accessibility scroll or key pre-empts it: every step's movement is accounted to exactly one owner, the app's reveal
 * moves the page no more from the reader's first delta, and the reader's place is kept. Leaving the Manual or typing
 * again ends or replaces the reveal in flight. An unmet in-flight prerequisite is BLOCKED, never a pass. Which
 * position the page shows while the keyboard is up stays a separate, blocked design question (Race06's first
 * assertion), only observed here. On the actual shell, Manual page, keeper and store, each case on its own slot.
 * Baseline 190: every case reaches Clear with no reader movement before its baseline, through two proven programmatic
 * preparations of the actual page and real taps on the field and on Clear ([typedWithTheBandPartlyAbove]):
 * component-integration setup that gives Clear's own reveal a real distance, never user navigation.
 */
@RunWith(AndroidJUnit4::class)
class ManualOwnRevealTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val manual = ManualSearchHarness(ui)
    private val input = ManualRevealInput(ui) { manual.reading }
    private val scanning = ManualAnchor("manual.scanning", 0)
    private val log = ManualDeltaLog(ui, { manual.reading })

    @After fun dispose() = manual.dispose()

    private fun storedIn(slot: UUID): ManualPlace? = (manual.stored(slot) as? ManualRestored.Place)?.place

    private fun status(keeper: ManualPlaceKeeper): ManualKeepStatus {
        var status: ManualKeepStatus? = null
        ui.runOnIdle { status = keeper.keep.value.status }
        return checkNotNull(status)
    }

    private fun page(): SemanticsNode =
        checkNotNull(manual.viewportOf(manual.field())) { "prerequisite: the Manual page scrolls" }

    /**
     * Race06's path up to Clear with no reader movement before the baseline (baseline 190). The harness's own typing
     * scrolls the field into view by `performScrollTo`, which reaches the page as the reader's scrolling by design
     * (pinned foundation 1.12.1: a semantics scroll is `UserInput`), so the keeper rightly kept that place; and with
     * Clear wholly in view the field's line is too (one band), so Clear's own reveal had nothing to move. Here two
     * proven, programmatic preparations of the actual page ([ManualPagePreparation]) stand instead, each writing no
     * place and counted as nobody's movement: the field's top brought to the page's top, then, once the page holds
     * still under the keyboard, half the field's line moved above it. Between them, one real finger tap on the field
     * asks for the keyboard (INV-307), and the words go in as before. Component-integration setup, never user
     * navigation.
     */
    private fun typedWithTheBandPartlyAbove(slot: UUID, keeper: ManualPlaceKeeper) {
        val prepare = ManualPagePreparation(ui, input, keeper) { storedIn(slot) }
        manual.show(place = ManualPlace(reading = scanning), keeper = keeper, workspace = slot)
        log.attach()
        log.mark("shown")
        manual.expect("prerequisite: the remembered topic is at the top") { manual.atTop(title("manual.scanning")) }
        prepare.move((manual.top(manual.field()) - manual.top(page())).toInt(), "the field's top at the page's top")
        log.mark("prepared: the field's top at the page's top")
        input.tap(manual.field())
        manual.await("a touch focuses the field") {
            manual.field().config.getOrNull(SemanticsProperties.Focused) == true
        }
        ui.onNode(hasContentDescription(ManualSearchHarness.FIELD)).performTextInput("folders")
        ui.waitForIdle()
        log.mark("typed")
        manual.expect("prerequisite: the topics' old layout is gone") { manual.rowTitles().isNotEmpty() }
        val height = prepare.awaitStableUnderTheKeyboard("after typing")
        val line = manual.field()
        val hide = (manual.top(line) - manual.top(page())).toInt() + line.size.height / 2
        assertTrue("prerequisite BLOCKED unless the page can move half the field's line above its top (needs " +
            "$hide, room ${prepare.room()}, viewport $height)", hide > 0 && prepare.room() >= hide)
        prepare.move(hide, "half the field's line above the page's top")
        assertEquals("prerequisite: the keyboard did not resize the page after the preparation", height,
            prepare.viewport())
        log.mark("prepared: half the field's line above the page's top")
    }

    /** The Clear button exactly as the harness's press(CLEAR) finds it. */
    private fun clearButton(): SemanticsNode = ui.onNode(hasText(ManualSearchHarness.CLEAR) and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).fetchSemanticsNode()

    /**
     * Clear, then the page settled with the keeper; returns the accounting just before Clear. 190: Clear is tapped for
     * real where it shows, never pressed through the harness's `performScrollTo` (the reader's scrolling by design).
     */
    private fun cleared(slot: UUID, keeper: ManualPlaceKeeper): Frame {
        typedWithTheBandPartlyAbove(slot, keeper)
        val before = input.frame()
        log.mark("baseline")
        input.tap(clearButton())
        log.mark("Clear tapped for real")
        manual.await("prerequisite: the reading page is shown again") { manual.drawn(title("manual.scanning")) }
        manual.await("prerequisite: the page and the keeper have settled") {
            !input.owner().scroll.isScrollInProgress && status(keeper) == ManualKeepStatus.Kept
        }
        ui.waitForIdle()
        return before
    }

    /** What was read while the clock still ran: the page, Clear and the Library tab. */
    private class Nodes(val page: SemanticsNode, val clear: SemanticsNode, val library: SemanticsNode)

    private fun nodes() = Nodes(page(), manual.label(ManualSearchHarness.CLEAR),
        ui.onNode(hasText(LIBRARY) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            .fetchSemanticsNode())

    /**
     * With the clock paused: Clear tapped for real, then frames until the field's own reveal is moving the page.
     * Returns the frames from the first one in flight (after any anchor applied at Clear's own pre-draw).
     */
    private fun revealInFlight(clear: SemanticsNode): List<Frame> {
        input.tap(clear)
        log.mark("Clear tapped for real")
        val start = input.frame()
        val caught = input.frames { it.revealing > 0 && it.own != start.own }
        val last = caught.last()
        assertTrue("prerequisite BLOCKED unless the field's own reveal is caught moving the page within " +
            "${ManualRevealInput.FRAMES} frames after Clear", last.revealing > 0 && last.own != start.own)
        return listOf(last)
    }

    /** The field's reveal caught in flight, then [act] by the reader, then frames until nothing is in flight. */
    private fun readerDuringTheReveal(slot: UUID, keeper: ManualPlaceKeeper,
        until: (Frame) -> Boolean = { it.revealing == 0 && !it.scrolling }, act: (Nodes) -> Unit): List<Frame> {
        typedWithTheBandPartlyAbove(slot, keeper)
        val shown = nodes()
        return input.paused {
            val inFlight = revealInFlight(shown.clear)
            act(shown)
            inFlight + input.frames(done = until)
        }
    }

    /** The reader's act during the reveal pre-empted it, owned the page from its first delta, and its place is kept. */
    private fun assertTheReadersOwn(what: String, slot: UUID, keeper: ManualPlaceKeeper, frames: List<Frame>) {
        input.assertAccounted("the field's reveal and the reader's $what", frames)
        input.assertTheReaderOwnsFromTheFirstDelta(what, frames)
        assertTrue("the reader's $what pre-empted the field's own reveal",
            frames.any { it.last == Reveal.Interrupted })
        ui.waitForIdle()
        manual.expect("the reader's own place from that $what is kept") {
            status(keeper) == ManualKeepStatus.Kept && storedIn(slot)?.reading != scanning
        }
    }

    // 01
    @Test fun aFocusedFieldsRevealAfterClearNeverReplacesTheRememberedPlace() =
        log.diagnosed("aFocusedFieldsRevealAfterClearNeverReplacesTheRememberedPlace") {
        val slot = workspace("reveal186.01")
        cleared(slot, manual.keeper(slot))
        println("186 observation: the remembered topic at the top after Clear: " +
            "${manual.atTop(title("manual.scanning"))}; scroll ${input.frame()}")
        assertEquals("the remembered reading place is still the scanning topic after Clear", scanning,
            storedIn(slot)?.reading)
    }

    // 02
    @Test fun theFieldsOwnRevealIsTheAppsMovementNotTheReaders() =
        log.diagnosed("theFieldsOwnRevealIsTheAppsMovementNotTheReaders") {
        val slot = workspace("reveal186.02")
        val before = cleared(slot, manual.keeper(slot))
        val after = input.frame()
        assertEquals("the field's own reveal is never counted as the reader's movement", before.moves, after.moves)
        assertEquals("none of the field's reveal is the reader's scrolling", before.reader, after.reader, 0f)
        assertTrue("prerequisite: the field's reveal passed through its own owner (${before.reveals} to " +
            "${after.reveals})", after.reveals > before.reveals)
        assertTrue("prerequisite: the field's own reveal moved the page (${before.own} to ${after.own})",
            after.own != before.own)
    }

    // 03
    @Test fun aDragDuringTheFieldsRevealIsTheReadersFromItsFirstDelta() =
        log.diagnosed("aDragDuringTheFieldsRevealIsTheReadersFromItsFirstDelta") {
        val slot = workspace("reveal186.03")
        val keeper = manual.keeper(slot)
        assertTheReadersOwn("drag", slot, keeper, readerDuringTheReveal(slot, keeper) { input.drag(it.page) })
    }

    // 04
    @Test fun aWheelDuringTheFieldsRevealIsTheReadersFromItsFirstDelta() =
        log.diagnosed("aWheelDuringTheFieldsRevealIsTheReadersFromItsFirstDelta") {
        val slot = workspace("reveal186.04")
        val keeper = manual.keeper(slot)
        assertTheReadersOwn("wheel", slot, keeper, readerDuringTheReveal(slot, keeper) { input.wheel(it.page) })
    }

    // 05
    @Test fun anAccessibilityScrollDuringTheFieldsRevealIsTheReadersFromItsFirstDelta() =
        log.diagnosed("anAccessibilityScrollDuringTheFieldsRevealIsTheReadersFromItsFirstDelta") {
        val slot = workspace("reveal186.05")
        val keeper = manual.keeper(slot)
        assertTheReadersOwn("accessibility scroll", slot, keeper,
            readerDuringTheReveal(slot, keeper) { input.accessibilityScroll(it.page) })
    }

    // 06
    @Test fun aKeyDuringTheFieldsRevealIsTheReadersFromItsFirstDelta() =
        log.diagnosed("aKeyDuringTheFieldsRevealIsTheReadersFromItsFirstDelta") {
        val slot = workspace("reveal186.06")
        val keeper = manual.keeper(slot)
        // 190 C3: a controller's D-pad key (a D-pad-sourced event of a real D-pad device), never a keyboard's arrow,
        // which the focused field keeps as text navigation by design (pinned interceptDPadAndMoveFocus).
        assertTheReadersOwn("D-pad key", slot, keeper, readerDuringTheReveal(slot, keeper) {
            log.mark("D-pad key from device ${input.dpad(KeyEvent.KEYCODE_DPAD_DOWN)}")
        })
    }

    // 07
    @Test fun leavingTheManualDuringTheFieldsRevealEndsItAtOnce() =
        log.diagnosed("leavingTheManualDuringTheFieldsRevealEndsItAtOnce") {
        val slot = workspace("reveal186.07")
        val frames = readerDuringTheReveal(slot, manual.keeper(slot), { !it.pageShown && it.revealing == 0 }) {
            input.tap(it.library)
        }
        val left = frames.indexOfFirst { !it.pageShown }
        assertTrue("prerequisite BLOCKED unless the Manual was left within ${ManualRevealInput.FRAMES} frames",
            left >= 0)
        assertTrue("the field's own reveal moves the page no more once the Manual is left",
            frames.drop(left).all { it.own == frames[left].own })
        assertEquals("no own reveal is left in flight after the Manual was left", 0, frames.last().revealing)
        assertTrue("the reveal in flight ended with the Manual (${frames.last().last})",
            frames.last().last == Reveal.Interrupted || frames.last().last == Reveal.Retired)
    }

    // 08
    @Test fun typingAgainDuringTheFieldsRevealReplacesTheOneInFlight() =
        log.diagnosed("typingAgainDuringTheFieldsRevealReplacesTheOneInFlight") {
        val slot = workspace("reveal186.08")
        val frames = readerDuringTheReveal(slot, manual.keeper(slot)) { input.key(KeyEvent.KEYCODE_S) }
        assertTrue("never more than one own reveal moves the page", frames.all { it.revealing <= 1 })
        assertTrue("the newer request ended the one in flight", frames.any { it.last == Reveal.Interrupted })
        assertTrue("prerequisite: typing asked for a newer reveal (${frames.first().reveals} to " +
            "${frames.last().reveals})", frames.last().reveals > frames.first().reveals)
        assertEquals("none of the replaced or newer reveal is the reader's scrolling", frames.first().reader,
            frames.last().reader, 0f)
    }

    private companion object {
        const val LIBRARY = "Library"
    }
}
