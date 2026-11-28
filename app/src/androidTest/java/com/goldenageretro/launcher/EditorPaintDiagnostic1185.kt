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
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** Read-only paint observations; later frames never replace or pass the original failed heading assertion. */
internal class EditorPaintDiagnostic1185(private val ui: ComposeContentTestRule, private val frames: File) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private data class Geometry(val heading: Rect, val json: JSONObject)

    fun original(view: View, roi: Rect, accent: Int, painted: Int) {
        val target = File(frames, "paint-original.json")
        check(!target.exists())
        val report = JSONObject().put("originalRoi", roi.toShortString()).put("accentRgb", accent)
            .put("originalPaintedPixels", painted)
            .put("observedAfterOriginalCountAtUptimeMs", SystemClock.uptimeMillis())
            .put("geometryAfterOriginalCount", geometry(view).json).put("atomicWithOriginalFrame", false)
        target.writeText(report.toString(2))
    }

    fun record(view: View, originalRoi: Rect, accent: Int, painted: Int) {
        check(Build.VERSION.SDK_INT == 30) { "diagnostic is admitted only for the API30 fixture" }
        check(view.context.packageName == app.packageName)
        val samples = JSONArray()
        val report = JSONObject().put("originalRoi", originalRoi.toShortString()).put("accentRgb", accent)
            .put("originalPaintedPixels", painted).put("originalResult", "FAIL_RETHROWN")
            .put("initialGeometryAtomicWithOriginalFrame", false)
            .put("failureObservedAtUptimeMs", SystemClock.uptimeMillis())
            .put("initialGeometryAfterFailure", geometry(view).json).put("samples", samples)
        val target = File(frames, "paint-failure.json")
        check(!target.exists())
        target.writeText(report.toString(2))
        for (index in 0..3) {
            if (index > 0) SystemClock.sleep(100)
            val before = geometry(view)
            val started = SystemClock.uptimeMillis()
            val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
            val pixels = try {
                val file = File(frames, "paint-failure-$index.png")
                check(!file.exists())
                file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                count(bitmap, before.heading, accent)
            } finally { bitmap.recycle() }
            samples.put(JSONObject().put("index", index).put("before", before.json)
                .put("after", geometry(view).json).put("captureStartedAtUptimeMs", started)
                .put("captureEndedAtUptimeMs", SystemClock.uptimeMillis()).put("paintedPixels", pixels)
                .put("animation", animation()))
            target.writeText(report.toString(2))
        }
    }

    private fun geometry(view: View): Geometry {
        val native = JSONObject()
        val origin = IntArray(2)
        instrumentation.runOnMainSync {
            view.getLocationOnScreen(origin)
            val window = IntArray(2)
            view.getLocationInWindow(window)
            val visible = Rect()
            view.getWindowVisibleDisplayFrame(visible)
            val params = view.layoutParams as WindowManager.LayoutParams
            val insets = ViewCompat.getRootWindowInsets(view)
            native.put("screen", JSONArray(origin.toList())).put("window", JSONArray(window.toList()))
                .put("rootIdentity", System.identityHashCode(view)).put("rootClass", view.javaClass.name)
                .put("windowType", params.type)
                .put("width", view.width).put("height", view.height).put("focused", view.hasWindowFocus())
                .put("visibleDisplayFrame", visible.toShortString()).put("flags", params.flags)
                .put("softInputMode", params.softInputMode).put("windowAnimations", params.windowAnimations)
                .put("insets", insets?.getInsets(WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.ime())?.toString() ?: "UNAVAILABLE")
        }
        val heading = ui.onNode(hasText(app.getString(R.string.edit1073_heading))).fetchSemanticsNode().boundsInWindow
        val label = ui.onNode(hasText(app.getString(R.string.edit1073_close))).fetchSemanticsNode()
        val button = generateSequence(label) { it.parent }.first {
            it.config.getOrNull(SemanticsActions.OnClick) != null
        }.layoutInfo.coordinates
        check(button.isAttached)
        val close = button.positionInWindow()
        val roi = Rect((heading.left + origin[0]).toInt(), (heading.top + origin[1]).toInt(),
            (heading.right + origin[0]).toInt(), (heading.bottom + origin[1]).toInt())
        native.put("headingRoi", roi.toShortString()).put("closeOriginX", close.x + origin[0])
            .put("closeOriginY", close.y + origin[1]).put("closeWidth", button.size.width)
            .put("closeHeight", button.size.height)
        return Geometry(roi, native)
    }

    private fun count(bitmap: Bitmap, region: Rect, accent: Int): Any {
        if (region.isEmpty || !Rect(0, 0, bitmap.width, bitmap.height).contains(region)) return "UNAVAILABLE_ROI"
        var pixels = 0
        for (y in region.top until region.bottom) for (x in region.left until region.right) {
            if ((bitmap.getPixel(x, y) and 0xffffff) == accent) pixels++
        }
        return pixels
    }

    // This read-only diagnostic is API30-only; the public statistics were deprecated from33.
    @Suppress("DEPRECATION")
    private fun animation(): JSONObject = runCatching {
        val stats = checkNotNull(instrumentation.uiAutomation.windowAnimationFrameStats)
        val times = JSONArray()
        for (index in maxOf(0, stats.frameCount - 8) until stats.frameCount) {
            times.put(stats.getFramePresentedTimeNano(index))
        }
        JSONObject().put("frameCount", stats.frameCount).put("lastPresentedTimesNano", times)
    }.getOrElse { error ->
        JSONObject().put("status", "UNAVAILABLE").put("reason", error.javaClass.simpleName)
    }
}
