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
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext

/** Existing receipt namespace stores exact non-resurrection proof before capture history is forgotten. */
internal object LibraryCaptureRetirement {
    private const val PREFIX = "capture-retired-v1"
    private const val MAX_BYTES = 16_384
    private const val COLLECTION_VERSION = 2
    private const val ALIAS_VERSION = 3
    private const val ALIAS_COLLECTION_VERSION = 4
    private val digestPattern = Regex("[0-9a-f]{64}")
    private data class Original(val id: UUID, val generation: UUID, val epoch: Long,
        val unprovenEffectiveMembership: Boolean = false)

    fun permitsForwardTargets(value: String): Boolean = !original(value).unprovenEffectiveMembership
    private data class Retired(val capture: UUID, val operation: UUID, val original: Original,
        val identity: String, val startDigest: String, val retireDigest: String)
    private sealed interface Lookup {
        data object Absent : Lookup
        data object Foreign : Lookup
        data class Owned(val value: Retired) : Lookup
    }

    private fun uuid(value: String): UUID {
        check(value.length == 36)
        return UUID.fromString(value).also { check(it.toString() == value) }
    }

    /** Decode the whole fixed-field original request, including its bounded query and displayed evidence. */
    private fun original(value: String): Original {
        check(value.toByteArray(Charsets.UTF_8).size <= 12_288)
        val bytes = Base64.getDecoder().decode(value)
        check(Base64.getEncoder().encodeToString(bytes) == value)
        return DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            val version = input.readInt()
            check(version in 1..6)
            val id = uuid(input.readUTF())
            val generation = uuid(input.readUTF())
            val epoch = input.readLong().also { check(it > 0) }
            val contextId = uuid(input.readUTF())
            val specification = input.readUTF()
            LibrarySelectionContext(contextId, specification).encoded()
            var effectiveQuery = false
            if (version >= 5) {
                val queryVersion = when {
                    specification.startsWith("library-game-query5:") -> 5
                    specification.startsWith("library-game-query6:") -> 6
                    else -> error("Unknown unified query specification")
                }
                val encoded = specification.removePrefix("library-game-query$queryVersion:")
                val wrapped = Base64.getDecoder().decode(encoded)
                check(Base64.getEncoder().encodeToString(wrapped) == encoded)
                DataInputStream(ByteArrayInputStream(wrapped)).use { descriptor ->
                    check(descriptor.readInt() == queryVersion)
                    val legacy = descriptor.readUTF()
                    check((1..4).any { legacy.startsWith("library-game-query$it:") })
                    effectiveQuery = legacy.startsWith("library-game-query4:")
                    LibrarySelectionContext(contextId, legacy).encoded()
                    if (queryVersion == 6) check(digestPattern.matches(descriptor.readUTF()))
                    check(descriptor.available() == 0)
                }
            }
            val revision = input.readLong().also { check(it >= 0) }
            val selected = input.readLong().also { check(it in 0..LibraryCaptureRows.MAX_TARGETS) }
            check(revision > 0 || selected == 0L)
            val mode = LibraryCaptureMode.valueOf(input.readUTF())
            val expected = input.readLong().also { check(it in 0..LibraryCaptureRows.MAX_TARGETS) }
            check(mode != LibraryCaptureMode.Selected || expected == selected)
            if (version >= 5) {
                val shown = LibraryUnifiedCaptureIdentity.read(input, generation, epoch)
                check(mode != LibraryCaptureMode.AllMatches || expected <= shown.totals.games)
                if (version == 6) {
                    check((mode == LibraryCaptureMode.AllMatches || effectiveQuery) &&
                        digestPattern.matches(input.readUTF()))
                }
                check(input.available() == 0)
                // Earlier effective captures lack preview proof. Legacy selections may include copied targets.
                return@use Original(id, generation, epoch, version == 5 && effectiveQuery)
            }
            check(uuid(input.readUTF()) == generation)
            uuid(input.readUTF())
            repeat(7) { check(input.readLong() >= 0) }
            val visible = input.readLong().also { check(it >= 0) }
            repeat(2) { check(input.readLong() in 0..visible) }
            uuid(input.readUTF())
            val complete = input.readBoolean()
            check(mode != LibraryCaptureMode.AllMatches || complete && expected <= visible)
            suffix(input, version, generation, epoch)
            check(input.available() == 0)
            Original(id, generation, epoch)
        }
    }

    /** Existing producer formats add collection proof and/or alias fence; neither can be ignored or guessed. */
    private fun suffix(input: DataInputStream, version: Int, generation: UUID, epoch: Long) {
        if (version == COLLECTION_VERSION || version == ALIAS_COLLECTION_VERSION) {
            check(uuid(input.readUTF()) == generation)
            check(input.readLong() == epoch)
            uuid(input.readUTF())
            check(input.readLong() >= 0)
            check(input.readLong() > 0)
        }
        if (version >= ALIAS_VERSION) check(input.readLong() >= 0)
    }

    private fun decode(value: String): Retired {
        check(value.toByteArray(Charsets.UTF_8).size <= MAX_BYTES)
        val fields = value.split('\n')
        check(fields.size == 6 && fields[0] == PREFIX)
        val capture = uuid(fields[1])
        val operation = uuid(fields[2])
        val original = original(fields[3])
        check(capture != operation && original.id == capture && digestPattern.matches(fields[4]) &&
            digestPattern.matches(fields[5]))
        val hash = MessageDigest.getInstance("SHA-256").digest(fields[3].toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        check(hash == fields[4])
        return Retired(capture, operation, original, fields[3], fields[4], fields[5])
    }

    private suspend fun lookup(db: PooledConnection, meta: StoreMeta, id: UUID): Lookup {
        val row = ObservedOutcomeRows(db, currentCoroutineContext()).read("operation_receipt",
            listOf(text("digest", MAX_BYTES), number("epoch"), number("revision")),
            "operationId=?", listOf(id.toString()), 1).singleOrNull() ?: return Lookup.Absent
        check(row.number(1) == meta.epoch && row.number(2) in 1..meta.revision)
        if (!row.text(0).startsWith(PREFIX + "\n")) return Lookup.Foreign
        val value = decode(row.text(0))
        check((id == value.capture || id == value.operation) && value.original.generation.toString() == meta.generation &&
            value.original.epoch <= meta.epoch)
        return Lookup.Owned(value)
    }

    suspend fun start(db: PooledConnection, meta: StoreMeta, command: LibraryCaptureCommand,
        digest: String): LibraryCaptureResult = when (val known = lookup(db, meta, command.operationId)) {
        Lookup.Absent -> LibraryCaptureResult.NotRecorded
        Lookup.Foreign -> LibraryCaptureResult.OperationIdReused
        is Lookup.Owned -> if (known.value.capture == command.operationId &&
            known.value.identity == command.identity() && known.value.startDigest == digest)
            LibraryCaptureResult.Retired(command.operationId) else LibraryCaptureResult.OperationIdReused
    }

    /** A prior committed retirement may be resolved despite later writes, but never across epoch/generation changes. */
    suspend fun resolve(db: PooledConnection, meta: StoreMeta, command: LibraryCaptureRetireCommand,
        digest: String): LibraryCaptureRetireResult {
        if (command.authority.generation.toString() != meta.generation || command.authority.epoch != meta.epoch)
            return LibraryCaptureRetireResult.Changed
        when (val known = lookup(db, meta, command.operationId)) {
            Lookup.Foreign -> return LibraryCaptureRetireResult.OperationIdReused
            is Lookup.Owned -> return if (known.value.operation == command.operationId &&
                known.value.capture == command.expected.operationId && known.value.retireDigest == digest)
                LibraryCaptureRetireResult.Retired(known.value.capture) else LibraryCaptureRetireResult.OperationIdReused
            Lookup.Absent -> Unit
        }
        if (foreignOwner(db, command)) return LibraryCaptureRetireResult.OperationIdReused
        return when (val known = lookup(db, meta, command.expected.operationId)) {
            Lookup.Absent -> LibraryCaptureRetireResult.NotRecorded
            Lookup.Foreign -> LibraryCaptureRetireResult.OperationIdReused
            is Lookup.Owned -> if (known.value.capture == command.expected.operationId)
                LibraryCaptureRetireResult.Changed else LibraryCaptureRetireResult.OperationIdReused
        }
    }

    /** Table-local operation namespaces must not be poisoned by a new global tombstone UUID. */
    private suspend fun foreignOwner(db: PooledConnection, command: LibraryCaptureRetireCommand): Boolean {
        val ids = listOf(command.operationId.toString(), command.expected.operationId.toString())
        val rows = ObservedOutcomeRows(db, currentCoroutineContext())
        if (rows.read("library_capture_job", listOf(text("operationId", 36)), "operationId=?",
                listOf(ids[0]), 1).isNotEmpty()) return true
        for ((table, column) in listOf("library_favorite_job" to "jobId", "library_favorite_receipt" to "operationId",
                "library_selection_receipt" to "operationId")) {
            if (rows.read(table, listOf(text(column, 36)), "$column IN (?,?)", ids, 2).isNotEmpty()) return true
        }
        return false
    }

    /** Both identities are reserved atomically; this guard does not clear receipts or roll their epoch. */
    suspend fun record(db: PooledConnection, meta: StoreMeta, command: LibraryCaptureRetireCommand,
        digest: String, identity: String, startDigest: String): LibraryCaptureRetireResult {
        val known = resolve(db, meta, command, digest)
        if (known != LibraryCaptureRetireResult.NotRecorded) return known
        check(digest == command.digest())
        val payload = "$PREFIX\n${command.expected.operationId}\n${command.operationId}\n$identity\n$startDigest\n$digest"
        val decoded = decode(payload)
        check(decoded.original.generation == command.expected.generation && decoded.original.epoch == command.expected.epoch)
        val bytes = payload.toByteArray(Charsets.UTF_8).size.toLong()
        if (meta.revision == Long.MAX_VALUE || !OperationReceipts.hasCapacity(meta, bytes, copies = 2))
            return LibraryCaptureRetireResult.Capacity
        val next = meta.revision + 1
        OperationReceipts.record(db, decoded.capture, payload, meta.epoch, next, bytes)
        OperationReceipts.record(db, decoded.operation, payload, meta.epoch, next, bytes)
        val result = LibraryCaptureRetireResult.Retired(decoded.capture)
        check(resolve(db, meta.copy(revision = next), command, digest) == result)
        return result
    }
}
