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
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*

/** Actual candidate writer deaths; only verified exact synthetic fixtures/aliases may be cleaned up. */
internal class VaultPreparationProcessDeath(private val trace: (String) -> Unit) {
    suspend fun run(request: JournalDeathRequest) {
        val layout = VaultArchiveFixture(request.session, create = request.phase == "kill")
        if (request.phase == "kill") kill(VaultPreparationFixture.create(layout), request)
        else verify(layout, request)
    }

    private suspend fun kill(f: VaultPreparationFixture, request: JournalDeathRequest) {
        if (request.cut.startsWith("PreparationRecovery")) {
            VaultPreparationProbe.callback = { step, _ -> if (step == VaultPreparationStep.SeedSynced) {
                throw IOException("synthetic lost preparation reservation")
            } }
            failure(VaultJournalFailure.OutcomeUnknown, f.prepare())
            VaultPreparationProbe.callback = null
        }
        fun terminate() {
            val row = f.row()
            val keyPresent = row?.let {
                when (val key = KeystoreRequestMac(f.context).inspect(EpochKey(it.key))) {
                    is VaultCryptoResult.Success -> true
                    is VaultCryptoResult.Failure -> { check(key.reason == CryptoFailure.MissingKey); false }
                }
            } ?: false
            val marker = JSONObject().put("format", 1).put("session", request.session.toString())
                .put("cut", request.cut).put("pid", Process.myPid())
                .put("intent", hex(VaultControlCodec.encode(f.intent)))
                .put("rootInode", Os.lstat(f.root.path).st_ino)
                .put("dbInode", inode(f.database)).put("anchorInode", inode(File(f.root, "journal.anchor")))
                .put("epoch", row?.epoch?.toString() ?: "").put("key", row?.key?.toString() ?: "")
                .put("keyPresent", keyPresent)
            val target = File(f.layout.sandbox, "preparation-death.json")
            check(target.createNewFile())
            FileOutputStream(target).use { it.write(marker.toString().toByteArray()); it.fd.sync() }
            VaultReadDirectory.open(f.layout.sandbox).use { it.synchronize() }
            trace("CUT_REACHED session=${request.session} cut=${request.cut} pid=${Process.myPid()}")
            Process.killProcess(Process.myPid()); error("Process kill returned")
        }
        VaultPreparationProbe.callback = { step, _ -> if (request.cut == "Preparation${step.name}") terminate() }
        VaultJournalProbe.callback = { step, _ ->
            val prefix = if (request.cut.startsWith("PreparationRecovery")) "PreparationRecovery" else "Preparation"
            if (request.cut == "$prefix${step.name}") terminate()
        }
        success(f.prepare())
        if (request.cut == "PreparationAfterReply" || request.cut == "PreparationRecoveryAfterReply") terminate()
        error("Preparation cut not reached")
    }

    private suspend fun verify(layout: VaultArchiveFixture, request: JournalDeathRequest) {
        val path = File(layout.sandbox, "preparation-death.json")
        check(path.length() in 1..4096)
        val marker = JSONObject(path.readText())
        check(marker.getInt("format") == 1 && marker.getString("session") == request.session.toString() &&
            marker.getString("cut") == request.cut && marker.getInt("pid") != Process.myPid())
        val expected = marker.getString("intent").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val intent = VaultControlCodec.decode(expected) as VaultControlRecord.Replacement
        val f = VaultPreparationFixture(layout, intent)
        f.assertPreserved()
        assertEquals(marker.getLong("rootInode"), inode(f.root))
        val ready = success(f.prepare()) // First SQLite access is the actual admitted production preparer.
        f.assertPreserved()
        val row = checkNotNull(f.row())
        assertEquals(intent.candidate.vault, row.vault)
        assertEquals(row.epoch, ready.status.epoch)
        assertTrue(KeystoreRequestMac(f.context).inspect(EpochKey(row.key)) is VaultCryptoResult.Success)
        val previousKey = marker.getString("key")
        if (previousKey.isNotEmpty()) {
            if (marker.getBoolean("keyPresent")) {
                assertEquals(previousKey, row.key.toString())
                assertEquals(marker.getString("epoch"), row.epoch.toString())
            } else {
                assertNotEquals(previousKey, row.key.toString())
                assertEquals(CryptoFailure.MissingKey, (KeystoreRequestMac(f.context)
                    .inspect(EpochKey(UUID.fromString(previousKey))) as VaultCryptoResult.Failure).reason)
            }
        }
        for ((field, file) in listOf("dbInode" to f.database, "anchorInode" to File(f.root, "journal.anchor"))) {
            if (marker.getLong(field) != 0L) assertEquals(marker.getLong(field), inode(file))
        }
        val repeated = success(f.prepare())
        assertEquals(row.epoch, repeated.status.epoch); assertEquals(row.revision, repeated.status.revision)
        f.assertPreserved()
        trace("RECOVERED session=${request.session} cut=${request.cut} killedPid=${marker.getInt("pid")} " +
            "freshPid=${Process.myPid()} candidateReady=true sourcesExact=true controlsExact=true " +
            "existingInodesPreserved=true actualKeyVerified=true missingAliasNeverRecreated=true replayStable=true")
        f.close()
    }

    private fun inode(file: File) = if (file.exists()) Os.lstat(file.path).st_ino else 0L
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
}
