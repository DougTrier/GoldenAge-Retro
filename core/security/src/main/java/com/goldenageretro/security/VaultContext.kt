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

/** Stable wire values; a purpose never grants the caller permission to use a credential. */
internal enum class SecretPurpose(val wire: Byte) {
    ProviderCredential(1), RememberedPeer(2), SecretDraft(3),
}

/**
 * Immutable authenticated identity supplied by the current vault authority, never an import.
 * Revision is generation-local and positive. Binding scope is additionally checked inside
 * the encrypted payload by the owning consumer before any external use (INV-49/113).
 */
internal class VaultContext(
    val vault: UUID,
    val binding: UUID,
    val generation: UUID,
    val revision: Long,
    val purpose: SecretPurpose,
) {
    init { require(revision > 0) { "Invalid secret revision" } }

    /** Returns a new fixed-size canonical AAD buffer; contains no plaintext scope or secret. */
    fun encode(): ByteArray = ByteBuffer.allocate(62).apply {
        putInt(0x47524141) // GRAA
        put(1)
        put(purpose.wire)
        for (id in listOf(vault, binding, generation)) {
            putLong(id.mostSignificantBits)
            putLong(id.leastSignificantBits)
        }
        putLong(revision)
    }.array()

    override fun toString(): String = "VaultContext"
}
