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
import com.goldenageretro.launcher.ManualHelpText.ARRANGE
import com.goldenageretro.launcher.ManualHelpText.ARRANGE_TITLE
import com.goldenageretro.launcher.ManualHelpText.ARTWORK
import com.goldenageretro.launcher.ManualHelpText.ARTWORK_TITLE
import com.goldenageretro.launcher.ManualHelpText.HOME
import com.goldenageretro.launcher.ManualHelpText.HOME_TITLE
import com.goldenageretro.launcher.ManualHelpText.KEEP
import com.goldenageretro.launcher.ManualHelpText.KEEP_TITLE
import com.goldenageretro.launcher.ManualHelpText.LEAVING
import com.goldenageretro.launcher.ManualHelpText.LEAVING_TITLE
import com.goldenageretro.launcher.ManualHelpText.NOT_REMEMBERED
import com.goldenageretro.launcher.ManualHelpText.NOT_REMEMBERED_TITLE
import com.goldenageretro.launcher.ManualHelpText.REMEMBERING
import com.goldenageretro.launcher.ManualHelpText.REMEMBERING_TITLE
import com.goldenageretro.launcher.ManualHelpText.UNAVAILABLE
import com.goldenageretro.launcher.ManualHelpText.UNAVAILABLE_TITLE
import com.goldenageretro.launcher.ManualHelpText.UNCONFIRMED
import com.goldenageretro.launcher.ManualHelpText.UNCONFIRMED_TITLE
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What the bundled Manual says, read on the actual shell's compact Manual pane (baseline 167;
 * INV-22/40/49/50/89–92/96/129/130): the kept offline welcome and Leaving a game, then how to arrange the screens
 * and what each recovery state honestly means (a preview is kept only by Keep, remembering is not remembered, a failed
 * choice is never resent, an unknown result is only read again, unreadable is not empty, one screen keeps the saved
 * layout), and the platform menu's explicit artwork choices. Each topic is checked word for word against
 * independently written text, reached on screen and laid out whole. Profile P360.
 */
@RunWith(AndroidJUnit4::class)
class ManualHelpContentTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var manual: ManualHelpHarness

    @Before fun openTheCompactManual() {
        manual = ManualHelpHarness(ui)
        manual.show()
        manual.assertCompact()
        manual.openManual()
    }

    // 01
    @Test fun theOfflineWelcomeIsKept() = manual.assertTopic(HOME_TITLE, HOME,
        "the help says it needs no account or internet" to "No account or internet connection is needed.")

    // 02
    @Test fun screensAreArrangedFromSettingsAndNumbersAloneRememberNothing() =
        manual.assertTopic(ARRANGE_TITLE, ARRANGE,
        "it names the route" to "Open Settings › Device and controls › Arrange your screens.",
        "it says the numbers alone remember nothing" to "The numbers alone remember nothing.")

    // 03
    @Test fun aPreviewLastsFifteenSecondsAndOnlyKeepKeepsIt() = manual.assertTopic(KEEP_TITLE, KEEP,
        "it gives the preview's 15 seconds" to "A new layout is a preview for 15 seconds.",
        "only Keep this layout keeps it" to "Choose Keep this layout to keep it.")

    // 04
    @Test fun undoOrRunningOutBringsThePreviousLayoutBack() = manual.assertTopic(KEEP_TITLE, KEEP,
        "Undo and running out both restore the previous layout" to
            "Undo, or letting the time run out, brings your previous layout back.")

    // 05
    @Test fun rememberingIsNotYetRemembered() = manual.assertTopic(REMEMBERING_TITLE, REMEMBERING,
        "the previous layout stays in use while the app remembers" to
            "Your previous layout stays in use while the app remembers your choice.",
        "only the remembered message means saved" to "Only Your choice is remembered means it is saved.")

    // 06
    @Test fun aFailedChoiceIsReadAfreshAndNeverResent() = manual.assertTopic(NOT_REMEMBERED_TITLE, NOT_REMEMBERED,
        "Try again reads the saved layout afresh" to "Try again reads your saved layout afresh;",
        "the new preview needs its own Keep" to "press Keep for the new preview.",
        "the failed choice is never sent again" to "The choice that failed is never sent again for you.")

    // 07
    @Test fun anUnknownResultIsOnlyReadAgain() = manual.assertTopic(UNCONFIRMED_TITLE, UNCONFIRMED,
        "the result is called unknown" to "The result is unknown, and your previous layout stays in use.",
        "Check again only reads" to "Check again only reads your saved layout; it never sends the choice again.",
        "an unreadable result can be left for later" to "If it still can’t be read, leave it and come back later.")

    // 08
    @Test fun anUnreadableSavedLayoutIsNotEmptyAndResetsNothing() = manual.assertTopic(UNAVAILABLE_TITLE, UNAVAILABLE,
        "unreadable is not empty and resets nothing" to
            "A saved layout that can’t be read is not an empty one, and nothing is reset because of it.",
        "no library clearing is needed" to "there is no need to clear your library.")

    // 09
    @Test fun aMissingSecondScreenKeepsTheSavedLayout() = manual.assertTopic(UNAVAILABLE_TITLE, UNAVAILABLE,
        "one screen stays in use and the layout is kept" to
            "If screen 2 isn’t available, keep using one screen; your saved layout is kept for when both are back.")

    // 10
    @Test fun thePlatformMenuCountsAndScrapesOnlyWhenChosen() = manual.assertTopic(ARTWORK_TITLE, ARTWORK,
        "it says how to open the menu" to "In Library, hold a platform or press Select on it.",
        "it says what the menu counts" to
            "The menu counts the games without art and estimates how many requests they need.",
        "the account action opens a review" to
            "ScreenScraper for all titles to review the choices. Choose Get to start.",
        "the free action starts immediately" to "Free box art for all titles starts a separate download immediately")

    // 11
    @Test fun hidingAPlatformLeavesTheGameFilesAlone() = manual.assertTopic(ARTWORK_TITLE, ARTWORK,
        "Hide changes only the list and keeps the files" to
            "Hide platform only changes the list; your game files are left alone.",
        "Cancel closes the menu" to "Cancel closes the menu.")

    // 12
    @Test fun leavingAGameIsKeptAndEveryTopicIsInOrder() {
        manual.assertTopic(LEAVING_TITLE, LEAVING,
            "Home always works while playing" to "You can also press Home at any time.")
        val headings = manual.reading().filter { it in ManualHelpText.HEADINGS }
        assertEquals("the kept topics come first, then the screen and artwork help, in order",
            ManualHelpText.HEADINGS, headings)
    }
}
