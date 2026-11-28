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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * This device's measured full-scan rates and the whole-scan estimate (IMPLEMENTATION-BASELINE-36). Doug: "the is why we
 * estimated, it is not exact". Only a first or Start fresh scan records; a rescan never does.
 */
@RunWith(AndroidJUnit4::class)
class ScanRateTest {
    private val single = RootScopeProofVerifier { _, _ -> error("single folder") }

    private suspend fun full(f: LibraryScanFixture, fresh: Boolean = false) = f.controller(
        preparation = { LibraryPreparationCoordinator.forStore(f.store, single) },
        publication = { LibraryPublicationCoordinator.forStore(f.store) }, fastPath = true).scanGames(fresh)

    private suspend fun revision(f: LibraryScanFixture) = f.store.assetTransaction {
        usePrepared("SELECT max(recordedRevision) FROM scan_rate") { it.step(); if (it.isNull(0)) null else it.getLong(0) }
    }

    @Test fun aFirstScanRecordsEveryStageARescanNothingAndAFreshScanReplacesThem() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments = 20; f.roots(1)
            assertTrue(full(f) is LibraryScanStatus.Published)
            assertEquals(5L, f.count("scan_rate"))
            assertEquals("every stage measured in listed files and folders", 5L, f.count("scan_rate", "items=${f.count("scan_observation")}"))
            assertEquals(1L, revision(f))
            f.extraOrdinaryDocuments = 21
            assertTrue("a rescan rebuilds", full(f) is LibraryScanStatus.Published)
            assertEquals("a rescan's reuse-dependent speed is never recorded", 1L, revision(f))
            assertTrue(full(f, fresh = true) is LibraryScanStatus.Published)
            assertEquals("a Start fresh scan measures again", 2L, revision(f))
        }
    }

    @Test fun aFinishedScanIsNeverOfferedForContinueAfterARelaunch() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments = 5; f.roots(1)
            assertTrue(full(f) is LibraryScanStatus.Published)
            // Found on the Odin, 2026-09-26: a relaunch after a finished scan said "Your last scan didn't finish".
            assertEquals(LibraryScanStatus.Idle, f.controller(fastPath = true).recover())
        }
    }

    private suspend fun rates(f: LibraryScanFixture, items: Long, millis: Long) = f.store.assetTransaction {
        for (stage in ScanRates.STAGES) execSQL("INSERT INTO scan_rate(stage,items,millis,recordedRevision) VALUES ('$stage',$items,$millis,1)")
    }

    @Test fun aFirstScanEstimatesTheWholeScanFromMeasuredRatesOnly() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments = 20; f.roots(1)
            // Walk and disc-set check only: the scan now stands at the header step.
            assertEquals(LibraryScanStatus.DescriptorChecksFinished, f.controller().scanGames())
            val reader = ScanProgressReader.forTesting(f.store)
            assertNull("no measured rates, no whole-scan estimate", requireNotNull(reader.read()).leftMillis)
            rates(f, 100, 1_000) // 10 ms per listed item, every stage
            val progress = requireNotNull(reader.read())
            assertEquals(ScanStep.ReadingHeaders, progress.step)
            val items = progress.filesChecked + progress.foldersChecked
            // Headers, preparation and publication all remain: 3 stages x items x 10 ms.
            assertEquals(3 * items * 10, progress.leftMillis)
        }
    }

    @Test fun aRescanOfAPublishedLibraryShowsNoWholeScanEstimateButAFreshOneDoes() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments = 20; f.roots(1)
            assertTrue(full(f) is LibraryScanStatus.Published)
            f.extraOrdinaryDocuments = 21
            assertEquals(LibraryScanStatus.DescriptorChecksFinished, f.controller().scanGames())
            assertNull("a rescan's time depends on what it reuses", requireNotNull(ScanProgressReader.forTesting(f.store).read()).leftMillis)
            f.controller().stop()
            assertEquals(LibraryScanStatus.DescriptorChecksFinished, f.controller().scanGames(fresh = true))
            assertTrue("a fresh scan does every file in full", (requireNotNull(ScanProgressReader.forTesting(f.store).read()).leftMillis ?: 0) > 0)
        }
    }
}
