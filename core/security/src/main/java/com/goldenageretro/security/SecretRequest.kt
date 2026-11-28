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

/** Fixed domain separation for receipt equality, independent of the ciphertext generation. */
internal enum class SecretOperationKind(val wire: Byte) { Put(1), Draft(2), Forget(3) }

/**
 * Caller intent frozen before admission. Expected revisions refer to the ordinary binding
 * and vault secret, not an instruction to rebase to whatever happens to be current.
 */
internal class SecretRequestIdentity(
    val vault: UUID,
    val epoch: UUID,
    val operation: UUID,
    val binding: UUID,
    val expectedBindingRevision: Long,
    val expectedSecretRevision: Long,
    val purpose: SecretPurpose,
    val kind: SecretOperationKind,
) {
    fun valid(): Boolean {
        if (expectedBindingRevision < 0 || expectedSecretRevision < 0) return false
        if (expectedBindingRevision == 0L && expectedSecretRevision != 0L) return false
        return when (kind) {
            SecretOperationKind.Put -> purpose != SecretPurpose.SecretDraft
            SecretOperationKind.Draft -> purpose == SecretPurpose.SecretDraft
            SecretOperationKind.Forget -> expectedBindingRevision > 0 && expectedSecretRevision > 0
        }
    }

    override fun toString(): String = "SecretRequestIdentity"
}

/**
 * Immutable owned canonical plaintext request, kept only for bounded admission/retry work.
 * Never persist or log this representation; receipts retain only its protected MAC.
 */
internal class SecretRequest private constructor(
    val identity: SecretRequestIdentity,
    private val canonical: ByteArray,
) : AutoCloseable {
    private var closed = false

    /** Copy only after admission; the HMAC owner clears it even if the platform fails. */
    @Synchronized fun copyCanonical(): ByteArray? = if (closed) null else canonical.copyOf()

    /** Detaches admitted work from the caller's later close/cancellation. */
    @Synchronized fun frozenCopy(): SecretRequest? = if (closed) null else SecretRequest(identity, canonical.copyOf())

    /** Bounded payload for encryption; caller clears this plaintext copy in finally. */
    @Synchronized fun copyPayload(): ByteArray? {
        if (closed) return null
        return ByteArray(1 + canonical.size - PREFIX_BYTES).also {
            it[0] = 1
            canonical.copyInto(it, 1, PREFIX_BYTES)
        }
    }

    @Synchronized override fun close() {
        closed = true
        canonical.fill(0)
    }

    override fun toString(): String = "SecretRequest"

    companion object {
        const val MAX_ENCODED = 65_606
        private const val FIXED_BYTES = 95
        private const val PREFIX_BYTES = 87
        private const val MAGIC = 0x47524f50 // GROP

        /** Rejects impossible kind/purpose/revision/size combinations before allocating. */
        fun create(identity: SecretRequestIdentity, scope: ByteArray, secret: ByteArray): SecretRequest? {
            if (!identity.valid() || scope.size !in 1..SecretPayload.MAX_SCOPE ||
                secret.size > SecretPayload.MAX_SECRET) return null
            if (identity.kind == SecretOperationKind.Forget && secret.isNotEmpty()) return null
            val buffer = ByteBuffer.allocate(FIXED_BYTES + scope.size + secret.size)
            buffer.putInt(MAGIC).put(1).put(identity.kind.wire)
            for (id in listOf(identity.vault, identity.epoch, identity.operation, identity.binding)) {
                buffer.putLong(id.mostSignificantBits).putLong(id.leastSignificantBits)
            }
            buffer.putLong(identity.expectedBindingRevision).putLong(identity.expectedSecretRevision)
            buffer.put(identity.purpose.wire).putInt(scope.size).put(scope).putInt(secret.size).put(secret)
            return SecretRequest(identity, buffer.array())
        }
    }
}
