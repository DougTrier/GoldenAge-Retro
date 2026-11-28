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
import java.util.UUID

/** Shared saved-action validation and updates inside the existing store writer transaction. */
internal object ScanActionTransactions {
    suspend fun PooledConnection.update(snapshot: ScanActionSnapshot, active: Boolean) = usePrepared(
        "UPDATE scan_action SET phase=?,afterRootId=?,actionRevision=?,activeSlot=? WHERE actionId=?",
    ) {
        it.bindText(1, snapshot.phase)
        if (snapshot.afterRootId == null) it.bindNull(2) else it.bindText(2, snapshot.afterRootId)
        it.bindLong(3, snapshot.revision)
        if (active) it.bindLong(4, 1) else it.bindNull(4)
        it.bindText(5, snapshot.actionId.toString()); it.step()
    }

    suspend fun PooledConnection.row(actionId: UUID): ScanActionStateRow? = usePrepared(
        "SELECT registryRevision,phase,afterRootId,CASE WHEN typeof(registryRevision)='integer' AND typeof(actionRevision)='integer' AND (activeSlot IS NULL OR typeof(activeSlot)='integer') THEN actionRevision ELSE 0 END,activeSlot FROM scan_action WHERE actionId=?",
    ) {
        it.bindText(1, actionId.toString())
        if (!it.step()) null else ScanActionStateRow(actionId, it.getLong(0), it.getText(1), if (it.isNull(2)) null else it.getText(2),
            it.getLong(3), if (it.isNull(4)) null else it.getLong(4))
    }

}

internal data class ScanActionStateRow(val id: UUID, val epoch: Long, val phase: String, val cursor: String?, val revision: Long, val activeSlot: Long?) {
    fun snapshot(): ScanActionSnapshot? {
        if (epoch < 0 || revision <= 0 || phase !in listOf("collecting", "sealed", "ready", "partial", "stopped") ||
            (phase == "stopped" && activeSlot != null) || (phase != "stopped" && activeSlot != 1L) ||
            cursor?.let { it.isBlank() || it.length > 256 } == true) return null
        return ScanActionSnapshot(id, epoch, phase, cursor, revision)
    }
}
