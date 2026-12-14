/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Process
import android.system.Os
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import com.goldenageretro.launcher.PlatformButtonStyle
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.setup.DeviceStorageProbe
import com.goldenageretro.launcher.controls.AndroidControllerProbe
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual Main rendering, with an isolated look and bounded, nonce-owned captures. */
@RunWith(AndroidJUnit4::class)
class MaximumTextMainQaTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private lateinit var lookRoot: File
    private lateinit var frames: File
    private var priorPictures: File? = null
    private var originals: Map<String, ByteArray?> = emptyMap()
    private var bound = false
    private var originalButtons: Boolean? = null

    @Before fun bindPrivateLook() {
        assertEquals("com.goldenageretro.launcher.themeproof", context.packageName)
        assertEquals("THEME TEST - GoldenAge Retro",
            context.applicationInfo.loadLabel(context.packageManager).toString())
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("maximumTextQa-mode"))
        val nonce = InstrumentationRegistry.getArguments().getString("maximumTextQa-capture").orEmpty()
        require(nonce.matches(Regex("[0-9a-f]{32}")))
        // Classic supplies a measurable baseline. Exercise Polished at maximum size.
        ui.runOnUiThread {
            originalButtons = PlatformButtonStyle.isPolished(context)
            PlatformButtonStyle.setPolished(context, false)
        }
        ui.waitUntil(STARTUP_MS) {
            ui.onAllNodesWithText(context.getString(R.string.library)).fetchSemanticsNodes().isNotEmpty()
        }
        requireFront()
        tab(R.string.library).assertIsSelected()
        originals = listOf("appearance.json", "appearance.json.bak").associateWith {
            File(context.filesDir, it).takeIf(File::exists)?.readBytes()
        }
        frames = File(context.cacheDir, "qa-max-text-$nonce")
        check(frames.mkdir())
        owned(frames)
        lookRoot = File(context.cacheDir, "qa-max-look-" + UUID.randomUUID())
        check(lookRoot.mkdir())
        owned(lookRoot)
        priorPictures = AppearancePictures.testRoot
        bound = true
        AppearancePictures.testRoot = File(lookRoot, "pictures")
        Appearance.load(File(lookRoot, "appearance.json"))
        ui.waitForIdle()
    }

    @After fun restorePrivateOwner() {
        try {
            if (bound) {
                AppearancePictures.testRoot = priorPictures
                Appearance.load(context)
                ui.waitForIdle()
                for ((name, bytes) in originals) {
                    val file = File(context.filesDir, name)
                    if (bytes == null) assertFalse(file.exists()) else assertArrayEquals(bytes, file.readBytes())
                }
            }
        } finally {
            originalButtons?.let { saved -> ui.runOnUiThread { PlatformButtonStyle.setPolished(context, saved) } }
            if (::lookRoot.isInitialized && lookRoot.exists()) {
                owned(lookRoot)
                check(lookRoot.deleteRecursively())
            }
        }
    }

    @Test fun maximumTextKeepsRealMainNavigationReachable() {
        capture("default-library")
        val originalLayout = textLayout(R.string.library)
        val baseline = originalLayout.layoutInput.style.fontSize.value
        assertThrows(AssertionError::class.java) {
            requireWholeTextMaximumQa(originalLayout.copy(size = IntSize(1, originalLayout.size.height)))
        }
        assertThrows(AssertionError::class.java) {
            requireWholeTextMaximumQa(originalLayout.copy(size = IntSize(originalLayout.size.width, 1)))
        }
        val maxima = mapOf(MetricRole.BODY to 32f, MetricRole.TITLE to 64f, MetricRole.BRAND to 72f,
            MetricRole.HEAD to 48f, MetricRole.CAPTION to 24f)
        maxima.forEach { (role, maximum) -> assertEquals(maximum, role.permitted.endInclusive, 0f) }
        assertThrows(AssertionError::class.java) { requireLarger(baseline, baseline) }
        ui.runOnUiThread { PlatformButtonStyle.setPolished(context, true) }
        assertTrue(Appearance.setMany(maxima.mapKeys { "metric." + it.key.key }.mapValues { it.value.toString() }))
        ui.waitForIdle()
        val resolver = ThemeResolver.bundled()
        val resolved = resolver.resolve(Appearance.shown.value.overrides)
        assertTrue(resolved.rejectedKeys.isEmpty())
        maxima.forEach { (role, maximum) -> assertEquals(maximum, resolved.theme.metric(role), 0f) }
        capture("maximum-library")
        requireLarger(baseline, textLayout(R.string.library).layoutInput.style.fontSize.value)
        requireTabs()
        for ((id, label) in listOf(R.string.settings to "maximum-settings", R.string.manual to "maximum-manual")) {
            revealedTabMaximumQa(id).assertIsDisplayed().performClick()
            ui.waitForIdle()
            tab(id).assertIsSelected()
            capture(label)
            requireTabs()
        }
    }

    @Test fun maximumTextKeepsRealLibraryControlsReadable() {
        val both = DeviceStorageProbe.gameHints(context).size == 2
        val scanId = if (both) R.string.quick_scan_both else R.string.quick_scan_drive
        val add = if (both) "Scan both drives" else "Scan internal storage"
        try {
            ui.waitUntil(STARTUP_MS) { ui.onAllNodesWithText(add).fetchSemanticsNodes().isNotEmpty() }
        } catch (error: ComposeTimeoutException) {
            throw AssertionError("prerequisite: fresh empty Library must offer $add", error)
        }
        capture("default-library")
        val maxima = mapOf(MetricRole.BODY to 32f, MetricRole.TITLE to 64f, MetricRole.BRAND to 72f,
            MetricRole.HEAD to 48f, MetricRole.CAPTION to 24f)
        maxima.forEach { (role, maximum) -> assertEquals(maximum, role.permitted.endInclusive, 0f) }
        ui.runOnUiThread { PlatformButtonStyle.setPolished(context, true) }
        assertTrue(Appearance.setMany(maxima.mapKeys { "metric." + it.key.key }.mapValues { it.value.toString() }))
        ui.waitForIdle()
        val resolved = ThemeResolver.bundled().resolve(Appearance.shown.value.overrides)
        assertTrue(resolved.rejectedKeys.isEmpty())
        maxima.forEach { (role, maximum) -> assertEquals(maximum, resolved.theme.metric(role), 0f) }
        capture("maximum-library")
        val targets = listOf(
            BodyTargetMaximumQa(R.string.browser_search, "Search your games…", "body-search", 0xFFBCCFE3.toInt()),
            BodyTargetMaximumQa(R.string.browser_letters, "A–Z", "body-letters", 0xFFEEF4FF.toInt()),
            if (AndroidControllerProbe.detectRealControllers().any { it.hasFaceButtons }) {
                BodyTargetMaximumQa(R.string.browser_hold_y, "Hold Y to talk", "body-talk", 0xFFF1CF8D.toInt())
            } else {
                BodyTargetMaximumQa(R.string.voice_hold, "Hold to talk", "body-talk", 0xFFF1CF8D.toInt())
            },
            BodyTargetMaximumQa(scanId, add, "body-add-folders", 0xFF071327.toInt()),
        )
        for (target in targets) {
            val resolved = if (target.id == R.string.quick_scan_drive) {
                context.getString(target.id, context.getString(R.string.quick_scan_internal))
            } else context.getString(target.id)
            assertEquals(target.label, resolved)
            revealBodyMaximumQa(bodyLabelMaximumQa(target.label))
            ui.waitForIdle()
            val ready = bodyFrameMaximumQa(target)
            val node = bodyLabelMaximumQa(target.label).assertIsDisplayed().fetchSemanticsNode()
            requireWholeTextMaximumQa(bodyLayoutMaximumQa(node))
            requireBodyNodeWholeMaximumQa(node, target.label)
            if (target.id == R.string.browser_search) {
                val field = revealBodyMaximumQa(ui.onNode(
                    hasContentDescription(context.getString(R.string.a11y510_search_field)),
                    useUnmergedTree = true)).assertIsDisplayed().fetchSemanticsNode()
                requireBodyNodeWholeMaximumQa(field, "search entry")
            } else {
                val button = checkNotNull(generateSequence(node.parent) { it.parent }
                    .firstOrNull { it.config.getOrNull(SemanticsProperties.Role) == Role.Button })
                requireBodyNodeWholeMaximumQa(button, target.label + " button")
            }
            assertTrue("native body frame must show " + target.label, ready)
        }
    }

    private fun bodyLabelMaximumQa(label: String): SemanticsNodeInteraction {
        // The companion deck has its own A–Z button. Capture the label on the same display as the Library tab.
        val primary = generateSequence(labelNodeMaximumQa(R.string.library).fetchSemanticsNode()) { it.parent }
            .last().id
        val mainText = SemanticsMatcher("body text on the Library display") { node ->
            node.config.contains(SemanticsActions.GetTextLayoutResult) &&
                generateSequence(node) { it.parent }.last().id == primary
        }
        return ui.onNode(hasText(label) and mainText, useUnmergedTree = true)
    }

    private fun bodyLayoutMaximumQa(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        check(node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results) == true)
        return results.single()
    }

    /** Reveals each finite viewport through its outer scroller before revealing its own target. */
    private fun revealBodyMaximumQa(target: SemanticsNodeInteraction): SemanticsNodeInteraction {
        val ancestors = generateSequence(target.fetchSemanticsNode().parent) { it.parent }
            .filter { it.config.contains(SemanticsActions.ScrollBy) }.toList()
        // The pinned search header has no scrolling parent. Its controls must already fit in full.
        if (ancestors.isEmpty()) {
            requireBodyNodeWholeMaximumQa(target.assertIsDisplayed().fetchSemanticsNode(), "pinned control")
            return target
        }
        check(ancestors.size in 1..8) { "prerequisite: bounded scrolling ancestors" }
        for (ancestor in ancestors.dropLast(1).asReversed()) {
            ui.onNode(SemanticsMatcher("body scrolling viewport") { it.id == ancestor.id },
                useUnmergedTree = true).performScrollTo()
            ui.waitForIdle()
        }
        target.performScrollTo()
        ui.waitForIdle()
        return target
    }

    private fun requireBodyNodeWholeMaximumQa(node: SemanticsNode, label: String) {
        val visible = node.boundsInRoot
        // The Command Deck has a second root. Measure this control against its own display.
        val rootBounds = generateSequence(node) { it.parent }.last().boundsInRoot
        assertTrue("whole body node: $label; visible=$visible size=" + node.size,
            visible.left >= rootBounds.left && visible.right <= rootBounds.right && visible.top >= rootBounds.top &&
                visible.bottom <= rootBounds.bottom && abs(visible.width - node.size.width) <= 1f &&
                abs(visible.height - node.size.height) <= 1f)
    }

    private fun bodyFrameMaximumQa(target: BodyTargetMaximumQa): Boolean {
        require(target.tag in setOf("body-search", "body-letters", "body-talk", "body-add-folders"))
        requireFront()
        owned(frames)
        var bitmap: Bitmap? = null
        var ready = false
        var attempts = 0
        try {
            ui.waitUntil(5_000L) {
                bitmap?.recycle()
                bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
                attempts++
                val bounds = bodyLabelMaximumQa(target.label).fetchSemanticsNode().boundsInWindow
                val at = IntArray(2)
                ui.activity.window.decorView.getLocationOnScreen(at)
                val frame = checkNotNull(bitmap)
                check(frame.width <= 4096 && frame.height <= 4096 && frame.width.toLong() * frame.height <= 8_400_000)
                var ink = 0
                val left = (bounds.left.toInt() + at[0]).coerceIn(0, frame.width)
                val right = (bounds.right.toInt() + at[0]).coerceIn(left, frame.width)
                val top = (bounds.top.toInt() + at[1]).coerceIn(0, frame.height)
                val bottom = (bounds.bottom.toInt() + at[1]).coerceIn(top, frame.height)
                val expected = capturedInk(frame, target.ink)
                for (y in top until bottom) for (x in left until right) {
                    if (expected(x, y)) ink++
                }
                ready = ink >= 30
                ready
            }
        } catch (_: ComposeTimeoutException) { /* Keep the last real frame and fail the caller's readiness check. */ }
        val captured = checkNotNull(bitmap)
        try {
            val png = File(frames, target.tag + ".png")
            check(png.createNewFile())
            png.outputStream().use { check(captured.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            check(png.length() in 1..8_388_608)
            val node = bodyLabelMaximumQa(target.label).fetchSemanticsNode()
            val layout = bodyLayoutMaximumQa(node)
            val meta = JSONObject().put("label", target.label).put("width", captured.width).put("height", captured.height)
                .put("fontScale", context.resources.configuration.fontScale).put("density", context.resources.displayMetrics.density)
                .put("bodyInkReady", ready).put("attempts", attempts).put("expectedInk", target.ink.toUInt().toString(16))
                .put("nodeWidth", node.size.width).put("nodeHeight", node.size.height)
                .put("visibleWidth", node.boundsInRoot.width).put("visibleHeight", node.boundsInRoot.height)
                .put("fontSp", layout.layoutInput.style.fontSize.value).put("lines", layout.lineCount)
                .put("textGeometry", bodyGeometryMaximumQa(layout))
                .put("scrollAncestors", bodyScrollGeometryMaximumQa(node))
            val bytes = meta.toString().toByteArray(Charsets.UTF_8)
            check(bytes.size <= 131_072)
            val json = File(frames, target.tag + ".json")
            check(json.createNewFile())
            json.writeBytes(bytes)
        } finally { captured.recycle() }
        requireFront()
        return ready
    }

    private data class BodyTargetMaximumQa(val id: Int, val label: String, val tag: String, val ink: Int)

    private fun bodyScrollGeometryMaximumQa(node: SemanticsNode): JSONArray {
        val result = JSONArray()
        generateSequence(node.parent) { it.parent }.filter { it.config.contains(SemanticsActions.ScrollBy) }
            .take(8).forEach { ancestor ->
                val range = ancestor.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
                result.put(JSONObject().put("id", ancestor.id).put("top", ancestor.positionInRoot.y)
                    .put("height", ancestor.size.height).put("visibleHeight", ancestor.boundsInRoot.height)
                    .put("scroll", range?.value()).put("maximum", range?.maxValue()))
            }
        return result
    }

    private fun bodyGeometryMaximumQa(layout: TextLayoutResult): JSONObject {
        val lines = JSONArray()
        for (line in 0 until layout.lineCount) {
            lines.put(JSONObject().put("left", layout.getLineLeft(line)).put("right", layout.getLineRight(line))
                .put("top", layout.getLineTop(line)).put("bottom", layout.getLineBottom(line))
                .put("visibleEnd", layout.getLineEnd(line, visibleEnd = true)).put("ellipsized", layout.isLineEllipsized(line)))
        }
        val characters = JSONArray()
        for (index in layout.layoutInput.text.indices) {
            val bounds = layout.getBoundingBox(index)
            characters.put(JSONObject().put("index", index).put("left", bounds.left).put("right", bounds.right)
                .put("top", bounds.top).put("bottom", bounds.bottom))
        }
        return JSONObject().put("layoutWidth", layout.size.width).put("layoutHeight", layout.size.height)
            .put("lineBounds", lines).put("characters", characters)
    }

    private fun requireTabs() {
        for (id in listOf(R.string.bbs_tab, R.string.library, R.string.apps, R.string.manual, R.string.settings)) {
            val node = revealedTabMaximumQa(id).assertIsDisplayed().fetchSemanticsNode()
            val bounds = node.boundsInRoot
            val viewport = generateSequence(node) { it.parent }.last().boundsInRoot
            assertTrue("whole tab visible: $id", bounds.left >= viewport.left && bounds.top >= viewport.top &&
                bounds.right <= viewport.right && bounds.bottom <= viewport.bottom &&
                abs(bounds.width - node.size.width) <= 1f && abs(bounds.height - node.size.height) <= 1f)
            val layout = textLayout(id)
            requireWholeTextMaximumQa(layout)
            val label = labelNodeMaximumQa(id).fetchSemanticsNode()
            val visible = label.boundsInRoot
            assertTrue("whole label inside tab: $id", visible.left >= bounds.left && visible.top >= bounds.top &&
                visible.right <= bounds.right && visible.bottom <= bounds.bottom &&
                abs(visible.width - label.size.width) <= 1f && abs(visible.height - label.size.height) <= 1f)
        }
    }

    private fun requireWholeTextMaximumQa(layout: TextLayoutResult) {
        assertTrue(layout.lineCount > 0)
        for (line in 0 until layout.lineCount) {
            assertFalse("label must not be ellipsized", layout.isLineEllipsized(line))
            assertTrue("whole line width", layout.getLineLeft(line) >= 0f && layout.getLineRight(line) <= layout.size.width)
            assertTrue("whole line height; top=" + layout.getLineTop(line) + ", bottom=" + layout.getLineBottom(line) +
                ", box=" + layout.size.height, layout.getLineTop(line) >= 0f && layout.getLineBottom(line) <= layout.size.height)
        }
        assertEquals("all label characters visible", layout.layoutInput.text.length,
            layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
    }

    private fun tab(id: Int) = ui.onNode(hasText(context.getString(id)) and TAB)

    private fun revealedTabMaximumQa(id: Int) = tab(id).also {
        // The normal-scale witnesses retain immediate visibility. Larger text uses the real header scroller.
        if (context.resources.configuration.fontScale > 1f) {
            it.performScrollTo()
            ui.waitForIdle()
        }
    }

    private fun textLayout(id: Int): TextLayoutResult {
        val node = labelNodeMaximumQa(id).fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        check(node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results) == true)
        return results.single()
    }

    private fun labelNodeMaximumQa(id: Int) =
        ui.onNode(hasText(context.getString(id)) and hasAnyAncestor(TAB), useUnmergedTree = true)

    private fun capture(label: String) {
        require(label in LABELS)
        requireFront()
        owned(frames)
        val png = File(frames, "$label.png")
        check(png.createNewFile())
        val selected = when (label) {
            "maximum-settings" -> R.string.settings
            "maximum-manual" -> R.string.manual
            else -> R.string.library
        }
        revealedTabMaximumQa(selected).assertIsDisplayed().assertIsSelected()
        var bitmap: Bitmap? = null
        var ready = false
        var attempts = 0
        try {
            ui.waitUntil(5_000L) {
                bitmap?.recycle()
                bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
                attempts++
                ready = selectedInkMaximumQa(checkNotNull(bitmap), selected)
                ready
            }
        } catch (_: ComposeTimeoutException) { /* Retain the last real frame before failing below. */ }
        val captured = checkNotNull(bitmap)
        try {
            check(captured.width <= 4096 && captured.height <= 4096 && captured.width.toLong() * captured.height <= 8_400_000)
            png.outputStream().use { check(captured.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            check(png.length() in 1..8_388_608)
            val metrics = context.resources.displayMetrics
            val metadata = JSONObject().put("label", label).put("width", captured.width).put("height", captured.height)
                .put("density", metrics.density).put("fontScale", context.resources.configuration.fontScale)
                .put("libraryFontSp", textLayout(R.string.library).layoutInput.style.fontSize.value)
                .put("overrides", JSONObject(Appearance.shown.value.overrides))
                .put("tabs", tabDiagnosticsMaximumQa())
                .put("selectedLabel", context.getString(selected)).put("selectedInkReady", ready).put("captureAttempts", attempts)
            val bytes = metadata.toString().toByteArray(Charsets.UTF_8)
            check(bytes.size <= 131_072)
            val json = File(frames, "$label.json")
            check(json.createNewFile())
            json.writeBytes(bytes)
            assertTrue("native screenshot must show the selected tab", ready)
            if (label == "default-library") {
                assertFalse("default frame must reject stale Manual readiness", selectedInkMaximumQa(captured, R.string.manual))
            }
        } finally { captured.recycle() }
        requireFront()
    }

    private fun selectedInkMaximumQa(bitmap: Bitmap, id: Int): Boolean {
        val bounds = tab(id).fetchSemanticsNode().boundsInWindow
        val offset = IntArray(2)
        ui.activity.window.decorView.getLocationOnScreen(offset)
        val left = bounds.left.toInt() + offset[0]
        val top = bounds.top.toInt() + offset[1]
        val right = bounds.right.toInt() + offset[0]
        val bottom = bounds.bottom.toInt() + offset[1]
        check(left >= 0 && top >= 0 && right <= bitmap.width && bottom <= bitmap.height)
        val expected = capturedInk(bitmap, 0xFF6AF5EB.toInt())
        var ink = 0
        for (y in top until bottom) for (x in left until right) {
            if (expected(x, y) && ++ink >= 30) return true
        }
        return false
    }

    // Compare in the native screenshot space. A P3 conversion can land between two 8-bit
    // codes and the GPU and Bitmap.setPixel can round in opposite directions. Android's
    // getPixel converts back to sRGB, losing that information. Keep exact sRGB comparisons.
    private fun capturedInk(frame: Bitmap, srgb: Int): (Int, Int) -> Boolean {
        val space = frame.colorSpace
        if (space == null || space.isSrgb) return { x, y -> frame.getPixel(x, y) == srgb }
        val reference = Color.valueOf(srgb).convert(space)
        fun codes(channel: Float) = floor(channel * 255).toInt()..ceil(channel * 255).toInt()
        val red = codes(reference.red())
        val green = codes(reference.green())
        val blue = codes(reference.blue())
        return { x, y ->
            val pixel = frame.getColor(x, y)
            pixel.alpha() == 1f && (pixel.red() * 255).roundToInt() in red &&
                (pixel.green() * 255).roundToInt() in green && (pixel.blue() * 255).roundToInt() in blue
        }
    }

    private fun tabDiagnosticsMaximumQa(): JSONArray {
        val rows = JSONArray()
        for (id in listOf(R.string.bbs_tab, R.string.library, R.string.apps, R.string.manual, R.string.settings)) {
            val layout = textLayout(id)
            val lines = JSONArray()
            for (line in 0 until layout.lineCount) {
                lines.put(JSONObject().put("left", layout.getLineLeft(line)).put("right", layout.getLineRight(line))
                    .put("top", layout.getLineTop(line)).put("bottom", layout.getLineBottom(line))
                    .put("ellipsized", layout.isLineEllipsized(line)))
            }
            rows.put(JSONObject().put("label", context.getString(id)).put("width", layout.size.width)
                .put("height", layout.size.height).put("overflowWidth", layout.didOverflowWidth)
                .put("overflowHeight", layout.didOverflowHeight).put("lines", lines)
                .put("constraintMaxWidth", layout.layoutInput.constraints.maxWidth)
                .put("constraintMaxHeight", layout.layoutInput.constraints.maxHeight))
        }
        return rows
    }

    private fun requireFront() {
        ui.waitUntil(STARTUP_MS) {
            ui.activity.hasWindowFocus() && ui.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                ui.activity.window.decorView.display?.displayId == 0
        }
        assertTrue(ui.activity.hasWindowFocus())
    }

    private fun owned(directory: File) {
        assertEquals(context.cacheDir.canonicalFile, directory.canonicalFile.parentFile)
        assertEquals(Process.myUid(), Os.lstat(directory.path).st_uid)
    }

    private fun requireLarger(before: Float, after: Float) = assertTrue("drawn font must increase", after > before)

    private companion object {
        const val STARTUP_MS = 20_000L
        val TAB = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        val LABELS = setOf("default-library", "maximum-library", "maximum-settings", "maximum-manual")
    }
}
