/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline442 MEASUREMENT-ONLY effective-genre observations on the existing qualified, skewed large library
 * (baseline197/206) at 10,000, 50,000 and 100,000 synthetic games plus the 15 real ones. Every sampled result is
 * checked against [Genre442Plan] before its time counts. Preparation is reported apart from reads. "Warm" means the
 * same store and connection pool; "reopened" means a new store owner on the same files, OS page cache UNKNOWN, never
 * an OS-cold claim. SQL statement counts and PSS are UNKNOWN. The proposed 150 ms / 250 ms search figures are
 * comparison labels only: no timing here passes or fails anything.
 */
@RunWith(AndroidJUnit4::class)
class EffectiveGenreScaleMeasurementTest {
    private suspend fun enumerateOnce(store: DurableStore, prepared: Genre442Library): EffectiveCaptureSealed {
        val catalog = LibraryBrowseCatalog.forTesting(store, "en-US")
        val authority = try { checkNotNull(catalog.effectiveGenreAuthority()) } finally { catalog.close() }
        val command = effectiveCaptureCommand(store, prepared.scoped, effectiveCaptureQuery(prepared.scoped, authority),
            prepared.plan.racing.size.toLong())
        return effectiveEnumerateThenSeal(store, command) { }
    }

    private fun assertSealed(prepared: Genre442Library, sealed: EffectiveCaptureSealed) {
        assertNull("a sampled capture sealed Ready", sealed.sealFailure)
        assertEquals("a sampled capture holds exactly the planned members", prepared.plan.racing,
            sealed.frames.flatMap { it.targets }.map { it.gameId }.toSet())
    }

    private fun measure(scale: Int) = runBlocking {
        withLargeLibraryOwners(scale) { library, owners ->
            val report = Genre442Report(scale)
            val shape = library.shape
            report.emit("stage=library head=${shape.head} synthetic=${shape.scale} " +
                "real=${LargeLibraryShape.REAL_HEAD} skewHeavyRoot0=${shape.heavyRoot0.count} " +
                "syntheticPreparationNanos=${library.preparationNanos} " +
                "meaning=synthetic_amplification_not_scanner_throughput")
            val prepared = genre442Prepare(library)
            report.emit("stage=genre_plan preparationNanos=${prepared.preparationNanos} " +
                "unifiedPublicationNanos=${prepared.publicationNanos} anchors=${prepared.plan.known.size} " +
                "racing=${prepared.plan.racing.size} " +
                "meaning=unified_publication_plus_public_input_read_plus_bounded_public_writes_not_a_read")
            report.files("prepared", library)

            // Correctness before any timing: the complete input and one sealed capture match the plan exactly.
            genre442AssertInput(prepared, genre442Input(library.store, prepared.scoped))
            assertSealed(prepared, enumerateOnce(library.store, prepared))

            report.series(largeSamples("effective_input", INPUT_SAMPLES,
                { genre442Input(library.store, prepared.scoped) }) { genre442AssertInput(prepared, it) },
                "warm_same_store_complete_public_input")
            report.files("after_input", library)
            report.series(largeSamples("query4_enumerate_seal", CAPTURE_SAMPLES,
                { enumerateOnce(library.store, prepared) }) { assertSealed(prepared, it) },
                "warm_same_store_fixed_reader_enumeration_plus_append_plus_seal")
            report.files("after_capture", library)

            // The public bounded capture, with its own existing deadline; its outcome is reported, not judged here.
            val catalog = library.catalog()
            val authority = try { checkNotNull(catalog.effectiveGenreAuthority()) } finally { catalog.close() }
            val command = effectiveCaptureCommand(library.store, prepared.scoped,
                effectiveCaptureQuery(prepared.scoped, authority), prepared.plan.racing.size.toLong())
            val started = android.os.SystemClock.elapsedRealtimeNanos()
            val outcome = LibraryBulkCapture(library.store).capture(command)
            val elapsed = android.os.SystemClock.elapsedRealtimeNanos() - started
            val recorded = outcome as? LibraryCaptureResult.Recorded
            report.emit("stage=public_capture elapsedNanos=$elapsed outcome=${outcome::class.simpleName} " +
                "state=${recorded?.snapshot?.state} failure=${recorded?.snapshot?.failure} " +
                "captured=${recorded?.snapshot?.capturedCount} expected=${prepared.plan.racing.size} " +
                "meaning=single_attempt_existing_deadline_observation")
            LargeLibraryReport(library).environment("effective442_warm")

            // A new store owner on the same files: honest reopened-connection meaning, never OS-cold.
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val reopened = owners.reopenOwner(owners.current) { DurableStore.open(context, library.f.name) }
            report.series(largeSamples("effective_input_reopened", REOPENED_SAMPLES,
                { genre442Input(reopened, prepared.scoped) }) { genre442AssertInput(prepared, it) },
                "first_after_new_store_owner_then_warm_os_cache_unknown")
            report.files("after_reopened_input", library)
        }
    }

    /** M01: 10,000 synthetic plus 15 real. */
    @Test fun m01EffectiveGenreObservationsAtTenThousand() = measure(TEN_THOUSAND)

    /** M02: 50,000 synthetic plus 15 real. */
    @Test fun m02EffectiveGenreObservationsAtFiftyThousand() = measure(FIFTY_THOUSAND)

    /** M03: 100,000 synthetic plus 15 real. */
    @Test fun m03EffectiveGenreObservationsAtHundredThousand() = measure(HUNDRED_THOUSAND)

    private companion object {
        const val TEN_THOUSAND = 10_000
        const val FIFTY_THOUSAND = 50_000
        const val HUNDRED_THOUSAND = 100_000
        const val INPUT_SAMPLES = 3
        const val CAPTURE_SAMPLES = 2
        const val REOPENED_SAMPLES = 1
    }
}
