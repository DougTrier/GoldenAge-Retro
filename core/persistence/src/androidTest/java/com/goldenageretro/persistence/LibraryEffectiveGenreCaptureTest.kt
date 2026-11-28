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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline437/438 effective selection capture on the store's own fixed reader and actual publication transaction,
 * over real published synthetic libraries. Observations come from the existing user, source and provider writers;
 * raw SQL only through the named disposable corruption helper. No network, vault key, personal data or 100k claim.
 */
@RunWith(AndroidJUnit4::class)
class LibraryEffectiveGenreCaptureTest {
    private suspend fun authority(catalog: LibraryBrowseCatalog) = checkNotNull(catalog.effectiveGenreAuthority())

    private suspend fun targets(store: DurableStore, result: LibraryCaptureResult): Set<java.util.UUID> {
        assertTrue("$result", result is LibraryCaptureResult.Recorded)
        result as LibraryCaptureResult.Recorded
        assertEquals(LibraryCaptureState.Ready, result.snapshot.state)
        return LibraryBulkCapture(store).page(result.snapshot).targets.map { it.gameId }.toSet()
    }

    @Test fun effectiveMembershipFollowsTheWinnerAndKeepsUnknownAndEmptyOut() = withEffectiveCaptureLibrary(extra = 8) { f, catalog ->
        val selected = effectiveScoped(f.store)
        assertTrue(selected.games.size >= 7)
        val (sourceOnly, userChild, overridden, emptied, reset) = selected.games
        val unknown = selected.games[5]
        val completeEmpty = selected.games[6]
        effectiveEnable(f.store)
        for (game in listOf(sourceOnly, overridden, emptied, reset)) effectiveSource(f.store, game.flow(), setOf(2884))
        effectiveSource(f.store, completeEmpty.flow(), emptySet())
        effectiveUser(f.store, userChild.flow(), listOf("kart-racing"))
        effectiveUser(f.store, overridden.flow(), listOf("puzzle"))
        effectiveUser(f.store, emptied.flow(), emptyList())
        val chosen = effectiveUser(f.store, reset.flow(), listOf("puzzle"))
        effectiveUser(f.store, reset.flow(), null, chosen)
        val query = effectiveCaptureQuery(selected, authority(catalog))
        val result = LibraryBulkCapture(f.store).capture(effectiveCaptureCommand(f.store, selected, query, 3))
        val captured = targets(f.store, result)
        assertEquals("source racing, user child genre and reset-inherited source only",
            setOf(sourceOnly.gameId, userChild.gameId, reset.gameId), captured)
        for (excluded in listOf(overridden, emptied, unknown, completeEmpty)) assertTrue(excluded.gameId !in captured)
    }

    @Test fun aSourceObservationBeforeEnumerationRefusesReady() = withEffectiveCaptureLibrary { f, catalog ->
        val selected = effectiveScoped(f.store)
        effectiveEnable(f.store)
        effectiveSource(f.store, selected.games[0].flow(), setOf(2884))
        val query = effectiveCaptureQuery(selected, authority(catalog))
        val command = effectiveCaptureCommand(f.store, selected, query, 1)
        effectiveSource(f.store, selected.games[1].flow(), setOf(2884))
        assertEffectiveCaptureNotReady(LibraryBulkCapture(f.store).capture(command), LibraryCaptureFailure.Changed)
    }

    @Test fun anIndependentProviderRevocationBeforeEnumerationRefusesReady() = withEffectiveCaptureLibrary { f, catalog ->
        val selected = effectiveScoped(f.store)
        val reference = checkNotNull(effectiveConnection(f.store))
        effectiveEnable(f.store)
        effectiveSource(f.store, selected.games[0].flow(), setOf(2884))
        val query = effectiveCaptureQuery(selected, authority(catalog))
        val command = effectiveCaptureCommand(f.store, selected, query, 1)
        val shared = f.store.snapshot().revision
        effectiveSignOut(f.store, reference)
        assertEquals("the revocation leaves the shared revision unchanged", shared, f.store.snapshot().revision)
        val result = LibraryBulkCapture(f.store).capture(command)
        assertEffectiveCaptureNotReady(result, LibraryCaptureFailure.Changed)
        assertTrue("admitted, then refused by the fixed reader's authority check", result is LibraryCaptureResult.Recorded)
    }

    @Test fun anUnchangedAuthoritySealsTheManualFixedReaderCapture() = withEffectiveCaptureLibrary { f, catalog ->
        val selected = effectiveScoped(f.store)
        effectiveEnable(f.store)
        effectiveSource(f.store, selected.games[0].flow(), setOf(2884))
        val command = effectiveCaptureCommand(f.store, selected, effectiveCaptureQuery(selected, authority(catalog)), 1)
        val sealed = effectiveEnumerateThenSeal(f.store, command) { }
        assertNull(sealed.sealFailure)
        assertEquals(listOf(selected.games[0].gameId), sealed.frames.flatMap { it.targets }.map { it.gameId })
        assertEquals(setOf(selected.games[0].gameId), targets(f.store, sealed.resolved))
    }

    @Test fun aSourceObservationAfterEnumerationCannotSealReady() = withEffectiveCaptureLibrary { f, catalog ->
        val selected = effectiveScoped(f.store)
        effectiveEnable(f.store)
        effectiveSource(f.store, selected.games[0].flow(), setOf(2884))
        val command = effectiveCaptureCommand(f.store, selected, effectiveCaptureQuery(selected, authority(catalog)), 1)
        val sealed = effectiveEnumerateThenSeal(f.store, command) {
            effectiveSource(f.store, selected.games[1].flow(), setOf(2884))
        }
        assertEquals(LibraryCaptureFailure.Changed, sealed.sealFailure)
        val resolved = sealed.resolved as LibraryCaptureResult.Recorded
        assertEquals(LibraryCaptureState.Capturing, resolved.snapshot.state)
    }

    @Test fun anIndependentProviderRevocationAfterEnumerationCannotSealReady() = withEffectiveCaptureLibrary { f, catalog ->
        val selected = effectiveScoped(f.store)
        val reference = checkNotNull(effectiveConnection(f.store))
        effectiveEnable(f.store)
        effectiveSource(f.store, selected.games[0].flow(), setOf(2884))
        val command = effectiveCaptureCommand(f.store, selected, effectiveCaptureQuery(selected, authority(catalog)), 1)
        val sealed = effectiveEnumerateThenSeal(f.store, command) {
            val shared = f.store.snapshot().revision
            effectiveSignOut(f.store, reference)
            assertEquals("source-only revocation, shared revision unchanged", shared, f.store.snapshot().revision)
        }
        assertEquals(LibraryCaptureFailure.Changed, sealed.sealFailure)
        assertEquals(LibraryCaptureState.Capturing, (sealed.resolved as LibraryCaptureResult.Recorded).snapshot.state)
    }

    @Test fun anEmptySourceNamespaceCaptureNeverInitializesIt() = withEffectiveCaptureLibrary { f, catalog ->
        val selected = effectiveScoped(f.store)
        effectiveUser(f.store, selected.games[0].flow(), listOf("kart-racing"))
        assertEquals(0L, effectiveMarkerRows(f.store))
        val query = effectiveCaptureQuery(selected, authority(catalog))
        assertEquals(0L, query.effectiveGenres?.sourceRevision)
        val result = LibraryBulkCapture(f.store).capture(effectiveCaptureCommand(f.store, selected, query, 1))
        assertEquals(setOf(selected.games[0].gameId), targets(f.store, result))
        assertEquals("neither enumeration nor publication initialized the namespace", 0L, effectiveMarkerRows(f.store))
    }

    @Test fun malformedRequestedSourceDataRefusesInvalid() = withEffectiveCaptureLibrary { f, catalog ->
        val selected = effectiveScoped(f.store)
        effectiveEnable(f.store)
        effectiveSource(f.store, selected.games[0].flow(), setOf(2884))
        effectiveUser(f.store, selected.games[0].flow(), listOf("puzzle"))
        effectiveCorruptSource(f.store, selected.games[0].flow(), "mappingVersion=99")
        val query = effectiveCaptureQuery(selected, authority(catalog))
        val result = LibraryBulkCapture(f.store).capture(effectiveCaptureCommand(f.store, selected, query, 0))
        assertEffectiveCaptureNotReady(result, LibraryCaptureFailure.Invalid)
    }

    @Test fun cancellationInTheFixedReaderRemainsCancellation() = withEffectiveCaptureLibrary { f, catalog ->
        val selected = effectiveScoped(f.store)
        effectiveEnable(f.store)
        effectiveSource(f.store, selected.games[0].flow(), setOf(2884))
        val command = effectiveCaptureCommand(f.store, selected, effectiveCaptureQuery(selected, authority(catalog)), 1)
        assertTrue(f.store.libraryCaptureGate.tryLock())
        var calls = 0
        var caught = false
        try {
            // The first live check passes; the next one, after the effective authority check, is cancelled.
            f.store.libraryCaptureRead { meta, _ ->
                LibraryCaptureEnumeration.read(this, meta, command,
                    { if (calls++ > 0) throw CancellationException("owned test live") }) { }
            }
        } catch (_: CancellationException) { caught = true } finally { f.store.libraryCaptureGate.unlock() }
        assertTrue(caught)
        assertTrue(calls > 1)
    }

    @Test fun aMultiBatchCaptureCoversEveryEffectiveBatch() = withEffectiveCaptureLibrary(extra = 80) { f, catalog ->
        val selected = effectiveScoped(f.store)
        assertTrue(selected.games.size > EffectiveGenreSearch.MAX_GAMES)
        effectiveEnable(f.store)
        val first = selected.games.first()
        val last = selected.games.last()
        effectiveSource(f.store, first.flow(), setOf(2884))
        effectiveSource(f.store, last.flow(), setOf(2884))
        val query = effectiveCaptureQuery(selected, authority(catalog))
        val result = LibraryBulkCapture(f.store).capture(effectiveCaptureCommand(f.store, selected, query, 2))
        assertEquals(setOf(first.gameId, last.gameId), targets(f.store, result))
    }

    // Root C1 appended proofs: true multi-page fixed enumeration and Selected-mode query4.

    @Test fun aMultiPageFixedEnumerationSealsExactlyTheCanonicalSourceMatches() =
        withEffectiveCaptureLibrary(extra = 220) { f, catalog ->
            val selected = effectiveScoped(f.store)
            assertTrue("more than one 200-row enumeration page", selected.games.size > LibraryCaptureEnumeration.PAGE_SIZE)
            val canonical = effectiveCanonicalOrder(selected)
            val first = canonical.first()
            val last = canonical.last()
            effectiveEnable(f.store)
            effectiveSource(f.store, first.flow(), setOf(2884))
            effectiveSource(f.store, last.flow(), setOf(2884))
            val command = effectiveCaptureCommand(f.store, selected, effectiveCaptureQuery(selected, authority(catalog)), 2)
            val sealed = effectiveEnumerateThenSeal(f.store, command) { }
            val pages = sealed.frames.filter { !it.complete }
            assertTrue("more than one noncomplete frame: ${pages.size}", pages.size > 1)
            assertEquals("every scoped game visited exactly once", selected.games.size.toLong(), sealed.frames.last().visited)
            val captured = sealed.frames.flatMap { it.targets }.map { it.gameId }
            assertEquals("first and last canonical matches, in canonical order", listOf(first.gameId, last.gameId), captured)
            assertEquals("no duplicated targets", captured.size, captured.toSet().size)
            assertNull(sealed.sealFailure)
            assertEquals(setOf(first.gameId, last.gameId), targets(f.store, sealed.resolved))
        }

    @Test fun selectedModeQuery4RetainsEverySelectedCanonicalTarget() = withEffectiveCaptureLibrary { f, catalog ->
        val selected = effectiveScoped(f.store)
        assertTrue(selected.games.size >= 3)
        val (racing, puzzle, unknown) = selected.games
        effectiveEnable(f.store)
        effectiveSource(f.store, racing.flow(), setOf(2884))
        effectiveUser(f.store, puzzle.flow(), listOf("puzzle"))
        val query = effectiveCaptureQuery(selected, authority(catalog))
        val draft = effectiveSelect(f.store, LibrarySelections(f.store).read(query.context(java.util.UUID.randomUUID())),
            listOf(racing, puzzle, unknown))
        assertEquals(3L, draft.selectedCount)
        val command = LibraryCaptureCommand(java.util.UUID.randomUUID(), draft, query, LibraryCaptureMode.Selected,
            selected.platforms, draft.selectedCount)
        val result = LibraryBulkCapture(f.store).capture(command)
        assertTrue("$result", result is LibraryCaptureResult.Recorded)
        val snapshot = (result as LibraryCaptureResult.Recorded).snapshot
        assertEquals(LibraryCaptureState.Ready, snapshot.state)
        assertEquals("Selected mode keeps the selection, not genre matches", 3L, snapshot.capturedCount)
        val page = LibraryBulkCapture(f.store).page(snapshot).targets
        assertEquals(setOf(racing.gameId, puzzle.gameId, unknown.gameId), page.map { it.gameId }.toSet())
        assertTrue("every selected canonical target is still eligible", page.all { it.eligibleAtCapture })
        assertEquals(selected.games.take(3).associate { it.gameId to it.identityLinkRevision },
            page.associate { it.gameId to it.identityLinkRevision })
    }
}
