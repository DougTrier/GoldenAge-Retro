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
import com.goldenageretro.persistence.RootScopeRelationQueries.canonical
import com.goldenageretro.persistence.RootScopeRelationQueries.root

internal enum class RootScopeRelation { Equal, FirstContainsSecond, SecondContainsFirst, Disjoint, Unknown }
internal enum class RootScopeProofKind { ProviderValidated, CrossNamespace, Unsupported, Failed, TimedOut, Inconsistent, Capacity }
internal data class RootScopeProof(val firstRootId: String, val secondRootId: String,
    val relation: RootScopeRelation, val proofKind: RootScopeProofKind, val proofRevision: Long)
internal data class RootScopeObservation(val rootId: String, val revision: Long, val descriptor: RootScopeDescriptor)
internal sealed interface RootScopeRelationResult {
    data class Recorded(val proof: RootScopeProof) : RootScopeRelationResult
    data class AlreadyRecorded(val proof: RootScopeProof) : RootScopeRelationResult
    data class ProofChanged(val proof: RootScopeProof?) : RootScopeRelationResult
    data object ConstraintRefused : RootScopeRelationResult
    data object RootsIneligible : RootScopeRelationResult
    data object CapacityRefused : RootScopeRelationResult
    data object StoreChanged : RootScopeRelationResult
}

/** Store-owned relation provenance; it has no provider adapter and no content mutation authority. */
internal class RootScopeRelations internal constructor(private val store: DurableStore, internal val ownerGeneration: java.util.UUID) {
    suspend fun observe(firstRootId: String, secondRootId: String): Pair<RootScopeObservation, RootScopeObservation>? = store.assetTransaction { meta ->
        if (!owns(meta)) null else RootScopeRelationTransactions.observe(this, firstRootId, secondRootId)
    }
    suspend fun proof(firstRootId: String, secondRootId: String): RootScopeProof? = store.assetTransaction { meta ->
        if (owns(meta)) RootScopeRelationTransactions.proof(this, firstRootId, secondRootId) else null
    }
    suspend fun record(firstRootId: String, secondRootId: String, relation: RootScopeRelation,
        proofKind: RootScopeProofKind, expectedProofRevision: Long?): RootScopeRelationResult = try { store.assetTransaction { meta ->
        if (owns(meta)) RootScopeRelationTransactions.record(this, firstRootId, secondRootId, relation, proofKind, expectedProofRevision)
        else RootScopeRelationResult.StoreChanged
    } } catch (_: android.database.SQLException) { RootScopeRelationResult.ConstraintRefused }
    suspend fun recordObserved(observed: Pair<RootScopeObservation, RootScopeObservation>, relation: RootScopeRelation,
        proofKind: RootScopeProofKind, expectedProofRevision: Long?): RootScopeRelationResult = try { store.assetTransaction { meta ->
        if (!owns(meta)) return@assetTransaction RootScopeRelationResult.StoreChanged
        val current = RootScopeRelationTransactions.observe(this, observed.first.rootId, observed.second.rootId)
        if (current != observed) return@assetTransaction RootScopeRelationResult.RootsIneligible
        RootScopeRelationTransactions.record(this, observed.first.rootId, observed.second.rootId, relation, proofKind, expectedProofRevision)
    } } catch (_: android.database.SQLException) { RootScopeRelationResult.ConstraintRefused }
    private fun owns(meta: StoreMeta) = meta.generation == ownerGeneration.toString()
}

internal object RootScopeRelationTransactions {
    private const val MAX_RELATIONS = 1024
    suspend fun proof(db: PooledConnection, first: String, second: String): RootScopeProof? {
        val pair = canonical(first,second) ?: return null
        return try { RootScopeRelationQueries.stored(db,pair.first,pair.second)?.proof }
            catch (_: RootScopeValueRejected) { null }
    }
    /** Invalid or stale history is never current evidence; the reader does not repair or replace it. */
    suspend fun currentProof(db: PooledConnection, first: String, second: String): RootScopeCurrentProof? {
        val pair = canonical(first,second) ?: return null
        val stored = try { RootScopeRelationQueries.stored(db,pair.first,pair.second) }
            catch (_: RootScopeValueRejected) { null } ?: return null
        val a = root(db,pair.first) ?: return null
        val b = root(db,pair.second) ?: return null
        if (stored.first != a || stored.second != b) return null
        return RootScopeCurrentProof(stored.proof,a.revision,b.revision)
    }

    suspend fun observe(db: PooledConnection, first: String, second: String): Pair<RootScopeObservation, RootScopeObservation>? {
        val pair = canonical(first, second) ?: return null
        val a = root(db, pair.first) ?: return null
        val b = root(db, pair.second) ?: return null
        return RootScopeObservation(pair.first, a.revision, RootScopeDescriptor(a.profile, a.authority, a.tree)) to
            RootScopeObservation(pair.second, b.revision, RootScopeDescriptor(b.profile, b.authority, b.tree))
    }
    suspend fun record(db: PooledConnection, first: String, second: String, relation: RootScopeRelation,
        kind: RootScopeProofKind, expected: Long?): RootScopeRelationResult {
        val pair = canonical(first, second) ?: return RootScopeRelationResult.RootsIneligible
        val firstRoot = root(db, pair.first) ?: return RootScopeRelationResult.RootsIneligible
        val secondRoot = root(db, pair.second) ?: return RootScopeRelationResult.RootsIneligible
        val canonicalRelation = if (first <= second) relation else reverse(relation)
        val stored = try { RootScopeRelationQueries.stored(db,pair.first,pair.second) }
            catch (_: RootScopeValueRejected) { return RootScopeRelationResult.ConstraintRefused }
        val current = stored?.proof
        if (current?.relation == canonicalRelation && current.proofKind == kind && stored.first == firstRoot && stored.second == secondRoot) {
            return RootScopeRelationResult.AlreadyRecorded(current)
        }
        if (current?.proofRevision != expected) return RootScopeRelationResult.ProofChanged(current)
        if (current == null) {
            val count = db.usePrepared("SELECT COUNT(*) FROM (SELECT 1 FROM root_scope_relation LIMIT ${MAX_RELATIONS + 1})") { check(it.step()); it.getLong(0) }
            if (count >= MAX_RELATIONS) return RootScopeRelationResult.CapacityRefused
        }
        if (current?.proofRevision == Long.MAX_VALUE) return RootScopeRelationResult.CapacityRefused
        val next = RootScopeProof(pair.first, pair.second, canonicalRelation, kind, (current?.proofRevision ?: 0) + 1)
        if (current == null) db.usePrepared("INSERT INTO root_scope_relation VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)") {
            bindRow(it, next, firstRoot, secondRoot); it.step()
        } else db.usePrepared("UPDATE root_scope_relation SET firstAvailabilityRevision = ?, secondAvailabilityRevision = ?, firstAndroidProfile = ?, secondAndroidProfile = ?, firstProviderAuthority = ?, secondProviderAuthority = ?, firstTreeDocumentId = ?, secondTreeDocumentId = ?, relation = ?, proofKind = ?, proofRevision = ? WHERE firstRootId = ? AND secondRootId = ? AND proofRevision = ?") {
            bindUpdate(it, next, firstRoot, secondRoot); it.bindText(12, pair.first); it.bindText(13, pair.second); it.bindLong(14, current.proofRevision); it.step()
        }
        val changed = db.usePrepared("SELECT changes()") { check(it.step()); it.getLong(0) }
        val exact = changed == 1L && try {
            RootScopeRelationQueries.stored(db,pair.first,pair.second) == RootScopeStoredProof(next,firstRoot,secondRoot) &&
                root(db, pair.first) == firstRoot && root(db, pair.second) == secondRoot
        } catch (_: RootScopeValueRejected) { false }
        if (!exact) throw android.database.sqlite.SQLiteConstraintException("Root proof write did not retain its exact scope")
        return RootScopeRelationResult.Recorded(next)
    }
    private fun reverse(relation: RootScopeRelation) = when (relation) { RootScopeRelation.FirstContainsSecond -> RootScopeRelation.SecondContainsFirst; RootScopeRelation.SecondContainsFirst -> RootScopeRelation.FirstContainsSecond; else -> relation }
    private fun bindNullable(s: androidx.sqlite.SQLiteStatement, index: Int, value: String?) { if (value == null) s.bindNull(index) else s.bindText(index, value) }
    private fun bindRow(s: androidx.sqlite.SQLiteStatement, p: RootScopeProof, a: RootScopeRootSnapshot, b: RootScopeRootSnapshot) { s.bindText(1,p.firstRootId); s.bindText(2,p.secondRootId); bindUpdate(s,p,a,b,3) }
    private fun bindUpdate(s: androidx.sqlite.SQLiteStatement, p: RootScopeProof, a: RootScopeRootSnapshot, b: RootScopeRootSnapshot, offset: Int = 1) { s.bindLong(offset,a.revision); s.bindLong(offset+1,b.revision); bindNullable(s,offset+2,a.profile); bindNullable(s,offset+3,b.profile); bindNullable(s,offset+4,a.authority); bindNullable(s,offset+5,b.authority); bindNullable(s,offset+6,a.tree); bindNullable(s,offset+7,b.tree); s.bindText(offset+8,p.relation.name); s.bindText(offset+9,p.proofKind.name); s.bindLong(offset+10,p.proofRevision) }
}
