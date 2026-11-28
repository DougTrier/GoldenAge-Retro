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

/** Independent fresh-process checks for exact Forget intent, irreversible cleanup and later re-entry. */
internal class ProviderForgetProcessDeath(private val trace: (String) -> Unit) {
    suspend fun run(request: JournalDeathRequest) {
        val f = ProviderActivationFixture(request.session, create = request.phase == "kill")
        if (request.phase == "kill") kill(f, request) else {
            verify(f, request)
            f.finish(passed = true)
        }
    }

    private suspend fun kill(f: ProviderActivationFixture, request: JournalDeathRequest) {
        val selected = request.cut.removePrefix("MissingAes")
        success(f.vault.open())
        val config = f.configuration(enabled = true)
        val original = f.request(config).use { command ->
            val staged = f.commit(command, config); success(f.reconcile(command))
            snapshot(f, staged.context).put("epoch", command.identity.epoch).put("operation", command.identity.operation)
        }
        val neighborConfig = f.configuration(enabled = true)
        val neighbor = f.request(neighborConfig).use { command ->
            val staged = f.commit(command, neighborConfig); success(f.reconcile(command)); snapshot(f, staged.context)
        }
        if (request.missingAes) {
            assertTrue(KeystoreRecords(f.vault.context).deleteRevoked(GenerationKey(id(original, "key"))) is VaultCryptoResult.Success)
        }
        val target = checkNotNull(success(f.owner.observeProviderForget(config.providerId, f.ordinary)))
        target.request(UUID.randomUUID()).use { command ->
            val marker = JSONObject().put("session", request.session).put("cut", request.cut).put("pid", Process.myPid())
                .put("original", original).put("neighbor", neighbor).put("epoch", command.identity.epoch)
                .put("operation", command.identity.operation).put("bindingRevision", target.bindingRevision)
                .put("journalRevision", success(f.owner.status()).revision).put("ordinaryRevision", f.ordinary.status().revision)
                .put("configuration", digest(config.encode()))
            var policy: VaultWriterPolicy? = null
            fun terminate() {
                val actual = checkNotNull(policy)
                check(actual.synchronous == 2L && actual.foreignKeys == 1L && actual.journal == "wal")
                marker.put("synchronous", actual.synchronous).put("foreignKeys", actual.foreignKeys).put("journal", actual.journal)
                if (selected == "ForgetFencedWithoutMac") {
                    assertTrue(KeystoreRequestMac(f.vault.context).deleteRetired(f.vault.epochKey()) is VaultCryptoResult.Success)
                }
                writeMarker(File(f.vault.sandbox, "provider-forget-death.json"), marker)
                trace("CUT_REACHED session=${request.session} cut=${request.cut} pid=${Process.myPid()}")
                Process.killProcess(Process.myPid()); error("Process kill returned")
            }
            VaultJournalProbe.callback = { step, observed ->
                if (observed != null) policy = observed
                if (step.name == selected || step == VaultJournalStep.ForgetFenced && selected == "ForgetFencedWithoutMac") terminate()
            }
            VaultFileProbe.callback = { step -> if ("Forget${step.name}" == selected) terminate() }
            success(f.owner.forgetProvider(command, f.ordinary))
            if (selected == "AfterForgetReply") terminate()
            error("Forget cut not reached")
        }
    }

    private suspend fun verify(f: ProviderActivationFixture, request: JournalDeathRequest) {
        val selected = request.cut.removePrefix("MissingAes")
        val marker = readMarker(File(f.vault.sandbox, "provider-forget-death.json"))
        check(marker.getString("session") == request.session.toString() && marker.getString("cut") == request.cut)
        check(marker.getInt("pid") != Process.myPid())
        check(marker.getLong("synchronous") == 2L && marker.getLong("foreignKeys") == 1L && marker.getString("journal") == "wal")
        val original = marker.getJSONObject("original"); val neighbor = marker.getJSONObject("neighbor")
        val notAdmitted = selected == "BeforeForgetFenceCommit"
        val complete = selected in setOf("ForgetCommitted", "AfterForgetReply")
        val missingMac = selected == "ForgetFencedWithoutMac"
        val uncleared = selected in setOf("BeforeForgetFenceCommit", "ForgetFenced", "ForgetFencedWithoutMac")
        val keyPresent = !request.missingAes && (uncleared || selected == "ForgetOrdinaryCleared")
        assertEquals(if (notAdmitted) 4L else if (complete) 6L else 5L,
            generationState(f, id(original, "generation")))
        assertEquals(if (notAdmitted) 2L else 3L, f.vault.count("secret_operations"))
        assertEquals(marker.getLong("journalRevision") + if (notAdmitted) 0L else if (complete) 2L else 1L,
            VaultRevisionFixtures.scalar(f, "SELECT revision FROM vault_meta"))
        val oldRow = checkNotNull(f.ordinary.read(id(original, "binding")).record)
        assertEquals(if (uncleared) reference(original) else null, oldRow.reference)
        assertEquals(if (uncleared) marker.getLong("bindingRevision") else marker.getLong("ordinaryRevision") + 1, oldRow.revision)
        assertEquals(marker.getString("configuration"), digest(oldRow.configuration.encode()))
        assertEquals(1L, VaultRevisionFixtures.highWater(f, id(original, "binding")))
        f.vault.query { db ->
            db.prepare("SELECT currentGeneration,bindingRevision FROM secret_bindings WHERE binding=?").use {
                it.bindBlob(1, VaultSql.bytes(id(original, "binding"))); check(it.step())
                assertEquals(complete, it.isNull(0))
                if (!complete) assertEquals(id(original, "generation"), VaultSql.id(it.getBlob(0)))
                assertEquals(marker.getLong("bindingRevision"), it.getLong(1))
            }
        }
        val key = KeystoreRecords(f.vault.context).inspect(GenerationKey(id(original, "key")))
        if (keyPresent) assertTrue(key is VaultCryptoResult.Success)
        else { assertTrue(key is VaultCryptoResult.Failure); assertEquals(CryptoFailure.MissingKey, (key as VaultCryptoResult.Failure).reason) }
        if (uncleared || selected in setOf("ForgetOrdinaryCleared", "ForgetKeyDeleted")) assertEquals(original.getString("hash"), digest(record(f, original).readBytes()))
        else assertFalse(record(f, original).exists())
        if (missingMac) {
            failure(VaultJournalFailure.EpochKeyUnavailable, f.vault.open())
            success(f.vault.open(recovery = true))
        } else success(f.vault.open())
        val target = ProviderForgetTarget(id(original, "vault"), id(marker, "epoch"), id(original, "binding"),
            id(original, "generation"), marker.getLong("bindingRevision"), original.getLong("revision"))
        val later = f.configuration(target.provider, "Later label after interruption", enabled = true)
        assertTrue(f.put(later, oldRow.reference, oldRow.revision) is ProviderResult.Durable)
        target.request(id(marker, "operation")).use { command ->
            if (notAdmitted) success(f.owner.forgetProvider(command, f.ordinary))
            else success(f.owner.resumeProviderForget(command.identity.epoch, command.identity.operation, f.ordinary))
            assertEquals(6L, generationState(f, target.generation)); assertFalse(record(f, original).exists())
            assertEquals(CryptoFailure.MissingKey,
                (KeystoreRecords(f.vault.context).inspect(GenerationKey(id(original, "key"))) as VaultCryptoResult.Failure).reason)
            val cleared = checkNotNull(f.ordinary.read(target.provider).record)
            assertNull(cleared.reference); assertArrayEquals(later.encode(), cleared.configuration.encode())
            if (missingMac) {
                failure(VaultJournalFailure.EpochKeyUnavailable, f.owner.forgetProvider(command, f.ordinary))
            } else {
                success(f.owner.reconcileProvider(id(original, "epoch"), id(original, "operation"), f.ordinary))
                val replacement = VaultRevisionFixtures.activate(f, later, reference(original))
                assertEquals(2L, replacement.secretRevision)
                success(f.owner.forgetProvider(command, f.ordinary))
                assertEquals(replacement, checkNotNull(f.ordinary.read(target.provider).record).reference)
                success(f.owner.withProviderSecret(f.ordinary, target.provider, replacement) { _, bytes ->
                    assertArrayEquals("synthetic-secret-canary".toByteArray(), bytes)
                })
            }
            val before = VaultRevisionFixtures.rows(f)
            success(f.owner.resumeProviderForget(command.identity.epoch, command.identity.operation, f.ordinary))
            assertEquals(before, VaultRevisionFixtures.rows(f))
        }
        assertEquals(neighbor.getString("hash"), digest(record(f, neighbor).readBytes()))
        assertEquals(reference(neighbor), checkNotNull(f.ordinary.read(id(neighbor, "binding")).record).reference)
        success(f.owner.withProviderSecret(f.ordinary, id(neighbor, "binding"), reference(neighbor)) { _, bytes ->
            assertArrayEquals("synthetic-secret-canary".toByteArray(), bytes)
        })
        trace("RECOVERED session=${request.session} cut=${request.cut} killedPid=${marker.getInt("pid")} freshPid=${Process.myPid()} " +
            "exactFence=true nonsecretAndNeighborPreserved=true oldMaterialAbsent=true historicalRetry=true")
    }

    private fun snapshot(f: ProviderActivationFixture, context: VaultContext): JSONObject = f.vault.query { db ->
        db.prepare("SELECT keyId,recordId FROM secret_generations WHERE generation=?").use {
            it.bindBlob(1, VaultSql.bytes(context.generation)); check(it.step())
            val data = JSONObject().put("vault", context.vault).put("binding", context.binding).put("generation", context.generation)
                .put("revision", context.revision).put("key", VaultSql.id(it.getBlob(0))).put("record", VaultSql.id(it.getBlob(1)))
            data.put("hash", digest(record(f, data).readBytes()))
        }
    }
    private fun generationState(f: ProviderActivationFixture, generation: UUID): Long = f.vault.query { db ->
        db.prepare("SELECT state FROM secret_generations WHERE generation=?").use {
            it.bindBlob(1, VaultSql.bytes(generation)); check(it.step()); it.getLong(0)
        }
    }
    private fun id(data: JSONObject, name: String): UUID = UUID.fromString(data.getString(name))
    private fun reference(data: JSONObject) = ProviderCredentialReference(id(data, "vault"), id(data, "generation"), data.getLong("revision"))
    private fun record(f: ProviderActivationFixture, data: JSONObject) = File(f.vault.directory, "records/${id(data, "record")}.record/envelope.bin")
    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun writeMarker(file: File, marker: JSONObject) {
        val bytes = marker.toString().toByteArray(Charsets.UTF_8); check(bytes.size in 1..4096)
        val fd = Os.open(file.path, OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_WRONLY or OsConstants.O_NOFOLLOW, 384)
        FileOutputStream(fd).use { it.write(bytes); it.fd.sync() }
    }
    private fun readMarker(file: File): JSONObject {
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
        return FileInputStream(fd).use { input ->
            val stat = Os.fstat(fd)
            check(OsConstants.S_ISREG(stat.st_mode) && stat.st_uid == Process.myUid() && stat.st_nlink == 1L && stat.st_size in 1..4096)
            val bytes = ByteArray(stat.st_size.toInt()); var offset = 0
            while (offset < bytes.size) { val count = input.read(bytes, offset, bytes.size - offset); check(count > 0); offset += count }
            check(input.read() == -1); JSONObject(bytes.toString(Charsets.UTF_8))
        }
    }
}
