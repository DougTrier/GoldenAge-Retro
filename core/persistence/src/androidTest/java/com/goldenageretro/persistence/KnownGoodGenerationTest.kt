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
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Level 3 of the start-up ladder (IMPLEMENTATION-BASELINE-56): the generation of a verified start is remembered, and a
 * rollback restores it only when a newer generation replaced it, keeping that newer one. Nothing is deleted.
 */
@RunWith(AndroidJUnit4::class)
class KnownGoodGenerationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "persistence-test-known-good-${UUID.randomUUID()}.db"
    private val markers = File(context.cacheDir, "known-good-${UUID.randomUUID()}")
    private lateinit var store: DurableStore

    @Before fun open() = runBlocking {
        store = DurableStore.open(context, name)
        val initial = store.snapshot()
        assertTrue(store.edit(EditCommand(initial.generation, initial.epoch, UUID.randomUUID(), "manual",
            listOf(FieldEdit(SettingKey.ManualFollow, 0, false)))) is EditResult.Durable)
    }

    @After fun close() { runBlocking { runCatching { store.close() } }; markers.deleteRecursively() }

    @Test fun aNewerGenerationIsRolledBackToTheLastVerifiedOneAndKept() = runBlocking {
        val good = requireNotNull(KnownGoodGeneration.active(context, name))
        assertTrue(KnownGoodGeneration.record(context, markers, name))
        assertEquals(good, KnownGoodGeneration.recorded(markers))
        // A newer generation replaces it (as a migration or a recovery would), and a change is made there.
        store.recover(store.inspectRecovery().candidates.single { it.physicalGeneration == good }, UUID.randomUUID())
        val newer = requireNotNull(KnownGoodGeneration.active(context, name))
        assertNotEquals(good, newer)
        val snapshot = store.snapshot()
        assertTrue(store.edit(EditCommand(snapshot.generation, snapshot.epoch, UUID.randomUUID(), "settings",
            listOf(FieldEdit(SettingKey.ReducedMotion, snapshot.fields.getValue(SettingKey.ReducedMotion).revision, true)))) is EditResult.Durable)
        store.close()

        val result = KnownGoodGeneration.rollBack(context, markers, name)
        assertTrue("$result", result is KnownGoodGeneration.RollBack.Restored)
        store = DurableStore.open(context, name)
        assertNotEquals("the newer change is not live", FieldValue.BooleanValue(true), store.snapshot().fields.getValue(SettingKey.ReducedMotion).value)
        assertEquals("the known-good change is", FieldValue.BooleanValue(false), store.snapshot().fields.getValue(SettingKey.ManualFollow).value)
        val kept = store.inspectRecovery().candidates.map { it.physicalGeneration }
        store.cancelRecoveryInspection()
        assertTrue("the newer generation is kept, nothing deleted: $kept", newer in kept && good in kept)
    }

    @Test fun nothingIsRolledBackWhenTheKnownGoodIsStillInUseOrUnknown() = runBlocking {
        store.close()
        assertEquals(KnownGoodGeneration.RollBack.NothingOlder, KnownGoodGeneration.rollBack(context, markers, name))
        assertTrue(KnownGoodGeneration.record(context, markers, name))
        val active = KnownGoodGeneration.active(context, name)
        assertEquals(KnownGoodGeneration.RollBack.NothingOlder, KnownGoodGeneration.rollBack(context, markers, name))
        assertEquals("nothing changed", active, KnownGoodGeneration.active(context, name))
        store = DurableStore.open(context, name)
    }

    /** Baseline 85: the rollback copy is released only once the generation in use is the known-good one; data intact. */
    @Test fun theRollbackCopyIsReleasedOnlyOnceTheOneInUseIsKnownGood() = runBlocking {
        val old = requireNotNull(KnownGoodGeneration.active(context, name))
        store.recover(store.inspectRecovery().candidates.single { it.physicalGeneration == old }, UUID.randomUUID())
        val current = requireNotNull(KnownGoodGeneration.active(context, name))
        val root = DatabaseGenerations.directory(context, name)
        // The rollback copy is whatever the manifest names (a recovery keeps its own snapshot), never a guess.
        val previous = requireNotNull(DatabaseGenerations.readManifest(File(root, "active.record")).previous)
        assertNotEquals(current, previous)
        store.close()
        // Known good is still the old one: refused, nothing changed.
        markers.mkdirs(); File(markers, "known-good-generation").writeText(old.toString())
        assertEquals(KnownGoodGeneration.Release.NotKnownGood, KnownGoodGeneration.releasePrevious(context, markers, name))
        assertTrue("kept", File(root, "g-$previous").exists())
        assertEquals(previous, DatabaseGenerations.readManifest(File(root, "active.record")).previous)
        // The one in use verified: released.
        assertTrue(KnownGoodGeneration.record(context, markers, name))
        assertEquals(KnownGoodGeneration.Release.Released(previous), KnownGoodGeneration.releasePrevious(context, markers, name))
        assertTrue("gone", !File(root, "g-$previous").exists())
        val manifest = DatabaseGenerations.readManifest(File(root, "active.record"))
        assertEquals("the one in use is untouched", current, manifest.active)
        assertEquals(null, manifest.previous)
        store = DurableStore.open(context, name)
        assertEquals("the data is there", FieldValue.BooleanValue(false), store.snapshot().fields.getValue(SettingKey.ManualFollow).value)
        store.close()
        assertEquals("nothing more to release", KnownGoodGeneration.Release.NothingToRelease, KnownGoodGeneration.releasePrevious(context, markers, name))
        store = DurableStore.open(context, name)
    }

    /** INV-612 (Doug, 2026-10-25: "After 3 good starts"): the rollback copy is kept through two good starts, released after the third. */
    @Test fun theRollbackCopyIsReleasedByItselfAfterThreeGoodStarts() = runBlocking {
        val old = requireNotNull(KnownGoodGeneration.active(context, name))
        store.recover(store.inspectRecovery().candidates.single { it.physicalGeneration == old }, UUID.randomUUID())
        val current = requireNotNull(KnownGoodGeneration.active(context, name))
        val root = DatabaseGenerations.directory(context, name)
        val previous = requireNotNull(DatabaseGenerations.readManifest(File(root, "active.record")).previous)
        store.close()
        markers.mkdirs()
        assertEquals("nothing recorded: not due", null, KnownGoodGeneration.releaseWhenDue(context, markers, name))
        for (start in 1..GoodStarts.DUE) {
            assertTrue(KnownGoodGeneration.record(context, markers, name))
            KnownGoodGeneration.countGoodStart(markers)
            if (start < GoodStarts.DUE) {
                assertEquals("start $start: not due", null, KnownGoodGeneration.releaseWhenDue(context, markers, name))
                assertTrue("start $start: kept", File(root, "g-$previous").exists())
            }
        }
        assertEquals(KnownGoodGeneration.Release.Released(previous), KnownGoodGeneration.releaseWhenDue(context, markers, name))
        assertTrue("gone", !File(root, "g-$previous").exists())
        assertEquals("the one in use is untouched", current, KnownGoodGeneration.active(context, name))
        assertEquals("nothing more to release", KnownGoodGeneration.Release.NothingToRelease,
            KnownGoodGeneration.releaseWhenDue(context, markers, name))
        store = DurableStore.open(context, name)
        assertEquals("the data is there", FieldValue.BooleanValue(false), store.snapshot().fields.getValue(SettingKey.ManualFollow).value)
    }

    @Test fun aKnownGoodGenerationThatIsGoneChangesNothing() = runBlocking {
        store.close()
        markers.mkdirs()
        File(markers, "known-good-generation").writeText(UUID.randomUUID().toString())
        val active = KnownGoodGeneration.active(context, name)
        assertEquals(KnownGoodGeneration.RollBack.NotReadable, KnownGoodGeneration.rollBack(context, markers, name))
        assertEquals(active, KnownGoodGeneration.active(context, name))
        store = DurableStore.open(context, name)
    }
}
