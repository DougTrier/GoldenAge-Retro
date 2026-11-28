/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RecoveryMetadataTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private lateinit var root: File
    private lateinit var source: File
    private lateinit var before: StoreSnapshot
    private lateinit var original: File
    private val bytes = ByteArray(64) { it.toByte() }

    @Before fun setup() = runBlocking {
        name = "persistence-test-metadata-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name)
        val first = store.snapshot()
        assertTrue(store.edit(EditCommand(first.generation, first.epoch, UUID.randomUUID(), "manual",
            listOf(FieldEdit(SettingKey.ManualFollow, 0, false)))) is EditResult.Durable)
        val assets = store.assets()
        val request = AssetImportRequest(first.generation, UUID.randomUUID(), 64, first.epoch)
        assets.stage(request, ByteArrayInputStream(bytes))
        val state = assets.register(request)
        root = DatabaseGenerations.directory(context, name)
        original = File(context.noBackupFilesDir,
            "assets-${root.name.removePrefix("database-")}/objects/${requireNotNull(state.content).sha256}/original.blob")
        before = store.snapshot()
        source = DatabaseGenerations.activeFile(context, name)
        UpgradeProbe.onStep = {}
    }
    @After fun cleanup() = runBlocking {
        UpgradeProbe.onStep = {}
        store.close()
        try { assertArrayEquals(bytes, original.readBytes()) } finally { deleteTestDatabase(context, name) }
    }
    private suspend fun fails(block: suspend () -> Unit) {
        var failed = false
        try { block() } catch (_: Exception) { failed = true }
        assertTrue("Expected safe recovery refusal", failed)
    }
    private suspend fun selected(): RecoveryCandidate = store.inspectRecovery().candidates.single {
        it.physicalGeneration == UUID.fromString(requireNotNull(source.parentFile).name.removePrefix("g-"))
    }
    private fun temp(slot: MetadataSlot) = File(slot.generation?.let { File(root, "g-$it") } ?: root, slot.kind.temporary)
    private suspend fun pending() = store.inspectRecoveryMetadata().pending.single()
    private suspend fun reopen() { store.close(); store = DurableStore.open(context, name) }

    @Test fun interruptedSelectorRequiresExplicitDiscardThenOriginalRecoveryCanRetry() = runBlocking {
        val chosen = selected()
        val id = UUID.randomUUID()
        val pointer = File(root, "active.record").readBytes()
        UpgradeProbe.onStep = { if (it == UpgradeStep.ManifestTemporarySynced) throw IOException("cut") }
        fails { store.recover(chosen, id) }
        UpgradeProbe.onStep = {}
        val proposal = pending()
        assertEquals(MetadataKind.Selector, proposal.slot.kind)
        assertArrayEquals(pointer, File(root, "active.record").readBytes())
        val generations = root.list()!!.filter { it.startsWith("g-") }.toSet()
        assertEquals(MetadataDiscardResult.Removed, store.discardRecoveryMetadata(proposal))
        assertEquals(generations, root.list()!!.filter { it.startsWith("g-") }.toSet())
        assertEquals(MetadataDiscardResult.AlreadyAbsent, store.discardRecoveryMetadata(proposal))
        store.recover(chosen, id)
        assertEquals(before.fields, store.snapshot().fields)
        assertEquals(chosen.fingerprint, DatabaseGenerations.fingerprint(source, DatabaseGenerations.VERSION))
    }

    private suspend fun interruptedInitialRecord(writeNumber: Int, kind: MetadataKind) {
        val chosen = selected()
        val id = UUID.randomUUID()
        var count = 0
        UpgradeProbe.onStep = { if (it == UpgradeStep.RecoveryMetadataTemporarySynced && ++count == writeNumber) throw IOException("cut") }
        fails { store.recover(chosen, id) }
        UpgradeProbe.onStep = {}
        val proposal = pending()
        assertEquals(kind, proposal.slot.kind)
        val candidate = DatabaseGenerations.database(root, id)
        val fingerprint = DatabaseGenerations.fingerprint(candidate, DatabaseGenerations.VERSION)
        store.discardRecoveryMetadata(proposal)
        // Uncommitted metadata is not a completed recovery. Preserve that database for inspection.
        fails { store.recover(chosen, id) }
        assertEquals(fingerprint, DatabaseGenerations.fingerprint(candidate, DatabaseGenerations.VERSION))
        store.recover(chosen, UUID.randomUUID())
        assertEquals(before.fields, store.snapshot().fields)
        assertEquals(chosen.fingerprint, DatabaseGenerations.fingerprint(source, DatabaseGenerations.VERSION))
    }
    @Test fun partialPriorSelectorCanBeDiscardedWithoutDeletingItsDatabase() = runBlocking {
        interruptedInitialRecord(1, MetadataKind.PriorSelector)
    }
    @Test fun partialPreparedReceiptCanBeDiscardedWithoutClaimingPublication() = runBlocking {
        interruptedInitialRecord(2, MetadataKind.Receipt)
    }

    @Test fun lostFinalReceiptCleanupAndSameIdRetryPreserveLaterEdits() = runBlocking {
        val chosen = selected()
        val id = UUID.randomUUID()
        var count = 0
        UpgradeProbe.onStep = { if (it == UpgradeStep.RecoveryMetadataTemporarySynced && ++count == 3) throw IOException("lost ack") }
        fails { store.recover(chosen, id) }
        UpgradeProbe.onStep = {}; reopen()
        val restored = store.snapshot()
        assertTrue(store.edit(EditCommand(restored.generation, restored.epoch, UUID.randomUUID(), "settings",
            listOf(FieldEdit(SettingKey.UiSound, 0, false)))) is EditResult.Durable)
        val edited = store.snapshot()
        store.inspectRecovery()
        val proposal = pending()
        assertEquals(MetadataKind.Receipt, proposal.slot.kind)
        val committed = File(root, "g-$id/recovery.record").readBytes()
        store.discardRecoveryMetadata(proposal)
        assertArrayEquals(committed, File(root, "g-$id/recovery.record").readBytes())
        val applied = store.recover(chosen, id)
        assertEquals(restored.revision, applied.revision)
        assertEquals(edited, store.snapshot())
    }

    @Test fun cutsBeforeAndAfterUnlinkAreRetryableIncludingAnEmptyTemporary() = runBlocking {
        selected()
        for (cut in listOf(UpgradeStep.BeforeMetadataDiscard, UpgradeStep.AfterMetadataUnlink)) {
            val file = temp(MetadataSlot(MetadataKind.Selector)).also { it.writeBytes(byteArrayOf()) }
            val proposal = pending()
            UpgradeProbe.onStep = { if (it == cut) throw IOException("discard cut") }
            fails { store.discardRecoveryMetadata(proposal) }
            UpgradeProbe.onStep = {}; reopen(); store.inspectRecovery()
            assertEquals(if (cut == UpgradeStep.BeforeMetadataDiscard) MetadataDiscardResult.Removed else MetadataDiscardResult.AlreadyAbsent,
                store.discardRecoveryMetadata(proposal))
            assertFalse(file.exists())
        }
        store.cancelRecoveryInspection()
        assertEquals(before, store.snapshot())
    }

    @Test fun changedTemporaryCommittedRecordAndSelectorRejectOldChoices() = runBlocking {
        selected()
        val id = UUID.fromString(requireNotNull(source.parentFile).name.removePrefix("g-"))
        val slot = MetadataSlot(MetadataKind.Receipt, id)
        val file = temp(slot).also { it.writeText("partial") }
        var proposal = pending()
        file.writeText("changed")
        fails { store.discardRecoveryMetadata(proposal) }
        proposal = pending()
        val committed = File(requireNotNull(source.parentFile), "recovery.record").also { it.writeText("new committed record") }
        fails { store.discardRecoveryMetadata(proposal) }
        proposal = pending()
        File(root, "active.record").writeText("changed selector")
        fails { store.discardRecoveryMetadata(proposal) }
        assertEquals("changed", file.readText())
        assertEquals("new committed record", committed.readText())
    }

    @Test fun identicalRecreatedBytesDoNotAuthorizeDeletingADifferentFile() = runBlocking {
        selected()
        val file = temp(MetadataSlot(MetadataKind.Selector)).also { it.writeText("same bytes") }
        val proposal = pending()
        assertTrue(file.renameTo(File(root, "retained-fixture")))
        file.writeText("same bytes")
        fails { store.discardRecoveryMetadata(proposal) }
        assertEquals("same bytes", file.readText())
        store.discardRecoveryMetadata(pending())
        assertFalse(file.exists())
    }

    @Test fun wrongNamespaceAndReplacedGenerationDirectoryRefuseDiscard() = runBlocking {
        selected()
        val id = UUID.randomUUID()
        val parent = File(root, "g-$id").also { assertTrue(it.mkdir()) }
        val file = temp(MetadataSlot(MetadataKind.Receipt, id)).also { it.writeText("partial") }
        val proposal = pending()
        fails { store.discardRecoveryMetadata(proposal.copy(namespace = "another")) }
        val retained = File(root, "retained-generation")
        assertTrue(parent.renameTo(retained)); assertTrue(parent.mkdir())
        assertTrue(File(retained, file.name).renameTo(file))
        fails { store.discardRecoveryMetadata(proposal) }
        assertEquals("partial", file.readText())
    }

    @Test fun unsafeSlotsAndGenerationLinksRemainUntouched() = runBlocking {
        selected()
        val target = File(root, "unrelated-original").also { it.writeText("keep") }
        val selector = temp(MetadataSlot(MetadataKind.Selector))
        android.system.Os.symlink(target.path, selector.path)
        val id = UUID.fromString(requireNotNull(source.parentFile).name.removePrefix("g-"))
        val large = temp(MetadataSlot(MetadataKind.Receipt, id)).also { it.writeBytes(ByteArray(1025)) }
        val prior = temp(MetadataSlot(MetadataKind.PriorSelector, id)).also { it.writeText("partial") }
        assertTrue(File(requireNotNull(source.parentFile), "prior-selector.record").mkdir())
        val linked = UUID.randomUUID()
        val link = File(root, "g-$linked")
        android.system.Os.symlink(requireNotNull(source.parentFile).path, link.path)
        val inventory = store.inspectRecoveryMetadata()
        assertTrue(inventory.pending.isEmpty())
        assertEquals(3, inventory.unsafe.size)
        assertEquals(listOf(linked), inventory.unsafeGenerations)
        assertFalse(inventory.truncated)
        assertEquals("keep", target.readText()); assertEquals(1025L, large.length()); assertEquals("partial", prior.readText())
        assertTrue(selector.delete()); assertTrue(link.delete()) // Unlink only injected fixture links.
    }

    @Test fun inventoryBoundsRootEntriesAndGenerationSlotsWithoutDeletingUnknownEntries() = runBlocking {
        selected()
        for (index in 1..9) {
            val id = UUID.randomUUID()
            assertTrue(File(root, "g-$id").mkdir())
            temp(MetadataSlot(MetadataKind.Receipt, id)).writeText("partial")
            temp(MetadataSlot(MetadataKind.PriorSelector, id)).writeText("partial")
        }
        var inventory = store.inspectRecoveryMetadata()
        assertTrue(inventory.truncated); assertTrue(inventory.pending.size <= 16)
        for (index in 1..33) File(root, "unknown-$index").writeText("keep")
        inventory = store.inspectRecoveryMetadata()
        assertTrue(inventory.truncated)
        assertEquals(33, root.list()!!.count { it.startsWith("unknown-") })
    }

    @Test fun metadataCleanupRequiresQuiescedRecoveryAndRejectsChangesAtFinalBoundary() = runBlocking {
        val file = temp(MetadataSlot(MetadataKind.Selector)).also { it.writeText("partial") }
        fails { store.inspectRecoveryMetadata() }
        selected()
        val proposal = pending()
        store.cancelRecoveryInspection()
        fails { store.discardRecoveryMetadata(proposal) }
        assertEquals(before, store.snapshot())
        selected()
        UpgradeProbe.onStep = { if (it == UpgradeStep.BeforeMetadataDiscard) file.writeText("newer partial") }
        fails { store.discardRecoveryMetadata(proposal) }
        UpgradeProbe.onStep = {}
        assertEquals("newer partial", file.readText())
    }
}
