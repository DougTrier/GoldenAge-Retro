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

/**
 * Several Android inventory changes can publish against one browse view, even without a ROM head.
 * Keep the old live head throughout replacement. Only a superseded, published view of the very same
 * source is eligible. No scan observations, build records, identities or user data are removed.
 *
 * Called inside a verified candidate page's writer transaction. Each deleted row advances the output
 * clock just like an insert, so an independent cleanup transaction would invalidate the publisher.
 */
internal object UnifiedOutputRetirement {
    private const val LIMIT = 192
    private const val OLDEST = """
        SELECT old.indexId FROM unified_library_head h
        JOIN unified_library_build live ON live.indexId=h.indexId
        CROSS JOIN unified_library_build old
        WHERE h.scopeKind='unified_library' AND live.phase='published' AND live.activeSlot IS NULL
        AND live.ownerGeneration=? AND live.sourceEpoch=? AND live.sourceBrowseId IS ?
        AND old.rowid<live.rowid AND old.phase='published' AND old.activeSlot IS NULL
        AND old.ownerGeneration=live.ownerGeneration AND old.sourceEpoch=live.sourceEpoch
        AND old.sourceBrowseId IS live.sourceBrowseId
        AND old.outputRevision<live.outputRevision
        AND NOT EXISTS (SELECT 1 FROM unified_library_head WHERE indexId=old.indexId)
        AND EXISTS (SELECT 1 FROM unified_library_entry WHERE indexId=old.indexId)
        ORDER BY old.rowid LIMIT 1
    """

    suspend fun step(db: PooledConnection, candidate: UnifiedLibraryBuildRow): Long {
        val old = db.usePrepared(OLDEST) { st ->
            st.bindText(1, candidate.ownerGeneration)
            st.bindLong(2, candidate.sourceEpoch)
            val browse = candidate.sourceBrowseId
            if (browse == null) st.bindNull(3) else st.bindText(3, browse)
            if (st.step()) st.getText(0) else null
        } ?: return 0L
        if (!GameProviderCommands.canonicalUuid(old) || old == candidate.indexId) return 0L
        val kinds = delete(db, "unified_library_kind", old, LIMIT.toLong())
        if (kinds == LIMIT.toLong()) return kinds
        return kinds + delete(db, "unified_library_entry", old, LIMIT - kinds)
    }

    private suspend fun delete(db: PooledConnection, table: String, index: String, limit: Long): Long {
        db.usePrepared("DELETE FROM $table WHERE rowid IN (SELECT rowid FROM $table WHERE indexId=? LIMIT ?)") {
            it.bindText(1, index)
            it.bindLong(2, limit)
            it.step()
        }
        return db.usePrepared("SELECT changes()") {
            check(it.step())
            it.getLong(0).also { count -> check(count in 0..limit) }
        }
    }
}
