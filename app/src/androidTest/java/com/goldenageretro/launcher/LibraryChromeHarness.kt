/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.controls.AndroidControllerProbe
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import java.text.NumberFormat
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * The Library's search, platform and footer chrome on the actual shell (baseline 176): `FoundationShell` with the
 * shipped bundled theme and its real `LibraryBrowser`, over whatever library the device's store holds; counts are read
 * from the store itself. Two shell callbacks are counted, never carried out (Android Home settings, and each departure
 * from Library). Text is measured through each label's own laid-out lines (glyph extents against the label node's
 * actual width, ellipsis, height) and each control's whole node against the screen, never an allocated paragraph
 * width or partial visibility. Where a short page holds the chrome in scrolling viewports (baseline 176 C2), each
 * label or control is first revealed into its own viewport by that viewport's scroll, then must lie wholly inside
 * it; a node that is only partly in view is never counted whole. Expected words are written out here, not read from
 * the app's resources.
 */
internal class LibraryChromeHarness(
    private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
) {
    init {
        // Constructed with its test, before the rule launches the activity: the launch's whole focus history is known.
        FrontWindow.watch()
    }

    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    val homes = AtomicInteger()
    val departures = AtomicInteger()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    private val numbers = NumberFormat.getIntegerInstance()
    private var priorTouchMode: Boolean? = null
    private val keyboardLayout = LibraryKeyboardLayout(ui)
    @Volatile private var revealedOn: LibraryKeyboardLayout.Reading? = null

    /** The geometry and text-size profiles cases are planned for. */
    enum class Profile { P360, W960, F2_360, F2_320 }

    /** The shell on its Library page, in [profile], with the search's hint and the store's count on screen. */
    fun show(profile: Profile, scanFixture: Boolean = false) {
        val folders = if (scanFixture) LibraryFolderSelection.open(context) else null
        val scans = if (scanFixture) ScanSession.controller(context) else null
        ui.activityRule.scenario.onActivity {
            it.setContent {
                FoundationShell(theme, folders = folders, scans = scans,
                    onLibraryExit = { departures.incrementAndGet() }) {
                    homes.incrementAndGet()
                    false
                }
            }
        }
        await("the shell's Library search is shown") { drawn(SEARCH) }
        assertProfile(profile)
        val total = total()
        await("the footer counts the store's $total games") { footerCountNode(total) != null }
    }

    private fun assertProfile(profile: Profile) {
        var density = 1f
        var scale = 1f
        ui.activityRule.scenario.onActivity {
            density = it.resources.displayMetrics.density
            scale = it.resources.configuration.fontScale
        }
        val width = rootWidthPx() / density
        val met = when (profile) {
            Profile.P360 -> width in NARROWEST_DP..COMPACT_DP && scale < LARGE
            Profile.W960 -> width >= WIDE_DP && scale < LARGE
            Profile.F2_360 -> width in NARROWEST_DP..PHONE_DP && scale >= TWICE
            Profile.F2_320 -> width < NARROWEST_DP && scale >= TWICE
        }
        assertTrue("prerequisite: profile $profile; measured $width dp, font $scale", met)
    }

    /** A prerequisite the case needs before it can test anything; its failure is never the case's result. */
    fun await(what: String, millis: Long = WAIT_MS, condition: () -> Boolean) =
        assertTrue("prerequisite: $what within $millis ms", within(millis, condition))

    /** A behaviour under test that Android delivers asynchronously (a dialog's window), given a bounded time. */
    fun expect(what: String, condition: () -> Boolean) =
        assertTrue("$what within $WAIT_MS ms", within(WAIT_MS, condition))

    private fun within(millis: Long, condition: () -> Boolean) = try {
        ui.waitUntil(millis) { condition() }
        true
    } catch (_: ComposeTimeoutException) { false }

    /** The library's whole count, as the store reads it: the number the sidebar and the pull-down give for All. */
    fun total(): Long = runBlocking { LibraryShelf.open(context).platforms().first }

    /**
     * Hides one shown game through the Library's own Hide (decision 21, October 13: Hidden is offered only while a game
     * is hidden), returning its id so [unhide] can show it again; a test with no shown game fails its prerequisite.
     */
    fun hideOne(): java.util.UUID = runBlocking {
        val game = LibraryShelf.every(context, com.goldenageretro.persistence.LibraryBrowseScope.LIBRARY_VISIBLE, null)
            .firstOrNull()
        assertTrue("prerequisite: the library shows a game to hide", game != null)
        assertEquals("prerequisite: the game is hidden", com.goldenageretro.persistence.ShelfWrite.Saved,
            LibraryShelf.open(context).hide(game!!, true))
        game.gameId
    }

    /** Shows [gameId] again through the same command, as the person would from Hidden. */
    fun unhide(gameId: java.util.UUID) = runBlocking {
        val game = LibraryShelf.every(context, com.goldenageretro.persistence.LibraryBrowseScope.LOCAL_HIDDEN, null)
            .firstOrNull { it.gameId == gameId } ?: return@runBlocking
        LibraryShelf.open(context).hide(game, false)
    }

    /** What the store holds that a passive moment must not change: the whole count, favorites and hidden games. */
    fun storeState(): Triple<Long, Long, Long> = runBlocking {
        val shelf = LibraryShelf.open(context)
        Triple(shelf.platforms().first, shelf.favorites(), shelf.hidden())
    }

    fun drawn(text: String) = ui.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun rootWidthPx() = ui.onMainRoot().fetchSemanticsNode().size.width
    private fun rootHeightPx() = ui.onMainRoot().fetchSemanticsNode().size.height
    private fun px(dp: Float) = dp * ui.density.density

    /** The one label node showing exactly [text]. */
    fun label(text: String): SemanticsNode {
        val nodes = ui.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals("one label reads '$text'", 1, nodes.size)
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

    /**
     * [node]'s text is read whole: revealed into its viewport, every glyph line within its node's actual width,
     * nothing ellipsized or cut, and the whole node in view.
     */
    fun assertWhole(node: SemanticsNode, text: String): TextLayoutResult {
        val shown = reveal(node)
        val laid = layout(shown)
        assertEquals("the label is exactly '$text'", text, laid.layoutInput.text.text)
        val cut = laid.didOverflowHeight || (0 until laid.lineCount).any {
            laid.isLineEllipsized(it) || laid.getLineLeft(it) < -EDGE_PX ||
                laid.getLineRight(it) > shown.size.width + EDGE_PX
        }
        assertFalse("'$text' is not cut off", cut)
        assertInView(shown, "'$text'")
        return laid
    }

    /** The one label reading [text], read whole (see above); returns it as it now lies, after any reveal. */
    fun assertWhole(text: String): SemanticsNode {
        assertWhole(label(text), text)
        return label(text)
    }

    /** [node] is revealed into its own viewport, then lies wholly in that viewport and on the screen. */
    fun assertRevealed(node: SemanticsNode, what: String) = assertInView(reveal(node), what)

    private fun assertInView(node: SemanticsNode, what: String) {
        // 189 C1: the original assertions run first and unchanged; a layout change since the reveal is evidence on
        // their failure, and after their pass it is a named prerequisite failure, never a pass or acceptance.
        val changed = layoutChange(what)
        try {
            val at = node.positionInRoot
            assertTrue("$what lies wholly on screen",
                at.x >= -EDGE_PX && at.y >= -EDGE_PX && at.x + node.size.width <= rootWidthPx() + EDGE_PX &&
                    at.y + node.size.height <= rootHeightPx() + EDGE_PX)
            viewportOf(node)?.let {
                val whole = inside(node, it)
                if (!whole) ImeFailureProbe.target(node, it)
                assertTrue("$what lies wholly inside its scrolling viewport", whole)
            }
        } catch (failure: AssertionError) {
            changed?.let { failure.addSuppressed(AssertionError(it)) }
            throw failure
        }
        changed?.let { throw AssertionError(it) }
    }

    /** The nearest scrolling viewport holding [node], or null when it is not in one. */
    fun viewportOf(node: SemanticsNode): SemanticsNode? {
        var parent = node.parent
        while (parent != null && parent.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) == null) {
            parent = parent.parent
        }
        return parent
    }

    fun inside(node: SemanticsNode, viewport: SemanticsNode) =
        top(node) >= top(viewport) - EDGE_PX && bottom(node) <= bottom(viewport) + EDGE_PX

    /**
     * The layout once it is stable under the keyboard (baselines 189 and 189 C1; [LibraryKeyboardLayout]): a consistent
     * reading that held unchanged across at least its QUIET counted frames. Stable, never claimed final: Android's
     * insets may themselves be intermediate, and a keyboard pausing mid-motion that long would pass. A prerequisite
     * within the harness's own bound, naming the last reading and the reading it held since.
     */
    fun awaitLayoutSettled(moment: String): LibraryKeyboardLayout.Reading {
        keyboardLayout.install()
        var last = keyboardLayout.read()
        var since = last
        val stable = within(WAIT_MS) {
            last = keyboardLayout.read()
            if (!last.sameLayout(since) || !since.settled) since = last
            last.settled && last.frame - since.frame >= LibraryKeyboardLayout.QUIET
        }
        assertTrue("prerequisite: the layout is stable under the keyboard $moment within $WAIT_MS ms (last $last; " +
            "held since $since)", stable)
        return last
    }

    /** What changed the layout since the last [reveal] settled, named; null when it is still that layout. */
    private fun layoutChange(what: String): String? {
        val settled = revealedOn ?: return null
        val now = keyboardLayout.read()
        return if (now.sameLayout(settled)) null else "prerequisite: the keyboard did not change the layout between " +
            "the reveal and its measurement of $what ($settled to $now)"
    }

    /**
     * The layout is still the one the last [reveal] settled on (baseline 189): a change is named, as a prerequisite
     * failure, never as a measurement and never as acceptance.
     */
    fun assertSameLayout(what: String) {
        layoutChange(what)?.let { throw AssertionError(it) }
    }

    /** [node] read afresh, after its viewport's own semantics scroll has brought it wholly into view if it was not. */
    fun reveal(node: SemanticsNode): SemanticsNode {
        // 189: only a layout stable under the keyboard is revealed, and that same one is measured after.
        revealedOn = awaitLayoutSettled("before revealing")
        val viewport = viewportOf(node)
        if (viewport == null || inside(node, viewport)) return node
        ui.onNode(byId(node.id), useUnmergedTree = true).performScrollTo()
        ui.waitForIdle()
        return ui.onNode(byId(node.id), useUnmergedTree = true).fetchSemanticsNode()
    }

    fun byId(id: Int) = SemanticsMatcher("semantics node $id") { it.id == id }

    /** How far [viewport] is scrolled and how far it can scroll, in pixels. */
    fun scroll(viewport: SemanticsNode): Pair<Float, Float> {
        val range = viewport.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        assertTrue("prerequisite: a scrolling viewport", range != null)
        return checkNotNull(range).value() to range.maxValue()
    }

    /** The top chrome's viewport (around the search) and the footer's (around its count), read now. */
    fun topViewport(): SemanticsNode = checkNotNull(viewportOf(field())) { "the search is in no viewport" }
    fun footerViewport(): SemanticsNode =
        checkNotNull(footerCountNode(total())?.let(::viewportOf)) { "the footer count is in no viewport" }

    /**
     * A real touch swipe inside [viewport], [up] or down, starting [EDGE_DP] from its left edge: inside the search
     * band's padding and on the footer's plain text, so it presses no control.
     */
    fun swipe(viewport: SemanticsNode, up: Boolean) {
        ui.onNode(byId(viewport.id), useUnmergedTree = true).performTouchInput {
            val x = px(EDGE_DP)
            val low = height - px(EDGE_DP)
            val high = px(EDGE_DP)
            this.swipe(Offset(x, if (up) low else high), Offset(x, if (up) high else low), SWIPE_MS)
        }
        ui.waitForIdle()
    }

    /**
     * Sends one real Android key, as a controller's D-pad does. It goes to whichever window holds focus, so no front
     * is required here: a window the activity opened (a pull-down's) rightly owns the keys while it is open.
     */
    fun key(code: Int) {
        instrumentation.sendKeyDownUpSync(code)
        instrumentation.waitForIdleSync()
        ui.waitForIdle()
    }

    fun top(node: SemanticsNode) = node.positionInRoot.y
    fun bottom(node: SemanticsNode) = node.positionInRoot.y + node.size.height
    fun left(node: SemanticsNode) = node.positionInRoot.x
    fun right(node: SemanticsNode) = node.positionInRoot.x + node.size.width
    fun middle(node: SemanticsNode) = node.positionInRoot.y + node.size.height / 2f

    /** The search's text field, by its own name. */
    fun field(): SemanticsNode = ui.onNode(hasContentDescription(FIELD), useUnmergedTree = true).fetchSemanticsNode()

    fun lettersButton(): SemanticsNode = ui.onNode(button(LETTERS_NAME)).fetchSemanticsNode()
    fun talkButton(): SemanticsNode = ui.onNode(button(HOLD_NAME)).fetchSemanticsNode()
    fun clearButton(): SemanticsNode = ui.onNode(hasText(CLEAR) and hasClickAction()).fetchSemanticsNode()
    fun platformButton(): SemanticsNode = ui.onNode(dropdown).fetchSemanticsNode()
    fun dropdowns(): Int = ui.onAllNodes(dropdown).fetchSemanticsNodes().size
    fun lettersShown(): Boolean =
        ui.onAllNodes(hasContentDescription(BACK_TO_SEARCH)).fetchSemanticsNodes().isNotEmpty()

    private fun button(name: String) = hasContentDescription(name) and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
    private val dropdown = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList)

    /** The search field's focusable box (INV-307), the one that takes focus without typing: the innermost holder. */
    fun fieldBox(): SemanticsNode {
        val box = ui.onAllNodes(hasAnyDescendant(hasContentDescription(FIELD)) and
            SemanticsMatcher.keyIsDefined(SemanticsActions.RequestFocus)).fetchSemanticsNodes()
            .minByOrNull { it.size.width.toLong() * it.size.height }
        assertTrue("prerequisite: the search has a focusable box", box != null)
        return checkNotNull(box)
    }

    /** The whole pull-down label for [total] games, as the narrow layout writes it. */
    fun platformCount(total: Long) = (if (total == 1L) "1 game" else "${numbers.format(total)} games") + CHANGE

    /**
     * The footer's count of [total]: "n of total shown", n being the cards loaded so far, at least one of a library
     * that has games and never more than the total.
     */
    fun footerCountNode(total: Long): SemanticsNode? {
        val ending = " of " + numbers.format(total) + " shown"
        return ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
            .fetchSemanticsNodes().firstOrNull { node ->
                val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }.orEmpty()
                val shown = text.takeIf { it.endsWith(ending) }?.removeSuffix(ending)
                    ?.let { runCatching { numbers.parse(it)?.toLong() }.getOrNull() }
                shown != null && shown <= total && (total == 0L || shown > 0L)
            }
    }

    /**
     * The page's result count as it reads now, in either of its two forms: "n of total shown" while browsing, or
     * "n games found" ("1 game found") for typed words. Since owner 399 (2842c3c6) it is all a narrow page's footer
     * holds, and a wide page shows it beneath the platform list. Null while neither shows (a search still being read
     * shows no count).
     */
    fun resultCountNode(): SemanticsNode? = footerCountNode(total())
        ?: ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
            .fetchSemanticsNodes().firstOrNull { node ->
                val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }.orEmpty()
                val found = FOUND.firstNotNullOfOrNull { ending -> text.takeIf { it.endsWith(ending) }?.removeSuffix(ending) }
                found != null && runCatching { numbers.parse(found)?.toLong() }.getOrNull()?.let { it >= 0L } == true
            }

    /**
     * Owner 399's footer (baseline 399; 2842c3c6): the normal Library shows none of the removed footer's controller
     * hints, touch hint, Select or Favorite jobs; Select moved into a game's options and Favorite jobs to the Favorites
     * row.
     */
    fun assertNoRemovedFooter() {
        for (removed in listOf(HINTS_TOUCH, HINTS, KEYS, SELECT, FAVORITE_JOBS)) {
            assertFalse("'$removed' is gone from the normal Library (owner 399)", drawn(removed))
        }
    }

    /** The footer's count is the store's, whole and on screen; returns its node. */
    fun assertFooterCount(): SemanticsNode {
        val total = total()
        val node = footerCountNode(total)
        assertTrue("the footer counts the store's $total games", node != null)
        val text = checkNotNull(node).config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }.orEmpty()
        assertWhole(node, text)
        return node
    }

    val expectedVoiceLabel: String
        get() = if (AndroidControllerProbe.detectRealControllers().any { it.hasFaceButtons }) HOLD_Y else HOLD_NAME

    /** The search's hint, A–Z and device-specific voice labels and their controls, all whole and on screen. */
    fun assertSearchWhole() {
        assertWhole(SEARCH)
        assertWhole(LETTERS)
        assertWhole(expectedVoiceLabel)
        assertRevealed(lettersButton(), "the A–Z control")
        assertRevealed(talkButton(), "the Hold Y control")
    }

    /** The pull-down's name and count labels whole, and the whole button on screen. */
    fun assertPlatformWhole(): Pair<SemanticsNode, SemanticsNode> {
        val name = assertWhole(ALL_NAME)
        val count = assertWhole(platformCount(total()))
        assertRevealed(platformButton(), "the platform pull-down")
        return name to count
    }

    /** Search's actions share the field's one band: beside the hint, centred on it, A–Z held to the band. */
    fun assertSearchOneBand() {
        val hint = label(SEARCH)
        val letters = lettersButton()
        val talk = talkButton()
        assertTrue("A–Z follows the hint on its band", left(letters) >= right(hint) - EDGE_PX)
        assertTrue("Hold Y follows A–Z on its band", left(talk) >= right(letters) - EDGE_PX)
        assertEquals("A–Z is centred on the field's band", middle(field()), middle(letters), CENTRE_PX)
        assertEquals("Hold Y is centred on the field's band", middle(field()), middle(talk), CENTRE_PX)
        assertEquals("A–Z is held to the band's 38 dp, as before", px(SEARCH_DP), letters.size.height.toFloat(),
            EDGE_PX)
    }

    /** Search's actions are below the whole field, and A–Z keeps the theme's full touch height. */
    fun assertSearchStacked() {
        val hint = label(SEARCH)
        val letters = lettersButton()
        assertTrue("A–Z is below the hint", top(letters) >= bottom(hint) - EDGE_PX)
        assertTrue("Hold Y is below the hint", top(talkButton()) >= bottom(hint) - EDGE_PX)
        assertTrue("A–Z keeps the theme's touch height",
            letters.size.height >= px(theme.metric(MetricRole.ACTION)) - EDGE_PX)
    }

    /**
     * Whether the search's hint, A–Z and Hold Y fit one band by their own measured widths: the hint's laid-out line,
     * each control's node, the 10 dp gaps, against the band's inner width (the field's width when stacked, from the
     * field's start to Hold Y's end when sharing).
     */
    fun searchFitsOneBand(): Boolean {
        val hint = layout(label(SEARCH))
        val want = hint.getLineRight(0) - hint.getLineLeft(0)
        val letters = lettersButton()
        val talk = talkButton()
        val inner = maxOf(field().size.width.toFloat(), right(talk) - left(field()))
        val beside = want + px(SEARCH_GAP_DP) * 2 + letters.size.width + talk.size.width
        return hint.lineCount == 1 && beside <= inner + EDGE_PX
    }

    /** Whether the pull-down's name and count fit one band by their own measured widths and the 8 dp gap. */
    fun platformFitsOneBand(): Boolean {
        val name = layout(label(ALL_NAME))
        val count = layout(label(platformCount(total())))
        val button = platformButton()
        val inner = button.size.width - px(PLATFORM_PADDING_DP) * 2
        return name.lineCount == 1 && count.lineCount == 1 &&
            name.getLineRight(0) + px(PLATFORM_GAP_DP) + count.getLineRight(0) <= inner + EDGE_PX
    }

    fun assertPlatformOneBand() {
        val name = label(ALL_NAME)
        val count = label(platformCount(total()))
        assertTrue("the count follows the name on its band", left(count) >= right(name) - EDGE_PX)
        assertEquals("the count is centred on the name's band", middle(name), middle(count), CENTRE_PX)
        assertTrue("the button keeps at least its 40 dp", platformButton().size.height >= px(NARROW_ROW_DP) - EDGE_PX)
    }

    fun assertPlatformStacked() {
        val name = label(ALL_NAME)
        val count = label(platformCount(total()))
        assertTrue("the count is below the name", top(count) >= bottom(name) - EDGE_PX)
        val button = platformButton()
        assertTrue("the name is inside the button", top(name) >= top(button) - EDGE_PX)
        assertTrue("the count is inside the button", bottom(count) <= bottom(button) + EDGE_PX)
    }

    /**
     * One real finger touch on the search field through Android's own input pipeline (baseline 187): its down
     * enters the window's touch mode at the window's own input stage before the field receives it, as for a
     * person. Compose's semantic click reaches the Compose view directly and never does.
     */
    fun touchField() = LibraryTouchMode(ui).touch(field(), "the search field")

    /** Types as a person does: a touch on the field asks for the keyboard (INV-307), then the words go in. */
    fun typeWords(words: String) {
        // 189: the layout probe is in place before the touch can ask for the keyboard, so its animation is heard whole.
        keyboardLayout.install()
        // One real touch (baseline 187), never the semantic click: the old Compose path stays in D01/D02.
        touchField()
        await("a touch focuses the field for typing") {
            field().config.getOrNull(SemanticsProperties.Focused) == true
        }
        ui.onNode(hasContentDescription(FIELD)).performTextInput(words)
        ui.waitForIdle()
    }

    /** The field's typed words, and their laid-out line count (the field stays one scrolling line). */
    fun typed(): Pair<String, Int> {
        val node = field()
        val text = node.config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()
        return text to layout(node).lineCount
    }

    fun press(node: () -> SemanticsNode, what: String) {
        val target = node()
        ui.onNode(SemanticsMatcher("$what (node ${target.id})") { it.id == target.id }).performClick()
        ui.waitForIdle()
    }

    fun pressLetters() = press(::lettersButton, "A–Z")
    fun pressClear() = press(::clearButton, "Clear")
    fun pressPlatform() = press(::platformButton, "the platform pull-down")

    private fun windowFocused(): Boolean = ui.runOnUiThread { ui.activity.hasWindowFocus() }
    private fun inTouchMode(): Boolean = ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode }

    /**
     * Takes the window out of touch mode (the baseline 173 route): with the activity in front ([FrontWindow], baseline
     * 555), leave touch mode and send one real Android D-pad key, so the search's box can take keyboard focus.
     * [restoreTouchMode] puts it back.
     */
    fun keyboardMode() {
        FrontWindow.require(ui.activity, "leaving touch mode")
        priorTouchMode = inTouchMode()
        instrumentation.setInTouchMode(false)
        instrumentation.waitForIdleSync()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        instrumentation.waitForIdleSync()
        ui.waitForIdle()
        assertFalse("prerequisite: the window has left touch mode", inTouchMode())
    }

    fun restoreTouchMode() = priorTouchMode?.let {
        instrumentation.setInTouchMode(it)
        instrumentation.waitForIdleSync()
    }

    private var focusedBox: SemanticsMatcher? = null

    /** Gives the search's box keyboard focus, as the D-pad does; [assertSearchBoxFocused] proves it took it. */
    fun focusSearchBox() {
        val box = fieldBox().id
        val holder = SemanticsMatcher("the search's box (node $box)") { it.id == box }
        focusedBox = holder
        ui.onNode(holder).performSemanticsAction(SemanticsActions.RequestFocus)
        ui.waitForIdle()
    }

    fun assertSearchBoxFocused() {
        val holder = checkNotNull(focusedBox) { "focusSearchBox first" }
        val focused = ui.onAllNodes(holder).fetchSemanticsNodes().singleOrNull()
            ?.config?.getOrNull(SemanticsProperties.Focused)
        assertTrue("prerequisite: the search's box has keyboard focus", focused == true)
        assertTrue("prerequisite: the activity's window still has focus", windowFocused())
    }

    /** Whether Android shows the on-screen keyboard over the window now. */
    fun keyboardUp(): Boolean = ui.runOnUiThread {
        ViewCompat.getRootWindowInsets(ui.activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
    }

    fun resumed(): Boolean {
        var state: Lifecycle.State? = null
        ui.activityRule.scenario.onActivity { state = it.lifecycle.currentState }
        return state == Lifecycle.State.RESUMED
    }

    /** Nothing left the Library or reached Android Home settings, and the activity is still in front. */
    fun assertNothingDispatched(moment: String) {
        assertEquals("nothing left Library $moment", 0, departures.get())
        assertEquals("no Home settings $moment", 0, homes.get())
        assertTrue("the activity is still in front $moment", resumed() && windowFocused())
    }

    companion object {
        const val SEARCH = "Search your games…"
        const val FIELD = "search"
        const val LETTERS = "A–Z"
        const val LETTERS_NAME = "Letters"
        const val HOLD_Y = "Hold Y to talk"
        const val HOLD_NAME = "Hold to talk"
        const val CLEAR = "Clear"
        const val ALL_NAME = "▾  All platforms"
        const val ALL = "All platforms"
        const val CHANGE = " · change platform"
        const val PLATFORMS = "Platforms"
        const val FAVORITES = "★ Favorites"
        const val BACK_TO_SEARCH = "Back to search"
        // The removed footer's labels (owner 399; 2842c3c6), kept only to prove they are gone.
        const val HINTS_TOUCH = "Swipe for more · tap to open"
        const val HINTS = "D-pad move · L1/R1 jump letters"
        const val KEYS = "A Open · Y Talk"
        const val SELECT = "☐ Select"
        const val FAVORITE_JOBS = "Favorite jobs"
        /** The two endings of a typed search's count, written out ("1 game found", "12 games found"). */
        val FOUND = listOf(" games found", " game found")
        const val SEARCH_DP = 38f
        const val NARROW_ROW_DP = 40f
        const val SEARCH_GAP_DP = 10f
        const val PLATFORM_GAP_DP = 8f
        const val PLATFORM_PADDING_DP = 12f
        const val NARROWEST_DP = 340f
        const val PHONE_DP = 400f
        const val COMPACT_DP = 600f
        const val WIDE_DP = 700f
        const val LARGE = 1.5f
        const val TWICE = 2f
        const val EDGE_PX = 1f
        const val CENTRE_PX = 2f
        const val WAIT_MS = 20_000L
        const val EDGE_DP = 7f
        const val SWIPE_MS = 300L
    }
}
