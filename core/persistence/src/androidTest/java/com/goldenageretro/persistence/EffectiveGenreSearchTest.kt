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
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline436 effective bounded reader over real published synthetic Flow libraries (INV-47/89/90/117–119/152/159/
 * 166/332). Observations come from the actual user and source writers; raw SQL is used only by the named disposable
 * corruption helpers. No network, vault key, personal namespace, title guess or physical/100k claim.
 */
@RunWith(AndroidJUnit4::class)
class EffectiveGenreSearchTest {
    private fun resolved(resolution: GenreProvenance.Resolution): GenreProvenance.Resolution.Resolved =
        flowShaped(resolution)

    @Test fun aSourceOnlyRacingObservationResolvesWithExactSourceProvenance() = withFlowLibrary {
        val game = games.first()
        effectiveEnable(store)
        val written = effectiveSource(store, game, setOf(2884))
        val result = resolved(effectiveResolution(store, game))
        assertEquals(setOf("racing"), result.genreIds)
        val provenance = flowShaped<GenreProvenance.Provenance.Source>(result.provenance)
        assertEquals(ScreenScraperGenreAdmission.SOURCE_ID, provenance.sourceId)
        assertEquals(SourceGameGenres(store).state().sourceEpoch, provenance.epoch)
        assertEquals(5_000L, provenance.atMillis)
        assertTrue(written.revision > 0)
        assertEquals(GenreProvenance.Resolution.None, effectiveResolution(store, games[1]))
    }

    @Test fun noSourceIsUnknownAndACompleteEmptyAnswerIsAResolvedEmptySet() = withFlowLibrary {
        val game = games.first()
        assertEquals(GenreProvenance.Resolution.None, effectiveResolution(store, game))
        effectiveEnable(store)
        assertEquals(GenreProvenance.Resolution.None, effectiveResolution(store, game))
        effectiveSource(store, game, emptySet())
        val empty = resolved(effectiveResolution(store, game))
        assertEquals(emptySet<String>(), empty.genreIds)
        assertTrue(empty.provenance is GenreProvenance.Provenance.Source)
    }

    @Test fun anExplicitUserChoiceAndAPresentEmptyChoiceOverrideTheSource() = withFlowLibrary {
        val (first, second) = games
        effectiveEnable(store)
        effectiveSource(store, first, setOf(2884))
        effectiveSource(store, second, setOf(2884))
        effectiveUser(store, first, listOf("puzzle"))
        effectiveUser(store, second, emptyList())
        val chosen = resolved(effectiveResolution(store, first))
        assertEquals(setOf("puzzle"), chosen.genreIds)
        assertTrue(chosen.provenance is GenreProvenance.Provenance.User)
        val none = resolved(effectiveResolution(store, second))
        assertEquals("present-empty is a deliberate choice, not unknown", emptySet<String>(), none.genreIds)
        assertTrue(none.provenance is GenreProvenance.Provenance.User)
    }

    @Test fun aResetInheritsTheEnabledSourceWithoutRewritingEitherObservation() = withFlowLibrary {
        val game = games.first()
        effectiveEnable(store)
        effectiveSource(store, game, setOf(2884))
        val chosen = effectiveUser(store, game, listOf("puzzle"))
        val sourceBefore = flowShaped<SourceGenreRead.Ready>(SourceGameGenres(store).read(game.id, game.link)).observation
        val reset = effectiveUser(store, game, null, chosen)
        val inherited = resolved(effectiveResolution(store, game))
        assertEquals(setOf("racing"), inherited.genreIds)
        assertTrue(inherited.provenance is GenreProvenance.Provenance.Source)
        assertEquals(sourceBefore, flowShaped<SourceGenreRead.Ready>(SourceGameGenres(store).read(game.id, game.link)).observation)
        assertEquals("the reset tombstone is kept, not rewritten", flowChoice(null, reset, game.link),
            UserGameGenres.forTesting(store).read(game.id))
    }

    @Test fun aWrongLinkOrUnpublishedGameGrantsNeitherObservation() = withFlowLibrary {
        val (first, second) = games
        effectiveEnable(store)
        effectiveSource(store, first, setOf(2884))
        effectiveUser(store, second, listOf("puzzle"))
        val stale = flowShaped<EffectiveGenreBatch.Ready>(EffectiveGenreSearch.batch(store, effectiveStamp(store),
            listOf(first.effectiveLookup(first.link + 1), second.effectiveLookup(second.link + 1))))
        assertEquals(GenreProvenance.Resolution.None, stale.resolutions.getValue(first.id))
        assertEquals(GenreProvenance.Resolution.None, stale.resolutions.getValue(second.id))
        store.assetTransaction { usePrepared("DELETE FROM library_browse_entry WHERE gameId=?") {
            it.bindText(1, "${first.id}"); it.step()
        } }
        assertEquals(GenreProvenance.Resolution.None, effectiveResolution(store, first))
    }

    @Test fun sourceOffSignOutAndProviderChangeRemoveOnlySourceGenres() = withFlowLibrary(extra = 3) {
        val (first, second, third) = games
        val reference = checkNotNull(effectiveConnection(store))
        effectiveEnable(store)
        effectiveSource(store, first, setOf(2884))
        effectiveUser(store, second, listOf("puzzle"))
        val shared = store.snapshot().revision
        val before = effectiveStamp(store).authority
        effectiveSignOut(store, reference)
        assertEquals("credential clear need not advance the shared revision", shared, store.snapshot().revision)
        val afterSignOut = effectiveStamp(store).authority
        assertNotEquals(before, afterSignOut)
        assertFalse(afterSignOut.authorized)
        assertEquals(GenreProvenance.Resolution.None, effectiveResolution(store, first))
        assertEquals(setOf("puzzle"), resolved(effectiveResolution(store, second)).genreIds)
        val again = checkNotNull(effectiveConnection(store))
        effectiveSource(store, third, setOf(2913))
        effectiveConnection(store, label = "Synthetic relabel", reference = again)
        assertEquals("a label change alone keeps source data", setOf("golf"),
            resolved(effectiveResolution(store, third)).genreIds)
        effectiveConnection(store, enabled = false, reference = again)
        assertEquals(GenreProvenance.Resolution.None, effectiveResolution(store, third))
        assertFalse(effectiveStamp(store).authority.authorized)
        assertEquals(setOf("puzzle"), resolved(effectiveResolution(store, second)).genreIds)
    }

    @Test fun aSourceOnlyRevocationAfterTheStampIsChangedNotAStaleReady() = withFlowLibrary {
        val game = games.first()
        val reference = checkNotNull(effectiveConnection(store))
        effectiveEnable(store)
        effectiveSource(store, game, setOf(2884))
        val stamp = effectiveStamp(store)
        effectiveSignOut(store, reference)
        assertEquals(stamp.user, effectiveStamp(store).user)
        assertEquals(EffectiveGenreBatch.Changed, EffectiveGenreSearch.batch(store, stamp, listOf(game.effectiveLookup())))
        val userStamp = effectiveStamp(store)
        effectiveUser(store, games[1], listOf("puzzle"))
        assertEquals(EffectiveGenreBatch.Changed, EffectiveGenreSearch.batch(store, userStamp, listOf(game.effectiveLookup())))
    }

    @Test fun malformedSourceRowsRefuseEvenWhenAUserChoiceWouldWin() = withFlowLibrary {
        val game = games.first()
        effectiveEnable(store)
        effectiveSource(store, game, setOf(2884))
        effectiveUser(store, game, listOf("puzzle"))
        for (assignment in listOf("sourceEpoch=X'31'", "catalogVersion=99", "mappingVersion=99", "genreRevision=1.5")) {
            val before = checkNotNull(flowShaped<SourceGenreRead.Ready>(
                SourceGameGenres(store).read(game.id, game.link)).observation)
            effectiveCorruptSource(store, game, assignment)
            assertEquals(assignment, EffectiveGenreBatch.Malformed,
                EffectiveGenreSearch.batch(store, effectiveStamp(store), listOf(game.effectiveLookup())))
            effectiveCorruptSource(store, game, "sourceEpoch=${SourceGameGenres(store).state().sourceEpoch}," +
                "catalogVersion=${GenreWords.VERSION},mappingVersion=${ScreenScraperGenreMap.VERSION}," +
                "genreRevision=${before.revision}")
        }
    }

    @Test fun malformedSourceMembersRefuseEvenWhenConcealed() = withFlowLibrary {
        val game = games.first()
        effectiveEnable(store)
        effectiveSource(store, game, setOf(2884))
        effectiveUser(store, game, emptyList())
        effectiveCorruptSourceMembers(store, game, "genreId=$FLOW_RACING_BLOB")
        assertEquals(EffectiveGenreBatch.Malformed,
            EffectiveGenreSearch.batch(store, effectiveStamp(store), listOf(game.effectiveLookup())))
        effectiveCorruptSourceMembers(store, game, "genreId='racing',sourceGenreId=2913")
        assertEquals(EffectiveGenreBatch.Malformed,
            EffectiveGenreSearch.batch(store, effectiveStamp(store), listOf(game.effectiveLookup())))
    }

    @Test fun aMalformedSourceRowHiddenByAnOffPreferenceStillRefuses() = withFlowLibrary {
        val game = games.first()
        effectiveEnable(store)
        assertTrue(effectivePreference(store, false) is SourceGenreWrite.Durable)
        effectiveCorruptHiddenSourceRow(store, game)
        assertEquals(EffectiveGenreBatch.Malformed,
            EffectiveGenreSearch.batch(store, effectiveStamp(store), listOf(game.effectiveLookup())))
    }

    @Test fun malformedUserRowsRefuseEvenWhenTheSourceWouldWin() = withFlowLibrary {
        val (first, second) = games
        effectiveEnable(store)
        effectiveSource(store, first, setOf(2884))
        effectiveSource(store, second, setOf(2884))
        flowStoreRaw(store, first.id, "0,${GenreWords.VERSION},${first.link},1,1", listOf("puzzle"))
        assertEquals("a reset with members is malformed", EffectiveGenreBatch.Malformed,
            EffectiveGenreSearch.batch(store, effectiveStamp(store), listOf(first.effectiveLookup())))
        flowStoreRaw(store, second.id, "1,99,${second.link},1,1", listOf("puzzle"))
        assertEquals("a foreign catalog version is malformed", EffectiveGenreBatch.Malformed,
            EffectiveGenreSearch.batch(store, effectiveStamp(store), listOf(second.effectiveLookup())))
    }

    @Test fun anExtraOrMissingMarkerRefusesTheAuthorityAndTheBatch() = withFlowLibrary {
        val game = games.first()
        effectiveEnable(store)
        val stamp = effectiveStamp(store)
        effectiveCorruptExtraMarker(store)
        assertNull(EffectiveGenreSearch.stamp(store))
        assertNull(LibraryEffectiveGenreAuthorities.read(store))
        assertEquals(EffectiveGenreBatch.Malformed, EffectiveGenreSearch.batch(store, stamp, listOf(game.effectiveLookup())))
        effectiveCorruptMissingMarker(store)
        assertNull("authority rows without a marker are a partial namespace", EffectiveGenreSearch.stamp(store))
    }

    @Test fun duplicateOversizeAndBadLinkRequestsDoNoDataReads() = withFlowLibrary {
        val stamp = effectiveStamp(store)
        var entered = 0
        val game = games.first()
        val requests = listOf(
            listOf(game.effectiveLookup(), game.effectiveLookup()),
            listOf(game.effectiveLookup(0)),
            (0..EffectiveGenreSearch.MAX_GAMES).map { UserGenreLookup(UUID.randomUUID(), 1) },
        )
        for (request in requests) {
            assertEquals(EffectiveGenreBatch.Invalid, EffectiveGenreSearch.batch(store, stamp, request) { entered++ })
        }
        val lying = EffectiveLying(1, (0..EffectiveGenreSearch.MAX_GAMES + 5).map { UserGenreLookup(UUID.randomUUID(), 1) })
        assertEquals(EffectiveGenreBatch.Invalid, EffectiveGenreSearch.batch(store, stamp, lying) { entered++ })
        assertEquals("at most one lookup past the bound is visited", EffectiveGenreSearch.MAX_GAMES + 1, lying.visits)
        assertEquals(0, entered)
    }

    @Test fun returnedSnapshotsAreImmutable() = withFlowLibrary {
        val game = games.first()
        effectiveEnable(store)
        effectiveSource(store, game, setOf(2884))
        val ready = flowShaped<EffectiveGenreBatch.Ready>(EffectiveGenreSearch.batch(store, effectiveStamp(store),
            listOf(game.effectiveLookup())))
        val map = ready.resolutions as MutableMap<UUID, GenreProvenance.Resolution>
        assertTrue(runCatching { map[UUID.randomUUID()] = GenreProvenance.Resolution.None }.exceptionOrNull()
            is UnsupportedOperationException)
        val ids = resolved(ready.resolutions.getValue(game.id)).genreIds as MutableSet<String>
        assertTrue(runCatching { ids.add("puzzle") }.exceptionOrNull() is UnsupportedOperationException)
    }

    @Test fun aGenuinelyEmptyNamespaceReadsAsZeroWithoutInitialization() = withFlowLibrary {
        val game = games.first()
        assertEquals(0L, effectiveMarkerRows(store))
        val stamp = effectiveStamp(store)
        assertEquals(0L, stamp.authority.sourceRevision)
        assertFalse(stamp.authority.enabled)
        assertEquals(GenreProvenance.Resolution.None, effectiveResolution(store, game))
        val fixed = store.assetTransaction { meta ->
            EffectiveGenreSearch.batch(this, meta, stamp.authority, listOf(game.effectiveLookup()))
        }
        assertTrue("$fixed", fixed is EffectiveGenreBatch.Ready)
        assertEquals("no read initialized the namespace", 0L, effectiveMarkerRows(store))
    }

    /** Root C1: the fixed-reader overload itself, inside one existing reader transaction, never initializes. */
    @Test fun theSameConnectionReaderNeverInitializesAnEmptyNamespace() = withFlowLibrary {
        val game = games.first()
        assertEquals(0L, effectiveMarkerRows(store))
        suspend fun androidx.room.PooledConnection.markerRows(): Long =
            usePrepared("SELECT COUNT(*) FROM source_genre_meta") { check(it.step()); it.getLong(0) }
        val observed = store.assetTransaction { meta ->
            val before = markerRows()
            val authority = checkNotNull(LibraryEffectiveGenreAuthorities.read(this, meta))
            val fixed = EffectiveGenreSearch.batch(this, meta, authority, listOf(game.effectiveLookup()))
            listOf(before, authority, fixed, markerRows())
        }
        assertEquals("no marker row before the same-connection read", 0L, observed[0])
        val authority = observed[1] as LibraryEffectiveGenreAuthority
        assertEquals(0L, authority.sourceRevision)
        assertFalse(authority.enabled)
        assertFalse(authority.authorized)
        assertEquals(EffectiveGenreBatch.Ready(mapOf(game.id to GenreProvenance.Resolution.None)), observed[2])
        assertEquals("no marker row after it, in the same transaction", 0L, observed[3])
        assertEquals("none after the transaction ends", 0L, effectiveMarkerRows(store))
        assertEquals(authority, LibraryEffectiveGenreAuthorities.read(store))
        assertEquals("a subsequent ordinary read still does not initialize", 0L, effectiveMarkerRows(store))
    }

    @Test fun cancellationRemainsCancellation() = withFlowLibrary {
        val game = games.first()
        val stamp = effectiveStamp(store)
        val failure = runCatching {
            coroutineScope {
                cancel()
                EffectiveGenreSearch.batch(store, stamp, listOf(game.effectiveLookup()))
            }
        }.exceptionOrNull()
        assertTrue("$failure", failure is CancellationException)
    }

    @Test fun aClosedStoreIsAFailureNeverAnEmptyReady() = withFlowLibrary {
        val game = games.first()
        val stamp = effectiveStamp(store)
        store.close()
        val result = runCatching { EffectiveGenreSearch.batch(store, stamp, listOf(game.effectiveLookup())) }
        assertTrue("a closed store throws: $result", result.isFailure)
        assertFalse(result.exceptionOrNull() is CancellationException)
    }
}
