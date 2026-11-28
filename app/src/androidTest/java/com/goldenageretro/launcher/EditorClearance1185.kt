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
import android.view.inspector.WindowInspector
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.math.ceil
import kotlin.math.floor
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue

/** Separate clearance obligation: complete popup pixels, never clipped to the app's safe viewport. */
internal class EditorClearance1185(private val ui: ComposeContentTestRule, private val frames: File) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext

    private data class Geometry(val root: Int, val originX: Int, val originY: Int,
        val viewport: Rect, val popup: Rect, val close: Rect) {
        fun json(): JSONObject = JSONObject().put("root", root).put("originX", originX).put("originY", originY)
            .put("viewport", viewport.toShortString()).put("popup", popup.toShortString())
            .put("close", close.toShortString())
    }

    fun verify(handleColor: Int) {
        controls()
        ui.waitForIdle()
        val before = geometry()
        val started = SystemClock.uptimeMillis()
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) { "INCOMPLETE: no compositor" }
        val handles = try {
            File(frames, "clearance-before.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            EditorSelectionPixels1185.handles(bitmap, before.popup, handleColor, app.resources.displayMetrics.density)
        } finally { bitmap.recycle() }
        val ended = SystemClock.uptimeMillis()
        val after = geometry()
        val report = JSONObject().put("before", before.json()).put("after", after.json())
            .put("captureStartedAtUptimeMs", started).put("captureEndedAtUptimeMs", ended)
            .put("handles", JSONArray(handles.map { it.toShortString() })).put("clearanceCompleted", false)
            .put("negativeControlsRefused", 6)
        val target = File(frames, "clearance-observation.json")
        target.writeText(report.toString(2))
        assertEquals("INCOMPLETE: geometry changed around compositor capture", before, after)
        requireClearance(handles, before.viewport, before.close)
        report.put("clearanceCompleted", true)
        target.writeText(report.toString(2))
    }

    private fun geometry(): Geometry {
        var native: Geometry? = null
        instrumentation.runOnMainSync {
            val owned = WindowInspector.getGlobalWindowViews().filter { it.context.packageName == app.packageName }
            assertEquals("INCOMPLETE: unique focused owned window required", 1, owned.count { it.hasWindowFocus() })
            assertEquals("INCOMPLETE: unique owned selection popup required", 1,
                owned.count { it.javaClass.name == "androidx.compose.ui.window.PopupLayout" })
            val focused = owned.single { it.hasWindowFocus() }
            val popup = owned.single { it.javaClass.name == "androidx.compose.ui.window.PopupLayout" }
            val origin = IntArray(2)
            val anchor = IntArray(2)
            focused.getLocationOnScreen(origin)
            popup.getLocationOnScreen(anchor)
            val insets = checkNotNull(ViewCompat.getRootWindowInsets(focused))
            assertTrue("INCOMPLETE: requested IME must remain visible", insets.isVisible(WindowInsetsCompat.Type.ime()))
            val edge = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            native = Geometry(System.identityHashCode(focused), origin[0], origin[1],
                Rect(origin[0] + edge.left, origin[1] + edge.top,
                    origin[0] + focused.width - edge.right, origin[1] + focused.height - edge.bottom),
                Rect(anchor[0], anchor[1], anchor[0] + popup.width, anchor[1] + popup.height), Rect())
        }
        val value = checkNotNull(native)
        val label = ui.onNode(hasText(app.getString(R.string.edit1073_close))).fetchSemanticsNode()
        val button = generateSequence(label) { it.parent }.first {
            it.config.getOrNull(SemanticsActions.OnClick) != null
        }
        val coordinates = button.layoutInfo.coordinates
        check(coordinates.isAttached) { "INCOMPLETE: Close coordinates detached" }
        val position = coordinates.positionInWindow()
        val left = position.x + value.originX
        val top = position.y + value.originY
        return value.copy(close = Rect(floor(left).toInt(), floor(top).toInt(),
            ceil(left + coordinates.size.width).toInt(), ceil(top + coordinates.size.height).toInt()))
    }

    private fun requireClearance(handles: List<Rect>, viewport: Rect, close: Rect) {
        assertEquals("INCOMPLETE: unique whole painted handle required", 1, handles.size)
        assertTrue("INCOMPLETE: nonempty viewport and Close geometry required", !viewport.isEmpty && !close.isEmpty)
        val handle = handles.single()
        assertTrue("whole handle must fit app safe viewport: $handle / $viewport", viewport.contains(handle))
        val visibleClose = Rect(close)
        if (visibleClose.intersect(viewport)) {
            assertTrue("handle must not cover visible Close click target: $handle / $visibleClose",
                !Rect.intersects(handle, visibleClose))
        }
    }

    private fun controls() {
        val viewport = Rect(0, 0, 100, 100)
        val close = Rect(0, 80, 100, 100)
        val touching = listOf(Rect(40, 60, 60, 80))
        requireClearance(touching, viewport, close)
        requireClearance(listOf(Rect(40, 80, 60, 100)), viewport, Rect(0, 110, 100, 130))
        assertThrows(AssertionError::class.java) {
            requireClearance(listOf(Rect(40, 60, 60, 81)), viewport, close)
        }
        assertThrows(AssertionError::class.java) {
            requireClearance(listOf(Rect(40, 80, 60, 101)), viewport, Rect(0, 110, 100, 130))
        }
        for (invalid in listOf(emptyList(), touching + touching)) {
            assertThrows(AssertionError::class.java) { requireClearance(invalid, viewport, close) }
        }
        assertThrows(AssertionError::class.java) { requireClearance(touching, Rect(), close) }
        assertThrows(AssertionError::class.java) { requireClearance(touching, viewport, Rect()) }
    }
}
