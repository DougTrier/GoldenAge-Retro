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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.hardware.Recognizer
import com.goldenageretro.hardware.TalkEffect
import com.goldenageretro.hardware.VoiceInput
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.ProviderStore
import com.goldenageretro.persistence.ScreenScraperGenreMap
import com.goldenageretro.persistence.ShelfWrite
import com.goldenageretro.persistence.SourceGenreControl
import com.goldenageretro.persistence.SourceGenreRequest
import com.goldenageretro.persistence.SourceGenreWrite
import com.goldenageretro.theme.ThemeResolver
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline455 actual global VoiceScreen over its production reader (no library hook) and a unique synthetic
 * GenreEditorFixture store. Words arrive as restored fixture input with no recognizer session: the available-input,
 * recognizer and effect sink are controlled, no microphone opens, and [VoiceScreen]'s onChosen seam replaces any launch.
 * This file deliberately uses only APIs that existed before baseline455, so Root can run it against the unchanged
 * production source first. It proves what the screen shows, not recognition, device layout or a live metadata lookup.
 */
@RunWith(AndroidJUnit4::class)
class EffectiveVoiceWiringTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private var fixture: GenreEditorFixture? = null
    private var sourceOwner: ProviderStore? = null
    private val effects = Collections.synchronizedList(mutableListOf<TalkEffect>())
    private val chosen = Collections.synchronizedList(mutableListOf<String>())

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

    private fun preference(enabled: Boolean) = runBlocking {
        val source = checkNotNull(sourceOwner).sourceGenres()
        val before = source.state()
        val result = source.control(SourceGenreControl(before.generation, before.receiptEpoch, UUID.randomUUID(),
            before.sourceEpoch, before.providerRevision, enabled, 4_000))
        assertTrue("explicit source preference commits: $result", result is SourceGenreWrite.Durable)
    }

    /** A source observation of ScreenScraper genre [ids] for fixture game [index], through the actual writer. */
    private fun source(owned: GenreEditorFixture, index: Int, ids: Set<Int>) = runBlocking {
        val source = checkNotNull(sourceOwner).sourceGenres()
        val game = owned.games[index]
        val scope = checkNotNull(source.scope(game.gameId, game.identityLinkRevision))
        val result = source.set(SourceGenreRequest(scope, UUID.randomUUID(), ScreenScraperGenreMap.map(ids), 5_000))
        assertTrue("source observation commits: $result", result is SourceGenreWrite.Durable)
    }

    /** Disposes any earlier composition, then shows the actual production VoiceScreen in the fixture's context. */
    private fun show(owned: GenreEditorFixture, words: String? = "racing games", returned: VoiceReturn? = null) {
        FrontWindow.require(ui.activity, "showing the effective-source Voice fixture")
        ui.runOnUiThread { ui.activity.setContent {} }
        ui.waitForIdle()
        ui.runOnUiThread {
            ui.activity.setContent {
                CompositionLocalProvider(LocalContext provides owned.context,
                    LocalActivityResultRegistryOwner provides ui.activity) {
                    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                        VoiceScreen(theme, permittedCheck = { true }, recognizerCheck = { Recognizer.OnDevice },
                            inputCheck = { VoiceInput.Available }, effects = { effects += it },
                            restoreQuery = words, returned = returned,
                            onChosen = { game, _ -> chosen += game.gameId }, onLookUpDetails = {})
                    }
                }
            }
        }
    }

    private fun present(text: String) = ui.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    private fun count(owned: GenreEditorFixture, n: Int) =
        owned.context.resources.getQuantityString(R.plurals.voice_count, n, "$n")
    private fun someMissing(owned: GenreEditorFixture, n: Int) =
        owned.context.resources.getQuantityString(R.plurals.voice_genre_some_missing, n, "$n")
    private fun allMissing(owned: GenreEditorFixture, n: Int) =
        owned.context.resources.getQuantityString(R.plurals.voice_genre_all_missing, n, "$n")
    private fun title(owned: GenreEditorFixture, index: Int) = checkNotNull(owned.games[index].title)

    private fun await(label: String) {
        try { ui.waitUntil(30_000) { present(label) } }
        catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            val observed = ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
                .fetchSemanticsNodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
            throw AssertionError("expected production voice '$label'; observed $observed", failure)
        }
    }

    private fun expectNothingStarted() {
        assertEquals("no launch, choice or microphone", emptyList<String>(), chosen.toList())
        assertTrue("no capture started", effects.none { it is TalkEffect.Start })
    }

    /** Root runs this first against the unchanged source: today's user-only voice input omits the source game. */
    @Test fun productionVoiceScreenFindsSourceOnlyRacingGame() {
        val owned = owned()
        preference(true)
        source(owned, 0, setOf(2884))
        show(owned)
        await(count(owned, 1))
        await(title(owned, 0))
        assertTrue("the two games without details are counted", present(someMissing(owned, 2)))
        assertEquals(0, ui.onAllNodes(hasText(title(owned, 1))).fetchSemanticsNodes().size)
        assertEquals(0, ui.onAllNodes(hasText(title(owned, 2))).fetchSemanticsNodes().size)
        expectNothingStarted()
    }

    @Test fun productionVoiceScreenCountsUnknownButNotAKnownEmptySet() {
        val owned = owned()
        preference(true)
        source(owned, 0, setOf(2884))
        source(owned, 1, emptySet())
        show(owned)
        await(count(owned, 1))
        await(title(owned, 0))
        assertTrue("only the one unknown game is missing", present(someMissing(owned, 1)))
        assertTrue(!present(someMissing(owned, 2)))
        expectNothingStarted()
    }

    @Test fun productionVoiceScreenLosesOnlySourceResultsWhenTheSourceIsDisabled() {
        val owned = owned()
        preference(true)
        source(owned, 0, setOf(2884))
        show(owned)
        await(count(owned, 1))
        await(title(owned, 0))
        preference(false)
        show(owned)
        await(owned.context.getString(R.string.voice_genre_none))
        assertTrue("every game is unknown again", present(allMissing(owned, 3)))
        assertEquals(0, ui.onAllNodes(hasText(title(owned, 0))).fetchSemanticsNodes().size)
        expectNothingStarted()
    }

    @Test fun productionReturnedGameIsFoundByIdentityAndAHiddenOneIsNot() {
        val owned = owned()
        val game = owned.games[0]
        show(owned, words = null, returned = VoiceReturn("launch-455", game.gameId.toString(), ""))
        await(owned.context.getString(R.string.voice_returned))
        await(title(owned, 0))
        assertEquals(ShelfWrite.Saved, runBlocking { LibraryShelf.open(owned.context).hide(game, true) })
        show(owned, words = null, returned = VoiceReturn("launch-455b", game.gameId.toString(), ""))
        await(owned.context.getString(R.string.voice_return_missing))
        assertEquals(0, ui.onAllNodes(hasText(title(owned, 0))).fetchSemanticsNodes().size)
        expectNothingStarted()
    }
}
