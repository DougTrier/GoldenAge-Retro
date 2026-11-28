/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import androidx.room.PooledConnection

/** The scan's current step, inferred from durable phases so it survives screen recreation. */
enum class ScanStep { Walking, CheckingDiscSets, ReadingHeaders, Preparing, Publishing, BuildingView }

/**
 * Truthful scan progress read from saved state (IMPLEMENTATION-BASELINE-31). [done] and [total] are set only for a step
 * whose total is known; the walk has none. [lastFolder] is a folder display name, never a path.
 */
data class ScanProgress(
    val step: ScanStep,
    val filesChecked: Long,
    val foldersChecked: Long,
    val foldersQueued: Long,
    val done: Long?,
    val total: Long?,
    val lastFolder: String?,
    /**
     * Whole-scan time left from this device's measured full-scan rates, only during a first or Start fresh scan
     * (IMPLEMENTATION-BASELINE-36); null otherwise. An estimate, never exact.
     */
    val leftMillis: Long? = null,
)

/** Read-only view of the active scan's durable progress; one small bounded read per call. */
class ScanProgressReader private constructor(private val store: DurableStore) {
    /** The active scan's progress, or null when no scan action is active. */
    suspend fun read(): ScanProgress? = store.assetTransaction { read(this) }

    /** Files the most recent scan saw, for its closing message; null when no scan has run (baseline 33). */
    suspend fun lastScanFiles(): Long? = store.assetTransaction { lastScanFiles(this) }

    companion object {
        private const val STORE_NAME = "goldenage-retro.db"
        private const val DIRECTORY = "vnd.android.document/directory"

        /** Opens the reader on the same app-private store as scanning. */
        fun open(context: Context): ScanProgressReader = ScanProgressReader(DurableStore.open(context.applicationContext, STORE_NAME))
        internal fun forTesting(store: DurableStore) = ScanProgressReader(store)

        private suspend fun <T> PooledConnection.one(sql: String, vararg args: String, row: (androidx.sqlite.SQLiteStatement) -> T): T? =
            usePrepared(sql) { statement ->
                args.forEachIndexed { index, value -> statement.bindText(index + 1, value) }
                if (statement.step()) row(statement) else null
            }

        /** Publication passes in order; progress through them is shown as a percentage (baseline 33). */
        private val PUBLICATION_PHASES = listOf("roots", "inputs", "entries", "coverage", "suppress", "retained", "select_seed",
            "select_expand", "select_graph", "select_validate", "counts", "ready")

        internal suspend fun lastScanFiles(db: PooledConnection): Long? {
            val action = db.one("SELECT actionId FROM scan_action ORDER BY rowid DESC LIMIT 1") { it.getText(0) } ?: return null
            return db.one("SELECT count(*) FROM scan_observation WHERE generationId IN (SELECT requestedGenerationId FROM scan_action_root " +
                "WHERE actionId=? AND requestedGenerationId IS NOT NULL) AND (mimeType IS NULL OR mimeType<>'$DIRECTORY')", action) { it.getLong(0) }
        }

        /** Whole percent through publication: each pass counts equally; within a pass, its own count over its own total. */
        private fun publishedPercent(phase: String, processed: Long, inputs: Long, entries: Long, observations: Long): Long {
            val index = PUBLICATION_PHASES.indexOf(phase).takeIf { it >= 0 } ?: return 0
            fun part(done: Long, of: Long) = if (of <= 0) 0.0 else (done.toDouble() / of).coerceIn(0.0, 1.0)
            val within = when (phase) {
                "inputs" -> part(inputs, observations)
                "entries" -> part(processed, inputs)
                "coverage", "suppress", "select_seed", "select_graph", "select_validate", "counts" -> part(processed, entries)
                else -> 0.0
            }
            return ((index + within) * 100 / PUBLICATION_PHASES.size).toLong().coerceIn(0, 99)
        }

        internal suspend fun read(db: PooledConnection): ScanProgress? {
            val step = readStep(db) ?: return null
            val action = db.one("SELECT actionId FROM scan_action WHERE activeSlot=1") { it.getText(0) } ?: return step
            return step.copy(leftMillis = wholeScanLeft(db, action, step))
        }

        private val STAGE_OF = mapOf(ScanStep.Walking to "walk", ScanStep.CheckingDiscSets to "descriptors",
            ScanStep.ReadingHeaders to "evidence", ScanStep.Preparing to "preparation", ScanStep.Publishing to "publication",
            ScanStep.BuildingView to "publication")

        /** Remaining stage times from measured rates; null unless this is a first or fresh scan with recorded rates. */
        private suspend fun wholeScanLeft(db: PooledConnection, action: String, p: ScanProgress): Long? {
            val published = db.one("SELECT 1 FROM library_projection_head WHERE sourceKind='local_library'") { true } ?: false
            if (published && !PreparationCarry.fresh(db, action)) return null
            val (recordedItems, rates) = ScanRates.read(db) ?: return null
            val found = p.filesChecked + p.foldersChecked
            val items = if (p.step == ScanStep.Walking) {
                val finished = (p.foldersChecked - p.foldersQueued).coerceAtLeast(1)
                maxOf(found + p.foldersQueued * found / finished, recordedItems).toDouble()
            } else found.toDouble()
            val current = STAGE_OF.getValue(p.step)
            val remainingHere = when (p.step) {
                ScanStep.Walking -> (items - found).coerceAtLeast(0.0)
                ScanStep.Preparing -> (items - (p.done ?: 0)).coerceAtLeast(0.0)
                ScanStep.Publishing -> items * (100 - (p.done ?: 0)).coerceIn(0, 100) / 100.0
                ScanStep.BuildingView -> 0.0
                else -> items
            }
            val later = ScanRates.STAGES.drop(ScanRates.STAGES.indexOf(current) + 1)
            val millis = remainingHere * rates.getValue(current) + later.sumOf { items * rates.getValue(it) }
            return millis.toLong().coerceAtLeast(0)
        }

        private suspend fun readStep(db: PooledConnection): ScanProgress? {
            val action = db.one("SELECT actionId FROM scan_action WHERE activeSlot=1") { it.getText(0) } ?: return null
            val generations = "SELECT requestedGenerationId FROM scan_action_root WHERE actionId=? AND requestedGenerationId IS NOT NULL"
            val files = db.one("SELECT count(*) FROM scan_observation WHERE generationId IN ($generations) AND (mimeType IS NULL OR mimeType<>'$DIRECTORY')", action) { it.getLong(0) } ?: 0
            val folders = db.one("SELECT count(*) FROM scan_observation WHERE generationId IN ($generations) AND mimeType='$DIRECTORY'", action) { it.getLong(0) } ?: 0
            val queued = db.one("SELECT count(*) FROM scan_frontier WHERE generationId IN ($generations) AND state='pending'", action) { it.getLong(0) } ?: 0
            val lastFolder = db.one("SELECT displayName FROM scan_observation WHERE generationId IN ($generations) AND mimeType='$DIRECTORY' ORDER BY rowid DESC LIMIT 1", action) {
                if (it.isNull(0)) null else it.getText(0).take(120)
            }
            fun progress(step: ScanStep, done: Long? = null, total: Long? = null) =
                ScanProgress(step, files, folders, queued, done, total?.takeIf { it > 0 }, lastFolder)

            // Latest first: a later durable step means the earlier ones are finished.
            val projection = db.one("SELECT buildId, phase, processedCount, inputCount, entryCount FROM library_projection_build WHERE actionId=? ORDER BY rowid DESC LIMIT 1", action) {
                listOf(it.getText(0), it.getText(1), it.getLong(2).toString(), it.getLong(3).toString(), it.getLong(4).toString())
            }
            if (projection != null) {
                val (buildId, phase, processed, inputs, entries) = projection
                if (phase != "published") {
                    val observations = db.one("SELECT observationCount FROM library_preparation WHERE actionId=?", action) { it.getLong(0) } ?: 0
                    return progress(ScanStep.Publishing, publishedPercent(phase, processed.toLong(), inputs.toLong(), entries.toLong(), observations), 100)
                }
                val browse = db.one("SELECT phase, scannedCount FROM library_browse_build WHERE sourceBuildId=? ORDER BY rowid DESC LIMIT 1", buildId) {
                    it.getText(0) to it.getLong(1)
                }
                return progress(ScanStep.BuildingView, browse?.second ?: 0, entries.toLong())
            }
            val preparation = db.one("SELECT phase, observationCount FROM library_preparation WHERE actionId=?", action) { it.getText(0) to it.getLong(1) }
            if (preparation != null) {
                return if (preparation.first == "complete") progress(ScanStep.Publishing, 0, 100)
                    else progress(ScanStep.Preparing, preparation.second, files + folders)
            }
            val descriptorRoots = db.one("SELECT count(*), sum(phase='exhausted') FROM descriptor_batch_root WHERE actionId=?", action) {
                it.getLong(0) to (if (it.isNull(1)) 0L else it.getLong(1))
            } ?: (0L to 0L)
            if (descriptorRoots.first > 0) {
                return if (descriptorRoots.second < descriptorRoots.first) progress(ScanStep.CheckingDiscSets) else progress(ScanStep.ReadingHeaders)
            }
            return progress(ScanStep.Walking)
        }
    }
}
