/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProofSearchPreviewUiTest {
    @get:Rule val ui = createComposeRule()

    @Test fun verificationStatusIsReadableAndPriorCardsHaveNoInputOrExposedTitle() {
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        val picture = ProofCardPicture("Previous result", "NES", null)
        ui.setContent {
            ProofRefreshPicture(theme, listOf(ProofCardPlacement(picture, IntOffset.Zero, IntSize(200, 240))))
        }
        val status = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.browser_verifying_results)
        ui.onNodeWithText(status).assertExists()
        ui.onNodeWithText(picture.title).assertDoesNotExist()
        ui.onAllNodes(hasClickAction(), useUnmergedTree = true).assertCountEquals(0)
        assertTrue(ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Focused),
            useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }
}
