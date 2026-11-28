/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The slot machine's center row alone carries meaning (INV-766). Found on Doug's YouTube stream from the Thor,
 * 2026-11-03: "We should not be showing unknown anything on the top or bottom row". "Unknown genre" is drawn only on the
 * stopped center; above it, below it and rolling past, a period sprite stands in.
 */
@RunWith(AndroidJUnit4::class)
class ReelCenterOnly1107Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val unknown = "Unknown genre"

    @After fun detach() { ui.activityRule.scenario.onActivity { it.setContent { } } }

    /** What a drum resting on [below], [center], [above] draws, with Genre's rule that [unknown] is center-only. */
    private fun drawn(below: String, center: String, above: String, rule: Boolean = true): List<Int> {
        val resources = ui.activity.resources
        val question = ImageBitmap.imageResource(resources, R.drawable.sym_genre_unknown)
        val drum = Drum().apply {
            strip = ReelStrip.resting(below, center, above)
            if (rule) centerOnly = { it == unknown }
            look = { text ->
                ReelFiller.sprite(text)?.let { (decade, index) ->
                    RowArt(symbol = ImageBitmap.imageResource(resources, ReelFiller.SPRITES.getValue(decade)[index]), caption = "")
                } ?: if (text == unknown) RowArt(symbol = question, caption = text) else null
            }
        }
        ui.activityRule.scenario.onActivity { it.setContent {
            ReelDrum(theme, drum, "Reel", false, Modifier.requiredSize(160.dp, 250.dp), painted = true)
        } }
        ui.waitForIdle()
        val image = ui.onNodeWithContentDescription("Reel: $center").captureToImage().toPixelMap()
        return buildList { for (y in 0 until image.height) for (x in 0 until image.width) add(image[x, y].hashCode()) }
    }

    @Test fun unknownGenreAboveOrBelowTheCenterIsAPeriodSprite() {
        val withUnknown = drawn(unknown, "Racing", unknown)
        val withSprites = drawn(ReelFiller.standIn(0), "Racing", ReelFiller.standIn(2))
        assertTrue("an unknown genre above or below the center draws as its stand-in sprite", withUnknown == withSprites)
        // The rule is what makes them equal: without it the question mark shows above and below.
        assertFalse("without the rule the unknown card shows off the center", drawn(unknown, "Racing", unknown, rule = false) == withSprites)
    }

    @Test fun theStoppedCenterStillShowsUnknownGenre() {
        val below = ReelFiller.standIn(0)
        val above = ReelFiller.standIn(2)
        assertFalse("the center keeps its real value", drawn(below, unknown, above) == drawn(below, ReelFiller.standIn(1), above))
    }

    @Test fun neighbouringStandInsDiffer() {
        for (index in 0 until 40) assertFalse("rows $index and ${index + 1}", ReelFiller.standIn(index) == ReelFiller.standIn(index + 1))
    }
}
