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
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

/** Pure freshness policy; actual emptiness, fsync and key readiness require the Android adapter. */
class VaultCandidateAllocationTest {
    private val namespace = VaultNamespaceObservation(VaultDirectoryIdentity(1, 1),
        VaultDirectoryIdentity(1, 2), VaultDirectoryIdentity(1, 3))
    private val source = VaultRootObservation(VaultRootIdentity(null, null), 1, 10, digest(10))
    private val intent = VaultControlRecord.Replacement(UUID(0, 100), VaultRootIdentity(UUID(0, 200), UUID(0, 201)),
        namespace, VaultControlObservation(null), VaultControlObservation(null), listOf(source))
    private val candidate = VaultRootObservation(VaultRootIdentity(intent.candidate.root, null), 1, 20, digest(20))
    private val controls = mapOf(VaultControlSlot.Replacement to entry(VaultControlSlot.Replacement, VaultControlCodec.encode(intent)))

    @Test fun absentObservationCannotAdoptNewEmptyRootButOwnedEffectCanMatch() {
        val request = checkNotNull(VaultCandidateAllocation.create(layout(), intent))
        assertTrue(request.matches(layout()))
        val created = layout(roots = listOf(source, candidate))
        assertFalse(request.matches(created))
        assertTrue(request.allocated(created, VaultDirectoryIdentity(1, 20), candidate.manifest))
        assertFalse(request.allocated(created, VaultDirectoryIdentity(1, 21), candidate.manifest))
        assertFalse(request.allocated(created, VaultDirectoryIdentity(1, 20), digest(21)))
        assertEquals("VaultCandidateAllocation", request.toString())
    }

    @Test fun freshExistingRequestBindsIdentityAndManifest() {
        val original = layout(roots = listOf(source, candidate))
        val request = checkNotNull(VaultCandidateAllocation.create(original, intent))
        assertTrue(request.matches(original))
        assertFalse(request.matches(layout()))
        for (changed in listOf(
            VaultRootObservation(candidate.identity, 2, 20, candidate.manifest),
            VaultRootObservation(candidate.identity, 1, 21, candidate.manifest),
            VaultRootObservation(candidate.identity, 1, 20, digest(21)),
        )) {
            val current = layout(roots = listOf(source, changed))
            assertFalse(request.matches(current))
            assertFalse(request.allocated(current, VaultDirectoryIdentity(changed.device, changed.inode), changed.manifest))
        }
    }

    @Test fun changedSourcesControlsAndAggregateAccountingInvalidateRequests() {
        val request = checkNotNull(VaultCandidateAllocation.create(layout(), intent))
        assertFalse(request.matches(layout(roots = emptyList())))
        assertFalse(request.matches(layout(roots = listOf(VaultRootObservation(source.identity, 1, 10, digest(99))))))
        assertFalse(request.matches(layout(controls = emptyMap())))
        assertFalse(request.matches(layout(controls = controls + (VaultControlSlot.Retained0 to entry(VaultControlSlot.Retained0, null)))))
        for (field in 0..3) {
            val values = LongArray(4).also { it[field] = 1 }
            assertFalse(request.matches(VaultLayoutSnapshot(namespace.base, namespace.parent, namespace.container,
                listOf(source), controls, values[0], values[1], values[2].toInt(), bytes() + values[3])))
        }
    }

    @Test fun anchoredOrSelectedCandidateCannotBeAllocatedAgain() {
        val anchored = VaultRootObservation(intent.candidate, 1, 20, candidate.manifest)
        assertNull(VaultCandidateAllocation.create(layout(roots = listOf(source, anchored)), intent))
        val selected = controls + (VaultControlSlot.Selected to entry(VaultControlSlot.Selected,
            VaultReplacementPhases(intent).selectionBytes()))
        assertNull(VaultCandidateAllocation.create(layout(listOf(source, anchored), selected), intent))
    }

    @Test fun pendingStagesAndChangedNamespacesRefuseBeforeEffects() {
        for (slot in listOf(VaultControlSlot.ReplacementPending, VaultControlSlot.SelectedPending, VaultControlSlot.CompletedPending)) {
            assertNull(VaultCandidateAllocation.create(layout(controls = controls + (slot to entry(slot, null))), intent))
        }
        val request = checkNotNull(VaultCandidateAllocation.create(layout(), intent))
        for (field in 0..2) {
            val ids = listOf(namespace.base, namespace.parent, namespace.container).toMutableList()
            ids[field] = VaultDirectoryIdentity(1, 99)
            assertFalse(request.matches(VaultLayoutSnapshot(ids[0], ids[1], ids[2], listOf(source), controls, 0, 0, 0, bytes())))
        }
    }

    @Test fun exactlyZeroToThreePreservedRootsCanPrecedeOneCandidate() {
        for (count in 0..3) {
            val sources = (0 until count).map { VaultRootObservation(VaultRootIdentity(UUID(0, 10L + it), null), 1, 30L + it, digest(it)) }
            val requestIntent = VaultControlRecord.Replacement(intent.operation, intent.candidate, namespace,
                VaultControlObservation(null), VaultControlObservation(null), sources)
            val control = mapOf(VaultControlSlot.Replacement to entry(VaultControlSlot.Replacement, VaultControlCodec.encode(requestIntent)))
            val before = layout(sources, control)
            val request = checkNotNull(VaultCandidateAllocation.create(before, requestIntent))
            assertTrue(request.allocated(layout(sources + candidate, control), VaultDirectoryIdentity(1, 20), candidate.manifest))
        }
    }

    private fun layout(roots: List<VaultRootObservation> = listOf(source), controls: Map<VaultControlSlot, VaultControlEntry> = this.controls) =
        VaultLayoutSnapshot(namespace.base, namespace.parent, namespace.container, roots, controls, 0, 0, 0,
            controls.values.sumOf { it.file?.size?.toLong() ?: 0 })
    private fun bytes() = controls.values.sumOf { it.file?.size?.toLong() ?: 0 }
    private fun digest(value: Int) = VaultControlDigest(ByteArray(32) { value.toByte() })
    private fun entry(slot: VaultControlSlot, bytes: ByteArray?): VaultControlEntry {
        val metadata = ByteBuffer.allocate(76).putLong(1).putLong(1000L + slot.ordinal).array()
        val file = bytes?.let { VaultControlFileObservation(metadata, it) }
        return if (slot.directory) VaultControlEntry(slot, VaultDirectoryIdentity(1, 1000L + slot.ordinal), digest(1), file,
            VaultControlRelocation.directory(metadata, file)) else VaultControlEntry(slot, null, null, file, null)
    }
}
