/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.Recognizer
import com.goldenageretro.hardware.TalkEffect
import com.goldenageretro.hardware.VoiceInput
import com.goldenageretro.persistence.ManualPlace
import com.goldenageretro.persistence.SearchLibraryRead
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Local navigation on the actual shell (IMP-28.08, baseline 537; INV-130, INV-164, INV-165, INV-435): one page
 * (BBS), one Goldenage Settings tile (Artwork, shipped as ScreenScraper) and one Manual topic (Leaving a game), each
 * reached by typed words and by spoken words on the real `FoundationShell`, from a fresh shell each time. Every route
 * must land on exactly that destination, the same landing for every route: the page's tab current, the tile
 * highlighted on the tiles page with no account state read, the topic's article open; and nothing pressed or changed
 * (no Android Home settings, no game chosen, no section or other page opened, the voice switch unchanged, the app
 * still in front).
 *
 * Typed words go into the actual Library search (an explicit "go to", which waits for its row or the keyboard's
 * Search; since baseline 397 the Library lists no incidental pages, settings or help) or the Manual's own search.
 * Spoken words go through each hold's real Y route and its controller's own session check (`TalkHooks`, as
 * `VoiceChoiceWiringTest` does for Voice search), with no microphone or recognizer: the Library's hold, and Voice
 * search's, whose bare words list the places as rows. Voice search's game read is a test-owned empty library, so its
 * title check is decided; the Library's is the device's own. The Manual's place uses this test's own slots. Order
 * between local rows and games is not asserted (Doug's open decision); only reachability and the landing. The global
 * Android Settings phrases (baseline 418) are not used. Proves landings on this shell, not live speech.
 */
@RunWith(AndroidJUnit4::class)
class LocalNavigationShellTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val manual = ManualSearchHarness(ui)
    private val homes = AtomicInteger()
    private val chosen = AtomicInteger()
    private val effects = Collections.synchronizedList(mutableListOf<TalkEffect>())
    @Volatile private var controller: VoiceController? = null
    private val hooks = TalkHooks(permitted = { true }, recognizer = { Recognizer.OnDevice },
        input = { VoiceInput.Available }, effects = { effects += it }, onController = { controller = it })
    private var previousVoiceOn = true
    private var priorTouchMode: Boolean? = null

    /** The ways to a destination; each starts from a fresh shell on the Library. */
    private enum class Route(val title: String) {
        TAB("its own header tab"),
        LIBRARY_TYPED_ROW("\"go to\" typed in Library search, then its row"),
        LIBRARY_TYPED_SEARCH("\"go to\" typed in Library search, then the keyboard's Search"),
        LIBRARY_SPOKEN("\"go to\" said with Library shown"),
        VOICE_SPOKEN("\"go to\" said in Voice search"),
        VOICE_SPOKEN_ROW("its name said in Voice search, then its row"),
        MANUAL_TYPED_ROW("its title typed in the Manual's search, then its row"),
    }

    /** What a landing shows: the current tabs, which page probes are drawn, and the tiles drawn highlighted. */
    private data class Landing(val tabs: Set<String>, val shown: Set<String>, val highlighted: Set<String>)

    @Before fun prepare() {
        previousVoiceOn = VoiceSwitch.on(context)
        VoiceSwitch.set(context, true)
        priorTouchMode = ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode }
    }

    @After fun restore() {
        VoiceSwitch.set(context, previousVoiceOn)
        priorTouchMode?.let { instrumentation.setInTouchMode(it) }
        manual.dispose()
    }

    private fun text(id: Int) = context.getString(id)
    private fun drawn(text: String) =
        ui.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun described(text: String) =
        ui.onAllNodes(hasContentDescription(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun shown(matcher: SemanticsMatcher) = ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    /**
     * The Settings tiles page, whichever category it shows: its category list's button. Since baseline 882 a landing
     * opens the category its tile is in, so one category's tile line no longer says the tiles page is shown (QA-01.08).
     */
    private fun tilesShown() = SettingsCategory882.entries.any {
        shown(hasClickAction() and hasText(context.getString(R.string.look872_dropdown, text(it.label))))
    }

    /** Whether Android reports the on-screen keyboard up for this window, as the shell itself reads it (INV-557). */
    private fun keyboardShown() = ui.runOnUiThread {
        androidx.core.view.ViewCompat.getRootWindowInsets(ui.activity.window.decorView)
            ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true
    }

    /**
     * As a person would, scrolls a list to a row below its visible part first: Voice search's places list is lazy and
     * composes only what is in view, which on the portrait AVD is the line above the rows (INV-492; baseline 560 F1).
     */
    /** Drawn on screen, not merely composed: a lazy list also composes items just outside its visible part. */
    private fun inView(matcher: SemanticsMatcher) = runCatching { ui.onNode(matcher).assertIsDisplayed() }.isSuccess

    private fun awaitRevealed(what: String, matcher: SemanticsMatcher) {
        // Its own loop on the test thread: a scroll action inside waitUntil's condition nests idle syncs and hung.
        val end = android.os.SystemClock.elapsedRealtime() + WAIT_MS
        while (true) {
            if (inView(matcher)) return
            // Each small lazy list a step at a time, by index: bounded single actions. Searching every scrollable for
            // the node (performScrollToNode) hung on a list elsewhere in the shell that never holds it.
            val lists = ui.onAllNodes(hasScrollToNodeAction())
            var refused: Throwable? = null
            lists.fetchSemanticsNodes().forEachIndexed { i, node ->
                val count = node.config.getOrNull(SemanticsProperties.CollectionInfo)?.rowCount ?: return@forEachIndexed
                if (count !in 1..50) return@forEachIndexed
                for (index in 0 until count) {
                    refused = runCatching { lists[i].performScrollToIndex(index) }.exceptionOrNull()
                    if (refused != null) break
                    if (inView(matcher)) return
                }
            }
            if (android.os.SystemClock.elapsedRealtime() > end)
                throw AssertionError("$what within $WAIT_MS ms; showed ${landing()}; texts ${drawnTexts()}; " +
                    "scrollable row counts ${lists.fetchSemanticsNodes().map {
                        it.config.getOrNull(SemanticsProperties.CollectionInfo)?.rowCount }}; last scroll refused: $refused")
            ui.waitForIdle()
            android.os.SystemClock.sleep(250)
        }
    }
    /** The lines [label] is drawn on, read from its laid-out text. */
    private fun lines(label: String): Int {
        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        ui.onAllNodes(hasText(label), useUnmergedTree = true)[0]
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single().lineCount
    }
    private fun tab(label: String) = hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private fun tile(title: String) =
        hasClickAction() and hasText(title) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
    /** One local navigation row: the place's label with its group's name beside it (LocalNavigationResults). */
    private fun row(label: String, group: String) = hasClickAction() and hasText(label) and hasText(group)

    private fun await(what: String, condition: () -> Boolean) {
        val met = try {
            ui.waitUntil(WAIT_MS) { condition() }
            true
        } catch (_: ComposeTimeoutException) { false }
        // What was on screen is read only on a failure: the landing, and every text drawn, so the failure names its cause.
        if (!met) throw AssertionError("$what within $WAIT_MS ms; showed ${landing()}; texts ${drawnTexts()}")
    }

    private fun drawnTexts(): List<String> = ui.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true)
        .fetchSemanticsNodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { t -> t.text } }
        .filter { it.isNotBlank() }.take(MAX_DUMPED)

    private fun selectedTabs(): Set<String> = TABS.filter { label ->
        ui.onAllNodes(tab(label)).fetchSemanticsNodes()
            .any { it.config.getOrNull(SemanticsProperties.Selected) == true }
    }.toSet()

    /** Page probes, by name: each says one page or state is on screen. */
    private fun probes(): Map<String, Boolean> = mapOf(
        "library" to described(LIBRARY_FIELD),
        "bbs off" to drawn(BBS_OFF),
        "bbs on" to drawn(BBS_ON),
        "settings tiles" to tilesShown(),
        "scraper page" to drawn(text(R.string.scraper_details)),
        "manual" to described(MANUAL_FIELD),
        "leaving topic" to drawn(text(R.string.manual_leaving)),
        "keep topic" to drawn(text(R.string.manual_keep)),
    )

    /** The pixel in the middle of [title]'s tile's left edge, inside its outline. */
    private fun edge(title: String): Int {
        val image = ui.onNode(tile(title)).captureToImage().asAndroidBitmap()
        val inset = (theme.metric(MetricRole.OUTLINE) * ui.density.density / 2).toInt()
        return image.getPixel(inset, image.height / 2)
    }

    private fun near(a: Int, b: Int) =
        listOf(16, 8, 0).all { abs((a shr it and 0xFF) - (b shr it and 0xFF)) <= TOLERANCE }

    /**
     * The Settings tiles drawn with the theme's accent outline (the tile local navigation highlights). Only a tile with
     * some of itself on screen can be drawn at all: a composed tile scrolled out of the viewport has no visible area
     * (its clipped bounds are empty) and can never count as highlighted, so a highlight left off screen still fails.
     */
    private fun highlighted(): Set<String> {
        if (!tilesShown()) return emptySet()
        val accent = theme.ink(ColorRole.ACCENT).toArgb()
        return SettingsTileKey.entries.mapNotNull { it.destination }.map { text(it.label) }
            .filter { title ->
                val nodes = ui.onAllNodes(tile(title)).fetchSemanticsNodes()
                nodes.size == 1 && nodes.single().boundsInRoot.let { it.width > 0f && it.height > 0f } &&
                    near(edge(title), accent)
            }.toSet()
    }

    private fun landing(): Landing {
        ui.waitForIdle()
        return Landing(selectedTabs(), probes().filterValues { it }.keys, highlighted())
    }

    /** A fresh shell on the Library in touch mode, with the holds' hooks and this route's own Manual slot. */
    private fun shell(route: Route, destination: String) {
        ui.activityRule.scenario.onActivity { it.setContent { } }
        ui.waitForIdle()
        instrumentation.setInTouchMode(true)
        controller = null
        val slot = ManualSearchHarness.workspace("local-navigation-537.$destination.${route.name}")
        manual.remember(ManualPlace(), slot)
        val keeper = manual.keeper(slot)
        ui.activityRule.scenario.onActivity {
            it.setContent {
                CompositionLocalProvider(LocalManualPlaceKeeper provides keeper) {
                    FoundationShell(theme, voiceHooks = VoiceShellHooks({ null },
                        { SearchLibraryRead.Ready(emptyList()) }, { _, _ -> chosen.incrementAndGet() }, talk = hooks)) {
                        homes.incrementAndGet()
                        false
                    }
                }
            }
        }
        await("prerequisite: the shell's Library search is shown") { described(LIBRARY_FIELD) }
    }

    /** Holds Y through MainActivity's real route, releases it and delivers [words] through the hold's session check. */
    private fun say(words: String) {
        await("prerequisite: the shown hold's controller is reported") {
            controller != null && ui.activity.unhandledY != null
        }
        val held = checkNotNull(controller)
        val before = effects.size
        ui.runOnUiThread { checkNotNull(ui.activity.unhandledY).invoke(true) }
        ui.waitForIdle()
        val session = synchronized(effects) { effects.drop(before) }
            .filterIsInstance<TalkEffect.Start>().single().session
        ui.runOnUiThread { checkNotNull(ui.activity.unhandledY).invoke(false) }
        ui.waitForIdle()
        ui.runOnUiThread { held.deliver(session, words) }
        ui.waitForIdle()
    }

    /** A second of real time with the UI idle between steps. */
    private fun settle() = repeat(SETTLE_STEPS) { Thread.sleep(SETTLE_STEP_MS); ui.waitForIdle() }

    private fun typeInLibrary(words: String) {
        ui.onNode(hasContentDescription(LIBRARY_FIELD)).performClick()
        ui.onNode(hasContentDescription(LIBRARY_FIELD)).performTextInput(words)
        ui.waitForIdle()
    }

    private fun openVoiceSearch() {
        ui.onNode(tab(SETTINGS)).performClick()
        // Arrange and Voice search are Device tiles; Settings opens on one category since baseline 882 (QA-01.08).
        selectSettingsCategory(ui, SettingsCategory882.DEVICE)
        await("prerequisite: the Settings tiles are shown") { drawn(TILES_LINE) }
        controller = null
        ui.onNode(tile(VOICE_SEARCH)).performClick()
        await("prerequisite: Voice search's own hold is reported") {
            controller != null && ui.activity.unhandledY != null
        }
    }

    /**
     * Takes [route] to [label] (found under [group]) and returns where it landed, once [arrived] and settled; the
     * landing must hold still for a second with nothing pressed or changed.
     */
    private fun reach(route: Route, label: String, group: String, arrived: () -> Boolean): Landing {
        shell(route, label)
        when (route) {
            Route.TAB -> ui.onNode(tab(label)).performClick()
            Route.LIBRARY_TYPED_ROW, Route.LIBRARY_TYPED_SEARCH -> {
                typeInLibrary("go to $label")
                await("${route.title}: its row is offered") { shown(row(label, group)) }
                // A typed "go to" waits for the user: still the Library, the row and how to go there offered.
                assertEquals("${route.title}: typing alone opens nothing", setOf(LIBRARY), selectedTabs())
                assertTrue("${route.title}: the typed go-to line names it",
                    drawn(context.getString(R.string.nav_go_to_typed, label)))
                if (route == Route.LIBRARY_TYPED_ROW) ui.onNode(row(label, group)).performScrollTo().performClick()
                else ui.onNode(hasContentDescription(LIBRARY_FIELD)).performImeAction()
            }
            Route.LIBRARY_SPOKEN -> {
                // The Library's own first reads finish first: words heard before its title check can be decided are,
                // by design, never a go-to by themselves (baseline 248 C1), which is not what this route measures.
                await("prerequisite: the Library has finished loading") { !drawn(text(R.string.browser_loading)) }
                settle()
                say("go to $label")
            }
            Route.VOICE_SPOKEN -> {
                openVoiceSearch()
                say("go to $label")
            }
            Route.VOICE_SPOKEN_ROW -> {
                openVoiceSearch()
                say(label)
                awaitRevealed("${route.title}: its row is offered", row(label, group))
                // Bare words only list it: Voice search is still shown and nothing has opened.
                assertEquals("${route.title}: saying its name alone opens nothing", setOf(SETTINGS), selectedTabs())
                assertFalse("${route.title}: still Voice search, not the tiles", tilesShown())
                // INV-495: no control's label breaks inside a word, as Hold to talk and Voice on did side by side at 411 dp.
                for (control in listOf(text(R.string.voice_hold), text(R.string.voice_switch_on)))
                    assertEquals("${route.title}: \"$control\" on one line", 1, lines(control))
                ui.onNode(row(label, group)).assertIsDisplayed().performClick()
            }
            Route.MANUAL_TYPED_ROW -> {
                ui.onNode(tab(MANUAL)).performClick()
                await("prerequisite: the Manual's search is shown") { described(MANUAL_FIELD) }
                manual.type(label)
                manual.open(label)
            }
        }
        await("${route.title}: arrives") { arrived() }
        // INV-845: the landing ends the typing that found it; the keyboard is not left up over the page landed on.
        if (route == Route.LIBRARY_TYPED_ROW || route == Route.LIBRARY_TYPED_SEARCH)
            await("${route.title}: the keyboard is put away") { !keyboardShown() }
        val first = landing()
        settle()
        assertEquals("${route.title}: the landing holds still", first, landing())
        assertEquals("${route.title}: Android Home settings never opened", 0, homes.get())
        assertEquals("${route.title}: no game was chosen", 0, chosen.get())
        assertTrue("${route.title}: the voice switch is unchanged", VoiceSwitch.on(context))
        assertEquals("${route.title}: the app is still in front", Lifecycle.State.RESUMED,
            ui.runOnUiThread { ui.activity.lifecycle.currentState })
        return first
    }

    /** Every route's landing, by route; each must equal [expected] and so each other. */
    private fun assertSameLanding(expected: Landing, landings: Map<Route, Landing>) {
        for ((route, landed) in landings) assertEquals("${route.title} lands exactly as expected", expected, landed)
        assertEquals("typed and spoken land the same", 1, landings.values.toSet().size)
    }

    @Test fun aPageTypedOrSpokenLandsOnTheSamePage() {
        assertEquals("prerequisite: the BBS page's shipped label", BBS, text(R.string.bbs_tab))
        assertEquals("prerequisite: the Pages group's shipped name", PAGES, text(R.string.nav_group_pages))
        val arrived = { selectedTabs() == setOf(BBS) && (drawn(BBS_OFF) || drawn(BBS_ON)) }
        // The control: the page as its own tab opens it, with the board's state as this device has it.
        val byTab = reach(Route.TAB, BBS, PAGES, arrived)
        assertEquals("the BBS tab alone is current", setOf(BBS), byTab.tabs)
        assertEquals("the BBS page, with exactly one board state", 1, byTab.shown.count { it.startsWith("bbs ") })
        assertEquals("only the BBS page is shown", byTab.shown, byTab.shown.filter { it.startsWith("bbs ") }.toSet())
        assertEquals("no tile is highlighted", emptySet<String>(), byTab.highlighted)
        assertSameLanding(byTab, SEARCH_ROUTES.associateWith { reach(it, BBS, PAGES, arrived) })
    }

    @Test fun aHighlightOnlySettingTypedOrSpokenLandsOnItsHighlightedTile() {
        assertEquals("prerequisite: Artwork's shipped label", SCREENSCRAPER, text(R.string.scraper_title))
        assertEquals("prerequisite: its tile's shipped line", SCREENSCRAPER_LINE, text(R.string.scraper_tile_line))
        assertEquals("prerequisite: the Settings group's shipped name", SETTINGS, text(R.string.nav_group_settings))
        assertTrue("prerequisite: finding Artwork only highlights its tile", SettingsTileKey.SCRAPER.highlightOnly)
        val arrived = { selectedTabs() == setOf(SETTINGS) && tilesShown() }
        val expected = Landing(setOf(SETTINGS), setOf("settings tiles"), setOf(SCREENSCRAPER))
        assertSameLanding(expected, SEARCH_ROUTES.associateWith { route ->
            reach(route, SCREENSCRAPER, SETTINGS, arrived).also {
                // Nothing pressed: no account state read or shown on the found tile, and its page never opened.
                val texts = ui.onNode(tile(SCREENSCRAPER)).fetchSemanticsNode().config
                    .getOrNull(SemanticsProperties.Text)?.map { text -> text.text }
                // The static download glyph precedes the title except in the large-text layout.
                val expectedText = buildList {
                    if (ui.density.fontScale < 1.5f) add("↓")
                    add(SCREENSCRAPER)
                    add(SCREENSCRAPER_LINE)
                }
                assertEquals("${route.title}: the tile reads no account state", expectedText, texts)
            }
        })
    }

    @Test fun aManualTopicTypedOrSpokenOpensTheSameTopic() {
        assertEquals("prerequisite: the topic's shipped title", LEAVING, text(R.string.manual_leaving_title))
        assertEquals("prerequisite: the Help group's shipped name", HELP, text(R.string.nav_group_help))
        val body = text(R.string.manual_leaving)
        val other = text(R.string.manual_keep)
        val arrived = { selectedTabs() == setOf(MANUAL) && drawn(body) && !drawn(other) }
        // The article alone: its words shown, another topic's not (the reading page shows every topic).
        val expected = Landing(setOf(MANUAL), setOf("manual", "leaving topic"), emptySet())
        assertSameLanding(expected, listOf(Route.MANUAL_TYPED_ROW, Route.VOICE_SPOKEN_ROW)
            .associateWith { reach(it, LEAVING, HELP, arrived) })
    }

    private companion object {
        const val LIBRARY = "Library"
        const val BBS = "BBS"
        const val MANUAL = "Manual"
        const val SETTINGS = "Settings"
        val TABS = listOf(BBS, LIBRARY, "Apps", MANUAL, SETTINGS)
        /** Every route a page or setting is found by: typed and spoken, in Library search and Voice search. */
        val SEARCH_ROUTES = listOf(Route.LIBRARY_TYPED_ROW, Route.LIBRARY_TYPED_SEARCH, Route.LIBRARY_SPOKEN,
            Route.VOICE_SPOKEN, Route.VOICE_SPOKEN_ROW)
        const val PAGES = "Pages"
        const val HELP = "Help"
        const val LIBRARY_FIELD = "search"
        const val MANUAL_FIELD = "Search the Manual"
        const val BBS_OFF = "BBS: OFF"
        const val BBS_ON = "BBS: ON"
        const val TILES_LINE = "Which screen shows games and which shows your library"
        const val VOICE_SEARCH = "Voice search"
        const val SCREENSCRAPER = "ScreenScraper"
        const val SCREENSCRAPER_LINE = "Game art and details from your ScreenScraper account"
        const val LEAVING = "Leaving a game"
        const val WAIT_MS = 20_000L
        /** Texts a failure message names at most, so a long screen cannot bury the cause. */
        const val MAX_DUMPED = 40
        const val SETTLE_STEPS = 5
        const val SETTLE_STEP_MS = 200L
        /** Per colour channel: the outline's middle is solid, so only rounding differs. */
        const val TOLERANCE = 6
    }
}
