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
import android.provider.DocumentsContract
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class LocalLibraryIdentity(val source: LocalLibrarySourceKey, val gameId: UUID, val firstCandidateGameId: UUID?)

internal sealed interface LocalLibraryIdentityResult {
    data class Created(val value: LocalLibraryIdentity) : LocalLibraryIdentityResult
    data class Found(val value: LocalLibraryIdentity) : LocalLibraryIdentityResult
    data class SourceRefused(val reason: CurrentReconciliationOutcomeResult) : LocalLibraryIdentityResult
    data class ObservationRefused(val reason: SourceObservationOwnershipResult) : LocalLibraryIdentityResult
    data object Missing : LocalLibraryIdentityResult
    data object Conflict : LocalLibraryIdentityResult
    data object StoreChanged : LocalLibraryIdentityResult
    data object Cancelled : LocalLibraryIdentityResult
    data object CapacityRefused : LocalLibraryIdentityResult
    data object ConstraintRefused : LocalLibraryIdentityResult
}

internal class LocalLibraryIdentityRejected(val result: LocalLibraryIdentityResult) : RuntimeException()
internal data class LocalSourceBinding(val identity: LocalLibraryIdentity, val evidence: SourceOwnershipEvidence, val created: Boolean)

/** Immutable logical identity binding. It never publishes a row, redirects a game or moves user state. */
internal class LocalLibraryIdentities private constructor(private val store: DurableStore, private val generation: UUID,
    private val budget: ReconciliationGrowthBudget, private val checkpoint: (String) -> Unit) {
    companion object {
        suspend fun forStore(store: DurableStore) = LocalLibraryIdentities(store, store.snapshot().generation, ReconciliationGrowthBudget.forStore(store), {})
        /** For a writer that already owns [generation]; reads no snapshot, so it is safe to create near a transaction. */
        internal fun forGeneration(store: DurableStore, generation: UUID) = LocalLibraryIdentities(store, generation, ReconciliationGrowthBudget.forStore(store), {})
        internal suspend fun forTesting(store: DurableStore, budget: ReconciliationGrowthBudget = ReconciliationGrowthBudget.forStore(store),
            checkpoint: (String) -> Unit = {}) = LocalLibraryIdentities(store, store.snapshot().generation, budget, checkpoint)
    }

    /** Retained identity only; absence of a live grant never deletes this binding or proves playable access. */
    suspend fun find(source: LocalLibrarySourceKey): LocalLibraryIdentityResult = guarded {
        if (!valid(source)) return@guarded LocalLibraryIdentityResult.Conflict
        val caller = currentCoroutineContext()
        caller.ensureActive()
        store.assetTransaction { meta ->
            if (meta.generation != generation.toString()) return@assetTransaction LocalLibraryIdentityResult.StoreChanged
            val identity = read(this, source)
            caller.ensureActive()
            identity?.let(LocalLibraryIdentityResult::Found) ?: LocalLibraryIdentityResult.Missing
        }
    }

    /** Only the current store-owned v2 evidence supplies the source key; no caller key can create a binding. */
    suspend fun bind(candidateGameId: UUID): LocalLibraryIdentityResult = guarded {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        val allowance = budget.capture(null, GameLibraryArrivals.ESTIMATED_BYTES)
        val id = UUID.randomUUID()
        val reader = CurrentReconciliationOutcomes(store, generation)
        store.assetTransaction { meta ->
            if (meta.generation != generation.toString()) return@assetTransaction LocalLibraryIdentityResult.StoreChanged
            val projection = reader.readProjectionInTransaction(this, meta, candidateGameId, caller)
            if (projection !is DescriptorProjectionReadResult.Ready) return@assetTransaction LocalLibraryIdentityResult.SourceRefused(
                (projection as DescriptorProjectionReadResult.Refused).reason)
            val source = projection.shape.key
            if (!valid(source)) return@assetTransaction LocalLibraryIdentityResult.Conflict
            read(this, source)?.let { caller.ensureActive(); return@assetTransaction LocalLibraryIdentityResult.Found(it) }
            if (!LocalLibraryBindingGuards.current(this)) return@assetTransaction LocalLibraryIdentityResult.ConstraintRefused
            if (!allowance.allowsGrowth()) return@assetTransaction LocalLibraryIdentityResult.CapacityRefused
            val identity = LocalLibraryIdentity(source, id, candidateGameId)
            usePrepared("INSERT INTO game_identity(gameId,kind,canonicalGameId,linkRevision,tombstoned) VALUES (?,'local_library',NULL,1,0)") {
                it.bindText(1, id.toString()); it.step()
            }
            wroteOne(this); GameLibraryArrivals.recordNew(this, id); checkpoint("game"); caller.ensureActive()
            usePrepared("INSERT INTO local_library_identity(androidProfile,providerAuthority,entryDocumentId,gameId,firstCandidateGameId,bindingRevision) VALUES (?,?,?,?,?,1)") {
                it.bindText(1, source.androidProfile); it.bindText(2, source.providerAuthority); it.bindText(3, source.documentId)
                it.bindText(4, id.toString()); it.bindText(5, candidateGameId.toString()); it.step()
            }
            wroteOne(this); checkpoint("binding"); caller.ensureActive()
            if (read(this, source) != identity) throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.ConstraintRefused)
            if (!LocalLibraryBindingGuards.current(this)) throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.ConstraintRefused)
            val final = reader.readProjectionInTransaction(this, meta, candidateGameId, caller)
            if (final !is DescriptorProjectionReadResult.Ready) throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.SourceRefused(
                (final as DescriptorProjectionReadResult.Refused).reason))
            if (final.outcome != projection.outcome || final.shape.key != source) throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.Conflict)
            if (!allowance.allowsGrowth()) throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.CapacityRefused)
            checkpoint("commit"); caller.ensureActive()
            LocalLibraryIdentityResult.Created(identity)
        }
    }

    /** New origins require the original private coverage owner, never a caller-created evidence snapshot. */
    suspend fun bind(discovery: SourceObservationDiscovery): LocalLibraryIdentityResult = guarded {
        val caller = currentCoroutineContext(); caller.ensureActive()
        val allowance = budget.capture(null, 3L * LocalLibraryBindingGuards.MAX_ORIGIN_BYTES +
            GameLibraryArrivals.ESTIMATED_BYTES)
        val ownership = SourceObservationOwnership.forStore(store)
        store.assetTransaction { meta ->
            val bound = bindInTransaction(this,meta,caller,discovery,ownership,allowance)
            if (bound.created) LocalLibraryIdentityResult.Created(bound.identity) else LocalLibraryIdentityResult.Found(bound.identity)
        }
    }

    /** Must be called in the enclosing writer; every refusal escapes it before finite result mapping. */
    internal suspend fun bindInTransaction(db: PooledConnection, meta: StoreMeta, caller: CoroutineContext,
        discovery: SourceObservationDiscovery, ownership: SourceObservationOwnership, allowance: ReconciliationGrowthAllowance,
        beforeBinding: suspend (SourceOwnershipEvidence,LocalLibraryIdentity?) -> Unit = { _, _ -> },
        nestedCheckpoint: suspend (String) -> Unit = {}): LocalSourceBinding {
        fun live() {
            caller.ensureActive()
            if (!discovery.retainsCompletion()) throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.ObservationRefused(
                SourceObservationOwnershipResult.SourceRefused(ActionDocumentDiscoveryResult.Closed)))
        }
        suspend fun cut(point: String) { checkpoint(point); nestedCheckpoint(point); live() }
        caller.ensureActive()
        if (meta.generation != generation.toString()) throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.StoreChanged)
        val current = ownership.readInTransaction(db,meta,caller,discovery)
        val evidence = (current as? SourceObservationOwnershipResult.Ready)?.value
            ?: throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.ObservationRefused(current))
        if (evidence.discovery.entries.any { it.observation.mimeType == DocumentsContract.Document.MIME_TYPE_DIR }) {
            throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.ObservationRefused(SourceObservationOwnershipResult.Ineligible))
        }
        val source = evidence.key
        val existing = read(db,source)
        beforeBinding(evidence,existing); live()
        if (existing != null) return LocalSourceBinding(existing,evidence,false)
        val epoch = requireNotNull(evidence.discovery.evidenceRevision)
        if (epoch > Long.MAX_VALUE - 3 || !allowance.allowsGrowth()) throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.CapacityRefused)
        if (!LocalLibraryBindingGuards.current(db)) throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.ConstraintRefused)
        val id = UUID.randomUUID()
        val origin = SourceBirthCodec.encode(SourceBirth(id,evidence))
            ?: throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.ObservationRefused(SourceObservationOwnershipResult.Ineligible))
        val digest = SourceBirthCodec.digest(origin)
        val identity = LocalLibraryIdentity(source,id,null)
        val before = totalChanges(db)
        if (before > Long.MAX_VALUE - 5) throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.CapacityRefused)
        cut("validated")
        db.usePrepared("INSERT INTO game_identity(gameId,kind,canonicalGameId,linkRevision,tombstoned) VALUES (?,'local_library',NULL,1,0)") {
            it.bindText(1,id.toString()); it.step()
        }
        wroteOne(db); GameLibraryArrivals.recordNew(db, id); cut("game")
        db.usePrepared("INSERT INTO local_library_source_identity(androidProfile,providerAuthority,entryDocumentId,gameId,origin,originDigest,bindingRevision) VALUES (?,?,?,?,?,?,1)") {
            it.bindText(1,source.androidProfile); it.bindText(2,source.providerAuthority); it.bindText(3,source.documentId)
            it.bindText(4,id.toString()); it.bindBlob(5,origin); it.bindText(6,digest); it.step()
        }
        wroteOne(db); cut("binding")
        val exact = db.usePrepared("SELECT 1 FROM local_library_source_identity WHERE gameId=? AND origin=? AND originDigest=?") {
            it.bindText(1,id.toString()); it.bindBlob(2,origin); it.bindText(3,digest); it.step()
        }
        if (!exact || read(db,source) != identity || !LocalLibraryBindingGuards.current(db) ||
            ProjectionEvidenceEpoch.current(db) != epoch + 2 || totalChanges(db) != before + 5) {
            throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.ConstraintRefused)
        }
        if (!currentStore(db)) throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.StoreChanged)
        if (!allowance.allowsGrowth()) throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.CapacityRefused)
        cut("commit")
        return LocalSourceBinding(identity,evidence,true)
    }

    /** Retained identity only. The enclosing writer must independently validate current source ownership. */
    internal suspend fun findInTransaction(db: PooledConnection, key: LocalLibrarySourceKey): LocalLibraryIdentity? {
        if (!valid(key)) throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.Conflict)
        if (!currentStore(db)) throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.StoreChanged)
        return read(db,key)
    }

    private suspend fun read(db: PooledConnection, key: LocalLibrarySourceKey): LocalLibraryIdentity? {
        val sourceBirth = readSourceBirth(db, key)
        val descriptorBirth = db.usePrepared("SELECT ${boundedText("gameId",36)},${boundedText("firstCandidateGameId",36)},bindingRevision,typeof(bindingRevision) FROM local_library_identity WHERE androidProfile=? AND providerAuthority=? AND entryDocumentId=?") {
            it.bindText(1, key.androidProfile); it.bindText(2, key.providerAuthority); it.bindText(3, key.documentId)
            if (!it.step()) return@usePrepared null
            if (it.isNull(0) || it.isNull(1) || it.getText(3) != "integer" || it.getLong(2) != 1L) throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.Conflict)
            LocalLibraryIdentity(key, uuid(it.getText(0)), uuid(it.getText(1)))
        }
        if (sourceBirth != null && descriptorBirth != null) throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.Conflict)
        val identity = sourceBirth ?: descriptorBirth ?: return null
        val other = if (sourceBirth == null) "local_library_source_identity" else "local_library_identity"
        if (db.usePrepared("SELECT 1 FROM $other WHERE gameId=?") {
            it.bindText(1,identity.gameId.toString()); it.step()
        }) throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.Conflict)
        val eligible = db.usePrepared("SELECT 1 FROM game_identity WHERE gameId=? AND kind='local_library' AND canonicalGameId IS NULL " +
            "AND typeof(linkRevision)='integer' AND linkRevision=1 AND typeof(tombstoned)='integer' AND tombstoned=0") {
            it.bindText(1, identity.gameId.toString()); it.step()
        }
        val historicalSource = sourceBirth != null || db.usePrepared("SELECT 1 FROM reconciliation_outcome o JOIN reconciliation_observed_scope s ON s.candidateGameId=o.candidateGameId " +
            "JOIN reconciliation_observed_root r ON r.candidateGameId=o.candidateGameId AND r.rootId=o.rootId " +
            "WHERE o.candidateGameId=? AND typeof(o.evidenceVersion)='integer' AND o.evidenceVersion=2 AND o.outcomeKind='Recorded' " +
            "AND s.entryDescriptorDocumentId=? AND r.androidProfile=? AND r.providerAuthority=?") {
            it.bindText(1, identity.firstCandidateGameId.toString()); it.bindText(2, key.documentId)
            it.bindText(3, key.androidProfile); it.bindText(4, key.providerAuthority); it.step()
        }
        if (!eligible || !historicalSource) throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.Conflict)
        return identity
    }

    private suspend fun readSourceBirth(db: PooledConnection, key: LocalLibrarySourceKey): LocalLibraryIdentity? = db.usePrepared(
        "SELECT ${boundedText("gameId",36)},CASE WHEN typeof(origin)='blob' AND length(origin)<=${LocalLibraryBindingGuards.MAX_ORIGIN_BYTES} THEN origin ELSE NULL END," +
            "${boundedText("originDigest",64)},bindingRevision,typeof(bindingRevision) FROM local_library_source_identity WHERE androidProfile=? AND providerAuthority=? AND entryDocumentId=?",
    ) {
        it.bindText(1, key.androidProfile); it.bindText(2, key.providerAuthority); it.bindText(3, key.documentId)
        if (!it.step()) return@usePrepared null
        if ((0..2).any(it::isNull) || it.getText(4) != "integer" || it.getLong(3) != 1L) throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.Conflict)
        val game = uuid(it.getText(0)); val origin = it.getBlob(1)
        if (SourceBirthCodec.digest(origin) != it.getText(2)) throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.Conflict)
        val birth = SourceBirthCodec.decode(origin) ?: throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.Conflict)
        if (birth.gameId != game || birth.evidence.key != key) throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.Conflict)
        LocalLibraryIdentity(key, game, null)
    }

    private suspend fun totalChanges(db: PooledConnection) = db.usePrepared("SELECT total_changes()") {
        check(it.step()); it.getLong(0).also { count -> if (count < 0) throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.CapacityRefused) }
    }
    private suspend fun currentStore(db: PooledConnection) = db.usePrepared("SELECT id,${boundedText("generation",36)} FROM store_meta ORDER BY id LIMIT 2") {
        it.step() && it.getLong(0) == 1L && !it.isNull(1) && it.getText(1) == generation.toString() && !it.step()
    }
    private fun boundedText(column: String, limit: Int) = "CASE WHEN typeof($column)='text' AND length(CAST($column AS BLOB))<=$limit THEN $column ELSE NULL END"

    private fun uuid(value: String): UUID = try { UUID.fromString(value).takeIf { it.toString() == value }
        ?: throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.Conflict) } catch (_: IllegalArgumentException) { throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.Conflict) }
    private fun valid(key: LocalLibrarySourceKey): Boolean = DescriptorClosurePlans.StringBudget().let {
        it.text(key.androidProfile, 256) && it.text(key.providerAuthority, 256) && it.text(key.documentId)
    }
    private suspend fun wroteOne(db: PooledConnection) {
        if (db.usePrepared("SELECT changes()") { check(it.step()); it.getLong(0) } != 1L) throw LocalLibraryIdentityRejected(LocalLibraryIdentityResult.ConstraintRefused)
    }
    private suspend fun guarded(operation: suspend () -> LocalLibraryIdentityResult): LocalLibraryIdentityResult = try { operation() }
        catch (refused: LocalLibraryIdentityRejected) { refused.result }
        catch (_: CancellationException) { LocalLibraryIdentityResult.Cancelled }
        catch (_: android.database.SQLException) { LocalLibraryIdentityResult.ConstraintRefused }
}
