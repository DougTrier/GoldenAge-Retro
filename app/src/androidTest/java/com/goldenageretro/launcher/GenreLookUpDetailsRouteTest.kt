/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.Instrumentation
import android.content.IntentFilter
import android.graphics.Bitmap
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isFocusable
import androidx.compose.ui.test.isSelected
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
import com.goldenageretro.launcher.scrape.ScreenScraperCredentials
import com.goldenageretro.persistence.SearchGame
import com.goldenageretro.persistence.SearchLibraryRead
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.io.FileOutputStream
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline460 (IMP-28.07 qualification; INV-01/09/21/23/24/44/47/89/90/109/117/152/157/159/161/162/164/166/175/177/
 * 265/329/332/367): the actual Look up details route, controller only. Inside one real FoundationShell with the bundled
 * theme, real D-pad key events go Library → Settings → Voice search, where a literal three-game library with no genre
 * details explains "racing games" (the existing VoiceShellHooks transcript/library seam, never a microphone or the
 * production effective input that 455 qualifies). Look up details opens ordinary Settings with the Artwork tile as the
 * keyboard start and no ScraperPage; activating that tile with the D-pad opens the real ScraperPage, whose lower
 * source-genre controls and account status/actions are reached by D-pad alone and measured un-clipped at 320 dp and
 * 411 dp wide, font scales 1.0, 1.3 and 2.0, inside this test's own composition (no Android display or font setting is
 * changed). Nothing is activated there; Back returns to the Settings tiles and then Library (the existing shell
 * contract: Look up details only sets artFirst/section, so nothing goes back to Voice search by itself).
 *
 * Storage: the whole shell sees one existing fixture-owned namespace through LocalContext — the already qualified
 * [ScraperGenreSignOutFixture] (452), whose single context holds the shared-name ordinary store and the credential
 * vault. Fresh and unsigned in only: no login string is saved, no account is checked, nothing is fetched, and the real
 * application stores and keys are never opened by this test. Every shared store view and observed vault owner is
 * released by that fixture's own proven cleanup after this composition is disposed.
 */
@RunWith(AndroidJUnit4::class)
class GenreLookUpDetailsRouteTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val real = instrumentation.targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val chosen = Collections.synchronizedList(mutableListOf<String>())
    private val homeSettings = AtomicInteger()
    private val libraryReads = AtomicInteger()

    /** The keys this scene sent, in order, with the focus each one reached: evidence and failure context. */
    private val trail = mutableListOf<String>()

    private fun game(title: String, platform: String = "super-nintendo") =
        SearchGame(UUID.randomUUID().toString(), title, platform, emptySet(), false)

    // Fictional titles; none says "racing", so no title can be taken for the genre (as in VoiceGenreTruthTest).
    private val noGenres = listOf(game("Cloud Harbor Dash"), game("Sunset Karts"), game("Deep Orbit", "playstation"))

    private fun text(id: Int) = real.getString(id)
    private fun allMissing(n: Int) = real.resources.getQuantityString(R.plurals.voice_genre_all_missing, n, "$n")
    private fun present(text: String) = ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    private fun present(matcher: SemanticsMatcher) = ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    /** Opt-in review frames and semantic trees (`-e captureLookUpFrames true`); ordinary runs write nothing. */
    private val captureFrames = InstrumentationRegistry.getArguments().getString("captureLookUpFrames") == "true"

    // ---- Targets: each the one merged, clickable node a controller user would press. ----

    private val role = { r: Role -> SemanticsMatcher.expectValue(SemanticsProperties.Role, r) }
    private fun tab(label: Int) = hasText(text(label)) and hasClickAction() and role(Role.Tab)
    private val voiceTile get() = hasText(text(R.string.voice_title)) and hasText(text(R.string.tile_voice_line)) and hasClickAction()
    private val artworkTile get() = hasText(text(R.string.scraper_title)) and hasText(text(R.string.scraper_tile_line)) and hasClickAction()
    private val lookUp get() = hasText(text(R.string.voice_look_up_details)) and hasClickAction()
    private val turnOn get() = hasTestTag(SOURCE_GENRES_ENABLE) and hasClickAction()
    private val signIn get() = hasText(text(R.string.scraper_sign_in)) and hasClickAction()
    private val signOut get() = hasText(text(R.string.scraper_sign_out)) and hasClickAction()
    private val tryAgain get() = hasText(text(R.string.try_again)) and hasClickAction()

    // ---- Real key input. ----

    /**
     * One press of [keyCode] from a D-pad source, injected through Instrumentation into the activity's window as a
     * handheld's D-pad would be (down, then up), then idle. Never performClick, performScrollTo or RequestFocus.
     */
    private fun press(keyCode: Int) {
        val down = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            instrumentation.sendKeySync(KeyEvent(down, SystemClock.uptimeMillis(), action, keyCode, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_DPAD))
        }
        instrumentation.waitForIdleSync(); ui.waitForIdle()
        trail += "${KeyEvent.keyCodeToString(keyCode)}→${focusedNode()?.describe() ?: "(none)"}"
    }

    /** Android Back, injected as the system key (the activity's back dispatcher owns it, as on a device). */
    private fun back() {
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        instrumentation.waitForIdleSync(); ui.waitForIdle()
        trail += "BACK→${focusedNode()?.describe() ?: "(none)"}"
    }

    private fun focusedNode(): SemanticsNode? = ui.onAllNodes(isFocused()).fetchSemanticsNodes().firstOrNull()
    private fun focused(target: SemanticsMatcher) = present(target and isFocused())

    private fun SemanticsNode.describe(): String {
        val tag = config.getOrNull(SemanticsProperties.TestTag)
        val words = config.getOrNull(SemanticsProperties.Text)?.joinToString("|") { it.text }
        val described = config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString("|")
        return listOfNotNull(tag, words, described).joinToString(" ").ifEmpty { "node#$id" }
    }

    /** A node's complete laid-out rectangle in root coordinates: position plus full size, never the clipped bounds. */
    private fun SemanticsNode.full(): Rect =
        Rect(positionInRoot.x, positionInRoot.y, positionInRoot.x + size.width, positionInRoot.y + size.height)

    private fun single(target: SemanticsMatcher, label: String): SemanticsNode {
        val nodes = ui.onAllNodes(target).fetchSemanticsNodes()
        assertEquals("exactly one $label is shown; ${tree()}", 1, nodes.size)
        return nodes.single()
    }

    /**
     * Initial focus establishment, isolated and not credited as route navigation: after the shown page changed and
     * nothing holds focus, ONE real D-pad Down lets focus enter the page as a controller user's first press does (the
     * shell's existing first-entry behavior then decides where it lands). Asserts only that something now has focus.
     * Root C2: when a node already holds focus (for example the shell already started on the Artwork tile), no key is
     * sent and that focus is left exactly as the product placed it.
     */
    private fun enter(where: String) {
        val held = focusedNode()
        if (held != null) {
            trail += "enter:$where (focus already held: ${held.describe()}; no key)"
            return
        }
        trail += "enter:$where"
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        ui.waitUntil(3_000) { focusedNode() != null }
    }

    /**
     * Moves focus to [target] with real D-pad direction keys only, at most [budget] key presses in total. Each step
     * chooses the direction from the focused control's full rectangle toward the target's aim ([aim]): vertical first
     * unless they already share a row, then the other axis, then the two remaining directions. A direction already
     * pressed from the same focused node is not pressed again from it (a deterministic visited-edge record), so focus
     * cannot cycle between the same controls; when every direction from a node has been tried the helper fails. Any
     * scrolling is only the product's own response to ordinary focus movement. Never presses Centre: nothing is
     * activated on the way. Fails with the key trail, the visited edges and the semantic tree.
     */
    private fun reach(target: SemanticsMatcher, label: String, budget: Int = MAX_MOVES) {
        val tried = LinkedHashMap<Pair<Int, Int>, String>()
        var presses = 0
        fun failure(reason: String) = AssertionError("$label: $reason; edges=${tried.entries.joinToString { (edge, to) ->
            "${edge.first}:${KeyEvent.keyCodeToString(edge.second)}→$to" }}; trail=$trail; ${tree()}")
        while (!focused(target)) {
            val from = focusedNode()
            val fromId = from?.id
            val goal = aim(single(target, label), from)
            val keys = (toward(from?.full(), goal) + DIRECTIONS).distinct()
                .filter { fromId == null || (fromId to it) !in tried }
            if (keys.isEmpty()) throw failure("every D-pad direction from ${from?.describe()} was already tried")
            var moved = false
            for (key in keys) {
                if (presses >= budget) throw failure("not reached by D-pad within $budget presses")
                press(key); presses++
                val now = focusedNode()
                if (fromId != null) tried[fromId to key] = now?.let { "${it.id} ${it.describe()}" } ?: "(none)"
                if (focused(target) || now?.id != fromId) { moved = true; break }
            }
            if (!moved) throw failure("D-pad focus could not move from ${from?.describe()}")
        }
    }

    /**
     * Where [reach] steers for [target]. A target drawn at least in part, or one whose scroll container already holds
     * focus, is aimed at by its full laid-out rectangle, as before. A target wholly clipped out of view inside a scroll
     * container, while focus is OUTSIDE that container, is aimed at the container's viewport instead (visible bounds
     * when available, otherwise its current full rectangle; a wholly offscreen scroller never supplies a zero aim).
     * Root C3:
     * the account scroller sits above the fixed Sign in/Sign out footer, so the hidden Turn on's content coordinate
     * below the footer must not choose the entry direction. Hierarchy is read from the merged semantics tree only.
     */
    private fun aim(target: SemanticsNode, from: SemanticsNode?): Rect {
        val full = target.full()
        val drawn = target.boundsInRoot
        if (drawn.width > 0f && drawn.height > 0f) return full
        val scroller = scrollAncestor(target) ?: return full
        if (from != null && from.isWithin(scroller)) return full
        val visible = scroller.boundsInRoot
        return if (visible.width > 0f && visible.height > 0f) visible else scroller.full()
    }

    /** The nearest ancestor of [node] that scrolls (has a scroll axis range), or null. */
    private fun scrollAncestor(node: SemanticsNode): SemanticsNode? {
        var current = node.parent
        while (current != null) {
            if (SemanticsProperties.VerticalScrollAxisRange in current.config ||
                SemanticsProperties.HorizontalScrollAxisRange in current.config) return current
            current = current.parent
        }
        return null
    }

    private fun SemanticsNode.isWithin(ancestor: SemanticsNode): Boolean {
        var current: SemanticsNode? = this
        while (current != null) {
            if (current.id == ancestor.id) return true
            current = current.parent
        }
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

    /** Presses the controller's A (D-pad Centre) on [target], only after asserting it is the focused control. */
    private fun activate(target: SemanticsMatcher, label: String) {
        assertTrue("$label is focused before it is pressed; trail=$trail", focused(target))
        press(KeyEvent.KEYCODE_DPAD_CENTER)
    }

    // ---- Viewport, geometry and text oracles. ----

    private fun viewport(): Rect = ui.onNodeWithTag(VIEWPORT).fetchSemanticsNode().full()

    /**
     * The whole control [target] is drawn: its complete rectangle (positionInRoot + size) lies inside the test
     * viewport, and its clipped boundsInRoot equals that rectangle, so no ancestor (pane, scroller) cuts any of it.
     */
    private fun assertWhole(target: SemanticsMatcher, label: String, where: String) {
        val node = single(target, label)
        assertWholeNode(node, "$label at $where")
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

    /**
     * Every rendered occurrence of [text] lays out without ellipsis on any line and without visual overflow; with
     * [visible], each occurrence is also wholly drawn (assertWholeNode). Semantic presence alone can hide clipping.
     *
     * Root C5: horizontal overflow is judged by the text actually laid out, not by `hasVisualOverflow`. AndroidX
     * computes `didOverflowWidth` as `size.width < multiParagraph.width`; the paragraph width can include empty
     * allocated space after the last glyph (observed: paragraph 630, intrinsic and line right 587, layout 587), which is
     * not text. So each line's left/right and every non-whitespace character's bounding box must lie within
     * [0, layout.size.width] and [0, layout.size.height], exactly (no tolerance); a line or glyph that actually crosses
     * the measured width still fails. Vertically the strict `didOverflowHeight` check is kept, and the last laid-out
     * line must end at the full input length, so no characters were dropped by maxLines or clipping. Limit: this proves
     * containment within the node's own measured layout; whether that node is drawn on screen is the separate
     * [visible]/assertWholeNode oracle. Whitespace boxes are excluded because trailing spaces may hang past a line end
     * without being drawn.
     */
    private fun assertTextFits(text: String, where: String, visible: Boolean = false) {
        val nodes = ui.onAllNodesWithText(text, useUnmergedTree = true)
        val count = nodes.fetchSemanticsNodes().size
        assertTrue("\"$text\" is rendered at $where", count > 0)
        for (index in 0 until count) {
            val layouts = mutableListOf<TextLayoutResult>()
            nodes[index].performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertTrue("\"$text\" has a layout at $where", layouts.isNotEmpty())
            // Root C4 diagnostics only (facts in the unchanged assertion messages): the node's full and clipped
            // bounds, the viewport, the paragraph's own measured size and every line's exact edges.
            val node = nodes[index].fetchSemanticsNode()
            val bounds = "full=${node.full()}, clipped=${node.boundsInRoot}, viewport=${viewport()}"
            layouts.forEach { layout ->
                val paragraph = layout.multiParagraph
                val edges = (0 until layout.lineCount).joinToString(";") { line ->
                    "line$line[left=${layout.getLineLeft(line)}, right=${layout.getLineRight(line)}, " +
                        "top=${layout.getLineTop(line)}, bottom=${layout.getLineBottom(line)}, " +
                        "end=${layout.getLineEnd(line, visibleEnd = true)}]"
                }
                val facts = "\"$text\" #$index at $where: size=${layout.size}, lines=${layout.lineCount}, " +
                    "constraints=${layout.layoutInput.constraints}, widthOverflow=${layout.didOverflowWidth}, " +
                    "heightOverflow=${layout.didOverflowHeight}, paragraph=${paragraph.width}x${paragraph.height}, " +
                    "intrinsicMax=${paragraph.intrinsics.maxIntrinsicWidth}, $edges, $bounds"
                for (line in 0 until layout.lineCount) assertFalse("$facts: line $line ellipsized", layout.isLineEllipsized(line))
                // Root C5: explicit horizontal extent, retained vertical overflow, and completeness (see KDoc).
                val width = layout.size.width.toFloat()
                val height = layout.size.height.toFloat()
                for (line in 0 until layout.lineCount) {
                    val left = layout.getLineLeft(line)
                    val right = layout.getLineRight(line)
                    assertTrue("$facts: line $line spans $left..$right outside width $width", left >= 0f && right <= width)
                    assertTrue("$facts: line $line bottom ${layout.getLineBottom(line)} outside height $height",
                        layout.getLineTop(line) >= 0f && layout.getLineBottom(line) <= height)
                }
                val laid = layout.layoutInput.text.text
                assertTrue("$facts: lines are laid out", layout.lineCount > 0)
                assertEquals("$facts: the last line ends at the full text, nothing dropped", laid.length,
                    layout.getLineEnd(layout.lineCount - 1, visibleEnd = false))
                for (offset in laid.indices) {
                    val character = laid[offset]
                    if (character.isWhitespace() || character.isLowSurrogate()) continue
                    val box = layout.getBoundingBox(offset)
                    assertTrue("$facts: character $offset '$character' box $box outside ${width}x$height",
                        box.left >= 0f && box.right <= width && box.top >= 0f && box.bottom <= height)
                }
                assertFalse("$facts: overflows its height", layout.didOverflowHeight)
            }
            if (visible) assertWholeNode(nodes[index].fetchSemanticsNode(), "\"$text\" #$index at $where")
        }
    }

    /** The focused control is shown whole, and its own label fits. */
    private fun assertFocusedShown(target: SemanticsMatcher, label: String, where: String, words: String?) {
        assertTrue("$label is focused at $where; trail=$trail", focused(target))
        assertWhole(target, label, where)
        words?.let { assertTextFits(it, where) }
    }

    // ---- Evidence capture (opt-in). ----

    private fun tree(): String = runCatching { ui.onRoot(useUnmergedTree = true).printToString() }.getOrElse { "tree unavailable: $it" }

    /**
     * With frames asked for, saves `lookup-route-frames/[label].png` (the actual hosting Compose root) and `[label].txt`
     * (capture size, focused node facts, then the compact unmerged semantic tree of that same scene) in this app's
     * cache. A missing, empty, unwritable or uncorrelated frame fails the test and leaves no pair; nothing falls back to
     * a pass.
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

    // ---- State that the route must leave exactly as it found it. ----

    /** Exact existing ordinary/raw/user state readable through the fixture's own owned seams. */
    private data class Untouched(val source: Any, val receipts: Long, val raw: ScraperGenreSignOutFixture.RawSource,
        val users: List<List<String>>, val voiceSwitch: Boolean)

    private fun untouched(owned: ScraperGenreSignOutFixture) = Untouched(
        runBlocking { owned.genres.source.state() },
        owned.genres.database().use { db ->
            db.prepare("SELECT COUNT(*) FROM operation_receipt").use { check(it.step()); it.getLong(0) }
        },
        owned.rawSource(), (owned.games.indices).map { owned.rawUser(it) }, VoiceSwitch.on(real))

    // ---- The six scenes. ----

    @Test fun lookUpDetailsRouteAt320dpFontScale100() = scene(320, 1.0f, "w320-f100")
    @Test fun lookUpDetailsRouteAt320dpFontScale130() = scene(320, 1.3f, "w320-f130")
    @Test fun lookUpDetailsRouteAt320dpFontScale200() = scene(320, 2.0f, "w320-f200")
    @Test fun lookUpDetailsRouteAt411dpFontScale100() = scene(411, 1.0f, "w411-f100")
    @Test fun lookUpDetailsRouteAt411dpFontScale130() = scene(411, 1.3f, "w411-f130")
    @Test fun lookUpDetailsRouteAt411dpFontScale200() = scene(411, 2.0f, "w411-f200")

    /**
     * One owned fixture per scene. The route's failure stays primary; cleanup (dispose → observe → proven fixture
     * finish) always runs, and a cleanup failure alone still fails.
     */
    private fun scene(widthDp: Int, fontScale: Float, label: String) {
        val owned = ScraperGenreSignOutFixture()
        val monitors = listOf(Settings.ACTION_HOME_SETTINGS, Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            .map { instrumentation.addMonitor(IntentFilter(it), Instrumentation.ActivityResult(0, null), true) }
        var primary: Throwable? = null
        try {
            route(owned, widthDp, fontScale, label, monitors)
        } catch (failure: Throwable) {
            primary = failure; throw failure
        } finally {
            try { cleanup(owned, monitors) } catch (cleanup: Throwable) { primary?.addSuppressed(cleanup) ?: throw cleanup }
        }
    }

    private fun route(owned: ScraperGenreSignOutFixture, widthDp: Int, fontScale: Float, label: String,
        monitors: List<Instrumentation.ActivityMonitor>) {
        // Fresh and unsigned in: never-configured protected state, a disabled source, no raw source rows.
        val fresh = runBlocking { owned.observe() }
        assertEquals("never-configured login", 0L, fresh.snapshot.revision)
        assertFalse(fresh.signedIn)
        val before = untouched(owned)
        val source = runBlocking { owned.genres.source.state() }
        assertFalse("the source starts off", source.enabled)
        assertFalse(source.authorized)
        assertFalse("never configured", source.everConfigured)
        assertTrue("a first-use guest may opt in (452 guest opt-in)", source.canEnable)
        assertEquals("no raw source rows", ScraperGenreSignOutFixture.RawSource(0, 0), before.raw)

        compose(owned, widthDp, fontScale)
        ui.waitUntil(5_000) { ui.activity.hasWindowFocus() }
        val priorTouchMode = ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode }
        instrumentation.setInTouchMode(false)
        try {
            instrumentation.waitForIdleSync(); ui.waitForIdle()
            assertViewport(widthDp)
            walk(owned, label, before)
        } finally {
            instrumentation.setInTouchMode(priorTouchMode); instrumentation.waitForIdleSync()
        }
        // Task3: nothing was started, opened, captured or written by focus, traversal or Back.
        assertEquals("no game was chosen or launched", emptyList<String>(), chosen.toList())
        assertEquals("Android Home settings never opened", 0, homeSettings.get())
        monitors.forEach { assertEquals("no Android settings activity for ${it.filter.getAction(0)}", 0, it.hits) }
        assertEquals("source preference, receipts, raw source rows, user genres and Voice switch are exact", before,
            untouched(owned))
        Log.i(TAG, "$label: libraryReads=${libraryReads.get()} trail=$trail")
    }

    /**
     * The test-owned composition: [widthDp] wide and the activity's own usable content height (never taller), text at
     * [fontScale] through this composition's LocalDensity only, and the fixture's context through LocalContext.
     *
     * Root C1: the fixture context is not an activity, so the default LocalActivityResultRegistryOwner (found from
     * LocalContext) is absent and the shell's real talk holds cannot register their permission launcher. As the
     * qualified LibraryEffectiveGenreTruthTest does, this hosting activity's own actual registry is provided
     * explicitly; the private LocalContext stays the fixture's. No registry is replaced or mocked, and no launcher is
     * ever triggered by this route.
     */
    private fun compose(owned: ScraperGenreSignOutFixture, widthDp: Int, fontScale: Float) {
        ui.activityRule.scenario.onActivity { it.setContent { } }
        ui.waitForIdle()
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                val device = LocalDensity.current
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.width(widthDp.dp).fillMaxHeight().testTag(VIEWPORT)) {
                        CompositionLocalProvider(LocalContext provides owned.context,
                            LocalActivityResultRegistryOwner provides activity,
                            LocalDensity provides Density(device.density, fontScale)) {
                            FoundationShell(theme, voiceHooks = VoiceShellHooks({ null },
                                { libraryReads.incrementAndGet(); SearchLibraryRead.Ready(noGenres) },
                                { game, _ -> chosen += game.gameId }, restoreQuery = SPOKEN)) {
                                homeSettings.incrementAndGet(); false
                            }
                        }
                    }
                }
            }
        }
        ui.waitForIdle()
    }

    /** The viewport is exactly [widthDp] wide and no taller than the activity's usable content. */
    private fun assertViewport(widthDp: Int) {
        val view = viewport()
        val density = real.resources.displayMetrics.density
        val content = ui.runOnUiThread { ui.activity.findViewById<View>(android.R.id.content).height }
        assertTrue("viewport $view is ${widthDp}dp wide (density $density)", abs(view.width - widthDp * density) <= 1.5f)
        assertTrue("viewport $view has a finite height within the usable content $content px",
            view.height > 0f && view.height <= content + 1)
    }

    /** The ordinary Settings selector, reached only with released D-pad presses (baseline922). */
    private fun chooseDeviceCategory() {
        val library = real.getString(R.string.look872_dropdown, text(R.string.settings882_library))
        val anchor = hasText(library) and hasClickAction()
        ui.waitUntil(5_000) { present(anchor) }
        reach(anchor, "the Settings category selector")
        activate(anchor, "the Settings category selector")
        val cancel = hasText(text(R.string.look872_cancel)) and hasClickAction()
        ui.waitUntil(5_000) { focused(cancel) }
        val device = hasText(text(R.string.settings882_device)) and hasClickAction()
        var moves = 0
        while (!focused(device) && moves < SettingsCategory882.entries.size + 1) {
            press(KeyEvent.KEYCODE_DPAD_UP)
            moves++
        }
        activate(device, "the Device category option")
        val selected = real.getString(R.string.look872_dropdown, text(R.string.settings882_device))
        ui.waitUntil(5_000) { !present(cancel) && present(hasText(selected) and hasClickAction()) }
    }

    private fun walk(owned: ScraperGenreSignOutFixture, label: String, before: Untouched) {
        // Task1: Library → Settings → Voice search by D-pad.
        enter("library")
        reach(tab(R.string.settings), "the Settings tab")
        activate(tab(R.string.settings), "the Settings tab")
        chooseDeviceCategory()
        ui.waitUntil(5_000) { present(text(R.string.tile_voice_line)) }
        reach(voiceTile, "the Voice search tile")
        activate(voiceTile, "the Voice search tile")
        ui.waitUntil(5_000) { present(allMissing(3)) || present(text(R.string.voice_no_match)) }
        assertTrue("every eligible game is counted missing", present(allMissing(3)))
        assertTrue(present(text(R.string.voice_genre_none)))
        assertFalse("not a bare no-match", present(text(R.string.voice_no_match)))
        assertTrue("the library seam answered", libraryReads.get() >= 1)
        assertTextFits(text(R.string.voice_genre_none), "$label voice")
        assertTextFits(allMissing(3), "$label voice")

        enter("voice")
        reach(lookUp, "Look up details")
        assertFocusedShown(lookUp, "Look up details", "$label voice", text(R.string.voice_look_up_details))
        assertFalse("no microphone is listening", present(text(R.string.voice_let_go)) ||
            present(text(R.string.voice_network_in_use)))
        activate(lookUp, "Look up details")

        // Ordinary Settings with the Artwork tile as the keyboard start; the ScraperPage does not exist yet.
        ui.waitUntil(5_000) { present(text(R.string.scraper_tile_line)) }
        assertFalse("Voice search was left", present(lookUp))
        assertTrue("Settings is the shown page", present(tab(R.string.settings) and isSelected()))
        assertFalse("no ScraperPage before the tile is pressed", present(text(R.string.scraper_details)))
        assertFalse(present(hasTestTag(SOURCE_GENRES_TAG)))
        enter("settings after Look up details")
        val started = runCatching { ui.waitUntil(3_000) { focused(artworkTile) } }.isSuccess
        if (!started) throw AssertionError("the Artwork tile is ordinary Settings' keyboard start after Look up " +
            "details; trail=$trail; ${tree()}")
        capture("$label-artwork")
        assertFocusedShown(artworkTile, "the Artwork tile", "$label artwork", text(R.string.scraper_title))
        assertTextFits(text(R.string.scraper_tile_line), "$label artwork", visible = true)
        assertFalse("still no ScraperPage while the tile is only focused", present(text(R.string.scraper_details)))
        activate(artworkTile, "the Artwork tile")

        // The real ScraperPage, fresh and unsigned in.
        ui.waitUntil(5_000) { present(text(R.string.scraper_details)) && present(hasTestTag(SOURCE_GENRES_TAG)) }
        assertFalse("the tiles were left", present(text(R.string.scraper_tile_line)))
        ui.waitUntil(20_000) { present(text(R.string.source_genres_current_off)) }
        ui.waitUntil(20_000) { present(text(R.string.scraper_details_empty)) }
        val available = ScreenScraperCredentials.available
        if (available) ui.waitUntil(20_000) { present(signOut) }
        assertFalse("the protected store was read", present(text(R.string.scraper_credentials_unavailable)))
        assertFalse("no recovery is needed on a fresh store", present(tryAgain))
        assertFalse("the source is not on", present(hasTestTag(SOURCE_GENRES_DISABLE)))
        assertTrue("a guest may turn the source on", present(turnOn))
        if (!available) {
            // Build without ScreenScraper credentials: the page says so and offers no account action.
            assertTextFits(text(R.string.scraper_not_in_build), "$label scraper")
            assertFalse(present(signIn) || present(signOut))
        }

        // Task2: lower source-genre control by D-pad, wholly shown.
        enter("scraper")
        reach(turnOn, "Turn on (source genres)")
        capture("$label-lower-source")
        assertFocusedShown(turnOn, "Turn on (source genres)", "$label lower source", null)
        // Root C4: the same original frame/tree, taken before the text checks so it exists if one of them fails.
        assertTextFits(text(R.string.source_genres_title), "$label lower source")
        // Layout only: the explanation and current setting scroll with the pane above the focused control.
        assertTextFits(text(R.string.source_genres_current_off), "$label lower source")

        // Account status (always) and the fixed account actions (only when this build has credentials).
        val reading = hasText(text(R.string.scraper_details_empty)) and isFocusable()
        if (present(reading)) {
            reach(reading, "the account reading text")
            assertFocusedShown(reading, "the account reading text", "$label account status", text(R.string.scraper_details_empty))
            capture("$label-account-reading")
        }
        assertTextFits(text(R.string.scraper_details_empty), "$label account status", visible = true)
        if (available) {
            reach(signIn, "Sign in")
            assertFocusedShown(signIn, "Sign in", "$label account", text(R.string.scraper_sign_in))
            reach(signOut, "Sign out")
            assertFocusedShown(signOut, "Sign out", "$label account", text(R.string.scraper_sign_out))
        }
        capture("$label-lower-account")
        assertEquals("traversal wrote nothing", before, untouched(owned))
        assertFalse("nothing signed in", runBlocking { owned.observe() }.signedIn)

        // Task3: exact existing Back — ScraperPage → Settings tiles → Library.
        back()
        ui.waitUntil(5_000) { present(text(R.string.scraper_tile_line)) }
        assertFalse("the ScraperPage was left", present(text(R.string.scraper_details)))
        assertTrue("Settings tiles", present(tab(R.string.settings) and isSelected()))
        assertFalse("Back does not return to Voice search", present(lookUp) || present(allMissing(3)))
        back()
        ui.waitUntil(5_000) { present(tab(R.string.library) and isSelected()) }
        assertFalse("Settings was left", present(text(R.string.scraper_tile_line)))
        assertFalse("no Voice search by itself", present(lookUp) || present(allMissing(3)))
    }

    /**
     * Ordered cleanup: (1) remove the activity monitors; (2) dispose the composition, so the ScraperPage scope, its
     * source session and the Voice screen are released; (3) observe through the fixture, which records the vault owner
     * the page and tile used on this context and re-checks that the login stayed unsigned in; (4) the fixture's own
     * proven finish: every tracked vault owner closed, then the shared-name store and its views, then only its own
     * journaled keys and alias, then only its own root.
     */
    private fun cleanup(owned: ScraperGenreSignOutFixture, monitors: List<Instrumentation.ActivityMonitor>) {
        monitors.forEach { instrumentation.removeMonitor(it) }
        try {
            ui.activityRule.scenario.onActivity { it.setContent { } }
            ui.waitForIdle()
            instrumentation.waitForIdleSync()
        } finally {
            runBlocking {
                val after = owned.observe()
                try {
                    assertFalse("still unsigned in after the route", after.signedIn)
                    assertEquals("still never configured after the route", 0L, after.snapshot.revision)
                } finally { owned.finish() }
            }
        }
    }

    private companion object {
        /** The literal transcript the existing shell seam searches once when Voice search opens. */
        const val SPOKEN = "racing games"
        const val VIEWPORT = "lookup-route-viewport"
        const val FRAME_DIRECTORY = "lookup-route-frames"
        const val MAX_MOVES = 40
        /** Fixed fallback order after the aimed directions: deterministic, all four D-pad directions. */
        val DIRECTIONS = listOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_LEFT)
        const val TAG = "GenreLookUpRoute"
    }
}
