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
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import android.view.inspector.WindowInspector
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.Theme
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** Read-only native window/inset observations and unmodified compositor frames, bounded to one owned editor. */
internal class EditImeObservation1183(
    private val ui: ComposeContentTestRule,
    private val frames: File,
    private val width: Int,
    private val height: Int,
    private val theme: Theme,
) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private var root: View? = null

    data class Sample(val ime: Boolean, val focused: Boolean, val owned: Boolean)
    data class EditImeResult1183(val stable: Boolean, val sawIme: Boolean, val samples: List<Sample>)

    private fun currentRoot(): View {
        var current: View? = null
        instrumentation.runOnMainSync {
            current = WindowInspector.getGlobalWindowViews().single {
                it.hasWindowFocus() && it.context.packageName == app.packageName
            }
        }
        val found = checkNotNull(current)
        check(root == null || root === found) { "selected editor root changed" }
        root = found
        return found
    }

    fun snapshot(): Sample {
        val node = ui.onNode(hasContentDescription(app.getString(R.string.edit1073_title))).fetchSemanticsNode()
        val focused = node.config.getOrNull(SemanticsProperties.Focused) == true
        val view = currentRoot()
        var ime = false
        var owned = false
        instrumentation.runOnMainSync {
            ime = ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true
            owned = view.hasWindowFocus()
        }
        return Sample(ime, focused, owned)
    }

    fun watch(touch: () -> Unit): EditImeResult1183 {
        val view = currentRoot()
        val seen = AtomicBoolean(false)
        val listener = ViewTreeObserver.OnGlobalLayoutListener {
            if (ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true) seen.set(true)
        }
        instrumentation.runOnMainSync { view.viewTreeObserver.addOnGlobalLayoutListener(listener) }
        val samples = mutableListOf<Sample>()
        var stable = false
        try {
            touch()
            val deadline = SystemClock.elapsedRealtime() + 10_000
            var since: Long? = null
            while (SystemClock.elapsedRealtime() < deadline && !stable) {
                val sample = snapshot()
                if (samples.lastOrNull() != sample) samples.add(sample)
                check(samples.size <= 64) { "bounded IME state transitions" }
                if (sample.ime) seen.set(true)
                val now = SystemClock.elapsedRealtime()
                since = if (sample.ime && sample.focused && sample.owned) since ?: now else null
                stable = since?.let { now - it >= 1_500 } == true
                if (!stable) SystemClock.sleep(40)
            }
        } finally {
            instrumentation.runOnMainSync { view.viewTreeObserver.removeOnGlobalLayoutListener(listener) }
        }
        return EditImeResult1183(stable, seen.get(), samples.toList())
    }

    fun capture(label: String, requireHeading: Boolean) {
        ui.waitForIdle()
        val view = currentRoot()
        val heading = if (requireHeading) headingBounds(view) else null
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) { "compositor unavailable" }
        try {
            assertEquals("actual frame width", width, bitmap.width)
            assertEquals("actual frame height", height, bitmap.height)
            val target = File(frames, "$label.png")
            check(!target.exists())
            target.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            if (heading != null) requirePaintedHeading(view, bitmap, heading)
        } finally { bitmap.recycle() }
    }

    private fun headingBounds(view: View): Rect {
        val node = ui.onNode(hasText(app.getString(R.string.edit1073_heading))).fetchSemanticsNode()
        val offset = IntArray(2)
        instrumentation.runOnMainSync { view.getLocationOnScreen(offset) }
        val b = node.boundsInWindow
        val left = b.left.toInt() + offset[0]
        val top = b.top.toInt() + offset[1]
        val right = b.right.toInt() + offset[0]
        val bottom = b.bottom.toInt() + offset[1]
        return Rect(left, top, right, bottom)
    }

    private fun requirePaintedHeading(view: View, bitmap: Bitmap, heading: Rect) {
        val left = heading.left
        val top = heading.top
        val right = heading.right
        val bottom = heading.bottom
        check(left >= 0 && top >= 0 && right <= bitmap.width && bottom <= bitmap.height)
        check(left < right && top < bottom)
        val accent = theme.ink(ColorRole.ACCENT).toArgb() and 0xffffff
        var painted = 0
        for (y in top until bottom) for (x in left until right) {
            if ((bitmap.getPixel(x, y) and 0xffffff) == accent) painted++
        }
        val diagnostic = EditorPaintDiagnostic1185(ui, frames)
        try {
            assertTrue("precondition: editor heading painted in current compositor frame ($painted pixels)",
                painted >= 8)
            EditorHeadingPixels1185.requireHeading(bitmap, Rect(left, top, right, bottom), accent,
                view.resources.displayMetrics.density)
        } catch (failure: AssertionError) {
            runCatching {
                diagnostic.original(view, Rect(left, top, right, bottom), accent, painted)
                diagnostic.record(view, Rect(left, top, right, bottom), accent, painted)
            }.onFailure(failure::addSuppressed)
            throw failure
        }
        diagnostic.original(view, Rect(left, top, right, bottom), accent, painted)
    }

    fun record(point: String, result: EditImeResult1183, editsExist: Boolean) {
        val samples = JSONArray()
        result.samples.forEach { sample ->
            samples.put(JSONObject().put("ime", sample.ime).put("focused", sample.focused).put("owned", sample.owned))
        }
        val value = JSONObject().put("point", point).put("width", width).put("height", height)
            .put("stable", result.stable).put("sawIme", result.sawIme).put("editsExist", editsExist)
            .put("samples", samples).put("externalHierarchyDump", false)
        File(frames, "observation.json").writeText(value.toString(2))
    }
}
