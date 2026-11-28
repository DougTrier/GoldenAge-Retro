/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class VaultLayoutSnapshotTest {
    @Test fun independentControlObservationVector() {
        val observation = VaultControlFileObservation(metadata(), "abc".toByteArray())
        assertArrayEquals(hex("f13e23dcd976bd8fba567221d2e1f1ab4ffd48bb79d625411204e07e70a1c287"),
            observation.digest.copyBytes())
        assertEquals(3L, observation.device)
        assertEquals(8L, observation.inode)
        assertNull(observation.record())
    }

    @Test fun observationOwnsItsBytesAndMetadataAndRedactsDiagnostics() {
        val bytes = "abc".toByteArray(); val metadata = metadata()
        val observation = VaultControlFileObservation(metadata, bytes)
        val before = observation.digest
        bytes.fill(0); metadata.fill(0); observation.copyBytes().fill(1)
        assertArrayEquals("abc".toByteArray(), observation.copyBytes())
        assertEquals(before, observation.digest)
        assertEquals("VaultControlFileObservation", observation.toString())
    }

    @Test fun controlMetadataContentAndEmptyFileAreDistinct() {
        val original = VaultControlFileObservation(metadata(), "abc".toByteArray()).digest
        assertNotEquals(original, VaultControlFileObservation(metadata().also { it[0] = 1 }, "abc".toByteArray()).digest)
        assertNotEquals(original, VaultControlFileObservation(metadata(), "abd".toByteArray()).digest)
        assertNotEquals(original, VaultControlFileObservation(metadata(), byteArrayOf()).digest)
        for (size in listOf(0, 75, 77)) assertThrows(IllegalArgumentException::class.java) {
            VaultControlFileObservation(ByteArray(size), byteArrayOf())
        }
        assertThrows(IllegalArgumentException::class.java) { VaultControlFileObservation(metadata(), ByteArray(513)) }
    }

    @Test fun parsedControlStillOwnsIndependentBoundedBytes() {
        val selection = VaultControlRecord.Selection(UUID(0, 1), VaultRootIdentity(UUID(0, 2), UUID(0, 3)), emptyList())
        val bytes = VaultControlCodec.encode(selection)
        val observation = VaultControlFileObservation(metadata(), bytes)
        bytes.fill(0)
        assertArrayEquals(VaultControlCodec.encode(selection), VaultControlCodec.encode(observation.record()!!))
    }

    @Test fun snapshotCollectionsAreDefensiveAndAbsentStageIsNotAnEmptyStage() {
        val identity = VaultDirectoryIdentity(1, 2)
        val hash = VaultControlDigest(ByteArray(32))
        val entry = VaultControlEntry(VaultControlSlot.SelectedPending, identity, hash, null, hash)
        val roots = mutableListOf(VaultRootObservation(VaultRootIdentity(null, null), 1, 3, hash))
        val controls = mutableMapOf(VaultControlSlot.SelectedPending to entry)
        val snapshot = VaultLayoutSnapshot(identity, identity, identity, roots, controls, 0, 0, 0, 0)
        roots.clear(); controls.clear()
        assertEquals(1, snapshot.roots.size); assertEquals(1, snapshot.controls.size)
        assertNull(snapshot.controls[VaultControlSlot.CompletedPending])
        assertNotNull(snapshot.controls[VaultControlSlot.SelectedPending])
        assertThrows(UnsupportedOperationException::class.java) { (snapshot.roots as MutableList).clear() }
        assertThrows(UnsupportedOperationException::class.java) { (snapshot.controls as MutableMap).clear() }
        assertEquals("VaultLayoutSnapshot", snapshot.toString()); assertEquals("VaultControlEntry", entry.toString())
    }

    private fun metadata() = hex("00000000000000030000000000000008000081000000271100002711000000000000000100000000000000030000000000000014000000000000001500000000000000160000000000000017")
    private fun hex(value: String) = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
