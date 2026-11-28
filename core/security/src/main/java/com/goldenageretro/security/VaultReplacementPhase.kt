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

/** Structural publication progress only; even Completed is neither key readiness nor durable acknowledgment. */
internal enum class VaultReplacementPhase { IntentPublished, SelectionPublished, CompletionPublished }

/**
 * Projects the three allowed control pairs without asking for overwritten prior controls (INV-90/91/113).
 * Every inspection needs a fresh complete snapshot under opening admission. This object is not a capability,
 * does not remember a readiness result, and never opens a root, repairs a journal or changes a control.
 */
internal class VaultReplacementPhases(private val intent: VaultControlRecord.Replacement) {
    private val intentBytes = VaultControlCodec.encode(intent)
    private val selection = VaultControlCodec.encode(VaultControlRecord.Selection(
        intent.operation, intent.candidate, intent.sources.map { it.identity },
    ))
    private val completion = VaultControlCodec.encode(VaultControlRecord.Completion(
        intent.operation, hash(intentBytes), hash(selection),
    ))

    fun selectionBytes(): ByteArray = selection.copyOf()
    fun completionBytes(): ByteArray = completion.copyOf()

    /** Null means inconsistent/unrecognized progress, never permission to erase or start another request. */
    fun inspect(snapshot: VaultLayoutSnapshot): VaultReplacementPhase? {
        val canonicalControls = snapshot.controls.all { (slot, entry) -> slot == entry.slot } &&
            exact(snapshot, VaultControlSlot.Replacement, intentBytes)
        if (!namespaceMatches(snapshot) || !rootsMatch(snapshot) || !canonicalControls) return null
        val phase = finalPair(snapshot) ?: return null
        val candidate = snapshot.roots.singleOrNull { it.identity.root == intent.candidate.root }
        val anchored = candidate?.identity == intent.candidate
        if (phase != VaultReplacementPhase.IntentPublished && !anchored) return null
        return phase.takeIf { stagesMatch(snapshot, phase, anchored) }
    }

    private fun finalPair(snapshot: VaultLayoutSnapshot): VaultReplacementPhase? {
        val oldSelection = prior(snapshot, VaultControlSlot.Selected, intent.previousSelection)
        val oldCompletion = prior(snapshot, VaultControlSlot.Completed, intent.previousCompletion)
        val newSelection = exact(snapshot, VaultControlSlot.Selected, selection)
        val newCompletion = exact(snapshot, VaultControlSlot.Completed, completion)
        // An intent cannot relabel its already-current candidate as fresh work.
        val ambiguousSelection = oldSelection && newSelection
        val ambiguousCompletion = oldCompletion && newCompletion
        if (ambiguousSelection || ambiguousCompletion) return null
        return when {
            oldSelection && oldCompletion -> VaultReplacementPhase.IntentPublished
            newSelection && oldCompletion -> VaultReplacementPhase.SelectionPublished
            newSelection && newCompletion -> VaultReplacementPhase.CompletionPublished
            else -> null
        }
    }

    private fun stagesMatch(
        snapshot: VaultLayoutSnapshot, phase: VaultReplacementPhase, anchored: Boolean,
    ): Boolean {
        val stages = pending.mapNotNull { snapshot.controls[it] }
        if (stages.isEmpty()) return true
        if (stages.size != 1) return false
        val stage = stages.single()
        return when (phase) {
            VaultReplacementPhase.IntentPublished -> anchored &&
                stage.slot == VaultControlSlot.SelectedPending && prefix(stage, selection)
            VaultReplacementPhase.SelectionPublished ->
                (stage.slot == VaultControlSlot.SelectedPending && stage.file == null) ||
                    (stage.slot == VaultControlSlot.CompletedPending && prefix(stage, completion))
            VaultReplacementPhase.CompletionPublished ->
                stage.slot == VaultControlSlot.CompletedPending && stage.file == null
        }
    }

    private fun namespaceMatches(snapshot: VaultLayoutSnapshot): Boolean =
        snapshot.base == intent.namespace.base && snapshot.parent == intent.namespace.parent &&
            snapshot.container == intent.namespace.container

    private fun rootsMatch(snapshot: VaultLayoutSnapshot): Boolean {
        val candidates = snapshot.roots.filter { it.identity.root == intent.candidate.root }
        if (candidates.size > 1) return false
        val candidate = candidates.singleOrNull()
        val knownWrongCandidate = candidate?.identity?.vault != null && candidate.identity != intent.candidate
        if (knownWrongCandidate) return false
        val preserved = snapshot.roots.filter { it.identity.root != intent.candidate.root }
        val identities = snapshot.roots.map { VaultDirectoryIdentity(it.device, it.inode) }
        val independent = identities.distinct().size == identities.size && identities.none(intent.namespace::contains)
        val exactSources = preserved.size == intent.sources.size && preserved.zip(intent.sources).all { (a, b) ->
            a.identity == b.identity && a.device == b.device && a.inode == b.inode && a.manifest == b.manifest
        }
        return independent && exactSources
    }

    private fun prior(
        snapshot: VaultLayoutSnapshot, slot: VaultControlSlot, observation: VaultControlObservation,
    ): Boolean {
        val file = snapshot.controls[slot]?.file
        if (file?.digest != observation.digest) return false
        return file == null || when (slot) {
            VaultControlSlot.Selected -> file.record() is VaultControlRecord.Selection
            VaultControlSlot.Completed -> file.record() is VaultControlRecord.Completion
            else -> false
        }
    }

    private fun exact(snapshot: VaultLayoutSnapshot, slot: VaultControlSlot, bytes: ByteArray): Boolean =
        snapshot.controls[slot]?.file?.copyBytes()?.contentEquals(bytes) == true

    private fun prefix(stage: VaultControlEntry, bytes: ByteArray): Boolean {
        val prefix = stage.file?.copyBytes() ?: return true
        return prefix.size <= bytes.size && prefix.indices.all { prefix[it] == bytes[it] }
    }

    override fun toString(): String = "VaultReplacementPhases"

    companion object {
        private val pending = listOf(VaultControlSlot.ReplacementPending,
            VaultControlSlot.SelectedPending, VaultControlSlot.CompletedPending)
        private fun hash(bytes: ByteArray) = VaultControlDigest(MessageDigest.getInstance("SHA-256").digest(bytes))
    }
}
