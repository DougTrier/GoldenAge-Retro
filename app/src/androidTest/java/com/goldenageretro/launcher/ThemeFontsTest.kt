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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeResolver
import com.goldenageretro.theme.TypeRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The approved fonts and brand title as drawn on the device (IMPLEMENTATION-BASELINE-28). */
@RunWith(AndroidJUnit4::class)
class ThemeFontsTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme: Theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val title = "Goldenage Retro"

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        ui.activityRule.scenario.onActivity { it.setContent { Column(Modifier.padding(24.dp)) { content() } } }
        ui.waitForIdle()
    }

    @Test fun bodyTextIsSelawikNotThePlatformSans() {
        val sample = "Wimbledon Quiz MMWW iiill 1234567890"
        var selawik = 0; var platform = 0; var serif = 0
        show {
            val measurer = rememberTextMeasurer()
            val type = theme.typography(TypeRole.BODY)
            val style = TextStyle(fontSize = theme.metric(MetricRole.BODY).sp, fontWeight = FontWeight(type.weight))
            selawik = measurer.measure(sample, style.copy(fontFamily = fontFamily(type))).size.width
            platform = measurer.measure(sample, style.copy(fontFamily = FontFamily.SansSerif)).size.width
            serif = measurer.measure(sample, style.copy(fontFamily = FontFamily.Serif)).size.width
            Copy(sample, theme)
        }
        val drawn = ui.onNodeWithText(sample).fetchSemanticsNode().size.width
        val widths = "selawik=$selawik platform=$platform serif=$serif drawn=$drawn"
        assertNotEquals("Selawik and the platform sans must measure differently for this check to mean anything: $widths", selawik, platform)
        assertEquals(widths, selawik, drawn)
    }

    @Test fun theTitleIsMonotonWithWordSpacing() {
        var expected = 0
        show {
            val type = theme.typography(TypeRole.BRAND)
            val size = theme.metric(MetricRole.BRAND)
            expected = rememberTextMeasurer().measure(brandText(title, theme.brand, size, stroked = false), TextStyle(fontFamily = fontFamily(type), fontWeight = FontWeight(type.weight), fontSize = size.sp)).size.width
            BrandTitle(title, theme)
        }
        assertEquals(expected, ui.onNodeWithText(title).fetchSemanticsNode().size.width)
    }

    /**
     * Gold is a gradient (both a bright and a deep stop are present), the shadow colour shows, and only the word initials
     * keep their neon stripes: gold/non-gold changes per row inside the G are several times those of the solid letters.
     */
    @Test fun theTitleIsGradientGoldWithNeonInitialsAndSolidLetters() {
        show { BrandTitle(title, theme) }
        val pixels = ui.onNodeWithText(title).captureToImage().toPixelMap()
        fun rgb(x: Int, y: Int) = pixels[x, y].let { Triple(it.red * 255, it.green * 255, it.blue * 255) }
        fun gold(x: Int, y: Int) = rgb(x, y).let { (r, g, b) -> r > 150 && r > b + 50 }
        var bright = 0; var deep = 0; var shadow = 0
        val shadowColor = theme.brand.shadow
        val sr = (shadowColor shr 16 and 255).toFloat(); val sg = (shadowColor shr 8 and 255).toFloat(); val sb = (shadowColor and 255).toFloat()
        for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
            val (r, g, b) = rgb(x, y)
            if (gold(x, y) && g > 215 && b > 130) bright++
            if (gold(x, y) && g < 150 && b < 70) deep++
            if (kotlin.math.abs(r - sr) < 12 && kotlin.math.abs(g - sg) < 12 && kotlin.math.abs(b - sb) < 12) shadow++
        }
        assertTrue("bright gold $bright", bright > 50)
        assertTrue("deep gold $deep", deep > 50)
        assertTrue("shadow $shadow", shadow > 50)

        fun changesPerRow(fromX: Int, toX: Int): Double {
            var changes = 0
            for (y in 0 until pixels.height) for (x in fromX + 1 until toX) if (gold(x, y) != gold(x - 1, y)) changes++
            return changes.toDouble() / pixels.height
        }
        val width = pixels.width
        val initialG = changesPerRow(0, width * 8 / 100)
        val solid = changesPerRow(width * 10 / 100, width * 18 / 100)
        assertTrue("G $initialG vs solid letters $solid", initialG > 2.5 * solid)
    }
}
