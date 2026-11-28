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
import org.json.JSONObject
import org.junit.Assert.*

/** Real loss during missing-MAC recovery, with independent active AES and ordinary configuration retained. */
internal class LostAdmissionProcessDeath(private val trace: (String) -> Unit) {
    suspend fun run(request: JournalDeathRequest) {
        val f = ProviderActivationFixture(request.session, create = request.phase == "kill")
        if (request.phase == "kill") kill(f, request) else { verify(f, request); f.finish(passed = true) }
    }
    private fun reservation(cut: String) = cut in JournalDeathRequest.lostReservationCuts
    private fun discard(cut: String) = cut in JournalDeathRequest.lostProviderDiscardCuts

    private suspend fun kill(f: ProviderActivationFixture, request: JournalDeathRequest) {
        success(f.vault.open())
        val neighbor = f.configuration(enabled = true); val neighborRef = activate(f, neighbor)
        val config = f.configuration(enabled = true)
        f.request(config).use { operation ->
            if (reservation(request.cut)) {
                VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.BeforeStageCommit) throw IOException("synthetic reservation") }
                failure(VaultJournalFailure.OutcomeUnknown, f.vault.stage(operation)); VaultJournalProbe.callback = null
            } else if (discard(request.cut)) success(f.vault.stage(operation)) else f.commit(operation, config)
            val target = subject(f, operation.identity.operation)
            val key = f.vault.epochKey()
            assertTrue(KeystoreRequestMac(f.vault.context).deleteRetired(key) is VaultCryptoResult.Success)
            val marker = JSONObject().put("session", request.session).put("cut", request.cut)
                .put("vault", neighborRef.vault).put("epoch", operation.identity.epoch).put("operation", operation.identity.operation)
                .put("oldMac", key.id).put("target", target).put("beforeRevision", revision(f))
                .put("neighbor", neighbor.providerId).put("neighborGeneration", neighborRef.generation)
                .put("neighborOrdinary", ordinarySnapshot(f, neighbor.providerId))
                .put("targetOrdinary", ordinarySnapshot(f, config.providerId))
                .put("neighborMaterial", material(f, neighborRef.generation))
            var policy: VaultWriterPolicy? = null
            fun terminate() {
                val actual = checkNotNull(policy)
                check(actual.synchronous == 2L && actual.foreignKeys == 1L && actual.journal == "wal")
                marker.put("pid", Process.myPid()).put("synchronous", actual.synchronous).put("foreignKeys", actual.foreignKeys)
                    .put("journal", actual.journal).put("sqlite", actual.sqlite)
                writeMarker(File(f.vault.sandbox, "lost-admission-death.json"), marker)
                trace("CUT_REACHED session=${request.session} cut=${request.cut} pid=${Process.myPid()}")
                Process.killProcess(Process.myPid()); error("Process kill returned")
            }
            val cut = request.cut.removePrefix("LostAdmission")
            VaultJournalProbe.callback = { step, actual ->
                if (step == VaultJournalStep.WriterQualified) policy = checkNotNull(actual)
                if (step.name == cut) terminate()
            }
            recover(f, request.cut, operation.identity.epoch, operation.identity.operation)
            if (cut.startsWith("After")) terminate()
            error("Lost-admission boundary not reached")
        }
    }

    private suspend fun recover(f: ProviderActivationFixture, cut: String, epoch: UUID, operation: UUID) {
        when {
            reservation(cut) -> success(f.owner.abandonReservationAfterKeyLoss(epoch, operation))
            discard(cut) -> success(f.owner.abandonProviderAfterKeyLoss(epoch, operation, f.ordinary))
            else -> success(f.owner.reconcileProviderAfterKeyLoss(epoch, operation, f.ordinary))
        }
    }

    private suspend fun verify(f: ProviderActivationFixture, request: JournalDeathRequest) {
        val marker = readMarker(File(f.vault.sandbox, "lost-admission-death.json"))
        check(marker.getString("session") == request.session.toString() && marker.getString("cut") == request.cut)
        check(marker.getInt("pid") != Process.myPid())
        assertEquals(2L, marker.getLong("synchronous")); assertEquals(1L, marker.getLong("foreignKeys"))
        assertEquals("wal", marker.getString("journal")); assertTrue(marker.getString("sqlite").isNotBlank())
        val epoch = UUID.fromString(marker.getString("epoch")); val operation = UUID.fromString(marker.getString("operation"))
        val before = marker.getJSONObject("target"); val actual = subject(f, operation)
        val cut = request.cut.removePrefix("LostAdmission")
        val cleanup = reservation(request.cut) || discard(request.cut)
        val completed = cut in setOf("AbandonCommitted", "ProviderAbandonCommitted", "AfterReservationRecoveryReply",
            "AfterProviderRecoveryDiscardReply", "ActivationCommitted", "AfterProviderRecoveryActivationReply")
        val untouched = cut in setOf("BeforeAbandonFenceCommit", "BeforeProviderAbandonFenceCommit", "ProviderObserved", "BeforeReferenceCommit")
        val expectedPhase = if (untouched) before.getInt("phase") else if (completed) {
            if (cleanup) VaultSql.FORGOTTEN else VaultSql.ACTIVE
        } else if (cleanup) VaultSql.REVOKING else VaultSql.REFERENCED
        assertEquals(expectedPhase, actual.getInt("phase")); assertEquals(expectedPhase, actual.getInt("state"))
        assertEquals(marker.getLong("beforeRevision") + if (untouched) 0 else if (completed) 2 else 1, revision(f))
        for (name in listOf("generation", "binding", "key", "record")) assertEquals(before.getString(name), actual.getString(name))
        val oldMac = EpochKey(UUID.fromString(marker.getString("oldMac")))
        assertEquals(CryptoFailure.MissingKey, (KeystoreRequestMac(f.vault.context).inspect(oldMac) as VaultCryptoResult.Failure).reason)
        val targetGeneration = UUID.fromString(before.getString("generation"))
        val targetKey = GenerationKey(UUID.fromString(before.getString("key")))
        val deletedKey = cleanup && !untouched && cut !in setOf("AbandonFenced", "ProviderAbandonFenced")
        if (deletedKey) assertEquals(CryptoFailure.MissingKey, (KeystoreRecords(f.vault.context).inspect(targetKey) as VaultCryptoResult.Failure).reason)
        else assertTrue(KeystoreRecords(f.vault.context).inspect(targetKey) is VaultCryptoResult.Success)
        val removed = cleanup && (completed || cut in setOf("AbandonFilesRemoved", "ProviderAbandonFilesRemoved", "BeforeAbandonCommit", "BeforeProviderAbandonCommit"))
        val file = File(f.vault.directory, "records/${UUID.fromString(before.getString("record"))}.record/envelope.bin")
        assertEquals(!removed, file.exists())
        val neighbor = UUID.fromString(marker.getString("neighbor")); val neighborGeneration = UUID.fromString(marker.getString("neighborGeneration"))
        val provider = UUID.fromString(before.getString("binding"))
        assertEquals(marker.getString("neighborOrdinary"), ordinarySnapshot(f, neighbor))
        assertEquals(marker.getString("targetOrdinary"), ordinarySnapshot(f, provider))
        assertEquals(marker.getJSONObject("neighborMaterial").toString(), material(f, neighborGeneration).toString())
        failure(VaultJournalFailure.EpochKeyUnavailable, f.vault.open()); success(f.vault.open(recovery = true))
        assertEquals(if (completed) 0 else 1, success(f.owner.inspectAdmissionRecovery()).pending.size)
        recover(f, request.cut, epoch, operation)
        val after = revision(f); recover(f, request.cut, epoch, operation); assertEquals(after, revision(f))
        assertTrue(success(f.owner.inspectAdmissionRecovery()).pending.isEmpty())
        val vault = UUID.fromString(marker.getString("vault"))
        success(f.owner.withProviderSecret(f.ordinary, neighbor, ProviderCredentialReference(vault, neighborGeneration, 1)) { _, secret ->
            assertArrayEquals("synthetic-secret-canary".toByteArray(), secret)
        })
        if (!cleanup) success(f.owner.withProviderSecret(f.ordinary, provider, ProviderCredentialReference(vault, targetGeneration, 1)) { _, secret ->
            assertArrayEquals("synthetic-secret-canary".toByteArray(), secret)
        }) else {
            assertFalse(file.exists()); assertEquals(CryptoFailure.MissingKey,
                (KeystoreRecords(f.vault.context).inspect(targetKey) as VaultCryptoResult.Failure).reason)
        }
        assertEquals(marker.getString("targetOrdinary"), ordinarySnapshot(f, provider))
        failure(VaultJournalFailure.EpochKeyUnavailable, f.owner.status()) // R2a does not fabricate restored admission.
        trace("RECOVERED session=${request.session} cut=${request.cut} killedPid=${marker.getInt("pid")} freshPid=${Process.myPid()} " +
            "exactPhase=true missingMacPreserved=true ordinaryAndNeighborPreserved=true")
    }

    private fun subject(f: ProviderActivationFixture, operation: UUID): JSONObject = f.vault.query { db ->
        db.prepare("SELECT g.generation,g.binding,g.keyId,g.recordId,g.state,o.phase FROM secret_operations o " +
            "JOIN secret_generations g ON g.generation=o.generation WHERE o.operation=?").use {
            it.bindBlob(1, VaultSql.bytes(operation)); check(it.step())
            JSONObject().put("generation", VaultSql.id(it.getBlob(0))).put("binding", VaultSql.id(it.getBlob(1)))
                .put("key", VaultSql.id(it.getBlob(2))).put("record", VaultSql.id(it.getBlob(3)))
                .put("state", it.getInt(4)).put("phase", it.getInt(5))
        }
    }
    private fun revision(f: ProviderActivationFixture) = VaultRevisionFixtures.scalar(f, "SELECT revision FROM vault_meta")
    private fun material(f: ProviderActivationFixture, generation: UUID): JSONObject = f.vault.query { db ->
        db.prepare("SELECT keyId,recordId FROM secret_generations WHERE generation=?").use {
            it.bindBlob(1, VaultSql.bytes(generation)); check(it.step())
            val key = GenerationKey(VaultSql.id(it.getBlob(0))); assertTrue(KeystoreRecords(f.vault.context).inspect(key) is VaultCryptoResult.Success)
            val record = VaultSql.id(it.getBlob(1)); val bytes = File(f.vault.directory, "records/$record.record/envelope.bin").readBytes()
            JSONObject().put("key", key.id).put("record", record).put("cipherHash", digest(bytes))
        }
    }
    private suspend fun ordinarySnapshot(f: ProviderActivationFixture, provider: UUID): String {
        val record = f.ordinary.read(provider).record ?: return "absent"
        val proof = record.proof; val ref = record.reference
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
            while (offset < bytes.size) { val n = input.read(bytes, offset, bytes.size - offset); check(n > 0); offset += n }
            check(input.read() == -1); JSONObject(bytes.toString(Charsets.UTF_8))
        }
    }
}
