/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.view.KeyEvent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import org.junit.Assert.assertTrue

/** Preserve the original bounded activation failure while observing its target as well as current focus. */
internal fun activateImageSection1036(input: ImageFormInput1034) {
    val target = input.anchor
    val before = input.describe(target)
    try {
        reachImageSection1036(input, target)
        input.keys.press(KeyEvent.KEYCODE_BUTTON_A)
    } catch (failure: AssertionError) {
        var details = "before=" + before
        try { details += "; after=" + input.describe(target) + "; focus=" + input.focusSummary() }
        catch (changed: Exception) { failure.addSuppressed(changed) }
        throw AssertionError("Image1036 section geometry: " + details, failure)
    }
}

/**
 * Approach the section column horizontally before its row (wide layouts loop the other way, baseline 1036); the same
 * 24-move bound still applies. When a horizontal move carries focus further from the section row (on a narrow page
 * with nothing to the right, Android's focus search drops to the bottom of the page, baseline 1052), the remaining
 * moves go row first.
 */
private fun reachImageSection1036(input: ImageFormInput1034, target: SemanticsMatcher) {
    input.ready(target)
    val trace = mutableListOf<String>()
    var rowFirst = false
    var lastHorizontalFrom: Rect? = null
    repeat(MOVES1036) {
        if (input.hasFocus(target)) return
        val here = input.nodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true))
            .minByOrNull { it.size.width.toLong() * it.size.height }
        val goal = bounds1036(input.target(target))
        val from = here?.let(::bounds1036)
        val previous = lastHorizontalFrom
        if (from != null && previous != null &&
            kotlin.math.abs(from.center.y - goal.center.y) > kotlin.math.abs(previous.center.y - goal.center.y)) rowFirst = true
        lastHorizontalFrom = null
        val key = when {
            from == null -> KeyEvent.KEYCODE_DPAD_DOWN
            rowFirst && goal.bottom <= from.top -> KeyEvent.KEYCODE_DPAD_UP
            rowFirst && goal.top >= from.bottom -> KeyEvent.KEYCODE_DPAD_DOWN
            goal.right <= from.left -> KeyEvent.KEYCODE_DPAD_LEFT.also { lastHorizontalFrom = from }
            goal.left >= from.right -> KeyEvent.KEYCODE_DPAD_RIGHT.also { lastHorizontalFrom = from }
            goal.bottom <= from.top -> KeyEvent.KEYCODE_DPAD_UP
            else -> KeyEvent.KEYCODE_DPAD_DOWN
        }
        trace += "from=" + from + "; key=" + key + if (rowFirst) "; rowFirst" else ""
        input.keys.press(key)
    }
    assertTrue("Image1036 horizontal approach did not reach section; trace=" + trace, input.hasFocus(target))
}

private fun bounds1036(node: SemanticsNode) = Rect(node.positionInWindow,
    Size(node.size.width.toFloat(), node.size.height.toFloat()))

private const val MOVES1036 = 24
