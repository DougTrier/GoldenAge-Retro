/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.LibraryChangeStamp
import com.goldenageretro.persistence.LibraryScanStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-873 (baseline 1168's finding): a scan's finish carries the stamp read before its content-hash pass moved the
 * alias proof clock, so the Library's first look after both reset to that older stamp and then read the page again for
 * proofs its own read already had. When the pass ends and only that clock moved, the same finish carries the newer
 * stamp; a newer finish, or any other movement, keeps what was published.
 */
class ScanFinishSettle873Test {
    private val reset = LibraryChangeStamp("generation-a", "browse-a", browseHeadRevision = 4, gameState = 7, roots = 2,
        membership = 30, folderChoices = 5, browseClock = 9, storeRevision = 11, aliasClock = 1000)
    private val finish = ScanSession.Finished(LibraryScanStatus.Published(true, 12, 0, 0), 12, 3, reset)

    private fun settled(now: LibraryChangeStamp?,
        state: MutableStateFlow<ScanSession.Finished?> = MutableStateFlow(finish)) =
        state.also { runBlocking { ScanSession.settle(it) { now } } }.value

    @Test fun onlyTheProofClockMovingCarriesTheNewerStampUnderTheSameFinish() {
        val hashed = reset.copy(aliasClock = 2000, storeRevision = 40)
        val after = settled(hashed)
        assertEquals("the same finish: a Library that already took it ignores it", 3L, after?.sequence)
        assertEquals(hashed, after?.resetCheckpoint)
        assertEquals(finish.status, after?.status)
        assertEquals(finish.files, after?.files)
    }

    @Test fun anyOtherMovementKeepsThePublishedCheckpoint() {
        val hashed = reset.copy(aliasClock = 2000)
        for (other in listOf(hashed.copy(generation = "generation-b"), hashed.copy(browseId = "browse-b"),
            hashed.copy(browseHeadRevision = 5), hashed.copy(gameState = 8), hashed.copy(roots = 3),
            hashed.copy(folderChoices = 6), hashed.copy(membership = 31), hashed.copy(browseClock = 10))) {
            assertFalse("$other", ScanSession.proofsOnlyMoved(other, reset))
            assertSame("$other", finish, settled(other))
        }
    }

    @Test fun noProofMovementOrAnOlderClockChangesNothing() {
        assertSame(finish, settled(reset))
        assertSame(finish, settled(reset.copy(storeRevision = 50)))
        assertSame(finish, settled(reset.copy(aliasClock = 999)))
        assertSame("an unreadable stamp", finish, settled(null))
        assertTrue(ScanSession.proofsOnlyMoved(reset.copy(aliasClock = 1001), reset))
    }

    @Test fun aNewerFinishOrNoCheckpointIsNeverReplaced() {
        val newer = finish.copy(sequence = 4)
        val state = MutableStateFlow<ScanSession.Finished?>(finish)
        runBlocking { ScanSession.settle(state) { state.value = newer; reset.copy(aliasClock = 2000) } }
        assertSame("a finish published while the stamp was read wins", newer, state.value)
        val none = finish.copy(resetCheckpoint = null)
        assertSame(none, settled(reset.copy(aliasClock = 2000), MutableStateFlow(none)))
        assertEquals(null, settled(reset.copy(aliasClock = 2000), MutableStateFlow(null)))
    }
}
