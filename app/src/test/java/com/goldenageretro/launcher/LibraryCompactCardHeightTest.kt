/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryCompactCardHeightTest {
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    @Test fun rgDsNoticeConsumesOnlyPictureSpaceAndLeavesBothActionsInsideTheViewport() {
        // The 640 x 480 capture showed a card area from y=144 to y=435, or y=174 to y=435 with the notice.
        for (scale in listOf(1f, 213f / 160f)) with(Density(scale)) {
            val footer = CARD_BUTTON.roundToPx()
            val normal = compactLibraryCardHeight(theme, (435 - 144).toDp(), footer).roundToPx()
            val withNotice = compactLibraryCardHeight(theme, (435 - 174).toDp(), footer).roundToPx()
            assertEquals(435, 144 + normal)
            assertEquals(435, 174 + withNotice)
            assertEquals(30, normal - withNotice)
            val insets = (theme.tight() / 1.5f).roundToPx() * 3
            assertTrue(withNotice - footer - insets >= theme.metric(MetricRole.ACTION).dp.roundToPx())
        }
    }

    @Test fun portraitRetainsTheStandardCardHeightAndAnExactFitHasNoOverflow() {
        with(Density(2.625f)) {
            assertEquals(300.dp, compactLibraryCardHeight(theme, 550.dp, 0))
            assertEquals(300.dp, compactLibraryCardHeight(theme, 300.dp, CARD_BUTTON.roundToPx()))
        }
    }

    @Test fun tinyViewportKeepsTheMeasuredStackedFooterAndTitleScrollableAtFullSize() {
        with(Density(213f / 160f, 2f)) {
            val insets = (theme.tight() / 1.5f).roundToPx() * 3
            val title = theme.metric(MetricRole.ACTION).dp.roundToPx()
            val beforeMeasure = compactLibraryCardHeight(theme, 0.dp, 0).roundToPx()
            assertTrue(beforeMeasure >= title + CARD_BUTTON.roundToPx() + insets)
            val stacked = 132.dp.roundToPx()
            val afterMeasure = compactLibraryCardHeight(theme, 60.dp, stacked).roundToPx()
            assertTrue(afterMeasure >= title + stacked + insets)
        }
    }
}
