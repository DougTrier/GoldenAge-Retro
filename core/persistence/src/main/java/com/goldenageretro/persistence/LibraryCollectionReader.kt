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

/**
 * Paged, read-only collection metadata and member reader (baseline 286; IMP-07.03).
 *
 * All reads pin the caller's SQLite transaction on [PooledConnection] and enforce the guarded
 * [LibraryCollectionEpoch] clock. Cursors are keyset-bound with 49 lookahead and 48 maximum immutable output.
 * Metadata member counts and member rows never include tombstones (present=0). Member rows report
 * independent identity state from current game_identity metadata without pruning or following redirects.
 *
 * Ordering uses canonical UUID text lexicographic ordering, exactly matching SQLite's TEXT ordering
 * across the 7fff/8000 signed long boundary. Storage types, exact ASCII 36-byte UUID patterns, and BLOB
 * byte limits (name <= 1024 bytes, draft <= 1024 bytes, kind <= 64 bytes) are strictly gated in SQL before
 * decode. Corrupt storage or malformed flags (active/present/tombstoned outside 0/1) throw [IllegalStateException]
 * rather than guessing, returning Unknown, false, MISSING, or STABLE.
 */
internal object LibraryCollectionReader {
    private const val PAGE_LIMIT = 48
    private const val LOOKAHEAD_LIMIT = 49L

    private const val UUID_GLOB =
        "[0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f]-" +
        "[0-9a-f][0-9a-f][0-9a-f][0-9a-f]-" +
        "[0-9a-f][0-9a-f][0-9a-f][0-9a-f]-" +
        "[0-9a-f][0-9a-f][0-9a-f][0-9a-f]-" +
        "[0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f]"

    private fun parseCanonicalUuid(str: String): UUID {
        if (str.length != 36) throw IllegalStateException("Invalid UUID length: $str")
        for (i in str.indices) {
            val c = str[i]
            when (i) {
                8, 13, 18, 23 -> if (c != '-') throw IllegalStateException("Expected hyphen at $i in UUID: $str")
                else -> if (c !in '0'..'9' && c !in 'a'..'f') {
                    throw IllegalStateException("Non-canonical UUID character at $i in UUID: $str")
                }
            }
        }
        return UUID.fromString(str)
    }

    suspend fun list(
        db: PooledConnection,
        meta: StoreMeta,
        includeInactive: Boolean = false,
        after: CollectionListCursor? = null
    ): CollectionListRead {
        val collectionsRevision = LibraryCollectionEpoch.current(db) ?: return CollectionListRead.Unknown
        val generationUuid = parseCanonicalUuid(meta.generation)
        val currentStamp = CollectionReadStamp(
            generation = generationUuid,
            epoch = meta.epoch,
            storeRevision = meta.revision,
            collectionsRevision = collectionsRevision
        )

        if (after != null) {
            if (after.stamp != currentStamp || after.includeInactive != includeInactive) {
                return CollectionListRead.Changed
            }
            if (after.afterPosition < 0L || after.afterPosition >= Long.MAX_VALUE) {
                return CollectionListRead.Changed
            }
        }

        // Guard query-filter flags: malformed active or present must throw rather than vanish as false/empty
        val hasCorruptActive = db.usePrepared(
            "SELECT 1 FROM library_collection WHERE typeof(active) != 'integer' OR active NOT IN (0, 1) LIMIT 1"
        ) { it.step() }
        if (hasCorruptActive) {
            throw IllegalStateException("Corrupt active flag in library_collection")
        }

        val hasCorruptPresent = db.usePrepared(
            "SELECT 1 FROM library_collection_member WHERE typeof(present) != 'integer' OR present NOT IN (0, 1) LIMIT 1"
        ) { it.step() }
        if (hasCorruptPresent) {
            throw IllegalStateException("Corrupt present flag in library_collection_member")
        }

        val sql = when {
            includeInactive && after == null ->
                "SELECT c.collectionId, c.name, c.draftName, c.nameRevision, c.draftRevision, c.revision, " +
                    "c.position, c.orderRevision, c.active, c.activeRevision, c.createdAtMillis, " +
                    "(SELECT COUNT(*) FROM library_collection_member m WHERE m.collectionId = c.collectionId AND m.present = 1) AS memberCount, " +
                    "(SELECT typeof(COUNT(*)) FROM library_collection_member m WHERE m.collectionId = c.collectionId AND m.present = 1) AS memberCountType, " +
                    "CASE WHEN (" +
                    "typeof(c.collectionId) = 'text' AND length(CAST(c.collectionId AS BLOB)) = 36 AND c.collectionId GLOB '$UUID_GLOB' " +
                    "AND typeof(c.name) = 'text' AND length(CAST(c.name AS BLOB)) > 0 AND length(CAST(c.name AS BLOB)) <= 1024 " +
                    "AND typeof(c.draftName) = 'text' AND length(CAST(c.draftName AS BLOB)) <= 1024 " +
                    "AND typeof(c.nameRevision) = 'integer' AND c.nameRevision > 0 " +
                    "AND typeof(c.draftRevision) = 'integer' AND c.draftRevision > 0 " +
                    "AND typeof(c.revision) = 'integer' AND c.revision > 0 " +
                    "AND typeof(c.position) = 'integer' AND c.position >= 0 AND c.position < 9223372036854775807 " +
                    "AND typeof(c.orderRevision) = 'integer' AND c.orderRevision > 0 " +
                    "AND typeof(c.active) = 'integer' AND c.active IN (0, 1) " +
                    "AND typeof(c.activeRevision) = 'integer' AND c.activeRevision > 0 " +
                    "AND typeof(c.createdAtMillis) = 'integer' AND c.createdAtMillis >= 0" +
                    ") THEN 1 ELSE 0 END AS rowTyped " +
                    "FROM library_collection c " +
                    "ORDER BY c.position ASC, c.collectionId ASC LIMIT ?"
            includeInactive && after != null ->
                "SELECT c.collectionId, c.name, c.draftName, c.nameRevision, c.draftRevision, c.revision, " +
                    "c.position, c.orderRevision, c.active, c.activeRevision, c.createdAtMillis, " +
                    "(SELECT COUNT(*) FROM library_collection_member m WHERE m.collectionId = c.collectionId AND m.present = 1) AS memberCount, " +
                    "(SELECT typeof(COUNT(*)) FROM library_collection_member m WHERE m.collectionId = c.collectionId AND m.present = 1) AS memberCountType, " +
                    "CASE WHEN (" +
                    "typeof(c.collectionId) = 'text' AND length(CAST(c.collectionId AS BLOB)) = 36 AND c.collectionId GLOB '$UUID_GLOB' " +
                    "AND typeof(c.name) = 'text' AND length(CAST(c.name AS BLOB)) > 0 AND length(CAST(c.name AS BLOB)) <= 1024 " +
                    "AND typeof(c.draftName) = 'text' AND length(CAST(c.draftName AS BLOB)) <= 1024 " +
                    "AND typeof(c.nameRevision) = 'integer' AND c.nameRevision > 0 " +
                    "AND typeof(c.draftRevision) = 'integer' AND c.draftRevision > 0 " +
                    "AND typeof(c.revision) = 'integer' AND c.revision > 0 " +
                    "AND typeof(c.position) = 'integer' AND c.position >= 0 AND c.position < 9223372036854775807 " +
                    "AND typeof(c.orderRevision) = 'integer' AND c.orderRevision > 0 " +
                    "AND typeof(c.active) = 'integer' AND c.active IN (0, 1) " +
                    "AND typeof(c.activeRevision) = 'integer' AND c.activeRevision > 0 " +
                    "AND typeof(c.createdAtMillis) = 'integer' AND c.createdAtMillis >= 0" +
                    ") THEN 1 ELSE 0 END AS rowTyped " +
                    "FROM library_collection c " +
                    "WHERE (c.position > ? OR (c.position = ? AND c.collectionId > ?)) " +
                    "ORDER BY c.position ASC, c.collectionId ASC LIMIT ?"
            !includeInactive && after == null ->
                "SELECT c.collectionId, c.name, c.draftName, c.nameRevision, c.draftRevision, c.revision, " +
                    "c.position, c.orderRevision, c.active, c.activeRevision, c.createdAtMillis, " +
                    "(SELECT COUNT(*) FROM library_collection_member m WHERE m.collectionId = c.collectionId AND m.present = 1) AS memberCount, " +
                    "(SELECT typeof(COUNT(*)) FROM library_collection_member m WHERE m.collectionId = c.collectionId AND m.present = 1) AS memberCountType, " +
                    "CASE WHEN (" +
                    "typeof(c.collectionId) = 'text' AND length(CAST(c.collectionId AS BLOB)) = 36 AND c.collectionId GLOB '$UUID_GLOB' " +
                    "AND typeof(c.name) = 'text' AND length(CAST(c.name AS BLOB)) > 0 AND length(CAST(c.name AS BLOB)) <= 1024 " +
                    "AND typeof(c.draftName) = 'text' AND length(CAST(c.draftName AS BLOB)) <= 1024 " +
                    "AND typeof(c.nameRevision) = 'integer' AND c.nameRevision > 0 " +
                    "AND typeof(c.draftRevision) = 'integer' AND c.draftRevision > 0 " +
                    "AND typeof(c.revision) = 'integer' AND c.revision > 0 " +
                    "AND typeof(c.position) = 'integer' AND c.position >= 0 AND c.position < 9223372036854775807 " +
                    "AND typeof(c.orderRevision) = 'integer' AND c.orderRevision > 0 " +
                    "AND typeof(c.active) = 'integer' AND c.active IN (0, 1) " +
                    "AND typeof(c.activeRevision) = 'integer' AND c.activeRevision > 0 " +
                    "AND typeof(c.createdAtMillis) = 'integer' AND c.createdAtMillis >= 0" +
                    ") THEN 1 ELSE 0 END AS rowTyped " +
                    "FROM library_collection c " +
                    "WHERE c.active = 1 " +
                    "ORDER BY c.position ASC, c.collectionId ASC LIMIT ?"
            else ->
                "SELECT c.collectionId, c.name, c.draftName, c.nameRevision, c.draftRevision, c.revision, " +
                    "c.position, c.orderRevision, c.active, c.activeRevision, c.createdAtMillis, " +
                    "(SELECT COUNT(*) FROM library_collection_member m WHERE m.collectionId = c.collectionId AND m.present = 1) AS memberCount, " +
                    "(SELECT typeof(COUNT(*)) FROM library_collection_member m WHERE m.collectionId = c.collectionId AND m.present = 1) AS memberCountType, " +
                    "CASE WHEN (" +
                    "typeof(c.collectionId) = 'text' AND length(CAST(c.collectionId AS BLOB)) = 36 AND c.collectionId GLOB '$UUID_GLOB' " +
                    "AND typeof(c.name) = 'text' AND length(CAST(c.name AS BLOB)) > 0 AND length(CAST(c.name AS BLOB)) <= 1024 " +
                    "AND typeof(c.draftName) = 'text' AND length(CAST(c.draftName AS BLOB)) <= 1024 " +
                    "AND typeof(c.nameRevision) = 'integer' AND c.nameRevision > 0 " +
                    "AND typeof(c.draftRevision) = 'integer' AND c.draftRevision > 0 " +
                    "AND typeof(c.revision) = 'integer' AND c.revision > 0 " +
                    "AND typeof(c.position) = 'integer' AND c.position >= 0 AND c.position < 9223372036854775807 " +
                    "AND typeof(c.orderRevision) = 'integer' AND c.orderRevision > 0 " +
                    "AND typeof(c.active) = 'integer' AND c.active IN (0, 1) " +
                    "AND typeof(c.activeRevision) = 'integer' AND c.activeRevision > 0 " +
                    "AND typeof(c.createdAtMillis) = 'integer' AND c.createdAtMillis >= 0" +
                    ") THEN 1 ELSE 0 END AS rowTyped " +
                    "FROM library_collection c " +
                    "WHERE c.active = 1 AND (c.position > ? OR (c.position = ? AND c.collectionId > ?)) " +
                    "ORDER BY c.position ASC, c.collectionId ASC LIMIT ?"
        }

        val rawViews = db.usePrepared(sql) { statement ->
            if (after == null) {
                statement.bindLong(1, LOOKAHEAD_LIMIT)
            } else {
                statement.bindLong(1, after.afterPosition)
                statement.bindLong(2, after.afterPosition)
                statement.bindText(3, after.afterCollectionId.toString())
                statement.bindLong(4, LOOKAHEAD_LIMIT)
            }

            val result = ArrayList<LibraryCollectionView>()
            while (statement.step()) {
                val rowTyped = statement.getLong(13)
                if (rowTyped != 1L) {
                    throw IllegalStateException("Corrupt library_collection row types or constraints")
                }
                val memberCountType = statement.getText(12)
                if (memberCountType != "integer") {
                    throw IllegalStateException("Corrupt memberCount type: $memberCountType")
                }

                val collectionIdStr = statement.getText(0)
                val collectionUuid = parseCanonicalUuid(collectionIdStr)
                val name = statement.getText(1)
                val draftName = statement.getText(2)
                val nameRevision = statement.getLong(3)
                val draftRevision = statement.getLong(4)
                val revision = statement.getLong(5)
                val position = statement.getLong(6)
                val orderRevision = statement.getLong(7)
                val active = statement.getLong(8) == 1L
                val activeRevision = statement.getLong(9)
                val createdAtMillis = statement.getLong(10)
                val memberCount = statement.getLong(11)
                if (memberCount < 0L) throw IllegalStateException("Negative memberCount: $memberCount")

                val row = LibraryCollectionRow(
                    collectionId = collectionIdStr,
                    name = name,
                    draftName = draftName,
                    nameRevision = nameRevision,
                    draftRevision = draftRevision,
                    revision = revision,
                    position = position,
                    orderRevision = orderRevision,
                    active = active,
                    activeRevision = activeRevision,
                    createdAtMillis = createdAtMillis
                )
                val validatedRow = LibraryCollectionStored.validate(row)

                result.add(
                    LibraryCollectionView(
                        stamp = currentStamp,
                        collectionId = collectionUuid,
                        name = validatedRow.name,
                        draftName = validatedRow.draftName,
                        nameRevision = validatedRow.nameRevision,
                        draftRevision = validatedRow.draftRevision,
                        revision = validatedRow.revision,
                        position = validatedRow.position,
                        orderRevision = validatedRow.orderRevision,
                        active = validatedRow.active,
                        activeRevision = validatedRow.activeRevision,
                        createdAtMillis = validatedRow.createdAtMillis,
                        memberCount = memberCount
                    )
                )
            }
            result
        }

        if (rawViews.size > LOOKAHEAD_LIMIT) {
            throw IllegalStateException("Lookahead exceeded limit: ${rawViews.size}")
        }

        if (after != null && rawViews.isNotEmpty()) {
            val first = rawViews[0]
            val firstCmp = if (first.position != after.afterPosition) {
                first.position.compareTo(after.afterPosition)
            } else {
                first.collectionId.toString().compareTo(after.afterCollectionId.toString())
            }
            if (firstCmp <= 0) {
                throw IllegalStateException("First collection item must be strictly greater than cursor anchor: $first <= $after")
            }
        }

        for (i in 1 until rawViews.size) {
            val prev = rawViews[i - 1]
            val curr = rawViews[i]
            val cmp = if (curr.position != prev.position) {
                curr.position.compareTo(prev.position)
            } else {
                curr.collectionId.toString().compareTo(prev.collectionId.toString())
            }
            if (cmp <= 0) {
                throw IllegalStateException("Unordered or duplicate collection rows: $prev vs $curr")
            }
        }

        val items: List<LibraryCollectionView>
        val nextCursor: CollectionListCursor?
        if (rawViews.size > PAGE_LIMIT) {
            items = Collections.unmodifiableList(ArrayList(rawViews.subList(0, PAGE_LIMIT)))
            val lastItem = items.last()
            nextCursor = CollectionListCursor(
                stamp = currentStamp,
                includeInactive = includeInactive,
                afterPosition = lastItem.position,
                afterCollectionId = lastItem.collectionId
            )
        } else {
            items = Collections.unmodifiableList(ArrayList(rawViews))
            nextCursor = null
        }

        return CollectionListRead.Ready(currentStamp, items, nextCursor)
    }

    suspend fun get(
        db: PooledConnection,
        meta: StoreMeta,
        id: UUID
    ): CollectionOneRead {
        val collectionsRevision = LibraryCollectionEpoch.current(db) ?: return CollectionOneRead.Unknown
        val generationUuid = parseCanonicalUuid(meta.generation)
        val currentStamp = CollectionReadStamp(
            generation = generationUuid,
            epoch = meta.epoch,
            storeRevision = meta.revision,
            collectionsRevision = collectionsRevision
        )

        val hasCorruptPresent = db.usePrepared(
            "SELECT 1 FROM library_collection_member WHERE collectionId = ? AND (typeof(present) != 'integer' OR present NOT IN (0, 1)) LIMIT 1"
        ) { statement ->
            statement.bindText(1, id.toString())
            statement.step()
        }
        if (hasCorruptPresent) {
            throw IllegalStateException("Corrupt present flag in library_collection_member")
        }

        val row = LibraryCollectionStored.current(db, id) ?: return CollectionOneRead.NotFound
        val validatedRow = LibraryCollectionStored.validate(row)

        val memberCount = db.usePrepared(
            "SELECT COUNT(*), typeof(COUNT(*)) FROM library_collection_member WHERE collectionId = ? AND present = 1"
        ) { statement ->
            statement.bindText(1, id.toString())
            if (!statement.step()) throw IllegalStateException("COUNT query returned no rows")
            if (statement.getText(1) != "integer") throw IllegalStateException("COUNT query returned non-integer: ${statement.getText(1)}")
            val count = statement.getLong(0)
            if (count < 0L) throw IllegalStateException("Negative memberCount: $count")
            if (statement.step()) throw IllegalStateException("COUNT query returned multiple rows")
            count
        }

        val view = LibraryCollectionView(
            stamp = currentStamp,
            collectionId = id,
            name = validatedRow.name,
            draftName = validatedRow.draftName,
            nameRevision = validatedRow.nameRevision,
            draftRevision = validatedRow.draftRevision,
            revision = validatedRow.revision,
            position = validatedRow.position,
            orderRevision = validatedRow.orderRevision,
            active = validatedRow.active,
            activeRevision = validatedRow.activeRevision,
            createdAtMillis = validatedRow.createdAtMillis,
            memberCount = memberCount
        )

        return CollectionOneRead.Ready(view)
    }

    suspend fun members(
        db: PooledConnection,
        meta: StoreMeta,
        expected: LibraryCollectionView,
        after: CollectionMemberCursor? = null
    ): CollectionMembersRead {
        val collectionsRevision = LibraryCollectionEpoch.current(db) ?: return CollectionMembersRead.Unknown
        val generationUuid = parseCanonicalUuid(meta.generation)
        val currentStamp = CollectionReadStamp(
            generation = generationUuid,
            epoch = meta.epoch,
            storeRevision = meta.revision,
            collectionsRevision = collectionsRevision
        )

        if (expected.stamp != currentStamp) {
            return CollectionMembersRead.Changed
        }

        val currentRow = LibraryCollectionStored.current(db, expected.collectionId) ?: return CollectionMembersRead.Changed
        val validatedRow = LibraryCollectionStored.validate(currentRow)
        if (validatedRow.revision != expected.revision ||
            validatedRow.active != expected.active ||
            validatedRow.activeRevision != expected.activeRevision ||
            validatedRow.createdAtMillis != expected.createdAtMillis ||
            validatedRow.position != expected.position ||
            validatedRow.orderRevision != expected.orderRevision ||
            validatedRow.nameRevision != expected.nameRevision ||
            validatedRow.draftRevision != expected.draftRevision ||
            validatedRow.name != expected.name ||
            validatedRow.draftName != expected.draftName) {
            return CollectionMembersRead.Changed
        }

        // Guard query-filter flags for this collection before reading members or counts
        val hasCorruptPresent = db.usePrepared(
            "SELECT 1 FROM library_collection_member WHERE collectionId = ? AND (typeof(present) != 'integer' OR present NOT IN (0, 1)) LIMIT 1"
        ) { statement ->
            statement.bindText(1, expected.collectionId.toString())
            statement.step()
        }
        if (hasCorruptPresent) {
            throw IllegalStateException("Corrupt present flag in library_collection_member")
        }

        val hasCorruptTombstoned = db.usePrepared(
            "SELECT 1 FROM library_collection_member m JOIN game_identity g ON g.gameId = m.gameId " +
                "WHERE m.collectionId = ? AND (typeof(g.tombstoned) != 'integer' OR g.tombstoned NOT IN (0, 1)) LIMIT 1"
        ) { statement ->
            statement.bindText(1, expected.collectionId.toString())
            statement.step()
        }
        if (hasCorruptTombstoned) {
            throw IllegalStateException("Corrupt tombstoned flag in game_identity")
        }

        val totalMemberCount = db.usePrepared(
            "SELECT COUNT(*), typeof(COUNT(*)) FROM library_collection_member WHERE collectionId = ? AND present = 1"
        ) { statement ->
            statement.bindText(1, expected.collectionId.toString())
            if (!statement.step()) throw IllegalStateException("COUNT query returned no rows")
            if (statement.getText(1) != "integer") throw IllegalStateException("COUNT query returned non-integer: ${statement.getText(1)}")
            val count = statement.getLong(0)
            if (count < 0L) throw IllegalStateException("Negative memberCount: $count")
            if (statement.step()) throw IllegalStateException("COUNT query returned multiple rows")
            count
        }

        if (totalMemberCount != expected.memberCount) {
            return CollectionMembersRead.Changed
        }

        if (after != null) {
            if (after.stamp != currentStamp || after.collectionId != expected.collectionId) {
                return CollectionMembersRead.Changed
            }
        }

        val sql = if (after == null) {
            "SELECT m.gameId, m.identityLinkRevision, m.revision, m.present, " +
                "g.gameId, g.kind, g.canonicalGameId, g.linkRevision, g.tombstoned, " +
                "CASE WHEN (" +
                "typeof(m.gameId) = 'text' AND length(CAST(m.gameId AS BLOB)) = 36 AND m.gameId GLOB '$UUID_GLOB' " +
                "AND typeof(m.identityLinkRevision) = 'integer' AND m.identityLinkRevision > 0 " +
                "AND typeof(m.revision) = 'integer' AND m.revision > 0 " +
                "AND typeof(m.present) = 'integer' AND m.present = 1" +
                ") THEN 1 ELSE 0 END AS memberTyped, " +
                "CASE WHEN g.gameId IS NULL THEN (" +
                "CASE WHEN g.kind IS NULL AND g.canonicalGameId IS NULL AND g.linkRevision IS NULL AND g.tombstoned IS NULL THEN 1 ELSE 0 END" +
                ") ELSE (" +
                "CASE WHEN (" +
                "typeof(g.gameId) = 'text' AND length(CAST(g.gameId AS BLOB)) = 36 AND g.gameId GLOB '$UUID_GLOB' " +
                "AND typeof(g.kind) = 'text' AND length(CAST(g.kind AS BLOB)) > 0 AND length(CAST(g.kind AS BLOB)) <= 64 " +
                "AND (g.canonicalGameId IS NULL OR (typeof(g.canonicalGameId) = 'text' AND length(CAST(g.canonicalGameId AS BLOB)) = 36 AND g.canonicalGameId GLOB '$UUID_GLOB')) " +
                "AND typeof(g.linkRevision) = 'integer' AND g.linkRevision > 0 " +
                "AND typeof(g.tombstoned) = 'integer' AND g.tombstoned IN (0, 1)" +
                ") THEN 2 ELSE 0 END" +
                ") END AS identityTyped " +
                "FROM library_collection_member m " +
                "LEFT JOIN game_identity g ON g.gameId = m.gameId " +
                "WHERE m.collectionId = ? AND m.present = 1 " +
                "ORDER BY m.gameId ASC LIMIT ?"
        } else {
            "SELECT m.gameId, m.identityLinkRevision, m.revision, m.present, " +
                "g.gameId, g.kind, g.canonicalGameId, g.linkRevision, g.tombstoned, " +
                "CASE WHEN (" +
                "typeof(m.gameId) = 'text' AND length(CAST(m.gameId AS BLOB)) = 36 AND m.gameId GLOB '$UUID_GLOB' " +
                "AND typeof(m.identityLinkRevision) = 'integer' AND m.identityLinkRevision > 0 " +
                "AND typeof(m.revision) = 'integer' AND m.revision > 0 " +
                "AND typeof(m.present) = 'integer' AND m.present = 1" +
                ") THEN 1 ELSE 0 END AS memberTyped, " +
                "CASE WHEN g.gameId IS NULL THEN (" +
                "CASE WHEN g.kind IS NULL AND g.canonicalGameId IS NULL AND g.linkRevision IS NULL AND g.tombstoned IS NULL THEN 1 ELSE 0 END" +
                ") ELSE (" +
                "CASE WHEN (" +
                "typeof(g.gameId) = 'text' AND length(CAST(g.gameId AS BLOB)) = 36 AND g.gameId GLOB '$UUID_GLOB' " +
                "AND typeof(g.kind) = 'text' AND length(CAST(g.kind AS BLOB)) > 0 AND length(CAST(g.kind AS BLOB)) <= 64 " +
                "AND (g.canonicalGameId IS NULL OR (typeof(g.canonicalGameId) = 'text' AND length(CAST(g.canonicalGameId AS BLOB)) = 36 AND g.canonicalGameId GLOB '$UUID_GLOB')) " +
                "AND typeof(g.linkRevision) = 'integer' AND g.linkRevision > 0 " +
                "AND typeof(g.tombstoned) = 'integer' AND g.tombstoned IN (0, 1)" +
                ") THEN 2 ELSE 0 END" +
                ") END AS identityTyped " +
                "FROM library_collection_member m " +
                "LEFT JOIN game_identity g ON g.gameId = m.gameId " +
                "WHERE m.collectionId = ? AND m.present = 1 AND m.gameId > ? " +
                "ORDER BY m.gameId ASC LIMIT ?"
        }

        val rawMembers = db.usePrepared(sql) { statement ->
            if (after == null) {
                statement.bindText(1, expected.collectionId.toString())
                statement.bindLong(2, LOOKAHEAD_LIMIT)
            } else {
                statement.bindText(1, expected.collectionId.toString())
                statement.bindText(2, after.afterGameId.toString())
                statement.bindLong(3, LOOKAHEAD_LIMIT)
            }

            val result = ArrayList<LibraryCollectionMember>()
            while (statement.step()) {
                val memberTyped = statement.getLong(9)
                if (memberTyped != 1L) {
                    throw IllegalStateException("Corrupt library_collection_member row types or values")
                }
                val identityTyped = statement.getLong(10)
                if (identityTyped == 0L) {
                    throw IllegalStateException("Corrupt game_identity row types or values")
                }

                val gameIdStr = statement.getText(0)
                val gameUuid = parseCanonicalUuid(gameIdStr)
                val identityLinkRevision = statement.getLong(1)
                val revision = statement.getLong(2)
                val present = statement.getLong(3) == 1L

                val memberRow = LibraryCollectionMemberRow(
                    collectionId = expected.collectionId.toString(),
                    gameId = gameIdStr,
                    identityLinkRevision = identityLinkRevision,
                    present = present,
                    revision = revision
                )
                val validatedMember = LibraryCollectionStored.validate(memberRow)

                val identity = if (identityTyped == 1L) {
                    CollectionMemberIdentity.MISSING
                } else {
                    val kind = statement.getText(5)
                    val canonicalGameIdStr = if (statement.isNull(6)) null else statement.getText(6)
                    val canonicalGameId = canonicalGameIdStr?.let { parseCanonicalUuid(it) }
                    val linkRevision = statement.getLong(7)
                    val tombstoned = statement.getLong(8) == 1L

                    when {
                        tombstoned -> CollectionMemberIdentity.TOMBSTONED
                        kind != "local_library" -> CollectionMemberIdentity.UNSUPPORTED
                        canonicalGameId != null || linkRevision != validatedMember.identityLinkRevision -> CollectionMemberIdentity.RELINKED
                        else -> CollectionMemberIdentity.STABLE
                    }
                }

                result.add(
                    LibraryCollectionMember(
                        gameId = gameUuid,
                        identityLinkRevision = validatedMember.identityLinkRevision,
                        revision = validatedMember.revision,
                        identity = identity
                    )
                )
            }
            result
        }

        if (rawMembers.size > LOOKAHEAD_LIMIT) {
            throw IllegalStateException("Lookahead exceeded limit: ${rawMembers.size}")
        }

        if (after != null && rawMembers.isNotEmpty()) {
            if (rawMembers[0].gameId.toString() <= after.afterGameId.toString()) {
                throw IllegalStateException("First member must be strictly greater than cursor anchor: ${rawMembers[0].gameId} <= ${after.afterGameId}")
            }
        }

        for (i in 1 until rawMembers.size) {
            val prev = rawMembers[i - 1]
            val curr = rawMembers[i]
            if (curr.gameId.toString() <= prev.gameId.toString()) {
                throw IllegalStateException("Unordered or duplicate member rows: ${prev.gameId} vs ${curr.gameId}")
            }
        }

        if (totalMemberCount < rawMembers.size) {
            throw IllegalStateException("Inconsistent totalMemberCount: $totalMemberCount < ${rawMembers.size}")
        }

        val items: List<LibraryCollectionMember>
        val nextCursor: CollectionMemberCursor?
        if (rawMembers.size > PAGE_LIMIT) {
            items = Collections.unmodifiableList(ArrayList(rawMembers.subList(0, PAGE_LIMIT)))
            val lastItem = items.last()
            nextCursor = CollectionMemberCursor(
                stamp = currentStamp,
                collectionId = expected.collectionId,
                afterGameId = lastItem.gameId
            )
        } else {
            items = Collections.unmodifiableList(ArrayList(rawMembers))
            nextCursor = null
        }

        return CollectionMembersRead.Ready(
            stamp = currentStamp,
            collectionId = expected.collectionId,
            memberCount = totalMemberCount,
            items = items,
            next = nextCursor
        )
    }
}
