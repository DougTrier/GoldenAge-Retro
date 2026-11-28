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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

/**
 * Retires finished scans nothing uses any more, so the database grows with the library, not with the number of scans
 * (INV-198; IMPLEMENTATION-BASELINE-76). A retired scan keeps its small parent row, so every link into it stays valid;
 * its file rows, walk and descriptor reads are deleted. Only derived scan data goes: games, choices, grants and the
 * published library are never touched (INV-198).
 *
 * Each [step] is one write transaction of at most [MAX_ROWS] rows. The check that a scan is unused and the `retiring`
 * mark that makes every reader refuse it are one transaction, and each later step checks again (INV-284). A `retiring`
 * scan is always finished before another is started, so an interrupted retirement resumes (INV-285).
 *
 * The descriptor batches of a [SUPERSEDED] scan action are retired the same way (IMP-06.24; IMPLEMENTATION-BASELINE-501),
 * after every scan already unused: nothing reads them again, and while they exist they keep their scans in use.
 */
internal object ScanRetirement {
    const val MAX_ROWS = 400
    const val BUDGET_MS = 30_000L
    const val RETIRING = "retiring"
    const val RETIRED = "retired"

    /** Every table whose rows point at a scan; a scan any of them names is in use. */
    val USERS = listOf(
        "scan_publication_receipt" to "generationId", "scan_admission_checkpoint" to "generationId",
        "descriptor_batch_root" to "generationId", "library_preparation" to "currentGenerationId",
        "library_preparation_item" to "generationId", "library_projection_root" to "generationId",
        "library_projection_input" to "generationId", "library_projection_entry" to "generationId",
        "library_browse_entry" to "sourceGenerationId", "root_reconciliation_provenance" to "generationId",
        "descriptor_reconciliation_provenance" to "generationId", "reconciliation_outcome" to "generationId",
        "reconciliation_observed_root" to "generationId",
        // The unified Library index names a scan's file rows (ON DELETE RESTRICT); missed from 2026-10-05 (INV-415).
        "unified_library_entry" to "sourceGenerationId",
    )

    /** True when nothing uses scan `g`: no table above names it and no unfinished scan action asks for it. */
    val UNUSED: String = USERS.joinToString(" AND ") { (table, column) ->
        "NOT EXISTS (SELECT 1 FROM $table u WHERE u.$column = g.generationId)"
    } + " AND NOT EXISTS (SELECT 1 FROM scan_action_root a WHERE a.requestedGenerationId = g.generationId AND a.phase <> 'completed')"

    private const val NEXT_RETIRING = "SELECT generationId FROM scan_generation WHERE state = '$RETIRING' ORDER BY rowid LIMIT 1"

    /**
     * True when scan action `a` is finished and superseded: stopped, which is final, with a newer action after it. Every
     * reader of a descriptor batch first requires its action to be the running one (`DescriptorBatchTransactions.fence`,
     * the active slot), so no later scan reads such an action's batches (IMPLEMENTATION-BASELINE-501).
     */
    const val SUPERSEDED: String = "a.phase = 'stopped' AND a.activeSlot IS NULL AND EXISTS (SELECT 1 FROM scan_action n WHERE n.rowid > a.rowid)"

    private const val NEXT_SUPERSEDED_BATCH = "SELECT a.actionId FROM scan_action a WHERE $SUPERSEDED " +
        "AND EXISTS (SELECT 1 FROM descriptor_batch_root b WHERE b.actionId = a.actionId) ORDER BY a.rowid LIMIT 1"

    /** Items before the batch row each names; every statement re-checks [SUPERSEDED] as it deletes (INV-284). */
    private val BATCH_DELETES = listOf(
        "DELETE FROM descriptor_batch_item WHERE rowid IN (SELECT i.rowid FROM descriptor_batch_item i " +
            "JOIN scan_action a ON a.actionId = i.actionId WHERE i.actionId = ? AND $SUPERSEDED LIMIT ?)",
        "DELETE FROM descriptor_batch_root WHERE rowid IN (SELECT b.rowid FROM descriptor_batch_root b " +
            "JOIN scan_action a ON a.actionId = b.actionId WHERE b.actionId = ? AND $SUPERSEDED " +
            "AND NOT EXISTS (SELECT 1 FROM descriptor_batch_item i WHERE i.actionId = b.actionId AND i.rootId = b.rootId) LIMIT ?)",
    )

    sealed interface Step {
        /** Rows of [generationId] were deleted; more may remain. */
        data class Deleted(val generationId: String, val rows: Long) : Step
        /** [generationId] has nothing left and is marked retired. */
        data class Retired(val generationId: String) : Step
        /** A scan being retired gained a user; nothing was deleted and retirement stops (INV-284). */
        data class Held(val generationId: String) : Step
        /** Descriptor batch rows of [actionId], a [SUPERSEDED] action, were deleted; more may remain. */
        data class BatchesDeleted(val actionId: String, val rows: Long) : Step
        /** Nothing to retire. */
        data object Idle : Step
    }

    /** One bounded step, run inside a write transaction. */
    suspend fun step(db: PooledConnection): Step {
        val retiring = db.usePrepared(NEXT_RETIRING) { if (it.step()) it.getText(0) else null }
        val id = retiring ?: run {
            val candidate = db.usePrepared("SELECT g.generationId FROM scan_generation g WHERE g.state = 'complete_staged' AND $UNUSED ORDER BY g.rowid LIMIT 1") {
                if (it.step()) it.getText(0) else null
            } ?: return batches(db)
            // Checked and marked in this one transaction: from here every reader, which asks for a finished scan, refuses it.
            db.usePrepared("UPDATE scan_generation SET state = '$RETIRING' WHERE generationId = ? AND state = 'complete_staged'") {
                it.bindText(1, candidate); it.step()
            }
            candidate
        }
        if (!unused(db, id)) return Step.Held(id)
        var deleted = 0L
        for (table in listOf("scan_descriptor_observation", "scan_observation", "scan_frontier")) {
            val left = MAX_ROWS - deleted
            if (left <= 0) break
            db.usePrepared("DELETE FROM $table WHERE rowid IN (SELECT rowid FROM $table WHERE generationId = ? LIMIT ?)") {
                it.bindText(1, id); it.bindLong(2, left); it.step()
            }
            deleted += db.usePrepared("SELECT changes()") { check(it.step()); it.getLong(0) }
        }
        if (deleted > 0) return Step.Deleted(id, deleted)
        db.usePrepared("UPDATE scan_generation SET state = '$RETIRED' WHERE generationId = ? AND state = '$RETIRING'") {
            it.bindText(1, id); it.step()
        }
        return Step.Retired(id)
    }

    private suspend fun unused(db: PooledConnection, id: String): Boolean =
        db.usePrepared("SELECT 1 FROM scan_generation g WHERE g.generationId = ? AND $UNUSED") { it.bindText(1, id); it.step() }

    /**
     * At most [MAX_ROWS] descriptor batch rows of the oldest [SUPERSEDED] action that still has any, so its batches are
     * gone before another action's are started; [Step.Idle] when none is left.
     */
    private suspend fun batches(db: PooledConnection): Step {
        val action = db.usePrepared(NEXT_SUPERSEDED_BATCH) { if (it.step()) it.getText(0) else null } ?: return Step.Idle
        var deleted = 0L
        for (statement in BATCH_DELETES) {
            val left = MAX_ROWS - deleted
            if (left <= 0) break
            db.usePrepared(statement) { it.bindText(1, action); it.bindLong(2, left); it.step() }
            deleted += db.usePrepared("SELECT changes()") { check(it.step()); it.getLong(0) }
        }
        // The pick and the deletes read the same rule in one transaction: a superseded action with a batch loses a row.
        check(deleted > 0) { "superseded action $action kept its descriptor batches" }
        return Step.BatchesDeleted(action, deleted)
    }

    /** What one run did: scans finished, rows deleted, and whether it stopped on a held scan. */
    data class Run(val retired: Int, val rows: Long, val held: String?, val idle: Boolean)

    /**
     * Steps until nothing is left, [stop] is true, a scan is held, or [budgetMs] has passed; each step its own transaction
     * through the store's writer, which is free between steps (INV-285).
     */
    suspend fun run(store: DurableStore, budgetMs: Long = BUDGET_MS, clock: () -> Long = android.os.SystemClock::elapsedRealtime,
        stop: () -> Boolean = { false }): Run {
        val started = clock()
        var retired = 0
        var rows = 0L
        while (!stop() && currentCoroutineContext().isActive && clock() - started < budgetMs) {
            when (val step = store.assetTransaction { step(this) }) {
                is Step.Deleted -> rows += step.rows
                is Step.BatchesDeleted -> rows += step.rows
                is Step.Retired -> retired++
                is Step.Held -> return Run(retired, rows, step.generationId, idle = false)
                Step.Idle -> return Run(retired, rows, null, idle = true)
            }
        }
        return Run(retired, rows, null, idle = false)
    }
}
