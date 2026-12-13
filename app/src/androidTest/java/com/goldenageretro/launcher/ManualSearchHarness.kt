/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.graphics.Rect
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.IntSize
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.ManualAnchor
import com.goldenageretro.persistence.ManualCatalogFacts
import com.goldenageretro.persistence.ManualKeepAdmission
import com.goldenageretro.persistence.ManualKeepResult
import com.goldenageretro.persistence.ManualKeepTicket
import com.goldenageretro.persistence.ManualPlace
import com.goldenageretro.persistence.ManualPlaces
import com.goldenageretro.persistence.ManualPlacesOpen
import com.goldenageretro.persistence.ManualRestored
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeResolver
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * The Manual's offline search on the actual shell (baseline 178): `FoundationShell` with the shipped bundled theme and
 * its real Manual page, search, aliases, keeper and durable store. Two shell callbacks are counted, never carried out
 * (Android Home settings, and each departure from Library). The remembered place is set through the real facade before
 * the page is shown, so each case starts from a known place. Labels are measured through their own laid-out lines and
 * revealed into the Manual page's own scrolling viewport first; partly visible is never whole. Expected topic ids,
 * titles, words and answers are written out (answers worked out by the host reference model, never by this search).
 */
internal class ManualSearchHarness(private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>,
    MainActivity>, private val checkReaderTouches: Boolean = false) {
    val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    val homes = AtomicInteger()
    val departures = AtomicInteger()
    private var priorTouchMode: Boolean? = null

    /** The geometry and text-size profiles cases are planned for. */
    enum class Profile { Any, F2_360, F2_320 }

    /** This case's own gates, keepers and test slots (baseline 178C2); [dispose] ends them after the case. */
    val fixtures = ManualFixtures(context)

    /** The Manual page's own scroll owner, as last shown (baseline 178C2), heard through the page's probe. */
    @Volatile var reading: ManualReading? = null
        private set

    /** The keeper and slot this case last showed the Manual with (baseline 186); null for the Manual's own. */
    @Volatile var shownKeeper: ManualPlaceKeeper? = null
        private set
    @Volatile var shownWorkspace: UUID? = null
        private set

    /** Called first at a bounded wait's own timeout, before anything else (baseline 186); a diagnosis sets it. */
    @Volatile var boundary: (() -> Unit)? = null

    /** The real facade's session for [workspace] (a slot this case then owns), or the Manual's own when null. */
    suspend fun session(workspace: UUID?): ManualPlacesOpen =
        if (workspace == null) ManualPlaces.open(context) else ManualPlaces.open(context, fixtures.slot(workspace))

    /** A gate this case owns, completed at disposal at the latest. */
    fun gate(): CompletableDeferred<Unit> = fixtures.gate()

    /**
     * A keeper of its own over the real facade on [workspace] (baselines 178C1 and 178C2): [opened] holds session
     * opens until released, and [await] may hold a ticket's result; every write and read is the real
     * store's. Owned by [fixtures], so it is closed and its slot released after the case.
     */
    fun keeper(workspace: UUID, opened: CompletableDeferred<Unit>? = null,
        await: suspend (ManualKeepTicket) -> ManualKeepResult = { it.await() }, start: Long = 0): ManualPlaceKeeper {
        return fixtures.keeper({
            // A new pane can replace the first during display resolution. Its restore must wait on the same gate.
            opened?.await()
            session(workspace)
        }, await, start)
    }

    /** Ends this case's gates, keepers and test slots, in that order; a cleanup failure fails the case. */
    fun dispose() = fixtures.dispose()

    /** Sets the remembered place to [place] through the real facade, and proves it was kept. */
    fun remember(place: ManualPlace, workspace: UUID? = null) = runBlocking {
        val places = (session(workspace) as? ManualPlacesOpen.Opened)?.places
        assertTrue("prerequisite: the Manual's place can be opened", places != null)
        val admission = checkNotNull(places).keep(place, FACTS, false)
        assertTrue("prerequisite: the starting place is accepted", admission is ManualKeepAdmission.Accepted)
        val result = (admission as ManualKeepAdmission.Accepted).ticket.await()
        assertTrue("prerequisite: the starting place is kept ($result)", result is ManualKeepResult.Kept)
    }

    /** What the store holds now, read through the real facade. */
    fun stored(workspace: UUID? = null): ManualRestored = runBlocking {
        val places = (session(workspace) as ManualPlacesOpen.Opened).places
        places.restore(FACTS)
    }

    /**
     * The shell, with its Manual page open in [profile], from [place] (or from whatever is stored, when null), drawn
     * with [look] and, when given, its own [keeper] on [workspace] (baseline 178C1).
     */
    fun show(profile: Profile = Profile.Any, place: ManualPlace? = ManualPlace(), look: Theme = theme,
        keeper: ManualPlaceKeeper? = null, workspace: UUID? = null, actualShell: Boolean = false) {
        shownKeeper = keeper
        shownWorkspace = workspace
        place?.let { remember(it, workspace) }
        if (!actualShell) ui.activityRule.scenario.onActivity {
            it.setContent {
                CompositionLocalProvider(LocalManualPlaceKeeper provides keeper,
                    LocalManualReadingProbe provides { shown -> reading = shown }) {
                    FoundationShell(look, onLibraryExit = { departures.incrementAndGet() }) {
                        homes.incrementAndGet()
                        false
                    }
                }
            }
        }
        await("the shell is shown") { drawn(MANUAL_TAB) }
        ui.onNode(hasText(MANUAL_TAB) and SemanticsMatcher.expectValue(SemanticsProperties.Role,
            Role.Tab)).performClick()
        await("the Manual's search is shown") { fieldPresent() }
        if (!actualShell) {
            await("exactly one setup departure from Library") { departures.get() == 1 }
            assertEquals("prerequisite: only the setup left Library", 1, departures.get())
            departures.set(0)
        }
        assertProfile(profile)
    }

    private fun assertProfile(profile: Profile) {
        if (profile == Profile.Any) return
        var density = 1f
        var scale = 1f
        ui.activityRule.scenario.onActivity {
            density = it.resources.displayMetrics.density
            scale = it.resources.configuration.fontScale
        }
        val width = ui.onMainRoot().fetchSemanticsNode().size.width / density
        val met = when (profile) {
            Profile.F2_360 -> width in NARROWEST_DP..PHONE_DP && scale >= TWICE
            Profile.F2_320 -> width < NARROWEST_DP && scale >= TWICE
            Profile.Any -> true
        }
        assertTrue("prerequisite: profile $profile; measured $width dp, font $scale", met)
    }

    fun await(what: String, millis: Long = WAIT_MS, condition: () -> Boolean) =
        assertTrue("prerequisite: $what within $millis ms", within(millis, condition))

    /** A behaviour under test that arrives asynchronously, given a bounded time. */
    fun expect(what: String, condition: () -> Boolean) = assertTrue("$what within $WAIT_MS ms", within(WAIT_MS,
        condition))

    private fun within(millis: Long, condition: () -> Boolean) = try {
        ui.waitUntil(millis) { condition() }
        true
    } catch (_: ComposeTimeoutException) {
        runCatching { boundary?.invoke() }
        val owner = reading
        println("178C4 captured owner: scroll=${owner?.scroll?.value}/${owner?.scroll?.maxValue}, " +
            "viewport=${owner?.scroll?.viewportSize}, pending=${owner?.anchorPending}, moves=${owner?.moves}; " +
            "departures=${departures.get()}, homes=${homes.get()}")
        // The main window's tree only: beside a second screen onRoot() finds two roots and threw here, hiding the
        // timeout it was meant to describe (API 30, October 14). A diagnostic never fails the case itself.
        println(runCatching { ui.onMainRoot().printToString(maxDepth = 4).take(6000) }.getOrElse { "root not printed: $it" })
        if (diagnose()) {
            val settled = ui.runOnUiThread { owner?.preDraw() }
            println("178D1 diagnostic-only preDraw: settled=$settled, scroll=${owner?.scroll?.value}, " +
                "pending=${owner?.anchorPending}; original timeout remains FAIL")
            ui.waitForIdle()
            captureDiagnostic()
        }
        false
    }

    private fun diagnose() = InstrumentationRegistry.getArguments().getString("manualPreDrawDiagnostic") == "true"

    /** Exact disposable owned-cache artifact; diagnostics never change an assertion's result. */
    private fun captureDiagnostic() {
        val pixels = instrumentation.uiAutomation.takeScreenshot()
        if (pixels == null) println("178D1 native screenshot unavailable") else {
            java.io.File(context.cacheDir, "manual178-diag.png").outputStream().use {
                println("178D1 native screenshot captured: " + pixels.compress(android.graphics.Bitmap.CompressFormat.PNG,
                    100, it))
            }
            pixels.recycle()
        }
    }

    fun drawn(text: String) = ui.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun fieldPresent() = ui.onAllNodes(hasContentDescription(FIELD),
        useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    fun field(): SemanticsNode = ui.onNode(hasContentDescription(FIELD), useUnmergedTree = true).fetchSemanticsNode()
    fun query(): String = field().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    /** Types as a person does: a touch asks for the keyboard (INV-307), then the words go in. */
    fun type(words: String) {
        ui.onNode(hasContentDescription(FIELD)).performScrollTo().performClick()
        await("a touch focuses the field") { field().config.getOrNull(SemanticsProperties.Focused) == true }
        ui.onNode(hasContentDescription(FIELD)).performTextInput(words)
        ui.waitForIdle()
        awaitStillWindow()
    }

    /**
     * The keyboard the touch opened has finished reshaping the window (INV-847): it is up, or did not come within
     * [KEYBOARD_MS] (a hardware keyboard), and the window has held one size for [STILL_MS]. A row tapped while the window
     * was still shrinking moved under the finger, so the tap became a drag and opened nothing (QA-01.08, 2026-11-06:
     * case 07 failed once in three class runs with the Manual still on its no-results list).
     */
    private fun awaitStillWindow() {
        within(KEYBOARD_MS) { keyboardUp() }
        var last = windowBounds()
        var since = android.os.SystemClock.elapsedRealtime()
        await("the window holds its size after typing") {
            val now = windowBounds()
            if (now != last) {
                last = now
                since = android.os.SystemClock.elapsedRealtime()
            }
            android.os.SystemClock.elapsedRealtime() - since >= STILL_MS
        }
    }

    private data class WindowBounds(val root: IntSize, val reader: IntSize? = null, val visible: Rect? = null)

    /** An edge-to-edge root can stay the same size while the keyboard is resizing the actual reader. */
    private fun windowBounds(): WindowBounds {
        val root = ui.onMainRoot().fetchSemanticsNode().size
        if (!checkReaderTouches) return WindowBounds(root)
        return ui.runOnUiThread {
            val frame = Rect()
            ui.activity.window.decorView.getWindowVisibleDisplayFrame(frame)
            WindowBounds(root, reading?.viewport?.takeIf { it.isAttached }?.size, frame)
        }
    }

    /** A result or topic row: the one target whose click label opens [title]. */
    private fun opener(title: String) = SemanticsMatcher("opens $title") {
        it.config.getOrNull(SemanticsActions.OnClick)?.label == "Open $title"
    }

    fun row(title: String): SemanticsNode = ui.onNode(opener(title)).fetchSemanticsNode()
    fun rowCount(title: String) = ui.onAllNodes(opener(title)).fetchSemanticsNodes().size

    /** Every result or topic row's title, top to bottom. */
    fun rowTitles(): List<String> = ui.onAllNodes(SemanticsMatcher("an Open row") {
        it.config.getOrNull(SemanticsActions.OnClick)?.label?.startsWith("Open ") == true
    }).fetchSemanticsNodes().sortedBy { it.positionInRoot.y }
        .mapNotNull { it.config.getOrNull(SemanticsActions.OnClick)?.label?.removePrefix("Open ") }

    fun open(title: String) {
        pressReaderTarget(opener(title), title)
    }

    fun press(label: String) {
        val button = hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        pressReaderTarget(button, label)
    }

    /** Reveal through every containing stack once. A moving, clipped or replaced node is never tapped. */
    private fun pressReaderTarget(matcher: SemanticsMatcher, label: String) {
        if (checkReaderTouches) {
            val shown = reveal(ui.onNode(matcher).fetchSemanticsNode())
            val target = ui.onNode(matcher and byId(shown.id))
            var previous = shown.boundsInWindow
            await("the same '$label' target has settled in the focused Manual") {
                val bounds = target.fetchSemanticsNode().boundsInWindow
                val stable = !bounds.isEmpty && previous == bounds
                previous = bounds
                stable && ui.runOnUiThread {
                    ui.activity.lifecycle.currentState == Lifecycle.State.RESUMED && ui.activity.hasWindowFocus() &&
                        reading?.let { it.settled && it.revealing == 0 && !it.scroll.isScrollInProgress } == true
                }
            }
            val ready = target.fetchSemanticsNode()
            assertInView(ready, "before tapping '$label'")
            assertEquals("the target stayed in place", previous, ready.boundsInWindow)
            target.performClick()
        } else ui.onNode(matcher).performScrollTo().performClick()
        ui.waitForIdle()
    }

    fun clear() = press(CLEAR)

    fun back() {
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        ui.waitForIdle()
    }

    fun label(text: String): SemanticsNode {
        val nodes = ui.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().filter(::inManual)
        assertEquals("one label reads '${text.take(40)}' (found at ${nodes.map { "${it.positionInRoot}" +
            (if (it.config.contains(SemanticsActions.OnClick)) " clickable" else "") }}; fields " +
            "${ui.onAllNodes(hasSetTextAction(), useUnmergedTree = true).fetchSemanticsNodes().map { it.positionInRoot }})",
            1, nodes.size)
        return nodes.single()
    }

    fun layout(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        var produced = false
        ui.runOnIdle {
            produced = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results) == true
        }
        assertTrue("the label's layout is available", produced && results.size == 1)
        return results.single()
    }

    /** [text] is read whole: revealed into the Manual page's viewport, every glyph line inside its node, nothing
     * cut. */
    fun assertWhole(text: String) {
        // The keyboard's arrival can shrink the page after one reveal (October 15, 2026, API 30 at 320 dp: the line
        // stood below a viewport the keyboard had just shortened), so the reveal is repeated until the text holds in
        // view, within the ordinary wait; text the page itself keeps moving away still fails the check below.
        var shown = reveal(label(text))
        within(WAIT_MS) { shown = reveal(label(text)); misplaced(shown, text) == null }
        val laid = layout(shown)
        assertEquals("the label is exactly the text", text, laid.layoutInput.text.text)
        val cut = laid.didOverflowHeight || (0 until laid.lineCount).any {
            laid.isLineEllipsized(it) || laid.getLineLeft(it) < -EDGE_PX ||
                laid.getLineRight(it) > shown.size.width + EDGE_PX
        }
        assertFalse("'${text.take(40)}' is not cut off", cut)
        assertInView(shown, "'${text.take(40)}'")
    }

    /**
     * [title]'s row revealed and held in view, as [assertWhole] holds text: the keyboard typing opened can shrink the
     * window just after a reveal (QA-01.08, 2026-11-06: the first result revealed at 1080 x 2400 stood below the
     * viewport once the window was 990 tall), so the reveal is repeated within the ordinary wait; a row the page keeps
     * out of view still fails.
     */
    fun revealedInView(title: String, what: String): SemanticsNode {
        var shown = reveal(row(title))
        within(WAIT_MS) { shown = reveal(row(title)); misplaced(shown, what) == null }
        assertInView(shown, what)
        return shown
    }

    /**
     * [node] lies wholly inside its scrolling viewport and the screen. October 14, on the Odin in landscape with the
     * on-screen keyboard up: the window is 417 px tall and the results viewport 182 px, below a 215 px row. A node taller
     * than its viewport cannot lie wholly in it; it is then in view when it starts at the viewport's top and stands on
     * screen across. Every node that fits is held to the whole check, as before.
     */
    fun assertInView(node: SemanticsNode, what: String) {
        misplaced(node, what)?.let { throw AssertionError(it) }
    }

    /** Why [node] is not in view as [assertInView] requires, or null when it is. */
    private fun misplaced(node: SemanticsNode, what: String): String? {
        val root = ui.onMainRoot().fetchSemanticsNode().size
        val at = node.positionInRoot
        val viewport = viewportOf(node)
        val where = "at $at size ${node.size}, screen $root, viewport ${viewport?.let { "${it.positionInRoot} ${it.size}" }}"
        val fits = viewport == null || node.size.height <= viewport.size.height + EDGE_PX
        if (!(at.x >= -EDGE_PX && at.x + node.size.width <= root.width + EDGE_PX)) return "$what lies on screen across ($where)"
        if (fits) {
            if (!(at.y >= -EDGE_PX && at.y + node.size.height <= root.height + EDGE_PX)) {
                return "$what lies wholly on screen ($where)"
            }
            viewport?.let {
                if (!(top(node) >= top(it) - EDGE_PX && top(node) + node.size.height <= top(it) + it.size.height + EDGE_PX)) {
                    return "$what lies wholly inside its viewport ($where)"
                }
            }
        } else if (kotlin.math.abs(top(node) - top(checkNotNull(viewport))) > EDGE_PX) {
            return "$what, taller than its viewport, starts at the viewport's top ($where)"
        }
        return clippedByAncestors(node, what, fits)
    }

    /** Existing root/reader checks stay above; a containing stack must not clip that accepted area either. */
    private fun clippedByAncestors(node: SemanticsNode, what: String, fits: Boolean): String? {
        val target = if (fits) node else viewportOf(node) ?: node
        val root = ui.onMainRoot().fetchSemanticsNode()
        var problem = if (inside(target, root)) null else "$what has an off-screen viewport"
        var frame = viewportOf(target)
        while (problem == null && frame != null) {
            if (!inside(target, frame)) problem = "$what is clipped by an outer scrolling viewport"
            frame = viewportOf(frame)
        }
        return problem
    }

    private fun inside(child: SemanticsNode, parent: SemanticsNode): Boolean {
        val at = child.positionInRoot
        val frame = parent.positionInRoot
        return at.x >= frame.x - EDGE_PX && at.y >= frame.y - EDGE_PX &&
            at.x + child.size.width <= frame.x + parent.size.width + EDGE_PX &&
            at.y + child.size.height <= frame.y + parent.size.height + EDGE_PX
    }

    fun reveal(node: SemanticsNode): SemanticsNode {
        var current = node
        val seen = mutableSetOf<Int>()
        while (viewportOf(current) != null) {
            check(seen.add(current.id)) { "a scrolling ancestor was visited twice" }
            ui.onNode(byId(current.id), useUnmergedTree = true).performScrollTo()
            ui.waitForIdle()
            current = viewportOf(ui.onNode(byId(current.id), useUnmergedTree = true).fetchSemanticsNode()) ?: break
        }
        return ui.onNode(byId(node.id), useUnmergedTree = true).fetchSemanticsNode()
    }

    fun viewportOf(node: SemanticsNode): SemanticsNode? {
        var parent = node.parent
        while (parent != null && parent.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) == null) {
            parent = parent.parent
        }
        return parent
    }

    fun top(node: SemanticsNode) = node.positionInRoot.y

    /**
     * [node] is the Manual's own: in the column its search field stands in. October 14, on the Thor
     * and the Odin: in the wide workspace the Settings pane beside the Manual shows tiles with the same words (Game
     * folders, Arrange your screens), which the narrow layout never shows at once. With no field shown, nothing is
     * filtered.
     */
    fun inManual(node: SemanticsNode): Boolean {
        val field = ui.onAllNodes(hasSetTextAction(), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()
            ?: return true
        // Both panes scroll as one page, so the Manual's own column is told by where its search field stands across.
        val left = field.positionInRoot.x - actionHeight()
        val right = field.positionInRoot.x + field.size.width + actionHeight()
        val centre = node.positionInRoot.x + node.size.width / 2f
        return centre in left..right
    }

    /** Whether the one label reading [text] starts at its scrolling viewport's top, within one action height. */
    fun atTop(text: String): Boolean {
        val nodes = ui.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().filter(::inManual)
        val heading = nodes.singleOrNull() ?: return false
        val viewport = viewportOf(heading)
        return viewport != null && kotlin.math.abs(top(heading) - top(viewport)) <= actionHeight()
    }
    fun byId(id: Int) = SemanticsMatcher("semantics node $id") { it.id == id }

    /** The band's accessible state: "Keeping your place…" or "Your place is kept.", when it says either. */
    fun bandState(): String? = ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription))
        .fetchSemanticsNodes().firstNotNullOfOrNull { it.config.getOrNull(SemanticsProperties.StateDescription) }

    fun actionHeight() = theme.metric(MetricRole.ACTION) * ui.density.density

    private fun windowFocused(): Boolean = ui.runOnUiThread { ui.activity.hasWindowFocus() }
    private fun inTouchMode(): Boolean = ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode }

    /** Out of touch mode by the baseline 173 route: window focus, then one real D-pad key. */
    fun keyboardMode() {
        await("the activity's window has focus") { windowFocused() }
        priorTouchMode = inTouchMode()
        instrumentation.setInTouchMode(false)
        instrumentation.waitForIdleSync()
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertFalse("prerequisite: the window has left touch mode", inTouchMode())
    }

    fun restoreTouchMode() = priorTouchMode?.let {
        instrumentation.setInTouchMode(it)
        instrumentation.waitForIdleSync()
    }

    fun key(code: Int) {
        instrumentation.sendKeyDownUpSync(code)
        instrumentation.waitForIdleSync()
        ui.waitForIdle()
    }

    /** The search field's focusable box (INV-307): the innermost holder of the field taking focus without typing. */
    fun fieldBox(): SemanticsNode {
        val box = ui.onAllNodes(hasAnyDescendant(hasContentDescription(FIELD)) and
            SemanticsMatcher.keyIsDefined(SemanticsActions.RequestFocus)).fetchSemanticsNodes()
            .minByOrNull { it.size.width.toLong() * it.size.height }
        assertTrue("prerequisite: the search has a focusable box", box != null)
        if (diagnose()) {
            var observed = box
            repeat(5) {
                println("178D1 field ancestor: id=${observed?.id}, size=${observed?.size}, " +
                    "config=${observed?.config}")
                observed = observed?.parent
            }
            captureDiagnostic()
        }
        return checkNotNull(box)
    }

    fun focused(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Focused) == true

    fun keyboardUp(): Boolean = ui.runOnUiThread {
        ViewCompat.getRootWindowInsets(ui.activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
    }

    fun resumed(): Boolean {
        var state: Lifecycle.State? = null
        ui.activityRule.scenario.onActivity { state = it.lifecycle.currentState }
        return state == Lifecycle.State.RESUMED
    }

    /** Nothing left the page or reached Android Home settings, and the activity is still in front. */
    fun assertNothingDispatched(moment: String) {
        assertEquals("nothing left the Manual $moment", 0, departures.get())
        assertEquals("no Home settings $moment", 0, homes.get())
        assertTrue("the activity is still in front $moment", resumed() && windowFocused())
    }

    companion object {
        /** Every bundled topic id in reading order, including the topics added since baseline 175. */
        val IDS = listOf("manual.home", "manual.leaving", "manual.arrange", "manual.keep", "manual.remembering",
            "manual.not_remembered", "manual.unconfirmed", "manual.unavailable", "manual.folders", "manual.scanning",
            "manual.controller", "manual.voice", "manual.scraper", "manual.appearance", "manual.artwork") +
            ManualSearchNativeFixture.APPENDED_IDS
        val FACTS = ManualCatalogFacts(MANUAL_CONTENT_REVISION, IDS)

        /** Their bundled English titles, in the same order. */
        val TITLES = listOf("Make yourself at home", "Leaving a game", "Arrange your screens", "Keep or Undo",
            "Remembering your choice…", "Your choice wasn’t remembered.", "We couldn’t confirm your choice.",
            "When storage or a screen isn’t available", "Adding your game folders", "Scanning and picking up again",
            "Teaching Goldenage your controller", "Voice search and your privacy", "Signing in to ScreenScraper",
            "How Goldenage looks", "Artwork from the platform menu") + ManualSearchNativeFixture.APPENDED_TITLES

        /** The two topics the phrase "talk" finds: Library search says it literally, then voice by its phrase. */
        val TALK = listOf("manual.library_search", "manual.voice")

        /** How long typing's keyboard is given to come up, and how long the window must then hold one size. */
        const val KEYBOARD_MS = 3_000L
        const val STILL_MS = 500L

        /**
         * The full literal rank for "screen", including the BBS transfer screen and two-screen emulator chooser.
         * ManualSearchQueryNativeTest.theWordScreenFindsThePinnedTopicsTheUiTestsWaitFor verifies it independently.
         */
        val SCREEN = listOf("manual.unavailable", "manual.home", "manual.leaving", "manual.arrange",
            "manual.library_browse", "manual.library_search", "manual.library_filters", "manual.game_genres",
            "manual.game_media", "manual.apps", "manual.android_home", "manual.bbs_call", "manual.bbs_content",
            "manual.emulator_capabilities", "manual.voice_input", "manual.recordings", "manual.look", "manual.steam")

        fun title(id: String) = TITLES[IDS.indexOf(id)]

        /** A test's own fixed Manual slot (baseline 178C1): reused across runs, never the Manual's own place. */
        fun workspace(name: String): UUID = UUID.nameUUIDFromBytes("goldenage.manual.test.$name".toByteArray())

        const val MANUAL_TAB = "Manual"
        const val FIELD = "Search the Manual"
        const val HINT = "Search help…"
        const val CLEAR = "Clear"
        const val BACK_TO_RESULTS = "Back to results"
        const val BACK_TO_TOPICS = "Back to topics"
        const val PENDING = "Keeping your place…"
        const val KEPT = "Your place is kept."
        const val NOT_KEEPABLE = "This search is too long to keep for next time."
        const val TOO_LONG = "That’s longer than help search can look for. Try fewer words."
        const val NO_RESULTS_HINT = "Try fewer or different words, or open a topic:"
        fun noResults(query: String) = "No help matches “$query”."
        fun found(count: Int) = if (count == 1) "1 topic found" else "$count topics found"
        const val ANCHOR_SLACK = 50
        const val NARROWEST_DP = 340f
        const val PHONE_DP = 400f
        const val TWICE = 2f
        const val EDGE_PX = 1f
        const val WAIT_MS = 20_000L
        val ANCHOR_ZERO = ManualAnchor("manual.home", 0)
    }
}
