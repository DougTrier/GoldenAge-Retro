/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security


/** Exact fixed final-control transition; a prefix/readiness observation never grants consumer authority. */
internal class VaultPhasePublication private constructor(
    private val before: VaultLayoutSnapshot,
    val intent: VaultControlRecord.Replacement,
    val kind: VaultPhaseKind,
) {
    val pending = kind.pending
    val target = kind.target
    private val expected = kind.bytes(intent)
    fun copyBytes(): ByteArray = expected.copyOf()

    /** Retry admits only exact original staging, or the complete effect with no remaining stage. */
    fun state(current: VaultLayoutSnapshot): VaultCaptureState {
        val final = current.controls[target]
        val originalFinal = before.controls[target]
        val replacedFinal = expected(originalFinal?.file) && !sameEntry(originalFinal, final)
        if (!unchanged(current) || replacedFinal) return VaultCaptureState.Conflict
        val stage = current.controls[pending]
        val exactOriginal = sameEntry(before.controls[pending], stage) && sameEntry(before.controls[target], final)
        val originalFile = before.controls[pending]?.file
        val samePublishedFile = originalFile == null || originalFile.sameIdentity(final?.file)
        return when {
            expected(final?.file) && stage == null && samePublishedFile -> VaultCaptureState.Complete
            exactOriginal && expected(final?.file) && stage?.file == null -> VaultCaptureState.Complete
            exactOriginal -> VaultCaptureState.Ready
            else -> VaultCaptureState.Conflict
        }
    }

    /** Live stage/file handles justify only their own writes, never a changed root or prior control. */
    fun canAppend(current: VaultLayoutSnapshot, owned: VaultDirectoryIdentity): Boolean {
        val stage = current.controls[pending]
        val original = before.controls[pending]
        val exact = if (original == null) stage?.stage == owned && stage.file == null else sameEntry(original, stage)
        return unchanged(current) && stage?.stage == owned && exact &&
            sameEntry(before.controls[target], current.controls[target])
    }

    /** Checks the completed file against the descriptor-owned observation after appending. */
    fun staged(
        current: VaultLayoutSnapshot, owned: VaultDirectoryIdentity, file: VaultControlFileObservation,
    ): Boolean {
        val stage = current.controls[pending]
        val original = before.controls[pending]
        val originalIdentity = original == null || original.stage == owned
        val originalFile = original?.file == null || original.file.sameIdentity(file)
        return unchanged(current) && originalIdentity && originalFile && stage?.stage == owned &&
            stage.file?.digest == file.digest && expected(file) &&
            sameEntry(before.controls[target], current.controls[target])
    }

    /** The matching final effect plus an absent/exact empty owned stage permits only final synchronization/cleanup. */
    fun published(
        current: VaultLayoutSnapshot, owned: VaultDirectoryIdentity?, file: VaultControlFileObservation,
    ): Boolean {
        val final = current.controls[target]?.file
        val stage = current.controls[pending]
        val emptyOwned = stage == null || (owned != null && stage.stage == owned && stage.file == null)
        return unchanged(current) && expected(final) && final?.relocation == file.relocation && emptyOwned
    }

    private fun unchanged(current: VaultLayoutSnapshot): Boolean =
        VaultReplacementPhases(intent).inspect(current) in setOf(kind.before, kind.after) &&
        rootsMatch(before.roots, current.roots) && before.journalBytes == current.journalBytes &&
        before.cipherBytes == current.cipherBytes && before.bundles == current.bundles &&
        otherBytes(before) == otherBytes(current) &&
        VaultControlSlot.entries.filter { it != pending && it != target }
            .all { sameEntry(before.controls[it], current.controls[it]) }

    private fun otherBytes(snapshot: VaultLayoutSnapshot): Long = snapshot.controlBytes -
        (snapshot.controls[pending]?.file?.size ?: 0) - (snapshot.controls[target]?.file?.size ?: 0)

    private fun expected(file: VaultControlFileObservation?): Boolean =
        file?.copyBytes()?.contentEquals(expected) == true

    private fun compatibleStage(snapshot: VaultLayoutSnapshot): Boolean {
        val prefix = snapshot.controls[pending]?.file?.copyBytes() ?: byteArrayOf()
        return prefix.size <= expected.size && prefix.indices.all { prefix[it] == expected[it] }
    }
    override fun toString(): String = "VaultPhasePublication"

    companion object {
        /** Full intent and current observed candidate; actual readiness is reacquired by the admitted writer. */
        fun create(
            snapshot: VaultLayoutSnapshot, intent: VaultControlRecord.Replacement, kind: VaultPhaseKind,
        ): VaultPhasePublication? {
            val phase = VaultReplacementPhases(intent).inspect(snapshot)
            val ownPhase = phase == kind.before || phase == kind.after
            val otherStage = snapshot.controls.keys.any { it in pendingSlots && it != kind.pending }
            val candidate = snapshot.roots.singleOrNull { it.identity == intent.candidate }
            if (!ownPhase || otherStage || candidate == null) return null
            val request = VaultPhasePublication(snapshot, intent, kind)
            return if (request.compatibleStage(snapshot)) request else null
        }

        private val pendingSlots = setOf(VaultControlSlot.ReplacementPending,
            VaultControlSlot.SelectedPending, VaultControlSlot.CompletedPending)

        private fun rootsMatch(a: List<VaultRootObservation>, b: List<VaultRootObservation>): Boolean =
            a.size == b.size && a.zip(b).all { (x, y) ->
                x.identity == y.identity && x.device == y.device && x.inode == y.inode && x.manifest == y.manifest
            }

        private fun VaultControlFileObservation.sameIdentity(other: VaultControlFileObservation?): Boolean =
            device == other?.device && inode == other.inode

        private fun sameEntry(a: VaultControlEntry?, b: VaultControlEntry?): Boolean = when {
            a == null || b == null -> a == null && b == null
            else -> a.stage == b.stage && a.stageManifest == b.stageManifest && a.file?.digest == b.file?.digest &&
                a.relocation == b.relocation
        }
    }
}


/** Only these two canonical targets are writable; names/bytes cannot be supplied by callers. */
internal enum class VaultPhaseKind(
    val target: VaultControlSlot, val pending: VaultControlSlot,
    val before: VaultReplacementPhase, val after: VaultReplacementPhase,
) {
    Selection(VaultControlSlot.Selected, VaultControlSlot.SelectedPending,
        VaultReplacementPhase.IntentPublished, VaultReplacementPhase.SelectionPublished),
    Completion(VaultControlSlot.Completed, VaultControlSlot.CompletedPending,
        VaultReplacementPhase.SelectionPublished, VaultReplacementPhase.CompletionPublished);

    fun bytes(intent: VaultControlRecord.Replacement): ByteArray = when (this) {
        Selection -> VaultReplacementPhases(intent).selectionBytes()
        Completion -> VaultReplacementPhases(intent).completionBytes()
    }
}
