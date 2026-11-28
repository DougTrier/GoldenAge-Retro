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
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScanStartCoordinatorTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore

    @Before fun setup() {
        name = "persistence-test-start-coordinator-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name)
    }

    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    @Test fun startAtomicallyStagesQueuesAndThenAllowsOrdinaryAdmission() = runBlocking {
        val request = request("start")
        val coordinator = ScanStartCoordinator.open(store)

        assertEquals(ScanScheduleStartResult.Started, coordinator.start(request))
        store.assetTransaction {
            assertEquals("staging", text("SELECT state FROM scan_generation WHERE generationId = '$requestGeneration'"))
            assertEquals("queued", text("SELECT phase FROM scan_admission_checkpoint WHERE generationId = '$requestGeneration'"))
        }
        val permit = requireNotNull(store.scanScheduler().acquire().permit)
        assertEquals(request.generationId, permit.generationId)
        assertEquals(ScanScheduleRetryResult.Refused, store.scanScheduler().cancelAfterFencing(permit) {
            store.scans().fence(request.generationId)
        })
    }

    @Test fun duplicateStartKeepsOneExactCheckpointAndOneResidentAdmission() = runBlocking {
        val request = request("duplicate")
        val coordinator = ScanStartCoordinator.open(store)

        assertEquals(ScanScheduleStartResult.Started, coordinator.start(request))
        assertEquals(ScanScheduleStartResult.AlreadyStarted, coordinator.start(request))
        store.assetTransaction {
            assertEquals(1L, count("SELECT COUNT(*) FROM scan_generation WHERE generationId = '$requestGeneration'"))
            assertEquals(1L, count("SELECT COUNT(*) FROM scan_admission_checkpoint WHERE generationId = '$requestGeneration'"))
        }
        val permit = requireNotNull(store.scanScheduler().acquire().permit)
        assertEquals(request.generationId, permit.generationId)
        assertNull(store.scanScheduler().acquire().permit)
        assertEquals(ScanScheduleRetryResult.Refused, store.scanScheduler().cancelAfterFencing(permit) {
            store.scans().fence(request.generationId)
        })
    }

    @Test fun preexistingStagingWithoutExactCheckpointIsFencedInsteadOfAdmittedLate() = runBlocking {
        val request = request("orphan")
        assertEquals(ScanStageBeginResult.Staged, store.scans().begin(request))

        assertEquals(ScanScheduleStartResult.OrphanFenced, ScanStartCoordinator.open(store).start(request))
        store.assetTransaction {
            assertEquals("fenced", text("SELECT state FROM scan_generation WHERE generationId = '$requestGeneration'"))
            assertEquals(0L, count("SELECT COUNT(*) FROM scan_admission_checkpoint WHERE generationId = '$requestGeneration'"))
        }
        assertEquals(ScanScheduleAcquireResult.Empty, store.scanScheduler().acquire().result)
    }

    @Test fun capacityRefusalFencesNewStagingAndPreservesExistingContent() = runBlocking {
        val coordinator = ScanStartCoordinator.open(store)
        repeat(ScanAdmissionCheckpoints.MAX_NONTERMINAL.toInt()) { index ->
            val queued = request("capacity-$index")
            assertEquals(ScanScheduleStartResult.Started, coordinator.start(queued))
        }
        val refused = request("refused", retainedContent = true)

        assertEquals(ScanScheduleStartResult.AdmissionRefused(ScanAdmissionRequestResult.AtCapacity),
            coordinator.start(refused))
        store.assetTransaction {
            assertEquals("fenced", text("SELECT state FROM scan_generation WHERE generationId = '$requestGeneration'"))
            assertEquals(0L, count("SELECT COUNT(*) FROM scan_admission_checkpoint WHERE generationId = '$requestGeneration'"))
            assertEquals(1L, count("SELECT COUNT(*) FROM content_set WHERE rootId = 'refused'"))
            assertEquals(ScanAdmissionCheckpoints.MAX_NONTERMINAL,
                count("SELECT COUNT(*) FROM scan_admission_checkpoint WHERE phase != 'terminal'"))
        }
    }

    private lateinit var requestGeneration: UUID

    private suspend fun request(rootId: String, retainedContent: Boolean = false): ScanGenerationRequest {
        store.assetTransaction {
            execSQL("INSERT INTO library_root(rootId, desiredPlatformId, grantUri, availability, availabilityRevision, androidProfile, providerAuthority, treeDocumentId) VALUES ('$rootId', NULL, 'content://fixture/tree/tree-document', 'available', 1, 'personal', 'fixture', 'tree-document')")
            if (retainedContent) {
                execSQL("INSERT INTO game_identity(gameId, kind, canonicalGameId, linkRevision, tombstoned) VALUES ('retained-$rootId', 'rom', NULL, 1, 0)")
                execSQL("INSERT INTO content_set(setId, gameId, rootId, relationshipVersion) VALUES ('retained-set-$rootId', 'retained-$rootId', '$rootId', 1)")
            }
        }
        return ScanGenerationRequest(UUID.randomUUID(), rootId, 1, "tree-document", 1).also {
            requestGeneration = it.generationId
        }
    }

    private suspend fun androidx.room.PooledConnection.count(sql: String): Long =
        usePrepared(sql) { check(it.step()); it.getLong(0) }
    private suspend fun androidx.room.PooledConnection.text(sql: String): String =
        usePrepared(sql) { check(it.step()); it.getText(0) }
}
