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
import com.goldenageretro.persistence.*
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import com.goldenageretro.security.VaultRevisionFixtures.activate
import com.goldenageretro.security.VaultRevisionFixtures.rows
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*

/** Real process loss at independent receipt/proof/binding boundaries, preserving an active neighbor. */
internal class ProviderForgetReclamationProcessDeath(private val trace: (String) -> Unit) {
    suspend fun run(request: JournalDeathRequest) {
        val f = ProviderActivationFixture(request.session, create = request.phase == "kill")
        if (request.phase == "kill") kill(f, request) else { verify(f, request); f.finish(passed = true) }
    }
    private fun receipt(cut: String) = cut.startsWith("ForgottenReceipt") || cut == "AfterForgottenReceiptReply"
    private fun binding(cut: String) = cut in setOf("BeforeEmptyBindingReclaimCommit", "EmptyBindingsReclaimed", "AfterEmptyBindingReclaimReply")

    private suspend fun kill(f: ProviderActivationFixture, request: JournalDeathRequest) {
        success(f.vault.open())
        val neighbor = f.configuration(UUID.nameUUIDFromBytes("${request.session}/neighbor".toByteArray()), enabled = true)
        val neighborRef = activate(f, neighbor)
        val neighborKey = f.vault.generationKey(); val neighborFile = f.vault.record()
        val target = f.configuration(UUID.nameUUIDFromBytes("${request.session}/target".toByteArray()), enabled = true)
        val marker = JSONObject().put("session", request.session).put("cut", request.cut).put("target", target.providerId)
            .put("neighbor", neighbor.providerId).put("neighborGeneration", neighborRef.generation).put("vault", neighborRef.vault)
            .put("neighborKey", neighborKey.id).put("neighborRecord", neighborFile.parentFile!!.name)
            .put("neighborCipherHash", digest(neighborFile.readBytes()))
        if (binding(request.cut)) {
            f.vault.request(binding = target.providerId).use { pending ->
                VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.OperationReserved) throw IOException("synthetic empty reservation") }
                failure(VaultJournalFailure.OutcomeUnknown, f.vault.stage(pending)); VaultJournalProbe.callback = null
                success(f.owner.abandonReservation(pending))
            }
        } else {
            val ref = activate(f, target)
            marker.put("targetGeneration", ref.generation)
            f.vault.query { db -> db.prepare("SELECT keyId,recordId FROM secret_generations WHERE generation=?").use {
                it.bindBlob(1, VaultSql.bytes(ref.generation)); check(it.step())
                marker.put("targetKey", VaultSql.id(it.getBlob(0))).put("targetRecord", VaultSql.id(it.getBlob(1)))
            } }
            val observed = checkNotNull(success(f.owner.observeProviderForget(target.providerId, f.ordinary)))
            observed.request(UUID.randomUUID()).use { success(f.owner.forgetProvider(it, f.ordinary)) }
        }
        marker.put("oldMac", f.vault.epochKey().id)
        success(f.owner.rotateAdmissionEpoch(success(f.owner.status()).epoch))
        if (!receipt(request.cut)) {
            success(f.owner.retireAdmissionEpoch(if (binding(request.cut)) null else f.ordinary))
            if (!binding(request.cut)) {
                val row = f.ordinary.read(target.providerId)
                assertTrue(f.ordinary.change(ProviderCommand(row.status.generation, row.status.epoch, UUID.randomUUID(),
                    checkNotNull(row.record).revision, ProviderMutation.Remove(target.providerId))) is ProviderResult.Durable)
            }
        }
        marker.put("beforeRevision", success(f.owner.status()).revision)
        var policy: VaultWriterPolicy? = null
        fun terminate() {
            val actual = checkNotNull(policy)
            check(actual.synchronous == 2L && actual.foreignKeys == 1L && actual.journal == "wal")
            marker.put("pid", Process.myPid())
            writeMarker(File(f.vault.sandbox, "forget-reclamation-death.json"), marker)
            trace("CUT_REACHED session=${request.session} cut=${request.cut} pid=${Process.myPid()} writer=$actual")
            Process.killProcess(Process.myPid()); error("Process kill returned")
        }
        val stepName = request.cut.removePrefix("ForgottenReceipt")
        VaultJournalProbe.callback = { step, actual ->
            if (step == VaultJournalStep.WriterQualified) policy = checkNotNull(actual)
            if (step.name == stepName) terminate()
        }
        maintain(f, request.cut)
        if (request.cut.startsWith("After")) terminate()
        error("Forget reclamation cut not reached")
    }

    private suspend fun maintain(f: ProviderActivationFixture, cut: String) {
        when {
            receipt(cut) -> success(f.owner.retireAdmissionEpoch(f.ordinary))
            binding(cut) -> success(f.owner.reclaimEmptyProviderBindings(f.ordinary))
            else -> success(f.owner.reclaimForgottenGenerations(f.ordinary))
        }
    }

    private suspend fun verify(f: ProviderActivationFixture, request: JournalDeathRequest) {
        val marker = readMarker(File(f.vault.sandbox, "forget-reclamation-death.json"))
        check(marker.getString("session") == request.session.toString() && marker.getString("cut") == request.cut)
        check(marker.getInt("pid") != Process.myPid()); success(f.vault.open())
        val committed = request.cut in setOf("ForgottenReceiptRetirementBatchCommitted", "AfterForgottenReceiptReply",
            "ForgottenReclaimed", "AfterForgottenReclaimReply", "EmptyBindingsReclaimed", "AfterEmptyBindingReclaimReply")
        val target = UUID.fromString(marker.getString("target"))
        assertEquals(marker.getLong("beforeRevision") + if (committed) 1 else 0, success(f.owner.status()).revision)
        assertEquals(if (receipt(request.cut) && !committed) 3L else 0L, f.vault.count("secret_operations"))
        val expectedGenerations = if (receipt(request.cut) || (!binding(request.cut) && !committed)) 2L else 1L
        assertEquals(expectedGenerations, f.vault.count("secret_generations"))
        assertEquals(if (receipt(request.cut) || !committed) 2L else 1L, f.vault.count("secret_bindings"))
        assertEquals(if (receipt(request.cut) && !committed) 2L else 1L, f.vault.count("admission_epochs"))
        assertEquals(CryptoFailure.MissingKey, (KeystoreRequestMac(f.vault.context)
            .inspect(EpochKey(UUID.fromString(marker.getString("oldMac")))) as VaultCryptoResult.Failure).reason)
        if (!binding(request.cut)) {
            assertEquals(CryptoFailure.MissingKey, (KeystoreRecords(f.vault.context)
                .inspect(GenerationKey(UUID.fromString(marker.getString("targetKey")))) as VaultCryptoResult.Failure).reason)
            val record = UUID.fromString(marker.getString("targetRecord"))
            assertFalse(File(f.vault.directory, "records/$record.record").exists())
        }
        val neighbor = UUID.fromString(marker.getString("neighbor"))
        val neighborBefore = checkNotNull(f.ordinary.read(neighbor).record)
        assertEquals(UUID.fromString(marker.getString("neighborGeneration")), checkNotNull(neighborBefore.reference).generation)
        assertTrue(KeystoreRecords(f.vault.context).inspect(GenerationKey(UUID.fromString(marker.getString("neighborKey")))) is VaultCryptoResult.Success)
        val basename = marker.getString("neighborRecord"); check(basename.matches(Regex("[0-9a-f-]{36}\\.record")))
        assertEquals(marker.getString("neighborCipherHash"), digest(File(f.vault.directory, "records/$basename/envelope.bin").readBytes()))
        maintain(f, request.cut); f.reopen()
        val config = f.configuration(target, "Later configuration", enabled = true)
        val prior = if (receipt(request.cut)) {
            val existing = checkNotNull(f.ordinary.read(target).record); assertNull(existing.reference)
            assertTrue(f.put(config, null, existing.revision) is ProviderResult.Durable)
            ProviderCredentialReference(UUID.fromString(marker.getString("vault")), UUID.fromString(marker.getString("targetGeneration")), 1)
        } else {
            assertNull(f.ordinary.read(target).record); assertTrue(f.put(config, null) is ProviderResult.Durable); null
        }
        val newer = activate(f, config, prior)
        assertEquals(if (receipt(request.cut)) 2L else 1L, newer.secretRevision)
        success(f.owner.withProviderSecret(f.ordinary, target, newer) { _, bytes ->
            assertArrayEquals("synthetic-secret-canary".toByteArray(), bytes)
        })
        val beforeRetry = rows(f); maintain(f, request.cut); assertEquals(beforeRetry, rows(f))
        val neighborAfter = checkNotNull(f.ordinary.read(neighbor).record)
        assertEquals(neighborBefore.reference, neighborAfter.reference); assertEquals(neighborBefore.proof, neighborAfter.proof)
        assertArrayEquals(neighborBefore.configuration.encode(), neighborAfter.configuration.encode())
        trace("RECOVERED session=${request.session} cut=${request.cut} killedPid=${marker.getInt("pid")} freshPid=${Process.myPid()} " +
            "atomicProofAndBinding=true neighborPreserved=true laterReentry=true repeatedMaintenanceSafe=true")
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
