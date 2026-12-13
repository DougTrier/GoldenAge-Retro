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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryCategoryTitleQueryTest {
    private val scope = LibraryBrowseScope.LIBRARY_VISIBLE
    private val filter = LibraryPlatformFilter("nintendo-3ds")
    private val order = LibraryGameQuery.Order.Ranking
    private val collection = LibraryCollectionSelector(UUID.randomUUID())
    private val title = SearchQuery(SearchIntent.Find, "kart", emptySet(), emptySet(), "kart")
    private val authority = effectiveQueryAuthority()

    private fun freeze(parsed: SearchQuery = title, stamp: LibraryEffectiveGenreAuthority = authority) =
        LibraryGameQuery.freezeCategoryTitle(scope, filter, "en-US", order, parsed, collection, stamp)

    @Test fun query4RoundTripsItsScopeTitleAndAuthorityInsideTheUnifiedTitleWrapper() {
        val query = freeze()
        assertTrue(query.categoryTitleFallback)
        assertEquals(authority, query.effectiveGenres)
        assertNotEquals(query.specification, freeze(stamp = authority.copy(sourceEpoch = 3)).specification)
        val ordinary = LibraryGameQuery.freeze(scope, filter, "en-US", order, title, collection)
        assertNotEquals(query.specification, ordinary.specification)
        val id = UUID.randomUUID()
        val aliases = mapOf(id.toString() to "Mario Kart 7")
        val wrapped = query.forUnified().withDisplayedTitles(aliases)
        assertTrue(wrapped.matchesInterpretation(title))
        assertTrue(wrapped.matchesPreview(id, "CTR-001", "nintendo-3ds", false))
        assertFalse(query.matchesPreview(id, "Quiet Meadow", "nintendo-3ds", false))
        val context = String(wrapped.context(UUID.randomUUID()).encoded(), Charsets.UTF_8)
        assertEquals(wrapped.specification, context)
        assertTrue(context.startsWith("library-game-query6:"))
        stream(context).use {
            assertEquals(6, it.readInt())
            assertEquals(query.specification, it.readUTF())
            assertEquals(LibraryDisplayedTitles.fingerprint(aliases), it.readUTF())
            assertEquals(0, it.available())
        }
        assertTrue(query.specification.startsWith("library-game-query4:"))
        stream(query.specification).use {
            assertEquals(4, it.readInt())
            assertEquals("Library/Game/title-key1/matcher1/effective-genres1/scope-filtered-hidden1", it.readUTF())
            assertEquals(scope.name, it.readUTF())
            assertTrue(it.readBoolean())
            assertTrue(it.readBoolean())
            assertEquals(filter.platformId, it.readUTF())
            assertEquals("en-US", it.readUTF())
            assertEquals(query.collationVersion, it.readUTF())
            assertEquals(1L, it.readLong())
            assertEquals(order.name, it.readUTF())
            assertEquals("kart", it.readUTF())
            assertEquals(0, it.readInt())
            assertEquals(0, it.readInt())
            assertTrue(it.readBoolean())
            assertEquals(collection.collectionId.mostSignificantBits, it.readLong())
            assertEquals(collection.collectionId.leastSignificantBits, it.readLong())
            assertEquals(authority.generation, it.readUTF())
            assertEquals(authority.userRevision, it.readLong())
            assertEquals(authority.sourceRevision, it.readLong())
            assertEquals(authority.sourceEpoch, it.readLong())
            assertEquals(authority.providerRevision, it.readLong())
            assertEquals(authority.enabled, it.readBoolean())
            assertEquals(authority.authorized, it.readBoolean())
            assertEquals(0, it.available())
        }
    }

    @Test fun publicGenreQueryStillRejectsEmptyGenresAndTheTitleRouteIsStrict() {
        rejected { LibraryGameQuery.freezeEffective(scope, filter, "en-US", order, title, collection, authority) }
        rejected { freeze(title.copy(intent = SearchIntent.Play)) }
        rejected { freeze(title.copy(heard = "kart games")) }
        rejected { freeze(title.copy(platformIds = setOf("nintendo-3ds"))) }
        rejected { freeze(title.copy(genreIds = setOf("kart-racing"))) }
        rejected { freeze(title.copy(title = "ordinary", heard = "ordinary")) }
        rejected { freeze(stamp = authority.copy(enabled = false)) }
        rejected { freeze(stamp = authority.copy(sourceRevision = -1)) }
    }

    private fun stream(spec: String) =
        DataInputStream(ByteArrayInputStream(Base64.getDecoder().decode(spec.substringAfter(':'))))

    private fun rejected(block: () -> Unit) {
        assertTrue(runCatching(block).exceptionOrNull() is IllegalArgumentException)
    }
}
