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
import androidx.sqlite.SQLiteStatement

/** Replace one partition inside the publication transaction. Only exact matches can avoid a WAL write. */
internal object PartitionGameWriter {
    private const val BATCH_SIZE = 100
    private val fields = listOf(
        "parentDocumentId", "gameId", "displayName", "mimeType", "sizeBytes", "lastModifiedMillis", "flags",
        "platformId", "classification", "disposition", "reason", "mappingId", "mappingRevision",
        "suppressedByDocumentId", "headerState", "headerPlatformId", "headerTitle",
    )
    private val columns = fields.joinToString(",")
    private val excluded = fields.joinToString(",") { "excluded.$it" }
    private val stride = 1 + fields.size
    private val values = "(?1,?2," + List(stride) { "?" }.joinToString(",") + ")"
    private const val KEY = "rootId=? AND partitionKey=?"
    private val updateChanged = " ON CONFLICT(rootId,partitionKey,documentId) DO UPDATE " +
        "SET ($columns)=($excluded) WHERE ($columns) IS NOT ($excluded)"

    suspend fun replace(
        db: PooledConnection,
        rootId: String,
        partitionKey: String,
        rows: List<Pair<String, ClassifiedPartitionFile>>,
    ) {
        // A duplicate must still fail as it did with plain INSERT, even across batch boundaries.
        requireExactKey(db, rootId)
        requireExactKey(db, partitionKey)
        val incoming = HashSet<String>(rows.size)
        for ((_, game) in rows) {
            requireExactKey(db, game.file.documentId)
            require(incoming.add(game.file.documentId)) { "Duplicate partition document" }
        }
        val retained = retainExisting(db, rootId, partitionKey, incoming)
        val suffix = if (retained) updateChanged else ""
        var start = 0
        while (start < rows.size) {
            val count = minOf(BATCH_SIZE, rows.size - start)
            val placeholders = List(count) { values }.joinToString(",")
            db.usePrepared(
                "INSERT INTO scan_partition_game(rootId,partitionKey,documentId,$columns) " +
                    "VALUES $placeholders$suffix"
            ) { st ->
                while (rows.size - start >= count) {
                    st.bindText(1, rootId)
                    st.bindText(2, partitionKey)
                    repeat(count) { index ->
                        val (gameId, game) = rows[start + index]
                        bindRow(st, index * stride, gameId, game)
                    }
                    st.step()
                    st.reset()
                    start += count
                }
            }
        }
    }

    // SQLite can consume a leading UTF-16 BOM or replace malformed surrogate pairs during binding.
    // Reject aliases before any deletion or UPSERT. Ordinary IDs need no additional SQL.
    private suspend fun requireExactKey(db: PooledConnection, key: String) {
        if (key.none { it.isSurrogate() || it == '\uFEFF' || it >= '\uFFFE' }) return
        db.usePrepared("SELECT ?") { st ->
            st.bindText(1, key)
            require(st.step() && st.getText(0) == key) { "Partition key cannot round-trip through SQLite" }
        }
    }

    // Inspect the primary key, never a folder timestamp or fingerprint. For a large removal, fall
    // back to the original whole-partition replacement instead of accumulating every stale ID.
    private suspend fun retainExisting(
        db: PooledConnection,
        rootId: String,
        partitionKey: String,
        incoming: Set<String>,
    ): Boolean {
        val stale = mutableListOf<Long>()
        var retained = false
        db.usePrepared("SELECT documentId,rowid FROM scan_partition_game WHERE $KEY") { st ->
            st.bindText(1, rootId)
            st.bindText(2, partitionKey)
            while (st.step()) {
                val id = st.getText(0)
                if (id in incoming) retained = true else stale.add(st.getLong(1))
                if (stale.size >= BATCH_SIZE) break
            }
        }
        if (stale.isEmpty()) return retained
        val clear = stale.size >= BATCH_SIZE || !retained
        val filter = if (clear) "" else " AND rowid IN (" + stale.joinToString(",") { "?" } + ")"
        db.usePrepared("DELETE FROM scan_partition_game WHERE $KEY$filter") { st ->
            st.bindText(1, rootId)
            st.bindText(2, partitionKey)
            if (!clear) stale.forEachIndexed { i, id -> st.bindLong(i + 3, id) }
            st.step()
        }
        return !clear
    }

    private fun bindRow(st: SQLiteStatement, b: Int, gameId: String, g: ClassifiedPartitionFile) {
        val f = g.file
        st.bindText(b + 3, f.documentId)
        if (f.parentDocumentId == null) st.bindNull(b + 4)
        else st.bindText(b + 4, f.parentDocumentId)
        st.bindText(b + 5, gameId)
        st.bindText(b + 6, f.displayName)
        if (f.mimeType == null) st.bindNull(b + 7) else st.bindText(b + 7, f.mimeType)
        st.bindLong(b + 8, f.sizeBytes)
        st.bindLong(b + 9, f.lastModifiedMillis)
        st.bindLong(b + 10, f.flags)
        if (g.platformId == null) st.bindNull(b + 11) else st.bindText(b + 11, g.platformId)
        st.bindText(b + 12, g.classification)
        st.bindText(b + 13, g.disposition)
        if (g.reason == null) st.bindNull(b + 14) else st.bindText(b + 14, g.reason)
        if (g.mappingId == null) st.bindNull(b + 15) else st.bindText(b + 15, g.mappingId)
        if (g.mappingRevision == null) st.bindNull(b + 16)
        else st.bindLong(b + 16, g.mappingRevision)
        if (g.suppressedByDocumentId == null) st.bindNull(b + 17)
        else st.bindText(b + 17, g.suppressedByDocumentId)
        st.bindText(b + 18, g.headerState)
        if (g.headerPlatformId == null) st.bindNull(b + 19)
        else st.bindText(b + 19, g.headerPlatformId)
        if (g.headerTitle == null) st.bindNull(b + 20) else st.bindText(b + 20, g.headerTitle)
    }
}
