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

class VaultControlCaptureTest {
    private val source = VaultControlSlot.SelectedPending
    private val archive = VaultControlSlot.Retained0

    @Test fun independentRelocationVectors() {
        val metadata = hex("00000000000000030000000000000008000081000000271100002711000000000000000100000000000000030000000000000014000000000000001500000000000000160000000000000017")
        val directory = hex("00000000000000030000000000000007000041c0000027110000271100000000000000020000000000001000000000000000000a000000000000000b000000000000000c000000000000000d")
        val file = VaultControlFileObservation(metadata, "abc".toByteArray())
        assertArrayEquals(hex("e80c97f1343af3f033821997ce9c9776b9b10b4e1052d039bb9cc12de7947bf7"), file.relocation.copyBytes())
        assertArrayEquals(hex("ef682ab5b760ee6b06dad38256e436ff1ee1fabe027a99b723092b747d2172d7"),
            VaultControlRelocation.directory(directory, null).copyBytes())
        assertArrayEquals(hex("381ce9f5293d6223f41aba8d05bc992bfe95ca659470076ec020d16cea16f1df"),
            VaultControlRelocation.directory(directory, file).copyBytes())
    }

    @Test fun projectionExcludesOnlyChangeTime() {
        val metadata = metadata(8)
        val original = VaultControlFileObservation(metadata, byteArrayOf(1))
        for (index in metadata.indices) {
            val changed = metadata.copyOf().also { it[index] = (it[index].toInt() xor 1).toByte() }
            val other = VaultControlFileObservation(changed, byteArrayOf(1))
            assertNotEquals(original.digest, other.digest)
            if (index < 60) assertNotEquals(original.relocation, other.relocation)
            else assertEquals(original.relocation, other.relocation)
            val a = VaultControlRelocation.directory(metadata, original)
            val b = VaultControlRelocation.directory(changed, original)
            if (index < 60) assertNotEquals(a, b) else assertEquals(a, b)
        }
        assertNotEquals(original.relocation, VaultControlFileObservation(metadata, byteArrayOf(2)).relocation)
        assertNotEquals(VaultControlRelocation.directory(metadata, null),
            VaultControlRelocation.directory(metadata, file(byteArrayOf())))
    }

    @Test fun emptyPartialAndCompleteStagesHaveExactReadyAndCompleteEffects() {
        for (contents in listOf(null, byteArrayOf(), byteArrayOf(1), selection())) {
            val original = stage(source, contents)
            val before = layout(mapOf(source to original))
            val request = request(before)
            assertEquals(VaultCaptureState.Ready, request.state(before))
            val moved = stage(archive, contents, changedTime = true)
            val after = layout(mapOf(archive to moved))
            repeat(3) { assertEquals(VaultCaptureState.Complete, request.state(after)) }
            assertEquals("VaultControlCapture", request.toString())
        }
    }

    @Test fun absentSourceAloneAndWrongDestinationNeverProveCapture() {
        val original = stage(source, null)
        val request = request(layout(mapOf(source to original)))
        assertEquals(VaultCaptureState.Conflict, request.state(layout(emptyMap())))
        assertEquals(VaultCaptureState.Conflict,
            request.state(layout(mapOf(VaultControlSlot.Retained1 to stage(VaultControlSlot.Retained1, null)))))
        assertEquals(VaultCaptureState.Conflict, request.state(layout(mapOf(archive to stage(archive, null, inode = 99)))))
    }

    @Test fun changedStageOrRelocatedPayloadCannotMatchOldEffect() {
        val original = stage(source, byteArrayOf(1))
        val request = request(layout(mapOf(source to original)))
        for (entry in listOf(stage(source, byteArrayOf(2)), stage(source, byteArrayOf(1), inode = 99))) {
            assertEquals(VaultCaptureState.Conflict, request.state(layout(mapOf(source to entry))))
        }
        assertEquals(VaultCaptureState.Conflict,
            request.state(layout(mapOf(archive to stage(archive, byteArrayOf(2), changedTime = true)))))
    }

    @Test fun oldRetryCannotCaptureRecreatedSourceEvenWithMatchingArchive() {
        val original = stage(source, byteArrayOf())
        val request = request(layout(mapOf(source to original)))
        val newer = stage(source, byteArrayOf(), inode = 99)
        assertEquals(VaultCaptureState.Conflict,
            request.state(layout(mapOf(archive to stage(archive, byteArrayOf()), source to newer))))
    }

    @Test fun unrelatedNamespaceRootsControlsAndCountersMustRemainExact() {
        val controls = mapOf(source to stage(source, null))
        val before = layout(controls)
        val request = request(before)
        val root = before.roots.single()
        val changedRoot = VaultRootObservation(root.identity, root.device, root.inode, hash(8))
        val variants = listOf(
            layout(controls, base = VaultDirectoryIdentity(1, 99)),
            layout(controls, roots = listOf(changedRoot)),
            layout(controls, roots = emptyList()),
            layout(controls, journalBytes = 2),
            layout(controls + (VaultControlSlot.Completed to final(VaultControlSlot.Completed, byteArrayOf()))),
        )
        for (current in variants) assertEquals(VaultCaptureState.Conflict, request.state(current))
    }

    @Test fun occupiedSlotsNeverRetargetOrPrune() {
        val controls = VaultControlSlot.entries.filter { it.name.startsWith("Retained") }
            .associateWith { stage(it, null, inode = it.ordinal + 20L) } + (source to stage(source, null))
        val snapshot = layout(controls)
        for (slot in listOf(archive, VaultControlSlot.Retained1, VaultControlSlot.Retained2)) {
            assertNull(VaultControlCapture.create(snapshot, source, slot))
        }
        assertEquals(4, snapshot.controls.size)
        assertNull(VaultControlCapture.create(snapshot, archive, VaultControlSlot.Retained2))
        assertNull(VaultControlCapture.create(snapshot, source, VaultControlSlot.CompletedPending))
    }

    @Test fun finalCaptureRequiresMalformedOrWrongKindRecord() {
        val slot = VaultControlSlot.Selected
        val healthy = layout(mapOf(slot to final(slot, selection())))
        assertNull(VaultControlCapture.create(healthy, slot, archive))
        val wrongKind = VaultControlCodec.encode(VaultControlRecord.Completion(UUID(0, 1), hash(2), hash(3)))
        for (bytes in listOf(byteArrayOf(), byteArrayOf(1), wrongKind)) {
            val snapshot = layout(mapOf(slot to final(slot, bytes)))
            assertEquals(VaultCaptureState.Ready,
                checkNotNull(VaultControlCapture.create(snapshot, slot, archive)).state(snapshot))
        }
    }

    @Test fun finalFileMovedToChosenArchiveIsExactCompletion() {
        val slot = VaultControlSlot.Selected
        val bytes = byteArrayOf(1, 2)
        val snapshot = layout(mapOf(slot to final(slot, bytes)))
        val request = checkNotNull(VaultControlCapture.create(snapshot, slot, archive))
        val completed = layout(mapOf(archive to stage(archive, bytes, inode = 50, changedTime = true)))
        assertEquals(VaultCaptureState.Complete, request.state(completed))
        val substituted = stage(archive, bytes, inode = 50, fileInode = 100)
        assertEquals(VaultCaptureState.Conflict, request.state(layout(mapOf(archive to substituted))))
    }

    @Test fun lostEmptyReservationNeedsExplicitNewObservation() {
        val slot = VaultControlSlot.Selected
        val original = final(slot, byteArrayOf(1))
        val before = layout(mapOf(slot to original))
        val request = checkNotNull(VaultControlCapture.create(before, slot, archive))
        val empty = stage(archive, null, inode = 50)
        val reserved = layout(mapOf(slot to original, archive to empty))
        assertEquals(VaultCaptureState.Conflict, request.state(reserved))
        val renewed = checkNotNull(VaultControlCapture.create(reserved, slot, archive))
        assertEquals(VaultCaptureState.Ready, renewed.state(reserved))
        val complete = layout(mapOf(archive to stage(archive, byteArrayOf(1), inode = 50, changedTime = true)))
        assertEquals(VaultCaptureState.Complete, renewed.state(complete))
        assertEquals(VaultCaptureState.Conflict,
            renewed.state(layout(mapOf(archive to stage(archive, byteArrayOf(1), inode = 51)))))
    }

    @Test fun changedEmptyReservationOrFilledDestinationCannotBeBorrowed() {
        val slot = VaultControlSlot.Selected
        val original = final(slot, byteArrayOf())
        val snapshot = layout(mapOf(slot to original, archive to stage(archive, null, inode = 50)))
        val request = checkNotNull(VaultControlCapture.create(snapshot, slot, archive))
        val changed = layout(mapOf(slot to original, archive to stage(archive, null, inode = 51)))
        assertEquals(VaultCaptureState.Conflict, request.state(changed))
        val occupied = layout(mapOf(slot to original, archive to stage(archive, byteArrayOf(), inode = 50)))
        assertNull(VaultControlCapture.create(occupied, slot, archive))
    }

    @Test fun ownedReservationProjectionCannotBlessChangedSourceSurroundingsOrDestination() {
        val slot = VaultControlSlot.Selected
        val original = final(slot, byteArrayOf(1))
        val request = checkNotNull(VaultControlCapture.create(layout(mapOf(slot to original)), slot, archive))
        val empty = stage(archive, null, inode = 50)
        val controls = mapOf(slot to original, archive to empty)
        val owned = empty.stage!!
        val current = layout(controls)
        assertEquals(VaultCaptureState.Ready, request.withOwnedReservation(current, owned)!!.state(current))
        assertNull(request.withOwnedReservation(current, VaultDirectoryIdentity(1, 51)))
        assertNull(request.withOwnedReservation(layout(controls, journalBytes = 2), owned))
        assertNull(request.withOwnedReservation(layout(controls + (slot to final(slot, byteArrayOf(2)))), owned))
        assertNull(request.withOwnedReservation(layout(controls + (archive to stage(archive, byteArrayOf(1), 50))), owned))
        val alreadyReserved = checkNotNull(VaultControlCapture.create(current, slot, archive))
        assertNull(alreadyReserved.withOwnedReservation(current, owned))
    }

    private fun request(snapshot: VaultLayoutSnapshot) = checkNotNull(VaultControlCapture.create(snapshot, source, archive))
    private fun layout(
        controls: Map<VaultControlSlot, VaultControlEntry>, base: VaultDirectoryIdentity = VaultDirectoryIdentity(1, 1),
        roots: List<VaultRootObservation> = listOf(VaultRootObservation(VaultRootIdentity(null, null), 1, 8, hash(1))),
        journalBytes: Long = 1,
    ) = VaultLayoutSnapshot(base, VaultDirectoryIdentity(1, 2), VaultDirectoryIdentity(1, 3), roots, controls,
        journalBytes, 2, 1, controls.values.sumOf { it.file?.size?.toLong() ?: 0L })
    private fun stage(
        slot: VaultControlSlot, bytes: ByteArray?, inode: Long = 10, changedTime: Boolean = false, fileInode: Long = 20,
    ): VaultControlEntry {
        val metadata = metadata(inode, changedTime)
        val file = bytes?.let { file(it, fileInode, changedTime) }
        val encoder = VaultManifestEncoder()
        encoder.directory("", metadata, if (file == null) 0 else 1)
        if (file != null) encoder.file("record.bin", metadata(fileInode, changedTime), file.digest)
        encoder.endDirectory()
        return VaultControlEntry(slot, VaultDirectoryIdentity(1, inode), encoder.finish(), file,
            VaultControlRelocation.directory(metadata, file))
    }
    private fun final(slot: VaultControlSlot, bytes: ByteArray) = VaultControlEntry(slot, null, null, file(bytes), null)
    private fun file(bytes: ByteArray, inode: Long = 20, changedTime: Boolean = false) =
        VaultControlFileObservation(metadata(inode, changedTime), bytes)
    private fun metadata(inode: Long, changedTime: Boolean = false): ByteArray =
        ByteBuffer.allocate(76).putLong(1).putLong(inode).array().also { if (changedTime) it[75] = 1 }
    private fun selection() = VaultControlCodec.encode(VaultControlRecord.Selection(UUID(0, 1),
        VaultRootIdentity(UUID(0, 2), UUID(0, 3)), emptyList()))
    private fun hash(value: Int) = VaultControlDigest(ByteArray(32) { value.toByte() })
    private fun hex(value: String) = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
