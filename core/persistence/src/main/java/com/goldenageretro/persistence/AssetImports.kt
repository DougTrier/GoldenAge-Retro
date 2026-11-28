/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.PooledConnection
import java.io.InputStream
import java.util.UUID
import java.security.MessageDigest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class AssetImportRequest(val generation: UUID, val operationId: UUID, val maxBytes: Long, val epoch: Long) {
    init { require(maxBytes in 1..128L * 1024 * 1024 && epoch > 0) }
}
internal enum class AssetImportPhase { Reserved, Staged, Registered, Consumed, Discarding, Discarded }
internal class ImportEpochExpired : IllegalStateException("Import request epoch expired; refresh before creating new intent")
internal data class AssetImportState(val request: AssetImportRequest, val phase: AssetImportPhase,
    val content: ContentIdentity?, val assetId: UUID?)
internal enum class AssetOwnerKind { Current, Draft, Named, Undo, Recovery }
internal data class AssetProtection(val imports: Long, val references: Map<AssetOwnerKind, Long>)
internal enum class ImportAdoptionPurpose { Resume, Discard }
internal data class ImportAdoptionRequest(val operationId: UUID, val generation: UUID, val epoch: Long,
    val expected: AssetImportState, val purpose: ImportAdoptionPurpose) {
    init { require(epoch > 0 && operationId != expected.request.operationId && generation != expected.request.generation) }
    fun digest(): String {
        val old = expected.request
        val fields = listOf("adopt-import-v1", operationId, generation, epoch, purpose, old.operationId,
            old.generation, old.epoch, old.maxBytes, expected.phase, expected.content?.sha256 ?: "-",
            expected.content?.bytes ?: -1, expected.assetId ?: "-")
        return MessageDigest.getInstance("SHA-256").digest(fields.joinToString("\n").toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}

/** Owned by one DurableStore. Registration preserves originals; it never selects a theme slot. */
internal class AssetImports internal constructor(private val store: DurableStore, private val files: DurableFiles) {
    private val work = Mutex()
    @Volatile private var closed = false
    suspend fun close() = work.withLock { closed = true }
    private suspend fun <T> exclusive(block: suspend () -> T): T = work.withLock {
        check(!closed) { "Import handle is closed; reacquire it from the store" }
        block()
    }

    suspend fun stage(request: AssetImportRequest, source: InputStream): AssetImportState = exclusive {
        val reserved = store.assetTransaction { meta ->
            generation(meta, request)
            val existing = load(this, request.operationId)
            if (existing != null) {
                check(existing.request == request) { "Import identity reused" }
                existing
            } else {
                if (request.epoch != meta.epoch || request.epoch <= meta.retiredThrough) throw ImportEpochExpired()
                usePrepared("SELECT COUNT(*) FROM asset_import WHERE phase NOT IN ('Consumed', 'Discarded')") { check(it.step() && it.getLong(0) < 4) { "Import recovery reserve is full" } }
                val count = usePrepared("SELECT COUNT(*) FROM asset_import") { check(it.step()); it.getLong(0) }
                if (count >= 50_000) {
                    check(meta.epoch < Long.MAX_VALUE)
                    usePrepared("UPDATE store_meta SET epoch = ?, retiredThrough = ? WHERE id = 1") {
                        it.bindLong(1, meta.epoch + 1); it.bindLong(2, meta.epoch); it.step()
                    }
                    // Retire before bounded pruning. Missing old identities can never be recreated.
                    usePrepared("DELETE FROM asset_import WHERE operationId IN (SELECT operationId FROM asset_import WHERE phase IN ('Consumed', 'Discarded') ORDER BY phase, operationId LIMIT 200)") { it.step() }
                    return@assetTransaction null
                }
                usePrepared("INSERT INTO asset_import(operationId, generation, maxBytes, phase, sha256, bytes, assetId, epoch) VALUES (?, ?, ?, 'Reserved', NULL, NULL, NULL, ?)") {
                    it.bindText(1, request.operationId.toString()); it.bindText(2, request.generation.toString())
                    it.bindLong(3, request.maxBytes); it.bindLong(4, request.epoch); it.step()
                }
                AssetImportState(request, AssetImportPhase.Reserved, null, null)
            }
        }
        if (reserved == null) throw ImportEpochExpired() // Epoch retirement above has committed.
        if (reserved.phase != AssetImportPhase.Reserved) return@exclusive reserved
        UpgradeProbe.reached(UpgradeStep.AssetAfterReservation)
        // Adopt only an already sealed complete attempt; a writable partial fails explicitly.
        val staged = files.inspectSealedStage(request.operationId)
            ?: files.stage(request.operationId, source, request.maxBytes)
        UpgradeProbe.reached(UpgradeStep.AssetAfterStage)
        recordStaged(request, staged.content).also { UpgradeProbe.reached(UpgradeStep.AssetAfterStageJournal) }
    }

    suspend fun recoverStaged(request: AssetImportRequest): AssetImportState = exclusive {
        val state = checked(request)
        if (state.phase != AssetImportPhase.Reserved) return@exclusive state
        val staged = requireNotNull(files.inspectSealedStage(request.operationId)) { "No complete sealed stage to recover" }
        recordStaged(request, staged.content)
    }

    suspend fun register(request: AssetImportRequest): AssetImportState = exclusive {
        val before = checked(request)
        check(before.phase in setOf(AssetImportPhase.Staged, AssetImportPhase.Registered, AssetImportPhase.Consumed)) {
            "Import is not eligible for registration"
        }
        val content = requireNotNull(before.content)
        if (before.phase == AssetImportPhase.Registered || before.phase == AssetImportPhase.Consumed) {
            files.verifyPublished(content)
            cleanupStage(request.operationId)
            return@exclusive checked(request)
        }
        if (files.findPublished(content) == null) {
            files.publish(files.resumeStage(request.operationId, content), store.stageRetention(request.operationId).required)
        }
        UpgradeProbe.reached(UpgradeStep.AssetAfterPublication)
        val registered = store.assetTransaction { meta ->
            generation(meta, request)
            val current = requireNotNull(load(this, request.operationId))
            check(current.request == request && current.content == content)
            val existing = usePrepared("SELECT assetId, bytes FROM managed_asset WHERE sha256 = ?") {
                it.bindText(1, content.sha256)
                if (it.step()) { check(it.getLong(1) == content.bytes); UUID.fromString(it.getText(0)) } else null
            }
            val id = existing ?: UUID.randomUUID().also { newId ->
                usePrepared("INSERT INTO managed_asset VALUES (?, ?, ?)") {
                    it.bindText(1, newId.toString()); it.bindText(2, content.sha256); it.bindLong(3, content.bytes); it.step()
                }
                UpgradeProbe.reached(UpgradeStep.AssetAfterCatalogInsert)
            }
            if (current.phase == AssetImportPhase.Registered || current.phase == AssetImportPhase.Consumed) {
                check(current.assetId == id)
                return@assetTransaction current
            }
            usePrepared("UPDATE asset_import SET phase = 'Registered', assetId = ? WHERE operationId = ?") {
                it.bindText(1, id.toString()); it.bindText(2, request.operationId.toString()); it.step()
            }
            current.copy(phase = AssetImportPhase.Registered, assetId = id)
        }
        // Only redundant private staging, after durable registration and verified publication.
        UpgradeProbe.reached(UpgradeStep.AssetAfterRegistrationCommit)
        // A cleanup failure retains Registered so the same request can reconcile it safely.
        cleanupStage(request.operationId)
        registered
    }

    suspend fun discard(request: AssetImportRequest): AssetImportState = exclusive {
        val decision = store.assetTransaction { meta ->
            generation(meta, request)
            val current = requireNotNull(load(this, request.operationId))
            check(current.request == request)
            check(current.phase != AssetImportPhase.Consumed) { "A used import cannot be discarded to undo a selection" }
            if (current.phase == AssetImportPhase.Discarded || current.phase == AssetImportPhase.Discarding) current
            else {
                usePrepared("UPDATE asset_import SET phase = 'Discarding' WHERE operationId = ?") {
                    it.bindText(1, request.operationId.toString()); it.step()
                }
                current.copy(phase = AssetImportPhase.Discarding)
            }
        }
        if (decision.phase == AssetImportPhase.Discarded) return@exclusive decision
        UpgradeProbe.reached(UpgradeStep.AssetAfterDiscardDecision)
        cleanupStage(request.operationId)
        UpgradeProbe.reached(UpgradeStep.AssetAfterStageDiscard)
        val result = store.assetTransaction { meta ->
            generation(meta, request)
            val current = requireNotNull(load(this, request.operationId))
            check(current.request == request && current.phase == AssetImportPhase.Discarding)
            usePrepared("UPDATE asset_import SET phase = 'Discarded' WHERE operationId = ?") {
                it.bindText(1, request.operationId.toString()); it.step()
            }
            current.copy(phase = AssetImportPhase.Discarded)
        }
        UpgradeProbe.reached(UpgradeStep.AssetAfterDiscardCommit)
        result
    }

    suspend fun adopt(request: ImportAdoptionRequest): AssetImportRequest = exclusive {
        val digest = request.digest()
        val known = store.assetTransaction { meta -> adoptionReceipt(this, meta, request, digest) }
        if (known != null) return@exclusive known
        // Verify the inspected state before potentially expensive file checks, then again at commit.
        store.assetTransaction { meta -> validateAdoption(this, meta, request) }
        if (request.purpose == ImportAdoptionPurpose.Resume) {
            when (request.expected.phase) {
                AssetImportPhase.Staged -> {
                    val content = requireNotNull(request.expected.content)
                    if (files.findPublished(content) == null) files.resumeStage(request.expected.request.operationId, content)
                }
                AssetImportPhase.Registered -> files.verifyPublished(requireNotNull(request.expected.content))
                AssetImportPhase.Reserved -> Unit // Still unverified; never implicitly consume a new source.
                else -> error("Terminal or discarding work cannot be resumed")
            }
        }
        val adopted = store.assetTransaction { meta ->
            adoptionReceipt(this, meta, request, digest)?.let { return@assetTransaction it }
            validateAdoption(this, meta, request)
            if (!OperationReceipts.admit(this, meta, request.epoch)) return@assetTransaction null
            val result = request.expected.request.copy(generation = request.generation, epoch = meta.epoch)
            val phase = if (request.purpose == ImportAdoptionPurpose.Discard) AssetImportPhase.Discarding else request.expected.phase
            UpgradeProbe.reached(UpgradeStep.AssetBeforeAdoptionJournal)
            usePrepared("UPDATE asset_import SET generation = ?, epoch = ?, phase = ? WHERE operationId = ?") {
                it.bindText(1, result.generation.toString()); it.bindLong(2, result.epoch); it.bindText(3, phase.name)
                it.bindText(4, result.operationId.toString()); it.step()
            }
            UpgradeProbe.reached(UpgradeStep.AssetAfterAdoptionJournal)
            OperationReceipts.record(this, request.operationId, digest, meta.epoch, Math.addExact(meta.revision, 1))
            UpgradeProbe.reached(UpgradeStep.AssetAfterAdoptionReceipt)
            result
        }
        if (adopted == null) throw ImportEpochExpired()
        UpgradeProbe.reached(UpgradeStep.AssetAfterAdoptionCommit)
        adopted
    }

    suspend fun stagingProtection(operationId: UUID): StageRetention = exclusive { store.stageRetention(operationId) }

    suspend fun reconcileStaging(request: AssetImportRequest): StageCleanupResult = exclusive {
        val state = checked(request)
        check(state.phase in setOf(AssetImportPhase.Registered, AssetImportPhase.Consumed, AssetImportPhase.Discarded))
        if (state.phase != AssetImportPhase.Discarded) files.verifyPublished(requireNotNull(state.content))
        cleanupStage(request.operationId)
    }

    private suspend fun cleanupStage(operationId: UUID): StageCleanupResult {
        val protection = store.stageRetention(operationId)
        if (protection.required) {
            val state = store.assetTransaction { requireNotNull(load(this, operationId)) }
            files.discardRedundantPublication(operationId, state.content)
        }
        if (protection.uncertain) return StageCleanupResult.RetainedUncertain
        if (protection.required) return StageCleanupResult.RetainedForRecovery
        files.discardStage(operationId)
        return StageCleanupResult.RemovedOrAbsent
    }

    private suspend fun adoptionReceipt(db: PooledConnection, meta: StoreMeta, request: ImportAdoptionRequest, digest: String): AssetImportRequest? {
        check(meta.generation == request.generation.toString()) { "Adoption belongs to another destination generation" }
        val receipt = OperationReceipts.find(db, request.operationId) ?: return null
        check(receipt.digest == digest) { "Adoption operation ID reused" }
        return request.expected.request.copy(generation = request.generation, epoch = receipt.epoch)
    }

    private suspend fun validateAdoption(db: PooledConnection, meta: StoreMeta, request: ImportAdoptionRequest) {
        check(meta.generation == request.generation.toString())
        if (request.epoch != meta.epoch || request.epoch <= meta.retiredThrough) throw ImportEpochExpired()
        check(load(db, request.expected.request.operationId) == request.expected) { "Inspected import changed; refresh recovery choice" }
        check(request.expected.phase !in setOf(AssetImportPhase.Consumed, AssetImportPhase.Discarded))
        check(request.purpose == ImportAdoptionPurpose.Discard || request.expected.phase != AssetImportPhase.Discarding)
    }

    suspend fun inspect(): List<AssetImportState> = store.assetTransaction {
        check(!closed)
        val ids = usePrepared("SELECT operationId FROM asset_import WHERE phase NOT IN ('Consumed', 'Discarded') ORDER BY operationId LIMIT 5") {
            buildList { while (it.step()) { check(size < 4); add(UUID.fromString(it.getText(0))) } }
        }
        ids.map { requireNotNull(load(this, it)) }
    }

    suspend fun protection(assetId: UUID): AssetProtection = store.assetTransaction {
        check(!closed)
        val imports = usePrepared("SELECT COUNT(*) FROM asset_import WHERE assetId = ? AND phase NOT IN ('Consumed', 'Discarded')") {
            it.bindText(1, assetId.toString()); check(it.step()); it.getLong(0)
        }
        val references = usePrepared("SELECT ownerKind, COUNT(*) FROM asset_reference WHERE assetId = ? GROUP BY ownerKind") {
            it.bindText(1, assetId.toString())
            buildMap { while (it.step()) put(AssetOwnerKind.valueOf(it.getText(0)), it.getLong(1)) }
        }
        AssetProtection(imports, references)
    }

    private suspend fun checked(request: AssetImportRequest): AssetImportState = store.assetTransaction { meta ->
        generation(meta, request)
        requireNotNull(load(this, request.operationId)).also { check(it.request == request) { "Import identity reused" } }
    }
    private suspend fun recordStaged(request: AssetImportRequest, content: ContentIdentity): AssetImportState =
        store.assetTransaction { meta ->
            generation(meta, request)
            check(content.bytes <= request.maxBytes)
            val current = requireNotNull(load(this, request.operationId))
            check(current.request == request)
            if (current.phase != AssetImportPhase.Reserved) {
                check(current.content == content)
                current
            } else {
                usePrepared("UPDATE asset_import SET phase = 'Staged', sha256 = ?, bytes = ? WHERE operationId = ?") {
                    it.bindText(1, content.sha256); it.bindLong(2, content.bytes); it.bindText(3, request.operationId.toString()); it.step()
                }
                current.copy(phase = AssetImportPhase.Staged, content = content)
            }
        }

    private fun generation(meta: StoreMeta, request: AssetImportRequest) {
        check(meta.generation == request.generation.toString()) { "Import belongs to a different database generation" }
    }
    private suspend fun load(db: PooledConnection, id: UUID): AssetImportState? = db.usePrepared(
        "SELECT generation, maxBytes, phase, sha256, bytes, assetId, epoch FROM asset_import WHERE operationId = ?",
    ) {
        it.bindText(1, id.toString())
        if (!it.step()) null else {
            val request = AssetImportRequest(UUID.fromString(it.getText(0)), id, it.getLong(1), it.getLong(6))
            val phase = AssetImportPhase.valueOf(it.getText(2))
            check(it.isNull(3) == it.isNull(4)) { "Incomplete content identity in import journal" }
            val content = if (it.isNull(3)) null else ContentIdentity(it.getText(3), it.getLong(4))
            val asset = if (it.isNull(5)) null else UUID.fromString(it.getText(5))
            when (phase) {
                AssetImportPhase.Reserved -> check(content == null && asset == null)
                AssetImportPhase.Staged -> check(content != null && asset == null)
                AssetImportPhase.Registered, AssetImportPhase.Consumed -> check(content != null && asset != null)
                AssetImportPhase.Discarding, AssetImportPhase.Discarded -> check(asset == null || content != null)
            }
            check(content == null || content.bytes <= request.maxBytes)
            AssetImportState(request, phase, content, asset)
        }
    }
}
