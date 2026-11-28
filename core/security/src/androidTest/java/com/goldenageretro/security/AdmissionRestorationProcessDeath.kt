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
import com.goldenageretro.persistence.ProviderCredentialReference
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import com.goldenageretro.security.VaultRevisionFixtures.activate
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*

/** Fresh-process state and key oracles for explicit restoration, successor repair and expired history. */
internal class AdmissionRestorationProcessDeath(private val trace: (String) -> Unit) {
    suspend fun run(request: JournalDeathRequest) {
        val f = ProviderActivationFixture(request.session, create = request.phase == "kill")
        if (request.phase == "kill") kill(f, request) else { verify(f, request); f.finish(passed = true) }
    }
    private fun step(request: JournalDeathRequest) = request.cut.removePrefix("AdmissionRecovery")
    private fun repair(request: JournalDeathRequest) = step(request) in JournalDeathRequest.repairCuts
    private fun retire(request: JournalDeathRequest) = step(request) in JournalDeathRequest.epochCuts &&
        step(request) !in JournalDeathRequest.rotationCuts

    private suspend fun kill(f: ProviderActivationFixture, request: JournalDeathRequest) {
        success(f.vault.open())
        val config = f.configuration(enabled = true); val ref = activate(f, config)
        val old = success(f.owner.status()).epoch
        val oldMac = EpochKey(UUID.fromString(snapshot(f).getString("currentKey")))
        f.request(f.configuration()).use { abandoned ->
            VaultJournalProbe.callback = { reached, _ -> if (reached == VaultJournalStep.OperationReserved) throw IOException("synthetic reserve") }
            failure(VaultJournalFailure.OutcomeUnknown, f.vault.stage(abandoned)); VaultJournalProbe.callback = null
            assertTrue(KeystoreRequestMac(f.vault.context).deleteRetired(oldMac) is VaultCryptoResult.Success)
            success(f.owner.abandonReservationAfterKeyLoss(old, abandoned.identity.operation))
        }
        var candidate: UUID? = null
        if (repair(request)) {
            VaultJournalProbe.callback = { reached, _ -> if (reached == VaultJournalStep.EpochReserved) throw IOException("synthetic missing successor") }
            failure(VaultJournalFailure.OutcomeUnknown, f.owner.restoreAdmissionAfterKeyLoss(old)); VaultJournalProbe.callback = null
            candidate = checkNotNull(success(f.owner.inspectEpochPreparation()).candidate)
        } else if (retire(request)) success(f.owner.restoreAdmissionAfterKeyLoss(old))
        val marker = JSONObject().put("session", request.session).put("cut", request.cut).put("oldEpoch", old)
            .put("oldMac", oldMac.id).put("candidate", candidate?.toString() ?: "").put("before", snapshot(f))
            .put("provider", config.providerId).put("generation", ref.generation).put("vault", ref.vault)
            .put("ordinary", ordinary(f, config.providerId)).put("material", material(f, ref.generation))
            .put("retained", retained(f))
        var policy: VaultWriterPolicy? = null
        fun terminate() {
            val actual = checkNotNull(policy)
            check(actual.synchronous == 2L && actual.foreignKeys == 1L && actual.journal == "wal")
            marker.put("pid", Process.myPid()).put("synchronous", actual.synchronous).put("foreignKeys", actual.foreignKeys)
                .put("journal", actual.journal).put("sqlite", actual.sqlite).put("durable", snapshot(f))
            writeMarker(File(f.vault.sandbox, "admission-restoration-death.json"), marker)
            trace("CUT_REACHED session=${request.session} cut=${request.cut} pid=${Process.myPid()}")
            Process.killProcess(Process.myPid()); error("Process kill returned")
        }
        VaultJournalProbe.callback = { reached, actual ->
            if (reached == VaultJournalStep.WriterQualified) policy = checkNotNull(actual)
            if (reached.name == step(request)) terminate()
        }
        when {
            repair(request) -> success(f.owner.repairEpochPreparationAfterKeyLoss(old, checkNotNull(candidate)))
            retire(request) -> success(f.owner.retireAdmissionEpoch(f.ordinary))
            else -> success(f.owner.restoreAdmissionAfterKeyLoss(old))
        }
        if (step(request).startsWith("After")) terminate()
        error("Admission restoration boundary not reached")
    }

    private suspend fun verify(f: ProviderActivationFixture, request: JournalDeathRequest) {
        val marker = readMarker(File(f.vault.sandbox, "admission-restoration-death.json"))
        check(marker.getString("session") == request.session.toString() && marker.getString("cut") == request.cut)
        check(marker.getInt("pid") != Process.myPid())
        assertEquals(2L, marker.getLong("synchronous")); assertEquals(1L, marker.getLong("foreignKeys"))
        assertEquals("wal", marker.getString("journal")); assertTrue(marker.getString("sqlite").isNotBlank())
        val before = marker.getJSONObject("before"); val actual = snapshot(f)
        assertEquals(marker.getJSONObject("durable").toString(), actual.toString())
        val old = UUID.fromString(marker.getString("oldEpoch")); val mac = KeystoreRequestMac(f.vault.context)
        assertEquals(CryptoFailure.MissingKey, (mac.inspect(EpochKey(UUID.fromString(marker.getString("oldMac")))) as VaultCryptoResult.Failure).reason)
        val cut = step(request)
        if (repair(request)) verifyRepair(f, before, actual, cut)
        else if (retire(request)) verifyRetirement(f, before, actual, cut)
        else verifyRotation(f, before, actual, cut)
        if (!retire(request)) assertEquals(marker.getString("retained"), retained(f))
        val provider = UUID.fromString(marker.getString("provider")); val generation = UUID.fromString(marker.getString("generation"))
        assertEquals(marker.getString("ordinary"), ordinary(f, provider))
        assertEquals(marker.getJSONObject("material").toString(), material(f, generation).toString())
        val committed = cut in setOf("EpochFenced", "AfterEpochRotationReply") || retire(request)
        if (!committed) failure(VaultJournalFailure.EpochKeyUnavailable, f.vault.open())
        success(f.vault.open(recovery = !committed))
        if (committed) failure(VaultJournalFailure.Expired, f.owner.restoreAdmissionAfterKeyLoss(old))
        else {
            assertEquals(old, success(f.owner.inspectAdmissionRecovery()).epoch)
            val prep = success(f.owner.inspectEpochPreparation())
            if (prep.candidate != null) {
                if (prep.repairing) failure(VaultJournalFailure.Busy, f.owner.restoreAdmissionAfterKeyLoss(old))
                success(f.owner.repairEpochPreparationAfterKeyLoss(old, prep.candidate))
            }
            success(f.owner.restoreAdmissionAfterKeyLoss(old))
        }
        success(f.owner.retireAdmissionEpoch(f.ordinary)); val final = snapshot(f)
        success(f.owner.retireAdmissionEpoch(f.ordinary)); assertEquals(final.toString(), snapshot(f).toString())
        assertEquals(0L, f.vault.count("secret_operations")); assertEquals(1L, f.vault.count("secret_generations"))
        assertEquals(1L, f.vault.count("secret_bindings")); assertEquals(1L, f.vault.count("admission_epochs"))
        assertEquals(marker.getString("ordinary"), ordinary(f, provider))
        assertEquals(marker.getJSONObject("material").toString(), material(f, generation).toString())
        val reference = ProviderCredentialReference(UUID.fromString(marker.getString("vault")), generation, 1)
        success(f.owner.withProviderSecret(f.ordinary, provider, reference) { _, bytes ->
            assertArrayEquals("synthetic-secret-canary".toByteArray(), bytes)
        })
        f.reopen(); val config = f.configuration(enabled = true); val fresh = activate(f, config)
        success(f.owner.withProviderSecret(f.ordinary, config.providerId, fresh) { _, bytes ->
            assertArrayEquals("synthetic-secret-canary".toByteArray(), bytes)
        })
        trace("RECOVERED session=${request.session} cut=${request.cut} killedPid=${marker.getInt("pid")} freshPid=${Process.myPid()} " +
            "atomicEpoch=true exactCounters=true missingAliasesNotRecreated=true activeAndOrdinaryPreserved=true")
    }

    private fun verifyRotation(f: ProviderActivationFixture, before: JSONObject, actual: JSONObject, cut: String) {
        val reserved = cut != "BeforeEpochReservationCommit"
        val fenced = cut in setOf("EpochFenced", "AfterEpochRotationReply")
        assertEquals(before.getLong("revision") + if (fenced) 2 else if (reserved) 1 else 0, actual.getLong("revision"))
        assertEquals(before.getLong("nextOrdinal") + if (reserved) 1 else 0, actual.getLong("nextOrdinal"))
        assertEquals(if (fenced) 1L else 0L, actual.getLong("retiredThrough"))
        assertEquals(if (reserved) 2 else 1, actual.getJSONArray("epochs").length())
        assertEquals(2L, f.vault.count("secret_operations"))
        if (!reserved) { assertEquals(before.toString(), actual.toString()); return }
        val epochs = actual.getJSONArray("epochs"); val old = epochs.getJSONObject(0); val successor = epochs.getJSONObject(1)
        assertEquals(if (fenced) 3 else 2, old.getInt("state")); assertEquals(if (fenced) 2 else 1, successor.getInt("state"))
        assertEquals(before.getLong("nextOrdinal"), successor.getLong("ordinal")); assertNotEquals(old.getString("key"), successor.getString("key"))
        assertNotEquals(old.getString("epoch"), successor.getString("epoch"))
        assertEquals(if (fenced) successor.getString("epoch") else old.getString("epoch"), actual.getString("current"))
        val observed = KeystoreRequestMac(f.vault.context).inspect(EpochKey(UUID.fromString(successor.getString("key"))))
        if (cut == "EpochReserved") assertEquals(CryptoFailure.MissingKey, (observed as VaultCryptoResult.Failure).reason)
        else assertTrue(observed is VaultCryptoResult.Success)
    }

    private fun verifyRepair(f: ProviderActivationFixture, before: JSONObject, actual: JSONObject, cut: String) {
        val removed = cut in setOf("EpochRepairCommitted", "AfterEpochRepairReply")
        val fenced = cut != "BeforeEpochRepairFenceCommit"
        for (field in listOf("current", "currentKey")) assertEquals(before.getString(field), actual.getString(field))
        for (field in listOf("nextOrdinal", "retiredThrough")) assertEquals(before.getLong(field), actual.getLong(field))
        assertEquals(before.getLong("revision") + if (removed) 2 else if (fenced) 1 else 0, actual.getLong("revision"))
        assertEquals(if (removed) 1 else 2, actual.getJSONArray("epochs").length())
        if (!removed) assertEquals(if (fenced) 4 else 1, actual.getJSONArray("epochs").getJSONObject(1).getInt("state"))
        val candidate = before.getJSONArray("epochs").getJSONObject(1)
        assertEquals(CryptoFailure.MissingKey, (KeystoreRequestMac(f.vault.context).inspect(
            EpochKey(UUID.fromString(candidate.getString("key")))) as VaultCryptoResult.Failure).reason)
        assertEquals(2L, f.vault.count("secret_operations"))
    }

    private fun verifyRetirement(f: ProviderActivationFixture, before: JSONObject, actual: JSONObject, cut: String) {
        val removed = cut in setOf("RetirementBatchCommitted", "AfterEpochRetirementReply")
        for (field in listOf("current", "currentKey")) assertEquals(before.getString(field), actual.getString(field))
        for (field in listOf("nextOrdinal", "retiredThrough")) assertEquals(before.getLong(field), actual.getLong(field))
        assertEquals(before.getLong("revision") + if (removed) 1 else 0, actual.getLong("revision"))
        assertEquals(if (removed) 1 else 2, actual.getJSONArray("epochs").length())
        assertEquals(if (removed) 0L else 2L, f.vault.count("secret_operations"))
        assertEquals(if (removed) 1L else 2L, f.vault.count("secret_generations"))
    }

    private fun snapshot(f: ProviderActivationFixture): JSONObject = f.vault.query { db ->
        val result = db.prepare("SELECT admissionEpoch,revision,nextOrdinal,retiredThrough FROM vault_meta").use {
            check(it.step()); JSONObject().put("current", VaultSql.id(it.getBlob(0))).put("revision", it.getLong(1))
                .put("nextOrdinal", it.getLong(2)).put("retiredThrough", it.getLong(3))
        }
        val epochs = JSONArray()
        db.prepare("SELECT epoch,ordinal,keyId,state FROM admission_epochs ORDER BY ordinal").use {
            while (it.step()) {
                val epoch = VaultSql.id(it.getBlob(0)); val key = VaultSql.id(it.getBlob(2))
                epochs.put(JSONObject().put("epoch", epoch).put("ordinal", it.getLong(1)).put("key", key).put("state", it.getInt(3)))
                if (epoch.toString() == result.getString("current")) result.put("currentKey", key)
            }
        }
        result.put("epochs", epochs)
    }
    private fun retained(f: ProviderActivationFixture): String = digest(VaultRevisionFixtures.rows(f)
        .filterKeys { it !in setOf("vault_meta", "admission_epochs") }.toString().toByteArray())
    private fun material(f: ProviderActivationFixture, generation: UUID): JSONObject = f.vault.query { db ->
        db.prepare("SELECT keyId,recordId,secretRevision,state FROM secret_generations WHERE generation=?").use {
            it.bindBlob(1, VaultSql.bytes(generation)); check(it.step()); assertEquals(VaultSql.ACTIVE, it.getInt(3))
            val key = GenerationKey(VaultSql.id(it.getBlob(0))); assertTrue(KeystoreRecords(f.vault.context).inspect(key) is VaultCryptoResult.Success)
            val record = VaultSql.id(it.getBlob(1))
            JSONObject().put("key", key.id).put("record", record).put("revision", it.getLong(2))
                .put("hash", digest(File(f.vault.directory, "records/$record.record/envelope.bin").readBytes()))
        }
    }
    private suspend fun ordinary(f: ProviderActivationFixture, provider: UUID): String {
        val record = checkNotNull(f.ordinary.read(provider).record); val proof = record.proof; val ref = record.reference
        return listOf(digest(record.configuration.encode()), record.revision, ref?.vault, ref?.generation, ref?.secretRevision,
            proof?.storeGeneration, proof?.operation, proof?.revision, proof?.expectedRevision).joinToString("|")
    }
    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun writeMarker(file: File, data: JSONObject) {
        val bytes = data.toString().toByteArray(Charsets.UTF_8); check(bytes.size in 1..4096)
        val fd = Os.open(file.path, OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_WRONLY or OsConstants.O_NOFOLLOW, 384)
        FileOutputStream(fd).use { it.write(bytes); it.fd.sync() }
    }
    private fun readMarker(file: File): JSONObject {
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
        return FileInputStream(fd).use { input ->
            val stat = Os.fstat(fd)
            check(OsConstants.S_ISREG(stat.st_mode) && stat.st_uid == Process.myUid() && stat.st_nlink == 1L &&
                stat.st_mode and 63 == 0 && stat.st_size in 1..4096)
            val bytes = ByteArray(stat.st_size.toInt()); var offset = 0
            while (offset < bytes.size) { val count = input.read(bytes, offset, bytes.size - offset); check(count > 0); offset += count }
            check(input.read() == -1); JSONObject(bytes.toString(Charsets.UTF_8))
        }
    }
}
