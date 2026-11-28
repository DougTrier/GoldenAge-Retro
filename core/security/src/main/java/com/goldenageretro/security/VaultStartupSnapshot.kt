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

/** Bounded startup topology only; no journal/ciphertext content or readiness is established. */
internal class VaultStartupSnapshot(
    val base: VaultDirectoryIdentity,
    val parent: VaultDirectoryIdentity?,
    val container: VaultDirectoryIdentity?,
    roots: List<VaultStartupRoot>,
    controls: Map<VaultControlSlot, VaultControlEntry>,
) {
    val roots: List<VaultStartupRoot> = Collections.unmodifiableList(roots.toList())
    val controls: Map<VaultControlSlot, VaultControlEntry> = Collections.unmodifiableMap(controls.toMap())

    /** Fresh acquisition must bind exact anchors and controls, not just decoded UUIDs. */
    fun sameEvidence(other: VaultStartupSnapshot): Boolean =
        base == other.base && parent == other.parent && container == other.container &&
            roots.size == other.roots.size && roots.zip(other.roots).all { (a, b) ->
                a.identity == b.identity && a.directory == b.directory && a.anchor?.digest == b.anchor?.digest
            } && controls.keys == other.controls.keys && controls.all { (slot, a) ->
                val b = other.controls.getValue(slot)
                a.slot == b.slot && a.stage == b.stage && a.stageManifest == b.stageManifest &&
                    a.file?.digest == b.file?.digest && a.relocation == b.relocation
            }

    override fun toString(): String = "VaultStartupSnapshot"
}

/** Exact directory/anchor observation; missing or malformed anchor identity is not a fresh vault. */
internal class VaultStartupRoot(
    val identity: VaultRootIdentity,
    val directory: VaultDirectoryIdentity,
    val anchor: VaultControlFileObservation?,
) {
    override fun toString(): String = "VaultStartupRoot"
}
