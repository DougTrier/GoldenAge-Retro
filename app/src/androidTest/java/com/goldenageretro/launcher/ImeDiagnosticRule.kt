/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.test.ext.junit.rules.ActivityScenarioRule
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * A diagnosis around an original test method, changing nothing it asserts (baseline 182): an inner rule (declare it
 * with `@get:Rule(order = 1)`, inside the compose rule) attaches an [ImeTimeline] to the activity before the method and
 * retires it after; when the method fails, the timeline, the moment and any [ImeFailureProbe] target are reported and
 * the very same failure is thrown again. Its own setup or report failing is printed and never fails or replaces
 * anything. It earns no qualification credit.
 */
internal class ImeDiagnosticRule(
    private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
    private val fieldName: String,
) : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            val timeline = ImeTimeline()
            val input = RealInput(ui, timeline)
            ImeFailureProbe.clear()
            runCatching { input.attach() }.onFailure { println("${ImeTimeline.TAG} not attached: ${it.message}") }
            try {
                timeline.diagnosed(description.methodName,
                    { "${ImeFailureProbe.describe(ui)} | ${input.describe(fieldName)}" }) { base.evaluate() }
            } finally {
                runCatching { input.retire() }.onFailure { println("${ImeTimeline.TAG} not retired: ${it.message}") }
            }
        }
    }
}

/**
 * The node an in-view assertion was about to fail on, described at that moment (a SemanticsNode reads its layout
 * live, so the description is taken then, never later), and compared at diagnosis with a fresh node of the same id.
 * Written only by a proposed one-statement hook in `LibraryChromeHarness.assertInView` (proposals/, unintegrated).
 */
internal object ImeFailureProbe {
    @Volatile private var held: Pair<Int, String>? = null

    fun target(node: SemanticsNode, viewport: SemanticsNode) {
        held = node.id to "target ${describe(node)} in viewport ${describe(viewport)}"
    }

    fun clear() {
        held = null
    }

    fun describe(node: SemanticsNode): String {
        val range = node.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        val scroll = range?.let { " scroll ${it.value()}/${it.maxValue()}" }.orEmpty()
        return "id ${node.id} at ${node.positionInRoot} size ${node.size}$scroll"
    }

    /** The failure-time target and a fresh node of the same id, or that no target was recorded. */
    fun describe(ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>): String {
        val (id, then) = held ?: return "no in-view target recorded"
        val fresh = runCatching { ui.onNode(SemanticsMatcher("node $id") { it.id == id }).fetchSemanticsNode() }
            .map { describe(it) }.getOrElse { "unreadable (${it.javaClass.simpleName})" }
        return "at failure: $then | fresh, same id: $fresh"
    }
}
