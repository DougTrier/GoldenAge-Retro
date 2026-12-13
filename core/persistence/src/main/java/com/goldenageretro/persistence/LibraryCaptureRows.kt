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
import androidx.room.Index
import androidx.room.PooledConnection
import androidx.room.PrimaryKey
import androidx.sqlite.SQLiteStatement
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.text as textColumn
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.number as numberColumn

@Entity(tableName = "library_capture_job", indices = [Index(value = ["snapshotId"], unique = true)])
internal data class LibraryCaptureJobRow(@PrimaryKey val operationId: String, val snapshotId: String,
    val generation: String, val epoch: Long, val contextId: String, val specification: String,
    val requestIdentity: String, val digest: String, val state: String, val expectedCount: Long,
    val reservedBytes: Long, val capturedCount: Long, val visitedCount: Long, val afterGameId: String?,
    val createdAtMillis: Long, val failure: String?)

@Entity(tableName = "library_capture_target", primaryKeys = ["operationId", "gameId"], foreignKeys = [
    ForeignKey(entity = LibraryCaptureJobRow::class, parentColumns = ["operationId"], childColumns = ["operationId"],
        onDelete = ForeignKey.RESTRICT)])
internal data class LibraryCaptureTargetRow(val operationId: String, val gameId: String,
    val identityLinkRevision: Long, val eligibleAtCapture: Boolean, val favoriteAtCapture: Boolean?,
    val favoriteRevision: Long)

/** Only called in the existing qualified writer. Capture records never change a Library guarded clock. */
internal object LibraryCaptureRows {
    private const val MAX_BYTES = 16L * 1024 * 1024
    private const val MAX_HEADER_BYTES = 20L * 1024
    private const val TARGET_BYTES = 128L
    private const val HEADER_BYTES = 512L
    internal const val MAX_JOBS = 50
    private const val MAX_IDENTITY_BYTES = 12_288L
    private const val CAPTURE_BATCH_LIMIT = 200
    internal const val MAX_TARGETS = (MAX_BYTES - MAX_HEADER_BYTES) / TARGET_BYTES
    private val digestPattern = Regex("[0-9a-f]{64}")
    data class Admission(val created: Boolean, val result: LibraryCaptureResult)

    private data class Stored(val snapshot: LibraryCapturedSnapshot, val identity: String, val digest: String,
        val reservedBytes: Long, val after: UUID?, val created: Long)

    suspend fun resolve(db: PooledConnection, meta: StoreMeta, command: LibraryCaptureCommand,
        digest: String): LibraryCaptureResult {
        if (meta.generation != command.expected.generation.toString() || meta.epoch != command.expected.epoch)
            return LibraryCaptureResult.Changed
        val retired = LibraryCaptureRetirement.start(db, meta, command, digest)
        if (retired != LibraryCaptureResult.NotRecorded) return retired
        val row = read(db, command.operationId) ?: return LibraryCaptureResult.NotRecorded
        if (row.identity != command.identity() || row.digest != digest) return LibraryCaptureResult.OperationIdReused
        check(row.snapshot.generation == command.expected.generation && row.snapshot.epoch == command.expected.epoch &&
            row.snapshot.context == command.expected.context && row.snapshot.expectedCount == command.matchCount)
        val visitLimit = if (command.mode == LibraryCaptureMode.Selected) command.expected.selectedCount
            else command.unified?.totals?.games ?: command.displayed.summary.visibleCount
        check(row.snapshot.visitedCount <= visitLimit)
        return LibraryCaptureResult.Recorded(row.snapshot)
    }

    suspend fun admit(db: PooledConnection, meta: StoreMeta, command: LibraryCaptureCommand,
        digest: String, now: Long): Admission {
        val known = resolve(db, meta, command, digest)
        if (known != LibraryCaptureResult.NotRecorded) return Admission(false, known)
        if (LibrarySelectionRows.snapshot(db, meta, command.expected.context) != command.expected)
            return Admission(false, LibraryCaptureResult.Changed)
        if (command.unified != null) {
            try { LibraryUnifiedCapture.verify(db, meta, command, ownedWrites = 0) }
            catch (changed: LibraryCaptureRejected) {
                if (changed.reason != LibraryCaptureFailure.Changed) throw changed
                return Admission(false, LibraryCaptureResult.Changed)
            }
        } else {
            val change = (LibraryChangeStamps.read(db, meta) as? LibraryChangeRead.Current)?.stamp
                ?: return Admission(false, LibraryCaptureResult.Changed)
            if (change.against(command.displayed.change) == LibraryChange.Changed)
                return Admission(false, LibraryCaptureResult.Changed)
        }
        val identity = command.identity()
        check(now > 0 && identity.toByteArray(Charsets.UTF_8).size <= MAX_IDENTITY_BYTES)
        val reserved = reservation(command.query.specification, identity, command.matchCount)
        val rows = db.usePrepared("SELECT CASE WHEN typeof(operationId)='text' AND " +
            "length(CAST(operationId AS BLOB))=36 THEN operationId ELSE NULL END " +
            "FROM library_capture_job ORDER BY operationId LIMIT ?") { sql ->
            sql.bindLong(1, (MAX_JOBS + 1).toLong())
            buildList { while (sql.step()) { check(size <= MAX_JOBS); add(uuid(sql, 0)) } }
        }
        check(rows.size <= MAX_JOBS)
        val used = rows.fold(0L) { bytes, id -> Math.addExact(bytes, checkNotNull(read(db, id)).reservedBytes) }
        if (rows.size == MAX_JOBS || reserved > MAX_BYTES - used)
            return Admission(false, LibraryCaptureResult.Capacity)
        val snapshotId = UUID.randomUUID()
        db.usePrepared("INSERT INTO library_capture_job VALUES (?,?,?,?,?,?,?,?,'Capturing',?,?,0,0,NULL,?,NULL)") {
            it.bindText(1, command.operationId.toString()); it.bindText(2, snapshotId.toString())
            it.bindText(3, meta.generation); it.bindLong(4, meta.epoch)
            it.bindText(5, command.expected.context.id.toString()); it.bindText(6, command.query.specification)
            it.bindText(7, identity); it.bindText(8, digest); it.bindLong(9, command.matchCount)
            it.bindLong(10, reserved); it.bindLong(11, now); it.step()
        }
        advance(db, meta)
        val row = owned(db, meta, command, digest, snapshotId)
        check(row.snapshot.state == LibraryCaptureState.Capturing && row.snapshot.capturedCount == 0L &&
            row.snapshot.visitedCount == 0L && row.after == null)
        return Admission(true, LibraryCaptureResult.Recorded(row.snapshot))
    }

    suspend fun append(db: PooledConnection, meta: StoreMeta, command: LibraryCaptureCommand, digest: String,
        snapshotId: UUID, targets: List<LibraryCapturedTarget>, visited: Long, after: UUID?): LibraryCapturedSnapshot {
        val row = owned(db, meta, command, digest, snapshotId)
        check(row.snapshot.state == LibraryCaptureState.Capturing && after != null)
        val delta = visited - row.snapshot.visitedCount
        check(delta in 1..LibraryCaptureEnumeration.PAGE_SIZE && targets.size <= delta)
        check(row.after == null || after.toString() > row.after.toString())
        val count = Math.addExact(row.snapshot.capturedCount, targets.size.toLong())
        check(count <= row.snapshot.expectedCount)
        var previous = row.after?.toString()
        for (target in targets) {
            val id = target.gameId.toString()
            check((previous == null || id > previous) && id <= after.toString())
            check(target.identityLinkRevision > 0 && target.favoriteRevision >= 0)
            check(target.eligibleAtCapture || target.favoriteAtCapture == null && target.favoriteRevision == 0L)
            db.usePrepared("INSERT INTO library_capture_target VALUES (?,?,?,?,?,?)") {
                it.bindText(1, command.operationId.toString()); it.bindText(2, id)
                it.bindLong(3, target.identityLinkRevision); it.bindLong(4, if (target.eligibleAtCapture) 1 else 0)
                if (target.favoriteAtCapture == null) it.bindNull(5)
                    else it.bindLong(5, if (target.favoriteAtCapture) 1 else 0)
                it.bindLong(6, target.favoriteRevision); it.step()
            }
            previous = id
        }
        db.usePrepared("UPDATE library_capture_job SET capturedCount=?,visitedCount=?,afterGameId=? WHERE operationId=?") {
            it.bindLong(1, count); it.bindLong(2, visited); it.bindText(3, after.toString())
            it.bindText(4, command.operationId.toString()); it.step()
        }
        advance(db, meta)
        return owned(db, meta, command, digest, snapshotId).snapshot.also {
            check(it.capturedCount == count && it.visitedCount == visited && it.state == LibraryCaptureState.Capturing)
        }
    }

    suspend fun seal(db: PooledConnection, meta: StoreMeta, command: LibraryCaptureCommand, digest: String,
        snapshotId: UUID, visited: Long, live: () -> Unit): LibraryCapturedSnapshot {
        command.query.genres?.let {
            if (LibraryUserGenreAuthority.read(db, meta) != it)
                throw LibraryCaptureRejected(LibraryCaptureFailure.Changed)
        }
        // 438: the exact effective authority on this publication transaction; capture-journal writes are not part of it,
        // and a source-only or provider change refuses Ready even when the shared revision is unchanged.
        command.query.effectiveGenres?.let {
            if (LibraryEffectiveGenreAuthorities.read(db, meta) != it)
                throw LibraryCaptureRejected(LibraryCaptureFailure.Changed)
        }
        val row = owned(db, meta, command, digest, snapshotId)
        check(row.snapshot.state == LibraryCaptureState.Capturing && row.snapshot.visitedCount == visited &&
            row.snapshot.capturedCount == row.snapshot.expectedCount)
        if (command.unified != null) {
            // read() emits exactly 200 candidates per non-final page. Even zero-match frames append once.
            // The admission and each unique persisted page advance meta once; seal has not advanced it yet.
            val pages = Math.addExact(visited, LibraryCaptureEnumeration.PAGE_SIZE - 1) / LibraryCaptureEnumeration.PAGE_SIZE
            val pin = LibraryUnifiedCapture.verify(db, meta, command, Math.addExact(1, pages))
            val previews = LibraryUnifiedCapture.pinnedPreviews(db, meta, pin)
            var after: UUID? = null
            var checked = 0L
            do {
                val targets = batch(db, command.operationId, after)
                previews.prepare(targets.filter { it.eligibleAtCapture }.map { it.gameId })
                for (target in targets) {
                    live()
                    if (command.matches != null && command.matches[target.gameId] != target.identityLinkRevision)
                        throw LibraryCaptureRejected(LibraryCaptureFailure.Changed)
                    if (target.eligibleAtCapture && previews.read(target.gameId, target.identityLinkRevision) == null)
                        throw LibraryCaptureRejected(LibraryCaptureFailure.Changed)
                }
                checked = Math.addExact(checked, targets.size.toLong())
                after = targets.lastOrNull()?.gameId
            } while (after != null)
            check(checked == command.matchCount)
            previews.verify()
        } else {
        val counts = db.usePrepared("SELECT COUNT(*),COALESCE(SUM(CASE WHEN t.eligibleAtCapture=1 AND " +
            "(i.gameId IS NULL OR typeof(i.kind)!='text' OR i.kind!='local_library' OR i.canonicalGameId IS NOT NULL " +
            "OR typeof(i.linkRevision)!='integer' OR i.linkRevision!=t.identityLinkRevision " +
            "OR typeof(i.tombstoned)!='integer' OR i.tombstoned!=0) THEN 1 ELSE 0 END),0) " +
            "FROM library_capture_target t LEFT JOIN game_identity i ON i.gameId=t.gameId WHERE t.operationId=?") {
            it.bindText(1, command.operationId.toString()); check(it.step())
            check(it.getColumnType(0) == 1 && it.getColumnType(1) == 1)
            it.getLong(0) to it.getLong(1)
        }
        check(counts.first == command.matchCount && counts.second == 0L)
        }
        live()
        db.usePrepared("UPDATE library_capture_job SET state='Ready' WHERE operationId=? AND state='Capturing'") {
            it.bindText(1, command.operationId.toString()); it.step()
        }
        advance(db, meta)
        val sealed = owned(db, meta, command, digest, snapshotId).snapshot
        check(sealed.state == LibraryCaptureState.Ready && sealed.failure == null)
        live()
        return sealed
    }

    suspend fun incomplete(db: PooledConnection, meta: StoreMeta, command: LibraryCaptureCommand,
        digest: String, failure: LibraryCaptureFailure): LibraryCaptureResult {
        val known = resolve(db, meta, command, digest)
        if (known !is LibraryCaptureResult.Recorded || known.snapshot.state != LibraryCaptureState.Capturing) return known
        db.usePrepared("UPDATE library_capture_job SET state='Incomplete',failure=? WHERE operationId=? AND state='Capturing'") {
            it.bindText(1, failure.name); it.bindText(2, command.operationId.toString()); it.step()
        }
        advance(db, meta)
        return resolve(db, meta, command, digest)
    }

    suspend fun page(db: PooledConnection, meta: StoreMeta, command: LibraryCaptureCommand, digest: String,
        after: LibraryCaptureCursor?): LibraryCapturedPage {
        val recorded = resolve(db, meta, command, digest) as? LibraryCaptureResult.Recorded
            ?: error("Capture is unavailable or changed")
        val snapshot = recorded.snapshot
        return page(db, meta, snapshot, after)
    }

    /** Sealed inspection survives receipt-epoch rollover; it never grants a new write or execution permit. */
    suspend fun page(db: PooledConnection, meta: StoreMeta, snapshot: LibraryCapturedSnapshot,
        after: LibraryCaptureCursor?): LibraryCapturedPage {
        check(meta.generation == snapshot.generation.toString() && captured(db, snapshot.operationId) == snapshot)
        check(snapshot.state == LibraryCaptureState.Ready && snapshot.failure == null &&
            snapshot.capturedCount == snapshot.expectedCount && (after == null || after.snapshotId == snapshot.snapshotId))
        val targets = db.usePrepared("SELECT CASE WHEN typeof(gameId)='text' AND " +
            "length(CAST(gameId AS BLOB))=36 THEN gameId ELSE NULL END," +
            "identityLinkRevision,eligibleAtCapture,favoriteAtCapture,favoriteRevision " +
            "FROM library_capture_target WHERE operationId=? " + (if (after == null) "" else "AND gameId>? ") +
            "ORDER BY gameId LIMIT 49") {
            it.bindText(1, snapshot.operationId.toString())
            if (after != null) it.bindText(2, after.afterGameId.toString())
            buildList { while (it.step()) add(target(it)) }
        }
        val kept = targets.take(48)
        return LibraryCapturedPage(snapshot, kept, if (targets.size > 48)
            LibraryCaptureCursor(snapshot.snapshotId, kept.last().gameId) else null)
    }

    private suspend fun owned(db: PooledConnection, meta: StoreMeta, command: LibraryCaptureCommand,
        digest: String, snapshotId: UUID): Stored {
        check(meta.generation == command.expected.generation.toString() && meta.epoch == command.expected.epoch)
        return checkNotNull(read(db, command.operationId)).also { row ->
            check(row.digest == digest && row.identity == command.identity() && row.snapshot.snapshotId == snapshotId &&
                row.snapshot.generation == command.expected.generation && row.snapshot.epoch == command.expected.epoch &&
                row.snapshot.context == command.expected.context && row.snapshot.expectedCount == command.matchCount)
        }
    }

    /** A legacy effective search stays inspectable, cancellable and undoable, with recapture required for new effects. */
    suspend fun permitsForwardTargets(db: PooledConnection, id: UUID): Boolean {
        val row = read(db, id) ?: return false
        return row.snapshot.state == LibraryCaptureState.Ready &&
            (!LibraryGameQuery.isUnifiedSpecification(row.snapshot.context.specification) ||
                LibraryCaptureRetirement.permitsForwardTargets(row.identity))
    }

    private val jobColumns = listOf(textColumn("operationId", 36), textColumn("snapshotId", 36),
        textColumn("generation", 36), numberColumn("epoch"), textColumn("contextId", 36),
        textColumn("specification", LibrarySelectionContext.MAX_SPEC_BYTES),
        textColumn("requestIdentity", MAX_IDENTITY_BYTES.toInt()), textColumn("digest", 64), textColumn("state", 16),
        numberColumn("expectedCount"), numberColumn("reservedBytes"), numberColumn("capturedCount"),
        numberColumn("visitedCount"), textColumn("afterGameId", 36, nullable = true), numberColumn("createdAtMillis"),
        textColumn("failure", 16, nullable = true))

    internal suspend fun captured(db: PooledConnection, id: UUID): LibraryCapturedSnapshot? = read(db, id)?.snapshot

    /** Keyset inspection is bound to the current receipt authority, not the capture's older original epoch. */
    suspend fun history(db: PooledConnection, meta: StoreMeta, context: LibrarySelectionContext,
        after: LibraryCaptureHistoryCursor?): LibraryCaptureHistoryRead {
        context.encoded()
        val authority = LibraryCaptureHistoryAuthority(UUID.fromString(meta.generation), meta.epoch, meta.revision, context)
        if (after != null && after.authority != authority) return LibraryCaptureHistoryRead.Changed
        val ids = db.usePrepared("SELECT CASE WHEN typeof(operationId)='text' AND " +
            "length(CAST(operationId AS BLOB))=36 THEN operationId ELSE NULL END FROM library_capture_job " +
            "WHERE generation=? AND contextId=? AND specification=?" +
            (if (after == null) "" else " AND operationId>?") + " ORDER BY operationId LIMIT 49") {
            it.bindText(1, meta.generation); it.bindText(2, context.id.toString()); it.bindText(3, context.specification)
            if (after != null) it.bindText(4, after.afterOperationId.toString())
            buildList { while (it.step()) { check(size < 49); add(uuid(it, 0)) } }
        }
        val kept = ids.take(48).map { id ->
            checkNotNull(read(db, id)).snapshot.also {
                check(it.generation == authority.generation && it.context == context && it.epoch <= meta.epoch)
            }
        }
        return LibraryCaptureHistoryRead.Ready(authority, kept,
            if (ids.size > 48) LibraryCaptureHistoryCursor(authority, kept.last().operationId) else null)
    }

    /** Exact row and reference checks plus tombstones and deletion share one qualified transaction. */
    suspend fun retire(db: PooledConnection, meta: StoreMeta, command: LibraryCaptureRetireCommand,
        digest: String): LibraryCaptureRetireResult {
        val known = LibraryCaptureRetirement.resolve(db, meta, command, digest)
        if (known != LibraryCaptureRetireResult.NotRecorded) return known
        if (meta.revision != command.authority.storeRevision) return LibraryCaptureRetireResult.Changed
        val row = read(db, command.expected.operationId) ?: return LibraryCaptureRetireResult.Changed
        if (row.snapshot != command.expected) return LibraryCaptureRetireResult.Changed
        val references = ObservedOutcomeRows(db, currentCoroutineContext()).read("library_favorite_job",
            listOf(textColumn("jobId", 36), textColumn("captureId", 36), textColumn("snapshotId", 36)),
            "captureId=? OR snapshotId=?", listOf(row.snapshot.operationId.toString(), row.snapshot.snapshotId.toString()), 50)
        val scrapeReference = db.usePrepared("SELECT 1 FROM library_scrape_job WHERE captureId=? LIMIT 1") {
            it.bindText(1, row.snapshot.operationId.toString()); it.step()
        }
        if (references.isNotEmpty() || scrapeReference) return LibraryCaptureRetireResult.Referenced
        val result = LibraryCaptureRetirement.record(db, meta, command, digest, row.identity, row.digest)
        if (result !is LibraryCaptureRetireResult.Retired) return result
        db.usePrepared("DELETE FROM library_capture_target WHERE operationId=?") {
            it.bindText(1, row.snapshot.operationId.toString()); it.step()
        }
        db.usePrepared("DELETE FROM library_capture_job WHERE operationId=?") {
            it.bindText(1, row.snapshot.operationId.toString()); it.step()
        }
        check(read(db, row.snapshot.operationId) == null)
        db.usePrepared("SELECT COUNT(*) FROM library_capture_target WHERE operationId=?") {
            it.bindText(1, row.snapshot.operationId.toString()); check(it.step() && it.getColumnType(0) == 1 && it.getLong(0) == 0L)
        }
        check(LibraryCaptureRetirement.resolve(db, meta.copy(revision = meta.revision + 1), command, digest) == result)
        return result
    }

    private suspend fun advance(db: PooledConnection, meta: StoreMeta) {
        check(meta.revision < Long.MAX_VALUE)
        db.usePrepared("UPDATE store_meta SET revision=? WHERE id=1") {
            it.bindLong(1, meta.revision + 1); it.step()
        }
    }

    internal suspend fun batch(db: PooledConnection, id: UUID, after: UUID?,
        limit: Int = CAPTURE_BATCH_LIMIT): List<LibraryCapturedTarget> {
        require(limit in 1..CAPTURE_BATCH_LIMIT)
        return db.usePrepared("SELECT CASE WHEN typeof(gameId)='text' AND length(CAST(gameId AS BLOB))=36 " +
            "THEN gameId ELSE NULL END,identityLinkRevision,eligibleAtCapture,favoriteAtCapture,favoriteRevision " +
            "FROM library_capture_target WHERE operationId=? " + (if (after == null) "" else "AND gameId>? ") +
            "ORDER BY gameId LIMIT $limit") { sql ->
            sql.bindText(1, id.toString()); if (after != null) sql.bindText(2, after.toString())
            buildList { while (sql.step()) { check(size < limit); add(target(sql)) } }
        }
    }

    /** Indexed original target read for a claimed scrape item; never follows a replacement release. */
    internal suspend fun target(db: PooledConnection, id: UUID, game: UUID): LibraryCapturedTarget? =
        db.usePrepared("SELECT gameId,identityLinkRevision,eligibleAtCapture,favoriteAtCapture,favoriteRevision " +
            "FROM library_capture_target WHERE operationId=? AND gameId=?") { sql ->
            sql.bindText(1, id.toString()); sql.bindText(2, game.toString())
            if (!sql.step()) null else target(sql).also { check(!sql.step()) }
        }

    private suspend fun read(db: PooledConnection, id: UUID): Stored? {
        val row = ObservedOutcomeRows(db, currentCoroutineContext()).read("library_capture_job", jobColumns,
            "operationId=?", listOf(id.toString()), 1).singleOrNull() ?: return null
        check(canonical(row.text(0)) == id)
        val snapshot = canonical(row.text(1))
        val generation = canonical(row.text(2))
        val epoch = row.number(3).also { check(it > 0) }
        val context = LibrarySelectionContext(canonical(row.text(4)), row.text(5))
        context.encoded()
        val identity = row.text(6).also { check(it.toByteArray(Charsets.UTF_8).size <= MAX_IDENTITY_BYTES) }
        val digest = row.text(7).also { check(digestPattern.matches(it)) }
        val state = LibraryCaptureState.valueOf(row.text(8))
        val expected = row.number(9).also { check(it in 0..MAX_TARGETS) }
        val bytes = row.number(10).also { check(it == reservation(context.specification, identity, expected)) }
        val captured = row.number(11).also { check(it in 0..expected) }
        val visited = row.number(12).also { check(it >= captured) }
        val after = row.optionalText(13)?.let(::canonical)
        val created = row.number(14).also { check(it > 0) }
        val failure = row.optionalText(15)?.let(LibraryCaptureFailure::valueOf)
        check((visited == 0L) == (after == null))
        check((state == LibraryCaptureState.Incomplete) == (failure != null))
        check(state != LibraryCaptureState.Ready || captured == expected)
        return Stored(LibraryCapturedSnapshot(id, snapshot, generation, epoch, context, state, expected, captured, visited,
            failure), identity, digest, bytes, after, created)
    }

    private fun reservation(specification: String, identity: String, count: Long): Long {
        check(count in 0..MAX_TARGETS)
        val header = HEADER_BYTES + specification.toByteArray(Charsets.UTF_8).size + identity.toByteArray(Charsets.UTF_8).size
        check(header <= MAX_HEADER_BYTES)
        return Math.addExact(header, Math.multiplyExact(count, TARGET_BYTES)).also { check(it <= MAX_BYTES) }
    }

    private fun target(row: SQLiteStatement): LibraryCapturedTarget {
        val id = uuid(row, 0)
        val link = number(row, 1).also { check(it > 0) }
        val eligible = number(row, 2).also { check(it in 0..1) } == 1L
        val favorite = if (row.isNull(3)) null else number(row, 3).also { check(it in 0..1) } == 1L
        val revision = number(row, 4)
        check(eligible || favorite == null && revision == 0L)
        return LibraryCapturedTarget(id, link, eligible, favorite, revision)
    }

    private fun number(row: SQLiteStatement, index: Int): Long {
        check(row.getColumnType(index) == 1)
        return row.getLong(index).also { check(it >= 0) }
    }

    private fun text(row: SQLiteStatement, index: Int, max: Long): String {
        check(row.getColumnType(index) == 3)
        // UUID callers use a SQL-measured36-byte projection before allocating this text.
        return row.getText(index).also { check(it.length <= max && it.toByteArray(Charsets.UTF_8).size <= max) }
    }

    private fun uuid(row: SQLiteStatement, index: Int): UUID {
        val value = text(row, index, 36)
        return canonical(value)
    }

    private fun canonical(value: String): UUID = UUID.fromString(value).also { check(value == it.toString()) }
}
