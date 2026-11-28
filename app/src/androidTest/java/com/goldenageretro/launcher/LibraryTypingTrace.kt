/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.SystemClock
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.rules.ActivityScenarioRule

/**
 * A passive, bounded record of the Library search's typing route (baseline 185; INV-19/20/307/329): at each labelled
 * moment the window's touch mode and focus, the Android view holding focus (its class, and whether it is focusable in
 * touch mode), the search field's node, focus, words and bounds, every semantics node holding focus (id, role, text,
 * name, bounds) and the keyboard's visibility and bottom inset, at a monotonic time. At most [limit] observations are
 * kept and the rest counted; a field that is absent is reported absent, never invented, and a field query that is
 * refused is reported unreadable, never as an absence (185 R1).
 *
 * Synchronization, stated: the semantics reads wait for Compose to be idle, so frames already requested (such as the
 * shell's steering of focus, at most ten frames) finish first; that is the same idle point the original wait's first
 * reading reaches. The view reads add one main-thread round trip. Nothing here moves focus, shows or hides the
 * keyboard, changes touch mode, draws or retries. [report] prints everything, captures the screen through
 * [NativeCapture] when asked (owned cache), never throws, and leaves the caller to throw its original failure again.
 */
internal class LibraryTypingTrace(
    private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
    private val limit: Int = LIMIT,
) {
    /** One moment of the typing route. */
    data class Observation(val nanos: Long, val label: String, val touchMode: Boolean?, val windowFocus: Boolean?,
        val focusedView: String?, val field: Int?, val fields: Int?, val fieldQuery: String, val fieldFocused: Boolean?,
        val words: String?, val fieldBounds: String?, val focusedNodes: List<String>, val ime: Boolean?,
        val imeBottom: Int?)

    private val kept = mutableListOf<Observation>()

    /** How many observations the limit refused. */
    var dropped = 0
        private set

    fun all(): List<Observation> = kept.toList()

    /** Records the moment [label]; never throws (an unreadable part is recorded as null). */
    fun observe(label: String): Observation? {
        if (kept.size >= limit) {
            dropped++
            return null
        }
        val window = runCatching { windowState() }.getOrNull()
        // A refused query is unreadable, never "no field" (185 R1): its count stays null and the refusal is named.
        val query = runCatching {
            ui.onAllNodes(hasContentDescription(LibraryChromeHarness.FIELD), useUnmergedTree = true)
                .fetchSemanticsNodes()
        }
        val fields: List<SemanticsNode>? = query.getOrNull()
        val fieldQuery = query.exceptionOrNull()?.let { "unreadable (${it.javaClass.simpleName}: ${it.message})" }
            ?: "read"
        val field = fields?.firstOrNull()
        val focused = runCatching {
            ui.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true), useUnmergedTree = true)
                .fetchSemanticsNodes().take(NODES).map(::describe)
        }.getOrElse { listOf("unreadable (${it.javaClass.simpleName})") }
        val seen = Observation(SystemClock.elapsedRealtimeNanos(), label, window?.touchMode, window?.windowFocus,
            window?.focusedView, field?.id, fields?.size, fieldQuery,
            field?.config?.getOrNull(SemanticsProperties.Focused),
            field?.config?.getOrNull(SemanticsProperties.EditableText)?.text, field?.boundsInWindow?.toString(),
            focused, window?.ime, window?.imeBottom)
        kept += seen
        return seen
    }

    private class Window(val touchMode: Boolean, val windowFocus: Boolean, val focusedView: String?, val ime: Boolean?,
        val imeBottom: Int?)

    private fun windowState(): Window = ui.runOnUiThread {
        val decor = ui.activity.window.decorView
        val focus = decor.findFocus()
        val insets = ViewCompat.getRootWindowInsets(decor)
        Window(decor.isInTouchMode, decor.hasWindowFocus(),
            focus?.let { "${it.javaClass.simpleName} focusableInTouchMode=${it.isFocusableInTouchMode}" },
            insets?.isVisible(WindowInsetsCompat.Type.ime()), insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom)
    }

    private fun describe(node: SemanticsNode): String {
        val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }
        val name = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
        val role = node.config.getOrNull(SemanticsProperties.Role)
        return "${node.id} role=$role text='$text' name='$name' bounds=${node.boundsInWindow}"
    }

    /** Prints every observation relative to the first, with pixels when asked; never throws. */
    fun report(what: String, method: String, profile: String, failure: Throwable) {
        runCatching {
            observe("at failure")
            println("$TAG $what failed: ${failure.javaClass.name}: ${failure.message}")
            val start = kept.firstOrNull()?.nanos ?: 0L
            kept.forEach { println("$TAG +${(it.nanos - start) / NANOS_PER_MS} ms $it") }
            println("$TAG ${kept.size}/$limit observations, $dropped dropped")
            NativeCapture.frame(method, profile, "typing-failure")
        }.onFailure { problem ->
            // Guarded too (185 R1): even this fallback's own failure never replaces the original failure.
            runCatching {
                println("$TAG the report itself failed (${problem.javaClass.simpleName}: ${problem.message}); " +
                    "the original failure stands")
            }
        }
    }

    companion object {
        const val TAG = "185 typing"
        const val LIMIT = 16
        private const val NODES = 8
        private const val NANOS_PER_MS = 1_000_000L
    }
}
// 187: 185's setter-only withPriorTouchMode is replaced by LibraryTouchMode.withPrior, which restores and observes the
// window's actual touch mode (the setter alone did not establish it natively) and keeps the primary failure exact.
