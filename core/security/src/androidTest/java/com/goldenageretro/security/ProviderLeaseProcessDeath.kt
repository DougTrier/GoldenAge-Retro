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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.junit.Assert.*

/** Runtime leases cannot survive actual process death or become a durable authorization flag. */
internal class ProviderLeaseProcessDeath(private val trace: (String) -> Unit) {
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
        val ref = f.request(config).use { command ->
            val staged = f.commit(command, config); success(f.reconcile(command))
            ProviderCredentialReference(staged.context.vault, staged.context.generation, staged.context.revision)
        }
        val before = success(f.owner.status()).revision
        val hash = digest(f.vault.record().readBytes())
        fun terminate() {
            writeMarker(File(f.vault.sandbox, "provider-lease-death.json"), JSONObject()
                .put("session", request.session).put("cut", request.cut).put("pid", Process.myPid())
                .put("provider", config.providerId).put("vault", ref.vault).put("generation", ref.generation)
                .put("secretRevision", ref.secretRevision).put("revision", before).put("cipherHash", hash))
            trace("CUT_REACHED session=${request.session} cut=${request.cut} pid=${Process.myPid()}")
            Process.killProcess(Process.myPid()); error("Process kill returned")
        }
        VaultJournalProbe.callback = { step, _ -> if (step.name == request.cut) terminate() }
        success(f.owner.withProviderSecret(f.ordinary, config.providerId, ref) { _, bytes ->
            assertArrayEquals("synthetic-secret-canary".toByteArray(), bytes)
            if (request.cut == "ProviderLeaseCallbackActive") terminate()
        })
        error("Lease cut not reached")
    }

    private suspend fun verify(f: ProviderActivationFixture, request: JournalDeathRequest) = coroutineScope {
        val marker = readMarker(File(f.vault.sandbox, "provider-lease-death.json"))
        check(marker.getString("session") == request.session.toString() && marker.getString("cut") == request.cut)
        check(marker.getInt("pid") != Process.myPid())
        success(f.vault.open())
        assertEquals(marker.getLong("revision"), success(f.owner.status()).revision)
        assertEquals(1L, f.vault.count("secret_operations")); assertEquals(1L, f.vault.count("secret_generations"))
        val provider = UUID.fromString(marker.getString("provider"))
        val row = checkNotNull(f.ordinary.read(provider).record)
        val ref = checkNotNull(row.reference)
        assertEquals(marker.getString("vault"), ref.vault.toString()); assertEquals(marker.getString("generation"), ref.generation.toString())
        assertEquals(marker.getLong("secretRevision"), ref.secretRevision)
        assertEquals(marker.getString("cipherHash"), digest(f.vault.record().readBytes()))
        // All eight slots are available only to new explicit requests using current authority.
        val release = CompletableDeferred<Unit>(); val held = mutableListOf<ByteArray>(); val jobs = mutableListOf<kotlinx.coroutines.Job>()
        try {
            repeat(8) {
                val ready = CompletableDeferred<Unit>()
                jobs += launch {
                    success(f.owner.withProviderSecret(f.ordinary, provider, ref) { _, bytes ->
                        assertArrayEquals("synthetic-secret-canary".toByteArray(), bytes)
                        held += bytes; ready.complete(Unit); release.await()
                    })
                }
                ready.await()
            }
            failure(VaultJournalFailure.Busy, f.owner.withProviderSecret(f.ordinary, provider, ref) { _, _ -> fail("Capacity bypass") })
        } finally { release.complete(Unit); jobs.joinAll() }
        held.forEach { assertTrue(it.all { byte -> byte == 0.toByte() }) }
        assertEquals(marker.getLong("revision"), success(f.owner.status()).revision)
        val disabled = f.configuration(provider, "Later retained label", enabled = false)
        assertTrue(f.put(disabled, ref, row.revision) is ProviderResult.Durable)
        failure(VaultJournalFailure.Conflict, f.owner.withProviderSecret(f.ordinary, provider, ref) { _, _ -> fail("Disabled use") })
        assertArrayEquals(disabled.encode(), checkNotNull(f.ordinary.read(provider).record).configuration.encode())
        assertEquals(marker.getString("cipherHash"), digest(f.vault.record().readBytes()))
        trace("RECOVERED session=${request.session} cut=${request.cut} killedPid=${marker.getInt("pid")} freshPid=${Process.myPid()} " +
            "freshLeaseCapacity=8 explicitAuthority=true ciphertextExact=true bytesCleared=true laterIntentPreserved=true")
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
