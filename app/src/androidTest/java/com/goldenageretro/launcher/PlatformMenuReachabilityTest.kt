/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.PlatformMenuHarness.Companion.LONG_NAME
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The platform menu's actions stay reachable and admit only what they did before (baseline 166;
 * INV-19/21/23/24/40/51/90/96): Cancel is pinned below the scrolling choices and always on screen; long names, short
 * spaces and twice-size text scroll to every choice; Scrape and Hide keep their existing admission; and showing,
 * recomposing, scrolling or moving focus never calls anything until a choice is explicitly pressed. The callbacks are
 * only counted: these are admission results, not a scrape or a durable hide. 20 and 21 need the twice-size, short
 * profile and say so by name; the rest hold in any profile.
 */
@RunWith(AndroidJUnit4::class)
class PlatformMenuReachabilityTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var menu: PlatformMenuHarness

    @Before fun ownOnlyDisposableInputs() { menu = PlatformMenuHarness(ui) }
    @After fun releaseOwnedInputs() { menu.close() }

    private val cancel get() = menu.string(R.string.scrape_cancel)
    private val scrape get() = menu.string(R.string.batch_scrape_all)
    private val hide get() = menu.string(R.string.batch_hide_platform)

    private fun ready(count: Int, title: String = PlatformMenuHarness.SHORT_NAME) {
        menu.show(menu.fresh(count), title)
        menu.await("the games without art are counted") { menu.drawn(menu.counts(count, count)) }
    }

    private fun press(label: String) {
        val target = ui.onNodeWithText(label)
        if (label != cancel) target.performScrollTo()
        target.performClick()
        ui.waitForIdle()
    }

    /** Cancel is on screen, inside the menu, and not part of the scrolling choices. */
    private fun assertCancelPinned(moment: String) {
        assertTrue("Cancel is outside the scrolling choices $moment",
            ui.onAllNodes(hasScrollAction() and hasAnyDescendant(hasText(cancel))).fetchSemanticsNodes().isEmpty())
        assertTrue("Cancel is on screen $moment", ui.onNodeWithText(cancel).isDisplayed())
        val node = ui.onNodeWithText(cancel).fetchSemanticsNode()
        assertTrue("Cancel lies inside the menu $moment",
            node.positionInRoot.y + node.size.height <= menu.card().size.height + PlatformMenuHarness.EDGE_PX)
    }

    private fun assertScrolls(what: String) {
        assertTrue("the menu's choices scroll", menu.scroller() != null)
        assertTrue("prerequisite: $what makes the choices scroll", menu.scrollRange() > 0f)
    }

    // 13
    @Test fun whileLoadingCancelDismissesOnceAndNothingElse() {
        menu.show(null)
        assertCancelPinned("while loading")
        press(cancel)
        assertEquals("Cancel dismisses once", 1, menu.dismissals.get())
        assertEquals("Cancel hides nothing", 0, menu.hides.get())
        assertEquals("Cancel scrapes nothing", 0, menu.scrapes.get())
    }

    // 14
    @Test fun onceLoadedCancelDismissesOnceAndNothingElse() {
        ready(2)
        assertCancelPinned("once loaded")
        press(cancel)
        assertEquals("Cancel dismisses once", 1, menu.dismissals.get())
        assertEquals("Cancel hides nothing", 0, menu.hides.get())
        assertEquals("Cancel scrapes nothing", 0, menu.scrapes.get())
    }

    // 15
    @Test fun whenEveryGameHasArtScrapeStartsNothing() {
        menu.show(menu.withArt(2))
        menu.await("both games are counted as having art") { menu.drawn(menu.counts(2, 0)) }
        press(scrape)
        assertEquals("every game has art: no scrape", 0, menu.scrapes.get())
        menu.assertNoCallbacks("after pressing Scrape with every game's art present")
    }

    // 16
    @Test fun whileLoadingHideHasNoAction() {
        menu.show(null)
        val node = ui.onNodeWithText(hide).fetchSemanticsNode()
        assertTrue("a loading platform's Hide has no action", node.config.getOrNull(SemanticsActions.OnClick) == null)
        press(hide)
        menu.assertNoCallbacks("after pressing a loading platform's Hide")
    }

    // 17
    @Test fun aReadyListHidesExactlyOnceWhenPressed() {
        ready(2)
        menu.assertNoCallbacks("before any press")
        press(hide)
        assertEquals("one explicit Hide", 1, menu.hides.get())
        assertEquals(0, menu.scrapes.get())
        assertEquals(0, menu.dismissals.get())
    }

    // 18
    @Test fun gamesWithoutArtScrapeExactlyOnceWhenPressed() {
        ready(2)
        menu.assertNoCallbacks("before any press")
        press(scrape)
        assertEquals("one explicit Scrape", 1, menu.scrapes.get())
        assertEquals(0, menu.hides.get())
        assertEquals(0, menu.dismissals.get())
    }

    // 19
    @Test fun aLongNameScrollsToHideWhileCancelStaysOnScreen() {
        ready(2, LONG_NAME.repeat(LONG_REPEATS))
        assertScrolls("the very long name")
        assertCancelPinned("with the choices at the top")
        ui.onNodeWithText(hide).performScrollTo()
        assertTrue("Hide is reached on screen", ui.onNodeWithText(hide).isDisplayed())
        assertTrue("the choices moved to reach it", menu.scrolled() > 0f)
        assertCancelPinned("with Hide scrolled into view")
        press(hide)
        assertEquals("one explicit Hide", 1, menu.hides.get())
        assertEquals(0, menu.dismissals.get())
        assertEquals(0, menu.scrapes.get())
    }

    // 20
    @Test fun aShortSpaceScrollsToTheKeysAndKeepsCancel() {
        val space = menu.space()
        assertTrue("prerequisite: twice-size text; font scale ${space.fontScale}", space.fontScale >= FONT_TWICE)
        ready(2)
        assertScrolls("the short space")
        val keys = menu.string(R.string.batch_menu_keys)
        ui.onNodeWithText(keys).performScrollTo()
        assertTrue("the key hint is reached on screen", ui.onNodeWithText(keys).isDisplayed())
        assertCancelPinned("with the key hint scrolled into view")
        press(cancel)
        assertEquals("Cancel dismisses once", 1, menu.dismissals.get())
        assertEquals(0, menu.hides.get())
        assertEquals(0, menu.scrapes.get())
    }

    // 21
    @Test fun twiceSizeTextWrapsEveryLineAndReachesHide() {
        val space = menu.space()
        assertTrue("prerequisite: twice-size text; font scale ${space.fontScale}", space.fontScale >= FONT_TWICE)
        assertTrue("prerequisite: a phone-width (< $PHONE_DP dp) space; ${space.widthDp} dp", space.widthDp < PHONE_DP)
        ready(MANY, LONG_NAME)
        assertWraps("the platform's name", menu.textNode(LONG_NAME))
        assertWraps("the ready counts", menu.textNode(menu.counts(MANY, MANY)))
        // A short label may fit one line even at twice size on a 360 dp phone; whole is the rule, wrapping only its
        // means (October 15, 2026: "Scrape all titles" fits one line here and failed every nightly as "wraps: 1
        // lines").
        menu.assertEntire("Scrape all titles", menu.textNode(scrape))
        val before = menu.string(R.string.batch_scrape_all_line_open, menu.numbers.format(MANY), MARK)
            .substringBefore(MARK)
        assertWraps("the request description", menu.textNode(before, partly = true))
        ui.onNodeWithText(hide).performScrollTo()
        menu.assertEntire("Hide platform", hide)
        menu.assertEntire("the Hide explanation", menu.string(R.string.batch_hide_platform_line))
        ui.onNodeWithText(menu.string(R.string.batch_menu_keys)).performScrollTo()
        menu.assertEntire("the key hint", menu.string(R.string.batch_menu_keys))
        assertCancelPinned("with twice-size text")
        ui.onNodeWithText(hide).performScrollTo()
        press(hide)
        assertEquals("one explicit Hide", 1, menu.hides.get())
        assertEquals(0, menu.scrapes.get())
        assertEquals(0, menu.dismissals.get())
    }

    private fun focused(label: String) =
        ui.onNodeWithText(label).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused) == true

    private fun assertWraps(what: String, node: SemanticsNode) {
        val laid = menu.assertEntire(what, node)
        assertTrue("$what wraps at twice size: ${laid.lineCount} lines", laid.lineCount > 1)
    }

    // 22 (D: a width change recreates MainActivity, which declares no configChanges; content change stands in)
    @Test fun theMenusWidthFollowsItsSpaceNotItsContent() {
        ready(2)
        val before = menu.card().size.width
        ui.runOnIdle { menu.name.value = LONG_NAME }
        menu.await("the long name is drawn") { menu.drawn(LONG_NAME) }
        assertEquals("a longer name keeps the menu's width", before, menu.card().size.width)
        ui.runOnIdle { menu.name.value = PlatformMenuHarness.SHORT_NAME }
        menu.await("the short name is drawn again") { menu.drawn(PlatformMenuHarness.SHORT_NAME) }
        assertEquals("a shorter name keeps the menu's width", before, menu.card().size.width)
        assertEquals("one menu throughout", 1, ui.onAllNodes(isDialog()).fetchSemanticsNodes().size)
        menu.assertNoCallbacks("after the content changed")
    }

    // 23
    @Test fun loadingThenReadyEnablesTheRightChoicesWithoutPressingThem() {
        menu.show(null)
        press(scrape)
        assertEquals("a loading platform's Scrape starts nothing", 0, menu.scrapes.get())
        ui.runOnIdle { menu.games.value = menu.fresh(2) }
        menu.await("the games without art are counted") { menu.drawn(menu.counts(2, 2)) }
        assertTrue("the ready list gives Hide its action",
            ui.onNodeWithText(hide).fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick) != null)
        menu.assertNoCallbacks("once the counts arrived")
        press(scrape)
        assertEquals("one explicit Scrape", 1, menu.scrapes.get())
        assertEquals(0, menu.hides.get())
        assertEquals(0, menu.dismissals.get())
    }

    // 24
    @Test fun showingScrollingAndFocusCallNothingUntilAPress() {
        val games = menu.fresh(2)
        repeat(SHOWINGS) {
            menu.show(games)
            menu.await("the games without art are counted") { menu.drawn(menu.counts(2, 2)) }
        }
        ui.onNodeWithText(menu.string(R.string.batch_menu_keys)).performScrollTo()
        ui.onNodeWithText(scrape).performScrollTo()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val priorTouchMode = ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode }
        instrumentation.setInTouchMode(false)
        try {
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
            instrumentation.waitForIdleSync()
            ui.waitForIdle()
            ui.onNodeWithText(hide).performSemanticsAction(SemanticsActions.RequestFocus)
            ui.waitForIdle()
            assertTrue("Hide takes focus", focused(hide))
            ui.onNodeWithText(cancel).performSemanticsAction(SemanticsActions.RequestFocus)
            ui.waitForIdle()
            assertTrue("Cancel takes focus", focused(cancel))
        } finally {
            instrumentation.setInTouchMode(priorTouchMode)
            instrumentation.waitForIdleSync()
        }
        menu.assertNoCallbacks("after showing, scrolling and moving focus")
        assertFalse("the menu is still open", ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty())
        press(hide)
        assertEquals("one explicit Hide", 1, menu.hides.get())
        assertEquals(0, menu.scrapes.get())
        assertEquals(0, menu.dismissals.get())
    }

    private companion object {
        const val MANY = 1_234
        /** The long name, this many times over: taller than any phone or handheld's dialog space. */
        const val LONG_REPEATS = 12
        const val FONT_TWICE = 2f
        /** A phone held upright: narrower than this, twice-size labels cannot fit on one line. */
        const val PHONE_DP = 400f
        const val SHOWINGS = 3
        /** Splits a formatted string around its request count, which follows the kept media choice. */
        const val MARK = "\u0000"
    }
}
