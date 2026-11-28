/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.GenreProvenance
import com.goldenageretro.persistence.GenreSearchCoverage
import com.goldenageretro.persistence.LibraryEffectiveVoiceInput
import com.goldenageretro.persistence.LibraryEffectiveVoiceRead
import com.goldenageretro.persistence.ProviderStore
import com.goldenageretro.persistence.ScreenScraperGenreMap
import com.goldenageretro.persistence.SourceGenreControl
import com.goldenageretro.persistence.SourceGenreRequest
import com.goldenageretro.persistence.SourceGenreWrite
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline455 pure projection and coverage of global voice's effective input. Each test starts from one actual
 * [LibraryEffectiveVoiceInput] read of a unique synthetic GenreEditorFixture store (three fictional games whose titles
 * name no genre), then varies only the projection under test. Expected IDs and counts are the fixture games each test
 * chose. Matching only: no recognizer, microphone, network or launch. PURE PROJECTION evidence: these tests call the
 * helper directly and are never proof of VoiceScreen wiring or publication (EffectiveVoiceWiringTest and
 * EffectiveVoiceOwnershipTest own that).
 */
@RunWith(AndroidJUnit4::class)
class EffectiveVoiceSearchTest {
    private var fixture: GenreEditorFixture? = null
    private var sourceOwner: ProviderStore? = null

    @After fun releaseOwnedStore() {
        runBlocking { sourceOwner?.close() }
        fixture?.close()
    }

    /** A fresh three-game store, source preference on, with [racing] games observed as source racing. */
    private fun read(vararg racing: Int): Pair<GenreEditorFixture, LibraryEffectiveVoiceRead.Ready> = runBlocking {
        val owned = GenreEditorFixture(3).also { fixture = it }
        val store = ProviderStore.open(owned.context, "goldenage-retro.db").also { sourceOwner = it }
        val source = store.sourceGenres()
        val before = source.state()
        assertTrue(source.control(SourceGenreControl(before.generation, before.receiptEpoch, UUID.randomUUID(),
            before.sourceEpoch, before.providerRevision, true, 4_000)) is SourceGenreWrite.Durable)
        for (index in racing) {
            val game = owned.games[index]
            val scope = checkNotNull(source.scope(game.gameId, game.identityLinkRevision))
            assertTrue(source.set(SourceGenreRequest(scope, UUID.randomUUID(), ScreenScraperGenreMap.map(setOf(2884)),
                5_000)) is SourceGenreWrite.Durable)
        }
        val ready = LibraryEffectiveVoiceInput.read(owned.context)
        assertTrue("an actual effective voice read: $ready", ready is LibraryEffectiveVoiceRead.Ready)
        owned to (ready as LibraryEffectiveVoiceRead.Ready)
    }

    private fun GenreEditorFixture.id(index: Int) = games[index].gameId.toString()

    /** [input] with [index]'s genres and resolution replaced together, as a coherent projection. */
    private fun LibraryEffectiveVoiceRead.Ready.with(owned: GenreEditorFixture, index: Int,
        resolution: GenreProvenance.Resolution, hidden: Boolean = false): LibraryEffectiveVoiceRead.Ready {
        val id = owned.id(index)
        val genres = (resolution as? GenreProvenance.Resolution.Resolved)?.genreIds ?: emptySet()
        return copy(games = games.map { if (it.gameId == id) it.copy(genreIds = genres, hidden = hidden) else it },
            resolutions = resolutions + (owned.games[index].gameId to resolution))
    }

    private fun user(owned: GenreEditorFixture, index: Int, vararg ids: String) =
        GenreProvenance.Resolution.Resolved(owned.id(index), ids.toSortedSet(), GenreProvenance.Provenance.User(1, 7_000))

    private fun results(outcome: VoiceOutcome): VoiceOutcome.Results =
        outcome as? VoiceOutcome.Results ?: throw AssertionError("expected Results, got $outcome")

    private fun counted(outcome: VoiceOutcome): GenreSearchCoverage.Coverage.Counted =
        results(outcome).genres as? GenreSearchCoverage.Coverage.Counted
            ?: throw AssertionError("expected a counted coverage, got ${results(outcome).genres}")

    private fun ids(outcome: VoiceOutcome) = results(outcome).all.map { it.game.gameId }

    @Test fun aSourceOnlyRacingGameIsTheOneRacingMatchWithTwoUnknownCounted() {
        val (owned, ready) = read(0)
        val found = EffectiveVoiceSearch.search("racing games", ready)
        assertEquals(listOf(owned.id(0)), ids(found))
        assertEquals(3, counted(found).eligible)
        assertEquals("the two unknown games are missing, the source game is known", 2, counted(found).missing)
        assertEquals("typed and already-heard words are the same search", ids(found),
            ids(EffectiveVoiceSearch.search(results(found).page.query.heard, ready)))
    }

    @Test fun aKartChildMatchesItsRacingParent() {
        val (owned, base) = read(0)
        val ready = base.with(owned, 1, user(owned, 1, "kart-racing"))
        assertEquals(setOf(owned.id(0), owned.id(1)), ids(EffectiveVoiceSearch.search("racing games", ready)).toSet())
        assertEquals(listOf(owned.id(1)), ids(EffectiveVoiceSearch.search("kart games", ready)))
    }

    @Test fun aUserOverrideAndAnExplicitEmptyChoiceSuppressSourceRacing() {
        val (owned, base) = read(0, 1, 2)
        assertEquals(3, ids(EffectiveVoiceSearch.search("racing games", base)).size)
        val ready = base.with(owned, 0, user(owned, 0, "puzzle")).with(owned, 1, user(owned, 1))
        val found = EffectiveVoiceSearch.search("racing games", ready)
        assertEquals(listOf(owned.id(2)), ids(found))
        assertEquals("explicit empty is known, never missing", 0, counted(found).missing)
        assertEquals(listOf(owned.id(0)), ids(EffectiveVoiceSearch.search("puzzle games", ready)))
    }

    @Test fun unknownCountsAsMissingButAKnownEmptySetDoesNot() {
        val (owned, base) = read()
        val unknown = EffectiveVoiceSearch.search("racing games", base)
        assertEquals(emptyList<String>(), ids(unknown))
        assertEquals(3, counted(unknown).missing)
        val known = base.with(owned, 1, user(owned, 1))
        assertEquals(2, counted(EffectiveVoiceSearch.search("racing games", known)).missing)
        assertEquals("a title search never counts genres", GenreSearchCoverage.Coverage.NotAsked,
            results(EffectiveVoiceSearch.search("cloud harbor dash 0", base)).genres)
    }

    @Test fun aHiddenGameStaysInTheInputButNeverMatchesOrCounts() {
        val (owned, base) = read(0, 1)
        val source = base.resolutions.getValue(owned.games[0].gameId)
        val ready = base.with(owned, 0, source, hidden = true)
        assertEquals(3, ready.games.size)
        val found = EffectiveVoiceSearch.search("racing games", ready)
        assertEquals(listOf(owned.id(1)), ids(found))
        assertEquals("hidden games are outside the counted scope", 2, counted(found).eligible)
        assertEquals(1, counted(found).missing)
    }

    @Test fun anyProjectionThatIsNotExactlyTheReadRefusesInsteadOfAnEmptySuccess() {
        val (owned, base) = read(0)
        val first = base.games.first()
        val refusals = mapOf(
            "no input" to null,
            "genres differ from the resolution" to base.copy(games = base.games.map {
                if (it.gameId == owned.id(1)) it.copy(genreIds = setOf("racing")) else it }),
            "a listed game twice" to base.copy(games = base.games + first),
            "a missing resolution" to base.copy(resolutions = base.resolutions - owned.games[2].gameId),
            "an extra resolution" to base.copy(resolutions = base.resolutions + (UUID.randomUUID() to GenreProvenance.Resolution.None)),
            "a non-canonical game ID" to base.copy(games = base.games.map {
                if (it === first) it.copy(gameId = it.gameId.uppercase()) else it }),
            "a non-genre ID" to base.with(owned, 1, GenreProvenance.Resolution.Resolved(owned.id(1), setOf("not-a-genre"),
                GenreProvenance.Provenance.User(1, 7_000))),
            "another game's resolution" to base.copy(resolutions = base.resolutions + (owned.games[1].gameId to
                GenreProvenance.Resolution.Resolved(owned.id(0), setOf("racing"), GenreProvenance.Provenance.User(1, 7_000)))),
            "an unavailable resolution" to base.copy(resolutions = base.resolutions + (owned.games[1].gameId to
                GenreProvenance.Resolution.Unavailable(GenreProvenance.Reason.UnknownGenre))),
        )
        for ((case, input) in refusals) {
            assertEquals(case, VoiceOutcome.Unavailable, EffectiveVoiceSearch.search("racing games", input))
        }
        assertEquals("the unaltered read still matches", listOf(owned.id(0)), ids(EffectiveVoiceSearch.search("racing games", base)))
    }

    /** Pins the helper to the legacy result shape: a page of the shared matcher over exactly these games. */
    @Test fun theResultShapeIsTheSharedMatchersFirstPageAndWholeList() {
        val (owned, ready) = read(0)
        val found = results(EffectiveVoiceSearch.search("racing games", ready))
        assertEquals(1, found.page.totalMatches)
        assertEquals(listOf(owned.id(0)), found.page.results.map { it.game.gameId })
        assertEquals(found.page.results, found.all)
        assertTrue("never a returned-game outcome", !found.returned)
        assertEquals("the matched row is the read's own game", ready.games.single { it.gameId == owned.id(0) },
            found.all.single().game)
    }
}
