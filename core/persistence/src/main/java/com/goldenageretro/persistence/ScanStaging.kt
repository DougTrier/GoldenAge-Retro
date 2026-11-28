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
import java.security.MessageDigest
import java.util.UUID

/** Exact durable admission request. It contains opaque document identities, never paths. */
internal data class ScanGenerationRequest(val generationId: UUID, val rootId: String,
    val rootAvailabilityRevision: Long, val rootDocumentId: String, val attempt: Int) {
    init {
        require(rootId.isNotBlank() && rootId.length <= 256)
        require(rootAvailabilityRevision >= 0 && rootDocumentId.isNotBlank() && rootDocumentId.length <= 4_096)
        require(attempt in 1..64)
    }
}

/** Provider metadata only. Null size/time remains unknown, never an invented zero. */
internal data class ScanObservation(val documentId: String, val parentDocumentId: String?, val mimeType: String?,
    val displayName: String?, val sizeBytes: Long?, val lastModifiedMillis: Long?, val flags: Long?) {
    init {
        require(documentId.isNotBlank() && documentId.length <= 4_096)
        require(parentDocumentId == null || parentDocumentId.isNotBlank() && parentDocumentId.length <= 4_096)
        require(mimeType == null || mimeType.length <= 512)
        require(displayName == null || displayName.length <= 4_096)
        require(sizeBytes == null || sizeBytes >= 0)
        require(lastModifiedMillis == null || lastModifiedMillis >= 0)
        require(flags == null || flags >= 0)
    }
}

/** A queued directory identity, not a provider cursor or filesystem location. */
internal data class ScanFrontierEntry(val documentId: String, val parentDocumentId: String?, val depth: Int) {
    init {
        require(documentId.isNotBlank() && documentId.length <= 4_096)
        require(parentDocumentId == null || parentDocumentId.isNotBlank() && parentDocumentId.length <= 4_096)
        require(depth >= 0)
    }
}

/** Opaque authority for one directory attempt; requeue, fencing and completion invalidate it. */
internal data class ScanFrontierLease(val entry: ScanFrontierEntry, val token: UUID)

internal enum class ScanStageBeginResult { Staged, AlreadyStaged, RootMissing, RootUnavailable, RootChanged, StoreChanged, ActiveGeneration }
/** One durable start transaction result; it contains no permit, provider or retry authority. */
internal sealed interface ScanStartTransactionResult {
    data class Queued(val checkpoint: ScanAdmissionCheckpoint) : ScanStartTransactionResult
    data class Existing(val checkpoint: ScanAdmissionCheckpoint) : ScanStartTransactionResult
    data class StageRefused(val result: ScanStageBeginResult) : ScanStartTransactionResult
    data class AdmissionRefused(val result: ScanAdmissionRequestResult) : ScanStartTransactionResult
    data object OrphanFenced : ScanStartTransactionResult
    data object StoreChanged : ScanStartTransactionResult
}
internal enum class ScanObservationResult { Recorded, GenerationMissing, GenerationNotStaging, InvalidParent, RootChanged, StoreChanged }
internal data class ScanFrontierClaim(val entries: List<ScanFrontierLease>, val result: ScanFrontierClaimResult)
internal enum class ScanFrontierClaimResult { Claimed, Empty, AtCapacity, GenerationMissing, GenerationNotStaging, RootChanged, StoreChanged }
internal enum class ScanChildAdmissionResult { Admitted, GenerationMissing, GenerationNotStaging, DirectoryNotClaimed, RootChanged, StoreChanged }
internal enum class ScanDirectoryResult { Recorded, GenerationMissing, GenerationNotStaging, DirectoryNotClaimed, RootChanged, StoreChanged }
internal enum class ScanFenceResult { Fenced, AlreadyFenced, GenerationMissing, StoreChanged }
/** Cleanup is deliberately multi-transaction: callers resume until Requeued or a fence result. */
internal enum class ScanRequeueResult { CleanupStarted, Cleaning, Requeued, NothingClaimed, GenerationMissing, GenerationNotStaging, RootChanged, StoreChanged }

/** Captured generation tree URI only; it is not an independent grant or provider capability. */
internal data class ScanReadableRoot(val grantUri: String)
internal sealed interface ScanReadableRootResult {
    data class Available(val root: ScanReadableRoot) : ScanReadableRootResult
    data object GenerationMissing : ScanReadableRootResult
    data object GenerationNotStaging : ScanReadableRootResult
    data object RootChanged : ScanReadableRootResult
    data object StoreChanged : ScanReadableRootResult
}

/**
 * Store-owned staging boundary. It admits only root-validated, bounded metadata batches under
 * the existing qualified writer transaction; it neither queries a provider nor publishes/deletes content.
 */
internal class ScanStaging internal constructor(private val store: DurableStore, internal val ownerGeneration: UUID) {
    suspend fun begin(request: ScanGenerationRequest): ScanStageBeginResult =
        store.assetTransaction { meta -> if (owns(meta)) ScanStagingTransactions.begin(this, request) else ScanStageBeginResult.StoreChanged }

    /** Pairs new staging with its request; allocation failures roll back, other refusals retain fenced staging. */
    internal suspend fun beginAndRequest(request: ScanGenerationRequest,
        admissions: ScanAdmissionCheckpoints): ScanStartTransactionResult = try { store.assetTransaction { meta ->
        if (!owns(meta) || admissions.ownerGeneration != ownerGeneration) {
            return@assetTransaction ScanStartTransactionResult.StoreChanged
        }
        when (val staged = ScanStagingTransactions.begin(this, request)) {
            ScanStageBeginResult.Staged -> {
                val admitted = ScanAdmissionTransactions.request(this, request.generationId)
                when (admitted) {
                    is ScanAdmissionRequestResult.Queued -> ScanStartTransactionResult.Queued(admitted.checkpoint)
                    else -> {
                        check(ScanStagingTransactions.fence(this, request.generationId) == ScanFenceResult.Fenced)
                        ScanStartTransactionResult.AdmissionRefused(admitted)
                    }
                }
            }
            ScanStageBeginResult.AlreadyStaged -> {
                val checkpoint = ScanAdmissionTransactions.checkpoint(this, request.generationId)
                if (checkpoint != null && checkpoint.phase in setOf(ScanAdmissionCheckpoints.QUEUED,
                        ScanAdmissionCheckpoints.CHARGED)) {
                    ScanStartTransactionResult.Existing(checkpoint)
                } else {
                    check(ScanStagingTransactions.fence(this, request.generationId) == ScanFenceResult.Fenced)
                    ScanStartTransactionResult.OrphanFenced
                }
            }
            ScanStageBeginResult.StoreChanged -> ScanStartTransactionResult.StoreChanged
            else -> ScanStartTransactionResult.StageRefused(staged)
        }
    } } catch (_: ScanSequenceRejected) {
        ScanStartTransactionResult.AdmissionRefused(ScanAdmissionRequestResult.AllocationRefused)
    }

    suspend fun record(generationId: UUID, lease: ScanFrontierLease,
        observations: List<ScanObservation>): ScanObservationResult {
        require(observations.size <= MAX_BATCH_ROWS) { "A durable scan batch is limited to $MAX_BATCH_ROWS rows" }
        require(observations.map { it.documentId }.distinct().size == observations.size) { "Duplicate document identity in one batch" }
        require(observations.all { it.parentDocumentId == lease.entry.documentId }) { "A scan batch belongs to one leased directory" }
        return store.assetTransaction { meta -> if (owns(meta)) ScanStagingTransactions.record(this, generationId, lease, observations) else ScanObservationResult.StoreChanged }
    }

    suspend fun claim(generationId: UUID, limit: Int): ScanFrontierClaim {
        require(limit in 1..MAX_BATCH_ROWS)
        return store.assetTransaction { meta -> if (owns(meta)) ScanStagingTransactions.claim(this, generationId, limit) else ScanFrontierClaim(emptyList(), ScanFrontierClaimResult.StoreChanged) }
    }

    /** Revalidates the captured root tuple immediately before the adapter's exact-grant check. */
    suspend fun readableRoot(generationId: UUID): ScanReadableRootResult =
        store.assetTransaction { meta -> if (owns(meta)) ScanStagingTransactions.readableRoot(this, generationId)
        else ScanReadableRootResult.StoreChanged }

    /** Durably admits one bounded child page, but children remain unclaimable until their parent completes. */
    suspend fun admitChildren(generationId: UUID, lease: ScanFrontierLease,
        children: List<String>): ScanChildAdmissionResult {
        require(children.size <= MAX_BATCH_ROWS && children.distinct().size == children.size)
        require(lease.entry.documentId !in children)
        return store.assetTransaction { meta -> if (owns(meta)) ScanStagingTransactions.admitChildren(this, generationId, lease, children) else ScanChildAdmissionResult.StoreChanged }
    }

    /** Commits one completed directory's evidence and child frontier atomically; it does not publish a scan. */
    suspend fun completeDirectory(generationId: UUID, lease: ScanFrontierLease, observations: List<ScanObservation>,
        children: List<String>, rootLabel: String? = null): ScanDirectoryResult {
        require(observations.size <= MAX_BATCH_ROWS && children.size <= MAX_BATCH_ROWS)
        require(observations.map { it.documentId }.distinct().size == observations.size)
        require(children.distinct().size == children.size && lease.entry.documentId !in children)
        require(rootLabel == null || lease.entry.parentDocumentId == null && rootLabel.isNotEmpty() && rootLabel.length <= ScanRootLabels.MAX_LENGTH)
        return store.assetTransaction { meta -> if (owns(meta)) ScanStagingTransactions.completeDirectory(this, generationId, lease, observations, children, rootLabel) else ScanDirectoryResult.StoreChanged }
    }

    /** A terminal staging fence; no callback can reopen it or publish content through this lane. */
    suspend fun fence(generationId: UUID): ScanFenceResult =
        store.assetTransaction { meta -> if (owns(meta)) ScanStagingTransactions.fence(this, generationId) else ScanFenceResult.StoreChanged }

    /** Whether this generation still holds a claimed frontier row; null when this store no longer owns it. */
    suspend fun hasClaimed(generationId: UUID): Boolean? =
        store.assetTransaction { meta -> if (owns(meta)) ScanStagingTransactions.hasClaimed(this, generationId) else null }

    /** Recovery-only after the caller has revalidated the live persisted grant; bounded work resumes per call. */
    suspend fun requeueClaimed(generationId: UUID): ScanRequeueResult =
        store.assetTransaction { meta -> if (owns(meta)) ScanStagingTransactions.requeueClaimed(this, generationId) else ScanRequeueResult.StoreChanged }

    private fun owns(meta: StoreMeta): Boolean = meta.generation == ownerGeneration.toString()

    internal companion object {
        const val MAX_BATCH_ROWS = 200
        const val MAX_RESIDENT_FRONTIER = 1_024L
    }
}

internal object ScanStagingTransactions {
    private const val STAGING = "staging"
    private const val CLEANING = "cleaning"

    suspend fun begin(db: PooledConnection, request: ScanGenerationRequest): ScanStageBeginResult {
        val root = db.usePrepared("SELECT availability, availabilityRevision, grantUri, androidProfile, providerAuthority, treeDocumentId " +
            "FROM library_root WHERE rootId = ?") {
            it.bindText(1, request.rootId)
            if (!it.step()) null else RootRecord(it.getText(0), it.getLong(1), nullable(it, 2), nullable(it, 3), nullable(it, 4), nullable(it, 5))
        } ?: return ScanStageBeginResult.RootMissing
        if (root.availability != "available" || root.grantUri == null) return ScanStageBeginResult.RootUnavailable
        if (root.revision != request.rootAvailabilityRevision || root.androidProfile == null || root.authority == null ||
            root.treeDocumentId == null || root.treeDocumentId != request.rootDocumentId) return ScanStageBeginResult.RootChanged
        val active = db.usePrepared("SELECT generationId FROM scan_generation WHERE rootId = ? AND state IN (?, ?) LIMIT 1") {
            it.bindText(1, request.rootId); it.bindText(2, STAGING); it.bindText(3, CLEANING)
            if (it.step()) it.getText(0) else null
        }
        if (active != null) return if (active == request.generationId.toString()) ScanStageBeginResult.AlreadyStaged else ScanStageBeginResult.ActiveGeneration
        db.usePrepared("INSERT INTO scan_generation(generationId, rootId, rootAvailabilityRevision, state, attempt, rootGrantUri, rootAndroidProfile, rootProviderAuthority, rootTreeDocumentId, cleanupRevision, cleanupCursor) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 0, NULL)") {
            it.bindText(1, request.generationId.toString()); it.bindText(2, request.rootId); it.bindLong(3, request.rootAvailabilityRevision)
            it.bindText(4, STAGING); it.bindLong(5, request.attempt.toLong()); it.bindText(6, requireNotNull(root.grantUri))
            it.bindText(7, requireNotNull(root.androidProfile)); it.bindText(8, requireNotNull(root.authority)); it.bindText(9, requireNotNull(root.treeDocumentId)); it.step()
        }
        db.usePrepared("INSERT INTO scan_frontier(generationId, documentId, parentDocumentId, depth, state, leaseToken) VALUES (?, ?, NULL, 0, 'pending', NULL)") {
            it.bindText(1, request.generationId.toString()); it.bindText(2, request.rootDocumentId); it.step()
        }
        // The ticks this walk honours, frozen now so a later change never blends into it (baseline 34).
        LibraryFolderScopeQueries.freeze(db, request.generationId.toString(), request.rootId)
        // Explicit empty evidence is distinct from a historical or missing journal.
        setDescriptorObservationState(db, request.generationId, "available")
        check(descriptorObservationState(db, request.generationId) == "available") { "Scan journal initialization was not retained" }
        return ScanStageBeginResult.Staged
    }

    suspend fun record(db: PooledConnection, generationId: UUID, lease: ScanFrontierLease,
        observations: List<ScanObservation>): ScanObservationResult {
        val generation = generation(db, generationId) ?: return ScanObservationResult.GenerationMissing
        if (generation.state != STAGING) return ScanObservationResult.GenerationNotStaging
        if (!rootCurrent(db, generation)) return ScanObservationResult.RootChanged
        if (!holdsLease(db, generationId, lease) || observations.any { it.parentDocumentId != lease.entry.documentId }) return ScanObservationResult.InvalidParent
        val descriptorRows = ScanTrace.time("walk.prepare_descriptor_candidates") {
            observations.mapNotNull { observation ->
                DescriptorEligibility.grammarForDisplayName(observation.displayName ?: return@mapNotNull null)
                    ?.let { DescriptorObservationInput(observation, it.name) }
            }
        }
        if (observations.isNotEmpty()) {
            // The native driver binds UTF-16. SQLite may canonicalize unusual code units,
            // so keep its original per-ID equality semantics for those inputs.
            val requiresSqliteEquality = observations.any { row ->
                row.documentId.any { it.isSurrogate() || it == '\uFEFF' || it >= '\uFFFE' }
            }
            val existing = if (requiresSqliteEquality) null else existingObservations(db, generationId, observations)
            for (observation in observations) {
                val retained = if (existing == null) existingObservation(db, generationId, observation.documentId)
                    else existing[observation.documentId]
                if (retained == null) {
                    insertObservation(db, generationId, observation)
                    existing?.set(observation.documentId, observation)
                } else {
                    check(retained == observation) { "Document observation changed within one staged generation" }
                }
            }
        }
        if (descriptorObservationState(db, generationId) != OVERFLOWED) {
            for (descriptor in descriptorRows) insertOrVerifyDescriptorObservation(db, generationId, descriptor)
        }
        return ScanObservationResult.Recorded
    }

    suspend fun claim(db: PooledConnection, generationId: UUID, limit: Int): ScanFrontierClaim {
        val generation = generation(db, generationId) ?: return ScanFrontierClaim(emptyList(), ScanFrontierClaimResult.GenerationMissing)
        if (generation.state != STAGING) return ScanFrontierClaim(emptyList(), ScanFrontierClaimResult.GenerationNotStaging)
        if (!rootCurrent(db, generation)) return ScanFrontierClaim(emptyList(), ScanFrontierClaimResult.RootChanged)
        val leased = db.usePrepared("SELECT COUNT(*) FROM scan_frontier WHERE generationId = ? AND state = ?") {
            it.bindText(1, generationId.toString()); it.bindText(2, LEASED); check(it.step()); it.getLong(0)
        }
        val remainingCapacity = ScanStaging.MAX_RESIDENT_FRONTIER - leased
        if (remainingCapacity <= 0) return ScanFrontierClaim(emptyList(), ScanFrontierClaimResult.AtCapacity)
        val entries = db.usePrepared("SELECT child.documentId, child.parentDocumentId, child.depth FROM scan_frontier child WHERE child.generationId = ? AND child.state = 'pending' AND (child.parentDocumentId IS NULL OR EXISTS (SELECT 1 FROM scan_frontier parent WHERE parent.generationId = child.generationId AND parent.documentId = child.parentDocumentId AND parent.state = 'complete')) ORDER BY child.depth, child.documentId LIMIT ?") {
            it.bindText(1, generationId.toString()); it.bindLong(2, minOf(limit.toLong(), remainingCapacity))
            buildList { while (it.step()) add(ScanFrontierEntry(it.getText(0), nullable(it, 1), it.getLong(2).toInt())) }
        }
        if (entries.isEmpty()) return ScanFrontierClaim(emptyList(), ScanFrontierClaimResult.Empty)
        val leases = entries.map { ScanFrontierLease(it, UUID.randomUUID()) }
        for (lease in leases) db.usePrepared("UPDATE scan_frontier SET state = ?, leaseToken = ? WHERE generationId = ? AND documentId = ? AND state = 'pending' AND leaseToken IS NULL") {
            it.bindText(1, LEASED); it.bindText(2, lease.token.toString()); it.bindText(3, generationId.toString()); it.bindText(4, lease.entry.documentId); it.step()
        }
        return ScanFrontierClaim(leases, ScanFrontierClaimResult.Claimed)
    }

    suspend fun readableRoot(db: PooledConnection, generationId: UUID): ScanReadableRootResult {
        val generation = generation(db, generationId) ?: return ScanReadableRootResult.GenerationMissing
        if (generation.state != STAGING) return ScanReadableRootResult.GenerationNotStaging
        if (!rootCurrent(db, generation)) return ScanReadableRootResult.RootChanged
        return ScanReadableRootResult.Available(ScanReadableRoot(requireNotNull(generation.grantUri)))
    }

    suspend fun admitChildren(db: PooledConnection, generationId: UUID, lease: ScanFrontierLease,
        children: List<String>): ScanChildAdmissionResult {
        val generation = generation(db, generationId) ?: return ScanChildAdmissionResult.GenerationMissing
        if (generation.state != STAGING) return ScanChildAdmissionResult.GenerationNotStaging
        if (!rootCurrent(db, generation)) return ScanChildAdmissionResult.RootChanged
        val directory = frontier(db, generationId, lease.entry.documentId) ?: return ScanChildAdmissionResult.DirectoryNotClaimed
        if (!holdsLease(db, generationId, lease)) return ScanChildAdmissionResult.DirectoryNotClaimed
        val scope = if (directory.parentDocumentId == null) LibraryFolderScopeQueries.frozen(db, generationId.toString()) else null
        insertChildren(db, generationId, lease.entry.documentId, directory.depth, if (scope == null) children else children.filter { it in scope })
        return ScanChildAdmissionResult.Admitted
    }

    suspend fun completeDirectory(db: PooledConnection, generationId: UUID, lease: ScanFrontierLease,
        observations: List<ScanObservation>, children: List<String>, rootLabel: String? = null): ScanDirectoryResult {
        val generation = generation(db, generationId) ?: return ScanDirectoryResult.GenerationMissing
        if (generation.state != STAGING) return ScanDirectoryResult.GenerationNotStaging
        if (!rootCurrent(db, generation)) return ScanDirectoryResult.RootChanged
        val directory = frontier(db, generationId, lease.entry.documentId) ?: return ScanDirectoryResult.DirectoryNotClaimed
        if (!holdsLease(db, generationId, lease) || observations.any { it.parentDocumentId != lease.entry.documentId }) return ScanDirectoryResult.DirectoryNotClaimed
        // A folder with ticks keeps only the ticked subfolders at its top level; files lying there are left out.
        val scope = if (directory.parentDocumentId == null) LibraryFolderScopeQueries.frozen(db, generationId.toString()) else null
        val kept = if (scope == null) observations else observations.filter { it.documentId in scope }
        if (record(db, generationId, lease, kept) != ScanObservationResult.Recorded) return ScanDirectoryResult.DirectoryNotClaimed
        insertChildren(db, generationId, lease.entry.documentId, directory.depth, if (scope == null) children else children.filter { it in scope })
        // The picked folder's own name, recorded with its completion (IMPLEMENTATION-BASELINE-21).
        if (rootLabel != null && directory.parentDocumentId == null) ScanRootLabels.record(db, generationId.toString(), rootLabel)
        db.usePrepared("UPDATE scan_frontier SET state = 'complete', leaseToken = NULL WHERE generationId = ? AND documentId = ? AND state = ? AND leaseToken = ?") {
            it.bindText(1, generationId.toString()); it.bindText(2, lease.entry.documentId); it.bindText(3, LEASED); it.bindText(4, lease.token.toString()); it.step()
        }
        return ScanDirectoryResult.Recorded
    }

    suspend fun fence(db: PooledConnection, generationId: UUID): ScanFenceResult {
        val state = generationState(db, generationId) ?: return ScanFenceResult.GenerationMissing
        if (state != STAGING && state != CLEANING) return ScanFenceResult.AlreadyFenced
        db.usePrepared("UPDATE scan_generation SET state = 'fenced', cleanupCursor = NULL WHERE generationId = ? AND state IN (?, ?)") {
            it.bindText(1, generationId.toString()); it.bindText(2, STAGING); it.bindText(3, CLEANING); it.step()
        }
        return ScanFenceResult.Fenced
    }

    suspend fun hasClaimed(db: PooledConnection, generationId: UUID): Boolean =
        db.usePrepared("SELECT 1 FROM scan_frontier WHERE generationId = ? AND state = ? LIMIT 1") {
            it.bindText(1, generationId.toString()); it.bindText(2, LEASED); it.step()
        }

    suspend fun requeueClaimed(db: PooledConnection, generationId: UUID): ScanRequeueResult {
        val generation = generation(db, generationId) ?: return ScanRequeueResult.GenerationMissing
        if (generation.state == CLEANING) return continueCleanup(db, generationId, generation)
        if (generation.state != STAGING) return ScanRequeueResult.GenerationNotStaging
        if (!rootCurrent(db, generation)) return ScanRequeueResult.RootChanged
        val claimed = db.usePrepared("SELECT COUNT(*) FROM scan_frontier WHERE generationId = ? AND state = ?") {
            it.bindText(1, generationId.toString()); it.bindText(2, LEASED); check(it.step()); it.getLong(0)
        }
        if (claimed == 0L) return ScanRequeueResult.NothingClaimed
        db.usePrepared("UPDATE scan_generation SET state = ?, cleanupRevision = cleanupRevision + 1, cleanupCursor = NULL WHERE generationId = ? AND state = ?") {
            it.bindText(1, CLEANING); it.bindText(2, generationId.toString()); it.bindText(3, STAGING); it.step()
        }
        return ScanRequeueResult.CleanupStarted
    }

    /** Exactly one retained lease is advanced and at most MAX_BATCH_ROWS dependent rows are changed. */
    private suspend fun continueCleanup(db: PooledConnection, generationId: UUID, generation: GenerationRecord): ScanRequeueResult {
        if (!rootCurrent(db, generation)) return ScanRequeueResult.RootChanged
        val documentId = db.usePrepared("SELECT documentId FROM scan_frontier WHERE generationId = ? AND state = ? ORDER BY documentId LIMIT 1") {
            it.bindText(1, generationId.toString()); it.bindText(2, LEASED)
            if (it.step()) it.getText(0) else null
        }
        if (documentId == null) {
            db.usePrepared("UPDATE scan_generation SET state = ?, cleanupRevision = cleanupRevision + 1, cleanupCursor = NULL WHERE generationId = ? AND state = ?") {
                it.bindText(1, STAGING); it.bindText(2, generationId.toString()); it.bindText(3, CLEANING); it.step()
            }
            return ScanRequeueResult.Requeued
        }
        db.usePrepared("UPDATE scan_generation SET cleanupRevision = cleanupRevision + 1, cleanupCursor = ? WHERE generationId = ? AND state = ?") {
            it.bindText(1, documentId); it.bindText(2, generationId.toString()); it.bindText(3, CLEANING); it.step()
        }
        db.usePrepared("DELETE FROM scan_descriptor_observation WHERE (generationId, documentId) IN (SELECT generationId, documentId FROM scan_observation WHERE generationId = ? AND parentDocumentId = ? ORDER BY rowid LIMIT ?)") {
            it.bindText(1, generationId.toString()); it.bindText(2, documentId); it.bindLong(3, ScanStaging.MAX_BATCH_ROWS.toLong()); it.step()
        }
        db.usePrepared("DELETE FROM scan_observation WHERE rowid IN (SELECT rowid FROM scan_observation WHERE generationId = ? AND parentDocumentId = ? ORDER BY rowid LIMIT ?)") {
            it.bindText(1, generationId.toString()); it.bindText(2, documentId); it.bindLong(3, ScanStaging.MAX_BATCH_ROWS.toLong()); it.step()
        }
        val observations = changedRows(db)
        if (observations > 0) return ScanRequeueResult.Cleaning
        db.usePrepared("DELETE FROM scan_frontier WHERE rowid IN (SELECT rowid FROM scan_frontier WHERE generationId = ? AND state = 'pending' AND parentDocumentId = ? LIMIT ?)") {
            it.bindText(1, generationId.toString()); it.bindText(2, documentId); it.bindLong(3, ScanStaging.MAX_BATCH_ROWS.toLong()); it.step()
        }
        val children = changedRows(db)
        if (children > 0) return ScanRequeueResult.Cleaning
        db.usePrepared("UPDATE scan_frontier SET state = 'pending', leaseToken = NULL WHERE generationId = ? AND documentId = ? AND state = ?") {
            it.bindText(1, generationId.toString()); it.bindText(2, documentId); it.bindText(3, LEASED); it.step()
        }
        return ScanRequeueResult.Cleaning
    }

    private suspend fun generationState(db: PooledConnection, generationId: UUID): String? = db.usePrepared(
        "SELECT state FROM scan_generation WHERE generationId = ?",
    ) { it.bindText(1, generationId.toString()); if (it.step()) it.getText(0) else null }

    private suspend fun changedRows(db: PooledConnection): Long = db.usePrepared("SELECT changes()") {
        check(it.step()); it.getLong(0)
    }

    private suspend fun generation(db: PooledConnection, generationId: UUID): GenerationRecord? = db.usePrepared(
        "SELECT rootId, rootAvailabilityRevision, state, rootGrantUri, rootAndroidProfile, rootProviderAuthority, rootTreeDocumentId FROM scan_generation WHERE generationId = ?",
    ) {
        it.bindText(1, generationId.toString())
        if (!it.step()) null else GenerationRecord(it.getText(0), it.getLong(1), it.getText(2), nullable(it, 3), nullable(it, 4), nullable(it, 5), nullable(it, 6))
    }

    private suspend fun frontier(db: PooledConnection, generationId: UUID, documentId: String): FrontierRecord? = db.usePrepared(
        "SELECT parentDocumentId, depth, state, leaseToken FROM scan_frontier WHERE generationId = ? AND documentId = ?",
    ) {
        it.bindText(1, generationId.toString()); it.bindText(2, documentId)
        if (!it.step()) null else FrontierRecord(nullable(it, 0), it.getLong(1).toInt(), it.getText(2), nullable(it, 3))
    }

    private suspend fun holdsLease(db: PooledConnection, generationId: UUID, lease: ScanFrontierLease): Boolean =
        frontier(db, generationId, lease.entry.documentId)?.let { it.state == LEASED && it.leaseToken == lease.token.toString() &&
            it.parentDocumentId == lease.entry.parentDocumentId && it.depth == lease.entry.depth } == true

    private suspend fun rootCurrent(db: PooledConnection, generation: GenerationRecord): Boolean {
        if (generation.grantUri == null || generation.androidProfile == null || generation.authority == null || generation.treeDocumentId == null) return false
        return db.usePrepared("SELECT 1 FROM library_root WHERE rootId = ? AND availability = 'available' AND availabilityRevision = ? AND grantUri = ? AND androidProfile = ? AND providerAuthority = ? AND treeDocumentId = ?") {
            it.bindText(1, generation.rootId); it.bindLong(2, generation.rootAvailabilityRevision); it.bindText(3, generation.grantUri)
            it.bindText(4, generation.androidProfile); it.bindText(5, generation.authority); it.bindText(6, generation.treeDocumentId); it.step()
        }
    }

    private suspend fun insertChildren(db: PooledConnection, generationId: UUID, parentDocumentId: String,
        parentDepth: Int, children: List<String>) {
        // Validate the whole bounded page before insertion using the same contract as frontier reads.
        val childDepth = Math.addExact(parentDepth, 1)
        children.forEach { ScanFrontierEntry(it, parentDocumentId, childDepth) }
        for (child in children) {
            val existing = frontier(db, generationId, child)
            if (existing == null) db.usePrepared("INSERT INTO scan_frontier(generationId, documentId, parentDocumentId, depth, state, leaseToken) VALUES (?, ?, ?, ?, 'pending', NULL)") {
                it.bindText(1, generationId.toString()); it.bindText(2, child); it.bindText(3, parentDocumentId); it.bindLong(4, childDepth.toLong()); it.step()
            } else check(existing.parentDocumentId == parentDocumentId && existing.depth == childDepth) { "Child frontier identity conflicts" }
        }
    }

    private suspend fun existingObservations(db: PooledConnection, generationId: UUID,
        observations: List<ScanObservation>): MutableMap<String, ScanObservation> {
        // Reuse the IMMEDIATE transaction that already owns this lease's bounded chunk.
        val parameters = observations.joinToString(",") { "?" }
        return ScanTrace.time("walk.observation_lookup") {
            db.usePrepared("SELECT documentId, parentDocumentId, mimeType, displayName, sizeBytes, lastModifiedMillis, flags " +
                "FROM scan_observation WHERE generationId = ? AND documentId IN ($parameters)") { stmt ->
                stmt.bindText(1, generationId.toString())
                observations.forEachIndexed { index, observation -> stmt.bindText(index + 2, observation.documentId) }
                val rows = HashMap<String, ScanObservation>()
                while (stmt.step()) {
                    val id = stmt.getText(0)
                    rows[id] = ScanObservation(id, nullable(stmt, 1), nullable(stmt, 2), nullable(stmt, 3),
                        nullableLong(stmt, 4), nullableLong(stmt, 5), nullableLong(stmt, 6))
                }
                rows
            }
        }
    }

    private suspend fun existingObservation(db: PooledConnection, generationId: UUID, documentId: String): ScanObservation? =
        ScanTrace.time("walk.observation_lookup") {
            db.usePrepared("SELECT parentDocumentId, mimeType, displayName, sizeBytes, lastModifiedMillis, flags " +
                "FROM scan_observation WHERE generationId = ? AND documentId = ?") { stmt ->
                stmt.bindText(1, generationId.toString())
                stmt.bindText(2, documentId)
                if (!stmt.step()) null else ScanObservation(documentId, nullable(stmt, 0), nullable(stmt, 1), nullable(stmt, 2),
                    nullableLong(stmt, 3), nullableLong(stmt, 4), nullableLong(stmt, 5))
            }
        }

    private suspend fun insertObservation(db: PooledConnection, generationId: UUID, row: ScanObservation) {
        db.usePrepared("INSERT INTO scan_observation(generationId, documentId, parentDocumentId, mimeType, displayName, sizeBytes, lastModifiedMillis, flags, referenceNameKey, referenceKeyVersion) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)") {
            it.bindText(1, generationId.toString()); it.bindText(2, row.documentId); bindNullableText(it, 3, row.parentDocumentId)
            bindNullableText(it, 4, row.mimeType); bindNullableText(it, 5, row.displayName); bindNullableLong(it, 6, row.sizeBytes)
            bindNullableLong(it, 7, row.lastModifiedMillis); bindNullableLong(it, 8, row.flags)
            val referenceKey = ScanTrace.time("walk.prepare_reference_key") { ReferenceNameKeys.key(row.displayName) }
            bindNullableText(it, 9, referenceKey); it.bindText(10, ReferenceNameKeys.version); it.step()
        }
    }

    private suspend fun descriptorObservationState(db: PooledConnection, generationId: UUID): String? = db.usePrepared(
        "SELECT state FROM scan_descriptor_observation_state WHERE generationId = ?",
    ) { it.bindText(1, generationId.toString()); if (it.step()) it.getText(0) else null }

    private suspend fun setDescriptorObservationState(db: PooledConnection, generationId: UUID, state: String) {
        db.usePrepared("INSERT INTO scan_descriptor_observation_state(generationId, state) VALUES (?, ?) ON CONFLICT(generationId) DO UPDATE SET state = excluded.state") {
            it.bindText(1, generationId.toString()); it.bindText(2, state); it.step()
        }
    }

    private suspend fun insertOrVerifyDescriptorObservation(db: PooledConnection, generationId: UUID,
        descriptor: DescriptorObservationInput) {
        val digest = descriptorObservationEvidenceDigest(descriptor.observation.documentId, descriptor.observation.parentDocumentId,
            descriptor.observation.mimeType, descriptor.observation.displayName, descriptor.observation.sizeBytes,
            descriptor.observation.lastModifiedMillis, descriptor.observation.flags)
        val existing = db.usePrepared("SELECT evidenceDigest, grammar FROM scan_descriptor_observation WHERE generationId = ? AND documentId = ?") {
            it.bindText(1, generationId.toString()); it.bindText(2, descriptor.observation.documentId)
            if (!it.step()) null else it.getText(0) to it.getText(1)
        }
        if (existing != null) {
            check(existing == (digest to descriptor.grammar)) { "Descriptor observation changed within one staged generation" }
            return
        }
        setDescriptorObservationState(db, generationId, AVAILABLE)
        db.usePrepared("INSERT INTO scan_descriptor_observation(generationId, documentId, evidenceDigest, grammar) VALUES (?, ?, ?, ?)") {
            it.bindText(1, generationId.toString()); it.bindText(2, descriptor.observation.documentId)
            it.bindText(3, digest); it.bindText(4, descriptor.grammar); it.step()
        }
    }

    private data class RootRecord(val availability: String, val revision: Long, val grantUri: String?,
        val androidProfile: String?, val authority: String?, val treeDocumentId: String?)
    private data class FrontierRecord(val parentDocumentId: String?, val depth: Int, val state: String, val leaseToken: String?)
    private data class GenerationRecord(val rootId: String, val rootAvailabilityRevision: Long, val state: String,
        val grantUri: String?, val androidProfile: String?, val authority: String?, val treeDocumentId: String?)
    private data class DescriptorObservationInput(val observation: ScanObservation, val grammar: String)
    private fun nullable(statement: androidx.sqlite.SQLiteStatement, index: Int): String? = if (statement.isNull(index)) null else statement.getText(index)
    private fun nullableLong(statement: androidx.sqlite.SQLiteStatement, index: Int): Long? = if (statement.isNull(index)) null else statement.getLong(index)
    private fun bindNullableText(statement: androidx.sqlite.SQLiteStatement, index: Int, value: String?) { if (value == null) statement.bindNull(index) else statement.bindText(index, value) }
    private fun bindNullableLong(statement: androidx.sqlite.SQLiteStatement, index: Int, value: Long?) { if (value == null) statement.bindNull(index) else statement.bindLong(index, value) }
    private const val LEASED = "leased"
    private const val AVAILABLE = "available"
    private const val OVERFLOWED = "overflowed"
}

/** Exact staged metadata fingerprint shared with the read-only descriptor-observation fence. */
internal fun descriptorObservationEvidenceDigest(documentId: String, parentDocumentId: String?, mimeType: String?,
    displayName: String?, sizeBytes: Long?, lastModifiedMillis: Long?, flags: Long?): String {
    val digest = MessageDigest.getInstance("SHA-256")
    listOf(documentId, parentDocumentId, mimeType, displayName, sizeBytes?.toString(), lastModifiedMillis?.toString(), flags?.toString()).forEach { value ->
        val bytes = value?.toByteArray(Charsets.UTF_8)
        val length = bytes?.size ?: -1
        digest.update(byteArrayOf((length ushr 24).toByte(), (length ushr 16).toByte(), (length ushr 8).toByte(), length.toByte()))
        if (bytes != null) digest.update(bytes)
    }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
