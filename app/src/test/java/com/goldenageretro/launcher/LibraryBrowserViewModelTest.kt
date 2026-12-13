/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM unit tests for [LibraryBrowserViewModel] immutable state transitions and identity guards. */
class LibraryBrowserViewModelTest {
    private fun authority(words: String, view: Any = Any()) =
        PlayWithAuthority(view, words, false, LocalSearchScope.GAMES, null, 0, null, 0)

    @Test fun launchRefusalOnlyBelongsToTheOriginalSearch() {
        val vm = LibraryBrowserViewModel()
        val view = Any()
        val shown = LibraryLaunchNotice("game", authority("Pokemon", view), "encrypted", null)
        vm.setGameLaunchNotice(shown, shown.text)
        vm.retireLaunchNoticeIfStale(shown, authority("Pokemon", view))
        assertEquals("encrypted", vm.current.message)
        assertSame(shown, vm.current.gameLaunchNotice)
        vm.retireLaunchNoticeIfStale(shown, authority("", view))
        assertNull(vm.current.message)
        assertNull(vm.current.gameLaunchNotice)
    }

    @Test fun retiringAnOldLaunchCannotDismissANewerNoticeOrAnUnrelatedMessage() {
        val vm = LibraryBrowserViewModel()
        val shown = LibraryLaunchNotice("a", authority(""), "storage", null, copyAndPlay = true)
        val next = shown.copy(gameId = "b", authority = authority(""))
        vm.setGameLaunchNotice(shown, "copy first")
        vm.setGameLaunchNotice(next, "copy again")
        vm.retireLaunchNoticeIfStale(shown, next.authority)
        assertSame(next, vm.current.gameLaunchNotice)
        assertEquals("copy again", vm.current.message)
        vm.setMessage("copy again")
        vm.retireLaunchNoticeIfStale(next, authority(""))
        assertNull(vm.current.gameLaunchNotice)
        assertEquals("copy again", vm.current.message)
        vm.setGameLaunchNotice(shown, "copy first")
        vm.showTransientMessage("saved")
        vm.onCloseViewing()
        assertEquals("saved", vm.current.message)
        assertNull(vm.current.gameLaunchNotice)
    }

    @Test fun closingDetailsRetiresTheLongerCopyAndPlayInstruction() {
        val vm = LibraryBrowserViewModel()
        val shown = LibraryLaunchNotice("a", authority(""), "storage", null, copyAndPlay = true)
        vm.setGameLaunchNotice(shown, "copy first")
        assertEquals("copy first", vm.current.message)
        vm.onCloseViewing()
        assertNull(vm.current.gameLaunchNotice)
        assertNull(vm.current.message)
    }

    @Test fun transientMessagesAdvanceNonceAndClearOnlyMatchingNotice() {
        val vm = LibraryBrowserViewModel()
        vm.showTransientMessage("First notice")
        val first = checkNotNull(vm.current.transientNotice)
        assertEquals("First notice", vm.current.message)

        vm.showTransientMessage("Second notice")
        val second = checkNotNull(vm.current.transientNotice)
        assertTrue(second.nonce > first.nonce)

        // Clearing stale notice does nothing.
        vm.clearTransientIfCurrent(first)
        assertEquals(second, vm.current.transientNotice)

        // Clearing current notice removes it.
        vm.clearTransientIfCurrent(second)
        assertNull(vm.current.transientNotice)
        assertNull(vm.current.message)
    }

    @Test fun rescanSuccessCannotReplaceANewerFailureOrLaunchInstruction() {
        val vm = LibraryBrowserViewModel()
        val pending = RescanWatch("Game Boy", false, "scan", "scanning")
        vm.startRescanWatch(pending)
        vm.setMessage("could not save")
        vm.finishRescanIfCurrent(pending, "up to date")
        assertEquals("could not save", vm.current.message)
        vm.startRescanWatch(pending)
        vm.showTransientMessage("could not open folder")
        vm.finishRescanIfCurrent(pending, "up to date")
        assertEquals("could not open folder", vm.current.message)
        vm.startRescanWatch(pending)
        vm.setGameLaunchNotice(null, "choose an emulator")
        vm.finishRescanIfCurrent(pending, "up to date")
        assertNull(vm.current.notices.message)
        assertEquals("choose an emulator", vm.current.message)
    }

    @Test fun expiredNoticeCannotClearEqualTextOnReentryOrAnotherRescan() {
        val vm = LibraryBrowserViewModel()
        vm.showTransientMessage("same")
        val expired = checkNotNull(vm.current.transientNotice)
        vm.resetForExit()
        vm.showTransientMessage("same")
        val current = checkNotNull(vm.current.transientNotice)
        assertEquals(expired.nonce, current.nonce)
        vm.clearTransientIfCurrent(expired)
        assertSame(current, vm.current.transientNotice)
        assertEquals("same", vm.current.message)
        vm.startRescanWatch(RescanWatch("SNES", false, "new", "same"))
        vm.clearTransientIfCurrent(current)
        assertEquals("same", vm.current.message)
        assertNull(vm.current.transientNotice)
        vm.showTransientMessage("same")
        val replaced = checkNotNull(vm.current.transientNotice)
        vm.setMessage("same")
        vm.clearTransientIfCurrent(replaced)
        assertEquals("same", vm.current.message)
        assertNull(vm.current.transientNotice)
    }

    @Test fun setStartedFalseClearsFocusAndReturnTokens() {
        val vm = LibraryBrowserViewModel(initialStarted = true)
        vm.setDetailsReturn(Any())
        vm.setStarted(false)

        assertFalse(vm.current.started)
        assertNull(vm.current.detailsReturn)
        assertNull(vm.current.cardReturn)
        assertNull(vm.current.proofSearchFocus)
        assertNull(vm.current.proofSearchPreview)

        vm.setStarted(true)
        assertTrue(vm.current.started)
    }

    @Test fun pickerAndSelectionTransitionsEnforceAtomicInvariants() {
        val vm = LibraryBrowserViewModel()
        val initialEpoch = vm.current.pickerEpoch
        vm.openPicker()
        assertTrue(vm.current.picking)
        assertNotSame(initialEpoch, vm.current.pickerEpoch)

        // Opening again while already picking preserves epoch.
        val openEpoch = vm.current.pickerEpoch
        vm.openPicker()
        assertSame(openEpoch, vm.current.pickerEpoch)

        // renewPickerIfOpen advances epoch and reports true.
        assertTrue(vm.renewPickerIfOpen())
        assertNotSame(openEpoch, vm.current.pickerEpoch)

        // Opening favorite jobs closes picker cleanly.
        val fav = FavoriteJobsOpening(Any(), null)
        vm.setFavoriteOpening(fav)
        assertFalse(vm.current.picking)
        assertSame(fav, vm.current.favoriteOpening)

        // Closing with wrong token does nothing; closing with matching token clears and bumps selectionRead.
        val readBefore = vm.current.selectionRead
        vm.closeFavoriteIfCurrent(FavoriteJobsOpening(Any(), null))
        assertSame(fav, vm.current.favoriteOpening)
        assertEquals(readBefore, vm.current.selectionRead)

        vm.closeFavoriteIfCurrent(fav)
        assertNull(vm.current.favoriteOpening)
        assertEquals(readBefore + 1, vm.current.selectionRead)
    }

    @Test fun reloadAndGenreRefreshResetTransientStateAtomically() {
        val vm = LibraryBrowserViewModel()
        val scopeBefore = vm.current.gameScopeOwner
        vm.setSelecting(true)
        vm.openPicker()
        vm.markGenreRefreshPending()
        vm.markGenreRetryPending()

        vm.onReloadSameViewReset()
        assertNotSame(scopeBefore, vm.current.gameScopeOwner)
        assertEquals(1, vm.current.reload)
        assertEquals(1, vm.current.filterTurn)
        assertFalse(vm.current.selecting)
        assertFalse(vm.current.picking)

        vm.onGenreRefreshApplied()
        assertEquals(1, vm.current.genreReload)
        assertFalse(vm.current.genreRefreshPending)
        assertFalse(vm.current.genreRetryPending)
        assertNull(vm.current.preparedGenreAuthority)
    }

    @Test fun initialStateFactoryAndSyncEntryPreserveFrameOneStartedAndAnchorSettled() {
        val vm = LibraryBrowserViewModel.factory(
            initialStarted = false,
            initialAnchorSettled = false,
        ).create(LibraryBrowserViewModel::class.java)
        assertFalse(vm.current.started)
        assertFalse(vm.current.anchorSettled)

        // Calling syncEntryIfNeeded while already initialized (config-change reattach) preserves surviving state
        // while refreshing live started state and resetting anchorSettled when an anchor restore is pending (INV-21).
        vm.setAnchorSettled(true)
        vm.setMessage("Preserved across rotation")
        vm.syncEntryIfNeeded(started = true, hasAnchorRestore = true)
        assertFalse(vm.current.anchorSettled)
        assertTrue(vm.current.started)
        assertEquals("Preserved across rotation", vm.current.message)

        // When no anchor restore is pending, anchorSettled remains unchanged on reattach.
        vm.setAnchorSettled(true)
        vm.syncEntryIfNeeded(started = true, hasAnchorRestore = false)
        assertTrue(vm.current.anchorSettled)

        // After resetForExit, syncEntryIfNeeded applies frame-1 entry flags synchronously.
        vm.resetForExit()
        vm.syncEntryIfNeeded(started = false, hasAnchorRestore = true)
        assertFalse(vm.current.started)
        assertFalse(vm.current.anchorSettled)
        assertNull(vm.current.message)
    }
}
