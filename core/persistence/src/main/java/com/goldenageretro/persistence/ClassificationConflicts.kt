/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class ConflictEvidenceSource { ExplicitMapping, ValidatedReader }
internal enum class ClassificationConflictReason { ManualValidated, ValidatedValidated }
internal data class ClassificationConflict(
    val conflictId: UUID, val candidateGameId: UUID, val outcomeRevision: Long, val outcomeFingerprint: String,
    val reason: ClassificationConflictReason, val mappingId: UUID?, val mappingScope: ClassificationMappingScope?, val mappingRevision: Long?,
    val firstSource: ConflictEvidenceSource, val firstVersion: String, val firstDigest: String, val firstPlatforms: List<String>,
    val secondSource: ConflictEvidenceSource, val secondVersion: String, val secondDigest: String, val secondPlatforms: List<String>,
)
internal sealed interface ClassificationConflictResult {
    data class Recorded(val value: ClassificationConflict) : ClassificationConflictResult
    data class AlreadyRecorded(val value: ClassificationConflict) : ClassificationConflictResult
    data class Conflict(val existing: ClassificationConflict?) : ClassificationConflictResult
    data object EvidenceIneligible : ClassificationConflictResult
    data object MappingChanged : ClassificationConflictResult
    data object CapacityRefused : ClassificationConflictResult
    data object ConstraintRefused : ClassificationConflictResult
    data object StoreChanged : ClassificationConflictResult
}
internal sealed interface CurrentClassificationConflictResult {
    data class Current(val value: ClassificationConflict) : CurrentClassificationConflictResult
    data object Missing : CurrentClassificationConflictResult
    data object EvidenceIneligible : CurrentClassificationConflictResult
    data object MappingChanged : CurrentClassificationConflictResult
    data object StoreChanged : CurrentClassificationConflictResult
}

/** Store-owned diagnostic history only; this lane cannot choose a platform or mutate a mapping. */
internal class ClassificationConflicts internal constructor(private val store: DurableStore, internal val ownerGeneration: UUID) {
    suspend fun record(value: ClassificationConflict): ClassificationConflictResult {
        val caller = currentCoroutineContext()
        return try { store.assetTransaction { meta ->
        caller.ensureActive()
        if (meta.generation != ownerGeneration.toString()) return@assetTransaction ClassificationConflictResult.StoreChanged
        if (!valid(value) || !currentOutcome(value, meta, caller)) return@assetTransaction ClassificationConflictResult.EvidenceIneligible
        if (!mappingCurrent(value)) return@assetTransaction ClassificationConflictResult.MappingChanged
        val existing = conflict(value.conflictId)
        if (existing != null) return@assetTransaction if (existing == value) ClassificationConflictResult.AlreadyRecorded(existing) else ClassificationConflictResult.Conflict(existing)
        val count = usePrepared("SELECT COUNT(*) FROM classification_conflict") { check(it.step()); it.getLong(0) }
        if (count >= MAX_CONFLICTS) return@assetTransaction ClassificationConflictResult.CapacityRefused
        usePrepared("INSERT INTO classification_conflict VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1)") {
            it.bindText(1, value.conflictId.toString()); it.bindText(2, value.candidateGameId.toString()); it.bindLong(3, value.outcomeRevision); it.bindText(4, value.outcomeFingerprint); it.bindText(5, value.reason.name)
            if (value.mappingId == null) it.bindNull(6) else it.bindText(6, value.mappingId.toString()); if (value.mappingScope == null) it.bindNull(7) else it.bindText(7, value.mappingScope.name); if (value.mappingRevision == null) it.bindNull(8) else it.bindLong(8, value.mappingRevision)
            it.bindText(9, value.firstSource.name); it.bindText(10, value.firstVersion); it.bindText(11, value.firstDigest); it.bindText(12, value.secondSource.name); it.bindText(13, value.secondVersion); it.bindText(14, value.secondDigest); it.step()
        }
        requireOneWrite()
        value.firstPlatforms.forEachIndexed { ordinal, platform -> insert(value.conflictId, "first", ordinal, platform) }
        value.secondPlatforms.forEachIndexed { ordinal, platform -> insert(value.conflictId, "second", ordinal, platform) }
        if (conflict(value.conflictId) != value || !exactCandidates(value))
            throw android.database.sqlite.SQLiteConstraintException("Classification conflict readback mismatch")
        if (!currentOutcome(value, meta, caller)) throw android.database.sqlite.SQLiteConstraintException("Outcome changed during classification write")
        caller.ensureActive()
        ClassificationConflictResult.Recorded(value)
    } } catch (_: android.database.SQLException) { ClassificationConflictResult.ConstraintRefused }
    }

    /** Reads an existing diagnostic only while the retained evidence remains current. */
    suspend fun current(conflictId: UUID): CurrentClassificationConflictResult {
        val caller = currentCoroutineContext()
        return store.assetTransaction { meta ->
        caller.ensureActive()
        if (meta.generation != ownerGeneration.toString()) return@assetTransaction CurrentClassificationConflictResult.StoreChanged
        val value = conflict(conflictId) ?: return@assetTransaction CurrentClassificationConflictResult.Missing
        if (!currentOutcome(value, meta, caller)) return@assetTransaction CurrentClassificationConflictResult.EvidenceIneligible
        if (!mappingCurrent(value)) return@assetTransaction CurrentClassificationConflictResult.MappingChanged
        CurrentClassificationConflictResult.Current(value)
        }
    }

    private suspend fun androidx.room.PooledConnection.insert(id: UUID, side: String, ordinal: Int, platform: String) {
        usePrepared("INSERT INTO classification_conflict_candidate VALUES (?, ?, ?, ?)") {
            it.bindText(1, id.toString()); it.bindText(2, side); it.bindLong(3, ordinal.toLong()); it.bindText(4, platform); it.step()
        }
        requireOneWrite()
    }

    private suspend fun androidx.room.PooledConnection.requireOneWrite() {
        if (usePrepared("SELECT changes()") { check(it.step()); it.getLong(0) } != 1L)
            throw android.database.sqlite.SQLiteConstraintException("Classification conflict write not acknowledged")
    }

    private suspend fun androidx.room.PooledConnection.exactCandidates(value: ClassificationConflict): Boolean =
        usePrepared("SELECT side, ordinal, platformId FROM classification_conflict_candidate WHERE conflictId=? ORDER BY side, ordinal") {
            it.bindText(1, value.conflictId.toString())
            var first = 0; var second = 0
            while (it.step()) {
                val side = it.getText(0)
                val index = if (side == "first") first else if (side == "second") second else return@usePrepared false
                val expected = if (side == "first") value.firstPlatforms else value.secondPlatforms
                if (index >= expected.size || it.getLong(1) != index.toLong() || it.getText(2) != expected[index])
                    return@usePrepared false
                if (side == "first") first++ else second++
            }
            first == value.firstPlatforms.size && second == value.secondPlatforms.size
        }
    private suspend fun androidx.room.PooledConnection.currentOutcome(value: ClassificationConflict, meta: StoreMeta, caller: CoroutineContext): Boolean {
        val observed = usePrepared("SELECT 1 FROM reconciliation_outcome WHERE candidateGameId=? AND typeof(evidenceVersion)='integer' AND evidenceVersion=2") {
            it.bindText(1, value.candidateGameId.toString()); it.step()
        }
        if (observed) {
            val result = CurrentReconciliationOutcomes(store, ownerGeneration).readInTransaction(this, meta, value.candidateGameId, caller)
                as? CurrentReconciliationOutcomeResult.Ready ?: return false
            return result.value.outcome.outcomeRevision == value.outcomeRevision && result.value.outcome.assemblyFingerprint == value.outcomeFingerprint
        }
        return usePrepared(
        "SELECT COUNT(*) FROM reconciliation_outcome o JOIN game_identity game ON game.gameId=o.candidateGameId JOIN scan_publication_receipt r ON r.rootId=o.rootId AND r.generationId=o.generationId AND r.rootAvailabilityRevision=o.rootAvailabilityRevision AND r.receiptRevision=o.receiptRevision JOIN library_root root ON root.rootId=o.rootId AND root.availability='available' AND root.availabilityRevision=o.rootAvailabilityRevision JOIN scan_generation g ON g.generationId=o.generationId AND g.state='complete_staged' WHERE ${ReconciliationProvenanceQueries.CURRENT_OUTCOME} AND o.candidateGameId=? AND o.outcomeRevision=? AND o.assemblyFingerprint=? AND o.outcomeKind IN ('Recorded','AlreadyRecorded') AND game.kind='local_unclassified' AND game.canonicalGameId IS NULL AND game.linkRevision=1 AND game.tombstoned=0 AND NOT EXISTS (SELECT 1 FROM scan_frontier f WHERE f.generationId=o.generationId AND f.state IN ('pending','leased')) AND EXISTS (SELECT 1 FROM scan_admission_checkpoint c WHERE c.rootId=o.rootId AND c.generationId=o.generationId AND c.phase='terminal' AND c.terminalReason='completed_frontier')",
    ) { it.bindText(1, value.candidateGameId.toString()); it.bindLong(2, value.outcomeRevision); it.bindText(3, value.outcomeFingerprint); check(it.step()); it.getLong(0) == 1L }
    }
    private suspend fun androidx.room.PooledConnection.mappingCurrent(value: ClassificationConflict): Boolean {
        if (value.mappingId == null) return value.mappingScope == null && value.mappingRevision == null
        return usePrepared("SELECT COUNT(*) FROM manual_mapping m JOIN manual_mapping_revision r ON r.mappingId=m.mappingId JOIN reconciliation_outcome o ON o.rootId=m.sourceRootId WHERE m.mappingId=? AND m.scopeKind=? AND r.mappingRevision=? AND r.mappingRevision=(SELECT MAX(last.mappingRevision) FROM manual_mapping_revision last WHERE last.mappingId=m.mappingId) AND r.cleared=0 AND o.candidateGameId=?") { it.bindText(1, value.mappingId.toString()); it.bindText(2, requireNotNull(value.mappingScope).name); it.bindLong(3, requireNotNull(value.mappingRevision)); it.bindText(4, value.candidateGameId.toString()); check(it.step()); it.getLong(0) == 1L }
    }
    private fun valid(value: ClassificationConflict): Boolean = value.recordable()
    private suspend fun androidx.room.PooledConnection.conflict(id: UUID): ClassificationConflict? {
        val head = usePrepared("SELECT candidateGameId, outcomeRevision, outcomeFingerprint, reason, mappingId, mappingScope, mappingRevision, firstSourceKind, firstSourceVersion, firstEvidenceDigest, secondSourceKind, secondSourceVersion, secondEvidenceDigest FROM classification_conflict WHERE conflictId=?") {
            it.bindText(1, id.toString()); if (!it.step()) null else listOf(it.getText(0), it.getLong(1).toString(), it.getText(2), it.getText(3), if (it.isNull(4)) null else it.getText(4), if (it.isNull(5)) null else it.getText(5), if (it.isNull(6)) null else it.getLong(6).toString(), it.getText(7), it.getText(8), it.getText(9), it.getText(10), it.getText(11), it.getText(12))
        } ?: return null
        val sides = usePrepared("SELECT side, platformId FROM classification_conflict_candidate WHERE conflictId=? ORDER BY side, ordinal") { it.bindText(1, id.toString()); buildList { while (it.step()) add(it.getText(0) to it.getText(1)) } }
        return runCatching { ClassificationConflict(id, UUID.fromString(requireNotNull(head[0])), requireNotNull(head[1]).toLong(), requireNotNull(head[2]), ClassificationConflictReason.valueOf(requireNotNull(head[3])), head[4]?.let(UUID::fromString), head[5]?.let(ClassificationMappingScope::valueOf), head[6]?.toLong(), ConflictEvidenceSource.valueOf(requireNotNull(head[7])), requireNotNull(head[8]), requireNotNull(head[9]), sides.filter { it.first == "first" }.map { it.second }, ConflictEvidenceSource.valueOf(requireNotNull(head[10])), requireNotNull(head[11]), requireNotNull(head[12]), sides.filter { it.first == "second" }.map { it.second }) }.getOrNull()
    }
    private companion object { const val MAX_CONFLICTS = 1024L }
}
