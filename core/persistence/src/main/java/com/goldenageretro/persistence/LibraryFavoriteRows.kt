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
import kotlinx.coroutines.currentCoroutineContext
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.number
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.text

/** All methods run within the store's one qualified transaction. No independent writer or live-query rerun. */
internal object LibraryFavoriteRows {
    const val MAX_START_BYTES = 8_192
    const val MAX_COMMAND_BYTES = 1_024
    private const val HEADER_BYTES = 256L * 1_024
    /**
     * INV-431 (decided as recommended October 13): bulk jobs leave room in the shared Undo pool, one slot and one job
     * header's bytes, so an ordinary edit that records Undo is never refused beside them.
     */
    private const val ORDINARY_HEADROOM = HEADER_BYTES
    private const val JOB_POOL = UndoJournal.MAX_BYTES - ORDINARY_HEADROOM
    private const val MAX_TARGETS = (JOB_POOL-HEADER_BYTES)/LibraryFavoriteOutcome.ENCODED_ROW_BYTES
    private const val MAX_JOBS = 50
    private const val MAX_BULK_JOBS = MAX_JOBS - 1
    private const val MAX_RECEIPTS = 128
    private const val BATCH_MILLIS = 20L
    data class Admission(val created: Boolean, val result: LibraryFavoriteResult)
    private data class Stored(val snapshot: LibraryFavoriteSnapshot, val identity: String, val bytes: Long)
    private data class TargetOutcome(val id: UUID, val outcome: LibraryFavoriteOutcome)

    suspend fun inspect(db: PooledConnection, meta: StoreMeta, id: UUID, now: Long): LibraryFavoriteResult =
        read(db,meta,id,now)?.let { LibraryFavoriteResult.Recorded(it.snapshot) }
            ?: LibraryFavoriteRetirement.inspect(db,meta,id)

    /** Start inspection compares the whole original request; it does not reserve, retry or grant execution. */
    suspend fun resolveStart(db: PooledConnection, meta: StoreMeta, command: LibraryFavoriteStart,
        identity: String, now: Long): LibraryFavoriteResult {
        val stored = read(db,meta,command.operationId,now)
            ?: return LibraryFavoriteRetirement.start(db,meta,command,identity)
        return if(stored.identity == identity) LibraryFavoriteResult.Recorded(stored.snapshot)
            else LibraryFavoriteResult.OperationIdReused
    }

    suspend fun jobs(db: PooledConnection, meta: StoreMeta, after: LibraryFavoriteJobsCursor?, now: Long): LibraryFavoriteJobsRead {
        if(after!=null && (after.generation.toString()!=meta.generation || after.epoch!=meta.epoch ||
            after.storeRevision!=meta.revision))return LibraryFavoriteJobsRead.Changed
        val ids=db.usePrepared("SELECT CASE WHEN typeof(jobId)='text' AND length(CAST(jobId AS BLOB))=36 " +
            "THEN jobId ELSE NULL END FROM library_favorite_job " + (if(after==null)"" else "WHERE jobId>? ") +
            "ORDER BY jobId LIMIT 49") {
            if(after!=null)it.bindText(1,after.afterJobId.toString())
            buildList { while(it.step()) { check(size<49 && it.getColumnType(0)==3)
                val text=it.getText(0); add(UUID.fromString(text).also { id -> check(id.toString()==text) }) } }
        }
        val kept=ids.take(48)
        return LibraryFavoriteJobsRead.Ready(kept.map { checkNotNull(read(db,meta,it,now)).snapshot },
            if(ids.size>48)LibraryFavoriteJobsCursor(UUID.fromString(meta.generation),meta.epoch,meta.revision,kept.last()) else null)
    }

    suspend fun start(db: PooledConnection, meta: StoreMeta, command: LibraryFavoriteStart,
        identity: String, now: Long): LibraryFavoriteResult {
        check(now > 0 && identity == command.identity())
        read(db,meta,command.operationId,now)?.let {
            return if (it.identity == identity) LibraryFavoriteResult.Recorded(it.snapshot)
                else LibraryFavoriteResult.OperationIdReused
        }
        val retired = LibraryFavoriteRetirement.start(db,meta,command,identity)
        if (retired != LibraryFavoriteResult.NotRecorded) return retired
        if (meta.generation != command.generation.toString() || meta.epoch != command.epoch ||
            command.capture.generation != command.generation) return LibraryFavoriteResult.Changed
        val capture = LibraryCaptureRows.captured(db,command.capture.operationId)
        if (capture != command.capture || !LibraryCaptureRows.permitsForwardTargets(db, command.capture.operationId))
            return LibraryFavoriteResult.Changed
        if(capture.expectedCount>MAX_TARGETS)return LibraryFavoriteResult.Capacity
        val reserved = reservation(capture.expectedCount)
        val retained = identifiers(db,"library_favorite_job","jobId",MAX_JOBS)
        val used = retained.fold(0L) { bytes,id -> Math.addExact(bytes,checkNotNull(read(db,meta,id,now)).bytes) }
        if (retained.size >= MAX_BULK_JOBS || reserved > JOB_POOL - used) return LibraryFavoriteResult.Capacity
        // All parent reservations share the existing ordinary allowance; active parents cannot be silently evicted.
        UndoJournal.prune(db,now)
        val pins = UndoJournal.records(db).filter { !it.protected && pinned(db,it.id) }
        val newestOther = UndoJournal.records(db).firstOrNull { !it.protected && it !in pins }
        val preservedBytes = Math.addExact(pins.sumOf { it.bytes },newestOther?.bytes ?: 0L)
        if (pins.size+1+(if(newestOther==null)0 else 1)>MAX_JOBS || reserved > UndoJournal.MAX_BYTES - preservedBytes)
            return LibraryFavoriteResult.Capacity
        val revision = advanceStore(db,meta)
        db.usePrepared("INSERT INTO undo_operation VALUES (?,?,?,?,0)") {
            it.bindText(1,command.operationId.toString()); it.bindLong(2,revision)
            it.bindLong(3,now); it.bindLong(4,reserved); it.step()
        }
        db.usePrepared("INSERT INTO library_favorite_job VALUES (?,?,?,?,?,1,'Paused',?,0,0,0,0,0,0,0,0,0,NULL,NULL,NULL,NULL,?,?,?)") {
            it.bindText(1,command.operationId.toString()); it.bindText(2,capture.operationId.toString())
            it.bindText(3,capture.snapshotId.toString()); it.bindText(4,meta.generation); it.bindText(5,identity)
            it.bindLong(6,capture.expectedCount); it.bindText(7,command.operationId.toString())
            it.bindLong(8,now); it.bindLong(9,reserved); it.step()
        }
        UndoJournal.prune(db,now)
        val result = checkNotNull(read(db,meta,command.operationId,now))
        check(result.identity == identity && result.snapshot.undoOwnerId == command.operationId && result.snapshot.undoAvailable)
        return LibraryFavoriteResult.Recorded(result.snapshot)
    }

    suspend fun resolve(db: PooledConnection, meta: StoreMeta, command: LibraryFavoriteCommand,
        identity: String, now: Long): LibraryFavoriteResult {
        val row = ObservedOutcomeRows(db,currentCoroutineContext()).read("library_favorite_receipt",
            listOf(text("jobId",36),text("requestIdentity",MAX_COMMAND_BYTES),number("resultRevision"),number("storeRevision")),
            "operationId=?",listOf(command.operationId.toString()),1).singleOrNull() ?: run {
                val retired = LibraryFavoriteRetirement.inspect(db,meta,command.expected.jobId)
                return if (retired is LibraryFavoriteResult.Retired) LibraryFavoriteResult.Changed else retired
            }
        if (row.text(0) != command.expected.jobId.toString() || row.text(1) != identity)
            return LibraryFavoriteResult.OperationIdReused
        check(row.number(2) > command.expected.revision && row.number(3) > 0)
        val current = checkNotNull(read(db,meta,command.expected.jobId,now)).snapshot
        check(current.revision >= row.number(2))
        return LibraryFavoriteResult.Recorded(current,current.revision != row.number(2))
    }

    suspend fun control(db: PooledConnection, meta: StoreMeta, command: LibraryFavoriteCommand,
        identity: String, now: Long): Admission {
        check(identity == command.identity())
        val known = resolve(db,meta,command,identity,now)
        if (known != LibraryFavoriteResult.NotRecorded) return Admission(false,known)
        val stored = read(db,meta,command.expected.jobId,now) ?: return Admission(false,LibraryFavoriteResult.NotRecorded)
        val old = stored.snapshot
        if (old.originalGeneration.toString() != meta.generation || command.expected.generation.toString() != meta.generation ||
            command.expected.epoch != meta.epoch) return Admission(false,LibraryFavoriteResult.Changed)
        if (command.action != LibraryFavoriteAction.Cancel && !old.undoAvailable)
            return Admission(false,LibraryFavoriteResult.UndoUnavailable)
        if ((old != command.expected && !sameRunningControl(old, command)) || old.revision == Long.MAX_VALUE)
            return Admission(false,LibraryFavoriteResult.Changed)
        val undo = command.action == LibraryFavoriteAction.Undo || command.action == LibraryFavoriteAction.ResumeUndo
        val allowed = when(command.action) {
            LibraryFavoriteAction.Resume -> old.state in listOf(LibraryFavoriteState.Paused,LibraryFavoriteState.Cancelled)
            LibraryFavoriteAction.Cancel -> old.state in listOf(LibraryFavoriteState.Paused,LibraryFavoriteState.Cancelled,LibraryFavoriteState.UndoPaused)
            LibraryFavoriteAction.Undo -> old.state in listOf(LibraryFavoriteState.Paused,LibraryFavoriteState.Cancelled,LibraryFavoriteState.Complete)
            LibraryFavoriteAction.ResumeUndo -> old.state == LibraryFavoriteState.UndoPaused
            LibraryFavoriteAction.Retire -> false // Exclusive retirement has its own non-running admission.
        }
        if (!allowed || command.action == LibraryFavoriteAction.Resume &&
            !LibraryCaptureRows.permitsForwardTargets(db, old.captureId))
            return Admission(false,LibraryFavoriteResult.Changed)
        if (command.action == LibraryFavoriteAction.Undo) {
            val parent = UndoJournal.records(db).singleOrNull { it.id == old.undoOwnerId }
                ?: return Admission(false,LibraryFavoriteResult.UndoUnavailable)
            if (!UndoJournal.protect(db,parent)) return Admission(false,LibraryFavoriteResult.Capacity)
        }
        val state = when {
            undo -> LibraryFavoriteState.UndoPaused
            command.action == LibraryFavoriteAction.Resume -> LibraryFavoriteState.Paused
            command.action == LibraryFavoriteAction.Cancel && old.state != LibraryFavoriteState.UndoPaused -> LibraryFavoriteState.Cancelled
            else -> old.state
        }
        val next = old.copy(revision=old.revision+1,state=state,
            executionId=if(command.action == LibraryFavoriteAction.Cancel)null else command.operationId,
            undoOperationId=if(command.action == LibraryFavoriteAction.Undo)command.operationId else old.undoOperationId)
        write(db,next)
        val storeRevision = advanceStore(db,meta)
        db.usePrepared("INSERT INTO library_favorite_receipt VALUES (?,?,?,?,?)") {
            it.bindText(1,command.operationId.toString()); it.bindText(2,old.jobId.toString()); it.bindText(3,identity)
            it.bindLong(4,next.revision); it.bindLong(5,storeRevision); it.step()
        }
        val receipts = identifiers(db,"library_favorite_receipt","operationId",MAX_RECEIPTS+1,"storeRevision DESC,operationId")
        for(id in receipts.drop(MAX_RECEIPTS)) db.usePrepared("DELETE FROM library_favorite_receipt WHERE operationId=?") {
            it.bindText(1,id.toString()); it.step()
        }
        val verified = resolve(db,meta,command,identity,now)
        check(verified is LibraryFavoriteResult.Recorded && !verified.superseded && verified.snapshot == next)
        return Admission(true,verified)
    }

    /** Explicit terminal/cancelled history disposal, with exact bounded replay evidence and no membership writes. */
    suspend fun retire(db: PooledConnection, meta: StoreMeta, command: LibraryFavoriteCommand,
        identity: String, now: Long): LibraryFavoriteResult {
        check(command.action == LibraryFavoriteAction.Retire && identity == command.identity())
        val known = LibraryFavoriteRetirement.resolve(db,meta,command,identity)
        if (known != LibraryFavoriteResult.NotRecorded) return known
        val stored = read(db,meta,command.expected.jobId,now) ?: return LibraryFavoriteResult.NotRecorded
        val old = stored.snapshot
        if (old != command.expected || command.expected.generation.toString() != meta.generation ||
            command.expected.epoch != meta.epoch || old.executionId != null) return LibraryFavoriteResult.Changed
        if (old.state in listOf(LibraryFavoriteState.UndoPaused,LibraryFavoriteState.UndoConflict))
            return LibraryFavoriteResult.RecoveryProtected
        if (old.state !in listOf(LibraryFavoriteState.Complete,LibraryFavoriteState.Cancelled,LibraryFavoriteState.Undone))
            return LibraryFavoriteResult.Changed
        val parent = old.undoOwnerId?.let { owner -> UndoJournal.records(db).singleOrNull { it.id == owner } }
        if (parent?.protected == true) return LibraryFavoriteResult.RecoveryProtected
        if (old.undoOwnerId != null) {
            val shared = db.usePrepared("SELECT 1 FROM library_favorite_job WHERE undoOwnerId=? AND jobId<>? LIMIT 1") {
                it.bindText(1,old.undoOwnerId.toString()); it.bindText(2,old.jobId.toString()); it.step()
            }
            if (shared) return LibraryFavoriteResult.RecoveryProtected
        }
        verifyOutcomeCount(db,old.jobId,old.counts.processed)
        val recorded = LibraryFavoriteRetirement.record(db,meta,command,identity,stored.identity)
        if (recorded !is LibraryFavoriteResult.Retired) return recorded
        for (table in listOf("library_favorite_outcome","library_favorite_receipt","library_favorite_job")) {
            db.usePrepared("DELETE FROM $table WHERE jobId=?") { it.bindText(1,old.jobId.toString()); it.step() }
        }
        if (parent != null) UndoJournal.delete(db,parent.id)
        val after = meta.copy(revision=LibraryFavoriteChoices.storeRevision(db))
        check(read(db,after,old.jobId,now) == null)
        check(LibraryFavoriteRetirement.resolve(db,after,command,identity) == recorded)
        return recorded
    }

    /** Cancel/first Undo may stop only their original run's monotonic progress, never a newer grant or phase. */
    private fun sameRunningControl(current: LibraryFavoriteSnapshot, command: LibraryFavoriteCommand): Boolean {
        val expected = command.expected
        if (command.action !in listOf(LibraryFavoriteAction.Cancel, LibraryFavoriteAction.Undo) ||
            (command.action == LibraryFavoriteAction.Undo && expected.state != LibraryFavoriteState.Paused) || expected.executionId == null ||
            current.executionId != expected.executionId || current.revision <= expected.revision ||
            current.state != expected.state || current.state !in listOf(LibraryFavoriteState.Paused, LibraryFavoriteState.UndoPaused))
            return false
        val a = current.counts
        val b = expected.counts
        if (listOf(a.processed-b.processed, a.added-b.added, a.alreadyFavorite-b.alreadyFavorite,
                a.missing-b.missing, a.conflict-b.conflict, a.undoProcessed-b.undoProcessed, a.undone-b.undone,
                a.undoMissing-b.undoMissing, a.undoConflict-b.undoConflict).any { it < 0 }) return false
        return current.copy(revision=expected.revision, counts=expected.counts, afterGameId=expected.afterGameId,
            undoAfterGameId=expected.undoAfterGameId, undoAvailable=expected.undoAvailable) == expected
    }

    suspend fun step(db: PooledConnection, meta: StoreMeta, expected: LibraryFavoriteSnapshot,
        permit: UUID, now: Long): LibraryFavoriteResult {
        val old = read(db,meta,expected.jobId,now)?.snapshot ?: return LibraryFavoriteResult.NotRecorded
        if (old != expected || meta.generation != old.originalGeneration.toString() || old.executionId != permit)
            return LibraryFavoriteResult.Changed
        if (!old.undoAvailable) return LibraryFavoriteResult.UndoUnavailable
        check(old.revision < Long.MAX_VALUE)
        val capture = checkNotNull(LibraryCaptureRows.captured(db,old.captureId))
        check(capture.state == LibraryCaptureState.Ready && capture.snapshotId == old.snapshotId &&
            capture.expectedCount == old.expectedCount && capture.generation == old.originalGeneration)
        if (old.state == LibraryFavoriteState.Paused && !LibraryCaptureRows.permitsForwardTargets(db, old.captureId))
            return LibraryFavoriteResult.Changed
        val next = if (old.state == LibraryFavoriteState.Paused) addBatch(db,meta,old)
            else if (old.state == LibraryFavoriteState.UndoPaused) undoBatch(db,meta,old)
            else return LibraryFavoriteResult.Changed
        write(db,next.copy(revision=old.revision+1))
        if (next.state == LibraryFavoriteState.Undone) UndoJournal.delete(db,checkNotNull(old.undoOwnerId))
        // Also fence retained-job inventory pages when a batch only observes/skips targets.
        advanceStore(db,meta.copy(revision=LibraryFavoriteChoices.storeRevision(db)))
        val actual = checkNotNull(read(db,meta,old.jobId,now)).snapshot
        check(actual.revision == old.revision+1 && actual.counts == next.counts && actual.state == next.state)
        return LibraryFavoriteResult.Recorded(actual)
    }

    private suspend fun addBatch(db: PooledConnection, meta: StoreMeta, old: LibraryFavoriteSnapshot): LibraryFavoriteSnapshot {
        val targets = LibraryCaptureRows.batch(db,old.captureId,old.afterGameId)
        var counts = old.counts
        var after = old.afterGameId
        var revision = meta.revision
        val deadline = android.os.SystemClock.elapsedRealtime()+BATCH_MILLIS
        for(target in targets) {
            val result = LibraryFavoriteChoices.add(db,meta.copy(revision=revision),target,old.jobId,counts.processed+1)
            if(result.postRevision > 0) revision=result.postRevision
            db.usePrepared("INSERT INTO library_favorite_outcome VALUES (?,?,?)") {
                it.bindText(1,old.jobId.toString()); it.bindBlob(2,LibraryFavoriteOutcome.gameBytes(target.gameId))
                it.bindBlob(3,result.encoded()); it.step()
            }
            check(readOutcome(db,old.jobId,target.gameId)==result)
            counts=counts.copy(processed=counts.processed+1,
                added=counts.added+if(result.added==LibraryFavoriteAdded.Added)1 else 0,
                alreadyFavorite=counts.alreadyFavorite+if(result.added==LibraryFavoriteAdded.AlreadyFavorite)1 else 0,
                missing=counts.missing+if(result.added==LibraryFavoriteAdded.Missing)1 else 0,
                conflict=counts.conflict+if(result.added==LibraryFavoriteAdded.Conflict)1 else 0)
            after=target.gameId
            if(android.os.SystemClock.elapsedRealtime()>=deadline)break
        }
        check(counts.processed <= old.expectedCount && (counts.processed > old.counts.processed || counts.processed==old.expectedCount))
        val complete=counts.processed==old.expectedCount
        if(complete) verifyOutcomeCount(db,old.jobId,old.expectedCount)
        return old.copy(counts=counts,afterGameId=after,state=if(complete)LibraryFavoriteState.Complete else old.state,
            executionId=if(complete)null else old.executionId)
    }

    private suspend fun undoBatch(db: PooledConnection, meta: StoreMeta, old: LibraryFavoriteSnapshot): LibraryFavoriteSnapshot {
        val targets = undoTargets(db,old)
        var counts=old.counts
        var after=old.undoAfterGameId
        var revision=meta.revision
        val deadline=android.os.SystemClock.elapsedRealtime()+BATCH_MILLIS
        for(target in targets) {
            check(target.outcome.sequence<=old.counts.processed && target.outcome.owner==old.jobId)
            if(target.outcome.added!=LibraryFavoriteAdded.Added) {
                after=target.id
                if(android.os.SystemClock.elapsedRealtime()>=deadline)break
                continue
            }
            val result=LibraryFavoriteChoices.undo(db,meta.copy(revision=revision),target.id,target.outcome,old.jobId)
            if(result.undoRevision>0)revision=result.undoRevision
            db.usePrepared("UPDATE library_favorite_outcome SET payload=? WHERE jobId=? AND gameId=? AND payload=?") {
                it.bindBlob(1,result.encoded()); it.bindText(2,old.jobId.toString())
                it.bindBlob(3,LibraryFavoriteOutcome.gameBytes(target.id)); it.bindBlob(4,target.outcome.encoded()); it.step()
            }
            check(readOutcome(db,old.jobId,target.id)==result)
            counts=counts.copy(undoProcessed=counts.undoProcessed+1,
                undone=counts.undone+if(result.undone==LibraryFavoriteUndone.Removed)1 else 0,
                undoMissing=counts.undoMissing+if(result.undone==LibraryFavoriteUndone.Missing)1 else 0,
                undoConflict=counts.undoConflict+if(result.undone==LibraryFavoriteUndone.Conflict)1 else 0)
            after=target.id
            if(android.os.SystemClock.elapsedRealtime()>=deadline)break
        }
        check(counts.undoProcessed<=counts.added && (after!=old.undoAfterGameId || counts.undoProcessed==counts.added))
        val complete=counts.undoProcessed==counts.added
        val state=if(!complete)old.state else if(counts.undoConflict+counts.undoMissing==0L)LibraryFavoriteState.Undone
            else LibraryFavoriteState.UndoConflict
        return old.copy(counts=counts,undoAfterGameId=after,state=state,executionId=if(complete)null else old.executionId)
    }

    private suspend fun undoTargets(db: PooledConnection, old: LibraryFavoriteSnapshot): List<TargetOutcome> = db.usePrepared(
        "SELECT CASE WHEN typeof(gameId)='blob' AND length(gameId)=16 THEN gameId ELSE NULL END," +
            "CASE WHEN typeof(payload)='blob' AND length(payload)=64 THEN payload ELSE NULL END " +
            "FROM library_favorite_outcome WHERE jobId=? " +
            (if(old.undoAfterGameId==null)"" else "AND gameId>? ")+"ORDER BY gameId LIMIT 200") { sql ->
        sql.bindText(1,old.jobId.toString())
        if(old.undoAfterGameId!=null)sql.bindBlob(2,LibraryFavoriteOutcome.gameBytes(old.undoAfterGameId))
        buildList {
            while(sql.step()) {
                check(size<200 && sql.getColumnType(0)==4 && sql.getColumnType(1)==4)
                val id=LibraryFavoriteOutcome.gameId(sql.getBlob(0))
                val result=LibraryFavoriteOutcome.decode(sql.getBlob(1))
                check(result.undone==LibraryFavoriteUndone.Pending); add(TargetOutcome(id,result))
            }
        }
    }

    private val columns = listOf(text("jobId",36),text("captureId",36),text("snapshotId",36),text("generation",36),
        text("startIdentity",MAX_START_BYTES),number("revision"),text("state",16),number("expectedCount"),
        number("processedCount"),number("addedCount"),number("alreadyCount"),number("missingCount"),number("conflictCount"),
        number("undoProcessedCount"),number("undoneCount"),number("undoMissingCount"),number("undoConflictCount"),
        text("afterGameId",36,nullable=true),text("undoAfterGameId",36,nullable=true),text("executionId",36,nullable=true),
        text("undoOperationId",36,nullable=true),text("undoOwnerId",36,nullable=true),number("createdAtMillis"),number("reservedBytes"))

    private suspend fun read(db: PooledConnection, meta: StoreMeta, id: UUID, now: Long): Stored? {
        val row=ObservedOutcomeRows(db,currentCoroutineContext()).read("library_favorite_job",columns,"jobId=?",
            listOf(id.toString()),1).singleOrNull() ?: return null
        fun uuid(index:Int)=row.optionalText(index)?.let { UUID.fromString(it).also { value -> check(value.toString()==it) } }
        check(uuid(0)==id && row.number(5)>0 && row.number(22)>0 && now>0)
        val count=row.number(7)
        check(row.number(23)==reservation(count))
        val c=LibraryFavoriteCounts(row.number(8),row.number(9),row.number(10),row.number(11),row.number(12),
            row.number(13),row.number(14),row.number(15),row.number(16))
        check(listOf(c.processed,c.added,c.alreadyFavorite,c.missing,c.conflict,c.undoProcessed,c.undone,c.undoMissing,c.undoConflict)
            .all { it in 0..count })
        check(c.added+c.alreadyFavorite+c.missing+c.conflict==c.processed && c.undoProcessed<=c.added &&
            c.undone+c.undoMissing+c.undoConflict==c.undoProcessed)
        val original=checkNotNull(uuid(3)); val parentId=uuid(21)
        val parent=parentId?.let { target -> UndoJournal.records(db).singleOrNull { it.id==target } }
        val state=LibraryFavoriteState.valueOf(row.text(6))
        // Completed ordinary parents may be pruned, and successful Undo consumes its parent.
        // Unfinished/conflicted recovery still requires the exact retained reservation.
        check(parentId==null || parent!=null && parent.bytes==row.number(23) ||
            parent==null && state in listOf(LibraryFavoriteState.Complete,LibraryFavoriteState.Undone))
        val available=parent!=null && original.toString()==meta.generation && now>=row.number(22) &&
            (now-row.number(22)<UndoJournal.MAX_AGE || parent.protected && state==LibraryFavoriteState.UndoPaused)
        check((c.processed==0L)==(uuid(17)==null) && (c.undoProcessed==0L || uuid(18)!=null))
        check(state!=LibraryFavoriteState.Complete || c.processed==count)
        check(state !in listOf(LibraryFavoriteState.Undone,LibraryFavoriteState.UndoConflict) || c.undoProcessed==c.added)
        check(state !in listOf(LibraryFavoriteState.UndoPaused,LibraryFavoriteState.Undone,LibraryFavoriteState.UndoConflict) || uuid(20)!=null)
        check(state !in listOf(LibraryFavoriteState.Cancelled,LibraryFavoriteState.Complete,LibraryFavoriteState.Undone,
            LibraryFavoriteState.UndoConflict) || uuid(19)==null)
        return Stored(LibraryFavoriteSnapshot(id,checkNotNull(uuid(1)),checkNotNull(uuid(2)),UUID.fromString(meta.generation),
            meta.epoch,original,row.number(5),state,count,c,uuid(17),uuid(18),uuid(19),uuid(20),parentId,row.number(22),available),
            row.text(4),row.number(23))
    }

    private suspend fun write(db: PooledConnection, row: LibraryFavoriteSnapshot) = db.usePrepared(
        "UPDATE library_favorite_job SET revision=?,state=?,processedCount=?,addedCount=?,alreadyCount=?,missingCount=?," +
            "conflictCount=?,undoProcessedCount=?,undoneCount=?,undoMissingCount=?,undoConflictCount=?,afterGameId=?," +
            "undoAfterGameId=?,executionId=?,undoOperationId=? WHERE jobId=? AND revision=?") { sql ->
        sql.bindLong(1,row.revision); sql.bindText(2,row.state.name)
        val c=row.counts
        listOf(c.processed,c.added,c.alreadyFavorite,c.missing,c.conflict,c.undoProcessed,c.undone,c.undoMissing,c.undoConflict)
            .forEachIndexed { index,value -> sql.bindLong(index+3,value) }
        listOf(row.afterGameId,row.undoAfterGameId,row.executionId,row.undoOperationId).forEachIndexed { index,id ->
            if(id==null)sql.bindNull(index+12) else sql.bindText(index+12,id.toString())
        }
        sql.bindText(16,row.jobId.toString()); sql.bindLong(17,row.revision-1); sql.step()
    }

    internal suspend fun pinned(db: PooledConnection, parent: UUID): Boolean = db.usePrepared(
        "SELECT 1 FROM library_favorite_job WHERE undoOwnerId=? AND state IN ('Paused','Cancelled','UndoPaused') LIMIT 1") {
        it.bindText(1,parent.toString()); it.step()
    }

    private suspend fun identifiers(db: PooledConnection, table: String, column: String, max: Int,
        order: String=column): List<UUID> = db.usePrepared("SELECT CASE WHEN typeof($column)='text' " +
        "AND length(CAST($column AS BLOB))=36 THEN $column ELSE NULL END FROM $table ORDER BY $order LIMIT ${max+1}") {
        buildList { while(it.step()) { check(size<max && it.getColumnType(0)==3)
            val value=it.getText(0); add(UUID.fromString(value).also { id -> check(id.toString()==value) }) } }
    }

    private fun reservation(count: Long): Long {
        check(count in 0..MAX_TARGETS)
        return Math.addExact(HEADER_BYTES,Math.multiplyExact(count,LibraryFavoriteOutcome.ENCODED_ROW_BYTES))
            .also { check(it<=UndoJournal.MAX_BYTES) }
    }

    private suspend fun advanceStore(db: PooledConnection, meta: StoreMeta): Long {
        check(meta.revision<Long.MAX_VALUE)
        db.usePrepared("UPDATE store_meta SET revision=? WHERE id=1 AND revision=?") {
            it.bindLong(1,meta.revision+1); it.bindLong(2,meta.revision); it.step()
        }
        return LibraryFavoriteChoices.storeRevision(db).also { check(it==meta.revision+1) }
    }

    private suspend fun readOutcome(db: PooledConnection, job: UUID, game: UUID): LibraryFavoriteOutcome =
        db.usePrepared("SELECT CASE WHEN typeof(payload)='blob' AND length(payload)=64 THEN payload ELSE NULL END " +
            "FROM library_favorite_outcome WHERE jobId=? AND gameId=?") { sql ->
            sql.bindText(1,job.toString()); sql.bindBlob(2,LibraryFavoriteOutcome.gameBytes(game))
            check(sql.step() && sql.getColumnType(0)==4)
            LibraryFavoriteOutcome.decode(sql.getBlob(0)).also { check(!sql.step()) }
        }

    private suspend fun verifyOutcomeCount(db: PooledConnection, id: UUID, expected: Long) = db.usePrepared(
        "SELECT COUNT(*) FROM library_favorite_outcome WHERE jobId=?") {
        it.bindText(1,id.toString()); check(it.step() && it.getLong(0)==expected)
    }
}
