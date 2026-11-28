/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

/** Exact fresh allocation evidence; neither an empty directory nor this request authorizes bootstrap. */
internal class VaultCandidateAllocation private constructor(
    private val before: VaultLayoutSnapshot,
    private val intent: VaultControlRecord.Replacement,
) {
    val root = checkNotNull(intent.candidate.root)
    val candidateBefore = candidate(before)
    private val phases = VaultReplacementPhases(intent)

    /** A directory appearing after an absent observation always requires a new explicit request. */
    fun matches(current: VaultLayoutSnapshot): Boolean = preserved(current) &&
        sameCandidate(candidateBefore, candidate(current))

    /** Only the live pinned directory may explain the one permitted new root. */
    fun allocated(
        current: VaultLayoutSnapshot, owned: VaultDirectoryIdentity, manifest: VaultControlDigest,
    ): Boolean {
        val actual = candidate(current)
        val original = candidateBefore
        val originalIdentity = original == null ||
            (original.device == owned.device && original.inode == owned.inode && original.manifest == manifest)
        return preserved(current) && originalIdentity && actual?.identity?.vault == null &&
            actual?.device == owned.device && actual.inode == owned.inode && actual.manifest == manifest
    }

    private fun candidate(snapshot: VaultLayoutSnapshot) = snapshot.roots.singleOrNull { it.identity.root == root }

    private fun preserved(current: VaultLayoutSnapshot): Boolean =
        phases.inspect(current) == VaultReplacementPhase.IntentPublished && noStages(current) &&
            current.journalBytes == before.journalBytes && current.cipherBytes == before.cipherBytes &&
            current.bundles == before.bundles && current.controlBytes == before.controlBytes &&
            current.controls.keys == before.controls.keys && before.controls.all { (slot, old) ->
                val actual = current.controls.getValue(slot)
                old.stage == actual.stage && old.stageManifest == actual.stageManifest &&
                    old.file?.digest == actual.file?.digest && old.relocation == actual.relocation
            }

    override fun toString(): String = "VaultCandidateAllocation"

    companion object {
        /** Independent full intent plus a complete observation; actual emptiness is checked by the adapter. */
        fun create(snapshot: VaultLayoutSnapshot, intent: VaultControlRecord.Replacement): VaultCandidateAllocation? {
            if (VaultReplacementPhases(intent).inspect(snapshot) != VaultReplacementPhase.IntentPublished ||
                !noStages(snapshot)) return null
            val result = VaultCandidateAllocation(snapshot, intent)
            return result.takeIf { it.candidateBefore?.identity?.vault == null }
        }

        private fun noStages(snapshot: VaultLayoutSnapshot): Boolean =
            listOf(VaultControlSlot.SelectedPending, VaultControlSlot.ReplacementPending,
                VaultControlSlot.CompletedPending)
                .none { it in snapshot.controls }

        private fun sameCandidate(a: VaultRootObservation?, b: VaultRootObservation?): Boolean = when {
            a == null || b == null -> a == null && b == null
            else -> a.identity == b.identity && a.device == b.device && a.inode == b.inode && a.manifest == b.manifest
        }
    }
}
