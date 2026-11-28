/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

/** Opaque directory identity, not a path or a claim that a live directory is safe. */
internal data class VaultDirectoryIdentity(val device: Long, val inode: Long) {
    init { require(inode != 0L) { "Invalid directory identity" } }
    override fun toString(): String = "VaultDirectoryIdentity"
}

/** Independently revalidated ancestry; protocol-owned child changes do not replace these identities. */
internal data class VaultNamespaceObservation(
    val base: VaultDirectoryIdentity,
    val parent: VaultDirectoryIdentity,
    val container: VaultDirectoryIdentity,
) {
    private val identities = setOf(base, parent, container)
    init { require(identities.size == DIRECTORY_COUNT) { "Duplicate namespace identity" } }
    fun contains(identity: VaultDirectoryIdentity): Boolean = identity in identities
    override fun toString(): String = "VaultNamespaceObservation"

    private companion object { const val DIRECTORY_COUNT = 3 }
}

/** Explicit absence differs from every present digest; acquisition remains a filesystem gate. */
internal data class VaultControlObservation(val digest: VaultControlDigest?) {
    override fun toString(): String = "VaultControlObservation"
}
