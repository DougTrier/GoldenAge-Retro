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
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Current schema 56 recovery receipts across a real close and reopen (baseline 195 C1): every receipt here is written
 * by the current production recovery, cut by its own probe, on a store created at 56, never an edited 55 one. No
 * upgrade happens, so no automatic cleanup runs: a prepared recovery stays pending and publishes, a published but
 * unmarked one reconciles to its own outcome, and an applied one keeps its acknowledged outcome over a later
 * generation; explicit cleanup then retires only what is superseded. Same-process reopen only: no process-death claim.
 */
@RunWith(AndroidJUnit4::class)
class RecoveryCurrentReceiptTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private var store: DurableStore? = null
    private lateinit var before: StoreSnapshot
    private lateinit var source: File

    @Before fun setup() = runBlocking {
        name = "persistence-test-current-receipts-${UUID.randomUUID()}.db"
        val opened = DurableStore.open(context, name).also { store = it }
        val initial = opened.snapshot()
        val edit = EditCommand(initial.generation, initial.epoch, UUID.randomUUID(), "manual",
            listOf(FieldEdit(SettingKey.ManualFollow, 0, false)))
        assertTrue("prerequisite: a durable edit", opened.edit(edit) is EditResult.Durable)
        before = opened.snapshot()
        source = DatabaseGenerations.activeFile(context, name)
        UpgradeProbe.onStep = {}
    }

    @After fun cleanup() = runBlocking {
        UpgradeProbe.onStep = {}
        store?.close()
        deleteTestDatabase(context, name)
    }

    private fun root() = DatabaseGenerations.directory(context, name)
    private fun folder(id: UUID) = File(root(), "g-$id")
    private fun receipt(id: UUID) = DatabaseRecovery.readReceipt(File(folder(id), "recovery.record"))
    private fun sourceId() = UUID.fromString(requireNotNull(source.parentFile).name.removePrefix("g-"))

    private fun folderBytes(vararg ids: UUID): Map<String, List<Byte>> = ids.flatMap { id ->
        folder(id).listFiles().orEmpty().map { "g-$id/${it.name}" to it.readBytes().toList() }
    }.toMap()

    private suspend fun selected(physical: UUID): RecoveryCandidate =
        requireNotNull(store).inspectRecovery().candidates.single { it.physicalGeneration == physical }

    /** The current recovery of [chosen] as [id], cut at [step] by its own probe (a prerequisite that it was cut). */
    private suspend fun cutAt(chosen: RecoveryCandidate, id: UUID, step: UpgradeStep) {
        UpgradeProbe.onStep = { if (it == step) throw IOException("cut at $step") }
        val cut = runCatching { requireNotNull(store).recover(chosen, id) }.exceptionOrNull()
        UpgradeProbe.onStep = {}
        assertTrue("prerequisite: cut at $step ($cut)", cut?.message.orEmpty().contains("cut at $step"))
    }

    /** A real close and reopen of the same store, and its first read. */
    private suspend fun reopen(): StoreSnapshot {
        requireNotNull(store).close()
        return DurableStore.open(context, name).also { store = it }.snapshot()
    }

    /** Explicit cleanup, with the store closed (baseline 13's plain first choice). */
    private suspend fun explicitCleanup() {
        requireNotNull(store).close()
        store = null
        DatabaseGenerations.retireSuperseded(context, name)
    }

    @Test fun c01APreparedCurrentRecoveryStaysPendingAcrossAReopenThenPublishes() = runBlocking {
        val chosen = selected(sourceId())
        val id = UUID.randomUUID()
        cutAt(chosen, id, UpgradeStep.RecoveryBeforeManifest)
        val prepared = receipt(id)
        assertTrue("prerequisite: a current prepared receipt ($prepared)",
            !prepared.applied && prepared.schema == DatabaseGenerations.VERSION)
        val bytes = folderBytes(id, prepared.previous)
        val reopened = reopen()
        assertEquals("pending, not committed: the source is still in use", source,
            DatabaseGenerations.activeFile(context, name))
        assertEquals("and its data is the source's", before, reopened)
        assertEquals("the target and its snapshot are unchanged by the reopen", bytes,
            folderBytes(id, prepared.previous))
        val outcome = requireNotNull(store).also { it.inspectRecovery() }.let { runCatching { it.recover(chosen, id) } }
        assertTrue("the pending recovery publishes (${outcome.exceptionOrNull()})", outcome.isSuccess)
        assertEquals("with its receipt's identity", prepared.logical, outcome.getOrThrow().logicalGeneration)
        val published = requireNotNull(store).snapshot()
        assertEquals("and the source's data", before.fields, published.fields)
        assertEquals(prepared.logical, published.generation)
        explicitCleanup()
        assertFalse("explicit cleanup retires the superseded source", folder(sourceId()).exists())
        assertTrue("and keeps the recovered generation", folder(id).exists())
        assertTrue("and its snapshot, now the previous generation", folder(prepared.previous).exists())
    }

    @Test fun c02AnActiveButUnmarkedCurrentRecoveryReconcilesToItsOwnOutcomeAfterAReopen() = runBlocking {
        val chosen = selected(sourceId())
        val id = UUID.randomUUID()
        cutAt(chosen, id, UpgradeStep.RecoveryAfterManifest)
        val prepared = receipt(id)
        assertTrue("prerequisite: still prepared ($prepared)", !prepared.applied)
        val reopened = reopen()
        assertEquals("the committed recovery is what opens", prepared.logical, reopened.generation)
        assertEquals("the committed recovery preserves the source data", before.fields, reopened.fields)
        val active = DatabaseGenerations.activeFile(context, name)
        requireNotNull(store).inspectRecovery()
        val reconciled = runCatching { requireNotNull(store).recover(chosen, id) }
        assertEquals("the lost reply reconciles to the receipt's own outcome (${reconciled.exceptionOrNull()})",
            RecoveryApplied(id, prepared.logical, prepared.revision), reconciled.getOrNull())
        assertEquals("marked applied in its own format", prepared.copy(applied = true), receipt(id))
        assertEquals("nothing else is republished", active, DatabaseGenerations.activeFile(context, name))
    }

    @Test fun c03AnAppliedCurrentOutcomeSurvivesALaterGenerationAndAReopenThenExplicitCleanup() = runBlocking {
        val first = selected(sourceId())
        val firstId = UUID.randomUUID()
        val firstResult = requireNotNull(store).recover(first, firstId)
        val second = selected(firstId)
        requireNotNull(store).recover(second, UUID.randomUUID())
        val newest = requireNotNull(store).snapshot()
        assertEquals("prerequisite: the later generation survives the reopen", newest, reopen())
        requireNotNull(store).inspectRecovery()
        val replayed = runCatching { requireNotNull(store).recover(first, firstId) }
        assertEquals("the replay returns the first acknowledged outcome (${replayed.exceptionOrNull()})", firstResult,
            replayed.getOrNull())
        requireNotNull(store).cancelRecoveryInspection()
        assertEquals("without republishing over the later generation", newest, requireNotNull(store).snapshot())
        explicitCleanup()
        assertFalse("observed: explicit cleanup retires the superseded first generation", folder(firstId).exists())
        val reopened = DurableStore.open(context, name).also { store = it }
        assertEquals("prerequisite: the later generation still opens", newest, reopened.snapshot())
        val active = DatabaseGenerations.activeFile(context, name)
        reopened.inspectRecovery()
        val replay = runCatching { reopened.recover(first, firstId) }
        assertFalse("observed: its replay is refused, never success (D-195-2, acceptance open)", replay.isSuccess)
        assertEquals("and nothing is republished", active, DatabaseGenerations.activeFile(context, name))
    }
}
