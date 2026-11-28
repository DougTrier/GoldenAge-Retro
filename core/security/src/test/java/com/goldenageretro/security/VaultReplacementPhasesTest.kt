/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

/** Cross-record policy: a well-formed individual record is insufficient to recognize replacement progress. */
class VaultReplacementPhasesTest {
    private val selected = VaultControlSlot.Selected
    private val completed = VaultControlSlot.Completed
    private val replacement = VaultControlSlot.Replacement
    private val namespace = VaultNamespaceObservation(
        VaultDirectoryIdentity(1, 1), VaultDirectoryIdentity(1, 2), VaultDirectoryIdentity(1, 3),
    )
    private val candidate = VaultRootIdentity(id(200), id(201))
    private val sources = listOf(
        root(null, null, 10), root(id(20), id(21), 20), root(id(30), id(31), 30),
    )
    private val oldSelection = entry(selected, VaultControlCodec.encode(
        VaultControlRecord.Selection(id(40), sources[1].identity, listOf(sources[0].identity, sources[2].identity)),
    ))
    private val oldCompletion = entry(completed, VaultControlCodec.encode(
        VaultControlRecord.Completion(id(40), hash(byteArrayOf(1)), hash(byteArrayOf(2))),
    ))
    private val intent = intent()
    private val phases = VaultReplacementPhases(intent)
    private val candidateRoot = root(candidate.root, candidate.vault, 200)

    @Test fun exhaustiveFinalPairsAcceptExactlyThreeProjectedStates() {
        val selections = listOf(oldSelection, entry(selected, phases.selectionBytes()), null,
            entry(selected, byteArrayOf(1)), entry(selected, VaultControlCodec.encode(
                VaultControlRecord.Selection(id(900), candidate, sources.map { it.identity }),
            )))
        val completions = listOf(oldCompletion, entry(completed, phases.completionBytes()), null,
            entry(completed, byteArrayOf(1)), entry(completed, VaultControlCodec.encode(
                VaultControlRecord.Completion(id(900), hash(byteArrayOf(1)), hash(byteArrayOf(2))),
            )))
        for ((s, selection) in selections.withIndex()) for ((c, completion) in completions.withIndex()) {
            val expected = when (s to c) {
                0 to 0 -> VaultReplacementPhase.IntentPublished
                1 to 0 -> VaultReplacementPhase.SelectionPublished
                1 to 1 -> VaultReplacementPhase.CompletionPublished
                else -> null
            }
            assertEquals("pair $s/$c", expected, phases.inspect(layout(selection, completion)))
        }
    }

    @Test fun completionBindsWholeCanonicalRecordsNotChecksumsOrMetadata() {
        val selection = phases.selectionBytes()
        val bytes = VaultControlCodec.encode(intent)
        val decoded = VaultControlCodec.decode(phases.completionBytes()) as VaultControlRecord.Completion
        assertEquals(intent.operation, decoded.operation)
        assertEquals(hash(bytes), decoded.intent)
        assertEquals(hash(selection), decoded.selection)
        for (bad in listOf(
            VaultControlRecord.Completion(intent.operation, hash(bytes.takeLast(32).toByteArray()), hash(selection)),
            VaultControlRecord.Completion(intent.operation, hash(bytes), hash(selection.takeLast(32).toByteArray())),
            VaultControlRecord.Completion(intent.operation, oldSelection.file!!.digest, oldCompletion.file!!.digest),
        )) assertNull(phases.inspect(layout(entry(selected, selection), entry(completed, VaultControlCodec.encode(bad)))))
    }

    @Test fun zeroToThreePreservedSourcesAndAbsentPriorControlsAreSupported() {
        for (count in 0..3) {
            val request = intent(sources = sources.take(count), selection = null, completion = null)
            val policy = VaultReplacementPhases(request)
            val roots = request.sources + candidateRoot
            assertEquals(VaultReplacementPhase.IntentPublished, policy.inspect(layout(null, null, request, roots)))
            assertEquals(VaultReplacementPhase.SelectionPublished,
                policy.inspect(layout(entry(selected, policy.selectionBytes()), null, request, roots)))
            assertEquals(VaultReplacementPhase.CompletionPublished,
                policy.inspect(layout(entry(selected, policy.selectionBytes()), entry(completed, policy.completionBytes()),
                    request, roots)))
        }
    }

    @Test fun everySelectedAndCompletedPrefixRequiresItsOwnPhaseAndExactBytes() {
        for ((slot, bytes) in listOf(VaultControlSlot.SelectedPending to phases.selectionBytes(),
            VaultControlSlot.CompletedPending to phases.completionBytes())) {
            val selection = if (slot == VaultControlSlot.SelectedPending) oldSelection else entry(selected, phases.selectionBytes())
            val expected = if (slot == VaultControlSlot.SelectedPending) VaultReplacementPhase.IntentPublished
                else VaultReplacementPhase.SelectionPublished
            for (length in 0..bytes.size) {
                val prefix = bytes.copyOf(length)
                assertEquals(expected, phases.inspect(layout(selection, extra = mapOf(slot to entry(slot, prefix)))))
                if (length > 0) {
                    prefix[length - 1] = (prefix[length - 1].toInt() xor 1).toByte()
                    assertNull(phases.inspect(layout(selection, extra = mapOf(slot to entry(slot, prefix)))))
                }
            }
            assertNull(phases.inspect(layout(selection, extra = mapOf(slot to entry(slot, bytes + 0)))))
        }
    }

    @Test fun stageMatrixRejectsConcurrentObsoleteAndUncleanedIntentStages() {
        val phasesByPair = listOf(oldSelection to oldCompletion,
            entry(selected, phases.selectionBytes()) to oldCompletion,
            entry(selected, phases.selectionBytes()) to entry(completed, phases.completionBytes()))
        val slots = listOf(VaultControlSlot.ReplacementPending, VaultControlSlot.SelectedPending, VaultControlSlot.CompletedPending)
        for ((index, pair) in phasesByPair.withIndex()) for (slot in slots) {
            val expected = when (index) {
                0 -> slot == VaultControlSlot.SelectedPending
                1 -> slot != VaultControlSlot.ReplacementPending
                else -> slot == VaultControlSlot.CompletedPending
            }
            val result = phases.inspect(layout(pair.first, pair.second, extra = mapOf(slot to entry(slot, null))))
            assertEquals("empty stage $index/$slot", expected, result != null)
            for (second in slots.filter { it != slot }) {
                assertNull(phases.inspect(layout(pair.first, pair.second,
                    extra = mapOf(slot to entry(slot, null), second to entry(second, null)))))
            }
        }
        assertNull(phases.inspect(layout(entry(selected, phases.selectionBytes()),
            extra = mapOf(VaultControlSlot.SelectedPending to entry(VaultControlSlot.SelectedPending, byteArrayOf())))))
        assertNull(phases.inspect(layout(entry(selected, phases.selectionBytes()), entry(completed, phases.completionBytes()),
            extra = mapOf(VaultControlSlot.CompletedPending to entry(VaultControlSlot.CompletedPending, phases.completionBytes())))))
    }

    @Test fun candidateAbsenceAndUnknownAnchorNeverSupportSelectionOrItsStage() {
        for (roots in listOf(sources, sources + root(candidate.root, null, 200))) {
            assertEquals(VaultReplacementPhase.IntentPublished, phases.inspect(layout(roots = roots)))
            assertNull(phases.inspect(layout(entry(selected, phases.selectionBytes()), roots = roots)))
            assertNull(phases.inspect(layout(roots = roots,
                extra = mapOf(VaultControlSlot.SelectedPending to entry(VaultControlSlot.SelectedPending, null)))))
        }
        assertNull(phases.inspect(layout(roots = sources + root(candidate.root, id(999), 200))))
    }

    @Test fun everyPreservedIdentityAndManifestMustRemainExact() {
        for (index in sources.indices) {
            val original = sources[index]
            val changes = listOf(
                VaultRootObservation(original.identity, 2, original.inode, original.manifest),
                VaultRootObservation(original.identity, 1, original.inode + 1, original.manifest),
                VaultRootObservation(original.identity, 1, original.inode, hash(byteArrayOf(99))),
                root(original.identity.root, id(900 + index.toLong()), original.inode),
                root(id(950 + index.toLong()), original.identity.vault, original.inode),
            )
            for (changed in changes) {
                val roots = sources.toMutableList().also { it[index] = changed } + candidateRoot
                assertNull(phases.inspect(layout(roots = roots)))
            }
        }
        assertNull(phases.inspect(layout(roots = sources.reversed() + candidateRoot)))
        assertNull(phases.inspect(layout(roots = sources.dropLast(1) + candidateRoot)))
        assertNull(phases.inspect(layout(roots = sources + candidateRoot + root(id(700), null, 700))))
        assertNull(phases.inspect(layout(roots = sources + candidateRoot + candidateRoot)))
        for (inode in listOf(1L, 2L, 3L, 10L, 20L, 30L)) {
            assertNull(phases.inspect(layout(roots = sources + root(candidate.root, candidate.vault, inode))))
        }
    }

    @Test fun namespaceAndPublishedIntentAreRequiredEvenWithPerfectFinalControls() {
        for (namespaceIndex in 0..2) {
            val identities = listOf(namespace.base, namespace.parent, namespace.container).toMutableList()
            identities[namespaceIndex] = VaultDirectoryIdentity(2, 500)
            assertNull(phases.inspect(layout(namespace = VaultNamespaceObservation(identities[0], identities[1], identities[2]))))
        }
        val snapshot = layout(entry(selected, phases.selectionBytes()), entry(completed, phases.completionBytes()))
        for (control in listOf(null, entry(replacement, byteArrayOf()), entry(replacement, phases.selectionBytes()))) {
            val controls = snapshot.controls.toMutableMap().also { it.remove(replacement); if (control != null) it[replacement] = control }
            assertNull(phases.inspect(copy(snapshot, controls)))
        }
        val wrongSlot = snapshot.controls.toMutableMap().also { it[selected] = entry(completed, phases.selectionBytes()) }
        assertNull(phases.inspect(copy(snapshot, wrongSlot)))
    }

    @Test fun oldControlMetadataAndKindsMatterButNewControlMetadataIsNotAnOldObservation() {
        assertNull(phases.inspect(layout(entry(selected, oldSelection.file!!.copyBytes(), 999))))
        assertEquals(VaultReplacementPhase.CompletionPublished, phases.inspect(layout(
            entry(selected, phases.selectionBytes(), 800), entry(completed, phases.completionBytes(), 801),
        )))
        val wrong = entry(selected, oldCompletion.file!!.copyBytes())
        val request = intent(selection = wrong)
        assertNull(VaultReplacementPhases(request).inspect(layout(wrong, intent = request)))
        val malformed = entry(completed, byteArrayOf(3))
        val bad = intent(completion = malformed)
        assertNull(VaultReplacementPhases(bad).inspect(layout(completion = malformed, intent = bad)))
    }

    @Test fun ambiguousAlreadySelectedCandidateIsNotFreshProgress() {
        val already = entry(selected, phases.selectionBytes())
        val request = intent(selection = already)
        val policy = VaultReplacementPhases(request)
        assertNull(policy.inspect(layout(already, intent = request)))
    }

    @Test fun outputsAndDiagnosticsCannotMutateOrExposeTheRequest() {
        val selectedBytes = phases.selectionBytes()
        val completedBytes = phases.completionBytes()
        phases.selectionBytes().fill(0); phases.completionBytes().fill(0)
        assertArrayEquals(selectedBytes, phases.selectionBytes())
        assertArrayEquals(completedBytes, phases.completionBytes())
        assertEquals("VaultReplacementPhases", phases.toString())
        val archive = VaultControlSlot.Retained0
        assertEquals(VaultReplacementPhase.IntentPublished,
            phases.inspect(layout(extra = mapOf(archive to entry(archive, byteArrayOf(9))))))
    }

    private fun intent(
        sources: List<VaultRootObservation> = this.sources, selection: VaultControlEntry? = oldSelection,
        completion: VaultControlEntry? = oldCompletion,
    ) = VaultControlRecord.Replacement(id(100), candidate, namespace,
        VaultControlObservation(selection?.file?.digest), VaultControlObservation(completion?.file?.digest), sources)

    private fun layout(
        selection: VaultControlEntry? = oldSelection, completion: VaultControlEntry? = oldCompletion,
        intent: VaultControlRecord.Replacement = this.intent, roots: List<VaultRootObservation> = sources + candidateRoot,
        extra: Map<VaultControlSlot, VaultControlEntry> = emptyMap(), namespace: VaultNamespaceObservation = this.namespace,
    ): VaultLayoutSnapshot {
        val controls = mutableMapOf(replacement to entry(replacement, VaultControlCodec.encode(intent)))
        if (selection != null) controls[selected] = selection
        if (completion != null) controls[completed] = completion
        controls.putAll(extra)
        return VaultLayoutSnapshot(namespace.base, namespace.parent, namespace.container, roots, controls,
            0, 0, 0, controls.values.sumOf { it.file?.size?.toLong() ?: 0 })
    }

    private fun copy(original: VaultLayoutSnapshot, controls: Map<VaultControlSlot, VaultControlEntry>) =
        VaultLayoutSnapshot(original.base, original.parent, original.container, original.roots, controls, 0, 0, 0,
            controls.values.sumOf { it.file?.size?.toLong() ?: 0 })

    private fun entry(slot: VaultControlSlot, bytes: ByteArray?, inode: Long = 1000 + slot.ordinal.toLong()): VaultControlEntry {
        val metadata = ByteBuffer.allocate(76).putLong(1).putLong(inode).array()
        val file = bytes?.let { VaultControlFileObservation(metadata, it) }
        return if (slot.directory) VaultControlEntry(slot, VaultDirectoryIdentity(1, inode + 100), hash(metadata), file,
            VaultControlRelocation.directory(metadata, file)) else VaultControlEntry(slot, null, null, file, null)
    }
    private fun root(root: UUID?, vault: UUID?, inode: Long) = VaultRootObservation(VaultRootIdentity(root, vault), 1, inode,
        hash(ByteBuffer.allocate(8).putLong(inode).array()))
    private fun id(value: Long) = UUID(0, value)
    private fun hash(bytes: ByteArray) = VaultControlDigest(MessageDigest.getInstance("SHA-256").digest(bytes))
}
