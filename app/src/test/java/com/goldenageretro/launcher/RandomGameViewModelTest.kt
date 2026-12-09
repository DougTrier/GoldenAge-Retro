/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM unit tests for [RandomGameViewModel] exclusion readiness, write tracking, and viewing/recovery modals. */
class RandomGameViewModelTest {
    @Test fun spinRequiresExclusionsLoadedAndZeroPendingWrites() {
        val vm = RandomGameViewModel.factory.create(RandomGameViewModel::class.java)
        assertFalse(vm.current.canSpinExclusions)

        vm.onExclusionsLoaded(readable = true)
        assertTrue(vm.current.exclusionsReady)
        assertFalse(vm.current.exclusionsWarning)
        assertTrue(vm.current.canSpinExclusions)

        vm.beginExclusionWrite()
        assertEquals(1, vm.current.pendingExclusionWrites)
        assertFalse(vm.current.canSpinExclusions)

        vm.finishExclusionWrite(saved = false)
        assertEquals(0, vm.current.pendingExclusionWrites)
        assertTrue(vm.current.exclusionsWarning)
        assertTrue(vm.current.canSpinExclusions)

        // Extra finish clamps cleanly at zero rather than going negative.
        vm.finishExclusionWrite(saved = true)
        assertEquals(0, vm.current.pendingExclusionWrites)
        assertFalse(vm.current.exclusionsWarning)
    }

    @Test fun recheckExclusionsIncrementsAttemptAndSpinClearsRecovery() {
        val vm = RandomGameViewModel()
        assertEquals(0, vm.current.exclusionsAttempt)
        vm.recheckExclusions()
        assertEquals(1, vm.current.exclusionsAttempt)

        val game = ReelGame(
            id = "g1", title = "Chrono Trigger", platformId = "snes", identityLinkRevision = 1L, preview = null,
        )
        vm.showRecovery(game)
        assertEquals(game, vm.current.recovery)

        vm.onSpinBegun()
        assertNull(vm.current.recovery)
    }

    @Test fun openViewingClearsRecoveryAndCloseViewingOrResetClearsPreview() {
        val vm = RandomGameViewModel()
        val reelGame = ReelGame(
            id = "g2", title = "Super Metroid", platformId = "snes", identityLinkRevision = 1L, preview = null,
        )
        val preview = LibraryGamePreview(
            gameId = UUID.randomUUID(),
            platformId = "snes",
            title = "Super Metroid",
            titleSource = LibraryTitleSource.SOURCE_LABEL,
            unavailable = false,
            favorite = true,
            hidden = false,
            favoriteRevision = 1L,
            hiddenRevision = 0L,
            identityLinkRevision = 1L,
            editable = true,
        )
        vm.showRecovery(reelGame)
        vm.openViewing(preview)
        assertNull(vm.current.recovery)
        assertEquals(preview, vm.current.viewing)

        vm.closeViewing()
        assertNull(vm.current.viewing)

        vm.openViewing(preview)
        vm.onExclusionsLoaded(readable = true)
        assertTrue(vm.current.canSpinExclusions)
        // Reattaching to a recreated RandomGamePanelState (rotation) clears exclusionsReady until reloaded,
        // while preserving surviving preview state.
        vm.onReattachHostState()
        assertFalse(vm.current.exclusionsReady)
        assertFalse(vm.current.canSpinExclusions)
        assertEquals(preview, vm.current.viewing)

        vm.resetForExit()
        assertNull(vm.current.viewing)
        assertFalse(vm.current.exclusionsReady)
    }
}
