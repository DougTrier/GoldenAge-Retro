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
import androidx.room.ForeignKey
import androidx.room.PooledConnection
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(tableName = "library_selection_context")
internal data class LibrarySelectionContextRow(@PrimaryKey val contextId: String, val specification: String,
    val revision: Long, val encodedBytes: Long)

@Entity(tableName = "library_selection_target", primaryKeys = ["contextId", "gameId"], foreignKeys = [
    ForeignKey(entity = LibrarySelectionContextRow::class, parentColumns = ["contextId"], childColumns = ["contextId"],
        onDelete = ForeignKey.RESTRICT)])
internal data class LibrarySelectionTargetRow(val contextId: String, val gameId: String, val identityLinkRevision: Long)

@Entity(tableName = "library_selection_receipt")
internal data class LibrarySelectionReceiptRow(@PrimaryKey val operationId: String, val contextId: String,
    val digest: String, val resultRevision: Long, val sequence: Long)

/** Selection bookkeeping has its own revisions; it must never advance library membership/query clocks. */
internal object LibrarySelectionRows {
    const val PAGE_SIZE = 48
    private const val RECEIPTS = 128L
    private const val MAX_ENCODED_BYTES = 16L * 1024 * 1024
    private const val CONTEXT_BYTES = 128L
    private const val TARGET_BYTES = 96L
    internal const val MAX_TARGETS = MAX_ENCODED_BYTES / TARGET_BYTES
    private val digestPattern = Regex("[0-9a-f]{64}")

    suspend fun snapshot(db: PooledConnection, meta: StoreMeta,
        context: LibrarySelectionContext): LibrarySelectionSnapshot {
        val specification = context.encoded()
        val generation = canonicalUuid(meta.generation)
        check(meta.epoch > 0)
        val revision = db.usePrepared("SELECT specification,revision,encodedBytes,length(CAST(specification AS BLOB))," +
            "typeof(specification),typeof(revision),typeof(encodedBytes) FROM library_selection_context WHERE contextId=?") {
            it.bindText(1, context.id.toString())
            if (!it.step()) 0L else {
                check(it.getText(4) == "text" && it.getLong(3) in 1..LibrarySelectionContext.MAX_SPEC_BYTES)
                check(it.getText(5) == "integer" && it.getText(6) == "integer")
                check(it.getText(0) == context.specification)
                check(it.getLong(2) == CONTEXT_BYTES + specification.size)
                it.getLong(1).also { value -> check(value > 0 && !it.step()) }
            }
        }
        val count = count(db, "library_selection_target", "contextId=?", context.id.toString())
        check(count in 0..MAX_TARGETS && (revision > 0 || count == 0L))
        return LibrarySelectionSnapshot(generation, meta.epoch, context, revision, count)
    }

    suspend fun page(db: PooledConnection, meta: StoreMeta, expected: LibrarySelectionSnapshot,
        after: UUID?): LibrarySelectionPage {
        val current = snapshot(db, meta, expected.context)
        check(current == expected) { "Library selection changed; refresh this draft" }
        val targets = db.usePrepared("SELECT t.gameId,t.identityLinkRevision,typeof(t.gameId),length(t.gameId)," +
            "typeof(t.identityLinkRevision),i.kind,i.canonicalGameId,i.linkRevision,i.tombstoned," +
            "typeof(i.linkRevision),typeof(i.tombstoned),length(i.kind),typeof(i.kind)," +
            "length(i.canonicalGameId),typeof(i.canonicalGameId),i.gameId FROM library_selection_target t " +
            "LEFT JOIN game_identity i ON i.gameId=t.gameId WHERE t.contextId=? " +
            (if (after == null) "" else "AND t.gameId>? ") + "ORDER BY t.gameId LIMIT ?") {
            it.bindText(1, current.context.id.toString())
            var argument = 2
            if (after != null) it.bindText(argument++, after.toString())
            it.bindLong(argument, (PAGE_SIZE + 1).toLong())
            buildList {
                while (it.step()) {
                    check(it.getText(2) == "text" && it.getLong(3) == 36L)
                    check(it.getText(4) == "integer" && it.getLong(1) > 0)
                    val id = canonicalUuid(it.getText(0))
                    val link = it.getLong(1)
                    val identity = if (it.isNull(15)) LibrarySelectionIdentity.Missing else {
                        check(it.getText(9) == "integer" && it.getLong(7) > 0 &&
                            it.getText(10) == "integer" && it.getLong(8) in 0..1)
                        check(it.getText(12) == "text" && it.getLong(11) in 1..64)
                        check(it.isNull(6) || it.getText(14) == "text" && it.getLong(13) == 36L)
                        if (!it.isNull(6)) canonicalUuid(it.getText(6))
                        if (it.getLong(8) != 0L) LibrarySelectionIdentity.Missing
                        else if (it.getText(5) !in listOf("local_library", "provider_library") || !it.isNull(6) || it.getLong(7) != link)
                            LibrarySelectionIdentity.Relinked else LibrarySelectionIdentity.Current
                    }
                    add(LibrarySelectedGame(id, link, identity))
                }
            }
        }
        // The typed provider boundary checks original birth/guards too; a kind string alone is not authority.
        val checked = targets.map { target ->
            if (target.identity == LibrarySelectionIdentity.Current &&
                UnifiedLibraryGameAdmission.canonicalLink(db, target.gameId) != target.identityLinkRevision)
                target.copy(identity = LibrarySelectionIdentity.Relinked) else target
        }
        val shown = checked.take(PAGE_SIZE)
        val next = if (targets.size > PAGE_SIZE) LibrarySelectionCursor(current, shown.last().gameId) else null
        return LibrarySelectionPage(current, shown, next)
    }

    suspend fun resolve(db: PooledConnection, meta: StoreMeta, command: LibrarySelectionCommand,
        digest: String): LibrarySelectionResult {
        val current = snapshot(db, meta, command.expected.context)
        if (!sameStore(current, command.expected)) return LibrarySelectionResult.Conflict(current)
        return known(db, current, command.operationId, digest) ?: LibrarySelectionResult.Unknown(command.operationId)
    }

    suspend fun edit(db: PooledConnection, meta: StoreMeta, command: LibrarySelectionCommand,
        digest: String): LibrarySelectionResult {
        val current = snapshot(db, meta, command.expected.context)
        if (!sameStore(current, command.expected)) return LibrarySelectionResult.Conflict(current)
        known(db, current, command.operationId, digest)?.let { return it }
        if (current != command.expected) return LibrarySelectionResult.Conflict(current)
        if (current.revision == Long.MAX_VALUE) return LibrarySelectionResult.RevisionExhausted
        if (command.action == LibrarySelectionAction.Select && !eligible(db, meta, command))
            return LibrarySelectionResult.IdentityChanged
        val sequence = sequence(db)
        if (sequence == Long.MAX_VALUE) return LibrarySelectionResult.RevisionExhausted
        if (!hasCapacity(db, current, command)) return LibrarySelectionResult.Capacity
        val revision = current.revision + 1
        val context = current.context
        val parameters = listOf(context.id.toString(), context.specification, revision,
            CONTEXT_BYTES + context.encoded().size)
        LibraryProjectionQueries.execute(db, "INSERT INTO library_selection_context VALUES (?,?,?,?) " +
            "ON CONFLICT(contextId) DO UPDATE SET revision=excluded.revision", parameters)
        when (command.action) {
            LibrarySelectionAction.Select -> LibraryProjectionQueries.execute(db,
                "INSERT INTO library_selection_target VALUES (?,?,?) ON CONFLICT(contextId,gameId) " +
                    "DO UPDATE SET identityLinkRevision=excluded.identityLinkRevision",
                listOf(context.id.toString(), requireNotNull(command.gameId).toString(),
                    requireNotNull(command.identityLinkRevision)))
            LibrarySelectionAction.Unselect -> LibraryProjectionQueries.execute(db,
                "DELETE FROM library_selection_target WHERE contextId=? AND gameId=?",
                listOf(context.id.toString(), requireNotNull(command.gameId).toString()))
            // Every pick, however many (none included): the one-row check of execute refused all but exactly one, so
            // Clear was reported uncertain (found 2026-10-10; INV-424). The empty result is checked below.
            LibrarySelectionAction.Clear -> db.usePrepared("DELETE FROM library_selection_target WHERE contextId=?") {
                it.bindText(1, context.id.toString()); it.step()
            }
        }
        LibraryProjectionQueries.execute(db, "INSERT INTO library_selection_receipt VALUES (?,?,?,?,?)",
            listOf(command.operationId.toString(), context.id.toString(), digest, revision, sequence + 1))
        db.usePrepared("DELETE FROM library_selection_receipt WHERE sequence<=?") {
            it.bindLong(1, sequence + 1 - RECEIPTS); it.step()
        }
        val after = snapshot(db, meta, context)
        check(after.revision == revision)
        check(command.action != LibrarySelectionAction.Clear || after.selectedCount == 0L)
        return LibrarySelectionResult.Durable(after, command.operationId)
    }

    private fun sameStore(current: LibrarySelectionSnapshot, expected: LibrarySelectionSnapshot): Boolean =
        current.generation == expected.generation && current.epoch == expected.epoch

    internal suspend fun known(db: PooledConnection, current: LibrarySelectionSnapshot, operation: UUID,
        digest: String): LibrarySelectionResult? = db.usePrepared("SELECT contextId,digest,resultRevision," +
            "length(contextId),length(digest),typeof(contextId),typeof(digest),typeof(resultRevision) " +
            "FROM library_selection_receipt WHERE operationId=?") {
        it.bindText(1, operation.toString())
        if (!it.step()) null else {
            check(it.getText(5) == "text" && it.getLong(3) == 36L &&
                it.getText(6) == "text" && it.getLong(4) == 64L && it.getText(7) == "integer")
            val context = canonicalUuid(it.getText(0))
            val savedDigest = it.getText(1).also { value -> check(digestPattern.matches(value)) }
            val revision = it.getLong(2).also { value -> check(value > 0 && !it.step()) }
            if (context != current.context.id || savedDigest != digest) LibrarySelectionResult.OperationIdReused
            else if (revision != current.revision) LibrarySelectionResult.Superseded(current)
            else LibrarySelectionResult.Durable(current, operation)
        }
    }

    private suspend fun eligible(db: PooledConnection, meta: StoreMeta, command: LibrarySelectionCommand): Boolean {
        val id = requireNotNull(command.gameId)
        if (UnifiedLibraryGameAdmission.canonicalLink(db, id) != command.identityLinkRevision) return false
        // New unified selections and every provider-born identity require current publication. Historical local
        // drafts keep their original contract; an old logical context cannot bypass provider admission.
        val provider = db.usePrepared("SELECT kind FROM game_identity WHERE gameId=?") {
            it.bindText(1, id.toString()); check(it.step()); it.getText(0) == "provider_library"
        }
        return !provider && !LibraryGameQuery.isUnifiedSpecification(command.expected.context.specification) ||
            UnifiedLibraryGameAdmission.published(db, meta, id)
    }

    /** Encoded-record guard only. SQLite physical growth and whole bulk/Undo reservations are separate obligations. */
    private suspend fun hasCapacity(db: PooledConnection, current: LibrarySelectionSnapshot,
        command: LibrarySelectionCommand): Boolean {
        if (command.action != LibrarySelectionAction.Select && current.revision > 0) return true
        val existing = if (command.gameId == null) 0L else count(db, "library_selection_target",
            "contextId=? AND gameId=?", current.context.id.toString(), command.gameId.toString())
        check(existing in 0..1)
        return capacity(db, current, if (command.action == LibrarySelectionAction.Select && existing == 0L) 1 else 0)
    }

    internal suspend fun capacity(db: PooledConnection, current: LibrarySelectionSnapshot, additions: Long): Boolean {
        require(additions in 0..PAGE_SIZE)
        val bytes = db.usePrepared("SELECT coalesce(sum(encodedBytes),0),typeof(coalesce(sum(encodedBytes),0))," +
            "count(CASE WHEN typeof(contextId)!='text' OR length(contextId)!=36 OR " +
            "typeof(specification)!='text' OR length(CAST(specification AS BLOB)) NOT BETWEEN 1 AND 4096 OR " +
            "typeof(revision)!='integer' OR revision<=0 OR typeof(encodedBytes)!='integer' OR " +
            "encodedBytes!=128+length(CAST(specification AS BLOB)) THEN 1 END) " +
            "FROM library_selection_context") {
            check(it.step() && it.getText(1) == "integer" && it.getLong(2) == 0L)
            it.getLong(0).also { value -> check(value >= 0 && !it.step()) }
        }
        val targets = count(db, "library_selection_target", "1=1", null)
        check(targets in 0..MAX_TARGETS)
        val newContext = if (current.revision == 0L) CONTEXT_BYTES + current.context.encoded().size else 0L
        val newTarget = additions * TARGET_BYTES
        return bytes <= MAX_ENCODED_BYTES &&
            bytes + targets * TARGET_BYTES + newContext + newTarget <= MAX_ENCODED_BYTES
    }

    internal suspend fun sequence(db: PooledConnection): Long = db.usePrepared(
        "SELECT coalesce(max(sequence),0),typeof(coalesce(max(sequence),0)) FROM library_selection_receipt") {
        check(it.step() && it.getText(1) == "integer")
        it.getLong(0).also { value -> check(value >= 0 && !it.step()) }
    }

    private suspend fun count(db: PooledConnection, table: String, where: String, vararg bindings: String?): Long =
        db.usePrepared("SELECT count(*) FROM $table WHERE $where") {
            bindings.filterNotNull().forEachIndexed { index, value -> it.bindText(index + 1, value) }
            check(it.step()); it.getLong(0).also { value -> check(value >= 0 && !it.step()) }
        }

    private fun canonicalUuid(text: String): UUID = UUID.fromString(text).also { check(it.toString() == text) }
}
