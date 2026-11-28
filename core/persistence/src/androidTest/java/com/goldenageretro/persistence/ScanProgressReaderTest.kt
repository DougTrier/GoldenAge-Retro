/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Live scan progress read from saved state, step by step through a real fixture scan (IMPLEMENTATION-BASELINE-31). */
@RunWith(AndroidJUnit4::class)
class ScanProgressReaderTest {
    private val single = RootScopeProofVerifier { _, _ -> error("single folder") }

    @Test fun eachStepReportsItsOwnTruthfulCounts() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments = 70; f.folderDepth = 2; f.roots(1)
            val reader = ScanProgressReader.forTesting(f.store)
            assertNull("no scan yet", reader.read())

            // Walk and disc-set check only: the next step is reading headers.
            assertEquals(LibraryScanStatus.DescriptorChecksFinished, f.controller().scanGames())
            val walked = requireNotNull(reader.read())
            assertEquals(ScanStep.ReadingHeaders, walked.step)
            val files = f.count("scan_observation", "mimeType IS NULL OR mimeType<>'vnd.android.document/directory'")
            val folders = f.count("scan_observation", "mimeType='vnd.android.document/directory'")
            assertEquals(files, walked.filesChecked); assertEquals(folders, walked.foldersChecked)
            assertTrue("a real tree was walked: $walked", walked.filesChecked > 70 && walked.foldersChecked >= 2)
            assertEquals(0L, walked.foldersQueued)
            assertNull("no total while walking or reading headers", walked.total)

            // Preparation finished, nothing published yet: publishing is next, still no invented total.
            val action = (ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action
            val preparation = LibraryPreparationCoordinator.forStore(f.store, single)
            try { assertEquals(LibraryScanStatus.PreparationFinished, preparation.run(action)) } finally { preparation.close() }
            assertEquals(ScanStep.Publishing, requireNotNull(reader.read()).step)

            // Projection published: the view step reports X of Y against the published entry count.
            val progress = LibraryProjectionProgress.forStore(f.store)
            try {
                var state = (progress.begin(action.actionId) as LibraryProjectionResult.Found).state
                repeat(2000) {
                    if (state.phase == "published") return@repeat
                    state = (progress.advance(UUID.fromString(state.buildId), state.buildRevision) as LibraryProjectionResult.Found).state
                }
                assertEquals("published", state.phase)
                val view = requireNotNull(reader.read())
                assertEquals(ScanStep.BuildingView, view.step)
                assertEquals(state.entryCount, view.total)
            } finally { progress.close() }
        }
    }

    @Test fun preparingReportsDoneOfEveryWalkedItem() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments = 70; f.roots(1)
            assertEquals(LibraryScanStatus.DescriptorChecksFinished, f.controller().scanGames())
            val action = (ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action
            val walked = f.count("scan_observation")
            // Start preparation so its durable row exists, then read before it finishes. The generation is read first:
            // snapshot() takes its own connection, so calling it inside the transaction deadlocks.
            val generation = f.store.snapshot().generation
            f.store.assetTransaction {
                execSQL("INSERT INTO library_preparation(actionId,attemptId,ownerGeneration,registryRevision,actionRevision,nextScanSequence,evidenceRevision,preparationRevision,phase,capturedRootCount,completedRootCount,observationCount,boundCount,directoryCount,unresolvedCount) " +
                    "VALUES ('${action.actionId}','${UUID.randomUUID()}','$generation',1,1,1,1,1,'preparing',1,0,12,0,0,0)")
            }
            val preparing = requireNotNull(ScanProgressReader.forTesting(f.store).read())
            assertEquals(ScanStep.Preparing, preparing.step)
            assertEquals(12L, preparing.done); assertEquals(walked, preparing.total)
        }
    }
}
