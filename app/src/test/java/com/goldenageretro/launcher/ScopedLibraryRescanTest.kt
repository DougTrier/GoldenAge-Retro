/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.mutableStateOf
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryChangeStamp
import com.goldenageretro.persistence.LibraryPlatformFilter
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.ShelfPlatform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScopedLibraryRescanTest {
    private val before = LibraryChangeStamp("a", "first", 1, 2, 3, 4, folderChoices = 5, browseClock = 6)
    private val after = before.copy(browseId = "next", browseHeadRevision = 2, membership = 7, browseClock = 8)
    private val watch = FilterCheckpoint("process", 4, before)
    private val done = ScanSession.Finished(LibraryScanStatus.Published(true, 1, 0, 0), 1, 5, after, "nds")
    private val ds = PlatformLibraryView(LibraryBrowseScope.LIBRARY_VISIBLE, LibraryPlatformFilter("nds"))

    private fun publishedWatch() = LibraryChangeWatch(
        mutableStateOf(watch.copy(scanSeen = done.sequence, stamp = after)),
    ).also { it.notePlatformRefresh(watch.platformRefresh(done), ds) }

    @Test fun retirementAfterTheConfirmedTargetRefreshDoesNotLeaveAnUncertainFolderWarning() {
        val subject = publishedWatch()
        for (membership in listOf(9L, 12L)) {
            val retired = after.copy(membership = membership)
            subject.observeMembership(retired, ds, done, scanning = false)
            assertNull(subject.uncertain)
            assertEquals(retired, subject.checkpoint.stamp)
        }
    }

    @Test fun independentMovementOrAnotherViewKeepsTheWarningAndOriginalCheckpoint() {
        fun warned(
            view: PlatformLibraryView = ds,
            finish: ScanSession.Finished? = done,
            scanning: Boolean = false,
            stamp: LibraryChangeStamp = after,
            subject: LibraryChangeWatch = publishedWatch(),
        ) {
            subject.observeMembership(stamp.copy(membership = 9L), view, finish, scanning)
            assertEquals(9L, subject.uncertain)
            assertEquals(after, subject.checkpoint.stamp)
        }
        warned(view = ds.copy())
        warned(view = ds.copy(filter = LibraryPlatformFilter("gba")))
        warned(scanning = true)
        warned(finish = null)
        warned(finish = done.copy(platformId = null))
        warned(finish = done.copy(sequence = done.sequence + 1))
        warned(finish = done.copy(resetCheckpoint = null))
        warned(finish = done.copy(status = LibraryScanStatus.UpToDate(1, 0, 0)))
        warned(subject = publishedWatch().also { it.markUncertain(8L) })
        warned(subject = publishedWatch().also { it.observeFailed = true })
        warned(subject = publishedWatch().also { it.notePlatformRefresh(null, ds) })
        for (stamp in listOf(after.copy(browseId = "other"), after.copy(browseHeadRevision = 7),
            after.copy(roots = 9), after.copy(folderChoices = 9), after.copy(aliasClock = 9),
            after.copy(browseClock = 9), after.copy(gameState = 9), after.copy(generation = "other"),
            after.copy(storeRevision = 9))) {
            warned(stamp = stamp)
        }
    }

    @Test fun targetedPublicationAndUnchangedFinishKeepTheLiveView() {
        assertEquals("nds", watch.platformRefresh(done))
        val unchanged = done.copy(status = LibraryScanStatus.UpToDate(1, 0, 0), resetCheckpoint = before)
        assertEquals("nds", watch.platformRefresh(unchanged))
        assertNull(watch.platformRefresh(unchanged.copy(platformId = null)))
        assertNull(watch.platformRefresh(done.copy(platformId = null)))
        assertNull(watch.platformRefresh(done.copy(status = LibraryScanStatus.FolderScopeChanged)))
        assertNull(watch.copy(scanSeen = done.sequence).platformRefresh(done))
    }

    @Test fun retainingTitleResultsNeedsTheNextUnchangedScanAndEveryLocalClock() {
        val finish = done.copy(status = LibraryScanStatus.UpToDate(1, 0, 0), resetCheckpoint = before)
        val current = LibraryChangeWatch(mutableStateOf(watch))
        assertTrue(current.unchangedPlatform(finish, ds))
        assertFalse(current.unchangedPlatform(finish.copy(platformId = null), ds))
        assertFalse(current.unchangedPlatform(finish.copy(platformId = "gba"), ds))
        assertFalse(current.unchangedPlatform(finish.copy(sequence = 4L), ds))
        assertFalse(current.unchangedPlatform(finish.copy(sequence = 6L), ds))
        assertFalse(current.unchangedPlatform(done.copy(resetCheckpoint = before), ds))
        assertFalse(current.unchangedPlatform(finish.copy(status = LibraryScanStatus.Stopped), ds))
        for (stamp in listOf(null, after, before.copy(aliasClock = 1), before.copy(storeRevision = 1),
            before.copy(browseClock = 7), before.copy(roots = 5), before.copy(gameState = 4),
            before.copy(folderChoices = 6), before.copy(membership = 5), before.copy(generation = "b"))) {
            assertFalse(current.unchangedPlatform(finish.copy(resetCheckpoint = stamp), ds))
        }
    }

    @Test fun retainingTitleResultsRequiresAnUninterruptedHealthyWatch() {
        val finish = done.copy(status = LibraryScanStatus.UpToDate(1, 0, 0), resetCheckpoint = before)
        fun active(saved: FilterCheckpoint = watch) = LibraryChangeWatch(mutableStateOf(saved))
        for (subject in listOf(active(watch.copy(stamp = null)), active(watch.copy(malformed = true)),
            active(watch.copy(pendingWrite = PendingFilterWrite("a", 1))),
            active().apply { readFailed = true }, active().apply { observeFailed = true },
            active().apply { started = false }, active().apply { markUncertain(7L) })) {
            assertFalse(subject.unchangedPlatform(finish, ds))
        }
    }

    @Test fun roomCanPublishBeforeOrJustAfterTheScanPostsItsFinish() {
        assertEquals("nds", watch.platformPublication(after, "nds", null))
        assertEquals("nds", watch.platformPublication(after, null, done))
        assertNull(watch.platformPublication(after, null, null))
        assertNull(watch.platformPublication(after.copy(browseId = "unrelated"), null, done))
        assertNull(watch.copy(scanSeen = done.sequence).platformPublication(after, null, done))
        assertNull(watch.platformPublication(before.copy(aliasClock = 7), "nds", null))
    }

    @Test fun editingGamesOrFoldersStillUsesTheNormalReset() {
        for (stamp in listOf(after.copy(gameState = 7), after.copy(roots = 8),
            after.copy(folderChoices = 9), after.copy(generation = "b"))) {
            assertNull(watch.platformPublication(stamp, "nds", null))
            assertNull(watch.platformRefresh(done.copy(resetCheckpoint = stamp)))
        }
        assertNull(watch.copy(pendingWrite = PendingFilterWrite("a", 10)).platformRefresh(done))
    }

    @Test fun concurrentProviderPublicationPreservesTheLocalChoiceAndLeavesProviderRowsAlone() {
        assertEquals("nds", ds.localPlatformForPublication())
        assertNull(ds.copy(filter = null).localPlatformForPublication())
        assertNull(ds.copy(filter = LibraryPlatformFilter("provider:android")).localPlatformForPublication())
        assertNull(ds.copy(scope = LibraryBrowseScope.LOCAL_HIDDEN).localPlatformForPublication())
    }

    @Test fun onlyAFreshListMissingTheStillSelectedTargetCanReturnToAll() {
        val check = RescannedPlatform(3, ds, "nds")
        assertFalse(check.removed(ds, 3, listOf(ShelfPlatform("nds", 1))))
        assertTrue(check.removed(ds, 3, emptyList()))
        assertFalse(check.removed(ds, 4, emptyList()))
        assertFalse(check.removed(ds.copy(), 3, emptyList()))
        assertFalse(check.removed(ds.copy(filter = null), 3, emptyList()))
        val gba = ds.copy(filter = LibraryPlatformFilter("gba"))
        assertFalse(check.removed(gba, 3, emptyList()))
        assertFalse(RescannedPlatform(3, gba, "nds").removed(gba, 3, emptyList()))
    }
}
