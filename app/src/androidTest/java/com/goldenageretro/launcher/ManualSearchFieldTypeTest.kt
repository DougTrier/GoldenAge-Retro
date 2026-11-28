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
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.ManualSearchHarness.Companion.CLEAR
import com.goldenageretro.launcher.ManualSearchHarness.Companion.EDGE_PX
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeResolver
import com.goldenageretro.theme.TypeRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The search field's typography (baseline 178C1; INV-44/51/80): the words typed are drawn in the theme's own BODY face,
 * weight and size, from the bundled default theme or an imported one, never the platform's default font; and at font
 * scale 1 and 2 the field and Clear keep the theme's compact target height, with the typed words drawn whole. The
 * keyboard the typing asks for is never hidden or closed to make a measurement pass.
 */
@RunWith(AndroidJUnit4::class)
class ManualSearchFieldTypeTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val manual = ManualSearchHarness(ui)
    private val sample = "Wimbledon Quiz MMWW iiill"

    private fun measured(style: TextStyle): Int {
        val measurer = TextMeasurer(createFontFamilyResolver(manual.context), Density(manual.context),
            LayoutDirection.Ltr)
        return measurer.measure(sample, style).size.width
    }

    private fun bodyStyle(theme: Theme, family: FontFamily = fontFamily(theme.typography(TypeRole.BODY))) =
        TextStyle(fontSize = theme.metric(MetricRole.BODY).sp, fontFamily = family,
            fontWeight = FontWeight(theme.typography(TypeRole.BODY).weight))

    private fun typedLayout(): TextLayoutResult {
        manual.type(sample)
        manual.expect("the words are in the field") { manual.query() == sample }
        return manual.layout(manual.field())
    }

    private fun drawnWidth(laid: TextLayoutResult) = (laid.getLineRight(0) - laid.getLineLeft(0)).toInt()

    private fun compact() = manual.theme.metric(MetricRole.COMPACT) * ui.density.density

    // 01
    @Test fun theFieldDrawsTheDefaultThemesBodyFace() {
        manual.show()
        val theme = manual.theme
        val face = measured(bodyStyle(theme))
        val platform = measured(bodyStyle(theme, FontFamily.SansSerif))
        assertNotEquals("prerequisite: the body face and the platform sans measure apart ($face/$platform)", face,
            platform)
        val laid = typedLayout()
        assertEquals("the field's face is the theme's body face", fontFamily(theme.typography(TypeRole.BODY)),
            laid.layoutInput.style.fontFamily)
        assertEquals("at the theme's body weight", FontWeight(theme.typography(TypeRole.BODY).weight),
            laid.layoutInput.style.fontWeight)
        assertEquals("at the theme's body size", theme.metric(MetricRole.BODY).sp, laid.layoutInput.style.fontSize)
        assertTrue("the words are drawn at the body face's width, not the platform's (${drawnWidth(laid)}/$face)",
            kotlin.math.abs(drawnWidth(laid) - face) <= EDGE_PX)
    }

    // 02
    @Test fun anImportedBodyFaceReachesTheField() {
        val resolution = ThemeResolver.bundled().resolve(mapOf("font.body" to "vt323:400"))
        assertTrue("prerequisite: the imported face is accepted (${resolution.rejectedKeys})",
            resolution.rejectedKeys.isEmpty())
        val imported = resolution.theme
        val face = measured(bodyStyle(imported))
        val default = measured(bodyStyle(manual.theme))
        assertNotEquals("prerequisite: the two faces measure apart ($face/$default)", face, default)
        manual.show(look = imported)
        val laid = typedLayout()
        assertEquals("the field's face is the imported body face", fontFamily(imported.typography(TypeRole.BODY)),
            laid.layoutInput.style.fontFamily)
        assertTrue("the words are drawn at the imported face's width (${drawnWidth(laid)}/$face)",
            kotlin.math.abs(drawnWidth(laid) - face) <= EDGE_PX)
    }

    // 03
    @Test fun atNormalSizeTheFieldAndClearKeepTheCompactTarget() {
        manual.show()
        manual.type("talk")
        val box = manual.fieldBox()
        assertTrue("the field's target is at least compact (${box.size.height})", box.size.height >= compact() - 1f)
        val clear = manual.label(CLEAR)
        assertTrue("Clear's target is at least compact", checkNotNull(clear.parent).size.height >= compact() - 1f)
        manual.assertWhole(CLEAR)
    }

    // 04
    @Test fun twiceSize360TheTypedWordsAreWholeAndTheTargetsHold() {
        manual.show(ManualSearchHarness.Profile.F2_360)
        val laid = typedLayout()
        assertFalse("the typed words are not cut", laid.isLineEllipsized(0) || laid.didOverflowHeight)
        assertTrue("the field's target is at least compact", manual.fieldBox().size.height >= compact() - 1f)
        manual.assertWhole(CLEAR)
    }
}
