/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.os.Process
import com.goldenageretro.security.DraftDeathFixture.absent
import com.goldenageretro.security.DraftDeathFixture.currentEpoch
import com.goldenageretro.security.DraftDeathFixture.digest
import com.goldenageretro.security.DraftDeathFixture.durable
import com.goldenageretro.security.DraftDeathFixture.id
import com.goldenageretro.security.DraftDeathFixture.ordinary
import com.goldenageretro.security.DraftDeathFixture.provenance
import com.goldenageretro.security.DraftDeathFixture.read
import com.goldenageretro.security.DraftDeathFixture.save
import com.goldenageretro.security.DraftDeathFixture.saveAgain
import com.goldenageretro.security.DraftDeathFixture.staged
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import com.goldenageretro.security.VaultRevisionFixtures.activate
import java.io.File
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*

/**
 * Actual process termination while an admission epoch rotates, retires or is restored after key
 * loss with saved drafts present (INV-383 carry; IMP-17.01, baseline 528).
 *
 * The carry moves each saved draft's receipt and its generation's provenance inside the rotation
 * fence. At every cut each saved draft must be wholly in one epoch — the current one — never split
 * across the fence; the drafts stay readable, an active provider credential and its ordinary row
 * stay exactly as they were, and finishing the maintenance through the same public calls (the
 * explicit recovery coordinator for key loss) happens exactly once.
 */
internal class DraftCarryProcessDeath(private val trace: (String) -> Unit) {
    suspend fun run(request: JournalDeathRequest) {
        val f = ProviderActivationFixture(request.session, create = request.phase == "kill")
        if (request.phase == "kill") kill(f, request) else { verify(f, request); f.finish(passed = true) }
    }

    private enum class Family { Rotation, Retirement, Restore }

    private class Ids(session: UUID) {
        val provider = id(session, "provider")
        val kept = id(session, "kept"); val keptFirst = id(session, "kept-first"); val keptSecond = id(session, "kept-second")
        val keptThird = id(session, "kept-third")
        val gone = id(session, "gone"); val goneSave = id(session, "gone-save")
        val other = id(session, "other"); val otherSave = id(session, "other-save")
    }

    private fun family(request: JournalDeathRequest) = when {
        request.cut.startsWith(RESTORE) -> Family.Restore
        request.cut.removePrefix(CARRY) in retirementSteps -> Family.Retirement
        else -> Family.Rotation
    }
    private fun step(request: JournalDeathRequest) = request.cut.removePrefix(if (request.cut.startsWith(RESTORE)) RESTORE else CARRY)

    private suspend fun kill(f: ProviderActivationFixture, request: JournalDeathRequest) {
        val ids = Ids(request.session); val v = f.vault
        success(v.open())
        activate(f, f.configuration(id = ids.provider, enabled = true))
        // One draft saved and saved again, one saved and discarded, one saved: two saved drafts to carry,
        // two finished draft receipts and the active credential's receipt left for the old epoch.
        save(v, ids.kept, ids.keptFirst, OLD); success(saveAgain(v, ids.kept, ids.keptFirst, ids.keptSecond, KEPT))
        save(v, ids.gone, ids.goneSave, OLD); success(f.owner.discardSecretDraft(ids.gone, ids.goneSave))
        save(v, ids.other, ids.otherSave, OTHER)
        val old = success(f.owner.status()).epoch
        val oldKey = v.epochKey()
        val family = family(request)
        if (family == Family.Retirement) success(f.owner.rotateAdmissionEpoch(old))
        if (family == Family.Restore) {
            assertTrue(KeystoreRequestMac(v.context).deleteRetired(oldKey) is VaultCryptoResult.Success)
            v.closeOwner()
            failure(VaultJournalFailure.EpochKeyUnavailable, v.open())
            success(v.open(recovery = true))
        }
        val marker = JSONObject().put("format", 1).put("session", request.session.toString()).put("cut", request.cut)
            .put("oldEpoch", old.toString()).put("oldKey", oldKey.id.toString()).put("ordinary", ordinary(f.ordinary, ids.provider))
        val step = step(request)
        var policy: VaultWriterPolicy? = null
        fun terminate() {
            val actual = checkNotNull(policy)
            check(actual.synchronous == 2L && actual.foreignKeys == 1L && actual.journal == "wal")
            marker.put("pid", Process.myPid()).put("synchronous", actual.synchronous).put("foreignKeys", actual.foreignKeys)
                .put("journal", actual.journal).put("durable", digest(durable(v)))
            DraftDeathFixture.writeMarker(File(v.sandbox, MARKER), marker)
            trace("CUT_REACHED session=${request.session} cut=${request.cut} pid=${Process.myPid()}")
            Process.killProcess(Process.myPid()); error("Process kill returned")
        }
        VaultJournalProbe.callback = { reached, observed ->
            if (reached == VaultJournalStep.WriterQualified) policy = checkNotNull(observed)
            if (reached.name == step) terminate()
        }
        when (family) {
            Family.Rotation -> success(f.owner.rotateAdmissionEpoch(old))
            Family.Retirement -> success(f.owner.retireAdmissionEpoch(f.ordinary))
            Family.Restore -> success(VaultRecoveryCoordinator.restoreAdmission(f.owner, f.ordinary))
        }
        if (step.startsWith("After")) terminate()
        error("Carry boundary not reached: ${request.cut}")
    }

    private suspend fun verify(f: ProviderActivationFixture, request: JournalDeathRequest) {
        val ids = Ids(request.session); val v = f.vault
        val marker = DraftDeathFixture.readMarker(File(v.sandbox, MARKER))
        DraftDeathFixture.checkMarker(marker, request)
        assertEquals("a fresh process finds exactly the last committed state", marker.getString("durable"), digest(durable(v)))
        val old = UUID.fromString(marker.getString("oldEpoch"))
        val family = family(request); val step = step(request)
        val fenced = family == Family.Retirement || step == "EpochFenced" || step == "AfterEpochRotationReply"

        // Each saved draft is wholly in the current epoch: the fence carried both or neither.
        val current = currentEpoch(v)
        if (fenced) assertNotEquals(old, current) else assertEquals(old, current)
        for (save in listOf(ids.keptSecond, ids.otherSave)) assertEquals("never split across the fence", current to current, provenance(v, save))
        if (family == Family.Retirement) {
            val committed = step == "RetirementBatchCommitted" || step == "AfterEpochRetirementReply"
            assertEquals(if (committed) 1L else 2L, v.count("admission_epochs"))
        }

        val journal = if (family == Family.Restore) finishRestore(f, old, fenced) else finishRotation(f, old, step, fenced)
        val successor = success(journal.status()).epoch
        assertNotEquals(old, successor)
        for (save in listOf(ids.keptSecond, ids.otherSave)) assertEquals("saved drafts move with the fence", successor to successor, provenance(v, save))
        assertArrayEquals(KEPT, read(journal, ids.kept)); assertArrayEquals(OTHER, read(journal, ids.other)); absent(journal, ids.gone)
        // Expiry still precedes deletion: the old save under its own epoch is Expired, under the new one a Conflict.
        val vault = success(journal.status()).vault
        original(vault, old, ids).use { failure(VaultJournalFailure.Expired, v.stage(it)) }
        original(vault, successor, ids).use { failure(VaultJournalFailure.Conflict, v.stage(it)) }

        // The old epoch's finished receipts are reclaimed exactly once; the carried drafts are not among them.
        val reclaimedAlready = family == Family.Retirement && (step == "RetirementBatchCommitted" || step == "AfterEpochRetirementReply")
        val retired = success(journal.retireAdmissionEpoch(f.ordinary))
        assertFalse(retired.more)
        assertEquals(if (reclaimedAlready) 0 else 3, retired.removedReceipts)
        val settled = durable(v)
        assertEquals(0, success(journal.retireAdmissionEpoch(f.ordinary)).removedReceipts); assertEquals(settled, durable(v))
        assertEquals(1L, v.count("admission_epochs")); assertEquals(2L, v.count("secret_operations"))
        assertEquals(3L, v.count("secret_generations")); assertEquals(3L, v.count("secret_bindings"))
        assertEquals(CryptoFailure.MissingKey, (KeystoreRequestMac(v.context).inspect(
            EpochKey(UUID.fromString(marker.getString("oldKey")))) as VaultCryptoResult.Failure).reason)

        // The active credential and its ordinary row are exactly as they were.
        assertEquals(marker.getString("ordinary"), ordinary(f.ordinary, ids.provider))
        val reference = checkNotNull(f.ordinary.read(ids.provider).record?.reference)
        success(journal.withProviderSecret(f.ordinary, ids.provider, reference) { _, bytes -> assertArrayEquals(CANARY, bytes) })

        // Still the same drafts: saved again in the new epoch, a stale discard refused, discardable.
        success(saveAgain(v, ids.kept, ids.keptSecond, ids.keptThird, NEWER))
        assertArrayEquals(NEWER, read(journal, ids.kept)); assertEquals(1L, staged(v, ids.kept))
        failure(VaultJournalFailure.Conflict, journal.discardSecretDraft(ids.kept, ids.keptSecond))
        success(journal.discardSecretDraft(ids.other, ids.otherSave)); absent(journal, ids.other)
        v.closeOwner()
        val reopened = success(v.open())
        assertArrayEquals(NEWER, read(reopened, ids.kept)); absent(reopened, ids.other); absent(reopened, ids.gone)
        v.closeOwner()
        trace("RECOVERED session=${request.session} cut=${request.cut} killedPid=${marker.getInt("pid")} freshPid=${Process.myPid()} " +
            "draftsWhollyInOneEpoch=true draftsKept=true credentialKept=true exactlyOnce=true")
    }

    private suspend fun finishRotation(f: ProviderActivationFixture, old: UUID, step: String, fenced: Boolean): VaultJournal {
        val journal = success(f.vault.open())
        if (!fenced) {
            if (step == "EpochReserved") {
                // The successor's alias was never created: rotation refuses, and the never-admitted
                // successor is repaired away before rotation runs again.
                failure(VaultJournalFailure.EpochKeyUnavailable, journal.rotateAdmissionEpoch(old))
                val candidate = checkNotNull(success(journal.inspectEpochPreparation()).candidate)
                assertEquals(VaultEpochRepair.Repaired, success(journal.repairEpochPreparation(old, candidate)))
            }
            success(journal.rotateAdmissionEpoch(old))
        }
        failure(VaultJournalFailure.Expired, journal.rotateAdmissionEpoch(old))
        return journal
    }

    /** Key loss is finished by the person's explicit recovery, never by startup; a healthy owner is left alone. */
    private suspend fun finishRestore(f: ProviderActivationFixture, old: UUID, fenced: Boolean): VaultJournal {
        val v = f.vault
        if (!fenced) {
            failure(VaultJournalFailure.EpochKeyUnavailable, v.open())
            val owner = success(v.open(recovery = true))
            success(VaultRecoveryCoordinator.restoreAdmission(owner, f.ordinary))
            v.closeOwner()
        }
        val journal = success(v.open())
        val revision = success(journal.status()).revision
        assertEquals("asking again restores nothing twice", revision,
            success(VaultRecoveryCoordinator.restoreAdmission(journal, f.ordinary)).revision)
        failure(VaultJournalFailure.Expired, journal.restoreAdmissionAfterKeyLoss(old))
        return journal
    }

    /** The kept draft's carried save exactly as it was first requested, under [epoch]. */
    private fun original(vault: UUID, epoch: UUID, ids: Ids): SecretRequest =
        checkNotNull(SecretRequest.create(SecretRequestIdentity(vault, epoch, ids.keptSecond, ids.kept, 0, 0,
            SecretPurpose.SecretDraft, SecretOperationKind.Draft), DraftDeathFixture.scope, KEPT))

    companion object {
        private const val CARRY = "DraftCarry"
        private const val RESTORE = "DraftCarryRestore"
        private const val MARKER = "draft-carry-death.json"
        private val OLD = "draft text replaced or discarded".toByteArray()
        private val KEPT = "a saved draft carried".toByteArray()
        private val OTHER = "a second saved draft".toByteArray()
        private val NEWER = "saved again after the carry".toByteArray()
        private val CANARY = "synthetic-secret-canary".toByteArray()

        private val retirementSteps = setOf("RetirementKeyDeleted", "BeforeRetirementBatchCommit",
            "RetirementBatchCommitted", "AfterEpochRetirementReply")

        val cuts: Set<String> = JournalDeathRequest.rotationCuts.map { "$CARRY$it" }.toSet() +
            retirementSteps.map { "$CARRY$it" } + JournalDeathRequest.rotationCuts.map { "$RESTORE$it" }
    }
}
