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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline442 effective-genre FUNCTIONAL scale tests on the existing qualified large library (baseline197/206): a
 * small same-helper control, then 50,000 synthetic plus 15 real published games (50,015, never "exactly 50,000").
 * Expected sets come from [Genre442Plan]; the production enumeration and final seal are the real ones. No timing claim.
 */
@RunWith(AndroidJUnit4::class)
class EffectiveGenreScaleTest {
    private fun captured(sealed: EffectiveCaptureSealed) = sealed.frames.flatMap { it.targets }.map { it.gameId }

    /** The same helper, plan and oracle on a small library, so a large failure is not a fixture failure. */
    @Test fun aSmallSameHelperControlProvesThePlanAndOracle() = runBlocking {
        withLargeLibrary(CONTROL) { library ->
            val prepared = genre442Prepare(library)
            assertEquals(CONTROL + LargeLibraryShape.REAL_HEAD, prepared.scoped.games.size)
            genre442AssertInput(prepared, genre442Input(library.store, prepared.scoped))
            val catalog = library.catalog()
            val authority = try { checkNotNull(catalog.effectiveGenreAuthority()) } finally { catalog.close() }
            val command = effectiveCaptureCommand(library.store, prepared.scoped,
                effectiveCaptureQuery(prepared.scoped, authority), prepared.plan.racing.size.toLong())
            val sealed = effectiveEnumerateThenSeal(library.store, command) { }
            assertNull(sealed.sealFailure)
            assertEquals(prepared.plan.racing, captured(sealed).toSet())
        }
    }

    /** The complete public effective input at 50,015 games: counts, winners, reset, child and typed matches. */
    @Test fun theFiftyThousandEffectiveInputHasExactCountsWinnersAndMatches() = runBlocking {
        withLargeLibrary(FIFTY_THOUSAND) { library ->
            val prepared = genre442Prepare(library)
            assertEquals("50,000 synthetic plus 15 real", FIFTY_THOUSAND + LargeLibraryShape.REAL_HEAD,
                prepared.scoped.games.size)
            genre442AssertInput(prepared, genre442Input(library.store, prepared.scoped))
        }
    }

    /** Query4 across every 200-row page and 48-game batch at 50,015 games, sealed Ready with exact membership. */
    @Test fun theFiftyThousandQuery4CaptureSealsExactlyThePlannedMembers() = runBlocking {
        withLargeLibrary(FIFTY_THOUSAND) { library ->
            val prepared = genre442Prepare(library)
            val catalog = library.catalog()
            val authority = try { checkNotNull(catalog.effectiveGenreAuthority()) } finally { catalog.close() }
            val command = effectiveCaptureCommand(library.store, prepared.scoped,
                effectiveCaptureQuery(prepared.scoped, authority), prepared.plan.racing.size.toLong())
            val sealed = effectiveEnumerateThenSeal(library.store, command) { }
            val pages = sealed.frames.count { !it.complete }
            assertTrue("every 200-row page enumerated: $pages",
                pages.toLong() >= (prepared.scoped.games.size + LibraryCaptureEnumeration.PAGE_SIZE - 1) /
                    LibraryCaptureEnumeration.PAGE_SIZE)
            assertEquals("every scoped game visited", prepared.scoped.games.size.toLong(), sealed.frames.last().visited)
            val members = captured(sealed)
            assertEquals("no duplicated target", members.size, members.toSet().size)
            assertEquals("exactly the planned racing games, canonical order",
                prepared.plan.racing.sortedBy { it.toString() }, members)
            assertNull(sealed.sealFailure)
            val resolved = sealed.resolved as LibraryCaptureResult.Recorded
            assertEquals(LibraryCaptureState.Ready, resolved.snapshot.state)
            assertEquals(prepared.plan.racing.size.toLong(), resolved.snapshot.capturedCount)
        }
    }

    /** A source-only revocation after fixed enumeration refuses Ready at 50,015 games, shared revision unchanged. */
    @Test fun aFiftyThousandSourceOnlyRevocationBeforeSealRefusesReady() = runBlocking {
        withLargeLibrary(FIFTY_THOUSAND) { library ->
            val prepared = genre442Prepare(library)
            val catalog = library.catalog()
            val authority = try { checkNotNull(catalog.effectiveGenreAuthority()) } finally { catalog.close() }
            val command = effectiveCaptureCommand(library.store, prepared.scoped,
                effectiveCaptureQuery(prepared.scoped, authority), prepared.plan.racing.size.toLong())
            val sealed = effectiveEnumerateThenSeal(library.store, command) {
                val shared = library.store.snapshot().revision
                effectiveSignOut(library.store, prepared.reference)
                assertEquals("source-only revocation leaves the shared revision", shared,
                    library.store.snapshot().revision)
            }
            assertEquals("the fixed enumeration itself was exact", prepared.plan.racing, captured(sealed).toSet())
            assertEquals(LibraryCaptureFailure.Changed, sealed.sealFailure)
            assertEquals(LibraryCaptureState.Capturing,
                (sealed.resolved as LibraryCaptureResult.Recorded).snapshot.state)
        }
    }

    private companion object {
        const val CONTROL = 1_000
        const val FIFTY_THOUSAND = 50_000
    }
}
