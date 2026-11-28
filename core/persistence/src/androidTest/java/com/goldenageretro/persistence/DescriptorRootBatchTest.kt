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
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DescriptorRootBatchTest {
    @Test fun realMixedAdmissionMalformedAndByteLimitItemsExhaustWithoutBinaryReads() = runBlocking {
        fixture { f ->
            val calls = mutableListOf<String>()
            val loop = DescriptorRootBatch.forStore(f.store, DescriptorReaderForegroundBinding { request ->
                val id = request.descriptorDocumentId; calls += id
                val input = DescriptorReadRequest(f.receipt, id, ByteArray(0), f.rows)
                val response = when (id) {
                    "d001" -> DescriptorReaderStreamBindingResult.ReaderResult(DescriptorRelationshipReader.read(input.copy(bytes = "#comment\n".toByteArray())))
                    "d002" -> DescriptorReaderStreamBindingResult.ByteLimitReached
                    else -> DescriptorReaderStreamBindingResult.ReaderResult(DescriptorRelationshipReader.read(input.copy(bytes = DATA)))
                }
                DescriptorReaderForegroundBoundRead(input, response)
            }, RootScopeProofVerifier { _, _ -> error("Single root needs no proof") })
            val result = loop.run(f.action, f.receipt) as DescriptorRootBatchResult.Completed
            assertEquals(1L, result.admitted); assertEquals(2L, result.unresolved); assertEquals("exhausted", result.batch.phase)
            assertEquals(listOf("d000", "d001", "d002"), calls)
            assertEquals(3L, f.count()); assertEquals(1L, f.count("game_identity"))
            val reasons = f.store.assetTransaction { usePrepared("SELECT reason FROM descriptor_batch_item WHERE resultKind='Unresolved' ORDER BY documentId") {
                buildList { while (it.step()) add(it.getText(0)) }
            } }
            assertEquals(listOf("InvalidStructure", "LimitReached"), reasons)
            assertEquals(DescriptorRootBatchResult.Closed, loop.run(f.action, f.receipt))
        }
    }

    @Test fun moreThan200ItemsUseOneClosedAttemptAtATimeAndReopenDoesNoWork() = runBlocking {
        fixture(301) { f ->
            var active = 0; var peak = 0; var calls = 0
            val loop = DescriptorRootBatch.forTesting(f.store) {
                active++; peak = maxOf(peak, active)
                object : DescriptorBatchAttempt {
                    private var closed = false
                    override suspend fun admit(token: DescriptorBatchToken): ObservedDescriptorForegroundResult {
                        calls++; return unresolved()
                    }
                    override fun close() { if (!closed) { closed = true; active-- } }
                }
            }
            val result = loop.run(f.action, f.receipt) as DescriptorRootBatchResult.Completed
            assertEquals(301L, result.unresolved); assertEquals(0L, result.admitted)
            assertEquals(301, calls); assertEquals(1, peak); assertEquals(0, active)
            f.store.close()
            val reopened = DurableStore.open(context, f.name)
            try {
                val next = DescriptorRootBatch.forTesting(reopened) { error("Exhausted root cannot read an item") }
                val retry = next.run(f.action, f.receipt) as DescriptorRootBatchResult.Completed
                assertEquals(result.batch, retry.batch); assertEquals(0L, retry.admitted); assertEquals(0L, retry.unresolved)
            } finally { reopened.close() }
        }
    }

    @Test fun operationalFailuresStopAtExactPriorCursorAndExplicitInvocationResumes() = runBlocking {
        val failures = listOf(ObservedDescriptorForegroundResult.ResourceCloseFailed, ObservedDescriptorForegroundResult.CapacityRefused, ObservedDescriptorForegroundResult.Changed,
            ObservedDescriptorForegroundResult.StoreChanged, ObservedDescriptorForegroundResult.Cancelled,
            ObservedDescriptorForegroundResult.Busy, ObservedDescriptorForegroundResult.Closed,
            ObservedDescriptorForegroundResult.Finished(ObservedDescriptorBatchResult.Progress(DescriptorBatchResult.ConstraintRefused)),
            ObservedDescriptorForegroundResult.Finished(ObservedDescriptorBatchResult.AdmissionRefused(
                ObservedReconciliationAdmissionResult.Refused(ObservedReconciliationFailure.LifecycleInconsistent))))
        for (failure in failures) fixture { f ->
            var calls = 0
            val loop = f.loop { if (++calls == 1) unresolved() else failure }
            val stopped = loop.run(f.action, f.receipt)
            assertTrue(stopped.toString(), stopped is DescriptorRootBatchResult.AttemptStopped || stopped is DescriptorRootBatchResult.ProgressRefused)
            assertEquals(2, calls); assertEquals(1L, f.count())
            val saved = (DescriptorBatchProgress.forStore(f.store).read(f.action.actionId, "root") as DescriptorBatchResult.Found).batch
            assertEquals("d000", saved.afterDocumentId); assertEquals("open", saved.phase)
            val resumed = f.loop { unresolved() }.run(f.action, f.receipt) as DescriptorRootBatchResult.Completed
            assertEquals(2L, resumed.unresolved); assertEquals(3L, f.count())
        }
    }

    @Test fun ignoredUnresolvedAndExhaustionWritesCannotReportCompletion() = runBlocking {
        for (exhaust in listOf(false, true)) fixture { f ->
            f.sql(if (exhaust) "CREATE TRIGGER reject_batch_end BEFORE UPDATE ON descriptor_batch_root WHEN NEW.phase='exhausted' BEGIN SELECT RAISE(IGNORE); END"
                else "CREATE TRIGGER reject_batch_item BEFORE INSERT ON descriptor_batch_item BEGIN SELECT RAISE(IGNORE); END")
            assertEquals(DescriptorRootBatchResult.ProgressRefused(DescriptorBatchResult.ConstraintRefused), f.loop { unresolved() }.run(f.action, f.receipt))
            assertEquals(if (exhaust) 3L else 0L, f.count())
            f.sql("DROP TRIGGER ${if (exhaust) "reject_batch_end" else "reject_batch_item"}")
            val retry = f.loop { unresolved() }.run(f.action, f.receipt) as DescriptorRootBatchResult.Completed
            assertEquals(if (exhaust) 0L else 3L, retry.unresolved)
        }
    }

    @Test fun fabricatedAndNonadvancingSuccessCannotLoopOrExhaust() = runBlocking {
        for (advance in listOf(false, true)) fixture { f ->
            var calls = 0
            val loop = f.loop { token ->
                calls++
                val batch = if (advance) token.batch.copy(afterDocumentId = token.documentId, revision = token.batch.revision + 1) else token.batch
                ObservedDescriptorForegroundResult.Finished(ObservedDescriptorBatchResult.Progress(DescriptorBatchResult.Recorded(batch,
                    DescriptorBatchItem.Admitted(token.documentId, token.observationDigest, token.grammar, UUID.randomUUID(), "0".repeat(64)))))
            }
            assertEquals(DescriptorRootBatchResult.ProgressRefused(DescriptorBatchResult.Changed), loop.run(f.action, f.receipt))
            assertEquals(1, calls); assertEquals(0L, f.count())
        }
    }

    @Test fun closeAndParentCancellationPreserveFirstItemAndDiscardPendingSecond() = runBlocking {
        for (parentCancel in listOf(false, true)) fixture { f ->
            var calls = 0; var closes = 0
            val parent = Job()
            lateinit var loop: DescriptorRootBatch
            loop = DescriptorRootBatch.forTesting(f.store) {
                object : DescriptorBatchAttempt {
                    private var closed = false
                    override suspend fun admit(token: DescriptorBatchToken): ObservedDescriptorForegroundResult {
                        if (++calls == 2) { if (parentCancel) parent.cancel() else loop.close() }
                        return unresolved()
                    }
                    override fun close() { if (!closed) { closed = true; closes++ } }
                }
            }
            if (parentCancel) {
                try { withContext(parent) { loop.run(f.action, f.receipt) } } catch (_: kotlinx.coroutines.CancellationException) { }
            } else assertEquals(DescriptorRootBatchResult.Cancelled, loop.run(f.action, f.receipt))
            parent.cancel()
            assertEquals(2, calls); assertEquals(2, closes); assertEquals(1L, f.count())
            assertEquals(2L, (f.loop { unresolved() }.run(f.action, f.receipt) as DescriptorRootBatchResult.Completed).unresolved)
        }
    }

    @Test fun busyClosedPartialStaleAndEmptyRootsHaveFiniteTruthfulResults() = runBlocking {
        fixture { f ->
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val loop = f.loop { entered.complete(Unit); release.await(); unresolved() }
            val first = async { loop.run(f.action, f.receipt) }
            entered.await(); assertEquals(DescriptorRootBatchResult.Busy, loop.run(f.action, f.receipt))
            release.complete(Unit); assertTrue(first.await() is DescriptorRootBatchResult.Completed)
            val closed = f.loop { error("Closed") }; closed.close()
            assertEquals(DescriptorRootBatchResult.Closed, closed.run(f.action, f.receipt))
            assertEquals(DescriptorRootBatchResult.ProgressRefused(DescriptorBatchResult.Changed),
                f.loop { error("Partial") }.run(f.action.copy(phase = "partial"), f.receipt))
            f.sql("UPDATE scan_action SET actionRevision=actionRevision+1")
            assertEquals(DescriptorRootBatchResult.ProgressRefused(DescriptorBatchResult.Changed), f.loop { error("Stale") }.run(f.action, f.receipt))
        }
        fixture(0) { f ->
            val result = f.loop { error("Empty") }.run(f.action, f.receipt) as DescriptorRootBatchResult.Completed
            assertEquals(0L, result.admitted); assertEquals(0L, result.unresolved); assertEquals("exhausted", result.batch.phase)
        }
    }

    private fun unresolved() = ObservedDescriptorForegroundResult.Unresolved(DescriptorUnresolvedReason.InvalidStructure)
    private inner class Fixture(val store: DurableStore, val name: String, val action: ScanActionSnapshot,
        val receipt: ScanPublicationReceipt, val rows: List<ScanObservationRow>) {
        suspend fun loop(operation: suspend (DescriptorBatchToken) -> ObservedDescriptorForegroundResult) = DescriptorRootBatch.forTesting(store) {
            object : DescriptorBatchAttempt {
                override suspend fun admit(token: DescriptorBatchToken) = operation(token)
                override fun close() = Unit
            }
        }
        suspend fun sql(sql: String) { store.assetTransaction { execSQL(sql) } }
        suspend fun count(table: String = "descriptor_batch_item") = store.assetTransaction { usePrepared("SELECT COUNT(*) FROM $table") { check(it.step()); it.getLong(0) } }
    }

    private suspend fun fixture(size: Int = 3, test: suspend (Fixture) -> Unit) {
        val name = "persistence-test-root-batch-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try {
            val receipt = ScanPublicationReceipt("root", UUID.randomUUID(), 1, 1)
            val generation = receipt.generationId
            val descriptors = (0 until size).map { index ->
                val id = "d" + index.toString().padStart(3, '0')
                ScanObservationRow(generation.toString(), id, "folder", "application/octet-stream", "$id.m3u", DATA.size.toLong(), 1, 0)
            }
            val rows = descriptors + ScanObservationRow(generation.toString(), "bin", "folder", "application/octet-stream", "game.bin", 4096, 1, 0)
            store.assetTransaction {
                execSQL("INSERT INTO library_root VALUES ('root',NULL,'content://fixture/tree/root','available',1,'0','fixture','root')")
                execSQL("INSERT INTO scan_generation(generationId,rootId,rootAvailabilityRevision,state,attempt,cleanupRevision,rootGrantUri,rootAndroidProfile,rootProviderAuthority,rootTreeDocumentId) VALUES ('$generation','root',1,'complete_staged',1,0,'content://fixture/tree/root','0','fixture','root')")
                execSQL("INSERT INTO scan_publication_receipt VALUES ('root','$generation',1,1)")
                execSQL("INSERT INTO scan_admission_checkpoint(rootId,generationId,sequence,checkpointRevision,attemptsStarted,retryDelayMillis,phase,terminalReason) VALUES ('root','$generation',1,1,1,0,'terminal','completed_frontier')")
                execSQL("INSERT INTO scan_descriptor_observation_state VALUES ('$generation','available')")
                for (row in rows) {
                    execSQL("INSERT INTO scan_observation(generationId,documentId,parentDocumentId,mimeType,displayName,sizeBytes,lastModifiedMillis,flags) VALUES ('$generation','${row.documentId}','folder','application/octet-stream','${row.displayName}',${row.sizeBytes},1,0)")
                    val grammar = DescriptorEligibility.grammarForDisplayName(row.displayName!!) ?: continue
                    val digest = descriptorObservationEvidenceDigest(row.documentId, row.parentDocumentId, row.mimeType, row.displayName, row.sizeBytes, row.lastModifiedMillis, row.flags)
                    execSQL("INSERT INTO scan_descriptor_observation VALUES ('$generation','${row.documentId}','$digest','${grammar.name}')")
                }
                execSQL("INSERT OR REPLACE INTO scan_admission_meta VALUES (1,2)")
            }
            val membership = ScanActionMembership.forStore(store)
            var action = (membership.begin(UUID.randomUUID()) as ScanActionMembershipResult.Found).action
            while (action.phase == "collecting") action = (membership.captureNext(action.actionId, action.revision) as ScanActionMembershipResult.Found).action
            store.assetTransaction { execSQL("UPDATE scan_action_root SET phase='completed',requestedGenerationId='$generation',receiptRevision=1 WHERE actionId='${action.actionId}'") }
            action = (ScanActionProgress.forStore(store).barrier(action.actionId, action.revision) as ScanActionProgressResult.Barrier).action
            test(Fixture(store, name, action, receipt, rows))
        } finally { store.close(); deleteTestDatabase(context, name) }
    }
    companion object {
        private val DATA = "game.bin\n".toByteArray()
        private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    }
}
