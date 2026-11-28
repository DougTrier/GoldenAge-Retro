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
import android.system.Os
import android.system.OsConstants
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*

/** Actual process termination and independent semantic recovery, never an injected exception. */
internal class JournalProcessDeath(private val trace: (String) -> Unit) {
    suspend fun run(request: JournalDeathRequest) {
        if (request.recoveryReplacement) { RecoveryReplacementProcessDeath(trace).run(request); return }
        if (request.secretDraft) { SecretDraftProcessDeath(trace).run(request); return }
        if (request.draftCarry) { DraftCarryProcessDeath(trace).run(request); return }
        if (request.genesis) { VaultGenesisProcessDeath(trace).run(request); return }
        if (request.phasePublication) { VaultPhaseProcessDeath(trace).run(request); return }
        if (request.preparation) { VaultPreparationProcessDeath(trace).run(request); return }
        if (request.seedExperiment) { VaultSeedProcessDeath(trace).run(request); return }
        if (request.allocation) { VaultAllocationProcessDeath(trace).run(request); return }
        if (request.publication) { VaultIntentProcessDeath(trace).run(request); return }
        if (request.archive) { VaultArchiveProcessDeath(trace).run(request); return }
        if (request.keyBudget) { KeyBudgetProcessDeath(trace).run(request); return }
        if (request.admissionRestoration) { AdmissionRestorationProcessDeath(trace).run(request); return }
        if (request.lostAdmission) { LostAdmissionProcessDeath(trace).run(request); return }
        if (request.bootstrapRecovery) { BootstrapRecoveryProcessDeath(trace).run(request); return }
        if (request.forgetReclamation) { ProviderForgetReclamationProcessDeath(trace).run(request); return }
        if (request.providerForget) { ProviderForgetProcessDeath(trace).run(request); return }
        if (request.revisionMigration) { VaultRevisionProcessDeath(trace).run(request); return }
        if (request.providerReplacement) { ProviderReplacementProcessDeath(trace).run(request); return }
        if (request.providerLease) { ProviderLeaseProcessDeath(trace).run(request); return }
        if (request.providerRetirement) { ProviderRetirementProcessDeath(trace).run(request); return }
        if (request.providerActivation || request.providerBinding || request.providerAbandonment) {
            ProviderProcessDeath(trace).run(request); return
        }
        val fixture = VaultJournalFixture(request.session, create = request.phase == "kill")
        if (request.phase == "kill") kill(fixture, request) else {
            verify(fixture, request)
            fixture.close() // Only successful verification authorizes this exact synthetic cleanup.
        }
    }

    private suspend fun kill(f: VaultJournalFixture, request: JournalDeathRequest) {
        val marker = File(f.sandbox, "death.json")
        check(!marker.exists())
        var policy: VaultWriterPolicy? = null
        var maintenance: JSONObject? = null
        fun terminate() {
            val actual = checkNotNull(policy)
            check(actual.synchronous == 2L && actual.foreignKeys == 1L && actual.journal == "wal")
            val data = snapshot(f).put("format", 1).put("session", request.session.toString())
                .put("cut", request.cut).put("pid", Process.myPid()).put("reached", true)
                .put("synchronous", actual.synchronous).put("foreignKeys", actual.foreignKeys)
                .put("journal", actual.journal).put("sqlite", actual.sqlite)
            maintenance?.let { data.put("maintenance", it) }
            writeMarker(marker, data)
            trace("CUT_REACHED session=${request.session} cut=${request.cut} pid=${Process.myPid()}")
            Process.killProcess(Process.myPid())
            error("Process kill returned")
        }
        fun arm() {
            VaultJournalProbe.callback = { step, observed ->
                if (observed != null) policy = observed
                if (step.name == request.cut) terminate()
            }
            VaultFileProbe.callback = { step -> if (step.name == request.cut) terminate() }
        }
        if (request.bootstrap) arm()
        success(f.open())
        if (request.epochMaintenance || request.epochRepair) {
            subject(f, request).use { operation ->
                VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.OperationReserved) throw IOException("synthetic setup") }
                failure(VaultJournalFailure.OutcomeUnknown, f.stage(operation)); VaultJournalProbe.callback = null
                success(f.owner!!.abandonReservation(operation))
                maintenance = JSONObject().put("oldEpoch", operation.identity.epoch).put("oldKey", epochKey(f, 2).id)
                if (request.epochRepair) {
                    VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.EpochReserved) throw IOException("synthetic preparation") }
                    failure(VaultJournalFailure.OutcomeUnknown, f.owner!!.rotateAdmissionEpoch(operation.identity.epoch))
                    VaultJournalProbe.callback = null
                    val candidate = checkNotNull(success(f.owner!!.inspectEpochPreparation()).candidate)
                    maintenance!!.put("repairCandidate", candidate).put("repairKey", epochKey(f, 1).id)
                    arm()
                    assertEquals(VaultEpochRepair.Repaired, success(f.owner!!.repairEpochPreparation(operation.identity.epoch, candidate)))
                    if (request.cut == "AfterEpochRepairReply") terminate()
                    error("Repair boundary was not reached")
                }
                if (request.cut !in JournalDeathRequest.rotationCuts) success(f.owner!!.rotateAdmissionEpoch(operation.identity.epoch))
                arm()
                if (request.cut in JournalDeathRequest.rotationCuts) success(f.owner!!.rotateAdmissionEpoch(operation.identity.epoch))
                else success(f.owner!!.retireAdmissionEpoch())
                if (request.cut in setOf("AfterEpochRotationReply", "AfterEpochRetirementReply")) terminate()
            }
            error("Epoch boundary was not reached")
        }
        if (!request.bootstrap) {
            subject(f, request).use { operation ->
                if (request.abandon) {
                    VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.BeforeStageCommit) throw IOException("synthetic preparation") }
                    failure(VaultJournalFailure.OutcomeUnknown, f.stage(operation))
                    arm()
                    success(f.owner!!.abandonReservation(operation))
                    if (request.cut == "AfterAbandonReply") terminate()
                } else {
                    arm()
                    success(f.stage(operation))
                    if (request.cut == "AfterStagedReply") terminate()
                }
            }
        }
        error("Selected boundary was not reached")
    }

    private suspend fun verify(f: VaultJournalFixture, request: JournalDeathRequest) {
        val evidence = readMarker(File(f.sandbox, "death.json"))
        check(evidence.getInt("format") == 1 && evidence.getBoolean("reached"))
        check(evidence.getString("session") == request.session.toString() && evidence.getString("cut") == request.cut)
        check(evidence.getInt("pid") != Process.myPid())
        check(evidence.getLong("synchronous") == 2L && evidence.getLong("foreignKeys") == 1L && evidence.getString("journal") == "wal")
        val before = snapshot(f)
        assertEquals(evidence.toStringWithoutEvidence(), before.toString())
        when {
            request.bootstrap -> verifyBootstrap(f, request, evidence)
            request.epochRepair -> verifyRepair(f, request, evidence)
            request.epochMaintenance -> verifyEpoch(f, request, evidence)
            request.abandon -> verifyAbandonment(f, request, evidence)
            else -> verifyStage(f, request, evidence)
        }
        trace("RECOVERED session=${request.session} cut=${request.cut} killedPid=${evidence.getInt("pid")} freshPid=${Process.myPid()}")
    }

    private suspend fun verifyBootstrap(f: VaultJournalFixture, request: JournalDeathRequest, evidence: JSONObject) {
        val anchor = File(f.directory, "journal.anchor").readBytes()
        when (request.cut) {
            "BeforeBootstrapCommit" -> {
                failure(VaultJournalFailure.RecoveryRequired, f.open())
                assertEquals(0L, f.count("admission_epochs"))
            }
            "BootstrapReserved" -> {
                failure(VaultJournalFailure.EpochKeyUnavailable, f.open())
                val state = KeystoreRequestMac(f.context).inspect(f.epochKey()) as VaultCryptoResult.Failure
                assertEquals(CryptoFailure.MissingKey, state.reason)
            }
            else -> {
                success(f.open())
                assertEquals(evidence.getString("epochKey"), f.epochKey().id.toString())
                assertEquals(1L, f.count("admission_epochs"))
            }
        }
        assertEquals(0L, f.count("secret_operations"))
        assertArrayEquals(anchor, File(f.directory, "journal.anchor").readBytes())
    }

    private suspend fun verifyStage(f: VaultJournalFixture, request: JournalDeathRequest, evidence: JSONObject) {
        success(f.open())
        val noReservation = request.cut == "BeforeReservationCommit"
        assertEquals(if (noReservation) 0L else 1L, f.count("secret_operations"))
        subject(f, request).use { operation ->
            when (request.cut) {
                "OperationReserved" -> {
                    failure(VaultJournalFailure.ReauthenticationRequired, f.stage(operation))
                    assertEquals(CryptoFailure.MissingKey,
                        (KeystoreRecords(f.context).inspect(f.generationKey()) as VaultCryptoResult.Failure).reason)
                }
                "PendingCreated", "PartialWritten" -> failure(VaultJournalFailure.RecoveryRequired, f.stage(operation))
                else -> {
                    val first = success(f.stage(operation))
                    if (!noReservation) assertEquals(evidence.getString("generation"), first.context.generation.toString())
                    val bytes = f.record().readBytes()
                    if (evidence.has("cipherHash")) assertEquals(evidence.getString("cipherHash"), digest(bytes))
                    val revision = success(f.owner!!.status()).revision
                    assertEquals(first.context.generation, success(f.stage(operation)).context.generation)
                    assertArrayEquals(bytes, f.record().readBytes())
                    assertEquals(revision, success(f.owner!!.status()).revision)
                    SecretRequest.create(operation.identity, scope, byteArrayOf(99))!!.use {
                        failure(VaultJournalFailure.Conflict, f.stage(it))
                    }
                    f.query { db -> db.prepare("SELECT phase,ordinaryReferenceReceipt,terminalResult FROM secret_operations").use {
                        check(it.step()); assertEquals(2L, it.getLong(0)); assertTrue(it.isNull(1)); assertTrue(it.isNull(2))
                    } }
                }
            }
        }
        assertEquals(1L, f.count("secret_operations"))
        assertEquals(1L, f.count("secret_generations"))
        if (!noReservation) assertEquals(evidence.getString("generationKey"), f.generationKey().id.toString())
        if (request.cut in setOf("PendingCreated", "PartialWritten", "OperationReserved")) {
            assertEquals(evidence.toStringWithoutEvidence(), snapshot(f).toString())
        }
        f.query { db -> db.prepare("SELECT currentGeneration,bindingRevision FROM secret_bindings").use {
            check(it.step()); assertTrue(it.isNull(0)); assertEquals(0L, it.getLong(1))
        } }
    }

    private suspend fun subject(f: VaultJournalFixture, request: JournalDeathRequest): SecretRequest = f.request(
        operation = id(request.session, "operation"), binding = id(request.session, "binding"), scope = scope, secret = secret,
    )

    private suspend fun verifyAbandonment(f: VaultJournalFixture, request: JournalDeathRequest, evidence: JSONObject) {
        success(f.open())
        subject(f, request).use { operation ->
            if (request.cut != "BeforeAbandonFenceCommit") failure(VaultJournalFailure.Revoked, f.stage(operation))
            success(f.owner!!.abandonReservation(operation))
            failure(VaultJournalFailure.Revoked, f.stage(operation))
            val revision = success(f.owner!!.status()).revision
            success(f.owner!!.abandonReservation(operation))
            assertEquals(revision, success(f.owner!!.status()).revision)
        }
        assertEquals(evidence.getString("generation"), f.generationId().toString())
        assertEquals(evidence.getString("generationKey"), f.generationKey().id.toString())
        assertEquals(1L, f.count("secret_generations")); assertEquals(1L, f.count("secret_operations"))
        assertEquals(CryptoFailure.MissingKey, (KeystoreRecords(f.context).inspect(f.generationKey()) as VaultCryptoResult.Failure).reason)
        assertFalse(f.record().parentFile!!.exists())
        assertFalse(File(f.record().parentFile!!.path.replace(".record", ".pending")).exists())
        f.query { db -> db.prepare("SELECT phase,terminalResult FROM secret_operations").use {
            check(it.step()); assertEquals(6L, it.getLong(0)); assertEquals(1L, it.getLong(1))
        } }
        f.query { db -> db.prepare("SELECT currentGeneration,bindingRevision FROM secret_bindings").use {
            check(it.step()); assertTrue(it.isNull(0)); assertEquals(0L, it.getLong(1))
        } }
    }

    private suspend fun verifyEpoch(f: VaultJournalFixture, request: JournalDeathRequest, evidence: JSONObject) {
        success(f.open())
        val initial = evidence.getJSONObject("maintenance")
        val oldEpoch = UUID.fromString(initial.getString("oldEpoch"))
        val oldKey = EpochKey(UUID.fromString(initial.getString("oldKey")))
        val current = success(f.owner!!.status())
        SecretRequest.create(SecretRequestIdentity(current.vault, oldEpoch, id(request.session, "operation"),
            id(request.session, "binding"), 0, 0, SecretPurpose.ProviderCredential, SecretOperationKind.Put), scope, secret)!!.use { old ->
            if (request.cut == "EpochReserved") {
                val reserved = epochKey(f, 1)
                failure(VaultJournalFailure.EpochKeyUnavailable, f.owner!!.rotateAdmissionEpoch(oldEpoch))
                assertEquals(CryptoFailure.MissingKey, (KeystoreRequestMac(f.context).inspect(reserved) as VaultCryptoResult.Failure).reason)
                assertEquals(reserved.id, epochKey(f, 1).id)
                f.request().use { failure(VaultJournalFailure.Busy, f.stage(it)) }
                failure(VaultJournalFailure.Revoked, f.stage(old))
                return
            }
            if (current.epoch == oldEpoch) {
                val reserved = if (request.cut == "BeforeEpochReservationCommit") null else epochKey(f, 1)
                success(f.owner!!.rotateAdmissionEpoch(oldEpoch))
                if (reserved != null) assertEquals(reserved.id, epochKey(f, 2).id)
            } else failure(VaultJournalFailure.Expired, f.owner!!.rotateAdmissionEpoch(oldEpoch))
            val successor = success(f.owner!!.status())
            assertNotEquals(oldEpoch, successor.epoch)
            failure(VaultJournalFailure.Expired, f.stage(old))
            success(f.owner!!.retireAdmissionEpoch())
            assertEquals(1L, f.count("admission_epochs"))
            for (table in listOf("secret_operations", "secret_generations")) assertEquals(0L, f.count(table))
            assertEquals(1L, f.count("secret_bindings")) // Retained until actual ordinary absence is established.
            assertEquals(CryptoFailure.MissingKey, (KeystoreRequestMac(f.context).inspect(oldKey) as VaultCryptoResult.Failure).reason)
            assertEquals(successor.epoch, success(f.owner!!.status()).epoch)
            failure(VaultJournalFailure.Expired, f.stage(old))
        }
    }

    private suspend fun verifyRepair(f: VaultJournalFixture, request: JournalDeathRequest, evidence: JSONObject) {
        success(f.open())
        val initial = evidence.getJSONObject("maintenance")
        val current = UUID.fromString(initial.getString("oldEpoch"))
        val candidate = UUID.fromString(initial.getString("repairCandidate"))
        val currentKey = EpochKey(UUID.fromString(initial.getString("oldKey")))
        val retiredKey = EpochKey(UUID.fromString(initial.getString("repairKey")))
        assertEquals(current, success(f.owner!!.status()).epoch)
        assertEquals(currentKey.id, epochKey(f, 2).id)
        val inspection = success(f.owner!!.inspectEpochPreparation())
        val completed = request.cut in setOf("EpochRepairCommitted", "AfterEpochRepairReply")
        assertEquals(if (completed) null else candidate, inspection.candidate)
        assertEquals(!completed && request.cut != "BeforeEpochRepairFenceCommit", inspection.repairing)
        if (!completed) f.request().use { failure(VaultJournalFailure.Busy, f.stage(it)) }
        val expected = if (completed) VaultEpochRepair.NoPreparation else VaultEpochRepair.Repaired
        assertEquals(expected, success(f.owner!!.repairEpochPreparation(current, candidate)))
        assertEquals(current, success(f.owner!!.status()).epoch)
        assertEquals(1L, f.count("admission_epochs"))
        assertTrue(KeystoreRequestMac(f.context).inspect(currentKey) is VaultCryptoResult.Success)
        assertEquals(CryptoFailure.MissingKey, (KeystoreRequestMac(f.context).inspect(retiredKey) as VaultCryptoResult.Failure).reason)
        val after = snapshot(f)
        for (name in listOf("nextOrdinal", "retiredThrough", "generationState")) {
            assertEquals(evidence.getLong(name), after.getLong(name))
        }
        for (name in listOf("generation", "generationKey", "record")) assertEquals(evidence.getString(name), after.getString(name))
        assertEquals(evidence.getBoolean("bundleExists"), after.getBoolean("bundleExists"))
        for (table in listOf("secret_operations", "secret_generations", "secret_bindings")) assertEquals(1L, f.count(table))
        subject(f, request).use { failure(VaultJournalFailure.Revoked, f.stage(it)) }
        f.query { db -> db.prepare("SELECT currentGeneration,bindingRevision FROM secret_bindings").use {
            check(it.step()); assertTrue(it.isNull(0)); assertEquals(0L, it.getLong(1))
        } }
        val revision = success(f.owner!!.status()).revision
        assertEquals(VaultEpochRepair.NoPreparation, success(f.owner!!.repairEpochPreparation(current, candidate)))
        assertEquals(revision, success(f.owner!!.status()).revision)
        f.request().use { success(f.stage(it)) }
    }

    private fun epochKey(f: VaultJournalFixture, state: Int): EpochKey = f.query { db ->
        db.prepare("SELECT keyId FROM admission_epochs WHERE state=?").use {
            it.bindLong(1, state.toLong()); check(it.step()); EpochKey(VaultSql.id(it.getBlob(0)))
        }
    }

    /** Read committed opaque metadata only; never copy a plaintext request into the marker. */
    private fun snapshot(f: VaultJournalFixture): JSONObject {
        val data = JSONObject()
        f.query { db ->
            db.prepare("SELECT vaultId,admissionEpoch,revision,nextOrdinal,retiredThrough FROM vault_meta WHERE id=1").use {
                if (it.step()) data.put("vault", VaultSql.id(it.getBlob(0))).put("epoch", VaultSql.id(it.getBlob(1))).put("revision", it.getLong(2))
                    .put("nextOrdinal", it.getLong(3)).put("retiredThrough", it.getLong(4))
            }
            db.prepare("SELECT keyId,state FROM admission_epochs ORDER BY ordinal").use {
                if (it.step()) data.put("epochKey", VaultSql.id(it.getBlob(0))).put("epochState", it.getLong(1))
            }
            db.prepare("SELECT epoch,keyId,state,ordinal FROM admission_epochs ORDER BY ordinal").use {
                val rows = JSONArray()
                while (it.step()) {
                    check(rows.length() < 4)
                    rows.put(JSONObject().put("epoch", VaultSql.id(it.getBlob(0))).put("key", VaultSql.id(it.getBlob(1)))
                        .put("state", it.getLong(2)).put("ordinal", it.getLong(3)))
                }
                data.put("epochRows", rows)
            }
            db.prepare("SELECT generation,keyId,recordId,state FROM secret_generations").use {
                if (it.step()) {
                    data.put("generation", VaultSql.id(it.getBlob(0))).put("generationKey", VaultSql.id(it.getBlob(1)))
                        .put("record", VaultSql.id(it.getBlob(2))).put("generationState", it.getLong(3))
                    val record = data.getString("record")
                    val final = File(f.directory, "records/$record.record/envelope.bin")
                    val pending = File(f.directory, "records/$record.pending/envelope.bin")
                    val file = if (final.exists()) final else pending
                    data.put("bundleExists", file.parentFile!!.exists())
                    if (file.exists()) {
                        check(file.length() <= SecretEnvelope.MAX_ENVELOPE)
                        data.put("cipherHash", digest(file.readBytes()))
                    }
                }
            }
        }
        return data
    }

    private fun JSONObject.toStringWithoutEvidence(): String {
        val copy = JSONObject(toString())
        for (name in listOf("format", "session", "cut", "pid", "reached", "synchronous", "foreignKeys", "journal", "sqlite", "maintenance")) copy.remove(name)
        return copy.toString()
    }

    private fun writeMarker(file: File, data: JSONObject) {
        val bytes = data.toString().toByteArray(Charsets.UTF_8)
        check(bytes.size <= 8192)
        val fd = Os.open(file.path, OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_WRONLY or OsConstants.O_NOFOLLOW, 384)
        FileOutputStream(fd).use { it.write(bytes); it.fd.sync() }
    }

    private fun readMarker(file: File): JSONObject {
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
        return FileInputStream(fd).use { input ->
            val stat = Os.fstat(fd)
            check(OsConstants.S_ISREG(stat.st_mode) && stat.st_uid == Process.myUid() && stat.st_nlink == 1L && stat.st_size in 1..8192)
            val bytes = ByteArray(stat.st_size.toInt())
            var offset = 0
            while (offset < bytes.size) { val count = input.read(bytes, offset, bytes.size - offset); check(count > 0); offset += count }
            check(input.read() == -1)
            JSONObject(bytes.toString(Charsets.UTF_8))
        }
    }

    companion object {
        private val scope = "process-death-synthetic-scope".toByteArray()
        private val secret = "process-death-synthetic-secret".toByteArray()
        private fun id(session: UUID, role: String) = UUID.nameUUIDFromBytes("$session/$role".toByteArray(Charsets.UTF_8))
        private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
