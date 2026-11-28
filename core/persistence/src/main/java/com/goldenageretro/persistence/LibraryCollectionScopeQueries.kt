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
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

/** Shared indexed membership and proof checks inside the caller's existing reader transaction (288). */
internal object LibraryCollectionScopeQueries {
    class Changed : RuntimeException()
    class Invalid : RuntimeException()
    class Unavailable : RuntimeException()

    private val uuidPattern = listOf(8, 4, 4, 4, 12).joinToString("-") { size ->
        "[0-9a-f]".repeat(size)
    }
    private fun uuid(column: String) = "typeof($column)='text' AND " +
        "length(CAST($column AS BLOB))=36 AND $column GLOB '$uuidPattern'"
    private val memberTyped = "(${uuid("m.collectionId")}) AND (${uuid("m.gameId")}) AND " +
        "typeof(m.identityLinkRevision)='integer' AND m.identityLinkRevision>0 AND " +
        "typeof(m.revision)='integer' AND m.revision>0 AND typeof(m.present)='integer' AND m.present IN (0,1)"
    private val identityTyped = "i.gameId IS NULL OR ((${uuid("i.gameId")}) AND " +
        "typeof(i.kind)='text' AND length(CAST(i.kind AS BLOB)) BETWEEN 1 AND 64 AND " +
        "(i.canonicalGameId IS NULL OR (${uuid("i.canonicalGameId")})) AND " +
        "typeof(i.linkRevision)='integer' AND i.linkRevision>0 AND " +
        "typeof(i.tombstoned)='integer' AND i.tombstoned IN (0,1))"
    private val selected = "EXISTS (SELECT 1 FROM library_collection_member m WHERE m.collectionId=? " +
        "AND m.gameId=e.gameId AND m.present=1 AND m.identityLinkRevision=i.linkRevision) AND " +
        "i.kind IN ('local_library','provider_library') AND i.canonicalGameId IS NULL AND i.tombstoned=0"

    /** Null scope performs no collection read. Missing/inactive selection refuses rather than becoming empty. */
    suspend fun read(db: PooledConnection, meta: StoreMeta,
        selector: LibraryCollectionSelector?): LibraryCollectionScopeProof? {
        if (selector == null) return null
        coroutineContext.ensureActive()
        if (!LibraryCollectionCommands.canonicalUuid(meta.generation) || meta.epoch <= 0) throw Invalid()
        val revision = LibraryCollectionEpoch.current(db) ?: throw Unavailable()
        val row = LibraryCollectionStored.current(db, selector.collectionId) ?: throw Changed()
        if (!row.active) throw Changed()
        validateMembers(db, selector)
        return LibraryCollectionScopeProof(UUID.fromString(meta.generation), meta.epoch, selector.collectionId,
            revision, row.revision)
    }

    /** Recheck on this connection; an unrelated ordinary store revision is deliberately not a collection clock. */
    suspend fun verify(db: PooledConnection, meta: StoreMeta, expected: LibraryCollectionScopeProof?) {
        if (expected == null) return
        if (expected.generation.toString() != meta.generation || expected.epoch != meta.epoch ||
            expected.collectionsRevision < 0 || expected.collectionRevision <= 0) throw Changed()
        if (read(db, meta, LibraryCollectionSelector(expected.collectionId)) != expected) throw Changed()
    }

    /** Fixed e/i aliases. Callers join game_identity as i before applying the selected-only predicate. */
    fun predicate(selector: LibraryCollectionSelector?): String = if (selector == null) "1=1" else selected

    /** Bind one occurrence, returning the next free index. Repeated predicates require repeated calls. */
    fun bind(statement: SQLiteStatement, next: Int, selector: LibraryCollectionSelector?): Int {
        if (selector == null) return next
        statement.bindText(next, selector.collectionId.toString())
        return next + 1
    }

    private suspend fun validateMembers(db: PooledConnection, selector: LibraryCollectionSelector) {
        val count = LibraryCollectionStored.memberRows(db, selector.collectionId,
            LibraryCollectionTransactions.MAX_MEMBER_PAIRS)
        if (count > LibraryCollectionTransactions.MAX_MEMBER_PAIRS) throw Invalid()
        coroutineContext.ensureActive()
        val invalid = db.usePrepared("SELECT 1 FROM library_collection_member m " +
            "LEFT JOIN game_identity i ON i.gameId=m.gameId WHERE m.collectionId=? AND " +
            "(NOT ($memberTyped) OR NOT ($identityTyped)) LIMIT 1") { statement ->
            statement.bindText(1, selector.collectionId.toString())
            statement.step()
        }
        if (invalid) throw Invalid()
        coroutineContext.ensureActive()
    }
}
