/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.content.ContextWrapper
import android.content.res.AssetManager
import android.content.res.Resources
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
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
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryEffectiveGenreSearchInput
import com.goldenageretro.persistence.LibraryGenreStatus
import com.goldenageretro.persistence.ProviderStore
import com.goldenageretro.persistence.ScreenScraperGenreMap
import com.goldenageretro.persistence.SourceGenreControl
import com.goldenageretro.persistence.SourceGenreRequest
import com.goldenageretro.persistence.SourceGenreWrite
import com.goldenageretro.theme.ThemeResolver
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.FileNotFoundException
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/** Actual437 Library effective source results and refresh over a unique synthetic published store; no network. */
@RunWith(AndroidJUnit4::class)
class LibraryEffectiveGenreTruthTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private var fixture: GenreEditorFixture? = null
    private var sourceOwner: ProviderStore? = null

    @After fun releaseOwnedStore() {
        ui.runOnUiThread { ui.activity.setContent {} }
        ui.waitForIdle()
        runBlocking { sourceOwner?.close() }
        fixture?.close()
    }

    private fun owned() = GenreEditorFixture(3).also {
        fixture = it
        sourceOwner = ProviderStore.open(it.context, "goldenage-retro.db")
    }

    private fun preference(owned: GenreEditorFixture, enabled: Boolean) = runBlocking {
        val store = checkNotNull(sourceOwner)
        run {
            val source = store.sourceGenres()
            val before = source.state()
            val result = source.control(SourceGenreControl(before.generation, before.receiptEpoch,
                UUID.randomUUID(), before.sourceEpoch, before.providerRevision, enabled, 4_000))
            assertTrue("explicit source preference commits: $result", result is SourceGenreWrite.Durable)
        }
    }

    private fun source(owned: GenreEditorFixture, index: Int, ids: Set<Int>) = runBlocking {
        val store = checkNotNull(sourceOwner)
        run {
            val source = store.sourceGenres()
            val game = owned.games[index]
            val scope = checkNotNull(source.scope(game.gameId, game.identityLinkRevision))
            val result = source.set(SourceGenreRequest(scope, UUID.randomUUID(), ScreenScraperGenreMap.map(ids), 5_000))
            assertTrue("source observation commits: $result", result is SourceGenreWrite.Durable)
        }
    }

    private fun show(owned: GenreEditorFixture, words: String, renderContext: Context = owned.context) {
        owned.publishUnified()
        ui.runOnUiThread {
            ui.activity.setContent {
                CompositionLocalProvider(LocalContext provides renderContext,
                    LocalActivityResultRegistryOwner provides ui.activity) {
                    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                        LibraryBrowser(theme, restore = LocalReturn("LIBRARY", "", words,
                            heard = true, scope = LocalSearchScope.GAMES), onOpenFolders = {})
                    }
                }
            }
        }
        ui.waitUntil(30_000) { queryWords() == words }
    }

    private fun queryWords() = ui.onAllNodes(hasContentDescription("search"), useUnmergedTree = true)
        .fetchSemanticsNodes().singleOrNull()?.config?.getOrNull(SemanticsProperties.EditableText)?.text

    private fun await(label: String) {
        try { ui.waitUntil(30_000) { ui.onAllNodes(hasText(label)).fetchSemanticsNodes().isNotEmpty() } }
        catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            val observed = ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
                .fetchSemanticsNodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
            throw AssertionError("expected effective Library '$label'; observed $observed", failure)
        }
    }

    private fun card(owned: GenreEditorFixture, index: Int) = checkNotNull(owned.games[index].title)

    @Test fun aSourceOnlyCanonicalGenreFindsTheSameHeardAndTypedCard() {
        val owned = owned()
        preference(owned, true)
        source(owned, 0, setOf(2884))
        val words = "racing games"
        show(owned, words)
        await("1 game found")
        await(card(owned, 0))
        assertEquals(0, ui.onAllNodes(hasText(card(owned, 1))).fetchSemanticsNodes().size)
        val field = ui.onNode(hasContentDescription("search"), useUnmergedTree = true)
        field.performTextReplacement("Harbor 00")
        await(card(owned, 0))
        field.performTextReplacement(words)
        await("1 game found")
        await(card(owned, 0))
        assertEquals(words, queryWords())
        await(owned.context.resources.getQuantityString(R.plurals.voice_genre_some_missing, 2, "2"))
    }

    @Test fun aSourceOnlyObservationRefreshesCardsWithoutChangingTheUserAuthorityOrWords() {
        val owned = owned()
        preference(owned, true)
        source(owned, 0, setOf(2884))
        show(owned, "racing games")
        await("1 game found")
        val before = runBlocking { checkNotNull(LibraryEffectiveGenreSearchInput.authority(owned.context)) }
        source(owned, 0, emptySet())
        val after = runBlocking { checkNotNull(LibraryEffectiveGenreSearchInput.authority(owned.context)) }
        assertEquals(before.userRevision, after.userRevision)
        assertTrue(after.sourceRevision > before.sourceRevision)
        await(owned.context.getString(R.string.browser_no_matches, "racing games"))
        assertEquals("racing games", queryWords())
        assertEquals(0, ui.onAllNodes(hasText(card(owned, 0))).fetchSemanticsNodes().size)
        source(owned, 0, setOf(2884))
        await("1 game found")
        await(card(owned, 0))
    }

    @Test fun missingOfflineAssetUsesCurrentSourceAndRetriesWhenThePackReturns() {
        val owned = owned()
        preference(owned, true)
        source(owned, 0, setOf(2884))
        source(owned, 1, setOf(2884))
        val workspace = owned.workspace()
        val choice = owned.session(workspace, 1)
        owned.main { choice.choose(emptyList()) }
        val saved = owned.settled(choice).stored
        assertEquals(LibraryGenreStatus.KEPT, saved.status)
        assertEquals(emptyList<String>(), saved.durable)
        owned.clearWorkspace(workspace)

        val assetName = "verified-genres-v1.tsv"
        val packagedAssets = owned.context.assets
        assertTrue(packagedAssets.open(assetName).use { it.read() } >= 0)
        val systemAssets = Resources.getSystem().assets
        val missing = runCatching { systemAssets.open(assetName).use { it.read() } }
        assertTrue("system resources must omit the bundled pack: ${missing.exceptionOrNull()?.javaClass?.simpleName}",
            missing.exceptionOrNull() is FileNotFoundException)

        val assets = AtomicReference(systemAssets)
        val context = object : ContextWrapper(owned.context) {
            override fun getApplicationContext(): Context = this
            override fun getAssets(): AssetManager = assets.get()
        }
        val words = "racing games"
        show(owned, words, context)
        await("1 game found")
        await(card(owned, 0))
        assertEquals(0, ui.onAllNodes(hasText(card(owned, 1))).fetchSemanticsNodes().size)

        val base = runBlocking { checkNotNull(LibraryEffectiveGenreSearchInput.readUnified(context,
            LibraryBrowseScope.LIBRARY_VISIBLE, includeOffline = false)) }
        val parsed = base.interpret(words)
        val fallback = runBlocking { checkNotNull(LibraryEffectiveGenreSearchInput.refreshOffline(context, base, parsed)) }
        val matches = fallback.match(parsed)
        assertEquals(listOf(owned.games[0].gameId), matches.games.map { it.gameId })
        assertEquals(GenreSearchCoverage.Coverage.NotAsked, matches.coverage)
        assertNull(runBlocking { LibraryEffectiveGenreSearchInput.refreshOffline(context, base) })

        source(owned, 0, emptySet())
        assertNull("the old source revision must refuse the fallback",
            runBlocking { LibraryEffectiveGenreSearchInput.refreshOffline(context, base, parsed) })
        await(owned.context.getString(R.string.browser_genre_no_matches))
        await(owned.context.getString(R.string.browser_genre_coverage_pending))
        assertEquals(0, ui.onAllNodes(hasText(card(owned, 0))).fetchSemanticsNodes().size)

        assets.set(packagedAssets)
        source(owned, 0, setOf(2884))
        val current = runBlocking { checkNotNull(LibraryEffectiveGenreSearchInput.readUnified(context,
            LibraryBrowseScope.LIBRARY_VISIBLE, includeOffline = false)) }
        val verified = runBlocking { checkNotNull(LibraryEffectiveGenreSearchInput.refreshOffline(context, current)) }
        val recovered = verified.match(verified.interpret(words))
        assertEquals(listOf(owned.games[0].gameId), recovered.games.map { it.gameId })
        assertEquals(GenreSearchCoverage.Coverage.Counted(3, 1), recovered.coverage)
        await("1 game found")
        await(card(owned, 0))
        assertEquals(words, queryWords())
    }

    @Test fun anOpenGameWindowSurvivesSourceDisableAndRefreshesAfterClose() {
        val owned = owned()
        preference(owned, true)
        source(owned, 0, setOf(2884))
        show(owned, "racing games")
        await("1 game found")
        ui.onNode(hasText(card(owned, 0))).performClick()
        val close = hasContentDescription(owned.context.getString(R.string.view_close))
        ui.waitUntil(30_000) { ui.onAllNodes(close, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        val window = ui.onAllNodes(close, useUnmergedTree = true).fetchSemanticsNodes().single().id
        preference(owned, false)
        ui.waitForIdle()
        assertEquals(window, ui.onAllNodes(close, useUnmergedTree = true).fetchSemanticsNodes().single().id)
        assertEquals("racing games", queryWords())
        ui.onNode(close, useUnmergedTree = true).performClick()
        await(owned.context.getString(R.string.voice_genre_none))
        assertEquals("racing games", queryWords())
    }
}
