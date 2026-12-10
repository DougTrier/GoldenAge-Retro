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
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Current66 recovery qualification (baseline482). Prepared GARREC1 belongs to schema56 code and is refused here
 * before interpreting its schema55 fingerprint/clock. Its original bytes and already-published outcomes retain
 * their meaning. Historical schema56-only positive evidence is not relabeled as current69 execution.
 * Genuine exported55 staging/reopen is covered by RecoveryReceiptLifecycleTest; no partial downgrade fixture.
 */
@RunWith(AndroidJUnit4::class)
class RecoveryReceiptCompatibilityTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private lateinit var before: StoreSnapshot
    private lateinit var source: File

    @Before fun setup() = runBlocking {
        name = "persistence-test-receipts-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name)
        val initial = store.snapshot()
        val edit = EditCommand(initial.generation, initial.epoch, UUID.randomUUID(), "manual",
            listOf(FieldEdit(SettingKey.ManualFollow, 0, false)))
        assertTrue("prerequisite: a durable edit", store.edit(edit) is EditResult.Durable)
        before = store.snapshot()
        source = DatabaseGenerations.activeFile(context, name)
        UpgradeProbe.onStep = {}
    }

    @After fun cleanup() = runBlocking {
        UpgradeProbe.onStep = {}
        store.close()
        deleteTestDatabase(context, name)
    }

    private fun root() = DatabaseGenerations.directory(context, name)
    private fun target(id: UUID) = DatabaseGenerations.database(root(), id)
    private fun receiptFile(id: UUID) = File(requireNotNull(target(id).parentFile), "recovery.record")
    private fun selector() = File(root(), "active.record")

    private suspend fun selected(): RecoveryCandidate = store.inspectRecovery().candidates.single {
        it.physicalGeneration == UUID.fromString(requireNotNull(source.parentFile).name.removePrefix("g-"))
    }

    /** Recovery of [chosen] as [id], cut at [step]; the prerequisite is that it really was cut there. */
    private suspend fun cutAt(chosen: RecoveryCandidate, id: UUID, step: UpgradeStep) {
        UpgradeProbe.onStep = { if (it == step) throw IOException("cut at $step") }
        val cut = runCatching { store.recover(chosen, id) }.exceptionOrNull()
        UpgradeProbe.onStep = {}
        assertTrue("prerequisite: cut at $step ($cut)", cut?.message.orEmpty().contains("cut at $step"))
    }

    /** What a recovery attempt threw, by message, or null when it completed. */
    private suspend fun refusal(chosen: RecoveryCandidate, id: UUID): String? =
        runCatching { store.recover(chosen, id) }.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }

    /** The recovery outcome, after a named assertion [what] that it completed; a refusal is that red, never thrown. */
    private suspend fun published(chosen: RecoveryCandidate, id: UUID, what: String): RecoveryApplied {
        val outcome = runCatching { store.recover(chosen, id) }
        assertTrue("$what (${outcome.exceptionOrNull()})", outcome.isSuccess)
        return outcome.getOrThrow()
    }

    private fun sha(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        .joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    /** A receipt's bytes, written independently of the production encoder: lines, then their digest. */
    private fun literal(vararg body: String): ByteArray {
        val text = body.joinToString("\n", postfix = "\n")
        return (text + sha(text) + "\n").toByteArray()
    }

    /** Replaces [id]'s receipt with a legacy GARREC1 carrying [prior]'s fields, [fingerprint] and [state]. */
    private fun writeLegacy(id: UUID, prior: DatabaseRecovery.Receipt, fingerprint: String, state: String) =
        receiptFile(id).writeBytes(literal("GARREC1", prior.request, "${prior.logical}", "${prior.revision}",
            "${prior.previous}", fingerprint, state))

    /** [block] on a raw connection to [file] of this test's own disposable store. */
    private fun raw(file: File, block: (androidx.sqlite.SQLiteConnection) -> Unit) =
        BundledSQLiteDriver().open(file.path).use(block)

    private fun guarded(file: File, guard: String, damage: String) = raw(file) { db ->
        val exact = LibraryMembershipEpoch.definitions.single {
            it.startsWith("CREATE TRIGGER library_membership_clock_guard_$guard ")
        }
        db.execSQL("DROP TRIGGER library_membership_clock_guard_$guard")
        db.execSQL(damage)
        db.execSQL(exact)
    }

    /** Current prepared target, with independently encoded historical GARREC1 bytes and its schema55 fingerprint. */
    private suspend fun legacyPrepared(selection: RecoveryCandidate? = null):
        Pair<RecoveryCandidate, UUID> {
        val chosen = selection ?: selected()
        val id = UUID.randomUUID()
        cutAt(chosen, id, UpgradeStep.RecoveryBeforeManifest)
        val prior = DatabaseRecovery.readReceipt(receiptFile(id))
        writeLegacy(id, prior, DatabaseGenerations.fingerprint(target(id), RecoveryReceipts.LEGACY_SCHEMA), "prepared")
        return chosen to id
    }

    @Test fun r01ACurrentReceiptBindsSchema56AndPublishes() = runBlocking {
        val chosen = selected()
        val id = UUID.randomUUID()
        cutAt(chosen, id, UpgradeStep.RecoveryBeforeManifest)
        val prepared = DatabaseRecovery.readReceipt(receiptFile(id))
        assertEquals("a new receipt binds its fingerprint schema", DatabaseGenerations.VERSION, prepared.schema)
        assertTrue("as GARREC2", String(receiptFile(id).readBytes()).startsWith("GARREC2\n"))
        assertEquals(DatabaseGenerations.fingerprint(target(id), DatabaseGenerations.VERSION), prepared.fingerprint)
        val outcome = published(chosen, id, "the current receipt publishes")
        assertEquals(prepared.logical, outcome.logicalGeneration)
        val applied = DatabaseRecovery.readReceipt(receiptFile(id))
        assertTrue("and is marked applied in its own format", applied.applied && applied.schema == prepared.schema)
        assertEquals(before.fields, store.snapshot().fields)
    }

    /** An unpublished legacy receipt never gains current authority; retain its bytes and the committed source. */
    private suspend fun refusedPreparedLegacy(chosen: RecoveryCandidate, id: UUID) {
        assertTrue("this qualification runs current schema code (> 56)", DatabaseGenerations.VERSION > 56)
        val selectorBytes = selector().readBytes()
        val receiptBytes = receiptFile(id).readBytes()
        val sourceBytes = source.readBytes()
        val legacy = DatabaseRecovery.readReceipt(receiptFile(id))
        assertNull(legacy.schema)
        assertTrue("prerequisite: publication has not been acknowledged", !legacy.applied)
        assertEquals("prepared legacy publication remains scoped to historical56 code",
            "Legacy recovery receipts need schema 56 code", refusal(chosen, id))
        assertEquals("nothing is selected", source, DatabaseGenerations.activeFile(context, name))
        assertArrayEquals(selectorBytes, selector().readBytes())
        assertArrayEquals(receiptBytes, receiptFile(id).readBytes())
        assertArrayEquals(sourceBytes, source.readBytes())
        assertEquals(legacy, DatabaseRecovery.readReceipt(receiptFile(id)))
    }

    @Test fun r02APreparedLegacySchema55FingerprintIsRefusedAndStaysLegacy() = runBlocking {
        val liveFingerprint = DatabaseGenerations.fingerprint(source, DatabaseGenerations.VERSION)
        val chosen = selected() // Close the live WAL store before taking the exact source-byte baseline.
        assertEquals(liveFingerprint, chosen.fingerprint)
        assertEquals(before.generation, chosen.logicalGeneration)
        assertEquals(before.revision, chosen.revision)
        val sourceBytes = source.readBytes()
        val (_, id) = legacyPrepared(selection = chosen)
        val legacy = DatabaseRecovery.readReceipt(receiptFile(id))
        refusedPreparedLegacy(chosen, id)
        assertEquals(legacy, DatabaseRecovery.readReceipt(receiptFile(id)))
        assertTrue(String(receiptFile(id).readBytes()).startsWith("GARREC1\n"))
        assertArrayEquals("the source generation is unchanged", sourceBytes, source.readBytes())
        store.cancelRecoveryInspection()
        assertEquals(before.fields, store.snapshot().fields)
    }

    @Test fun r03APreparedLegacyReceiptOnACurrentTargetNeverPublishesOnReplay() = runBlocking {
        val (chosen, id) = legacyPrepared()
        refusedPreparedLegacy(chosen, id)
        refusedPreparedLegacy(chosen, id)
    }

    @Test fun r04ALegacyCandidateWithAMovedClockIsRefused() = runBlocking {
        val (chosen, id) = legacyPrepared()
        guarded(target(id), "update", "UPDATE library_membership_epoch SET revision=1")
        val selectorBytes = selector().readBytes()
        val receiptBytes = receiptFile(id).readBytes()
        assertEquals("a legacy candidate with a moved clock is refused",
            "Legacy recovery receipts need schema 56 code", refusal(chosen, id))
        assertArrayEquals("nothing is published", selectorBytes, selector().readBytes())
        assertArrayEquals("the receipt is retained exactly", receiptBytes, receiptFile(id).readBytes())
    }

    @Test fun r05ALegacyCandidateMissingAClockTriggerIsRefused() = runBlocking {
        val (chosen, id) = legacyPrepared()
        raw(target(id)) { it.execSQL("DROP TRIGGER library_membership_clock_library_root_insert") }
        assertEquals("a legacy candidate missing a clock trigger is refused",
            "Legacy recovery receipts need schema 56 code", refusal(chosen, id))
    }

    @Test fun r06ALegacyReceiptIsNeverReadAtAnyOtherSchema() = runBlocking {
        val chosen = selected()
        val id = UUID.randomUUID()
        cutAt(chosen, id, UpgradeStep.RecoveryBeforeManifest)
        val prior = DatabaseRecovery.readReceipt(receiptFile(id))
        writeLegacy(id, prior, DatabaseGenerations.fingerprint(target(id), 54), "prepared")
        refusedPreparedLegacy(chosen, id)
    }

    @Test fun r07ALegacyActiveButUnmarkedReceiptReconcilesAsLegacy() = runBlocking {
        val chosen = selected()
        val id = UUID.randomUUID()
        cutAt(chosen, id, UpgradeStep.RecoveryAfterManifest)
        val prior = DatabaseRecovery.readReceipt(receiptFile(id))
        writeLegacy(id, prior, DatabaseGenerations.fingerprint(target(id), RecoveryReceipts.LEGACY_SCHEMA), "prepared")
        val legacy = DatabaseRecovery.readReceipt(receiptFile(id))
        store.close()
        store = DurableStore.open(context, name)
        store.inspectRecovery()
        assertEquals("the published legacy recovery keeps its outcome",
            RecoveryApplied(id, legacy.logical, legacy.revision), store.recover(chosen, id))
        assertEquals("and is marked applied as GARREC1", legacy.copy(applied = true),
            DatabaseRecovery.readReceipt(receiptFile(id)))
    }

    @Test fun r08ALegacyAppliedReceiptNeverRepublishesOverALaterRecovery() = runBlocking {
        val first = selected()
        val firstId = UUID.randomUUID()
        val firstResult = store.recover(first, firstId)
        val prior = DatabaseRecovery.readReceipt(receiptFile(firstId))
        writeLegacy(firstId, prior, DatabaseGenerations.fingerprint(target(firstId), RecoveryReceipts.LEGACY_SCHEMA),
            "applied")
        val second = store.inspectRecovery().candidates.single { it.physicalGeneration == firstId }
        store.recover(second, UUID.randomUUID())
        val newest = store.snapshot()
        store.inspectRecovery()
        assertEquals("a legacy applied receipt returns its acknowledged outcome", firstResult,
            store.recover(first, firstId))
        assertEquals("without republishing over the later recovery", newest, store.snapshot())
    }

    @Test fun r09ACurrentReceiptClaimingAnotherSchemaIsRefused() = runBlocking {
        val chosen = selected()
        val id = UUID.randomUUID()
        cutAt(chosen, id, UpgradeStep.RecoveryBeforeManifest)
        val prior = DatabaseRecovery.readReceipt(receiptFile(id))
        receiptFile(id).writeBytes(literal("GARREC2", prior.request, "${prior.logical}", "${prior.revision}",
            "${prior.previous}", "55", prior.fingerprint, "prepared"))
        assertEquals("unsupported recovery receipt fingerprint schema",
            "Unsupported recovery receipt fingerprint schema", refusal(chosen, id))
        assertEquals(source, DatabaseGenerations.activeFile(context, name))
    }

    @Test fun r10ADamagedOrUnknownReceiptIsRefusedAndKept() = runBlocking {
        val chosen = selected()
        val id = UUID.randomUUID()
        cutAt(chosen, id, UpgradeStep.RecoveryBeforeManifest)
        val good = String(receiptFile(id).readBytes())
        receiptFile(id).writeText(good.replace("prepared", "applied"))
        val damaged = receiptFile(id).readBytes()
        assertEquals("a digest mismatch is refused", "Recovery receipt digest mismatch", refusal(chosen, id))
        assertArrayEquals("and the damaged receipt is kept", damaged, receiptFile(id).readBytes())
        val prior = RecoveryReceipts.decode(good.toByteArray())
        receiptFile(id).writeBytes(literal("GARREC3", prior.request, "${prior.logical}", "${prior.revision}",
            "${prior.previous}", "56", prior.fingerprint, "prepared"))
        assertEquals("an unknown format is refused", "Unsupported recovery receipt format", refusal(chosen, id))
        assertEquals(source, DatabaseGenerations.activeFile(context, name))
    }

    @Test fun r11ACurrentCandidateMissingAClockTriggerIsRefused() = runBlocking {
        val chosen = selected()
        val id = UUID.randomUUID()
        cutAt(chosen, id, UpgradeStep.RecoveryBeforeManifest)
        raw(target(id)) { it.execSQL("DROP TRIGGER library_membership_clock_library_root_insert") }
        assertEquals("the schema 56 fingerprint covers the clock's triggers",
            "Recovery candidate differs from its receipt", refusal(chosen, id))
        assertEquals(source, DatabaseGenerations.activeFile(context, name))
    }

    @Test fun r12ACurrentReceiptWithAnotherSchemasHashIsRefusedWithoutPublication() = runBlocking {
        val chosen = selected()
        val id = UUID.randomUUID()
        cutAt(chosen, id, UpgradeStep.RecoveryBeforeManifest)
        val prior = DatabaseRecovery.readReceipt(receiptFile(id))
        val wrong = DatabaseGenerations.fingerprint(target(id), 54)
        assertTrue("prerequisite: independent historical hash differs", wrong != prior.fingerprint)
        receiptFile(id).writeBytes(literal("GARREC2", prior.request, "${prior.logical}", "${prior.revision}",
            "${prior.previous}", "${DatabaseGenerations.VERSION}", wrong, "prepared"))
        refusedCurrentFingerprint(chosen, id)
    }

    @Test fun r13ACurrentCandidateWithAMovedClockIsRefusedWithoutPublication() = runBlocking {
        val chosen = selected()
        val id = UUID.randomUUID()
        cutAt(chosen, id, UpgradeStep.RecoveryBeforeManifest)
        guarded(target(id), "update", "UPDATE library_membership_epoch SET revision=1")
        refusedCurrentFingerprint(chosen, id)
    }

    private suspend fun refusedCurrentFingerprint(chosen: RecoveryCandidate, id: UUID) {
        val selectorBytes = selector().readBytes()
        val receiptBytes = receiptFile(id).readBytes()
        val sourceBytes = source.readBytes()
        assertEquals("Recovery candidate differs from its receipt", refusal(chosen, id))
        assertEquals(source, DatabaseGenerations.activeFile(context, name))
        assertArrayEquals(selectorBytes, selector().readBytes())
        assertArrayEquals(receiptBytes, receiptFile(id).readBytes())
        assertArrayEquals(sourceBytes, source.readBytes())
    }

}
