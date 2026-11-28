/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

import com.goldenageretro.persistence.LaunchSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The automatic pass over games stored twice (INV-829; Codex release re-audit 3) reaches every item a page at a time:
 * items that are never acted on cannot keep a later one from its turn.
 */
class PreferDevicePagesTest {
    /** [count] items in ID order, read [size] at a time after a cursor, as the library's pages are. */
    private fun pages(count: Int, size: Int = 48): suspend (Int?) -> List<Int> =
        { after -> (1..count).filter { it > (after ?: 0) }.take(size) }

    @Test fun theFortyNinthIsReachedWhenTheFirstFortyEightStay() = runBlocking {
        val seen = mutableListOf<Int>()
        val changed = PreferDevice.everyPage(pages(49), { it }) { seen += it; it == 49 }
        assertEquals("only the 49th was due", 1, changed)
        assertEquals("every item was considered once", (1..49).toList(), seen)
    }

    @Test fun anExactFullPageEndsAfterAnEmptyOne() = runBlocking {
        val seen = mutableListOf<Int>()
        assertEquals(96, PreferDevice.everyPage(pages(96), { it }) { seen += it; true })
        assertEquals((1..96).toList(), seen)
    }

    @Test fun aCursorThatDoesNotMoveEndsThePass() = runBlocking {
        var reads = 0
        val stuck: suspend (Int?) -> List<Int> = { reads++; (1..48).toList() }
        PreferDevice.everyPage(stuck, { 7 }) { false }
        assertEquals("the same page is never read forever", 2, reads)
    }

    /**
     * Codex release re-audit 4: the network copy returns only when the kept game is proven gone; a failed lookup or a
     * game in another app's storage proves nothing, so the person's choice stays.
     */
    @Test fun aCopyReturnsOnlyWhenTheKeptGameIsProvenGone() {
        val ready = LaunchSource.Ready("content://tree", "doc", "Game", "gameboy")
        val away = LaunchSource.FolderAway("content://tree", "doc", "Game", "gameboy")
        fun gone(source: LaunchSource, onDevice: Boolean = true, path: String? = "/storage/emulated/0/Games/game.gb",
            exists: Boolean = true) = PreferDevice.provenGone(source, onDevice, { path }) { exists }
        assertFalse("a lookup that failed", gone(LaunchSource.Unavailable))
        assertFalse("another app's storage cannot be checked", gone(ready, onDevice = false, path = null))
        assertFalse("its file on this device is there", gone(ready, exists = true))
        assertTrue("its file on this device is gone", gone(ready, exists = false))
        assertTrue("the Library no longer lists it", gone(LaunchSource.NotInLibrary))
        assertTrue("the Library found it incomplete on this device", gone(LaunchSource.Incomplete))
        assertTrue("its folder on this device is away", gone(away))
        assertTrue("its folder on this device lost its grant", gone(LaunchSource.FolderUnavailable))
        // Codex release re-audit 5: a person's choice between two network shares survives one share being away.
        assertFalse("a network share away for now", gone(away, onDevice = false))
        assertFalse("a network share without access for now", gone(LaunchSource.FolderUnavailable, onDevice = false))
        assertFalse("incomplete on a network share", gone(LaunchSource.Incomplete, onDevice = false))
        assertFalse("a readable network share", gone(ready, onDevice = false, path = null))
    }
}
