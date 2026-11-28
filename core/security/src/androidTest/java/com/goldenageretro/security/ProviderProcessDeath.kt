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
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*

/** Actual provider lifecycle commit gaps; marker evidence never grants production authority. */
internal class ProviderProcessDeath(private val trace: (String) -> Unit) {
    suspend fun run(request: JournalDeathRequest) {
        val f = ProviderActivationFixture(request.session, create = request.phase == "kill")
        if (request.phase == "kill") {
            when { request.providerBinding -> killBinding(f, request); request.providerAbandonment -> killAbandonment(f, request); else -> kill(f, request) }
        } else {
            when { request.providerBinding -> verifyBinding(f, request); request.providerAbandonment -> verifyAbandonment(f, request); else -> verify(f, request) }
            f.finish(passed = true)
        }
    }

    private suspend fun killBinding(f: ProviderActivationFixture, request: JournalDeathRequest) {
        success(f.vault.open())
        val before = success(f.owner.status()).revision
        fun terminate() {
            writeMarker(File(f.vault.sandbox, "provider-binding-death.json"), JSONObject().put("session", request.session)
                .put("cut", request.cut).put("pid", Process.myPid()).put("before", before).put("authority", f.ordinary.authority))
            trace("CUT_REACHED session=${request.session} cut=${request.cut} pid=${Process.myPid()}")
            Process.killProcess(Process.myPid()); error("Process kill returned")
        }
        VaultJournalProbe.callback = { step, _ -> if (step.name == request.cut) terminate() }
        success(f.owner.bindProviderStore(f.ordinary))
        if (request.cut == "AfterProviderBindingReply") terminate()
        error("Binding cut not reached")
    }

    private suspend fun verifyBinding(f: ProviderActivationFixture, request: JournalDeathRequest) {
        val marker = readMarker(File(f.vault.sandbox, "provider-binding-death.json"))
        check(marker.getString("session") == request.session.toString() && marker.getString("cut") == request.cut)
        check(marker.getInt("pid") != Process.myPid()); success(f.vault.open())
        assertEquals(marker.getString("authority"), f.ordinary.authority)
        val increment = if (request.cut == "BeforeProviderBindingCommit") 0 else 1
        assertEquals(marker.getLong("before") + increment, success(f.owner.status()).revision)
        success(f.owner.bindProviderStore(f.ordinary))
        assertEquals(marker.getLong("before") + 1, success(f.owner.status()).revision)
        f.withOtherStore { other ->
            VaultJournalFixture.failure(VaultJournalFailure.Conflict, f.owner.bindProviderStore(other))
        }
        trace("RECOVERED session=${request.session} cut=${request.cut} killedPid=${marker.getInt("pid")} freshPid=${Process.myPid()} ownerExact=true")
    }

    private suspend fun killAbandonment(f: ProviderActivationFixture, request: JournalDeathRequest) {
        success(f.vault.open())
        val config = f.configuration(UUID.nameUUIDFromBytes("${request.session}/provider".toByteArray()))
        f.request(config).use { operation ->
            val staged = f.commit(operation, config)
            VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.ReferenceCommitted) throw IOException("Synthetic setup") }
            VaultJournalFixture.failure(VaultJournalFailure.OutcomeUnknown, f.reconcile(operation)); VaultJournalProbe.callback = null
            val row = checkNotNull(f.ordinary.read(config.providerId).record)
            assertTrue(f.put(config, null, row.revision) is ProviderResult.Durable)
            val marker = JSONObject().put("session", request.session).put("cut", request.cut).put("epoch", operation.identity.epoch)
                .put("operation", operation.identity.operation).put("binding", config.providerId).put("vault", staged.context.vault)
                .put("generation", staged.context.generation).put("key", f.vault.generationKey().id)
            fun terminate() {
                marker.put("pid", Process.myPid()).put("phase", phase(f))
                writeMarker(File(f.vault.sandbox, "provider-abandon-death.json"), marker)
                trace("CUT_REACHED session=${request.session} cut=${request.cut} pid=${Process.myPid()}")
                Process.killProcess(Process.myPid()); error("Process kill returned")
            }
            VaultJournalProbe.callback = { step, _ -> if (step.name == request.cut) terminate() }
            VaultFileProbe.callback = { step ->
                val mapped = when (step) {
                    VaultFileStep.RevokedPayloadRemoved -> "ProviderAbandonPayloadRemoved"
                    VaultFileStep.RevokedBundleRemoved -> "ProviderAbandonBundleRemoved"
                    VaultFileStep.RevokedCleanupSynced -> "ProviderAbandonCleanupSynced"
                    else -> ""
                }
                if (mapped == request.cut) terminate()
            }
            success(f.owner.abandonProvider(operation.identity.epoch, operation.identity.operation, f.ordinary))
            if (request.cut == "AfterProviderAbandonReply") terminate()
            error("Provider abandonment cut not reached")
        }
    }

    private suspend fun verifyAbandonment(f: ProviderActivationFixture, request: JournalDeathRequest) {
        val marker = readMarker(File(f.vault.sandbox, "provider-abandon-death.json"))
        check(marker.getString("session") == request.session.toString() && marker.getString("cut") == request.cut)
        check(marker.getInt("pid") != Process.myPid())
        val expected = when (request.cut) {
            "BeforeProviderAbandonFenceCommit" -> 3L
            "ProviderAbandonCommitted", "AfterProviderAbandonReply" -> 6L
            else -> 5L
        }
        assertEquals(expected, phase(f)); assertEquals(expected, marker.getLong("phase")); success(f.vault.open())
        val epoch = UUID.fromString(marker.getString("epoch")); val operation = UUID.fromString(marker.getString("operation"))
        val provider = UUID.fromString(marker.getString("binding")); val key = GenerationKey(UUID.fromString(marker.getString("key")))
        val prior = KeystoreRecords(f.vault.context).inspect(key)
        if (request.cut in setOf("BeforeProviderAbandonFenceCommit", "ProviderAbandonFenced")) assertTrue(prior is VaultCryptoResult.Success)
        else { assertTrue(prior is VaultCryptoResult.Failure); assertEquals(CryptoFailure.MissingKey, (prior as VaultCryptoResult.Failure).reason) }
        val row = checkNotNull(f.ordinary.read(provider).record); assertNull(row.reference)
        val later = f.configuration(provider, "Later configuration survives cleanup", true)
        assertTrue(f.put(later, null, row.revision) is ProviderResult.Durable)
        success(f.owner.abandonProvider(epoch, operation, f.ordinary)); assertEquals(6L, phase(f)); assertFalse(f.vault.record().exists())
        val revision = success(f.owner.status()).revision
        success(f.owner.abandonProvider(epoch, operation, f.ordinary)); assertEquals(revision, success(f.owner.status()).revision)
        val updated = checkNotNull(f.ordinary.read(provider).record); assertEquals(later.name, updated.configuration.name)
        val raw = com.goldenageretro.persistence.ProviderCredentialReference(UUID.fromString(marker.getString("vault")),
            UUID.fromString(marker.getString("generation")), 1)
        assertTrue(f.put(later, raw, updated.revision) is ProviderResult.Durable)
        VaultJournalFixture.failure(VaultJournalFailure.Revoked, f.owner.reconcileProvider(epoch, operation, f.ordinary))
        success(f.owner.abandonProvider(epoch, operation, f.ordinary))
        assertEquals(raw, checkNotNull(f.ordinary.read(provider).record).reference)
        trace("RECOVERED session=${request.session} cut=${request.cut} killedPid=${marker.getInt("pid")} freshPid=${Process.myPid()} " +
            "ownerExact=true keyAbsent=true filesAbsent=true laterIntentPreserved=true staleHandleRevoked=true")
    }

    private suspend fun kill(f: ProviderActivationFixture, request: JournalDeathRequest) {
        success(f.vault.open())
        val config = f.configuration(UUID.nameUUIDFromBytes("${request.session}/provider".toByteArray()))
        f.request(config).use { secretRequest ->
            val staged = f.commit(secretRequest, config)
            val record = checkNotNull(f.ordinary.read(config.providerId).record)
            val proof = checkNotNull(record.proof)
            val marker = JSONObject().put("format", 1).put("session", request.session).put("cut", request.cut)
                .put("epoch", secretRequest.identity.epoch).put("operation", secretRequest.identity.operation)
                .put("binding", config.providerId).put("generation", staged.context.generation)
                .put("store", proof.storeGeneration).put("referenceRevision", proof.revision)
                .put("cipherHash", digest(f.vault.record().readBytes()))
            fun terminate() {
                marker.put("pid", Process.myPid()).put("phase", phase(f)).put("reached", true)
                writeMarker(File(f.vault.sandbox, "provider-death.json"), marker)
                trace("CUT_REACHED session=${request.session} cut=${request.cut} pid=${Process.myPid()}")
                Process.killProcess(Process.myPid()); error("Process kill returned")
            }
            if (request.cut == "AfterOrdinaryProviderReply") terminate()
            VaultJournalProbe.callback = { step, policy ->
                if (policy != null) check(policy.synchronous == 2L && policy.foreignKeys == 1L && policy.journal == "wal")
                if (step.name == request.cut) terminate()
            }
            success(f.reconcile(secretRequest))
            if (request.cut == "AfterProviderActivationReply") terminate()
            error("Selected provider boundary was not reached")
        }
    }

    private suspend fun verify(f: ProviderActivationFixture, request: JournalDeathRequest) {
        val marker = readMarker(File(f.vault.sandbox, "provider-death.json"))
        check(marker.getInt("format") == 1 && marker.getBoolean("reached"))
        check(marker.getString("session") == request.session.toString() && marker.getString("cut") == request.cut)
        val oldPid = marker.getInt("pid"); check(oldPid != Process.myPid())
        val expected = when (request.cut) {
            "AfterOrdinaryProviderReply", "ProviderObserved", "BeforeReferenceCommit" -> 2L
            "ReferenceCommitted", "BeforeActivationCommit" -> 3L
            else -> 4L
        }
        assertEquals(expected, phase(f)); assertEquals(expected, marker.getLong("phase"))
        success(f.vault.open())
        val provider = UUID.fromString(marker.getString("binding"))
        val epoch = UUID.fromString(marker.getString("epoch")); val operation = UUID.fromString(marker.getString("operation"))
        val row = checkNotNull(f.ordinary.read(provider).record)
        assertEquals(marker.getString("generation"), checkNotNull(row.reference).generation.toString())
        assertEquals(marker.getLong("referenceRevision"), row.revision)
        assertEquals(0L, checkNotNull(row.proof).expectedRevision)
        val changed = f.configuration(provider, "Newer name survives recovery", true)
        assertTrue(f.put(changed, row.reference, row.revision) is ProviderResult.Durable)
        val receipt = success(f.owner.reconcileProvider(epoch, operation, f.ordinary))
        assertEquals(4L, phase(f)); assertEquals(marker.getString("generation"), receipt.context.generation.toString())
        assertEquals(marker.getLong("referenceRevision"), receipt.proof.revision)
        assertEquals(marker.getString("store"), receipt.proof.storeGeneration.toString())
        assertEquals(marker.getString("cipherHash"), digest(f.vault.record().readBytes()))
        val later = checkNotNull(f.ordinary.read(provider).record)
        assertEquals(changed.name, later.configuration.name); assertTrue(later.configuration.enabled)
        assertTrue(f.put(changed, null, later.revision) is ProviderResult.Durable)
        val revision = success(f.owner.status()).revision
        assertEquals(receipt.proof, success(f.owner.reconcileProvider(epoch, operation, f.ordinary)).proof)
        assertEquals(revision, success(f.owner.status()).revision)
        assertNull(checkNotNull(f.ordinary.read(provider).record).reference)
        trace("RECOVERED session=${request.session} cut=${request.cut} killedPid=$oldPid freshPid=${Process.myPid()} " +
            "actualStores=true ciphertextExact=true laterIntentPreserved=true historicalReplay=true")
    }

    private fun phase(f: ProviderActivationFixture): Long = f.vault.query { db ->
        db.prepare("SELECT phase FROM secret_operations").use { check(it.step()); it.getLong(0) }
    }
    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    private fun writeMarker(file: File, data: JSONObject) {
        val bytes = data.toString().toByteArray(Charsets.UTF_8); check(bytes.size in 1..8192)
        val fd = Os.open(file.path, OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_WRONLY or OsConstants.O_NOFOLLOW, 384)
        FileOutputStream(fd).use { it.write(bytes); it.fd.sync() }
    }
    private fun readMarker(file: File): JSONObject {
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
        return FileInputStream(fd).use { input ->
            val stat = Os.fstat(fd)
            check(OsConstants.S_ISREG(stat.st_mode) && stat.st_uid == Process.myUid() && stat.st_nlink == 1L && stat.st_size in 1..8192)
            val bytes = ByteArray(stat.st_size.toInt()); var offset = 0
            while (offset < bytes.size) { val count = input.read(bytes, offset, bytes.size - offset); check(count > 0); offset += count }
            check(input.read() == -1); JSONObject(bytes.toString(Charsets.UTF_8))
        }
    }
}
