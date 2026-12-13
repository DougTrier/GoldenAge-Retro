/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryBrowseSummary
import com.goldenageretro.persistence.LibraryFolderSelectionResult
import com.goldenageretro.persistence.LibraryScanStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryScanNoticesTest {
    private val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources

    @Test fun unfinishedViewsAndChangedFoldersNeverDisplayCompletion() {
        for (all in listOf(false, true)) {
            val watch = RescanWatch("SNES", all, "manual", "")
            for ((status, message) in listOf(
                LibraryScanStatus.UpdatedViewPending to R.string.scan_status_view_pending,
                LibraryScanStatus.FolderScopeChanged to R.string.scan_status_folder_scope_changed,
                LibraryScanStatus.StoreChanged to R.string.scan_status_store_changed,
            )) {
                assertEquals(resources.getString(message), formatRescanCompletion(resources, watch, status))
            }
            assertNull(formatRescanCompletion(resources, watch, LibraryScanStatus.Stopped))
        }
    }

    @Test fun completedAndUnchangedRescansRetainTheirPlatformName() {
        val watch = RescanWatch("SNES", false, "manual", "")
        assertEquals(resources.getString(R.string.batch_rescan_done, watch.label),
            formatRescanCompletion(resources, watch, LibraryScanStatus.Published(true, 0, 0, 0)))
        assertEquals(resources.getString(R.string.batch_rescan_up_to_date, watch.label),
            formatRescanCompletion(resources, watch, LibraryScanStatus.UpToDate(0, 0, 0)))
    }

    @Test fun partialRescansWarnEvenWhenNoRetainedGameIsUnavailable() {
        val watch = RescanWatch("SNES", false, "manual", "")
        for (unavailable in listOf(0L, 308L)) {
            val status = LibraryScanStatus.Published(false, 7_394, unavailable, 3)
            assertEquals(resources.getString(R.string.batch_rescan_partial, watch.label),
                formatRescanCompletion(resources, watch, status))
            assertEquals(resources.getString(R.string.batch_rescan_all_partial),
                formatRescanCompletion(resources, watch.copy(allPlatforms = true), status))
        }
    }

    @Test fun confirmedPartialViewsOpenButPendingOrUnverifiedViewsDoNot() {
        val stored = LibraryBrowseSummary(java.util.UUID.randomUUID(), java.util.UUID.randomUUID(),
            completeScope = false, visibleCount = 7_394, unavailableCount = 308, unclassifiedCount = 3,
            updatePending = false, userStateEpoch = 1)
        assertTrue(canOpenScannedLibrary(LibraryScanStatus.Published(false, 7_394, 308, 3), null, null, null))
        assertTrue(canOpenScannedLibrary(LibraryScanStatus.UpToDate(7_394, 308, 3), null, null, null))
        assertTrue(canOpenScannedLibrary(null, stored, false, null))
        assertTrue(canOpenScannedLibrary(null, stored, false, LibraryFolderSelectionResult.Cancelled))
        assertFalse(canOpenScannedLibrary(null, stored, false, LibraryFolderSelectionResult.GrantRejected))
        assertFalse(canOpenScannedLibrary(null, stored.copy(updatePending = true), false, null))
        assertFalse(canOpenScannedLibrary(null, stored, null, null))
        assertFalse(canOpenScannedLibrary(null, stored, true, null))
        assertFalse(canOpenScannedLibrary(LibraryScanStatus.UpdatedViewPending, stored, false, null))
        assertFalse(canOpenScannedLibrary(LibraryScanStatus.PublicationUncertain, stored, false, null))
    }

    @Test fun queuedReviewCannotCompleteAMissedPlatformOrFullRescan() {
        for (all in listOf(false, true)) {
            val vm = LibraryBrowserViewModel()
            val admission = ScanAdmission()
            val manual = checkNotNull(admission.claim(choice = false))
            val watch = RescanWatch("SNES", all, manual, "started")
            vm.startRescanWatch(watch)
            assertNull(admission.claim(choice = false))
            assertNull(admission.claim(choice = true))
            val review = checkNotNull(admission.release(manual))
            val done = ScanSession.Finished(LibraryScanStatus.Published(true, 0, 0, 0), 0, 2, token = review)
            resolveRescanNotice(resources, watch, admission.owner, done, vm::finishRescanIfCurrent)
            assertNull(vm.current.rescanWatch)
            assertNull(vm.current.message)
            assertNull(vm.current.transientNotice)
            assertNull(admission.release(review))
        }
    }

    @Test fun matchingFastFinishWinsEvenAfterReleaseOrQueuedHandoff() {
        for (all in listOf(false, true)) {
            val vm = LibraryBrowserViewModel()
            val watch = RescanWatch("SNES", all, "manual", "started")
            vm.startRescanWatch(watch)
            val done = ScanSession.Finished(LibraryScanStatus.UpToDate(0, 0, 0), 0, 4, token = watch.token)
            for (prior in listOf(null, done.copy(token = null), done.copy(token = "other"))) {
                resolveRescanNotice(resources, watch, watch.token, prior, vm::finishRescanIfCurrent)
                assertSame(watch, vm.current.rescanWatch)
                assertEquals("started", vm.current.message)
            }
            val owner = if (all) null else "queued"
            resolveRescanNotice(resources, watch, owner, done, vm::finishRescanIfCurrent)
            val expected = if (all) resources.getString(R.string.batch_rescan_all_up_to_date)
            else resources.getString(R.string.batch_rescan_up_to_date, watch.label)
            assertEquals(expected, vm.current.message)
            assertEquals(expected, vm.current.transientNotice?.text)
            assertNull(vm.current.rescanWatch)
        }
    }

    @Test fun staleCompletionAndStoppedWatchCannotClearANewerBanner() {
        val vm = LibraryBrowserViewModel()
        val old = RescanWatch("SNES", false, "old", "started")
        val current = old.copy(token = "new")
        vm.startRescanWatch(old)
        vm.startRescanWatch(current)
        val done = ScanSession.Finished(LibraryScanStatus.Published(true, 0, 0, 0), 0, 7, token = old.token)
        resolveRescanNotice(resources, old, current.token, done, vm::finishRescanIfCurrent)
        assertSame(current, vm.current.rescanWatch)
        assertEquals("started", vm.current.message)
        val stopped = done.copy(status = LibraryScanStatus.Stopped, token = current.token)
        vm.showTransientMessage("started")
        val newer = checkNotNull(vm.current.transientNotice)
        resolveRescanNotice(resources, current, null, stopped, vm::finishRescanIfCurrent)
        assertNull(vm.current.rescanWatch)
        assertSame(newer, vm.current.transientNotice)
        assertEquals("started", vm.current.message)
    }
}
