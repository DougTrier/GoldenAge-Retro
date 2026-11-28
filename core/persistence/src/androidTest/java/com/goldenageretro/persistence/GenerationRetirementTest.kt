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
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GenerationRetirementTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private lateinit var root: File
    private lateinit var before: StoreSnapshot
    private lateinit var original: File
    private lateinit var assetId: UUID
    private lateinit var firstRecovery: Pair<RecoveryCandidate, UUID>
    private val bytes = ByteArray(64) { it.toByte() }

    @Before fun setup() = runBlocking {
        name = "persistence-test-retirement-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name)
        root = DatabaseGenerations.directory(context, name)
        val initial = store.snapshot()
        val imports = store.assets()
        val request = AssetImportRequest(initial.generation, UUID.randomUUID(), 64, initial.epoch)
        imports.stage(request, ByteArrayInputStream(bytes))
        val state = imports.register(request)
        assetId = requireNotNull(state.assetId)
        original = File(context.noBackupFilesDir,
            "assets-${root.name.removePrefix("database-")}/objects/${requireNotNull(state.content).sha256}/original.blob")
        assertTrue(store.edit(EditCommand(initial.generation, initial.epoch, UUID.randomUUID(), "appearance",
            listOf(FieldEdit(SettingKey.Wallpaper, 0, FieldValue.Asset(assetId), request.operationId),
                FieldEdit(SettingKey.ManualCover, 0, FieldValue.Asset(assetId))))) is EditResult.Durable)
        assertTrue(store.edit(EditCommand(initial.generation, initial.epoch, UUID.randomUUID(), "appearance",
            listOf(FieldEdit(SettingKey.Wallpaper, 1, FieldValue.Unset)))) is EditResult.Durable)
        firstRecovery = recoverCurrent()
        before = store.snapshot()
        UpgradeProbe.onStep = {}
    }
    @After fun cleanup() = runBlocking {
        UpgradeProbe.onStep = {}; store.close()
        try { assertArrayEquals(bytes, original.readBytes()) } finally { deleteTestDatabase(context, name) }
    }
    private suspend fun recoverCurrent(): Pair<RecoveryCandidate, UUID> {
        val active = DatabaseGenerations.readManifest(File(root, "active.record")).active
        val chosen = store.inspectRecovery().candidates.single { it.physicalGeneration == active }
        val id = UUID.randomUUID()
        store.recover(chosen, id)
        return chosen to id
    }
    private suspend fun enter() { store.inspectRecovery() }
    private suspend fun reopen() { store.close(); store = DurableStore.open(context, name); enter() }
    private suspend fun fails(block: suspend () -> Unit) {
        var failed = false
        try { block() } catch (_: Exception) { failed = true }
        assertTrue("Expected protected retirement refusal", failed)
    }
    private fun folder(id: UUID) = File(root, "g-$id")
    private suspend fun choice(id: UUID? = null) = store.inspectRetirement().choices.let { all ->
        if (id == null) all.first() else all.single { it.generation == id }
    }
    private fun request(choice: RetirementChoice) = RetirementRequest(UUID.randomUUID(), choice)
    private fun abandoned(): UUID = UUID.randomUUID().also {
        assertTrue(folder(it).mkdir())
        File(folder(it), "database.db").writeBytes(ByteArray(256) { value -> value.toByte() })
        File(folder(it), "database.db-wal").writeBytes(ByteArray(32))
    }

    @Test fun retirementPreservesActivePreviousCurrentUndoAndOriginalsAndFreesCapacity() = runBlocking {
        recoverCurrent(); recoverCurrent() // Seven retained generations; next restore needs explicit cleanup.
        val current = store.snapshot()
        enter()
        val manifest = DatabaseGenerations.readManifest(File(root, "active.record"))
        val protected = setOfNotNull(manifest.active, manifest.previous)
        val fingerprints = protected.associateWith { DatabaseGenerations.fingerprint(DatabaseGenerations.database(root, it), DatabaseGenerations.VERSION) }
        assertEquals(protected, store.inspectRetirement().protected)
        val selected = choice()
        val action = request(selected)
        val result = store.retireGeneration(action)
        assertEquals(selected.bytes, result.bytes)
        assertFalse(folder(selected.generation).exists())
        assertEquals(result, store.retireGeneration(action))
        for ((id, fingerprint) in fingerprints) assertEquals(fingerprint,
            DatabaseGenerations.fingerprint(DatabaseGenerations.database(root, id), DatabaseGenerations.VERSION))
        store.cancelRecoveryInspection()
        assertEquals(current, store.snapshot())
        val ownership = store.assets().protection(assetId)
        assertEquals(1L, ownership.references[AssetOwnerKind.Current])
        assertEquals(1L, ownership.references[AssetOwnerKind.Undo])
        recoverCurrent() // Six plus two fits again.
        assertEquals(current.fields, store.snapshot().fields)
    }

    @Test fun retiredAppliedRecoveryCannotReplayAfterItsReceiptDirectoryIsRemoved() = runBlocking {
        recoverCurrent(); enter()
        val old = firstRecovery
        store.retireGeneration(request(choice(old.second)))
        assertFalse(folder(old.second).exists())
        val active = File(root, "active.record").readBytes()
        fails { store.recover(old.first, old.second) }
        assertArrayEquals(active, File(root, "active.record").readBytes())
        assertFalse(folder(old.second).exists())
    }

    @Test fun protectedCopiesAndFreshFenceRuleCannotBeBypassedByFabricatedChoices() = runBlocking {
        enter()
        val selected = choice()
        val manifest = DatabaseGenerations.readManifest(File(root, "active.record"))
        for (id in setOfNotNull(manifest.active, manifest.previous)) {
            fails { store.retireGeneration(request(selected.copy(generation = id))) }
            assertTrue(folder(id).exists())
        }
        fails { store.retireGeneration(RetirementRequest(requireNotNull(manifest.fence), selected)) }
        fails { store.retireGeneration(request(selected.copy(namespace = "other"))) }
        assertFalse(File(root, "retirement.record").exists())
    }

    @Test fun everyRetirementCutResumesAfterReopenWithoutDeletingUnselectedBytes() = runBlocking {
        enter()
        for (cut in listOf(UpgradeStep.RetirementPrepared, UpgradeStep.RetirementFenced,
            UpgradeStep.RetirementFileRemoved, UpgradeStep.RetirementDirectoryRemoved, UpgradeStep.RetirementCompleted)) {
            val id = abandoned()
            val action = request(choice(id))
            UpgradeProbe.onStep = { if (it == cut) throw IOException("retirement cut") }
            fails { store.retireGeneration(action) }
            UpgradeProbe.onStep = {}; reopen()
            val result = store.retireGeneration(action)
            assertEquals(id, result.generation); assertFalse(folder(id).exists())
            assertEquals(result, store.retireGeneration(action))
        }
        store.cancelRecoveryInspection()
        assertEquals(before, store.snapshot())
    }

    @Test fun journalTemporaryCutsUseExplicitMetadataCleanupBeforeRetry() = runBlocking {
        enter()
        for (atWrite in 1..2) {
            val id = abandoned(); val action = request(choice(id))
            var writes = 0
            UpgradeProbe.onStep = { if (it == UpgradeStep.RetirementJournalSynced && ++writes == atWrite) throw IOException("journal cut") }
            fails { store.retireGeneration(action) }
            UpgradeProbe.onStep = {}; reopen()
            assertTrue(store.inspectRecovery().candidates.all { it.readability == RecoveryReadability.MetadataPending })
            val pending = store.inspectRecoveryMetadata().pending.single { it.slot.kind == MetadataKind.Retirement }
            assertTrue(pending.identity.bytes in 1..8192)
            store.discardRecoveryMetadata(pending)
            store.retireGeneration(action)
            assertFalse(folder(id).exists())
        }
    }

    @Test fun manifestTemporaryCutCannotDeleteUntilFenceIsDurable() = runBlocking {
        enter(); val action = request(choice())
        UpgradeProbe.onStep = { if (it == UpgradeStep.ManifestTemporarySynced) throw IOException("fence cut") }
        fails { store.retireGeneration(action) }
        assertTrue(folder(action.choice.generation).exists())
        UpgradeProbe.onStep = {}; reopen()
        val pending = store.inspectRecoveryMetadata().pending.single { it.slot.kind == MetadataKind.Selector }
        store.discardRecoveryMetadata(pending)
        store.retireGeneration(action)
        assertFalse(folder(action.choice.generation).exists())
    }

    @Test fun pendingRetirementBlocksAnotherRequestAndRestoreButKeepsActiveEditsUsable() = runBlocking {
        enter(); val action = request(choice())
        UpgradeProbe.onStep = { if (it == UpgradeStep.RetirementFenced) throw IOException("cut") }
        fails { store.retireGeneration(action) }
        UpgradeProbe.onStep = {}
        assertEquals(action, store.inspectRetirement().pending)
        fails { store.retireGeneration(action.copy(operationId = UUID.randomUUID())) }
        fails { store.recover(firstRecovery.first, firstRecovery.second) }
        store.cancelRecoveryInspection()
        val now = store.snapshot()
        assertEquals(before, now)
        assertTrue(store.edit(EditCommand(now.generation, now.epoch, UUID.randomUUID(), "settings",
            listOf(FieldEdit(SettingKey.UiSound, 0, false)))) is EditResult.Durable)
        val edited = store.snapshot()
        enter(); store.retireGeneration(action); store.cancelRecoveryInspection()
        assertEquals(edited, store.snapshot())
    }

    @Test fun stalePreviewChangedFileAndChangedParentNeverDeleteAnything() = runBlocking {
        enter(); val id = abandoned(); var selected = choice(id)
        File(folder(id), "database.db").appendText("changed")
        fails { store.retireGeneration(request(selected)) }
        selected = choice(id)
        val kept = File(root, "kept-fixture")
        assertTrue(folder(id).renameTo(kept)); assertTrue(folder(id).mkdir())
        for (file in kept.listFiles()!!) assertTrue(file.renameTo(File(folder(id), file.name)))
        fails { store.retireGeneration(request(selected)) }
        selected = choice(id)
        val manifest = DatabaseGenerations.readManifest(File(root, "active.record"))
        DatabaseGenerations.writeManifest(root, manifest.copy(fence = UUID.randomUUID()))
        fails { store.retireGeneration(request(selected)) }
        assertTrue(folder(id).exists()); assertFalse(File(root, "retirement.record").exists())
    }

    @Test fun changedRemainingFileAfterPartialDeletionIsRetainedUntilExplicitRecovery() = runBlocking {
        enter(); val id = abandoned(); val action = request(choice(id))
        UpgradeProbe.onStep = { if (it == UpgradeStep.RetirementFileRemoved) throw IOException("partial deletion") }
        fails { store.retireGeneration(action) }
        UpgradeProbe.onStep = {}
        val remaining = folder(id).listFiles()!!.single().also { it.appendText("changed") }
        fails { store.retireGeneration(action) }
        assertTrue(remaining.exists())
        assertEquals(action, store.inspectRetirement().pending)
    }

    @Test fun preparedRecoverySnapshotIsProtectedWhileItsOwnAbandonmentIsExplicit() = runBlocking {
        val active = DatabaseGenerations.readManifest(File(root, "active.record")).active
        val selected = store.inspectRecovery().candidates.single { it.physicalGeneration == active }
        val id = UUID.randomUUID()
        UpgradeProbe.onStep = { if (it == UpgradeStep.RecoveryBeforeManifest) throw IOException("prepared") }
        fails { store.recover(selected, id) }
        UpgradeProbe.onStep = {}
        val previous = DatabaseRecovery.readReceipt(File(folder(id), "recovery.record")).previous
        val inventory = store.inspectRetirement()
        assertTrue(previous in inventory.protected)
        assertTrue(inventory.choices.none { it.generation == previous })
        store.retireGeneration(request(choice(id)))
        assertTrue(folder(previous).exists())
        fails { store.recover(selected, id) }
        assertFalse(folder(id).exists())
    }

    @Test fun unsafeAndTruncatedGenerationInventoryFailsClosed() = runBlocking {
        enter(); val id = abandoned()
        val unknown = File(folder(id), "unrecognized").also { it.writeText("keep") }
        fails { store.inspectRetirement() }; assertTrue(unknown.delete())
        val target = File(root, "kept").also { it.writeText("keep") }
        val file = File(folder(id), "database.db"); assertTrue(file.delete())
        android.system.Os.symlink(target.path, file.path)
        fails { store.inspectRetirement() }; assertEquals("keep", target.readText()); assertTrue(file.delete())
        val linkId = UUID.randomUUID()
        android.system.Os.symlink(folder(id).path, folder(linkId).path)
        fails { store.inspectRetirement() }; assertTrue(folder(linkId).delete())
        repeat(33) { File(root, "unknown-$it").writeText("keep") }
        fails { store.inspectRetirement() }
        assertTrue(folder(id).exists()); assertFalse(File(root, "retirement.record").exists())
    }

    @Test fun completedRequestMismatchAndExpiredOutcomeCannotReplayOverNewerRetirement() = runBlocking {
        enter(); val first = request(choice())
        store.retireGeneration(first)
        fails { store.retireGeneration(first.copy(choice = first.choice.copy(selector = "0".repeat(64)))) }
        val id = abandoned(); store.retireGeneration(request(choice(id)))
        val selector = File(root, "active.record").readBytes()
        fails { store.retireGeneration(first) }
        assertArrayEquals(selector, File(root, "active.record").readBytes())
        assertFalse(folder(first.choice.generation).exists())
        store.cancelRecoveryInspection(); fails { store.inspectRetirement() }; fails { store.retireGeneration(first) }
    }

    @Test fun legacyManifestRemainsReadableAndNextPublicationUsesFencedFormat() = runBlocking {
        enter()
        val manifest = DatabaseGenerations.readManifest(File(root, "active.record"))
        val body = "GARDB1\n${manifest.active}\n${manifest.previous}\n"
        val hash = MessageDigest.getInstance("SHA-256").digest(body.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
        File(root, "active.record").writeText(body + hash + "\n")
        assertNull(DatabaseGenerations.readManifest(File(root, "active.record")).fence)
        store.retireGeneration(request(choice()))
        assertTrue(File(root, "active.record").readText().startsWith("GARDB2\n"))
        store.cancelRecoveryInspection(); assertEquals(before, store.snapshot())
    }

    @Test fun selectorChangedAtFinalFenceBoundaryRefusesAllUnlinks() = runBlocking {
        enter(); val action = request(choice())
        UpgradeProbe.onStep = { if (it == UpgradeStep.RetirementFenced) {
            val manifest = DatabaseGenerations.readManifest(File(root, "active.record"))
            DatabaseGenerations.writeManifest(root, manifest.copy(fence = UUID.randomUUID()))
        } }
        fails { store.retireGeneration(action) }
        UpgradeProbe.onStep = {}
        assertTrue(folder(action.choice.generation).exists())
        assertEquals(action.choice.files.map { it.name }.toSet(), folder(action.choice.generation).list()!!.toSet())
    }
}
