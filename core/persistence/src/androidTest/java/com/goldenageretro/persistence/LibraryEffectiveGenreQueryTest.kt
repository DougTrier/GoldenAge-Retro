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
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.util.Base64
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline437/438 query4: an explicit effective-genre specification that binds the full interpreted query and every
 * effective authority field, never aliases query1/2/3, and leaves the historical bytes exact. Pure; no store.
 */
@RunWith(AndroidJUnit4::class)
class LibraryEffectiveGenreQueryTest {
    private val scope = LibraryBrowseScope.LIBRARY_VISIBLE
    private val order = LibraryGameQuery.Order.Ranking
    private val racing = SearchQuery(SearchIntent.Find, "", emptySet(), setOf("racing"), "")

    private fun effective(parsed: SearchQuery = racing, authority: LibraryEffectiveGenreAuthority = effectiveQueryAuthority(),
        filter: LibraryPlatformFilter? = null, collection: LibraryCollectionSelector? = null, locale: String = "en-US",
        queryScope: LibraryBrowseScope = scope, queryOrder: LibraryGameQuery.Order = order) =
        LibraryGameQuery.freezeEffective(queryScope, filter, locale, queryOrder, parsed, collection, authority)

    private fun refused(block: () -> Unit) =
        assertTrue(runCatching(block).exceptionOrNull() is IllegalArgumentException)

    @Test fun query4HasItsOwnVersionAndDiscriminatorAndAliasesNoLegacyQuery() {
        val query = effective()
        assertTrue(query.specification.startsWith("library-game-query4:"))
        val bytes = Base64.getDecoder().decode(query.specification.removePrefix("library-game-query4:"))
        DataInputStream(ByteArrayInputStream(bytes)).use {
            assertEquals(4, it.readInt())
            assertEquals("Library/Game/title-key1/matcher1/effective-genres1/scope-filtered-hidden1", it.readUTF())
        }
        val user = LibraryGenreAuthority(effectiveQueryAuthority().generation, 3)
        val legacy = listOf(
            LibraryGameQuery.freeze(scope, null, "en-US", order),
            LibraryGameQuery.freeze(scope, null, "en-US", order, racing),
            LibraryGameQuery.freeze(scope, null, "en-US", order, racing, LibraryCollectionSelector(UUID.randomUUID())),
            LibraryGameQuery.freeze(scope, null, "en-US", order, racing, genres = user),
        )
        assertEquals(listOf("query1", "query1", "query2", "query3"),
            legacy.map { it.specification.substringBefore(':').removePrefix("library-game-") })
        legacy.forEach { assertNotEquals(it.specification, query.specification) }
        assertNull(query.genres)
        assertEquals(effectiveQueryAuthority(), query.effectiveGenres)
        legacy.forEach { assertNull(it.effectiveGenres) }
    }

    @Test fun historicalQuery1AndQuery3BytesMatchIndependentGoldenEncodings() {
        assertEquals(effectiveGoldenQuery1(LibraryBrowseScope.SOURCE_ALL, "en-US", LibraryGameQuery.Order.Title),
            LibraryGameQuery.freeze(LibraryBrowseScope.SOURCE_ALL, null, "en-US", LibraryGameQuery.Order.Title).specification)
        val user = LibraryGenreAuthority(effectiveQueryAuthority().generation, 9)
        assertEquals(effectiveGoldenQuery3(scope, "en-US", order, listOf("racing"), user),
            LibraryGameQuery.freeze(scope, null, "en-US", order, racing, genres = user).specification)
    }

    @Test fun everyEffectiveAuthorityFieldBindsTheSpecification() {
        val base = effectiveQueryAuthority()
        val variants = listOf(
            base.copy(generation = UUID.fromString("c3c3c3c3-0000-4000-8000-000000000002").toString()),
            base.copy(userRevision = base.userRevision + 1),
            base.copy(sourceRevision = base.sourceRevision + 1),
            base.copy(sourceEpoch = base.sourceEpoch + 1),
            base.copy(providerRevision = base.providerRevision + 1),
            base.copy(authorized = false),
        )
        val specifications = (listOf(base) + variants).map { effective(authority = it).specification }
        assertEquals(specifications.size, specifications.toSet().size)
        val enabledOnly = base.copy(authorized = false)
        assertNotEquals("enabled binds on its own", effective(authority = enabledOnly).specification,
            effective(authority = enabledOnly.copy(enabled = false)).specification)
    }

    @Test fun everyInterpretedQueryFieldBindsTheSpecification() {
        val base = effective().specification
        val others = listOf(
            effective(parsed = racing.copy(genreIds = setOf("puzzle"))),
            effective(parsed = racing.copy(title = "kart")),
            effective(parsed = racing.copy(platformIds = setOf("nes"))),
            effective(filter = LibraryPlatformFilter("nes")),
            effective(filter = LibraryPlatformFilter(null)),
            effective(collection = LibraryCollectionSelector(UUID.fromString("d4d4d4d4-0000-4000-8000-000000000001"))),
            effective(queryScope = LibraryBrowseScope.LOCAL_FAVORITES),
            effective(queryOrder = LibraryGameQuery.Order.Title),
            effective(locale = "fr-FR"),
        ).map { it.specification }
        others.forEach { assertNotEquals(base, it) }
        assertEquals(others.size, others.toSet().size)
    }

    @Test fun theHeardTranscriptIsNeverStoredAndInputsAreCopied() {
        val heard = effective(parsed = racing.copy(heard = "racing games")).specification
        assertEquals(effective().specification, heard)
        val genres = sortedSetOf("racing")
        val query = effective(parsed = racing.copy(genreIds = genres))
        val before = query.specification
        genres.add("puzzle")
        assertEquals(before, query.specification)
        val game = UUID.randomUUID()
        assertTrue(query.matches(game, "Lantern", null, false, setOf("racing")))
        assertFalse("a later edit of the caller's set never widens the frozen query",
            query.matches(game, "Lantern", null, false, setOf("puzzle")))
    }

    @Test fun malformedOrIncompatibleEffectiveQueriesRefuse() {
        val base = effectiveQueryAuthority()
        refused { effective(parsed = racing.copy(genreIds = emptySet())) }
        refused { effective(authority = base.copy(generation = "not-a-uuid")) }
        refused { effective(authority = base.copy(generation = base.generation.uppercase())) }
        refused { effective(authority = base.copy(userRevision = -1)) }
        refused { effective(authority = base.copy(sourceRevision = -1)) }
        refused { effective(authority = base.copy(sourceEpoch = -1)) }
        refused { effective(authority = base.copy(providerRevision = -1)) }
        refused { effective(authority = base.copy(enabled = false, authorized = true)) }
        refused { effective(parsed = racing.copy(title = "Not Normalised  ")) }
        refused { effective(parsed = racing.copy(genreIds = (0..64).map { "g$it" }.toSet())) }
    }

    /** Root C1: historical query2 bytes against an independent golden, and an effective collection control. */
    @Test fun historicalQuery2BytesMatchAnIndependentGoldenAndAnEffectiveCollectionQueryStaysDistinct() {
        val collection = UUID.fromString("d4d4d4d4-0000-4000-8000-000000000002")
        val selector = LibraryCollectionSelector(collection)
        assertEquals(effectiveGoldenQuery2(scope, "en-US", order, null, collection),
            LibraryGameQuery.freeze(scope, null, "en-US", order, null, selector).specification)
        val query2 = LibraryGameQuery.freeze(scope, null, "en-US", order, racing, selector)
        assertEquals(effectiveGoldenQuery2(scope, "en-US", order, listOf("racing"), collection), query2.specification)
        val effectiveCollection = effective(collection = selector)
        assertTrue(effectiveCollection.specification.startsWith("library-game-query4:"))
        assertNotEquals(query2.specification, effectiveCollection.specification)
        assertNotEquals(effective().specification, effectiveCollection.specification)
        assertEquals(selector, effectiveCollection.collection)
        assertNotEquals(effectiveCollection.specification,
            effective(collection = LibraryCollectionSelector(UUID.fromString("d4d4d4d4-0000-4000-8000-000000000003")))
                .specification)
    }

    @Test fun query4MatchesItsEffectiveGenresWhileQuery1IgnoresThem() {
        val game = UUID.randomUUID()
        val query4 = effective()
        assertTrue(query4.matches(game, "Lantern", null, false, setOf("racing")))
        assertFalse("unknown and deliberate empty both match no genre", query4.matches(game, "Lantern", null, false, emptySet()))
        assertFalse(query4.matches(game, "Lantern", null, false, setOf("puzzle")))
        val query1 = LibraryGameQuery.freeze(scope, null, "en-US", order, racing)
        assertFalse(query1.matches(game, "Lantern", null, false, setOf("racing")))
    }
}
