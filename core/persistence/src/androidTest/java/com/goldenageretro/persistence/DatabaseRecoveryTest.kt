/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
class DatabaseRecoveryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private lateinit var before: StoreSnapshot
    private lateinit var original: EditCommand
    private lateinit var source: File

    @Before fun setup() = runBlocking {
        name = "persistence-test-recovery-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name)
        val initial = store.snapshot()
        original = EditCommand(initial.generation, initial.epoch, UUID.randomUUID(), "manual",
            listOf(FieldEdit(SettingKey.ManualFollow, 0, false)))
        assertTrue(store.edit(original) is EditResult.Durable)
        val reset = EditCommand(initial.generation, initial.epoch, UUID.randomUUID(), "settings",
            listOf(FieldEdit(SettingKey.ReducedMotion, 0, null)))
        assertTrue(store.edit(reset) is EditResult.Durable)
        before = store.snapshot()
        source = DatabaseGenerations.activeFile(context, name)
        UpgradeProbe.onStep = {}
    }

    @After fun cleanup() = runBlocking {
        UpgradeProbe.onStep = {}
        store.close()
        deleteTestDatabase(context, name)
    }

    private suspend fun selected(): RecoveryCandidate = store.inspectRecovery().candidates.single {
        it.physicalGeneration == UUID.fromString(requireNotNull(source.parentFile).name.removePrefix("g-"))
    }

    private suspend fun fails(block: suspend () -> Unit) {
        var failed = false
        try { block() } catch (_: Exception) { failed = true }
        assertTrue("Recovery must reject this operation without replacing data", failed)
    }

    private fun mutate(file: File) = BundledSQLiteDriver().open(file.path).use {
        it.execSQL("UPDATE user_field SET value = '1' WHERE fieldKey = 'manual.preference.follow'")
    }

    @Test fun explicitRecoveryPreservesFalseResetAndSourceButRotatesStaleCommands() = runBlocking {
        val chosen = selected()
        val outcome = store.recover(chosen, UUID.randomUUID())
        val current = store.snapshot()
        assertEquals(before.fields, current.fields)
        assertEquals(before.revision, current.revision)
        assertNotEquals(before.generation, current.generation)
        assertEquals(before.epoch + 1, current.epoch)
        assertEquals(outcome.logicalGeneration, current.generation)
        assertEquals(EditResult.WrongGeneration, store.edit(original))
        assertEquals(chosen.fingerprint, DatabaseGenerations.fingerprint(source, DatabaseGenerations.VERSION))
        store.close()
        store = DurableStore.open(context, name)
        assertEquals(current, store.snapshot())
    }

    @Test fun damagedSelectorRequiresExplicitSelectionAndIsRetainedForDiagnosis() = runBlocking {
        store.close()
        val root = DatabaseGenerations.directory(context, name)
        File(root, "active.record").writeText("damaged selector")
        store = DurableStore.open(context, name)
        fails { store.snapshot() }
        val chosen = selected()
        val id = UUID.randomUUID()
        store.recover(chosen, id)
        assertEquals(before.fields, store.snapshot().fields)
        assertEquals("damaged selector", File(root, "g-$id/prior-selector.record").readText())
        assertEquals(chosen.fingerprint, DatabaseGenerations.fingerprint(source, DatabaseGenerations.VERSION))
    }

    @Test fun inspectionDrainsAcceptedEditsRejectsNewWritesAndCancelResumesWithoutChange() = runBlocking {
        val queue = store.edits()
        val plan = EditPlan(before.generation, before.epoch, UUID.randomUUID(), UUID.randomUUID(), "settings",
            listOf(PlannedField(SettingKey.UiSound, RevisionCondition.At(0), false)))
        val accepted = queue.submit(plan) as EditAdmission.Accepted
        val inventory = store.inspectRecovery()
        assertTrue(accepted.ticket.await().result is EditResult.Durable)
        assertEquals(before.revision + 1, inventory.candidates.single().revision)
        assertEquals(EditResult.RecoveryRequired, store.edit(original))
        assertEquals(EditAdmission.Rejected(EditResult.Closed), queue.submit(plan))
        fails { store.snapshot() }
        store.cancelRecoveryInspection()
        assertEquals(FieldState(false, 3), store.snapshot().fields[SettingKey.UiSound])
        assertNotSame(queue, store.edits())
    }

    @Test fun sourceChangedAfterInspectionIsRejectedBeforeCopy() = runBlocking {
        val chosen = selected()
        mutate(source)
        fails { store.recover(chosen, UUID.randomUUID()) }
        assertEquals(source, DatabaseGenerations.activeFile(context, name))
        assertEquals(1, store.inspectRecovery().candidates.size)
    }

    @Test fun missingSelectorAndMarkerStillRequireAndAllowExplicitRecovery() = runBlocking {
        store.close()
        val root = DatabaseGenerations.directory(context, name)
        assertTrue(File(root, "active.record").delete())
        assertTrue(File(root, "published.marker").delete())
        store = DurableStore.open(context, name)
        fails { store.snapshot() }
        val chosen = selected()
        store.recover(chosen, UUID.randomUUID())
        assertEquals(before.fields, store.snapshot().fields)
        assertEquals(chosen.fingerprint, DatabaseGenerations.fingerprint(source, DatabaseGenerations.VERSION))
    }

    @Test fun corruptRecoveryReceiptCannotClaimSuccessOrReplaceTheActiveDatabase() = runBlocking {
        val chosen = selected()
        val id = UUID.randomUUID()
        UpgradeProbe.onStep = { if (it == UpgradeStep.RecoveryBeforeManifest) throw IOException("cut") }
        fails { store.recover(chosen, id) }
        UpgradeProbe.onStep = {}
        File(DatabaseGenerations.directory(context, name), "g-$id/recovery.record").writeText("bad receipt")
        fails { store.recover(chosen, id) }
        assertEquals(source, DatabaseGenerations.activeFile(context, name))
        assertEquals(EditResult.RecoveryRequired, store.edit(original))
    }

    @Test fun generationSymlinkIsNotAReadableOrWritableRecoveryCandidate() = runBlocking {
        val chosen = selected()
        val root = DatabaseGenerations.directory(context, name)
        val id = UUID.randomUUID()
        android.system.Os.symlink(requireNotNull(source.parentFile).path, File(root, "g-$id").path)
        val linked = store.inspectRecovery().candidates.single { it.physicalGeneration == id }
        assertEquals(RecoveryReadability.Invalid, linked.readability)
        fails { store.recover(linked, UUID.randomUUID()) }
        fails { store.recover(chosen, id) }
        assertEquals(chosen.fingerprint, DatabaseGenerations.fingerprint(source, DatabaseGenerations.VERSION))
        assertFalse(File(requireNotNull(source.parentFile), "recovery.record").exists())
    }

    @Test fun selectorChangedAfterInspectionIsRejectedBeforeCopy() = runBlocking {
        val chosen = selected()
        File(DatabaseGenerations.directory(context, name), "active.record").writeText("changed")
        fails { store.recover(chosen, UUID.randomUUID()) }
        assertEquals(chosen.fingerprint, DatabaseGenerations.fingerprint(source, DatabaseGenerations.VERSION))
    }

    @Test fun preparedRecoveryRetriesWithSameIdWithoutNewGenerations() = runBlocking {
        val chosen = selected()
        val id = UUID.randomUUID()
        UpgradeProbe.onStep = { if (it == UpgradeStep.RecoveryBeforeManifest) throw IOException("cut before selector") }
        fails { store.recover(chosen, id) }
        assertEquals(source, DatabaseGenerations.activeFile(context, name))
        UpgradeProbe.onStep = {}
        val outcome = store.recover(chosen, id)
        assertEquals(outcome.logicalGeneration, store.snapshot().generation)
        assertEquals(3, store.inspectRecovery().candidates.size)
    }

    @Test fun lostPublicationReplyReconcilesAfterReopenAndKeepsLaterEdits() = runBlocking {
        val chosen = selected()
        val id = UUID.randomUUID()
        UpgradeProbe.onStep = { if (it == UpgradeStep.RecoveryAfterManifest) throw IOException("lost reply") }
        fails { store.recover(chosen, id) }
        UpgradeProbe.onStep = {}
        store.close()
        store = DurableStore.open(context, name)
        val recovered = store.snapshot()
        val later = EditCommand(recovered.generation, recovered.epoch, UUID.randomUUID(), "settings",
            listOf(FieldEdit(SettingKey.UiSound, 0, false)))
        assertTrue(store.edit(later) is EditResult.Durable)
        val edited = store.snapshot()
        store.inspectRecovery()
        val result = store.recover(chosen, id)
        assertEquals(recovered.generation, result.logicalGeneration)
        assertEquals(recovered.revision, result.revision)
        assertEquals(edited, store.snapshot())
    }

    @Test fun oldCompletedRecoveryDoesNotReplaceANewerRecovery() = runBlocking {
        val first = selected()
        val firstId = UUID.randomUUID()
        val firstResult = store.recover(first, firstId)
        val second = store.inspectRecovery().candidates.single { it.physicalGeneration == firstId }
        store.recover(second, UUID.randomUUID())
        val newest = store.snapshot()
        store.inspectRecovery()
        assertEquals(firstResult, store.recover(first, firstId))
        assertEquals(newest, store.snapshot())
    }

    @Test fun reusedOperationIdWithDifferentSelectionIsRejected() = runBlocking {
        val first = selected()
        val id = UUID.randomUUID()
        store.recover(first, id)
        val refreshed = selected()
        fails { store.recover(refreshed, id) }
        store.cancelRecoveryInspection()
        assertNotEquals(before.generation, store.snapshot().generation)
    }

    @Test fun changedPreparedCandidateCannotPublishEvenWithUnchangedMetadata() = runBlocking {
        val chosen = selected()
        val id = UUID.randomUUID()
        UpgradeProbe.onStep = { if (it == UpgradeStep.RecoveryBeforeManifest) throw IOException("cut") }
        fails { store.recover(chosen, id) }
        UpgradeProbe.onStep = {}
        mutate(DatabaseGenerations.database(DatabaseGenerations.directory(context, name), id))
        fails { store.recover(chosen, id) }
        assertEquals(source, DatabaseGenerations.activeFile(context, name))
        assertEquals(chosen.fingerprint, DatabaseGenerations.fingerprint(source, DatabaseGenerations.VERSION))
    }

    @Test fun lateSourceChangeCannotPublishAStaleCopy() = runBlocking {
        val chosen = selected()
        UpgradeProbe.onStep = { if (it == UpgradeStep.RecoveryBeforeManifest) mutate(source) }
        fails { store.recover(chosen, UUID.randomUUID()) }
        assertEquals(source, DatabaseGenerations.activeFile(context, name))
    }

    @Test fun inventoryBoundsAndInvalidOrUnsupportedCandidatesAreExplicit() = runBlocking {
        selected()
        val root = DatabaseGenerations.directory(context, name)
        val invalid = DatabaseGenerations.newDatabase(root, UUID.randomUUID())
        invalid.writeText("not sqlite")
        val unsupported = DatabaseGenerations.newDatabase(root, UUID.randomUUID())
        DatabaseGenerations.vacuum(source, unsupported)
        BundledSQLiteDriver().open(unsupported.path).use { it.execSQL("PRAGMA user_version = 999") }
        val inventory = store.inspectRecovery()
        assertFalse(inventory.truncated)
        assertEquals(1, inventory.candidates.count { it.readability == RecoveryReadability.Invalid })
        assertEquals(1, inventory.candidates.count { it.readability == RecoveryReadability.UnsupportedSchema })
        repeat(7) { DatabaseGenerations.newDatabase(root, UUID.randomUUID()).writeText("invalid") }
        val bounded = store.inspectRecovery()
        assertTrue(bounded.truncated)
        assertEquals(8, bounded.candidates.size)
        val good = inventory.candidates.single { it.readability == RecoveryReadability.Readable }
        fails { store.recover(good, UUID.randomUUID()) }
        assertEquals(source, DatabaseGenerations.activeFile(context, name))
    }
}
