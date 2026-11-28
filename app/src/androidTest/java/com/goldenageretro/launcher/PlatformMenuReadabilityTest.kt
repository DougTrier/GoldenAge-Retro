/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.PlatformMenuHarness.Companion.COMPACT_DP
import com.goldenageretro.launcher.PlatformMenuHarness.Companion.EDGE_PX
import com.goldenageretro.launcher.PlatformMenuHarness.Companion.LONG_NAME
import com.goldenageretro.launcher.PlatformMenuHarness.Companion.WIDE_SHARE
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The platform menu's every line is read whole (baseline 166; INV-23/24/40/65/127): the name, both count captions, both
 * choices and their descriptions, the all-art message and the keys wrap rather than being cut short, measured through
 * each text's own laid-out result; a compact menu fills its space less the theme's padding, and a wide one keeps its
 * approved 45%. Cases 01–10 and 12 need a compact (< 600 dp) dialog space and say so by name; 11 needs a wide one.
 */
@RunWith(AndroidJUnit4::class)
class PlatformMenuReadabilityTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var menu: PlatformMenuHarness

    @Before fun ownOnlyDisposableInputs() { menu = PlatformMenuHarness(ui) }
    @After fun releaseOwnedInputs() { menu.close() }

    /** A compact space, then the menu over [games] once their art is counted (or still loading, for null). */
    private fun compactMenu(games: Int?, title: String = PlatformMenuHarness.SHORT_NAME) {
        menu.assertCompact(menu.space())
        val list = games?.let { menu.fresh(it) }
        menu.show(list, title)
        if (games != null) menu.await("the games without art are counted") { menu.drawn(menu.counts(games, games)) }
    }

    /** The open-limit description for [none] games without art: its literal text either side of the request count. */
    private fun descriptionAround(none: Int): Pair<String, String> {
        val marked = menu.string(R.string.batch_scrape_all_line_open, menu.numbers.format(none), MARK)
        return marked.substringBefore(MARK) to marked.substringAfter(MARK)
    }

    // 01
    @Test fun aLongPlatformNameIsReadWholeOnSeveralLines() {
        compactMenu(2, LONG_NAME)
        val laid = menu.assertEntire("the platform's name", LONG_NAME)
        assertTrue("the name wraps instead of being cut short: ${laid.lineCount} lines", laid.lineCount > 1)
    }

    // 02
    @Test fun theCountingCaptionIsReadWhole() {
        compactMenu(null)
        menu.assertEntire("the counting caption", menu.string(R.string.batch_menu_counting, ""))
    }

    // 03
    @Test fun theReadyCountsAreReadWhole() {
        compactMenu(MANY)
        menu.assertEntire("the ready counts", menu.counts(MANY, MANY))
    }

    // 04
    @Test fun theScrapeAllLabelIsReadWhole() {
        compactMenu(2)
        menu.assertEntire("Scrape all titles", menu.string(R.string.batch_scrape_all))
    }

    // 05
    @Test fun theHidePlatformLabelIsReadWhole() {
        compactMenu(2)
        menu.assertEntire("Hide platform", menu.string(R.string.batch_hide_platform))
    }

    // 06 (D: the daily-limit wording needs a real ScreenScraper account; the longest reachable counts stand in)
    @Test fun aLargeMissingArtRequestDescriptionIsReadWhole() {
        compactMenu(MANY)
        val (before, after) = descriptionAround(MANY)
        val node = menu.textNode(before, partly = true)
        menu.assertEntire("the request description", node)
        val text = menu.layout(node).layoutInput.text.text
        assertTrue("it names $MANY games without art and their requests: $text",
            text.startsWith(before) && text.endsWith(after) && text.length > before.length + after.length)
    }

    // 07
    @Test fun theUnknownLimitDescriptionIsReadWhole() {
        compactMenu(FEW)
        val (before, after) = descriptionAround(FEW)
        val node = menu.textNode(before, partly = true)
        menu.assertEntire("the unknown-limit description", node)
        assertTrue("it ends with the requests, naming no limit",
            menu.layout(node).layoutInput.text.text.endsWith(after))
    }

    // 08
    @Test fun theAllArtMessageIsReadWhole() {
        menu.assertCompact(menu.space())
        menu.show(menu.withArt(2))
        menu.await("both games are counted as having art") { menu.drawn(menu.counts(2, 0)) }
        menu.assertEntire("the all-art message", menu.string(R.string.batch_scrape_all_none))
    }

    // 09
    @Test fun theHideExplanationIsReadWhole() {
        compactMenu(2)
        menu.assertEntire("the Hide explanation", menu.string(R.string.batch_hide_platform_line))
    }

    // 10
    @Test fun theKeyHintIsReadWhole() {
        compactMenu(2)
        menu.assertEntire("the key hint", menu.string(R.string.batch_menu_keys))
    }

    // 11
    @Test fun aWideMenuKeepsItsApprovedShareAndFits() {
        val space = menu.space()
        assertTrue("prerequisite: a wide (>= $COMPACT_DP dp) dialog space; measured ${space.widthDp} dp",
            space.widthDp >= COMPACT_DP)
        menu.show(menu.fresh(2), LONG_NAME)
        menu.await("the games without art are counted") { menu.drawn(menu.counts(2, 2)) }
        assertEquals("the wide menu keeps 45% of its space", menu.designedWidth(space).toFloat(),
            menu.card().size.width.toFloat(), EDGE_PX)
        menu.assertEntire("the platform's name", LONG_NAME)
        menu.assertEntire("the Hide explanation", menu.string(R.string.batch_hide_platform_line))
    }

    // 12
    @Test fun aCompactMenuFillsItsSpaceLessTheThemesPadding() {
        val space = menu.space()
        menu.assertCompact(space)
        menu.show(menu.fresh(2))
        menu.await("the games without art are counted") { menu.drawn(menu.counts(2, 2)) }
        val width = menu.card().size.width
        assertTrue("the compact menu is wider than the old 45%: $width of ${space.width} px",
            width > space.width * WIDE_SHARE + EDGE_PX)
        assertEquals("the compact menu fills its space less the theme's padding each side",
            menu.designedWidth(space).toFloat(), width.toFloat(), EDGE_PX)
        assertTrue("the compact menu leaves the padding inside its space", width < space.width)
        val height = menu.card().size.height
        assertTrue("the menu is no taller than its space: $height of ${space.height} px", height <= space.height)
    }

    private companion object {
        /** Enough games for grouped, four-digit counts. */
        const val MANY = 1_234
        const val FEW = 3
        /** Splits a formatted string around its request count, which follows the kept media choice. */
        const val MARK = "\u0000"
    }
}
