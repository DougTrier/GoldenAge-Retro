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

/** Independent fresh-process oracles for atomic replacement and exact superseded-material cleanup. */
internal class ProviderReplacementProcessDeath(private val trace: (String) -> Unit) {
    suspend fun run(request: JournalDeathRequest) {
        val f = ProviderActivationFixture(request.session, create = request.phase == "kill")
        if (request.phase == "kill") kill(f, request) else {
            verify(f, request); f.finish(passed = true)
        }
    }

    private suspend fun kill(f: ProviderActivationFixture, request: JournalDeathRequest) {
        val selected = request.cut.removePrefix("MissingAes")
        success(f.vault.open())
        val config = f.configuration(enabled = true)
        val old = f.request(config).use { command ->
            val staged = f.commit(command, config); success(f.reconcile(command)); snapshot(f, staged.context)
                .put("epoch", command.identity.epoch).put("operation", command.identity.operation)
        }
        val neighborConfig = f.configuration(enabled = true)
        val neighbor = f.request(neighborConfig).use { command ->
            val staged = f.commit(command, neighborConfig); success(f.reconcile(command)); snapshot(f, staged.context)
        }
        if (request.missingAes) {
            assertTrue(KeystoreRecords(f.vault.context).deleteRevoked(GenerationKey(id(old, "key"))) is VaultCryptoResult.Success)
        }
        val reclaim = selected in JournalDeathRequest.replacedReclaimCuts
        if (reclaim) {
            success(f.owner.rotateAdmissionEpoch(success(f.owner.status()).epoch))
            assertEquals(2, success(f.owner.retireAdmissionEpoch()).removedReceipts)
        }
        val changed = f.configuration(config.providerId, "Replacement scope", true, "https://example.org")
        val revision = checkNotNull(f.ordinary.read(config.providerId).record).revision
        f.vault.request(binding = config.providerId, scope = checkNotNull(changed.credentialScope()),
            expectedBinding = revision, expectedSecret = 1).use { command ->
            val staged = f.commit(command, changed)
            val current = snapshot(f, staged.context)
            val marker = JSONObject().put("session", request.session).put("cut", request.cut).put("pid", Process.myPid())
                .put("old", old).put("current", current).put("neighbor", neighbor)
                .put("epoch", command.identity.epoch).put("operation", command.identity.operation)
                .put("ordinaryRevision", checkNotNull(f.ordinary.read(config.providerId).record).revision)
            fun terminate() {
                writeMarker(File(f.vault.sandbox, "provider-replacement-death.json"), marker)
                trace("CUT_REACHED session=${request.session} cut=${request.cut} pid=${Process.myPid()}")
                Process.killProcess(Process.myPid()); error("Process kill returned")
            }
            fun arm() {
                VaultJournalProbe.callback = { step, policy ->
                    if (policy != null) check(policy.synchronous == 2L && policy.foreignKeys == 1L && policy.journal == "wal")
                    if (step.name == selected || "Replacement${step.name}" == selected) terminate()
                }
                VaultFileProbe.callback = { step -> if ("Replaced${step.name}" == selected) terminate() }
            }
            if (selected in JournalDeathRequest.replacementCuts) {
                marker.put("before", success(f.owner.status()).revision); arm()
                if (selected == "ReplacementAfterOrdinaryProviderReply") terminate()
                success(f.reconcile(command))
                if (selected == "ReplacementAfterProviderActivationReply") terminate()
            } else {
                success(f.reconcile(command))
                if (reclaim) {
                    success(f.owner.retireReplacedProvider(id(old, "generation"), f.ordinary))
                    marker.put("before", success(f.owner.status()).revision); arm()
                    assertEquals(1, success(f.owner.reclaimReplacedGenerations(f.ordinary)).removed)
                    if (selected == "AfterReplacedReclaimReply") terminate()
                } else {
                    marker.put("before", success(f.owner.status()).revision); arm()
                    success(f.owner.retireReplacedProvider(id(old, "generation"), f.ordinary))
                    if (selected == "AfterReplacedReply") terminate()
                }
            }
            error("Replacement cut not reached")
        }
    }

    private suspend fun verify(f: ProviderActivationFixture, request: JournalDeathRequest) {
        val selected = request.cut.removePrefix("MissingAes")
        val marker = readMarker(File(f.vault.sandbox, "provider-replacement-death.json"))
        check(marker.getString("session") == request.session.toString() && marker.getString("cut") == request.cut)
        check(marker.getInt("pid") != Process.myPid())
        val old = marker.getJSONObject("old"); val current = marker.getJSONObject("current"); val neighbor = marker.getJSONObject("neighbor")
        val activation = selected in JournalDeathRequest.replacementCuts
        val reclaim = selected in JournalDeathRequest.replacedReclaimCuts
        val currentState = when (selected) {
            "ReplacementAfterOrdinaryProviderReply", "ReplacementProviderObserved", "ReplacementBeforeReferenceCommit" -> 2L
            "ReplacementReferenceCommitted", "ReplacementBeforeActivationCommit" -> 3L
            else -> 4L
        }
        val oldState: Long? = when {
            activation -> if (currentState == 4L) 5L else 4L
            reclaim -> if (selected == "BeforeReplacedReclaimCommit") 6L else null
            selected in setOf("ReplacedCommitted", "AfterReplacedReply") -> 6L
            else -> 5L
        }
        assertEquals(currentState, state(f, id(current, "generation")))
        assertEquals(oldState, state(f, id(old, "generation")))
        success(f.vault.open())
        val increments = if (activation) currentState - 2 else if (oldState == 6L && !reclaim || oldState == null) 1L else 0L
        assertEquals(marker.getLong("before") + increments, success(f.owner.status()).revision)
        for (data in listOf(current, neighbor)) assertEquals(data.getString("hash"), digest(record(f, data).readBytes()))
        val oldKey = KeystoreRecords(f.vault.context).inspect(GenerationKey(id(old, "key")))
        if (activation) {
            if (request.missingAes) assertEquals(CryptoFailure.MissingKey, (oldKey as VaultCryptoResult.Failure).reason)
            else assertTrue(oldKey is VaultCryptoResult.Success)
            assertEquals(old.getString("hash"), digest(record(f, old).readBytes()))
        } else {
            assertTrue(oldKey is VaultCryptoResult.Failure); assertEquals(CryptoFailure.MissingKey, (oldKey as VaultCryptoResult.Failure).reason)
            if (selected != "ReplacedKeyDeleted") assertFalse(record(f, old).exists())
        }
        val provider = id(current, "binding"); val row = checkNotNull(f.ordinary.read(provider).record)
        assertEquals(reference(current), row.reference); assertEquals(marker.getLong("ordinaryRevision"), row.revision)
        val later = f.configuration(provider, "Later label must survive", true, "https://example.org")
        assertTrue(f.put(later, row.reference, row.revision) is ProviderResult.Durable)
        val receipt = success(f.owner.reconcileProvider(id(marker, "epoch"), id(marker, "operation"), f.ordinary))
        assertEquals(marker.getLong("ordinaryRevision"), receipt.proof.revision)
        assertEquals(4L, state(f, id(current, "generation")))
        if (!reclaim) {
            success(f.owner.retireReplacedProvider(id(old, "generation"), f.ordinary))
            val beforeRetry = success(f.owner.status()).revision
            success(f.owner.retireReplacedProvider(id(old, "generation"), f.ordinary))
            success(f.owner.reconcileProvider(id(old, "epoch"), id(old, "operation"), f.ordinary))
            assertEquals(beforeRetry, success(f.owner.status()).revision)
            assertEquals(6L, state(f, id(old, "generation")))
        } else {
            assertEquals(if (oldState == null) 0 else 1, success(f.owner.reclaimReplacedGenerations(f.ordinary)).removed)
            assertEquals(0, success(f.owner.reclaimReplacedGenerations(f.ordinary)).removed)
            assertEquals(2L, f.vault.count("secret_generations"))
        }
        assertFalse(record(f, old).exists())
        for (data in listOf(current, neighbor)) {
            var owned: ByteArray? = null
            success(f.owner.withProviderSecret(f.ordinary, id(data, "binding"), reference(data)) { _, bytes ->
                assertArrayEquals("synthetic-secret-canary".toByteArray(), bytes); owned = bytes
            })
            assertTrue(checkNotNull(owned).all { it == 0.toByte() })
            assertEquals(data.getString("hash"), digest(record(f, data).readBytes()))
        }
        failure(if (reclaim) VaultJournalFailure.RecoveryRequired else VaultJournalFailure.Revoked,
            f.owner.withProviderSecret(f.ordinary, id(old, "binding"), reference(old)) { _, _ -> fail("Old use") })
        assertEquals(later.name, checkNotNull(f.ordinary.read(provider).record).configuration.name)
        trace("RECOVERED session=${request.session} cut=${request.cut} killedPid=${marker.getInt("pid")} freshPid=${Process.myPid()} " +
            "atomicFence=true currentAndNeighborExact=true oldMaterialAbsent=true historicalRetry=true laterIntentPreserved=true")
    }

    private fun snapshot(f: ProviderActivationFixture, context: VaultContext): JSONObject = f.vault.query { db ->
        db.prepare("SELECT keyId,recordId FROM secret_generations WHERE generation=?").use {
            it.bindBlob(1, VaultSql.bytes(context.generation)); check(it.step())
            val data = JSONObject().put("vault", context.vault).put("binding", context.binding).put("generation", context.generation)
                .put("revision", context.revision).put("key", VaultSql.id(it.getBlob(0))).put("record", VaultSql.id(it.getBlob(1)))
            data.put("hash", digest(record(f, data).readBytes()))
        }
    }
    private fun state(f: ProviderActivationFixture, generation: UUID): Long? = f.vault.query { db ->
        db.prepare("SELECT state FROM secret_generations WHERE generation=?").use {
            it.bindBlob(1, VaultSql.bytes(generation)); if (it.step()) it.getLong(0) else null
        }
    }
    private fun reference(data: JSONObject) = ProviderCredentialReference(id(data, "vault"), id(data, "generation"), data.getLong("revision"))
    private fun id(data: JSONObject, key: String): UUID = UUID.fromString(data.getString(key))
    private fun record(f: ProviderActivationFixture, data: JSONObject) = File(f.vault.directory, "records/${id(data, "record")}.record/envelope.bin")
    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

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
            while (offset < bytes.size) { val n = input.read(bytes, offset, bytes.size - offset); check(n > 0); offset += n }
            check(input.read() == -1); JSONObject(bytes.toString(Charsets.UTF_8))
        }
    }
}
