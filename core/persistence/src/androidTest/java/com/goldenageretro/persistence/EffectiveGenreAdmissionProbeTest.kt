/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.os.Bundle
import androidx.room.PooledConnection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline449 Task 1 PREREQUISITE PROBE against the ORIGINAL accepted production: it references no candidate type and
 * compiles before either candidate production file is copied. On the accepted small 442 library (240 synthetic + 15
 * real = 255 entries) it records (a) one store-owned transaction's `total_changes()` before and after an existing
 * same-connection EffectiveGenreSearch batch of the fixed first 48 lookups — a one-fixture regression observation,
 * never a universal read-only proof — and (b) the original per-48 published admission beside five shared
 * subcomponents, each timed on its own (one discarded plus three counted nearest-rank samples), every sample validated
 * before it counts. Nothing is summed, no speed-up is inferred and no timing passes or fails anything. SQL statement
 * counts, PSS and OS cache are UNKNOWN. The 50k library is deliberately not repeated: this state does not grow with it.
 */
@RunWith(AndroidJUnit4::class)
class EffectiveGenreAdmissionProbeTest {

    @Test fun sharedAdmissionComponentsAndReadOnlyBatch() = runBlocking {
        withLargeLibrary(SMALL) { library ->
            val store = library.store
            val prepared = genre442Prepare(library)
            assertEquals("255 actual entries", SMALL + LargeLibraryShape.REAL_HEAD, prepared.scoped.games.size)
            val oracle = Genre447Oracle(prepared.plan)
            val first = genre447Lookups(prepared.scoped).single { it.position == "first" }
            assertEquals("fixed first 48 lookups", GENRE447_BATCH, first.lookups.size)
            assertEquals("the first 48 browse rows", prepared.scoped.games.take(GENRE447_BATCH).map { it.gameId }, first.ids)

            // (a) Read-only regression observation inside ONE store-owned transaction.
            val observed = store.assetTransaction { meta ->
                val expected = checkNotNull(LibraryEffectiveGenreAuthorities.read(this, meta)) { "effective authority" }
                val before = totalChanges(this)
                val batch = EffectiveGenreSearch.batch(this, meta, expected, first.lookups)
                Triple(before, batch, totalChanges(this))
            }
            val batch = observed.second
            assertTrue("the existing batch is Ready: $batch", batch is EffectiveGenreBatch.Ready)
            batch as EffectiveGenreBatch.Ready
            assertEquals("exactly the 48 requested IDs, in request order", first.ids, batch.resolutions.keys.toList())
            first.ids.forEach { oracle.assertResolution(it, batch.resolutions[it]) }
            assertEquals("no change counted on the batch's own connection", observed.first, observed.third)
            emit("stage=read_only_batch lookups=${first.lookups.size} totalChangesBefore=${observed.first} " +
                "totalChangesAfter=${observed.third} meaning=one_fixture_regression_observation_not_universal_proof")

            // Fixed expectations for the shared facts, read once, untimed, from the original readers.
            val fixed = store.assetTransaction { meta ->
                val head = checkNotNull(UnifiedLibraryQueries.head(this)) { "a unified head" }
                val indexId = UUID.fromString(head.indexId)
                val build = checkNotNull(UnifiedLibraryQueries.read(this, indexId)) { "its build" }
                assertEquals("published", build.phase)
                assertEquals(null, build.activeSlot)
                assertEquals("current owner", meta.generation, build.ownerGeneration)
                assertEquals("current epoch", meta.epoch, build.sourceEpoch)
                val clock = checkNotNull(UnifiedLibraryEpoch.current(this)) { "the unified clock" }
                assertTrue("output clock covers the build", clock >= build.outputRevision)
                val titles = LibraryBrowseTitles(build.localeTag)
                assertEquals(build.sortVersion, titles.sortVersion)
                assertEquals(build.normalizerVersion, titles.normalizerVersion)
                assertTrue("provider ownership guards are valid", ProviderLibraryGuards.valid(this))
                Fixed(clock, head.indexId, build.localeTag, build.sortVersion, build.normalizerVersion,
                    build.outputRevision, UnifiedLibrarySourceAuthority.read(this, meta, titles))
            }
            val titles = LibraryBrowseTitles(fixed.localeTag)

            // (b) Each series is 48 calls per sample, matching one per-48 published admission's one call per game;
            // published itself reads the source authority twice per game. Never summed.
            val components = Genre447Components(store, oracle)
            series(largeSamples("published_admission", GENRE447_SAMPLES, { components.published(first) }) {
                components.assertPublished(first, it) },
                "assetTransaction_original_published_48_games_epoch1x_headBuild1x_titles1x_source2x_per_game")
            series(largeSamples("unified_epoch_current", GENRE447_SAMPLES, {
                store.assetTransaction { _ -> List(GENRE447_BATCH) { UnifiedLibraryEpoch.current(this) } }
            }) { clocks -> assertEquals(List(GENRE447_BATCH) { fixed.clock }, clocks) },
                "assetTransaction_48_calls_trigger_definition_scan_plus_counter")
            series(largeSamples("head_build", GENRE447_SAMPLES, {
                store.assetTransaction { _ ->
                    List(GENRE447_BATCH) {
                        val head = checkNotNull(UnifiedLibraryQueries.head(this))
                        val build = checkNotNull(UnifiedLibraryQueries.read(this, UUID.fromString(head.indexId)))
                        listOf(head.indexId, build.phase, build.localeTag, build.sortVersion,
                            build.normalizerVersion.toString(), build.outputRevision.toString())
                    }
                }
            }) { rows ->
                assertEquals(List(GENRE447_BATCH) { listOf(fixed.indexId, "published", fixed.localeTag,
                    fixed.sortVersion, fixed.normalizerVersion.toString(), fixed.outputRevision.toString()) }, rows)
            }, "assetTransaction_48_head_plus_build_reads")
            series(largeSamples("browse_titles_construction", GENRE447_SAMPLES, {
                List(GENRE447_BATCH) { LibraryBrowseTitles(fixed.localeTag) }
            }) { built ->
                assertEquals(GENRE447_BATCH, built.size)
                built.forEach {
                    assertEquals(fixed.sortVersion, it.sortVersion)
                    assertEquals(fixed.normalizerVersion, it.normalizerVersion)
                }
            }, "no_transaction_48_constructions_locale_and_icu_collator")
            series(largeSamples("source_authority_read", GENRE447_SAMPLES, {
                store.assetTransaction { meta ->
                    List(GENRE447_BATCH) { UnifiedLibrarySourceAuthority.read(this, meta, titles) }
                }
            }) { stamps -> assertEquals(List(GENRE447_BATCH) { fixed.source }, stamps) },
                "assetTransaction_48_calls_published_reads_it_twice_per_game")
            series(largeSamples("provider_guards_valid", GENRE447_SAMPLES, {
                store.assetTransaction { _ -> List(GENRE447_BATCH) { ProviderLibraryGuards.valid(this) } }
            }) { valid -> assertEquals(List(GENRE447_BATCH) { true }, valid) },
                "assetTransaction_48_trigger_definition_scans_also_inside_each_source_read")
        }
    }

    /** The shared facts the original readers return for this library, fixed before any timing. */
    private class Fixed(val clock: Long, val indexId: String, val localeTag: String, val sortVersion: String,
        val normalizerVersion: Long, val outputRevision: Long, val source: UnifiedLibrarySourceStamp)

    private suspend fun totalChanges(db: PooledConnection): Long = db.usePrepared("SELECT total_changes()") {
        check(it.step()) { "total_changes() returns one row" }
        it.getLong(0)
    }

    private fun series(samples: LargeSamples, scope: String) {
        assertEquals("one discarded plus three counted samples", GENRE447_SAMPLES, samples.rest.size)
        emit("component=${samples.label} calls=$GENRE447_BATCH discardedFirstNanos=${samples.first} " +
            "samples=${samples.rest.size} quantile=${LargeSamples.CONVENTION} p50Nanos=${samples.p50} " +
            "p95Nanos=${samples.p95} maxNanos=${samples.max} scope=$scope " +
            "sqlStatements=UNKNOWN pss=UNKNOWN osCache=UNKNOWN notSummed=true")
    }

    private fun emit(line: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("stream", "\nEFFECTIVE_GENRE_449_PROBE scale=$SMALL $line\n")
        })
    }

    private companion object {
        const val SMALL = 240
    }
}
