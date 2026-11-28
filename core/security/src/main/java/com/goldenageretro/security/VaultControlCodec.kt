/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import com.goldenageretro.security.VaultControlFields.control
import com.goldenageretro.security.VaultControlFields.directory
import com.goldenageretro.security.VaultControlFields.hash
import com.goldenageretro.security.VaultControlFields.id
import com.goldenageretro.security.VaultControlFields.priorObservations
import com.goldenageretro.security.VaultControlFields.root
import com.goldenageretro.security.VaultControlFields.sources
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Strict version2 framing; bounded copies, no filesystem effects and no secret/ownership authority. */
internal object VaultControlCodec {
    const val MAX_RECORD_BYTES = 492
    private const val HEADER_BYTES = 16
    private const val TRAILER_BYTES = 32
    private const val MAGIC = 0x47525643 // GRVC
    private const val OBSERVATION_MAGIC = 0x4752534f // GRSO
    private const val VERSION: Byte = 2
    private const val OBSERVATION_PREFIX_BYTES = 132
    private const val SELECTION = 1
    private const val REPLACEMENT = 2
    private const val COMPLETION = 3
    private const val ROOT_BYTES = 32
    private const val OBSERVATION_BYTES = 80
    private const val SELECTION_PREFIX_BYTES = 52
    private const val SELECTION_COUNT_OFFSET = 48
    private const val REPLACEMENT_PREFIX_BYTES = 204
    private const val REPLACEMENT_COUNT_OFFSET = 200
    private const val COMPLETION_BYTES = 80
    private const val MIN_RECORD_BYTES = HEADER_BYTES + SELECTION_PREFIX_BYTES + TRAILER_BYTES

    /** Invalid, unsupported, noncanonical and corrupted representations are all refused without details. */
    fun decode(bytes: ByteArray): VaultControlRecord? {
        if (bytes.size !in MIN_RECORD_BYTES..MAX_RECORD_BYTES) return null
        val owned = bytes.copyOf()
        val input = ByteBuffer.wrap(owned).order(ByteOrder.BIG_ENDIAN)
        if (input.int != MAGIC || input.get() != VERSION) return null
        val kind = input.get().toInt()
        if (input.short.toInt() != 0) return null
        val length = input.int
        if (input.int != 0 || length != owned.size - HEADER_BYTES - TRAILER_BYTES) return null
        val checksum = digest(owned, owned.size - TRAILER_BYTES)
        val trailer = owned.copyOfRange(owned.size - TRAILER_BYTES, owned.size)
        if (!MessageDigest.isEqual(checksum, trailer)) return null
        val payload = ByteBuffer.wrap(owned, HEADER_BYTES, length).slice().order(ByteOrder.BIG_ENDIAN)
        return try {
            when (kind) {
                SELECTION -> selection(payload)
                REPLACEMENT -> replacement(payload)
                COMPLETION -> if (length == COMPLETION_BYTES) {
                    VaultControlRecord.Completion(payload.id(), payload.hash(), payload.hash())
                } else null
                else -> null
            }
        } catch (_: IllegalArgumentException) {
            // Constructors enforce canonical identity, ordering and capacity, without provider data in errors.
            null
        }
    }

    /** Records already enforce semantic shape; each encoding is an independent canonical byte array. */
    fun encode(record: VaultControlRecord): ByteArray {
        val kind: Int
        val length: Int
        when (record) {
            is VaultControlRecord.Selection -> {
                kind = SELECTION; length = SELECTION_PREFIX_BYTES + ROOT_BYTES * record.retained.size
            }
            is VaultControlRecord.Replacement -> {
                kind = REPLACEMENT; length = REPLACEMENT_PREFIX_BYTES + OBSERVATION_BYTES * record.sources.size
            }
            is VaultControlRecord.Completion -> { kind = COMPLETION; length = COMPLETION_BYTES }
        }
        val out = ByteBuffer.allocate(HEADER_BYTES + length + TRAILER_BYTES).order(ByteOrder.BIG_ENDIAN)
        out.putInt(MAGIC).put(VERSION).put(kind.toByte()).putShort(0).putInt(length).putInt(0)
        out.id(record.operation)
        when (record) {
            is VaultControlRecord.Selection -> {
                out.root(record.current); out.putInt(record.retained.size)
                record.retained.forEach { out.root(it) }
            }
            is VaultControlRecord.Replacement -> {
                out.root(record.candidate)
                out.priorObservations(record)
                out.put(observationFingerprint(record).copyBytes())
                out.sources(record.sources)
            }
            is VaultControlRecord.Completion -> {
                out.put(record.intent.copyBytes()); out.put(record.selection.copyBytes())
            }
        }
        out.put(digest(out.array(), HEADER_BYTES + length))
        return out.array()
    }

    /** Exact full-record binding for a future validated completion; still not authentication. */
    fun fingerprint(record: VaultControlRecord): VaultControlDigest {
        val encoded = encode(record)
        return VaultControlDigest(digest(encoded, encoded.size))
    }

    /** Derived source comparison only; operation/candidate identity belongs to the full-record fingerprint. */
    fun observationFingerprint(record: VaultControlRecord.Replacement): VaultControlDigest {
        val out = ByteBuffer.allocate(OBSERVATION_PREFIX_BYTES + OBSERVATION_BYTES * record.sources.size)
            .order(ByteOrder.BIG_ENDIAN)
        out.putInt(OBSERVATION_MAGIC).put(VERSION).put(0).putShort(0)
        out.priorObservations(record)
        out.sources(record.sources)
        return VaultControlDigest(digest(out.array(), out.capacity()))
    }

    private fun selection(input: ByteBuffer): VaultControlRecord.Selection? {
        if (input.remaining() < SELECTION_PREFIX_BYTES) return null
        val count = input.getInt(SELECTION_COUNT_OFFSET)
        if (count !in 0..VaultControlRecord.MAX_PRESERVED ||
            input.remaining() != SELECTION_PREFIX_BYTES + ROOT_BYTES * count) return null
        val operation = input.id()
        val current = input.root()
        input.int
        return VaultControlRecord.Selection(operation, current, List(count) { input.root() })
    }

    private fun replacement(input: ByteBuffer): VaultControlRecord.Replacement? {
        if (input.remaining() < REPLACEMENT_PREFIX_BYTES) return null
        val count = input.getInt(REPLACEMENT_COUNT_OFFSET)
        if (count !in 0..VaultControlRecord.MAX_PRESERVED ||
            input.remaining() != REPLACEMENT_PREFIX_BYTES + OBSERVATION_BYTES * count) return null
        val operation = input.id()
        val candidate = input.root()
        val namespace = VaultNamespaceObservation(input.directory(), input.directory(), input.directory())
        val previousSelection = input.control()
        val previousCompletion = input.control()
        val expectedObservation = input.hash()
        input.int
        val sources = List(count) { VaultRootObservation(input.root(), input.long, input.long, input.hash()) }
        val record = VaultControlRecord.Replacement(
            operation, candidate, namespace, previousSelection, previousCompletion, sources,
        )
        return record.takeIf { observationFingerprint(it) == expectedObservation }
    }

    private fun digest(bytes: ByteArray, count: Int): ByteArray =
        MessageDigest.getInstance("SHA-256").apply { update(bytes, 0, count) }.digest()
}
