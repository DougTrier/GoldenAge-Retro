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
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline479 current components only: no complete-input read/capture retry or performance threshold.
 * Identical helpers on255 and explicitly selected100015 entries; original owners always clean up.
 * Each of18 series verifies one discarded first and three counted48-game observations before reporting.
 */
@RunWith(AndroidJUnit4::class)
class CurrentGenreAdmissionMeasurementTest {
    @Test fun smallControlMatchesTheCurrentBatch() = runBlocking {
        withLargeLibrary(240) { library -> measure(library) }
    }

    @Test fun hundredThousandCurrentComponents() = runBlocking {
        assumeTrue("Root explicitly selects genre479Scale=100000",
            InstrumentationRegistry.getArguments().getString("genre479Scale") == "100000")
        withLargeLibraryOwners(100_000) { library, _ -> measure(library) }
    }

    private suspend fun measure(library: LargeLibrary) {
        val scale = library.shape.scale
        val report = Genre479Report(scale)
        report.emit("stage=library syntheticPreparationNanos=${library.preparationNanos} " +
            "meaning=synthetic_amplification_not_read_cost")
        val prepared = genre442Prepare(library)
        assertEquals("actual entries include fifteen real games", scale + 15, prepared.scoped.games.size)
        assertEquals("independent anchor cardinality", 12, prepared.plan.known.size)
        assertEquals("independent racing membership cardinality", 9, prepared.plan.racing.size)
        val oracle = Genre447Oracle(prepared.plan)
        val lists = genre447Lookups(prepared.scoped)
        assertEquals("three positions only", 3, lists.size)
        val stamp = checkNotNull(EffectiveGenreSearch.stamp(library.store)) { "current effective stamp" }
        report.emit("stage=prepared entries=${prepared.scoped.games.size} anchors=12 racing=9 " +
            "genrePreparationNanos=${prepared.preparationNanos} " +
            "unifiedPublicationNanos=${prepared.publicationNanos} " +
            "meaning=publication_plus_public_scope_plus_bounded_writes_not_read_cost " +
            "sourceAuthorityComponent=UNKNOWN completeInput=NOT_RUN capture=NOT_RUN")
        val components = Genre447Components(library.store, oracle)
        val current = Genre479Current(library.store)
        for (list in lists) {
            report.series(largeSamples("current_published", GENRE447_SAMPLES, { current.published(list) }) {
                current.assertPublished(list, it)
            }, list, "one_assetTransaction_one_new_449Batch_ordered48")
            report.series(largeSamples("uncached_published_reference", GENRE447_SAMPLES,
                { components.published(list) }) { components.assertPublished(list, it) },
                list, "different_original_direct_admission_one_assetTransaction_ordered48")
            report.series(largeSamples("user_rows", GENRE447_SAMPLES, { components.userRows(list) }) {
                components.assertUserRows(list, it)
            }, list, "raw_user_current_members_validation_one_assetTransaction")
            report.series(largeSamples("source_rows", GENRE447_SAMPLES, { components.sourceRows(list) }) {
                components.assertSourceRows(list, it)
            }, list, "source_state_once_current_observation_per_game_one_assetTransaction")
            report.series(largeSamples("canonical_links", GENRE447_SAMPLES, { components.links(list) }) {
                components.assertLinks(list, it)
            }, list, "raw_current_canonical_link_per_game_one_assetTransaction")
            report.series(largeSamples("effective_batch", GENRE447_SAMPLES, { components.batch(list, stamp) }) {
                components.assertBatch(list, it)
            }, list, "production_effective_batch_including_its_owned_transaction_authority_resolution")
        }
        report.emit("stage=verified positions=3 components=6 series=18 discarded=18 counted=54 " +
            "perObservation=48 noBulkEffect=true noCapture=true noSummedCost=true " +
            "threshold=NONE runtimeImprovement=UNKNOWN sourceAuthorityCost=UNKNOWN")
    }
}
