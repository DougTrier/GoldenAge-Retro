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

/** Startup authorization must not be inferred from a healthy-looking root or an incomplete control pair. */
class VaultStartupSelectionTest {
    private val base = VaultDirectoryIdentity(1, 1)
    private val parent = VaultDirectoryIdentity(1, 2)
    private val container = VaultDirectoryIdentity(1, 3)
    private val candidate = root(200, 201, 200)
    private val sources = listOf(root(null, 11, 10), root(20, null, 20), root(30, 31, 30))
    private val intent = intent(sources)
    private val controls = controls(intent)

    @Test fun onlyCompleteAbsenceIsFreshAndOnlyAnchoredPreV2LegacyCanRoute() {
        val empty = layout(roots = emptyList(), controls = emptyMap(), parent = null, container = null)
        assertEquals(VaultStartupSelection.Kind.Fresh, route(empty)?.kind)
        assertNull(route(empty)?.root)
        assertNull(route(layout(roots = emptyList(), controls = emptyMap(), container = null)))
        val legacy = layout(roots = sources.take(1), controls = emptyMap(), container = null)
        assertEquals(VaultStartupSelection.Kind.Legacy, route(legacy)?.kind)
        assertEquals(sources[0].identity, route(legacy)?.root)
        assertNull(route(layout(roots = listOf(root(null, null, 10)), controls = emptyMap(), container = null)))
        assertNull(route(layout(roots = sources.take(1), controls = emptyMap())))
        assertNull(route(layout(roots = emptyList(), controls = emptyMap())))
        assertNull(route(layout(parent = null)))
        assertNull(route(layout(container = null)))
    }

    @Test fun exhaustiveControlTrioRequiresOnlyTheExactCompletedRecords() {
        val slots = listOf(VaultControlSlot.Replacement, VaultControlSlot.Selected, VaultControlSlot.Completed)
        val choices = slots.map { slot -> listOf(controls.getValue(slot), null,
            entry(slot, byteArrayOf(1)), controls.getValue(slots[(slots.indexOf(slot) + 1) % 3])) }
        for (a in 0..3) for (b in 0..3) for (c in 0..3) {
            val found = slots.zip(listOf(a, b, c)).mapIndexedNotNull { i, (slot, choice) ->
                choices[i][choice]?.let { slot to it }
            }.toMap()
            assertEquals("trio $a/$b/$c", a == 0 && b == 0 && c == 0, route(layout(controls = found)) != null)
        }
        val foreign = controls(intent(sources, 901))
        for (slot in slots) assertNull(route(layout(controls = controls + (slot to foreign.getValue(slot)))))
    }

    @Test fun allPendingStagesFenceEvenAnAlreadyCompletedPair() {
        for (slot in listOf(VaultControlSlot.SelectedPending, VaultControlSlot.ReplacementPending,
            VaultControlSlot.CompletedPending)) for (bytes in listOf(null, byteArrayOf(), byteArrayOf(1))) {
            assertNull(route(layout(controls = controls + (slot to entry(slot, bytes)))))
        }
    }

    @Test fun zeroToThreeRetainedRootsAndInertArchivesDoNotSelectAnotherRoot() {
        for (count in 0..3) {
            val retained = sources.take(count)
            val request = intent(retained)
            val found = controls(request) + listOf(VaultControlSlot.Retained0, VaultControlSlot.Retained1,
                VaultControlSlot.Retained2).associateWith { entry(it, byteArrayOf(9)) }
            val result = route(layout(roots = retained + candidate, controls = found))
            assertEquals(VaultStartupSelection.Kind.Selected, result?.kind)
            assertEquals(candidate.identity, result?.root)
        }
    }

    @Test fun unknownMissingDuplicateReorderedAndSubstitutedRootsRefuse() {
        val original = sources + candidate
        for (index in original.indices) {
            assertNull(route(layout(roots = original.filterIndexed { i, _ -> i != index })))
            val replaced = original.toMutableList()
            val root = original[index]
            replaced[index] = VaultRootObservation(root.identity, 2, root.inode, root.manifest)
            // Current directory identity is acquired now; retained identities remain bound to the historical intent.
            if (index < sources.size) assertNull(route(layout(roots = replaced)))
            replaced[index] = root(root.identity.root?.leastSignificantBits, 999, root.inode)
            assertNull(route(layout(roots = replaced)))
        }
        assertNull(route(layout(roots = original + root(900, 901, 900))))
        assertNull(route(layout(roots = sources + candidate + candidate)))
        assertNull(route(layout(roots = original.reversed())))
        assertNull(route(layout(roots = sources + root(200, 201, 10))))
        assertNull(route(layout(roots = sources + root(200, 201, 1))))
        assertNull(route(layout(roots = sources + root(200, 11, 200))))
    }

    @Test fun substitutedNamespaceAndValidButWrongCompletionDigestRefuse() {
        assertNull(route(layout(base = VaultDirectoryIdentity(1, 101))))
        assertNull(route(layout(parent = VaultDirectoryIdentity(1, 102))))
        assertNull(route(layout(container = VaultDirectoryIdentity(1, 103))))
        assertNull(route(layout(container = parent)))
        val wrong = VaultControlRecord.Completion(intent.operation, hash(byteArrayOf(9)), hash(byteArrayOf(8)))
        assertNull(route(layout(controls = controls +
            (VaultControlSlot.Completed to entry(VaultControlSlot.Completed, VaultControlCodec.encode(wrong))))))
    }

    @Test fun laterPayloadsDoNotTurnHistoricalCompletionIntoEmptyCandidateReadiness() {
        val later = (sources + candidate).map { VaultRootObservation(it.identity, it.device, it.inode, hash(byteArrayOf(42))) }
        assertEquals(candidate.identity, route(layout(roots = later))?.root)
        val noAnchor = sources + root(200, null, 200)
        assertNull(route(layout(roots = noAnchor)))
    }

    @Test fun resultIsRedactedAndDoesNotRetainMutableControlBytes() {
        val result = checkNotNull(route(layout()))
        controls.values.forEach { it.file?.copyBytes()?.fill(0) }
        assertEquals(candidate.identity, result.root)
        assertEquals("VaultStartupSelection", result.toString())
        assertEquals(candidate.identity, route(layout())?.root)
    }

    private fun route(snapshot: VaultStartupSnapshot) = VaultStartupSelection.inspect(snapshot)
    private fun intent(sources: List<VaultRootObservation>, operation: Long = 100) = VaultControlRecord.Replacement(
        id(operation), candidate.identity, VaultNamespaceObservation(base, parent, container),
        VaultControlObservation(null), VaultControlObservation(null), sources)
    private fun controls(intent: VaultControlRecord.Replacement): Map<VaultControlSlot, VaultControlEntry> {
        val phases = VaultReplacementPhases(intent)
        return mapOf(VaultControlSlot.Replacement to entry(VaultControlSlot.Replacement, VaultControlCodec.encode(intent)),
            VaultControlSlot.Selected to entry(VaultControlSlot.Selected, phases.selectionBytes()),
            VaultControlSlot.Completed to entry(VaultControlSlot.Completed, phases.completionBytes()))
    }
    private fun layout(roots: List<VaultRootObservation> = sources + candidate,
        controls: Map<VaultControlSlot, VaultControlEntry> = this.controls, base: VaultDirectoryIdentity = this.base,
        parent: VaultDirectoryIdentity? = this.parent, container: VaultDirectoryIdentity? = this.container) =
        VaultStartupSnapshot(base, parent, container, roots.map {
            VaultStartupRoot(it.identity, VaultDirectoryIdentity(it.device, it.inode), null) }, controls)
    private fun entry(slot: VaultControlSlot, bytes: ByteArray?): VaultControlEntry {
        val metadata = ByteBuffer.allocate(76).putLong(1).putLong(1000L + slot.ordinal).array()
        val file = bytes?.let { VaultControlFileObservation(metadata, it) }
        return if (slot.directory) VaultControlEntry(slot, VaultDirectoryIdentity(1, 2000L + slot.ordinal),
            hash(metadata), file, VaultControlRelocation.directory(metadata, file))
        else VaultControlEntry(slot, null, null, file, null)
    }
    private fun root(root: Long?, vault: Long?, inode: Long) = VaultRootObservation(
        VaultRootIdentity(root?.let(::id), vault?.let(::id)), 1, inode, hash(byteArrayOf(inode.toByte())))
    private fun id(value: Long) = UUID(0, value)
    private fun hash(bytes: ByteArray) = VaultControlDigest(MessageDigest.getInstance("SHA-256").digest(bytes))
}
