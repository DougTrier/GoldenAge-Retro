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
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*

/** Real PID death inside Room migration; independent schema expectations precede any reopen. */
internal class VaultRevisionProcessDeath(private val trace: (String) -> Unit) {
    suspend fun run(request: JournalDeathRequest) {
        val f = ProviderActivationFixture(request.session, create = request.phase == "kill")
        if (request.phase == "kill") kill(f, request) else {
            verify(f, request)
            f.finish(passed = true)
        }
    }

    private suspend fun kill(f: ProviderActivationFixture, request: JournalDeathRequest) {
        success(f.vault.open())
        val config = f.configuration(enabled = true)
        val old = VaultRevisionFixtures.activate(f, config)
        val current = VaultRevisionFixtures.activate(f, config, old)
        val pending = f.configuration()
        f.request(pending).use { success(f.vault.stage(it)) }
        val ordinary = checkNotNull(f.ordinary.read(config.providerId).record)
        val marker = JSONObject().put("session", request.session).put("cut", request.cut).put("pid", Process.myPid())
            .put("provider", config.providerId).put("pending", pending.providerId)
            .put("vault", current.vault).put("generation", current.generation).put("revision", current.secretRevision)
            .put("ordinaryRevision", ordinary.revision).put("configuration", digest(ordinary.configuration.encode()))
            .put("rows", rowHashes(f)).put("materials", materialHashes(f))
        VaultRevisionFixtures.schemaTwo(f)
        assertEquals(2L, VaultRevisionFixtures.scalar(f, "PRAGMA user_version"))
        fun terminate() {
            writeMarker(File(f.vault.sandbox, "revision-death.json"), marker)
            trace("CUT_REACHED session=${request.session} cut=${request.cut} pid=${Process.myPid()}")
            Process.killProcess(Process.myPid()); error("Process kill returned")
        }
        VaultJournalProbe.callback = { step, _ -> if (step.name == request.cut) terminate() }
        success(f.vault.open())
        if (request.cut == "AfterRevisionMigrationReply") terminate()
        error("Migration cut not reached")
    }

    private suspend fun verify(f: ProviderActivationFixture, request: JournalDeathRequest) {
        val marker = readMarker(File(f.vault.sandbox, "revision-death.json"))
        check(marker.getString("session") == request.session.toString() && marker.getString("cut") == request.cut)
        check(marker.getInt("pid") != Process.myPid())
        val committed = request.cut == "AfterRevisionMigrationReply"
        val expectedSchema = if (committed) 3L else 2L
        assertEquals(expectedSchema, VaultRevisionFixtures.scalar(f, "PRAGMA user_version"))
        assertEquals(expectedSchema, VaultRevisionFixtures.scalar(f, "SELECT schemaVersion FROM vault_meta"))
        assertEquals(if (committed) 1L else 0L, VaultRevisionFixtures.scalar(f,
            "SELECT COUNT(*) FROM pragma_table_info('secret_bindings') WHERE name='secretRevision'"))
        assertEquals(marker.getJSONObject("rows").toString(), rowHashes(f).toString())
        assertEquals(marker.getJSONArray("materials").toString(), materialHashes(f).toString())
        success(f.vault.open())
        assertEquals(3L, VaultRevisionFixtures.scalar(f, "PRAGMA user_version"))
        assertEquals(3L, VaultRevisionFixtures.scalar(f, "SELECT schemaVersion FROM vault_meta"))
        assertEquals(marker.getJSONObject("rows").toString(), rowHashes(f).toString())
        assertEquals(marker.getJSONArray("materials").toString(), materialHashes(f).toString())
        val provider = id(marker, "provider")
        assertEquals(2L, VaultRevisionFixtures.highWater(f, provider))
        assertEquals(0L, VaultRevisionFixtures.highWater(f, id(marker, "pending")))
        val reference = ProviderCredentialReference(id(marker, "vault"), id(marker, "generation"), marker.getLong("revision"))
        val ordinary = checkNotNull(f.ordinary.read(provider).record)
        assertEquals(marker.getLong("ordinaryRevision"), ordinary.revision)
        assertEquals(marker.getString("configuration"), digest(ordinary.configuration.encode()))
        assertEquals(reference, ordinary.reference)
        for ((key, _) in VaultRevisionFixtures.materials(f)) {
            assertTrue(KeystoreRecords(f.vault.context).inspect(key) is VaultCryptoResult.Success)
        }
        assertTrue(KeystoreRequestMac(f.vault.context).inspect(f.vault.epochKey()) is VaultCryptoResult.Success)
        success(f.owner.withProviderSecret(f.ordinary, provider, reference) { _, bytes ->
            assertArrayEquals("synthetic-secret-canary".toByteArray(), bytes)
        })
        // Reopening the completed migration is observational; it cannot advance journal counters.
        f.vault.closeOwner(); success(f.vault.open())
        assertEquals(marker.getJSONObject("rows").toString(), rowHashes(f).toString())
        trace("RECOVERED session=${request.session} cut=${request.cut} killedPid=${marker.getInt("pid")} freshPid=${Process.myPid()} " +
            "atomicSchema=true priorRowsExact=true keysAndCiphertextPreserved=true ordinaryPreserved=true authorizedUse=true")
    }

    private fun rowHashes(f: ProviderActivationFixture): JSONObject = JSONObject().also { result ->
        VaultRevisionFixtures.rows(f).forEach { (table, rows) ->
            result.put(table, digest(JSONArray(rows).toString().toByteArray(Charsets.UTF_8)))
        }
    }
    private fun materialHashes(f: ProviderActivationFixture): JSONArray = JSONArray().also { result ->
        VaultRevisionFixtures.materials(f).forEach { (key, bytes) ->
            result.put(JSONObject().put("key", key.id).put("ciphertext", digest(bytes)))
        }
    }
    private fun id(data: JSONObject, name: String): UUID = UUID.fromString(data.getString(name))
    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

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
