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
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*

/** Cold-process oracles examine durable state before any normal open may finish Preparing. */
internal class BootstrapRecoveryProcessDeath(private val trace: (String) -> Unit) {
    suspend fun run(request: JournalDeathRequest) {
        val f = VaultJournalFixture(request.session, create = request.phase == "kill")
        if (request.phase == "kill") kill(f, request) else { verify(f, request); f.close() }
    }

    private suspend fun kill(f: VaultJournalFixture, request: JournalDeathRequest) {
        VaultJournalProbe.callback = { step, _ ->
            if (step == VaultJournalStep.BootstrapReserved) throw IOException("synthetic unprovisioned initial epoch")
        }
        failure(VaultJournalFailure.OutcomeUnknown, f.open()); VaultJournalProbe.callback = null
        val original = snapshot(f)
        val owner = success(f.open(bootstrapRecovery = true))
        val observed = success(owner.inspectBootstrapRecovery())
        assertEquals(original.toString(), snapshot(f).toString())
        var policy: VaultWriterPolicy? = null
        fun terminate() {
            val actual = checkNotNull(policy)
            check(actual.synchronous == 2L && actual.foreignKeys == 1L && actual.journal == "wal")
            val marker = JSONObject().put("session", request.session).put("cut", request.cut).put("pid", Process.myPid())
                .put("original", original).put("durable", snapshot(f)).put("synchronous", actual.synchronous)
                .put("foreignKeys", actual.foreignKeys).put("journal", actual.journal).put("sqlite", actual.sqlite)
            writeMarker(File(f.sandbox, "bootstrap-recovery-death.json"), marker)
            trace("CUT_REACHED session=${request.session} cut=${request.cut} pid=${Process.myPid()}")
            Process.killProcess(Process.myPid()); error("Process kill returned")
        }
        VaultJournalProbe.callback = { step, actual ->
            if (step == VaultJournalStep.WriterQualified) policy = checkNotNull(actual)
            if (step.name == request.cut) terminate()
        }
        success(owner.repairBootstrap(observed.epoch))
        if (request.cut == "AfterBootstrapRecoveryReply") terminate()
        error("Bootstrap recovery boundary not reached")
    }

    private suspend fun verify(f: VaultJournalFixture, request: JournalDeathRequest) {
        val marker = readMarker(File(f.sandbox, "bootstrap-recovery-death.json"))
        check(marker.getString("session") == request.session.toString() && marker.getString("cut") == request.cut)
        check(marker.getInt("pid") != Process.myPid())
        assertEquals(2L, marker.getLong("synchronous")); assertEquals(1L, marker.getLong("foreignKeys"))
        assertEquals("wal", marker.getString("journal")); assertTrue(marker.getString("sqlite").isNotBlank())
        val old = marker.getJSONObject("original"); val durable = snapshot(f)
        assertEquals(marker.getJSONObject("durable").toString(), durable.toString())
        val replaced = request.cut != "BeforeBootstrapReplacementCommit"
        val opened = request.cut in setOf("BootstrapRecoveryOpened", "AfterBootstrapRecoveryReply")
        val hasKey = request.cut !in setOf("BeforeBootstrapReplacementCommit", "BootstrapReplacementReserved")
        assertEquals(old.getString("vault"), durable.getString("vault"))
        assertEquals(if (opened) 2L else if (replaced) 1L else 0L, durable.getLong("revision"))
        assertEquals(if (replaced) 2L else 1L, durable.getLong("ordinal"))
        assertEquals(if (replaced) 3L else 2L, durable.getLong("nextOrdinal"))
        assertEquals(if (replaced) 1L else 0L, durable.getLong("retiredThrough"))
        assertEquals(if (opened) 2 else 1, durable.getInt("state"))
        assertEquals(1L, f.count("admission_epochs"))
        for (table in listOf("secret_operations", "secret_generations", "secret_bindings")) assertEquals(0L, f.count(table))
        if (replaced) {
            assertNotEquals(old.getString("epoch"), durable.getString("epoch"))
            assertNotEquals(old.getString("key"), durable.getString("key"))
        } else assertEquals(old.toString(), durable.toString())
        val mac = KeystoreRequestMac(f.context)
        val oldKey = EpochKey(UUID.fromString(old.getString("key")))
        assertEquals(CryptoFailure.MissingKey, (mac.inspect(oldKey) as VaultCryptoResult.Failure).reason)
        val currentKey = EpochKey(UUID.fromString(durable.getString("key")))
        if (hasKey) assertTrue(mac.inspect(currentKey) is VaultCryptoResult.Success)
        else assertEquals(CryptoFailure.MissingKey, (mac.inspect(currentKey) as VaultCryptoResult.Failure).reason)
        if (!hasKey) failure(VaultJournalFailure.EpochKeyUnavailable, f.open())
        val owner = success(f.open(bootstrapRecovery = !opened))
        assertEquals(durable.toString(), snapshot(f).toString())
        val current = UUID.fromString(durable.getString("epoch"))
        if (replaced) failure(VaultJournalFailure.Expired, owner.repairBootstrap(UUID.fromString(old.getString("epoch"))))
        val repaired = success(owner.repairBootstrap(current))
        assertEquals(durable.getLong("revision") + if (opened) 0 else if (hasKey) 1 else 2, repaired.revision)
        if (hasKey) {
            assertEquals(current, repaired.epoch); assertEquals(currentKey.id, f.epochKey().id)
        } else {
            assertNotEquals(current, repaired.epoch); assertNotEquals(currentKey.id, f.epochKey().id)
            assertEquals(CryptoFailure.MissingKey, (mac.inspect(currentKey) as VaultCryptoResult.Failure).reason)
        }
        assertEquals(CryptoFailure.MissingKey, (mac.inspect(oldKey) as VaultCryptoResult.Failure).reason)
        success(f.reopen())
        f.request().use { operation ->
            val staged = success(f.stage(operation)); val bytes = f.record().readBytes(); val before = snapshot(f)
            success(f.owner!!.repairBootstrap(repaired.epoch)); assertEquals(before.toString(), snapshot(f).toString())
            assertEquals(staged.context.generation, success(f.stage(operation)).context.generation)
            assertArrayEquals(bytes, f.record().readBytes())
        }
        trace("RECOVERED session=${request.session} cut=${request.cut} killedPid=${marker.getInt("pid")} freshPid=${Process.myPid()} " +
            "exactCounters=true freshAliases=true laterAdmissionPreserved=true")
    }

    private fun snapshot(f: VaultJournalFixture): JSONObject = f.query { db ->
        db.prepare("SELECT m.vaultId,m.admissionEpoch,m.revision,m.nextOrdinal,m.retiredThrough,e.ordinal,e.keyId,e.state " +
            "FROM vault_meta m JOIN admission_epochs e ON e.epoch=m.admissionEpoch WHERE m.id=1").use {
            check(it.step())
            JSONObject().put("vault", VaultSql.id(it.getBlob(0))).put("epoch", VaultSql.id(it.getBlob(1)))
                .put("revision", it.getLong(2)).put("nextOrdinal", it.getLong(3)).put("retiredThrough", it.getLong(4))
                .put("ordinal", it.getLong(5)).put("key", VaultSql.id(it.getBlob(6))).put("state", it.getInt(7))
        }
    }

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
