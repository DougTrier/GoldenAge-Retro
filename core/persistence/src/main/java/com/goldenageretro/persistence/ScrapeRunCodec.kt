/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.UUID

/** GSJ1/v1/v2 shape validation. A decoded value establishes neither durability nor execution authority. */
internal object ScrapeRunCodec {
    const val HEADER_BYTES = 160
    const val PENDING_BYTES = 40
    const val BINDING_BYTES = 32
    const val MAX_BYTES = HEADER_BYTES + ScrapeRunRecord.MAX_PENDING * PENDING_BYTES + BINDING_BYTES
    private const val MAGIC = 0x47534a31
    private const val VERSION = 1
    private const val BOUND_VERSION = 2
    private const val HEX_DIGITS_PER_BYTE = 2
    private const val HEX_RADIX = 16
    private const val BYTE_MASK = 255

    fun encode(record: ScrapeRunRecord): ByteArray {
        val bytes = ByteArrayOutputStream(MAX_BYTES)
        DataOutputStream(bytes).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(if (record.plan.options.credentialBinding == null) VERSION else BOUND_VERSION)
            val plan = record.plan
            val identity = plan.identity
            out.uuid(identity.jobId)
            out.uuid(identity.generation)
            out.uuid(identity.captureId)
            out.uuid(identity.snapshotId)
            out.writeLong(identity.epoch)
            out.writeLong(record.revision)
            out.writeLong(plan.options.credentialRevision)
            out.writeLong(plan.total)
            out.writeByte(plan.options.provider.wireId)
            out.writeInt(plan.options.roles)
            out.writeByte(if (plan.options.details) 1 else 0)
            out.writeByte(record.state.wireId)
            for (count in record.counts.outcomes) out.writeLong(count)
            out.writeLong(record.counts.requests)
            out.writeLong(record.claimed)
            out.writeByte(record.pending.size)
            for (pending in record.pending) {
                out.uuid(pending.gameId)
                out.uuid(pending.attemptId)
                out.writeLong(pending.ordinal)
            }
            record.plan.options.credentialBinding?.chunked(HEX_DIGITS_PER_BYTE)?.forEach {
                out.writeByte(it.toInt(HEX_RADIX))
            }
        }
        return bytes.toByteArray()
    }

    fun decode(bytes: ByteArray): ScrapeRunRecord? {
        if (bytes.size !in HEADER_BYTES..MAX_BYTES) return null
        return try {
            DataInputStream(ByteArrayInputStream(bytes.copyOf())).use { input ->
                require(input.readInt() == MAGIC)
                val version = input.readInt().also { require(it == VERSION || it == BOUND_VERSION) }
                val job = input.uuid()
                val generation = input.uuid()
                val capture = input.uuid()
                val snapshot = input.uuid()
                val epoch = input.readLong()
                val revision = input.readLong()
                val credential = input.readLong()
                val total = input.readLong()
                val providerId = input.readUnsignedByte()
                val provider = requireNotNull(ScrapeRunProvider.entries.firstOrNull { it.wireId == providerId })
                val roles = input.readInt()
                val details = input.readUnsignedByte().also { require(it in 0..1) } == 1
                val stateId = input.readUnsignedByte()
                val state = requireNotNull(ScrapeRunState.entries.firstOrNull { it.wireId == stateId })
                val counts = ScrapeRunCounts(input.readLong(), input.readLong(), input.readLong(),
                    input.readLong(), input.readLong())
                val claimed = input.readLong()
                val size = input.readUnsignedByte().also { require(it <= ScrapeRunRecord.MAX_PENDING) }
                val pending = List(size) { ScrapeRunPending(input.uuid(), input.uuid(), input.readLong()) }
                val binding = if (version == BOUND_VERSION) ByteArray(BINDING_BYTES).also(input::readFully)
                    .joinToString("") { "%02x".format(it.toInt() and BYTE_MASK) } else null
                require(input.available() == 0)
                val identity = ScrapeRunIdentity(job, generation, capture, snapshot, epoch)
                ScrapeRunRecord(ScrapeRunPlan(identity, total,
                    ScrapeRunOptions(provider, roles, details, credential, binding)),
                    revision, state, counts, claimed, pending)
            }
        } catch (_: IOException) { null }
            catch (_: IllegalArgumentException) { null }
    }

    private fun DataOutputStream.uuid(value: UUID) {
        writeLong(value.mostSignificantBits)
        writeLong(value.leastSignificantBits)
    }

    private fun DataInputStream.uuid(): UUID = UUID(readLong(), readLong())
}
