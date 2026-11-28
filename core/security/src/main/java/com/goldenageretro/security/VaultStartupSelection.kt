/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

/** Startup route evidence only; a reader must pin it before existing-only journal/key validation. */
internal class VaultStartupSelection private constructor(val kind: Kind, val root: VaultRootIdentity?) {
    enum class Kind { Fresh, Legacy, Selected }

    override fun toString(): String = "VaultStartupSelection"

    companion object {
        /** Null requires recovery; incomplete material never authorizes bootstrap or legacy fallback. */
        fun inspect(snapshot: VaultStartupSnapshot): VaultStartupSelection? = when {
            !consistent(snapshot) -> null
            snapshot.parent == null -> fresh(snapshot)
            snapshot.container == null -> legacy(snapshot)
            else -> selected(snapshot)
        }

        private fun fresh(snapshot: VaultStartupSnapshot): VaultStartupSelection? =
            if (snapshot.container == null && snapshot.roots.isEmpty() && snapshot.controls.isEmpty()) {
                VaultStartupSelection(Kind.Fresh, null)
            } else null

        private fun legacy(snapshot: VaultStartupSnapshot): VaultStartupSelection? {
            val root = snapshot.roots.singleOrNull()?.identity
            val anchored = root != null && root.root == null && root.vault != null
            return if (snapshot.controls.isEmpty() && anchored) VaultStartupSelection(Kind.Legacy, root) else null
        }

        private fun selected(snapshot: VaultStartupSnapshot): VaultStartupSelection? {
            if (snapshot.controls.keys.any { it in pending }) return null
            val intent = snapshot.controls[VaultControlSlot.Replacement]?.file?.record()
                as? VaultControlRecord.Replacement ?: return null
            if (snapshot.base != intent.namespace.base || snapshot.parent != intent.namespace.parent ||
                snapshot.container != intent.namespace.container) return null
            val phases = VaultReplacementPhases(intent)
            if (!exact(snapshot, VaultControlSlot.Selected, phases.selectionBytes()) ||
                !exact(snapshot, VaultControlSlot.Completed, phases.completionBytes())) return null
            val candidate = snapshot.roots.singleOrNull { it.identity == intent.candidate } ?: return null
            val retained = snapshot.roots.filter { it !== candidate }
            val exactRetained = retained.size == intent.sources.size &&
                retained.zip(intent.sources).all { (a, b) -> sameRetainedRoot(a, b) }
            if (!exactRetained) return null
            // Completion is historical. Current data and retained payload hashes are not a fresh bootstrap test.
            return VaultStartupSelection(Kind.Selected, candidate.identity)
        }

        private fun sameRetainedRoot(a: VaultStartupRoot, b: VaultRootObservation): Boolean =
            a.identity == b.identity && a.directory == VaultDirectoryIdentity(b.device, b.inode)

        private fun consistent(snapshot: VaultStartupSnapshot): Boolean {
            val roots = snapshot.roots
            val namespace = listOfNotNull(snapshot.base, snapshot.parent, snapshot.container)
            val directories = roots.map { it.directory }
            val names = roots.map { it.identity.root?.toString().orEmpty() }
            val vaults = roots.mapNotNull { it.identity.vault }
            return roots.size <= VaultControlRecord.MAX_PRESERVED + 1 &&
                namespace.distinct().size == namespace.size && directories.distinct().size == directories.size &&
                directories.none { it in namespace } && names.zipWithNext().all { (a, b) -> a < b } &&
                vaults.distinct().size == vaults.size && snapshot.controls.all { (slot, entry) -> slot == entry.slot }
        }

        private fun exact(snapshot: VaultStartupSnapshot, slot: VaultControlSlot, bytes: ByteArray): Boolean =
            snapshot.controls[slot]?.file?.copyBytes()?.contentEquals(bytes) == true

        private val pending = setOf(VaultControlSlot.ReplacementPending,
            VaultControlSlot.SelectedPending, VaultControlSlot.CompletedPending)
    }
}
