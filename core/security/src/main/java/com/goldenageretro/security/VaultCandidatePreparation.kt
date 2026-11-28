/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

/** Fresh exact candidate evidence, not durable authorization or a reconstructed key reservation. */
internal class VaultCandidatePreparation private constructor(
    private val before: VaultLayoutSnapshot,
    val intent: VaultControlRecord.Replacement,
    val candidate: VaultRootObservation,
) {
    val root = checkNotNull(intent.candidate.root)
    val vault = checkNotNull(intent.candidate.vault)
    private val phases = VaultReplacementPhases(intent)

    fun matches(current: VaultLayoutSnapshot): Boolean = preserved(current) &&
        current.roots.single { it.identity.root == root }.manifest == candidate.manifest &&
        current.journalBytes == before.journalBytes

    /** Only this candidate's content may change; every retained root and control stays exact. */
    fun preserved(current: VaultLayoutSnapshot): Boolean {
        val live = current.roots.singleOrNull { it.identity.root == root }
        return phases.inspect(current) == VaultReplacementPhase.IntentPublished &&
            live?.device == candidate.device && live.inode == candidate.inode &&
            current.cipherBytes == before.cipherBytes && current.bundles == before.bundles &&
            current.controlBytes == before.controlBytes && current.controls.keys == before.controls.keys &&
            before.controls.all { (slot, old) ->
                val actual = current.controls.getValue(slot)
                old.stage == actual.stage && old.stageManifest == actual.stageManifest &&
                    old.file?.digest == actual.file?.digest && old.relocation == actual.relocation
            }
    }

    override fun toString(): String = "VaultCandidatePreparation"

    companion object {
        fun create(snapshot: VaultLayoutSnapshot, intent: VaultControlRecord.Replacement): VaultCandidatePreparation? {
            if (VaultReplacementPhases(intent).inspect(snapshot) != VaultReplacementPhase.IntentPublished) return null
            if (snapshot.controls.keys.any { it in pending }) return null
            val candidate = snapshot.roots.singleOrNull { it.identity.root == intent.candidate.root } ?: return null
            return VaultCandidatePreparation(snapshot, intent, candidate)
        }

        private val pending = setOf(VaultControlSlot.SelectedPending,
            VaultControlSlot.ReplacementPending, VaultControlSlot.CompletedPending)
    }
}
