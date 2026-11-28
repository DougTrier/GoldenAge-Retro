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
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.number
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.text
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext

/** Bounded exact replay evidence in the existing epoch-owned receipt namespace, not deleted job rows. */
internal object LibraryFavoriteRetirement {
    private const val PREFIX = "favorite-retired-v1"
    private const val MAX_BYTES = 16_384

    private data class Retired(val job: UUID, val operation: UUID, val start: String, val command: String)
    private sealed interface Lookup {
        data object Absent : Lookup
        data object Foreign : Lookup
        data class Owned(val value: Retired) : Lookup
    }

    private fun uuid(value: String): UUID {
        check(value.length == 36)
        return UUID.fromString(value).also { check(it.toString() == value) }
    }

    private fun startOwner(value: String): UUID {
        check(value.toByteArray().size <= LibraryFavoriteRows.MAX_START_BYTES)
        val bytes = Base64.getDecoder().decode(value)
        check(Base64.getEncoder().encodeToString(bytes) == value)
        return DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            check(input.readInt() == 1)
            val owner = uuid(input.readUTF())
            uuid(input.readUTF()); check(input.readLong() > 0)
            uuid(input.readUTF()); uuid(input.readUTF()); uuid(input.readUTF()); check(input.readLong() > 0)
            uuid(input.readUTF()); check(input.readUTF().isNotEmpty())
            val expected = input.readLong()
            val captured = input.readLong()
            val visited = input.readLong()
            check(expected in 0..LibraryCaptureRows.MAX_TARGETS && captured == expected && visited >= captured)
            check(input.available() == 0)
            owner
        }
    }

    private fun decode(value: String): Retired {
        check(value.toByteArray().size <= MAX_BYTES)
        val fields = value.split('\n')
        check(fields.size == 5 && fields[0] == PREFIX)
        val job = uuid(fields[1])
        val operation = uuid(fields[2])
        check(job != operation && startOwner(fields[3]) == job)
        check(fields[4].toByteArray().size <= LibraryFavoriteRows.MAX_COMMAND_BYTES)
        val command = Base64.getDecoder().decode(fields[4])
        check(Base64.getEncoder().encodeToString(command) == fields[4])
        DataInputStream(ByteArrayInputStream(command)).use { input ->
            check(input.readInt() == 1 && uuid(input.readUTF()) == operation)
            check(input.readUTF() == LibraryFavoriteAction.Retire.name && uuid(input.readUTF()) == job)
            repeat(4) { uuid(input.readUTF()) }
            check(input.readLong() > 0 && input.readLong() > 0)
            check(LibraryFavoriteState.valueOf(input.readUTF()) in setOf(LibraryFavoriteState.Complete,
                LibraryFavoriteState.Cancelled, LibraryFavoriteState.Undone))
            val expected = input.readLong()
            check(expected in 0..LibraryCaptureRows.MAX_TARGETS)
            val counts = List(9) { input.readLong().also { check(it in 0..expected) } }
            check(counts[0] == counts.subList(1, 5).sum() && counts[5] == counts.subList(6, 9).sum())
            repeat(5) { index ->
                val value = input.readUTF()
                if (value.isNotEmpty()) uuid(value)
                if (index == 2) check(value.isEmpty()) // Retirement can never retain an execution permit.
            }
            check(input.readLong() >= 0)
            input.readBoolean()
            check(input.available() == 0)
        }
        return Retired(job, operation, fields[3], fields[4])
    }

    private suspend fun lookup(db: PooledConnection, meta: StoreMeta, id: UUID): Lookup {
        val row = ObservedOutcomeRows(db, currentCoroutineContext()).read("operation_receipt",
            listOf(text("digest", MAX_BYTES), number("epoch"), number("revision")),
            "operationId=?", listOf(id.toString()), 1).singleOrNull() ?: return Lookup.Absent
        check(row.number(1) == meta.epoch && row.number(2) > 0 && row.number(2) <= meta.revision)
        if (!row.text(0).startsWith(PREFIX + "\n")) return Lookup.Foreign
        val value = decode(row.text(0))
        check(id == value.job || id == value.operation)
        return Lookup.Owned(value)
    }

    suspend fun start(db: PooledConnection, meta: StoreMeta, command: LibraryFavoriteStart,
        identity: String): LibraryFavoriteResult = when (val known = lookup(db, meta, command.operationId)) {
        Lookup.Absent -> LibraryFavoriteResult.NotRecorded
        Lookup.Foreign -> LibraryFavoriteResult.OperationIdReused
        is Lookup.Owned -> if (known.value.job == command.operationId && known.value.start == identity)
            LibraryFavoriteResult.Retired(known.value.job) else LibraryFavoriteResult.OperationIdReused
    }

    suspend fun inspect(db: PooledConnection, meta: StoreMeta, job: UUID): LibraryFavoriteResult =
        when (val known = lookup(db, meta, job)) {
            Lookup.Absent -> LibraryFavoriteResult.NotRecorded
            Lookup.Foreign -> LibraryFavoriteResult.OperationIdReused
            is Lookup.Owned -> if (known.value.job == job) LibraryFavoriteResult.Retired(job)
                else LibraryFavoriteResult.OperationIdReused
        }

    /** Reading an uncertain Retire never deletes or reserves anything. */
    suspend fun resolve(db: PooledConnection, meta: StoreMeta, command: LibraryFavoriteCommand,
        identity: String): LibraryFavoriteResult {
        when (val own = lookup(db, meta, command.operationId)) {
            Lookup.Foreign -> return LibraryFavoriteResult.OperationIdReused
            is Lookup.Owned -> return if (own.value.operation == command.operationId &&
                own.value.job == command.expected.jobId && own.value.command == identity)
                LibraryFavoriteResult.Retired(own.value.job) else LibraryFavoriteResult.OperationIdReused
            Lookup.Absent -> Unit
        }
        val job = inspect(db, meta, command.expected.jobId)
        if (job != LibraryFavoriteResult.NotRecorded) return if (job is LibraryFavoriteResult.Retired)
            LibraryFavoriteResult.Changed else job
        return if (command.expected.generation.toString() != meta.generation || command.expected.epoch != meta.epoch)
            LibraryFavoriteResult.Changed else LibraryFavoriteResult.NotRecorded
    }

    /** Reserve both identities before history deletion; capacity refusal never rolls the shared epoch. */
    suspend fun record(db: PooledConnection, meta: StoreMeta, command: LibraryFavoriteCommand,
        identity: String, startIdentity: String): LibraryFavoriteResult {
        val known = resolve(db, meta, command, identity)
        if (known != LibraryFavoriteResult.NotRecorded) return known
        check(identity == command.identity() && command.action == LibraryFavoriteAction.Retire)
        val payload = "$PREFIX\n${command.expected.jobId}\n${command.operationId}\n$startIdentity\n$identity"
        val decoded = decode(payload)
        check(decoded.job == command.expected.jobId && decoded.operation == command.operationId)
        val bytes = payload.toByteArray().size.toLong()
        if (!OperationReceipts.hasCapacity(meta, bytes, copies = 2)) return LibraryFavoriteResult.Capacity
        if (meta.revision == Long.MAX_VALUE) return LibraryFavoriteResult.Capacity
        val next = meta.revision + 1
        OperationReceipts.record(db, command.expected.jobId, payload, meta.epoch, next, bytes)
        OperationReceipts.record(db, command.operationId, payload, meta.epoch, next, bytes)
        val expected = LibraryFavoriteResult.Retired(command.expected.jobId)
        check(resolve(db, meta.copy(revision = next), command, identity) == expected)
        return expected
    }
}
