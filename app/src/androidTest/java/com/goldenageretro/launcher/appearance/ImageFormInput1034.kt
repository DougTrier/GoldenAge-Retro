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
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/** Current-window real input; semantics are only observations, including the field's focused host ancestor. */
internal class ImageFormInput1034(
    private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
    private val emit: ((String) -> Unit)? = null,
    private val activation: ((String) -> Unit)? = null,
) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val activationFrames1037 = mutableListOf<String>()
    var anchor: SemanticsMatcher = hasText("Theming")
    val keys = ImageKeys1032({ (target(anchor).root as ViewRootForTest).view }) { ui.waitForIdle() }

    fun nodes(matcher: SemanticsMatcher): List<SemanticsNode> = ui.onAllNodes(matcher).fetchSemanticsNodes()
        .filter { node ->
            val view = (node.root as? ViewRootForTest)?.view
            ui.runOnIdle { view != null && view.isAttachedToWindow && view.hasWindowFocus() &&
                view.display?.displayId == 0 }
        }

    fun target(matcher: SemanticsMatcher): SemanticsNode = checkNotNull(nodes(matcher).singleOrNull()) {
        "Image1034 expected one target in the current focused window: " + matcher.description
    }

    fun ready(matcher: SemanticsMatcher) { ui.waitUntil(WAIT1034) { nodes(matcher).size == 1 } }

    fun activate(matcher: SemanticsMatcher) { reach(matcher); keys.press(KeyEvent.KEYCODE_BUTTON_A) }

    fun hasFocus(matcher: SemanticsMatcher) = focused(target(matcher))

    fun currentRoot() = (target(anchor).root as ViewRootForTest).view

    fun describe(matcher: SemanticsMatcher): String = matcher.description + ":" + bounds(target(matcher)) +
        "; focused=" + hasFocus(matcher)

    fun focusSummary(): String = nodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true))
        .joinToString { it.config.toString().take(TRACE1034) + ":" + bounds(it) }

    fun reach(matcher: SemanticsMatcher) {
        ready(matcher)
        val trace = mutableListOf<String>()
        repeat(MOVES1034) {
            val there = target(matcher)
            if (focused(there)) return
            val here = nodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true))
                .minByOrNull { it.size.width.toLong() * it.size.height }
            trace += (here?.config?.getOrNull(SemanticsProperties.Text)?.toString().orEmpty() +
                ":" + here?.let(::bounds)).take(TRACE1034)
            val goal = bounds(there)
            val from = here?.let(::bounds)
            val key = when {
                from == null -> KeyEvent.KEYCODE_DPAD_DOWN
                goal.bottom <= from.top -> KeyEvent.KEYCODE_DPAD_UP
                goal.top >= from.bottom -> KeyEvent.KEYCODE_DPAD_DOWN
                goal.right <= from.left -> KeyEvent.KEYCODE_DPAD_LEFT
                else -> KeyEvent.KEYCODE_DPAD_RIGHT
            }
            keys.press(key)
        }
        assertTrue("Image1034 D-pad did not reach " + matcher.description + "; trace=" + trace,
            focused(target(matcher)))
    }

    fun type(label: String, words: String) {
        activationFrames1037.clear()
        val field = hasContentDescription(label)
        anchor = field
        reach(field)
        assertFalse("Image1034 focus alone must not show IME", keyboard())
        if (activation == null) keys.press(KeyEvent.KEYCODE_BUTTON_A) else {
            observeActivation1037(field, label, "before")
            val time = keys.down(KeyEvent.KEYCODE_BUTTON_A)
            observeActivation1037(field, label, "down")
            keys.up(KeyEvent.KEYCODE_BUTTON_A, time)
            observeActivation1037(field, label, "up")
        }
        try {
            ui.waitUntil(WAIT1034) {
                target(field).config.getOrNull(SemanticsProperties.Focused) == true && keyboard()
            }
        } catch (failure: ComposeTimeoutException) {
            val current = nodes(field).singleOrNull()
            val focus = nodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true))
                .map { it.config.toString().take(TRACE1034) + ":" + bounds(it) }
            val report = "field=" + label + "; focused=" +
                current?.config?.getOrNull(SemanticsProperties.Focused) + "; words=" +
                current?.config?.getOrNull(SemanticsProperties.EditableText)?.text +
                "; ime=" + keyboard() + "; focus=" + focus +
                if (activation == null) "" else "; activation=" + activationFrames1037
            try { imageFormDiagnostic1034(ui.activity, report) }
            catch (diagnostic: Exception) { failure.addSuppressed(diagnostic) }
            throw AssertionError("Image1034 explicit field activation timed out: " + report, failure)
        }
        target(anchor)
        if (emit == null) instrumentation.sendStringSync(words) else emit.invoke(words)
        ui.waitUntil(WAIT1034) {
            target(field).config.getOrNull(SemanticsProperties.EditableText)?.text == words
        }
        assertEquals(words, target(field).config.getOrNull(SemanticsProperties.EditableText)?.text)
        keys.press(KeyEvent.KEYCODE_BACK)
        waitForHost1038(field)
        assertFalse("Image1038 Back must leave the editable field inactive",
            target(field).config.getOrNull(SemanticsProperties.Focused) == true)
        assertTrue("Image1034 Back returns field host focus", focused(target(field)))
    }

    private fun waitForHost1038(field: SemanticsMatcher) {
        try { ui.waitUntil(WAIT1034) { imageHostReturned1038(this, field, hidden = !keyboard()) } }
        catch (failure: ComposeTimeoutException) {
            val editor = nodes(field).singleOrNull()?.config?.getOrNull(SemanticsProperties.Focused)
            val report = "field=" + field.description + "; editor=" + editor + "; ime=" + keyboard() +
                "; focus=" + focusSummary()
            try { imageFormDiagnostic1034(ui.activity, report) }
            catch (capture: Exception) { failure.addSuppressed(capture) }
            throw AssertionError("Image1038 Back did not return the field host: " + report, failure)
        }
    }

    private fun observeActivation1037(field: SemanticsMatcher, label: String, stage: String) {
        if (activation != null) {
            val frame = "Image1037 activation=" + stage + "; field=" + label + "; focused=" +
                target(field).config.getOrNull(SemanticsProperties.Focused) + "; ime=" + keyboard() +
                "; focus=" + focusSummary()
            activationFrames1037 += frame
            activation.invoke(frame)
        }
    }

    private fun keyboard(): Boolean = ui.runOnIdle {
        ViewCompat.getRootWindowInsets(ui.activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
    }

    private fun focused(node: SemanticsNode): Boolean {
        var next: SemanticsNode? = node
        repeat(ANCESTORS1034) {
            val current = next ?: return false
            if (current.config.getOrNull(SemanticsProperties.Focused) == true) return true
            next = current.parent
        }
        error("Image1034 unexpected semantic ancestor depth")
    }

    private fun bounds(node: SemanticsNode) = Rect(node.positionInWindow,
        Size(node.size.width.toFloat(), node.size.height.toFloat()))
}

private const val WAIT1034 = 15_000L
private const val MOVES1034 = 24
private const val ANCESTORS1034 = 24
private const val TRACE1034 = 160
