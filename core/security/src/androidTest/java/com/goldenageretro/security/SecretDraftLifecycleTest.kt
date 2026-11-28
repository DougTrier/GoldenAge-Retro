/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

/**
 * An encrypted draft, written and read back.
 *
 * A draft's scope carries its owner and base revision, so the scope is the whole of its
 * authority. The case that matters is not the round trip but the refusal: a draft whose base
 * revision has moved is stale rather than merely old, and returning it would restore text onto
 * a record it was never written against.
 */
@RunWith(AndroidJUnit4::class)
class SecretDraftLifecycleTest {
    private val owner = UUID(0, 0x5D)

    /** Owner plus base revision, as the draft contract requires the scope to carry. */
    private fun scope(baseRevision: Long): ByteArray =
        "draft:$owner:base=$baseRevision".toByteArray()

    private val text = "half-typed passphrase".toByteArray()

    private suspend fun stageDraft(f: VaultJournalFixture, binding: UUID, baseRevision: Long) {
        f.request(binding = binding, scope = scope(baseRevision), secret = text,
            purpose = SecretPurpose.SecretDraft, kind = SecretOperationKind.Draft)
            .use { success(f.stage(it)) }
    }

    @Test fun aDraftSurvivesCloseAndIsReturnedForItsExactScope() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            val binding = UUID.randomUUID()
            success(f.open())
            stageDraft(f, binding, baseRevision = 7)
            f.closeOwner()

            val reopened = success(f.open())
            var seen: ByteArray? = null
            success(reopened.withSecretDraft(binding, scope(7)) { secret -> seen = secret.copyOf() })
            assertArrayEquals("the draft must come back exactly as it was typed", text, seen)
            f.closeOwner()
        }
    }

    @Test fun aMovedBaseRevisionReleasesNothing() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            val binding = UUID.randomUUID()
            val journal = success(f.open())
            stageDraft(f, binding, baseRevision = 7)

            // The record moved on underneath the draft. Returning the text here would restore it
            // onto a revision it was never written against, so nothing may be released.
            failure(VaultJournalFailure.Conflict,
                journal.withSecretDraft(binding, scope(8)) { fail("a stale draft must release nothing") })
            // The draft itself is untouched and still readable at its own base revision.
            var seen: ByteArray? = null
            success(journal.withSecretDraft(binding, scope(7)) { secret -> seen = secret.copyOf() })
            assertArrayEquals(text, seen)
            f.closeOwner()
        }
    }

    @Test fun anotherOwnersScopeReleasesNothing() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            val binding = UUID.randomUUID()
            val journal = success(f.open())
            stageDraft(f, binding, baseRevision = 7)
            failure(VaultJournalFailure.Conflict,
                journal.withSecretDraft(binding, "draft:${UUID(0, 0x5E)}:base=7".toByteArray()) {
                    fail("another owner's scope must release nothing")
                })
            f.closeOwner()
        }
    }

    @Test fun anAbsentDraftIsDistinguishableFromAnEmptyOne() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            val journal = success(f.open())
            // Never staged: a refusal, not an empty success. "Your work is gone" and "you had no
            // draft" are different sentences to show a person.
            failure(VaultJournalFailure.Conflict,
                journal.withSecretDraft(UUID.randomUUID(), scope(7)) { fail("no draft exists") })

            val empty = UUID.randomUUID()
            f.request(binding = empty, scope = scope(7), secret = ByteArray(0),
                purpose = SecretPurpose.SecretDraft, kind = SecretOperationKind.Draft)
                .use { success(f.stage(it)) }
            var seen: ByteArray? = null
            success(journal.withSecretDraft(empty, scope(7)) { secret -> seen = secret.copyOf() })
            assertEquals("an empty draft is present and empty, not absent", 0, seen!!.size)
            f.closeOwner()
        }
    }

    @Test fun aCredentialBindingIsNotReadableAsADraft() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            val journal = success(f.open())
            val provider = UUID.randomUUID()
            f.request(binding = provider).use { success(f.stage(it)) }
            // Purpose is authority, not a label: a credential must not be retrievable through
            // the draft door, whatever scope the caller offers.
            failure(VaultJournalFailure.Conflict,
                journal.withSecretDraft(provider, scope(7)) { fail("a credential is not a draft") })
            f.closeOwner()
        }
    }

    private val newer = "the text typed after".toByteArray()

    private suspend fun save(f: VaultJournalFixture, binding: UUID, operation: UUID, secret: ByteArray = text) =
        f.request(operation = operation, binding = binding, scope = scope(7), secret = secret,
            purpose = SecretPurpose.SecretDraft, kind = SecretOperationKind.Draft).use { success(f.stage(it)) }

    private suspend fun saveAgain(f: VaultJournalFixture, binding: UUID, previous: UUID, operation: UUID,
        secret: ByteArray = newer): VaultJournalResult<StagedCredential> =
        f.request(operation = operation, binding = binding, scope = scope(7), secret = secret,
            purpose = SecretPurpose.SecretDraft, kind = SecretOperationKind.Draft).use {
            checkNotNull(f.owner).restageSecretDraft(previous, it)
        }

    private suspend fun read(journal: VaultJournal, binding: UUID): ByteArray? {
        var seen: ByteArray? = null
        val result = journal.withSecretDraft(binding, scope(7)) { seen = it.copyOf() }
        return if (result is VaultJournalResult.Success) seen else null
    }

    /** The exact key and record bundle of one save, found by the operation that wrote it. */
    private fun material(f: VaultJournalFixture, operation: UUID): Pair<GenerationKey, java.io.File> = f.query { db ->
        db.prepare("SELECT keyId,recordId FROM secret_generations WHERE originOperation=?").use {
            it.bindBlob(1, VaultSql.bytes(operation)); check(it.step())
            GenerationKey(VaultSql.id(it.getBlob(0))) to java.io.File(f.directory, "records/${VaultSql.id(it.getBlob(1))}.record")
        }
    }

    private fun staged(f: VaultJournalFixture, binding: UUID): Long = f.query { db ->
        db.prepare("SELECT COUNT(*) FROM secret_generations WHERE binding=? AND state=${VaultSql.STAGED}").use {
            it.bindBlob(1, VaultSql.bytes(binding)); check(it.step()); it.getLong(0)
        }
    }

    private fun missing(f: VaultJournalFixture, key: GenerationKey): Boolean =
        (KeystoreRecords(f.context).inspect(key) as? VaultCryptoResult.Failure)?.reason == CryptoFailure.MissingKey

    @Test fun aDiscardedDraftLeavesNoKeyOrRecordAndReadsAsAbsent() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            val journal = success(f.open())
            val binding = UUID.randomUUID(); val operation = UUID.randomUUID()
            save(f, binding, operation)
            val (key, record) = material(f, operation)
            assertTrue(record.exists()); assertFalse(missing(f, key))

            success(journal.discardSecretDraft(binding, operation))
            assertTrue("the draft's key is gone", missing(f, key))
            assertFalse("the draft's record is gone", record.exists())
            assertNull("a discarded draft reads as absent", read(journal, binding))
            assertEquals("a discarded draft is no longer pending work", 0L, f.query { db ->
                db.prepare("SELECT COUNT(*) FROM secret_operations WHERE terminalResult IS NULL").use { check(it.step()); it.getLong(0) }
            })
            // A lost reply retries to the same end without a second deletion.
            success(journal.discardSecretDraft(binding, operation))
            f.closeOwner()
            assertNull(read(success(f.open()), binding))
            f.closeOwner()
        }
    }

    @Test fun aStaleDiscardIsRefusedAndTheNewerSaveSurvives() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            val journal = success(f.open())
            val binding = UUID.randomUUID(); val first = UUID.randomUUID(); val second = UUID.randomUUID()
            save(f, binding, first)
            success(saveAgain(f, binding, first, second))
            // The discard was decided against the first save; the second must not be removed by it.
            failure(VaultJournalFailure.Conflict, journal.discardSecretDraft(binding, first))
            assertArrayEquals(newer, read(journal, binding))
            assertFalse(missing(f, material(f, second).first))
            // Unknown saves and other purposes are refused through the draft door.
            failure(VaultJournalFailure.Conflict, journal.discardSecretDraft(binding, UUID.randomUUID()))
            val provider = UUID.randomUUID(); val credential = UUID.randomUUID()
            f.request(operation = credential, binding = provider).use { success(f.stage(it)) }
            failure(VaultJournalFailure.Conflict, journal.discardSecretDraft(provider, credential))
            assertFalse("a credential is never discarded as a draft", missing(f, material(f, credential).first))
            success(journal.discardSecretDraft(binding, second))
            assertNull(read(journal, binding))
            f.closeOwner()
        }
    }

    @Test fun savingAgainKeepsOneGenerationAndAnExactRetryOnlyRevalidates() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            val journal = success(f.open())
            val binding = UUID.randomUUID(); val first = UUID.randomUUID(); val second = UUID.randomUUID()
            save(f, binding, first)
            val (oldKey, oldRecord) = material(f, first)
            val saved = success(saveAgain(f, binding, first, second))
            assertFalse("diagnostics never carry draft text", saved.toString().contains("typed"))
            assertEquals("one binding, one generation", 1L, staged(f, binding))
            assertTrue(missing(f, oldKey)); assertFalse(oldRecord.exists())
            assertArrayEquals(newer, read(journal, binding))

            // The exact retry of a save whose reply was lost finds itself current and changes nothing.
            success(saveAgain(f, binding, first, second))
            assertEquals(1L, staged(f, binding))
            // The same operation with different text is a conflict, never a silent overwrite.
            failure(VaultJournalFailure.Conflict, saveAgain(f, binding, first, second, "different".toByteArray()))
            // A save decided against the superseded first save is stale and refused.
            failure(VaultJournalFailure.Conflict, saveAgain(f, binding, first, UUID.randomUUID(), "late".toByteArray()))
            assertEquals(1L, staged(f, binding))
            assertArrayEquals(newer, read(journal, binding))
            f.closeOwner()
            assertArrayEquals("the newer save survives a restart", newer, read(success(f.open()), binding))
            f.closeOwner()
        }
    }

    @Test fun anInterruptedDiscardResumesAndAnInterruptedSaveIsReportedUnsaved() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            val journal = success(f.open())
            val binding = UUID.randomUUID(); val first = UUID.randomUUID()
            save(f, binding, first)
            val (key, record) = material(f, first)
            VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.AbandonFenced) throw java.io.IOException("synthetic cut") }
            try { failure(VaultJournalFailure.OutcomeUnknown, journal.discardSecretDraft(binding, first)) }
            finally { VaultJournalProbe.callback = null }
            // Fenced is already not current: nothing can release the text while cleanup is unfinished.
            assertNull(read(journal, binding))
            success(journal.discardSecretDraft(binding, first))
            assertTrue(missing(f, key)); assertFalse(record.exists())

            // A save again cut after the old text is gone and before the new one lands is unsaved, not pretended.
            val second = UUID.randomUUID(); val third = UUID.randomUUID()
            save(f, binding, second)
            VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.AbandonCommitted) throw java.io.IOException("synthetic cut") }
            try { failure(VaultJournalFailure.OutcomeUnknown, saveAgain(f, binding, second, third)) }
            finally { VaultJournalProbe.callback = null }
            assertNull("an interrupted save again reads as absent, never as either text", read(journal, binding))
            assertEquals(0L, staged(f, binding))
            success(saveAgain(f, binding, second, third))
            assertEquals(1L, staged(f, binding))
            assertArrayEquals(newer, read(journal, binding))
            f.closeOwner()
        }
    }

    /** Where a save's receipt and its generation's provenance live: (receipt epoch, generation origin epoch). */
    private fun provenance(f: VaultJournalFixture, operation: UUID): Pair<UUID, UUID?> = f.query { db ->
        db.prepare("SELECT o.epoch,g.originEpoch FROM secret_operations o JOIN secret_generations g " +
            "ON g.generation=o.generation WHERE o.operation=?").use {
            it.bindBlob(1, VaultSql.bytes(operation)); check(it.step())
            val found = VaultSql.id(it.getBlob(0)) to (if (it.isNull(1)) null else VaultSql.id(it.getBlob(1)))
            check(!it.step()); found
        }
    }

    /** The exact draft save [operation] as it was first requested, under [epoch]. */
    private fun original(vault: UUID, epoch: UUID, binding: UUID, operation: UUID): SecretRequest =
        checkNotNull(SecretRequest.create(SecretRequestIdentity(vault, epoch, operation, binding, 0, 0,
            SecretPurpose.SecretDraft, SecretOperationKind.Draft), scope(7), text))

    /**
     * INV-383. A saved draft is the person's kept text, not work in flight: rotation proceeds around
     * it, carries its receipt across the fence, and leaves it readable, savable again and discardable.
     * A cut inside the fence leaves it wholly in the old epoch. Expiry still precedes deletion: the old
     * save retried under its own epoch is Expired, and its identity reused under the new one is Conflict.
     */
    @Test fun aSavedDraftNeitherBlocksRotationNorIsLostToIt() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            val binding = UUID.randomUUID(); val first = UUID.randomUUID(); val second = UUID.randomUUID()
            save(f, binding, first)
            val (key, record) = material(f, first)
            val before = success(checkNotNull(f.owner).status())

            VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.BeforeEpochFenceCommit) throw java.io.IOException("synthetic cut") }
            try { failure(VaultJournalFailure.OutcomeUnknown, checkNotNull(f.owner).rotateAdmissionEpoch(before.epoch)) }
            finally { VaultJournalProbe.callback = null }
            assertEquals("a cut fence moves nothing", before.epoch to before.epoch, provenance(f, first))
            val journal = success(f.reopen())
            assertArrayEquals(text, read(journal, binding))

            val after = success(journal.rotateAdmissionEpoch(before.epoch))
            assertNotEquals(before.epoch, after.epoch)
            assertEquals("the saved draft moves with the fence", after.epoch to after.epoch, provenance(f, first))
            assertArrayEquals("a saved draft survives rotation", text, read(journal, binding))
            original(before.vault, before.epoch, binding, first).use { failure(VaultJournalFailure.Expired, f.stage(it)) }
            original(before.vault, after.epoch, binding, first).use { failure(VaultJournalFailure.Conflict, f.stage(it)) }

            val retired = success(journal.retireAdmissionEpoch())
            assertFalse(retired.more); assertEquals(1L, f.count("admission_epochs"))
            assertArrayEquals("and survives its old epoch's reclamation", text, read(journal, binding))
            assertFalse(missing(f, key)); assertTrue(record.exists())

            // Still the same draft: saved again in the new epoch, stale discards refused, discardable.
            success(saveAgain(f, binding, first, second))
            assertEquals(1L, staged(f, binding)); assertArrayEquals(newer, read(journal, binding))
            assertTrue(missing(f, key)); assertFalse(record.exists())
            failure(VaultJournalFailure.Conflict, journal.discardSecretDraft(binding, first))
            assertArrayEquals(newer, read(journal, binding))
            success(journal.discardSecretDraft(binding, second))
            assertNull(read(journal, binding))
            f.closeOwner()
        }
    }

    /**
     * INV-383. A discarded save and a save replaced by saving again leave finished Draft receipts in
     * the old epoch; its reclamation handles them like any other receipt, releases the discarded
     * draft's empty binding and keeps the current save, which moved on with the fence.
     */
    @Test fun finishedDraftReceiptsAreReclaimedWithTheirEpoch() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            val journal = success(f.open())
            val gone = UUID.randomUUID(); val kept = UUID.randomUUID()
            val discarded = UUID.randomUUID(); val first = UUID.randomUUID(); val second = UUID.randomUUID()
            save(f, gone, discarded)
            success(journal.discardSecretDraft(gone, discarded))
            save(f, kept, first)
            success(saveAgain(f, kept, first, second))
            success(journal.rotateAdmissionEpoch(success(journal.status()).epoch))

            val retired = success(journal.retireAdmissionEpoch())
            assertEquals("both finished draft receipts are reclaimed", 2, retired.removedReceipts)
            assertFalse(retired.more); assertEquals(1L, f.count("admission_epochs"))
            assertEquals("only the current save's receipt remains", 1L, f.count("secret_operations"))
            assertEquals(1L, f.count("secret_generations"))
            assertEquals("the discarded draft's empty binding is released", 1L, f.count("secret_bindings"))
            assertArrayEquals(newer, read(journal, kept)); assertNull(read(journal, gone))
            save(f, gone, UUID.randomUUID())
            assertArrayEquals(text, read(journal, gone))
            f.closeOwner()
        }
    }

    /**
     * INV-383. After the equality key is lost, a saved draft is not pending work: inspection does not
     * list it, restoration proceeds around it, and the draft stays readable and savable in the restored
     * epoch, across reclamation of the lost one and a restart.
     */
    @Test fun aSavedDraftNeverBlocksKeyLossRestorationAndSurvivesIt() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            val binding = UUID.randomUUID(); val first = UUID.randomUUID(); val second = UUID.randomUUID()
            save(f, binding, first)
            val lost = success(checkNotNull(f.owner).status()).epoch
            assertTrue(KeystoreRequestMac(f.context).deleteRetired(f.epochKey()) is VaultCryptoResult.Success)
            f.closeOwner()
            failure(VaultJournalFailure.EpochKeyUnavailable, f.open())
            val journal = success(f.open(recovery = true))

            assertTrue("a saved draft is not pending work", success(journal.inspectAdmissionRecovery()).pending.isEmpty())
            val restored = success(journal.restoreAdmissionAfterKeyLoss(lost))
            assertNotEquals(lost, restored.epoch)
            assertEquals(restored.epoch to restored.epoch, provenance(f, first))
            assertArrayEquals("a saved draft survives restoration", text, read(journal, binding))
            assertFalse(success(journal.retireAdmissionEpoch()).more)
            assertArrayEquals(text, read(journal, binding))

            success(saveAgain(f, binding, first, second))
            assertArrayEquals(newer, read(journal, binding))
            f.closeOwner()
            assertArrayEquals("the newer save survives a restart", newer, read(success(f.open()), binding))
            f.closeOwner()
        }
    }

    @Test fun theDraftBudgetIsStillSeparateFromCredentials() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            val journal = success(f.open())
            val binding = UUID.randomUUID()
            stageDraft(f, binding, baseRevision = 1)
            assertTrue(journal.withSecretDraft(binding, scope(1)) { } is VaultJournalResult.Success)
            f.closeOwner()
        }
    }
}
