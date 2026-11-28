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
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.EDGE_PX
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.FIELD
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.SEARCH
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

/**
 * The Library search field's typography (baseline 179; DESIGN-READY r1 R3; INV-80/88): the typed words are drawn in
 * the theme's own BODY family, weight and style (the one style the role mapping resolves), at the search's own scale,
 * exactly as the hint above them, for the bundled theme and an imported one; never the platform's font. The drawn
 * width is compared with the face's own measurement, so a family that only looks right in semantics is not enough.
 */
@RunWith(AndroidJUnit4::class)
class LibraryFieldTypeTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val shell = LibraryShellFixtures(ui, chrome)
    private val bundled = ThemeResolver.bundled().resolve(emptyMap()).theme

    /** The real shell's Library page drawn with [look]; nothing it does is carried out beyond the page. */
    private fun show(look: Theme) {
        ui.activityRule.scenario.onActivity { it.setContent { FoundationShell(look) { false } } }
        chrome.await("the Library's search is shown") { chrome.drawn(SEARCH) }
    }

    private fun type(words: String) {
        ui.onNode(hasContentDescription(FIELD)).performClick()
        ui.onNode(hasContentDescription(FIELD)).performTextInput(words)
        ui.waitForIdle()
    }

    private fun searchStyle(look: Theme, family: FontFamily = fontFamily(look.typography(TypeRole.BODY))) =
        TextStyle(fontSize = (look.metric(MetricRole.BODY) * SEARCH_SCALE).sp, fontFamily = family,
            fontWeight = FontWeight(look.typography(TypeRole.BODY).weight), fontStyle = FontStyle.Normal)

    private fun measured(style: TextStyle) =
        TextMeasurer(createFontFamilyResolver(chrome.context), Density(chrome.context), LayoutDirection.Ltr)
            .measure(SAMPLE, style).size.width

    private fun drawnWidth(): Int {
        val laid = chrome.layout(chrome.field())
        return (laid.getLineRight(0) - laid.getLineLeft(0)).toInt()
    }

    /** The typed words are drawn in [look]'s BODY family, weight and style, as the hint is, at the face's own width. */
    private fun assertBodyFace(look: Theme) {
        show(look)
        val hint = shell.hintStyle()
        type(SAMPLE)
        val typed = shell.typedStyle()
        assertEquals("the typed words and the hint share one family", hint.family, typed.family)
        assertEquals("one weight", hint.weight, typed.weight)
        assertEquals("one style", hint.style, typed.style)
        assertEquals("one size", hint.size, typed.size)
        assertEquals("the family is the theme's BODY family", fontFamily(look.typography(TypeRole.BODY)), typed.family)
        assertEquals("the style is the role mapping's normal style", FontStyle.Normal, typed.style)
        val face = measured(searchStyle(look))
        val platform = measured(searchStyle(look, FontFamily.SansSerif))
        assertNotEquals("prerequisite: the face and the platform sans measure apart ($face/$platform)", face, platform)
        assertTrue("the words are drawn at the face's own width (${drawnWidth()}/$face)",
            kotlin.math.abs(drawnWidth() - face) <= EDGE_PX)
    }

    // 01
    @Test fun theSearchFieldDrawsTheDefaultBodyFace() = assertBodyFace(bundled)

    // 02
    @Test fun anImportedBodyFaceReachesTheSearchField() {
        val resolution = ThemeResolver.bundled().resolve(mapOf("font.body" to "vt323:400"))
        assertTrue("prerequisite: the imported face is accepted (${resolution.rejectedKeys})",
            resolution.rejectedKeys.isEmpty())
        assertNotEquals("prerequisite: the imported face differs from the bundled one",
            fontFamily(bundled.typography(TypeRole.BODY)), fontFamily(resolution.theme.typography(TypeRole.BODY)))
        assertBodyFace(resolution.theme)
    }

    // 03
    @Test fun theTypedWordsAndTheHintShareRoleAndScale() {
        show(bundled)
        val hint = shell.hintStyle()
        type(SAMPLE)
        assertEquals("the typed words are drawn exactly as the hint's role and scale", hint, shell.typedStyle())
    }

    private companion object {
        const val SAMPLE = "Wimbledon Quiz MMWW iiill"
        /** The search's own scale of the BODY size (LibraryBrowser's SEARCH_TEXT, 16 sp of the bundled 18). */
        const val SEARCH_SCALE = 16f / 18f
    }
}
