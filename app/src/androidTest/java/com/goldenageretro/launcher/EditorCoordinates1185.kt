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
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** Read-only public coordinate diagnostics, taken after the immutable alignment samples. */
internal class EditorCoordinates1185(private val frames: File) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    fun record(node: SemanticsNode, cursor: Rect) {
        val observation = JSONObject().put("logicalCursorRect", cursor.toString())
            .put("readRequestedAtUptimeMs", SystemClock.uptimeMillis())
        instrumentation.runOnMainSync {
            observation.put("layouts", layouts(node.layoutInfo)).put("semantics", semantics(node))
                .put("nativeViews", nativeViews())
        }
        val text = observation.put("status", "COMPLETE").toString(2)
        check(text.toByteArray().size <= 128 * 1024) { "INCOMPLETE: coordinate diagnostic byte bound" }
        File(frames, "selection-coordinates.json").writeText(text)
    }

    fun captureAfterRead() {
        instrumentation.waitForIdleSync()
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try { File(frames, "selection-coordinate-after.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        } } finally { bitmap.recycle() }
    }

    private fun layouts(start: LayoutInfo): JSONArray {
        val result = JSONArray()
        var next: LayoutInfo? = start
        var modifiers = 0
        while (next != null) {
            check(result.length() < 32 && next.isAttached) { "INCOMPLETE: attached bounded layout chain" }
            val current = next
            val root = current.coordinates.findRootCoordinates()
            val values = JSONArray()
            current.getModifierInfo().forEach { item ->
                check(++modifiers <= 192) { "INCOMPLETE: bounded public modifier coordinates" }
                values.put(JSONObject().put("type", item.modifier.javaClass.name)
                    .put("coordinates", coordinates(item.coordinates, root)))
            }
            result.put(JSONObject().put("coordinates", coordinates(current.coordinates, root))
                .put("modifiers", values))
            next = current.parentInfo
        }
        return result
    }

    private fun coordinates(value: LayoutCoordinates, root: LayoutCoordinates): JSONObject {
        check(value.isAttached && root.isAttached) { "INCOMPLETE: attached public coordinates" }
        return JSONObject().put("type", value.javaClass.name).put("size", value.size.toString())
            .put("windowPosition", value.positionInWindow().toString())
            .put("screenPosition", value.localToScreen(Offset.Zero).toString())
            .put("windowBounds", value.boundsInWindow(clipBounds = false).toString())
            .put("rootFull", root.localBoundingBoxOf(value, clipBounds = false).toString())
            .put("rootClipped", root.localBoundingBoxOf(value, clipBounds = true).toString())
            .put("motionFrame", value.introducesMotionFrameOfReference)
            .put("rootWithMotion", root.localPositionOf(value, Offset.Zero,
                includeMotionFrameOfReference = true).toString())
            .put("rootWithoutMotion", root.localPositionOf(value, Offset.Zero,
                includeMotionFrameOfReference = false).toString())
    }

    private fun semantics(start: SemanticsNode): JSONArray {
        val result = JSONArray()
        var next: SemanticsNode? = start
        while (next != null) {
            check(result.length() < 32) { "INCOMPLETE: bounded semantics ancestors" }
            val scroll = next.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
            result.put(JSONObject().put("id", next.id).put("window", next.boundsInWindow.toString())
                .put("scroll", scroll?.value?.invoke()).put("maxScroll", scroll?.maxValue?.invoke()))
            next = next.parent
        }
        return result
    }

    private fun nativeViews(): JSONArray {
        val result = JSONArray()
        val pending = ArrayDeque<View>()
        WindowInspector.getGlobalWindowViews().filter {
            it.context.packageName == instrumentation.targetContext.packageName
        }.forEach { pending.add(it) }
        while (pending.isNotEmpty()) {
            check(result.length() < 128) { "INCOMPLETE: bounded own native view tree" }
            val view = pending.removeFirst()
            val screen = IntArray(2)
            val window = IntArray(2)
            view.getLocationOnScreen(screen)
            view.getLocationInWindow(window)
            result.put(JSONObject().put("type", view.javaClass.name).put("parent", view.parent?.javaClass?.name)
                .put("screen", JSONArray(screen.toList())).put("window", JSONArray(window.toList()))
                .put("left", view.left).put("top", view.top).put("width", view.width).put("height", view.height)
                .put("scrollX", view.scrollX).put("scrollY", view.scrollY).put("matrix", view.matrix.toString()))
            if (view is ViewGroup) for (index in 0 until view.childCount) pending.add(view.getChildAt(index))
        }
        return result
    }
}
