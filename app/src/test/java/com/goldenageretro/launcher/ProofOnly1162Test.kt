/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryChange
import com.goldenageretro.persistence.LibraryChangeStamp
import org.junit.Assert.assertEquals
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import java.util.UUID
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-852 (baseline 1093's finding, fixed in 1162): a scan's background hashing moves only the alias proof clock, and
 * the Library went back to All, ending the person's platform and words. Such a change is still a change (baseline 862:
 * the page is read again whole), but it keeps the view; every other change is the full reset as before.
 */
class ProofOnly1162Test {
    private val base = LibraryChangeStamp("generation-a", "browse-a", browseHeadRevision = 4, gameState = 7, roots = 2,
        membership = 30, folderChoices = 5, browseClock = 9, storeRevision = 11, aliasClock = 1000)

    @Test fun onlyTheProofClockMovingIsProofOnlyAndStillAChange() {
        val hashed = base.copy(aliasClock = 2000)
        assertTrue(proofOnly(hashed, base))
        assertEquals("baseline 862: an alias-only move is never Unchanged", LibraryChange.Changed, hashed.against(base))
        assertTrue("membership moving with it resets nothing on its own", proofOnly(hashed.copy(membership = 31), base))
        assertTrue("clocks that are only ordered, never compared, do not matter",
            proofOnly(hashed.copy(browseClock = 10, storeRevision = 12), base))
    }

    @Test fun anyLibraryChangeAlongsideTheProofsIsTheFullReset() {
        val hashed = base.copy(aliasClock = 2000)
        for (changed in listOf(hashed.copy(generation = "generation-b"), hashed.copy(browseId = "browse-b"),
            hashed.copy(browseHeadRevision = 5), hashed.copy(gameState = 8), hashed.copy(roots = 3),
            hashed.copy(folderChoices = 6))) {
            assertFalse(changed.toString(), proofOnly(changed, base))
            assertEquals(LibraryChange.Changed, changed.against(base))
        }
    }

    @Test fun focusAfterProofRefreshRequiresTheNewExactOccurrenceAndGameId() {
        val game = LibraryGamePreview(UUID(0, 1), "nes", "Golf", LibraryTitleSource.SOURCE_LABEL,
            false, false, false, 0, 0, 0, true)
        val context = LibraryQueryContext("Golf", null, reload = 2)
        val scope = ProofSearchFocus.Scope(context, PlatformLibraryView(LibraryBrowseScope.LIBRARY_VISIBLE, null),
            Any(), selectionRead = 0)
        val request = ProofSearchFocus(game.gameId.toString(), scope, inputTurn = 3)
        val current = QueryOccurrence(context)
        val ready = LibraryQuery.Ready(current, listOf(game))

        assertEquals(game.gameId.toString(), request.target(current, ready))
        val superseded = ready.copy(occurrence = QueryOccurrence(context))
        assertEquals(LibraryQuery.Loading(current), currentQuery(current, false, superseded))
        assertNull(request.target(current, superseded))
        assertNull(request.target(current, ready.copy(games = listOf(game.copy(gameId = UUID(0, 2))))))
        assertTrue(request.holds(scope, 3))
        assertFalse(request.holds(scope, 4))
        assertFalse(request.holds(scope.copy(owner = Any()), 3))
        assertFalse(request.holds(scope.copy(selectionRead = 1), 3))
        assertFalse(request.holds(scope.copy(query = context.copy(genres = 1)), 3))
    }

    @Test fun verifyingPicturesNeverBecomeASearchAnswerOrSurviveRetiredInputs() {
        val context = LibraryQueryContext("Golf", "nes", reload = 2)
        val view = PlatformLibraryView(LibraryBrowseScope.LIBRARY_VISIBLE, null)
        val scope = ProofSearchFocus.Scope(context, view, Any(), selectionRead = 0)
        val cards = listOf(ProofCardPlacement(ProofCardPicture("Golf", "NES", null), IntOffset.Zero, IntSize(80, 120)))
        val preview = ProofSearchPreview(scope, "G", 3, cards)
        val current = QueryOccurrence(context)
        val previous = LibraryQuery.Ready(QueryOccurrence(context.copy(reload = 1)), emptyList())
        val loading = currentQuery(current, false, previous)

        assertEquals(LibraryQuery.Loading(current), loading)
        assertEquals(cards, preview.pictureFor(scope, "G", 3, loading, true))
        assertNull(preview.pictureFor(scope, "G", 4, loading, true))
        assertNull(preview.pictureFor(scope, "H", 3, loading, true))
        assertNull(preview.pictureFor(scope, "G", 3, loading, false))
        assertNull(preview.pictureFor(scope, "G", 3, null, true))
        assertNull(preview.pictureFor(scope, "G", 3, previous, true))
        assertNull(preview.pictureFor(scope, "G", 3, LibraryQuery.Ready(current, emptyList()), true))
        assertNull(preview.pictureFor(scope, "G", 3, currentQuery(current, true, previous), true))
        for (changed in listOf(scope.copy(owner = Any()), scope.copy(selectionRead = 1),
            scope.copy(query = context.copy(words = "Racing")), scope.copy(query = context.copy(platform = "snes")),
            scope.copy(query = context.copy(genres = 1)), scope.copy(query = context.copy(reload = 3)))) {
            assertNull(preview.pictureFor(changed, "G", 3, LibraryQuery.Loading(QueryOccurrence(changed.query)), true))
        }
    }

    @Test fun noProofMoveIsNeverProofOnly() {
        assertFalse(proofOnly(base, base))
        assertFalse(proofOnly(base.copy(membership = 31), base))
        assertFalse(proofOnly(base.copy(gameState = 8), base))
    }

    @Test fun proofRefreshKeyGateConsumesDismissingPressAndMatchingUpOnly() {
        val gate = ProofRefreshKeyGate()
        var retired = 0
        var active = true
        val unbind = gate.bind {
            if (active) { active = false; retired++; true } else false
        }
        // Volume and cancelled keys neither retire nor consume.
        assertFalse(gate.onKey(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_VOLUME_DOWN, false))
        assertFalse(gate.onKey(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BUTTON_A, true))
        assertEquals(0, retired)
        assertTrue(active)

        // Controller confirm during preview retires picture and consumes both DOWN and matching UP.
        assertTrue(gate.onKey(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BUTTON_A, false))
        assertEquals(1, retired)
        assertFalse(active)
        assertTrue(gate.onKey(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BUTTON_A, false))
        // Subsequent presses pass through untouched.
        assertFalse(gate.onKey(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BUTTON_A, false))
        assertFalse(gate.onKey(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BUTTON_A, false))
        unbind()
    }

    @Test fun proofRefreshKeyGateRetiresPreviewOnBackWithoutSwallowingBack() {
        val gate = ProofRefreshKeyGate()
        var retired = 0
        val unbind = gate.bind { retired++; true }
        assertFalse(gate.onKey(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK, false))
        assertEquals(1, retired)
        assertFalse(gate.onKey(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK, false))
        unbind()
        assertFalse(gate.onKey(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_DOWN, false))
        assertEquals(1, retired)
    }
}
