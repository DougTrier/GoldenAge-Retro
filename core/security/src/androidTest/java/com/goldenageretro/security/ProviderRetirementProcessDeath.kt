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
import com.goldenageretro.persistence.ProviderResult
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*

/** Independent mixed active/abandoned oracle at actual rotation and reclamation death boundaries. */
internal class ProviderRetirementProcessDeath(private val trace: (String) -> Unit) {
    suspend fun run(request: JournalDeathRequest) {
        val f = ProviderActivationFixture(request.session, create = request.phase == "kill")
        if (request.phase == "kill") kill(f, request) else {
            verify(f, request); f.finish(passed = true)
        }
    }

    private suspend fun kill(f: ProviderActivationFixture, request: JournalDeathRequest) {
        success(f.vault.open())
        val config = f.configuration(UUID.nameUUIDFromBytes("${request.session}/active".toByteArray()))
        f.request(config).use { active ->
            val staged = f.commit(active, config); success(f.reconcile(active))
            val key = f.vault.generationKey(); val record = f.vault.record()
            val marker = JSONObject().put("session", request.session).put("cut", request.cut)
                .put("epoch", active.identity.epoch).put("operation", active.identity.operation)
                .put("binding", config.providerId).put("generation", staged.context.generation)
                .put("aes", key.id).put("mac", f.vault.epochKey().id)
                .put("record", record.parentFile!!.name).put("cipherHash", digest(record.readBytes()))
            val abandoned = f.configuration(UUID.nameUUIDFromBytes("${request.session}/abandoned".toByteArray()))
            f.request(abandoned).use { pending ->
                success(f.vault.stage(pending))
                success(f.owner.abandonProvider(pending.identity.epoch, pending.identity.operation, f.ordinary))
            }
            val cut = request.cut.removePrefix("Provider")
            if (cut !in JournalDeathRequest.rotationCuts) success(f.owner.rotateAdmissionEpoch(active.identity.epoch))
            fun terminate() {
                marker.put("pid", Process.myPid())
                writeMarker(File(f.vault.sandbox, "provider-retirement-death.json"), marker)
                trace("CUT_REACHED session=${request.session} cut=${request.cut} pid=${Process.myPid()}")
                Process.killProcess(Process.myPid()); error("Process kill returned")
            }
            VaultJournalProbe.callback = { step, _ -> if (step.name == cut) terminate() }
            if (cut in JournalDeathRequest.rotationCuts) success(f.owner.rotateAdmissionEpoch(active.identity.epoch))
            else success(f.owner.retireAdmissionEpoch(f.ordinary))
            if (cut in setOf("AfterEpochRotationReply", "AfterEpochRetirementReply")) terminate()
            error("Provider retirement cut not reached")
        }
    }

    private suspend fun verify(f: ProviderActivationFixture, request: JournalDeathRequest) {
        val marker = readMarker(File(f.vault.sandbox, "provider-retirement-death.json"))
        check(marker.getString("session") == request.session.toString() && marker.getString("cut") == request.cut)
        check(marker.getInt("pid") != Process.myPid()); success(f.vault.open())
        val cut = request.cut.removePrefix("Provider")
        val old = UUID.fromString(marker.getString("epoch")); val operation = UUID.fromString(marker.getString("operation"))
        val binding = UUID.fromString(marker.getString("binding")); val generation = UUID.fromString(marker.getString("generation"))
        val completed = cut in setOf("RetirementBatchCommitted", "AfterEpochRetirementReply")
        val fenced = cut !in setOf("BeforeEpochReservationCommit", "EpochReserved", "RotationKeyReady", "BeforeEpochFenceCommit")
        assertEquals(if (completed) 0L else 2L, f.vault.count("secret_operations"))
        assertEquals(if (completed) 1L else 2L, f.vault.count("secret_generations"))
        val key = GenerationKey(UUID.fromString(marker.getString("aes")))
        assertTrue(KeystoreRecords(f.vault.context).inspect(key) is VaultCryptoResult.Success)
        val basename = marker.getString("record")
        check(basename.matches(Regex("[0-9a-f-]{36}\\.record")))
        val record = File(f.vault.directory, "records/$basename/envelope.bin")
        assertEquals(marker.getString("cipherHash"), digest(record.readBytes()))
        val row = checkNotNull(f.ordinary.read(binding).record)
        assertEquals(generation, checkNotNull(row.reference).generation)
        val oldMac = KeystoreRequestMac(f.vault.context).inspect(EpochKey(UUID.fromString(marker.getString("mac"))))
        if (cut in JournalDeathRequest.rotationCuts) assertTrue(oldMac is VaultCryptoResult.Success)
        else { assertTrue(oldMac is VaultCryptoResult.Failure); assertEquals(CryptoFailure.MissingKey, (oldMac as VaultCryptoResult.Failure).reason) }
        if (fenced) failure(VaultJournalFailure.Expired, f.owner.reconcileProvider(old, operation, f.ordinary))
        else {
            assertEquals(old, success(f.owner.status()).epoch)
            assertEquals(generation, success(f.owner.reconcileProvider(old, operation, f.ordinary)).context.generation)
            if (cut == "EpochReserved") {
                val candidate = checkNotNull(success(f.owner.inspectEpochPreparation()).candidate)
                assertEquals(VaultEpochRepair.Repaired, success(f.owner.repairEpochPreparation(old, candidate)))
            }
            success(f.owner.rotateAdmissionEpoch(old))
        }
        val changed = f.configuration(binding, "Later retained name", true)
        assertTrue(f.put(changed, row.reference, row.revision) is ProviderResult.Durable)
        success(f.owner.retireAdmissionEpoch(f.ordinary)); f.reopen()
        assertEquals(0L, f.vault.count("secret_operations")); assertEquals(1L, f.vault.count("secret_generations"))
        assertEquals(1L, f.vault.count("secret_bindings")); assertEquals(1L, f.vault.count("admission_epochs"))
        assertEquals(marker.getString("cipherHash"), digest(record.readBytes()))
        val later = checkNotNull(f.ordinary.read(binding).record)
        assertEquals(changed.name, later.configuration.name); assertTrue(later.configuration.enabled)
        assertEquals(row.reference, later.reference); assertEquals(row.proof, later.proof)
        val reference = checkNotNull(later.reference)
        val context = VaultContext(reference.vault, binding, generation, reference.secretRevision, SecretPurpose.ProviderCredential)
        val plain = (KeystoreRecords(f.vault.context).decrypt(key, context, record.readBytes()) as VaultCryptoResult.Success).value
        try { checkNotNull(SecretPayload.decode(plain)).use { assertTrue(it.matchesScope(checkNotNull(changed.credentialScope()))) } }
        finally { plain.fill(0) }
        val revision = success(f.owner.status()).revision
        assertEquals(0, success(f.owner.retireAdmissionEpoch(f.ordinary)).removedReceipts)
        assertEquals(revision, success(f.owner.status()).revision)
        failure(VaultJournalFailure.Expired, f.owner.reconcileProvider(old, operation, f.ordinary))
        trace("RECOVERED session=${request.session} cut=${request.cut} killedPid=${marker.getInt("pid")} freshPid=${Process.myPid()} " +
            "activeKeyUsable=true ciphertextExact=true laterIntentPreserved=true oldRetryExpired=true")
    }

    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun writeMarker(file: File, data: JSONObject) {
        val bytes = data.toString().toByteArray(Charsets.UTF_8); check(bytes.size in 1..4096)
        val fd = Os.open(file.path, OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_WRONLY or OsConstants.O_NOFOLLOW, 384)
        FileOutputStream(fd).use { it.write(bytes); it.fd.sync() }
    }

    private fun readMarker(file: File): JSONObject {
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
        return FileInputStream(fd).use { input ->
            val stat = Os.fstat(fd)
            check(OsConstants.S_ISREG(stat.st_mode) && stat.st_uid == Process.myUid() && stat.st_nlink == 1L && stat.st_size in 1..4096)
            val bytes = ByteArray(stat.st_size.toInt()); var offset = 0
            while (offset < bytes.size) { val n = input.read(bytes, offset, bytes.size - offset); check(n > 0); offset += n }
            check(input.read() == -1); JSONObject(bytes.toString(Charsets.UTF_8))
        }
    }
}
