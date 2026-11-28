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

/** Must escape the writer transaction before being mapped to a finite allocation refusal. */
internal class ScanSequenceRejected : RuntimeException()

/** Monotonic FIFO allocation; checkpoint mutation and verification use the same transaction. */
internal object ScanAdmissionSequence {
    /** Explicit first action may have no scannable roots; initialize its real idle clock without allocating a job. */
    suspend fun initializeForAction(db: PooledConnection): Long {
        if(current(db)==null) {
            if(db.usePrepared("SELECT 1 FROM scan_action LIMIT 1") { it.step() }) throw ScanSequenceRejected()
            initialize(db)
        }
        return observe(db)
    }

    private suspend fun initialize(db: PooledConnection) {
        if (db.usePrepared("SELECT 1 FROM scan_admission_checkpoint LIMIT 1") { it.step() }) throw ScanSequenceRejected()
        db.usePrepared("INSERT INTO scan_admission_meta(id,nextSequence) VALUES (1,1)") { it.step() }
        requireOneChange(db)
        requireCurrent(db, 1)
    }

    suspend fun <T> allocating(block: suspend () -> T): T = try { block() }
        catch (_: android.database.SQLException) { throw ScanSequenceRejected() }

    /** Read-only fence: missing state cannot bootstrap an allocator, and exhaustion cannot wrap it. */
    suspend fun observe(db: PooledConnection): Long {
        val next = current(db) ?: throw ScanSequenceRejected()
        if (next <= 0) throw ScanSequenceRejected()
        validateRetainedSequences(db, next)
        return next
    }

    suspend fun next(db: PooledConnection): Long {
        var next = current(db)
        if (next == null) {
            initialize(db)
            next = 1
        }
        if (next <= 0 || next == Long.MAX_VALUE) throw ScanSequenceRejected()
        validateRetainedSequences(db, next)
        val successor = next + 1
        db.usePrepared("UPDATE scan_admission_meta SET nextSequence=? WHERE id=1 AND nextSequence=?") {
            it.bindLong(1, successor); it.bindLong(2, next); it.step()
        }
        requireOneChange(db)
        requireCurrent(db, successor)
        return next
    }

    suspend fun requireCurrent(db: PooledConnection, expected: Long) {
        if (current(db) != expected) throw ScanSequenceRejected()
    }

    suspend fun requireOneChange(db: PooledConnection) {
        val changed = db.usePrepared("SELECT changes()") { check(it.step()); it.getLong(0) }
        if (changed != 1L) throw ScanSequenceRejected()
    }

    /** At most two rows; malformed singleton IDs/types are never silently initialized or repaired. */
    private suspend fun current(db: PooledConnection): Long? = db.usePrepared(
        "SELECT id,nextSequence,typeof(id),typeof(nextSequence) FROM scan_admission_meta ORDER BY id LIMIT 2",
    ) {
        if (!it.step()) return@usePrepared null
        if (it.getLong(0) != 1L || it.getText(2) != "integer" || it.getText(3) != "integer") throw ScanSequenceRejected()
        val next = it.getLong(1)
        if (it.step()) throw ScanSequenceRejected()
        next
    }

    /** Distinct phase seeks and range probes use the existing (phase,sequence) index. */
    private suspend fun validateRetainedSequences(db: PooledConnection, next: Long) {
        val phases = setOf(ScanAdmissionCheckpoints.QUEUED, ScanAdmissionCheckpoints.CHARGED, ScanAdmissionCheckpoints.TERMINAL)
        var after: String? = null
        repeat(phases.size + 1) {
            val seek = if (after == null) "" else " WHERE phase>?"
            val phase = db.usePrepared("SELECT phase FROM scan_admission_checkpoint$seek ORDER BY phase LIMIT 1") {
                after?.let { cursor -> it.bindText(1, cursor) }
                if (it.step()) it.getText(0) else null
            } ?: return
            if (phase !in phases) throw ScanSequenceRejected()
            val invalidLow = db.usePrepared("SELECT 1 FROM scan_admission_checkpoint WHERE phase=? AND sequence<=0 LIMIT 1") {
                it.bindText(1, phase); it.step()
            }
            val invalidHigh = db.usePrepared("SELECT 1 FROM scan_admission_checkpoint WHERE phase=? AND sequence>=? LIMIT 1") {
                it.bindText(1, phase); it.bindLong(2, next); it.step()
            }
            if (invalidLow || invalidHigh) throw ScanSequenceRejected()
            after = phase
        }
        throw ScanSequenceRejected()
    }
}
