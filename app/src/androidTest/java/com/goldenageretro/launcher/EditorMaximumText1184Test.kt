/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.Build
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.GameEdits
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Maximum theme roles in the real editor; ordinary normal-font1183 tests remain unchanged. */
@RunWith(AndroidJUnit4::class)
class EditorMaximumText1184Test {
    @get:Rule val ui = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private val id = UUID.randomUUID()
    private val open = mutableStateOf(false)
    private val drafts = GameEditDrafts()
    private val maxima = mapOf(MetricRole.BODY to 32f, MetricRole.TITLE to 64f, MetricRole.BRAND to 72f,
        MetricRole.HEAD to 48f, MetricRole.CAPTION to 24f)
    private val resolved = ThemeResolver.bundled().resolve(
        maxima.mapKeys { "metric." + it.key.key }.mapValues { it.value.toString() })
    private lateinit var frames: File
    private var originals: Map<String, String>? = null
    private var bound = false
    private var currentObservation: EditImeObservation1183? = null
    private var afterKeyboardRequest = false
    private val pointer = EditorMaximumPointer1184(ui)
    private var selectionHandleArgb: Int? = null
    private var windowMode: EditorWindowMode1185? = null

    @Before fun admitFreshOwnedEditor() {
        assertEquals("operator", arguments.getString("editorMaximumQa-mode"))
        assertEquals("com.goldenageretro.launcher.themeproof", app.packageName)
        assertEquals("THEME TEST - GoldenAge Retro", app.applicationInfo.loadLabel(app.packageManager).toString())
        assertEquals(30, Build.VERSION.SDK_INT)
        assertEquals("ranchu", Build.HARDWARE)
        assertEquals(1.0f.toRawBits(), app.resources.configuration.fontScale.toRawBits())
        val nonce = arguments.getString("editorMaximumQa-capture").orEmpty()
        require(nonce.matches(Regex("[0-9a-f]{32}")))
        assertTrue(resolved.rejectedKeys.isEmpty())
        maxima.forEach { (role, value) ->
            assertEquals(value, role.permitted.endInclusive, 0f)
            assertEquals(value, resolved.theme.metric(role), 0f)
        }
        assertFalse(GameEdits.folder(app, id.toString()).exists())
        frames = File(app.cacheDir, "qa-editor-maximum-$nonce")
        check(frames.mkdir())
        bound = true
        EditorMaximumLayout1184.seedCover(app, id.toString())
        originals = EditorMaximumLayout1184.hashes(GameEdits.folder(app, id.toString()))
    }

    @After fun preserveThenRemoveOnlyOwnedFixture() {
        if (!bound) return
        try { windowMode?.restore() }
        finally {
            instrumentation.runOnMainSync { open.value = false }
            ui.waitForIdle()
            val folder = GameEdits.folder(app, id.toString())
            try { originals?.let { assertEquals("opening/IME/scrolling/Close change no fixture bytes", it,
                EditorMaximumLayout1184.hashes(folder)) } }
            finally { if (folder.exists()) check(folder.deleteRecursively()) }
        }
    }

    @Test fun maximumThemeTextWithKeyboardInLandscape() = observe("landscape", 1080, 624, 208)

    @Test fun maximumThemeTextWithKeyboardInPortrait() = observe("portrait", 1080, 1920, 420)

    @Test fun focusedTitleHostWithKeyboardInPortrait() = observe("portrait", 1080, 1920, 420, hostOnly = true)

    @Test fun insertionHandleTracksCaretInLandscape1185() = observe("landscape", 1080, 624, 208, selectionOnly = true)

    @Test fun insertionHandleTracksCaretInPortrait1185() = observe("portrait", 1080, 1920, 420, selectionOnly = true)

    @Test fun insertionHandleHasClearanceInLandscape1185() = observe("landscape", 1080, 624, 208, clearanceOnly = true)

    @Test fun insertionHandleHasClearanceInPortrait1185() = observe("portrait", 1080, 1920, 420, clearanceOnly = true)

    private fun observe(point: String, width: Int, height: Int, dpi: Int, hostOnly: Boolean = false,
        selectionOnly: Boolean = false, clearanceOnly: Boolean = false) {
        assertEquals(point, arguments.getString("editorMaximumQa-point"))
        assertEquals(dpi, app.resources.displayMetrics.densityDpi)
        val game = LibraryGamePreview(id, "gbc", "Editor QA.gbc", LibraryTitleSource.UNKNOWN, unavailable = false,
            favorite = null, hidden = null, favoriteRevision = 0, hiddenRevision = 0,
            identityLinkRevision = 0, editable = false)
        open.value = true
        ui.setContent {
            if (open.value) {
                if (selectionOnly || clearanceOnly) {
                    val ink = LocalTextSelectionColors.current.handleColor.toArgb()
                    SideEffect { selectionHandleArgb = ink }
                }
                GameEditDialog(resolved.theme, game, GameArt.shared(app), drafts, open) {}
            }
        }
        ui.waitUntil(10_000) { ui.onAllNodes(hasText("Editor QA")).fetchSemanticsNodes().isNotEmpty() }
        val observation = EditImeObservation1183(ui, frames, width, height, resolved.theme)
        currentObservation = observation
        val layout = EditorMaximumLayout1184(ui, frames)
        val selection = if (selectionOnly) EditorSelection1185(ui, frames) else null
        selection?.qualifyCorpus(arguments.getString("editorSelectionQa-corpus").orEmpty(),
            resolved.theme.ink(ColorRole.FOCUS).toArgb(), checkNotNull(selectionHandleArgb))
        val requestedMode = arguments.getString("editorSelectionQa-windowMode")
        require(selectionOnly || requestedMode == null)
        if (selectionOnly) EditorWindowMode1185(frames).also { windowMode = it; it.enter(requestedMode) }
        observation.capture("before", requireHeading = true)
        layout.text(R.string.edit1073_heading, 64f, "heading")
        inspectControls(layout, observation, "before")
        val title = ui.onNode(hasContentDescription(app.getString(R.string.edit1073_title))).performScrollTo()
        layout.text(R.string.edit1073_title, 32f, "before-title-field", fieldValue = "Editor QA")
        assertFalse("IME initially hidden", observation.snapshot().ime)
        val result = observation.watch { title.performTouchInput { click() } }
        observation.record(point, result, GameEdits.folder(app, id.toString()).exists())
        assertTrue("actual keyboard and Title focus stay stable1500ms", result.stable)
        observation.capture("keyboard-title", requireHeading = false)
        layout.text(R.string.edit1073_title, 32f, "keyboard-title-field", fieldValue = "Editor QA")
        layout.focusedTitleHost()
        if (inspectSelection(selection, clearanceOnly)) return
        if (hostOnly) return
        afterKeyboardRequest = true
        inspectControls(layout, observation, "keyboard")
        assertTrue("scrolling did not dismiss requested IME", observation.snapshot().ime)
        assertEquals("Editor QA", drafts.title.value)
        assertFalse(drafts.dirty.value)
        reveal(R.string.edit1073_close).performTouchInput { click() }
        ui.waitForIdle()
        assertFalse("visible Close dismisses editor", open.value)
    }

    private fun inspectSelection(selection: EditorSelection1185?, clearanceOnly: Boolean): Boolean = when {
        clearanceOnly -> {
            EditorClearance1185(ui, frames).verify(checkNotNull(selectionHandleArgb))
            true
        }
        selection != null -> {
            selection.checkAndDrag(resolved.theme.ink(ColorRole.FOCUS).toArgb(),
                checkNotNull(selectionHandleArgb), drafts)
            true
        }
        else -> false
    }

    private fun inspectControls(layout: EditorMaximumLayout1184, observation: EditImeObservation1183, stage: String) {
        for ((resource, label) in listOf(R.string.edit1073_title to "title-label",
            R.string.edit1073_description to "description-label")) {
            reveal(resource)
            layout.text(resource, 24f, "$stage-$label")
        }
        for ((resource, label) in listOf(R.string.edit1073_choose to "picture",
            R.string.edit1073_found_cover to "found-cover", R.string.overlays1077_choose_game to "overlay",
            R.string.edit1073_close to "close")) {
            reveal(resource)
            layout.text(resource, if (resource == R.string.edit1073_close) 32f else 25.6f, "$stage-$label")
            observation.capture("$stage-$label", requireHeading = false)
        }
    }

    private fun coordinateChain(target: SemanticsNodeInteraction): JSONArray {
        val chain = JSONArray()
        var coordinates = target.fetchSemanticsNode().layoutInfo.coordinates
        val root = coordinates.findRootCoordinates()
        while (true) {
            check(chain.length() < 64 && coordinates.isAttached)
            chain.put(JSONObject().put("size", coordinates.size.toString())
                .put("full", root.localBoundingBoxOf(coordinates, clipBounds = false).toString())
                .put("clipped", root.localBoundingBoxOf(coordinates, clipBounds = true).toString()))
            coordinates = coordinates.parentCoordinates ?: break
        }
        return chain
    }

    private fun reveal(resource: Int): SemanticsNodeInteraction {
        val target = ui.onNode(hasText(app.getString(resource)))
        val node = target.fetchSemanticsNode()
        if (generateSequence(node.parent) { it.parent }.any {
            it.config.getOrNull(SemanticsActions.ScrollBy) != null
        }) target.performScrollTo()
        pointer.finish(target)
        val observer = currentObservation
        if (resource == R.string.edit1073_description && afterKeyboardRequest && observer != null) {
            observer.capture("description-reveal", requireHeading = false)
            val ancestors = JSONArray()
            generateSequence(target.fetchSemanticsNode()) { it.parent }.forEach {
                val range = it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
                ancestors.put(JSONObject().put("id", it.id).put("bounds", it.boundsInRoot.toString())
                    .put("window", it.boundsInWindow.toString()).put("size", it.layoutInfo.coordinates.size.toString())
                    .put("scroll", range?.value?.invoke()).put("maxScroll", range?.maxValue?.invoke()))
            }
            val text = JSONObject().put("target", target.printToString(maxDepth = 8)).put("ancestors", ancestors)
                .put("nativeSnapshot", observer.snapshot().toString())
                .put("coordinateChain", coordinateChain(target)).put("pointerEvents", pointer.events)
            val file = File(frames, "description-reveal.json")
            check(text.toString().length <= 60_000)
            file.writeText(text.toString())
            val root = generateSequence(target.fetchSemanticsNode()) { it.parent }.last()
            val owner = ui.onNode(SemanticsMatcher("Description's own root") { it.id == root.id },
                useUnmergedTree = true)
            text.put("appTree", owner.printToString(maxDepth = 12))
            check(text.toString().length <= 60_000)
            file.writeText(text.toString())
        }
        return target.assertIsDisplayed()
    }
}
