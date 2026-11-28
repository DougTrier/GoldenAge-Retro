/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline455 additive effective voice input over real published fixtures in disposable stores. Source and user
 * observations, hiding and folder removal go only through the existing typed writers; raw SQL appears only in the
 * existing Effective*Corrupt fixture helpers, which damage a disposable store on purpose. The
 * legacy user-only voice input ([SearchLibrary]) keeps its meaning. No personal data, network, vault key,
 * title-derived genre or launch authority. Expected sets are the fixture games each test chose, never reader output.
 */
@RunWith(AndroidJUnit4::class)
class LibraryEffectiveVoiceInputTest {
    private fun library(extra: Int = 2, roots: Int = 1, test: suspend (LibraryScanFixture, List<FlowGame>) -> Unit) =
        runBlocking {
            withLibraryScanFixture { fixture ->
                fixture.extraOrdinaryDocuments = extra
                fixture.roots(roots)
                publishLibrary(fixture)
                test(fixture, flowGames(fixture.store))
            }
        }

    /** One effective voice read over fresh single-use sessions of [store], which are always closed. */
    private suspend fun voice(store: DurableStore,
        boundary: suspend (SearchReadBoundary) -> Unit = {}): LibraryEffectiveVoiceRead {
        val catalog = LibraryBrowseCatalog.forTesting(store, "en-US")
        val inventory = LibraryBrowseCatalog.forTesting(store, "en-US")
        try {
            return LibraryEffectiveVoiceInput.read(catalog, inventory, LibraryShelf.forTesting(store), boundary)
        } finally { inventory.close(); catalog.close() }
    }

    private fun LibraryEffectiveVoiceRead.Ready.game(game: FlowGame): SearchGame =
        games.single { it.gameId == "${game.id}" }

    /** The shared interpreter and matcher over the input, as typed or already-heard words. */
    private fun matches(read: LibraryEffectiveVoiceRead.Ready, words: String): List<String> =
        SearchMatcher.all(SearchInterpreter.parse(words, read.games.map { it.title }), read.games).map { it.game.gameId }

    @Test fun aSourceOnlyRacingGameIsInTheVoiceInputWhileTheLegacyInputStaysUserOnly() = library { f, all ->
        assertTrue(all.size >= 3)
        val (racing, empty, unknown) = all
        effectiveEnable(f.store)
        effectiveSource(f.store, racing, setOf(2884))
        effectiveSource(f.store, empty, emptySet())
        val ready = flowShaped<LibraryEffectiveVoiceRead.Ready>(voice(f.store))
        assertEquals(all.map { "${it.id}" }, ready.games.map { it.gameId })
        assertEquals(all.map { it.id }.toSet(), ready.resolutions.keys)
        assertEquals(setOf("racing"), ready.game(racing).genreIds)
        val source = flowShaped<GenreProvenance.Resolution.Resolved>(ready.resolutions.getValue(racing.id))
        assertTrue(source.provenance is GenreProvenance.Provenance.Source)
        assertTrue("complete empty stays Resolved", ready.resolutions.getValue(empty.id) is GenreProvenance.Resolution.Resolved)
        assertEquals(emptySet<String>(), ready.game(empty).genreIds)
        assertEquals("unknown stays None", GenreProvenance.Resolution.None, ready.resolutions.getValue(unknown.id))
        assertEquals(listOf("${racing.id}"), matches(ready, "racing games"))
        val authority = LibraryBrowseCatalog.forTesting(f.store, "en-US").let { c ->
            try { checkNotNull(c.effectiveGenreAuthority()) } finally { c.close() }
        }
        assertEquals(authority, ready.authority)
        val legacy = flowShaped<SearchLibraryRead.Ready>(flowSearch(f.store))
        assertTrue("the legacy voice input keeps its user-only meaning", flowGenresOf(legacy, racing).isEmpty())
    }

    @Test fun aUserOverrideAndAnExplicitEmptyChoiceWinAndAKartChildMatchesRacing() = library(extra = 4) { f, all ->
        assertTrue(all.size >= 5)
        val (racing, overridden, emptied, kart, unknown) = all
        effectiveEnable(f.store)
        for (game in listOf(racing, overridden, emptied)) effectiveSource(f.store, game, setOf(2884))
        effectiveUser(f.store, overridden, listOf("puzzle"))
        effectiveUser(f.store, emptied, emptyList())
        effectiveUser(f.store, kart, listOf("kart-racing"))
        val ready = flowShaped<LibraryEffectiveVoiceRead.Ready>(voice(f.store))
        assertEquals(setOf("puzzle"), ready.game(overridden).genreIds)
        val chosenEmpty = flowShaped<GenreProvenance.Resolution.Resolved>(ready.resolutions.getValue(emptied.id))
        assertTrue("explicit empty is the user's own choice", chosenEmpty.provenance is GenreProvenance.Provenance.User)
        assertEquals(emptySet<String>(), chosenEmpty.genreIds)
        assertEquals(GenreProvenance.Resolution.None, ready.resolutions.getValue(unknown.id))
        assertEquals(setOf("${racing.id}", "${kart.id}"), matches(ready, "racing games").toSet())
        assertEquals(2, matches(ready, "racing games").size)
        assertEquals(listOf("${overridden.id}"), matches(ready, "puzzle games"))
    }

    @Test fun aHiddenGameStaysMarkedARemovedFolderLeavesAndTheVisibleCountIsExact() = library(roots = 2) { f, all ->
        val removedRoot = flowRootId(f.store, "root-1")
        val removed = flowRootGames(f.store, removedRoot)
        val kept = all.filter { "${it.id}" !in removed }
        assertTrue("both fixture folders have games", removed.isNotEmpty() && kept.size >= 2)
        val (hidden, racing) = kept
        effectiveEnable(f.store)
        effectiveSource(f.store, hidden, setOf(2884))
        effectiveSource(f.store, racing, setOf(2884))
        flowHide(f.store, hidden)
        // The actual folder-list writer, with a fictional provider that does no I/O and relates no folders.
        val folders = LibraryFolderScopes(f.store, FlowNoSubfolders)
        folders.remove(removedRoot)
        assertEquals("the typed writer removed exactly that folder", LibraryFolderScopeQueries.REMOVED,
            folders.roots().single { it.rootId == removedRoot }.availability)
        val ready = flowShaped<LibraryEffectiveVoiceRead.Ready>(voice(f.store))
        assertEquals("a removed folder's games are not input", kept.map { "${it.id}" }, ready.games.map { it.gameId })
        assertTrue("the hidden game stays in the input, marked", ready.game(hidden).hidden)
        assertEquals(setOf("racing"), ready.game(hidden).genreIds)
        assertEquals("a hidden racing game never matches", listOf("${racing.id}"), matches(ready, "racing games"))
        assertEquals((kept.size - 1).toLong(), ready.platforms.summary.visibleCount)
        assertEquals((kept.size - 1).toLong(), ready.platforms.groups.sumOf { it.games })
    }

    @Test fun aSourceOnlyRevocationAtAPageBoundaryRefusesTheWholeInput() = library(extra = 80) { f, all ->
        assertTrue("two or more effective batches", all.size > EffectiveGenreSearch.MAX_GAMES)
        val reference = checkNotNull(effectiveConnection(f.store))
        effectiveEnable(f.store)
        effectiveSource(f.store, all.last(), setOf(2884))
        val shared = LibraryBrowseCatalog.forTesting(f.store, "en-US").let { c -> try { c.genreStamp() } finally { c.close() } }
        var pages = 0
        val result = voice(f.store) { if (it == SearchReadBoundary.Page && pages++ == 0) effectiveSignOut(f.store, reference) }
        assertEquals(LibraryEffectiveVoiceRead.Refused(LibraryPlatformRefusal.UNAVAILABLE), result)
        assertEquals("the refused batch ended the read at the second page", 1, pages)
        val after = LibraryBrowseCatalog.forTesting(f.store, "en-US").let { c -> try { c.genreStamp() } finally { c.close() } }
        assertEquals("the revocation was source-only: the shared stamp did not move", shared, after)
    }

    @Test fun aSharedUserWriteAtAPageBoundaryRefusesTheWholeInput() = library(extra = 80) { f, all ->
        assertTrue(all.size > EffectiveGenreSearch.MAX_GAMES)
        var pages = 0
        val result = voice(f.store) { if (it == SearchReadBoundary.Page && pages++ == 0) effectiveUser(f.store, all.last(), listOf("racing")) }
        assertEquals(LibraryEffectiveVoiceRead.Refused(LibraryPlatformRefusal.UNAVAILABLE), result)
        assertEquals(1, pages)
    }

    /**
     * Two independent disposable libraries (C2): a sign-out clears the credential reference, so the observation case
     * must not reuse that signed-out store. Each library gets its own typed configuration, opt-in and observation
     * before its own final-boundary mutation; nothing is reset, re-signed or bypassed.
     */
    @Test fun sourceOnlyChangesAtTheFinalBoundaryRefuse() {
        library { f, all ->
            assertTrue(all.size <= EffectiveGenreSearch.MAX_GAMES)
            val reference = checkNotNull(effectiveConnection(f.store))
            effectiveEnable(f.store)
            effectiveSource(f.store, all.first(), setOf(2884))
            val revoked = voice(f.store) { if (it == SearchReadBoundary.Final) effectiveSignOut(f.store, reference) }
            assertEquals(LibraryEffectiveVoiceRead.Refused(LibraryPlatformRefusal.UNAVAILABLE), revoked)
        }
        library { f, all ->
            assertTrue(all.size <= EffectiveGenreSearch.MAX_GAMES && all.size >= 2)
            checkNotNull(effectiveConnection(f.store))
            effectiveEnable(f.store)
            effectiveSource(f.store, all.first(), setOf(2884))
            val markers = LibraryBrowseCatalog.forTesting(f.store, "en-US")
            try {
                val effectiveBefore = checkNotNull(markers.effectiveGenreAuthority())
                val userBefore = markers.genreAuthority()
                var committed: SourceGenreWrite.Durable? = null
                val observed = voice(f.store) {
                    if (it == SearchReadBoundary.Final) committed = effectiveSource(f.store, all[1], setOf(2884))
                }
                assertEquals(LibraryEffectiveVoiceRead.Refused(LibraryPlatformRefusal.UNAVAILABLE), observed)
                assertTrue("the final-boundary observation really committed", committed != null)
                val effectiveAfter = checkNotNull(markers.effectiveGenreAuthority())
                assertTrue("the independent source marker advanced",
                    effectiveAfter.sourceRevision > effectiveBefore.sourceRevision)
                assertEquals("the user marker did not move", userBefore, markers.genreAuthority())
                assertEquals("only the source marker changed", effectiveBefore.copy(sourceRevision = effectiveAfter.sourceRevision),
                    effectiveAfter)
            } finally { markers.close() }
        }
    }

    /** [sourced] has only a source racing observation; [chosen] also has the user's own kart-racing choice. */
    private suspend fun sourcedAndChosen(f: LibraryScanFixture, sourced: FlowGame, chosen: FlowGame) {
        effectiveEnable(f.store)
        effectiveSource(f.store, sourced, setOf(2884))
        effectiveSource(f.store, chosen, setOf(2884))
        effectiveUser(f.store, chosen, listOf("kart-racing"))
        assertEquals("both match before revocation", setOf("${sourced.id}", "${chosen.id}"),
            matches(flowShaped(voice(f.store)), "racing games").toSet())
    }

    @Test fun sourceDisableRemovesOnlySourceGenres() = library { f, all ->
        val (sourced, chosen) = all
        sourcedAndChosen(f, sourced, chosen)
        assertTrue("source opt-out commits", effectivePreference(f.store, false) is SourceGenreWrite.Durable)
        val disabled = flowShaped<LibraryEffectiveVoiceRead.Ready>(voice(f.store))
        assertEquals(GenreProvenance.Resolution.None, disabled.resolutions.getValue(sourced.id))
        assertEquals("the user's choice survives opt-out", setOf("kart-racing"), disabled.game(chosen).genreIds)
        assertEquals(listOf("${chosen.id}"), matches(disabled, "racing games"))
    }

    @Test fun signOutRemovesOnlySourceGenres() = library { f, all ->
        val (sourced, chosen) = all
        val reference = checkNotNull(effectiveConnection(f.store))
        sourcedAndChosen(f, sourced, chosen)
        effectiveSignOut(f.store, reference)
        val signedOut = flowShaped<LibraryEffectiveVoiceRead.Ready>(voice(f.store))
        assertEquals(GenreProvenance.Resolution.None, signedOut.resolutions.getValue(sourced.id))
        assertEquals("the user's choice survives sign-out", setOf("kart-racing"), signedOut.game(chosen).genreIds)
        assertEquals(listOf("${chosen.id}"), matches(signedOut, "racing games"))
    }

    @Test fun malformedSourceDataOrMarkersRefuseAndNeverBecomeEmpty() = library { f, all ->
        val game = all.first()
        effectiveEnable(f.store)
        effectiveSource(f.store, game, setOf(2884))
        effectiveUser(f.store, game, listOf("puzzle"))
        effectiveCorruptSource(f.store, game, "mappingVersion=99")
        assertEquals("a user choice never hides malformed source data",
            LibraryEffectiveVoiceRead.Refused(LibraryPlatformRefusal.UNAVAILABLE), voice(f.store))
    }

    @Test fun anExtraSourceMarkerRefusesTheWholeInput() = library { f, _ ->
        effectiveEnable(f.store)
        effectiveCorruptExtraMarker(f.store)
        assertEquals(LibraryEffectiveVoiceRead.Refused(LibraryPlatformRefusal.UNAVAILABLE), voice(f.store))
    }

    @Test fun aReadNeverInitializesTheSourceNamespace() = library { f, all ->
        assertEquals(0L, effectiveMarkerRows(f.store))
        val ready = flowShaped<LibraryEffectiveVoiceRead.Ready>(voice(f.store))
        assertEquals(0L, effectiveMarkerRows(f.store))
        assertFalse("no explicit opt-in, so nothing is authorized", ready.authority.authorized)
        assertTrue("every game is unknown, not empty",
            all.all { ready.resolutions.getValue(it.id) == GenreProvenance.Resolution.None })
    }

    @Test fun cancellationRemainsCancellation() = library { f, _ ->
        var caught = false
        try { voice(f.store) { throw CancellationException("owned test boundary") } }
        catch (_: CancellationException) { caught = true }
        assertTrue(caught)
    }
}
