/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline447 MEASUREMENT-ONLY component diagnosis on the accepted 442 large library. The same helper runs a small
 * control (240 synthetic + 15 real = 255 entries, six batches) and, only when Root passes genre447Scale=50000, the
 * 50,015-entry workload. Correctness against [Genre442Plan] precedes every recorded observation; preparation is
 * reported apart; no timing passes or fails anything. One public capture runs under its EXISTING 60 s deadline; an
 * Unknown reply is resolved exactly once with the identical command, and its durable outcome is recorded as returned.
 */
@RunWith(AndroidJUnit4::class)
class EffectiveGenreComponentMeasurementTest {

    @Test fun smallControlComponentsMatchTheirOracles() = runBlocking {
        withLargeLibrary(SMALL) { library ->
            val attempt = measure(library, SMALL, expectedBatches = SMALL_BATCHES)
            identityGuardRefusesASubstitutedOperation(attempt)
        }
    }

    @Test fun fiftyThousandComponentWorkload() = runBlocking {
        assumeTrue("Root selects genre447Scale=$FIFTY_THOUSAND explicitly",
            InstrumentationRegistry.getArguments().getString(SCALE_ARGUMENT) == FIFTY_THOUSAND.toString())
        withLargeLibraryOwners(FIFTY_THOUSAND) { library, _ ->
            measure(library, FIFTY_THOUSAND, expectedBatches = genre447Batches(FIFTY_THOUSAND + LargeLibraryShape.REAL_HEAD))
        }
    }

    /** One public capture attempt and the exact command it used. */
    private class CaptureAttempt(val command: LibraryCaptureCommand, val result: LibraryCaptureResult,
        val elapsedNanos: Long)

    private suspend fun measure(library: LargeLibrary, scale: Int, expectedBatches: Int): CaptureAttempt {
        val report = Genre447Report(scale)
        val shape = library.shape
        report.emit("stage=library head=${shape.head} synthetic=${shape.scale} real=${LargeLibraryShape.REAL_HEAD} " +
            "syntheticPreparationNanos=${library.preparationNanos} meaning=synthetic_amplification_not_a_read")
        val prepared = genre442Prepare(library)
        report.emit("stage=genre_plan preparationNanos=${prepared.preparationNanos} " +
            "unifiedPublicationNanos=${prepared.publicationNanos} anchors=${prepared.plan.known.size} " +
            "racing=${prepared.plan.racing.size} meaning=publication_plus_public_input_plus_bounded_writes_not_a_read")

        // Independent cardinality before any read under observation.
        val entries = scale + LargeLibraryShape.REAL_HEAD
        assertEquals("actual entries include the fifteen real games", entries, prepared.scoped.games.size)
        assertEquals("independent ceiling(N/48)", expectedBatches, genre447Batches(entries))
        val oracle = Genre447Oracle(prepared.plan)
        val lists = genre447Lookups(prepared.scoped)

        // Complete public input once: exact plan oracle and observed batch count before its time is recorded.
        val input = genre447Input(library.store, prepared.scoped)
        genre442AssertInput(prepared, input.read)
        input.read as LibraryEffectiveGenreSearchRead.Ready
        prepared.scoped.games.forEach { oracle.assertResolution(it.gameId, input.read.resolutions[it.gameId]) }
        assertEquals("observed batches equal the independent plan", expectedBatches, input.batches)
        report.emit("stage=complete_input entries=$entries batches=${input.batches} plannedBatches=$expectedBatches " +
            "elapsedNanos=${input.nanos} samples=1 meaning=single_complete_public_input_after_exact_oracle " +
            "sqlStatements=UNKNOWN pss=UNKNOWN osCache=UNKNOWN")

        // Components: one discarded first sample, then three counted, every sample verified before it counts.
        val components = Genre447Components(library.store, oracle)
        val stamp = checkNotNull(EffectiveGenreSearch.stamp(library.store)) { "a readable effective stamp" }
        for (list in lists) {
            report.series(largeSamples("user_rows", GENRE447_SAMPLES, { components.userRows(list) }) {
                components.assertUserRows(list, it) }, list, USER_SCOPE)
            report.series(largeSamples("source_rows", GENRE447_SAMPLES, { components.sourceRows(list) }) {
                components.assertSourceRows(list, it) }, list, SOURCE_SCOPE)
            report.series(largeSamples("canonical_link", GENRE447_SAMPLES, { components.links(list) }) {
                components.assertLinks(list, it) }, list, LINK_SCOPE)
            report.series(largeSamples("published_admission", GENRE447_SAMPLES, { components.published(list) }) {
                components.assertPublished(list, it) }, list, PUBLISHED_SCOPE)
            report.series(largeSamples("effective_batch", GENRE447_SAMPLES, { components.batch(list, stamp) }) {
                components.assertBatch(list, it) }, list, BATCH_SCOPE)
        }

        return publicCapture(library.store, prepared, report)
    }

    /** One capture under the existing deadline; an Unknown is resolved once with the identical command. */
    private suspend fun publicCapture(store: DurableStore, prepared: Genre442Library,
        report: Genre447Report): CaptureAttempt {
        val catalog = LibraryBrowseCatalog.forTesting(store, "en-US")
        val authority = try { checkNotNull(catalog.effectiveGenreAuthority()) } finally { catalog.close() }
        val command = effectiveCaptureCommand(store, prepared.scoped, effectiveCaptureQuery(prepared.scoped, authority),
            PLANNED_MEMBERS.toLong())
        val started = SystemClock.elapsedRealtimeNanos()
        val result = LibraryBulkCapture(store).capture(command)
        val attempt = CaptureAttempt(command, result, SystemClock.elapsedRealtimeNanos() - started)
        report.emit("stage=public_capture elapsedNanos=${attempt.elapsedNanos} deadline=existing_60s " +
            "${describe(result)} meaning=single_attempt_existing_deadline_observation")

        val final = if (result is LibraryCaptureResult.Unknown) {
            val resolved = recover(attempt, attempt.command, result) { LibraryBulkCapture(store).resolve(it) }
            report.emit("stage=same_command_resolve resolveCalls=1 operationId=${command.operationId} " +
                "${describe(resolved)} inferredDeadline=none")
            resolved
        } else result

        val snapshot = (final as? LibraryCaptureResult.Recorded)?.snapshot
        if (snapshot != null && snapshot.state == LibraryCaptureState.Ready) {
            assertReady(store, prepared, command, snapshot)
            report.emit("stage=capture_members planned=$PLANNED_MEMBERS paged=$PLANNED_MEMBERS next=null result=READY")
        } else {
            val durable = if (final is LibraryCaptureResult.Unknown) "UNKNOWN" else "NOT_READY"
            report.emit("stage=capture_members result=$durable successfulCapture=false ${describe(final)}")
        }
        return attempt
    }

    /**
     * Private recovery identity guard: the IDENTICAL command object the capture used, and an Unknown naming that
     * command's operation. Either mismatch refuses before the resolver runs; the resolver runs at most once.
     */
    private suspend fun recover(attempt: CaptureAttempt, command: LibraryCaptureCommand,
        unknown: LibraryCaptureResult.Unknown,
        resolver: suspend (LibraryCaptureCommand) -> LibraryCaptureResult): LibraryCaptureResult {
        check(command === attempt.command) { "recovery must use the identical capture command" }
        check(unknown.operationId == command.operationId) { "recovery must resolve the Unknown command's operation" }
        return resolver(command)
    }

    /** Negative helper evidence only: no real Unknown, no resolver call and no durable capture is involved. */
    private suspend fun identityGuardRefusesASubstitutedOperation(attempt: CaptureAttempt) {
        var calls = 0
        val wrongOperation = runCatching {
            recover(attempt, attempt.command, LibraryCaptureResult.Unknown(UUID.randomUUID())) {
                calls++
                LibraryCaptureResult.NotRecorded
            }
        }
        assertTrue("a mismatched Unknown operation is refused: $wrongOperation",
            wrongOperation.exceptionOrNull() is IllegalStateException)
        val substitute = attempt.command.copy(operationId = UUID.randomUUID())
        val wrongCommand = runCatching {
            recover(attempt, substitute, LibraryCaptureResult.Unknown(substitute.operationId)) {
                calls++
                LibraryCaptureResult.NotRecorded
            }
        }
        assertTrue("a substituted command is refused: $wrongCommand",
            wrongCommand.exceptionOrNull() is IllegalStateException)
        assertEquals("the resolver never ran for a refused identity", 0, calls)
    }

    /** Ready only with exactly the nine planned members, paged in canonical order with no next page. */
    private suspend fun assertReady(store: DurableStore, prepared: Genre442Library, command: LibraryCaptureCommand,
        snapshot: LibraryCapturedSnapshot) {
        assertEquals(command.operationId, snapshot.operationId)
        assertEquals(LibraryCaptureState.Ready, snapshot.state)
        assertNull(snapshot.failure)
        assertEquals(PLANNED_MEMBERS.toLong(), snapshot.expectedCount)
        assertEquals(PLANNED_MEMBERS.toLong(), snapshot.capturedCount)
        val page = LibraryBulkCapture(store).page(snapshot)
        assertNull("nine members fit one page", page.next)
        assertEquals("exactly the planned members, canonical order",
            prepared.plan.racing.sortedBy { it.toString() }, page.targets.map { it.gameId })
    }

    private fun describe(result: LibraryCaptureResult): String = when (result) {
        is LibraryCaptureResult.Recorded -> with(result.snapshot) {
            "outcome=Recorded state=$state failure=$failure expected=$expectedCount captured=$capturedCount " +
                "visited=$visitedCount"
        }
        is LibraryCaptureResult.Unknown -> "outcome=Unknown state=UNKNOWN failure=UNKNOWN"
        else -> "outcome=${result::class.simpleName}"
    }

    private companion object {
        const val SMALL = 240
        const val SMALL_BATCHES = 6
        const val FIFTY_THOUSAND = 50_000
        const val PLANNED_MEMBERS = 9
        const val SCALE_ARGUMENT = "genre447Scale"
        const val USER_SCOPE = "assetTransaction_current_members_wellFormed_per_lookup"
        const val SOURCE_SCOPE = "assetTransaction_observedState_once_then_current_observation_per_lookup"
        const val LINK_SCOPE = "assetTransaction_canonicalLink_per_lookup"
        const val PUBLISHED_SCOPE = "assetTransaction_published_per_lookup_includes_internal_canonicalLink"
        const val BATCH_SCOPE = "production_EffectiveGenreSearch_batch_own_assetTransaction_authority_policy"
    }
}
