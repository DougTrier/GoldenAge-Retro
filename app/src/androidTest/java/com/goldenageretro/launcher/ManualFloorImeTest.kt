/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.ManualSearchHarness.Companion.BACK_TO_RESULTS
import com.goldenageretro.launcher.ManualSearchHarness.Companion.HINT
import com.goldenageretro.launcher.ManualSearchHarness.Companion.TITLES
import com.goldenageretro.launcher.ManualSearchHarness.Companion.found
import com.goldenageretro.launcher.ManualSearchHarness.Companion.noResults
import com.goldenageretro.launcher.ManualSearchHarness.Companion.title
import com.goldenageretro.launcher.ManualSearchHarness.Profile
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Manual's floor with the real keyboard open at twice-size text (baseline 180C2; DESIGN-READY-180 r1 frames;
 * INV-20/44/51/127/307). Each case opens the keyboard as a person does, then requires each listed whole target (the
 * band's field host and hint, every row's whole clickable bounds, Back, an article's title) to be shown whole above
 * the keyboard, after the stated feasibility prerequisite ([ManualFloorFixture]). Cases 01–03 are feasible in the r1
 * browser models; 04–08 are predicted infeasible there and are kept as open boundaries: they fail at the feasibility
 * prerequisite if native geometry confirms the prediction, and are never turned into a pass. Nothing closes the
 * keyboard or shrinks a glyph; the original large-text cases are unchanged.
 */
@RunWith(AndroidJUnit4::class)
class ManualFloorImeTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val manual = ManualSearchHarness(ui)
    private val floor = ManualFloorFixture(ui, manual)

    @After fun dispose() = manual.dispose()

    private fun readingBand(profile: Profile) {
        manual.show(profile)
        floor.openKeyboard()
        floor.assertWholeWithKeyboard("the field's whole host") { manual.fieldBox() }
        floor.assertWholeWithKeyboard("the hint") { manual.label(HINT) }
    }

    private fun everyRow(profile: Profile) {
        manual.show(profile)
        manual.type(NO_MATCH)
        manual.expect("no results") { manual.drawn(noResults(NO_MATCH)) }
        floor.assertWholeWithKeyboard("the no-results text") { manual.label(noResults(NO_MATCH)) }
        TITLES.forEach { floor.assertWholeWithKeyboard("the row '$it'") { manual.row(it) } }
    }

    private fun voiceRow(profile: Profile) {
        manual.show(profile)
        manual.type(TALK)
        manual.expect("its two results") { manual.drawn(found(2)) }
        floor.assertWholeWithKeyboard("the result row") { manual.row(title("manual.voice")) }
    }

    private fun article(profile: Profile) {
        manual.show(profile)
        manual.type(TALK)
        manual.expect("its two results") { manual.drawn(found(2)) }
        manual.open(title("manual.voice"))
        manual.expect("the article") { manual.drawn(BACK_TO_RESULTS) }
        floor.assertWholeWithKeyboard("Back") {
            ui.onNode(hasText(BACK_TO_RESULTS) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .fetchSemanticsNode()
        }
        floor.assertWholeWithKeyboard("the article's title") { manual.label(title("manual.voice")) }
    }

    // 01 (r1 model: feasible)
    @Test fun twiceSize320ReadingTheBandIsWholeWithTheKeyboardOpen() = readingBand(Profile.F2_320)

    // 02 (r1 model: feasible)
    @Test fun twiceSize360ReadingTheBandIsWholeWithTheKeyboardOpen() = readingBand(Profile.F2_360)

    // 03 (r1 model: feasible; FK6/FK7 expected red here)
    @Test fun twiceSize360NoResultsEveryRowIsWholeWithTheKeyboardOpen() = everyRow(Profile.F2_360)

    // 04 (r1 model: INFEASIBLE, open boundary)
    @Test fun twiceSize320NoResultsEveryRowIsWholeWithTheKeyboardOpen() = everyRow(Profile.F2_320)

    // 05 (r1 model: INFEASIBLE, open boundary)
    @Test fun twiceSize320TheResultRowIsWholeWithTheKeyboardOpen() = voiceRow(Profile.F2_320)

    // 06 (r1 model: INFEASIBLE, open boundary)
    @Test fun twiceSize360TheResultRowIsWholeWithTheKeyboardOpen() = voiceRow(Profile.F2_360)

    // 07 (r1 model: INFEASIBLE, open boundary)
    @Test fun twiceSize320AnArticlesBackAndTitleAreWholeWithTheKeyboardOpen() = article(Profile.F2_320)

    // 08 (r1 model: INFEASIBLE, open boundary)
    @Test fun twiceSize360AnArticlesBackAndTitleAreWholeWithTheKeyboardOpen() = article(Profile.F2_360)

    private companion object {
        const val NO_MATCH = "wifi transfer"
        const val TALK = "talk"
    }
}
