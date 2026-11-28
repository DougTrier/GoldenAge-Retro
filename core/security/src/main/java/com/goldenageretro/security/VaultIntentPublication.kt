/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security


/** Initial intent publication only; neither an observed prefix nor this request selects a vault. */
internal class VaultIntentPublication private constructor(
    private val before: VaultLayoutSnapshot,
    private val intent: VaultControlRecord.Replacement,
) {
    private val expected = VaultControlCodec.encode(intent)
    fun copyBytes(): ByteArray = expected.copyOf()

    /** Retry admits only exact original staging, or the complete effect with no remaining stage. */
    fun state(current: VaultLayoutSnapshot): VaultCaptureState {
        val final = current.controls[replacement]
        val originalFinal = before.controls[replacement]
        val replacedFinal = expected(originalFinal?.file) && !sameEntry(originalFinal, final)
        if (!unchanged(current) || replacedFinal) return VaultCaptureState.Conflict
        val stage = current.controls[pending]
        val exactOriginal = sameEntry(before.controls[pending], stage) && sameEntry(before.controls[replacement], final)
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
            sameEntry(before.controls[replacement], current.controls[replacement])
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
            sameEntry(before.controls[replacement], current.controls[replacement])
    }

    /** The matching final effect plus an absent/exact empty owned stage permits only final synchronization/cleanup. */
    fun published(
        current: VaultLayoutSnapshot, owned: VaultDirectoryIdentity?, file: VaultControlFileObservation,
    ): Boolean {
        val final = current.controls[replacement]?.file
        val stage = current.controls[pending]
        val emptyOwned = stage == null || (owned != null && stage.stage == owned && stage.file == null)
        return unchanged(current) && expected(final) && final?.relocation == file.relocation && emptyOwned
    }

    private fun unchanged(current: VaultLayoutSnapshot): Boolean = namespaceMatches(current, intent) &&
        rootsMatch(current.roots, intent.sources) && before.journalBytes == current.journalBytes &&
        before.cipherBytes == current.cipherBytes && before.bundles == current.bundles &&
        otherBytes(before) == otherBytes(current) &&
        VaultControlSlot.entries.filter { it != pending && it != replacement }
            .all { sameEntry(before.controls[it], current.controls[it]) }

    private fun expected(file: VaultControlFileObservation?): Boolean =
        file?.copyBytes()?.contentEquals(expected) == true

    private fun compatibleStage(snapshot: VaultLayoutSnapshot): Boolean {
        val prefix = snapshot.controls[pending]?.file?.copyBytes() ?: byteArrayOf()
        return prefix.size <= expected.size && prefix.indices.all { prefix[it] == expected[it] }
    }
    override fun toString(): String = "VaultIntentPublication"

    companion object {
        private val pending = VaultControlSlot.ReplacementPending
        private val replacement = VaultControlSlot.Replacement

        /** Full independently supplied intent plus exact fresh observation; no imported authority. */
        fun create(snapshot: VaultLayoutSnapshot, intent: VaultControlRecord.Replacement): VaultIntentPublication? {
            val namespace = namespaceMatches(snapshot, intent) && rootsMatch(snapshot.roots, intent.sources)
            val selected = snapshot.controls[VaultControlSlot.Selected]?.file
            val completed = snapshot.controls[VaultControlSlot.Completed]?.file
            val prior = selected?.digest == intent.previousSelection.digest &&
                completed?.digest == intent.previousCompletion.digest
            if (!namespace || !prior || !compatibleControls(snapshot)) return null
            val request = VaultIntentPublication(snapshot, intent)
            val final = snapshot.controls[replacement]?.file
            val compatible = request.compatibleStage(snapshot) &&
                (final == null || request.expected(final) || supersedes(snapshot, intent))
            return if (compatible) request else null
        }

        /**
         * A later explicit replacement may overwrite only a *completed* earlier intent: the observed
         * selection and completion must be exactly that intent's canonical pair, the new request must
         * carry a fresh operation, and the generation it selected must be among the preserved sources.
         * Its completion stays in place as the prior-completion evidence the new intent binds, so the
         * older operation expires through source/selection identity rather than being erased.
         * Anything else — an in-progress intent, a foreign record, a dropped selected root — stays refused.
         */
        private fun supersedes(snapshot: VaultLayoutSnapshot, intent: VaultControlRecord.Replacement): Boolean {
            val earlier = snapshot.controls[replacement]?.file?.record() as? VaultControlRecord.Replacement ?: return false
            val selected = snapshot.controls[VaultControlSlot.Selected]?.file ?: return false
            val completed = snapshot.controls[VaultControlSlot.Completed]?.file ?: return false
            val phases = VaultReplacementPhases(earlier)
            return earlier.operation != intent.operation && earlier.candidate.root != intent.candidate.root &&
                selected.copyBytes().contentEquals(phases.selectionBytes()) &&
                completed.copyBytes().contentEquals(phases.completionBytes()) &&
                intent.sources.any { it.identity.root == earlier.candidate.root }
        }

        private fun compatibleControls(snapshot: VaultLayoutSnapshot): Boolean {
            val selected = snapshot.controls[VaultControlSlot.Selected]?.file
            val completed = snapshot.controls[VaultControlSlot.Completed]?.file
            val kinds = (selected == null || selected.record() is VaultControlRecord.Selection) &&
                (completed == null || completed.record() is VaultControlRecord.Completion)
            val otherStages = listOf(VaultControlSlot.SelectedPending, VaultControlSlot.CompletedPending)
            return kinds && otherStages.none { it in snapshot.controls }
        }

        private fun namespaceMatches(snapshot: VaultLayoutSnapshot, intent: VaultControlRecord.Replacement): Boolean =
            snapshot.base == intent.namespace.base && snapshot.parent == intent.namespace.parent &&
                snapshot.container == intent.namespace.container

        private fun rootsMatch(a: List<VaultRootObservation>, b: List<VaultRootObservation>): Boolean =
            a.size == b.size && a.zip(b).all { (x, y) ->
                x.identity == y.identity && x.device == y.device && x.inode == y.inode && x.manifest == y.manifest
            }

        private fun otherBytes(snapshot: VaultLayoutSnapshot): Long = snapshot.controlBytes -
            (snapshot.controls[pending]?.file?.size ?: 0) - (snapshot.controls[replacement]?.file?.size ?: 0)

        private fun VaultControlFileObservation.sameIdentity(other: VaultControlFileObservation?): Boolean =
            device == other?.device && inode == other.inode

        private fun sameEntry(a: VaultControlEntry?, b: VaultControlEntry?): Boolean = when {
            a == null || b == null -> a == null && b == null
            else -> a.stage == b.stage && a.stageManifest == b.stageManifest && a.file?.digest == b.file?.digest &&
                a.relocation == b.relocation
        }
    }
}
