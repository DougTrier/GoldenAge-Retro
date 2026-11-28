/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import java.nio.ByteBuffer
import java.util.UUID

/**
 * Canonical fixed fields shared by record framing and the derived observation frame.
 * Callers first validate their complete bounded shape; these helpers confer no parsing authority.
 */
internal object VaultControlFields {
    fun ByteBuffer.priorObservations(record: VaultControlRecord.Replacement) {
        for (identity in listOf(record.namespace.base, record.namespace.parent, record.namespace.container)) {
            putLong(identity.device); putLong(identity.inode)
        }
        control(record.previousSelection); control(record.previousCompletion)
    }

    fun ByteBuffer.sources(sources: List<VaultRootObservation>) {
        putInt(sources.size)
        sources.forEach {
            root(it.identity); putLong(it.device); putLong(it.inode); put(it.manifest.copyBytes())
        }
    }

    fun ByteBuffer.directory(): VaultDirectoryIdentity = VaultDirectoryIdentity(long, long)
    fun ByteBuffer.control(value: VaultControlObservation) {
        put(if (value.digest == null) 0.toByte() else 1.toByte()).put(0).putShort(0)
        put(value.digest?.copyBytes() ?: ByteArray(VaultControlDigest.BYTES))
    }

    fun ByteBuffer.control(): VaultControlObservation {
        val present = get().toInt()
        require(present in 0..1 && get().toInt() == 0 && short.toInt() == 0) { "Invalid control presence" }
        val value = ByteArray(VaultControlDigest.BYTES).also { get(it) }
        require(present == 1 || value.all { it == 0.toByte() }) { "Noncanonical absence" }
        return VaultControlObservation(if (present == 1) VaultControlDigest(value) else null)
    }

    fun ByteBuffer.id(): UUID = UUID(long, long)
    fun ByteBuffer.id(value: UUID) { putLong(value.mostSignificantBits); putLong(value.leastSignificantBits) }
    fun ByteBuffer.root(): VaultRootIdentity = VaultRootIdentity(
        id().takeUnless { it == VaultRootIdentity.ZERO }, id().takeUnless { it == VaultRootIdentity.ZERO },
    )
    fun ByteBuffer.root(value: VaultRootIdentity) {
        id(value.root ?: VaultRootIdentity.ZERO); id(value.vault ?: VaultRootIdentity.ZERO)
    }
    fun ByteBuffer.hash(): VaultControlDigest = VaultControlDigest(ByteArray(VaultControlDigest.BYTES).also { get(it) })
}
