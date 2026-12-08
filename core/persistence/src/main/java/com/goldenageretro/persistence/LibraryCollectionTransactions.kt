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
 * The single-field collection writer (baseline 286), run only inside the store's qualified caller-bound transaction;
 * it opens nothing and catches nothing. In order: generation; an existing shared receipt and its exact typed result;
 * the verified collection clock; epoch; the collection, its activity and the owned field or pair revision; the
 * canonical identity link and, for a newly present pair, current publication; capacity and revision headroom; the
 * shared receipt admission; then exactly one collection row or member pair, the typed and shared receipts at one
 * store revision, read back before acknowledgment. A failed compare or a malformed row throws and rolls back.
 */
internal object LibraryCollectionTransactions {
    /** Fixed typed outcome metadata reserved in the shared receipt budget for every command. */
    private const val RECEIPT_BYTES = 256L
    const val MAX_COLLECTIONS = 256L
    const val MAX_MEMBER_PAIRS = 100_000L

    suspend fun execute(db: PooledConnection, meta: StoreMeta, frozen: FrozenCollectionCommand): CollectionWrite {
        val c = frozen.request
        if (meta.generation != c.generation.toString()) return CollectionWrite.WrongGeneration
        OperationReceipts.find(db, c.operationId)?.let { global ->
            if (global.digest != frozen.digest) return CollectionWrite.OperationIdReused
            // The same operation under another subsystem has no typed collection result: never ours to answer.
            return typed(db, frozen, global.revision) ?: CollectionWrite.OperationIdReused
        }
        val clock = checkNotNull(LibraryCollectionEpoch.current(db)) { "Collection clock is not verified" }
        if (c.epoch != meta.epoch || c.epoch <= meta.retiredThrough) return CollectionWrite.OutcomeExpired
        val row = LibraryCollectionStored.current(db, c.collectionId)
        val pair = if (c.action == CollectionAction.MEMBER) {
            val memberGameId = checkNotNull(c.gameId) { "MEMBER command missing gameId" }
            LibraryCollectionStored.member(db, c.collectionId, memberGameId)
        } else null
        refusal(db, meta, c, row, pair, clock)?.let { return it }
        if (!OperationReceipts.admit(db, meta, c.epoch, RECEIPT_BYTES)) return CollectionWrite.OutcomeExpired
        return write(db, meta, frozen, row, pair, clock)
    }

    /** The exact retained result of [frozen], or null; a later current value never stands in for it. */
    suspend fun receipt(db: PooledConnection, meta: StoreMeta,
        frozen: FrozenCollectionCommand): CollectionWrite.Durable? {
        if (meta.generation != frozen.request.generation.toString()) return null
        val global = OperationReceipts.find(db, frozen.request.operationId) ?: return null
        return if (global.digest == frozen.digest) typed(db, frozen, global.revision) else null
    }

    /** Every non-writing refusal of [c] against the stored [row] and [pair], or null when it may be written. */
    private suspend fun refusal(db: PooledConnection, meta: StoreMeta, c: CollectionCommand, row: LibraryCollectionRow?,
        pair: LibraryCollectionMemberRow?, clock: Long): CollectionWrite? {
        when (c.action) {
            // A collection identity is never reused, including an inactive one.
            CollectionAction.CREATE -> if (row != null) return CollectionWrite.Conflict(row.revision)
            else -> {
                if (row == null) return CollectionWrite.NotFound
                if (!row.active && c.action != CollectionAction.ACTIVE) return CollectionWrite.Inactive
                val actual = when (c.action) {
                    CollectionAction.NAME -> row.draftRevision
                    CollectionAction.ORDER -> row.orderRevision
                    CollectionAction.ACTIVE -> row.activeRevision
                    else -> pair?.revision ?: 0L
                }
                if (actual != c.expectedRevision) return CollectionWrite.Conflict(actual)
            }
        }
        if (c.action == CollectionAction.MEMBER) {
            val gameId = checkNotNull(c.gameId) { "MEMBER command missing gameId" }.toString()
            if (UserGameGenreStored.canonicalLink(db, gameId) != c.identityLinkRevision) {
                return CollectionWrite.IdentityChanged
            }
            // Only a newly present pair needs today's source; reaffirming or removing works offline.
            val adding = c.present == true && pair?.present != true
            if (adding && !published(db, meta, gameId)) return CollectionWrite.NotPublished
            if (pair == null &&
                LibraryCollectionStored.memberRows(db, c.collectionId, MAX_MEMBER_PAIRS) >= MAX_MEMBER_PAIRS) {
                return CollectionWrite.Capacity
            }
        }
        if (c.action == CollectionAction.CREATE &&
            LibraryCollectionStored.collectionRows(db, MAX_COLLECTIONS) >= MAX_COLLECTIONS) {
            return CollectionWrite.Capacity
        }
        if (meta.revision == Long.MAX_VALUE) return CollectionWrite.RevisionExhausted
        // The one row write advances the root clock once, and the result must stay readable (below Long.MAX_VALUE).
        if (clock >= MAX_READABLE_CLOCK) return CollectionWrite.RevisionExhausted
        return null
    }

    /** The highest collection clock [LibraryCollectionEpoch.current] accepts. */
    private const val MAX_READABLE_CLOCK = Long.MAX_VALUE - 1

    /** True when [gameId] is in this generation's current published browse. */
    private suspend fun published(db: PooledConnection, meta: StoreMeta, gameId: String): Boolean {
        if (!GameProviderCommands.canonicalUuid(gameId)) return false
        val uuid = try {
            java.util.UUID.fromString(gameId)
        } catch (e: IllegalArgumentException) {
            return false
        }
        return UnifiedLibraryGameAdmission.published(db, meta, uuid)
    }

    private suspend fun write(db: PooledConnection, meta: StoreMeta, frozen: FrozenCollectionCommand,
        row: LibraryCollectionRow?, pair: LibraryCollectionMemberRow?, clock: Long): CollectionWrite.Durable {
        val c = frozen.request
        val id = c.collectionId.toString()
        val revision = meta.revision + 1
        TransactionProbe.reached(TransactionStep.AfterPreconditions)
        val expected: Any = when (c.action) {
            CollectionAction.CREATE -> {
                val name = checkNotNull(frozen.validName) { "CREATE command missing validated name" }
                val position = checkNotNull(c.position) { "CREATE command missing position" }
                db.usePrepared("INSERT INTO library_collection(collectionId,name,draftName,nameRevision," +
                    "draftRevision,revision,position,orderRevision,active,activeRevision,createdAtMillis) " +
                    "VALUES (?,?,?,?,?,?,?,?,1,?,?)") { sql ->
                    sql.bindUserGenreValues(id, name, name, revision, revision, revision, position, revision,
                        revision, c.committedAtMillis)
                    sql.step()
                }
                LibraryCollectionRow(id, name, name, revision, revision, revision, position, revision, true,
                    revision, c.committedAtMillis)
            }
            CollectionAction.NAME -> {
                val before = checkNotNull(row) { "NAME command requires existing collection row" }
                val name = frozen.validName
                if (name == null) {
                    val draftName = checkNotNull(c.name) { "NAME draft command missing raw name" }
                    update(db, "draftName=?,draftRevision=?,revision=? WHERE collectionId=? AND draftRevision=?",
                        draftName, revision, revision, id, c.expectedRevision)
                    before.copy(draftName = draftName, draftRevision = revision, revision = revision)
                } else {
                    update(db, "name=?,nameRevision=?,draftName=?,draftRevision=?,revision=? " +
                        "WHERE collectionId=? AND draftRevision=?", name, revision, name, revision, revision, id,
                        c.expectedRevision)
                    before.copy(name = name, nameRevision = revision, draftName = name, draftRevision = revision,
                        revision = revision)
                }
            }
            CollectionAction.ORDER -> {
                val before = checkNotNull(row) { "ORDER command requires existing collection row" }
                val position = checkNotNull(c.position) { "ORDER command missing position" }
                update(db, "position=?,orderRevision=?,revision=? WHERE collectionId=? AND orderRevision=?",
                    position, revision, revision, id, c.expectedRevision)
                before.copy(position = position, orderRevision = revision, revision = revision)
            }
            CollectionAction.ACTIVE -> {
                val before = checkNotNull(row) { "ACTIVE command requires existing collection row" }
                val active = checkNotNull(c.active) { "ACTIVE command missing active flag" }
                update(db, "active=?,activeRevision=?,revision=? WHERE collectionId=? AND activeRevision=?",
                    active, revision, revision, id, c.expectedRevision)
                before.copy(active = active, activeRevision = revision, revision = revision)
            }
            CollectionAction.MEMBER -> {
                val gameId = checkNotNull(c.gameId) { "MEMBER command missing gameId" }.toString()
                val linkRevision = checkNotNull(c.identityLinkRevision) {
                    "MEMBER command missing identityLinkRevision"
                }
                val present = checkNotNull(c.present) { "MEMBER command missing present flag" }
                if (pair == null) {
                    db.usePrepared("INSERT INTO library_collection_member(collectionId,gameId,identityLinkRevision," +
                        "present,revision) VALUES (?,?,?,?,?)") { sql ->
                        sql.bindUserGenreValues(id, gameId, linkRevision, present, revision)
                        sql.step()
                    }
                    check(changes(db) == 1L) { "Collection member insert did not take" }
                } else {
                    db.usePrepared("UPDATE library_collection_member SET identityLinkRevision=?,present=?,revision=? " +
                        "WHERE collectionId=? AND gameId=? AND revision=?") { sql ->
                        sql.bindUserGenreValues(linkRevision, present, revision, id, gameId,
                            c.expectedRevision)
                        sql.step()
                    }
                    check(changes(db) == 1L) { "Collection member revision moved" }
                }
                LibraryCollectionMemberRow(id, gameId, linkRevision, present, revision)
            }
        }
        TransactionProbe.reached(TransactionStep.AfterFieldWrite)
        val outcome = if (c.action == CollectionAction.NAME && frozen.validName == null) {
            CollectionOutcome.DRAFT_RETAINED
        } else CollectionOutcome.APPLIED
        // The shared receipt first: the typed result is its child, at the same store revision.
        OperationReceipts.record(db, c.operationId, frozen.digest, meta.epoch, revision, RECEIPT_BYTES)
        db.usePrepared("INSERT INTO library_collection_receipt(operationId,collectionId,digest,fieldKind," +
            "resultRevision,outcome) VALUES (?,?,?,?,?,?)") { sql ->
            sql.bindUserGenreValues(c.operationId.toString(), id, frozen.digest, c.action.name, revision,
                outcome.name)
            sql.step()
        }
        TransactionProbe.reached(TransactionStep.AfterReceiptWrite)
        // Read back: the one owned row, the root clock's single advance and both receipts, exactly.
        when (expected) {
            is LibraryCollectionRow -> check(LibraryCollectionStored.current(db, c.collectionId) == expected)
            is LibraryCollectionMemberRow -> {
                val memberGameId = checkNotNull(c.gameId) { "MEMBER postcheck missing gameId" }
                check(LibraryCollectionStored.member(db, c.collectionId, memberGameId) == expected)
            }
        }
        check(LibraryCollectionEpoch.current(db) == clock + 1) { "Collection clock did not advance exactly once" }
        val result = CollectionWrite.Durable(c.operationId, revision, outcome)
        check(receipt(db, meta, frozen) == result) { "Collection receipt does not read back" }
        return result
    }

    /** One compare-and-set UPDATE of library_collection; anything but exactly one changed row rolls back. */
    private suspend fun update(db: PooledConnection, assignments: String, vararg values: Any) {
        db.usePrepared("UPDATE library_collection SET $assignments") { sql ->
            sql.bindUserGenreValues(*values); sql.step()
        }
        check(changes(db) == 1L) { "Collection field revision moved" }
    }

    private suspend fun changes(db: PooledConnection): Long =
        db.usePrepared("SELECT changes()") { check(it.step()); it.getLong(0) }

    /**
     * The typed result of [frozen], whose shared receipt (same digest) is at [revision]: null only when no typed row
     * exists under the operation (another subsystem's receipt). A typed row is read by its key with every column's
     * SQL type and byte length checked before decoding; one that is malformed or disagrees with the shared receipt or
     * the command is corruption and throws, never an absent receipt or a reuse.
     */
    private suspend fun typed(db: PooledConnection, frozen: FrozenCollectionCommand,
        revision: Long): CollectionWrite.Durable? {
        val c = frozen.request
        val cells = db.usePrepared("SELECT " +
            "CASE WHEN typeof(collectionId)='text' AND length(CAST(collectionId AS BLOB))=36 THEN collectionId END," +
            "CASE WHEN typeof(digest)='text' AND length(CAST(digest AS BLOB))=64 THEN digest END," +
            "CASE WHEN typeof(fieldKind)='text' AND length(CAST(fieldKind AS BLOB))<=$MAX_KIND_BYTES " +
            "THEN fieldKind END," +
            "CASE WHEN typeof(resultRevision)='integer' THEN resultRevision END," +
            "CASE WHEN typeof(outcome)='text' AND length(CAST(outcome AS BLOB))<=$MAX_KIND_BYTES THEN outcome END " +
            "FROM library_collection_receipt WHERE operationId=? LIMIT 2") { sql ->
            sql.bindText(1, c.operationId.toString())
            if (!sql.step()) return@usePrepared null
            if ((0 until RECEIPT_COLUMNS).any { sql.isNull(it) }) ObservedOutcomeRows.invalid()
            val row = listOf(sql.getText(0), sql.getText(1), sql.getText(2), sql.getLong(3), sql.getText(4))
            if (sql.step()) ObservedOutcomeRows.invalid()
            row
        } ?: return null
        val known = CollectionOutcome.entries.singleOrNull { it.name == cells[4] } ?: ObservedOutcomeRows.invalid()
        // Only a NAME without a valid durable name retains a draft; any other pairing is a corrupt receipt.
        val draft = c.action == CollectionAction.NAME && frozen.validName == null
        val exact = cells[0] == c.collectionId.toString() && cells[1] == frozen.digest && cells[2] == c.action.name &&
            cells[3] == revision && (known == CollectionOutcome.DRAFT_RETAINED) == draft
        if (!exact) ObservedOutcomeRows.invalid()
        return CollectionWrite.Durable(c.operationId, revision, known)
    }

    private const val RECEIPT_COLUMNS = 5
    private const val MAX_KIND_BYTES = 32
}
