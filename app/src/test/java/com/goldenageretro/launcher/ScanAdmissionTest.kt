/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.LibraryScanStatus
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanAdmissionTest {
    @Test fun folderActionsAndResultChangeTogetherEvenForAFastRefresh() = runBlocking {
        val admission = ScanAdmission()
        val seen = mutableListOf<FolderScanState>()
        val observer = launch(Dispatchers.Unconfined) { admission.folders.collect { seen += it } }
        try {
            val first = checkNotNull(admission.claim(false))
            val published = ScanSession.Finished(
                LibraryScanStatus.Published(true, 7394, 0, 3), 7518, 1, token = first)
            admission.release(first, published)
            val second = checkNotNull(admission.claim(false))
            val current = ScanSession.Finished(
                LibraryScanStatus.UpToDate(7394, 0, 3), 7518, 2, token = second)
            admission.release(second, current)
            assertEquals(listOf(FolderScanState(), FolderScanState(first), FolderScanState(result = published),
                FolderScanState(second), FolderScanState(result = current)), seen)
            assertEquals(current, admission.folders.value.visibleResult(first))
            assertNull(admission.folders.value.visibleResult(second))
        } finally {
            observer.cancelAndJoin()
        }
    }

    @Test fun queuedScanNeverExposesPriorCompletionOrAcceptsItsStop() {
        val admission = ScanAdmission()
        val platform = checkNotNull(admission.claim(false))
        val done = ScanSession.Finished(
            LibraryScanStatus.UpToDate(26, 0, 0), 4, 1, platformId = "n64", token = platform)
        assertNull(admission.claim(true))
        val next = checkNotNull(admission.release(platform, done))
        assertEquals(FolderScanState(next), admission.folders.value)
        assertFalse(admission.requestStop(platform))
        assertTrue(admission.stillRequested(next))
        // Failure before posting a new finish must not revive the previous success.
        admission.release(next, done)
        assertEquals(FolderScanState(), admission.folders.value)
    }

    @Test fun stoppedWorkDecisionBelongsToExactlyOneSubmission() {
        val admission = ScanAdmission()
        for (kept in listOf(false, true, null)) {
            val token = checkNotNull(admission.claim(false))
            val stopped = ScanSession.Finished(LibraryScanStatus.Stopped, null, 1,
                token = token, stoppedWorkKept = kept)
            admission.release(token, stopped)
            assertEquals(stopped, admission.folders.value.result)
            assertEquals(kept == true,
                canContinueScan(admission.folders.value.result, LibraryScanStatus.RecoveryAvailable))
        }
        assertTrue(canContinueScan(null, LibraryScanStatus.Stopped))
        assertTrue(canContinueScan(null, LibraryScanStatus.RecoveryAvailable))
        assertFalse(canContinueScan(null, null))
        assertFalse(canContinueScan(ScanSession.Finished(LibraryScanStatus.Failed, null, 2),
            LibraryScanStatus.RecoveryAvailable))
        val next = checkNotNull(admission.claim(false))
        assertNull(admission.folders.value.result)
        admission.release(next)
        assertEquals(FolderScanState(), admission.folders.value)
    }

    @Test fun stopDuringControllerCreationIsVisibleEvenBeforeTheStopCoroutineRuns() = runBlocking {
        val admission = ScanAdmission()
        val first = checkNotNull(admission.claim(choice = false))
        assertTrue(admission.mayEnterController(first))
        assertTrue(admission.requestStop(first))
        assertFalse(admission.stillRequested(first))
        admission.release(first)
        val next = checkNotNull(admission.claim(choice = false))
        assertFalse(admission.requestStop(first))
        admission.stopIfOwned(first) { error("stale stop") }
        assertTrue(admission.stillRequested(next))
    }

    @Test fun dispatchedStopMustFinishBeforeTheSuccessorCanUseTheController() = runBlocking {
        val admission = ScanAdmission()
        val old = checkNotNull(admission.claim(choice = false))
        assertTrue(admission.mayEnterController(old))
        assertNull(admission.claim(choice = true))
        val allowReturn = CompletableDeferred<Unit>()
        val stopping = launch(start = CoroutineStart.UNDISPATCHED) {
            admission.stopIfOwned(old) { allowReturn.await() }
        }
        val next = checkNotNull(admission.release(old))
        val entry = async(start = CoroutineStart.UNDISPATCHED) { admission.mayEnterController(next) }
        try {
            assertFalse(entry.isCompleted)
        } finally {
            allowReturn.complete(Unit)
        }
        stopping.join()
        assertTrue(entry.await())
        admission.stopIfOwned(old) { error("Delayed Stop reached the next controller") }
        assertTrue(admission.mayEnterController(next))
    }

    @Test fun stopBeforeTheWorkerStartsPreventsItsScanAndLeavesTheNextOneAvailable() = runBlocking {
        val admission = ScanAdmission()
        val old = checkNotNull(admission.claim(choice = false))
        admission.stopIfOwned(old) {}
        assertFalse(admission.mayEnterController(old))
        assertNull(admission.release(old))
        val next = checkNotNull(admission.claim(choice = false))
        assertTrue(admission.mayEnterController(next))
    }

    @Test fun repeatedChoicesReserveOneFullSuccessorWithoutAnIdleGap() = runBlocking {
        val admission = ScanAdmission()
        val states = mutableListOf<Boolean>()
        val observer = launch(Dispatchers.Unconfined) { admission.running.collect { states += it } }
        try {
            val platform = checkNotNull(admission.claim(choice = false))
            repeat(20) { assertNull(admission.claim(choice = false)) }
            assertFalse(admission.queued)
            repeat(20) { assertNull(admission.claim(choice = true)) }
            assertTrue(admission.queued)
            val full = checkNotNull(admission.release(platform))
            assertNotEquals(platform, full)
            assertEquals(full, admission.owner)
            assertFalse(admission.queued)
            assertNull(admission.claim(choice = false))
            assertTrue(runCatching { admission.release(platform) }.isFailure)
            assertEquals(full, admission.owner)
            assertNull(admission.release(full))
            assertNull(admission.owner)
            assertEquals(listOf(false, true, false), states)
        } finally {
            observer.cancelAndJoin()
        }
    }

    @Test fun aChoiceRacingAManualStartEitherOwnsTheScanOrIsReservedForTheNextOne() {
        val workers = Executors.newFixedThreadPool(2)
        try {
            repeat(40) {
                val admission = ScanAdmission()
                val ready = CyclicBarrier(2)
                fun submit(choice: Boolean) = workers.submit<String?> {
                    ready.await(5, TimeUnit.SECONDS)
                    admission.claim(choice)
                }
                val manual = submit(false)
                val choice = submit(true)
                val first = manual.get(10, TimeUnit.SECONDS)
                val second = choice.get(10, TimeUnit.SECONDS)
                assertTrue((first == null) != (second == null))
                val full = second ?: checkNotNull(admission.release(checkNotNull(first)))
                assertEquals(full, admission.owner)
                assertNull(admission.release(full))
                assertFalse(admission.running.value)
            }
        } finally {
            workers.shutdownNow()
        }
    }
}
