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
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*

/** Budget refusal leaves a durable reservation, never a reusable key-creation capability. */
internal class KeyBudgetProcessDeath(private val trace: (String) -> Unit) {
    suspend fun run(request: JournalDeathRequest) {
        val f = VaultJournalFixture(request.session, create = request.phase == "kill")
        val pool = KeyBudgetFixture(f.context, request.session)
        if (request.phase == "kill") kill(f, pool, request) else {
            verify(f, pool, request)
            f.close(); pool.close() // Only successful verification cleans these exact synthetic owners.
        }
    }

    private suspend fun kill(f: VaultJournalFixture, pool: KeyBudgetFixture, request: JournalDeathRequest) {
        var policy: VaultWriterPolicy? = null
        VaultJournalProbe.callback = { _, observed -> if (observed != null) policy = observed }
        if (request.cut == "AfterMacBudgetReply") {
            pool.fillEpochs()
            failure(VaultJournalFailure.BudgetExceeded, f.open())
        } else {
            success(f.open()); pool.fillRecords()
            operation(f, request).use { failure(VaultJournalFailure.BudgetExceeded, f.stage(it)) }
        }
        val actual = checkNotNull(policy)
        check(actual.synchronous == 2L && actual.foreignKeys == 1L && actual.journal == "wal")
        pool.assertOwnedKeysPresent()
        val inventory = pool.inventory()
        val marker = JSONObject().put("session", request.session).put("cut", request.cut).put("pid", Process.myPid())
            .put("records", pool.records).put("epochs", pool.epochs).put("recordCount", inventory.records)
            .put("epochCount", inventory.epochs).put("durable", snapshot(f))
            .put("synchronous", actual.synchronous).put("foreignKeys", actual.foreignKeys).put("journal", actual.journal)
        writeMarker(File(f.sandbox, "key-budget-death.json"), marker)
        trace("CUT_REACHED session=${request.session} cut=${request.cut} pid=${Process.myPid()}")
        Process.killProcess(Process.myPid()); error("Process kill returned")
    }

    private suspend fun verify(f: VaultJournalFixture, pool: KeyBudgetFixture, request: JournalDeathRequest) {
        val marker = readMarker(File(f.sandbox, "key-budget-death.json"))
        check(marker.getString("session") == request.session.toString() && marker.getString("cut") == request.cut)
        check(marker.getInt("pid") != Process.myPid())
        assertEquals(2L, marker.getLong("synchronous")); assertEquals(1L, marker.getLong("foreignKeys"))
        assertEquals("wal", marker.getString("journal"))
        pool.restoreOwnedCounts(marker.getInt("records"), marker.getInt("epochs")); pool.assertOwnedKeysPresent()
        val inventory = pool.inventory()
        assertEquals(marker.getInt("recordCount"), inventory.records); assertEquals(marker.getInt("epochCount"), inventory.epochs)
        val before = snapshot(f)
        assertEquals(marker.getJSONObject("durable").toString(), before.toString())
        if (request.cut == "AfterMacBudgetReply") verifyMac(f, pool, before) else verifyAes(f, pool, before, request)
        trace("RECOVERED session=${request.session} cut=${request.cut} killedPid=${marker.getInt("pid")} freshPid=${Process.myPid()} " +
            "reservationPreserved=true failedAliasAbsent=true freshAdmission=true")
    }

    private suspend fun verifyMac(f: VaultJournalFixture, pool: KeyBudgetFixture, before: JSONObject) {
        assertEquals(4, pool.inventory().epochs); assertTrue(pool.epochs > 0); assertEquals(0, pool.records)
        assertEquals(1, before.getInt("epochState")); assertEquals(0L, before.getLong("revision"))
        assertEquals(2L, before.getLong("nextOrdinal")); assertEquals(0L, before.getLong("operations"))
        assertEquals(0L, before.getLong("generations")); assertEquals(0L, before.getLong("bindings"))
        val original = EpochKey(UUID.fromString(before.getString("key")))
        missing(KeystoreRequestMac(f.context).inspect(original))
        failure(VaultJournalFailure.EpochKeyUnavailable, f.open())
        assertEquals(before.toString(), snapshot(f).toString())
        val owner = success(f.open(bootstrapRecovery = true))
        val observed = success(owner.inspectBootstrapRecovery())
        pool.deleteEpoch(0)
        success(owner.repairBootstrap(observed.epoch))
        assertNotEquals(original.id, f.epochKey().id)
        missing(KeystoreRequestMac(f.context).inspect(original))
        f.request().use { success(f.stage(it)) }
    }

    private suspend fun verifyAes(f: VaultJournalFixture, pool: KeyBudgetFixture, before: JSONObject, request: JournalDeathRequest) {
        assertEquals(352, pool.inventory().records); assertTrue(pool.records > 0); assertEquals(0, pool.epochs)
        // Opening the bootstrap and reserving this operation each advance the durable revision.
        assertEquals(2, before.getInt("epochState")); assertEquals(2L, before.getLong("revision"))
        assertEquals(3L, before.getLong("nextOrdinal")); assertEquals(1L, before.getLong("operations"))
        assertEquals(1L, before.getLong("generations")); assertEquals(1L, before.getLong("bindings"))
        assertEquals(1, before.getInt("generationState")); assertEquals(1, before.getInt("phase"))
        val original = GenerationKey(UUID.fromString(before.getString("generationKey")))
        missing(KeystoreRecords(f.context).inspect(original)); assertFalse(f.record().exists())
        val owner = success(f.open())
        operation(f, request).use {
            failure(VaultJournalFailure.ReauthenticationRequired, f.stage(it))
            assertEquals(before.toString(), snapshot(f).toString())
            pool.deleteRecord(0)
            failure(VaultJournalFailure.ReauthenticationRequired, f.stage(it))
            success(owner.abandonReservation(it))
        }
        f.request().use { success(f.stage(it)) }
        missing(KeystoreRecords(f.context).inspect(original))
    }

    private suspend fun operation(f: VaultJournalFixture, request: JournalDeathRequest): SecretRequest = f.request(
        operation = request.session,
        binding = UUID.nameUUIDFromBytes("Goldenage budget binding/${request.session}".toByteArray(Charsets.US_ASCII)),
    )

    private fun snapshot(f: VaultJournalFixture): JSONObject = f.query { db ->
        val data = db.prepare("SELECT m.vaultId,m.admissionEpoch,m.revision,m.nextOrdinal,e.keyId,e.state " +
            "FROM vault_meta m JOIN admission_epochs e ON e.epoch=m.admissionEpoch WHERE m.id=1").use {
            check(it.step())
            JSONObject().put("vault", VaultSql.id(it.getBlob(0))).put("epoch", VaultSql.id(it.getBlob(1)))
                .put("revision", it.getLong(2)).put("nextOrdinal", it.getLong(3))
                .put("key", VaultSql.id(it.getBlob(4))).put("epochState", it.getInt(5))
        }
        for ((table, name) in listOf("secret_operations" to "operations", "secret_generations" to "generations",
            "secret_bindings" to "bindings")) db.prepare("SELECT COUNT(*) FROM $table").use { check(it.step()); data.put(name, it.getLong(0)) }
        if (data.getLong("generations") != 0L) db.prepare("SELECT g.keyId,g.state,o.phase FROM secret_generations g " +
            "JOIN secret_operations o ON o.generation=g.generation").use {
            check(it.step()); data.put("generationKey", VaultSql.id(it.getBlob(0)))
                .put("generationState", it.getInt(1)).put("phase", it.getInt(2)); check(!it.step())
        }
        data
    }

    private fun missing(result: VaultCryptoResult<*>) {
        assertTrue(result is VaultCryptoResult.Failure)
        assertEquals(CryptoFailure.MissingKey, (result as VaultCryptoResult.Failure).reason)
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
