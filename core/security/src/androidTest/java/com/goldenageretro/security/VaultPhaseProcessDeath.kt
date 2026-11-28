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
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*

/** Fresh-process recovery of fixed controls, followed by actual normal selected-owner acquisition. */
internal class VaultPhaseProcessDeath(private val trace: (String) -> Unit) {
    suspend fun run(request: JournalDeathRequest) {
        val layout = VaultArchiveFixture(request.session, create = request.phase == "kill")
        val kind = if (request.cut.startsWith("Selection")) VaultPhaseKind.Selection else VaultPhaseKind.Completion
        if (request.phase == "kill") kill(VaultPhaseFixture.create(kind, layout = layout), kind, request)
        else verify(layout, kind, request)
    }

    private suspend fun kill(f: VaultPhaseFixture, kind: VaultPhaseKind, request: JournalDeathRequest) {
        val row = checkNotNull(f.prepared.row())
        fun terminate() {
            val target = f.target(kind)
            val staged = File(f.stage(kind), "record.bin")
            val current = if (target.exists()) target else staged
            val prefix = if (current.exists()) current.readBytes() else byteArrayOf()
            assertTrue(prefix.size <= VaultControlFileObservation.MAX_BYTES)
            assertArrayEquals(kind.bytes(f.intent).copyOf(prefix.size), prefix)
            val marker = JSONObject().put("format", 1).put("session", request.session.toString())
                .put("cut", request.cut).put("pid", Process.myPid()).put("kind", kind.name)
                .put("intent", hex(VaultControlCodec.encode(f.intent))).put("prefix", hex(prefix))
                .put("inode", if (current.exists()) Os.lstat(current.path).st_ino else 0L)
                .put("rootInode", Os.lstat(f.root.path).st_ino)
                .put("dbInode", Os.lstat(f.prepared.database.path).st_ino)
                .put("anchorInode", Os.lstat(File(f.root, "journal.anchor").path).st_ino)
                .put("epoch", row.epoch.toString()).put("key", row.key.toString()).put("revision", row.revision)
            val file = File(f.layout.sandbox, "phase-death.json")
            check(file.createNewFile())
            FileOutputStream(file).use { it.write(marker.toString().toByteArray()); it.fd.sync() }
            VaultReadDirectory.open(f.layout.sandbox).use { it.synchronize() }
            trace("CUT_REACHED session=${request.session} cut=${request.cut} pid=${Process.myPid()}")
            Process.killProcess(Process.myPid()); error("Process kill returned")
        }
        VaultPhaseProbe.callback = { if (request.cut == "${kind.name}${it.name}") terminate() }
        VaultPublicationProbe.callback = { if (request.cut == "${kind.name}${it.name}") terminate() }
        success(f.publish(kind))
        if (request.cut == "${kind.name}AfterReply") terminate()
        error("Phase publication cut not reached")
    }

    private suspend fun verify(layout: VaultArchiveFixture, kind: VaultPhaseKind, request: JournalDeathRequest) {
        val path = File(layout.sandbox, "phase-death.json")
        check(path.length() in 1..4096)
        val marker = JSONObject(path.readText())
        check(marker.getInt("format") == 1 && marker.getString("session") == request.session.toString() &&
            marker.getString("cut") == request.cut && marker.getString("kind") == kind.name &&
            marker.getInt("pid") != Process.myPid())
        val intent = VaultControlCodec.decode(bytes(marker.getString("intent"))) as VaultControlRecord.Replacement
        val f = VaultPhaseFixture(VaultPreparationFixture(layout, intent))
        f.checkPreserved()
        val before = layout.observe()
        val file = before.controls[kind.target]?.file ?: before.controls[kind.pending]?.file
        val inode = marker.getLong("inode")
        if (inode == 0L) assertNull(file) else {
            assertEquals(inode, checkNotNull(file).inode)
            assertArrayEquals(bytes(marker.getString("prefix")), file.copyBytes())
        }
        success(f.publish(kind)); f.checkPublished(kind)
        val row = checkNotNull(f.prepared.row())
        assertEquals(marker.getString("epoch"), row.epoch.toString())
        assertEquals(marker.getString("key"), row.key.toString())
        assertEquals(marker.getLong("revision"), row.revision)
        assertTrue(KeystoreRequestMac(f.context).inspect(EpochKey(row.key)) is VaultCryptoResult.Success)
        assertEquals(marker.getLong("rootInode"), Os.lstat(f.root.path).st_ino)
        assertEquals(marker.getLong("dbInode"), Os.lstat(f.prepared.database.path).st_ino)
        assertEquals(marker.getLong("anchorInode"), Os.lstat(File(f.root, "journal.anchor").path).st_ino)
        if (inode != 0L) assertEquals(inode, Os.lstat(f.target(kind).path).st_ino)
        val publishedInode = Os.lstat(f.target(kind).path).st_ino
        success(f.publish(kind)); f.checkPublished(kind)
        assertEquals(publishedInode, Os.lstat(f.target(kind).path).st_ino)
        if (kind == VaultPhaseKind.Selection) {
            failure(VaultJournalFailure.RecoveryRequired, VaultJournal.open(f.context))
            success(f.publish(VaultPhaseKind.Completion))
        }
        val owner = success(VaultJournal.open(f.context))
        try {
            val status = success(owner.status())
            assertEquals(f.intent.candidate.vault, status.vault)
            assertEquals(row.epoch, status.epoch)
            assertEquals(row.revision, status.revision)
        } finally { success(owner.close()) }
        assertEquals(marker.getLong("dbInode"), Os.lstat(f.prepared.database.path).st_ino)
        assertFalse(File(f.layout.sandbox, "credential-vault/v1").exists())
        f.checkPreserved()
        trace("RECOVERED session=${request.session} cut=${request.cut} killedPid=${marker.getInt("pid")} " +
            "freshPid=${Process.myPid()} phaseExact=true sourcesExact=true controlsExact=true " +
            "existingInodesPreserved=true actualKeyUnchanged=true prefixExact=true replayStable=true stageCleaned=true " +
            "normalOwnerQualified=true")
        f.close()
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
