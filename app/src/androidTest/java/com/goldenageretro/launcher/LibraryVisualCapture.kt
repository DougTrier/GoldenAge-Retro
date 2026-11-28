/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.graphics.Bitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.appearance.Appearance
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import java.io.File

/** Compositor captures and native identity/geometry; the independent host oracle qualifies painted aspect ratios. */
internal class LibraryVisualCapture(
    private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
    private val frames: File,
) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    fun frame(label: String) {
        front(mainOnly = false)
        ui.waitForIdle()
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try { write(label, bitmap, metadata(label)) } finally { bitmap.recycle() }
    }

    fun card(label: String, target: SemanticsNodeInteraction, fixture: LibraryVisualFixture, id: String, ordinal: Int) {
        front()
        val node = target.fetchSemanticsNode()
        wholeNode(node)
        val names = node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }
        fun identity(title: String) = names.any { it.contains(title) && it.contains(fixture.stem) }
        assertTrue("full authored title and source identity", identity(fixture.title))
        val other = LibraryVisualFixture.all.first { it.source != fixture.source }
        assertFalse("wrong title must fail the same identity predicate", identity(other.title))
        val number = descendants(node).single { child ->
            child.config.getOrElse(SemanticsProperties.Text) { emptyList() }.any { it.text == "$ordinal." }
        }
        wholeNode(number)
        val layouts = mutableListOf<TextLayoutResult>()
        val action = checkNotNull(number.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action)
        assertTrue(action(layouts))
        val layout = layouts.single()
        wholeText(layout)
        var refused = false
        try { wholeText(layout.copy(size = IntSize(1, layout.size.height))) }
        catch (_: AssertionError) { refused = true }
        assertTrue("1px ordinal must fail the identical geometry oracle", refused)
        capturePaintedCard(label, target, fixture, id, names, layout)
    }

    private fun capturePaintedCard(label: String, target: SemanticsNodeInteraction, fixture: LibraryVisualFixture,
        id: String, names: List<String>, layout: TextLayoutResult) {
        val expected = LibraryVisualFixture.markers + fixture.background
        var bitmap: Bitmap? = null
        var counts = IntArray(expected.size)
        var box = IntArray(4)
        var attempts = 0
        var ready = false
        try {
            ui.waitUntil(10_000L) {
                bitmap?.recycle()
                bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
                val image = checkNotNull(bitmap)
                bounded(image)
                box = screenBox(target.fetchSemanticsNode(), image)
                counts = IntArray(expected.size)
                for (y in box[1] until box[3]) for (x in box[0] until box[2]) {
                    val index = expected.indexOf(image.getPixel(x, y))
                    if (index >= 0) counts[index]++
                }
                attempts++
                ready = counts.all { it >= 9 }
                ready
            }
        } catch (_: ComposeTimeoutException) { /* Preserve the last actual frame before failing readiness. */ }
        val image = checkNotNull(bitmap)
        try {
            val meta = metadata(label).put("gameId", id).put("source", fixture.source).put("title", fixture.title)
                .put("wholeGeometry", LibraryVisualFixture.wholeNode(target.fetchSemanticsNode()))
                .put("descriptions", JSONArray(names)).put("cardScreen", JSONArray(box.toList()))
                .put("sourceWidth", fixture.width).put("sourceHeight", fixture.height)
                .put("markerCounts", JSONArray(counts.toList())).put("sourcePaintReady", ready)
                .put("captureAttempts", attempts).put("ordinalFontSp", layout.layoutInput.style.fontSize.value)
                .put("ordinalText", layout.layoutInput.text.text)
            write(label, image, meta)
            assertTrue("source-specific image and all four edge markers must be painted", ready)
        } finally { image.recycle() }
        front()
    }

    private fun wholeNode(node: SemanticsNode) {
        LibraryVisualFixture.wholeNode(node)
    }

    private fun wholeText(layout: TextLayoutResult) {
        assertTrue(layout.lineCount > 0)
        for (line in 0 until layout.lineCount) {
            assertFalse("ordinal never ellipsizes", layout.isLineEllipsized(line))
            assertTrue("whole ordinal width", layout.getLineLeft(line) >= 0 &&
                layout.getLineRight(line) <= layout.size.width)
            assertTrue("whole ordinal height", layout.getLineTop(line) >= 0 &&
                layout.getLineBottom(line) <= layout.size.height)
        }
        assertEquals(layout.layoutInput.text.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
    }

    private fun screenBox(node: SemanticsNode, image: Bitmap): IntArray {
        wholeNode(node)
        val offset = IntArray(2)
        ui.activity.window.decorView.getLocationOnScreen(offset)
        val b = node.boundsInWindow
        val box = intArrayOf(b.left.toInt() + offset[0], b.top.toInt() + offset[1],
            b.right.toInt() + offset[0], b.bottom.toInt() + offset[1])
        check(box[0] >= 0 && box[1] >= 0 && box[2] <= image.width && box[3] <= image.height)
        check(box[0] < box[2] && box[1] < box[3])
        return box
    }

    private fun descendants(node: SemanticsNode): Sequence<SemanticsNode> = sequence {
        yield(node)
        for (child in node.children) yieldAll(descendants(child))
    }

    private fun metadata(label: String): JSONObject = JSONObject().put("label", label)
        .put("density", context.resources.displayMetrics.density)
        .put("fontScale", context.resources.configuration.fontScale)
        .put("overrides", JSONObject(Appearance.shown.value.overrides))

    private fun write(label: String, bitmap: Bitmap, meta: JSONObject) {
        check(Regex("[a-z0-9-]{1,80}").matches(label))
        check(frames.canonicalFile.parentFile == context.cacheDir.canonicalFile)
        bounded(bitmap)
        val png = File(frames, "$label.png")
        check(png.createNewFile())
        png.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        check(png.length() in 1..8_388_608)
        val data = meta.put("width", bitmap.width).put("height", bitmap.height).toString().toByteArray()
        check(data.size <= 131_072)
        val json = File(frames, "$label.json")
        check(json.createNewFile())
        json.writeBytes(data)
    }

    private fun bounded(bitmap: Bitmap) {
        check(bitmap.width <= 4096 && bitmap.height <= 4096 && bitmap.width.toLong() * bitmap.height <= 8_400_000)
    }

    private fun front(mainOnly: Boolean = true) {
        ui.waitUntil(5_000L) {
            val owned = instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == context.packageName
            owned && (!mainOnly || ui.activity.window.decorView.hasWindowFocus())
        }
        assertEquals(Lifecycle.State.RESUMED, ui.activity.lifecycle.currentState)
        if (mainOnly) assertTrue("real Main owns focus", ui.activity.window.decorView.hasWindowFocus())
        assertEquals("primary display only", 0, ui.activity.display?.displayId)
    }
}
