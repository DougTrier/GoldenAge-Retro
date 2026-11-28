/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.security.MessageDigest
import java.util.UUID

/** Opaque provider-only identity; neither possession nor ordinary persistence authorizes secret use. */
data class ProviderCredentialReference(val vault: UUID, val generation: UUID, val secretRevision: Long) {
    init { require(secretRevision > 0) }
    override fun toString(): String = "ProviderCredentialReference"
}

/** Current ordinary cleanup result only; never a historical receipt or completed vault Forget. */
enum class ProviderReferenceClear {
    /** The exact handle/proof were cleared and the row revision advanced; configuration was retained. */
    Cleared,
    /** This row does not currently name the exact handle; other rows may still name its generation. */
    NotCurrent,
    /** Revision headroom is exhausted; the row and authority watches were left unchanged. */
    Capacity,
}

/** Original CAS proof survives metadata edits/receipt retirement; legacy null expectation grants no activation. */
data class ProviderReferenceProof(val storeGeneration: UUID, val operation: UUID, val revision: Long, val expectedRevision: Long?) {
    override fun toString(): String = "ProviderReferenceProof"
}

/** Concrete provider row change; clearing a handle is not completed vault Forget. */
sealed interface ProviderMutation {
    val providerId: UUID
    /** Atomically replaces configuration and its optional opaque credential reference. */
    class Put(val configuration: ProviderConnection, val reference: ProviderCredentialReference?) : ProviderMutation {
        override val providerId: UUID get() = configuration.providerId
        override fun toString(): String = "ProviderMutation.Put"
    }
    /** Removes only an already-cleared row at its exact revision; never deletes vault data. */
    class Remove(override val providerId: UUID) : ProviderMutation {
        override fun toString(): String = "ProviderMutation.Remove"
    }
}

/** Frozen domain input. No arbitrary secret/header fields or Android capability can enter this command. */
class ProviderCommand(val generation: UUID, val epoch: Long, val operationId: UUID,
    val expectedRevision: Long, val mutation: ProviderMutation) {
    /** Canonical ordinary receipt equality; validates command shape and contains no secret payload. */
    fun digest(): String {
        require(epoch > 0 && expectedRevision >= 0)
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("provider1\n$generation\n$epoch\n$operationId\n$expectedRevision\n${mutation.providerId}\n".toByteArray())
        when (val value = mutation) {
            is ProviderMutation.Put -> {
                require(value.reference == null || value.configuration.authentication != ProviderAuthentication.None)
                digest.update("put\n".toByteArray())
                val reference = value.reference
                digest.update(if (reference == null) "none\n".toByteArray() else
                    "${reference.vault}\n${reference.generation}\n${reference.secretRevision}\n".toByteArray())
                digest.update(value.configuration.encode())
            }
            is ProviderMutation.Remove -> { require(expectedRevision > 0); digest.update("remove\n".toByteArray()) }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    override fun toString(): String = "ProviderCommand"
}

/** Provider-local revision/epoch within the shared ordinary database generation. */
data class ProviderStatus(val generation: UUID, val revision: Long, val epoch: Long) {
    override fun toString(): String = "ProviderStatus"
}
/** Immutable current nonsecret row, opaque handle and original commit evidence. */
class ProviderRecord(val revision: Long, val configuration: ProviderConnection,
    val reference: ProviderCredentialReference?, val proof: ProviderReferenceProof?) {
    override fun toString(): String = "ProviderRecord"
}
/** One transactional status/row observation; null means verified absence, not read failure. */
class ProviderRead(val status: ProviderStatus, val record: ProviderRecord?) {
    override fun toString(): String = "ProviderRead"
}

/** Ordinary-store outcome only; Durable never certifies vault activation or secret use. */
sealed interface ProviderResult {
    /** Historical committed operation/revision; replay does not reapply the mutation. */
    data class Durable(val operationId: UUID, val revision: Long) : ProviderResult {
        override fun toString(): String = "ProviderResult.Durable"
    }
    /** Current row revision differs from the frozen expectation; no requested mutation applied. */
    data class Conflict(val actualRevision: Long) : ProviderResult
    /** Command belongs to another ordinary database generation. */
    data object WrongGeneration : ProviderResult
    /** No retained receipt and the admission epoch is expired; never blindly reissue. */
    data object OutcomeExpired : ProviderResult
    /** A retained operation has different command content or epoch. */
    data object OperationIdReused : ProviderResult
    /** Removal refused until the ordinary reference is explicitly cleared. */
    data object ReferencePresent : ProviderResult
    /** Command or proposed reference transition violates the bounded provider contract. */
    data object Invalid : ProviderResult
    /** A row/receipt/counter bound prevents the requested change; retained data stays intact. */
    data object Capacity : ProviderResult
    /** Another admitted writer owns the store; this call was not admitted. */
    data object Busy : ProviderResult
    /** Shared owner is closed and cannot admit this change. */
    data object Closed : ProviderResult
    /** Store is in explicit recovery; no normal write is allowed. */
    data object RecoveryRequired : ProviderResult
    /** A commit may have preceded a lost reply; reconcile the same operation identity. */
    data object OutcomeUnknown : ProviderResult
}
