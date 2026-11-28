/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import java.util.Collections
import java.util.UUID

/**
 * Canonical bounded recovery records, not a capability to open, select, delete or replace a vault.
 * Parsed checksums and UUIDs never substitute for live source/owner validation (INV-48/113).
 */
internal sealed class VaultControlRecord(val operation: UUID) {
    init { require(operation != VaultRootIdentity.ZERO) { "Invalid operation" } }

    class Selection(
        operation: UUID,
        val current: VaultRootIdentity,
        retained: List<VaultRootIdentity>,
    ) : VaultControlRecord(operation) {
        val retained: List<VaultRootIdentity> = snapshot(retained)
        init { requirePreserved(current, this.retained) }
        override fun toString(): String = "VaultSelection"
    }

    class Replacement(
        operation: UUID,
        val candidate: VaultRootIdentity,
        val namespace: VaultNamespaceObservation,
        val previousSelection: VaultControlObservation,
        val previousCompletion: VaultControlObservation,
        sources: List<VaultRootObservation>,
    ) : VaultControlRecord(operation) {
        val sources: List<VaultRootObservation> = snapshot(sources)
        init {
            requirePreserved(candidate, this.sources.map { it.identity })
            val identities = this.sources.map { VaultDirectoryIdentity(it.device, it.inode) }
            require(identities.distinct().size == identities.size && identities.none(namespace::contains)) {
                "Duplicate source directory identity"
            }
        }
        override fun toString(): String = "VaultReplacementIntent"
    }

    class Completion(
        operation: UUID,
        val intent: VaultControlDigest,
        val selection: VaultControlDigest,
    ) : VaultControlRecord(operation) {
        override fun toString(): String = "VaultReplacementCompletion"
    }

    companion object {
        const val MAX_PRESERVED = 3
        private fun <T> snapshot(values: List<T>): List<T> {
            require(values.size <= MAX_PRESERVED) { "Invalid preserved bound" }
            return Collections.unmodifiableList(ArrayList(values))
        }

        private fun requirePreserved(current: VaultRootIdentity, preserved: List<VaultRootIdentity>) {
            require(current.complete && preserved.size <= MAX_PRESERVED) { "Invalid current root or retained bound" }
            val rootOrder = preserved.map { it.root?.toString().orEmpty() }
            require(rootOrder.zipWithNext().all { (a, b) -> a < b }) { "Noncanonical roots" }
            require(preserved.none { it.root == current.root }) { "Current root is retained" }
            val knownVaults = (preserved + current).mapNotNull { it.vault }
            require(knownVaults.distinct().size == knownVaults.size) { "Duplicate vault identity" }
        }
    }
}
