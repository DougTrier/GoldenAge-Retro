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
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.number
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.text

/** One explicit bounded page copy. Retain this exact command when its acknowledgment is uncertain. */
data class LibrarySelectionCopy(val operationId: UUID, val expected: LibrarySelectionSnapshot,
    val capture: LibraryCapturedSnapshot, val after: LibraryCaptureCursor? = null) {
    internal fun digest(): String {
        val spec = expected.context.encoded()
        require(expected.epoch > 0 && expected.revision >= 0 && expected.selectedCount in 0..LibrarySelectionRows.MAX_TARGETS)
        require(expected.context == capture.context && expected.generation == capture.generation &&
            capture.state == LibraryCaptureState.Ready && capture.failure == null &&
            capture.expectedCount == capture.capturedCount && (after == null || after.snapshotId == capture.snapshotId))
        val bytes = ByteArrayOutputStream().also { buffer -> DataOutputStream(buffer).use { out ->
            out.writeInt(1); out.writeUTF("selection-copy")
            out.writeUTF(operationId.toString()); out.writeUTF(expected.generation.toString()); out.writeLong(expected.epoch)
            out.writeUTF(expected.context.id.toString()); out.writeInt(spec.size); out.write(spec)
            out.writeLong(expected.revision); out.writeLong(expected.selectedCount)
            out.writeUTF(capture.operationId.toString()); out.writeUTF(capture.snapshotId.toString())
            out.writeLong(capture.epoch); out.writeLong(capture.expectedCount); out.writeLong(capture.visitedCount)
            out.writeUTF(after?.afterGameId?.toString().orEmpty())
        } }.toByteArray()
        return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}

/** Bounded UI membership and sealed page copy; no Library query clocks or Favorite values change. */
internal object LibrarySelectionCopyRows {
    suspend fun visible(db: PooledConnection, meta: StoreMeta, expected: LibrarySelectionSnapshot,
        ids: List<UUID>): Set<UUID> {
        check(LibrarySelectionRows.snapshot(db, meta, expected.context) == expected)
        require(ids.size <= 144 && ids.distinct().size == ids.size)
        if (ids.isEmpty()) return emptySet()
        val found = ObservedOutcomeRows(db, currentCoroutineContext()).read("library_selection_target",
            listOf(text("gameId", 36), number("identityLinkRevision")),
            "contextId=? AND gameId IN (${ids.joinToString(",") { "?" }})",
            listOf(expected.context.id.toString()) + ids.map(UUID::toString), ids.size)
        return found.map { row ->
            check(row.number(1) > 0)
            UUID.fromString(row.text(0)).also { check(it.toString() == row.text(0) && it in ids) }
        }.toSet().also { check(it.size == found.size) }
    }

    suspend fun copy(db: PooledConnection, meta: StoreMeta, command: LibrarySelectionCopy,
        digest: String, mutate: Boolean): LibrarySelectionResult {
        val old = LibrarySelectionRows.snapshot(db, meta, command.expected.context)
        if (old.generation != command.expected.generation || old.epoch != command.expected.epoch)
            return LibrarySelectionResult.Conflict(old)
        LibrarySelectionRows.known(db, old, command.operationId, digest)?.let { return it }
        if (!mutate) return LibrarySelectionResult.Unknown(command.operationId)
        if (old != command.expected) return LibrarySelectionResult.Conflict(old)
        if (!LibraryCaptureRows.permitsForwardTargets(db, command.capture.operationId))
            return LibrarySelectionResult.InvalidCommand
        val page = LibraryCaptureRows.page(db, meta, command.capture, command.after)
        if (page.targets.isEmpty()) return LibrarySelectionResult.InvalidCommand
        val sequence = LibrarySelectionRows.sequence(db)
        if (old.revision == Long.MAX_VALUE || sequence == Long.MAX_VALUE) return LibrarySelectionResult.RevisionExhausted
        val ids = page.targets.map { it.gameId }
        val existing = visible(db, meta, old, ids)
        if (!LibrarySelectionRows.capacity(db, old, (ids.size-existing.size).toLong())) return LibrarySelectionResult.Capacity
        val revision = old.revision + 1
        LibraryProjectionQueries.execute(db, "INSERT INTO library_selection_context VALUES (?,?,?,?) " +
            "ON CONFLICT(contextId) DO UPDATE SET revision=excluded.revision",
            listOf(old.context.id.toString(), old.context.specification, revision, 128L + old.context.encoded().size))
        // Existing explicit selections retain their original link; a bulk copy must not silently rebase one. Only the
        // page's new picks are written: an already selected game is no change, and writing it again refused the whole
        // page as uncertain, stopping Select all (found 2026-10-10; INV-423).
        for (target in page.targets) if (target.gameId !in existing) LibraryProjectionQueries.execute(db,
            "INSERT INTO library_selection_target VALUES (?,?,?) ON CONFLICT(contextId,gameId) DO NOTHING",
            listOf(old.context.id.toString(), target.gameId.toString(), target.identityLinkRevision))
        LibraryProjectionQueries.execute(db, "INSERT INTO library_selection_receipt VALUES (?,?,?,?,?)",
            listOf(command.operationId.toString(), old.context.id.toString(), digest, revision, sequence+1))
        db.usePrepared("DELETE FROM library_selection_receipt WHERE sequence<=?") {
            it.bindLong(1, sequence+1-128); it.step()
        }
        val result = LibrarySelectionRows.snapshot(db, meta, old.context)
        check(result.revision == revision && result.selectedCount == old.selectedCount + ids.size - existing.size)
        return LibrarySelectionResult.Durable(result, command.operationId)
    }
}
