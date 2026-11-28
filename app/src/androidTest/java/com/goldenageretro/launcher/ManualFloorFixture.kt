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
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.rules.ActivityScenarioRule
import com.goldenageretro.launcher.ManualSearchHarness.Companion.EDGE_PX
import org.junit.Assert.assertTrue

/**
 * The Manual's whole targets with the real keyboard open (baseline 180C2; DESIGN-READY-180 r1). A target's whole
 * activation bounds are read from its own node. The case's feasibility is a prerequisite measured independently of
 * the floor's own allocation: the target is no taller than the most the page could have, which is the page's and the
 * header's viewports together less the tallest header item (the header's own unit). Only then is the target required
 * to lie, revealed by its viewport's own scroll, wholly inside the page's viewport and above the keyboard. An
 * infeasible target fails at that prerequisite: an open boundary, never a pass, never helped by closing the keyboard.
 */
internal class ManualFloorFixture(
    private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
    private val manual: ManualSearchHarness,
) {
    fun tab(name: String): SemanticsNode = ui.onNode(hasText(name) and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).fetchSemanticsNode()

    /** The header's unit: its tallest item as measured (each tab's whole target, the wordmark). */
    private fun headerUnit(): Int = (TABS.map { tab(it) } + manual.label(WORDMARK)).maxOf { it.size.height }

    private fun pageViewport(): SemanticsNode = checkNotNull(manual.viewportOf(manual.field())) {
        "prerequisite: the Manual page scrolls"
    }

    private fun headerViewport(): SemanticsNode = checkNotNull(manual.viewportOf(tab(MANUAL))) {
        "prerequisite: the header lies in its own viewport"
    }

    /** The keyboard's top edge in root pixels (the root's bottom when no keyboard covers it). */
    private fun keyboardTop(): Float {
        val root = ui.onMainRoot().fetchSemanticsNode()
        val top = ui.runOnUiThread {
            val decor = ui.activity.window.decorView
            val at = IntArray(2).also { decor.getLocationOnScreen(it) }
            val ime = ViewCompat.getRootWindowInsets(decor)?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
            (at[1] + decor.height - ime).toFloat()
        }
        return minOf(root.size.height.toFloat(), top - root.positionOnScreen.y)
    }

    /** Opens the keyboard on the field as a person does, a touch (INV-307), and waits for Android to show it. */
    fun openKeyboard() {
        ui.onNode(hasContentDescription(ManualSearchHarness.FIELD)).performClick()
        ui.waitForIdle()
        manual.await("the on-screen keyboard is shown") { manual.keyboardUp() }
    }

    /** [what]'s whole target, from [node], is shown whole with the keyboard still open (see the class). */
    fun assertWholeWithKeyboard(what: String, node: () -> SemanticsNode) {
        assertTrue("prerequisite: the keyboard is still shown", manual.keyboardUp())
        val tall = node().size.height
        val most = pageViewport().size.height + headerViewport().size.height - headerUnit()
        // Measurement capture (baseline 180C3): every case's measured bounds are recorded before any assertion, so a
        // prediction is settled by the device whether the case passes or fails. Observation only, never an input.
        println("180C3 floor measure: $what | target $tall px | page ${pageViewport().size.height} px | header " +
            "${headerViewport().size.height} px | header unit ${headerUnit()} px | most $most px | keyboard top " +
            "${keyboardTop()} px")
        assertTrue("prerequisite (feasibility): $what ($tall px) is no taller than the most the page could have " +
            "($most px)", tall <= most + EDGE_PX)
        val page = pageViewport().size.height
        assertTrue("the page's viewport holds $what whole ($page px for $tall px)", page >= tall - EDGE_PX)
        val shown = manual.reveal(node())
        val port = pageViewport()
        val top = manual.top(shown)
        val bottom = top + shown.size.height
        assertTrue("$what lies wholly inside the page's viewport",
            top >= manual.top(port) - EDGE_PX && bottom <= manual.top(port) + port.size.height + EDGE_PX)
        assertTrue("$what lies wholly above the keyboard", top >= -EDGE_PX && bottom <= keyboardTop() + EDGE_PX)
        assertTrue("prerequisite: the keyboard is still shown after the reveal", manual.keyboardUp())
    }

    companion object {
        const val MANUAL = "Manual"
        const val WORDMARK = "GoldenAge Retro"
        val TABS = listOf("BBS", "Library", "Apps", "Manual", "Settings")
    }
}
