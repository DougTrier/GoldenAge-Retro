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

/** Pure admission/effect checks cannot obtain filesystem authority from a partial record. */
class VaultIntentPublicationTest {
    private val pending = VaultControlSlot.ReplacementPending
    private val final = VaultControlSlot.Replacement
    private val base = VaultDirectoryIdentity(1, 1)
    private val parent = VaultDirectoryIdentity(1, 2)
    private val container = VaultDirectoryIdentity(1, 3)
    private val intent = VaultControlRecord.Replacement(UUID(0, 1), VaultRootIdentity(UUID(0, 2), UUID(0, 3)),
        VaultNamespaceObservation(base, parent, container), VaultControlObservation(null), VaultControlObservation(null), emptyList())
    private val bytes = VaultControlCodec.encode(intent)

    @Test fun everyExactPrefixCanBeExplicitlyAdmittedButNoDifferentByteCan() {
        for (length in 0..bytes.size) {
            val prefix = bytes.copyOf(length)
            assertNotNull(VaultIntentPublication.create(layout(stage(prefix)), intent))
            if (length > 0) {
                prefix[length - 1] = (prefix[length - 1].toInt() xor 1).toByte()
                assertNull(VaultIntentPublication.create(layout(stage(prefix)), intent))
            }
        }
        assertNull(VaultIntentPublication.create(layout(stage(bytes + 0)), intent))
    }

    @Test fun missingAndEmptyStageNeedFreshObservationAfterAnInterruptedCreation() {
        val request = VaultIntentPublication.create(layout(), intent)!!
        assertEquals(VaultCaptureState.Ready, request.state(layout()))
        val current = layout(stage(null))
        assertEquals(VaultCaptureState.Conflict, request.state(current))
        assertTrue(request.canAppend(current, VaultDirectoryIdentity(1, 10)))
        assertFalse(request.canAppend(current, VaultDirectoryIdentity(1, 11)))
        val renewed = VaultIntentPublication.create(current, intent)!!
        assertEquals(VaultCaptureState.Ready, renewed.state(current))
    }

    @Test fun appendCannotAdoptChangedOriginalFileOrUnrelatedControl() {
        val request = VaultIntentPublication.create(layout(stage(bytes.copyOf(4))), intent)!!
        assertFalse(request.canAppend(layout(stage(bytes.copyOf(5))), VaultDirectoryIdentity(1, 10)))
        assertFalse(request.canAppend(layout(stage(bytes.copyOf(4), fileInode = 21)), VaultDirectoryIdentity(1, 10)))
        val changed = layout(stage(bytes.copyOf(4)) + (VaultControlSlot.Retained0 to entry(VaultControlSlot.Retained0, null, 30)))
        assertEquals(VaultCaptureState.Conflict, request.state(changed))
    }

    @Test fun completedStageAndPublishedEffectRequireOwnedIdentitiesAndExactContents() {
        val request = VaultIntentPublication.create(layout(stage(bytes.copyOf(3))), intent)!!
        val file = file(bytes)
        val completed = layout(stage(bytes))
        assertTrue(request.staged(completed, VaultDirectoryIdentity(1, 10), file))
        assertFalse(request.staged(completed, VaultDirectoryIdentity(1, 11), file))
        assertFalse(request.staged(layout(stage(bytes, fileInode = 21)), VaultDirectoryIdentity(1, 10), file(bytes, 21)))
        val moved = layout(stage(null) + (final to entry(final, bytes)))
        assertTrue(request.published(moved, VaultDirectoryIdentity(1, 10), file))
        assertFalse(request.published(moved, VaultDirectoryIdentity(1, 11), file))
        assertFalse(request.published(layout(stage(byteArrayOf(9)) + (final to entry(final, bytes))), VaultDirectoryIdentity(1, 10), file))
        assertEquals(VaultCaptureState.Complete, request.state(layout(mapOf(final to entry(final, bytes)))))
    }

    @Test fun canonicalFinalWithObservedEmptyStageCanFinishButChangedStageCannot() {
        val snapshot = layout(stage(null) + (final to entry(final, bytes)))
        val request = VaultIntentPublication.create(snapshot, intent)!!
        assertEquals(VaultCaptureState.Complete, request.state(snapshot))
        assertEquals(VaultCaptureState.Conflict,
            request.state(layout(mapOf(pending to entry(pending, null, 11), final to entry(final, bytes)))))
        val other = VaultControlCodec.encode(VaultControlRecord.Completion(UUID(0, 1), hash(), hash()))
        assertNull(VaultIntentPublication.create(layout(mapOf(final to entry(final, other))), intent))
    }

    @Test fun namespaceRootsPriorControlsAndOtherPendingWorkMustRemainExact() {
        assertNull(VaultIntentPublication.create(layout(base = VaultDirectoryIdentity(1, 50)), intent))
        val extra = VaultRootObservation(VaultRootIdentity(UUID(0, 9), null), 1, 30, hash())
        assertNull(VaultIntentPublication.create(layout(roots = listOf(extra)), intent))
        for (slot in listOf(VaultControlSlot.SelectedPending, VaultControlSlot.CompletedPending,
            VaultControlSlot.Selected, VaultControlSlot.Completed)) {
            assertNull(VaultIntentPublication.create(layout(mapOf(slot to entry(slot, byteArrayOf(1)))), intent))
        }
        val request = VaultIntentPublication.create(layout(), intent)!!
        assertEquals(VaultCaptureState.Conflict, request.state(layout(journalBytes = 1)))
        assertEquals(VaultCaptureState.Conflict, request.state(layout(roots = listOf(extra))))
    }

    /** IMP-17.01 R1: an explicit recovery may overwrite only a completed earlier intent, and only exactly. */
    @Test fun onlyAnExactSuccessorMaySupersedeACompletedEarlierIntent() {
        val phases = VaultReplacementPhases(intent)
        val selected = entry(VaultControlSlot.Selected, phases.selectionBytes(), fileInode = 31)
        val completed = entry(VaultControlSlot.Completed, phases.completionBytes(), fileInode = 32)
        val controls = mapOf(VaultControlSlot.Selected to selected, VaultControlSlot.Completed to completed,
            final to entry(final, bytes, fileInode = 33))
        val retained = VaultRootObservation(VaultRootIdentity(UUID(0, 2), null), 1, 40, hash())
        fun successor(operation: UUID = UUID(0, 5), sources: List<VaultRootObservation> = listOf(retained),
            completion: VaultControlEntry = completed) = VaultControlRecord.Replacement(operation,
            VaultRootIdentity(UUID(0, 6), UUID(0, 7)), VaultNamespaceObservation(base, parent, container),
            VaultControlObservation(selected.file!!.digest), VaultControlObservation(completion.file!!.digest), sources)

        val snapshot = layout(controls, roots = listOf(retained))
        val request = VaultIntentPublication.create(snapshot, successor())
        assertNotNull("a completed intent whose selected root is preserved is superseded", request)
        assertEquals(VaultCaptureState.Ready, request!!.state(snapshot))
        // Reusing the earlier operation cannot relabel it as fresh work.
        assertNull(VaultIntentPublication.create(snapshot, successor(operation = intent.operation)))
        // The generation the earlier intent selected must be among the preserved sources.
        val other = VaultRootObservation(VaultRootIdentity(UUID(0, 8), null), 1, 41, hash())
        assertNull(VaultIntentPublication.create(layout(controls, roots = listOf(other)), successor(sources = listOf(other))))
        // A completion that is not exactly this intent's receipt does not make it historical.
        val foreign = entry(VaultControlSlot.Completed, VaultControlCodec.encode(
            VaultControlRecord.Completion(intent.operation, hash(), hash())), fileInode = 34)
        assertNull(VaultIntentPublication.create(layout(controls + (VaultControlSlot.Completed to foreign),
            roots = listOf(retained)), successor(completion = foreign)))
        // An earlier intent with no completion is still in progress and is never overwritten.
        val inProgress = VaultControlRecord.Replacement(UUID(0, 5), VaultRootIdentity(UUID(0, 6), UUID(0, 7)),
            VaultNamespaceObservation(base, parent, container), VaultControlObservation(selected.file!!.digest),
            VaultControlObservation(null), listOf(retained))
        assertNull(VaultIntentPublication.create(layout(controls - VaultControlSlot.Completed, roots = listOf(retained)), inProgress))
    }

    @Test fun bytesAndDiagnosticsDoNotExposeMutableRequestState() {
        val request = VaultIntentPublication.create(layout(), intent)!!
        request.copyBytes().fill(0)
        assertArrayEquals(bytes, request.copyBytes())
        assertEquals("VaultIntentPublication", request.toString())
    }

    private fun layout(
        controls: Map<VaultControlSlot, VaultControlEntry> = emptyMap(), base: VaultDirectoryIdentity = this.base,
        roots: List<VaultRootObservation> = emptyList(), journalBytes: Long = 0,
    ) = VaultLayoutSnapshot(base, parent, container, roots, controls, journalBytes, 0, 0,
        controls.values.sumOf { it.file?.size?.toLong() ?: 0L })
    private fun stage(bytes: ByteArray?, fileInode: Long = 20) = mapOf(pending to entry(pending, bytes, fileInode = fileInode))
    private fun entry(slot: VaultControlSlot, bytes: ByteArray?, stageInode: Long = 10, fileInode: Long = 20): VaultControlEntry {
        val file = bytes?.let { file(it, fileInode) }
        if (!slot.directory) return VaultControlEntry(slot, null, null, file, null)
        val stamp = metadata(stageInode)
        val encoder = VaultManifestEncoder()
        encoder.directory("", stamp, if (file == null) 0 else 1)
        if (file != null) encoder.file("record.bin", metadata(fileInode), VaultControlDigest(MessageDigest.getInstance("SHA-256").digest(bytes)))
        encoder.endDirectory()
        return VaultControlEntry(slot, VaultDirectoryIdentity(1, stageInode), encoder.finish(), file,
            VaultControlRelocation.directory(stamp, file))
    }
    private fun file(bytes: ByteArray, inode: Long = 20) = VaultControlFileObservation(metadata(inode), bytes)
    private fun metadata(inode: Long) = ByteBuffer.allocate(76).putLong(1).putLong(inode).array()
    private fun hash() = VaultControlDigest(ByteArray(32))
}
