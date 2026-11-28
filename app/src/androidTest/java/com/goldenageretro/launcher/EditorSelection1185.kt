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
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.MessageDigest
import kotlin.math.ceil
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue

/** First-request painted cursor alignment and a real native handle drag; no focus/selection state injection. */
internal class EditorSelection1185(private val ui: ComposeContentTestRule, private val frames: File) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val density = app.resources.displayMetrics.density
    private val title get() = ui.onNode(hasContentDescription(app.getString(R.string.edit1073_title)))

    fun checkAndDrag(focus: Int, handle: Int, drafts: GameEditDrafts) {
        val readings = (0..3).map { index ->
            if (index > 0) {
                ui.mainClock.advanceTimeBy(220)
                ui.waitForIdle()
                SystemClock.sleep(220)
            }
            read(focus, handle, "selection-sample-$index.png")
        }
        val reading = readings.firstOrNull { it.marks.caret.size == 1 } ?: readings.first()
        reading.result.put("samples", JSONArray().apply { readings.forEach { put(JSONObject(it.result.toString())) } })
        reading.target.writeText(reading.result.toString(2))
        File(frames, "selection-sample-${readings.indexOf(reading)}.png")
            .copyTo(File(frames, "selection-before.png"))
        val coordinates = EditorCoordinates1185(frames)
        coordinates.record(title.fetchSemanticsNode(), reading.layout.getCursorRect(reading.range.start))
        ui.waitForIdle()
        coordinates.captureAfterRead()
        readings.forEach { sample ->
            assertEquals("INCOMPLETE: stable requested field", reading.field, sample.field)
            assertEquals("INCOMPLETE: stable requested selection", reading.range, sample.range)
            assertEquals("INCOMPLETE: unique painted handle in each sample", 1, sample.marks.handle.size)
            assertTrue("INCOMPLETE: ambiguous painted caret", sample.marks.caret.size <= 1)
            if (sample.marks.caret.size == 1) EditorSelectionPixels1185.aligned(sample.marks, density)
        }
        val marks = reading.marks
        val target = reading.target
        val result = reading.result
        EditorSelectionPixels1185.aligned(marks, density)
        negatives(marks)
        result.put("alignmentCompleted", true).put("negativeControlsRefused", 3)
        target.writeText(result.toString(2))
        val before = drafts.title.value
        val dirty = drafts.dirty.value
        val handleBox = marks.handle.single()
        val first = reading.layout.getBoundingBox(0)
        drag(handleBox.exactCenterX(), handleBox.exactCenterY(), reading.field.left + first.center.x)
        ui.waitUntil(3_000) {
            title.fetchSemanticsNode().config.getOrNull(SemanticsProperties.TextSelectionRange)?.let {
                it.collapsed && it.start < reading.range.start
            } == true
        }
        val after = title.fetchSemanticsNode()
        assertTrue(after.config.getOrNull(SemanticsProperties.Focused) == true)
        assertEquals(before, drafts.title.value)
        assertEquals(dirty, drafts.dirty.value)
        assertFalse("drag does not manufacture an edit", drafts.dirty.value)
        result.put("selectionAfter", after.config.getOrNull(SemanticsProperties.TextSelectionRange).toString())
            .put("afterWindows", windows()).put("dragCompleted", true)
        target.writeText(result.toString(2))
        val afterFrame = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try { File(frames, "selection-after.png").outputStream().use {
            check(afterFrame.compress(Bitmap.CompressFormat.PNG, 100, it))
        } } finally { afterFrame.recycle() }
    }

    private data class SelectionReading1185(val marks: EditorSelectionPixels1185.SelectionMarks1185, val field: Rect,
        val range: TextRange, val layout: TextLayoutResult, val target: File, val result: JSONObject)

    private fun read(focus: Int, handle: Int, frame: String): SelectionReading1185 {
        val node = title.fetchSemanticsNode()
        val range = checkNotNull(node.config.getOrNull(SemanticsProperties.TextSelectionRange))
        assertTrue("requested Title is focused", node.config.getOrNull(SemanticsProperties.Focused) == true)
        assertTrue("first requested cursor is collapsed", range.collapsed)
        val layout = mutableListOf<TextLayoutResult>()
        assertTrue(checkNotNull(node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action)(layout))
        val native = windows()
        val origin = native.getJSONArray("focusedOrigin")
        val bounds = node.boundsInWindow
        val field = Rect((bounds.left + origin.getInt(0)).toInt(), (bounds.top + origin.getInt(1)).toInt(),
            (bounds.right + origin.getInt(0)).toInt(), (bounds.bottom + origin.getInt(1)).toInt())
        val viewport = native.getJSONArray("viewport")
        val clockMs = ui.mainClock.currentTime
        val captureRequestedAt = SystemClock.uptimeMillis()
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) { "INCOMPLETE: no compositor" }
        val marks = try {
            File(frames, frame).outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            EditorSelectionPixels1185.measure(bitmap, field,
                Rect(viewport.getInt(0), viewport.getInt(1), viewport.getInt(2), viewport.getInt(3)),
                focus, handle, density)
        } finally { bitmap.recycle() }
        val result = native.put("field", field.toShortString()).put("selectionBefore", range.toString())
            .put("density", density).put("marks", marks.json()).put("testClockMs", clockMs)
            .put("captureRequestedAtUptimeMs", captureRequestedAt).put("alignmentCompleted", false)
            .put("dragCompleted", false).put("text", layout.single().layoutInput.text.text)
        val target = File(frames, "selection-observation.json")
        return SelectionReading1185(marks, field, range, layout.single(), target, result)
    }

    private data class SelectionCorpus1185(val point: String, val hash: String, val field: Rect,
        val viewport: Rect, val density: Float, val passes: Boolean)

    fun qualifyCorpus(nonce: String, focus: Int, handle: Int) {
        require(nonce.matches(Regex("[0-9a-f]{32}")))
        val cases = listOf(
            SelectionCorpus1185("portrait", "1b1649769ad602c9f1066d0ddcdcf667a61049b3c859342b9b8c7fbce6feba42",
                Rect(106, 401, 974, 500), Rect(0, 63, 1080, 1053), 2.625f, true),
            SelectionCorpus1185("landscape", "89b9e9ed028ab8ad6ca3e07e14e40e3378a8dbe97be9e4e3ac2faf520d9396a8",
                Rect(340, 207, 981, 256), Rect(0, 31, 1080, 285), 1.3f, false))
        val results = JSONArray()
        for (case in cases) {
            val bitmap = corpusBitmap(case, nonce)
            val marks = try {
                EditorSelectionPixels1185.measure(bitmap, case.field, case.viewport, focus, handle, case.density)
            } finally { bitmap.recycle() }
            assertEquals(1, marks.caret.size)
            assertEquals(1, marks.handle.size)
            if (case.passes) {
                EditorSelectionPixels1185.aligned(marks, case.density)
                negatives(marks, case.density)
            } else {
                assertTrue("retained red contains actual displaced components",
                    kotlin.math.abs(marks.caret.single().bottom - marks.handle.single().top) > 12 * case.density)
                assertThrows(AssertionError::class.java) { EditorSelectionPixels1185.aligned(marks, case.density) }
            }
            results.put(JSONObject().put("point", case.point).put("sha256", case.hash)
                .put("marks", marks.json()).put("expectedAligned", case.passes))
        }
        File(frames, "selection-corpus.json").writeText(JSONObject().put("cases", results)
            .put("positiveAndKnownRedCompleted", true).put("negativeControlsRefused", 3).toString(2))
    }

    private fun corpusBitmap(case: SelectionCorpus1185, nonce: String): Bitmap {
        val corpus = File(app.cacheDir, "qa-selection-$nonce")
        val bytes = File(corpus, "${case.point}.png").readBytes()
        require(bytes.size in 1..2_000_000)
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        assertEquals("original retained compositor bytes", case.hash, hash)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        assertEquals(1080, bounds.outWidth)
        assertEquals(if (case.point == "portrait") 1920 else 624, bounds.outHeight)
        return checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
    }

    private fun negatives(marks: EditorSelectionPixels1185.SelectionMarks1185, scale: Float = density) {
        val shifted = Rect(marks.handle.single()).apply { offset(0, ceil(12 * scale).toInt()) }
        for (handles in listOf(listOf(shifted), emptyList(), marks.handle + marks.handle)) {
            assertThrows(AssertionError::class.java) {
                EditorSelectionPixels1185.aligned(marks.copy(handle = handles), scale)
            }
        }
    }

    private fun windows(): JSONObject {
        val result = JSONObject()
        instrumentation.runOnMainSync {
            val owned = WindowInspector.getGlobalWindowViews().filter { it.context.packageName == app.packageName }
            val focused = owned.single { it.hasWindowFocus() }
            val origin = IntArray(2)
            focused.getLocationOnScreen(origin)
            val insets = checkNotNull(ViewCompat.getRootWindowInsets(focused))
            assertTrue("actual requested IME retained", insets.isVisible(WindowInsetsCompat.Type.ime()))
            val edge = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            result.put("focusedOrigin", JSONArray(origin.toList()))
                .put("viewport", JSONArray(listOf(origin[0] + edge.left, origin[1] + edge.top,
                    origin[0] + focused.width - edge.right, origin[1] + focused.height - edge.bottom)))
            val views = JSONArray()
            owned.forEach { view ->
                val screen = IntArray(2)
                val window = IntArray(2)
                view.getLocationOnScreen(screen)
                view.getLocationInWindow(window)
                val params = view.layoutParams as WindowManager.LayoutParams
                views.put(JSONObject().put("class", view.javaClass.name).put("focus", view.hasWindowFocus())
                    .put("screen", JSONArray(screen.toList())).put("window", JSONArray(window.toList()))
                    .put("width", view.width).put("height", view.height).put("mode", params.softInputMode)
                    .put("type", params.type).put("x", params.x).put("y", params.y).put("gravity", params.gravity))
            }
            result.put("ownedViews", views)
        }
        return result
    }

    private fun drag(fromX: Float, y: Float, toX: Float) {
        val down = SystemClock.uptimeMillis()
        motion(down, down, MotionEvent.ACTION_DOWN, fromX, y)
        for (step in 1..12) motion(down, down + step * 16L, MotionEvent.ACTION_MOVE,
            fromX + (toX - fromX) * step / 12, y)
        val end = down + 12 * 16L + 150
        motion(down, end, MotionEvent.ACTION_MOVE, toX, y)
        motion(down, end, MotionEvent.ACTION_UP, toX, y)
        instrumentation.waitForIdleSync()
        ui.waitForIdle()
    }

    private fun motion(down: Long, at: Long, action: Int, x: Float, y: Float) {
        val event = MotionEvent.obtain(down, at, action, x, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try { assertTrue("Android accepts handle gesture", instrumentation.uiAutomation.injectInputEvent(event, true)) }
        finally { event.recycle() }
    }
}
