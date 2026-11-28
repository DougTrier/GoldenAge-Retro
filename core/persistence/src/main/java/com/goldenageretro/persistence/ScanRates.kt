/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.Entity
import androidx.room.PooledConnection
import androidx.room.PrimaryKey

/**
 * This device's own measured scan rate for one stage of a full scan (IMPLEMENTATION-BASELINE-36): wall time and the
 * number of listed files and folders. Only a first or Start fresh scan records, because only those take the full
 * path for every file; a rescan's speed depends on what it can reuse.
 */
@Entity(tableName = "scan_rate")
internal data class ScanRateRow(@PrimaryKey val stage: String, val items: Long, val millis: Long, val recordedRevision: Long)

internal object ScanRates {
    const val CREATE = "CREATE TABLE scan_rate (stage TEXT NOT NULL, items INTEGER NOT NULL, millis INTEGER NOT NULL, " +
        "recordedRevision INTEGER NOT NULL, PRIMARY KEY(stage))"
    /** Stage order; each later stage's remaining time is its whole measured time per item. */
    val STAGES = listOf("walk", "descriptors", "evidence", "preparation", "publication")

    /** Listed files and folders of an action's generations: the unit every rate is measured in. */
    suspend fun items(db: PooledConnection, actionId: String): Long = db.usePrepared(
        "SELECT count(*) FROM scan_observation WHERE generationId IN (SELECT requestedGenerationId FROM scan_action_root " +
            "WHERE actionId=? AND requestedGenerationId IS NOT NULL)") { it.bindText(1, actionId); it.step(); it.getLong(0) }

    /** Replaces the recorded rates with one full scan's stage times; incomplete measurements record nothing. */
    suspend fun record(db: PooledConnection, actionId: String, millis: Map<String, Long>): Boolean {
        val items = items(db, actionId)
        if (items <= 0 || STAGES.any { (millis[it] ?: -1) < 0 }) return false
        val revision = db.usePrepared("SELECT coalesce(max(recordedRevision), 0) + 1 FROM scan_rate") { it.step(); it.getLong(0) }
        db.usePrepared("DELETE FROM scan_rate") { it.step() }
        for (stage in STAGES) db.usePrepared("INSERT INTO scan_rate(stage, items, millis, recordedRevision) VALUES (?,?,?,?)") {
            it.bindText(1, stage); it.bindLong(2, items); it.bindLong(3, millis.getValue(stage)); it.bindLong(4, revision); it.step()
        }
        return true
    }

    /** Milliseconds per listed item for every stage, or null when no complete measurement exists. */
    suspend fun read(db: PooledConnection): Pair<Long, Map<String, Double>>? {
        val rows = db.usePrepared("SELECT stage, items, millis FROM scan_rate") {
            buildList { while (it.step()) add(Triple(it.getText(0), it.getLong(1), it.getLong(2))) }
        }
        if (rows.map { it.first }.toSet() != STAGES.toSet() || rows.any { it.second <= 0 || it.third < 0 }) return null
        return rows.first().second to rows.associate { it.first to it.third.toDouble() / it.second }
    }
}
