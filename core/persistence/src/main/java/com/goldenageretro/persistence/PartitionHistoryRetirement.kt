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
import android.util.Log
import androidx.room.PooledConnection
import androidx.sqlite.SQLiteException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Retire superseded partition output in dependency order. The small build rows (including priorBuildId)
 * remain an action history. Only the current heads, an active build or Undo can expose output again.
 * Recheck all three on every writer acquisition. Pinned WAL readers retain their own complete snapshot.
 *
 * Deletes advance the normal publication clocks. Run only before a replacement publication, never on
 * an unchanged walk or after capturing the new clocks. On interruption the prior head stays intact and
 * the next scan can reconcile its clocks through the usual provider repair path.
 */
internal object PartitionHistoryRetirement {
    // Derived output only. ScanRetirement's separate 400-row bound for scan evidence stays unchanged.
    const val MAX_OUTPUT_ROWS = 1_600
    private const val BUDGET_MS = 1_500L

    private const val LIVE = """
        SELECT p.rowid, p.ownerGeneration FROM library_projection_head ph
        JOIN library_projection_build p ON p.buildId=ph.buildId
        JOIN library_browse_build b ON b.sourceBuildId=p.buildId AND b.ownerGeneration=p.ownerGeneration
        JOIN library_browse_head bh ON bh.browseId=b.browseId
        JOIN unified_library_head uh ON uh.scopeKind='unified_library'
        JOIN unified_library_build u ON u.indexId=uh.indexId AND u.sourceBrowseId=bh.browseId
        JOIN store_meta m ON m.id=1 AND m.generation=p.ownerGeneration AND m.epoch=u.sourceEpoch
        WHERE ph.sourceKind='local_library' AND bh.scopeKind='local_library'
        AND u.ownerGeneration=p.ownerGeneration AND b.sourceHeadRevision=ph.revision
        AND u.sourceBrowseHeadRevision=bh.revision
        AND p.phase='published' AND b.phase='published' AND u.phase='published'
        AND NOT EXISTS (SELECT 1 FROM library_projection_build WHERE activeSlot IS NOT NULL)
        AND NOT EXISTS (SELECT 1 FROM library_browse_build WHERE activeSlot IS NOT NULL)
        AND NOT EXISTS (SELECT 1 FROM unified_library_build WHERE activeSlot IS NOT NULL)
        AND EXISTS (SELECT 1 FROM scan_action WHERE actionId=? AND activeSlot=1 AND phase='running')
    """

    // Only direct partition publications have a ready action without legacy preparation or coverage.
    // A retained selection from another build pins the entire origin, including its source generation.
    // Keep projection first in the join so ORDER BY rowid LIMIT 1 can stop at the first eligible build.
    private const val OLDEST = """
        SELECT p.buildId FROM library_projection_build p
        CROSS JOIN scan_action a ON a.actionId=p.actionId
        WHERE p.rowid<? AND p.ownerGeneration=? AND p.projectionVersion=2 AND p.phase='published'
        AND a.phase='ready' AND a.activeSlot IS NULL
        AND EXISTS (SELECT 1 FROM library_projection_root WHERE buildId=p.buildId)
        AND NOT EXISTS (SELECT 1 FROM library_preparation WHERE actionId=p.actionId)
        AND NOT EXISTS (SELECT 1 FROM library_publication_basis WHERE buildId=p.buildId)
        AND NOT EXISTS (SELECT 1 FROM library_projection_head WHERE buildId=p.buildId)
        AND NOT EXISTS (SELECT 1 FROM library_projection_coverage WHERE buildId=p.buildId)
        AND NOT EXISTS (SELECT 1 FROM library_projection_selected_coverage WHERE buildId=p.buildId)
        AND NOT EXISTS (SELECT 1 FROM library_projection_entry_evidence WHERE buildId=p.buildId)
        AND NOT EXISTS (SELECT 1 FROM library_browse_build b
            JOIN library_browse_head h ON h.browseId=b.browseId WHERE b.sourceBuildId=p.buildId)
        AND NOT EXISTS (SELECT 1 FROM unified_library_head h
            JOIN unified_library_build u ON u.indexId=h.indexId
            JOIN library_browse_build b ON b.browseId=u.sourceBrowseId WHERE b.sourceBuildId=p.buildId)
        AND NOT EXISTS (SELECT 1 FROM library_clear c WHERE c.undone=0
            AND (c.projectionBuildId=p.buildId OR c.browseId IN
                (SELECT browseId FROM library_browse_build WHERE sourceBuildId=p.buildId))
            AND NOT EXISTS (SELECT 1 FROM scan_action WHERE rowid>c.actionWatermark))
        AND NOT EXISTS (SELECT 1 FROM library_projection_selection
            WHERE originBuildId=p.buildId AND buildId<>p.buildId)
        ORDER BY p.rowid LIMIT 1
    """

    private const val BROWSE = "SELECT browseId FROM library_browse_build WHERE sourceBuildId=?"
    private const val INDEXES = "SELECT indexId FROM unified_library_build WHERE sourceBrowseId IN ($BROWSE)"
    private val deletes = listOf(
        "unified_library_kind" to "indexId IN ($INDEXES)",
        "unified_library_entry" to "indexId IN ($INDEXES)",
        "library_browse_choice_count" to "browseId IN ($BROWSE)",
        "library_browse_entry" to "browseId IN ($BROWSE)",
        "library_projection_count" to "buildId=?",
        "library_projection_selection" to "buildId=?",
        "library_projection_entry" to "buildId=?",
        "library_projection_input" to "buildId=?",
        "library_projection_root" to "buildId=?",
    ).map { (table, condition) ->
        "DELETE FROM $table WHERE rowid IN (SELECT rowid FROM $table WHERE $condition LIMIT ?)"
    }

    /** At most [MAX_OUTPUT_ROWS] derived rows per ownership check and write transaction. */
    suspend fun step(db: PooledConnection, actionId: String): Int {
        val live = db.usePrepared(LIVE) { st ->
            st.bindText(1, actionId)
            if (st.step()) st.getLong(0) to st.getText(1) else null
        } ?: return 0
        val old = db.usePrepared(OLDEST) { st ->
            st.bindLong(1, live.first)
            st.bindText(2, live.second)
            if (st.step()) st.getText(0) else null
        } ?: return 0
        if (!GameProviderCommands.canonicalUuid(old)) return 0
        var removed = 0
        for (sql in deletes) {
            val remaining = MAX_OUTPUT_ROWS - removed
            if (remaining == 0) break
            db.usePrepared(sql) { st ->
                st.bindText(1, old)
                st.bindLong(2, remaining.toLong())
                st.step()
            }
            removed += db.usePrepared("SELECT changes()") { check(it.step()); it.getLong(0).toInt() }
        }
        return removed
    }

    suspend fun beforePublication(store: DurableStore, actionId: String, stopped: () -> Boolean) {
        val start = SystemClock.elapsedRealtime()
        var rows = 0L
        var longest = 0L
        try {
            while (!stopped() && SystemClock.elapsedRealtime() - start < BUDGET_MS) {
                currentCoroutineContext().ensureActive()
                val before = SystemClock.elapsedRealtime()
                val deleted = store.callerBoundTransaction {
                    if (stopped()) 0 else step(this, actionId)
                }
                longest = maxOf(longest, SystemClock.elapsedRealtime() - before)
                if (deleted == 0) break
                rows += deleted
            }
        } catch (_: SQLiteException) {
            // The failed maintenance step rolled back. Never relax foreign keys or fail a new scan for it.
            Log.w("GoldenageScan", "warp=history deferred=true")
        }
        if (rows > 0) {
            val elapsed = SystemClock.elapsedRealtime() - start
            Log.i("GoldenageScan", "warp=history rows=$rows elapsedMs=$elapsed maxStepMs=$longest")
        }
    }
}
