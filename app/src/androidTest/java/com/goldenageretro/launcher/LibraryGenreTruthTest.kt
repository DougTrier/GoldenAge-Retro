/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.Modifier
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.GenreSearchCoverage
import com.goldenageretro.persistence.LibraryGenreStatus
import com.goldenageretro.persistence.SearchInterpreter
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.SearchLibraryRead
import com.goldenageretro.persistence.SearchMatcher
import com.goldenageretro.persistence.SearchPool
import com.goldenageretro.theme.ThemeResolver
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import android.graphics.Bitmap
import java.io.File

/** Current431 Library genre truth over a unique real store, never a recognizer or personal-library fixture. */
@RunWith(AndroidJUnit4::class)
class LibraryGenreTruthTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private var fixture: GenreEditorFixture? = null

    @After fun releaseOwnedStore() {
        ui.runOnUiThread { ui.activity.setContent { } }
        ui.waitForIdle()
        fixture?.close()
    }

    private fun owned(): GenreEditorFixture = GenreEditorFixture(3).also { fixture = it }

    private fun choose(owned: GenreEditorFixture, index: Int, ids: List<String>) {
        val workspace = owned.workspace()
        val session = owned.session(workspace, index)
        owned.main { session.choose(ids) }
        val stored = owned.settled(session).stored
        assertEquals("actual durable genre write", LibraryGenreStatus.KEPT, stored.status)
        assertEquals(ids, stored.durable)
        owned.clearWorkspace(workspace)
    }

    private fun expected(owned: GenreEditorFixture, words: String, ids: List<String>, missing: Int?) {
        val read = runBlocking { SearchLibrary.read(owned.context) }
        assertTrue("canonical reader prerequisite: $read", read is SearchLibraryRead.Ready)
        val games = (read as SearchLibraryRead.Ready).games
        assertEquals(3, games.size)
        val pool = SearchPool(games)
        val parsed = SearchInterpreter.parse(words, pool)
        assertEquals("shared matcher establishes actual expected IDs", ids,
            SearchMatcher.all(parsed, pool).map { it.game.gameId })
        val coverage = GenreSearchCoverage.of(parsed, games)
        if (missing == null) assertEquals(GenreSearchCoverage.Coverage.NotAsked, coverage)
        else assertEquals(GenreSearchCoverage.Coverage.Counted(3, missing), coverage)
    }

    private fun show(owned: GenreEditorFixture, words: String) {
        owned.publishUnified()
        ui.runOnUiThread {
            ui.activity.setContent {
                CompositionLocalProvider(LocalContext provides owned.context,
                    LocalActivityResultRegistryOwner provides ui.activity) {
                    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                        LibraryBrowser(theme, restore = LocalReturn("LIBRARY", "", words,
                            heard = true, scope = LocalSearchScope.GAMES), onOpenFolders = {})
                    }
                }
            }
        }
        ui.waitUntil(30_000) {
            ui.onAllNodes(hasContentDescription("search"), useUnmergedTree = true).fetchSemanticsNodes()
                .singleOrNull()?.config?.getOrNull(SemanticsProperties.EditableText)?.text == words
        }
    }

    private fun visible(label: String): Boolean = ui.onAllNodes(hasText(label)).fetchSemanticsNodes().isNotEmpty()

    private fun await(label: String) {
        try {
            ui.waitUntil(30_000) { visible(label) }
        } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            val labels = ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
                .fetchSemanticsNodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                .map { it.text }
            throw AssertionError("expected current Library '$label'; observed $labels", failure)
        }
    }

    @Test fun aDurableChildGenreFindsItsExactCardAndReportsMissingMetadata() {
        val owned = owned()
        choose(owned, 0, listOf("kart-racing"))
        choose(owned, 1, emptyList())
        val words = "racing games"
        expected(owned, words, listOf(owned.games[0].gameId.toString()), 2)
        show(owned, words)
        await("1 game found")
        assertEquals(1, ui.onAllNodes(hasText(checkNotNull(owned.games[0].title))).fetchSemanticsNodes().size)
        // Effective known-empty is not missing; the independent legacy reader expectation above remains two.
        await(owned.context.resources.getQuantityString(R.plurals.voice_genre_some_missing, 1, "1"))
    }

    @Test fun anAllMissingGenreQueryExplainsUnknownMetadataInsteadOfNoMatch() {
        val owned = owned()
        val words = "racing games"
        expected(owned, words, emptyList(), 3)
        show(owned, words)
        await(owned.context.getString(R.string.voice_genre_none))
        await(owned.context.resources.getQuantityString(R.plurals.voice_genre_all_missing, 3, "3"))
        assertEquals(0, ui.onAllNodes(hasText(owned.context.getString(R.string.browser_no_matches, words)))
            .fetchSemanticsNodes().size)
    }

    @Test fun anOrdinaryUniqueTitleRetainsItsCardWithoutAGenreWarning() {
        val owned = owned()
        val words = "Harbor 00"
        expected(owned, words, listOf(owned.games[0].gameId.toString()), null)
        show(owned, words)
        await("1 game found")
        assertEquals(1, ui.onAllNodes(hasText(checkNotNull(owned.games[0].title))).fetchSemanticsNodes().size)
        assertEquals(0, ui.onAllNodes(hasText(owned.context.getString(R.string.voice_genre_none)))
            .fetchSemanticsNodes().size)
    }

    @Test fun aDurableGenreEditRefreshesCardsWithoutClearingHeardWords() {
        val owned = owned()
        choose(owned, 0, listOf("kart-racing"))
        val words = "racing games"
        show(owned, words)
        await("1 game found")
        choose(owned, 0, listOf("puzzle"))
        await(owned.context.getString(R.string.browser_no_matches, words))
        assertEquals(words, ui.onAllNodes(hasContentDescription("search"), useUnmergedTree = true)
            .fetchSemanticsNodes().single().config.getOrNull(SemanticsProperties.EditableText)?.text)
        assertEquals(0, ui.onAllNodes(hasText(checkNotNull(owned.games[0].title))).fetchSemanticsNodes().size)
        choose(owned, 0, listOf("racing"))
        await("1 game found")
        assertEquals(1, ui.onAllNodes(hasText(checkNotNull(owned.games[0].title))).fetchSemanticsNodes().size)
    }

    @Test fun anOpenGameWindowSurvivesAGenreEditAndRefreshesAfterClose() {
        val owned = owned()
        choose(owned, 0, listOf("racing"))
        val words = "racing games"
        show(owned, words)
        await("1 game found")
        ui.onNode(hasText(checkNotNull(owned.games[0].title))).performClick()
        val close = hasContentDescription(owned.context.getString(R.string.view_close))
        ui.waitUntil(30_000) { ui.onAllNodes(close, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        val windowControl = ui.onAllNodes(close, useUnmergedTree = true).fetchSemanticsNodes().single().id
        choose(owned, 0, listOf("puzzle"))
        ui.waitForIdle()
        assertEquals("same game window still owns input", windowControl,
            ui.onAllNodes(close, useUnmergedTree = true).fetchSemanticsNodes().single().id)
        ui.onNode(close, useUnmergedTree = true).performClick()
        await(owned.context.getString(R.string.browser_no_matches, words))
        assertEquals(words, ui.onAllNodes(hasContentDescription("search"), useUnmergedTree = true)
            .fetchSemanticsNodes().single().config.getOrNull(SemanticsProperties.EditableText)?.text)
    }

    private fun captureOwnedVisual(name: String) {
        ui.waitForIdle()
        val directory = File(ui.activity.cacheDir, "genre431-visuals")
        check(directory.mkdirs() || directory.isDirectory)
        val file = File(directory, name)
        check(!file.exists()) { "Visual history must not be overwritten" }
        val bitmap = checkNotNull(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        try { file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
        finally { bitmap.recycle() }
    }

    @Test fun typedGenreUsesTheSameCardsAndMissingMetadataAsHeardWords() {
        val owned = owned()
        choose(owned, 2, listOf("kart-racing"))
        show(owned, "Harbor 00")
        await(checkNotNull(owned.games[0].title))
        val words = "racing games"
        ui.onNode(hasContentDescription("search"), useUnmergedTree = true).performTextReplacement(words)
        await(checkNotNull(owned.games[2].title))
        await("1 game found")
        assertEquals(0, ui.onAllNodes(hasText(checkNotNull(owned.games[0].title))).fetchSemanticsNodes().size)
        await(owned.context.resources.getQuantityString(R.plurals.voice_genre_some_missing, 2, "2"))
        val notice = owned.context.resources.getQuantityString(R.plurals.voice_genre_some_missing, 2, "2")
        val noticeBounds = ui.onNode(hasText(notice)).fetchSemanticsNode().boundsInRoot
        val openPrefix = owned.context.getString(R.string.browser_open_game, "")
        val title = checkNotNull(owned.games[2].title)
        val openCard = SemanticsMatcher("the game's Open card, excluding its Play control") { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                .any { it.startsWith(openPrefix) && it.contains(title) }
        }
        val cardBounds = ui.onNode(openCard, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("genre notice reserves space above the card", noticeBounds.bottom <= cardBounds.top)
        captureOwnedVisual("typed-cards.png")
        choose(owned, 2, emptyList())
        // The explicit empty user choice is known; only the other two unknown games are missing.
        val emptyHeading = owned.context.getString(R.string.browser_no_matches, words)
        await(emptyHeading)
        await(owned.context.resources.getQuantityString(R.plurals.voice_genre_some_missing, 2, "2"))
        val missingNotice = owned.context.resources.getQuantityString(R.plurals.voice_genre_some_missing, 2, "2")
        assertTrue("missing details explanation cannot overlap its heading",
            ui.onNode(hasText(missingNotice)).fetchSemanticsNode().boundsInRoot.bottom <=
                ui.onNode(hasText(emptyHeading)).fetchSemanticsNode().boundsInRoot.top)
        captureOwnedVisual("known-empty-genre437.png")
    }
}
