/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.system.Os
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Real observed identities/manifests, with synthetic controls; no journal/key readiness or writer qualification. */
class VaultReplacementPhasesAndroidTest {
    @Test fun actualObservationsProjectAllThreePairsAfterPriorControlsAreOverwritten() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val source = File(f.container, UUID.randomUUID().toString())
            VaultArchiveFixture.mkdir(source)
            val old = VaultControlRecord.Selection(UUID.randomUUID(),
                VaultRootIdentity(UUID.randomUUID(), UUID.randomUUID()), emptyList())
            f.source(VaultControlSlot.Selected, VaultControlCodec.encode(old))
            val intent = publish(f)
            val phases = VaultReplacementPhases(intent)
            assertEquals(VaultReplacementPhase.IntentPublished, phases.inspect(f.observe()))
            val root = allocate(f, intent)
            val stage = f.source(VaultControlSlot.SelectedPending, phases.selectionBytes())
            assertEquals(VaultReplacementPhase.IntentPublished, phases.inspect(f.observe()))
            Os.rename(File(stage, "record.bin").path, File(f.container, "selected.bin").path)
            assertEquals(VaultReplacementPhase.SelectionPublished, phases.inspect(f.observe()))
            check(stage.delete()) // Exact empty synthetic stage; no production cleanup is exercised here.
            val completion = f.source(VaultControlSlot.CompletedPending, phases.completionBytes())
            assertEquals(VaultReplacementPhase.SelectionPublished, phases.inspect(f.observe()))
            Os.rename(File(completion, "record.bin").path, File(f.container, "completed.bin").path)
            assertEquals(VaultReplacementPhase.CompletionPublished, phases.inspect(f.observe()))
            check(completion.delete())
            assertEquals(VaultReplacementPhase.CompletionPublished, phases.inspect(f.observe()))
            assertEquals(intent.sources.single().manifest, f.observe().roots.single { it.identity.root != intent.candidate.root }.manifest)
            assertFalse(File(root, "journal.db").exists()) // A recognized phase deliberately does not claim readiness.
        }
    }

    @Test fun actualPartialCandidateAndWrongAnchorCannotSupportSelectedProgress() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val intent = publish(f)
            val phases = VaultReplacementPhases(intent)
            val candidate = File(f.container, intent.candidate.root.toString())
            VaultArchiveFixture.mkdir(candidate)
            assertEquals(VaultReplacementPhase.IntentPublished, phases.inspect(f.observe()))
            f.source(VaultControlSlot.Selected, phases.selectionBytes())
            assertNull(phases.inspect(f.observe()))
            anchor(candidate, UUID.randomUUID())
            assertNull(phases.inspect(f.observe()))
            // Test-owned wrong anchor only; production never repairs it by overwriting.
            Os.chmod(File(candidate, "journal.anchor").path, 384)
            anchor(candidate, checkNotNull(intent.candidate.vault))
            assertEquals(VaultReplacementPhase.SelectionPublished, phases.inspect(f.observe()))
        }
    }

    @Test fun realChangedSourceAndUnexpectedRootRefuseWithoutDeletingMaterial() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val source = File(f.container, UUID.randomUUID().toString())
            VaultArchiveFixture.mkdir(source)
            val intent = publish(f)
            val phases = VaultReplacementPhases(intent)
            allocate(f, intent)
            val extra = File(f.container, UUID.randomUUID().toString())
            VaultArchiveFixture.mkdir(extra)
            assertNull(phases.inspect(f.observe()))
            assertTrue(extra.isDirectory)
            check(extra.delete()) // Only this empty, synthetic test-created extra root.
            assertEquals(VaultReplacementPhase.IntentPublished, phases.inspect(f.observe()))
            val journal = File(source, "journal.db")
            VaultArchiveFixture.write(journal, byteArrayOf(4, 8, 15, 16, 23, 42))
            assertNull(phases.inspect(f.observe()))
            assertArrayEquals(byteArrayOf(4, 8, 15, 16, 23, 42), journal.readBytes())
            assertTrue(File(f.container, "replacement.bin").exists())
        }
    }

    @Test fun realStageDivergenceAndRecreatedPriorControlAreNotAdopted() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val prior = VaultControlCodec.encode(VaultControlRecord.Selection(UUID.randomUUID(),
                VaultRootIdentity(UUID.randomUUID(), UUID.randomUUID()), emptyList()))
            f.source(VaultControlSlot.Selected, prior)
            val intent = publish(f)
            val phases = VaultReplacementPhases(intent)
            allocate(f, intent)
            val stage = f.source(VaultControlSlot.SelectedPending, phases.selectionBytes().copyOf(5))
            assertEquals(VaultReplacementPhase.IntentPublished, phases.inspect(f.observe()))
            val bytes = phases.selectionBytes().copyOf(5).also { it[4] = (it[4].toInt() xor 1).toByte() }
            VaultArchiveFixture.write(File(stage, "record.bin"), bytes)
            assertNull(phases.inspect(f.observe()))
            assertArrayEquals(bytes, File(stage, "record.bin").readBytes())
            VaultArchiveFixture.write(File(stage, "record.bin"), phases.selectionBytes().copyOf(5))
            val substitute = File(f.sandbox, "synthetic-control")
            VaultArchiveFixture.write(substitute, prior)
            Os.rename(substitute.path, File(f.container, "selected.bin").path)
            assertNull(phases.inspect(f.observe()))
            assertArrayEquals(prior, File(f.container, "selected.bin").readBytes())
        }
    }

    private suspend fun publish(f: VaultArchiveFixture): VaultControlRecord.Replacement {
        val before = f.observe()
        val intent = VaultControlRecord.Replacement(UUID.randomUUID(),
            VaultRootIdentity(UUID.randomUUID(), UUID.randomUUID()),
            VaultNamespaceObservation(before.base, checkNotNull(before.parent), checkNotNull(before.container)),
            VaultControlObservation(before.controls[VaultControlSlot.Selected]?.file?.digest),
            VaultControlObservation(before.controls[VaultControlSlot.Completed]?.file?.digest), before.roots)
        val request = checkNotNull(VaultIntentPublication.create(before, intent))
        VaultJournalFixture.success(VaultJournal.publishReplacementIntent(f.context, request))
        return intent
    }

    private fun allocate(f: VaultArchiveFixture, intent: VaultControlRecord.Replacement): File {
        val root = File(f.container, intent.candidate.root.toString())
        VaultArchiveFixture.mkdir(root)
        anchor(root, checkNotNull(intent.candidate.vault))
        return root
    }

    private fun anchor(root: File, vault: UUID) {
        val bytes = ByteBuffer.allocate(21).putInt(0x47525649).put(1)
            .putLong(vault.mostSignificantBits).putLong(vault.leastSignificantBits).array()
        val file = File(root, "journal.anchor")
        VaultArchiveFixture.write(file, bytes)
        Os.chmod(file.path, 256)
    }
}
