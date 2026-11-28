/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.graphics.Bitmap
import android.view.inspector.WindowInspector
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.IntSize
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.art.GameEdits
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue

/** Real layout measurements and bounded negative controls, never a substitute renderer. */
internal class EditorMaximumLayout1184(private val ui: ComposeContentTestRule, private val frames: File) {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext

    fun text(resource: Int, sp: Float, label: String, fieldValue: String? = null) {
        ui.waitForIdle()
        val match = if (fieldValue == null) hasText(app.getString(resource))
            else hasContentDescription(app.getString(resource))
        val node = ui.onNode(match, useUnmergedTree = true).fetchSemanticsNode()
        val geometry = LibraryVisualFixture.wholeNode(node)
        geometry.put("nativeViewport", usableViewport(node))
        if (fieldValue == null) recordAction(node, resource, geometry)
        val layouts = mutableListOf<TextLayoutResult>()
        assertTrue(checkNotNull(node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action)(layouts))
        val layout = layouts.single()
        assertEquals(fieldValue ?: app.getString(resource), layout.layoutInput.text.text)
        assertEquals("actual rendered role maximum with approved compact label scaling", sp,
            layout.layoutInput.style.fontSize.value, 0.001f)
        geometry.put("text", layout.layoutInput.text.text).put("fontSp", sp).put("lines", layout.lineCount)
            .put("textSize", layout.size.toString()).put("measurements", measurements(layout))
            .put("oracleCompleted", false).put("negativeWidthRefused", false).put("negativeHeightRefused", false)
            .put("negativeMissingTextRefused", false)
        val target = File(frames, "$label-layout.json")
        target.writeText(geometry.toString())
        wholeText(layout)
        assertThrows(AssertionError::class.java) { wholeText(layout.copy(size = IntSize(1, layout.size.height))) }
        assertThrows(AssertionError::class.java) { wholeText(layout.copy(size = IntSize(layout.size.width, 1))) }
        assertThrows(AssertionError::class.java) {
            wholeText(layout, requiredCharacters = layout.layoutInput.text.length + 1)
        }
        geometry.put("oracleCompleted", true).put("negativeWidthRefused", true).put("negativeHeightRefused", true)
            .put("negativeMissingTextRefused", true)
        target.writeText(geometry.toString())
    }

    fun focusedTitleHost() {
        ui.waitForIdle()
        val field = ui.onNode(hasContentDescription(app.getString(R.string.edit1073_title)))
            .fetchSemanticsNode()
        val host = checkNotNull(generateSequence(field.parent) { it.parent }.firstOrNull {
            it.config.getOrNull(SemanticsProperties.Focused) != null
        })
        val target = File(frames, "focused-title-host.json")
        val result = JSONObject().put("full", maximumBounds1184(host, false).toString())
            .put("clipped", maximumBounds1184(host, true).toString()).put("oracleCompleted", false)
        target.writeText(result.toString())
        result.put("whole", LibraryVisualFixture.wholeNode(host)).put("viewport", usableViewport(host))
            .put("oracleCompleted", true)
        target.writeText(result.toString())
    }

    private fun recordAction(node: SemanticsNode, resource: Int, geometry: JSONObject) {
        if (resource !in setOf(R.string.edit1073_choose, R.string.edit1073_found_cover,
            R.string.overlays1077_choose_game, R.string.edit1073_close)) return
        val button = checkNotNull(generateSequence(node.parent) { it.parent }.firstOrNull {
            it.config.getOrNull(SemanticsProperties.Role) == Role.Button
        })
        geometry.put("actionGeometry", LibraryVisualFixture.wholeNode(button))
            .put("actionViewport", usableViewport(button))
    }

    private fun measurements(layout: TextLayoutResult): JSONObject = JSONObject()
        .put("overflowWidth", layout.didOverflowWidth).put("overflowHeight", layout.didOverflowHeight)
        .put("paragraphWidth", layout.multiParagraph.width).put("paragraphHeight", layout.multiParagraph.height)
        .put("maxLines", layout.layoutInput.maxLines).put("overflow", layout.layoutInput.overflow.toString())
        .put("lineGeometry", JSONArray().apply {
            for (line in 0 until layout.lineCount) put(JSONObject().put("left", layout.getLineLeft(line))
                .put("right", layout.getLineRight(line)).put("top", layout.getLineTop(line))
                .put("bottom", layout.getLineBottom(line)).put("ellipsis", layout.isLineEllipsized(line))
                .put("visibleEnd", layout.getLineEnd(line, visibleEnd = true)))
        })

    private fun usableViewport(node: SemanticsNode): JSONObject {
        var result: JSONObject? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val view = WindowInspector.getGlobalWindowViews().single {
                it.hasWindowFocus() && it.context.packageName == app.packageName
            }
            val insets = checkNotNull(ViewCompat.getRootWindowInsets(view))
            val edge = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            val bounds = node.boundsInWindow
            assertTrue("label is outside system bars and current keyboard: $bounds / $edge",
                bounds.left >= edge.left &&
                bounds.top >= edge.top && bounds.right <= view.width - edge.right &&
                    bounds.bottom <= view.height - edge.bottom)
            result = JSONObject().put("width", view.width).put("height", view.height).put("insets", edge.toString())
                .put("ime", insets.isVisible(WindowInsetsCompat.Type.ime())).put("boundsInWindow", bounds.toString())
        }
        return checkNotNull(result)
    }

    private fun wholeText(layout: TextLayoutResult, requiredCharacters: Int = layout.layoutInput.text.length) {
        // The paragraph can reserve more width than its drawn line. Check complete line/character bounds instead.
        assertTrue("rendered text has lines", layout.lineCount > 0)
        for (line in 0 until layout.lineCount) {
            assertFalse("text must not be ellipsized", layout.isLineEllipsized(line))
            assertTrue("line fits actual width", layout.getLineLeft(line) >= -1f &&
                layout.getLineRight(line) <= layout.size.width + 1f)
            assertTrue("line fits actual height", layout.getLineTop(line) >= -1f &&
                layout.getLineBottom(line) <= layout.size.height + 1f)
        }
        assertEquals("all label characters rendered", requiredCharacters,
            layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
    }

    companion object {
        fun seedCover(app: Context, id: String) {
            require(UUID_PATTERN.matches(id))
            assertFalse("fresh synthetic folder only", GameEdits.folder(app, id).exists())
            val bitmap = Bitmap.createBitmap(48, 72, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(0xff19b7f3.toInt())
                val bytes = ByteArrayOutputStream().use { output ->
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)); output.toByteArray()
                }
                assertNull("synthetic own cover fixture", GameEdits(app).storeCover(id, bytes))
            } finally { bitmap.recycle() }
        }

        fun hashes(folder: File): Map<String, String> = folder.walkTopDown().filter { it.isFile }.associate {
            it.relativeTo(folder).path to MessageDigest.getInstance("SHA-256").digest(it.readBytes())
                .joinToString("") { byte -> "%02x".format(byte.toInt() and 255) }
        }

        private val UUID_PATTERN = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    }
}
