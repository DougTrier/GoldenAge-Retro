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
import java.util.Collections
import java.util.UUID

/** Discover existing metadata groups inside the shared owner; no target enumeration or mutation. */
internal object LibraryCaptureContexts {
    private const val UUID_BYTES = 36
    private const val SQLITE_TEXT = 3

    suspend fun read(db: PooledConnection, meta: StoreMeta): List<LibrarySelectionContext> {
        val ids = db.usePrepared("SELECT CASE WHEN typeof(operationId)='text' AND " +
            "length(CAST(operationId AS BLOB))=$UUID_BYTES THEN operationId ELSE NULL END " +
            "FROM library_capture_job ORDER BY operationId LIMIT ${LibraryCaptureRows.MAX_JOBS + 1}") { sql ->
            buildList {
                while (sql.step()) {
                    check(size < LibraryCaptureRows.MAX_JOBS && sql.getColumnType(0) == SQLITE_TEXT)
                    val text = sql.getText(0)
                    add(UUID.fromString(text).also { check(it.toString() == text) })
                }
            }
        }
        val contexts = ids.map { id ->
            val captured = checkNotNull(LibraryCaptureRows.captured(db, id))
            check(captured.generation.toString() == meta.generation && captured.epoch <= meta.epoch)
            captured.context.also { it.encoded() }
        }
        return Collections.unmodifiableList(contexts.distinct())
    }
}
