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
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.Recognizer
import com.goldenageretro.hardware.TalkEffect
import com.goldenageretro.hardware.VoiceInput
import com.goldenageretro.persistence.SearchGame
import com.goldenageretro.persistence.SearchLibraryRead
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.io.FileOutputStream
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): IA-11, IA-23.
/**
 * Truthful genre search (IMP-28.07, baseline 118; INV-152/164/166/332): Voice search invites only searches the library
 * can answer, says when games have no genre details instead of a bare "No games match", counts them exactly over the
 * shared search's scope, and offers Look up details, which only opens Settings. Synthetic libraries and fixture holds;
 * no recognizer, provider request, scrape or real journal. These prove what is shown and where Help goes, not device
 * layout or a live metadata lookup.
 */
@RunWith(AndroidJUnit4::class)
class VoiceGenreTruthTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val now = AtomicLong(1_000)
    private val effects = Collections.synchronizedList(mutableListOf<TalkEffect>())
    private val chosen = Collections.synchronizedList(mutableListOf<String>())
    private val lookups = AtomicInteger()
    @Volatile private var controller: VoiceController? = null
    @Volatile private var read: SearchLibraryRead = SearchLibraryRead.Ready(emptyList())
    @Volatile private var gating = false
    private val pending = Collections.synchronizedList(mutableListOf<CompletableDeferred<Unit>>())
    private val shown = mutableStateOf(true)

    private fun game(title: String, platform: String = "super-nintendo", genres: Set<String> = emptySet(), hidden: Boolean = false) =
        SearchGame(UUID.randomUUID().toString(), title, platform, genres, hidden)
    // Fictional titles; none says "racing" so that no title can be taken for the genre.
    private val noGenres = listOf(game("Cloud Harbor Dash"), game("Sunset Karts"), game("Deep Orbit", "playstation"))

    private fun text(id: Int) = context.getString(id)
    private fun present(text: String) = ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    private fun anywhere(text: String) = ui.onAllNodesWithText(text, substring = true, ignoreCase = true).fetchSemanticsNodes().isNotEmpty()
    private fun plural(id: Int, n: Int) = context.resources.getQuantityString(id, n, "$n")
    private fun allMissing(n: Int) = plural(R.plurals.voice_genre_all_missing, n)
    private fun someMissing(n: Int) = plural(R.plurals.voice_genre_some_missing, n)
    private fun count(n: Int) = plural(R.plurals.voice_count, n)
    private val lookUp get() = text(R.string.voice_look_up_details)

    private suspend fun libraryRead(): SearchLibraryRead {
        if (gating) CompletableDeferred<Unit>().also { pending += it }.await()
        return read
    }

    private var previousVoiceOn = true
    @Before fun voiceOn() { previousVoiceOn = VoiceSwitch.on(context); VoiceSwitch.set(context, true) }
    @After fun restoreVoiceSetting() = VoiceSwitch.set(context, previousVoiceOn)

    /**
     * Large-text qualification without touching Android's settings: an optional `fontScale` instrumentation argument
     * (for example `-e fontScale 1.3`) scales text inside this test's own composition only. Absent or unreadable, the
     * device's actual scale is used unchanged.
     */
    private val fontScale: Float? = InstrumentationRegistry.getArguments().getString("fontScale")?.toFloatOrNull()?.takeIf { it > 0f }

    /**
     * Opt-in frames for layout review (baseline 118 C2): with `-e captureGenreFrames true`, the four scaled methods
     * each save one screenshot under a fixed label in this app's own cache, once their outcome is ready and the
     * activity has focus. Ordinary runs make no image.
     */
    private val captureFrames = InstrumentationRegistry.getArguments().getString("captureGenreFrames") == "true"

    /**
     * Saves the current screen as `genre-frames/[label].png` in this app's cache when frames were asked for. A failed
     * or empty screenshot, or a PNG that could not be written, fails the test: an absent image never passes for layout.
     */
    private fun captureFrame(label: String) {
        if (!captureFrames) return
        ui.waitUntil(5_000) { ui.activity.hasWindowFocus() }
        instrumentation.waitForIdleSync(); ui.waitForIdle()
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
            ?: throw AssertionError("no $label frame was captured")
        val file = File(File(context.cacheDir, FRAME_DIRECTORY).apply { mkdirs() }, "$label.png")
        var written = false
        try {
            assertTrue("the $label frame has pixels", bitmap.width > 0 && bitmap.height > 0)
            file.delete()
            val compressed = FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            assertTrue("the $label frame was written as a PNG", compressed && file.length() > 0)
            written = true
        } finally {
            bitmap.recycle()
            if (!written) file.delete()
        }
    }

    /**
     * Waits until the search has settled on an outcome it may legitimately show — one of [outcomes], an explanation
     * that genre details are missing, or a plain no-match — so a missing message fails its own assertion, not the
     * wait.
     */
    private fun settle(vararg outcomes: String) = ui.waitUntil(5_000) {
        outcomes.any(::present) || present(text(R.string.voice_genre_none)) || present(text(R.string.voice_no_match))
    }

    /** The decor view's touch mode right now: what a controller-mode change must restore afterwards. */
    private fun touchMode(): Boolean = ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode }

    /** [content] at [fontScale] when [scaled] and one was given; otherwise exactly as the device draws it. */
    @Composable
    private fun Scaled(scaled: Boolean, content: @Composable () -> Unit) {
        val device = LocalDensity.current
        val scale = fontScale?.takeIf { scaled } ?: device.fontScale
        CompositionLocalProvider(LocalDensity provides Density(device.density, scale)) { content() }
    }

    /** Disposes any earlier composition, then shows Voice search alone on the synthetic library. */
    private fun screen(scaled: Boolean = false) {
        controller = null
        ui.activityRule.scenario.onActivity { it.setContent { } }
        ui.waitForIdle()
        ui.activityRule.scenario.onActivity {
            it.setContent {
                Scaled(scaled) {
                    Column(Modifier.fillMaxSize()) {
                        if (shown.value) VoiceScreen(theme, clock = { now.get() }, permittedCheck = { true },
                            recognizerCheck = { Recognizer.OnDevice }, inputCheck = { VoiceInput.Available }, effects = { e -> effects += e }, library = { libraryRead() },
                            onChosen = { game, _ -> chosen += game.gameId }, onController = { c -> controller = c },
                            onLookUpDetails = { lookups.incrementAndGet() })
                    }
                }
            }
        }
        ui.waitUntil(5_000) { controller != null && ui.activity.unhandledY != null }
    }

    private fun say(words: String): Long {
        val before = effects.size
        ui.runOnUiThread { ui.activity.unhandledY!!.invoke(true) }
        ui.waitForIdle()
        val session = effects.drop(before).filterIsInstance<TalkEffect.Start>().single().session
        ui.runOnUiThread { ui.activity.unhandledY!!.invoke(false) }; ui.waitForIdle()
        ui.runOnUiThread { controller!!.deliver(session, words) }; ui.waitForIdle()
        return session
    }
    /** Moves a controller's focus to Look up details with real D-pad keys, after composition; it may sit above a list. */
    private fun focusLookUp() {
        val action = hasText(lookUp) and hasClickAction()
        fun focused() = ui.onAllNodes(action and isFocused()).fetchSemanticsNodes().isNotEmpty()
        for (key in listOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_UP)) repeat(12) {
            if (!focused()) { instrumentation.sendKeyDownUpSync(key); instrumentation.waitForIdleSync(); ui.waitForIdle() }
        }
        assertTrue("a controller reaches Look up details", focused())
    }

    private fun expectNoLaunch(message: String) {
        repeat(10) { Thread.sleep(100); ui.waitForIdle(); assertEquals(message, emptyList<String>(), chosen.toList()) }
    }

    @Test fun theSettingsTileInvitesNoUnsupportedGenreSearch() {
        assertFalse("the tile line names no genre", text(R.string.tile_voice_line).contains("genre", ignoreCase = true))
        ui.activityRule.scenario.onActivity { it.setContent { SettingsTiles(theme, { false }, null, onSection = {}) } }
        // Settings shows one group at a time since baseline 882; Voice search is under Device and controls.
        selectSettingsCategory(ui, SettingsCategory882.DEVICE)
        ui.waitUntil(5_000) { present(text(R.string.tile_voice_line)) }
        assertFalse("no tile invites a genre search", anywhere("genre"))
    }

    /** The hint a new hold shows once the list is closed: words heard are otherwise shown in its place. */
    private fun hintWhileListening(): String {
        say("cloud harbor"); say("cancel")
        val before = effects.size
        ui.runOnUiThread { ui.activity.unhandledY!!.invoke(true) }
        ui.waitForIdle()
        val session = effects.drop(before).filterIsInstance<TalkEffect.Start>().single().session
        val hint = listOf(R.string.voice_say, R.string.voice_say_genres).map(::text).single { present(it) }
        ui.runOnUiThread { ui.activity.unhandledY!!.invoke(false) }; ui.waitForIdle()
        ui.runOnUiThread { controller!!.deliver(session, "") }; ui.waitForIdle()
        return hint
    }

    @Test fun aFreshViewOffersGameAndSystemSearchUntilTheLibraryHasGenres() {
        read = SearchLibraryRead.Ready(noGenres)
        screen()
        assertTrue("a fresh view, nothing read yet", present(text(R.string.voice_say)))
        assertFalse("the basic hint names no genre", text(R.string.voice_say).contains("genre", ignoreCase = true))
        assertEquals("a library without genres never invites one", text(R.string.voice_say), hintWhileListening())
        read = SearchLibraryRead.Ready(noGenres + game("Night Market Racer", genres = setOf("racing")))
        screen()
        assertEquals(text(R.string.voice_say_genres), hintWhileListening())
        assertFalse("only a general invitation, never a specific genre", text(R.string.voice_say_genres).contains("racing", ignoreCase = true))
        expectNoLaunch("hints start nothing")
    }

    @Test fun aGenreSearchWhereNoGameHasGenresExplainsCountsAndOffersHelp() {
        read = SearchLibraryRead.Ready(noGenres)
        screen(scaled = true)
        say("racing games")
        settle()
        assertTrue("every eligible game is counted missing", present(allMissing(3)))
        assertTrue(present(text(R.string.voice_genre_none)))
        assertFalse("not a bare no-match", present(text(R.string.voice_no_match)))
        assertTrue(present(lookUp))
        captureFrame("all-missing")
        expectNoLaunch("explaining starts nothing")
        assertEquals(0, lookups.get())
    }

    @Test fun partialGenresShowTheRealMatchesAndHowManyCouldNotBeChecked() {
        val racers = listOf(game("Night Market Racer", genres = setOf("racing")), game("Neon Tunnel Rush", genres = setOf("kart-racing")))
        read = SearchLibraryRead.Ready(racers + noGenres + game("Harbor Lights", genres = setOf("puzzle")))
        screen(scaled = true)
        say("racing games")
        settle(count(2))
        assertTrue("the real matches are counted", present(count(2)))
        assertTrue("and the games that could not be checked", present(someMissing(3)))
        captureFrame("partial")
        // October 14: below 600 dp the panels stack (baseline 568) and at this text size the rows sit below the list's
        // visible part, so each is scrolled into the results list's view before it is read.
        racers.forEach {
            ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.CollectionInfo) and
                SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).performScrollToNode(hasText(it.title))
            assertTrue(it.title, present(it.title)); assertRenderedTitle(it.title)
        }
        assertTrue(present(lookUp))
        assertFalse(present(text(R.string.voice_genre_none)))
        expectNoLaunch("the count starts nothing")
    }

    /** Semantic presence can hide ellipsis: each short fixture title must also be fully rendered (118 C3). */
    private fun assertRenderedTitle(title: String) {
        val nodes = ui.onAllNodesWithText(title, useUnmergedTree = true)
        val count = nodes.fetchSemanticsNodes().size
        assertTrue("$title has a rendered node", count > 0)
        for (index in 0 until count) {
            val layouts = mutableListOf<TextLayoutResult>()
            nodes[index].performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertTrue("$title has actual layout results", layouts.isNotEmpty())
            layouts.forEach { layout ->
                val facts = "$title occurrence $index: node=${nodes[index].fetchSemanticsNode().boundsInRoot}, " +
                    "size=${layout.size}, paragraph=${layout.multiParagraph.width}x${layout.multiParagraph.height}, " +
                    "constraints=${layout.layoutInput.constraints}, lines=${layout.lineCount}, " +
                    "widthOverflow=${layout.didOverflowWidth}, heightOverflow=${layout.didOverflowHeight}, " +
                    "lastVisibleEnd=${layout.getLineEnd(layout.lineCount - 1, visibleEnd = true)}"
                assertFalse("$facts must remain readable, not an ellipsis", layout.isLineEllipsized(0))
                assertFalse("$facts must fit its title area", layout.hasVisualOverflow)
            }
        }
    }

    @Test fun completeGenresWithNoMatchStayAPlainNoMatch() {
        read = SearchLibraryRead.Ready(listOf(game("Harbor Lights", genres = setOf("puzzle")), game("Ring Rush", genres = setOf("wrestling"))))
        screen()
        say("racing games")
        ui.waitUntil(5_000) { present(text(R.string.voice_no_match)) }
        assertFalse("nothing is missing", anywhere(text(R.string.voice_genre_none)))
        assertFalse(present(lookUp))
    }

    @Test fun aTitleSearchNeverGetsAGenreWarning() {
        read = SearchLibraryRead.Ready(noGenres + game("Racing"))
        screen()
        say("racing")
        ui.waitUntil(5_000) { present(count(1)) && present("Racing") }
        assertFalse(present(lookUp))
        assertFalse(anywhere(text(R.string.voice_genre_none)))
    }

    @Test fun theMissingCountKeepsTheSearchsHiddenAndSystemScope() {
        read = SearchLibraryRead.Ready(listOf(game("Cloud Harbor Dash"), game("Sunset Karts"), game("Secret Harbor", hidden = true),
            game("Ring Rush", "gamecube"), game("Deep Orbit", "playstation")))
        screen()
        say("racing games on snes")
        settle()
        assertTrue("only visible games on the asked system are counted", present(allMissing(2)))
        assertFalse("hidden and other systems are not counted", present(allMissing(3)) || present(allMissing(5)))
        assertFalse(anywhere("Secret Harbor"))
    }

    @Test fun noLibraryUnreadableAndAmbiguousLibrariesNeverClaimAMissingCount() {
        for ((library, message) in listOf(SearchLibraryRead.NoLibrary to R.string.voice_no_library,
            SearchLibraryRead.Unavailable to R.string.voice_library_unavailable)) {
            read = library
            screen()
            say("racing games")
            ui.waitUntil(5_000) { present(text(message)) }
            assertFalse(present(lookUp)); assertFalse(anywhere(text(R.string.voice_genre_none)))
        }
        val twice = game("Cloud Harbor Dash")
        read = SearchLibraryRead.Ready(listOf(twice, twice.copy(title = "Cloud Harbor Dash Copy"), game("Sunset Karts")))
        screen()
        say("racing games")
        ui.waitUntil(5_000) { present(text(R.string.voice_no_match)) }
        assertFalse("a duplicated ID gives no guessed count", present(lookUp) || anywhere(text(R.string.voice_genre_none)))
    }

    @Test fun aDelayedOlderSearchNeverOverwritesANewerResultOrCount() {
        read = SearchLibraryRead.Ready(noGenres)
        gating = true
        screen()
        say("racing games")
        ui.waitUntil(5_000) { pending.size == 1 }
        say("cloud harbor")
        ui.waitUntil(5_000) { pending.size == 2 }
        pending[1].complete(Unit); ui.waitForIdle()
        ui.waitUntil(5_000) { present(count(1)) && present("Cloud Harbor Dash") }
        pending[0].complete(Unit); ui.waitForIdle()
        expectNoLaunch("nothing starts")
        assertTrue("the newer result stays", present("Cloud Harbor Dash"))
        assertFalse("the older genre count never appears", present(allMissing(3)) || present(lookUp))
    }

    @Test fun lookUpDetailsWorksByTouchAndControllerWithoutLaunching() {
        read = SearchLibraryRead.Ready(noGenres)
        screen(scaled = true)
        say("racing games")
        settle()
        assertTrue("help is offered", present(lookUp))
        ui.onNode(hasText(lookUp) and hasClickAction()).performClick()
        ui.waitForIdle()
        assertEquals("touch", 1, lookups.get())
        ui.waitUntil(5_000) { ui.activity.hasWindowFocus() }
        val priorTouchMode = touchMode()
        instrumentation.setInTouchMode(false)
        try {
            instrumentation.waitForIdleSync(); ui.waitForIdle()
            focusLookUp()
            captureFrame("controller-help")
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
            instrumentation.waitForIdleSync(); ui.waitForIdle()
        } finally { instrumentation.setInTouchMode(priorTouchMode); instrumentation.waitForIdleSync() }
        assertEquals("controller", 2, lookups.get())
        expectNoLaunch("help never launches")
    }

    @Test fun repeatedHelpAndLateSpeechAfterLeavingNeverDispatch() {
        read = SearchLibraryRead.Ready(noGenres + game("Night Market Racer", genres = setOf("racing")))
        screen()
        say("racing games")
        settle(count(1))
        assertTrue("help is offered", present(lookUp))
        ui.waitUntil(5_000) { ui.activity.hasWindowFocus() }
        val priorTouchMode = touchMode()
        instrumentation.setInTouchMode(false)
        try {
            instrumentation.waitForIdleSync(); ui.waitForIdle()
            focusLookUp()
            // One held press of the controller's A (D-pad centre): down, the repeats a held key sends, then one release.
            val pressedAt = SystemClock.uptimeMillis()
            fun centre(action: Int, repeat: Int) {
                instrumentation.sendKeySync(KeyEvent(pressedAt, SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_DPAD_CENTER, repeat))
                instrumentation.waitForIdleSync(); ui.waitForIdle()
            }
            centre(KeyEvent.ACTION_DOWN, 0)
            assertEquals("pressing down alone opens nothing", 0, lookups.get())
            for (repeat in 1..4) centre(KeyEvent.ACTION_DOWN, repeat)
            assertEquals("holding it opens nothing more", 0, lookups.get())
            centre(KeyEvent.ACTION_UP, 0)
            assertEquals("one held press asks once", 1, lookups.get())
            repeat(2) { instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER); instrumentation.waitForIdleSync(); ui.waitForIdle() }
            assertEquals("each further press asks once more, only to open Settings", 3, lookups.get())
        } finally { instrumentation.setInTouchMode(priorTouchMode); instrumentation.waitForIdleSync() }
        expectNoLaunch("help never launches, however it is pressed")
        val late = controller!!
        val before = effects.size
        ui.runOnUiThread { ui.activity.unhandledY!!.invoke(true) }
        ui.waitForIdle()
        val held = effects.drop(before).filterIsInstance<TalkEffect.Start>().single().session
        ui.runOnIdle { shown.value = false }
        ui.waitForIdle()
        assertTrue("leaving closes the microphone", effects.contains(TalkEffect.Cancel(held)))
        ui.runOnUiThread { late.deliver(held, "one") }
        expectNoLaunch("late speech after leaving chooses nothing")
    }

    @Test fun theShellOpensSettingsWithTheArtworkTileAndNeverTheScraperPage() {
        val opened = AtomicInteger()
        read = SearchLibraryRead.Ready(noGenres)
        ui.activityRule.scenario.onActivity { it.setContent { } }
        ui.waitForIdle()
        ui.activityRule.scenario.onActivity {
            it.setContent {
                Scaled(scaled = true) {
                    FoundationShell(theme, voiceHooks = VoiceShellHooks({ null }, { libraryRead() }, { game, _ -> chosen += game.gameId },
                        restoreQuery = "racing games")) { opened.incrementAndGet(); false }
                }
            }
        }
        ui.onNode(hasText(text(R.string.settings)) and hasClickAction()).performClick()
        // Settings shows one group at a time since baseline 882; Voice search is under Device and controls.
        selectSettingsCategory(ui, SettingsCategory882.DEVICE)
        ui.waitUntil(5_000) { present(text(R.string.tile_voice_line)) }
        ui.onNode(hasText(text(R.string.voice_title), substring = true) and hasClickAction()).performClick()
        settle()
        assertTrue("help is offered in the shell", present(lookUp))
        assertTrue(present(allMissing(3)))
        ui.onNode(hasText(lookUp) and hasClickAction()).performScrollTo().assertIsDisplayed().performClick()
        // Opening Settings from help is synchronous Compose state: after idle it is there, or it never will be.
        ui.waitForIdle()
        if (captureFrames) {
            File(File(context.cacheDir, FRAME_DIRECTORY).apply { mkdirs() }, "shell-before-assert.txt")
                .writeText(ui.onRoot(useUnmergedTree = true).printToString())
            captureFrame("shell-before-assert")
        }
        assertTrue("help opened Settings", present(text(R.string.scraper_tile_line)))
        assertTrue("the artwork tile is there to open deliberately", present(text(R.string.scraper_title)))
        assertFalse("Voice search was left", present(lookUp))
        assertFalse("the scraper page, which checks the account as it opens, was never created", anywhere(text(R.string.scraper_details)))
        captureFrame("shell")
        assertEquals("no other settings were opened", 0, opened.get())
        expectNoLaunch("help never launches")
    }

    private companion object {
        /** The fixed cache folder for opt-in review frames; nothing else is written there. */
        const val FRAME_DIRECTORY = "genre-frames"
    }
}
