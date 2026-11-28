/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import java.security.MessageDigest
import java.util.UUID

/** Immutable integrity value. This is neither authentication nor ownership evidence (INV-113). */
internal class VaultControlDigest(bytes: ByteArray) {
    private val value: ByteArray
    init {
        require(bytes.size == BYTES) { "Invalid digest size" }
        value = bytes.copyOf()
    }

    fun copyBytes(): ByteArray = value.copyOf()
    override fun equals(other: Any?): Boolean =
        other is VaultControlDigest && MessageDigest.isEqual(value, other.value)
    override fun hashCode(): Int = value.contentHashCode()
    override fun toString(): String = "VaultControlDigest"

    companion object {
        const val BYTES = 32
    }
}

/** Null root means fixed legacy v1; null vault means an unknown preserved identity, never a current one. */
internal data class VaultRootIdentity(val root: UUID?, val vault: UUID?) {
    init {
        require(root != ZERO && vault != ZERO) { "Invalid root identity" }
    }

    val complete: Boolean get() = root != null && vault != null
    override fun toString(): String = "VaultRootIdentity"

    companion object {
        val ZERO: UUID = UUID(0, 0)
    }
}

/**
 * Original no-follow source observation; inode/device are opaque bit patterns.
 * Only the future qualified filesystem inspector can establish that the manifest was complete.
 */
internal class VaultRootObservation(
    val identity: VaultRootIdentity,
    val device: Long,
    val inode: Long,
    val manifest: VaultControlDigest,
) {
    init { require(inode != 0L) { "Invalid source identity" } }
    override fun toString(): String = "VaultRootObservation"
}
