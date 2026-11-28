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
import androidx.room.execSQL
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScanStagingTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore

    @Before fun setup() { name = "persistence-test-scan-staging-${UUID.randomUUID()}.db"; store = DurableStore.open(context, name) }
    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    @Test fun rootValidatedBoundedObservationsRemainUnpublishedAndAreIdempotent() = runBlocking {
        addAvailableRoot()
        val scans = store.scans(); val generation = UUID.randomUUID()
        val request = ScanGenerationRequest(generation, "root", 4, "tree-document", 1)
        assertEquals(ScanStageBeginResult.Staged, scans.begin(request))
        assertEquals(ScanStageBeginResult.AlreadyStaged, scans.begin(request))
        val lease = claim(scans, generation)
        val rows = listOf(ScanObservation("game-document", "tree-document", "application/octet-stream", "Game.rom", null, null, 0))
        assertEquals(ScanObservationResult.Recorded, scans.record(generation, lease, rows))
        assertEquals(ScanObservationResult.Recorded, scans.record(generation, lease, rows))
        assertEquals(ScanStageBeginResult.ActiveGeneration, scans.begin(request.copy(generationId = UUID.randomUUID())))
        store.assetTransaction {
            assertEquals(1L, count("SELECT COUNT(*) FROM scan_generation"))
            assertEquals(1L, count("SELECT COUNT(*) FROM scan_frontier"))
            assertEquals(1L, count("SELECT COUNT(*) FROM scan_observation"))
            assertEquals(0L, count("SELECT COUNT(*) FROM content_set"))
            assertEquals(0L, count("SELECT COUNT(*) FROM content_member"))
            assertEquals("available", text("SELECT availability FROM library_root WHERE rootId = 'root'"))
        }
    }

    @Test fun descriptorShapedObservationsRetainOnlyExactDigestAndGrammar() = runBlocking {
        addAvailableRoot(); val scans = store.scans(); val generation = UUID.randomUUID()
        assertEquals(ScanStageBeginResult.Staged, scans.begin(ScanGenerationRequest(generation, "root", 4, "tree-document", 1)))
        val lease = claim(scans, generation)
        val rows = listOf(
            ScanObservation("playlist", "tree-document", "application/octet-stream", "Set.M3U8", 10, 2, 0),
            ScanObservation("cue", "tree-document", "application/octet-stream", "Disc.cue", 11, 3, 0),
            ScanObservation("game", "tree-document", "application/octet-stream", "Game.rom", 12, 4, 0),
        )
        assertEquals(ScanObservationResult.Recorded, scans.record(generation, lease, rows))
        assertEquals(ScanObservationResult.Recorded, scans.record(generation, lease, rows))
        store.assetTransaction {
            assertEquals(3L, count("SELECT COUNT(*) FROM scan_observation"))
            assertEquals(2L, count("SELECT COUNT(*) FROM scan_descriptor_observation"))
            assertEquals("Playlist", text("SELECT grammar FROM scan_descriptor_observation WHERE documentId = 'playlist'"))
            assertEquals("Cue", text("SELECT grammar FROM scan_descriptor_observation WHERE documentId = 'cue'"))
            assertEquals("available", text("SELECT state FROM scan_descriptor_observation_state WHERE generationId = '$generation'"))
        }
    }

    @Test fun descriptorObservationMismatchRollsBackWholeStagedPage() = runBlocking {
        addAvailableRoot(); val scans = store.scans(); val generation = UUID.randomUUID()
        assertEquals(ScanStageBeginResult.Staged, scans.begin(ScanGenerationRequest(generation, "root", 4, "tree-document", 1)))
        val lease = claim(scans, generation)
        val original = ScanObservation("existing", "tree-document", null, "Original.rom", 1, 1, 0)
        assertEquals(ScanObservationResult.Recorded, scans.record(generation, lease, listOf(original)))
        var rejected = false
        try {
            scans.record(generation, lease, listOf(
                ScanObservation("new-descriptor", "tree-document", null, "New.m3u", 2, 2, 0),
                original.copy(displayName = "Changed.rom"),
            ))
        } catch (_: IllegalStateException) { rejected = true }
        assertTrue(rejected)
        store.assetTransaction {
            assertEquals(1L, count("SELECT COUNT(*) FROM scan_observation"))
            assertEquals(0L, count("SELECT COUNT(*) FROM scan_descriptor_observation"))
            // The generation's acknowledged empty journal predates this failed page and survives rollback.
            assertEquals(1L, count("SELECT COUNT(*) FROM scan_descriptor_observation_state"))
            assertEquals("available", text("SELECT state FROM scan_descriptor_observation_state WHERE generationId = '$generation'"))
        }
    }

    @Test fun changedRetainedRowRollsBackDirectorySealAndNewRows() = runBlocking {
        addAvailableRoot()
        val scans = store.scans()
        val generation = UUID.randomUUID()
        assertEquals(ScanStageBeginResult.Staged, scans.begin(ScanGenerationRequest(generation, "root", 4, "tree-document", 1)))
        val lease = claim(scans, generation)
        val old = ScanObservation("retained", "tree-document", null, "Original.rom", 4, null, 0)
        val incoming = ScanObservation("incoming", "tree-document", null, "New.rom", 8, 2, 1)
        assertEquals(ScanObservationResult.Recorded, scans.record(generation, lease, listOf(old)))
        val duplicate = runCatching { scans.record(generation, lease, listOf(incoming, incoming)) }
        assertTrue(duplicate.exceptionOrNull() is IllegalArgumentException)
        val conflict = runCatching {
            scans.completeDirectory(generation, lease, listOf(incoming, old.copy(lastModifiedMillis = 0)), listOf("child"))
        }
        assertEquals("Document observation changed within one staged generation", conflict.exceptionOrNull()?.message)
        store.assetTransaction {
            assertEquals(1L, count("SELECT COUNT(*) FROM scan_observation"))
            assertEquals(1L, count("SELECT COUNT(*) FROM scan_frontier"))
            assertEquals("leased", text("SELECT state FROM scan_frontier WHERE documentId = 'tree-document'"))
        }
        assertEquals(ScanDirectoryResult.Recorded,
            scans.completeDirectory(generation, lease, listOf(incoming, old), listOf("child")))
        assertEquals("child", claim(scans, generation).entry.documentId)
        store.assetTransaction { assertEquals(2L, count("SELECT COUNT(*) FROM scan_observation")) }
    }

    @Test fun sqliteTextBindingAliasesRetainThePerIdEqualityContract() = runBlocking {
        addAvailableRoot()
        val scans = store.scans()
        val generation = UUID.randomUUID()
        assertEquals(ScanStageBeginResult.Staged, scans.begin(ScanGenerationRequest(generation, "root", 4, "tree-document", 1)))
        val lease = claim(scans, generation)
        val plain = ScanObservation("native-id", "tree-document", null, "Same.rom", 8, 2, 1)
        val prefixed = plain.copy(documentId = "\uFEFFnative-id")
        assertEquals(ScanObservationResult.Recorded, scans.record(generation, lease, listOf(prefixed, plain)))
        assertEquals(ScanObservationResult.Recorded, scans.record(generation, lease, listOf(plain, prefixed)))
        store.assetTransaction { assertEquals(1L, count("SELECT COUNT(*) FROM scan_observation")) }
    }

    @Test fun descriptorObservationsBeyondFormerLimitRemainRetained() = runBlocking {
        addAvailableRoot(); val scans = store.scans(); val generation = UUID.randomUUID()
        assertEquals(ScanStageBeginResult.Staged, scans.begin(ScanGenerationRequest(generation, "root", 4, "tree-document", 1)))
        val lease = claim(scans, generation)
        for (first in 0 until 8_320 step ScanStaging.MAX_BATCH_ROWS) {
            val size = minOf(ScanStaging.MAX_BATCH_ROWS, 8_320 - first)
            val rows = (first until first + size).map { index ->
                ScanObservation("descriptor-$index", "tree-document", null, "Descriptor-$index.m3u", 1, null, null)
            }
            assertEquals(ScanObservationResult.Recorded, scans.record(generation, lease, rows))
        }
        store.assetTransaction {
            assertEquals(8_320L, count("SELECT COUNT(*) FROM scan_descriptor_observation"))
            assertEquals("available", text("SELECT state FROM scan_descriptor_observation_state WHERE generationId = '$generation'"))
        }
        assertEquals(ScanObservationResult.Recorded, scans.record(generation, lease,
            listOf(ScanObservation("descriptor-overflow", "tree-document", null, "Overflow.m3u", 1, null, null))))
        store.assetTransaction {
            assertEquals(8_321L, count("SELECT COUNT(*) FROM scan_observation"))
            assertEquals(8_321L, count("SELECT COUNT(*) FROM scan_descriptor_observation"))
            assertEquals("available", text("SELECT state FROM scan_descriptor_observation_state WHERE generationId = '$generation'"))
        }
    }

    @Test fun staleOrUnavailableRootAndInvalidParentCannotStageOrPublish() = runBlocking {
        addAvailableRoot(availability = "permission_lost")
        val scans = store.scans(); val unavailable = ScanGenerationRequest(UUID.randomUUID(), "root", 4, "tree-document", 1)
        assertEquals(ScanStageBeginResult.RootUnavailable, scans.begin(unavailable))
        store.assetTransaction { execSQL("UPDATE library_root SET availability = 'available'") }
        assertEquals(ScanStageBeginResult.RootChanged, scans.begin(unavailable.copy(rootAvailabilityRevision = 3)))
        val generation = UUID.randomUUID(); assertEquals(ScanStageBeginResult.Staged, scans.begin(unavailable.copy(generationId = generation)))
        val lease = claim(scans, generation)
        val forged = lease.copy(entry = lease.entry.copy(documentId = "unknown-parent"))
        assertEquals(ScanObservationResult.InvalidParent, scans.record(generation, forged, listOf(ScanObservation("child", "unknown-parent", null, null, null, null, null))))
        store.assetTransaction {
            assertEquals(0L, count("SELECT COUNT(*) FROM scan_observation"))
            assertEquals(0L, count("SELECT COUNT(*) FROM content_set"))
        }
    }

    @Test fun durableBatchCapRejectsOversizedInputBeforeAnyWrite() = runBlocking {
        addAvailableRoot(); val scans = store.scans(); val generation = UUID.randomUUID()
        assertEquals(ScanStageBeginResult.Staged, scans.begin(ScanGenerationRequest(generation, "root", 4, "tree-document", 1)))
        val lease = claim(scans, generation)
        val oversized = (0..ScanStaging.MAX_BATCH_ROWS).map { ScanObservation("document-$it", "tree-document", null, null, null, null, null) }
        var rejected = false
        try { scans.record(generation, lease, oversized) } catch (_: IllegalArgumentException) { rejected = true }
        assertTrue(rejected)
        store.assetTransaction { assertEquals(0L, count("SELECT COUNT(*) FROM scan_observation")) }
    }

    @Test fun claimedDirectoryAtomicallyStagesChildrenAndFenceRejectsLateWrites() = runBlocking {
        addAvailableRoot(); val scans = store.scans(); val generation = UUID.randomUUID()
        assertEquals(ScanStageBeginResult.Staged, scans.begin(ScanGenerationRequest(generation, "root", 4, "tree-document", 1)))
        val rootLease = claim(scans, generation)
        assertEquals(ScanFrontierEntry("tree-document", null, 0), rootLease.entry)
        val observation = ScanObservation("game-document", "tree-document", "application/octet-stream", "Game.rom", 42, 7, 0)
        assertEquals(ScanDirectoryResult.Recorded, scans.completeDirectory(generation, rootLease, listOf(observation), listOf("subdirectory")))
        val childLease = claim(scans, generation)
        assertEquals(ScanFrontierEntry("subdirectory", "tree-document", 1), childLease.entry)
        assertEquals(ScanFenceResult.Fenced, scans.fence(generation))
        assertEquals(ScanObservationResult.GenerationNotStaging, scans.record(generation, childLease, listOf(ScanObservation("late", "subdirectory", null, null, null, null, null))))
        assertEquals(ScanDirectoryResult.GenerationNotStaging, scans.completeDirectory(generation, childLease, emptyList(), emptyList()))
        assertEquals(ScanStageBeginResult.Staged, scans.begin(ScanGenerationRequest(UUID.randomUUID(), "root", 4, "tree-document", 2)))
        store.assetTransaction {
            assertEquals(1L, count("SELECT COUNT(*) FROM scan_observation"))
            assertEquals(3L, count("SELECT COUNT(*) FROM scan_frontier"))
            assertEquals(0L, count("SELECT COUNT(*) FROM content_set"))
        }
    }

    @Test fun invalidChildIdsRollBackBothAdmissionAndDirectoryCompletion() = runBlocking {
        addAvailableRoot()
        val scans = store.scans()
        val generation = UUID.randomUUID()
        assertEquals(ScanStageBeginResult.Staged, scans.begin(ScanGenerationRequest(generation, "root", 4, "tree-document", 1)))
        val lease = claim(scans, generation)
        val observation = ScanObservation("partial", "tree-document", null, null, null, null, null)
        for (invalid in listOf("", " ", "x".repeat(4_097))) {
            var admissionRejected = false
            try { scans.admitChildren(generation, lease, listOf("valid", invalid)) }
            catch (_: IllegalArgumentException) { admissionRejected = true }
            assertTrue(admissionRejected)
            var completionRejected = false
            try { scans.completeDirectory(generation, lease, listOf(observation), listOf("valid", invalid)) }
            catch (_: IllegalArgumentException) { completionRejected = true }
            assertTrue(completionRejected)
            store.assetTransaction {
                assertEquals(1L, count("SELECT COUNT(*) FROM scan_frontier"))
                assertEquals(0L, count("SELECT COUNT(*) FROM scan_observation"))
                assertEquals("leased", text("SELECT state FROM scan_frontier WHERE documentId = 'tree-document'"))
            }
        }
        assertEquals(ScanDirectoryResult.Recorded,
            scans.completeDirectory(generation, lease, listOf(observation), listOf("x".repeat(4_096))))
        assertEquals(4_096, claim(scans, generation).entry.documentId.length)
    }

    @Test fun restartRequeuesOnlyClaimedWorkForTheSameAvailableRoot() = runBlocking {
        addAvailableRoot(); val scans = store.scans(); val generation = UUID.randomUUID()
        assertEquals(ScanStageBeginResult.Staged, scans.begin(ScanGenerationRequest(generation, "root", 4, "tree-document", 1)))
        claim(scans, generation)
        assertEquals(ScanRequeueResult.Requeued, requeueFully(scans, generation))
        claim(scans, generation)
        store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision = 5") }
        assertEquals(ScanRequeueResult.RootChanged, scans.requeueClaimed(generation))
        assertEquals(ScanFenceResult.Fenced, scans.fence(generation))
        assertEquals(ScanRequeueResult.GenerationNotStaging, scans.requeueClaimed(generation))
    }

    @Test fun requeueFencesOldDirectoryAttemptAndReplacesItsPartialEvidence() = runBlocking {
        addAvailableRoot(); val scans = store.scans(); val generation = UUID.randomUUID()
        assertEquals(ScanStageBeginResult.Staged, scans.begin(ScanGenerationRequest(generation, "root", 4, "tree-document", 1)))
        val oldLease = claim(scans, generation)
        val oldRow = ScanObservation("changed-document", "tree-document", "application/octet-stream", "Old.m3u", 1, 1, 0)
        assertEquals(ScanObservationResult.Recorded, scans.record(generation, oldLease, listOf(oldRow)))
        store.assetTransaction { assertEquals(1L, count("SELECT COUNT(*) FROM scan_descriptor_observation")) }
        assertEquals(ScanRequeueResult.Requeued, requeueFully(scans, generation))
        val currentLease = claim(scans, generation)
        assertTrue(oldLease.token != currentLease.token)
        val currentRow = oldRow.copy(displayName = "New.rom", sizeBytes = 2, lastModifiedMillis = 2)
        assertEquals(ScanObservationResult.InvalidParent, scans.record(generation, oldLease, listOf(oldRow)))
        assertEquals(ScanDirectoryResult.DirectoryNotClaimed, scans.completeDirectory(generation, oldLease, listOf(oldRow), emptyList()))
        assertEquals(ScanObservationResult.Recorded, scans.record(generation, currentLease, listOf(currentRow)))
        assertEquals(ScanDirectoryResult.Recorded, scans.completeDirectory(generation, currentLease, listOf(currentRow), emptyList()))
        store.assetTransaction {
            assertEquals(1L, count("SELECT COUNT(*) FROM scan_observation"))
            assertEquals(0L, count("SELECT COUNT(*) FROM scan_descriptor_observation"))
            assertEquals("New.rom", text("SELECT displayName FROM scan_observation"))
            assertEquals("complete", text("SELECT state FROM scan_frontier WHERE documentId = 'tree-document'"))
        }
    }

    @Test fun changedRootAndLegacyTupleCannotResumeOrAcceptWrites() = runBlocking {
        addAvailableRoot(); val scans = store.scans(); val generation = UUID.randomUUID()
        assertEquals(ScanStageBeginResult.Staged, scans.begin(ScanGenerationRequest(generation, "root", 4, "tree-document", 1)))
        val lease = claim(scans, generation)
        store.assetTransaction { execSQL("UPDATE library_root SET providerAuthority = 'different'") }
        val row = ScanObservation("row", "tree-document", null, null, null, null, null)
        assertEquals(ScanObservationResult.RootChanged, scans.record(generation, lease, listOf(row)))
        assertEquals(ScanFrontierClaimResult.RootChanged, scans.claim(generation, 1).result)
        assertEquals(ScanDirectoryResult.RootChanged, scans.completeDirectory(generation, lease, emptyList(), emptyList()))
        assertEquals(ScanRequeueResult.RootChanged, scans.requeueClaimed(generation))
        val legacy = UUID.fromString("00000000-0000-0000-0000-000000000001")
        store.assetTransaction {
            execSQL("UPDATE library_root SET providerAuthority = 'provider'")
            execSQL("INSERT INTO scan_generation(generationId, rootId, rootAvailabilityRevision, state, attempt, cleanupRevision, cleanupCursor) VALUES ('$legacy', 'root', 4, 'staging', 1, 0, NULL)")
            execSQL("INSERT INTO scan_frontier(generationId, documentId, parentDocumentId, depth, state) VALUES ('$legacy', 'legacy-directory', NULL, 0, 'leased')")
        }
        assertEquals(ScanRequeueResult.RootChanged, scans.requeueClaimed(legacy))
    }

    @Test fun closeReopenRequeuesOnlyCapturedRootAndFencesPrecloseLease() = runBlocking {
        addAvailableRoot(); val generation = UUID.randomUUID(); var scans = store.scans()
        assertEquals(ScanStageBeginResult.Staged, scans.begin(ScanGenerationRequest(generation, "root", 4, "tree-document", 1)))
        val oldLease = claim(scans, generation)
        val oldRow = ScanObservation("retry-row", "tree-document", null, "Old", 1, 1, 0)
        assertEquals(ScanObservationResult.Recorded, scans.record(generation, oldLease, listOf(oldRow)))
        store.close()
        store = DurableStore.open(context, name); scans = store.scans()
        assertEquals(ScanRequeueResult.Requeued, requeueFully(scans, generation))
        val freshLease = claim(scans, generation)
        assertEquals(ScanObservationResult.InvalidParent, scans.record(generation, oldLease, listOf(oldRow)))
        val freshRow = oldRow.copy(displayName = "Fresh", sizeBytes = 2, lastModifiedMillis = 2)
        assertEquals(ScanObservationResult.Recorded, scans.record(generation, freshLease, listOf(freshRow)))
        store.assetTransaction {
            assertEquals(1L, count("SELECT COUNT(*) FROM scan_observation"))
            assertEquals("Fresh", text("SELECT displayName FROM scan_observation"))
        }
    }

    @Test fun wideChildFrontierIsAdmittedInPagesAndBlockedUntilParentCompletion() = runBlocking {
        addAvailableRoot(); val scans = store.scans(); val generation = UUID.randomUUID()
        assertEquals(ScanStageBeginResult.Staged, scans.begin(ScanGenerationRequest(generation, "root", 4, "tree-document", 1)))
        val rootLease = claim(scans, generation)
        val allChildren = (0 until 1_003).map { "directory-$it" }
        allChildren.chunked(ScanStaging.MAX_BATCH_ROWS).forEach { page ->
            assertEquals(ScanChildAdmissionResult.Admitted, scans.admitChildren(generation, rootLease, page))
        }
        assertEquals(ScanFrontierClaimResult.Empty, scans.claim(generation, ScanStaging.MAX_BATCH_ROWS).result)
        assertEquals(ScanDirectoryResult.Recorded, scans.completeDirectory(generation, rootLease, emptyList(), emptyList()))
        val claimed = mutableListOf<String>()
        while (true) {
            val page = scans.claim(generation, ScanStaging.MAX_BATCH_ROWS)
            if (page.result == ScanFrontierClaimResult.Empty) break
            assertEquals(ScanFrontierClaimResult.Claimed, page.result)
            claimed += page.entries.map { it.entry.documentId }
        }
        assertEquals(allChildren.toSet(), claimed.toSet())
        store.assetTransaction {
            assertEquals(1_004L, count("SELECT COUNT(*) FROM scan_frontier"))
            assertEquals(1_003L, count("SELECT COUNT(*) FROM scan_frontier WHERE state = 'leased'"))
            assertEquals("complete", text("SELECT state FROM scan_frontier WHERE documentId = 'tree-document'"))
        }
    }

    @Test fun recoveryDropsOnlyUnclaimablePagedChildrenAndFencesOldAdmissionLease() = runBlocking {
        addAvailableRoot(); val generation = UUID.randomUUID(); var scans = store.scans()
        assertEquals(ScanStageBeginResult.Staged, scans.begin(ScanGenerationRequest(generation, "root", 4, "tree-document", 1)))
        val oldLease = claim(scans, generation)
        val oldChildren = (0 until 203).map { "old-directory-$it" }
        oldChildren.chunked(ScanStaging.MAX_BATCH_ROWS).forEach { page ->
            assertEquals(ScanChildAdmissionResult.Admitted, scans.admitChildren(generation, oldLease, page))
        }
        store.close()
        store = DurableStore.open(context, name); scans = store.scans()
        assertEquals(ScanRequeueResult.Requeued, requeueFully(scans, generation))
        assertEquals(ScanChildAdmissionResult.DirectoryNotClaimed, scans.admitChildren(generation, oldLease, listOf("late-child")))
        val freshLease = claim(scans, generation)
        assertEquals(ScanChildAdmissionResult.Admitted, scans.admitChildren(generation, freshLease, listOf("fresh-child")))
        assertEquals(ScanDirectoryResult.Recorded, scans.completeDirectory(generation, freshLease, emptyList(), emptyList()))
        assertEquals("fresh-child", claim(scans, generation).entry.documentId)
        store.assetTransaction {
            assertEquals(2L, count("SELECT COUNT(*) FROM scan_frontier"))
            assertEquals(0L, count("SELECT COUNT(*) FROM scan_frontier WHERE documentId LIKE 'old-directory-%'"))
        }
    }

    @Test fun residentFrontierClaimsStopAtCapacityWithoutDiscardingQueuedChildren() = runBlocking {
        addAvailableRoot(); val scans = store.scans(); val generation = UUID.randomUUID()
        assertEquals(ScanStageBeginResult.Staged, scans.begin(ScanGenerationRequest(generation, "root", 4, "tree-document", 1)))
        val rootLease = claim(scans, generation)
        val children = (0..ScanStaging.MAX_RESIDENT_FRONTIER).map { "capacity-directory-$it" }
        children.chunked(ScanStaging.MAX_BATCH_ROWS).forEach { page ->
            assertEquals(ScanChildAdmissionResult.Admitted, scans.admitChildren(generation, rootLease, page))
        }
        assertEquals(ScanDirectoryResult.Recorded, scans.completeDirectory(generation, rootLease, emptyList(), emptyList()))
        var claimed = 0
        while (true) {
            val page = scans.claim(generation, ScanStaging.MAX_BATCH_ROWS)
            if (page.result == ScanFrontierClaimResult.AtCapacity) break
            assertEquals(ScanFrontierClaimResult.Claimed, page.result)
            claimed += page.entries.size
        }
        assertEquals(ScanStaging.MAX_RESIDENT_FRONTIER.toInt(), claimed)
        store.assetTransaction {
            assertEquals(ScanStaging.MAX_RESIDENT_FRONTIER, count("SELECT COUNT(*) FROM scan_frontier WHERE state = 'leased'"))
            assertEquals(1L, count("SELECT COUNT(*) FROM scan_frontier WHERE state = 'pending'"))
        }
        assertEquals(ScanRequeueResult.Requeued, requeueFully(scans, generation))
        assertEquals(ScanFrontierClaimResult.Claimed, scans.claim(generation, ScanStaging.MAX_BATCH_ROWS).result)
    }

    @Test fun retryCleanupIsBoundedResumableAndBlocksCallbacksUntilEveryLeaseIsReset() = runBlocking {
        addAvailableRoot(); val scans = store.scans(); val generation = UUID.randomUUID()
        assertEquals(ScanStageBeginResult.Staged, scans.begin(ScanGenerationRequest(generation, "root", 4, "tree-document", 1)))
        val lease = claim(scans, generation)
        val observations = (0 until ScanStaging.MAX_BATCH_ROWS + 1).map { index ->
            ScanObservation("partial-$index", "tree-document", null, "Partial-$index", index.toLong(), index.toLong(), 0)
        }
        observations.chunked(ScanStaging.MAX_BATCH_ROWS).forEach { page ->
            assertEquals(ScanObservationResult.Recorded, scans.record(generation, lease, page))
        }
        val children = (0 until ScanStaging.MAX_BATCH_ROWS + 1).map { "child-$it" }
        children.chunked(ScanStaging.MAX_BATCH_ROWS).forEach { page ->
            assertEquals(ScanChildAdmissionResult.Admitted, scans.admitChildren(generation, lease, page))
        }
        assertEquals(ScanRequeueResult.CleanupStarted, scans.requeueClaimed(generation))
        assertEquals(ScanFrontierClaimResult.GenerationNotStaging, scans.claim(generation, 1).result)
        assertEquals(ScanObservationResult.GenerationNotStaging, scans.record(generation, lease, emptyList()))
        assertEquals(ScanRequeueResult.Cleaning, scans.requeueClaimed(generation))
        store.assetTransaction {
            assertEquals(1L, count("SELECT COUNT(*) FROM scan_observation"))
            assertEquals("cleaning", text("SELECT state FROM scan_generation WHERE generationId = '$generation'"))
            assertEquals("tree-document", text("SELECT cleanupCursor FROM scan_generation WHERE generationId = '$generation'"))
        }
        assertEquals(ScanRequeueResult.Cleaning, scans.requeueClaimed(generation))
        store.assetTransaction { assertEquals(0L, count("SELECT COUNT(*) FROM scan_observation")) }
        assertEquals(ScanRequeueResult.Cleaning, scans.requeueClaimed(generation))
        store.assetTransaction { assertEquals(1L, count("SELECT COUNT(*) FROM scan_frontier WHERE parentDocumentId = 'tree-document'")) }
        assertEquals(ScanRequeueResult.Cleaning, scans.requeueClaimed(generation))
        assertEquals(ScanRequeueResult.Cleaning, scans.requeueClaimed(generation))
        assertEquals(ScanRequeueResult.Requeued, scans.requeueClaimed(generation))
        store.assetTransaction {
            assertEquals("staging", text("SELECT state FROM scan_generation WHERE generationId = '$generation'"))
            assertEquals(0L, count("SELECT COUNT(*) FROM scan_observation"))
            assertEquals(0L, count("SELECT COUNT(*) FROM scan_frontier WHERE parentDocumentId = 'tree-document'"))
            assertEquals("pending", text("SELECT state FROM scan_frontier WHERE documentId = 'tree-document'"))
        }
    }

    @Test fun replacedStoreGenerationFencesCachedHandleButFreshOwnerCanResume() = runBlocking {
        addAvailableRoot(); val generation = UUID.randomUUID(); val old = store.scans()
        assertEquals(ScanStageBeginResult.Staged, old.begin(ScanGenerationRequest(generation, "root", 4, "tree-document", 1)))
        val lease = claim(old, generation)
        store.assetTransaction { execSQL("UPDATE store_meta SET generation = '${UUID.randomUUID()}' WHERE id = 1") }
        val row = ScanObservation("old-owner-row", "tree-document", null, null, null, null, null)
        assertEquals(ScanObservationResult.StoreChanged, old.record(generation, lease, listOf(row)))
        assertEquals(ScanFrontierClaimResult.StoreChanged, old.claim(generation, 1).result)
        assertEquals(ScanChildAdmissionResult.StoreChanged, old.admitChildren(generation, lease, listOf("old-owner-child")))
        assertEquals(ScanDirectoryResult.StoreChanged, old.completeDirectory(generation, lease, emptyList(), emptyList()))
        assertEquals(ScanFenceResult.StoreChanged, old.fence(generation))
        assertEquals(ScanRequeueResult.StoreChanged, old.requeueClaimed(generation))
        val fresh = store.scans()
        assertTrue(fresh !== old)
        assertEquals(ScanObservationResult.Recorded, fresh.record(generation, lease, listOf(row)))
        store.assetTransaction { assertEquals(1L, count("SELECT COUNT(*) FROM scan_observation")) }
    }

    private suspend fun addAvailableRoot(availability: String = "available") = store.assetTransaction {
        usePrepared("INSERT INTO library_root(rootId, desiredPlatformId, grantUri, availability, availabilityRevision, androidProfile, providerAuthority, treeDocumentId) VALUES ('root', NULL, 'content://provider/tree/tree-document', ?, 4, 'personal', 'provider', 'tree-document')") {
            it.bindText(1, availability); it.step()
        }
    }
    private suspend fun claim(scans: ScanStaging, generation: UUID): ScanFrontierLease {
        val claim = scans.claim(generation, 1)
        assertEquals(ScanFrontierClaimResult.Claimed, claim.result)
        return claim.entries.single()
    }
    private suspend fun requeueFully(scans: ScanStaging, generation: UUID): ScanRequeueResult {
        repeat(2_048) {
            when (val result = scans.requeueClaimed(generation)) {
                ScanRequeueResult.Requeued, ScanRequeueResult.NothingClaimed, ScanRequeueResult.GenerationMissing,
                ScanRequeueResult.GenerationNotStaging, ScanRequeueResult.RootChanged, ScanRequeueResult.StoreChanged -> return result
                ScanRequeueResult.CleanupStarted, ScanRequeueResult.Cleaning -> Unit
            }
        }
        error("Bounded retry cleanup did not settle")
    }
    private suspend fun androidx.room.PooledConnection.count(sql: String): Long = usePrepared(sql) { check(it.step()); it.getLong(0) }
    private suspend fun androidx.room.PooledConnection.text(sql: String): String = usePrepared(sql) { check(it.step()); it.getText(0) }
}
