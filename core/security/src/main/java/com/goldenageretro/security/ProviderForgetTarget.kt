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

/** Exact observed intent, never a lease. Later changes require a fresh explicit user decision. */
internal class ProviderForgetTarget(val vault: UUID, val epoch: UUID, val provider: UUID,
    val generation: UUID, val bindingRevision: Long, val secretRevision: Long) {
    fun request(operation: UUID): SecretRequest = checkNotNull(SecretRequest.create(
        SecretRequestIdentity(vault, epoch, operation, provider, bindingRevision, secretRevision,
            SecretPurpose.ProviderCredential, SecretOperationKind.Forget), scope(generation), byteArrayOf()))

    override fun toString(): String = "ProviderForgetTarget"

    companion object {
        /** GRPF version1 names only the exact generation; GROP binds the remaining intent. */
        fun scope(generation: UUID): ByteArray = ByteBuffer.allocate(21).putInt(0x47525046).put(1)
            .putLong(generation.mostSignificantBits).putLong(generation.leastSignificantBits).array()
    }
}

/** Historical durable cleanup evidence; never authority to clear or revoke a later credential. */
internal class ProviderForgetReceipt(val context: VaultContext, val operation: UUID) {
    override fun toString(): String = "ProviderForgetReceipt"
}
