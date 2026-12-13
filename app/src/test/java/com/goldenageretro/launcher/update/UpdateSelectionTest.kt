/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Explicit user actions against a local state flow. No network, APK parsing, or installer session. */
class UpdateSelectionTest {
    @get:Rule val temporary = TemporaryFolder()
    private val earlier = release(2)
    private val newer = release(3)
    private val candidate = File(UpdateStaging.CANDIDATE)

    private fun release(code: Long) = ReleaseFeed.Release(
        "v1.0.0+$code", ReleaseFeed.Version(1, 0, 0, code),
        ReleaseFeed.Asset("test.apk", "", 100), "a".repeat(64), null,
    )

    private fun ready(release: ReleaseFeed.Release) = UpdateState.Ready(
        release, candidate, Admission.Admitted(release.version.code, requireNotNull(release.apkDigest), 100),
    )

    @Test fun newerNoticeCanReplaceAReadyDownloadWithTheSameVersionName() {
        val old = ready(earlier)
        val state = MutableStateFlow<UpdateState>(old)
        assertTrue(UpdateController.claimDownload(old, newer, 1, state))
        assertEquals(UpdateState.Downloading(newer, 0), state.value)
        assertFalse(UpdateController.claimCheck(old, state))
        assertNull(UpdateController.claimInstall(old, state))
        assertEquals(UpdateState.Downloading(newer, 0), state.value)
    }

    @Test fun olderNoticesOrConflictingMetadataCannotReplaceALaterOffer() {
        val offer = UpdateState.Available(newer, "1.0.0")
        val state = MutableStateFlow<UpdateState>(offer)
        for (shown in listOf(offer, ready(newer), UpdateState.Installed(newer))) {
            state.value = shown
            assertFalse(UpdateController.claimDownload(shown, earlier, 1, state))
            assertFalse(UpdateController.claimDownload(shown, newer.copy(apkDigest = "b".repeat(64)), 1, state))
            assertSame(shown, state.value)
        }
        state.value = offer
        assertFalse(UpdateController.claimDownload(UpdateState.Available(earlier, "1.0.0"), earlier, 1, state))
        assertTrue(UpdateController.claimDownload(offer, newer, 1, state))
    }

    @Test fun anIdenticalNoticeReusesTheReadyFileUntilAnExplicitDiscard() {
        val current = ready(earlier)
        val state = MutableStateFlow<UpdateState>(current)
        assertFalse(UpdateController.claimDownload(current, earlier, 1, state))
        assertSame(current, state.value)
        assertTrue(UpdateController.claimCheck(current, state))
        assertSame(UpdateState.Checking, state.value)
        assertNull(UpdateController.claimInstall(current, state))
        state.value = UpdateState.Idle
        assertFalse(UpdateController.claimDownload(UpdateState.Idle, earlier, 2, state))
        assertTrue(UpdateController.claimDownload(UpdateState.Idle, newer, 2, state))
    }

    @Test fun checksAndNoticesCannotInterruptAnActiveOperation() {
        for (current in listOf(UpdateState.Checking, UpdateState.Downloading(earlier, 12),
            UpdateState.Verifying(earlier), UpdateState.Confirming(earlier, 37, null))) {
            val state = MutableStateFlow<UpdateState>(current)
            assertFalse(UpdateController.claimDownload(current, newer, 1, state))
            assertFalse(UpdateController.claimCheck(current, state))
            assertNull(UpdateController.claimInstall(ready(earlier), state))
            assertSame(current, state.value)
        }
    }

    @Test fun staleInstallClicksCannotClaimAReplacementEvenForTheSameBytesAndPath() {
        val old = ready(earlier)
        for (release in listOf(earlier, newer)) {
            val current = ready(release)
            val feed = MutableStateFlow<UpdateState>(current)
            assertNull(UpdateController.claimInstall(old, feed))
            assertSame(current, feed.value)
            assertEquals(UpdateState.Verifying(release), UpdateController.claimInstall(current, feed))
            assertNull(UpdateController.claimInstall(current, feed))

            val oldFile = FriendUpdateState.Ready("1.0.0", candidate, old.admitted)
            val file = FriendUpdateState.Ready("1.0.0", candidate, current.admitted)
            val friend = MutableStateFlow<FriendUpdateState>(file)
            assertFalse(FriendUpdate.claimInstall(oldFile, friend))
            assertSame(file, friend.value)
            assertTrue(FriendUpdate.claimInstall(file, friend))
            assertFalse(FriendUpdate.claimInstall(file, friend))
        }
    }

    @Test fun delayedCleanupCanNeitherCrossDirectoriesNorRemoveANewCandidate() = runBlocking {
        val feed = UpdateStagingQueue()
        val friend = UpdateStagingQueue()
        val download = temporary.newFolder("update")
        val picked = temporary.newFolder("update-friend")
        val previous = File(download, UpdateStaging.CANDIDATE).apply { writeText("old") }
        val selected = File(picked, UpdateStaging.CANDIDATE)
        val clearing = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val state = MutableStateFlow<UpdateState>(UpdateState.Idle)
        val clear = feed.clearIfIdle({ state.value == UpdateState.Idle }) {
            clearing.countDown()
            resume.await(10, TimeUnit.SECONDS)
            UpdateStaging.clear(download)
        }
        try {
            assertTrue(clearing.await(5, TimeUnit.SECONDS))
            assertTrue(UpdateController.claimDownload(UpdateState.Idle, newer, 1, state))
            val queued = feed.launch { previous.writeText("new") }
            friend.launch { selected.writeText("choice") }.join()
            assertEquals("choice", selected.readText())
            assertFalse(queued.isCompleted)
            resume.countDown()
            queued.join()
            state.value = ready(newer)
            feed.clearIfIdle({ state.value == UpdateState.Idle }) { UpdateStaging.clear(download) }.join()
            assertEquals("new", previous.readText())
            assertEquals("choice", selected.readText())
        } finally {
            resume.countDown()
            clear.join()
        }
    }
}
