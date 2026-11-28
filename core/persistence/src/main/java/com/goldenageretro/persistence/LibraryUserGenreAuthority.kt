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

/** User-genre mutation marker under the durable choice writers; neither a read fence nor launch authority. */
@ConsistentCopyVisibility
data class LibraryGenreAuthority internal constructor(val generation: String, val revision: Long)

/** Resets retain their choice revision. Ordinary selection/settings writes do not advance this marker (431). */
internal object LibraryUserGenreAuthority {
    suspend fun read(store: DurableStore): LibraryGenreAuthority? =
        store.assetTransaction { meta -> read(this, meta) }

    suspend fun read(db: PooledConnection, meta: StoreMeta): LibraryGenreAuthority? = db.usePrepared(
        "SELECT COALESCE(MAX(genreRevision),0),COUNT(*)," +
            "COALESCE(MAX(CASE WHEN typeof(genreRevision)='integer' AND genreRevision>0 AND genreRevision<=? " +
            "THEN 0 ELSE 1 END),0) FROM user_game_genre",
    ) { row ->
        row.bindLong(1, meta.revision)
        if (!row.step()) return@usePrepared null
        val revision = row.getLong(0)
        val count = row.getLong(1)
        val malformed = row.getLong(2)
        val invalidRevision = revision < 0 || revision > meta.revision
        val invalidRows = count < 0 || malformed != 0L || (count == 0L) != (revision == 0L)
        if (invalidRevision || invalidRows) null
        else LibraryGenreAuthority(meta.generation, revision)
    }
}
