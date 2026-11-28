/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.provider.DocumentsContract
import android.view.inputmethod.InputMethodManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.performSemanticsAction
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.swipeUp
import org.junit.Assume.assumeTrue
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.ContentHashTarget
import com.goldenageretro.persistence.GameContentHashes
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryChangeRead
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.LibraryShelf
import java.security.MessageDigest
import java.text.NumberFormat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertFalse
import org.junit.runner.RunWith

// T-case coverage (baseline 649): IA-04, IA-09.
/**
 * The game browser (IMPLEMENTATION-BASELINE-55) over a real library: ScanFixtureProvider's 1,000 generated cartridges,
 * granted through the system picker and scanned as a user does. Every number on screen is compared with the store's own
 * reads, never with a constant, so the test holds whatever else the library holds.
 */
@RunWith(AndroidJUnit4::class)
class LibraryBrowserTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    /** The Library change watch's published checkpoint, read to know its catch-up after the scan has settled. */
    private var proof: FilterVerificationProbe.Lease? = null
    private val context = instrumentation.targetContext
    private val picker = FixturePicker(instrumentation)

    init {
        // Before the rule launches the activity, so FrontWindow knows its whole focus history (baseline 555).
        FrontWindow.watch()
    }

    private val numbers = NumberFormat.getIntegerInstance()

    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun present(label: String) = ui.onAllNodesWithText(label, substring = true).fetchSemanticsNodes().isNotEmpty()

    /** The longest fixed part of a launch message, as it appears whatever system or emulator it names. */
    private fun reasonText(id: Int): String =
        context.resources.getText(id).toString().split(Regex("""%\d\$[sd]""")).maxBy { it.length }.trim().take(24)

    /** Preserve the original assertion while retaining a post-timeout frame before fixture cleanup. */
    private fun captureFailure(name: String, failure: AssertionError): Nothing {
        try { capture(name) } catch (diagnostic: Exception) { failure.addSuppressed(diagnostic) }
        throw failure
    }

    /** Waits for [condition]; on a timeout the failure names what the screen showed, so it can be diagnosed from the log. */
    private fun waitFor(what: String, millis: Long = 20_000, condition: () -> Boolean) {
        try { ui.waitUntil(millis, condition) } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            val shown = ui.onAllNodes(androidx.compose.ui.test.hasText("", substring = true)).fetchSemanticsNodes()
                .mapNotNull { it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Text) { null }?.joinToString(" ") }
            throw AssertionError("$what never appeared; the screen showed: ${shown.filter { it.length > 1 }}", e)
        }
    }
    private fun press(label: String) {
        ui.onAllNodesWithText(label).filter(hasClickAction()).onFirst().performClick()
        ui.waitForIdle()
    }

    /** Chooses a platform row: in the sidebar, or on a phone held upright in the pull-down, opened first. */
    private fun choosePlatform(label: String) {
        val pullDown = text(R.string.browser_change_platform, "").trim()
        if (present(pullDown)) {
            ui.onAllNodesWithText(pullDown, substring = true).filter(hasClickAction()).onFirst().performClick()
            ui.waitUntil(10_000) { ui.onAllNodesWithText(label).filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        }
        press(label)
    }

    private fun removeFixtureFolders() = runBlocking {
        val folders = LibraryFolderSelection.open(context)
        folders.folders().filter { it.name == ScanFixtureProvider.TITLE }.forEach { folders.remove(it.id) }
    }

    @Before fun scanTheFixture() {
        proof = FilterVerificationProbe.open()
        removeFixtureFolders()
        // Startup reaches a frame before store preparation; wait for the actual Settings entry, not a blank recovery frame.
        ui.waitUntil(30_000) { ui.onAllNodesWithText(text(R.string.settings)).filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        // In front, not merely composed: resumed, focused and on display 0 before anything is pressed (baseline 555).
        FrontWindow.require(ui.activity, "opening Game folders", 15_000)
        openGameFolders(ui)
        waitFor("Add folder") {
            ui.onAllNodesWithText(text(R.string.add_folder)).filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        }
        picker.chooseFixtureFolder { press(text(R.string.add_folder)) }
        // The button itself, not the line that mentions it ("Choose Scan games…"), which can show first.
        ui.waitUntil(20_000) { ui.onAllNodesWithText(text(R.string.scan_games)).filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        val before = ScanSession.finished.value?.sequence ?: 0L
        press(text(R.string.scan_games))
        if (android.os.Build.VERSION.SDK_INT >= 33) picker.declineIfAsked()
        ui.waitUntil(240_000) { (ScanSession.finished.value?.sequence ?: 0L) > before && !ScanSession.running.value }
        // Right after a fresh install the first press can land while adding the folder is still finishing, and the scan
        // answers Busy (seen twice on 2026-09-28, first test of the run); a person presses Scan again, and so does this.
        if (ScanSession.finished.value?.status == LibraryScanStatus.Busy) {
            val again = ScanSession.finished.value?.sequence ?: 0L
            Thread.sleep(2_000)
            press(text(R.string.scan_games))
            ui.waitUntil(240_000) { (ScanSession.finished.value?.sequence ?: 0L) > again && !ScanSession.running.value }
        }
        assertTrue("${ScanSession.finished.value?.status}", ScanSession.finished.value?.status is LibraryScanStatus.Published)
        // Hidden games and favorites are kept when a folder is removed and added back (INV-181), so an earlier run's are
        // cleared first: every test starts from the whole fixture, none hidden or favorite.
        runBlocking {
            val shelf = LibraryShelf.open(context)
            LibraryShelf.every(context, LibraryBrowseScope.LOCAL_HIDDEN, null).forEach { shelf.hide(it, false) }
            LibraryShelf.every(context, LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE, null).forEach { shelf.favorite(it, false) }
        }
        // Scan completion starts a separate proof writer (934); layout tests need a stationary catalog.
        runBlocking {
            try {
                kotlinx.coroutines.withTimeout(120_000) {
                    com.goldenageretro.launcher.storage.ContentHashWork.awaitCurrentPass()
                }
            } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                throw AssertionError("fixture precondition: content-hash pass did not finish", timeout)
            }
            assertTrue("fixture precondition: no pending content-hash nominations",
                com.goldenageretro.persistence.GameContentHashes.open(context).nominated(null).isEmpty())
        }
        press(text(R.string.library))
        // Back in front after the system picker; a front lost here is never brought back (baseline 555).
        FrontWindow.require(ui.activity, "the Library after the scan", 15_000)
        // The Library's first look after the scan catches up in two re-reads: to the scan's own checkpoint, then to the
        // hash pass's proof clock, and the second closes whatever was opened between them. Act only once the change
        // watch holds the store's current stamp, so no catch-up re-read is left to come (INV-712, INV-872).
        val read = runBlocking { LibraryShelf.open(context).changeStamp() }
        assertTrue("fixture precondition: the library's change stamp is readable", read is LibraryChangeRead.Current)
        val stamp = (read as LibraryChangeRead.Current).stamp
        waitFor("the Library's change watch caught up with the store") {
            proof?.checkpoint?.stamp == stamp && proof?.checkpoint?.pendingWrite == null
        }
        ui.waitForIdle()
    }

    @After fun cleanUp() {
        try {
            ui.waitUntil(180_000) { !ScanSession.running.value }
            removeFixtureFolders()
        } finally {
            proof?.close()
        }
    }

    private fun shelf() = runBlocking { LibraryShelf.open(context).platforms() }

    /** INV-180: the sidebar's numbers are the store's, and the footer counts what is loaded of that total. */
    @Test fun countsAreTheStoresAndTheGridLoadsMoreAsItScrolls() {
        val (total, platforms) = shelf()
        assertTrue("the fixture is in the library", total >= 1_000)
        ui.waitUntil(20_000) { present(text(R.string.browser_shown, "48", numbers.format(total))) }
        // On a phone held upright the platforms are in the pull-down (the approved phone design); open it to read them.
        val narrow = present(text(R.string.browser_change_platform, "").trim())
        if (narrow) ui.onAllNodesWithText(text(R.string.browser_change_platform, "").trim(), substring = true).filter(hasClickAction()).onFirst().performClick()
        waitFor("the platforms and their counts") { present(numbers.format(total)) && platforms.all { present(numbers.format(it.games)) } }
        if (narrow) instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        // Doug, 2026-09-27: no title line with a second count over the cards.
        assertTrue(ui.onAllNodesWithText(" games · A to Z", substring = true).fetchSemanticsNodes().isEmpty())
        ui.onNodeWithTag(BROWSER_GRID).performScrollToIndex(46)
        waitFor("96 loaded games after scrolling to card 46") {
            present(text(R.string.browser_shown, "96", numbers.format(total)))
        }
    }

    /**
     * INV-268 with INV-267 (found on the Odin: "48 of 4,773 shown" with Sega 32x unticked): an unticked subfolder's games
     * leave the grid's total at once, the same number the store counts, not the published list's.
     */
    @Test fun anUntickedSubfoldersGamesLeaveTheGridsTotalAtOnce() {
        val total = shelf().first
        ui.waitUntil(20_000) { present(text(R.string.browser_shown, "48", numbers.format(total))) }
        val folders = LibraryFolderSelection.open(context)
        val (id, first) = runBlocking {
            val folder = folders.folders().single { it.name == ScanFixtureProvider.TITLE }
            folder.id to requireNotNull(folders.subfolders(folder.id)).first()
        }
        try {
            assertTrue(runBlocking { folders.setTicked(id, first.id, false) })
            val left = shelf().first
            assertEquals("the store leaves out exactly that folder's games", total - ScanFixtureProvider.GAMES, left)
            press(text(R.string.settings))
            press(text(R.string.library))
            // The total, whatever part of it is loaded: the loaded cards leave out the unticked folder's too.
            val of = { n: Long -> text(R.string.browser_shown, "", numbers.format(n)).trim() }
            waitFor("the grid's total without the unticked folder") { present(of(left)) }
            assertTrue("the published count is never shown", !present(of(total)))
        } finally {
            // Ticks outlive a removed folder, so every later test starts from the whole fixture again.
            runBlocking { folders.selectAll(id) }
        }
    }

    /**
     * C27's JUMP strip: a letter starts the list at its first game; a letter with none says so and keeps the list. A card's
     * Play is named with its view number and source label since baseline 282 (INV-374), so the G card is found by that name.
     */
    @Test fun jumpStartsAtALetterAndSaysWhenALetterHasNoGames() {
        val (total, _) = shelf()
        ui.waitUntil(20_000) { present(text(R.string.browser_shown, "48", numbers.format(total))) }
        val labels = runBlocking { LibraryShelf.every(context, LibraryBrowseScope.LIBRARY_VISIBLE, null) }.mapNotNull { it.title }
        val first = labels.map(GameTitles::clean)
        val g = labels.first { GameTitles.clean(it).startsWith("G") }
        // Approved 2026-09-28: no letter row beside the search; A–Z turns the search row into the letters.
        assertTrue("no letter row while searching", ui.onAllNodesWithText("G").filter(hasClickAction()).fetchSemanticsNodes().isEmpty())
        // A ready game search keeps its words when the letters open (baseline 255: they sort and jump over its
        // matches), so it is cleared first, by its own Clear; the whole list returns with no hidden words filtering
        // it (October 15, 2026: this case still expected the letters to clear it, and passed only when they opened
        // before the search was ready).
        ui.onNodeWithContentDescription("search").performTextInput("Game 4")
        waitFor("the search's matches") { ui.onAllNodesWithText(" found", substring = true).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasText(text(R.string.browser_clear)) and hasClickAction()).performClick()
        waitFor("the whole list again") { present(text(R.string.browser_shown, "48", numbers.format(total))) }
        ui.onNode(hasContentDescription(text(R.string.browser_letters_name)) and hasClickAction()).performClick()
        waitFor("the letters") { ui.onAllNodesWithText("G").filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        assertTrue("the search box gave way to the letters", ui.onAllNodes(hasContentDescription("search")).fetchSemanticsNodes().isEmpty())
        press("G")
        ui.waitUntil(20_000) { ui.onAllNodes(LibraryCardNames(context).naming(R.string.card_play_game, g)).fetchSemanticsNodes().isNotEmpty() }
        val missing = ('A'..'Z').first { c -> first.none { it.uppercase().startsWith(c) } }.toString()
        press(missing)
        ui.waitUntil(20_000) { present(text(R.string.browser_no_letter, missing)) }
        // The letter is let go and the whole list read again (accept, !letterFound), so its cards return after the line.
        waitFor("the list is still there") { ui.onAllNodes(hasContentDescription("Play ", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        // The magnifier turns the row back into the search.
        ui.onNode(hasContentDescription(text(R.string.browser_back_to_search))).performClick()
        waitFor("the search box again") { ui.onAllNodes(hasContentDescription("search")).fetchSemanticsNodes().isNotEmpty() }
    }

    /**
     * Typed search filters the cards with voice search's matcher (INV-166), and clearing it restores the list. Game 42's
     * card is found by its Play name, which carries its view number and source label since baseline 282 (INV-374).
     */
    @Test fun typingFiltersTheCardsAndClearRestoresThem() {
        val (total, _) = shelf()
        ui.waitUntil(20_000) { present(text(R.string.browser_shown, "48", numbers.format(total))) }
        val label = runBlocking { LibraryShelf.every(context, LibraryBrowseScope.LIBRARY_VISIBLE, null) }
            .mapNotNull { it.title }.first { GameTitles.split(it).first == "Game 42" }
        val box = ui.onNodeWithContentDescription("search")
        box.performTextInput("Game 42")
        waitFor("Game 42's card") { ui.onAllNodes(LibraryCardNames(context).naming(R.string.card_play_game, label)).fetchSemanticsNodes().isNotEmpty() }
        assertTrue("the footer counts matches", ui.onAllNodesWithText(" found", substring = true).fetchSemanticsNodes().isNotEmpty())
        box.performTextInput("zzzqqq")
        ui.waitUntil(20_000) { present(text(R.string.browser_no_matches, "Game 42zzzqqq")) }
        box.performTextClearance()
        ui.waitUntil(20_000) { present(text(R.string.browser_shown, "48", numbers.format(total))) }
    }

    /**
     * Favorite is durable in the store (INV-80) and the card shows it at once. A Favorite the page saves itself is a library
     * change, so after one the page shows All games again (baseline 250); the emptied Favorites view, chosen again, says so.
     */
    @Test fun favoriteIsStoredAndShown() {
        val (total, _) = shelf()
        ui.waitUntil(20_000) { present(text(R.string.browser_shown, "48", numbers.format(total))) }
        ui.onAllNodesWithText("☆").onFirst().performClick()
        ui.waitUntil(10_000) { present("★") }
        val stored = runBlocking { LibraryShelf.every(context, LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE, null) }
        assertEquals("one game is a favorite in the store", 1, stored.size)
        choosePlatform(text(R.string.browser_favorites_row))
        // The Favorites view itself, holding its one game: the sidebar's "★ Favorites" row alone would also show a star.
        waitFor("the Favorites view with its one game") {
            present(text(R.string.browser_shown, "1", "1")) && ui.onAllNodesWithText("★").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onAllNodesWithText("★").onFirst().performClick()
        waitFor("no favorite left in the store") {
            runBlocking { LibraryShelf.every(context, LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE, null) }.isEmpty()
        }
        waitFor("the empty Favorites view, or All games after the page's own change (baseline 250)") {
            present(text(R.string.browser_no_favorites)) || present(text(R.string.browser_shown, "48", numbers.format(total)))
        }
        if (!present(text(R.string.browser_no_favorites))) choosePlatform(text(R.string.browser_favorites_row))
        waitFor("the empty Favorites view says so") { present(text(R.string.browser_no_favorites)) }
    }

    /** Doug, 2026-09-27 (approved design): a card opens the game view; Close or Back returns to the list where it was. */
    @Test fun aCardOpensTheGameViewAndBackReturnsToTheSameList() {
        val (total, _) = shelf()
        ui.waitUntil(20_000) { present(text(R.string.browser_shown, "48", numbers.format(total))) }
        ui.onAllNodes(hasContentDescription(text(R.string.browser_open_game, ""), substring = true)).onFirst().performClick()
        ui.waitUntil(10_000) { present(text(R.string.view_keys)) }
        assertTrue("Play and Close are in the view", present(text(R.string.view_close)) && present(text(R.string.view_play).trim()))
        ui.onAllNodes(hasContentDescription(text(R.string.view_close))).onFirst().performClick()
        ui.waitUntil(10_000) { !present(text(R.string.view_keys)) }
        assertTrue("the list is as it was", present(text(R.string.browser_shown, "48", numbers.format(total))))
        ui.onAllNodes(hasContentDescription(text(R.string.browser_open_game, ""), substring = true)).onFirst().performClick()
        ui.waitUntil(10_000) { present(text(R.string.view_keys)) }
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        ui.waitUntil(10_000) { !present(text(R.string.view_keys)) }
        assertTrue(present(text(R.string.browser_shown, "48", numbers.format(total))))
    }

    /**
     * Found on the Odin 2026-09-28: after a scrape, closing the game view left the list's card with its old picture. A game
     * whose art changes is drawn again in the list at once.
     */
    @Test fun aScrapeRedrawsTheCardInTheList() {
        val (total, _) = shelf()
        ui.waitUntil(20_000) { present(text(R.string.browser_shown, "48", numbers.format(total))) }
        val game = runBlocking { LibraryShelf.every(context, LibraryBrowseScope.LIBRARY_VISIBLE, null) }.first()
        val id = game.gameId.toString()
        val before = GameTitles.split(game.title ?: "").first
        // A card's Open is named with its view number and source label since baseline 282 (INV-374).
        val names = LibraryCardNames(context)
        waitFor("$before's card") { ui.onAllNodes(names.naming(R.string.browser_open_game, game.title ?: "")).fetchSemanticsNodes().isNotEmpty() }
        val png = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888).let { bitmap ->
            java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }
        val scraped = com.goldenageretro.launcher.scrape.ScrapedMedia(context)
        try {
            scraped.save(id, com.goldenageretro.launcher.scrape.ScrapedGame(null, "Scraped Card 0928", null, null, null, emptyMap()),
                mapOf(com.goldenageretro.launcher.art.MediaKind.BOX to png))
            instrumentation.runOnMainSync { com.goldenageretro.launcher.art.GameArt.shared(context).changed(id) }
            waitFor("the card drawn again with the scrape") {
                ui.onAllNodes(names.naming(R.string.browser_open_game, game.title ?: "", "Scraped Card 0928")).fetchSemanticsNodes().isNotEmpty()
            }
        } finally {
            java.io.File(context.filesDir, "scraped/$id").deleteRecursively()
            instrumentation.runOnMainSync { com.goldenageretro.launcher.art.GameArt.shared(context).changed(id) }
        }
    }

    /**
     * Found on the Odin 2026-09-28 (Mario Party, seven kinds): the game view's tabs ran off the side. Every tab is whole and
     * inside the view, however many kinds a game has.
     */
    @Test fun everyMediaTabIsInView() {
        val (total, _) = shelf()
        ui.waitUntil(20_000) { present(text(R.string.browser_shown, "48", numbers.format(total))) }
        val game = runBlocking { LibraryShelf.every(context, LibraryBrowseScope.LIBRARY_VISIBLE, null) }.first()
        val id = game.gameId.toString()
        val png = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888).let { bitmap ->
            java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }
        val kinds = listOf(com.goldenageretro.launcher.art.MediaKind.BOX, com.goldenageretro.launcher.art.MediaKind.PHYSICAL,
            com.goldenageretro.launcher.art.MediaKind.SCREENSHOT, com.goldenageretro.launcher.art.MediaKind.FANART,
            com.goldenageretro.launcher.art.MediaKind.LOGO, com.goldenageretro.launcher.art.MediaKind.VIDEO,
            com.goldenageretro.launcher.art.MediaKind.MANUAL)
        try {
            com.goldenageretro.launcher.scrape.ScrapedMedia(context).save(id,
                com.goldenageretro.launcher.scrape.ScrapedGame(null, "Seven Kinds 0928", null, null, null, emptyMap()), kinds.associateWith { png })
            instrumentation.runOnMainSync { com.goldenageretro.launcher.art.GameArt.shared(context).changed(id) }
            waitFor("the card with seven kinds") { ui.onAllNodes((hasContentDescription(text(R.string.browser_open_game, ""), substring = true) and
                (hasText("Seven Kinds 0928", substring = true) or hasAnyDescendant(hasText("Seven Kinds 0928", substring = true))))).fetchSemanticsNodes().isNotEmpty() }
            ui.onAllNodes((hasContentDescription(text(R.string.browser_open_game, ""), substring = true) and
                (hasText("Seven Kinds 0928", substring = true) or hasAnyDescendant(hasText("Seven Kinds 0928", substring = true))))).onFirst().performClick()
            waitFor("the game view after opening its seven-kind card", 10_000) { present(text(R.string.view_keys)) }
            val labels = listOf(R.string.view_tab_box, R.string.view_tab_screenshot, R.string.view_tab_fanart, R.string.view_tab_logo,
                R.string.view_tab_video, R.string.view_tab_manual).map(::text)
            // The kinds are one Pictures dropdown (baseline 1133, INV-205): open it, and every kind is whole in its list.
            ui.onAllNodes(androidx.compose.ui.test.hasTestTag(PICTURES_DROPDOWN), useUnmergedTree = true).onFirst().performClick()
            waitFor("the Pictures list", 5_000) { ui.onAllNodes(androidx.compose.ui.test.hasTestTag(PICTURES_LIST)).fetchSemanticsNodes().isNotEmpty() }
            // The view is its own window (two roots), so the screen's own width is the edge.
            val width = context.resources.displayMetrics.widthPixels
            for (label in labels) {
                val node = ui.onAllNodes(hasText(label) and androidx.compose.ui.test.hasAnyAncestor(
                    androidx.compose.ui.test.hasTestTag(PICTURES_LIST))).fetchSemanticsNodes().firstOrNull()
                assertTrue("the $label kind is missing from the list", node != null)
                val right = node!!.positionInRoot.x + node.size.width
                assertTrue("the $label kind runs off the view: right $right of $width", right <= width)
                // A tab squeezed by a row too full is as lost as one off the side: its whole label keeps its width.
                val whole = android.graphics.Paint().apply { textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 12f, context.resources.displayMetrics) }.measureText(label)
                assertTrue("the $label kind is squeezed to ${node.size.width}px (label needs $whole)", node.size.width >= whole)
            }
        } catch (failure: AssertionError) {
            captureFailure("media-tabs-failure933", failure)
        } finally {
            // Close the Pictures list first (Back closes it before the view, baseline 1133), then the view, so the next
            // test starts from the list.
            if (ui.onAllNodes(androidx.compose.ui.test.hasTestTag(PICTURES_LIST)).fetchSemanticsNodes().isNotEmpty()) {
                instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                ui.waitUntil(5_000) { ui.onAllNodes(androidx.compose.ui.test.hasTestTag(PICTURES_LIST)).fetchSemanticsNodes().isEmpty() }
            }
            if (present(text(R.string.view_keys))) instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            ui.waitUntil(10_000) { !present(text(R.string.view_keys)) }
            java.io.File(context.filesDir, "scraped/$id").deleteRecursively()
            instrumentation.runOnMainSync { com.goldenageretro.launcher.art.GameArt.shared(context).changed(id) }
        }
    }

    /**
     * INV-206 (found on the Odin 2026-09-28): the Video tab draws inside the game view. A SurfaceView cut a hole through the
     * full-screen view and the library showed through; no window may hold one while the video is shown. Sound on/off is
     * the video's own button and is remembered.
     */
    @Test fun theVideoIsDrawnInsideTheViewWithASoundButton() {
        val (total, _) = shelf()
        ui.waitUntil(20_000) { present(text(R.string.browser_shown, "48", numbers.format(total))) }
        val game = runBlocking { LibraryShelf.every(context, LibraryBrowseScope.LIBRARY_VISIBLE, null) }.first()
        val id = game.gameId.toString()
        try {
            com.goldenageretro.launcher.scrape.ScrapedMedia(context).save(id,
                com.goldenageretro.launcher.scrape.ScrapedGame(null, "Video Game 0928", null, null, null, emptyMap()),
                mapOf(com.goldenageretro.launcher.art.MediaKind.VIDEO to ByteArray(64)))
            instrumentation.runOnMainSync { com.goldenageretro.launcher.art.GameArt.shared(context).changed(id) }
            waitFor("the card with a video") { ui.onAllNodes((hasContentDescription(text(R.string.browser_open_game, ""), substring = true) and
                (hasText("Video Game 0928", substring = true) or hasAnyDescendant(hasText("Video Game 0928", substring = true))))).fetchSemanticsNodes().isNotEmpty() }
            ui.onAllNodes((hasContentDescription(text(R.string.browser_open_game, ""), substring = true) and
                (hasText("Video Game 0928", substring = true) or hasAnyDescendant(hasText("Video Game 0928", substring = true))))).onFirst().performClick()
            ui.waitUntil(10_000) { present(text(R.string.view_keys)) }
            // Only one kind, so the video shows at once.
            waitFor("the sound button") { present(text(R.string.video_sound_on)) || present(text(R.string.video_sound_off)) }
            var surfaces = 0
            var textures = 0
            instrumentation.runOnMainSync {
                fun walk(view: android.view.View) {
                    if (view is android.view.SurfaceView) surfaces++
                    if (view is android.view.TextureView) textures++
                    if (view is android.view.ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
                }
                android.view.inspector.WindowInspector.getGlobalWindowViews().forEach(::walk)
            }
            assertEquals("a SurfaceView cuts through the view", 0, surfaces)
            assertEquals("the video is drawn in a TextureView", 1, textures)
            val before = com.goldenageretro.launcher.VideoSound.on(context)
            press(text(if (before) R.string.video_sound_on else R.string.video_sound_off))
            ui.waitUntil(5_000) { present(text(if (before) R.string.video_sound_off else R.string.video_sound_on)) }
            assertEquals("the choice is remembered", !before, com.goldenageretro.launcher.VideoSound.on(context))
            com.goldenageretro.launcher.VideoSound.set(context, true)
        } finally {
            if (present(text(R.string.view_keys))) instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            ui.waitUntil(10_000) { !present(text(R.string.view_keys)) }
            java.io.File(context.filesDir, "scraped/$id").deleteRecursively()
            instrumentation.runOnMainSync { com.goldenageretro.launcher.art.GameArt.shared(context).changed(id) }
        }
    }

    /**
     * Scraping many games (approved design 2026-09-28), against the real service without a login: a game that already has a
     * picture is skipped and costs no request; every other game is looked up once; the run ends Finished with every game counted.
     */
    @Test fun aScrapeOfManyGamesSkipsGamesWithArtAndCountsEveryGame() {
        assumeTrue("this build has no ScreenScraper credentials", com.goldenageretro.launcher.scrape.ScreenScraperCredentials.available)
        val three = runBlocking { LibraryShelf.every(context, LibraryBrowseScope.LIBRARY_VISIBLE, null) }.take(3)
        val withArt = three.first().gameId.toString()
        val png = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888).let { bitmap ->
            java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }
        val credentials = ScraperLoginFixture()
        try {
            runBlocking { org.junit.Assert.assertFalse(credentials.observe().signedIn) }
            com.goldenageretro.launcher.scrape.ScrapedMedia(context).save(withArt,
                com.goldenageretro.launcher.scrape.ScrapedGame(null, null, null, null, null, emptyMap()),
                mapOf(com.goldenageretro.launcher.art.MediaKind.BOX to png))
            instrumentation.runOnMainSync { com.goldenageretro.launcher.art.GameArt.shared(context).changed(withArt) }
            val choice = com.goldenageretro.launcher.scrape.ScrapeChoice.Choice(setOf(com.goldenageretro.launcher.art.MediaKind.BOX), true)
            assertTrue(com.goldenageretro.launcher.scrape.BatchScrape.start(context, "test", three, choice, credentials.login))
            val deadline = System.currentTimeMillis() + 120_000
            while (com.goldenageretro.launcher.scrape.BatchScrape.running) {
                check(System.currentTimeMillis() < deadline) { "the run never ended: ${com.goldenageretro.launcher.scrape.BatchScrape.progress.value}" }
                Thread.sleep(200)
            }
            val end = com.goldenageretro.launcher.scrape.BatchScrape.progress.value!!
            assertEquals("$end", com.goldenageretro.launcher.scrape.BatchState.FINISHED, end.state)
            assertEquals("$end", 3, end.done)
            assertEquals("the game with art is skipped: $end", 1, end.skipped)
            assertEquals("every other game is counted: $end", 2, end.saved + end.notFound + end.failed)
            assertTrue("a lookup per game looked up: $end", end.requests >= 2)
        } finally {
            com.goldenageretro.launcher.scrape.BatchScrape.stop()
            com.goldenageretro.launcher.scrape.BatchScrape.dismiss()
            three.forEach { java.io.File(context.filesDir, "scraped/${it.gameId}").deleteRecursively() }
            instrumentation.runOnMainSync { three.forEach { com.goldenageretro.launcher.art.GameArt.shared(context).changed(it.gameId.toString()) } }
            runBlocking { credentials.observe(); credentials.finish() }
        }
    }

    /** A long press on a platform opens its menu; Hide platform hides every game on it, and Hidden holds them (no file touched). */
    @Test fun aPlatformsMenuHidesThePlatform() {
        val (total, platforms) = shelf()
        ui.waitUntil(20_000) { present(text(R.string.browser_shown, "48", numbers.format(total))) }
        val entry = platforms.first { it.platformId != null }
        val name = com.goldenageretro.persistence.SearchLibrary.systemName(entry.platformId!!)
        try {
            val pullDown = text(R.string.browser_change_platform, "").trim()
            // The platform's row: its name with its count (a card also names the system).
            val row = androidx.compose.ui.test.hasText(name) and androidx.compose.ui.test.hasText(numbers.format(entry.games)) and hasClickAction()
            if (present(pullDown)) {
                ui.onAllNodesWithText(pullDown, substring = true).filter(hasClickAction()).onFirst().performClick()
                ui.waitUntil(10_000) { ui.onAllNodes(row).fetchSemanticsNodes().isNotEmpty() }
            }
            ui.onAllNodes(row).onFirst().performTouchInput { longClick() }
            waitFor("the platform's enabled menu") { present(text(R.string.freeart_batch)) &&
                ui.onAllNodesWithText(text(R.string.batch_hide_platform)).filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
            press(text(R.string.batch_hide_platform))
            // Each game through the store's revision-checked write: a 1,000-game platform takes a while, measured here.
            val started = System.currentTimeMillis()
            ui.waitUntil(300_000) { runBlocking { LibraryShelf.open(context).hidden() } >= entry.games }
            android.util.Log.i("GoldenageTest", "hid ${entry.games} games in ${System.currentTimeMillis() - started} ms")
            // With the only platform hidden, the page says every game is hidden and opens Hidden, never "add game folders".
            if (platforms.count { it.platformId != null } == 1) {
                waitFor("the all-hidden line") { present(text(R.string.browser_all_hidden)) }
                assertTrue("it never asks to add folders", !present(text(R.string.browser_add_folders)))
                press(text(R.string.browser_open_hidden))
                waitFor("the hidden games") { ui.onAllNodes(hasContentDescription(text(R.string.browser_open_game, ""), substring = true)).fetchSemanticsNodes().isNotEmpty() }
            } else waitFor("the Hidden row") { present(text(R.string.browser_hidden_row)) }
        } catch (failure: AssertionError) {
            captureFailure("platform-menu-failure933", failure)
        } finally {
            runBlocking {
                val shelf = LibraryShelf.open(context)
                LibraryShelf.every(context, LibraryBrowseScope.LOCAL_HIDDEN, null).forEach { shelf.hide(it, false) }
            }
        }
    }

    /** Exactly [label] on screen (no longer count that merely contains it), and the same with a click action. */
    private fun shown(label: String) = ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    private fun clickable(label: String) = ui.onAllNodesWithText(label).filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty()

    /** Select from the first card's options (baseline 399 moved it there from the footer), back in the page's own window. */
    private fun selectFromTheOptions() {
        ui.onAllNodes(hasContentDescription(text(R.string.browser_open_game, ""), substring = true)).onFirst()
            .performTouchInput { longClick() }
        waitFor("Select in the game's options") { clickable(text(R.string.batch_select)) }
        press(text(R.string.batch_select))
        waitFor("the options closed") { !clickable(text(R.string.batch_select)) }
        ui.waitUntil(15_000) { ui.activity.window.decorView.hasWindowFocus() }
    }

    /**
     * Select, entered from a card's options as the app now does (baseline 399), puts a tick box on every card; a touch
     * ticks one and the bar counts it; Done ends picking, and the durable draft is still there when Select opens again
     * (IMPLEMENTATION-BASELINE-266, 399, 505; INV-89, INV-118, INV-129).
     */
    @Test fun selectTicksCardsAndTheBarCountsThem() {
        val (total, _) = shelf()
        ui.waitUntil(20_000) { present(text(R.string.browser_shown, "48", numbers.format(total))) }
        val none = context.resources.getQuantityString(R.plurals.batch_selected, 0, "0")
        val one = context.resources.getQuantityString(R.plurals.batch_selected, 1, "1")
        selectFromTheOptions()
        waitFor("the selection bar") { shown(none) || clickable(text(R.string.selection266_clear)) }
        if (!shown(none)) {
            // The draft is durable (baseline 266): one an earlier run kept is cleared, and picking starts again from zero.
            press(text(R.string.selection266_clear))
            waitFor("the kept selection cleared") { shown(none) }
            press(text(R.string.batch_done))
            waitFor("picking ended") { !shown(none) }
            selectFromTheOptions()
            waitFor("the selection bar") { shown(none) }
        }
        ui.onAllNodes(hasContentDescription(text(R.string.browser_open_game, ""), substring = true)).onFirst().performClick()
        waitFor("one ticked") { shown(one) }
        // A ticked card keeps its name where its picture would be (found on the Odin recording 2026-09-28: the name vanished).
        val first = GameTitles.split(runBlocking { LibraryShelf.every(context, LibraryBrowseScope.LIBRARY_VISIBLE, null) }.first().title ?: "").first
        assertTrue("the ticked card still shows $first", ui.onAllNodesWithText(first).fetchSemanticsNodes().isNotEmpty())
        assertTrue("the view did not open while picking", !present(text(R.string.view_keys)))
        // INV-568: Done is a whole physical target inside the footer's own viewport before its one activation.
        // positionInRoot plus layout size is UNCLIPPED; boundsInRoot/boundsInWindow can hide an off-screen remainder.
        val done = ui.onAllNodesWithText(text(R.string.batch_done)).filter(hasClickAction()).onFirst().fetchSemanticsNode()
        var scrollParent = done.parent
        while (scrollParent != null && !scrollParent.config.contains(
                androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange)) scrollParent = scrollParent.parent
        val footerViewport = checkNotNull(scrollParent) { "Done has no containing vertical-scroll viewport" }
        val doneLeft = done.positionInRoot.x
        val doneTop = done.positionInRoot.y
        val doneRight = doneLeft + done.size.width
        val doneBottom = doneTop + done.size.height
        val footerLeft = footerViewport.positionInRoot.x
        val footerTop = footerViewport.positionInRoot.y
        val footerRight = footerLeft + footerViewport.size.width
        val footerBottom = footerTop + footerViewport.size.height
        val edge = 1f // existing LibraryChromeHarness.EDGE_PX tolerance
        assertTrue("Done and its footer viewport have positive layout sizes",
            done.size.width > 0 && done.size.height > 0 && footerViewport.size.width > 0 && footerViewport.size.height > 0)
        assertTrue("Done's whole unclipped height $doneTop..$doneBottom lies inside footer $footerTop..$footerBottom",
            doneTop >= footerTop - edge && doneBottom <= footerBottom + edge)
        assertTrue("Done's whole unclipped width $doneLeft..$doneRight lies inside footer $footerLeft..$footerRight",
            doneLeft >= footerLeft - edge && doneRight <= footerRight + edge)
        press(text(R.string.batch_done))
        waitFor("picking ended and the count back") { !shown(one) && present(text(R.string.browser_shown, "48", numbers.format(total))) }
        // Done keeps the draft (baseline 266): Select again shows the same tick, and Clear leaves the next run at zero.
        selectFromTheOptions()
        waitFor("the kept tick") { shown(one) }
        press(text(R.string.selection266_clear))
        waitFor("the selection cleared") { shown(none) }
        press(text(R.string.batch_done))
        waitFor("picking ended") { !shown(none) }
    }

    /**
     * INV-873: once the scan's content-hash pass has ended, the scan's finish carries the store's current stamp, so the
     * Library's first look after both reads its page once, with no proof-only re-read to close what was opened.
     */
    @Test fun aProofOnlyRefreshRetiresTheRealGridUntilTheNewQueryWins() {
        val label = runBlocking { LibraryShelf.every(context, LibraryBrowseScope.LIBRARY_VISIBLE, null) }
            .mapNotNull { it.title }.first { GameTitles.split(it).first == "Game 42" }
        val cards = LibraryCardNames(context).naming(R.string.card_play_game, label)
        ui.onNodeWithContentDescription("search").performTextInput("Game 42")
        waitFor("the search result") { ui.onAllNodes(cards).fetchSemanticsNodes().isNotEmpty() }
        val verifying = text(R.string.browser_verifying_results)
        val keyboard = WindowInsetsCompat.Type.ime()
        ui.runOnIdle {
            val host = ui.activity
            host.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(host.window.decorView.windowToken, 0)
        }
        waitFor("the keyboard has closed") {
            ViewCompat.getRootWindowInsets(ui.activity.window.decorView)?.isVisible(keyboard) == false
        }
        val priorTouchMode = ui.runOnIdle { ui.activity.window.decorView.isInTouchMode }
        try {
            // Like actual D-pad navigation on API 30+, send one D-pad key after clearing touch mode so an
            // already-focused window leaves touch mode before requesting keyboard focus (AppsDeviceBoundaryTest).
            instrumentation.setInTouchMode(false)
            instrumentation.waitForIdleSync()
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
            instrumentation.waitForIdleSync()
            ui.waitForIdle()
            ui.waitUntil(10_000) { ui.runOnIdle { ui.activity.hasWindowFocus() && !ui.activity.window.decorView.isInTouchMode } }
            val openCard = ui.onAllNodes(
                hasContentDescription(text(R.string.browser_open_game, ""), substring = true) and
                    SemanticsMatcher.keyIsDefined(SemanticsActions.RequestFocus), useUnmergedTree = true).onFirst()
            openCard.performSemanticsAction(SemanticsActions.RequestFocus)
            ui.waitForIdle()
            openCard.assertIsFocused()
            val verification = checkNotNull(proof)

            fun changeOnlyAliasProof() = runBlocking {
                val grant = context.contentResolver.persistedUriPermissions.single {
                    it.isReadPermission && it.uri.authority == ScanFixtureProvider.AUTHORITY
                }.uri
                val folder = LibraryFolderSelection.open(context).folders().single { it.name == ScanFixtureProvider.TITLE }
                val document = "${ScanFixtureProvider.ROOT}/System 0/Game 42.gbc"
                val uri = DocumentsContract.buildDocumentUriUsingTree(grant, document)
                val fields = arrayOf(DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                val (bytes, modified) = checkNotNull(context.contentResolver.query(uri, fields, null, null, null)).use {
                    check(it.moveToFirst())
                    it.getLong(0) to it.getLong(1)
                }
                val contents = checkNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() }
                assertEquals(bytes, contents.size.toLong())
                val digest = MessageDigest.getInstance("SHA-256").digest(contents).joinToString("") { "%02x".format(it) }
                assertTrue(GameContentHashes.open(context).record(
                    ContentHashTarget(folder.id, document, grant.toString(), "Game 42.gbc", bytes, modified), digest))
            }

            checkNotNull(proof).holdQueries().use {
                changeOnlyAliasProof()
                waitFor("the in-browser verification picture") { present(verifying) }
                ui.onNodeWithTag(BROWSER_GRID).assertDoesNotExist()
                assertTrue("there are no live Play nodes while verifying", ui.onAllNodes(cards).fetchSemanticsNodes().isEmpty())
                val keyCount = verification.previewKeys
                instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
                waitFor("the D-pad key reached the Activity during verification", 2_000) { verification.previewKeys > keyCount }
                waitFor("controller input retires the picture before expiry", 2_000) { !present(verifying) }
                ui.onNodeWithTag(BROWSER_GRID).assertDoesNotExist()
                assertFalse("no Details or Options opened", present(text(R.string.view_keys)))
            }
            waitFor("the verified results return") { ui.onAllNodes(cards).fetchSemanticsNodes().isNotEmpty() }

            checkNotNull(proof).holdQueries().use {
                changeOnlyAliasProof()
                waitFor("a second proof refresh") { present(verifying) }
                waitFor("the preview expires during the held query", 12_000) { !present(verifying) }
                ui.onNodeWithTag(BROWSER_GRID).assertDoesNotExist()
            }
            waitFor("only the new occurrence restores the grid") { ui.onAllNodes(cards).fetchSemanticsNodes().isNotEmpty() }
        } finally {
            instrumentation.setInTouchMode(priorTouchMode)
            instrumentation.waitForIdleSync()
        }
    }

    @Test fun theHashPassLeavesTheScansFinishAtTheStoresStamp() {
        val read = runBlocking { LibraryShelf.open(context).changeStamp() }
        assertTrue("the library's change stamp is readable", read is LibraryChangeRead.Current)
        assertEquals("the finish's reset checkpoint is the stamp after the hash pass",
            (read as LibraryChangeRead.Current).stamp, ScanSession.finished.value?.resetCheckpoint)
    }

    /** Long press, Hide (Doug, 2026-09-27): the game leaves the list for Hidden, and Show game again brings it back. */
    @Test fun longPressHidesAGameAndHiddenShowsItAgain() {
        val (total, _) = shelf()
        ui.waitUntil(20_000) { present(text(R.string.browser_shown, "48", numbers.format(total))) }
        ui.onAllNodes(hasContentDescription(text(R.string.browser_open_game, ""), substring = true)).onFirst()
            .performTouchInput { longClick() }
        ui.waitUntil(10_000) { present(text(R.string.browser_hide)) }
        press(text(R.string.browser_hide))
        ui.waitUntil(20_000) { present(text(R.string.browser_shown, "48", numbers.format(total - 1))) }
        assertEquals(1L, runBlocking { LibraryShelf.open(context).hidden() })
        choosePlatform(text(R.string.browser_hidden_row))
        ui.waitUntil(20_000) { present(text(R.string.browser_shown, "1", "1")) }
        ui.onAllNodes(hasContentDescription(text(R.string.browser_open_game, ""), substring = true)).onFirst()
            .performTouchInput { longClick() }
        ui.waitUntil(10_000) { present(text(R.string.browser_show_again)) }
        press(text(R.string.browser_show_again))
        ui.waitUntil(20_000) { runBlocking { LibraryShelf.open(context).hidden() } == 0L }
    }

    /**
     * IA-04 (baseline 650): a drag that begins on a cover scrolls the list and never opens, favorites or hides that game.
     */
    @Test fun aDragThatStartsOnACoverNeverOpensFavoritesOrHidesIt() {
        val (total, _) = shelf()
        ui.waitUntil(20_000) { present(text(R.string.browser_shown, "48", numbers.format(total))) }
        val favorites = runBlocking { LibraryShelf.open(context).favorites() }
        val hidden = runBlocking { LibraryShelf.open(context).hidden() }
        ui.onAllNodes(hasContentDescription(text(R.string.browser_open_game, ""), substring = true)).onFirst()
            .performTouchInput { swipeUp(startY = centerY, endY = top - 400f, durationMillis = 300) }
        ui.waitForIdle()
        assertFalse("a drag never opens the game", present(text(R.string.view_keys)))
        assertFalse("a drag never opens the long-press menu", present(text(R.string.browser_hide)))
        assertEquals(favorites, runBlocking { LibraryShelf.open(context).favorites() })
        assertEquals(hidden, runBlocking { LibraryShelf.open(context).hidden() })
    }

    /**
     * The approved phone design at a phone's upright width (the API 30 emulator, 392 dp): the platforms in a pull-down that
     * changes the list and closes, one card per row filling the width, and nothing wider than the screen (INV-175).
     */
    @Test fun aPhoneHeldUprightGetsThePhoneLayout() {
        val (total, platforms) = shelf()
        waitFor("the library") { present(text(R.string.browser_shown, "48", numbers.format(total))) }
        val width = ui.onMainRoot().fetchSemanticsNode().size.width
        org.junit.Assume.assumeTrue("a narrow window", with(ui.density) { width.toDp() } < NARROW)
        capture("phone-list")
        val button = text(R.string.browser_change_platform, "").trim()
        ui.onAllNodesWithText(button, substring = true).filter(hasClickAction()).onFirst().performClick()
        waitFor("the pull-down") { present(text(R.string.browser_favorites_row)) && present(text(R.string.browser_all_platforms)) }
        capture("phone-platforms")
        val system = platforms.first { it.platformId != null }
        val name = com.goldenageretro.persistence.SearchLibrary.systemName(requireNotNull(system.platformId))
        // The pull-down's row (the name with its count), not a card that also names the system.
        ui.onAllNodes(androidx.compose.ui.test.hasText(name) and androidx.compose.ui.test.hasText(numbers.format(system.games)) and hasClickAction())
            .onFirst().performClick()
        waitFor("the pull-down to close on the choice") { !present(text(R.string.browser_platforms)) }
        waitFor("the list for $name") { present(text(R.string.browser_shown, "48", numbers.format(system.games))) && present(name) }
        val card = ui.onAllNodes(hasContentDescription(text(R.string.browser_open_game, ""), substring = true)).onFirst().fetchSemanticsNode()
        assertTrue("one card fills the width: ${card.size.width} of $width", card.size.width > width * 0.8)
        // The next card shows below the first, so the list plainly scrolls (the approved phone render).
        assertTrue("a card is shorter than the list: ${card.size.height}", ui.onAllNodes(hasContentDescription(text(R.string.browser_open_game, ""),
            substring = true)).fetchSemanticsNodes().size >= 2)
        ui.onAllNodes(hasContentDescription(text(R.string.card_play_game, ""), substring = true) and hasClickAction()).fetchSemanticsNodes()
            .forEach { assertTrue("Play inside the screen", it.positionInRoot.x + it.size.width <= width) }
    }

    /** Saves the screen to the test app's files, for review beside the approved render. */
    private fun capture(name: String) {
        ui.waitForIdle()
        Thread.sleep(CAPTURE_SETTLE_MS) // a dialog fades in after the frame that shows it
        val shot = instrumentation.uiAutomation.takeScreenshot() ?: return
        // The app's own files (read back with run-as on the disposable emulator).
        val dir = java.io.File(context.filesDir, "captures").apply { mkdirs() }
        java.io.FileOutputStream(java.io.File(dir, "$name.png")).use { shot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Play goes through the launcher: sent to an emulator, or a plain reason on the page; never nothing (INV-183). */
    @Test fun playGoesThroughTheLauncher() {
        val (total, _) = shelf()
        ui.waitUntil(20_000) { present(text(R.string.browser_shown, "48", numbers.format(total))) }
        // The card's own Play button (a clickable node named Play <game>), not the card, which opens the game view.
        // A real tap: on the phone layout the card is wide enough for its Play button (found 2026-09-27: at under 100 dp a
        // simulated tap missed it).
        ui.onAllNodes(hasContentDescription(text(R.string.card_play_game, ""), substring = true) and hasClickAction()).onFirst().performClick()
        // Every reason Play can give, as the launcher words them (VoicePanel.launchMessage), or the emulator in front.
        val reasons = listOf(R.string.launch_no_emulator, R.string.launch_not_in_library, R.string.launch_folder_unavailable,
            R.string.launch_refused, R.string.launch_needs_device_storage, R.string.launch_chosen_missing, R.string.launch_unavailable)
            .map(::reasonText)
        waitFor("a launch or its reason") {
            reasons.any { present(it) } || ui.activityRule.scenario.state != androidx.lifecycle.Lifecycle.State.RESUMED
        }
    }
}

private const val CAPTURE_SETTLE_MS = 600L
