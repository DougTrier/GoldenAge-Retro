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
import kotlin.coroutines.coroutineContext

/**
 * Strict reads of stored collection rows and member pairs inside the caller's transaction (baseline 286). Column
 * types and bounds are checked in SQL before anything is decoded, then every value is validated; malformed storage
 * throws [ObservedOutcomeInvalid] and is never reset, skipped, defaulted or guessed. Shared by the writer and reader.
 */
internal object LibraryCollectionStored {
    private const val MAX_COLLECTIONS_SCANNED = 1
    private val ROW = listOf(ObservedOutcomeRows.text("collectionId", 36), ObservedOutcomeRows.text("name",
        // The generic reader bounds UTF-16 units; canonical validation below still bounds code points/UTF-8 bytes.
        LibraryCollectionCommands.MAX_NAME_CODE_POINTS * 2), ObservedOutcomeRows.number("nameRevision"),
        ObservedOutcomeRows.number("draftRevision"), ObservedOutcomeRows.number("revision"),
        ObservedOutcomeRows.number("position"), ObservedOutcomeRows.number("orderRevision"),
        ObservedOutcomeRows.number("active"), ObservedOutcomeRows.number("activeRevision"),
        ObservedOutcomeRows.number("createdAtMillis"))
    private val MEMBER = listOf(ObservedOutcomeRows.text("collectionId", 36), ObservedOutcomeRows.text("gameId", 36),
        ObservedOutcomeRows.number("identityLinkRevision"), ObservedOutcomeRows.number("present"),
        ObservedOutcomeRows.number("revision"))

    /** The stored collection [id], validated, or null when there is none (active or not). */
    suspend fun current(db: PooledConnection, id: UUID): LibraryCollectionRow? {
        val rows = ObservedOutcomeRows(db, coroutineContext)
            .read("library_collection", ROW, "collectionId=?", listOf(id.toString()), MAX_COLLECTIONS_SCANNED)
        val row = rows.singleOrNull() ?: return null
        val stored = LibraryCollectionRow(row.text(0), row.text(1), draftName(db, id.toString()), row.number(2),
            row.number(3), row.number(4), row.number(5), row.number(6), flag(row.number(7)), row.number(8),
            row.number(9))
        if (stored.collectionId != id.toString()) ObservedOutcomeRows.invalid()
        return validate(stored)
    }

    /** The stored pair of [collectionId] and [gameId], present or a retained absent tombstone, or null. */
    suspend fun member(db: PooledConnection, collectionId: UUID, gameId: UUID): LibraryCollectionMemberRow? {
        val rows = ObservedOutcomeRows(db, coroutineContext).read("library_collection_member", MEMBER,
            "collectionId=? AND gameId=?", listOf(collectionId.toString(), gameId.toString()), 1)
        val row = rows.singleOrNull() ?: return null
        val stored = LibraryCollectionMemberRow(row.text(0), row.text(1), row.number(2), flag(row.number(3)),
            row.number(4))
        if (stored.collectionId != collectionId.toString() || stored.gameId != gameId.toString()) {
            ObservedOutcomeRows.invalid()
        }
        return validate(stored)
    }

    /**
     * [row] when it is a collection this version wrote: canonical ID, valid durable name, bounded raw draft, positive
     * revisions with the row revision at least each field's, a position in range and a nonnegative creation time.
     */
    fun validate(row: LibraryCollectionRow): LibraryCollectionRow {
        val valid = LibraryCollectionCommands.canonicalUuid(row.collectionId) &&
            LibraryCollectionCommands.validName(row.name) == row.name &&
            LibraryCollectionCommands.boundedRaw(row.draftName) &&
            listOf(row.nameRevision, row.draftRevision, row.orderRevision, row.activeRevision)
                .all { it in 1..row.revision } &&
            row.position in 0..LibraryCollectionCommands.MAX_POSITION && row.createdAtMillis >= 0
        if (!valid) ObservedOutcomeRows.invalid()
        return row
    }

    /** [member] when it is a pair this version wrote: canonical IDs and positive link and revision. */
    fun validate(member: LibraryCollectionMemberRow): LibraryCollectionMemberRow {
        val valid = LibraryCollectionCommands.canonicalUuid(member.collectionId) &&
            LibraryCollectionCommands.canonicalUuid(member.gameId) && member.identityLinkRevision > 0 &&
            member.revision > 0
        if (!valid) ObservedOutcomeRows.invalid()
        return member
    }

    /** Stored pairs of [collectionId], present and absent, counted up to one past [limit]. */
    suspend fun memberRows(db: PooledConnection, collectionId: UUID, limit: Long): Long = db.usePrepared(
        "SELECT COUNT(*) FROM (SELECT 1 FROM library_collection_member WHERE collectionId=? LIMIT ?)",
    ) { sql ->
        sql.bindText(1, collectionId.toString()); sql.bindLong(2, limit + 1); check(sql.step()); sql.getLong(0)
    }

    /** Stored collections, active and inactive, counted up to one past [limit]. */
    suspend fun collectionRows(db: PooledConnection, limit: Long): Long = db.usePrepared(
        "SELECT COUNT(*) FROM (SELECT 1 FROM library_collection LIMIT ?)",
    ) { sql -> sql.bindLong(1, limit + 1); check(sql.step()); sql.getLong(0) }

    /**
     * The raw draft of [id], read on its own because a retained draft may be blank or carry control characters that a
     * durable-text budget refuses. Must be TEXT within the raw bounds; anything else is corruption.
     */
    private suspend fun draftName(db: PooledConnection, id: String): String = db.usePrepared(
        "SELECT CASE WHEN typeof(draftName)='text' AND length(CAST(draftName AS BLOB))<=" +
            "${LibraryCollectionCommands.MAX_NAME_UTF8_BYTES} THEN draftName ELSE NULL END FROM library_collection " +
            "WHERE collectionId=?",
    ) { sql ->
        sql.bindText(1, id)
        if (!sql.step() || sql.isNull(0)) ObservedOutcomeRows.invalid()
        val draft = sql.getText(0)
        if (sql.step() || !LibraryCollectionCommands.boundedRaw(draft)) ObservedOutcomeRows.invalid()
        draft
    }

    private fun flag(value: Long): Boolean = when (value) {
        0L -> false
        1L -> true
        else -> ObservedOutcomeRows.invalid()
    }
}
