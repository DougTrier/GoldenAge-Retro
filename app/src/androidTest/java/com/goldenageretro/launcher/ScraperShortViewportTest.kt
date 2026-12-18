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
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.printToString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.scrape.ScraperPage
import com.goldenageretro.launcher.scrape.ScreenScraperCredentials
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline466 (IMP-28.07 correction/qualification; INV-01/09/19/21/23/44/47/51/80/89/90/109/117/152/157/159/161/162/
 * 164/166/175/177/265/329/332/367): the real ScraperPage, bundled theme, at font scale 1 inside a finite test-owned
 * composition whose width AND height are fixed (no device display or font setting changes). The short landscape scene
 * (411 × 300 dp) reproduces the shape where stacked equal panes left the account scroller zero-height on the Odin; the
 * tall portrait scene (320 × 600 dp) preserves the stacked layout. Real D-pad key events alone reach Turn on, Sign in
 * and Sign out; nothing is activated. Each focused action is whole inside its pane and the viewport and clipped by no
 * ancestor; its scroller has real height; its words lay out completely. Account details stay visibly truthful. Storage
 * is the existing [ScraperGenreSignOutFixture] whole-screen context, fresh and unsigned in, with exact source/raw/user/
 * receipt and credential state before and after. ScraperActionViewportTest (464) and the 460 route stay unchanged.
 */
@RunWith(AndroidJUnit4::class)
class ScraperShortViewportTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val real = instrumentation.targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val trail = mutableListOf<String>()

    /** Opt-in frames and trees (`-e captureScraperShortFrames true`); ordinary runs write nothing. */
    private val captureFrames = InstrumentationRegistry.getArguments().getString("captureScraperShortFrames") == "true"

    private fun text(id: Int) = real.getString(id)
    private fun present(matcher: SemanticsMatcher) = ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    private fun present(words: String) = ui.onAllNodesWithText(words).fetchSemanticsNodes().isNotEmpty()

    private val turnOn get() = hasTestTag(SOURCE_GENRES_ENABLE) and hasClickAction()
    private val signIn get() = hasText(text(R.string.scraper_sign_in)) and hasClickAction()
    private val signOut get() = hasText(text(R.string.scraper_sign_out)) and hasClickAction()
    private val tryAgain get() = hasText(text(R.string.try_again)) and hasClickAction()

    // ---- The two scenes. ----

    /** Task2: short landscape window (the Odin shape that failed): every action reachable and whole. */
    @Test fun shortLandscapeKeepsAccountActionsReachableAt411x300dpFontScale1() =
        scene(411, 300, "w411-h300-f100", tallPortrait = false)

    /** Task3: tall narrow portrait still stacks the panes, both readable and controller-reachable. */
    @Test fun tallPortraitStillStacksAccountAboveDetailsAt320x600dpFontScale1() =
        scene(320, 600, "w320-h600-f100", tallPortrait = true)

    // ---- Exact owned state. ----

    private data class Untouched(val source: Any, val receipts: Long, val raw: ScraperGenreSignOutFixture.RawSource,
        val users: List<List<String>>)

    private fun untouched(owned: ScraperGenreSignOutFixture) = Untouched(
        runBlocking { owned.genres.source.state() },
        owned.genres.database().use { db ->
            db.prepare("SELECT COUNT(*) FROM operation_receipt").use { check(it.step()); it.getLong(0) }
        },
        owned.rawSource(), owned.games.indices.map { owned.rawUser(it) })

    /**
     * One owned fixture per scene. Cleanup order: restore touch mode → dispose the composition → observe through the
     * fixture (tracks the shared vault owner; re-checks unsigned in / never configured) → the fixture's own finish.
     * A scene failure stays primary; a cleanup failure is suppressed onto it or thrown alone.
     */
    private fun scene(widthDp: Int, heightDp: Int, label: String, tallPortrait: Boolean) {
        val owned = ScraperGenreSignOutFixture()
        var primary: Throwable? = null
        try {
            route(owned, widthDp, heightDp, label, tallPortrait)
        } catch (failure: Throwable) {
            primary = failure; throw failure
        } finally {
            try {
                ui.activityRule.scenario.onActivity { it.setContent { } }
                ui.waitForIdle()
                instrumentation.waitForIdleSync()
                runBlocking {
                    val after = owned.observe()
                    try {
                        assertFalse("still unsigned in", after.signedIn)
                        assertEquals("still never configured", 0L, after.snapshot.revision)
                    } finally { owned.finish() }
                }
            } catch (cleanup: Throwable) { primary?.addSuppressed(cleanup) ?: throw cleanup }
        }
    }

    private fun route(owned: ScraperGenreSignOutFixture, widthDp: Int, heightDp: Int, label: String,
        tallPortrait: Boolean) {
        val fresh = runBlocking { owned.observe() }
        assertEquals("never-configured login", 0L, fresh.snapshot.revision)
        assertFalse(fresh.signedIn)
        val before = untouched(owned)
        assertEquals("no raw source rows", ScraperGenreSignOutFixture.RawSource(0, 0), before.raw)
        requireSize(widthDp, heightDp)

        ui.activityRule.scenario.onActivity { it.setContent { } }
        ui.waitForIdle()
        ui.activityRule.scenario.onActivity {
            it.setContent {
                val device = LocalDensity.current
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.width(widthDp.dp).height(heightDp.dp).testTag(VIEWPORT)) {
                        CompositionLocalProvider(LocalContext provides owned.context,
                            LocalDensity provides Density(device.density, 1.0f)) {
                            ScraperPage(theme)
                        }
                    }
                }
            }
        }
        ui.waitUntil(5_000) { ui.activity.hasWindowFocus() }
        val priorTouchMode = ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode }
        instrumentation.setInTouchMode(false)
        try {
            instrumentation.waitForIdleSync(); ui.waitForIdle()
            assertViewport(widthDp, heightDp)
            walk(label, tallPortrait)
        } finally {
            instrumentation.setInTouchMode(priorTouchMode); instrumentation.waitForIdleSync()
        }
        assertEquals("source state, receipts, raw source rows and user genres are exact", before, untouched(owned))
        val after = runBlocking { owned.observe() }
        assertFalse("nothing signed in", after.signedIn)
        assertEquals("credential state unchanged: never configured", 0L, after.snapshot.revision)
        android.util.Log.i(TAG, "$label trail=$trail")
    }

    private fun walk(label: String, tallPortrait: Boolean) {
        ui.waitUntil(20_000) { present(text(R.string.source_genres_current_off)) }
        ui.waitUntil(20_000) { present(text(R.string.scraper_details_empty)) }
        val available = ScreenScraperCredentials.available
        if (available) ui.waitUntil(20_000) { present(signOut) }
        assertFalse("the protected store was read", present(text(R.string.scraper_credentials_unavailable)))
        assertFalse("no recovery is needed", present(tryAgain))
        assertFalse("the source is not on", present(hasTestTag(SOURCE_GENRES_DISABLE)))
        assertTrue("a guest may turn the source on", present(turnOn))
        // Account details remain reachable for reading: heading and the truthful signed-out status are whole.
        assertTextFits(text(R.string.scraper_details), "$label details", visible = true)
        assertTextFits(text(R.string.scraper_details_empty), "$label details", visible = true)
        assertTextFits(text(R.string.scraper_title), "$label account", visible = true)

        if (tallPortrait) {
            // Literal geometry, independent of the production condition: stacked means the details heading sits
            // wholly below the account heading in the same column.
            val account = heading(R.string.scraper_title)
            val details = heading(R.string.scraper_details)
            assertTrue("tall portrait stacks: details heading $details below account heading $account",
                details.top >= account.bottom)
            assertTrue("in the same column: lefts ${account.left} and ${details.left}", abs(details.left - account.left) <= 1f)
        }
        capture("$label-panes")

        enter("scraper")
        reach(turnOn, "Turn on (source genres)")
        assertFocusedWhole(turnOn, "Turn on (source genres)", label, text(R.string.source_genres_turn_on))
        assertScrollerHasRoom(turnOn, "Turn on (source genres)", label)
        assertTextFits(text(R.string.source_genres_current_off), "$label source")
        capture("$label-source")

        if (!available) {
            assertFalse(present(signIn) || present(signOut))
            throw AssertionError("MISSING_CAPABILITY: this build has no ScreenScraper credentials, so Sign in and " +
                "Sign out do not exist; the account-action half of $label cannot be qualified on it")
        }
        reach(signIn, "Sign in")
        assertFocusedWhole(signIn, "Sign in", label, text(R.string.scraper_sign_in))
        reach(signOut, "Sign out")
        assertFocusedWhole(signOut, "Sign out", label, text(R.string.scraper_sign_out))
        assertSingleLine(text(R.string.scraper_sign_in), label)
        assertSingleLine(text(R.string.scraper_sign_out), label)
        capture("$label-account")

        assertFalse("nothing activated: still no recovery or signed-in state",
            present(tryAgain) || present(text(R.string.scraper_credentials_unavailable)))
        assertTrue("the source is still off", present(text(R.string.source_genres_current_off)))
        assertTrue("account details still say signed out", present(text(R.string.scraper_details_empty)))
    }

    // ---- Viewport. ----

    private fun viewport(): Rect = ui.onNodeWithTag(VIEWPORT).fetchSemanticsNode().full()

    /** The requested width and height must legitimately fit this device's usable content; otherwise a prerequisite. */
    private fun requireSize(widthDp: Int, heightDp: Int) {
        val density = real.resources.displayMetrics.density
        val (width, height) = ui.runOnUiThread {
            ui.activity.findViewById<View>(android.R.id.content).let { it.width to it.height }
        }
        if (width < widthDp * density - 1.5f || height < heightDp * density - 1.5f) throw AssertionError(
            "PREREQUISITE_NOT_MET: this scene needs usable content of at least ${widthDp}×${heightDp}dp; this host " +
                "offers ${width / density}×${height / density}dp (${width}×${height}px at density $density). " +
                "No smaller viewport is substituted.")
    }

    private fun assertViewport(widthDp: Int, heightDp: Int) {
        val view = viewport()
        val density = real.resources.displayMetrics.density
        assertTrue("viewport $view is ${widthDp}dp wide", abs(view.width - widthDp * density) <= 1.5f)
        assertTrue("viewport $view is ${heightDp}dp tall", abs(view.height - heightDp * density) <= 1.5f)
    }

    // ---- Real D-pad input (as qualified in 460 C2/C3 and 464). ----

    private fun press(keyCode: Int) {
        val down = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            instrumentation.sendKeySync(KeyEvent(down, SystemClock.uptimeMillis(), action, keyCode, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_DPAD))
        }
        instrumentation.waitForIdleSync(); ui.waitForIdle()
        trail += "${KeyEvent.keyCodeToString(keyCode)}→${focusedNode()?.describe() ?: "(none)"}"
    }

    private fun focusedNode(): SemanticsNode? = ui.onAllNodes(isFocused()).fetchSemanticsNodes().firstOrNull()
    private fun focused(target: SemanticsMatcher) = present(target and isFocused())

    private fun SemanticsNode.describe(): String {
        val tag = config.getOrNull(SemanticsProperties.TestTag)
        val words = config.getOrNull(SemanticsProperties.Text)?.joinToString("|") { it.text }
        return listOfNotNull(tag, words).joinToString(" ").ifEmpty { "node#$id" }
    }

    private fun SemanticsNode.full(): Rect =
        Rect(positionInRoot.x, positionInRoot.y, positionInRoot.x + size.width, positionInRoot.y + size.height)

    private fun single(target: SemanticsMatcher, label: String): SemanticsNode {
        val nodes = ui.onAllNodes(target).fetchSemanticsNodes()
        assertEquals("exactly one $label; ${tree()}", 1, nodes.size)
        return nodes.single()
    }

    /** Isolated initial focus establishment: one real Down only when nothing holds focus; not credited as navigation. */
    private fun enter(where: String) {
        val held = focusedNode()
        if (held != null) { trail += "enter:$where (held ${held.describe()}; no key)"; return }
        trail += "enter:$where"
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        ui.waitUntil(3_000) { focusedNode() != null }
    }

    /** Bounded (≤ [budget] presses) real D-pad movement toward [target], never Centre (the 460/464 helper). */
    private fun reach(target: SemanticsMatcher, label: String, budget: Int = MAX_MOVES) {
        val tried = LinkedHashMap<Pair<Int, Int>, String>()
        var presses = 0
        fun failure(reason: String) = AssertionError("$label: $reason; edges=$tried; trail=$trail; ${tree()}")
        while (!focused(target)) {
            val from = focusedNode()
            val fromId = from?.id
            val goal = aim(single(target, label), from)
            val keys = (toward(from?.full(), goal) + DIRECTIONS).distinct()
                .filter { fromId == null || (fromId to it) !in tried }
            if (keys.isEmpty()) throw failure("every direction from ${from?.describe()} was already tried")
            var moved = false
            for (key in keys) {
                if (presses >= budget) throw failure("not reached within $budget presses")
                press(key); presses++
                val now = focusedNode()
                if (fromId != null) tried[fromId to key] = now?.describe() ?: "(none)"
                if (focused(target) || now?.id != fromId) { moved = true; break }
            }
            if (!moved) throw failure("focus could not move from ${from?.describe()}")
        }
    }

    private fun aim(target: SemanticsNode, from: SemanticsNode?): Rect {
        val full = target.full()
        val drawn = target.boundsInRoot
        if (drawn.width > 0f && drawn.height > 0f) return full
        val scroller = scrollAncestor(target) ?: return full
        if (from != null && from.isWithin(scroller)) return full
        return scroller.boundsInRoot
    }

    private fun scrollAncestor(node: SemanticsNode): SemanticsNode? {
        var current = node.parent
        while (current != null) {
            if (SemanticsProperties.VerticalScrollAxisRange in current.config ||
                SemanticsProperties.HorizontalScrollAxisRange in current.config) return current
            current = current.parent
        }
        return null
    }

    private fun verticalScrollAncestor(node: SemanticsNode): SemanticsNode? {
        var current = node.parent
        while (current != null) {
            if (SemanticsProperties.VerticalScrollAxisRange in current.config) return current
            current = current.parent
        }
        return null
    }

    private fun SemanticsNode.isWithin(ancestor: SemanticsNode): Boolean {
        var current: SemanticsNode? = this
        while (current != null) { if (current.id == ancestor.id) return true; current = current.parent }
        return false
    }

    private fun toward(from: Rect?, to: Rect): List<Int> {
        if (from == null) return listOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_UP)
        val vertical = when {
            to.top >= from.bottom - 1 -> KeyEvent.KEYCODE_DPAD_DOWN
            to.bottom <= from.top + 1 -> KeyEvent.KEYCODE_DPAD_UP
            else -> null
        }
        val horizontal = when {
            to.left >= from.right - 1 -> KeyEvent.KEYCODE_DPAD_RIGHT
            to.right <= from.left + 1 -> KeyEvent.KEYCODE_DPAD_LEFT
            else -> null
        }
        val v = vertical ?: if (to.center.y >= from.center.y) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP
        val h = horizontal ?: if (to.center.x >= from.center.x) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
        return if (vertical != null || horizontal == null) listOf(v, h) else listOf(h, v)
    }

    // ---- Geometry and text oracles. ----

    /** A pane heading's full rect (the unmerged title text node). */
    private fun heading(id: Int): Rect {
        val nodes = ui.onAllNodesWithText(text(id), useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals("one \"${text(id)}\" heading", 1, nodes.size)
        return nodes.single().full()
    }

    /** The actual account pane. The title has its own text layout wrapper. */
    private fun accountPane(): SemanticsNode {
        val title = ui.onAllNodesWithText(text(R.string.scraper_title), useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals("one account pane title", 1, title.size)
        val pane = ui.onNodeWithTag("scraper-account-pane", useUnmergedTree = true).fetchSemanticsNode()
        assertTrue("the account pane contains its heading",
            generateSequence(title.single()) { it.parent }.any { it.id == pane.id })
        return pane
    }

    /** Focused, whole inside the account pane and viewport, and clipped by no ancestor; its label fits. */
    private fun assertFocusedWhole(target: SemanticsMatcher, label: String, where: String, words: String) {
        assertTrue("$label is focused at $where; trail=$trail", focused(target))
        val node = single(target, label)
        assertWholeNode(node, "$label at $where")
        val pane = accountPane().full()
        val full = node.full()
        assertTrue("$label full=$full inside its pane $pane at $where", full.left >= pane.left - 1 &&
            full.top >= pane.top - 1 && full.right <= pane.right + 1 && full.bottom <= pane.bottom + 1)
        assertTextFits(words, "$label at $where")
    }

    /** The account's vertical scroller is a real viewport: at least as tall as the focused action it shows. */
    private fun assertScrollerHasRoom(target: SemanticsMatcher, label: String, where: String) {
        val node = single(target, label)
        val scroller = verticalScrollAncestor(node) ?: throw AssertionError("$label has no account scroller; ${tree()}")
        val room = scroller.boundsInRoot
        assertTrue("$label's scroller $room has room for its full ${node.size} at $where",
            room.height >= node.size.height - 1)
    }

    private fun assertWholeNode(node: SemanticsNode, label: String) {
        val full = node.full()
        val view = viewport()
        val clipped = node.boundsInRoot
        val facts = "$label full=$full clipped=$clipped viewport=$view"
        assertTrue("$facts: has size", full.width > 0f && full.height > 0f)
        assertTrue("$facts: inside the viewport", full.left >= view.left - 1 && full.top >= view.top - 1 &&
            full.right <= view.right + 1 && full.bottom <= view.bottom + 1)
        assertTrue("$facts: not clipped by any ancestor", abs(clipped.left - full.left) <= 1 &&
            abs(clipped.top - full.top) <= 1 && abs(clipped.right - full.right) <= 1 &&
            abs(clipped.bottom - full.bottom) <= 1)
    }

    private fun layouts(words: String, where: String): List<Pair<SemanticsNode, TextLayoutResult>> {
        val nodes = ui.onAllNodesWithText(words, useUnmergedTree = true)
        val count = nodes.fetchSemanticsNodes().size
        assertTrue("\"$words\" is rendered at $where", count > 0)
        return (0 until count).flatMap { index ->
            val found = mutableListOf<TextLayoutResult>()
            nodes[index].performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(found) }
            assertTrue("\"$words\" has a layout at $where", found.isNotEmpty())
            found.map { nodes[index].fetchSemanticsNode() to it }
        }
    }

    /**
     * Every occurrence: no ellipsized line; the last line ends at the full text (nothing dropped); every line's
     * left/right/top/bottom and every non-whitespace glyph box lie within the measured layout size, exactly; strict
     * `didOverflowHeight` is false. With [visible], each occurrence is also whole on screen. Combined
     * `hasVisualOverflow` is only reported, never the horizontal proof (460 C5).
     */
    private fun assertTextFits(words: String, where: String, visible: Boolean = false) {
        layouts(words, where).forEachIndexed { index, (node, layout) ->
            val width = layout.size.width.toFloat()
            val height = layout.size.height.toFloat()
            val facts = "\"$words\" #$index at $where: size=${layout.size}, lines=${layout.lineCount}, " +
                "constraints=${layout.layoutInput.constraints}, widthOverflow=${layout.didOverflowWidth}, " +
                "heightOverflow=${layout.didOverflowHeight}, paragraph=${layout.multiParagraph.width}x" +
                "${layout.multiParagraph.height}, full=${node.full()}, clipped=${node.boundsInRoot}"
            for (line in 0 until layout.lineCount) {
                assertFalse("$facts: line $line ellipsized", layout.isLineEllipsized(line))
                assertTrue("$facts: line $line horizontal extent", layout.getLineLeft(line) >= 0f &&
                    layout.getLineRight(line) <= width)
                assertTrue("$facts: line $line vertical extent", layout.getLineTop(line) >= 0f &&
                    layout.getLineBottom(line) <= height)
            }
            val laid = layout.layoutInput.text.text
            assertTrue("$facts: lines laid out", layout.lineCount > 0)
            assertEquals("$facts: nothing dropped", laid.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = false))
            for (offset in laid.indices) {
                val character = laid[offset]
                if (character.isWhitespace() || character.isLowSurrogate()) continue
                val box = layout.getBoundingBox(offset)
                assertTrue("$facts: glyph $offset '$character' box $box", box.left >= 0f && box.right <= width &&
                    box.top >= 0f && box.bottom <= height)
            }
            assertFalse("$facts: overflows its height", layout.didOverflowHeight)
            if (visible) assertWholeNode(node, "\"$words\" #$index at $where")
        }
    }

    private fun assertSingleLine(words: String, where: String) {
        layouts(words, where).forEach { (_, layout) ->
            assertEquals("\"$words\" stays on one line at $where (size=${layout.size})", 1, layout.lineCount)
        }
    }

    // ---- Evidence (opt-in). ----

    private fun tree(): String = runCatching { ui.onRoot(useUnmergedTree = true).printToString() }.getOrElse { "$it" }

    /**
     * With frames requested: `scraper-short-frames/<label>.png` (the actual hosting Compose root) + `.txt` (capture
     * size, focused node facts, then that same scene's unmerged tree); a missing/empty/unwritable/uncorrelated one
     * fails and leaves no pair.
     */
    private fun capture(label: String) {
        if (!captureFrames) return
        ui.waitUntil(5_000) { ui.activity.hasWindowFocus() }
        instrumentation.waitForIdleSync(); ui.waitForIdle()
        val directory = File(real.cacheDir, FRAME_DIRECTORY).apply { mkdirs() }
        val treeFile = File(directory, "$label.txt")
        val file = File(directory, "$label.png")
        // Baseline470: no earlier pair with this label may survive to be mistaken for this capture.
        treeFile.delete(); file.delete()
        // The actual hosting Compose root, drawn by Compose itself (the accepted BbsDiagnosticsTest pattern), bracketed
        // by two strict semantic snapshots: platform screenshot delivery can lag Compose idleness (baseline466), so an
        // image is kept only when the scene before and after it is identical.
        val before = ui.onRoot(useUnmergedTree = true).printToString()
        val focus = focusFacts()
        val bitmap = ui.onMainRoot().captureToImage().asAndroidBitmap()
        var written = false
        try {
            val after = ui.onRoot(useUnmergedTree = true).printToString()
            val focusAfter = focusFacts()
            if (after != before || focusAfter != focus) throw AssertionError("SCENE_CHANGED_DURING_CAPTURE: $label " +
                "was not kept; focus before=[$focus] after=[$focusAfter]")
            assertTrue("the $label frame has pixels", bitmap.width > 0 && bitmap.height > 0)
            treeFile.writeText("capture=compose-root ${bitmap.width}x${bitmap.height}px (root coordinates); $focus\n$before")
            assertTrue("the $label tree was written", treeFile.length() > 0)
            val compressed = FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            assertTrue("the $label frame was written as a PNG", compressed && file.length() > 0)
            written = true
        } finally {
            bitmap.recycle()
            if (!written) { file.delete(); treeFile.delete() }
        }
    }

    /** The focused node's identity and full/clipped root rectangles: the pixels Root checks in the paired image. */
    private fun focusFacts(): String = focusedNode()?.let {
        "focused=${it.describe()} full=${it.full()} clipped=${it.boundsInRoot}"
    } ?: "focused=(none)"

    private companion object {
        const val VIEWPORT = "scraper-short-viewport"
        const val FRAME_DIRECTORY = "scraper-short-frames"
        const val MAX_MOVES = 40
        const val TAG = "ScraperShortViewport"
        val DIRECTIONS = listOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_LEFT)
    }
}
